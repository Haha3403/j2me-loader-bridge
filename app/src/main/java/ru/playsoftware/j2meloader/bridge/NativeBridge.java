package ru.playsoftware.j2meloader.bridge;

import android.annotation.SuppressLint;
import android.content.Context;
import android.net.Uri;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.annotation.RequiresApi;

import org.json.JSONObject;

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
        wv.getSettings().setAllowFileAccess(false);
        wv.getSettings().setAllowContentAccess(false);
        wv.getSettings().setJavaScriptCanOpenWindowsAutomatically(false);
        wv.getSettings().setSupportMultipleWindows(false);
        wv.addJavascriptInterface(new NativeBridge(wv, callback), "J2MEBridgeNative");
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
                if (!isAllowedUrl(url)) {
                    view.stopLoading();
                    Toast.makeText(ctx, "Trang này không thuộc Bridge Console — đã chặn.", Toast.LENGTH_LONG).show();
                }
            }
        });
        return wv;
    }

    @JavascriptInterface
    public boolean isEnabled() {
        return BridgeClient.isInternalEnabled() && webView != null && isAllowedUrl(webView.getUrl());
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
            if (webView == null || !isAllowedUrl(webView.getUrl())) {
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
