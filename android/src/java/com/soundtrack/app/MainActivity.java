package com.soundtrack.app;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.DownloadListener;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;

public class MainActivity extends Activity {

    private WebView web;
    private WebServer server;
    private static WebView WEB;
    private FrameLayout rootView;

    /** 服务/通知按下播放键时，把命令送回网页（网页里是 window.mediaCmd） */
    static void runJs(final String js) {
        final WebView w = WEB;
        if (w == null) return;
        w.post(new Runnable() {
            public void run() {
                try {
                    w.evaluateJavascript(js, null);
                } catch (Exception ignored) {
                }
            }
        });
    }

    public class Bridge {
        @JavascriptInterface
        public void setNowPlaying(String title, String artist, int playing, long pos, long dur, String lyric) {
            MediaPlaybackService s = MediaPlaybackService.get();
            if (s != null) s.update(title, artist, playing == 1, pos, dur, lyric);
        }

        // v1.8.0 兼容老页面（不带歌词参数）
        @JavascriptInterface
        public void setNowPlaying(String title, String artist, int playing, long pos, long dur) {
            setNowPlaying(title, artist, playing, pos, dur, null);
        }

        /** v1.8.6：把系统深色开关的真实状态给网页（1=深色，0=浅色） */
        @JavascriptInterface
        public int systemDark() {
            return isSystemDark() ? 1 : 0;
        }
    }

    /** 系统当前是否深色（读 Configuration.uiMode，与 WebView 的 prefers-color-scheme 无关） */
    private boolean isSystemDark() {
        try {
            int mode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            return mode == Configuration.UI_MODE_NIGHT_YES;
        } catch (Exception e) {
            return true;
        }
    }

    /** 网页加载前的底色，深色给夜空黑、浅色给暖白，避免浅色主题下先闪一下黑 */
    private void applyChromeBg() {
        String c = isSystemDark() ? "#0b0b10" : "#f5f1ea";
        try {
            if (rootView != null) rootView.setBackgroundColor(Color.parseColor(c));
        } catch (Exception ignored) {
        }
        try {
            if (web != null) web.setBackgroundColor(Color.parseColor(c));
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        server = new WebServer(this);
        int port = server.start();

        FrameLayout root = new FrameLayout(this);
        rootView = root;
        root.setBackgroundColor(Color.parseColor("#0b0b10"));

        web = new WebView(this);
        WebSettings st = web.getSettings();
        st.setJavaScriptEnabled(true);
        st.setDomStorageEnabled(true);
        st.setMediaPlaybackRequiresUserGesture(false);
        st.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        st.setAllowFileAccess(true);
        st.setLoadWithOverviewMode(true);
        st.setUseWideViewPort(true);
        st.setCacheMode(WebSettings.LOAD_DEFAULT);
        // v1.7.0：交给页面自适应，禁止双指缩放/系统字号二次放大，避免“显示过宽要手动缩放”
        st.setSupportZoom(false);
        st.setBuiltInZoomControls(false);
        st.setDisplayZoomControls(false);
        st.setTextZoom(100);
        st.setMinimumFontSize(1);
        web.setInitialScale(100);
        web.setBackgroundColor(Color.parseColor("#0b0b10"));
        // v1.8.6：关掉 WebView 自己的“系统深色自动变暗”，颜色全由网页自己决定
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                st.setForceDark(WebSettings.FORCE_DARK_OFF);
            }
        } catch (Throwable ignored) {
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                web.setForceDarkAllowed(false);
            }
        } catch (Throwable ignored) {
        }
        web.setWebViewClient(new WebViewClient());
        web.addJavascriptInterface(new Bridge(), "Native");
        WEB = web;

        web.setDownloadListener(new DownloadListener() {
            public void onDownloadStart(String url, String userAgent, String contentDisposition,
                                        String mimetype, long contentLength) {
                try {
                    String fileName = "music";
                    if (contentDisposition != null) {
                        int i = contentDisposition.indexOf("filename*=UTF-8''");
                        if (i >= 0) fileName = Uri.decode(contentDisposition.substring(i + 17));
                        else {
                            int j = contentDisposition.indexOf("filename=");
                            if (j >= 0) fileName = contentDisposition.substring(j + 9).replace("\"", "");
                        }
                    }
                    DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
                    DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
                    req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                    req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);
                    req.setTitle(fileName);
                    dm.enqueue(req);
                } catch (Exception ignored) {
                }
            }
        });

        root.addView(web, new FrameLayout.LayoutParams(-1, -1));

        if (port < 0) {
            TextView tv = new TextView(this);
            tv.setText("本地服务启动失败，请重启应用。");
            tv.setTextColor(Color.WHITE);
            tv.setPadding(40, 200, 40, 0);
            root.addView(tv);
        }
        setContentView(root);
        applyChromeBg();

        if (port > 0) {
            web.loadUrl("http://127.0.0.1:" + port + "/");
            server.prewarm();
        }

        // v1.7.0：媒体会话/通知/音频焦点交给前台服务，蓝牙耳机与车机才能控
        try {
            startService(new Intent(this, MediaPlaybackService.class));
        } catch (Exception ignored) {
        }
        askNotificationPermission();
    }

    private void askNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33) return;
        try {
            if (checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 7);
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && web != null && web.canGoBack()) {
            web.goBack();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    /** v1.8.6：系统深色/浅色切换时就地换色，不重建 Activity，正在播的歌不受影响 */
    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyChromeBg();
        runJs("window.applySystemTheme&&window.applySystemTheme()");
    }

    @Override
    protected void onDestroy() {
        WEB = null;
        try {
            stopService(new Intent(this, MediaPlaybackService.class));
        } catch (Exception ignored) {
        }
        if (web != null) {
            web.loadUrl("about:blank");
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}