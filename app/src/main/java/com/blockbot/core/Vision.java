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

    /** Finds the board. Returns null if no board is visible. */
    public static Layout detect(int[] px, int w, int h) {
        int x0 = (int) (w * 0.06), x1 = (int) (w * 0.94);
        int yA = (int) (h * 0.05), yB = (int) (h * 0.95);
        // 1) rows that are (almost) entirely board-coloured; tolerate thin shadow rows
        int maxGap = Math.max(2, h / 60);
        int[] ex = exclude;
        int bestStart = -1, bestEnd = -1, runStart = -1, lastGood = -1;
        for (int y = yA; y < yB; y++) {
            int ok = 0, tot = 0;
            int row = y * w;
            for (int x = x0; x < x1; x += 3) {
                if (excluded(ex, x, y)) continue;          // hidden by our bubble: no opinion
                tot++;
                if (isBoardish(px[row + x])) ok++;
            }
            if (tot < 10 || ok >= tot * 0.85) {
                if (runStart < 0 || y - lastGood > maxGap) runStart = y;
                lastGood = y;
                if (y - runStart > bestEnd - bestStart) { bestStart = runStart; bestEnd = y; }
            }
        }
        int bandLen = bestEnd - bestStart + 1;
        if (bestStart < 0 || bandLen < w * 0.5) return null;
        // 2) left/right panel edges: median over rows of the first/last board pixel
        int n = 0;
        int[] ls = new int[64], rs = new int[64];
        for (int i = 0; i < 64; i++) {
            int y = bestStart + (int) ((i + 0.5) * bandLen / 64.0);
            if (ex != null && y >= ex[1] && y < ex[3]) continue;   // row crosses our bubble
            int row = y * w;
            int l = -1, r = -1;
            for (int x = 0; x < w / 3; x++) if (isBoardish(px[row + x]) && isBoardish(px[row + x + 1])) { l = x; break; }
            for (int x = w - 1; x > w * 2 / 3; x--) if (isBoardish(px[row + x]) && isBoardish(px[row + x - 1])) { r = x; break; }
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
        L.trayTop = (int) (bestStart + size + 0.04 * size);
        L.trayBottom = (int) Math.min(h - 1, bestStart + size + 0.50 * size);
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
     * A cell is filled if at least 40% of 25 points spread over its centre are coloured:
     * tolerant to the white shine sweeping over blocks and to confetti on empty cells.
     */
    public static long readBoard(int[] px, int w, int h, Layout L) {
        long board = 0;
        double sp = L.pitch * 0.13;
        for (int r = 0; r < 8; r++)
            for (int c = 0; c < 8; c++) {
                double cx = L.cellCenterX(c), cy = L.cellCenterY(r);
                int hits = 0;
                for (int dy = -2; dy <= 2; dy++)
                    for (int dx = -2; dx <= 2; dx++) {
                        int xx = (int) Math.round(cx + dx * sp), yy = (int) Math.round(cy + dy * sp);
                        if (xx >= 0 && yy >= 0 && xx < w && yy < h && isBlock(px[yy * w + xx])) hits++;
                    }
                if (hits >= 10) board = Board.set(board, r, c);
            }
        return board;
    }

    public static State read(int[] px, int w, int h, Layout L) {
        State s = new State();
        s.board = readBoard(px, w, h, L);
        // --- tray: bounding box of the coloured blobs in each third (confetti ignored) ---
        int[][] bb = new int[3][];
        for (int k = 0; k < 3; k++) {
            int xa = Math.max(0, L.left + L.size * k / 3 + 2), xb = Math.min(w, L.left + L.size * (k + 1) / 3 - 2);
            bb[k] = trayBox(px, w, h, xa, xb, L.trayTop, Math.min(h, L.trayBottom + 1), L.pitch * TRAY_RATIO);
        }
        // --- each piece: find its number of columns/rows from the gaps between cells ---
        double expected = L.pitch * TRAY_RATIO;
        s.trayPitch = expected;
        for (int k = 0; k < 3; k++) {
            int[] q = bb[k];
            if (q == null) continue;
            boolean[][] cells = bestCells(px, w, h, q, expected);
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
    static int[] trayBox(int[] px, int w, int h, int xa, int xb, int ya, int yb, double expected) {
        int st = Math.max(1, (int) Math.round(expected / 16));
        int gw = (xb - xa) / st, gh = (yb - ya) / st;
        if (gw < 2 || gh < 2) return null;
        boolean[] m = new boolean[gw * gh];
        for (int gy = 0; gy < gh; gy++)
            for (int gx = 0; gx < gw; gx++)
                m[gy * gw + gx] = isBlock(px[(ya + gy * st) * w + xa + gx * st]);
        double minSide = expected * 0.40 / st;      // in grid units
        int minArea = (int) (minSide * minSide * 0.6);
        int[] stack = new int[gw * gh];
        boolean[] seen = new boolean[gw * gh];
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, maxX = -1, maxY = -1;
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
            if (cx0 < minX) minX = cx0;
            if (cx1 > maxX) maxX = cx1;
            if (cy0 < minY) minY = cy0;
            if (cy1 > maxY) maxY = cy1;
        }
        if (maxX < 0) return null;
        return new int[]{xa + minX * st, ya + minY * st, (maxX - minX + 1) * st, (maxY - minY + 1) * st};
    }

    /**
     * Tries every grid size (1..5 x 1..5) for a tray piece bounding box and keeps the one where
     * the cell boundaries fall on the thin gaps the game draws between blocks. Pieces that do
     * not fit their slot are drawn smaller, so the cell size alone is not reliable.
     */
    static boolean[][] bestCells(int[] px, int w, int h, int[] q, double expected) {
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
                        cells[i][j] = blockAt(px, w, h, q[0] + (j + 0.5) * sw, q[1] + (i + 0.5) * sh, sz * 0.15);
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
                            if (gapH(px, w, h, q[0] + (j + 1) * sw, q[1] + (i + 0.5) * sh, win, sz)) gaps++;
                        }
                        if (i + 1 < nh && cells[i + 1][j]) {
                            checks++;
                            if (gapV(px, w, h, q[0] + (j + 0.5) * sw, q[1] + (i + 1) * sh, win, sz)) gaps++;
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
    static boolean gapH(int[] px, int w, int h, double x, double y, int win, double sz) {
        int hits = 0;
        for (int t = -1; t <= 1; t++) {
            int yy = (int) Math.round(y + t * sz * 0.2);
            if (yy < 0 || yy >= h) continue;
            for (int dx = -win; dx <= win; dx++) {
                int xx = (int) Math.round(x) + dx;
                if (xx >= 0 && xx < w && !isBlock(px[yy * w + xx])) { hits++; break; }
            }
        }
        return hits >= 2;
    }

    /** Same as gapH for a horizontal gap line. */
    static boolean gapV(int[] px, int w, int h, double x, double y, int win, double sz) {
        int hits = 0;
        for (int t = -1; t <= 1; t++) {
            int xx = (int) Math.round(x + t * sz * 0.2);
            if (xx < 0 || xx >= w) continue;
            for (int dy = -win; dy <= win; dy++) {
                int yy = (int) Math.round(y) + dy;
                if (yy >= 0 && yy < h && !isBlock(px[yy * w + xx])) { hits++; break; }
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
}
