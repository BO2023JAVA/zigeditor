package com.microui.zigeditor.terminal;

import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebResourceError;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import com.microui.zigeditor.R;
import com.microui.zigeditor.ThemeSettings;
import com.microui.zigeditor.ThemedActivity;

/** 应用内网页容器：标题栏（后退/前进/关闭）+ WebView，返回键连续两次退出。 */
public class WebViewActivity extends ThemedActivity {

    public static final String EXTRA_URL = "extra_url";
    public static final String EXTRA_TITLE = "extra_title";
    /** 传入后会记住最后浏览的页面和滚动位置，下次打开继续看。 */
    public static final String EXTRA_RESUME_KEY = "extra_resume_key";
    public static final String ZIG_PROJECTS_URL = "https://zig-index.github.io/projects/";

    private static final String PREFS = "webview_position";
    private static final String JS_BRIDGE = "ZigEditorWeb";

    private WebView web;
    /** 断点续读的存储 key；为空表示不记录位置。 */
    private String resumeKey;
    /** 当前页面地址，滚动位置按它保存。 */
    private String currentUrl;
    /** 带已存滚动位置的页面地址；加载成功后不清零它的位置。 */
    private String restoreUrl;
    /** 从上次记录恢复时待应用的滚动位置，-1 表示不回滚。 */
    private int pendingScrollY = -1;
    /** 主文档加载失败时不覆盖上次保存的位置。 */
    private boolean pageFailed;
    /** 是否还在本次打开的首次加载（重定向换地址时不能丢掉待恢复的位置）。 */
    private boolean firstLoad = true;
    /** 后退/前进按钮，按网页历史是否可用来置灰。 */
    private Button navBack, navForward;
    /** 上次按返回键的时间：2 秒内再按一次才退出。 */
    private long lastBackPress;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ThemeSettings.color(this, R.attr.palette_surface));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(4), dp(4), dp(4));
        navBack = navButton("←");
        navBack.setOnClickListener(v -> {
            if (web != null && web.canGoBack()) web.goBack();
        });
        bar.addView(navBack);
        navForward = navButton("→");
        navForward.setOnClickListener(v -> {
            if (web != null && web.canGoForward()) web.goForward();
        });
        bar.addView(navForward);
        String titleText = getIntent().getStringExtra(EXTRA_TITLE);
        TextView title = new TextView(this);
        title.setText(titleText == null || titleText.isEmpty() ? "Zig 项目" : titleText);
        title.setTextSize(18);
        title.setTextColor(ThemeSettings.color(this, R.attr.palette_on_surface));
        title.setPadding(dp(4), 0, dp(4), 0);
        bar.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button close = navButton("×");
        close.setOnClickListener(v -> finish());
        bar.addView(close);
        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ProgressBar progress = new ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setVisibility(View.GONE);
        root.addView(progress, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(2)));

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        resumeKey = getIntent().getStringExtra(EXTRA_RESUME_KEY);
        if (resumeKey != null && !resumeKey.isEmpty()) {
            web.addJavascriptInterface(new ScrollBridge(), JS_BRIDGE);
        }
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                pageFailed = false;
                updateNavButtons();
                if (url == null || !url.startsWith("http")) return; // 本地错误页不算网页跳转
                if (!url.equals(currentUrl)) {
                    // 换了页面（点了站内链接）：滚动从新页面顶部开始，不再套用旧页面的位置
                    currentUrl = url;
                    if (!firstLoad) pendingScrollY = -1;
                }
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                updateNavButtons();
                if (url == null || !url.startsWith("http")) return;
                if (!url.equals(currentUrl)) {
                    currentUrl = url;
                    if (!firstLoad) pendingScrollY = -1;
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                updateNavButtons();
                if (url == null || !url.startsWith("http")) return;
                if (resumeKey == null || !url.equals(currentUrl) || pageFailed) return;
                boolean initial = firstLoad;
                firstLoad = false;
                if (initial && pendingScrollY >= 0) {
                    // 首次加载：哪怕因为重定向换了地址，也继续恢复到上次位置
                    restoreUrl = url;
                } else if (restoreUrl == null || !url.equals(restoreUrl)) {
                    // 打开的是新页面（不是上次停的那页）时从顶部开始记录
                    restoreUrl = url;
                    savePosition(0);
                }
                installScrollTracker();
                if (pendingScrollY >= 0) {
                    int y = pendingScrollY;
                    pendingScrollY = -1;
                    scheduleRestore(y);
                    savePosition(y);
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request,
                                        WebResourceError error) {
                if (!request.isForMainFrame()) return;
                pageFailed = true;
                showErrorPage(request.getUrl().toString(),
                        error == null ? "" : String.valueOf(error.getDescription()));
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                progress.setProgress(newProgress);
                progress.setVisibility(newProgress >= 100 ? View.GONE : View.VISIBLE);
            }
        });
        root.addView(web, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        String url = getIntent().getStringExtra(EXTRA_URL);
        if (url == null || url.isEmpty()) url = ZIG_PROJECTS_URL;
        if (resumeKey != null && !resumeKey.isEmpty()) {
            SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
            String savedUrl = p.getString(resumeKey + ".url", null);
            if (savedUrl != null && !savedUrl.isEmpty()) {
                url = savedUrl;
                restoreUrl = savedUrl;
                pendingScrollY = p.getInt(resumeKey + ".y", 0);
            }
        }
        currentUrl = url;
        web.loadUrl(url);
        updateNavButtons();
    }

    /** 标题栏符号按钮（后退 / 前进 / 关闭），样式与界面其它图标按钮一致。 */
    private Button navButton(String symbol) {
        Button b = new Button(this);
        b.setText(symbol);
        b.setTextSize(20);
        b.setTextColor(ThemeSettings.color(this, R.attr.palette_on_surface_variant));
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(12), 0, dp(12), 0);
        b.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));
        return b;
    }

    /** 按网页历史是否可以后退/前进来给箭头置灰。 */
    private void updateNavButtons() {
        boolean back = web != null && web.canGoBack();
        boolean forward = web != null && web.canGoForward();
        if (navBack != null) {
            navBack.setEnabled(back);
            navBack.setAlpha(back ? 1f : 0.35f);
        }
        if (navForward != null) {
            navForward.setEnabled(forward);
            navForward.setAlpha(forward ? 1f : 0.35f);
        }
    }

    /** 页面打不开时显示的趣味错误页（纯本地 HTML，颜色跟随主题，不依赖网络）。 */
    private void showErrorPage(String failedUrl, String description) {
        if (web == null) return;
        String host = "";
        try { host = Uri.parse(failedUrl).getHost(); } catch (Exception ignored) { }
        if (host == null || host.isEmpty()) host = failedUrl;
        String err = TextUtils.isEmpty(description) ? "网络连接失败" : description;
        String retryUrl = failedUrl.replace("\"", "%22");
        String html = "<!doctype html><html><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<style>"
                + "*{box-sizing:border-box}"
                + "body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;"
                + "background:" + hex(R.attr.palette_surface) + ";color:" + hex(R.attr.palette_on_surface)
                + ";font-family:system-ui,-apple-system,'Segoe UI',Roboto,sans-serif;padding:28px}"
                + ".wrap{max-width:560px;text-align:center}"
                + ".z{font-size:104px;font-weight:900;line-height:1;display:inline-block;"
                + "color:" + hex(R.attr.palette_primary) + ";"
                + "animation:bob 2.8s ease-in-out infinite;text-shadow:0 10px 30px rgba(0,0,0,.18)}"
                + "@keyframes bob{0%,100%{transform:translateY(0) rotate(-4deg)}"
                + "50%{transform:translateY(-16px) rotate(4deg)}}"
                + "h1{font-size:22px;margin:20px 0 6px}"
                + "p{margin:6px 0;color:" + hex(R.attr.palette_on_surface_variant) + ";font-size:15px;line-height:1.6}"
                + "code{background:" + hex(R.attr.palette_secondary_container) + ";color:"
                + hex(R.attr.palette_on_surface) + ";border-radius:8px;padding:2px 8px;font-size:13px}"
                + ".tip{margin:22px auto 0;background:" + hex(R.attr.palette_secondary_container)
                + ";border-radius:18px;padding:16px 20px;text-align:left;font-size:14px;line-height:1.9;"
                + "color:" + hex(R.attr.palette_on_surface) + ";max-width:440px}"
                + ".tip b{display:block;margin-bottom:4px}"
                + "a.btn{display:inline-block;margin-top:22px;padding:13px 34px;border-radius:26px;"
                + "background:" + hex(R.attr.palette_primary) + ";color:" + hex(R.attr.palette_on_primary)
                + ";text-decoration:none;font-weight:700;font-size:15px}"
                + ".small{margin-top:16px;font-size:12px;color:"
                + hex(R.attr.palette_on_surface_variant) + ";line-height:1.6}"
                + ".dots span{display:inline-block;width:8px;height:8px;border-radius:50%;margin:0 4px;"
                + "background:" + hex(R.attr.palette_primary) + ";animation:blink 1.4s infinite}"
                + ".dots span:nth-child(2){animation-delay:.2s}"
                + ".dots span:nth-child(3){animation-delay:.4s}"
                + "@keyframes blink{0%,100%{opacity:.25;transform:translateY(0)}"
                + "50%{opacity:1;transform:translateY(-4px)}}"
                + "</style></head><body><div class=\"wrap\">"
                + "<div class=\"z\">Z</div>"
                + "<h1>网页在半路掉线了</h1>"
                + "<p>目的地 <code>" + TextUtils.htmlEncode(host) + "</code> 没能抵达</p>"
                + "<p>原因：<code>" + TextUtils.htmlEncode(err) + "</code></p>"
                + "<div class=\"tip\"><b>可能是网络在打盹，试试：</b>"
                + "🔌 换个网络，或开一条代理隧道<br>"
                + "⏳ 等一小会儿再点重试<br>"
                + "💻 用电脑的话，可以在电脑浏览器里打开这个地址看看<br>"
                + "🦎 Zig 小蜥蜴已经出发去探路了</div>"
                + "<a class=\"btn\" href=\"" + retryUrl + "\">再试一次</a>"
                + "<div class=\"small\"><span class=\"dots\"><span></span><span></span><span></span></span><br>"
                + "Zig 编辑器 · 应用内浏览器</div>"
                + "</div></body></html>";
        web.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null);
    }

    /** 主题颜色 → #RRGGBB，供本地错误页使用。 */
    private String hex(int attr) {
        return String.format("#%06X", 0xFFFFFF & ThemeSettings.color(this, attr));
    }

    /** 网页里的滚动位置通过它回传给 App（只在需要断点续读时注入）。 */
    private class ScrollBridge {
        @JavascriptInterface
        public void saveScroll(int y, String url) {
            // 以网页里的 location.href 为准：单页应用（VitePress 等）站内跳转不一定会触发原生回调
            if (url != null && url.startsWith("http")) currentUrl = url;
            savePosition(y);
        }
    }

    /** 在页面里挂滚动监听：停下 250ms 记录精确位置；用户一旦自己滑动就不再强制回滚。 */
    private void installScrollTracker() {
        web.evaluateJavascript("(function(){"
                + "if(window.__zigPos)return;window.__zigPos=1;"
                + "window.addEventListener('touchstart',function(){window.__zigTouched=1;},{passive:true});"
                + "var t=0;"
                + "window.addEventListener('scroll',function(){"
                + "clearTimeout(t);"
                + "t=setTimeout(function(){"
                + "var y=Math.round(window.scrollY||document.documentElement.scrollTop||0);"
                + JS_BRIDGE + ".saveScroll(y,location.href);},250);"
                + "},{passive:true});"
                + "})()", null);
    }

    /**
     * 加载完成后回滚到上次位置：页面高度可能还没撑开，单页应用也可能在水合后自己滚回顶部，
     * 所以 10 秒内每 200ms 对齐一次；用户一滑动就停。
     */
    private void scheduleRestore(int y) {
        if (web == null) return;
        web.evaluateJavascript("(function(){"
                + "if(window.__zigTouched)return;"
                + "var y=" + y + ",n=0;"
                + "var iv=setInterval(function(){"
                + "if(window.__zigTouched||++n>50){clearInterval(iv);return;}"
                + "window.scrollTo(0,y);"
                + "},200);"
                + "window.scrollTo(0,y);"
                + "})()", null);
    }

    private void savePosition(int y) {
        if (resumeKey == null || resumeKey.isEmpty() || currentUrl == null || pageFailed) return;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(resumeKey + ".url", currentUrl)
                .putInt(resumeKey + ".y", Math.max(0, y))
                .apply();
    }

    @Override
    protected void onPause() {
        // 用网页里的 CSS 像素坐标保存（WebView.getScrollY() 受缩放影响，和 window.scrollY 不是同一套坐标）
        if (web != null && resumeKey != null && !resumeKey.isEmpty() && !pageFailed) {
            web.evaluateJavascript("(function(){"
                    + "var y=Math.round(window.scrollY||document.documentElement.scrollTop||0);"
                    + JS_BRIDGE + ".saveScroll(y,location.href);"
                    + "})()", null);
        }
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        // 与编辑页一致：连续两次返回才退出，单击只提示
        long now = System.currentTimeMillis();
        if (now - lastBackPress <= 2000) {
            lastBackPress = 0;
            super.onBackPressed();
            return;
        }
        lastBackPress = now;
        Toast.makeText(this, "连续2次返回退出", Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }
}
