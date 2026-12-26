package ru.playsoftware.j2meloader.bridge;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;

/**
 * In-app Perchance console: full-screen WebView pinned to the owner's
 * generator page (opened from its own launcher icon "J2ME Perchance").
 * The page detects window.J2MEBridgeNative (see NativeBridge) and routes
 * every J2MEBridge command straight into BridgeClient.execute() — same
 * sandbox/whitelist/running-dex lock as the relay transport, but no relay,
 * no port, no typing. Opening this screen turns the internal bridge ON
 * (explicit user action); the toolbar switch can turn it off again.
 */
public final class BridgeConsoleActivity extends Activity {
    private static final String TAG = "J2MEConsole";

    private WebView webView;
    private Switch toggle;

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

        webView = NativeBridge.createConsoleWebView(this,
                v -> runOnUiThread(() -> toggle.setChecked(v)));
        root.addView(webView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        // Opening this screen from the launcher icon IS the user's opt-in:
        // internal bridge on by default here, switchable in the toolbar above.
        if (!BridgeClient.isInternalEnabled()) {
            BridgeClient.setInternalEnabled(true);
            toggle.setChecked(true);
        }
        Log.i(TAG, "console opening " + NativeBridge.CONSOLE_URL);
        webView.loadUrl(NativeBridge.CONSOLE_URL);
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
}
