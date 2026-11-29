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

import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * The bot: an accessibility service that takes screenshots (Android 11+),
 * reads the board, asks the solver for the best move and drags the piece
 * with an injected gesture. A small floating panel starts/stops it.
 *
 * Every drag is ONE uninterrupted stroke (press, move, stay still on the target, release):
 * chained strokes get cancelled on some phones, and the game then puts the piece back.
 * Calibration happens during real moves: while the finger rests on the target a screenshot
 * is taken, the dragged piece is located, and the finger/piece offset is updated.
 */
public class BotService extends AccessibilityService {
    private static final String TAG = "BlockBot";
    static volatile BotService instance;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService shotExec = Executors.newSingleThreadExecutor();
    private HandlerThread workerThread;
    private volatile boolean running;
    private long lastShotAt;
    private int shotInterval = 350;   // grows automatically if the phone refuses screenshots
    private int lastShotError;

    // overlay
    private WindowManager wm;
    private LinearLayout panel;
    private TextView btn, status;
    private WindowManager.LayoutParams panelLp;

    // aim: where the dragged piece's centre is relative to the finger, in board cells.
    // Vertical offset is learnt separately for each piece height (1..5 cells).
    private static final double DEFAULT_OFF_Y = -3.0;
    private SharedPreferences prefs;
    private double offX;
    private final double[] offY = new double[6];
    private final boolean[] known = new boolean[6];
    private int movesSinceMeasure;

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
        offX = prefs.getFloat("v3offX", 0f);
        for (int h = 1; h <= 5; h++) {
            known[h] = prefs.getBoolean("v3k" + h, false);
            offY[h] = prefs.getFloat("v3oy" + h, (float) DEFAULT_OFF_Y);
        }
    }

    void resetCalibration() {
        SharedPreferences.Editor e = prefs.edit().remove("v3offX");
        for (int h = 1; h <= 5; h++) e.remove("v3k" + h).remove("v3oy" + h);
        e.apply();
        loadCalibration();
        setStatus("Calibration effacée");
    }

    private void saveCalibration() {
        SharedPreferences.Editor e = prefs.edit().putFloat("v3offX", (float) offX);
        for (int h = 1; h <= 5; h++) e.putBoolean("v3k" + h, known[h]).putFloat("v3oy" + h, (float) offY[h]);
        e.apply();
    }

    /** Vertical offset for a piece of height h: measured value, else the closest measured height. */
    private double offYFor(int h) {
        if (known[h]) return offY[h];
        for (int d = 1; d <= 4; d++) {
            if (h - d >= 1 && known[h - d]) return offY[h - d];
            if (h + d <= 5 && known[h + d]) return offY[h + d];
        }
        return offY[h];
    }

    private int moveDelayMs() { return prefs.getInt("delay2", 200); }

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
        status.setText(BuildConfig.VERSION_TAG + " prêt");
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
        panelLp.x = prefs.getInt("panelX", (int) (10 * d));
        panelLp.y = prefs.getInt("panelY", (int) (getResources().getDisplayMetrics().heightPixels * 0.90));

        // drag the panel by its status text (position is remembered)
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
                    case MotionEvent.ACTION_UP:
                        prefs.edit().putInt("panelX", panelLp.x).putInt("panelY", panelLp.y).apply();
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

    /** Blocking screenshot. Android limits the rate; the interval adapts if the phone complains. */
    private Frame capture() throws InterruptedException {
        for (int attempt = 0; attempt < 6 && running; attempt++) {
            long wait = shotInterval - (System.currentTimeMillis() - lastShotAt);
            if (wait > 0) Thread.sleep(wait);
            lastShotAt = System.currentTimeMillis();
            final Frame[] result = new Frame[1];
            final int[] err = {0};
            final CountDownLatch latch = new CountDownLatch(1);
            try {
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
                            } else err[0] = 100;
                        } catch (Throwable t) {
                            Log.e(TAG, "screenshot decode", t);
                            err[0] = 101;
                        } finally {
                            hb.close();
                            latch.countDown();
                        }
                    }
                    @Override public void onFailure(int errorCode) {
                        err[0] = errorCode;
                        latch.countDown();
                    }
                });
            } catch (Throwable t) {
                Log.e(TAG, "takeScreenshot", t);
                err[0] = 102;
                latch.countDown();
            }
            if (!latch.await(3, TimeUnit.SECONDS)) err[0] = 103;
            if (result[0] != null) return result[0];
            lastShotError = err[0];
            Log.w(TAG, "screenshot failed " + err[0]);
            if (err[0] == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                shotInterval = Math.min(1200, shotInterval + 100);
            } else {
                Thread.sleep(150L * (attempt + 1));
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ gestures

    /**
     * One continuous stroke: press at (x0,y0), stay still pressDwell ms, move to (x1,y1) in
     * moveMs, stay still endDwell ms, release. "Staying still" is done with a 1-pixel wiggle,
     * because a stroke's time is spread along the length of its path.
     */
    private static GestureDescription.StrokeDescription stroke(float x0, float y0, float x1, float y1,
                                                                int pressDwell, int moveMs, int endDwell) {
        double travel = Math.max(1.0, Math.hypot(x1 - x0, y1 - y0));
        double perMs = travel / moveMs;              // path length per millisecond
        int startWiggles = (int) Math.ceil(pressDwell * perMs / 2.0);
        int endWiggles = (int) Math.ceil(endDwell * perMs / 2.0);
        Path p = new Path();
        p.moveTo(x0, y0);
        for (int i = 0; i < startWiggles; i++) { p.lineTo(x0 + 1, y0); p.lineTo(x0, y0); }
        p.lineTo(x1, y1);
        for (int i = 0; i < endWiggles; i++) { p.lineTo(x1 + 1, y1); p.lineTo(x1, y1); }
        long total = pressDwell + moveMs + endDwell;
        return new GestureDescription.StrokeDescription(p, 0, total);
    }

    /** Starts a gesture; returns a latch that opens when it is finished. */
    private CountDownLatch startGesture(GestureDescription.StrokeDescription s) {
        final CountDownLatch latch = new CountDownLatch(1);
        GestureDescription g = new GestureDescription.Builder().addStroke(s).build();
        boolean sent = dispatchGesture(g, new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription d) { latch.countDown(); }
            @Override public void onCancelled(GestureDescription d) { Log.w(TAG, "gesture cancelled"); latch.countDown(); }
        }, main);
        if (!sent) latch.countDown();
        return latch;
    }

    // ------------------------------------------------------------------ main loop

    private boolean forceMeasure;

    private static final class Pending {
        long before, expected; Piece piece; int row, col; Piece[] trayAfter;
    }

    private void loop() throws InterruptedException {
        Solver solver = new Solver();
        Pending pending = null;
        forceMeasure = false;
        int misses = 0, noMove = 0, moves = 0, noBoard = 0, noShot = 0;
        setStatus("démarrage…");
        while (running) {
            Frame f = capture();
            if (f == null) {
                if (++noShot >= 2) setStatus("capture refusée (code " + lastShotError + "), j'insiste…");
                Thread.sleep(300);
                continue;
            }
            noShot = 0;
            Vision.Layout L = Vision.detect(f.px, f.w, f.h);
            if (L == null) {
                if (++noBoard % 3 == 0) setStatus("grille introuvable (pub / menu ?)");
                Thread.sleep(500);
                continue;
            }
            noBoard = 0;
            Vision.State s = Vision.read(f.px, f.w, f.h, L);

            // Fast path: the screen shows exactly what we expected after our last move.
            boolean trusted = pending != null && s.board == pending.expected && sameTray(s.tray, pending.trayAfter);
            if (!trusted) {
                // otherwise make sure the screen is stable (animations finished)
                Frame f2 = capture();
                if (f2 == null || f2.w != f.w) continue;
                Vision.State s2 = Vision.read(f2.px, f2.w, f2.h, L);
                if (!s.sameAs(s2)) continue;
                f = f2;
                s = s2;
            }
            if (s.pieceCount() == 0) { Thread.sleep(150); continue; }

            // did the previous move land where we wanted?
            if (pending != null) {
                if (s.board == pending.before) {
                    misses++;
                    known[pending.piece.h] = false;   // re-measure this piece height
                    forceMeasure = true;
                    setStatus("pièce refusée → je re-mesure la visée");
                } else {
                    misses = 0;
                    checkLanding(pending, s.board);
                }
                pending = null;
            }

            Solver.Move m = solver.bestMove(s.board, s.tray);
            if (m == null) {
                if (++noMove >= 3) {
                    setStatus("Game over : plus aucun coup possible (" + moves + " coups)");
                    running = false;
                    break;
                }
                Thread.sleep(400);
                continue;
            }
            noMove = 0;
            Piece p = s.tray[m.slot];
            double cx = L.gridX + (m.col + p.w / 2.0) * L.pitch;
            double cy = L.gridY + (m.row + p.h / 2.0) * L.pitch;
            float fx = (float) clamp(cx - offX * L.pitch, 2, f.w - 3);
            float fy = (float) clamp(cy - offYFor(p.h) * L.pitch, 2, f.h - 3);
            float sx = (float) s.trayX[m.slot], sy = (float) s.trayY[m.slot];

            pending = new Pending();
            pending.before = s.board;
            pending.piece = p;
            pending.row = m.row;
            pending.col = m.col;
            pending.trayAfter = s.tray.clone();
            pending.trayAfter[m.slot] = null;
            long[] out = new long[1];
            Board.place(s.board, p.mask << (m.row * 8 + m.col), out);
            pending.expected = out[0];

            moves++;
            boolean measure = forceMeasure || !known[p.h] || movesSinceMeasure >= 25;
            setStatus((measure ? "mesure · " : "") + "coup " + moves + " : " + p + " → (" + m.row + "," + m.col + ")");
            if (measure) {
                forceMeasure = false;
                movesSinceMeasure = 0;
                int moveMs = 230;
                int endDwell = 350 + shotInterval;  // long enough to fit a screenshot in
                CountDownLatch done = startGesture(stroke(sx, sy, fx, fy, 50, moveMs, endDwell));
                Thread.sleep(50 + moveMs + 150);  // let the piece settle under the finger
                Frame mid = capture();
                boolean stillHeld = done.getCount() > 0;  // screenshot taken before release?
                done.await(5, TimeUnit.SECONDS);
                if (mid != null && mid.w == f.w && stillHeld) measureOffset(f, mid, L, p, fx, fy);
                else Log.i(TAG, "measure: screenshot too late");
            } else {
                movesSinceMeasure++;
                CountDownLatch done = startGesture(stroke(sx, sy, fx, fy, 40, 190, 170));
                done.await(4, TimeUnit.SECONDS);
            }
            Thread.sleep(moveDelayMs());
        }
    }

    private static boolean sameTray(Piece[] a, Piece[] b) {
        for (int i = 0; i < 3; i++) {
            if (a[i] == null ? b[i] != null : !a[i].equals(b[i])) return false;
        }
        // all three used: a new set is sliding in, never trust a single screenshot then
        return a[0] != null || a[1] != null || a[2] != null;
    }

    private static double clamp(double v, double a, double b) { return Math.max(a, Math.min(b, v)); }

    /** Locates the dragged piece on the screenshot taken while the finger rests on the target. */
    private void measureOffset(Frame before, Frame mid, Vision.Layout L, Piece p, float fx, float fy) {
        double[] fl = Vision.findFloating(before.px, mid.px, mid.w, mid.h, L.trayTop, L.pitch);
        if (fl == null) { Log.i(TAG, "measure: piece not found"); setStatus("mesure : pièce non vue"); return; }
        double cw = fl[2] / L.pitch / p.w, ch = fl[3] / L.pitch / p.h;
        if (cw < 0.8 || cw > 1.35 || ch < 0.8 || ch > 1.35 || Math.abs(cw - ch) > 0.25) {
            // other things changed colour too (e.g. the game previewing a line clear): ignore
            Log.i(TAG, "measure: wrong size " + cw + " " + ch);
            setStatus("mesure ignorée (aperçu de ligne)");
            return;
        }
        double nx = (fl[0] - fx) / L.pitch, ny = (fl[1] - fy) / L.pitch;
        if (Math.abs(nx) > 2.5 || ny < -6 || ny > 2) { Log.i(TAG, "measure: implausible " + nx + " " + ny); return; }
        int h = p.h;
        double k = known[h] ? 0.6 : 1.0;
        offY[h] += k * (ny - offY[h]);
        offX += (known[h] ? 0.5 : 0.8) * (nx - offX);
        known[h] = true;
        saveCalibration();
        setStatus(String.format(Locale.FRANCE, "visée h%d mesurée : %.2f / %.2f", h, offX, offY[h]));
    }

    /** If the piece landed one or more cells away from the target, correct the offset. */
    private void checkLanding(Pending pd, long now) {
        if (now == pd.expected) return;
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
        // landed too far by (dr,dc): the real offset is bigger by about that much
        offX += 0.8 * dc;
        offY[pd.piece.h] += 0.8 * dr;
        known[pd.piece.h] = true;
        forceMeasure = true;
        saveCalibration();
        setStatus("correction visée (" + dr + "," + dc + ")");
    }
}
