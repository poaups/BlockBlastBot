package com.blockbot;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.hardware.HardwareBuffer;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.blockbot.core.Board;
import com.blockbot.core.Piece;
import com.blockbot.core.Solver;
import com.blockbot.core.Vision;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * The bot: an accessibility service that takes screenshots (Android 11+),
 * reads the board, asks the solver for the best move and drags the piece
 * with an injected gesture. A small floating panel starts/stops it.
 */
public class BotService extends AccessibilityService {
    private static final String TAG = "BlockBot";
    static volatile BotService instance;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService shotExec = Executors.newSingleThreadExecutor();
    private HandlerThread workerThread;
    private volatile boolean running;
    private long lastShotAt;

    // overlay
    private WindowManager wm;
    private LinearLayout panel;
    private TextView btn, status;
    private WindowManager.LayoutParams panelLp;

    // calibration: where the dragged piece's centre is relative to the finger, in board cells
    private SharedPreferences prefs;
    private boolean calibrated;
    private double offX, offY;
    private boolean chainedGestures = true;

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onServiceConnected() {
        instance = this;
        prefs = getSharedPreferences("bot", MODE_PRIVATE);
        loadCalibration();
        showOverlay();
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }

    @Override public void onInterrupt() { stopBot(); }

    @Override
    public void onDestroy() {
        stopBot();
        removeOverlay();
        instance = null;
        super.onDestroy();
    }

    void loadCalibration() {
        calibrated = prefs.getBoolean("cal", false);
        offX = prefs.getFloat("offX", 0f);
        offY = prefs.getFloat("offY", -2.0f);
    }

    void resetCalibration() {
        prefs.edit().putBoolean("cal", false).apply();
        loadCalibration();
        setStatus("Calibration effacée");
    }

    private void saveCalibration() {
        prefs.edit().putBoolean("cal", calibrated)
                .putFloat("offX", (float) offX).putFloat("offY", (float) offY).apply();
    }

    private int moveDelayMs() { return prefs.getInt("delay", 550); }

    // ------------------------------------------------------------------ overlay

    private void showOverlay() {
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        float d = getResources().getDisplayMetrics().density;
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.HORIZONTAL);
        panel.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xCC111111);
        bg.setCornerRadius(14 * d);
        panel.setBackground(bg);
        int p = (int) (8 * d);
        panel.setPadding(p, p / 2, p, p / 2);

        btn = new TextView(this);
        btn.setText("▶ START");
        btn.setTextColor(Color.WHITE);
        btn.setTextSize(15);
        btn.setPadding(p, p, p, p);
        btn.setOnClickListener(v -> { if (running) stopBot(); else startBot(); });
        panel.addView(btn);

        status = new TextView(this);
        status.setText("prêt");
        status.setTextColor(0xFFDDDDDD);
        status.setTextSize(12);
        status.setPadding(p, 0, p, 0);
        status.setMaxWidth((int) (190 * d));
        panel.addView(status);

        panelLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.TOP | Gravity.START;
        panelLp.x = (int) (10 * d);
        panelLp.y = (int) (getResources().getDisplayMetrics().heightPixels * 0.90);

        // drag the panel by its status text
        status.setOnTouchListener(new View.OnTouchListener() {
            float sx, sy; int ox, oy;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        sx = e.getRawX(); sy = e.getRawY(); ox = panelLp.x; oy = panelLp.y; return true;
                    case MotionEvent.ACTION_MOVE:
                        panelLp.x = ox + (int) (e.getRawX() - sx);
                        panelLp.y = oy + (int) (e.getRawY() - sy);
                        wm.updateViewLayout(panel, panelLp);
                        return true;
                }
                return false;
            }
        });
        wm.addView(panel, panelLp);
    }

    private void removeOverlay() {
        if (panel != null && wm != null) {
            try { wm.removeView(panel); } catch (Exception ignored) { }
            panel = null;
        }
    }

    private void setStatus(String s) {
        Log.i(TAG, s);
        main.post(() -> { if (status != null) status.setText(s); });
    }

    private void setRunningUi(boolean on) {
        main.post(() -> {
            if (btn != null) btn.setText(on ? "■ STOP" : "▶ START");
            if (panel != null && panelLp != null) {
                if (on) panelLp.flags |= WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
                else panelLp.flags &= ~WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
                try { wm.updateViewLayout(panel, panelLp); } catch (Exception ignored) { }
            }
        });
    }

    // ------------------------------------------------------------------ control

    void startBot() {
        if (running) return;
        running = true;
        setRunningUi(true);
        workerThread = new HandlerThread("bot");
        workerThread.start();
        new Handler(workerThread.getLooper()).post(() -> {
            try { loop(); }
            catch (InterruptedException ignored) { }
            catch (Throwable t) { Log.e(TAG, "crash", t); setStatus("Erreur: " + t); }
            running = false;
            setRunningUi(false);
        });
    }

    void stopBot() {
        running = false;
        if (workerThread != null) { workerThread.quitSafely(); workerThread = null; }
        setRunningUi(false);
    }

    // ------------------------------------------------------------------ screenshots

    static final class Frame {
        final int[] px; final int w, h;
        Frame(int[] px, int w, int h) { this.px = px; this.w = w; this.h = h; }
    }

    /** Blocking screenshot (Android limits them to ~3 per second). */
    private Frame capture() throws InterruptedException {
        for (int attempt = 0; attempt < 4; attempt++) {
            long wait = 360 - (System.currentTimeMillis() - lastShotAt);
            if (wait > 0) Thread.sleep(wait);
            lastShotAt = System.currentTimeMillis();
            final Frame[] result = new Frame[1];
            final CountDownLatch latch = new CountDownLatch(1);
            takeScreenshot(Display.DEFAULT_DISPLAY, shotExec, new TakeScreenshotCallback() {
                @Override public void onSuccess(ScreenshotResult shot) {
                    HardwareBuffer hb = shot.getHardwareBuffer();
                    try {
                        Bitmap hw = Bitmap.wrapHardwareBuffer(hb, shot.getColorSpace());
                        if (hw != null) {
                            Bitmap sw = hw.copy(Bitmap.Config.ARGB_8888, false);
                            hw.recycle();
                            int w = sw.getWidth(), h = sw.getHeight();
                            int[] px = new int[w * h];
                            sw.getPixels(px, 0, w, 0, 0, w, h);
                            sw.recycle();
                            result[0] = new Frame(px, w, h);
                        }
                    } catch (Throwable t) {
                        Log.e(TAG, "screenshot decode", t);
                    } finally {
                        hb.close();
                        latch.countDown();
                    }
                }
                @Override public void onFailure(int errorCode) {
                    Log.w(TAG, "screenshot failed " + errorCode);
                    latch.countDown();
                }
            });
            latch.await(3, TimeUnit.SECONDS);
            if (result[0] != null) return result[0];
            Thread.sleep(400);
        }
        return null;
    }

    // ------------------------------------------------------------------ gestures

    private boolean dispatch(GestureDescription.StrokeDescription stroke) throws InterruptedException {
        GestureDescription g = new GestureDescription.Builder().addStroke(stroke).build();
        final boolean[] ok = new boolean[1];
        final CountDownLatch latch = new CountDownLatch(1);
        boolean sent = dispatchGesture(g, new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription d) { ok[0] = true; latch.countDown(); }
            @Override public void onCancelled(GestureDescription d) { ok[0] = false; latch.countDown(); }
        }, main);
        if (!sent) return false;
        latch.await(5, TimeUnit.SECONDS);
        return ok[0];
    }

    private static Path line(float x0, float y0, float x1, float y1) {
        Path p = new Path();
        p.moveTo(x0, y0);
        p.lineTo(x1, y1);
        return p;
    }

    /**
     * Press at (x0,y0), drag to (x1,y1). If holdThenScreenshot is true, the finger stays down at
     * the end, a screenshot is taken and returned, then the finger is released.
     */
    private Frame drag(float x0, float y0, float x1, float y1, int moveMs, boolean holdThenScreenshot)
            throws InterruptedException {
        if (chainedGestures) {
            GestureDescription.StrokeDescription s1 =
                    new GestureDescription.StrokeDescription(line(x0, y0, x0 + 1, y0 + 1), 0, 90, true);
            if (dispatch(s1)) {
                GestureDescription.StrokeDescription s2 =
                        s1.continueStroke(line(x0 + 1, y0 + 1, x1, y1), 0, moveMs, true);
                if (dispatch(s2)) {
                    Frame f = null;
                    if (holdThenScreenshot) { Thread.sleep(250); f = capture(); }
                    else Thread.sleep(60);
                    GestureDescription.StrokeDescription s3 =
                            s2.continueStroke(line(x1, y1, x1 + 1, y1), 0, 60, false);
                    dispatch(s3);
                    return f;
                }
            }
            Log.w(TAG, "chained gestures not supported, falling back");
            chainedGestures = false;
            Thread.sleep(300);
        }
        dispatch(new GestureDescription.StrokeDescription(line(x0, y0, x1, y1), 0, moveMs + 250, false));
        return null;
    }

    // ------------------------------------------------------------------ main loop

    private static final class Pending {
        long before, expected; Piece piece; int row, col;
    }

    private void loop() throws InterruptedException {
        Solver solver = new Solver();
        Vision.Layout L = null;
        Pending pending = null;
        int misses = 0, noMove = 0, moves = 0, noBoard = 0;
        setStatus("démarrage…");
        while (running) {
            Frame f1 = capture();
            if (f1 == null) { setStatus("capture d'écran impossible"); Thread.sleep(1000); continue; }
            Vision.Layout nl = Vision.detect(f1.px, f1.w, f1.h);
            if (nl == null) {
                if (++noBoard % 3 == 0) setStatus("grille introuvable (pub / menu ?)");
                Thread.sleep(700);
                continue;
            }
            noBoard = 0;
            L = nl;
            Vision.State s1 = Vision.read(f1.px, f1.w, f1.h, L);
            if (s1.pieceCount() == 0) { Thread.sleep(200); continue; }
            // wait until the screen is stable (animations finished)
            Frame f2 = capture();
            if (f2 == null || f2.w != f1.w) continue;
            Vision.State s = Vision.read(f2.px, f2.w, f2.h, L);
            if (!s.sameAs(s1)) continue;

            // did the previous move land where we wanted?
            if (pending != null) {
                checkLanding(pending, s.board, L);
                if (s.board == pending.before) {
                    misses++;
                    if (misses >= 2) { calibrated = false; misses = 0; setStatus("pièce ratée → recalibrage"); }
                } else misses = 0;
                pending = null;
            }

            if (!calibrated) {
                calibrate(f2, L, s);
                continue;
            }

            Solver.Move m = solver.bestMove(s.board, s.tray);
            if (m == null) {
                if (++noMove >= 3) {
                    setStatus("Game over : plus aucun coup possible (" + moves + " coups)");
                    running = false;
                    break;
                }
                Thread.sleep(500);
                continue;
            }
            noMove = 0;
            Piece p = s.tray[m.slot];
            double cx = L.gridX + (m.col + p.w / 2.0) * L.pitch;
            double cy = L.gridY + (m.row + p.h / 2.0) * L.pitch;
            float fx = (float) clamp(cx - offX * L.pitch, 1, f2.w - 2);
            float fy = (float) clamp(cy - offY * L.pitch, 1, f2.h - 2);

            pending = new Pending();
            pending.before = s.board;
            pending.piece = p;
            pending.row = m.row;
            pending.col = m.col;
            long[] out = new long[1];
            Board.place(s.board, p.mask << (m.row * 8 + m.col), out);
            pending.expected = out[0];

            moves++;
            setStatus("coup " + moves + " : " + p + " → (" + m.row + "," + m.col + ")");
            drag((float) s.trayX[m.slot], (float) s.trayY[m.slot], fx, fy, 260, false);
            Thread.sleep(moveDelayMs());
        }
    }

    private static double clamp(double v, double a, double b) { return Math.max(a, Math.min(b, v)); }

    /** If the piece landed one or more cells away from the target, correct the offset. */
    private void checkLanding(Pending pd, long now, Vision.Layout L) {
        if (now == pd.expected || now == pd.before) return;
        long[] out = new long[1];
        long starts = pd.piece.placements(pd.before);
        int bestD = 99, br = 0, bc = 0;
        while (starts != 0) {
            int pos = Long.numberOfTrailingZeros(starts);
            starts &= starts - 1;
            Board.place(pd.before, pd.piece.mask << pos, out);
            if (out[0] == now) {
                int r = pos / 8, c = pos % 8;
                int d = Math.abs(r - pd.row) + Math.abs(c - pd.col);
                if (d < bestD) { bestD = d; br = r; bc = c; }
            }
        }
        if (bestD == 99 || bestD == 0) return;
        int dr = br - pd.row, dc = bc - pd.col;
        // landed too far by (dr,dc): the real offset is bigger by that amount
        offX += dc;
        offY += dr;
        saveCalibration();
        setStatus("correction visée (" + dr + "," + dc + ")");
    }

    /**
     * Picks up the smallest piece, holds it above the board, takes a screenshot to see where
     * the game draws it relative to the finger, then lets it go (it returns to the tray).
     */
    private void calibrate(Frame before, Vision.Layout L, Vision.State s) throws InterruptedException {
        setStatus("calibration…");
        int slot = -1;
        for (int i = 0; i < 3; i++)
            if (s.tray[i] != null && (slot < 0 || s.tray[i].size() < s.tray[slot].size())) slot = i;
        if (slot < 0) return;
        Piece p = s.tray[slot];
        float qx = before.w / 2f;
        float qy = (float) Math.max(before.h * 0.12, L.top - 0.4 * L.pitch);
        Frame held = drag((float) s.trayX[slot], (float) s.trayY[slot], qx, qy, 300, true);
        Thread.sleep(600);
        if (held != null) {
            double[] fl = Vision.findFloating(before.px, held.px, before.w, before.h, L.top + L.size);
            if (fl != null) {
                double ratio = (fl[2] / p.w) / (fl[3] / p.h);
                double scale = (fl[2] / p.w) / L.pitch;
                if (ratio > 0.7 && ratio < 1.4 && scale > 0.5 && scale < 1.5) {
                    offX = (fl[0] - qx) / L.pitch;
                    offY = (fl[1] - qy) / L.pitch;
                    calibrated = true;
                    saveCalibration();
                    setStatus(String.format("calibré : décalage %.2f / %.2f cases", offX, offY));
                    return;
                }
            }
            setStatus("calibration: pièce non vue, valeurs par défaut");
        } else {
            setStatus("calibration simple (valeurs par défaut)");
        }
        // fall back to defaults; landing checks will refine them
        offX = 0;
        offY = -2.0;
        calibrated = true;
        saveCalibration();
    }
}
