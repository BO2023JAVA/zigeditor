package com.microui.zigeditor.terminal;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.microui.zigeditor.ThemedActivity;
import com.microui.zigeditor.ThemeSettings;
import com.microui.toolchain.AndroidToolchain;
import com.microui.toolchain.DownloadConfig;
import com.microui.toolchain.PackageJobs;
import com.microui.toolchain.PackageManager;
import com.microui.toolchain.Pkg;
import com.microui.toolchain.PkgException;
import com.microui.toolchain.ProotRunner;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 包管理器 UI。
 *
 * 状态机（由 PackageJobs 维护，跨页面重建保持）：
 *   未安装 → 排队中 → 下载中(%) → 校验中 → 安装中(解包%) → 已安装
 *                                              ↘ 失败（可重试）
 *   已安装 → 卸载中 → 已卸载
 *
 * 依赖策略：除 ubuntu-runtime 外，其他包的 manifest 声明 depends。
 * 未装依赖时条目置灰并提示；点安装会自动先装 ubuntu-runtime，装完续装目标包。
 */
public class PackagesActivity extends ThemedActivity {

    private static final int REQ_IMPORT = 11;
    private static final String PREF = "pkgs";

    private PackageManager pm;
    private PackageJobs jobs;
    private DownloadConfig cfg;

    private final List<Pkg> pkgs = new ArrayList<>();
    /** 列表实际显示的行：普通包各占一行，zig-* 全部折叠成一行。pkg == null 表示 Zig 组行。 */
    private final List<Row> rows = new ArrayList<>();
    private PkgAdapter adapter;
    private ListView list;
    private TextView status, disk;
    private ProgressBar bar;
    /** 下拉刷新的居中转圈：刷新期间显示，至少停留 600ms 以免一闪而过。 */
    private ProgressBar loading;
    private long loadingSince;
    private File manifestFile;
    private String baseUrl = "";

    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    /** 下拉刷新：列表在顶部时向下拖过阈值松手即重新拉取索引（不引入第三方下拉控件）。 */
    private float pullStartY = -1;
    private boolean pullActive;
    private boolean pullArmed;
    /** 空闲时隐藏状态行（下拉刷新过程中不隐藏，用于显示「下拉刷新/松开刷新」）。 */
    private final Runnable hideIdleStatus = () -> {
        if (!hasActiveJob() && !pullActive) status.setVisibility(View.GONE);
    };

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
                    // 手指往回上移：交还给列表滚动，本次下拉作废
                    resetPull();
                    break;
                }
                if (!pullActive && dy < dp(20)) break; // 位移太小，不算下拉
                pullActive = true;
                pullArmed = dy >= dp(72);
                ui.removeCallbacks(hideIdleStatus);
                status.setText(pullArmed ? "松开刷新" : "下拉刷新");
                status.setVisibility(View.VISIBLE);
                break;
            }
            case android.view.MotionEvent.ACTION_UP: {
                // 只有真正松手、且松手时仍超过阈值才刷新
                boolean reload = pullStartY >= 0 && (e.getY() - pullStartY) >= dp(72);
                resetPull();
                if (reload) {
                    showLoading();
                    loadIndex();
                }
                break;
            }
            case android.view.MotionEvent.ACTION_CANCEL:
                // 手势被系统取消（未真正松手）：只复位，不刷新
                resetPull();
                break;
            default:
                break;
        }
        // 不拦截触摸，保留列表原有滚动与点击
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
        if (!hasActiveJob()) status.setVisibility(View.GONE);
    }

    /** 显示列表居中的转圈动画（下拉刷新触发）。 */
    private void showLoading() {
        loadingSince = System.currentTimeMillis();
        loading.setVisibility(View.VISIBLE);
    }

    /** 收起转圈；显示不足 600ms 时补足，避免刷新太快导致动画一闪而过。 */
    private void hideLoading() {
        final long since = loadingSince;
        long delay = Math.max(0, 600 - (System.currentTimeMillis() - since));
        ui.postDelayed(() -> {
            if (loadingSince == since && loading.getVisibility() == View.VISIBLE)
                loading.setVisibility(View.GONE);
        }, delay);
    }

    private boolean hasActiveJob() {
        if (jobs == null) return false;
        for (PackageJobs.Job j : jobs.jobs()) if (j.isActive()) return true;
        return false;
    }

    private final PackageJobs.Listener onJobsChanged = () -> runOnUiThread(this::refresh);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(com.microui.zigeditor.R.layout.activity_packages);
        pm = AndroidToolchain.packages(this);
        jobs = PackageJobs.of(pm);
        cfg = loadConfig();
        manifestFile = new File(pm.root(), "manifest.json");

        list = findViewById(com.microui.zigeditor.R.id.pkg_list);
        status = findViewById(com.microui.zigeditor.R.id.pkg_status);
        disk = findViewById(com.microui.zigeditor.R.id.pkg_disk);
        bar = findViewById(com.microui.zigeditor.R.id.pkg_progress);
        loading = findViewById(com.microui.zigeditor.R.id.pkg_loading);
        adapter = new PkgAdapter();
        list.setAdapter(adapter);
        list.setOnTouchListener(pullToRefresh);
        list.setOnItemClickListener((parent, view, position, id) -> {
            Row r = rows.get(position);
            if (r.pkg == null) showZigVersions();
            else showActions(r.pkg);
        });

        findViewById(com.microui.zigeditor.R.id.pkg_env_help).setOnClickListener(v -> showEnvDetails());
        findViewById(com.microui.zigeditor.R.id.pkg_zig_top).setOnClickListener(v -> showZigTop());
        findViewById(com.microui.zigeditor.R.id.pkg_custom_import).setOnClickListener(v -> showCustomImport());
        loadZigDevProgress();

        loadIndex();
    }

    @Override
    protected void onResume() {
        super.onResume();
        jobs.addListener(onJobsChanged);
        refresh(); // 页面重建后立刻按当前任务状态恢复显示，不归零
    }

    @Override
    protected void onPause() {
        jobs.removeListener(onJobsChanged);
        super.onPause();
    }

    /** Zig 0.18.0 里程碑进度（来自 Codeberg milestones），为空表示未获取到，不显示进度条。 */
    private String zigDevText = "";
    private int zigDevPct;

    /** 「浏览 Zig 项目」弹窗；连点时挡住重复弹出。 */
    private AlertDialog zigTopDialog;

    /** 弹窗里的两个页签：GitHub 上的 Zig 项目 / Zig 官方仓库（Codeberg）。 */
    private static final String[] ZIG_TAB_TITLES = {"GitHub 项目", "Zig 仓库"};
    private static final String[] ZIG_TAB_URLS = {
            "https://github.com/search?q=zig+language%3AZig&type=repositories&l=Zig",
            "https://codeberg.org/ziglang/zig"
    };

    /** 弹窗内嵌 WebView + 顶部页签，链接都在弹窗内打开。 */
    private void showZigTop() {
        if (zigTopDialog != null && zigTopDialog.isShowing()) return;

        android.webkit.WebView web = new android.webkit.WebView(this);
        android.webkit.WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setLoadWithOverviewMode(true);
        ws.setUseWideViewPort(true);
        ws.setBuiltInZoomControls(true);
        ws.setDisplayZoomControls(false);
        ws.setMixedContentMode(android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        // 页签行（等宽两栏）+ 底部分割线
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        final TextView[] tabViews = new TextView[ZIG_TAB_TITLES.length];
        for (int i = 0; i < ZIG_TAB_TITLES.length; i++) {
            TextView t = new TextView(this);
            t.setText(ZIG_TAB_TITLES[i]);
            t.setTextSize(14);
            t.setGravity(android.view.Gravity.CENTER);
            t.setPadding(0, dp(10), 0, dp(10));
            tabs.addView(t, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            tabViews[i] = t;
        }
        box.addView(tabs, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View tabLine = new View(this);
        tabLine.setBackgroundColor(ThemeSettings.color(this, com.microui.zigeditor.R.attr.palette_outline_variant));
        box.addView(tabLine, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        ProgressBar loading = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        loading.setMax(100);
        box.addView(loading, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        int height = (int) (getResources().getDisplayMetrics().heightPixels * 0.65f);
        box.addView(web, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height));

        for (int i = 0; i < tabViews.length; i++) {
            final int idx = i;
            tabViews[i].setOnClickListener(v -> selectZigTab(tabViews, web, idx));
        }

        web.setWebChromeClient(new android.webkit.WebChromeClient() {
            @Override
            public void onProgressChanged(android.webkit.WebView view, int progress) {
                loading.setProgress(progress);
                loading.setVisibility(progress >= 100 ? View.GONE : View.VISIBLE);
            }
        });
        web.setWebViewClient(new android.webkit.WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(android.webkit.WebView view,
                                                    android.webkit.WebResourceRequest request) {
                String scheme = request.getUrl().getScheme();
                if (scheme != null && !"http".equals(scheme) && !"https".equals(scheme)) {
                    // 非 http(s) 链接（如 baiduboxapp://）交给系统，没对应 App 就留在当前页
                    try {
                        startActivity(new android.content.Intent(
                                android.content.Intent.ACTION_VIEW, request.getUrl()));
                    } catch (Exception ignored) {
                    }
                    return true;
                }
                return false;
            }
        });
        selectZigTab(tabViews, web, 0);

        zigTopDialog = new AlertDialog.Builder(this)
                .setTitle("Zig 项目")
                .setView(box)
                .setPositiveButton("关闭", null)
                .create();
        zigTopDialog.setOnDismissListener(d -> {
            web.stopLoading();
            web.destroy();
            zigTopDialog = null;
        });
        zigTopDialog.show();
    }

    /** 切换页签：选中项加粗 + 主题色，并让 WebView 载入对应页面。 */
    private void selectZigTab(TextView[] tabViews, android.webkit.WebView web, int idx) {
        int accent = ThemeSettings.color(this, com.microui.zigeditor.R.attr.palette_primary);
        int normal = ThemeSettings.color(this, com.microui.zigeditor.R.attr.palette_on_surface_variant);
        for (int i = 0; i < tabViews.length; i++) {
            boolean on = i == idx;
            tabViews[i].setTextColor(on ? accent : normal);
            tabViews[i].setTypeface(null, on
                    ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
        }
        web.loadUrl(ZIG_TAB_URLS[idx]);
    }

    // ---------------------------------------------------------------- 配置

    private DownloadConfig loadConfig() {
        DownloadConfig c = new DownloadConfig();
        try (InputStream in = getAssets().open("download-config.json")) {
            byte[] buf = new byte[4096];
            int n = 0, r;
            while ((r = in.read(buf, n, buf.length - n)) > 0) n += r;
            c = DownloadConfig.fromJson(new String(buf, 0, n, StandardCharsets.UTF_8));
        } catch (IOException ignored) { }
        SharedPreferences p = prefs();
        c.mirrorPrefix = p.getString("mirror", "").trim();
        long ct = p.getLong("connectTimeout", c.connectTimeoutMs);
        long rt = p.getLong("readTimeout", c.readTimeoutMs);
        c.connectTimeoutMs = ct;
        c.readTimeoutMs = rt;
        return c;
    }

    // ---------------------------------------------------------------- 索引

    private void loadIndex() {
        String repo = prefs().getString("repo", "");
        if (!repo.isEmpty()) {
            busy(true, "拉取索引: " + repo);
            new Thread(() -> {
                try {
                    pm.fetchIndex(repo, cfg, null);
                    File cached = new File(pm.cache(), "manifest.json");
                    String json = new String(Files.readAllBytes(cached.toPath()), StandardCharsets.UTF_8);
                    Files.write(manifestFile.toPath(), json.getBytes(StandardCharsets.UTF_8));
                    runOnUiThread(() -> {
                        parseAndShow(json);
                        busy(false, "索引已更新（多源下载已启用）");
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> busy(false, "索引拉取失败：" + e.getMessage() + "（可改用本地导入）"));
                }
            }, "index").start();
            return;
        }
        try {
            boolean refreshed = syncBundledManifest();
            if (refreshed) clearObsoleteFailures();
            // 本地索引静默刷新：不占用状态行，parseAndShow → refresh 负责重绘并收起提示
            parseAndShow(new String(Files.readAllBytes(manifestFile.toPath()), StandardCharsets.UTF_8));
        } catch (Exception e) {
            busy(false, "读取索引失败：" + e.getMessage());
        }
    }

    /**
     * 内置索引随 APK 升级而更新。此前只在 manifest.json 不存在时复制 assets，
     * 升级 APK 后设备会永久停留在旧索引（旧索引只有占位 GitHub 地址 + 单源，
     * 结果是每个包都「所有下载源均失败」）。因此使用内置索引时每次对比内容，
     * 不一致就覆盖。远程索引（配置了 repo）不受影响。
     */
    private boolean syncBundledManifest() throws IOException {
        byte[] bundled = readAsset("packages-manifest.json");
        if (manifestFile.isFile()
                && java.util.Arrays.equals(Files.readAllBytes(manifestFile.toPath()), bundled)) {
            return false;
        }
        manifestFile.getParentFile().mkdirs();
        Files.write(manifestFile.toPath(), bundled);
        return true;
    }

    /** 索引换新后，失败记录引用的是旧索引的源（如占位 GitHub 地址），清掉以免继续显示误导文案。 */
    private void clearObsoleteFailures() {
        for (PackageJobs.Job j : jobs.jobs())
            if (j.phase == PackageJobs.Phase.FAILED) jobs.clearFailure(j.id);
    }

    private byte[] readAsset(String asset) throws IOException {
        try (InputStream in = getAssets().open(asset)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    private void parseAndShow(String json) {
        try {
            JSONObject o = new JSONObject(json);
            JSONObject repo = o.optJSONObject("repo");
            baseUrl = repo == null ? "" : repo.optString("baseUrl", "");
            pkgs.clear();
            // 只列本机 ABI 适配的包（arm64 真机看 arm64 条目，雷电等 x86_64 模拟器看 x64 条目）
            for (Pkg p : Pkg.parseIndex(json))
                if (ProotRunner.abiSupported(this, p.abi)) pkgs.add(p);
            refresh();
            hideLoading();
        } catch (Exception e) {
            busy(false, "索引格式错误：" + e.getMessage());
        }
    }

    // ---------------------------------------------------------------- 状态

    private enum UiState { NOT_INSTALLED, QUEUED, DOWNLOADING, PAUSED, VERIFYING, INSTALLING, INSTALLED, UPDATE, FAILED, UNINSTALLED }

    private UiState stateOf(Pkg p) {
        PackageJobs.Job j = jobs.job(p.id);
        if (j != null) {
            switch (j.phase) {
                case QUEUED: return UiState.QUEUED;
                case DOWNLOADING: return UiState.DOWNLOADING;
                case PAUSED: return UiState.PAUSED;
                case VERIFYING: return UiState.VERIFYING;
                case INSTALLING: return UiState.INSTALLING;
                case FAILED: return UiState.FAILED;
                // UNINSTALLED 可能是上次卸载中断留下的过期记录（文件其实还在），
                // 不能让它盖住真实的安装状态，继续按磁盘检查
                case UNINSTALLED: break;
                default: break;
            }
        }
        String iv = pm.installedVersion(p.id);
        if (iv != null) return iv.equals(p.version) ? UiState.INSTALLED : UiState.UPDATE;
        // 卸载过但还没「完全删除」：保留在列表里，方便继续清理
        if (j != null && j.phase == PackageJobs.Phase.UNINSTALLED) return UiState.UNINSTALLED;
        return UiState.NOT_INSTALLED;
    }

    /** 未安装的缺失依赖 id 列表（如未装 ubuntu-runtime）。 */
    private List<String> missingDeps(Pkg p) {
        List<String> out = new ArrayList<>();
        for (String dep : p.depends) if (!pm.isInstalled(dep, null)) out.add(dep);
        return out;
    }

    /** 依赖在前、目标在后的安装链；已装的跳过。 */
    private List<Pkg> chainFor(Pkg target) {
        List<Pkg> out = new ArrayList<>();
        collectDeps(target, out, new HashSet<>());
        if (!pm.isInstalled(target.id, target.version)) out.add(target);
        return out;
    }

    private void collectDeps(Pkg p, List<Pkg> out, Set<String> seen) {
        for (String dep : p.depends) {
            if (!seen.add(dep)) continue;
            Pkg dp = find(dep);
            if (dp == null) continue;
            collectDeps(dp, out, seen);
            if (!pm.isInstalled(dep, null)) out.add(dp);
        }
    }

    private Pkg find(String id) {
        for (Pkg p : pkgs) if (p.id.equals(id)) return p;
        return null;
    }

    /** 磁盘统计很慢（几万个文件递归），后台算好后一次性刷新，refresh 本身不得触碰目录树。 */
    private volatile String diskText = "";
    /** 运行环境细则（架构/当前 Zig/目录/占用/已安装明细），仅在问号弹窗中展示。 */
    private volatile String envDetail = "";
    private volatile Map<String, String> usageCache = java.util.Collections.emptyMap();
    private volatile boolean diskComputing;

    private void updateDiskAsync() {
        if (diskComputing) return;
        diskComputing = true;
        new Thread(() -> {
            long total = pm.totalDiskUsage();
            Map<String, String> usage = new HashMap<>();
            StringBuilder detail = new StringBuilder();
            detail.append("设备架构：").append(ProotRunner.isX86(this) ? "x86_64" : "arm64-v8a");
            String cur = ProotRunner.zigCurrentVersion(this);
            detail.append("\n当前 Zig：").append(cur.isEmpty() ? "未安装" : cur);
            detail.append("\n包根目录：").append(pm.root().getAbsolutePath());
            detail.append("\n磁盘占用：").append(PackageManager.fmtBytes(total));
            List<String> installed = pm.listInstalled();
            if (!installed.isEmpty()) {
                detail.append("\n\n已安装（").append(installed.size()).append("）");
                for (String id : installed) {
                    String size = PackageManager.fmtBytes(pm.diskUsage(id));
                    detail.append('\n').append(pm.describe(id)).append("\n  磁盘占用 ").append(size);
                    if (pm.installedVersion(id) != null) usage.put(id, size);
                }
            }
            diskText = "磁盘占用 " + PackageManager.fmtBytes(total);
            envDetail = detail.toString();
            usageCache = usage;
            diskComputing = false;
            runOnUiThread(() -> {
                disk.setText(diskText);
                // 细则弹窗已打开时，统计完成即回填内容
                if (envDialogText != null) envDialogText.setText(envDetail);
                adapter.notifyDataSetChanged();
            });
        }, "disk").start();
    }

    /** 运行环境细则弹窗中的文本视图；统计未完成时先占位，完成后回填。 */
    private TextView envDialogText;

    /** 问号弹窗：运行环境与各包磁盘占用细则（不再铺在包管理页里），下载源入口也收在这里。 */
    private void showEnvDetails() {
        String text = envDetail.isEmpty() ? "正在统计磁盘占用…" : envDetail;
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(13);
        tv.setTextColor(com.microui.zigeditor.ThemeSettings.color(this,
                com.microui.zigeditor.R.attr.palette_on_surface));
        tv.setLineSpacing(dp(4), 1f);
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        sv.setPadding(dp(24), dp(8), dp(24), dp(8));
        sv.addView(tv);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("运行环境")
                .setView(sv)
                .setNeutralButton("下载源", (d, w) -> editRepo())
                .setPositiveButton("关闭", null)
                .create();
        envDialogText = tv;
        dialog.setOnDismissListener(d -> envDialogText = null);
        dialog.show();
    }

    private void refresh() {
        rebuildRows();
        adapter.notifyDataSetChanged();
        disk.setText(diskText);
        updateDiskAsync();

        PackageJobs.Job active = null;
        PackageJobs.Job paused = null;
        for (PackageJobs.Job j : jobs.jobs()) {
            if (j.isActive()) { active = j; break; }
            if (j.phase == PackageJobs.Phase.PAUSED) paused = j;
        }
        if (active == null && paused != null) {
            bar.setVisibility(ProgressBar.VISIBLE);
            status.setVisibility(View.VISIBLE);
            if (paused.total > 0) {
                bar.setIndeterminate(false);
                bar.setMax(1000);
                bar.setProgress((int) (1000L * paused.done / paused.total));
            } else {
                bar.setIndeterminate(true);
            }
            status.setText(paused.id + " · " + PackageJobs.fmtProgress(paused));
            return;
        }
        if (active != null) {
            status.setText(active.id + " · " + PackageJobs.fmtProgress(active));
            status.setVisibility(View.VISIBLE);
            bar.setVisibility(ProgressBar.VISIBLE);
            if (active.total > 0) {
                bar.setIndeterminate(false);
                bar.setMax(1000);
                bar.setProgress((int) (1000L * active.done / active.total));
            } else {
                bar.setIndeterminate(true);
            }
        } else {
            // 空闲时不占一行（原来的「就绪」提示已去掉），只在有临时消息或下拉时显示
            bar.setVisibility(ProgressBar.GONE);
            if (!pullActive) status.setVisibility(View.GONE);
        }
        if (importing) updateImportStatus(); // 导入进度常驻，优先于任务提示
    }

    // ---------------------------------------------------------------- 行视图

    /** 聚合行：所有 zig-* 版本折叠成一行，点开再选具体版本。 */
    private static final class Row {
        final Pkg pkg;
        Row(Pkg pkg) { this.pkg = pkg; }
    }

    private void rebuildRows() {
        rows.clear();
        boolean zigAdded = false;
        Set<String> listed = new HashSet<>();
        for (Pkg p : pkgs) {
            listed.add(p.id);
            if (isZig(p)) {
                if (!zigAdded) { rows.add(new Row(null)); zigAdded = true; }
                continue;
            }
            rows.add(new Row(p));
        }
        // 本地导入/索引外的包也要显示，否则导入完成后列表里找不到
        for (String id : pm.listInstalled()) {
            if (listed.contains(id) || ProotRunner.isZigPackageId(id)) continue;
            if (id.equals("ubuntu-runtime") || id.equals("ubuntu-runtime-x64")) continue;
            String ver = pm.installedVersion(id);
            if (ver == null) continue;
            Pkg p = new Pkg();
            p.id = id;
            p.name = id;
            p.version = ver;
            rows.add(new Row(p));
        }
        // 卸载后尚未「完全删除」的包：保留占位行，直到用户彻底清掉
        for (PackageJobs.Job j : jobs.jobs()) {
            if (j.phase != PackageJobs.Phase.UNINSTALLED) continue;
            String id = j.id;
            if (listed.contains(id) || ProotRunner.isZigPackageId(id)) continue;
            if (id.equals("ubuntu-runtime") || id.equals("ubuntu-runtime-x64")) continue;
            if (pm.installedVersion(id) != null) continue;
            listed.add(id);
            Pkg p = new Pkg();
            p.id = id;
            p.name = id;
            p.version = j.version == null ? "" : j.version;
            rows.add(new Row(p));
        }
    }

    private final class PkgAdapter extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }
        @Override public Pkg getItem(int i) { return rows.get(i).pkg; }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int position, View convert, ViewGroup parent) {
            View v = convert != null ? convert
                    : getLayoutInflater().inflate(com.microui.zigeditor.R.layout.item_package, parent, false);
            Row row = rows.get(position);
            if (row.pkg == null) return zigRowView(v);

            Pkg p = row.pkg;
            TextView title = v.findViewById(com.microui.zigeditor.R.id.pkg_row_title);
            TextView st = v.findViewById(com.microui.zigeditor.R.id.pkg_row_status);
            ProgressBar pb = v.findViewById(com.microui.zigeditor.R.id.pkg_row_bar);
            // 开发进度条只用于 Zig 组行，复用视图时普通包必须隐藏
            v.findViewById(com.microui.zigeditor.R.id.pkg_row_dev).setVisibility(View.GONE);

            UiState s = stateOf(p);
            PackageJobs.Job job = jobs.job(p.id);
            List<String> missing = missingDeps(p);
            boolean blocked = !missing.isEmpty() && (s == UiState.NOT_INSTALLED || s == UiState.FAILED);

            title.setText(p.name + "  (" + p.id + " " + p.version + ")");
            st.setText(statusLine(p, s, job, missing));

            boolean active = s == UiState.QUEUED || s == UiState.DOWNLOADING
                    || s == UiState.PAUSED || s == UiState.VERIFYING || s == UiState.INSTALLING;
            if (active && job != null && job.total > 0) {
                pb.setVisibility(View.VISIBLE);
                pb.setIndeterminate(false);
                pb.setMax(1000);
                pb.setProgress((int) (1000L * job.done / job.total));
            } else {
                pb.setVisibility(View.GONE);
            }

            // 未装且缺前置依赖 → 置灰
            v.setAlpha(blocked ? 0.45f : 1f);
            title.setTextColor(com.microui.zigeditor.ThemeSettings.color(PackagesActivity.this,
                    s == UiState.FAILED ? com.microui.zigeditor.R.attr.palette_error
                    : blocked ? com.microui.zigeditor.R.attr.palette_on_surface_variant
                    : com.microui.zigeditor.R.attr.palette_on_surface));
            return v;
        }
    }

    private String statusLine(Pkg p, UiState s, PackageJobs.Job job, List<String> missing) {
        switch (s) {
            case DOWNLOADING: case VERIFYING: case INSTALLING: case QUEUED: case PAUSED:
                return PackageJobs.fmtProgress(job);
            case FAILED:
                return "失败（可重试）：" + (job == null ? "" : job.error)
                        + (missing.isEmpty() ? "" : "\n需先安装 " + joinIds(missing));
            case UNINSTALLED:
                return "已卸载 · 点开可完全删除";
            case UPDATE:
                return "可更新 " + pm.installedVersion(p.id) + " → " + p.version
                        + "（" + PackageManager.fmtBytes(p.size) + "）";
            case INSTALLED: {
                String usage = usageCache.get(p.id);
                String cur = isZig(p) && ProotRunner.zigCurrentId(this).equals(p.id) ? " · 当前使用" : "";
                return "已安装 v" + pm.installedVersion(p.id) + (usage == null ? "" : " · " + usage) + cur;
            }
            default:
                if (!missing.isEmpty()) return "需先安装 " + joinIds(missing) + "（点安装将自动安装）";
                return "未安装 · 包大小 " + PackageManager.fmtBytes(p.size)
                        + (p.urls.isEmpty() ? "" : " · " + p.urls.size() + " 个下载源");
        }
    }

    // ---------------------------------------------------------------- Zig 组行

    /** Zig 组行：显示当前版本与已装数量，有下载任务时显示进度。 */
    private View zigRowView(View v) {
        TextView title = v.findViewById(com.microui.zigeditor.R.id.pkg_row_title);
        TextView st = v.findViewById(com.microui.zigeditor.R.id.pkg_row_status);
        ProgressBar pb = v.findViewById(com.microui.zigeditor.R.id.pkg_row_bar);

        title.setText("Zig 工具链  (多版本)");
        st.setText(zigGroupStatus());
        PackageJobs.Job job = zigJob();
        if (job != null && job.total > 0) {
            pb.setVisibility(ProgressBar.VISIBLE);
            pb.setIndeterminate(false);
            pb.setMax(1000);
            pb.setProgress((int) (1000L * job.done / job.total));
        } else {
            pb.setVisibility(ProgressBar.GONE);
        }
        v.setAlpha(1f);
        title.setTextColor(com.microui.zigeditor.ThemeSettings.color(this,
                com.microui.zigeditor.R.attr.palette_on_surface));

        View dev = v.findViewById(com.microui.zigeditor.R.id.pkg_row_dev);
        if (zigDevText.isEmpty()) {
            dev.setVisibility(View.GONE);
        } else {
            ((TextView) v.findViewById(com.microui.zigeditor.R.id.pkg_row_dev_text)).setText(zigDevText);
            ((ProgressBar) v.findViewById(com.microui.zigeditor.R.id.pkg_row_dev_bar)).setProgress(zigDevPct);
            dev.setVisibility(View.VISIBLE);
        }
        return v;
    }

    /** 拉取 Codeberg 上 Zig 0.18.0 milestone 的 issue 完成情况并显示里程碑进度条；网络失败或没有该里程碑时保持隐藏。 */
    private void loadZigDevProgress() {
        new Thread(() -> {
            try {
                java.net.HttpURLConnection conn = (java.net.HttpURLConnection) new java.net.URL(
                        "https://codeberg.org/api/v1/repos/ziglang/zig/milestones?state=open&limit=50")
                        .openConnection();
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);
                String json;
                try (java.io.InputStream in = conn.getInputStream()) {
                    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    json = out.toString("UTF-8");
                } finally {
                    conn.disconnect();
                }
                org.json.JSONArray arr = new org.json.JSONArray(json);
                for (int i = 0; i < arr.length(); i++) {
                    org.json.JSONObject m = arr.getJSONObject(i);
                    if (!"0.18.0".equals(m.optString("title"))) continue;
                    int open = m.optInt("open_issues");
                    int closed = m.optInt("closed_issues");
                    int total = open + closed;
                    if (total <= 0) return;
                    zigDevPct = Math.round(closed * 100f / total);
                    zigDevText = "0.18.0 里程碑 " + closed + "/" + total + "（" + zigDevPct + "%）";
                    runOnUiThread(() -> {
                        if (!isFinishing() && !isDestroyed()) adapter.notifyDataSetChanged();
                    });
                    return;
                }
            } catch (Exception ignored) {
                // 拉取失败不打扰用户，仅不显示进度条
            }
        }).start();
    }

    /** 索引里的所有 zig 版本，新版本在前。 */
    private List<Pkg> zigPkgs() {
        List<Pkg> out = new ArrayList<>();
        // 索引里同一版本常同时有 arm64 与 x64 两条，只显示本机 ABI 可用的那条，
        // 否则会出现「两个 0.17.1，一个已安装、一个还让你下载」的困惑
        for (Pkg p : pkgs)
            if (isZig(p) && ProotRunner.isZigIdForThisDevice(this, p.id)) out.add(p);
        out.sort((a, b) -> cmpVersion(b.version, a.version));
        return out;
    }

    private static int cmpVersion(String a, String b) {
        String[] x = a.split("\\."), y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int xi = i < x.length ? num(x[i]) : 0;
            int yi = i < y.length ? num(y[i]) : 0;
            if (xi != yi) return xi - yi;
        }
        return 0;
    }

    private static int num(String s) {
        try { return Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return 0; }
    }

    /** zig 包上正在跑或暂停的任务（优先进行中）。 */
    private PackageJobs.Job zigJob() {
        PackageJobs.Job paused = null;
        for (PackageJobs.Job j : jobs.jobs()) {
            if (!ProotRunner.isZigPackageId(j.id)) continue;
            if (j.isActive()) return j;
            if (j.phase == PackageJobs.Phase.PAUSED) paused = j;
        }
        return paused;
    }

    private String zigGroupStatus() {
        PackageJobs.Job job = zigJob();
        if (job != null) return job.id + " · " + PackageJobs.fmtProgress(job);
        List<Pkg> zig = zigPkgs();
        String curId = ProotRunner.zigCurrentId(this);
        String curVer = "";
        int installed = 0;
        for (Pkg p : zig) {
            if (pm.installedVersion(p.id) == null) continue;
            installed++;
            if (curId.equals(p.id)) curVer = p.version;
        }
        if (curVer.isEmpty() && !curId.isEmpty()) curVer = curId + "（索引外）";
        if (!curVer.isEmpty())
            return "当前 " + curVer + (installed > 1 ? " · 已装 " + installed + " 个版本" : "")
                    + " · 点此切换或下载";
        if (installed > 0) return "已安装 " + installed + " 个版本（未指定当前）· 点此选择";
        return "未安装 · 点此选择版本（" + zig.size() + " 个可选）";
    }

    /** 展开 Zig 组：每个版本一行，已装的点开切换/卸载，未装的点开下载。 */
    private void showZigVersions() {
        final List<Pkg> zig = zigPkgs();
        if (zig.isEmpty()) {
            Toast.makeText(this, "索引里没有 Zig 条目", Toast.LENGTH_LONG).show();
            return;
        }
        String curId = ProotRunner.zigCurrentId(this);
        List<String> labels = new ArrayList<>();
        for (Pkg p : zig) {
            UiState s = stateOf(p);
            PackageJobs.Job job = jobs.job(p.id);
            String inv = pm.installedVersion(p.id);
            String note;
            if (inv != null) note = curId.equals(p.id) ? "当前使用" : "已安装，点此切换/卸载";
            else if (s == UiState.FAILED) note = "下载失败，点此重试";
            else if (s == UiState.QUEUED || s == UiState.DOWNLOADING || s == UiState.PAUSED
                    || s == UiState.VERIFYING || s == UiState.INSTALLING)
                note = PackageJobs.fmtProgress(job);
            else note = "可下载 " + PackageManager.fmtBytes(p.size);
            labels.add(p.version + "    " + note);
        }
        new AlertDialog.Builder(this)
                .setTitle("Zig 版本")
                .setItems(labels.toArray(new String[0]), (d, which) -> showActions(zig.get(which)))
                // 本地导入只服务 Zig 官方包，入口收进版本弹窗
                .setNeutralButton("本地导入", (d, w) -> pickArchive())
                .setNegativeButton("关闭", null)
                .show();
    }

    // ---------------------------------------------------------------- 操作

    private void showActions(Pkg p) {
        UiState s = stateOf(p);
        List<String> items = new ArrayList<>();
        switch (s) {
            case FAILED: items.add("重试"); break;
            case INSTALLED:
                if (isZig(p) && !ProotRunner.zigCurrentId(this).equals(p.id))
                    items.add("设为当前版本");
                items.add("卸载");
                items.add("完全删除");
                break;
            case UPDATE:
                items.add("更新");
                items.add("卸载");
                items.add("完全删除");
                break;
            case QUEUED: case DOWNLOADING:
                items.add("暂停下载");
                items.add("取消下载");
                break;
            case PAUSED:
                items.add("继续下载");
                items.add("取消下载");
                break;
            case UNINSTALLED:
                // 卸载后仍保留一行，直到「完全删除」；能从索引下载的还能重装
                if (!PackageManager.sources(p, baseUrl, cfg).isEmpty()) items.add("安装");
                items.add("完全删除");
                break;
            case VERIFYING: case INSTALLING: break;
            default:
                items.add("安装");
                // 已卸载但安装包还留着时，允许单独删掉缓存
                if (pm.hasCached(p)) items.add("删除安装包");
                break;
        }
        items.add("详情");
        new AlertDialog.Builder(this)
                .setTitle(isZig(p) ? "Zig " + p.version : p.id + "  " + p.version)
                .setItems(items.toArray(new String[0]), (d, which) -> {
                    String act = items.get(which);
                    switch (act) {
                        case "详情": showDetails(p); break;
                        case "安装": case "更新": startInstall(p); break;
                        case "重试": startRetry(p); break;
                        case "卸载": confirmUninstall(p); break;
                        case "完全删除": case "删除安装包": confirmPurge(p); break;
                        case "暂停下载": jobs.pause(p.id); refresh(); break;
                        case "设为当前版本": setZigCurrent(p); break;
                        case "继续下载": jobs.resume(chainFor(p), baseUrl, cfg); refresh(); break;
                        case "取消下载": confirmCancel(p); break;
                        default: break;
                    }
                })
                .show();
    }

    private static boolean isZig(Pkg p) {
        return ProotRunner.isZigPackageId(p.id);
    }

    /** zig 多版本切换：写 state/zig-current 标记，终端/编译下次启动即用该版本。 */
    private void setZigCurrent(Pkg p) {
        try {
            ProotRunner.setZigCurrentId(this, p.id);
            Toast.makeText(this, "已切换：" + p.id + "（终端下次启动生效）", Toast.LENGTH_LONG).show();
        } catch (IOException e) {
            Toast.makeText(this, "切换失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
        refresh();
    }

    /** 取消下载：进行中的会中断读流，排队/暂停中的直接清理，并删除已下载分片。 */
    private void confirmCancel(final Pkg p) {
        new AlertDialog.Builder(this)
                .setTitle("取消下载")
                .setMessage("取消 " + p.id + " 的下载？已下载的临时分片会一并删除。")
                .setPositiveButton("取消下载", (d, w) -> { jobs.cancel(p); refresh(); })
                .setNegativeButton("继续下载", null)
                .show();
    }

    /** 详情：固定标签列的简洁键值表（名称/版本/大小/状态/依赖/下载源）。 */
    private void showDetails(Pkg p) {
        List<String> missing = missingDeps(p);
        String installed = pm.installedVersion(p.id);
        int sources = PackageManager.sources(p, baseUrl, cfg).size();

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(4), dp(24), dp(4));
        addDetailRow(box, "名称", p.name == null || p.name.isEmpty() ? p.id : p.name);
        addDetailRow(box, "标识", p.id);
        addDetailRow(box, "版本", p.version);
        addDetailRow(box, "大小", PackageManager.fmtBytes(p.size));
        addDetailRow(box, "格式", p.format + " / " + p.mode);
        addDetailRow(box, "状态", installed == null ? "未安装" : "已安装 v" + installed);
        addDetailRow(box, "依赖", p.depends.isEmpty() ? "无" : joinIds(p.depends));
        addDetailRow(box, "下载源", sources + " 个");
        if (!missing.isEmpty())
            addDetailRow(box, "提示", "需先安装 " + joinIds(missing) + "（点安装会自动处理）");
        if (!p.notes.isEmpty())
            addDetailRow(box, "说明", p.notes);

        new AlertDialog.Builder(this)
                .setTitle("详情")
                .setView(box)
                .setPositiveButton("关闭", null)
                .show();
    }

    private void addDetailRow(LinearLayout box, String label, String value) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(6), 0, dp(6));
        TextView k = new TextView(this);
        k.setText(label);
        k.setTextSize(12);
        k.setTextColor(com.microui.zigeditor.ThemeSettings.color(this,
                com.microui.zigeditor.R.attr.palette_on_surface_variant));
        k.setWidth(dp(56));
        TextView v = new TextView(this);
        v.setText(value);
        v.setTextSize(13);
        v.setTextColor(com.microui.zigeditor.ThemeSettings.color(this,
                com.microui.zigeditor.R.attr.palette_on_surface));
        v.setLayoutParams(new LinearLayout.LayoutParams(0,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(k);
        row.addView(v);
        box.addView(row);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void startInstall(final Pkg p) {
        if (p.url.isEmpty() && p.urls.isEmpty()) {
            Toast.makeText(this, "该包没有下载地址，请用「本地导入」", Toast.LENGTH_LONG).show();
            return;
        }
        PackageJobs.Job running = jobs.job(p.id);
        if (running != null && running.isActive()) {
            Toast.makeText(this, "该包已在安装队列中", Toast.LENGTH_SHORT).show();
            return;
        }
        List<Pkg> chain = chainFor(p);
        List<Pkg> deps = new ArrayList<>(chain);
        deps.remove(p);
        String msg = deps.isEmpty()
                ? "安装 " + p.id + "（" + PackageManager.fmtBytes(p.size) + "）"
                : "将先安装前置包 " + idsOf(deps) + "，再自动续装 " + p.id + "。\n\n是否继续？";
        if (deps.isEmpty()) {
            install(chain);
        } else {
            new AlertDialog.Builder(this).setTitle("需要前置依赖").setMessage(msg)
                    .setPositiveButton("继续", (d, w) -> install(chain))
                    .setNegativeButton("取消", null).show();
        }
    }

    private void startRetry(final Pkg p) {
        List<Pkg> chain = chainFor(p);
        jobs.retry(chain, baseUrl, cfg);
    }

    private void install(List<Pkg> chain) {
        jobs.installChain(chain, baseUrl, cfg);
        refresh();
    }

    private static String idsOf(List<Pkg> l) {
        StringBuilder sb = new StringBuilder();
        for (Pkg p : l) { if (sb.length() > 0) sb.append(" + "); sb.append(p.id); }
        return sb.toString();
    }

    private static String joinIds(List<String> l) {
        StringBuilder sb = new StringBuilder();
        for (String s : l) { if (sb.length() > 0) sb.append(", "); sb.append(s); }
        return sb.toString();
    }

    private void confirmUninstall(final Pkg p) {
        List<String> dependents = new ArrayList<>();
        for (Pkg other : pkgs)
            if (other.depends.contains(p.id) && pm.isInstalled(other.id, null)) dependents.add(other.id);
        String msg = "卸载 " + p.id + "？";
        if (!dependents.isEmpty()) msg += "\n\n注意：" + dependents + " 依赖它，卸载后将变为「需先安装」状态。";
        msg += "\n\n已下载的安装包会保留，重装时无需联网；要连安装包一起删除请用「完全删除」。";
        new AlertDialog.Builder(this).setTitle("卸载").setMessage(msg)
                .setPositiveButton("卸载", (d, w) -> jobs.uninstall(p.id))
                .setNegativeButton("取消", null).show();
    }

    /** 完全删除：卸载已安装文件，并删除已下载的安装包缓存。 */
    private void confirmPurge(final Pkg p) {
        boolean installed = pm.installedVersion(p.id) != null;
        boolean cached = pm.hasCached(p);
        StringBuilder msg = new StringBuilder("将删除：");
        if (installed) msg.append("\n· 已安装的文件与安装记录");
        if (cached) msg.append("\n· 已下载的安装包 ").append(p.id).append('-').append(p.version)
                .append('.').append(p.format);
        if (!installed && !cached) msg.append("\n· 已卸载的包记录");
        msg.append("\n\n下次安装需要重新下载或重新导入，确定吗？");
        new AlertDialog.Builder(this)
                .setTitle(installed || stateOf(p) == UiState.UNINSTALLED ? "完全删除" : "删除安装包")
                .setMessage(msg.toString())
                .setPositiveButton("删除", (d, w) -> {
                    Toast.makeText(this, "正在删除…", Toast.LENGTH_SHORT).show();
                    jobs.purge(p);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 自定义包导入入口：先说明格式要求，再选文件。 */
    private void showCustomImport() {
        new AlertDialog.Builder(this)
                .setTitle("导入自定义包")
                .setMessage("支持 .tar.gz / .tar.xz / .zip。\n\n"
                        + "包根目录需有 pkg.json（至少 id、version），可执行文件放在 bin/ 下。"
                        + "安装后自动挂到 /pkgs/<id> 并加入 PATH，终端里直接敲命令即可。")
                .setPositiveButton("选择文件", (d, w) -> doPickArchive())
                .setNeutralButton("制作说明", (d, w) -> showCustomPkgHelp())
                .setNegativeButton("取消", null)
                .show();
    }

    /** 自定义包格式与用法说明（含 pkg.json 模板，可一键复制）。 */
    private void showCustomPkgHelp() {
        String json = "{\n"
                + "  \"id\": \"my-tool\",\n"
                + "  \"name\": \"我的工具\",\n"
                + "  \"version\": \"1.0.0\",\n"
                + "  \"install\": \"unpack\",\n"
                + "  \"format\": \"tar.gz\"\n"
                + "}";
        String help = "目录结构（压缩包根目录）：\n"
                + "my-tool/\n"
                + "├─ pkg.json\n"
                + "├─ bin/\n"
                + "│  └─ mytool        ← 可执行文件\n"
                + "└─ share/           ← 可选，程序按 /pkgs/my-tool/share 读取\n\n"
                + "pkg.json（最小内容）：\n" + json + "\n\n"
                + "打包（tar 会保留可执行权限）：\n"
                + "tar czf my-tool-1.0.0.tar.gz -C my-tool .\n\n"
                + "安装后：\n"
                + "· 解压到 pkgs/my-tool，容器内路径 /pkgs/my-tool\n"
                + "· bin/ 自动加入 PATH，终端直接敲 mytool\n"
                + "· 编译命令里也能直接调用 mytool\n\n"
                + "注意：\n"
                + "· id 不能以 zig- 开头，也不能是 ubuntu-runtime\n"
                + "· zip 也支持，安装时会自动补可执行权限\n"
                + "· 程序依赖的 .so 要自带，建议静态链接（musl）";

        TextView tv = new TextView(this);
        tv.setText(help);
        tv.setTextSize(12);
        tv.setTextIsSelectable(true);
        tv.setTypeface(Typeface.MONOSPACE);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        tv.setPadding(pad, pad, pad, pad);
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);

        new AlertDialog.Builder(this)
                .setTitle("自定义包说明")
                .setView(sv)
                .setPositiveButton("复制 pkg.json", (d, w) -> {
                    android.content.ClipboardManager cm =
                            (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("pkg.json", json));
                    Toast.makeText(this, "已复制 pkg.json 模板", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("知道了", null)
                .show();
    }

    private void pickArchive() {
        String arch = ProotRunner.isX86(this) ? "x86_64-linux" : "aarch64-linux";
        String msg = "请选择与本机 CPU 架构匹配的 Zig 压缩包：\n\n"
                + "当前设备主 ABI：" + (ProotRunner.isX86(this) ? "x86_64" : "arm64-v8a")
                + "\n建议下载 Zig 官方 " + arch + " 版本的 tar.xz 包。\n\n"
                + "如果架构不匹配，安装后将无法在 proot 内运行 zig。";
        new AlertDialog.Builder(this)
                .setTitle("本地导入 Zig")
                .setMessage(msg)
                .setPositiveButton("选择文件", (d, w) -> doPickArchive())
                .setNegativeButton("取消", null)
                .show();
    }

    private void doPickArchive() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        startActivityForResult(i, REQ_IMPORT);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_IMPORT || res != RESULT_OK || data == null || data.getData() == null) return;
        startImport(data.getData(), false);
    }

    /** 从选中的文件开始导入；overwrite=true 表示同版本已存在、用户确认覆盖。 */
    private void startImport(final Uri uri, final boolean overwrite) {
        busy(true, "导入 " + uri.getLastPathSegment());
        importing = true;
        importMsg = "准备导入…";
        importDone = 0;
        importTotal = -1;
        updateImportStatus();
        new Thread(() -> {
            try {
                String name = uri.getLastPathSegment();
                if (name == null) name = "import.bin";
                name = name.substring(name.lastIndexOf('/') + 1);
                File dst = new File(pm.cache(), "import-" + System.currentTimeMillis() + "-" + name);

                long total = -1;
                try (android.content.res.AssetFileDescriptor afd =
                             getContentResolver().openAssetFileDescriptor(uri, "r")) {
                    if (afd != null) total = afd.getLength();
                } catch (Exception ignored) { }

                importStep("读取文件…", 0, total);
                long copied = 0;
                try (InputStream in = getContentResolver().openInputStream(uri);
                     FileOutputStream out = new FileOutputStream(dst)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        copied += n;
                        importStep("读取文件 " + PackageManager.fmtBytes(copied)
                                + (total > 0 ? " / " + PackageManager.fmtBytes(total) : ""), copied, total);
                    }
                }

                importStep("校验并解包（包较大时需要一会儿）…", 0, -1);
                Pkg p;
                try {
                    p = pm.importLocal(dst, (pkg, done, tot) -> { },
                            (entry, done, tot) -> importStep("解包 " + entry, done, tot), overwrite);
                } finally {
                    // 导入用的临时副本不再需要，避免在缓存里留一份大包
                    dst.delete();
                }
                // Zig 包导入后直接切换为当前版本，不再多弹一次「是否切换」
                boolean isZigPkg = ProotRunner.isZigPackageId(p.id)
                        && ProotRunner.isZigIdForThisDevice(this, p.id);
                boolean switched = isZigPkg && ProotRunner.useZigVersion(this, p.version);
                String msg = "已导入 " + p.id + " " + p.version + (switched ? "，已设为当前版本" : "");
                if (!isZigPkg) {
                    JSONObject st = pm.readState(p.id);
                    File target = st == null ? null : new File(st.optString("target", ""));
                    if (target != null && new File(target, "bin").isDirectory())
                        msg += "，可在终端直接运行 /pkgs/" + p.id + "/bin 里的命令";
                }
                final String done = msg;
                runOnUiThread(() -> {
                    importing = false;
                    Toast.makeText(this, done, Toast.LENGTH_LONG).show();
                    busy(false, done);
                    loadIndex();
                });
            } catch (PackageManager.AlreadyInstalledException e) {
                runOnUiThread(() -> askOverwriteImport(uri, e));
            } catch (Exception e) {
                String msg = e instanceof PkgException ? ((PkgException) e).detail()
                        : (e.getMessage() == null ? e.toString() : e.getMessage());
                pm.log("本地导入失败: " + msg);
                runOnUiThread(() -> {
                    importing = false;
                    Toast.makeText(this, "导入失败：" + msg, Toast.LENGTH_LONG).show();
                    busy(false, "导入失败：" + msg);
                });
            }
        }, "import").start();
    }

    /** 同版本已安装：内容一致就提示无需导入，不一致则询问是否覆盖重装。 */
    private void askOverwriteImport(final Uri uri, final PackageManager.AlreadyInstalledException e) {
        importing = false;
        refresh();
        String msg = e.identical
                ? e.id + " " + e.version + " 已安装，且包内容完全一致，不需要重复导入。"
                : e.id + " " + e.version + " 已安装。\n\n重新导入会用这个包覆盖现有文件（相当于重装），确定吗？";
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle("已安装相同版本")
                .setMessage(msg)
                .setNegativeButton(e.identical ? "知道了" : "取消", null);
        if (!e.identical) b.setPositiveButton("覆盖重装", (d, w) -> startImport(uri, true));
        b.show();
    }

    // ---------------------------------------------------------------- 导入进度

    private long importLastUi;
    /** 是否正在本地导入；为 true 时顶部状态行常驻显示进度。 */
    private volatile boolean importing;
    private volatile String importMsg = "";
    private volatile long importDone, importTotal;

    /** 顶部状态行常驻显示导入进度（替代原来的进度弹窗）。 */
    private void updateImportStatus() {
        if (!importing) return;
        status.setText("正在导入 · " + importMsg);
        status.setVisibility(View.VISIBLE);
        bar.setVisibility(ProgressBar.VISIBLE);
        if (importTotal > 0) {
            bar.setIndeterminate(false);
            bar.setMax(1000);
            bar.setProgress((int) Math.min(1000L, 1000L * importDone / importTotal));
        } else {
            bar.setIndeterminate(true);
        }
    }

    /** 后台线程调用：节流后更新顶部进度（total <= 0 表示进度未知）。 */
    private void importStep(String msg, long done, long total) {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - importLastUi < 120) return;
        importLastUi = now;
        importMsg = msg;
        importDone = done;
        importTotal = total;
        runOnUiThread(this::updateImportStatus);
    }

    // ---------------------------------------------------------------- UI 工具

    private void busy(boolean running, String msg) {
        ui.removeCallbacks(hideIdleStatus);
        status.setText(msg);
        status.setVisibility(View.VISIBLE);
        if (!running) hideLoading();
        if (running) {
            bar.setVisibility(ProgressBar.VISIBLE);
        } else if (!jobs.jobs().isEmpty()) {
            // 有后台任务时保持进度条（refresh 会接管显示）
        } else {
            // 临时提示（索引已更新/失败原因等）显示几秒后自动收起，避免常驻一行
            bar.setVisibility(ProgressBar.GONE);
            ui.postDelayed(hideIdleStatus, 5000);
        }
    }

    private void editRepo() {
        EditText repo = new EditText(this);
        repo.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        repo.setHint("索引地址 https://.../manifest.json（留空用内置）");
        repo.setText(prefs().getString("repo", ""));

        EditText mirror = new EditText(this);
        mirror.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        mirror.setHint("镜像前缀（可选，如 https://mirrors.tuna.tsinghua.edu.cn/xxx/）");
        mirror.setText(prefs().getString("mirror", ""));

        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        box.setPadding(32, 16, 32, 0);
        TextView l1 = new TextView(this); l1.setText("索引地址");
        TextView l2 = new TextView(this); l2.setText("镜像前缀");
        box.addView(l1); box.addView(repo); box.addView(l2); box.addView(mirror);

        new AlertDialog.Builder(this).setTitle("下载源配置")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    prefs().edit()
                            .putString("repo", repo.getText().toString().trim())
                            .putString("mirror", mirror.getText().toString().trim())
                            .apply();
                    cfg = loadConfig();
                    loadIndex();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private SharedPreferences prefs() {
        return getSharedPreferences(PREF, MODE_PRIVATE);
    }

}
