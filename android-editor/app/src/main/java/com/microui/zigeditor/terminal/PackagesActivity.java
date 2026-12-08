package com.microui.zigeditor.terminal;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.view.Gravity;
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

import com.microui.zigeditor.R;
import com.microui.zigeditor.ThemedActivity;
import com.microui.zigeditor.ThemeSettings;
import com.microui.toolchain.AndroidToolchain;
import com.microui.toolchain.ArchiveExtractor;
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
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 包管理：上方「核心」= Ubuntu 运行时 + zvm；下方「自定义」= pkgs/ 下带 meta.json 的标准包。
 * 标准包结构：pkgs/&lt;id&gt;/meta.json + bundle/；卸载即删除整个包文件夹。
 */
public class PackagesActivity extends ThemedActivity {

    private static final int REQ_IMPORT = 11;
    private static final int REQ_EXPORT = 12;
    private static final String PREF = "pkgs";

    private PackageManager pm;
    private PackageJobs jobs;
    private DownloadConfig cfg;

    /** manifest 里的核心包（Ubuntu / zvm）。 */
    private final List<Pkg> corePkgs = new ArrayList<>();
    /** pkgs/ 下扫描出的自定义包。 */
    private final List<Pkg> customPkgs = new ArrayList<>();
    private final List<Row> rows = new ArrayList<>();
    private PkgAdapter adapter;
    private ListView list;
    private TextView status, disk;
    private ProgressBar bar, loading;
    private long loadingSince;
    private File manifestFile;
    private String baseUrl = "";

    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    private float pullStartY = -1;
    private boolean pullActive;
    private final Runnable hideIdleStatus = () -> {
        if (!hasActiveJob() && !pullActive) status.setVisibility(View.GONE);
    };

    /** zvm 安装完成后自动进终端下载 Zig。 */
    private boolean autoZvmTerminal;
    private Pkg pendingExport;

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
            if (r.pkg != null) showActions(r.pkg);
        });

        findViewById(com.microui.zigeditor.R.id.pkg_env_help).setOnClickListener(v -> showEnvDetails());
        findViewById(com.microui.zigeditor.R.id.pkg_terminal).setOnClickListener(v -> openTerminal());
        findViewById(com.microui.zigeditor.R.id.pkg_zig_projects).setOnClickListener(v -> {
            Intent i = new Intent(this, WebViewActivity.class);
            i.putExtra(WebViewActivity.EXTRA_URL, WebViewActivity.ZIG_PROJECTS_URL);
            startActivity(i);
        });
        findViewById(com.microui.zigeditor.R.id.pkg_custom_import).setOnClickListener(v -> showCustomImport());

        loadIndex();
    }

    @Override
    protected void onResume() {
        super.onResume();
        jobs.addListener(onJobsChanged);
        refresh();
        checkZvmAutoTerminal();
    }

    @Override
    protected void onPause() {
        jobs.removeListener(onJobsChanged);
        super.onPause();
    }

    private final PackageJobs.Listener onJobsChanged = () -> runOnUiThread(() -> {
        checkZvmAutoTerminal();
        refresh();
    });

    /** zvm 装完自动跳终端执行 zvm i 0.16.0（安装后自动成为当前版本）。 */
    private void checkZvmAutoTerminal() {
        if (!autoZvmTerminal) return;
        PackageJobs.Job j = jobs.job(ProotRunner.zvmPackageId(this));
        if (j == null || j.phase != PackageJobs.Phase.DONE) return;
        autoZvmTerminal = false;
        openTerminalWith(zvmMirrorPrefix() + "zvm i 0.16.0 && zvm use 0.16");
    }

    /**
     * zvm 会随机打乱社区镜像，可能先撞上很慢的源。安装前换成 App 内置的本地镜像列表，
     * 只保留实测快的镜像；官方源仍由 zvm 自动作为最后兜底。
     */
    private String zvmMirrorPrefix() {
        String url = ZvmMirrorServer.url(this);
        return url == null ? "" : "zvm mirrorlist " + url + " && ";
    }

    // ---------------------------------------------------------------- 配置与索引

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
        c.connectTimeoutMs = p.getLong("connectTimeout", c.connectTimeoutMs);
        c.readTimeoutMs = p.getLong("readTimeout", c.readTimeoutMs);
        return c;
    }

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
                        busy(false, "索引已更新");
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> busy(false, "索引拉取失败：" + e.getMessage()));
                }
            }, "index").start();
            return;
        }
        try {
            syncBundledManifest();
            parseAndShow(new String(Files.readAllBytes(manifestFile.toPath()), StandardCharsets.UTF_8));
        } catch (Exception e) {
            busy(false, "读取索引失败：" + e.getMessage());
        }
    }

    /** 内置索引随 APK 升级更新：内容不一致就覆盖（远程索引不受影响）。 */
    private void syncBundledManifest() throws IOException {
        byte[] bundled = readAsset("packages-manifest.json");
        if (manifestFile.isFile()
                && java.util.Arrays.equals(Files.readAllBytes(manifestFile.toPath()), bundled)) return;
        manifestFile.getParentFile().mkdirs();
        Files.write(manifestFile.toPath(), bundled);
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
            corePkgs.clear();
            for (Pkg p : Pkg.parseIndex(json)) {
                if (!p.core || !ProotRunner.abiSupported(this, p.abi)) continue;
                corePkgs.add(p);
            }
            if (corePkgs.isEmpty()) addFallbackCorePkgs();
            refresh();
            hideLoading();
        } catch (Exception e) {
            busy(false, "索引格式错误：" + e.getMessage());
        }
    }

    /** 索引损坏时也保证核心两项可见（没有下载地址，只用于提示重新配置索引）。 */
    private void addFallbackCorePkgs() {
        boolean x86 = ProotRunner.isX86(this);
        Pkg ubuntu = new Pkg();
        ubuntu.id = x86 ? ProotRunner.ROOTFS_ID_X64 : ProotRunner.ROOTFS_ID;
        ubuntu.name = "Ubuntu 运行时";
        ubuntu.core = true;
        corePkgs.add(ubuntu);
        Pkg zvm = new Pkg();
        zvm.id = ProotRunner.zvmPackageId(this);
        zvm.name = "zvm (Zig 版本管理)";
        zvm.core = true;
        corePkgs.add(zvm);
    }

    // ---------------------------------------------------------------- 列表

    private static final class Row {
        final String header;
        final Pkg pkg;

        Row(String header, Pkg pkg) {
            this.header = header;
            this.pkg = pkg;
        }
    }

    private void refresh() {
        customPkgs.clear();
        for (Pkg p : pm.scanPackages()) {
            if (p.core || isCoreId(p.id)) continue;
            customPkgs.add(p);
        }
        rows.clear();
        rows.add(new Row("核心", null));
        for (Pkg p : corePkgs) rows.add(new Row(null, p));
        rows.add(new Row("自定义" + (customPkgs.isEmpty() ? "（导入的包会出现在这里）" : ""), null));
        for (Pkg p : customPkgs) rows.add(new Row(null, p));

        adapter.notifyDataSetChanged();
        disk.setText(diskText);
        updateDiskAsync();
        refreshProgress();
    }

    private void refreshProgress() {
        PackageJobs.Job active = null;
        PackageJobs.Job paused = null;
        for (PackageJobs.Job j : jobs.jobs()) {
            if (j.isActive()) { active = j; break; }
            if (j.phase == PackageJobs.Phase.PAUSED) paused = j;
        }
        PackageJobs.Job show = active != null ? active : paused;
        if (show == null) {
            bar.setVisibility(ProgressBar.GONE);
            if (!pullActive) status.setVisibility(View.GONE);
            return;
        }
        status.setVisibility(View.VISIBLE);
        status.setText(show.id + " · " + PackageJobs.fmtProgress(show));
        bar.setVisibility(ProgressBar.VISIBLE);
        if (show.total > 0) {
            bar.setIndeterminate(false);
            bar.setMax(1000);
            bar.setProgress((int) (1000L * show.done / show.total));
        } else {
            bar.setIndeterminate(true);
        }
    }

    private boolean hasActiveJob() {
        for (PackageJobs.Job j : jobs.jobs()) if (j.isActive()) return true;
        return false;
    }

    private enum UiState { NOT_INSTALLED, BUSY, INSTALLED, FAILED }

    private UiState stateOf(Pkg p) {
        PackageJobs.Job j = jobs.job(p.id);
        if (j != null) {
            if (j.isActive() || j.phase == PackageJobs.Phase.PAUSED) return UiState.BUSY;
            if (j.phase == PackageJobs.Phase.FAILED) return UiState.FAILED;
        }
        return pm.installedVersion(p.id) != null ? UiState.INSTALLED : UiState.NOT_INSTALLED;
    }

    private static boolean isCoreId(String id) {
        for (String core : PackageManager.CORE_IDS) if (core.equals(id)) return true;
        return false;
    }

    private static boolean isZvm(Pkg p) {
        return p.id.startsWith("zvm");
    }

    private final class PkgAdapter extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int i) { return rows.get(i).pkg; }
        @Override public long getItemId(int i) { return i; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int i) { return rows.get(i).pkg == null ? 0 : 1; }

        @Override
        public View getView(int position, View convert, ViewGroup parent) {
            Row row = rows.get(position);
            if (row.pkg == null) return headerView(row.header);
            View v = convert != null && convert.getTag() != null ? convert
                    : getLayoutInflater().inflate(com.microui.zigeditor.R.layout.item_package, parent, false);
            v.setTag(Boolean.TRUE);

            Pkg p = row.pkg;
            TextView title = v.findViewById(com.microui.zigeditor.R.id.pkg_row_title);
            TextView st = v.findViewById(com.microui.zigeditor.R.id.pkg_row_status);
            ProgressBar pb = v.findViewById(com.microui.zigeditor.R.id.pkg_row_bar);
            v.findViewById(com.microui.zigeditor.R.id.pkg_row_dev).setVisibility(View.GONE);

            UiState s = stateOf(p);
            PackageJobs.Job job = jobs.job(p.id);
            title.setText(p.name == null || p.name.isEmpty() ? p.id : p.name);
            st.setText(statusLine(p, s, job));
            if (s == UiState.BUSY && job != null && job.total > 0) {
                pb.setVisibility(ProgressBar.VISIBLE);
                pb.setIndeterminate(false);
                pb.setMax(1000);
                pb.setProgress((int) (1000L * job.done / job.total));
            } else {
                pb.setVisibility(ProgressBar.GONE);
            }
            v.setAlpha(1f);
            title.setTextColor(ThemeSettings.color(PackagesActivity.this,
                    s == UiState.FAILED ? com.microui.zigeditor.R.attr.palette_error
                            : com.microui.zigeditor.R.attr.palette_on_surface));
            return v;
        }
    }

    private View headerView(String text) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(10), 0, dp(4));
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(12);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setTextColor(ThemeSettings.color(this, com.microui.zigeditor.R.attr.palette_primary));
        box.addView(tv);
        View line = new View(this);
        line.setBackgroundColor(ThemeSettings.color(this,
                com.microui.zigeditor.R.attr.palette_outline_variant));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1);
        lp.topMargin = dp(6);
        box.addView(line, lp);
        return box;
    }

    private String statusLine(Pkg p, UiState s, PackageJobs.Job job) {
        switch (s) {
            case BUSY:
                return PackageJobs.fmtProgress(job);
            case FAILED:
                return "失败（可重试）：" + (job == null ? "" : job.error);
            case INSTALLED: {
                String v = pm.installedVersion(p.id);
                if (isZvm(p)) {
                    String cur = ProotRunner.zigCurrentVersion(PackagesActivity.this);
                    int n = ProotRunner.installedZigVersions(PackagesActivity.this).size();
                    return "已安装 v" + v + " · Zig " + (cur.isEmpty() ? "未安装" : cur)
                            + (n > 1 ? " · 已装 " + n + " 个版本" : "") + " · 点此管理";
                }
                return "已安装 v" + v
                        + (!isCoreId(p.id) && p.size > 0 ? " · " + PackageManager.fmtBytes(p.size) : "");
            }
            default:
                if (p.urls.isEmpty() && p.url.isEmpty())
                    return "未安装 · 未配置下载地址";
                return "未安装" + (p.size > 0 ? " · " + PackageManager.fmtBytes(p.size) : "");
        }
    }

    // ---------------------------------------------------------------- 操作

    private Pkg findPkg(String id) {
        for (Pkg p : corePkgs) if (p.id.equals(id)) return p;
        for (Pkg p : customPkgs) if (p.id.equals(id)) return p;
        return null;
    }

    private List<Pkg> chainFor(Pkg target) {
        List<Pkg> out = new ArrayList<>();
        collectDeps(target, out, new HashSet<>());
        if (pm.installedVersion(target.id) == null) out.add(target);
        return out;
    }

    private void collectDeps(Pkg p, List<Pkg> out, Set<String> seen) {
        for (String dep : p.depends) {
            if (!seen.add(dep)) continue;
            Pkg dp = findPkg(dep);
            if (dp == null) continue;
            collectDeps(dp, out, seen);
            if (pm.installedVersion(dep) == null) out.add(dp);
        }
    }

    private void showActions(Pkg p) {
        UiState s = stateOf(p);
        List<String> items = new ArrayList<>();
        switch (s) {
            case FAILED:
                items.add("重试");
                break;
            case BUSY: {
                PackageJobs.Job j = jobs.job(p.id);
                if (j != null && j.phase == PackageJobs.Phase.PAUSED) items.add("继续下载");
                else items.add("暂停下载");
                items.add("取消下载");
                break;
            }
            case INSTALLED:
                if (isZvm(p)) items.add("Zig 版本");
                if (!isCoreId(p.id)) items.add("导出包");
                items.add("卸载");
                break;
            default:
                items.add("安装");
                break;
        }
        items.add("详情");
        new AlertDialog.Builder(this)
                .setTitle(p.name == null || p.name.isEmpty() ? p.id : p.name)
                .setItems(items.toArray(new String[0]), (d, which) -> {
                    String act = items.get(which);
                    switch (act) {
                        case "安装":
                        case "重试":
                            startInstall(p);
                            break;
                        case "卸载":
                            confirmUninstall(p);
                            break;
                        case "暂停下载":
                            jobs.pause(p.id);
                            refresh();
                            break;
                        case "继续下载":
                            jobs.resume(chainFor(p), baseUrl, cfg);
                            refresh();
                            break;
                        case "取消下载":
                            jobs.cancel(p);
                            refresh();
                            break;
                        case "Zig 版本":
                            showZvmVersions();
                            break;
                        case "导出包":
                            exportPackage(p);
                            break;
                        case "详情":
                            showDetails(p);
                            break;
                        default:
                            break;
                    }
                })
                .show();
    }

    private void startInstall(Pkg p) {
        if (p.urls.isEmpty() && p.url.isEmpty() && p.selfHosted.isEmpty()) {
            Toast.makeText(this, "该包没有下载地址，请检查包索引", Toast.LENGTH_LONG).show();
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
        if (deps.isEmpty()) {
            install(chain);
            return;
        }
        StringBuilder names = new StringBuilder();
        for (Pkg d : deps) {
            if (names.length() > 0) names.append("、");
            names.append(d.id);
        }
        new AlertDialog.Builder(this)
                .setTitle("需要前置包")
                .setMessage("将先安装 " + names + "，再安装 " + p.id + "。")
                .setPositiveButton("继续", (d, w) -> install(chain))
                .setNegativeButton("取消", null)
                .show();
    }

    private void install(List<Pkg> chain) {
        for (Pkg p : chain) if (isZvm(p)) autoZvmTerminal = true;
        jobs.installChain(chain, baseUrl, cfg);
        refresh();
    }

    private void confirmUninstall(Pkg p) {
        new AlertDialog.Builder(this)
                .setTitle("卸载")
                .setMessage("删除 " + p.id + " 整个包文件夹？\n\n"
                        + (isZvm(p) ? "已下载的 Zig 版本会保留在 Ubuntu 里。" : "包内容会被全部删除。"))
                .setPositiveButton("删除", (d, w) -> {
                    jobs.uninstall(p.id);
                    refresh();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 可选 Zig 版本；0.16.0 是装好 zvm 后自动下载的默认版本。 */
    private static final String[] ZVM_VERSIONS = {"0.17.1", "0.16.0", "0.15.2"};
    private static final String MILESTONE_URL = "https://codeberg.org/ziglang/zig";
    private static final String MILESTONE_API =
            "https://codeberg.org/api/v1/repos/ziglang/zig/milestones?state=open&limit=50";

    /** 版本列表 + 0.18.0 里程碑进度条（进度每次打开实时拉取）。 */
    private void showZvmVersions() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(8), dp(24), dp(8));

        LinearLayout milestone = new LinearLayout(this);
        milestone.setOrientation(LinearLayout.VERTICAL);
        milestone.setPadding(0, dp(8), 0, dp(10));

        TextView mTitle = new TextView(this);
        mTitle.setText("0.18.0  里程碑进度 获取中…");
        mTitle.setTextSize(15);
        mTitle.setTextColor(ThemeSettings.color(this, R.attr.palette_on_surface));
        milestone.addView(mTitle);

        ProgressBar bar = new ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setIndeterminate(true);
        int accent = ThemeSettings.color(this, R.attr.palette_primary);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(accent));
        bar.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(accent));
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(6));
        barLp.topMargin = dp(6);
        milestone.addView(bar, barLp);

        milestone.setOnClickListener(v -> openMilestone());
        box.addView(milestone);

        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Zig 版本（zvm）")
                .setView(sv)
                .setNegativeButton("关闭", null)
                .create();
        final java.util.Set<String> installed = new java.util.HashSet<>(
                ProotRunner.installedZigVersions(this));
        int onSurface = ThemeSettings.color(this, R.attr.palette_on_surface);
        for (String v : ZVM_VERSIONS) {
            final boolean isInstalled = installed.contains(v);
            TextView item = new TextView(this);
            if (isInstalled) {
                SpannableString label = new SpannableString(v + "  已安装");
                label.setSpan(new ForegroundColorSpan(onSurface), 0, v.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                label.setSpan(new ForegroundColorSpan(accent), v.length(), label.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                label.setSpan(new RelativeSizeSpan(0.78f), v.length(), label.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                item.setText(label);
            } else {
                item.setText(v);
            }
            item.setTextSize(16);
            item.setTextColor(onSurface);
            item.setPadding(0, dp(14), 0, dp(14));
            item.setOnClickListener(x -> {
                dialog.dismiss();
                if (!isInstalled) {
                    openTerminalWith(zvmMirrorPrefix() + "zvm i " + v + " && zvm use " + v);
                    return;
                }
                new AlertDialog.Builder(this)
                        .setTitle("Zig " + v)
                        .setItems(new String[]{"使用", "卸载"}, (d2, which) -> {
                            if (which == 0) openTerminalWith("zvm use " + v);
                            else confirmUninstallZig(v);
                        })
                        .show();
            });
            box.addView(item);
        }
        dialog.show();
        loadMilestone(mTitle, bar);
    }

    /** 卸载已安装的 Zig 版本（zvm uninstall），只删该版本，其他版本与项目不受影响。 */
    private void confirmUninstallZig(String v) {
        new AlertDialog.Builder(this)
                .setTitle("卸载 Zig " + v)
                .setMessage("删除 ~/.zvm/" + v + "？\n其他版本和已创建的项目不受影响。")
                .setPositiveButton("卸载", (d, w) -> openTerminalWith("zvm uninstall " + v))
                .setNegativeButton("取消", null)
                .show();
    }

    private void openMilestone() {
        Intent i = new Intent(this, WebViewActivity.class);
        i.putExtra(WebViewActivity.EXTRA_URL, MILESTONE_URL);
        i.putExtra(WebViewActivity.EXTRA_TITLE, "Codeberg Zig源码");
        startActivity(i);
    }

    /** Codeberg API 取 0.18.0 里程碑的 closed/total，进度条与标题同步更新。 */
    private void loadMilestone(final TextView title, final ProgressBar bar) {
        new Thread(() -> {
            int closed = -1, total = -1;
            String name = "0.18.0";
            try {
                java.net.HttpURLConnection c = (java.net.HttpURLConnection)
                        new java.net.URL(MILESTONE_API).openConnection();
                c.setConnectTimeout(10000);
                c.setReadTimeout(10000);
                c.setRequestProperty("User-Agent", "ZigEditor");
                try {
                    if (c.getResponseCode() != 200)
                        throw new IOException("HTTP " + c.getResponseCode());
                    StringBuilder sb = new StringBuilder();
                    try (InputStream in = c.getInputStream()) {
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) > 0) sb.append(new String(buf, 0, n,
                                StandardCharsets.UTF_8));
                    }
                    org.json.JSONArray arr = new org.json.JSONArray(sb.toString());
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject m = arr.getJSONObject(i);
                        String t = m.optString("title", "");
                        if (t.startsWith("0.18")) {
                            name = t;
                            closed = m.optInt("closed_issues", 0);
                            total = closed + m.optInt("open_issues", 0);
                            break;
                        }
                    }
                } finally {
                    c.disconnect();
                }
                final int fc = closed, ft = total;
                final String fn = name;
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    bar.setIndeterminate(false);
                    if (ft > 0) {
                        int pct = Math.round(fc * 100f / ft);
                        bar.setProgress(pct);
                        title.setText(fn + "  里程碑进度 " + pct + "%（" + fc + "/" + ft + "）");
                    } else {
                        bar.setVisibility(View.GONE);
                        title.setText(fn + "  里程碑进度 暂无数据");
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    bar.setVisibility(View.GONE);
                    title.setText("0.18.0  里程碑进度 获取失败");
                });
            }
        }, "milestone").start();
    }

    private void showDetails(Pkg p) {
        StringBuilder sb = new StringBuilder();
        sb.append("标识：").append(p.id).append('\n');
        sb.append("版本：").append(p.version.isEmpty() ? "未知" : p.version).append('\n');
        String iv = pm.installedVersion(p.id);
        sb.append("状态：").append(iv == null ? "未安装" : "已安装 v" + iv).append('\n');
        sb.append("目录：").append(pm.packageDir(p.id).getAbsolutePath()).append('\n');
        if (iv != null) sb.append("大小：").append(PackageManager.fmtBytes(p.size)).append('\n');
        if (!p.depends.isEmpty()) {
            sb.append("前置：");
            for (int i = 0; i < p.depends.size(); i++) {
                if (i > 0) sb.append("、");
                sb.append(p.depends.get(i));
            }
            sb.append('\n');
        }
        if (!p.notes.isEmpty()) sb.append("\n").append(p.notes);

        TextView tv = new TextView(this);
        tv.setText(sb.toString());
        tv.setTextSize(13);
        tv.setTextIsSelectable(true);
        tv.setTextColor(ThemeSettings.color(this, com.microui.zigeditor.R.attr.palette_on_surface));
        tv.setLineSpacing(dp(4), 1f);
        ScrollView sv = new ScrollView(this);
        sv.setPadding(dp(24), dp(8), dp(24), dp(8));
        sv.addView(tv);
        new AlertDialog.Builder(this).setTitle("详情").setView(sv)
                .setPositiveButton("关闭", null).show();
    }

    // ---------------------------------------------------------------- 导入 / 导出

    private void showCustomImport() {
        new AlertDialog.Builder(this)
                .setTitle("导入自定义包")
                .setMessage("支持 zip / tar / tar.gz / tar.xz。\n\n"
                        + "【包内容】\n"
                        + "自定义包一般是给终端加命令：可执行文件放 bin/ 或包根目录，"
                        + "导入后即可直接运行。\n"
                        + "zip 不保留权限位，只有 bin/ 下的文件会自动补执行权限，"
                        + "所以用 zip 时建议把命令放 bin/。\n\n"
                        + "【meta.json】\n"
                        + "可选：包根目录带 meta.json 会直接使用，没有则自动生成；"
                        + "导入前会弹出内容供你确认或修改（id、名称、版本）。\n\n"
                        + "【导入后结构】\n"
                        + "pkgs 是应用私有目录里的包管理文件夹。\n"
                        + "pkgs/my-tool/\n"
                        + "├─ meta.json    包信息\n"
                        + "└─ bundle/      原包内容按原目录结构解压\n"
                        + "   ├─ bin/      （如果有）命令目录，自动加入 PATH\n"
                        + "   └─ ...       没有 bin/ 时使用 bundle/ 根目录\n\n"
                        + "包会显示在「自定义」列表，卸载即删除整个包目录。")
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

    private void exportPackage(Pkg p) {
        pendingExport = p;
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/zip");
        i.putExtra(Intent.EXTRA_TITLE, p.id + "-" + p.version + ".zip");
        startActivityForResult(i, REQ_EXPORT);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) {
            pendingExport = null;
            return;
        }
        if (req == REQ_IMPORT) startImport(data.getData());
        else if (req == REQ_EXPORT) doExport(data.getData());
    }

    private void doExport(final Uri uri) {
        final Pkg p = pendingExport;
        pendingExport = null;
        if (p == null) return;
        busy(true, "导出 " + p.id + "…");
        new Thread(() -> {
            try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                if (out == null) throw new IOException("无法写入所选文件");
                pm.exportPackage(p.id, out);
                runOnUiThread(() -> busy(false, "已导出 " + p.id + ".zip"));
            } catch (Exception e) {
                runOnUiThread(() -> busy(false, "导出失败：" + e.getMessage()));
            }
        }, "export").start();
    }

    /** 先把文件复制到缓存，再读取 meta.json 交给用户确认/编辑。 */
    private void startImport(final Uri uri) {
        busy(true, "读取包…");
        importing = true;
        importMsg = "准备导入…";
        importDone = 0;
        importTotal = -1;
        updateImportStatus();
        new Thread(() -> {
            File dst = null;
            try {
                String name = uri.getLastPathSegment();
                if (name == null) name = "import.bin";
                name = name.substring(name.lastIndexOf('/') + 1);
                dst = new File(pm.cache(), "import-" + System.currentTimeMillis() + "-" + name);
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
                        importStep("读取 " + PackageManager.fmtBytes(copied)
                                + (total > 0 ? " / " + PackageManager.fmtBytes(total) : ""), copied, total);
                    }
                }
                String format = PackageManager.formatOf(name);
                String metaText;
                try {
                    byte[] b = ArchiveExtractor.readMember(dst, format, "meta.json");
                    metaText = new String(b, StandardCharsets.UTF_8);
                } catch (Exception e) {
                    metaText = defaultMetaJson();
                }
                final File file = dst;
                final String text = metaText;
                runOnUiThread(() -> {
                    importing = false;
                    busy(false, "确认包信息");
                    showMetaEditor(file, text);
                });
            } catch (Exception e) {
                if (dst != null) dst.delete();
                String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                runOnUiThread(() -> {
                    importing = false;
                    Toast.makeText(this, "读取失败：" + msg, Toast.LENGTH_LONG).show();
                    busy(false, "读取失败：" + msg);
                });
            }
        }, "import-read").start();
    }

    /** 包里没有 meta.json 时给一份默认内容，id 带随机数字避免重名。 */
    private String defaultMetaJson() {
        java.util.Random r = new java.util.Random();
        String id;
        do {
            id = "my-tool" + (1000 + r.nextInt(9000));
        } while (pm.packageDir(id).exists());
        return "{\n  \"id\": \"" + id + "\",\n  \"name\": \"" + id + "\",\n"
                + "  \"version\": \"1.0.0\"\n}";
    }

    /** 可编辑的 meta.json 确认框；确定后按编辑后的内容导入。 */
    private void showMetaEditor(final File archive, String text) {
        EditText edit = new EditText(this);
        edit.setText(text);
        edit.setTextSize(12);
        edit.setTypeface(Typeface.MONOSPACE);
        edit.setGravity(Gravity.TOP | Gravity.START);
        edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        edit.setMinLines(10);
        ScrollView sv = new ScrollView(this);
        sv.setPadding(dp(20), dp(8), dp(20), dp(8));
        sv.addView(edit);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("确认 meta.json")
                .setView(sv)
                .setPositiveButton("导入", null)
                .setNegativeButton("取消", (d, w) -> archive.delete())
                .create();
        dialog.setOnCancelListener(d -> archive.delete());
        dialog.setOnShowListener(x -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    try {
                        Pkg meta = Pkg.fromJson(new JSONObject(edit.getText().toString()));
                        if (meta.id == null || !meta.id.matches("[A-Za-z0-9._-]+"))
                            throw new IllegalArgumentException(
                                    "id 只能包含字母、数字、点、下划线、短横线");
                        for (String core : PackageManager.CORE_IDS)
                            if (core.equals(meta.id))
                                throw new IllegalArgumentException(meta.id + " 是核心包 id");
                        dialog.dismiss();
                        checkAndImport(archive, meta, false);
                    } catch (Exception e) {
                        Toast.makeText(this, "meta.json 有误：" + e.getMessage(),
                                Toast.LENGTH_LONG).show();
                    }
                }));
        dialog.show();
    }

    /** 导入前软校验：包里没有可执行文件时先提醒一次，确认后继续导入。 */
    private void checkAndImport(final File archive, final Pkg meta, final boolean overwrite) {
        busy(true, "检查包内容…");
        new Thread(() -> {
            boolean found = true;
            try {
                found = ArchiveExtractor.hasExecutable(archive,
                        PackageManager.formatOf(archive.getName()));
            } catch (Exception ignored) {
                // 探测失败不拦导入，交给解包阶段报错
            }
            final boolean has = found;
            runOnUiThread(() -> {
                if (has) {
                    runImport(archive, meta, overwrite);
                    return;
                }
                busy(false, "包里没有可执行文件");
                new AlertDialog.Builder(this)
                        .setTitle("没有找到可执行文件")
                        .setMessage("没有检测到能直接使用的可执行文件，"
                                + "导入后可能不会给终端增加新命令。\n\n仍要导入吗？")
                        .setPositiveButton("仍要导入", (d, w) -> runImport(archive, meta, overwrite))
                        .setNegativeButton("取消", (d, w) -> {
                            archive.delete();
                            busy(false, "已取消导入");
                        })
                        .show();
            });
        }, "import-check").start();
    }

    /** 按确认后的元数据导入；overwrite 用于同版本覆盖。 */
    private void runImport(final File archive, final Pkg meta, final boolean overwrite) {
        busy(true, (overwrite ? "覆盖导入 " : "导入 ") + meta.id + "…");
        importing = true;
        importMsg = "解包…";
        importDone = 0;
        importTotal = -1;
        updateImportStatus();
        new Thread(() -> {
            try {
                Pkg p = pm.importLocal(archive, meta, null,
                        (entry, done, tot) -> importStep("解包 " + entry, done, tot), overwrite);
                archive.delete();
                final String done = "已导入 " + p.id + " v" + p.version;
                runOnUiThread(() -> {
                    importing = false;
                    Toast.makeText(this, done, Toast.LENGTH_LONG).show();
                    busy(false, done);
                    refresh();
                });
            } catch (PackageManager.AlreadyInstalledException e) {
                runOnUiThread(() -> {
                    importing = false;
                    busy(false, "已安装相同版本");
                    refresh();
                    String msg = e.identical
                            ? e.id + " " + e.version + " 已安装，且内容一致。"
                            : e.id + " " + e.version + " 已安装，重新导入会覆盖。";
                    new AlertDialog.Builder(this).setTitle("已安装相同版本")
                            .setMessage(msg)
                            .setPositiveButton("覆盖", (d, w) -> runImport(archive, meta, true))
                            .setNegativeButton("取消", (d, w) -> archive.delete()).show();
                });
            } catch (Exception e) {
                archive.delete();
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

    private long importLastUi;
    private volatile boolean importing;
    private volatile String importMsg = "";
    private volatile long importDone, importTotal;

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

    private void importStep(String msg, long done, long total) {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - importLastUi < 120) return;
        importLastUi = now;
        importMsg = msg;
        importDone = done;
        importTotal = total;
        runOnUiThread(this::updateImportStatus);
    }

    // ---------------------------------------------------------------- 终端 / 环境

    private void openTerminal() {
        openTerminalWith(null);
    }

    /** 打开终端（默认 /root）；cmd 非空时先在终端里执行。 */
    private void openTerminalWith(String cmd) {
        Intent i = new Intent(this, TerminalActivity.class);
        i.putExtra(TerminalActivity.EXTRA_START_DIR, "/root");
        i.putExtra(TerminalActivity.EXTRA_AUTO_COMPILE, false);
        if (cmd != null) i.putExtra(TerminalActivity.EXTRA_RUN_CMD, cmd);
        startActivity(i);
    }

    private volatile String diskText = "";
    private volatile String envDetail = "";
    private volatile boolean diskComputing;
    private TextView envDialogText;

    private void updateDiskAsync() {
        if (diskComputing) return;
        diskComputing = true;
        new Thread(() -> {
            long total = pm.totalDiskUsage();
            StringBuilder detail = new StringBuilder();
            detail.append("设备架构：").append(ProotRunner.isX86(this) ? "x86_64" : "arm64-v8a");
            detail.append("\nUbuntu：").append(nvl(pm.installedVersion(
                    ProotRunner.isX86(this) ? ProotRunner.ROOTFS_ID_X64 : ProotRunner.ROOTFS_ID)));
            detail.append("\nzvm：").append(pm.installedVersion(ProotRunner.zvmPackageId(this)) == null
                    ? "未安装" : "已安装");
            String zig = ProotRunner.zigCurrentVersion(this);
            detail.append("\n当前 Zig：").append(zig.isEmpty() ? "未指定" : zig);
            detail.append("\nZig 版本：").append(ProotRunner.installedZigVersions(this));
            detail.append("\n包根目录：").append(pm.root().getAbsolutePath());
            detail.append("\n磁盘占用：").append(PackageManager.fmtBytes(total));
            List<String> installed = pm.listInstalled();
            if (!installed.isEmpty()) {
                detail.append("\n\n已安装（").append(installed.size()).append("）");
                for (String id : installed)
                    detail.append('\n').append(pm.describe(id));
            }
            diskText = "磁盘占用 " + PackageManager.fmtBytes(total);
            envDetail = detail.toString();
            diskComputing = false;
            runOnUiThread(() -> {
                disk.setText(diskText);
                if (envDialogText != null) envDialogText.setText(envDetail);
                adapter.notifyDataSetChanged();
            });
        }, "disk").start();
    }

    private static String nvl(String s) {
        return s == null || s.isEmpty() ? "未安装" : s;
    }

    private void showEnvDetails() {
        TextView tv = new TextView(this);
        tv.setText(envDetail.isEmpty() ? "正在统计…" : envDetail);
        tv.setTextSize(13);
        tv.setTextIsSelectable(true);
        tv.setTextColor(ThemeSettings.color(this, com.microui.zigeditor.R.attr.palette_on_surface));
        tv.setLineSpacing(dp(4), 1f);
        ScrollView sv = new ScrollView(this);
        sv.setPadding(dp(24), dp(8), dp(24), dp(8));
        sv.addView(tv);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("运行环境")
                .setView(sv)
                .setPositiveButton("关闭", null)
                .create();
        envDialogText = tv;
        dialog.setOnDismissListener(d -> envDialogText = null);
        dialog.show();
    }

    // ---------------------------------------------------------------- 下拉刷新 / 工具

    private final View.OnTouchListener pullToRefresh = (v, e) -> {
        switch (e.getActionMasked()) {
            case android.view.MotionEvent.ACTION_DOWN:
                pullStartY = atListTop() ? e.getY() : -1;
                pullActive = false;
                break;
            case android.view.MotionEvent.ACTION_MOVE: {
                if (pullStartY < 0) break;
                float dy = e.getY() - pullStartY;
                if (dy < dp(20)) break;
                pullActive = true;
                status.setText(dy >= dp(72) ? "松开刷新" : "下拉刷新");
                status.setVisibility(View.VISIBLE);
                break;
            }
            case android.view.MotionEvent.ACTION_UP: {
                boolean reload = pullStartY >= 0 && (e.getY() - pullStartY) >= dp(72);
                pullActive = false;
                pullStartY = -1;
                if (reload) {
                    showLoading();
                    loadIndex();
                } else if (!hasActiveJob()) {
                    status.setVisibility(View.GONE);
                }
                break;
            }
            case android.view.MotionEvent.ACTION_CANCEL:
                pullActive = false;
                pullStartY = -1;
                if (!hasActiveJob()) status.setVisibility(View.GONE);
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

    private void showLoading() {
        loadingSince = System.currentTimeMillis();
        loading.setVisibility(View.VISIBLE);
    }

    private void hideLoading() {
        final long since = loadingSince;
        long delay = Math.max(0, 600 - (System.currentTimeMillis() - since));
        ui.postDelayed(() -> {
            if (loadingSince == since) loading.setVisibility(View.GONE);
        }, delay);
    }

    private void busy(boolean running, String msg) {
        ui.removeCallbacks(hideIdleStatus);
        status.setText(msg);
        status.setVisibility(View.VISIBLE);
        if (!running) hideLoading();
        if (running) bar.setVisibility(ProgressBar.VISIBLE);
        else {
            bar.setVisibility(ProgressBar.GONE);
            ui.postDelayed(hideIdleStatus, 4000);
        }
    }

    private SharedPreferences prefs() {
        return getSharedPreferences(PREF, MODE_PRIVATE);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
