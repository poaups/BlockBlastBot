package com.blockbot;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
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
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.blockbot.core.AdRules;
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
    private int shotFloor = 340;      // fastest pace this phone accepted without refusing
    private int lastShotError;
    private volatile int lastW, lastH;     // size of the last good screenshot

    // overlay
    private WindowManager wm;
    private LinearLayout panel;
    private TextView btn, status, loseBtn;
    private WindowManager.LayoutParams panelLp;

    // aim: where the dragged piece's centre is relative to the finger, in board cells.
    // The game holds a piece by its bottom edge, so a piece one cell taller sits half a cell
    // higher. Vertical offsets are learnt per piece height, horizontal ones per piece width.
    private static final double DEFAULT_OFF_Y1 = -2.95;  // measured for 1-cell-high pieces
    private SharedPreferences prefs;
    private final double[] offX = new double[6], offY = new double[6];
    private final boolean[] knownX = new boolean[6], knownY = new boolean[6];
    private int movesSinceMeasure;

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onServiceConnected() {
        instance = this;
        prefs = getSharedPreferences("bot", MODE_PRIVATE);
        loadCalibration();
        gamePkg = prefs.getString("gamePkg", null);
        if (notAGame(gamePkg)) gamePkg = null;     // a wrong value learnt by an older version
        showOverlay();
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        CharSequence pkg = event.getPackageName(), cls = event.getClassName();
        if (pkg == null || pkg.toString().equals(getPackageName())) return;
        curPkg = pkg.toString();
        if (cls != null && cls.toString().contains("Activity")) curClass = cls.toString();
    }

    @Override public void onInterrupt() { stopBot(); }

    @Override
    public void onDestroy() {
        stopBot();
        removeOverlay();
        instance = null;
        super.onDestroy();
    }

    void loadCalibration() {
        for (int n = 1; n <= 5; n++) {
            knownX[n] = prefs.getBoolean("v4kx" + n, false);
            knownY[n] = prefs.getBoolean("v4ky" + n, false);
            offX[n] = prefs.getFloat("v4ox" + n, 0f);
            offY[n] = prefs.getFloat("v4oy" + n, (float) (DEFAULT_OFF_Y1 - (n - 1) * 0.5));
        }
    }

    void resetCalibration() {
        SharedPreferences.Editor e = prefs.edit();
        for (int n = 1; n <= 5; n++) e.remove("v4kx" + n).remove("v4ky" + n).remove("v4ox" + n).remove("v4oy" + n);
        e.apply();
        loadCalibration();
        setStatus("Calibration effacée");
    }

    private void saveCalibration() {
        SharedPreferences.Editor e = prefs.edit();
        for (int n = 1; n <= 5; n++) {
            e.putBoolean("v4kx" + n, knownX[n]).putBoolean("v4ky" + n, knownY[n])
             .putFloat("v4ox" + n, (float) offX[n]).putFloat("v4oy" + n, (float) offY[n]);
        }
        e.apply();
    }

    /** Vertical offset for height h: measured, else derived from the closest measured height. */
    private double offYFor(int h) {
        if (knownY[h]) return offY[h];
        for (int d = 1; d <= 4; d++) {
            if (h - d >= 1 && knownY[h - d]) return offY[h - d] - d * 0.5;
            if (h + d <= 5 && knownY[h + d]) return offY[h + d] + d * 0.5;
        }
        return DEFAULT_OFF_Y1 - (h - 1) * 0.5;
    }

    /** Horizontal offset for width w: measured, else the closest measured width. */
    private double offXFor(int w) {
        if (knownX[w]) return offX[w];
        for (int d = 1; d <= 4; d++) {
            if (w - d >= 1 && knownX[w - d]) return offX[w - d];
            if (w + d <= 5 && knownX[w + d]) return offX[w + d];
        }
        return 0;
    }

    private int moveDelayMs() { return prefs.getInt("delay4", 60); }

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

        loseBtn = new TextView(this);
        loseBtn.setText("💀");
        loseBtn.setTextSize(17);
        loseBtn.setPadding(p, p, p, p);
        loseBtn.setOnClickListener(v -> {
            loseMode = !loseMode;
            updateLoseButton();
            setStatus(loseMode ? "💀 mode perdre : pire coup à chaque fois" : "mode normal");
            if (loseMode && !running) startBot();
        });
        panel.addView(loseBtn);

        TextView dumpBtn = new TextView(this);
        dumpBtn.setText("🔍");
        dumpBtn.setTextSize(15);
        dumpBtn.setPadding(p / 2, p, p / 2, p);
        dumpBtn.setOnClickListener(v -> new Thread(this::dumpScreen).start());
        panel.addView(dumpBtn);

        TextView quitBtn = new TextView(this);
        quitBtn.setText("✖");
        quitBtn.setTextColor(0xFFFF8A80);
        quitBtn.setTextSize(16);
        quitBtn.setPadding(p, p, p / 2, p);
        quitBtn.setOnClickListener(v -> quit());
        panel.addView(quitBtn);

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
                        refreshBubbleRect();
                        return true;
                }
                return false;
            }
        });
        wm.addView(panel, panelLp);
        panel.post(this::refreshBubbleRect);
    }

    /** Where our bubble is on screen, so the screen reader can ignore it. */
    private void refreshBubbleRect() {
        main.post(() -> {
            if (panel == null || panel.getWidth() == 0) return;
            int[] loc = new int[2];
            panel.getLocationOnScreen(loc);
            Vision.exclude = new int[]{loc[0], loc[1], loc[0] + panel.getWidth(), loc[1] + panel.getHeight()};
        });
    }

    /** If the bubble covers the board or the pieces, move it below the pieces (or to the top). */
    private void keepBubbleOutOfTheWay(Vision.Layout L, int screenH) {
        int[] ex = Vision.exclude;
        if (ex == null) return;
        int zoneTop = L.top - (int) (0.05 * L.size), zoneBottom = L.trayBottom;
        if (ex[3] <= zoneTop || ex[1] >= zoneBottom) return;     // not overlapping: fine
        int bh = ex[3] - ex[1];
        int newY = zoneBottom + (int) (0.01 * screenH);
        if (newY + bh > screenH) newY = 0;                       // no room below: top of the screen
        final int y = newY;
        main.post(() -> {
            if (panel == null) return;
            panelLp.y = y - (ex[1] - panelLp.y);                  // keep the same window offset
            try { wm.updateViewLayout(panel, panelLp); } catch (Exception ignored) { }
            prefs.edit().putInt("panelX", panelLp.x).putInt("panelY", panelLp.y).apply();
        });
        Vision.exclude = null;
        refreshBubbleRect();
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
        refreshBubbleRect();
    }

    private void updateLoseButton() {
        main.post(() -> {
            if (loseBtn == null) return;
            GradientDrawable g = new GradientDrawable();
            g.setColor(loseMode ? 0xFFB71C1C : 0x00000000);
            g.setCornerRadius(10 * getResources().getDisplayMetrics().density);
            loseBtn.setBackground(g);
        });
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

    /** ✖: stops the bot, removes the bubble and turns the accessibility service off. */
    void quit() {
        stopBot();
        removeOverlay();
        try { disableSelf(); } catch (Exception e) { Log.w(TAG, "disableSelf", e); }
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
            // once the phone's limit is known, stay ~10% under it: a refusal costs more than a short wait
            int pace = shotFloor > 340 ? Math.max(shotInterval, (int) (shotFloor * 1.1)) : shotInterval;
            long wait = pace - (System.currentTimeMillis() - lastShotAt);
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
                            // some ads (HDR / wide-colour video) give buffers that the plain
                            // conversion refuses: try several ways before giving up
                            Bitmap hw = null;
                            try { hw = Bitmap.wrapHardwareBuffer(hb, shot.getColorSpace()); } catch (Throwable ignored) { }
                            if (hw == null) {
                                try { hw = Bitmap.wrapHardwareBuffer(hb, android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB)); }
                                catch (Throwable ignored) { }
                            }
                            Bitmap sw = null;
                            if (hw != null) {
                                try { sw = hw.copy(Bitmap.Config.ARGB_8888, false); } catch (Throwable ignored) { }
                                if (sw == null) {
                                    try { sw = hw.copy(Bitmap.Config.RGBA_F16, false); } catch (Throwable ignored) { }
                                }
                                hw.recycle();
                            }
                            if (sw != null) {
                                int w = sw.getWidth(), h = sw.getHeight();
                                int[] px = new int[w * h];
                                sw.getPixels(px, 0, w, 0, 0, w, h);
                                sw.recycle();
                                result[0] = new Frame(px, w, h);
                                lastW = w;
                                lastH = h;
                            } else err[0] = hw == null ? 100 : 101;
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
            if (!latch.await(1500, TimeUnit.MILLISECONDS)) err[0] = 103;
            if (result[0] != null) {
                // speed back up after refusals, but not below the pace the phone accepts
                if (shotInterval > shotFloor) shotInterval = Math.max(shotFloor, shotInterval - 10);
                return result[0];
            }
            lastShotError = err[0];
            Log.w(TAG, "screenshot failed " + err[0]);
            if (err[0] == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                // remember: this pace is too fast for this phone
                // jump straight to a slower pace (no long series of refusals)
                shotFloor = Math.min(1000, Math.max(shotFloor, shotInterval + 60));
                prefs.edit().putInt("shotFloor", shotFloor).apply();
                shotInterval = Math.min(1200, Math.max(shotFloor, (int) (shotInterval * 1.5)));
            } else {
                Thread.sleep(100L * (attempt + 1));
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
    private int chainCooldown;
    private int sinceClear = 3, games;      // streak state; games played this session
    volatile boolean loseMode;
    private final java.util.ArrayList<Vision.State> history = new java.util.ArrayList<>();
    private long unstableSince;

    /** Per-cell majority for the board, most frequent reading for each tray slot. */
    private static Vision.State consensus(java.util.List<Vision.State> hs) {
        Vision.State last = hs.get(hs.size() - 1);
        Vision.State c = new Vision.State();
        for (int bit = 0; bit < 64; bit++) {
            int on = 0;
            for (Vision.State h : hs) if (((h.board >>> bit) & 1) != 0) on++;
            if (on * 2 > hs.size()) c.board |= 1L << bit;
        }
        for (int k = 0; k < 3; k++) {
            Piece best = null; int bestN = -1;
            for (Vision.State a : hs) {
                int n = 0;
                for (Vision.State b : hs)
                    if (a.tray[k] == null ? b.tray[k] == null : a.tray[k].equals(b.tray[k])) n++;
                if (n > bestN) { bestN = n; best = a.tray[k]; }
            }
            c.tray[k] = best;
            c.trayX[k] = last.trayX[k];
            c.trayY[k] = last.trayY[k];
            if (best != null && last.tray[k] == null) {   // use a position from a reading that saw it
                for (Vision.State a : hs) if (a.tray[k] != null) { c.trayX[k] = a.trayX[k]; c.trayY[k] = a.trayY[k]; }
            }
        }
        c.trayPitch = last.trayPitch;
        return c;
    }
    private long banBoard = -1;

    private static final class Pending {
        long before, expected; Piece piece; int slot, row, col; Piece[] trayAfter;
        int lines, sinceBefore; boolean lastOfSet, chained;
    }

    private void loop() throws InterruptedException {
        Solver solver = new Solver();
        Pending pending = null;
        forceMeasure = false;
        chainCooldown = 0;
        sinceClear = 3;
        history.clear();
        unstableSince = 0;
        int misses = 0, noMove = 0, moves = 0, noBoard = 0;
        long noShotSince = 0;
        shotFloor = prefs.getInt("shotFloor", 340);
        shotInterval = Math.max(shotInterval, shotFloor);
        setStatus("démarrage…");
        while (running) {
            Frame f = capture();
            if (f == null) {
                long now = System.currentTimeMillis();
                if (noShotSince == 0) noShotSince = now;
                else if (now - noShotSince > 2000 && lastW > 0) {
                    // no picture (some ads can't be captured): ads are closed through the
                    // on-screen buttons anyway, so keep going without pixels
                    if (noBoardSince == 0) noBoardSince = noShotSince;
                    handleAds(now, lastW, lastH);
                } else if (now - noShotSince > 4000) {
                    setStatus("captures bloquées (code " + lastShotError + ")");
                }
                Thread.sleep(300);
                continue;
            }
            noShotSince = 0;
            // game popups: "MYSTERY BOX" (ACCEPT / REROLL) -> ACCEPT; tutorials (HARD ICE...) -> GOT IT.
            // Checked first, because popups can be see-through and the board still detected behind.
            int[] accept = Vision.findAcceptButton(f.px, f.w, f.h);
            if (accept != null && accept[2] == Vision.BTN_RETRY && loseMode) {
                // 💀 mode: the game is lost as wanted, stop here
                setStatus("💀 partie perdue (" + moves + " coups)");
                loseMode = false;
                updateLoseButton();
                running = false;
                break;
            }
            if (accept != null) {
                if (accept[2] == Vision.BTN_RETRY) {
                    games++;
                    sinceClear = 3;
                    java.util.Arrays.fill(solver.banned, 0);
                    banBoard = -1;
                    chainCooldown = 0;
                }
                Path tap = new Path();
                tap.moveTo(accept[0], accept[1]);
                startGesture(new GestureDescription.StrokeDescription(tap, 0, 60)).await(2, TimeUnit.SECONDS);
                setStatus(accept[2] == Vision.BTN_ACCEPT ? "🎁 MYSTERY BOX : ACCEPT"
                        : accept[2] == Vision.BTN_GOTIT ? "ℹ️ popup : GOT IT"
                        : "🔁 GAME OVER → RETRY (partie " + (games + 1) + ")");
                pending = null;          // the board will change: not a refused move
                history.clear();
                unstableSince = 0;
                Thread.sleep(900);
                continue;
            }
            // in-game popups drawn as a white card with an × (e.g. "Your Rank - Watch ad"):
            // press the ×, never the buttons inside the card
            int[] cardX = Vision.findCardClose(f.px, f.w, f.h);
            if (cardX != null) {
                Path tap = new Path();
                tap.moveTo(cardX[0], cardX[1]);
                startGesture(new GestureDescription.StrokeDescription(tap, 0, 60)).await(2, TimeUnit.SECONDS);
                setStatus("✖ popup fermé");
                pending = null;
                history.clear();
                unstableSince = 0;
                Thread.sleep(700);
                continue;
            }
            Vision.Layout L = Vision.detect(f.px, f.w, f.h);
            if (L == null) {
                long now = System.currentTimeMillis();
                if (noBoardSince == 0) noBoardSince = now;
                if (now - noBoardSince > 1500) handleAds(now, f.w, f.h);
                else if (++noBoard % 3 == 0) setStatus("🎮 grille cachée…");
                Thread.sleep(450);
                continue;
            }
            noBoard = 0;
            noBoardSince = 0;
            backsInARow = 0;
            rememberGame();
            keepBubbleOutOfTheWay(L, f.h);
            Vision.State s = Vision.read(f.px, f.w, f.h, L);

            // Fast path: the screen shows exactly what we expected after our last move.
            boolean trusted = pending != null && s.board == pending.expected
                    && (sameTray(s.tray, pending.trayAfter) || (pending.lastOfSet && newSetSettled(s, L)));
            if (!trusted) {
                // otherwise wait until two screenshots agree (animations finished)...
                if (unstableSince == 0) unstableSince = System.currentTimeMillis();
                history.add(s);
                if (history.size() > 4) history.remove(0);
                boolean stable = history.size() >= 2 && s.sameAs(history.get(history.size() - 2));
                if (!stable) {
                    // ...but never longer than ~1.5 s: then decide by majority of the last screenshots
                    if (System.currentTimeMillis() - unstableSince < 1500 || history.size() < 3) {
                        Thread.sleep(150);   // animation in progress: no point capturing every frame
                        continue;
                    }
                    s = consensus(history);
                    Log.i(TAG, "screen never stable, using majority vote");
                }
            }
            history.clear();
            unstableSince = 0;
            if (s.pieceCount() == 0) { Thread.sleep(120); continue; }

            // did the previous move land where we wanted?
            if (pending != null) {
                if (s.board == pending.before) {
                    sinceClear = pending.sinceBefore;   // the move did not happen
                    misses++;
                    knownY[pending.piece.h] = false;   // re-measure this piece size
                    knownX[pending.piece.w] = false;
                    forceMeasure = true;
                    // never insist on a move that just failed: try another spot next
                    if (banBoard != s.board) { java.util.Arrays.fill(solver.banned, 0); banBoard = s.board; }
                    solver.banned[pending.slot] |= 1L << (pending.row * 8 + pending.col);
                    setStatus("pièce refusée → autre case + nouvelle mesure");
                } else {
                    misses = 0;
                    checkLanding(pending, s.board);
                }
                // moves played "blind" in a row did not end where expected: be careful for a while
                if (pending.chained && s.board != pending.expected) chainCooldown = 12;
                pending = null;
            }

            if (s.board != banBoard) { java.util.Arrays.fill(solver.banned, 0); banBoard = -1; }

            // Play from this screenshot. When everything is reliable, keep playing the next
            // pieces of the set WITHOUT new screenshots: the bot knows what the board looks like
            // after its own move (it simulates the line clears), so it can plan the next one.
            Vision.State cur = s;
            boolean chained = false;
            while (running) {
                solver.sinceClear = sinceClear;
                Solver.Move m = loseMode ? worstMove(cur, solver.banned) : solver.bestMove(cur.board, cur.tray);
                if (m == null) {
                    if (chained) { Thread.sleep(moveDelayMs()); break; }   // check the real screen first
                    if ((solver.banned[0] | solver.banned[1] | solver.banned[2]) != 0) {
                        // the only spots left were banned after a refusal (e.g. an "AD BREAK"
                        // popped up mid-drag): that is not a lost game, try them again
                        java.util.Arrays.fill(solver.banned, 0);
                        banBoard = -1;
                        forceMeasure = true;
                        noMove = 0;
                        setStatus("🎮 je réessaie la case refusée");
                        Thread.sleep(400);
                        break;
                    }
                    // no piece fits: the game is lost. Wait for its GAME OVER screen,
                    // where RETRY is pressed (or, in 💀 mode, the bot stops)
                    if (++noMove >= 2) setStatus((loseMode ? "💀 " : "") + "plus aucune pièce ne rentre → j'attends RETRY");
                    Thread.sleep(600);
                    break;
                }
                noMove = 0;
                Piece p = cur.tray[m.slot];
                boolean measure = !loseMode && (forceMeasure || !knownY[p.h] || !knownX[p.w] || movesSinceMeasure >= 80);
                if (measure && chained) { Thread.sleep(moveDelayMs()); break; }  // measuring needs a fresh screenshot

                double cx = L.gridX + (m.col + p.w / 2.0) * L.pitch;
                double cy = L.gridY + (m.row + p.h / 2.0) * L.pitch;
                float fx = (float) clamp(cx - offXFor(p.w) * L.pitch, 2, f.w - 3);
                float fy = (float) clamp(cy - offYFor(p.h) * L.pitch, 2, f.h - 3);
                float sx = (float) cur.trayX[m.slot], sy = (float) cur.trayY[m.slot];

                pending = new Pending();
                pending.before = cur.board;
                pending.piece = p;
                pending.slot = m.slot;
                pending.row = m.row;
                pending.col = m.col;
                pending.chained = chained;
                pending.trayAfter = cur.tray.clone();
                pending.trayAfter[m.slot] = null;
                long[] out = new long[1];
                pending.lines = Board.place(cur.board, p.mask << (m.row * 8 + m.col), out);
                pending.expected = out[0];
                pending.lastOfSet = pending.trayAfter[0] == null && pending.trayAfter[1] == null && pending.trayAfter[2] == null;
                pending.sinceBefore = sinceClear;
                // streak: a line clear at least every 3 moves keeps it alive
                sinceClear = pending.lines > 0 ? 0 : Math.min(3, sinceClear + 1);

                moves++;
                if (chainCooldown > 0) chainCooldown--;
                setStatus((loseMode ? "💀 " : "🎮 ") + (measure ? "mesure · " : "")
                        + (sinceClear < 3 && !loseMode ? "🔥 " : "") + "coup " + moves
                        + " : " + p + " → (" + m.row + "," + m.col + ")");
                if (measure) {
                    forceMeasure = false;
                    movesSinceMeasure = 0;
                    int moveMs = 220;
                    int endDwell = 350 + shotInterval;  // long enough to fit a screenshot in
                    CountDownLatch done = startGesture(stroke(sx, sy, fx, fy, 40, moveMs, endDwell));
                    Thread.sleep(40 + moveMs + 150);  // let the piece settle under the finger
                    Frame mid = capture();
                    boolean stillHeld = done.getCount() > 0;  // screenshot taken before release?
                    done.await(5, TimeUnit.SECONDS);
                    if (mid != null && mid.w == f.w && stillHeld) measureOffset(f, mid, L, p, fx, fy);
                    else Log.i(TAG, "measure: screenshot too late");
                } else {
                    movesSinceMeasure++;
                    CountDownLatch done = startGesture(stroke(sx, sy, fx, fy, 25, 140, 100));
                    done.await(4, TimeUnit.SECONDS);
                }

                boolean canChain = !measure && !pending.lastOfSet && chainCooldown == 0 && misses == 0;
                if (!canChain) {
                    int delay = moveDelayMs();
                    if (pending.lines > 0) delay = Math.max(delay, 330);      // lines disappearing
                    if (pending.lastOfSet) delay = Math.max(delay, 380);      // 3 new pieces arriving
                    Thread.sleep(delay);
                    break;
                }
                // next piece of the set straight away, on the simulated board
                Thread.sleep(pending.lines > 0 ? 180 : 40);
                Vision.State next = new Vision.State();
                next.board = pending.expected;
                for (int k = 0; k < 3; k++) {
                    next.tray[k] = pending.trayAfter[k];
                    next.trayX[k] = cur.trayX[k];
                    next.trayY[k] = cur.trayY[k];
                }
                next.trayPitch = cur.trayPitch;
                cur = next;
                chained = true;
            }
        }
    }

    // ------------------------------------------------------------------ ads

    private static final String STORE = "com.android.vending";
    private volatile String curPkg, curClass;   // foreground app / activity (from window events)
    private String gamePkg, gameClass;          // learnt while the board is visible
    private long noBoardSince, lastAdActionAt, lastBackAt, lastRemember;
    private int backsInARow;

    private String candidatePkg;
    private int candidateCount;

    /** Apps that can never be the game (store, browsers, system screens, this bot). */
    private boolean notAGame(String pkg) {
        return pkg == null || pkg.equals(getPackageName()) || pkg.equals(STORE)
                || pkg.contains("systemui") || pkg.contains("launcher") || pkg.contains("chrome")
                || pkg.contains("browser") || pkg.contains("firefox") || pkg.contains("packageinstaller")
                || pkg.contains("permissioncontroller") || pkg.startsWith("com.android.settings")
                || pkg.equals("com.google.android.gms") || pkg.contains("recorder") || pkg.contains("recordify");
    }

    /** While the board is visible, remember which app/activity is the game. */
    private void rememberGame() {
        // the activity in front while the board is visible IS the game screen
        if (curClass != null && curPkg != null && curPkg.equals(gamePkg)) gameClass = curClass;
        long now = System.currentTimeMillis();
        boolean settled = gamePkg != null && candidatePkg == null;
        if (now - lastRemember < (settled ? 20000 : 2500)) return;
        lastRemember = now;
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null || root.getPackageName() == null) return;
            String pkg = root.getPackageName().toString();
            if (notAGame(pkg)) return;
            if (gamePkg == null) {
                gamePkg = pkg;
            } else if (!pkg.equals(gamePkg)) {
                // only switch after seeing the same other app 3 times with the board visible
                if (pkg.equals(candidatePkg)) {
                    if (++candidateCount >= 3) { gamePkg = pkg; candidatePkg = null; }
                } else { candidatePkg = pkg; candidateCount = 1; }
                return;
            } else {
                candidatePkg = null;
            }
            prefs.edit().putString("gamePkg", gamePkg).apply();
            if (pkg.equals(curPkg) && curClass != null) gameClass = curClass;
        } catch (Exception e) { Log.w(TAG, "rememberGame", e); }
    }

    private String activePackage() {
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root != null && root.getPackageName() != null) return root.getPackageName().toString();
        } catch (Exception ignored) { }
        return curPkg;
    }

    /**
     * The board is gone (ad, store popup, menu). Close ads by clicking only buttons that are
     * clearly close/skip buttons (see AdRules); come back to the game if a click left it.
     */
    private void handleAds(long now, int sw, int sh) throws InterruptedException {
        String pkg = activePackage();
        boolean inGame = pkg != null && pkg.equals(gamePkg);
        boolean inStore = STORE.equals(pkg);
        // the game's own screen (menu, popup, animation): never press Back there
        boolean gameScreen = inGame && (gameClass == null || curClass == null || curClass.equals(gameClass));
        boolean elsewhere = pkg != null && gamePkg != null && !inGame && !inStore
                && !pkg.equals(getPackageName()) && !pkg.contains("systemui") && !pkg.contains("launcher");
        if (elsewhere) {
            // left the game right after one of our clicks (store app, browser...): go back
            if (now - lastAdActionAt < 8000 && backsInARow < 4) back("📺 sorti du jeu par erreur → retour");
            else setStatus("Block Blast n'est pas à l'écran (" + shortName(pkg) + ")");
            return;
        }
        CloseButton c = findCloseButton(sw, sh, !gameScreen);
        if (c != null) {
            boolean ok = click(c);
            lastAdActionAt = now;
            setStatus("📺 PUB : je ferme (" + c.label + ")" + (ok ? "" : " ?"));
            Thread.sleep(700);
            return;
        }
        if (inStore && now - noBoardSince > 4000 && now - lastBackAt > 3000) {
            back("📺 store : retour");
        } else if (inGame && !gameScreen && now - noBoardSince > 20000 && now - lastBackAt > 8000) {
            back("📺 pub sans croix lisible : retour");   // only inside an ad screen
        } else if (gameScreen) {
            setStatus("🎮 grille cachée (menu / animation ?) · " + shortName(curClass));
        } else {
            setStatus("📺 PUB : j'attends la croix… · " + shortName(inStore ? pkg : curClass));
        }
    }

    private static String shortName(String s) {
        if (s == null) return "?";
        int i = s.lastIndexOf('.');
        return i >= 0 && i < s.length() - 1 ? s.substring(i + 1) : s;
    }

    private void back(String why) {
        performGlobalAction(GLOBAL_ACTION_BACK);
        lastBackAt = System.currentTimeMillis();
        lastAdActionAt = lastBackAt;
        backsInARow++;
        setStatus(why);
    }

    private static final class CloseButton {
        AccessibilityNodeInfo node; final Rect r = new Rect(); String label; int score;
    }

    /** Best close/skip button over all windows on screen (our own bubble excluded). */
    private final java.util.HashSet<String> triedCorners = new java.util.HashSet<>();
    private String triedFor;
    private long adScreenSince;

    private CloseButton findCloseButton(int sw, int sh, boolean adContext) {
        // corners already tried on this ad screen are skipped (try the next one)
        String screenKey = curPkg + "/" + curClass;
        if (!screenKey.equals(triedFor)) {
            triedCorners.clear();
            triedFor = screenKey;
            adScreenSince = System.currentTimeMillis();
        }
        boolean allowTinyWeb = System.currentTimeMillis() - adScreenSince > 6000;
        CloseButton corner = null;
        java.util.ArrayList<AccessibilityNodeInfo> roots = new java.util.ArrayList<>();
        try {
            for (AccessibilityWindowInfo w : getWindows()) {
                if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                AccessibilityNodeInfo r = w.getRoot();
                if (r != null) roots.add(r);
            }
        } catch (Exception ignored) { }
        if (roots.isEmpty()) {
            AccessibilityNodeInfo r = getRootInActiveWindow();
            if (r != null) roots.add(r);
        }
        CloseButton best = null;
        java.util.ArrayDeque<AccessibilityNodeInfo> stack = new java.util.ArrayDeque<>();
        for (AccessibilityNodeInfo root : roots) {
            String rp = root.getPackageName() == null ? "" : root.getPackageName().toString();
            if (rp.equals(getPackageName()) || rp.contains("systemui") || rp.contains("launcher")) continue;
            stack.clear();
            stack.push(root);
            int visited = 0;
            while (!stack.isEmpty() && visited++ < 4000) {
                AccessibilityNodeInfo n = stack.pop();
                for (int i = 0; i < n.getChildCount(); i++) {
                    AccessibilityNodeInfo ch = n.getChild(i);
                    if (ch != null) stack.push(ch);
                }
                if (!n.isVisibleToUser()) continue;
                Rect r = new Rect();
                n.getBoundsInScreen(r);
                String text = n.getText() == null ? null : n.getText().toString();
                String desc = n.getContentDescription() == null ? null : n.getContentDescription().toString();
                String id = n.getViewIdResourceName();
                int sc = AdRules.score(text, desc, id, r.width(), r.height(), sw, sh);
                if (sc <= 0) {
                    if (adContext) {
                        int cs = AdRules.cornerScore(text, desc, id, n.isClickable(), insideWebView(n),
                                allowTinyWeb, r.left, r.top, r.right, r.bottom, sw, sh);
                        String key = r.left + "," + r.top + "," + r.right + "," + r.bottom;
                        if (cs > 0 && !triedCorners.contains(key)
                                && (corner == null || cs > corner.score || (cs == corner.score && r.top < corner.r.top))) {
                            corner = new CloseButton();
                            corner.node = n;
                            corner.r.set(r);
                            corner.score = cs;
                            corner.label = "coin " + (cs == 2 ? "haut-gauche" : "haut-droit");
                        }
                    }
                    continue;
                }
                if (best == null || sc > best.score || (sc == best.score && r.top < best.r.top)) {
                    best = new CloseButton();
                    best.node = n;
                    best.r.set(r);
                    best.score = sc;
                    best.label = text != null && !text.isEmpty() ? text : desc != null ? desc : id;
                }
            }
        }
        if (best == null && corner != null) {
            triedCorners.add(corner.r.left + "," + corner.r.top + "," + corner.r.right + "," + corner.r.bottom);
            return corner;
        }
        return best;
    }

    /** Is this node part of the ad's web content (clicking there opens the store)? */
    private static boolean insideWebView(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo p = n;
        for (int i = 0; i < 40 && p != null; i++) {
            CharSequence cls = p.getClassName();
            if (cls != null && cls.toString().contains("WebView")) return true;
            p = p.getParent();
        }
        return false;
    }

    /** 🔍: copies the list of on-screen buttons to the clipboard (to paste in the chat). */
    private void dumpScreen() {
        StringBuilder sb = new StringBuilder("BlockBot " + BuildConfig.VERSION_TAG + " · " + curPkg + "/" + curClass + "\n");
        try {
            for (AccessibilityWindowInfo w : getWindows()) {
                AccessibilityNodeInfo root = w.getRoot();
                if (root == null) continue;
                sb.append("== window type ").append(w.getType()).append(' ').append(root.getPackageName()).append('\n');
                dumpNode(root, 0, sb);
                if (sb.length() > 20000) break;
            }
        } catch (Exception e) { sb.append("error ").append(e); }
        final String text = sb.toString();
        main.post(() -> {
            try {
                android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                cm.setPrimaryClip(android.content.ClipData.newPlainText("blockbot", text));
                setStatus("🔍 liste des boutons copiée : colle-la dans le chat");
            } catch (Exception e) {
                setStatus("🔍 copie impossible : " + e);
            }
        });
    }

    private void dumpNode(AccessibilityNodeInfo n, int depth, StringBuilder sb) {
        if (n == null || depth > 30 || sb.length() > 20000) return;
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        CharSequence cls = n.getClassName(), t = n.getText(), d = n.getContentDescription();
        String id = n.getViewIdResourceName();
        if (t != null || d != null || id != null || n.isClickable()) {
            for (int i = 0; i < depth; i++) sb.append(' ');
            sb.append(cls == null ? "?" : shortName(cls.toString()))
              .append(n.isClickable() ? " [click]" : "")
              .append(t != null ? " t=\"" + t + "\"" : "")
              .append(d != null ? " d=\"" + d + "\"" : "")
              .append(id != null ? " id=" + id : "")
              .append(" @").append(r.left).append(',').append(r.top).append(',').append(r.right).append(',').append(r.bottom)
              .append('\n');
        }
        for (int i = 0; i < n.getChildCount(); i++) dumpNode(n.getChild(i), depth + 1, sb);
    }

    /** Click the button itself (no coordinates involved), else a small clickable parent, else a tap. */
    private boolean click(CloseButton c) {
        AccessibilityNodeInfo n = c.node;
        for (int up = 0; up < 3 && n != null; up++) {
            if (n.isClickable()) {
                Rect r = new Rect();
                n.getBoundsInScreen(r);
                if (up == 0 || r.width() <= c.r.width() * 3 && r.height() <= c.r.height() * 3) {
                    if (n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
                }
                break;   // a big clickable parent may be the ad itself: don't click it
            }
            n = n.getParent();
        }
        Path p = new Path();
        p.moveTo(c.r.exactCenterX(), c.r.exactCenterY());
        startGesture(new GestureDescription.StrokeDescription(p, 0, 60));
        return true;
    }

    // ------------------------------------------------------------------ "lose" mode

    private final java.util.Random rnd = new java.util.Random();

    /**
     * The worst move: leaves the most holes and the messiest board, never clears a line,
     * with a bit of randomness. The game ends quickly.
     */
    private Solver.Move worstMove(Vision.State st, long[] banned) {
        Solver.Move best = null;
        double bestScore = Double.NEGATIVE_INFINITY;
        long[] out = new long[1];
        Solver eval = new Solver();
        for (int k = 0; k < 3; k++) {
            Piece p = st.tray[k];
            if (p == null) continue;
            long starts = p.placements(st.board) & ~banned[k];
            while (starts != 0) {
                int pos = Long.numberOfTrailingZeros(starts);
                starts &= starts - 1;
                int lines = Board.place(st.board, p.mask << pos, out);
                double score = -eval.evaluate(out[0]) - 60 * lines + rnd.nextDouble() * 3;
                if (score > bestScore) { bestScore = score; best = new Solver.Move(k, pos / 8, pos % 8, score); }
            }
        }
        return best;
    }

    /** The 3 new pieces are all visible and sitting at the centre of their slots (not moving). */
    private static boolean newSetSettled(Vision.State s, Vision.Layout L) {
        for (int k = 0; k < 3; k++) {
            if (s.tray[k] == null) return false;
            double dx = (s.trayX[k] - (L.left + L.size * (k + 0.5) / 3.0)) / L.size;
            double dy = (s.trayY[k] - (L.top + L.size * 1.31)) / L.size;
            if (Math.abs(dx) > 0.015 || Math.abs(dy) > 0.04) return false;
        }
        return true;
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
        // the whole piece must be seen (not partly hidden behind a block of the same colour)
        if (cw < 0.88 || cw > 1.3 || ch < 0.88 || ch > 1.3 || Math.abs(cw - ch) > 0.2) {
            // other things changed colour too (e.g. the game previewing a line clear): ignore
            Log.i(TAG, "measure: wrong size " + cw + " " + ch);
            setStatus("mesure ignorée (aperçu de ligne)");
            return;
        }
        double nx = (fl[0] - fx) / L.pitch, ny = (fl[1] - fy) / L.pitch;
        if (Math.abs(nx) > 2.5 || ny < -6 || ny > 2) { Log.i(TAG, "measure: implausible " + nx + " " + ny); return; }
        int h = p.h, w = p.w;
        offY[h] = knownY[h] ? offY[h] + 0.6 * (ny - offY[h]) : ny;
        offX[w] = knownX[w] ? offX[w] + 0.6 * (nx - offX[w]) : nx;
        knownY[h] = true;
        knownX[w] = true;
        saveCalibration();
        setStatus(String.format(Locale.FRANCE, "visée %dx%d mesurée : %.2f / %.2f", w, h, offX[w], offY[h]));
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
        offX[pd.piece.w] = offXFor(pd.piece.w) + 0.8 * dc;
        offY[pd.piece.h] = offYFor(pd.piece.h) + 0.8 * dr;
        knownX[pd.piece.w] = true;
        knownY[pd.piece.h] = true;
        forceMeasure = true;
        saveCalibration();
        setStatus("correction visée (" + dr + "," + dc + ")");
    }
}
