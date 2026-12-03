package com.microui.zigeditor.terminal;

import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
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

import com.microui.zigeditor.R;
import com.microui.zigeditor.ThemeSettings;
import com.microui.zigeditor.ThemedActivity;

/** 应用内网页容器：标题栏 + WebView，返回键优先回退网页。 */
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

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ThemeSettings.color(this, R.attr.palette_surface));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(16), dp(4), dp(4), dp(4));
        String titleText = getIntent().getStringExtra(EXTRA_TITLE);
        TextView title = new TextView(this);
        title.setText(titleText == null || titleText.isEmpty() ? "Zig 项目" : titleText);
        title.setTextSize(18);
        title.setTextColor(ThemeSettings.color(this, R.attr.palette_on_surface));
        bar.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button close = new Button(this);
        close.setText("关闭");
        close.setTextColor(ThemeSettings.color(this, R.attr.palette_primary));
        close.setBackgroundColor(Color.TRANSPARENT);
        close.setOnClickListener(v -> finish());
        bar.addView(close, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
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
                if (!url.equals(currentUrl)) {
                    // 换了页面（点了站内链接）：滚动从新页面顶部开始，不再套用旧页面的位置
                    currentUrl = url;
                    if (!firstLoad) pendingScrollY = -1;
                }
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                if (!url.equals(currentUrl)) {
                    currentUrl = url;
                    if (!firstLoad) pendingScrollY = -1;
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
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
                if (request.isForMainFrame()) pageFailed = true;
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
        if (web != null && web.canGoBack()) {
            web.goBack();
            return;
        }
        super.onBackPressed();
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
