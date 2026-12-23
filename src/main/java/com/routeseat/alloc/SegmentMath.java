package com.routeseat.alloc;

import com.routeseat.model.Occupied;
import java.util.*;

/** Pure interval logic over half-open stop-sequence ranges [board, alight). */
public final class SegmentMath {
    private SegmentMath() {}

    public static boolean overlaps(int b1, int a1, int b2, int a2) { return b1 < a2 && b2 < a1; }

    public static Map<Long, List<Occupied>> bySeat(List<Occupied> occ) {
        Map<Long, List<Occupied>> m = new HashMap<>();
        for (Occupied o : occ) m.computeIfAbsent(o.seatId(), k -> new ArrayList<>()).add(o);
        return m;
    }

    public static boolean isFree(List<Occupied> seatOcc, int board, int alight) {
        for (Occupied o : seatOcc) if (overlaps(o.board(), o.alight(), board, alight)) return false;
        return true;
    }

    /** Max number of seats simultaneously occupied on any segment s in [board, alight). */
    public static int maxLoad(List<Occupied> occ, int board, int alight) {
        int max = 0;
        for (int s = board; s < alight; s++) {
            int c = 0;
            for (Occupied o : occ) if (o.board() <= s && o.alight() > s) c++;
            max = Math.max(max, c);
        }
        return max;
    }

    /**
     * Fragmentation measure for placing [board, alight) on a seat: unused stops between the new
     * segment and the nearest neighbours on that seat. 0 on both sides = perfect "tight" packing.
     */
    public static int slack(List<Occupied> seatOcc, int board, int alight, int firstSeq, int lastSeq) {
        int prevEnd = firstSeq, nextStart = lastSeq;
        for (Occupied o : seatOcc) {
            if (o.alight() <= board) prevEnd = Math.max(prevEnd, o.alight());
            if (o.board() >= alight) nextStart = Math.min(nextStart, o.board());
        }
        return (board - prevEnd) + (nextStart - alight);
    }
}
