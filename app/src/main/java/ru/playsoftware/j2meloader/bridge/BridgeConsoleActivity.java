package ru.playsoftware.j2meloader.bridge;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.Toast;

import org.json.JSONObject;

import javax.microedition.shell.MicroActivity;
import javax.microedition.util.ContextHolder;

/**
 * In-app Perchance console: full-screen WebView pinned to the owner's
 * generator page (opened from its own launcher icon "J2ME Perchance" or the
 * in-game "P" button). The page detects window.J2MEBridgeNative (see
 * NativeBridge) and routes every J2MEBridge command straight into
 * BridgeClient.execute() — same sandbox/whitelist/running-dex lock as the
 * relay transport, but no relay, no port, no typing.
 *
 * Bottom taskbar (computer-style) switches between this browser screen and
 * the running game, toggles a quick-keys strip, and pastes a pairing code
 * (J2MEBRIDGE1|relay|room|pass — copied from the page) straight into
 * bridge.json so the optional relay path needs no file-manager spelunking.
 * Opening this screen turns the internal bridge ON (explicit user action).
 */
public final class BridgeConsoleActivity extends Activity {
    private static final String TAG = "J2MEConsole";
    private static final String[] QUICK_KEYS = {
            "1", "2", "3", "4", "5", "6", "7", "8", "9", "*", "0", "#",
            "UP", "DOWN", "LEFT", "RIGHT", "OK", "BACK", "SOFT_LEFT", "SOFT_RIGHT"};

    private WebView webView;
    private Switch toggle;
    private HorizontalScrollView keysStrip;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(android.graphics.Color.parseColor("#101418"));
        // Keep the top bar below the status bar (no overlap with clock/icons).
        root.setPadding(0, statusBarHeight(), 0, 0);

        // v7: top bar is now a solid BLUE strip with big white words so the
        // menu cannot be missed (v6 used small default-styled buttons that
        // blended into the status bar on some phones).
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(android.graphics.Color.parseColor("#2050C8"));
        bar.setPadding(dp(4), dp(4), dp(4), dp(4));
        Button back = new Button(this);
        back.setText("◀ Game");
        back.setTextSize(14);
        back.setTypeface(null, android.graphics.Typeface.BOLD);
        back.setTextColor(android.graphics.Color.WHITE);
        back.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        back.setContentDescription("Đóng trình duyệt, về game");
        back.setOnClickListener(v -> finish());
        toggle = new Switch(this);
        toggle.setText("Nội bộ");
        toggle.setTextOn("BẬT");
        toggle.setTextOff("TẮT");
        toggle.setTextSize(13);
        toggle.setTextColor(android.graphics.Color.WHITE);
        toggle.setChecked(BridgeClient.isInternalEnabled());
        toggle.setOnCheckedChangeListener((btn, on) -> BridgeClient.setInternalEnabled(on));
        Button own = new Button(this);
        own.setText("Mã máy");
        own.setTextSize(13);
        own.setTypeface(null, android.graphics.Typeface.BOLD);
        own.setTextColor(android.graphics.Color.WHITE);
        own.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        own.setContentDescription("Hiện mã kết nối của máy này để dán vào trang Perchance");
        own.setOnClickListener(v -> showOwnCode(false));
        Button reload = new Button(this);
        reload.setText("⟳ Tải lại");
        reload.setTextSize(13);
        reload.setTypeface(null, android.graphics.Typeface.BOLD);
        reload.setTextColor(android.graphics.Color.WHITE);
        reload.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        reload.setOnClickListener(v -> webView.reload());
        bar.addView(back);
        bar.addView(toggle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(own);
        bar.addView(reload);
        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // v7: permanent plain-text menu hint strip, readable even if any
        // button rendering goes wrong on the user's phone.
        android.widget.TextView menuHint = new android.widget.TextView(this);
        menuHint.setText("☰ MENU: 🎮 Game = thanh cuối màn hình · 🌐 = ở lại trang này · ⌨ Phím · 📋 Dán mã");
        menuHint.setTextColor(android.graphics.Color.WHITE);
        menuHint.setTextSize(13);
        menuHint.setTypeface(null, android.graphics.Typeface.BOLD);
        menuHint.setBackgroundColor(android.graphics.Color.parseColor("#7C3AED"));
        menuHint.setPadding(dp(8), dp(6), dp(8), dp(6));
        root.addView(menuHint, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        webView = NativeBridge.createConsoleWebView(this,
                v -> runOnUiThread(() -> toggle.setChecked(v)));
        root.addView(webView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        keysStrip = buildKeysStrip();
        keysStrip.setVisibility(View.GONE);
        root.addView(keysStrip, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(buildTaskbar(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(72)));
        setContentView(root);

        // Opening this screen (launcher icon or in-game P button) IS the
        // user's opt-in: internal bridge on by default, switchable above.
        if (!BridgeClient.isInternalEnabled()) {
            BridgeClient.setInternalEnabled(true);
            toggle.setChecked(true);
        }
        Log.i(TAG, "console opening " + NativeBridge.ASSET_URL);
        webView.loadUrl(NativeBridge.ASSET_URL);
    }

    private int statusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : 0;
    }

    private HorizontalScrollView buildKeysStrip() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (String k : QUICK_KEYS) {
            Button b = new Button(this);
            b.setText(k.equals("OK") ? "OK" : k.equals("UP") ? "▲" : k.equals("DOWN") ? "▼"
                    : k.equals("LEFT") ? "◀" : k.equals("RIGHT") ? "▶" : k);
            b.setContentDescription("Gửi phím " + k + " vào game");
            b.setOnClickListener(v -> sendKey(k));
            row.addView(b, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.addView(row);
        return hsv;
    }

    private LinearLayout buildTaskbar() {
        LinearLayout taskbar = new LinearLayout(this);
        taskbar.setOrientation(LinearLayout.HORIZONTAL);
        taskbar.setBackgroundColor(android.graphics.Color.parseColor("#151A21"));
        // v7: each taskbar button is now a solid colour block with bold
        // 14sp white text — impossible to miss at the bottom of the screen.
        taskbar(taskbar, "🎮 Game", "#1E9E4A", "Chuyển sang màn hình game", v -> bringGameFront());
        taskbar(taskbar, "🌐 Perchance", "#2050C8", "Trang Perchance này", v -> {
            webView.setVisibility(View.VISIBLE);
            webView.requestFocus();
        });
        taskbar(taskbar, "⌨ Phím", "#D97706", "Bật/tắt hàng phím nhanh gửi vào game", v -> {
            keysStrip.setVisibility(keysStrip.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
        });
        taskbar(taskbar, "📋 Dán mã", "#7C3AED", "Dán mã kết nối relay từ bộ nhớ tạm vào app", v -> pastePairCode());
        return taskbar;
    }

    private void taskbar(LinearLayout parent, String label, String color, String desc, View.OnClickListener click) {
        android.widget.Button b = new android.widget.Button(this);
        b.setText(label);
        b.setContentDescription(desc);
        b.setTextSize(14);
        b.setTypeface(null, android.graphics.Typeface.BOLD);
        b.setBackgroundColor(android.graphics.Color.parseColor(color));
        b.setTextColor(android.graphics.Color.WHITE);
        b.setOnClickListener(click);
        parent.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** TH4: show this device's pairing code (selectable) for pasting into the page form. */
    private void showOwnCode(boolean regenerate) {
        String code = BridgeClient.ownPairCode(regenerate);
        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this);
        b.setTitle("Mã kết nối của máy này");
        if (code == null) {
            b.setMessage("Máy này chưa có cấu hình relay.\n\nCách 1: Trên trang Perchance bấm 📋 Copy mã kết nối, rồi về đây bấm 📋 Dán mã ở thanh dưới cùng.\nCách 2: tạo file bridge.json trong thư mục J2ME-Loader rồi mở lại màn hình này.");
            b.setPositiveButton("Đã hiểu", null);
            b.show();
            return;
        }
        android.widget.EditText et = new android.widget.EditText(this);
        et.setText(code);
        et.setTextIsSelectable(true);
        et.setKeyListener(null);
        et.setTextSize(13);
        b.setView(et);
        b.setPositiveButton("Tạo mã mới", (d, w) -> showOwnCode(true));
        b.setNeutralButton("Đóng", null);
        b.show();
    }

    private void bringGameFront() {
        MicroActivity act = ContextHolder.getActivity();
        if (act == null) {
            Toast.makeText(this, "Chưa có game đang chạy — mở game trong J2ME-Loader trước.", Toast.LENGTH_LONG).show();
            return;
        }
        Intent src = act.getIntent();
        Intent i = new Intent(this, MicroActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        if (src != null) {
            if (src.getData() != null) i.setData(src.getData());
            i.putExtras(src);
        }
        startActivity(i);
    }

    private void sendKey(String key) {
        if (!BridgeClient.isInternalEnabled()) {
            Toast.makeText(this, "Cầu nối nội bộ đang TẮT — bật công tắc “Nội bộ” phía trên.", Toast.LENGTH_LONG).show();
            return;
        }
        new Thread(() -> {
            try {
                BridgeClient.execute(new JSONObject().put("type", "key").put("key", key));
            } catch (Throwable t) {
                runOnUiThread(() -> Toast.makeText(this,
                        "Gửi phím lỗi: " + t.getMessage(), Toast.LENGTH_LONG).show());
            }
        }, "J2ME-Bridge-Key").start();
    }

    /** Paste a J2MEBRIDGE1|relay|room|pass code -> bridge.json. Relay path only. */
    private void pastePairCode() {
        String text = "";
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData cd = cm == null ? null : cm.getPrimaryClip();
            if (cd != null && cd.getItemCount() > 0 && cd.getItemAt(0).coerceToText(this) != null)
                text = cd.getItemAt(0).coerceToText(this).toString().trim();
        } catch (Throwable ignored) {}
        String prefix = "J2MEBRIDGE1|";
        if (!text.startsWith(prefix)) {
            Toast.makeText(this, "Bộ nhớ tạm chưa có đúng mã kết nối. Trên trang Perchance hãy copy ô “Mã kết nối”, rồi bấm 📋 Dán mã lần nữa.", Toast.LENGTH_LONG).show();
            return;
        }
        String[] parts = text.substring(prefix.length()).split("\\|", -1);
        if (parts.length < 3) {
            Toast.makeText(this, "Mã kết nối thiếu thông tin (cần relay|room|pass).", Toast.LENGTH_LONG).show();
            return;
        }
        boolean ok = BridgeClient.saveBridgeConfig(parts[0].trim(), parts[1].trim(), parts[2]);
        Toast.makeText(this, ok
                ? "Đã lưu cấu hình relay vào bridge.json — cầu nối relay sẽ tự nối trong vài giây."
                : "Lưu thất bại: cần relay http(s), room, mật khẩu ≥ 8 ký tự (không chứa ký tự |).", Toast.LENGTH_LONG).show();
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
        if (webView != null && webView.canGoBack() && webView.getVisibility() == View.VISIBLE) webView.goBack();
        else super.onBackPressed();
    }
}
