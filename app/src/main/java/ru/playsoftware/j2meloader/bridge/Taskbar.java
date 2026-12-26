package ru.playsoftware.j2meloader.bridge;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Process;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;

import javax.microedition.shell.MicroActivity;

/** One bottom taskbar shared by every screen: Games, Game, Web, Commands. */
public final class Taskbar {
    private static final String TAG = "j2me_taskbar";
    private static final String[] LABELS = {"Danh sách", "Game", "Web", "Lệnh"};

    public static void attach(Activity act, int current) {
        ViewGroup content = act.findViewById(android.R.id.content);
        if (content == null || content.findViewWithTag(TAG) != null) return;
        LinearLayout bar = new LinearLayout(act);
        bar.setTag(TAG);
        bar.setBackgroundColor(Color.parseColor("#151A21"));
        for (int i = 0; i < LABELS.length; i++) {
            final int target = i;
            Button b = new Button(act);
            b.setText(LABELS[i]);
            b.setAllCaps(false);
            b.setTextColor(Color.WHITE);
            b.setBackgroundColor(i == current ? Color.parseColor("#2050C8") : Color.TRANSPARENT);
            b.setOnClickListener(v -> { if (target != current) open(act, target); });
            bar.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        content.addView(bar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        // Shrink the screen above the bar so it never covers the game keypad.
        bar.addOnLayoutChangeListener((v, l, t, r, btm, ol, ot, or, ob) -> v.post(() -> {
            for (int i = 0; i < content.getChildCount(); i++) {
                View child = content.getChildAt(i);
                if (child == bar) continue;
                ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) child.getLayoutParams();
                if (lp.bottomMargin != bar.getHeight()) {
                    lp.bottomMargin = bar.getHeight();
                    child.setLayoutParams(lp);
                }
            }
        }));
    }

    public static void noteGame(Activity game) {
        String uri = String.valueOf(game.getIntent().getData());
        String name = game.getIntent().getStringExtra("midletName");
        String text = Process.myPid() + "\n" + uri + (name == null ? "" : "\n" + name);
        try (FileOutputStream out = new FileOutputStream(new File(game.getCacheDir(), "running-game"))) {
            out.write(text.getBytes("UTF-8"));
        } catch (IOException ignored) {
        }
    }

    /** {pid, uri, name} of the running game, or null if that process is gone. */
    private static String[] gameNote(Activity act) {
        try (BufferedReader in = new BufferedReader(new InputStreamReader(
                new FileInputStream(new File(act.getCacheDir(), "running-game")), "UTF-8"))) {
            String pid = in.readLine(), uri = in.readLine(), name = in.readLine();
            ActivityManager am = (ActivityManager) act.getSystemService(Context.ACTIVITY_SERVICE);
            for (ActivityManager.RunningAppProcessInfo p : am.getRunningAppProcesses()) {
                if (String.valueOf(p.pid).equals(pid) && uri != null) {
                    return name == null ? new String[]{pid, uri} : new String[]{pid, uri, name};
                }
            }
        } catch (IOException ignored) {
        }
        return null;
    }

    private static void open(Activity act, int target) {
        Intent i;
        if (target == 1) {
            // The game runs in the ":midlet" process, so read the note it left.
            String[] note = gameNote(act);
            if (note == null) {
                Toast.makeText(act, "Chưa có game đang chạy. Chọn game ở Danh sách.", Toast.LENGTH_SHORT).show();
                return;
            }
            i = new Intent(act, MicroActivity.class);
            if (note.length > 1) i.setData(Uri.parse(note[1]));
            if (note.length > 2) i.putExtra("midletName", note[2]);
        } else {
            Class<?> c = target == 0 ? ru.playsoftware.j2meloader.MainActivity.class
                    : target == 2 ? WebActivity.class : BridgeConsoleActivity.class;
            i = new Intent(act, c);
        }
        i.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        act.startActivity(i);
    }
}
