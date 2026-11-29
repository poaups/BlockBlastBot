package com.blockbot.core;

import java.util.ArrayList;
import java.util.List;

/** A piece shape on an 8x8 bitboard (bit index = row*8 + col). Immutable. */
public final class Piece {
    public final int w, h;
    public final int[] cellR, cellC;
    /** Mask of the shape anchored at (0,0). */
    public final long mask;
    /** Bit p set if the shape's top-left anchor may be at cell p (fits inside board). */
    public final long validStarts;
    /** Bit offsets of the cells (r*8+c). */
    public final int[] offsets;

    public Piece(boolean[][] cells) {
        int hh = cells.length, ww = cells[0].length;
        List<int[]> list = new ArrayList<>();
        for (int r = 0; r < hh; r++)
            for (int c = 0; c < ww; c++)
                if (cells[r][c]) list.add(new int[]{r, c});
        // normalise to bounding box
        int minR = 99, minC = 99, maxR = -1, maxC = -1;
        for (int[] rc : list) {
            minR = Math.min(minR, rc[0]); maxR = Math.max(maxR, rc[0]);
            minC = Math.min(minC, rc[1]); maxC = Math.max(maxC, rc[1]);
        }
        if (list.isEmpty()) throw new IllegalArgumentException("empty piece");
        h = maxR - minR + 1;
        w = maxC - minC + 1;
        cellR = new int[list.size()];
        cellC = new int[list.size()];
        offsets = new int[list.size()];
        long m = 0;
        for (int i = 0; i < list.size(); i++) {
            cellR[i] = list.get(i)[0] - minR;
            cellC[i] = list.get(i)[1] - minC;
            offsets[i] = cellR[i] * 8 + cellC[i];
            m |= 1L << offsets[i];
        }
        mask = m;
        long vs = 0;
        for (int r = 0; r + h <= 8; r++)
            for (int c = 0; c + w <= 8; c++)
                vs |= 1L << (r * 8 + c);
        validStarts = vs;
    }

    /** Parse from strings like "XX.", ".XX" */
    public static Piece of(String... rows) {
        boolean[][] g = new boolean[rows.length][rows[0].length()];
        for (int r = 0; r < rows.length; r++)
            for (int c = 0; c < rows[r].length(); c++)
                g[r][c] = rows[r].charAt(c) == 'X';
        return new Piece(g);
    }

    public int size() { return offsets.length; }

    /** Bitboard of cells where the anchor can be placed on the given board. */
    public long placements(long board) {
        long empty = ~board;
        long s = validStarts;
        for (int o : offsets) s &= (empty >>> o);
        return s;
    }

    @Override public boolean equals(Object o) {
        return o instanceof Piece && ((Piece) o).mask == mask;
    }
    @Override public int hashCode() { return Long.hashCode(mask); }

    @Override public String toString() {
        StringBuilder sb = new StringBuilder();
        for (int r = 0; r < h; r++) {
            for (int c = 0; c < w; c++) sb.append((mask >>> (r * 8 + c) & 1) != 0 ? 'X' : '.');
            if (r < h - 1) sb.append('/');
        }
        return sb.toString();
    }
}
