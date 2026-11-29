package com.blockbot.core;

/** Static helpers for an 8x8 bitboard (bit index = row*8 + col, bit set = filled). */
public final class Board {
    private Board() {}

    public static final long COL0 = 0x0101010101010101L;
    public static final long COL7 = COL0 << 7;
    public static final long ROW0 = 0xFFL;
    public static final long ROW7 = 0xFFL << 56;

    public static long rowMask(int r) { return 0xFFL << (r * 8); }
    public static long colMask(int c) { return COL0 << c; }

    /** Number of lines (rows + cols) cleared by the last placement; result board in out[0]. */
    public static int place(long board, long pieceMask, long[] out) {
        long b = board | pieceMask;
        long clear = 0;
        int lines = 0;
        for (int i = 0; i < 8; i++) {
            long rm = rowMask(i);
            if ((b & rm) == rm) { clear |= rm; lines++; }
            long cm = colMask(i);
            if ((b & cm) == cm) { clear |= cm; lines++; }
        }
        out[0] = b & ~clear;
        return lines;
    }

    public static boolean get(long board, int r, int c) {
        return ((board >>> (r * 8 + c)) & 1L) != 0;
    }

    public static long set(long board, int r, int c) {
        return board | (1L << (r * 8 + c));
    }

    public static String toString(long board) {
        StringBuilder sb = new StringBuilder();
        for (int r = 0; r < 8; r++) {
            for (int c = 0; c < 8; c++) sb.append(get(board, r, c) ? '#' : '.');
            sb.append('\n');
        }
        return sb.toString();
    }
}
