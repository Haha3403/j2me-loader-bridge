package ru.playsoftware.j2meloader.bridge;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.PixelCopy;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javax.microedition.shell.MicroActivity;
import javax.microedition.util.ContextHolder;

import ru.playsoftware.j2meloader.config.Config;

/**
 * Remote-control bridge: lets the owner's Perchance page (via the relay in
 * bridge-relay/relay.mjs) screenshot / tap / send keys / read+write the
 * emulator data dir / launch+stop games — like a devkit for the phone.
 *
 * CORE-LOCK GUARANTEES (do not weaken):
 *  - No shell/exec, no arbitrary intents. Only Config.startApp() for launch.
 *  - Every file op is canonical-path confined to Config.getEmulatorDir().
 *  - Writes/deletes only under a whitelist of data subdirs (+ bridge.json).
 *  - The running game's converted.dex can never be overwritten.
 *  - A password (bridge.json "pass", min 8 chars) is mandatory and sent as
 *    X-Bridge-Pass on every relay request; without it the client stays inert.
 *  - This package is additive: deleting it + the 3 one-line patches restores
 *    vanilla J2ME-Loader untouched (dexlib/native/compiler never exposed).
 */
public final class BridgeClient {
    private static final String TAG = "J2MEBridge";
    private static final long MAX_FILE_BYTES = 8L * 1024 * 1024;
    private static final int MAX_SHOT_WIDTH = 1080;
    private static final Set<String> WRITE_TOP_DIRS = new HashSet<>(Arrays.asList(
            "converted", "configs", "data", "fs", "templates", "shaders", "soundbanks", "dex_opt"));

    private static volatile boolean started = false;
    // v17: the relay station now lives on Cloudflare (bridge-relay/cloudflare/).
    // Only the public URL is baked into the APK; room+pass are generated on
    // this phone at first start and stored only in bridge.json (never in source).
    private static final String BAKED_RELAY_URL = "https://j2me-bridge-relay.quiz8362.workers.dev";
    private static volatile boolean bakedRelayDone = false;
    private static volatile Cfg cfg;
    private static volatile long cfgMtime = -1;
    private static Context appCtx;
    // Package-private: BridgeOverlay (in-game button) posts onto the main thread through this.
    static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static final class Cfg {
        String relay, room, pass;
        File file;
    }

    private BridgeClient() {}

    // ------------------------------------------------- in-app (internal) path
    // The WebView console opened from this app is the default, beginner path:
    // no relay, no internet port, no password typing. It is enabled by opening
    // BridgeConsoleActivity (an explicit user action) and can be switched off
    // in that screen's toolbar or from the page; the page-side JS interface
    // additionally refuses to run unless the WebView is showing the owner's
    // Perchance generator page (see BridgeConsoleActivity.isAllowedUrl).

    // v16 FIX (toggle shows OFF after restart / screens disagree):
    // SharedPreferences.apply() writes asynchronously and EACH process
    // (main vs :midlet) keeps its own in-memory cache, so a toggle written
    // in one process is invisible in the other and is lost if that process
    // dies before the queued disk write. The toggle now lives in a tiny
    // flag FILE in filesDir: every process stats the same file, writes are
    // synchronous. The legacy pref is still mirrored (commit) for old builds.
    private static File internalFlag(boolean initMarker) {
        if (appCtx == null) return null;
        return new File(appCtx.getFilesDir(), initMarker ? "bridge-internal.init" : "bridge-internal.on");
    }

    private static void touchFlag(File f, boolean on) {
        try {
            if (on) {
                FileOutputStream out = new FileOutputStream(f);
                out.getFD().sync();
                out.close();
            } else {
                f.delete();
            }
        } catch (Exception ignored) {}
    }

    /** One-time migration from the legacy SharedPreferences toggle. */
    private static synchronized void migrateInternalToggle() {
        try {
            File marker = internalFlag(true);
            if (marker == null || marker.exists()) return;
            boolean legacy = appCtx.getSharedPreferences("bridge", Context.MODE_PRIVATE)
                    .getBoolean("internal_enabled", false);
            File onFlag = internalFlag(false);
            if (legacy && onFlag != null) touchFlag(onFlag, true);
            touchFlag(marker, true);
        } catch (Throwable ignored) {}
    }

    static synchronized boolean isInternalEnabled() {
        File f = internalFlag(false);
        return f != null && f.exists();
    }

    static synchronized void setInternalEnabled(boolean v) {
        File f = internalFlag(false);
        if (f != null) touchFlag(f, v);
        if (appCtx != null) {
            appCtx.getSharedPreferences("bridge", Context.MODE_PRIVATE)
                    .edit().putBoolean("internal_enabled", v).commit();
        }
        Log.i(TAG, "internal bridge " + (v ? "ENABLED" : "DISABLED"));
    }

    /**
     * Pairing-code target: write bridge.json (relay path) without file-manager
     * spelunking. Called by BridgeConsoleActivity after the user pastes a
     * J2MEBRIDGE1|relay|room|pass code copied from the Perchance page.
     * The poll loop notices the mtime change and connects within seconds.
     */
    static synchronized boolean saveBridgeConfig(String relay, String room, String pass) {
        try {
            if (relay == null || room == null || pass == null) return false;
            relay = relay.trim();
            while (relay.endsWith("/")) relay = relay.substring(0, relay.length() - 1);
            room = room.trim();
            if (!(relay.startsWith("http://") || relay.startsWith("https://"))
                    || room.isEmpty() || pass.length() < 8) return false;
            JSONObject j = new JSONObject();
            j.put("relay", relay);
            j.put("room", room);
            j.put("pass", pass);
            File dir = emulatorDir();
            if (!dir.exists()) dir.mkdirs();
            File f = new File(dir, "bridge.json");
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write(j.toString().getBytes(StandardCharsets.UTF_8));
            }
            cfg = null;
            cfgMtime = -1;
            Log.i(TAG, "bridge.json saved via pairing code: room=" + room + " relay=" + relay);
            return true;
        } catch (Exception e) {
            Log.e(TAG, "saveBridgeConfig failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * v17: first-run relay setup. If the user has no bridge.json yet, mint a
     * room+pass on this device pointing at the baked Cloudflare relay and save
     * bridge.json through the normal path. The user never types a relay URL;
     * the code can be read back any time via the "Mã máy" (own pair code) UI.
     * Retried from the poll loop until it succeeds (storage may not be ready
     * yet during Application.onCreate on a fresh install).
     */
    private static synchronized void ensureBakedRelayConfig() {
        if (bakedRelayDone) return;
        try {
            if (ensureCfg() != null) { bakedRelayDone = true; return; }
            String room = "j2me-" + randomToken(8).toLowerCase();
            String pass = randomToken(16);
            if (saveBridgeConfig(BAKED_RELAY_URL, room, pass)) {
                bakedRelayDone = true;
                Log.i(TAG, "relay config created on device (room=" + room + ")");
            }
        } catch (Throwable ignored) {}
    }

    public static synchronized void start(Context ctx) {
        if (started) return;
        started = true;
        appCtx = ctx.getApplicationContext();
        migrateInternalToggle();
        ensureBakedRelayConfig();
        Thread t = new Thread(BridgeClient::loop, "J2ME-Bridge");
        t.setDaemon(true);
        t.start();
        // v12: keep the slim globe tab attached to the current game screen,
        // so Game <-> Perchance switching works from inside a running game
        // (previously there was NO visible way back from a running game).
        Thread w = new Thread(() -> {
            while (true) {
                try {
                    Activity a = ContextHolder.getActivity();
                    if (a != null) BridgeOverlay.attach(a);
                    Thread.sleep(900);
                } catch (Throwable ignored) {
                    try { Thread.sleep(1500); } catch (Throwable ignored2) {}
                }
            }
        }, "J2ME-Bridge-Overlay");
        w.setDaemon(true);
        w.start();
        Log.i(TAG, "started (waiting for bridge.json)");
    }

    // ---------------------------------------------------------------- config

    private static List<File> emulatorDirCandidates() {
        List<File> out = new ArrayList<>();
        try {
            String d = Config.getEmulatorDir();
            if (d != null) out.add(new File(d));
        } catch (Throwable ignored) {}
        out.add(new File(Environment.getExternalStorageDirectory(), "J2ME-Loader"));
        try {
            File ext = appCtx.getExternalFilesDir(null);
            if (ext != null) out.add(ext);
        } catch (Throwable ignored) {}
        return out;
    }

    private static File emulatorDir() {
        try {
            String d = Config.getEmulatorDir();
            if (d != null) return new File(d);
        } catch (Throwable ignored) {}
        return emulatorDirCandidates().get(0);
    }

    private static Cfg loadCfg() {
        for (File dir : emulatorDirCandidates()) {
            File f = new File(dir, "bridge.json");
            if (!f.isFile()) continue;
            try {
                String text = readText(f, 64 * 1024);
                JSONObject j = new JSONObject(text);
                Cfg c = new Cfg();
                c.file = f;
                c.relay = j.optString("relay", "").trim();
                while (c.relay.endsWith("/")) c.relay = c.relay.substring(0, c.relay.length() - 1);
                c.room = j.optString("room", "").trim();
                c.pass = j.optString("pass", "");
                if (!c.relay.startsWith("http://") && !c.relay.startsWith("https://")) {
                    Log.e(TAG, "bridge.json: relay must be http(s) URL"); return null;
                }
                if (c.room.isEmpty()) { Log.e(TAG, "bridge.json: room required"); return null; }
                if (c.pass.length() < 8) {
                    Log.e(TAG, "bridge.json: pass missing/too short (min 8) — bridge stays inert");
                    return null;
                }
                cfgMtime = f.lastModified();
                Log.i(TAG, "bridge.json loaded: room=" + c.room + " relay=" + c.relay);
                return c;
            } catch (Exception e) {
                Log.e(TAG, "bridge.json parse failed: " + e.getMessage());
                return null;
            }
        }
        return null;
    }

    private static Cfg ensureCfg() {
        Cfg c = cfg;
        if (c != null && c.file != null && c.file.isFile() && c.file.lastModified() == cfgMtime) return c;
        Cfg fresh = loadCfg();
        if (fresh != null) cfg = fresh;
        return cfg;
    }

    // ------------------------------------------------------------------- loop

    private static void loop() {
        while (true) {
            try {
                Cfg c = ensureCfg();
                if (c == null) { ensureBakedRelayConfig(); Thread.sleep(15_000); continue; }
                heartbeat(c);
                JSONObject resp = http(c, "GET",
                        "/poll?room=" + URLEncoder.encode(c.room, "UTF-8") + "&wait=25", null, 40_000);
                JSONObject cmd = resp == null ? null : resp.optJSONObject("cmd");
                if (cmd != null) {
                    String id = cmd.optString("id", "");
                    JSONObject out = new JSONObject();
                    try {
                        Object r = execute(cmd);
                        out.put("ok", true);
                        out.put("result", r == null ? JSONObject.NULL : r);
                    } catch (Exception e) {
                        out.put("ok", false);
                        out.put("error", String.valueOf(e.getMessage() != null ? e.getMessage() : e));
                    }
                    out.put("id", id);
                    out.put("room", c.room);
                    http(c, "POST", "/result", out, 15_000);
                }
            } catch (HttpFail hf) {
                Log.w(TAG, "relay " + hf.code + " " + hf.getMessage());
                sleep(hf.code == 403 ? 10_000 : 3_000);
            } catch (InterruptedException ie) {
                return;
            } catch (Exception e) {
                Log.w(TAG, "loop error: " + e);
                sleep(3_000);
            }
        }
    }

    // ------------------------------------------------- own pairing code (TH4)
    // The app mints its own room+pass (relay URL reused from the current
    // bridge.json), shows J2MEBRIDGE1|relay|room|pass for the user to copy
    // into the Perchance page form — the reverse pairing direction.
    private static String randomToken(int len) {
        String alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789";
        StringBuilder sb = new StringBuilder(len);
        java.security.SecureRandom rnd = new java.security.SecureRandom();
        for (int i = 0; i < len; i++) sb.append(alphabet.charAt(rnd.nextInt(alphabet.length())));
        return sb.toString();
    }

    static synchronized String ownPairCode(boolean regenerate) {
        Cfg c = ensureCfg();
        if (c == null) return null;
        if (regenerate) {
            String room = "j2me-" + randomToken(8).toLowerCase();
            String pass = randomToken(16);
            if (!saveBridgeConfig(c.relay, room, pass)) return null;
            return "J2MEBRIDGE1|" + c.relay + "|" + room + "|" + pass;
        }
        return "J2MEBRIDGE1|" + c.relay + "|" + c.room + "|" + c.pass;
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private static void heartbeat(Cfg c) throws Exception {
        JSONObject body = new JSONObject();
        body.put("room", c.room);
        body.put("pass", c.pass);
        body.put("info", statusInfo());
        http(c, "POST", "/heartbeat", body, 15_000);
    }

    private static JSONObject statusInfo() {
        JSONObject info = new JSONObject();
        try {
            info.put("emuDir", emulatorDir().getAbsolutePath());
            MicroActivity act = ContextHolder.getActivity();
            info.put("running", act != null);
            info.put("runningGame", act == null ? JSONObject.NULL : runningGameName(act));
            JSONArray games = new JSONArray();
            File conv = new File(emulatorDir(), "converted");
            File[] kids = conv.listFiles();
            if (kids != null) for (File k : kids) if (k.isDirectory()) games.put(k.getName());
            info.put("games", games);
            info.put("sdk", Build.VERSION.SDK_INT);
        } catch (Exception ignored) {}
        return info;
    }

    // ------------------------------------------------------------------- http

    private static final class HttpFail extends Exception {
        final int code;
        HttpFail(int code, String msg) { super(msg); this.code = code; }
    }

    private static JSONObject http(Cfg c, String method, String path, JSONObject body, int readTimeoutMs)
            throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(c.relay + path).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(10_000);
        conn.setReadTimeout(readTimeoutMs);
        conn.setRequestProperty("X-Bridge-Pass", c.pass);
        conn.setRequestProperty("X-Bridge-Room", c.room);
        conn.setRequestProperty("Accept", "application/json");
        if (body != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            OutputStream os = conn.getOutputStream();
            os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            os.close();
        }
        int code = conn.getResponseCode();
        InputStream is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String text = is == null ? "" : new String(readAll(is, 2 * 1024 * 1024), StandardCharsets.UTF_8);
        conn.disconnect();
        if (code >= 400) throw new HttpFail(code, text);
        return text.isEmpty() ? new JSONObject() : new JSONObject(text);
    }

    private static byte[] readAll(InputStream is, int cap) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16 * 1024];
        int n;
        while ((n = is.read(buf)) >= 0) {
            bos.write(buf, 0, n);
            if (bos.size() > cap) throw new IllegalArgumentException("payload too large");
        }
        return bos.toByteArray();
    }

    private static String readText(File f, int cap) throws Exception {
        try (FileInputStream in = new FileInputStream(f)) {
            return new String(readAll(in, cap), StandardCharsets.UTF_8);
        }
    }

    // -------------------------------------------------------------- main util

    private interface MainTask<T> { T run() throws Exception; }

    private static <T> T onMain(MainTask<T> task, long timeoutMs) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) return task.run();
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<Object> val = new AtomicReference<>();
        AtomicReference<Exception> err = new AtomicReference<>();
        MAIN.post(() -> {
            try { val.set(task.run()); }
            catch (Exception e) { err.set(e); }
            finally { latch.countDown(); }
        });
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) throw new IllegalStateException("main thread timeout");
        if (err.get() != null) throw err.get();
        @SuppressWarnings("unchecked") T t = (T) val.get();
        return t;
    }

    private static MicroActivity requireActivity() {
        MicroActivity act = ContextHolder.getActivity();
        if (act == null) throw new IllegalStateException("no game running");
        return act;
    }

    private static String runningGameName(Activity act) {
        String name = "unknown";
        try {
            Intent i = act.getIntent();
            String extra = i.getStringExtra("midletName");
            if (extra != null && !extra.isEmpty()) name = extra;
            if (i.getData() != null && i.getData().getPath() != null) {
                String[] seg = i.getData().getPath().split("/");
                for (int k = 0; k + 1 < seg.length; k++)
                    if ("converted".equals(seg[k])) { name = seg[k + 1]; break; }
            }
        } catch (Throwable ignored) {}
        return name;
    }

    // --------------------------------------------------------------- commands

    // Package-private on purpose: BridgeConsoleActivity (in-app WebView path)
    // reuses this exact dispatcher, so both transports share one core-lock.
    static Object execute(JSONObject cmd) throws Exception {
        String type = cmd.optString("type", "");
        switch (type) {
            case "ping": return statusInfo();
            case "status": return statusInfo();
            case "screenshot": return screenshot(cmd.optInt("quality", 80));
            case "tap": return tap(cmd);
            case "swipe": return swipe(cmd);
            case "key": return key(cmd.optString("key", ""));
            case "list": return list(cmd.optString("path", ""));
            case "read": return readFile(cmd);
            case "write": return writeFile(cmd);
            case "delete": return deleteFile(cmd.optString("path", ""));
            case "launch": return launch(cmd.optString("game", ""));
            case "stop": return stopGame();
            default: throw new IllegalArgumentException("unknown cmd type: " + type);
        }
    }

    private static JSONObject screenshot(int quality) throws Exception {
        String b64 = onMain(() -> {
            MicroActivity act = requireActivity();
            View decor = act.getWindow().getDecorView();
            int w = decor.getWidth(), h = decor.getHeight();
            if (w <= 0 || h <= 0) throw new IllegalStateException("game view not laid out yet");
            Bitmap bmp = captureBitmap(act, decor, w, h);
            if (bmp == null) throw new IllegalStateException("screenshot failed");
            if (bmp.getWidth() > MAX_SHOT_WIDTH) {
                float s = (float) MAX_SHOT_WIDTH / bmp.getWidth();
                Bitmap scaled = Bitmap.createScaledBitmap(bmp, MAX_SHOT_WIDTH,
                        Math.max(1, (int) (bmp.getHeight() * s)), true);
                if (scaled != bmp) bmp.recycle();
                bmp = scaled;
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.JPEG, Math.max(10, Math.min(95, quality)), bos);
            bmp.recycle();
            return Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
        }, 10_000);
        JSONObject o = new JSONObject();
        o.put("mime", "image/jpeg");
        o.put("dataBase64", b64);
        o.put("dataUrl", "data:image/jpeg;base64," + b64);
        return o;
    }

    private static Bitmap captureBitmap(Activity act, View decor, int w, int h) throws Exception {
        // Preferred: PixelCopy grabs the real surface (incl. SurfaceView content).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<Integer> status = new AtomicReference<>(-1);
            PixelCopy.request(act.getWindow(), bmp, r -> { status.set(r); latch.countDown(); }, MAIN);
            if (latch.await(3, TimeUnit.SECONDS) && status.get() == PixelCopy.SUCCESS) return bmp;
            bmp.recycle();
        }
        // Fallback: software-draw the view hierarchy.
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        decor.draw(canvas);
        return bmp;
    }

    private static float[] xy(View decor, JSONObject cmd, String kx, String ky) {
        double x = cmd.optDouble(kx, 0.5), y = cmd.optDouble(ky, 0.5);
        float fx = x <= 1.0 ? (float) (x * decor.getWidth()) : (float) x;
        float fy = y <= 1.0 ? (float) (y * decor.getHeight()) : (float) y;
        return new float[]{fx, fy};
    }

    private static Void dispatchTouch(View decor, MotionEvent ev) {
        decor.dispatchTouchEvent(ev);
        ev.recycle();
        return null;
    }

    private static JSONObject tap(JSONObject cmd) throws Exception {
        onMain(() -> {
            MicroActivity act = requireActivity();
            View decor = act.getWindow().getDecorView();
            float[] p = xy(decor, cmd, "x", "y");
            long now = SystemClock.uptimeMillis();
            dispatchTouch(decor, MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, p[0], p[1], 0));
            long up = SystemClock.uptimeMillis() + 60;
            dispatchTouch(decor, MotionEvent.obtain(now, up, MotionEvent.ACTION_UP, p[0], p[1], 0));
            return null;
        }, 5_000);
        return new JSONObject().put("tapped", true);
    }

    private static JSONObject swipe(JSONObject cmd) throws Exception {
        int dur = Math.max(50, Math.min(3000, cmd.optInt("durationMs", 300)));
        onMain(() -> {
            MicroActivity act = requireActivity();
            View decor = act.getWindow().getDecorView();
            float[] a = xy(decor, cmd, "x1", "y1");
            float[] b = xy(decor, cmd, "x2", "y2");
            long now = SystemClock.uptimeMillis();
            dispatchTouch(decor, MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, a[0], a[1], 0));
            int steps = 12;
            CountDownLatch done = new CountDownLatch(1);
            for (int i = 1; i <= steps; i++) {
                final int step = i;
                MAIN.postDelayed(() -> {
                    float fx = a[0] + (b[0] - a[0]) * step / steps;
                    float fy = a[1] + (b[1] - a[1]) * step / steps;
                    int action = step == steps ? MotionEvent.ACTION_UP : MotionEvent.ACTION_MOVE;
                    dispatchTouch(decor, MotionEvent.obtain(now, SystemClock.uptimeMillis(), action, fx, fy, 0));
                    if (step == steps) done.countDown();
                }, Math.max(1, dur * i / steps));
            }
            if (!done.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("swipe timeout");
            return null;
        }, 8_000);
        return new JSONObject().put("swiped", true);
    }

    private static int keyCodeFor(String raw) {
        String k = raw.trim().toUpperCase();
        switch (k) {
            case "0": return KeyEvent.KEYCODE_0;
            case "1": return KeyEvent.KEYCODE_1;
            case "2": return KeyEvent.KEYCODE_2;
            case "3": return KeyEvent.KEYCODE_3;
            case "4": return KeyEvent.KEYCODE_4;
            case "5": return KeyEvent.KEYCODE_5;
            case "6": return KeyEvent.KEYCODE_6;
            case "7": return KeyEvent.KEYCODE_7;
            case "8": return KeyEvent.KEYCODE_8;
            case "9": return KeyEvent.KEYCODE_9;
            case "*": return KeyEvent.KEYCODE_STAR;
            case "#": return KeyEvent.KEYCODE_POUND;
            case "UP": return KeyEvent.KEYCODE_DPAD_UP;
            case "DOWN": return KeyEvent.KEYCODE_DPAD_DOWN;
            case "LEFT": return KeyEvent.KEYCODE_DPAD_LEFT;
            case "RIGHT": return KeyEvent.KEYCODE_DPAD_RIGHT;
            case "OK": case "SELECT": case "FIRE": return KeyEvent.KEYCODE_DPAD_CENTER;
            case "ENTER": return KeyEvent.KEYCODE_ENTER;
            case "BACK": return KeyEvent.KEYCODE_BACK;
            case "SOFT_LEFT": case "SOFTLEFT": case "LSK": return KeyEvent.KEYCODE_SOFT_LEFT;
            case "SOFT_RIGHT": case "SOFTRIGHT": case "RSK": return KeyEvent.KEYCODE_SOFT_RIGHT;
            case "MENU": return KeyEvent.KEYCODE_MENU;
            case "VOL_UP": case "VOLUME_UP": return KeyEvent.KEYCODE_VOLUME_UP;
            case "VOL_DOWN": case "VOLUME_DOWN": return KeyEvent.KEYCODE_VOLUME_DOWN;
            case "CLEAR": case "DEL": return KeyEvent.KEYCODE_DEL;
            default: throw new IllegalArgumentException("unknown key: " + raw);
        }
    }

    private static JSONObject key(String name) throws Exception {
        int code = keyCodeFor(name);
        onMain(() -> {
            MicroActivity act = requireActivity();
            long now = SystemClock.uptimeMillis();
            act.dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0));
            act.dispatchKeyEvent(new KeyEvent(now, now + 60, KeyEvent.ACTION_UP, code, 0));
            return null;
        }, 5_000);
        return new JSONObject().put("key", name).put("keycode", code);
    }

    // ------------------------------------------------------------ file safety

    private static File sandbox(String rel) throws Exception {
        File root = emulatorDir().getCanonicalFile();
        String r = rel == null ? "" : rel.replace('\\', '/');
        while (r.startsWith("/")) r = r.substring(1);
        File f = r.isEmpty() ? root : new File(root, r).getCanonicalFile();
        String rootPath = root.getAbsolutePath();
        String p = f.getAbsolutePath();
        if (!p.equals(rootPath) && !p.startsWith(rootPath + File.separator))
            throw new SecurityException("path escapes emulator dir: " + rel);
        return f;
    }

    private static String relToRoot(File canonical) throws Exception {
        String root = emulatorDir().getCanonicalFile().getAbsolutePath();
        String p = canonical.getAbsolutePath();
        if (p.equals(root)) return "";
        return p.substring(root.length() + 1).replace(File.separatorChar, '/');
    }

    private static void checkWritable(File canonical) throws Exception {
        String rel = relToRoot(canonical);
        if (rel.isEmpty()) throw new SecurityException("refusing to write emulator root itself");
        if (rel.equals("bridge.json")) return;
        String top = rel.contains("/") ? rel.substring(0, rel.indexOf('/')) : rel;
        if (!WRITE_TOP_DIRS.contains(top))
            throw new SecurityException("write denied outside whitelist (top dir '" + top + "'): " + rel);
        // Never overwrite the dex of the game that is currently running.
        MicroActivity act = ContextHolder.getActivity();
        if (act != null && rel.startsWith("converted/")) {
            String game = runningGameName(act);
            if (rel.equals("converted/" + game + "/converted.dex")
                    || rel.equals("converted/" + game + "/converted.dex.conf"))
                throw new SecurityException("game '" + game + "' is running; stop it before writing its dex");
        }
    }

    private static void mkdirsInside(File dir) throws Exception {
        File root = emulatorDir().getCanonicalFile();
        if (!dir.getAbsolutePath().startsWith(root.getAbsolutePath()))
            throw new SecurityException("mkdir outside emulator dir");
        if (!dir.exists() && !dir.mkdirs()) throw new IllegalStateException("cannot create dir " + dir);
    }

    private static JSONObject list(String path) throws Exception {
        File dir = sandbox(path);
        if (!dir.isDirectory()) throw new IllegalArgumentException("not a directory: " + path);
        File[] kids = dir.listFiles();
        JSONArray arr = new JSONArray();
        if (kids != null) {
            Arrays.sort(kids, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
            for (File k : kids) {
                JSONObject o = new JSONObject();
                o.put("name", k.getName());
                o.put("dir", k.isDirectory());
                o.put("size", k.isDirectory() ? 0 : k.length());
                o.put("modified", k.lastModified());
                arr.put(o);
            }
        }
        return new JSONObject().put("path", relToRoot(dir)).put("entries", arr);
    }

    private static JSONObject readFile(JSONObject cmd) throws Exception {
        File f = sandbox(cmd.optString("path", ""));
        if (!f.isFile()) throw new IllegalArgumentException("not a file: " + cmd.optString("path", ""));
        if (f.length() > MAX_FILE_BYTES) throw new IllegalArgumentException("file too large for bridge read");
        byte[] bytes;
        try (FileInputStream in = new FileInputStream(f)) { bytes = readAll(in, (int) MAX_FILE_BYTES); }
        String enc = cmd.optString("encoding", "auto");
        JSONObject o = new JSONObject();
        o.put("path", relToRoot(f));
        o.put("size", bytes.length);
        if ("base64".equals(enc)) {
            o.put("encoding", "base64");
            o.put("content", Base64.encodeToString(bytes, Base64.NO_WRAP));
        } else {
            o.put("encoding", "text");
            o.put("content", new String(bytes, StandardCharsets.UTF_8));
        }
        return o;
    }

    private static JSONObject writeFile(JSONObject cmd) throws Exception {
        File f = sandbox(cmd.optString("path", ""));
        checkWritable(f);
        String enc = cmd.optString("encoding", "text");
        String content = cmd.optString("content", "");
        byte[] bytes = "base64".equals(enc)
                ? Base64.decode(content, Base64.DEFAULT)
                : content.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_FILE_BYTES) throw new IllegalArgumentException("write payload too large");
        File parent = f.getParentFile();
        if (parent != null) mkdirsInside(parent);
        try (FileOutputStream out = new FileOutputStream(f)) { out.write(bytes); }
        return new JSONObject().put("path", relToRoot(f)).put("size", bytes.length);
    }

    private static JSONObject deleteFile(String path) throws Exception {
        File f = sandbox(path);
        checkWritable(f);
        if (f.getAbsolutePath().equals(emulatorDir().getCanonicalFile().getAbsolutePath()))
            throw new SecurityException("refusing to delete emulator root");
        boolean ok = deleteRecursively(f);
        return new JSONObject().put("path", relToRoot(f)).put("deleted", ok);
    }

    private static boolean deleteRecursively(File f) {
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRecursively(k);
        }
        return f.delete();
    }

    // -------------------------------------------------------------- lifecycle

    private static JSONObject launch(String gameRaw) throws Exception {
        String game = gameRaw.trim().replace('\\', '/');
        if (game.contains("/")) game = game.substring(game.lastIndexOf('/') + 1);
        if (game.isEmpty() || game.contains(".."))
            throw new IllegalArgumentException("bad game name: " + gameRaw);
        File dir = sandbox("converted/" + game);
        if (!new File(dir, "converted.dex").isFile())
            throw new IllegalArgumentException("no converted.dex for game: " + game);
        final String g = game;
        final String path = dir.getAbsolutePath();
        onMain(() -> {
            Config.startApp(appCtx, g, path, false);
            return null;
        }, 5_000);
        return new JSONObject().put("launched", g);
    }

    private static JSONObject stopGame() throws Exception {
        onMain(() -> {
            MicroActivity act = requireActivity();
            act.finish();
            return null;
        }, 5_000);
        return new JSONObject().put("stopped", true);
    }
}
