package ru.playsoftware.j2meloader.bridge;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.Toast;

import androidx.annotation.RequiresApi;

import org.json.JSONObject;

/**
 * In-app Perchance console: a WebView pinned to the owner's generator page.
 * The page detects window.J2MEBridgeNative and routes every J2MEBridge
 * command straight into BridgeClient.execute() — same sandbox/whitelist/
 * running-dex lock as the relay transport, but no relay, no port, no typing.
 *
 * Security rules enforced here (do not weaken):
 *  - The JS interface answers ONLY while the WebView shows the one allowed
 *    generator URL (https://perchance.org/<GEN>[/...]). Any other top-level
 *    navigation is blocked, and execute() re-checks the URL on every call.
 *  - Commands run only while the user-facing toggle is ON. Opening this
 *    screen turns it ON (explicit user action); the toolbar switch and the
 *    page's own button can turn it off. State persists in SharedPreferences.
 *  - No file/shell access is exposed beyond BridgeClient.execute()'s cmd set.
 */
public final class BridgeConsoleActivity extends Activity {
    private static final String TAG = "J2MEConsole";
    // The owner's Bridge Console generator. If the generator is renamed,
    // update this constant and rebuild (the page itself is loaded live).
    private static final String GEN = "rg4m14ri";
    private static final String CONSOLE_URL = "https://perchance.org/" + GEN;

    private WebView webView;
    private Switch toggle;

    static boolean isAllowedUrl(String u) {
        if (u == null) return false;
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
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        Button back = new Button(this);
        back.setText("◀ Game");
        back.setOnClickListener(v -> finish());
        toggle = new Switch(this);
        toggle.setText("Cầu nối nội bộ");
        toggle.setTextOn("BẬT");
        toggle.setTextOff("TẮT");
        toggle.setChecked(BridgeClient.isInternalEnabled());
        toggle.setOnCheckedChangeListener((btn, on) -> BridgeClient.setInternalEnabled(on));
        Button reload = new Button(this);
        reload.setText("⟳");
        reload.setOnClickListener(v -> webView.reload());
        bar.addView(back);
        bar.addView(toggle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(reload);
        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        webView = new WebView(this);
        webView.getSettings().setJavaScriptEnabled(true);
        webView.getSettings().setDomStorageEnabled(true);
        webView.getSettings().setAllowFileAccess(false);
        webView.getSettings().setAllowContentAccess(false);
        webView.getSettings().setJavaScriptCanOpenWindowsAutomatically(false);
        webView.getSettings().setSupportMultipleWindows(false);
        webView.addJavascriptInterface(new NativeBridge(), "J2MEBridgeNative");
        webView.setWebViewClient(new WebViewClient() {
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
                    Toast.makeText(BridgeConsoleActivity.this,
                            "Trang này không thuộc Bridge Console — đã chặn.", Toast.LENGTH_LONG).show();
                }
            }
        });
        root.addView(webView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        // Opening this screen from the launcher icon IS the user's opt-in:
        // internal bridge on by default here, switchable in the toolbar above.
        if (!BridgeClient.isInternalEnabled()) {
            BridgeClient.setInternalEnabled(true);
            toggle.setChecked(true);
        }
        Log.i(TAG, "console opening " + CONSOLE_URL);
        webView.loadUrl(CONSOLE_URL);
    }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            webView.removeJavascriptInterface("J2MEBridgeNative");
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) webView.goBack();
        else super.onBackPressed();
    }

    /** Page-side surface: window.J2MEBridgeNative.{execute,isEnabled,setEnabled}. */
    private final class NativeBridge {
        @JavascriptInterface
        public boolean isEnabled() {
            return BridgeClient.isInternalEnabled() && isAllowedUrl(webView.getUrl());
        }

        @JavascriptInterface
        public void setEnabled(boolean v) {
            BridgeClient.setInternalEnabled(v);
            runOnUiThread(() -> toggle.setChecked(v));
        }

        @JavascriptInterface
        public String execute(String json) {
            JSONObject out = new JSONObject();
            try {
                if (!isAllowedUrl(webView != null ? webView.getUrl() : null)) {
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
}
