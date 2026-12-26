package ru.playsoftware.j2meloader.bridge;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Looper;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;

/**
 * In-game floating "P" button.
 *
 * A watcher thread in BridgeClient calls attach() whenever a MicroActivity
 * is current. The button sits on the right edge of the game window; tapping
 * it opens BridgeConsoleActivity (the full Perchance browser screen) ABOVE
 * the game — deliberately NOT a WebView inside the game window: embedding a
 * WebView in the game's window proved fragile/heavy (frozen UI), while a
 * plain activity switch is instant and the console screen's bottom taskbar
 * switches straight back to the game. Same NativeBridge rules inside.
 */
final class BridgeOverlay {
    private static final String BTN_TAG = "j2me_perchance_btn";
    private static volatile Activity attachedTo;

    private BridgeOverlay() {}

    static void attach(Activity act) {
        if (act == null) return;
        // v12: only on the game screen itself (never on the console/list).
        if (!act.getClass().getName().contains("MicroActivity")) return;
        if (attachedTo == act && !act.isFinishing()) return; // cheap watcher short-circuit
        if (Looper.myLooper() != Looper.getMainLooper()) {
            BridgeClient.MAIN.post(() -> attach(act));
            return;
        }
        ViewGroup decor = (ViewGroup) act.getWindow().getDecorView();
        if (decor == null) return;
        if (decor.findViewWithTag(BTN_TAG) != null) { attachedTo = act; return; }

        Button btn = new Button(act);
        btn.setTag(BTN_TAG);
        // v12: a slim round globe tab on the right edge of the game screen —
        // big enough to find instantly, small enough not to block play.
        btn.setText("🌐");
        btn.setTextSize(20);
        btn.setTextColor(Color.WHITE);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(Color.argb(235, 37, 99, 235)); // solid blue: findable at a glance
        bg.setStroke(2, Color.argb(255, 255, 255, 255));
        btn.setBackground(bg);
        btn.setContentDescription("Mở trang Perchance điều khiển game");
        btn.setOnClickListener(v -> {
            Intent i = new Intent(act, BridgeConsoleActivity.class);
            act.startActivity(i);
        });
        int size = dp(act, 52);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size);
        lp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        lp.rightMargin = dp(act, 8);
        decor.addView(btn, lp);
        attachedTo = act;
    }

    private static int dp(Activity act, int v) {
        float d = act.getResources().getDisplayMetrics().density;
        return Math.round(v * d);
    }
}
