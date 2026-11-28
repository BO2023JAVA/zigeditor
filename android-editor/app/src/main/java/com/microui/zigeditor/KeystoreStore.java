package com.microui.zigeditor;

import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;

import com.microui.toolchain.ApkSignerV2;
import com.microui.toolchain.SelfSignedKey;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 项目签名密钥管理：密钥文件放在系统「下载/Download/keystore」，
 * 别名与口令存在应用私有偏好（signing_meta）里，不写进项目，
 * 避免项目备份/分享时把密码带出去。
 * <p>
 * Android 10 起通过 MediaStore 读写下载目录；更老系统退回应用外部下载目录。
 */
public final class KeystoreStore {

    public static final String SUBDIR = "keystore";

    private static final String PREFS = "signing_meta";
    private static final String[] EXTS = {".p12", ".pfx", ".jks", ".ks", ".bks"};
    private static final String MIME = "application/octet-stream";

    private KeystoreStore() { }

    /** 界面展示用目录。 */
    public static String displayDir() {
        return "下载/Download/" + SUBDIR;
    }

    /** 列出目录下可用的签名文件（按文件名排序）。 */
    public static List<String> list(Context c) {
        List<String> out = new ArrayList<>();
        // 用户授权过文件夹时，直接按文件夹内容列（能看到别的应用放的签名）
        Uri tree = treeUri(c);
        if (tree != null) {
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree,
                    DocumentsContract.getTreeDocumentId(tree));
            String[] cols = {DocumentsContract.Document.COLUMN_DISPLAY_NAME};
            try (Cursor cur = c.getContentResolver().query(children, cols, null, null, null)) {
                if (cur != null) while (cur.moveToNext()) addName(out, cur.getString(0));
            } catch (Exception ignored) {
                // 授权失效时退回媒体库
            }
        }
        if (Build.VERSION.SDK_INT >= 29) {
            String[] cols = {MediaStore.Downloads.DISPLAY_NAME};
            String sel = MediaStore.Downloads.RELATIVE_PATH + " LIKE ?";
            String[] args = {Environment.DIRECTORY_DOWNLOADS + "/" + SUBDIR + "%"};
            try (Cursor cur = c.getContentResolver().query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, cols, sel, args, null)) {
                if (cur != null) while (cur.moveToNext()) addName(out, cur.getString(0));
            } catch (Exception ignored) {
                // 查询失败时只看兜底目录
            }
        }
        File dir = legacyDir(c);
        File[] files = dir.listFiles();
        if (files != null) for (File f : files) addName(out, f.getName());
        Collections.sort(out);
        return out;
    }

    private static void addName(List<String> out, String name) {
        if (name == null) return;
        String lower = name.toLowerCase(Locale.US);
        for (String ext : EXTS) {
            if (lower.endsWith(ext)) {
                if (!out.contains(name)) out.add(name);
                return;
            }
        }
    }

    /** 读取签名文件内容。 */
    public static byte[] read(Context c, String name) throws IOException {
        Uri uri = treeChild(c, name);
        if (uri == null) uri = mediaUri(c, name);
        if (uri != null) {
            try (InputStream in = c.getContentResolver().openInputStream(uri)) {
                if (in == null) throw new IOException("无法读取 " + name);
                return readAll(in);
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException("无法读取 " + name + "：" + e.getMessage());
            }
        }
        File f = new File(legacyDir(c), name);
        if (!f.isFile()) throw new IOException("签名文件不存在：" + name);
        try (FileInputStream in = new FileInputStream(f)) {
            return readAll(in);
        }
    }

    /** 写入签名文件，返回实际文件名（同名直接覆盖，避免被系统改名成 xxx(1).jks）。 */
    public static String save(Context c, String name, byte[] data) throws IOException {
        // 有文件夹授权时直接写该文件夹：同名原位覆盖，不动文件名
        Uri tree = treeUri(c);
        if (tree != null) {
            try {
                Uri doc = treeChild(c, name);
                if (doc == null) {
                    Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree,
                            DocumentsContract.getTreeDocumentId(tree));
                    doc = DocumentsContract.createDocument(c.getContentResolver(), parent, MIME, name);
                }
                if (doc == null) throw new IOException("无法写入 " + displayDir());
                try (OutputStream out = c.getContentResolver().openOutputStream(doc, "wt")) {
                    if (out == null) throw new IOException("无法写入 " + displayDir());
                    out.write(data);
                }
                return name;
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException("无法写入 " + displayDir() + "：" + e.getMessage());
            }
        }
        if (Build.VERSION.SDK_INT >= 29) {
            // 覆盖前先删掉同名旧文件
            if (mediaUri(c, name) != null) delete(c, name);
            ContentValues v = new ContentValues();
            v.put(MediaStore.Downloads.DISPLAY_NAME, name);
            v.put(MediaStore.Downloads.MIME_TYPE, MIME);
            v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + SUBDIR);
            Uri uri = c.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (uri == null) throw new IOException("无法写入 " + displayDir());
            try (OutputStream out = c.getContentResolver().openOutputStream(uri)) {
                if (out == null) throw new IOException("无法写入 " + displayDir());
                out.write(data);
            } catch (IOException e) {
                c.getContentResolver().delete(uri, null, null);
                throw e;
            }
            String actual = name;
            try (Cursor cur = c.getContentResolver().query(
                    uri, new String[]{MediaStore.Downloads.DISPLAY_NAME}, null, null, null)) {
                if (cur != null && cur.moveToFirst()) actual = cur.getString(0);
            } catch (Exception ignored) {
                // 查不到就按原名处理
            }
            return actual;
        }
        File dir = legacyDir(c);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("无法创建 " + dir);
        File f = new File(dir, name);
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(data);
        }
        return name;
    }

    /** 删除签名文件。 */
    public static void delete(Context c, String name) throws IOException {
        Uri doc = treeChild(c, name);
        if (doc != null) {
            try {
                DocumentsContract.deleteDocument(c.getContentResolver(), doc);
                return;
            } catch (Exception e) {
                throw new IOException("删除失败：" + e.getMessage());
            }
        }
        Uri uri = mediaUri(c, name);
        if (uri != null) {
            c.getContentResolver().delete(uri, null, null);
            return;
        }
        File f = new File(legacyDir(c), name);
        if (f.isFile() && !f.delete()) throw new IOException("删除失败：" + f);
    }

    /** 目录里是否已经有同名签名文件（导入/新建时用来提示覆盖）。 */
    public static boolean exists(Context c, String name) {
        if (treeChild(c, name) != null) return true;
        if (mediaUri(c, name) != null) return true;
        return new File(legacyDir(c), name).isFile();
    }

    /** 签名文件当前状态：已验证可用 / 未验证（缺口令或读不到）。 */
    public static final int STATUS_VERIFIED = 0;
    public static final int STATUS_NEED_PASSWORD = 1;
    public static final int STATUS_UNREADABLE = 2;

    /**
     * 校验一个签名文件现在是否真的可用：
     * 能读取 + 存过别名口令 + 能用它们解出私钥。密码或文件变动后会自动回到未验证。
     */
    public static int status(Context c, String name) {
        byte[] data;
        try {
            data = read(c, name);
        } catch (Exception e) {
            return STATUS_UNREADABLE;
        }
        Meta m = meta(c, name);
        if (m == null) return STATUS_NEED_PASSWORD;
        try {
            ApkSignerV2.fromBytes(data, m.storePass.toCharArray(), m.alias,
                    m.keyPass.toCharArray());
            return STATUS_VERIFIED;
        } catch (Exception e) {
            return STATUS_NEED_PASSWORD;
        }
    }

    /** 生成新签名并保存为标准 JKS，返回实际文件名。口令与别名都记在私有偏好里。 */
    public static String create(Context c, String fileName, String alias, String storePass,
                                String keyPass, int validYears, String commonName,
                                String organizationUnit, String organization, String locality,
                                String state, String country) throws Exception {
        java.security.KeyPair pair = SelfSignedKey.generateKeyPair(2048);
        java.security.cert.X509Certificate cert = SelfSignedKey.createSelfSigned(pair,
                commonName == null || commonName.trim().isEmpty() ? alias : commonName.trim(),
                validYears, organizationUnit, organization, locality, state, country);
        byte[] data = com.microui.toolchain.JksKeyStore.write(alias, pair.getPrivate(), cert,
                storePass.toCharArray(), keyPass.toCharArray());
        String actual = save(c, fileName, data);
        saveMeta(c, actual, alias, storePass, keyPass);
        return actual;
    }

    /** 加载项目签名：未配置返回 null，配置了但不可用抛异常。 */
    public static ApkSignerV2.KeyEntry load(Context c, String name) throws Exception {
        Meta m = meta(c, name);
        if (m == null) throw new IOException("签名密码未保存，请重新设置");
        return ApkSignerV2.fromBytes(read(c, name), m.storePass.toCharArray(), m.alias,
                m.keyPass.toCharArray());
    }

    /** 校验一份签名文件并读出别名（alias 为空时自动取第一个）。 */
    public static ApkSignerV2.KeyEntry verify(byte[] data, String alias, String storePass,
                                              String keyPass) throws Exception {
        return ApkSignerV2.fromBytes(data, storePass.toCharArray(),
                alias == null || alias.trim().isEmpty() ? null : alias.trim(),
                (keyPass == null || keyPass.isEmpty() ? storePass : keyPass).toCharArray());
    }

    /** 别名与口令（仅存应用私有偏好）。 */
    public static final class Meta {
        public final String alias;
        public final String storePass;
        public final String keyPass;

        Meta(String alias, String storePass, String keyPass) {
            this.alias = alias;
            this.storePass = storePass;
            this.keyPass = keyPass;
        }
    }

    public static void saveMeta(Context c, String name, String alias, String storePass, String keyPass) {
        try {
            JSONObject o = new JSONObject();
            o.put("alias", alias);
            o.put("storePass", storePass);
            o.put("keyPass", keyPass);
            prefs(c).edit().putString(name, o.toString()).apply();
        } catch (Exception ignored) {
            // 极端情况下写不进去，下次会重新提示输入密码
        }
    }

    public static Meta meta(Context c, String name) {
        String raw = prefs(c).getString(name, null);
        if (raw == null) return null;
        try {
            JSONObject o = new JSONObject(raw);
            return new Meta(o.optString("alias", ""), o.optString("storePass", ""),
                    o.optString("keyPass", ""));
        } catch (Exception e) {
            return null;
        }
    }

    public static void forgetMeta(Context c, String name) {
        prefs(c).edit().remove(name).apply();
    }

    // ------------------------------------------------------- 项目配置

    /** 项目 config.json 里记录的签名文件名；没设置返回 null。 */
    public static String projectKeystore(File projectDir) {
        JSONObject o = config(projectDir);
        String name = o == null ? "" : o.optString("signKeystore", "").trim();
        return name.isEmpty() ? null : name;
    }

    /** 写入/清除项目的签名文件名（null 表示恢复内置调试签名）。 */
    public static void setProjectKeystore(File projectDir, String name) throws IOException {
        JSONObject o = config(projectDir);
        if (o == null) o = new JSONObject();
        try {
            if (name == null || name.isEmpty()) o.remove("signKeystore");
            else o.put("signKeystore", name);
        } catch (Exception e) {
            throw new IOException("写入项目配置失败：" + e.getMessage());
        }
        File target = new File(projectDir, "config.json");
        File old = new File(projectDir, "microui.json");
        try (FileOutputStream out = new FileOutputStream(target)) {
            out.write(o.toString(2).getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IOException("写入项目配置失败：" + e.getMessage());
        }
        if (old.isFile()) old.delete();
    }

    private static JSONObject config(File projectDir) {
        File f = new File(projectDir, "config.json");
        if (!f.isFile()) f = new File(projectDir, "microui.json");
        if (!f.isFile()) return null;
        try {
            return new JSONObject(new String(Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------- 文件位置

    private static final String PREFS_UI = "signing_ui";
    private static final String KEY_TREE = "tree_uri";

    /** 用户授权过的 keystore 文件夹（SAF），用于读取/列出其他应用放进来的签名。 */
    public static Uri treeUri(Context c) {
        String raw = c.getSharedPreferences(PREFS_UI, Context.MODE_PRIVATE)
                .getString(KEY_TREE, null);
        if (raw == null || raw.isEmpty()) return null;
        try {
            return Uri.parse(raw);
        } catch (Exception e) {
            return null;
        }
    }

    public static void setTreeUri(Context c, Uri uri) {
        c.getSharedPreferences(PREFS_UI, Context.MODE_PRIVATE).edit()
                .putString(KEY_TREE, uri == null ? null : uri.toString()).apply();
    }

    /** 在已授权的文件夹里按文件名找文档，找不到返回 null。 */
    private static Uri treeChild(Context c, String name) {
        Uri tree = treeUri(c);
        if (tree == null) return null;
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree,
                DocumentsContract.getTreeDocumentId(tree));
        String[] cols = {DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME};
        try (Cursor cur = c.getContentResolver().query(children, cols, null, null, null)) {
            if (cur != null) while (cur.moveToNext()) {
                if (name.equals(cur.getString(1))) {
                    return DocumentsContract.buildDocumentUriUsingTree(tree, cur.getString(0));
                }
            }
        } catch (Exception ignored) {
            // 授权失效按找不到处理
        }
        return null;
    }

    private static Uri mediaUri(Context c, String name) {
        if (Build.VERSION.SDK_INT < 29) return null;
        String sel = MediaStore.Downloads.DISPLAY_NAME + "=? AND "
                + MediaStore.Downloads.RELATIVE_PATH + " LIKE ?";
        String[] args = {name, Environment.DIRECTORY_DOWNLOADS + "/" + SUBDIR + "%"};
        try (Cursor cur = c.getContentResolver().query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Downloads._ID}, sel, args, null)) {
            if (cur != null && cur.moveToFirst()) {
                return ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        cur.getLong(0));
            }
        } catch (Exception ignored) {
            // 查不到按文件不存在处理
        }
        return null;
    }

    /** Android 9 及以下的兜底目录（应用外部下载目录，无需存储权限）。 */
    private static File legacyDir(Context c) {
        File base = c.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        return new File(base, SUBDIR);
    }

    private static android.content.SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }
}
