package com.blockbot.core;

/**
 * Reads the Block Blast screen from raw ARGB pixels (pure Java, no Android).
 * Works at any resolution: the board is found by looking for the large square
 * blue panel, everything else is derived from its size.
 */
public final class Vision {
    private Vision() {}

    /** Fraction of the panel width between the panel edge and the cell grid. */
    public static double INSET = 0.0141;
    /** Expected tray cell size relative to board cell size (measured: ~0.59). */
    public static double TRAY_RATIO = 0.59;

    /** Screen area to ignore (the bot's own floating bubble): {left, top, right, bottom} or null. */
    public static volatile int[] exclude;

    static boolean excluded(int[] ex, int x, int y) {
        return ex != null && x >= ex[0] && x < ex[2] && y >= ex[1] && y < ex[3];
    }

    public static final class Layout {
        public int left, top, size;      // board panel in screen pixels
        public double gridX, gridY, pitch; // top-left of the 8x8 grid + cell pitch
        public int trayTop, trayBottom;
        public int bg, panel;              // screen background and board panel colours
        public double cellCenterX(double c) { return gridX + (c + 0.5) * pitch; }
        public double cellCenterY(double r) { return gridY + (r + 0.5) * pitch; }
        @Override public String toString() {
            return "board@" + left + "," + top + " size=" + size + " pitch=" + String.format("%.1f", pitch);
        }
    }

    public static final class State {
        public long board;
        public final Piece[] tray = new Piece[3];
        public final double[] trayX = new double[3], trayY = new double[3];
        public double trayPitch;
        public boolean sameAs(State o) {
            if (o == null || o.board != board) return false;
            for (int i = 0; i < 3; i++) {
                if (tray[i] == null ? o.tray[i] != null : !tray[i].equals(o.tray[i])) return false;
            }
            return true;
        }
        public int pieceCount() { int n = 0; for (Piece p : tray) if (p != null) n++; return n; }
        @Override public String toString() {
            StringBuilder sb = new StringBuilder(Board.toString(board));
            for (int i = 0; i < 3; i++) sb.append("slot").append(i).append(": ").append(tray[i]).append('\n');
            return sb.toString();
        }
    }

    static int r(int c) { return (c >> 16) & 255; }
    static int g(int c) { return (c >> 8) & 255; }
    static int b(int c) { return c & 255; }

    /**
     * A coloured block (red/orange/yellow/green/cyan/blue/purple), not the dark-blue UI.
     * Bright and saturated: works in normal mode and during streaks, when the game darkens
     * the background and uses deeper colours. White text and grey are not saturated.
     */
    public static boolean isBlock(int c) {
        int R = r(c), G = g(c), B = b(c);
        int mx = Math.max(R, Math.max(G, B)), mn = Math.min(R, Math.min(G, B));
        return mx >= 180 && (mx - mn) >= 90;
    }

    static int colorDist(int a, int b) {
        return Math.abs(r(a) - r(b)) + Math.abs(g(a) - g(b)) + Math.abs(b(a) - b(b));
    }

    /** Board panel, empty cell or block. */
    static boolean isBoardish(int c) {
        if (isBlock(c)) return true;
        int R = r(c), B = b(c);
        return B >= 80 && B - R >= 40;
    }

    /** Median colour of the screen's left and right edges (the background, whatever the theme). */
    static int edgeColor(int[] px, int w, int h) {
        int n = 0;
        int[] rs = new int[200], gs = new int[200], bs = new int[200];
        for (int i = 0; i < 100; i++) {
            int y = (int) (h * (0.25 + 0.5 * i / 100.0));
            for (int x : new int[]{1, w - 2}) {
                int c = px[y * w + x];
                rs[n] = r(c); gs[n] = g(c); bs[n] = b(c); n++;
            }
        }
        java.util.Arrays.sort(rs); java.util.Arrays.sort(gs); java.util.Arrays.sort(bs);
        return 0xFF000000 | (rs[n / 2] << 16) | (gs[n / 2] << 8) | bs[n / 2];
    }

    /** Finds the board. Returns null if no board is visible. */
    public static Layout detect(int[] px, int w, int h) {
        int bg = edgeColor(px, w, h);
        int x0 = (int) (w * 0.06), x1 = (int) (w * 0.94);
        int yA = (int) (h * 0.05), yB = (int) (h * 0.95);
        // 1) rows that are (almost) entirely different from the background; tolerate thin rows
        int maxGap = Math.max(2, h / 60);
        int[] ex = exclude;
        int bestStart = -1, bestEnd = -1, runStart = -1, lastGood = -1;
        for (int y = yA; y < yB; y++) {
            int ok = 0, tot = 0;
            int row = y * w;
            for (int x = x0; x < x1; x += 3) {
                if (excluded(ex, x, y)) continue;          // hidden by our bubble: no opinion
                tot++;
                if (colorDist(px[row + x], bg) > 24) ok++;
            }
            if (tot < 10 || ok >= tot * 0.90) {
                if (runStart < 0 || y - lastGood > maxGap) runStart = y;
                lastGood = y;
                if (y - runStart > bestEnd - bestStart) { bestStart = runStart; bestEnd = y; }
            }
        }
        int bandLen = bestEnd - bestStart + 1;
        if (bestStart < 0 || bandLen < w * 0.5) return null;
        // 2) left/right panel edges: median over rows of the first/last non-background pixel
        int n = 0;
        int[] ls = new int[64], rs = new int[64];
        for (int i = 0; i < 64; i++) {
            int y = bestStart + (int) ((i + 0.5) * bandLen / 64.0);
            if (ex != null && y >= ex[1] && y < ex[3]) continue;   // row crosses our bubble
            int row = y * w;
            int l = -1, r = -1;
            for (int x = 0; x < w / 3; x++)
                if (colorDist(px[row + x], bg) > 24 && colorDist(px[row + x + 1], bg) > 24) { l = x; break; }
            for (int x = w - 1; x > w * 2 / 3; x--)
                if (colorDist(px[row + x], bg) > 24 && colorDist(px[row + x - 1], bg) > 24) { r = x; break; }
            if (l >= 0 && r >= 0) { ls[n] = l; rs[n] = r; n++; }
        }
        if (n < 16) return null;
        java.util.Arrays.sort(ls, 0, n);
        java.util.Arrays.sort(rs, 0, n);
        int left = ls[n / 2], right = rs[n / 2];
        int size = right - left + 1;
        if (Math.abs(bandLen - size) > size * 0.08) return null; // not square: not the board
        Layout L = new Layout();
        L.left = left;
        L.top = bestStart;
        L.size = size;
        L.gridX = left + INSET * size;
        L.gridY = bestStart + INSET * size;
        L.pitch = size * (1 - 2 * INSET) / 8.0;
        L.trayTop = (int) (bestStart + size + 0.07 * size);
        L.trayBottom = (int) Math.min(h - 1, bestStart + size + 0.50 * size);
        L.bg = bg;
        L.panel = px[(bestStart + size / 2) * w + Math.min(w - 1, left + Math.max(1, (int) (size * 0.005)))];
        // 3) sanity: the thin lines between cells must show the panel colour (a real 8x8 grid)
        int ok = 0, tot = 0;
        for (int k = 1; k < 8; k++)
            for (int r = 0; r < 8; r++) {
                int gx = (int) Math.round(L.gridX + k * L.pitch), gy = (int) Math.round(L.cellCenterY(r));
                if (gy < 0 || gy >= h || excluded(ex, gx, gy)) continue;
                tot++;
                int best = Integer.MAX_VALUE;
                for (int dx = -2; dx <= 2; dx++) {
                    int xx = gx + dx;
                    if (xx >= 0 && xx < w) best = Math.min(best, colorDist(px[gy * w + xx], L.panel));
                }
                if (best < 60) ok++;
            }
        if (tot > 0 && ok < tot * 0.5) return null;
        return L;
    }

    static boolean blockAt(int[] px, int w, int h, double x, double y, double rad) {
        int hits = 0, tot = 0;
        for (int dy = -1; dy <= 1; dy++)
            for (int dx = -1; dx <= 1; dx++) {
                int xx = (int) Math.round(x + dx * rad), yy = (int) Math.round(y + dy * rad);
                if (xx < 0 || yy < 0 || xx >= w || yy >= h) continue;
                tot++;
                if (isBlock(px[yy * w + xx])) hits++;
            }
        return tot > 0 && hits * 2 > tot;
    }

    /**
     * A cell is filled if at least 40% of 25 points spread over its centre clearly differ from
     * the colour of an empty cell (measured on this screen). Works for any theme and for special
     * cells (grey X cells, bombs), and is tolerant to shine effects and confetti.
     */
    public static long readBoard(int[] px, int w, int h, Layout L) {
        int[][] samples = new int[64][25];
        double sp = L.pitch * 0.13;
        int[] candR = new int[64], candG = new int[64], candB = new int[64];
        int nc = 0;
        for (int cell = 0; cell < 64; cell++) {
            int r = cell / 8, c = cell % 8;
            double cx = L.cellCenterX(c), cy = L.cellCenterY(r);
            int k = 0, blocks = 0;
            long sr = 0, sg = 0, sb = 0;
            for (int dy = -2; dy <= 2; dy++)
                for (int dx = -2; dx <= 2; dx++) {
                    int xx = (int) Math.max(0, Math.min(w - 1, Math.round(cx + dx * sp)));
                    int yy = (int) Math.max(0, Math.min(h - 1, Math.round(cy + dy * sp)));
                    int col = px[yy * w + xx];
                    samples[cell][k++] = col;
                    if (isBlock(col)) blocks++;
                    sr += r(col); sg += g(col); sb += b(col);
                }
            int mr = (int) (sr / 25), mg = (int) (sg / 25), mb = (int) (sb / 25);
            // looks like an empty cell: not coloured, not bright
            if (blocks < 5 && Math.max(mr, Math.max(mg, mb)) < 175 && Math.max(mr, Math.max(mg, mb)) > 40) {
                candR[nc] = mr; candG[nc] = mg; candB[nc] = mb; nc++;
            }
        }
        long board = 0;
        if (nc >= 3) {
            java.util.Arrays.sort(candR, 0, nc); java.util.Arrays.sort(candG, 0, nc); java.util.Arrays.sort(candB, 0, nc);
            int empty = 0xFF000000 | (candR[nc / 2] << 16) | (candG[nc / 2] << 8) | candB[nc / 2];
            for (int cell = 0; cell < 64; cell++) {
                int far = 0;
                for (int col : samples[cell]) if (colorDist(col, empty) > 60) far++;
                if (far >= 10) board |= 1L << cell;
            }
        } else {
            // almost no empty cell visible: fall back to "coloured" test
            for (int cell = 0; cell < 64; cell++) {
                int hits = 0;
                for (int col : samples[cell]) if (isBlock(col)) hits++;
                if (hits >= 10) board |= 1L << cell;
            }
        }
        return board;
    }

    public static State read(int[] px, int w, int h, Layout L) {
        State s = new State();
        s.board = readBoard(px, w, h, L);
        // --- tray: bounding box of the piece blobs in each slot (confetti ignored) ---
        // "piece" = clearly different from the slot's own colour and from the screen background
        int[][] bb = new int[3][];
        PieceTest[] tests = new PieceTest[3];
        for (int k = 0; k < 3; k++) {
            int xa = Math.max(0, L.left + L.size * k / 3 + 2), xb = Math.min(w, L.left + L.size * (k + 1) / 3 - 2);
            int yb = Math.min(h, L.trayBottom + 1);
            tests[k] = new PieceTest(modeColor(px, w, xa, xb, L.trayTop, yb), L.bg);
            bb[k] = trayBox(px, w, h, xa, xb, L.trayTop, yb, L.pitch * TRAY_RATIO, tests[k]);
        }
        // --- each piece: find its number of columns/rows from the gaps between cells ---
        double expected = L.pitch * TRAY_RATIO;
        s.trayPitch = expected;
        for (int k = 0; k < 3; k++) {
            int[] q = bb[k];
            if (q == null) continue;
            boolean[][] cells = bestCells(px, w, h, q, expected, tests[k]);
            if (cells == null) continue;
            s.tray[k] = new Piece(cells);
            s.trayX[k] = q[0] + q[2] / 2.0;
            s.trayY[k] = q[1] + q[3] / 2.0;
        }
        return s;
    }

    /**
     * Bounding box {x, y, w, h} of the big coloured blobs in a tray slot, or null.
     * Small blobs (confetti, sparkles) are dropped: a real cell is at least ~40% of a tray cell wide.
     */
    /** Pixel belongs to a tray piece (any colour, incl. grey X cells and bombs). */
    static final class PieceTest {
        final int slotBg, screenBg;
        PieceTest(int slotBg, int screenBg) { this.slotBg = slotBg; this.screenBg = screenBg; }
        boolean is(int c) { return colorDist(c, slotBg) > 60 && colorDist(c, screenBg) > 40; }
    }

    /** Most frequent colour in a region (the slot's background). */
    static int modeColor(int[] px, int w, int xa, int xb, int ya, int yb) {
        java.util.HashMap<Integer, int[]> hist = new java.util.HashMap<>();
        int stepX = Math.max(1, (xb - xa) / 40), stepY = Math.max(1, (yb - ya) / 40);
        int bestKey = 0, bestN = -1;
        for (int y = ya; y < yb; y += stepY)
            for (int x = xa; x < xb; x += stepX) {
                int c = px[y * w + x];
                int key = ((r(c) >> 3) << 10) | ((g(c) >> 3) << 5) | (b(c) >> 3);
                int[] e = hist.get(key);
                if (e == null) { e = new int[4]; hist.put(key, e); }
                e[0]++; e[1] += r(c); e[2] += g(c); e[3] += b(c);
                if (e[0] > bestN) { bestN = e[0]; bestKey = key; }
            }
        int[] e = hist.get(bestKey);
        if (e == null) return 0xFF000000;
        return 0xFF000000 | ((e[1] / e[0]) << 16) | ((e[2] / e[0]) << 8) | (e[3] / e[0]);
    }

    static int[] trayBox(int[] px, int w, int h, int xa, int xb, int ya, int yb, double expected, PieceTest pt) {
        int st = Math.max(1, (int) Math.round(expected / 16));
        int gw = (xb - xa) / st, gh = (yb - ya) / st;
        if (gw < 2 || gh < 2) return null;
        int[] ex = exclude;
        boolean[] m = new boolean[gw * gh];
        for (int gy = 0; gy < gh; gy++)
            for (int gx = 0; gx < gw; gx++) {
                int x = xa + gx * st, y = ya + gy * st;
                m[gy * gw + gx] = !excluded(ex, x, y) && pt.is(px[y * w + x]);
            }
        double minSide = expected * 0.40 / st;      // in grid units
        int minArea = (int) (minSide * minSide * 0.6);
        int[] stack = new int[gw * gh];
        boolean[] seen = new boolean[gw * gh];
        java.util.ArrayList<int[]> comps = new java.util.ArrayList<>();   // {x0,y0,x1,y1}
        for (int start = 0; start < m.length; start++) {
            if (!m[start] || seen[start]) continue;
            int sp = 0, area = 0;
            int cx0 = Integer.MAX_VALUE, cy0 = Integer.MAX_VALUE, cx1 = -1, cy1 = -1;
            stack[sp++] = start;
            seen[start] = true;
            while (sp > 0) {
                int i = stack[--sp];
                int x = i % gw, y = i / gw;
                area++;
                if (x < cx0) cx0 = x;
                if (x > cx1) cx1 = x;
                if (y < cy0) cy0 = y;
                if (y > cy1) cy1 = y;
                if (x > 0 && m[i - 1] && !seen[i - 1]) { seen[i - 1] = true; stack[sp++] = i - 1; }
                if (x < gw - 1 && m[i + 1] && !seen[i + 1]) { seen[i + 1] = true; stack[sp++] = i + 1; }
                if (y > 0 && m[i - gw] && !seen[i - gw]) { seen[i - gw] = true; stack[sp++] = i - gw; }
                if (y < gh - 1 && m[i + gw] && !seen[i + gw]) { seen[i + gw] = true; stack[sp++] = i + gw; }
            }
            if (area < minArea || cx1 - cx0 + 1 < minSide || cy1 - cy0 + 1 < minSide) continue;
            comps.add(new int[]{cx0, cy0, cx1, cy1});
        }
        if (comps.isEmpty()) return null;
        // the piece sits in the middle of its slot: start from the blob closest to the centre,
        // then add only blobs right next to it (cells are separated by thin gaps)
        double mx = gw / 2.0, my = gh / 2.0;
        int seed = -1;
        double bestD = Double.MAX_VALUE;
        for (int i = 0; i < comps.size(); i++) {
            int[] c = comps.get(i);
            double d = Math.hypot((c[0] + c[2]) / 2.0 - mx, (c[1] + c[3]) / 2.0 - my);
            if (d < bestD) { bestD = d; seed = i; }
        }
        int[] u = comps.get(seed).clone();
        boolean[] used = new boolean[comps.size()];
        used[seed] = true;
        double gap = expected * 0.30 / st;
        boolean grew = true;
        while (grew) {
            grew = false;
            for (int i = 0; i < comps.size(); i++) {
                if (used[i]) continue;
                int[] c = comps.get(i);
                double dx = Math.max(0, Math.max(c[0] - u[2], u[0] - c[2]));
                double dy = Math.max(0, Math.max(c[1] - u[3], u[1] - c[3]));
                if (dx <= gap && dy <= gap) {
                    used[i] = true;
                    u[0] = Math.min(u[0], c[0]); u[1] = Math.min(u[1], c[1]);
                    u[2] = Math.max(u[2], c[2]); u[3] = Math.max(u[3], c[3]);
                    grew = true;
                }
            }
        }
        return new int[]{xa + u[0] * st, ya + u[1] * st, (u[2] - u[0] + 1) * st, (u[3] - u[1] + 1) * st};
    }

    /**
     * Tries every grid size (1..5 x 1..5) for a tray piece bounding box and keeps the one where
     * the cell boundaries fall on the thin gaps the game draws between blocks. Pieces that do
     * not fit their slot are drawn smaller, so the cell size alone is not reliable.
     */
    static boolean[][] bestCells(int[] px, int w, int h, int[] q, double expected, PieceTest pt) {
        boolean[][] best = null;
        double bestScore = -1e9;
        for (int nh = 1; nh <= 5; nh++) {
            for (int nw = 1; nw <= 5; nw++) {
                double sw = q[2] / (double) nw, sh = q[3] / (double) nh, sz = (sw + sh) / 2;
                double asp = Math.abs(sw - sh) / sz;
                if (asp > 0.25 || sz < expected * 0.45 || sz > expected * 1.3) continue;
                boolean[][] cells = new boolean[nh][nw];
                boolean[] rowUsed = new boolean[nh], colUsed = new boolean[nw];
                for (int i = 0; i < nh; i++)
                    for (int j = 0; j < nw; j++) {
                        cells[i][j] = pieceAt(px, w, h, q[0] + (j + 0.5) * sw, q[1] + (i + 0.5) * sh, sz * 0.15, pt);
                        if (cells[i][j]) { rowUsed[i] = true; colUsed[j] = true; }
                    }
                boolean tight = true;
                for (boolean b : rowUsed) tight &= b;
                for (boolean b : colUsed) tight &= b;
                if (!tight) continue; // bounding box must touch blocks on every row/column
                int win = Math.max(2, (int) Math.round(sz * 0.08));
                int checks = 0, gaps = 0;
                for (int i = 0; i < nh; i++)
                    for (int j = 0; j < nw; j++) {
                        if (!cells[i][j]) continue;
                        if (j + 1 < nw && cells[i][j + 1]) {
                            checks++;
                            if (gapH(px, w, h, q[0] + (j + 1) * sw, q[1] + (i + 0.5) * sh, win, sz, pt)) gaps++;
                        }
                        if (i + 1 < nh && cells[i + 1][j]) {
                            checks++;
                            if (gapV(px, w, h, q[0] + (j + 0.5) * sw, q[1] + (i + 1) * sh, win, sz, pt)) gaps++;
                        }
                    }
                double gapScore = checks == 0 ? 0.5 : gaps / (double) checks;
                double score = 3 * gapScore - Math.abs(Math.log(sz / expected)) - asp;
                if (score > bestScore) { bestScore = score; best = cells; }
            }
        }
        return best;
    }

    /** Is there a non-block pixel near x (+-win) on a few lines around y? (vertical gap line) */
    static boolean pieceAt(int[] px, int w, int h, double x, double y, double rad, PieceTest pt) {
        int hits = 0, tot = 0;
        for (int dy = -1; dy <= 1; dy++)
            for (int dx = -1; dx <= 1; dx++) {
                int xx = (int) Math.round(x + dx * rad), yy = (int) Math.round(y + dy * rad);
                if (xx < 0 || yy < 0 || xx >= w || yy >= h) continue;
                tot++;
                if (pt.is(px[yy * w + xx])) hits++;
            }
        return tot > 0 && hits * 2 > tot;
    }

    static boolean gapH(int[] px, int w, int h, double x, double y, int win, double sz, PieceTest pt) {
        int hits = 0;
        for (int t = -1; t <= 1; t++) {
            int yy = (int) Math.round(y + t * sz * 0.2);
            if (yy < 0 || yy >= h) continue;
            for (int dx = -win; dx <= win; dx++) {
                int xx = (int) Math.round(x) + dx;
                if (xx >= 0 && xx < w && !pt.is(px[yy * w + xx])) { hits++; break; }
            }
        }
        return hits >= 2;
    }

    /** Same as gapH for a horizontal gap line. */
    static boolean gapV(int[] px, int w, int h, double x, double y, int win, double sz, PieceTest pt) {
        int hits = 0;
        for (int t = -1; t <= 1; t++) {
            int xx = (int) Math.round(x + t * sz * 0.2);
            if (xx < 0 || xx >= w) continue;
            for (int dy = -win; dy <= win; dy++) {
                int yy = (int) Math.round(y) + dy;
                if (yy >= 0 && yy < h && !pt.is(px[yy * w + xx])) { hits++; break; }
            }
        }
        return hits >= 2;
    }

    /**
     * Finds a piece being dragged by the finger: solid areas that are coloured in {@code now}
     * but were not in {@code before}, above {@code yMax}. Thin lines (the dotted "ghost" outline)
     * are removed by an erosion. Returns {cx, cy, width, height} or null.
     */
    public static double[] findFloating(int[] before, int[] now, int w, int h, int yMax, double pitch) {
        int step = Math.max(2, (int) (pitch / 20));
        int gw = w / step, gh = Math.min(h, yMax) / step;
        if (gw < 3 || gh < 3) return null;
        boolean[] m = new boolean[gw * gh];
        for (int gy = 0; gy < gh; gy++)
            for (int gx = 0; gx < gw; gx++) {
                int i = gy * step * w + gx * step;
                // coloured now, and either empty before or a clearly different colour
                // (the dragged piece can hover over blocks already on the board)
                m[gy * gw + gx] = isBlock(now[i]) && (!isBlock(before[i]) || colorDist(now[i], before[i]) > 90);
            }
        int rad = 2; // ~0.1 cell: removes dotted outlines, keeps solid blocks
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, maxX = -1, maxY = -1, cnt = 0;
        for (int gy = rad; gy < gh - rad; gy++)
            for (int gx = rad; gx < gw - rad; gx++) {
                boolean all = true;
                for (int dy = -rad; dy <= rad && all; dy++)
                    for (int dx = -rad; dx <= rad; dx++)
                        if (!m[(gy + dy) * gw + gx + dx]) { all = false; break; }
                if (!all) continue;
                cnt++;
                if (gx < minX) minX = gx;
                if (gx > maxX) maxX = gx;
                if (gy < minY) minY = gy;
                if (gy > maxY) maxY = gy;
            }
        if (cnt < 4) return null;
        double x0 = (minX - rad) * step, x1 = (maxX + rad + 1) * step;
        double y0 = (minY - rad) * step, y1 = (maxY + rad + 1) * step;
        return new double[]{(x0 + x1) / 2, (y0 + y1) / 2, x1 - x0, y1 - y0};
    }

    // ------------------------------------------------------------------ popup buttons

    /** Shape of the word "ACCEPT" on the game's orange buttons (36x9, averaged over 8 real screenshots). */
    static final String[] ACCEPT_TPL = {
            "..##.....###...####..####.####..####",
            "..###...#####..#####.####.#####.####",
            "..###..######.######.####.##########",
            ".####..##.....##.....##...##.##..##.",
            ".####..##.....##.....####.#####..##.",
            ".#####.##.....##.....###..####...##.",
            "######.##..##.##..##.##...###....##.",
            "######.######.######.####.##.....##.",
            "##..##..####...####..####.##.....##."};

    /** Shape of the words "GOT IT" (tutorial popups such as HARD ICE). */
    static final String[] GOTIT_TPL = {
            "..####.....####...######...#########",
            ".#######..#######.######...#########",
            "#######..########.######...#########",
            "###...#..###...###..##.....###..##..",
            "##..#######....###..##.....###..##..",
            "###.########...###..##.....###..##..",
            "####.###.########...##.....###..##..",
            ".#######..#######...##.....###..##..",
            "..#####....####.....##.....###..##.."};

    /** Shape of the word "RETRY" (game over screen). */
    static final String[] RETRY_TPL = {
            "#####...#####.######.#####..###...##",
            "######..#####.######.######..##..##.",
            "###.###.###....####..###.###.######.",
            "##..###.###.....##...##..###..####..",
            "######..#####...##...######...####..",
            "######..#####...##...######....##...",
            "######..##......##...######....##...",
            "##..##..#####...##...##..##....##...",
            "##..###.#####...##...##..###...##..."};

    /** Labels the bot may press: template, min/max width-to-height ratio of the text. */
    public static final int BTN_ACCEPT = 0, BTN_GOTIT = 1, BTN_RETRY = 2;
    static final Object[][] OK_BUTTONS = {
            {"ACCEPT", ACCEPT_TPL, 4.3, 6.0},
            {"GOT IT", GOTIT_TPL, 3.6, 4.9},
            {"RETRY", RETRY_TPL, 3.6, 4.6}};

    static boolean isOrangeButton(int c) {
        int R = r(c), G = g(c), B = b(c);
        return R >= 200 && G >= 90 && G <= 190 && B <= 130 && R - B >= 110;
    }

    /**
     * Finds an orange popup button whose label reads "ACCEPT" (MYSTERY BOX) or "GOT IT"
     * (tutorial popups). The label is compared with stored outlines of the words, so
     * RETRY / CONTINUE / REROLL are never taken. Returns {x, y, labelIndex} or null.
     */
    public static int[] findAcceptButton(int[] px, int w, int h) {
        int st = Math.max(1, w / 240);
        int gw = w / st, gh = h / st;
        boolean[] m = new boolean[gw * gh];
        for (int gy = 0; gy < gh; gy++)
            for (int gx = 0; gx < gw; gx++)
                m[gy * gw + gx] = isOrangeButton(px[(gy * st) * w + gx * st]);
        boolean[] seen = new boolean[gw * gh];
        int[] stack = new int[gw * gh];
        for (int start = 0; start < m.length; start++) {
            if (!m[start] || seen[start]) continue;
            int sp = 0, area = 0, x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, x1 = -1, y1 = -1;
            stack[sp++] = start;
            seen[start] = true;
            while (sp > 0) {
                int i = stack[--sp];
                int x = i % gw, y = i / gw;
                area++;
                if (x < x0) x0 = x;
                if (x > x1) x1 = x;
                if (y < y0) y0 = y;
                if (y > y1) y1 = y;
                if (x > 0 && m[i - 1] && !seen[i - 1]) { seen[i - 1] = true; stack[sp++] = i - 1; }
                if (x < gw - 1 && m[i + 1] && !seen[i + 1]) { seen[i + 1] = true; stack[sp++] = i + 1; }
                if (y > 0 && m[i - gw] && !seen[i - gw]) { seen[i - gw] = true; stack[sp++] = i - gw; }
                if (y < gh - 1 && m[i + gw] && !seen[i + gw]) { seen[i + gw] = true; stack[sp++] = i + gw; }
            }
            int bw = (x1 - x0 + 1) * st, bh = (y1 - y0 + 1) * st;
            if (bw < w * 0.3 || bh < h * 0.025 || bh > h * 0.13) continue;
            if (area < 0.4 * (x1 - x0 + 1) * (y1 - y0 + 1)) continue;
            for (int t = 0; t < OK_BUTTONS.length; t++) {
                double sim = labelMatches(px, w, x0 * st, y0 * st, bw, bh, (String[]) OK_BUTTONS[t][1],
                        (Double) OK_BUTTONS[t][2], (Double) OK_BUTTONS[t][3]);
                if (sim >= 0.72) return new int[]{x0 * st + bw / 2, y0 * st + bh / 2, t};
            }
        }
        return null;
    }

    /** IoU between the light text inside a button and a word outline (0..1). */
    static double labelMatches(int[] px, int w, int bx, int by, int bw, int bh, String[] tpl,
                               double minAspect, double maxAspect) {
        int tx0 = Integer.MAX_VALUE, ty0 = Integer.MAX_VALUE, tx1 = -1, ty1 = -1, n = 0;
        // letters are in the middle of the button; the corners may show the popup behind it
        int ix0 = bx + (int) (bw * 0.12), ix1 = bx + (int) (bw * 0.88);
        int iy0 = by + (int) (bh * 0.12), iy1 = by + (int) (bh * 0.88);
        for (int y = iy0; y < iy1; y++)
            for (int x = ix0; x < ix1; x++) {
                int c = px[y * w + x];
                if (r(c) >= 215 && g(c) >= 195 && b(c) >= 170) {
                    n++;
                    if (x < tx0) tx0 = x;
                    if (x > tx1) tx1 = x;
                    if (y < ty0) ty0 = y;
                    if (y > ty1) ty1 = y;
                }
            }
        if (n < 20) return 0;
        int tw = tx1 - tx0 + 1, th = ty1 - ty0 + 1;
        double aspect = tw / (double) th;
        if (aspect < minAspect || aspect > maxAspect) return 0;
        int GW = tpl[0].length(), GH = tpl.length;
        int inter = 0, uni = 0;
        for (int gy = 0; gy < GH; gy++)
            for (int gx = 0; gx < GW; gx++) {
                int xa = tx0 + gx * tw / GW, xb = tx0 + (gx + 1) * tw / GW;
                int ya = ty0 + gy * th / GH, yb = ty0 + (gy + 1) * th / GH;
                int on = 0, tot = 0;
                for (int y = ya; y < Math.max(ya + 1, yb); y++)
                    for (int x = xa; x < Math.max(xa + 1, xb); x++) {
                        tot++;
                        int c = px[y * w + x];
                        if (r(c) >= 215 && g(c) >= 195 && b(c) >= 170) on++;
                    }
                boolean a = on > tot * 0.35, t = tpl[gy].charAt(gx) == '#';
                if (a && t) inter++;
                if (a || t) uni++;
            }
        return uni == 0 ? 0 : inter / (double) uni;
    }

    /**
     * In-game popups drawn as a big WHITE card with a small dark "×" in its top-right corner
     * (e.g. "Your Rank - Watch ads to rank up faster"). Returns the × centre {x, y} or null.
     * Only the × is ever returned (never a button inside the card such as "Watch ad").
     */
    public static int[] findCardClose(int[] px, int w, int h) {
        int st = Math.max(1, w / 180);
        int gw = w / st, gh = h / st;
        boolean[] m = new boolean[gw * gh];
        for (int gy = 0; gy < gh; gy++)
            for (int gx = 0; gx < gw; gx++) {
                int c = px[(gy * st) * w + gx * st];
                m[gy * gw + gx] = r(c) >= 235 && g(c) >= 235 && b(c) >= 235;
            }
        boolean[] seen = new boolean[gw * gh];
        int[] stack = new int[gw * gh];
        for (int start = 0; start < m.length; start++) {
            if (!m[start] || seen[start]) continue;
            int sp = 0, area = 0, x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, x1 = -1, y1 = -1;
            stack[sp++] = start;
            seen[start] = true;
            while (sp > 0) {
                int i = stack[--sp];
                int x = i % gw, y = i / gw;
                area++;
                if (x < x0) x0 = x;
                if (x > x1) x1 = x;
                if (y < y0) y0 = y;
                if (y > y1) y1 = y;
                if (x > 0 && m[i - 1] && !seen[i - 1]) { seen[i - 1] = true; stack[sp++] = i - 1; }
                if (x < gw - 1 && m[i + 1] && !seen[i + 1]) { seen[i + 1] = true; stack[sp++] = i + 1; }
                if (y > 0 && m[i - gw] && !seen[i - gw]) { seen[i - gw] = true; stack[sp++] = i - gw; }
                if (y < gh - 1 && m[i + gw] && !seen[i + gw]) { seen[i + gw] = true; stack[sp++] = i + gw; }
            }
            int cx0 = x0 * st, cy0 = y0 * st, cw = (x1 - x0 + 1) * st, ch = (y1 - y0 + 1) * st;
            // a card: wide, tall enough, centred, mostly white
            if (cw < w * 0.55 || ch < h * 0.15 || ch > h * 0.8) continue;
            if (Math.abs(cx0 + cw / 2.0 - w / 2.0) > w * 0.12) continue;
            if (area < 0.5 * (x1 - x0 + 1) * (y1 - y0 + 1)) continue;
            int[] x = findX(px, w, h, cx0 + (int) (cw * 0.75), cy0, cx0 + cw, cy0 + (int) (ch * 0.22));
            if (x != null) return x;
        }
        return null;
    }

    /**
     * A small dark "×" inside the given area: each dark blob is tested separately (the card's
     * rounded corner lets the dark background show through, that blob is not an ×).
     */
    static int[] findX(int[] px, int w, int h, int ax0, int ay0, int ax1, int ay1) {
        ax0 = Math.max(0, ax0); ay0 = Math.max(0, ay0); ax1 = Math.min(w, ax1); ay1 = Math.min(h, ay1);
        int aw = ax1 - ax0, ah = ay1 - ay0;
        if (aw <= 0 || ah <= 0) return null;
        boolean[] m = new boolean[aw * ah];
        for (int y = 0; y < ah; y++)
            for (int x = 0; x < aw; x++) {
                int c = px[(ay0 + y) * w + ax0 + x];
                m[y * aw + x] = Math.max(r(c), Math.max(g(c), b(c))) < 150;
            }
        boolean[] seen = new boolean[aw * ah];
        int[] stack = new int[aw * ah];
        for (int start = 0; start < m.length; start++) {
            if (!m[start] || seen[start]) continue;
            int sp = 0, n = 0, x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, x1 = -1, y1 = -1;
            boolean touchesEdge = false;
            stack[sp++] = start;
            seen[start] = true;
            while (sp > 0) {
                int i = stack[--sp];
                int x = i % aw, y = i / aw;
                n++;
                if (x == 0 || y == 0 || x == aw - 1 || y == ah - 1) touchesEdge = true;
                if (x < x0) x0 = x;
                if (x > x1) x1 = x;
                if (y < y0) y0 = y;
                if (y > y1) y1 = y;
                // 8-connectivity: the strokes of an × are thin and diagonal
                for (int dy = -1; dy <= 1; dy++)
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx, yy = y + dy;
                        if (xx < 0 || yy < 0 || xx >= aw || yy >= ah) continue;
                        int j = yy * aw + xx;
                        if (m[j] && !seen[j]) { seen[j] = true; stack[sp++] = j; }
                    }
            }
            if (touchesEdge || n < 8) continue;
            int[] r = xShape(px, w, ax0 + x0, ay0 + y0, ax0 + x1, ay0 + y1);
            if (r != null) return r;
        }
        return null;
    }

    /** Is the dark shape in this box an "×"? two dark diagonals, light middle of the edges. */
    static int[] xShape(int[] px, int w, int x0, int y0, int x1, int y1) {
        int bw = x1 - x0 + 1, bh = y1 - y0 + 1;
        if (bw > w * 0.09 || bh > w * 0.09 || bw < 5 || bh < 5) return null;
        double asp = bw / (double) bh;
        if (asp < 0.6 || asp > 1.6) return null;
        int diag = 0, tot = 0;
        for (int i = 1; i < 10; i++) {
            double t = i / 10.0;
            tot += 2;
            if (darkNear(px, w, x0 + t * (bw - 1), y0 + t * (bh - 1))) diag++;
            if (darkNear(px, w, x1 - t * (bw - 1), y0 + t * (bh - 1))) diag++;
        }
        if (diag < tot * 0.8) return null;
        if (darkNear(px, w, x0 + bw / 2.0, y0) || darkNear(px, w, x0 + bw / 2.0, y1)
                || darkNear(px, w, x0, y0 + bh / 2.0) || darkNear(px, w, x1, y0 + bh / 2.0)) return null;
        return new int[]{x0 + bw / 2, y0 + bh / 2};
    }

    static boolean darkNear(int[] px, int w, double x, double y) {
        int h = px.length / w;
        for (int dy = -1; dy <= 1; dy++)
            for (int dx = -1; dx <= 1; dx++) {
                int xx = (int) Math.round(x) + dx, yy = (int) Math.round(y) + dy;
                if (xx < 0 || yy < 0 || xx >= w || yy >= h) continue;
                int c = px[yy * w + xx];
                if (Math.max(r(c), Math.max(g(c), b(c))) < 150) return true;
            }
        return false;
    }
}
