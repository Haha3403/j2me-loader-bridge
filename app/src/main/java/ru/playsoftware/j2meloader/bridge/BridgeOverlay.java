package ru.playsoftware.j2meloader.bridge;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.FrameLayout;

/**
 * In-game floating "P" button + slide-over Perchance panel.
 *
 * A watcher thread in BridgeClient calls attach() whenever a MicroActivity
 * is current. The button sits on the right edge of the game window (next to
 * the virtual-keyboard area); tapping it opens/closes a WebView panel (right
 * half of the screen) showing the same Bridge Console page. The panel uses
 * NativeBridge, so commands obey exactly the same rules as the full-screen
 * console: allowed page only, user toggle, sandbox + whitelist + dex lock.
 * The game keeps running underneath; hiding the panel pauses the WebView.
 */
final class BridgeOverlay {
    private static final String BTN_TAG = "j2me_perchance_btn";
    private static final String PANEL_TAG = "j2me_perchance_panel";

    private BridgeOverlay() {}

    static void attach(Activity act) {
        if (act == null) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            BridgeClient.MAIN.post(() -> attach(act));
            return;
        }
        ViewGroup decor = (ViewGroup) act.getWindow().getDecorView();
        if (decor == null || decor.findViewWithTag(BTN_TAG) != null) return;

        Button btn = new Button(act);
        btn.setTag(BTN_TAG);
        btn.setText("P");
        btn.setTextSize(13);
        btn.setTextColor(Color.WHITE);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(Color.argb(170, 0, 0, 0));
        bg.setStroke(2, Color.argb(200, 255, 255, 255));
        btn.setBackground(bg);
        btn.setContentDescription("Perchance bridge: mở/thu trang điều khiển");
        btn.setOnClickListener(v -> toggle(act));
        int size = dp(act, 52);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size);
        lp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        lp.rightMargin = dp(act, 6);
        decor.addView(btn, lp);
    }

    private static void toggle(Activity act) {
        FrameLayout decor = (FrameLayout) act.getWindow().getDecorView();
        View panel = decor.findViewWithTag(PANEL_TAG);
        Button btn = (Button) decor.findViewWithTag(BTN_TAG);
        if (panel == null) {
            WebView wv = NativeBridge.createConsoleWebView(act, null);
            wv.setTag(PANEL_TAG);
            int w = Math.max(dp(act, 300), decor.getWidth() / 2);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    w, ViewGroup.LayoutParams.MATCH_PARENT);
            lp.gravity = Gravity.END;
            decor.addView(wv, lp);
            wv.loadUrl(NativeBridge.CONSOLE_URL);
            panel = wv;
        }
        boolean opening = panel.getVisibility() != View.VISIBLE;
        panel.setVisibility(opening ? View.VISIBLE : View.GONE);
        if (panel instanceof WebView) {
            if (opening) ((WebView) panel).onResume(); else ((WebView) panel).onPause();
        }
        if (opening && btn != null) btn.bringToFront();
    }

    private static int dp(Activity act, int v) {
        float d = act.getResources().getDisplayMetrics().density;
        return Math.round(v * d);
    }
}
