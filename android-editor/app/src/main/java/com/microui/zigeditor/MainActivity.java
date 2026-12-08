package com.microui.zigeditor;

import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.InputType;
import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.animation.DecelerateInterpolator;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * 项目列表页：列出应用私有目录 files/zig 下的项目文件夹，点击进入编辑器。
 * 新建入口只负责建项目文件夹（并放一份 main.zig 模板），文件级的新建在编辑器侧滑栏里。
 */
public class MainActivity extends ThemedActivity {

    private static final String TAG = "MainActivity";

    /** 新项目自带的 starter 文件（模板复制失败时的兜底）。 */
    private static final String SAMPLE_CODE = "const std = @import(\"std\");\n"
            + "\n"
            + "// 中文注释：UTF-8 保存测试\n"
            + "pub fn main() !void {\n"
            + "    std.debug.print(\"Hello, Zig!\\n\", .{});\n"
            + "}\n";

    /** 项目配置文件（旧项目仍可能叫 microui.json，读取时兼容） */
    private static final String CONFIG_NAME = "config.json";
    private static final String CONFIG_OLD = "microui.json";
    /** 新项目默认图标（APK 内置，位于 assets/bundled/default_icon.png） */
    private static final String DEFAULT_ICON_ASSET = "bundled/default_icon.png";
    private static final String DEFAULT_ICON_FILE = "icon.png";
    private static final int REQ_ICON = 9001;
    private static final int REQ_NEW_ICON = 9002;
    private static final int REQ_IMPORT_PROJECT = 9003;
    private static final int REQ_IMPORT_KEYSTORE = 9004;
    private static final int REQ_EXPORT_KEYSTORE = 9005;
    /** 备份 zip 在系统下载目录下的子目录 */
    private static final String BACKUP_SUBDIR = "backups";
    /** 项目最后操作时间在 config.json 的 lastOpen 字段里存成可读格式。 */
    private static final String OP_TIME_FMT = "yyyy-MM-dd HH:mm:ss";

    private File projectsRoot;
    private ProjectAdapter adapter;
    private ListView list;
    private TextView projStatus;
    /** 下拉刷新的居中转圈：刷新期间显示，至少停留 600ms。 */
    private ProgressBar projLoading;
    private long loadingSince;
    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    /** 下拉手势状态（与包管理页一致：只有松手且仍过阈值才刷新）。 */
    private float pullStartY = -1;
    private boolean pullActive;
    private boolean pullArmed;
    private final List<File> projects = new ArrayList<>();
    /** 项目最后操作时间（config.json 的 lastOpen，存可读时间），refresh() 时算一次用于排序与展示。 */
    private final java.util.Map<String, Long> lastOpens = new java.util.HashMap<>();
    /** 列表展示用的派生数据，refresh() 时统一算一次，避免 getView 里反复读盘。 */
    private final java.util.Map<String, String> kindLabels = new java.util.HashMap<>();
    private final java.util.Map<String, Long> sizes = new java.util.HashMap<>();
    private final java.util.Map<String, Bitmap> icons = new java.util.HashMap<>();
    /** 后台刷新的代号：只应用最新一次结果，避免快速刷新时旧结果覆盖新数据。 */
    private int refreshGeneration;
    /** 内置默认图标解码一次复用（列表占位 + 新建对话框预览）。 */
    private Bitmap defaultIcon;
    /** 正在等待系统图片选择结果的项目的目录 */
    private File pendingIconDir;
    /** 正在等待「导入签名」文件选择结果的项目的目录 */
    private File pendingSignProject;
    /** 正在等待「导出签名」目标位置的签名文件名 */
    private String pendingExportName;
    /** 新建项目对话框里已选中的图标（为空表示用内置默认图标） */
    private Uri pendingNewIconUri;
    /** 新建项目对话框里的图标预览 */
    private ImageView newIconPreview;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        projectsRoot = new File(getFilesDir(), "zig");
        if (!projectsRoot.exists() && !projectsRoot.mkdirs()) {
            Toast.makeText(this, "无法创建目录：" + projectsRoot, Toast.LENGTH_LONG).show();
        }

        list = findViewById(R.id.file_list);
        projStatus = findViewById(R.id.proj_status);
        projLoading = findViewById(R.id.proj_loading);
        adapter = new ProjectAdapter();
        list.setAdapter(adapter);
        list.setOnTouchListener(pullToRefresh);
        list.setOnItemClickListener((parent, view, position, id) -> openProject(projects.get(position)));
        // 长按项目：编辑项目信息 / 删除项目
        list.setOnItemLongClickListener((parent, view, position, id) -> {
            showProjectMenu(projects.get(position));
            return true;
        });

        findViewById(R.id.new_project).setOnClickListener(v -> showNewProjectDialog());
        // 右上角导入：从 zip 备份恢复项目
        findViewById(R.id.import_project).setOnClickListener(v -> pickProjectArchive());
        // 右上角扳手：进入包管理（Ubuntu 运行时 / Zig 工具链）
        findViewById(R.id.open_packages).setOnClickListener(v -> startActivity(
                new Intent(this, com.microui.zigeditor.terminal.PackagesActivity.class)));

        maybePromptToolchain();
    }

    /** 静态标记：每次冷启动只引导一次。 */
    private static boolean toolchainPromptShown;

    /** 首次进入且 Ubuntu/Zig 未就绪时，引导先去「包管理」装环境，避免建完项目才发现编译不了。 */
    private void maybePromptToolchain() {
        if (toolchainPromptShown) return;
        toolchainPromptShown = true;
        if (com.microui.toolchain.ProotRunner.ready(this)) return;
        new AlertDialog.Builder(this)
                .setTitle("先安装编译环境")
                .setMessage("编译和运行需要 Ubuntu 运行时 + zvm（可在「包管理」在线下载）。\n\n建议先安装，再开始新建项目。")
                .setPositiveButton("去安装", (d, w) -> startActivity(new Intent(this,
                        com.microui.zigeditor.terminal.PackagesActivity.class)))
                .setNegativeButton("稍后", null)
                .show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    /** 下拉刷新：列表在顶部时向下拖过阈值，松手才刷新（与包管理页同一套规则）。 */
    private final View.OnTouchListener pullToRefresh = (v, e) -> {
        switch (e.getActionMasked()) {
            case android.view.MotionEvent.ACTION_DOWN:
                pullStartY = atListTop() ? e.getY() : -1;
                pullArmed = false;
                pullActive = false;
                break;
            case android.view.MotionEvent.ACTION_MOVE: {
                if (pullStartY < 0) break;
                float dy = e.getY() - pullStartY;
                if (dy < 0) {
                    // 手指回拉：本次下拉作废，交还列表滚动
                    resetPull();
                    break;
                }
                if (!pullActive && dy < dp(20)) break;
                pullActive = true;
                pullArmed = dy >= dp(72);
                projStatus.setText(pullArmed ? "松开刷新" : "下拉刷新");
                projStatus.setVisibility(View.VISIBLE);
                break;
            }
            case android.view.MotionEvent.ACTION_UP: {
                // 只有真正松手、且松手时仍超过阈值才刷新
                boolean reload = pullStartY >= 0 && (e.getY() - pullStartY) >= dp(72);
                resetPull();
                if (reload) refreshWithSpinner();
                break;
            }
            case android.view.MotionEvent.ACTION_CANCEL:
                // 手势被系统取消（未真正松手）：只复位，不刷新
                resetPull();
                break;
            default:
                break;
        }
        return false;
    };

    private boolean atListTop() {
        return list.getFirstVisiblePosition() == 0
                && (list.getChildCount() == 0 || list.getChildAt(0).getTop() >= 0);
    }

    private void resetPull() {
        pullActive = false;
        pullArmed = false;
        pullStartY = -1;
        projStatus.setVisibility(View.GONE);
    }

    /** 下拉松手后刷新：显示居中转圈，刷新完成且至少停留 600ms 再收起。 */
    private void refreshWithSpinner() {
        loadingSince = System.currentTimeMillis();
        projLoading.setVisibility(View.VISIBLE);
        ui.postDelayed(() -> refresh(() -> {
            final long since = loadingSince;
            long delay = Math.max(0, 600 - (System.currentTimeMillis() - since));
            ui.postDelayed(() -> {
                if (loadingSince == since) projLoading.setVisibility(View.GONE);
            }, delay);
        }), 250);
    }

    private void writeSample(File target) {
        if (target.exists()) return;
        try (FileOutputStream out = new FileOutputStream(target)) {
            out.write(SAMPLE_CODE.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            Toast.makeText(this, "初始化示例文件失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /** 列表数据快照：读盘、体积、缩略图全在后台算好，UI 线程只做一次替换。 */
    private static final class ProjectSnapshot {
        final List<File> projects = new ArrayList<>();
        final java.util.Map<String, Long> lastOpens = new java.util.HashMap<>();
        final java.util.Map<String, String> kindLabels = new java.util.HashMap<>();
        final java.util.Map<String, Long> sizes = new java.util.HashMap<>();
        final java.util.Map<String, Bitmap> icons = new java.util.HashMap<>();
    }

    private void refresh() {
        refresh(null);
    }

    /**
     * 重新扫描项目列表。目录遍历、读 config、算体积、解缩略图全部放到后台线程，
     * 避免构建过的项目（.zig-cache 里上万个小文件）在 onResume 时卡住主线程。
     * after 在数据替换回列表后执行（下拉刷新用它收起转圈）。
     */
    private void refresh(Runnable after) {
        final int generation = ++refreshGeneration;
        final File root = projectsRoot;
        new Thread(() -> {
            ProjectSnapshot snap = new ProjectSnapshot();
            File[] dirs = root.listFiles(File::isDirectory);
            if (dirs != null) {
                snap.projects.addAll(Arrays.asList(dirs));
                for (File d : snap.projects) {
                    // 每个项目的 config 只读一次，排序、类型、缩略图都复用这份结果
                    String[] meta = readMeta(d);
                    snap.lastOpens.put(d.getName(), lastOpenedAt(d, meta));
                    snap.kindLabels.put(d.getName(), kindLabel(meta[3]));
                    snap.sizes.put(d.getName(), dirSize(d));
                    snap.icons.put(iconKey(d), loadProjectIcon(d, 96));
                }
                // 最近操作的项目排在前面；时间相同按名称排，保证顺序稳定
                snap.projects.sort((a, b) -> {
                    int c = Long.compare(snap.lastOpens.get(b.getName()),
                            snap.lastOpens.get(a.getName()));
                    return c != 0 ? c : a.getName().compareToIgnoreCase(b.getName());
                });
            }
            runOnUiThread(() -> {
                if (generation == refreshGeneration && !isFinishing() && !isDestroyed()) {
                    projects.clear();
                    projects.addAll(snap.projects);
                    lastOpens.clear();
                    lastOpens.putAll(snap.lastOpens);
                    kindLabels.clear();
                    kindLabels.putAll(snap.kindLabels);
                    sizes.clear();
                    sizes.putAll(snap.sizes);
                    icons.clear();
                    icons.putAll(snap.icons);
                    adapter.notifyDataSetChanged();
                }
                if (after != null) after.run();
            });
        }, "project-refresh").start();
    }

    /** 项目最后操作时间：优先 config.json 的 lastOpen，旧记录/缺失时退回文件修改时间。 */
    private long lastOpenedAt(File dir, String[] meta) {
        String v = meta[6];
        if (v != null && !v.isEmpty()) {
            try {
                // 旧版本存的是毫秒时间戳，新版本存 "yyyy-MM-dd HH:mm:ss"
                if (v.matches("\\d+")) return Long.parseLong(v);
                Date t = new SimpleDateFormat(OP_TIME_FMT, Locale.US).parse(v);
                if (t != null) return t.getTime();
            } catch (Exception ignored) { }
        }
        File cfg = new File(dir, CONFIG_NAME);
        if (!cfg.isFile()) cfg = new File(dir, CONFIG_OLD);
        return (cfg.isFile() ? cfg : dir).lastModified();
    }

    /** 记录项目最后操作时间（写进 config.json），项目列表按它倒序排列。 */
    private void touchProject(File dir) {
        try {
            File f = new File(dir, CONFIG_NAME);
            if (!f.isFile()) f = new File(dir, CONFIG_OLD);
            org.json.JSONObject o = new org.json.JSONObject();
            if (f.isFile()) {
                o = new org.json.JSONObject(new String(
                        java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            }
            o.put("lastOpen", new SimpleDateFormat(OP_TIME_FMT, Locale.US).format(new Date()));
            o.remove("lastOpenedAt"); // 清掉旧字段名
            // 原子写：避免写一半被杀进程，留下截断的 config.json 导致项目配置丢失
            writeConfigAtomic(dir, o);
        } catch (Exception e) {
            Log.w(TAG, "记录项目最后操作时间失败：" + dir, e);
        }
    }

    /** 最后操作时间文案：刚刚 / N 分钟前 / 今天 HH:mm / 昨天 HH:mm / M月d日 HH:mm / yyyy-MM-dd。 */
    private static String fmtLastOpened(long t) {
        if (t <= 0) return "";
        long diff = System.currentTimeMillis() - t;
        if (diff < 60_000) return "刚刚";
        if (diff < 3_600_000) return (diff / 60_000) + " 分钟前";
        SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.US);
        java.util.Calendar today = java.util.Calendar.getInstance();
        java.util.Calendar at = java.util.Calendar.getInstance();
        at.setTimeInMillis(t);
        if (today.get(java.util.Calendar.YEAR) == at.get(java.util.Calendar.YEAR)
                && today.get(java.util.Calendar.DAY_OF_YEAR) == at.get(java.util.Calendar.DAY_OF_YEAR)) {
            return "今天 " + hm.format(new Date(t));
        }
        today.add(java.util.Calendar.DAY_OF_YEAR, -1);
        if (today.get(java.util.Calendar.YEAR) == at.get(java.util.Calendar.YEAR)
                && today.get(java.util.Calendar.DAY_OF_YEAR) == at.get(java.util.Calendar.DAY_OF_YEAR)) {
            return "昨天 " + hm.format(new Date(t));
        }
        if (today.get(java.util.Calendar.YEAR) == at.get(java.util.Calendar.YEAR))
            return new SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(new Date(t));
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(t));
    }

    /** 项目列表：图标 + 名称 + 大小；点图标可直接换图标，点整行进编辑器。 */
    private final class ProjectAdapter extends android.widget.BaseAdapter {
        @Override public int getCount() { return projects.size(); }
        @Override public Object getItem(int position) { return projects.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View convertView, ViewGroup parent) {
            File dir = projects.get(position);
            RowHolder h;
            LinearLayout row;
            if (convertView instanceof LinearLayout && convertView.getTag() instanceof RowHolder) {
                row = (LinearLayout) convertView;
                h = (RowHolder) row.getTag();
            } else {
                row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBackgroundResource(R.drawable.m3_card);
                row.setPadding(dp(16), dp(12), dp(16), dp(12));

                h = new RowHolder();
                h.icon = new ImageView(MainActivity.this);
                int side = dp(44);
                h.icon.setLayoutParams(new LinearLayout.LayoutParams(side, side));
                h.icon.setScaleType(ImageView.ScaleType.CENTER_CROP);
                h.icon.setContentDescription("更换应用图标");
                row.addView(h.icon);

                LinearLayout texts = new LinearLayout(MainActivity.this);
                texts.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                        LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                lp.leftMargin = dp(12);
                texts.setLayoutParams(lp);

                h.name = new TextView(MainActivity.this);
                h.name.setTextSize(16);
                h.name.setTextColor(ThemeSettings.color(MainActivity.this, R.attr.palette_on_surface));
                h.size = new TextView(MainActivity.this);
                h.size.setTextSize(12);
                h.size.setTextColor(ThemeSettings.color(MainActivity.this, R.attr.palette_on_surface_variant));
                texts.addView(h.name);
                texts.addView(h.size);
                row.addView(texts);
                row.setTag(h);
            }

            h.name.setText(dir.getName());
            String kind = kindLabels.get(dir.getName());
            Long bytes = sizes.get(dir.getName());
            Long opAt = lastOpens.get(dir.getName());
            h.size.setText((kind == null ? "游戏" : kind) + " · "
                    + fmtSize(bytes == null ? 0 : bytes)
                    + (opAt == null ? "" : " · " + fmtLastOpened(opAt)));
            Bitmap bmp = iconFor(dir);
            if (bmp != null) h.icon.setImageBitmap(bmp);
            else h.icon.setImageResource(android.R.drawable.sym_def_app_icon);
            h.icon.setOnClickListener(v -> pickProjectIcon(dir));
            return row;
        }
    }

    private static final class RowHolder {
        ImageView icon;
        TextView name;
        TextView size;
    }

    /** 列表缩略图：缓存 key 带 icon.png 的修改时间，换图后自动失效。 */
    private Bitmap iconFor(File dir) {
        String key = iconKey(dir);
        if (icons.containsKey(key)) return icons.get(key);
        Bitmap bmp = loadProjectIcon(dir, 96);
        icons.put(key, bmp);
        return bmp;
    }

    /** 缩略图缓存 key：项目名 + icon.png 修改时间（没有图标文件时记为 0）。 */
    private static String iconKey(File dir) {
        File icon = new File(dir, DEFAULT_ICON_FILE);
        return dir.getName() + "|" + (icon.isFile() ? icon.lastModified() : 0L);
    }

    /** 读项目图标做列表缩略图；没有 icon.png 时用内置默认图标。 */
    private Bitmap loadProjectIcon(File dir, int maxPx) {
        File f = new File(dir, DEFAULT_ICON_FILE);
        if (f.isFile()) {
            try {
                Bitmap bmp = decodeFileSample(f.getAbsolutePath(), maxPx);
                if (bmp != null) return bmp;
            } catch (Exception ignored) {
            }
        }
        return loadDefaultIconBitmap();
    }

    /** 按最大边采样解码，避免大图占内存。 */
    private static Bitmap decodeFileSample(String path, int maxPx) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, o);
        int sample = 1;
        while (o.outWidth / sample > maxPx * 2 && o.outHeight / sample > maxPx * 2) sample *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = sample;
        return BitmapFactory.decodeFile(path, o2);
    }

    private Bitmap decodeUriSample(Uri uri, int maxPx) {
        try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(in, null, o);
            int sample = 1;
            while (o.outWidth / sample > maxPx * 2 && o.outHeight / sample > maxPx * 2) sample *= 2;
            try (java.io.InputStream in2 = getContentResolver().openInputStream(uri)) {
                BitmapFactory.Options o2 = new BitmapFactory.Options();
                o2.inSampleSize = sample;
                return BitmapFactory.decodeStream(in2, null, o2);
            }
        } catch (Exception e) {
            return null;
        }
    }

    /** 新建对话框里换图标：选完只更新预览，点“创建”时才真正复制进项目。 */
    private void pickNewProjectIcon() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("image/*");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        try {
            startActivityForResult(Intent.createChooser(i, "选择应用图标"), REQ_NEW_ICON);
        } catch (Exception e) {
            Toast.makeText(this, "无法打开图片选择器：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /** 把新建对话框里选中的图片复制成项目 icon.png；没选过返回 false（改用默认图标）。 */
    private boolean copyChosenIcon(File dir) {
        Uri u = pendingNewIconUri;
        if (u == null) return false;
        try (java.io.InputStream in = getContentResolver().openInputStream(u);
             FileOutputStream out = new FileOutputStream(new File(dir, DEFAULT_ICON_FILE))) {
            if (in == null) return false;
            byte[] buf = new byte[65536];
            int k;
            while ((k = in.read(buf)) > 0) out.write(buf, 0, k);
            return true;
        } catch (Exception e) {
            Toast.makeText(this, "复制图标失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
            return false;
        }
    }

    /** 内置默认图标：解码一次后缓存（列表占位与新建对话框预览共用）。 */
    private Bitmap loadDefaultIconBitmap() {
        if (defaultIcon != null) return defaultIcon;
        try (java.io.InputStream in = getAssets().open(DEFAULT_ICON_ASSET)) {
            defaultIcon = BitmapFactory.decodeStream(in);
            return defaultIcon;
        } catch (IOException e) {
            return null;
        }
    }

    /** 项目文件夹体积（递归）；跳过构建缓存目录，避免上万个小文件拖慢统计。 */
    private static long dirSize(File dir) {
        File[] all = dir.listFiles();
        if (all == null) return 0;
        long n = 0;
        for (File f : all) {
            if (f.isDirectory()) {
                String name = f.getName();
                if (".zig-cache".equals(name) || "zig-out".equals(name)) continue;
                n += dirSize(f);
            } else {
                n += f.length();
            }
        }
        return n;
    }

    private static String fmtSize(long b) {
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return String.format(java.util.Locale.US, "%.1f KB", b / 1024.0);
        return String.format(java.util.Locale.US, "%.1f MB", b / (1024.0 * 1024.0));
    }

    private void openProject(File dir) {
        touchProject(dir); // 记录最后操作时间，返回列表时会按它重新排序
        Intent intent = new Intent(this, EditorActivity.class);
        // 打开项目时按 config.json 的 zigVersion 自动切换工具链
        com.microui.toolchain.ProotRunner.useZigForProject(this, dir);
        intent.putExtra(EditorActivity.EXTRA_PROJECT_DIR, dir.getAbsolutePath());
        startActivity(intent);
    }

    /** 新建项目对话框；连点时用它挡住重复弹出。 */
    private AlertDialog newProjectDialog;

    private void showNewProjectDialog() {
        if (newProjectDialog != null && newProjectDialog.isShowing()) return;
        String rnd = random4();
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        box.setPadding(pad, pad, pad, 0);

        EditText name = addField(box, "项目名", "demo" + rnd);
        EditText pkg = addField(box, "包名（如 com.example.app）", "com.zigeditor.demo" + rnd);
        EditText version = addField(box, "应用版本号（如 1.0.0）", "1.0");

        // 项目类型：两段分段控件。上一段选大类，下一段是该大类下的细分类型
        TextView kindCaption = new TextView(this);
        kindCaption.setText("项目类型");
        kindCaption.setTextSize(12);
        kindCaption.setPadding(0, dp(10), 0, 0);
        box.addView(kindCaption);

        final Segmented modeSeg = new Segmented(new String[]{"命令行", "可视化"}, 0);
        LinearLayout.LayoutParams modeLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        modeLp.topMargin = dp(6);
        box.addView(modeSeg.root, modeLp);

        // 只有「命令行 / 可视化」用分段控件，细分类型改为普通单选
        final RadioGroup cmdGroup = new RadioGroup(this);
        cmdGroup.setOrientation(RadioGroup.HORIZONTAL);
        RadioButton cmdDefaultRadio = new RadioButton(this);
        cmdDefaultRadio.setId(View.generateViewId());
        cmdDefaultRadio.setText("默认");
        cmdDefaultRadio.setChecked(true);
        RadioButton cmdMinimalRadio = new RadioButton(this);
        cmdMinimalRadio.setId(View.generateViewId());
        cmdMinimalRadio.setText("极简模板");
        cmdGroup.addView(cmdDefaultRadio);
        cmdGroup.addView(cmdMinimalRadio);

        final RadioGroup visGroup = new RadioGroup(this);
        visGroup.setOrientation(RadioGroup.HORIZONTAL);
        RadioButton viewRadio = new RadioButton(this);
        viewRadio.setId(View.generateViewId());
        viewRadio.setText("应用");
        viewRadio.setChecked(true);
        RadioButton gameRadio = new RadioButton(this);
        gameRadio.setId(View.generateViewId());
        gameRadio.setText("游戏");
        RadioButton consoleRadio = new RadioButton(this);
        consoleRadio.setId(View.generateViewId());
        consoleRadio.setText("终端UI");
        visGroup.addView(viewRadio);
        visGroup.addView(gameRadio);
        visGroup.addView(consoleRadio);
        visGroup.setVisibility(View.GONE);

        final TextView cmdCaption = sectionCaption("模板");
        final TextView visCaption = sectionCaption("类型");
        visCaption.setVisibility(View.GONE);
        box.addView(cmdCaption);
        LinearLayout.LayoutParams subLp1 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        subLp1.topMargin = dp(2);
        box.addView(cmdGroup, subLp1);
        box.addView(visCaption);
        LinearLayout.LayoutParams subLp2 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        subLp2.topMargin = dp(2);
        box.addView(visGroup, subLp2);

        // Zig 版本：未安装的置灰且不可选，点一下跳包管理安装
        TextView zigCaption = new TextView(this);
        zigCaption.setText("Zig 版本");
        zigCaption.setTextSize(12);
        zigCaption.setPadding(0, dp(10), 0, 0);
        box.addView(zigCaption);

        java.util.List<String> zigOptions =
                com.microui.toolchain.ProotRunner.availableZigVersions(this);
        java.util.List<String> zigInstalledList =
                com.microui.toolchain.ProotRunner.installedZigVersions(this);
        final java.util.Set<String> zigInstalled = new java.util.HashSet<>(zigInstalledList);
        RadioGroup zigGroup = new RadioGroup(this);
        zigGroup.setOrientation(RadioGroup.HORIZONTAL);
        java.util.Map<Integer, String> zigIdToVersion = new java.util.HashMap<>();
        final int[] lastInstalledId = {-1};
        // 「!」只对命令行项目提示，切到可视化时隐藏
        final TextView[] zigTip = {null};
        // 初始大类是「命令行」：优先 0.16（zig init 在 0.17.x 会崩），没有再选最新已下载
        final String newestInstalled = zigInstalledList.isEmpty() ? "" : zigInstalledList.get(0);
        String defaultZig = zigInstalled.contains("0.16.0") ? "0.16.0" : newestInstalled;
        for (String v : zigOptions) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setText(v);
            if (!zigInstalled.contains(v)) {
                rb.setTextColor(ThemeSettings.color(this, R.attr.palette_on_surface_variant));
                rb.setAlpha(0.55f);
            }
            zigGroup.addView(rb);
            // 0.17.x 部分手机上原生链路会失败，命令行项目显示「!」说明原因
            if (v.startsWith("0.17")) zigTip[0] = addZigTip(zigGroup);
            zigIdToVersion.put(rb.getId(), v);
            if (v.equals(defaultZig)) {
                rb.setChecked(true);
                lastInstalledId[0] = rb.getId();
            }
        }
        box.addView(zigGroup);
        zigGroup.setOnCheckedChangeListener((g, checkedId) -> {
            String v = zigIdToVersion.get(checkedId);
            if (v == null) return;
            if (!zigInstalled.contains(v)) {
                // 未安装版本不选中，直接去包管理下载
                g.check(lastInstalledId[0]);
                startActivity(new Intent(this,
                        com.microui.zigeditor.terminal.PackagesActivity.class));
            } else {
                lastInstalledId[0] = checkedId;
            }
        });
        final TextView kindHint = new TextView(this);
        kindHint.setTextSize(11);
        kindHint.setTextColor(ThemeSettings.color(this, R.attr.palette_on_surface_variant));
        kindHint.setPadding(0, dp(6), 0, 0);
        final Runnable updateKindHint = () -> {
            String text;
            if (modeSeg.selected == 0) {
                text = cmdGroup.getCheckedRadioButtonId() == cmdDefaultRadio.getId()
                        ? "使用zig工具链zig init命令创建项目"
                        : "易于学习的可编译运行的极简模板";
            } else if (visGroup.getCheckedRadioButtonId() == viewRadio.getId()) {
                text = "应用：原生 View 绘制，适合作品类 App";
            } else if (visGroup.getCheckedRadioButtonId() == gameRadio.getId()) {
                text = "游戏：SDL3 + 轻量游戏框架（绘制、触摸、每帧回调）";
            } else {
                text = "终端UI：只用 Zig 标准库，输出显示在 APK 的终端窗口里";
            }
            kindHint.setText(text);
        };
        box.addView(kindHint);
        updateKindHint.run();

        // 切换大类时显示对应的细分分组（标题 + 控件），并把 Zig 版本带回该类默认值
        modeSeg.setListener(index -> {
            boolean cmd = index == 0;
            cmdCaption.setVisibility(cmd ? View.VISIBLE : View.GONE);
            cmdGroup.setVisibility(cmd ? View.VISIBLE : View.GONE);
            visCaption.setVisibility(cmd ? View.GONE : View.VISIBLE);
            visGroup.setVisibility(cmd ? View.GONE : View.VISIBLE);
            if (zigTip[0] != null) {
                zigTip[0].setVisibility(cmd ? View.VISIBLE : View.GONE);
            }
            checkZigVersion(zigGroup, zigIdToVersion, index == 0
                    ? (zigInstalled.contains("0.16.0") ? "0.16.0" : newestInstalled)
                    : newestInstalled);
            updateKindHint.run();
        });
        cmdGroup.setOnCheckedChangeListener((g, id) -> updateKindHint.run());
        visGroup.setOnCheckedChangeListener((g, id) -> updateKindHint.run());

        // 应用图标：默认内置吉祥物，可在此换图，右侧实时预览
        LinearLayout iconRow = new LinearLayout(this);
        iconRow.setOrientation(LinearLayout.HORIZONTAL);
        iconRow.setGravity(Gravity.CENTER_VERTICAL);
        iconRow.setPadding(0, dp(6), 0, 0);
        newIconPreview = new ImageView(this);
        int iconSide = dp(56);
        newIconPreview.setLayoutParams(new LinearLayout.LayoutParams(iconSide, iconSide));
        newIconPreview.setScaleType(ImageView.ScaleType.CENTER_CROP);
        newIconPreview.setImageBitmap(loadDefaultIconBitmap());
        iconRow.addView(newIconPreview);
        Button pickIcon = new Button(this);
        LinearLayout.LayoutParams pickLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(40));
        pickLp.leftMargin = dp(12);
        pickIcon.setLayoutParams(pickLp);
        pickIcon.setText("选择图标");
        // M3 tonal 胶囊按钮，与应用其它按钮统一，去掉原生 Button 的灰底和阴影
        pickIcon.setBackgroundResource(R.drawable.m3_button_tonal);
        pickIcon.setTextColor(ThemeSettings.color(this, R.attr.palette_on_secondary_container));
        pickIcon.setAllCaps(false);
        pickIcon.setTextSize(14);
        pickIcon.setStateListAnimator(null);
        pickIcon.setMinWidth(0);
        pickIcon.setMinHeight(0);
        pickIcon.setMinimumWidth(0);
        pickIcon.setMinimumHeight(0);
        pickIcon.setPadding(dp(16), 0, dp(16), 0);
        android.util.TypedValue ripple = new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
        pickIcon.setForeground(getDrawable(ripple.resourceId));
        pickIcon.setOnClickListener(v -> pickNewProjectIcon());
        iconRow.addView(pickIcon);
        // 图标选择放在弹窗最上方
        box.addView(iconRow, 0);

        android.widget.ScrollView newProjectScroll = new android.widget.ScrollView(this);
        newProjectScroll.addView(box);
        newProjectDialog = new AlertDialog.Builder(this)
                .setTitle("新建项目")
                .setView(newProjectScroll)
                .setPositiveButton("创建", (dialog, which) -> {
                    String nameText = name.getText().toString().trim();
                    if (nameText.isEmpty()) return;
                    if (nameText.contains("/") || nameText.contains("\\")) {
                        Toast.makeText(this, "名称不能包含路径分隔符", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    String p = pkg.getText().toString().trim();
                    String ver = version.getText().toString().trim();
                    if (ver.isEmpty()) ver = "1.0";
                    if (!p.matches("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")) {
                        Toast.makeText(this,
                                "包名不合法：需形如 com.example.app（字母开头，可含数字和下划线）",
                                Toast.LENGTH_LONG).show();
                        return;
                    }
                    // 没有 Ubuntu + zvm 不能创建：编译环境不完整时进项目也跑不起来
                    if (!com.microui.toolchain.ProotRunner.ready(this)) {
                        new AlertDialog.Builder(this)
                                .setTitle("先安装核心包")
                                .setMessage("创建项目前需要先安装 Ubuntu 运行时和 zvm。")
                                .setPositiveButton("去包管理", (d, w) -> startActivity(new Intent(this,
                                        com.microui.zigeditor.terminal.PackagesActivity.class)))
                                .setNegativeButton("取消", null)
                                .show();
                        return;
                    }
                    boolean cmdMode = modeSeg.selected == 0;
                    String kind;
                    boolean minimal = false;
                    if (cmdMode) {
                        kind = "native";
                        minimal = cmdGroup.getCheckedRadioButtonId() == cmdMinimalRadio.getId();
                    } else {
                        int visId = visGroup.getCheckedRadioButtonId();
                        kind = visId == viewRadio.getId() ? "view"
                                : (visId == gameRadio.getId() ? "game" : "console");
                    }
                    String zigVer = zigIdToVersion.get(zigGroup.getCheckedRadioButtonId());
                    if (zigVer == null || !zigInstalled.contains(zigVer)) {
                        new AlertDialog.Builder(this)
                                .setTitle("Zig 版本未安装")
                                .setMessage("请先在包管理里安装所需的 Zig 版本，再创建项目。")
                                .setPositiveButton("去包管理", (d, w) -> startActivity(new Intent(this,
                                        com.microui.zigeditor.terminal.PackagesActivity.class)))
                                .setNegativeButton("取消", null)
                                .show();
                        return;
                    }
                    doCreateProject(nameText, p, ver, kind, zigVer, minimal);
                })
                .setNegativeButton("取消", (dialog, which) -> {
                    pendingNewIconUri = null;
                    newIconPreview = null;
                })
                .create();
        newProjectDialog.setOnDismissListener(d -> newProjectDialog = null);
        newProjectDialog.show();
    }

    /** 校验通过后真正建项目：切版本、建目录、带模板、写配置并进入项目。 */
    private void doCreateProject(String nameText, String p, String ver, String kind, String zigVer,
                                 boolean minimal) {
        boolean isNative = "native".equals(kind);
        // 创建即切到项目所选版本，保证后续 zig init / 编译用的是同一工具链
        if (!zigVer.isEmpty())
            com.microui.toolchain.ProotRunner.useZigVersion(this, zigVer);
        File dir = new File(projectsRoot, nameText);
        if (dir.exists() || !dir.mkdirs()) {
            Toast.makeText(this, "创建失败：同名文件夹已存在或目录不可写",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        // 按所选类型复制模板（gui=core/+ui/，console=core/+app.zig）；
        // 命令行默认：空目录创建后跳终端 zig init 生成结构
        // 命令行极简：直接放 build.zig + src/main.zig
        // 项目名与应用名统一，config.json 里的 appName 就是项目名
        if (!isNative && !copyTemplate(dir, nameText, kind))
            writeSample(new File(dir, "main.zig"));
        if (isNative && minimal && !copyMinimalTemplate(dir, nameText, zigVer))
            writeSample(new File(dir, "main.zig"));
        // 图标只服务于 APK 打包/列表缩略图：
        // 原生 zig 项目产物是 .so，不参与 APK 打包，用户没选图标就不生成 icon.png
        boolean hasIcon = copyChosenIcon(dir);
        if (!hasIcon && !isNative) copyDefaultIcon(dir);
        writeMeta(dir, nameText, p, hasIcon || !isNative ? DEFAULT_ICON_FILE : null,
                kind, ver, zigVer);
        touchProject(dir);
        pendingNewIconUri = null;
        newIconPreview = null;
        refresh();
        if (isNative && !minimal) {
            // 命令行默认：进终端 zig init
            openTerminalForInit(dir);
        } else {
            // 极简模板 / 应用 / 游戏 / 终端UI：结构已就绪，直接进编辑页
            openProject(dir);
        }
    }

    /** 在 Zig 版本单选组里选中指定版本；版本不在列表或为空时保持原样。 */
    private void checkZigVersion(RadioGroup group, java.util.Map<Integer, String> map,
                                 String version) {
        if (version == null || version.isEmpty()) return;
        for (java.util.Map.Entry<Integer, String> e : map.entrySet()) {
            if (e.getValue().equals(version)) {
                group.check(e.getKey());
                return;
            }
        }
    }

    /** 0.17.x 后面的「!」按钮：只给命令行项目说明原生链路失败的原因。 */
    private TextView addZigTip(RadioGroup group) {
        TextView tip = new TextView(this);
        tip.setText("!");
        tip.setTextSize(11);
        tip.setGravity(android.view.Gravity.CENTER);
        tip.setTextColor(ThemeSettings.color(this, R.attr.palette_on_surface_variant));
        tip.setBackgroundResource(R.drawable.bg_tip_dot);
        LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(dp(18), dp(18));
        lp.setMarginStart(dp(2));
        lp.gravity = android.view.Gravity.CENTER_VERTICAL;
        tip.setLayoutParams(lp);
        tip.setOnClickListener(x -> new AlertDialog.Builder(this)
                .setTitle("命令行项目使用 Zig 0.17.1")
                .setMessage("建议使用 Zig 0.16.0。\n\n"
                        + "命令行项目（默认 / 极简模板）会在 Ubuntu 里执行 zig build run："
                        + "目标是原生 Linux，链接 rootfs 的 glibc，并在 proot 中直接运行产物。\n\n"
                        + "0.17.1 是开发中的大版本，对运行环境要求更高，部分手机可能失败：\n"
                        + "· 内核较旧或系统限制 proot / ptrace，编译进程被中断；\n"
                        + "· rootfs 的 glibc 与编译器不匹配，链接或运行时报错；\n"
                        + "· 内存较小，链接阶段被系统杀掉；\n"
                        + "· 0.17.x 的 zig init 在个别环境会崩溃。\n\n"
                        + "在电脑模拟器里（x86-64 CPU 架构）可以编译成功。\n\n"
                        + "可视化项目（应用 / 游戏 / 终端UI）走 Android 交叉编译，"
                        + "不依赖这些环境，可以继续使用 0.17.1。")
                .setPositiveButton("知道了", null)
                .show());
        group.addView(tip);
        return tip;
    }

    /** 分段控件上方的分组小标题（参考示例图：标题在上、控件在下）。 */
    private TextView sectionCaption(String text) {
        TextView caption = new TextView(this);
        caption.setText(text);
        caption.setTextSize(12);
        caption.setTextColor(ThemeSettings.color(this, R.attr.palette_on_surface_variant));
        caption.setPadding(0, dp(14), 0, 0);
        return caption;
    }

    /** 分段控件：圆角容器 + 可滑动的高亮块，切换时滑块和文字颜色都做过渡。 */
    private final class Segmented {
        final FrameLayout root;
        final TextView[] items;
        final View thumb;
        private final LinearLayout itemsRow;
        int selected;
        private OnSegmentChanged listener;
        private ValueAnimator colorAnim;

        Segmented(String[] labels, int defaultIndex) {
            root = new FrameLayout(MainActivity.this);
            int inner = dp(4);
            root.setPadding(inner, inner, inner, inner);
            root.setBackgroundResource(R.drawable.m3_segment_outer);

            // 白色外壳里嵌一条灰色轨道，选中块是带细边和阴影的白色胶囊
            View track = new View(MainActivity.this);
            track.setBackgroundResource(R.drawable.m3_segment_track);
            root.addView(track, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));

            thumb = new View(MainActivity.this);
            thumb.setBackgroundResource(R.drawable.m3_segment_thumb);
            thumb.setElevation(dp(2));
            root.addView(thumb, new FrameLayout.LayoutParams(0,
                    FrameLayout.LayoutParams.MATCH_PARENT));

            itemsRow = new LinearLayout(MainActivity.this);
            itemsRow.setOrientation(LinearLayout.HORIZONTAL);
            // 滑块有 elevation，必须把文字层抬得更高，否则选中项的文字会被滑块盖住
            itemsRow.setElevation(dp(4));
            root.addView(itemsRow, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT));

            items = new TextView[labels.length];
            for (int i = 0; i < labels.length; i++) {
                final int index = i;
                TextView item = new TextView(MainActivity.this);
                item.setText(labels[i]);
                item.setTextSize(13);
                item.setGravity(Gravity.CENTER);
                item.setPadding(0, dp(7), 0, dp(7));
                item.setOnClickListener(v -> select(index, true));
                items[i] = item;
                itemsRow.addView(item, new LinearLayout.LayoutParams(0,
                        LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            }
            selected = -1;
            select(defaultIndex, false);
            // 首次布局完成后把滑块放到正确位置（构造时宽度还是 0）
            root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                if (r - l != or - ol || b - t != ob - ot) placeThumb(selected, false);
            });
        }

        void setListener(OnSegmentChanged l) {
            listener = l;
        }

        void select(int index, boolean notify) {
            if (index < 0 || index >= items.length) return;
            int old = selected;
            selected = index;
            boolean animate = notify && old >= 0 && old != index;
            placeThumb(index, animate);
            tintItems(index, animate);
            if (notify && listener != null) listener.onChanged(index);
        }

        private int itemWidth() {
            int w = root.getWidth() - root.getPaddingLeft() - root.getPaddingRight();
            return items.length == 0 ? 0 : w / items.length;
        }

        private void placeThumb(int index, boolean animate) {
            int w = itemWidth();
            if (w <= 0) return;
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) thumb.getLayoutParams();
            if (lp.width != w) {
                lp.width = w;
                thumb.setLayoutParams(lp);
            }
            float target = index * w;
            thumb.animate().cancel();
            if (animate) {
                thumb.animate().translationX(target).setDuration(180)
                        .setInterpolator(new DecelerateInterpolator()).start();
            } else {
                thumb.setTranslationX(target);
            }
        }

        private void tintItems(int index, boolean animate) {
            // 选中块是深色，文字用 onPrimary；未选中为白底灰字
            int on = ThemeSettings.color(MainActivity.this, R.attr.palette_on_primary);
            int off = ThemeSettings.color(MainActivity.this, R.attr.palette_on_surface_variant);
            if (colorAnim != null) colorAnim.cancel();
            if (!animate) {
                for (int i = 0; i < items.length; i++)
                    items[i].setTextColor(i == index ? on : off);
                return;
            }
            final int[] from = new int[items.length];
            final int[] to = new int[items.length];
            for (int i = 0; i < items.length; i++) {
                from[i] = items[i].getCurrentTextColor();
                to[i] = i == index ? on : off;
            }
            final ArgbEvaluator evaluator = new ArgbEvaluator();
            colorAnim = ValueAnimator.ofFloat(0f, 1f);
            colorAnim.setDuration(180);
            colorAnim.addUpdateListener(a -> {
                float f = (float) a.getAnimatedValue();
                for (int i = 0; i < items.length; i++) {
                    items[i].setTextColor((Integer) evaluator.evaluate(f, from[i], to[i]));
                }
            });
            colorAnim.start();
        }
    }

    private interface OnSegmentChanged {
        void onChanged(int index);
    }

    /** 弹窗里加「标签 + 输入框」一组（输入框有默认值时提示语看不见，所以用独立标签）。 */
    private EditText addField(android.widget.LinearLayout parent, String label, String def) {
        TextView caption = new TextView(this);
        caption.setText(label);
        caption.setTextSize(12);
        caption.setPadding(0, dp(10), 0, 0);
        parent.addView(caption);

        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_TEXT);
        e.setText(def);
        e.setSingleLine(true);
        parent.addView(e, new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT));
        return e;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    /** 长按项目弹出的操作菜单。 */
    private void showProjectMenu(File dir) {
        new AlertDialog.Builder(this)
                .setTitle(dir.getName())
                .setItems(new String[]{"编辑项目信息", "设置应用图标", "签名设置", "备份项目", "删除项目"}, (d, which) -> {
                    if (which == 0) showProjectEditDialog(dir);
                    else if (which == 1) pickProjectIcon(dir);
                    else if (which == 2) showSigningDialog(dir);
                    else if (which == 3) backupProject(dir);
                    else confirmDeleteProject(dir);
                })
                .show();
    }

    // ------------------------------------------------------- 签名设置

    /** 长按项目 → 签名设置：管理 keys/ 里的签名，并选择本项目使用哪一个。 */
    private void showSigningDialog(File dir) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        box.setPadding(pad, dp(8), pad, 0);

        TextView tip = new TextView(this);
        tip.setText("签名保存在应用私有目录 keys/（仅「已验证」的可用）；"
                + "导入/导出默认使用 " + KeystoreStore.externalDirLabel());
        tip.setTextSize(12);
        box.addView(tip);

        final LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);

        android.widget.ScrollView scroller = new android.widget.ScrollView(this);
        scroller.addView(listBox);
        box.addView(scroller, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(180)));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(0, dp(8), pad, dp(14));
        Button create = new Button(this);
        create.setText("新建");
        Button importBtn = new Button(this);
        importBtn.setText("导入");
        Button close = new Button(this);
        close.setText("关闭");
        actions.addView(create, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        actions.addView(importBtn, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        actions.addView(close, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(actions);

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("签名设置")
                .setView(box)
                .create();

        create.setOnClickListener(v -> {
            dialog.dismiss();
            showCreateKeystoreDialog(dir);
        });
        importBtn.setOnClickListener(v -> {
            pendingSignProject = dir;
            dialog.dismiss();
            pickKeystoreFile();
        });
        close.setOnClickListener(v -> dialog.dismiss());

        renderSigningRows(dir, listBox, dialog);
        dialog.show();
    }

    /**
     * 重建签名列表：每项带选择按钮，行尾是导出/删除图标。
     * 选中签名只写配置并原地刷新，不关闭弹窗，方便继续改选。
     */
    private void renderSigningRows(final File dir, final LinearLayout listBox,
                                   final AlertDialog dialog) {
        listBox.removeAllViews();
        final List<String> names = KeystoreStore.list(this);
        final String current = KeystoreStore.projectKeystore(dir);
        final boolean currentExists = current != null && names.contains(current);

        // 这里不用 RadioGroup：单选按钮外包了一层行布局（放导出/删除图标），
        // RadioGroup 只管理直接子级，嵌套后无法互斥。选中后统一重建列表来保证唯一选中。
        final LinearLayout group = new LinearLayout(this);
        group.setOrientation(LinearLayout.VERTICAL);
        final Runnable rerender = () -> listBox.post(() ->
                renderSigningRows(dir, listBox, dialog));

        RadioButton def = new RadioButton(this);
        def.setText("内置调试签名（默认）");
        def.setChecked(!currentExists);
        def.setOnClickListener(v -> applySigning(dir, null, dialog, rerender));
        group.addView(def, rowParams());

        for (String n : names) {
            final String name = n;
            int status = KeystoreStore.status(this, n);
            String suffix = status == KeystoreStore.STATUS_VERIFIED ? "（已验证）" : "（未验证）";

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);

            RadioButton rb = new RadioButton(this);
            rb.setText(name + suffix + (name.equals(current) ? " · 当前" : ""));
            rb.setChecked(name.equals(current));
            rb.setOnClickListener(v -> applySigning(dir, name, dialog, rerender));
            row.addView(rb, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            row.addView(iconButton(R.drawable.ic_keystore_export,
                    ThemeSettings.color(this, R.attr.palette_on_surface_variant),
                    v -> confirmExportKeystore(name)));
            row.addView(iconButton(R.drawable.ic_keystore_delete,
                    ThemeSettings.color(this, R.attr.palette_error),
                    v -> confirmDeleteKeystore(dir, name, listBox, dialog)));
            group.addView(row, rowParams());
        }

        listBox.addView(group);
    }

    private LinearLayout.LayoutParams rowParams() {
        return new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    private ImageButton iconButton(int res, int tint, View.OnClickListener click) {
        ImageButton b = new ImageButton(this);
        b.setImageResource(res);
        b.setColorFilter(tint);
        b.setPadding(dp(8), dp(8), dp(8), dp(8));
        TypedValue tv = new TypedValue();
        if (getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless,
                tv, true)) {
            b.setBackgroundResource(tv.resourceId);
        } else {
            b.setBackgroundResource(android.R.color.transparent);
        }
        b.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
        b.setOnClickListener(click);
        return b;
    }

    /** 选中某个签名后写进项目配置；弹窗保持打开，方便继续改选。 */
    private void applySigning(File dir, String name, AlertDialog dialog, Runnable rerender) {
        try {
            if (name == null) {
                KeystoreStore.setProjectKeystore(dir, null);
                touchProject(dir);
                refresh();
                rerender.run();
                Toast.makeText(this, "已改用内置调试签名", Toast.LENGTH_SHORT).show();
                return;
            }
            // 读不到就明确告知走导入，不白输密码
            int status = KeystoreStore.status(this, name);
            if (status == KeystoreStore.STATUS_UNREADABLE) {
                rerender.run();
                Toast.makeText(this, "无法读取 " + name + "，请用「导入」选择它并验证密码",
                        Toast.LENGTH_LONG).show();
                return;
            }
            if (status == KeystoreStore.STATUS_VERIFIED) {
                KeystoreStore.setProjectKeystore(dir, name);
                touchProject(dir);
                refresh();
                rerender.run();
                Toast.makeText(this, "已设置签名：" + name + "，重新编译安装后生效",
                        Toast.LENGTH_LONG).show();
                return;
            }
        } catch (Exception e) {
            rerender.run();
            Toast.makeText(this, "保存失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }
        // 未验证的签名需要先补口令，这一层会盖在列表上
        dialog.dismiss();
        showKeystoreSecretDialog(dir, name, null, false);
    }

    /** 输入别名/口令并校验；copy 为真表示从别处导入的新文件（校验通过后才落盘）。 */
    private void showKeystoreSecretDialog(File dir, String name, byte[] payload, boolean copy) {
        KeystoreStore.Meta saved = KeystoreStore.meta(this, name);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        box.setPadding(pad, pad, pad, 0);

        EditText alias = addField(box, "别名（留空自动选择）",
                saved != null ? saved.alias : guessAlias(name));
        EditText pass = addField(box, "密码", "");
        EditText keyPass = addField(box, "密钥密码（留空同密码）", "");
        pass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        keyPass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);

        final String fileName = name;
        final byte[] data = payload;
        new AlertDialog.Builder(this)
                .setTitle((payload != null ? "导入签名：" : "签名密码：") + name)
                .setView(box)
                .setPositiveButton("确定", (d, w) -> {
                    final String a = alias.getText().toString().trim();
                    final String p = pass.getText().toString();
                    final String kp = keyPass.getText().toString();
                    if (p.isEmpty()) {
                        Toast.makeText(this, "请输入密码", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    new Thread(() -> {
                        try {
                            byte[] bytes = data != null ? data : KeystoreStore.read(this, fileName);
                            com.microui.toolchain.ApkSignerV2.KeyEntry ke =
                                    KeystoreStore.verify(bytes, a, p, kp);
                            // 导入统一复制进 keys/；同名时先确认是否覆盖
                            final byte[] toSave = copy ? bytes : null;
                            runOnUiThread(() -> {
                                if (toSave != null && KeystoreStore.exists(this, fileName)) {
                                    new AlertDialog.Builder(this)
                                            .setTitle("覆盖签名")
                                            .setMessage("keys 里已有 " + fileName
                                                    + "，要用导入的文件覆盖吗？")
                                            .setPositiveButton("覆盖", (x, y) ->
                                                    commitKeystore(dir, fileName, toSave, ke, p, kp))
                                            .setNegativeButton("取消", (x, y) ->
                                                    showSigningDialog(dir))
                                            .show();
                                } else {
                                    commitKeystore(dir, fileName, toSave, ke, p, kp);
                                }
                            });
                        } catch (Exception e) {
                            String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                            runOnUiThread(() -> Toast.makeText(MainActivity.this,
                                    "校验失败：" + msg, Toast.LENGTH_LONG).show());
                        }
                    }, "verify-keystore").start();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 校验通过后落盘（或补记口令）并设为项目签名。bytes 为 null 表示文件已在目录里。 */
    private void commitKeystore(File dir, String fileName, byte[] bytes,
                                com.microui.toolchain.ApkSignerV2.KeyEntry ke,
                                String p, String kp) {
        new Thread(() -> {
            String error = null;
            String actual = fileName;
            try {
                if (bytes != null) actual = KeystoreStore.save(this, fileName, bytes);
                KeystoreStore.saveMeta(this, actual, ke.alias, p, kp.isEmpty() ? p : kp);
                KeystoreStore.setProjectKeystore(dir, actual);
            } catch (Exception e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            final String err = error;
            final String applied = actual;
            runOnUiThread(() -> {
                if (err != null) {
                    Toast.makeText(MainActivity.this, "保存失败：" + err,
                            Toast.LENGTH_LONG).show();
                    showSigningDialog(dir);
                    return;
                }
                touchProject(dir);
                refresh();
                Toast.makeText(MainActivity.this,
                        "已设置签名：" + applied + "，重新编译安装后生效",
                        Toast.LENGTH_LONG).show();
                showSigningDialog(dir);
            });
        }, "save-keystore").start();
    }

    /** 新建签名：生成 RSA 自签名密钥，保存为标准 JKS（下载/Download/keystore/<名字>.jks）。 */
    private void showCreateKeystoreDialog(File dir) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        box.setPadding(pad, pad, pad, 0);

        EditText name = addField(box, "文件名（不含扩展名，生成 .jks）", "mykey");
        EditText pass = addField(box, "密码", "");
        EditText alias = addField(box, "别名", "mykey");
        EditText keyPass = addField(box, "别名密码（留空同密码）", "");
        pass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        keyPass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);

        // 更多选项：默认收起，和 MT 一样点开再填证书信息
        final TextView more = new TextView(this);
        more.setText("更多选项 ▸");
        more.setTextSize(14);
        more.setPadding(0, dp(12), 0, dp(8));
        box.addView(more);

        final LinearLayout advanced = new LinearLayout(this);
        advanced.setOrientation(LinearLayout.VERTICAL);
        advanced.setVisibility(View.GONE);
        box.addView(advanced);

        EditText years = addField(advanced, "有效期（年，1-100）", "25");
        years.setInputType(InputType.TYPE_CLASS_NUMBER);
        EditText commonName = addField(advanced, "姓名", "");
        EditText orgUnit = addField(advanced, "组织单位", "");
        EditText orgName = addField(advanced, "组织名称", "");
        EditText city = addField(advanced, "城市", "");
        EditText province = addField(advanced, "省份", "");
        EditText country = addField(advanced, "国家代码（XX）", "CN");

        more.setOnClickListener(v -> {
            boolean show = advanced.getVisibility() != View.VISIBLE;
            advanced.setVisibility(show ? View.VISIBLE : View.GONE);
            more.setText(show ? "更多选项 ▾" : "更多选项 ▸");
        });

        android.widget.ScrollView scroller = new android.widget.ScrollView(this);
        scroller.addView(box);

        new AlertDialog.Builder(this)
                .setTitle("新建签名")
                .setView(scroller)
                .setPositiveButton("创建", (d, w) -> {
                    String n = name.getText().toString().trim();
                    String a = alias.getText().toString().trim();
                    String p = pass.getText().toString();
                    String kp = keyPass.getText().toString();
                    if (!n.matches("[A-Za-z0-9._-]+")) {
                        Toast.makeText(this, "文件名只能包含字母、数字、点、下划线和短横线",
                                Toast.LENGTH_LONG).show();
                        return;
                    }
                    if (a.isEmpty()) a = n;
                    if (p.length() < 6) {
                        Toast.makeText(this, "密码至少 6 位", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    int validYears;
                    try {
                        validYears = Integer.parseInt(years.getText().toString().trim());
                    } catch (Exception e) {
                        validYears = 25;
                    }
                    if (validYears < 1 || validYears > 100) {
                        Toast.makeText(this, "有效期请填 1-100 年", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    String countryText = country.getText().toString().trim().toUpperCase(Locale.US);
                    if (!countryText.isEmpty() && !countryText.matches("[A-Z]{2}")) {
                        Toast.makeText(this, "国家代码填两位字母，如 CN", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    final String fileName = n + ".jks";
                    final String aliasText = a;
                    final String storePassword = p;
                    final String keyPassword = kp.isEmpty() ? p : kp;
                    final int valid = validYears;
                    final String cnText = commonName.getText().toString().trim();
                    final String ouText = orgUnit.getText().toString().trim();
                    final String orgText = orgName.getText().toString().trim();
                    final String cityText = city.getText().toString().trim();
                    final String provinceText = province.getText().toString().trim();
                    final String countryCode = countryText;
                    Runnable startCreate = () -> {
                        Toast.makeText(this, "正在生成签名…", Toast.LENGTH_SHORT).show();
                        new Thread(() -> {
                            String error = null;
                            try {
                                String actual = KeystoreStore.create(this, fileName, aliasText,
                                        storePassword, keyPassword, valid, cnText, ouText, orgText,
                                        cityText, provinceText, countryCode);
                                KeystoreStore.setProjectKeystore(dir, actual);
                            } catch (Exception e) {
                                error = e.getMessage() == null ? e.toString() : e.getMessage();
                            }
                            final String err = error;
                            runOnUiThread(() -> {
                                if (err != null) {
                                    Toast.makeText(MainActivity.this, "创建失败：" + err,
                                            Toast.LENGTH_LONG).show();
                                    return;
                                }
                                touchProject(dir);
                                refresh();
                                Toast.makeText(MainActivity.this,
                                        "签名已创建并应用到本项目：" + KeystoreStore.displayDir()
                                                + "/" + fileName, Toast.LENGTH_LONG).show();
                                showSigningDialog(dir);
                            });
                        }, "create-keystore").start();
                    };
                    if (KeystoreStore.exists(this, fileName)) {
                        new AlertDialog.Builder(this)
                                .setTitle("覆盖签名")
                                .setMessage("keys 里已有 " + fileName
                                        + "，覆盖后会重新生成，旧证书和口令将失效。")
                                .setPositiveButton("覆盖", (x, y) -> startCreate.run())
                                .setNegativeButton("取消", null)
                                .show();
                        return;
                    }
                    startCreate.run();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 行尾删除图标：二次确认后删除该签名，并原地刷新列表。 */
    private void confirmDeleteKeystore(File dir, String name, LinearLayout listBox,
                                       AlertDialog dialog) {
        new AlertDialog.Builder(this)
                .setTitle("删除签名")
                .setMessage("确定删除 keys/" + name + "？\n（已使用它的项目会退回内置调试签名）")
                .setPositiveButton("删除", (d, w) -> {
                    try {
                        KeystoreStore.delete(this, name);
                        KeystoreStore.forgetMeta(this, name);
                        // 当前项目正在用它时立即退回内置调试签名
                        if (name.equals(KeystoreStore.projectKeystore(dir))) {
                            KeystoreStore.setProjectKeystore(dir, null);
                            touchProject(dir);
                            refresh();
                        }
                        Toast.makeText(this, "已删除 " + name, Toast.LENGTH_SHORT).show();
                    } catch (Exception e) {
                        Toast.makeText(this, "删除失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
                    }
                    renderSigningRows(dir, listBox, dialog);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 行尾导出图标：二次确认后打开保存选择器（默认 下载/Download/keystore）。 */
    private void confirmExportKeystore(String name) {
        new AlertDialog.Builder(this)
                .setTitle("导出签名")
                .setMessage("导出 " + name + " 到 " + KeystoreStore.externalDirLabel() + "？")
                .setPositiveButton("导出", (d, w) -> exportKeystore(name))
                .setNegativeButton("取消", null)
                .show();
    }

    private void exportKeystore(String name) {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_TITLE, name);
        if (Build.VERSION.SDK_INT >= 26) {
            i.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI,
                    KeystoreStore.externalDirUri());
        }
        pendingExportName = name;
        try {
            startActivityForResult(Intent.createChooser(i, "导出签名到"), REQ_EXPORT_KEYSTORE);
        } catch (Exception e) {
            pendingExportName = null;
            Toast.makeText(this, "无法打开文件选择器：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void pickKeystoreFile() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        if (Build.VERSION.SDK_INT >= 26) {
            i.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI,
                    KeystoreStore.externalDirUri());
        }
        try {
            startActivityForResult(Intent.createChooser(i, "选择签名文件（.jks/.p12）"),
                    REQ_IMPORT_KEYSTORE);
        } catch (Exception e) {
            pendingSignProject = null;
            Toast.makeText(this, "无法打开文件选择器：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /** 选中的签名文件显示名：没有扩展名时补 .p12，保证能落进 keystore 目录并被列出。 */
    private String keystoreFileName(Uri uri) {
        String name = null;
        try (android.database.Cursor cur = getContentResolver().query(uri,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cur != null && cur.moveToFirst()) name = cur.getString(0);
        } catch (Exception ignored) {
            // 退回路径里的文件名
        }
        if (name == null || name.isEmpty()) {
            String seg = uri.getLastPathSegment();
            name = seg == null ? "imported.jks" : seg.substring(seg.lastIndexOf('/') + 1);
        }
        String lower = name.toLowerCase(Locale.US);
        if (!lower.endsWith(".p12") && !lower.endsWith(".pfx") && !lower.endsWith(".jks")
                && !lower.endsWith(".ks") && !lower.endsWith(".bks")) {
            name = name + ".jks";
        }
        return name;
    }

    private static String guessAlias(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    private void confirmDeleteProject(File dir) {
        new AlertDialog.Builder(this)
                .setTitle("删除项目")
                .setMessage("确定删除项目 " + dir.getName() + "？\n" + dir.getAbsolutePath()
                        + "\n（目录内所有文件都会被删除，不可撤销）")
                .setPositiveButton("删除", (d, w) -> deleteProject(dir))
                .setNegativeButton("取消", null)
                .show();
    }

    /** root 终端创建的目录应用自身可能无权清空；普通删除失败时在有 ROOT 的设备上补一次 root 删除。 */
    private void deleteProject(File dir) {
        Toast.makeText(this, "正在删除…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            boolean deleted = deleteRecursive(dir);
            if (!deleted && com.microui.toolchain.ProotRunner.suAvailable()) {
                deleted = deleteAsRoot(dir);
            }
            final boolean success = deleted && !dir.exists();
            runOnUiThread(() -> {
                if (!success) {
                    Toast.makeText(this, "删除失败：请检查文件权限；root 创建的文件需要 ROOT 权限清理",
                            Toast.LENGTH_LONG).show();
                    return;
                }
                refresh();
                Toast.makeText(this, "项目已删除", Toast.LENGTH_SHORT).show();
            });
        }, "delete-project").start();
    }

    private static boolean deleteAsRoot(File dir) {
        String path = "'" + dir.getAbsolutePath().replace("'", "'\\''") + "'";
        try {
            Process p = new ProcessBuilder("su", "-c", "rm -rf -- " + path)
                    .redirectErrorStream(true).start();
            return p.waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean deleteRecursive(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRecursive(k);
        return f.delete();
    }

    // ------------------------------------------------------- 备份 / 导入

    /** 长按项目 → 备份项目：打包成 zip 放到系统「下载/Download/backups」，完成后提示实际路径。 */
    private void backupProject(File dir) {
        Toast.makeText(this, "正在备份…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            File tmp = new File(getCacheDir(), dir.getName() + ".zip");
            String name = dir.getName() + "-"
                    + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".zip";
            String where = null;
            String error;
            try {
                zipDir(dir, tmp);
                where = saveBackup(tmp, name);
                error = where == null ? "无法写入 下载/Download/" + BACKUP_SUBDIR : null;
            } catch (Exception e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            } finally {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
            final String w = where;
            final String err = error;
            runOnUiThread(() -> {
                if (w != null) {
                    Toast.makeText(MainActivity.this, "备份已保存：" + w, Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(MainActivity.this, "备份失败：" + err, Toast.LENGTH_LONG).show();
                }
            });
        }, "backup-project").start();
    }

    /** 递归打包项目目录（跳过构建缓存，避免备份包体积过大）。 */
    private static void zipDir(File dir, File out) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(
                new java.io.BufferedOutputStream(new FileOutputStream(out)))) {
            zipInto(zos, dir, "");
        }
    }

    private static void zipInto(ZipOutputStream zos, File dir, String prefix) throws IOException {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File f : kids) {
            String name = prefix + f.getName();
            if (f.isDirectory()) {
                if (isBuildCache(f.getName())) continue;
                zos.putNextEntry(new ZipEntry(name + "/"));
                zos.closeEntry();
                zipInto(zos, f, name + "/");
            } else {
                zos.putNextEntry(new ZipEntry(name));
                try (FileInputStream in = new FileInputStream(f)) {
                    byte[] buf = new byte[65536];
                    int k;
                    while ((k = in.read(buf)) > 0) zos.write(buf, 0, k);
                }
                zos.closeEntry();
            }
        }
    }

    private static boolean isBuildCache(String name) {
        return ".zig-cache".equals(name) || "zig-cache".equals(name) || "zig-out".equals(name);
    }

    /** 备份 zip 落到公共「下载/Download/backups」：API 29+ 走 MediaStore，低版本退回应用外部目录。返回提示用路径。 */
    private String saveBackup(File zip, String name) {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                ContentValues v = new ContentValues();
                v.put(MediaStore.Downloads.DISPLAY_NAME, name);
                v.put(MediaStore.Downloads.MIME_TYPE, "application/zip");
                v.put(MediaStore.Downloads.RELATIVE_PATH,
                        Environment.DIRECTORY_DOWNLOADS + "/" + BACKUP_SUBDIR);
                Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (uri != null) {
                    try (java.io.OutputStream out = getContentResolver().openOutputStream(uri);
                         FileInputStream in = new FileInputStream(zip)) {
                        if (out == null) throw new IOException("无法写入下载目录");
                        byte[] buf = new byte[65536];
                        int k;
                        while ((k = in.read(buf)) > 0) out.write(buf, 0, k);
                    }
                    return "下载/Download/" + BACKUP_SUBDIR + "/" + name;
                }
            } catch (Exception ignored) {
                // 落到下面的外部目录兜底
            }
        }
        File ext = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (ext == null) return null;
        File dst = new File(new File(ext, BACKUP_SUBDIR), name);
        File parent = dst.getParentFile();
        if (parent == null || (!parent.isDirectory() && !parent.mkdirs())) return null;
        try (FileInputStream in = new FileInputStream(zip);
             FileOutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[65536];
            int k;
            while ((k = in.read(buf)) > 0) out.write(buf, 0, k);
            return dst.getAbsolutePath();
        } catch (IOException e) {
            return null;
        }
    }

    /** 右上角导入：选一个 zip 备份，解压成新项目。 */
    private void pickProjectArchive() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        try {
            startActivityForResult(Intent.createChooser(i, "选择项目备份(zip)"), REQ_IMPORT_PROJECT);
        } catch (Exception e) {
            Toast.makeText(this, "无法打开文件选择器：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void importProjectArchive(Uri uri) {
        Toast.makeText(this, "正在导入…", Toast.LENGTH_SHORT).show();
        final String fallbackName = archiveBaseName(uri);
        new Thread(() -> {
            File tmpZip = new File(getCacheDir(), "import-" + System.currentTimeMillis() + ".zip");
            File stage = new File(getCacheDir(), "import-" + System.currentTimeMillis() + "-dir");
            try (InputStream in = getContentResolver().openInputStream(uri);
                 FileOutputStream out = new FileOutputStream(tmpZip)) {
                if (in == null) throw new IOException("无法读取所选文件");
                byte[] buf = new byte[65536];
                int k;
                while ((k = in.read(buf)) > 0) out.write(buf, 0, k);
            } catch (Exception e) {
                //noinspection ResultOfMethodCallIgnored
                tmpZip.delete();
                toastImportError(e);
                return;
            }
            try {
                if (!stage.mkdirs()) throw new IOException("无法创建临时目录");
                if (unzipInto(tmpZip, stage) == 0)
                    throw new IOException("压缩包里没有文件，不是有效的项目备份");
                // 项目名以 config.json 的 appName 为准；没有配置才退回 zip 文件名
                final String name = importedProjectName(stage, fallbackName);
                runOnUiThread(() -> {
                    File target = new File(projectsRoot, name);
                    if (target.exists()) {
                        new AlertDialog.Builder(this)
                                .setTitle("覆盖项目")
                                .setMessage("项目「" + name + "」已存在，导入将覆盖原有内容，是否继续？")
                                .setPositiveButton("覆盖", (d, w) -> finishImport(stage, tmpZip, target, name, true))
                                .setNegativeButton("取消", (d, w) -> discardImport(stage, tmpZip))
                                .setOnCancelListener(d -> discardImport(stage, tmpZip))
                                .show();
                    } else {
                        finishImport(stage, tmpZip, target, name, false);
                    }
                });
            } catch (Exception e) {
                deleteRecursive(stage);
                //noinspection ResultOfMethodCallIgnored
                tmpZip.delete();
                toastImportError(e);
            }
        }, "import-project").start();
    }

    private void discardImport(File stage, File tmpZip) {
        deleteRecursive(stage);
        //noinspection ResultOfMethodCallIgnored
        tmpZip.delete();
    }

    private void toastImportError(Exception e) {
        String err = e.getMessage() == null ? e.toString() : e.getMessage();
        runOnUiThread(() -> {
            refresh();
            Toast.makeText(MainActivity.this, "导入失败：" + err, Toast.LENGTH_LONG).show();
        });
    }

    /** 覆盖确认后落盘：先清掉旧项目，再把解包结果移动到项目目录。 */
    private void finishImport(File stage, File tmpZip, File target, String name, boolean overwrite) {
        new Thread(() -> {
            String error = null;
            boolean created = false;
            try {
                if (overwrite) {
                    deleteRecursive(target);
                    if (target.exists()) throw new IOException("原项目删除失败，无法覆盖");
                }
                if (!stage.renameTo(target)) {
                    // 移动失败（跨分区等）时直接从 zip 解到目标目录
                    created = true;
                    if (!target.mkdirs() || unzipInto(tmpZip, target) == 0)
                        throw new IOException("无法写入项目目录");
                    deleteRecursive(stage);
                }
            } catch (Exception e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
                deleteRecursive(stage);
                if (created) deleteRecursive(target);
            } finally {
                //noinspection ResultOfMethodCallIgnored
                tmpZip.delete();
            }
            final String err = error;
            runOnUiThread(() -> {
                if (err == null) touchProject(target);
                refresh();
                Toast.makeText(MainActivity.this,
                        err != null ? "导入失败：" + err
                                : (overwrite ? "已覆盖导入项目：" : "已导入项目：") + name,
                        Toast.LENGTH_LONG).show();
            });
        }, "import-project-write").start();
    }

    /** 导入的项目名：优先 config.json 的 appName（与项目名统一），缺失时用 zip 文件名。 */
    private String importedProjectName(File stage, String fallback) {
        String name = null;
        try {
            File f = new File(stage, CONFIG_NAME);
            if (!f.isFile()) f = new File(stage, CONFIG_OLD);
            if (f.isFile()) {
                org.json.JSONObject o = new org.json.JSONObject(new String(
                        java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
                String app = o.optString("appName", "").trim();
                if (!app.isEmpty()) name = app;
            }
        } catch (Exception ignored) { }
        if (name == null) name = fallback;
        name = name.replaceAll("[\\\\/:*?\"<>|\\s]", "_").trim();
        return name.isEmpty() ? "imported" : name;
    }

    /** 取所选 zip 的显示名（去掉 .zip）作为项目名，过滤掉不能做目录名的字符。 */
    private String archiveBaseName(Uri uri) {
        String name = null;
        try (android.database.Cursor c = getContentResolver().query(uri,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) name = c.getString(0);
        } catch (Exception ignored) {
        }
        if (name == null) name = uri.getLastPathSegment();
        if (name == null) name = "imported";
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        if (name.toLowerCase(Locale.ROOT).endsWith(".zip")) name = name.substring(0, name.length() - 4);
        name = name.replaceAll("[\\\\/:*?\"<>|\\s]", "_").trim();
        return name.isEmpty() ? "imported" : name;
    }

    /** 解压到项目目录，拒绝 .. 与绝对路径等越界条目；返回写出的文件数。 */
    private static int unzipInto(File zip, File destDir) throws IOException {
        String root = destDir.getCanonicalPath();
        int files = 0;
        try (ZipInputStream zis = new ZipInputStream(
                new java.io.BufferedInputStream(new FileInputStream(zip)))) {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                String name = e.getName().replace('\\', '/');
                if (name.isEmpty() || name.startsWith("__MACOSX/")) continue;
                File out = new File(destDir, name);
                String path = out.getCanonicalPath();
                if (!path.equals(root) && !path.startsWith(root + File.separator)) {
                    throw new IOException("压缩包包含非法路径：" + name);
                }
                if (e.isDirectory()) {
                    if (!out.isDirectory() && !out.mkdirs()) throw new IOException("无法创建目录：" + name);
                    continue;
                }
                File parent = out.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                    throw new IOException("无法创建目录：" + name);
                }
                try (FileOutputStream fos = new FileOutputStream(out)) {
                    byte[] buf = new byte[65536];
                    int k;
                    while ((k = zis.read(buf)) > 0) fos.write(buf, 0, k);
                }
                files++;
            }
        }
        return files;
    }

    /** 长按项目：修改项目名（文件夹）、应用名、包名。 */
    private void showProjectEditDialog(File dir) {
        String[] meta = readMeta(dir);
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = dp(16);
        box.setPadding(pad, pad, pad, 0);

        EditText name = addField(box, "项目名", dir.getName());
        EditText pkg = addField(box, "包名（如 com.example.app）",
                meta[0] != null ? meta[0] : "com.zigeditor.demo" + random4());
        EditText version = addField(box, "应用版本号（如 1.0.0）",
                meta[4] != null ? meta[4] : "1.0");

        new AlertDialog.Builder(this)
                .setTitle("编辑项目")
                .setView(box)
                .setPositiveButton("保存", (dialog, which) -> {
                    String nameText = name.getText().toString().trim();
                    if (nameText.isEmpty() || nameText.contains("/") || nameText.contains("\\")) {
                        Toast.makeText(this, "项目名不能为空或包含路径分隔符", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    String p = pkg.getText().toString().trim();
                    String ver = version.getText().toString().trim();
                    if (ver.isEmpty()) ver = "1.0";
                    if (!p.matches("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")) {
                        Toast.makeText(this,
                                "包名不合法：需形如 com.example.app（字母开头，可含数字和下划线）",
                                Toast.LENGTH_LONG).show();
                        return;
                    }
                    File target = new File(projectsRoot, nameText);
                    if (!target.equals(dir)) {
                        if (target.exists()) {
                            Toast.makeText(this, "同名项目已存在", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        if (!dir.renameTo(target)) {
                            Toast.makeText(this, "重命名失败", Toast.LENGTH_SHORT).show();
                            return;
                        }
                    }
                    String kind = meta[3] != null ? meta[3] : "gui";
                    // Zig 版本以 config.json 为准，编辑页不再提供修改；项目名即应用名
                    writeMeta(target, nameText, p, readMeta(target)[2], kind, ver, meta[5]);
                    touchProject(target);
                    refresh();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 读项目配置：[0]=包名，[1]=应用名，[2]=图标文件名，[3]=项目类型，[4]=应用版本号，[5]=Zig 版本，[6]=最后操作时间（缺失为 null）。优先 config.json，兼容旧 microui.json。 */
    private String[] readMeta(File dir) {
        File f = new File(dir, CONFIG_NAME);
        if (!f.isFile()) f = new File(dir, CONFIG_OLD);
        if (!f.isFile()) return new String[]{null, null, null, null, null, null, null};
        try {
            String s = new String(java.nio.file.Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
            org.json.JSONObject o = new org.json.JSONObject(s);
            String lastOpen = o.optString("lastOpen", null);
            if (lastOpen == null || lastOpen.isEmpty())
                lastOpen = o.optString("lastOpenedAt", null); // 兼容旧字段名
            return new String[]{o.optString("package", null), o.optString("appName", null),
                    o.optString("icon", null), o.optString("kind", null),
                    o.optString("versionName", null), o.optString("zigVersion", null),
                    lastOpen};
        } catch (Exception e) {
            return new String[]{null, null, null, null, null, null, null};
        }
    }

    private static String random4() {
        return String.format(java.util.Locale.US, "%04d", new java.util.Random().nextInt(10000));
    }

    /** 写项目配置：应用名 + 包名 + 版本号 + 图标文件名 + 项目类型 + Zig 版本；写完顺手删掉旧的 microui.json。 */
    private void writeMeta(File dir, String appName, String pkg, String icon, String kind,
                           String version, String zigVersion) {
        try {
            org.json.JSONObject o = new org.json.JSONObject();
            File current = new File(dir, CONFIG_NAME);
            if (!current.isFile()) current = new File(dir, CONFIG_OLD);
            if (current.isFile()) {
                o = new org.json.JSONObject(new String(java.nio.file.Files.readAllBytes(current.toPath()),
                        StandardCharsets.UTF_8));
            }
            o.put("appName", appName);
            o.put("package", pkg);
            if (version != null && !version.isEmpty()) o.put("versionName", version);
            if (icon != null) o.put("icon", icon);
            if (kind != null) o.put("kind", kind);
            if (zigVersion != null && !zigVersion.isEmpty()) o.put("zigVersion", zigVersion);
            writeConfigAtomic(dir, o);
        } catch (Exception e) {
            Log.w(TAG, "写入项目配置失败：" + dir, e);
            Toast.makeText(this, "写入配置失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /**
     * 原子写 config.json：先写同目录 .tmp，再 rename 覆盖目标文件。
     * 编辑器保存源码已用同样的做法；配置直接覆盖会在写一半被杀进程时留下截断文件，
     * 导致项目名/类型/Zig 版本全部读不出来。
     */
    private static void writeConfigAtomic(File dir, org.json.JSONObject o) throws IOException {
        File target = new File(dir, CONFIG_NAME);
        File tmp = new File(dir, CONFIG_NAME + ".tmp");
        byte[] bytes;
        try {
            bytes = o.toString(2).getBytes(StandardCharsets.UTF_8);
        } catch (org.json.JSONException e) {
            throw new IOException("配置序列化失败", e);
        }
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(bytes);
        }
        if (!tmp.renameTo(target)) {
            // 极少数文件系统不允许覆盖式 rename，退化为直接覆写
            try (FileOutputStream out = new FileOutputStream(target)) {
                out.write(bytes);
            }
            if (tmp.exists() && !tmp.delete()) tmp.deleteOnExit();
        }
        File old = new File(dir, CONFIG_OLD);
        if (old.isFile()) old.delete();
    }

    /** 新项目默认图标：从 APK 内置资源复制一份到项目根目录 icon.png。 */
    private void copyDefaultIcon(File dir) {
        try (java.io.InputStream in = getAssets().open(DEFAULT_ICON_ASSET);
             FileOutputStream out = new FileOutputStream(new File(dir, DEFAULT_ICON_FILE))) {
            byte[] buf = new byte[65536];
            int k;
            while ((k = in.read(buf)) > 0) out.write(buf, 0, k);
        } catch (IOException e) {
            // 内置图标缺失时不写文件，打包时自动沿用模板 APK 里的图标
        }
    }

    /** 长按项目 → 设置应用图标：走系统图片选择器，复制成项目根目录 icon.png。 */
    private void pickProjectIcon(File dir) {
        pendingIconDir = dir;
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("image/*");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        try {
            startActivityForResult(Intent.createChooser(i, "选择应用图标"), REQ_ICON);
        } catch (Exception e) {
            pendingIconDir = null;
            Toast.makeText(this, "无法打开图片选择器：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        // 右上角导入：选完 zip 后拷贝并解压成新项目
        if (requestCode == REQ_IMPORT_PROJECT) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                importProjectArchive(data.getData());
            }
            return;
        }
        // 导入签名：先读进内存，用户填好别名/口令校验通过后才落盘
        if (requestCode == REQ_IMPORT_KEYSTORE) {
            File dir = pendingSignProject;
            pendingSignProject = null;
            if (resultCode != RESULT_OK || data == null || data.getData() == null || dir == null) {
                return;
            }
            Uri uri = data.getData();
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new IOException("无法读取所选文件");
                byte[] bytes = readAll(in);
                if (bytes.length < 100) throw new IOException("文件太小，不是有效的签名文件");
                // 统一复制进应用私有 keys/，不再直接使用外部文件
                showKeystoreSecretDialog(dir, keystoreFileName(uri), bytes, true);
            } catch (Exception e) {
                Toast.makeText(this, "导入失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
            }
            return;
        }
        // 导出签名：把 keys/ 里的文件写到用户选定的位置（默认 下载/Download/keystore）
        if (requestCode == REQ_EXPORT_KEYSTORE) {
            String name = pendingExportName;
            pendingExportName = null;
            if (resultCode != RESULT_OK || data == null || data.getData() == null || name == null) {
                return;
            }
            try (java.io.OutputStream out =
                         getContentResolver().openOutputStream(data.getData(), "wt")) {
                if (out == null) throw new IOException("无法写入所选位置");
                out.write(KeystoreStore.read(this, name));
                Toast.makeText(this, "已导出 " + name, Toast.LENGTH_LONG).show();
            } catch (Exception e) {
                Toast.makeText(this, "导出失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
            }
            return;
        }
        // 新建对话框里选的图标：只更新预览，创建时再落盘
        if (requestCode == REQ_NEW_ICON) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                pendingNewIconUri = data.getData();
                Bitmap b = decodeUriSample(pendingNewIconUri, 128);
                if (newIconPreview != null && b != null) newIconPreview.setImageBitmap(b);
            }
            return;
        }
        if (requestCode != REQ_ICON) return;
        File dir = pendingIconDir;
        pendingIconDir = null;
        if (resultCode != RESULT_OK || data == null || data.getData() == null || dir == null) return;
        try (java.io.InputStream in = getContentResolver().openInputStream(data.getData())) {
            if (in == null) throw new IOException("无法读取所选图片");
            try (FileOutputStream out = new FileOutputStream(new File(dir, DEFAULT_ICON_FILE))) {
                byte[] buf = new byte[65536];
                int k;
                while ((k = in.read(buf)) > 0) out.write(buf, 0, k);
            }
        } catch (Exception e) {
            Toast.makeText(this, "保存图标失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }
        updateIconInConfig(dir);
        touchProject(dir);
        refresh();
        Toast.makeText(this, "图标已更新，重新编译安装后生效", Toast.LENGTH_LONG).show();
    }

    /** 只更新配置文件里的 icon 字段，保留包名/应用名（新建时打包参数不会被覆盖）。 */
    private void updateIconInConfig(File dir) {
        try {
            File f = new File(dir, CONFIG_NAME);
            if (!f.isFile()) f = new File(dir, CONFIG_OLD);
            org.json.JSONObject o = new org.json.JSONObject();
            if (f.isFile()) {
                o = new org.json.JSONObject(new String(java.nio.file.Files.readAllBytes(f.toPath()),
                        StandardCharsets.UTF_8));
            } else {
                String[] m = readMeta(dir);
                if (m[0] != null) o.put("package", m[0]);
                if (m[1] != null) o.put("appName", m[1]);
                o.put("versionName", m[4] != null ? m[4] : "1.0");
                o.put("kind", m[3] != null ? m[3] : "gui");
            }
            o.put("icon", DEFAULT_ICON_FILE);
            writeConfigAtomic(dir, o);
        } catch (Exception e) {
            Log.w(TAG, "更新项目图标配置失败：" + dir, e);
            Toast.makeText(this, "更新配置失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /** 复制 APK 内置模板到新项目：
     *  应用   → bundled/template-view（入口 + ui 绘制层 + app 示例）；
     *  游戏   → bundled/template-game（入口 + game 框架 + app 示例）；
     *  纯终端 → bundled/template-console。 */
    private boolean copyTemplate(File dir, String title, String kind) {
        String asset;
        if ("console".equals(kind)) asset = "bundled/template-console";
        else if ("view".equals(kind)) asset = "bundled/template-view";
        else asset = "bundled/template-game";
        try {
            copyAssetDir(asset, dir, title);
            return true;
        } catch (IOException e) {
            Toast.makeText(this, "复制" + kindLabel(kind) + "模板失败：" + e.getMessage(),
                    Toast.LENGTH_LONG).show();
            return false;
        }
    }

    /** 命令行 → 极简模板：按所选 Zig 版本取对应模板（0.17 起 main 签名不同）。 */
    private boolean copyMinimalTemplate(File dir, String projectName, String zigVer) {
        String folder = minimalTemplateFolder(zigVer);
        try {
            copyAssetFile("bundled/template-minimal/" + folder + "/build.zig",
                    new File(dir, "build.zig"),
                    "__PROJECT_NAME__", zigArtifactName(projectName));
            copyAssetFile("bundled/template-minimal/" + folder + "/build.zig.zon",
                    new File(dir, "build.zig.zon"), null, null);
            copyAssetFile("bundled/template-minimal/" + folder + "/src/main.zig",
                    new File(dir, "src/main.zig"), null, null);
            copyAssetFile("bundled/template-minimal/" + folder + "/src/root.zig",
                    new File(dir, "src/root.zig"), null, null);
            return true;
        } catch (IOException e) {
            Toast.makeText(this, "复制极简模板失败：" + e.getMessage(),
                    Toast.LENGTH_LONG).show();
            return false;
        }
    }

    /** 极简模板按 Zig 大版本分组：0.15 / 0.16 / 0.17+。 */
    private static String minimalTemplateFolder(String zigVer) {
        String v = zigVer == null ? "" : zigVer;
        if (v.startsWith("0.17") || v.startsWith("0.18") || v.startsWith("0.19")) {
            return "0.17.1";
        }
        if (v.startsWith("0.15")) return "0.15.2";
        return "0.16.0";
    }

    /** 复制单个 asset 文件到目标路径，可选做一次文本替换。 */
    private void copyAssetFile(String asset, File dst, String from, String to) throws IOException {
        if (dst.getParentFile() != null) dst.getParentFile().mkdirs();
        try (java.io.InputStream in = getAssets().open(asset)) {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            byte[] data = bo.toByteArray();
            if (from != null) {
                String s = new String(data, StandardCharsets.UTF_8).replace(from, to);
                data = s.getBytes(StandardCharsets.UTF_8);
            }
            try (FileOutputStream out = new FileOutputStream(dst)) {
                out.write(data);
            }
        }
    }

    /** build.zig 里的可执行文件名：只保留 ASCII 字母数字和 _-。 */
    private static String zigArtifactName(String name) {
        String s = name == null ? "" : name.trim().replaceAll("[^A-Za-z0-9_-]", "_");
        if (s.isEmpty()) s = "app";
        if (Character.isDigit(s.charAt(0))) s = "_" + s;
        return s;
    }

    /** 原生 zig 项目：创建后跳终端，在项目目录里 zig init 生成结构（不预设模板文件）。 */
    private void openTerminalForInit(File dir) {
        Intent i = new Intent(this, com.microui.zigeditor.terminal.TerminalActivity.class);
        i.putExtra(com.microui.zigeditor.terminal.TerminalActivity.EXTRA_PROJECT_DIR,
                dir.getAbsolutePath());
        i.putExtra(com.microui.zigeditor.terminal.TerminalActivity.EXTRA_AUTO_COMPILE, false);
        i.putExtra(com.microui.zigeditor.terminal.TerminalActivity.EXTRA_RUN_CMD,
                com.microui.toolchain.ProotRunner.zvmEnsureShell(
                        com.microui.toolchain.ProotRunner.zigVersionForProject(dir)) + "zig init");
        i.putExtra(com.microui.zigeditor.terminal.TerminalActivity.EXTRA_OPEN_EDITOR_AFTER_RUN, true);
        startActivity(i);
    }

    /** 项目类型显示名；未知/旧项目按游戏。 */
    static String kindLabel(String kind) {
        if ("console".equals(kind)) return "纯终端";
        if ("native".equals(kind)) return "原生zig";
        if ("view".equals(kind)) return "应用";
        if ("game".equals(kind)) return "游戏";
        return "游戏";
    }

    /** 递归复制 assets 目录；app.zig 替换标题后写入。 */
    private void copyAssetDir(String assetPath, File outDir, String title) throws IOException {
        String[] names = getAssets().list(assetPath);
        if (names == null || names.length == 0) throw new IOException("模板目录为空: " + assetPath);
        if (!outDir.isDirectory() && !outDir.mkdirs()) throw new IOException("无法创建目录: " + outDir);
        String t = title.replace("\\", "\\\\").replace("\"", "\\\"");
        for (String n : names) {
            String child = assetPath + "/" + n;
            String[] sub = getAssets().list(child);
            if (sub != null && sub.length > 0) {
                copyAssetDir(child, new File(outDir, n), title);
                continue;
            }
            try (java.io.InputStream in = getAssets().open(child)) {
                File dst = new File(outDir, n);
                if ("app.zig".equals(n)) {
                    // 小文件，读成字符串后替换标题再写回
                    java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[65536];
                    int k;
                    while ((k = in.read(buf)) > 0) bo.write(buf, 0, k);
                    String s = new String(bo.toByteArray(), StandardCharsets.UTF_8)
                            .replace("\"microui Hello\"", "\"" + t + "\"");
                    try (FileOutputStream out = new FileOutputStream(dst)) {
                        out.write(s.getBytes(StandardCharsets.UTF_8));
                    }
                } else {
                    try (FileOutputStream out = new FileOutputStream(dst)) {
                        byte[] buf = new byte[65536];
                        int k;
                        while ((k = in.read(buf)) > 0) out.write(buf, 0, k);
                    }
                }
            }
        }
    }
}
