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
        Taskbar.attach(act, 1);
        attachedTo = act;
    }
}

