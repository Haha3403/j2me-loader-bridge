package ru.playsoftware.j2meloader.bridge;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.annotation.RequiresApi;

import org.json.JSONObject;

import javax.microedition.shell.MicroActivity;
import javax.microedition.util.ContextHolder;

/**
 * Shared in-app WebView bridge surface (used by BridgeConsoleActivity's full
 * screen and BridgeOverlay's in-game panel).
 *
 * window.J2MEBridgeNative.{execute,isEnabled,setEnabled}
 *  - execute(jsonCmd) -> json {ok,result|error} via BridgeClient.execute().
 *  - Answers ONLY while the WebView shows the owner generator page, and only
 *    while the user toggle is ON. Same core-lock as the relay transport.
 */
final class NativeBridge {
    // The owner's Bridge Console generator. If renamed, update + rebuild.
    static final String GEN = "rg4m14ri";
    static final String CONSOLE_URL = "https://perchance.org/" + GEN;
    // Bundled copy of the console page inside the APK: the in-app screen loads
    // this, so it never depends on the generator having been saved/published
    // nor on network for first paint. Same page code as the web version.
    static final String ASSET_URL = "file:///android_asset/bridge-console.html";

    interface Callback { void onEnabledChanged(boolean v); }

    private final WebView webView;
    private final Callback callback;
    // v8 FIX (real-device log: "A WebView method was called on thread
    // 'JavaBridge'"): @JavascriptInterface methods run on the JavaBridge
    // thread, where ANY WebView call (even getUrl()) throws. So the current
    // URL is cached here by the WebViewClient callbacks (main thread) and
    // the JS-facing methods below only read this volatile field.
    private volatile String currentUrl = "";

    NativeBridge(WebView webView, Callback callback) {
        this.webView = webView;
        this.callback = callback;
    }

    static boolean isAllowedUrl(String u) {
        if (u == null) return false;
        if (ASSET_URL.equals(u)) return true; // bundled in-APK console page
        try {
            Uri uri = Uri.parse(u);
            String host = uri.getHost();
            String path = uri.getPath();
            return "perchance.org".equals(host) && path != null
                    && (path.equals("/" + GEN) || path.startsWith("/" + GEN + "/"));
        } catch (Throwable t) {
            return false;
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    static WebView createConsoleWebView(Context ctx, Callback callback) {
        WebView wv = new WebView(ctx);
        wv.getSettings().setJavaScriptEnabled(true);
        wv.getSettings().setDomStorageEnabled(true);
        // v13: never serve a cached copy of the console page — after an APK
        // update the WebView must show the NEW bundled page (users reported
        // old pages with no chat/connection cards after updating the APK).
        wv.getSettings().setCacheMode(android.webkit.WebSettings.LOAD_NO_CACHE);
        // v7 FIX: the bundled console page IS a file:///android_asset/ URL, so
        // file access must stay ON for it to load at all (v6 had this off,
        // which could leave a blank screen = "no menu anywhere"). Content
        // access stays off and every bridge call re-checks isAllowedUrl(),
        // and navigation away from the two allowed URLs is blocked below.
        wv.getSettings().setAllowFileAccess(true);
        wv.getSettings().setAllowContentAccess(false);
        wv.getSettings().setJavaScriptCanOpenWindowsAutomatically(false);
        wv.getSettings().setSupportMultipleWindows(false);
        NativeBridge bridge = new NativeBridge(wv, callback);
        wv.addJavascriptInterface(bridge, "J2MEBridgeNative");
        wv.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return !isAllowedUrl(url); // block navigation away from the console page
            }

            @RequiresApi(24)
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                return !isAllowedUrl(req.getUrl().toString());
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                bridge.currentUrl = url == null ? "" : url;
                if (!isAllowedUrl(url)) {
                    view.stopLoading();
                    Toast.makeText(ctx, "Trang này không thuộc Bridge Console — đã chặn.", Toast.LENGTH_LONG).show();
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                bridge.currentUrl = url == null ? "" : url;
            }

            private final boolean[] triedFallback = {false};

            // v7: if the bundled asset page somehow fails to load, fall back
            // ONCE to the live generator URL instead of leaving a blank,
            // menu-less screen.
            @Override
            public void onReceivedError(WebView view, WebResourceRequest req,
                                        android.webkit.WebResourceError err) {
                if (req != null && req.isForMainFrame() && !triedFallback[0]
                        && ASSET_URL.equals(req.getUrl().toString())) {
                    triedFallback[0] = true;
                    view.loadUrl(CONSOLE_URL);
                }
            }

            @Override
            public void onReceivedError(WebView view, int errorCode, String description,
                                        String failingUrl) {
                if (!triedFallback[0] && ASSET_URL.equals(failingUrl)) {
                    triedFallback[0] = true;
                    view.loadUrl(CONSOLE_URL);
                }
            }
        });
        return wv;
    }

    @JavascriptInterface
    public boolean isEnabled() {
        return BridgeClient.isInternalEnabled() && isAllowedUrl(currentUrl);
    }

    // v11: the page's big green hero button ("Về game") calls this. Must hop
    // to the main thread (we are on JavaBridge) — WebView.post does exactly
    // that. Same bring-front logic as BridgeConsoleActivity's taskbar.
    @JavascriptInterface
    public void goToGame() {
        if (webView == null) return;
        webView.post(() -> {
            try {
                Context ctx = webView.getContext();
                MicroActivity act = ContextHolder.getActivity();
                if (act == null) {
                    Toast.makeText(ctx, "Chưa có game đang chạy — mở game trong J2ME-Loader trước.", Toast.LENGTH_LONG).show();
                    return;
                }
                Intent src = act.getIntent();
                Intent i = new Intent(ctx, MicroActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                if (src != null) {
                    if (src.getData() != null) i.setData(src.getData());
                    i.putExtras(src);
                }
                ctx.startActivity(i);
            } catch (Throwable t) {
                try {
                    Toast.makeText(webView.getContext(), "Về game lỗi: " + t.getMessage(), Toast.LENGTH_LONG).show();
                } catch (Throwable ignored) {}
            }
        });
    }

    @JavascriptInterface
    public void setEnabled(boolean v) {
        BridgeClient.setInternalEnabled(v);
        if (callback != null) callback.onEnabledChanged(v);
    }

    @JavascriptInterface
    public String execute(String json) {
        JSONObject out = new JSONObject();
        try {
            if (!isAllowedUrl(currentUrl)) {
                out.put("ok", false);
                out.put("error", "blocked: WebView is not on the Bridge Console page");
                return out.toString();
            }
            if (!BridgeClient.isInternalEnabled()) {
                out.put("ok", false);
                out.put("disabled", true);
                out.put("error", "Cầu nối nội bộ đang TẮT — bật bằng nút trên trang này hoặc công tắc phía trên.");
                return out.toString();
            }
            JSONObject cmd = new JSONObject(json);
            Object r = BridgeClient.execute(cmd);
            out.put("ok", true);
            out.put("result", r == null ? JSONObject.NULL : r);
        } catch (Throwable t) {
            try {
                out.put("ok", false);
                out.put("error", String.valueOf(t.getMessage() != null ? t.getMessage() : t));
            } catch (Throwable ignored) {}
        }
        return out.toString();
    }
}
