package com.blockbot.core;

import java.util.HashMap;

/**
 * Chooses the best next move for Block Blast.
 * Looks at every ordering of the pieces still in the tray and every position
 * (exhaustive, with memoisation), then scores the resulting board with a
 * survival heuristic: lots of empty space, few isolated holes, a smooth board,
 * and room for the big pieces (3x3, 1x5, 5x1...) that usually kill a game.
 */
public final class Solver {

    public static final class Move {
        public final int slot;      // tray slot index 0..2
        public final int row, col;  // anchor (top-left of piece bounding box)
        public final double score;
        public Move(int slot, int row, int col, double score) {
            this.slot = slot; this.row = row; this.col = col; this.score = score;
        }
        @Override public String toString() { return "slot " + slot + " -> (" + row + "," + col + ") score=" + score; }
    }

    // ---- heuristic weights (tuned with the self-play simulator) ----
    public double wEmpty = 1.0;
    public double wIsolated = 9.0;
    public double wTransition = 0.9;
    public double wLine = 6.75;
    public double wFit3x3 = 14.0;
    public double wFitLine5 = 7.0;
    public double wFitLine4 = 4.5;
    public double wFitBigL = 6.75;
    public double wFitOther = 1.5;
    public double wDead = 1000.0;

    private static final Piece P3x3 = Piece.of("XXX", "XXX", "XXX");
    private static final Piece H5 = Piece.of("XXXXX");
    private static final Piece V5 = Piece.of("X", "X", "X", "X", "X");
    private static final Piece H4 = Piece.of("XXXX");
    private static final Piece V4 = Piece.of("X", "X", "X", "X");
    private static final Piece[] BIG_L = {
            Piece.of("XXX", "X..", "X.."), Piece.of("XXX", "..X", "..X"),
            Piece.of("X..", "X..", "XXX"), Piece.of("..X", "..X", "XXX")};
    private static final Piece[] OTHER = {
            Piece.of("XX", "XX"), Piece.of("XXX", "XXX"), Piece.of("XX", "XX", "XX"),
            Piece.of("XXX", ".X."), Piece.of("X.", "XX", "X."), Piece.of("XX.", ".XX"),
            Piece.of("X.", "X.", "XX"), Piece.of("XXX", "X..")};

    /** Anchor positions not to try as the first move, per tray slot (moves that just failed). */
    public final long[] banned = new long[3];

    private Piece[] pieces;
    private int[] slots;
    @SuppressWarnings("unchecked")
    private final HashMap<Long, Double>[] memo = new HashMap[8];
    private final long[] tmp = new long[1];

    public Solver() {
        for (int i = 0; i < 8; i++) memo[i] = new HashMap<>();
    }

    /** Maximum thinking time per move. When reached, the best move found so far is played. */
    public long budgetMs = 1200;
    /** True if the last search ran out of time. */
    public boolean lastTimedOut;
    private long deadline;
    private boolean timeUp;
    private int nodes;

    /**
     * @param board current board
     * @param tray  pieces in the tray, index = slot; null for empty slots
     * @return best move, or null if no piece can be placed anywhere (the game is lost)
     */
    public Move bestMove(long board, Piece[] tray) {
        int n = 0;
        for (Piece p : tray) if (p != null) n++;
        pieces = new Piece[n];
        slots = new int[n];
        int k = 0;
        for (int i = 0; i < tray.length; i++)
            if (tray[i] != null) { pieces[k] = tray[i]; slots[k] = i; k++; }
        for (HashMap<Long, Double> m : memo) m.clear();
        timeUp = false;
        nodes = 0;
        deadline = System.nanoTime() + budgetMs * 1_000_000L;

        // 1) every possible first move, with a quick score (that move alone)
        int full = (1 << n) - 1;
        java.util.ArrayList<double[]> cands = new java.util.ArrayList<>();
        long[] out = new long[1];
        for (int i = 0; i < n; i++) {
            boolean dup = false;
            for (int j = 0; j < i; j++)
                if (pieces[j].mask == pieces[i].mask && banned[slots[j]] == banned[slots[i]]) dup = true;
            if (dup) continue;
            Piece p = pieces[i];
            long starts = p.placements(board) & ~banned[slots[i]];
            while (starts != 0) {
                int pos = Long.numberOfTrailingZeros(starts);
                starts &= starts - 1;
                int lines = Board.place(board, p.mask << pos, out);
                double quick = reward(lines) + evaluate(out[0]);
                cands.add(new double[]{i, pos, quick, lines, Double.longBitsToDouble(out[0])});
            }
        }
        if (cands.isEmpty()) { lastTimedOut = false; return null; }
        // 2) deep search (all orders of the remaining pieces), most promising first
        cands.sort((x, y) -> Double.compare(y[2], x[2]));
        Move best = null;
        for (double[] c : cands) {
            int i = (int) c[0], pos = (int) c[1];
            long nb = Double.doubleToRawLongBits(c[4]);
            double v = reward((int) c[3]) + value(nb, full & ~(1 << i));
            if (timeUp && best != null) break;        // unfinished: keep what we have
            if (best == null || v > best.score) best = new Move(slots[i], pos / 8, pos % 8, v);
            if (timeUp) break;
        }
        lastTimedOut = timeUp;
        return best;
    }

    private double reward(int lines) {
        if (lines == 0) return 0;
        return wLine * lines + wLine * (lines - 1) * (lines - 1);
    }

    private double value(long board, int remaining) {
        if (remaining == 0) return evaluate(board);
        if ((++nodes & 1023) == 0 && System.nanoTime() > deadline) timeUp = true;
        if (timeUp) return evaluate(board);
        HashMap<Long, Double> m = memo[remaining];
        Double cached = m.get(board);
        if (cached != null) return cached;
        double best = Double.NEGATIVE_INFINITY;
        long[] out = new long[1];
        for (int i = 0; i < pieces.length; i++) {
            if ((remaining & (1 << i)) == 0) continue;
            boolean dup = false;
            for (int j = 0; j < i; j++)
                if ((remaining & (1 << j)) != 0 && pieces[j].mask == pieces[i].mask) dup = true;
            if (dup) continue;
            Piece p = pieces[i];
            long starts = p.placements(board);
            while (starts != 0) {
                int pos = Long.numberOfTrailingZeros(starts);
                starts &= starts - 1;
                int lines = Board.place(board, p.mask << pos, out);
                double v = reward(lines) + value(out[0], remaining & ~(1 << i));
                if (v > best) best = v;
            }
        }
        if (best == Double.NEGATIVE_INFINITY) {
            // some remaining piece cannot be placed: game would end
            best = evaluate(board) - wDead * Integer.bitCount(remaining);
        }
        m.put(board, best);
        return best;
    }

    /** Heuristic value of a board (higher = safer). */
    public double evaluate(long b) {
        long e = ~b;
        int empty = Long.bitCount(e);
        // isolated empty cells (no empty 4-neighbour)
        long up = e >>> 8, down = e << 8;
        long right = (e >>> 1) & ~Board.COL7;
        long left = (e << 1) & ~Board.COL0;
        long isolated = e & ~(up | down | left | right);
        int iso = Long.bitCount(isolated);
        // transitions (walls count as filled)
        int tr = Long.bitCount((b ^ (b >>> 1)) & ~Board.COL7)
                + Long.bitCount(e & Board.COL0) + Long.bitCount(e & Board.COL7)
                + Long.bitCount((b ^ (b >>> 8)) & ~Board.ROW7)
                + Long.bitCount(e & Board.ROW0) + Long.bitCount(e & Board.ROW7);
        double fit = 0;
        if (P3x3.placements(b) != 0) fit += wFit3x3;
        if (H5.placements(b) != 0) fit += wFitLine5;
        if (V5.placements(b) != 0) fit += wFitLine5;
        if (H4.placements(b) != 0) fit += wFitLine4;
        if (V4.placements(b) != 0) fit += wFitLine4;
        for (Piece p : BIG_L) if (p.placements(b) != 0) fit += wFitBigL;
        for (Piece p : OTHER) if (p.placements(b) != 0) fit += wFitOther;
        return wEmpty * empty - wIsolated * iso - wTransition * tr + fit;
    }
}
