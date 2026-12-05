package com.microui.zigeditor;

import android.content.Context;
import android.net.Uri;
import android.os.Environment;

import com.microui.toolchain.ApkSignerV2;
import com.microui.toolchain.SelfSignedKey;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 项目签名密钥管理。
 * <p>
 * 签名文件统一放在应用私有目录 {@code files/microui/keys}（与 pkgs/ 同级），
 * 由应用自己读写，不再直接管理外部下载目录；只有在导入/导出时才通过系统文件
 * 选择器访问原来的外部目录 {@code 下载/Download/keystore}（作为默认位置）。
 * <p>
 * 别名与口令仍然只存在应用私有偏好（signing_meta）里，不写进项目，
 * 避免项目备份/分享时把密码带出去。
 */
public final class KeystoreStore {

    /** 内部签名目录名（files/microui/ 下，与 pkgs 同级）。 */
    public static final String DIR = "keys";
    /** 导入/导出默认使用的外部目录名（系统下载目录下）。 */
    public static final String EXTERNAL_DIR = "keystore";

    private static final String PREFS = "signing_meta";
    private static final String[] EXTS = {".p12", ".pfx", ".jks", ".ks", ".bks"};

    private KeystoreStore() { }

    /** 内部签名目录（展示用）。 */
    public static String displayDir() {
        return DIR;
    }

    /** 导入/导出的默认外部目录（展示用）。 */
    public static String externalDirLabel() {
        return "下载/Download/" + EXTERNAL_DIR;
    }

    /** 文件选择器的默认位置：下载/Download/keystore。 */
    public static Uri externalDirUri() {
        return Uri.parse("content://com.android.externalstorage.documents/document/"
                + "primary%3A" + Environment.DIRECTORY_DOWNLOADS + "%2F" + EXTERNAL_DIR);
    }

    private static File dir(Context c) {
        File d = new File(new File(c.getFilesDir(), "microui"), DIR);
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }

    /** 列出内部 keys/ 下的签名文件（按文件名排序）。 */
    public static List<String> list(Context c) {
        List<String> out = new ArrayList<>();
        File[] files = dir(c).listFiles();
        if (files != null) for (File f : files) if (f.isFile()) addName(out, f.getName());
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

    /** 读取内部签名文件内容。 */
    public static byte[] read(Context c, String name) throws IOException {
        File f = new File(dir(c), name);
        if (!f.isFile()) throw new IOException("签名文件不存在：" + name);
        try (InputStream in = new FileInputStream(f)) {
            return readAll(in);
        }
    }

    /** 写入内部签名文件（同名直接覆盖）。 */
    public static String save(Context c, String name, byte[] data) throws IOException {
        File f = new File(dir(c), name);
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(data);
        }
        return name;
    }

    /** 删除内部签名文件。 */
    public static void delete(Context c, String name) throws IOException {
        File f = new File(dir(c), name);
        if (f.isFile() && !f.delete()) throw new IOException("删除失败：" + f);
    }

    /** 内部目录里是否已经有同名签名文件（导入/新建时用来提示覆盖）。 */
    public static boolean exists(Context c, String name) {
        return new File(dir(c), name).isFile();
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

    /** 生成新签名并保存为标准 JKS 到 keys/，返回文件名。口令与别名都记在私有偏好里。 */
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
        save(c, fileName, data);
        saveMeta(c, fileName, alias, storePass, keyPass);
        return fileName;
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
