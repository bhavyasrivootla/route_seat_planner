package com.routeseat.alloc;

import com.routeseat.BookingException;
import com.routeseat.BookingException.Code;
import com.routeseat.model.*;
import java.util.*;

/**
 * Chooses seats for 1..n passengers travelling the same segment.
 * 1. Free seats = seats with no overlapping booking/hold on [board, alight).
 * 2. Slide a window of n seats over free seats ordered by (row, col); cost the
 * window by adjacency (column gaps, aisle crossing, row breaks), preference
 * mismatches, fragmentation slack, and zero-waste gap scoring.
 * 3. Cheapest window wins; passengers are matched to seats inside it by
 * preference.
 * Seat-type preferences are soft: a mismatch costs but never blocks a booking.
 */
public final class SeatAllocator {
    static final double GAP_PENALTY = 10, AISLE_CROSS_PENALTY = 4, ROW_BREAK_PENALTY = 30, ROW_START_PENALTY = 15;
    static final double PREF_MISS_PENALTY = 25, SLACK_WEIGHT = 0.5;
    static final double EXACT_TOUCH_BONUS = -10, ONE_STOP_GAP_PENALTY = 5;

    private record Assignment(Seat[] seats, int mismatches) {
    }

    public List<Seat> allocate(List<Seat> seats, List<Occupied> occupied, int board, int alight,
            int firstSeq, int lastSeq, List<PassengerRequest> pax) {
        int n = pax.size();
        if (n < 1)
            throw new BookingException(Code.INVALID_REQUEST, "At least one passenger required");
        Map<Long, List<Occupied>> bySeat = SegmentMath.bySeat(occupied);

        List<Seat> free = new ArrayList<>();
        for (Seat s : seats)
            if (SegmentMath.isFree(bySeat.getOrDefault(s.id(), List.of()), board, alight))
                free.add(s);
        free.sort(Comparator.comparingInt(Seat::row).thenComparingInt(Seat::col));
        if (free.size() < n)
            throw new BookingException(Code.NO_SEATS,
                    "Only " + free.size() + " seat(s) free for stops " + board + "->" + alight + ", requested " + n);

        Map<Long, Double> seatCost = new HashMap<>();
        for (Seat s : free) {
            List<Occupied> seatOcc = bySeat.getOrDefault(s.id(), List.of());
            double slackCost = SegmentMath.slack(seatOcc, board, alight, firstSeq, lastSeq) * SLACK_WEIGHT;
            double gapScore = zeroWasteGapCost(seatOcc, board, alight);
            seatCost.put(s.id(), slackCost + gapScore);
        }

        Assignment bestA = null;
        double bestCost = Double.MAX_VALUE;
        for (int i = 0; i + n <= free.size(); i++) {
            List<Seat> w = free.subList(i, i + n);
            Assignment a = assign(w, pax);
            double cost = adjacencyCost(w) + a.mismatches() * PREF_MISS_PENALTY;
            for (Seat s : w)
                cost += seatCost.get(s.id());
            if (cost < bestCost) {
                bestCost = cost;
                bestA = a;
            }
        }
        return Arrays.asList(bestA.seats());
    }

    /**
     * Zero-Waste Gap Scoring (lower cost = better fit):
     * - Rewards back-to-back packing (exact touch on left or right).
     * - Penalizes leaving an awkward 1-stop empty gap on either side.
     */
    static double zeroWasteGapCost(List<Occupied> existing, int board, int alight) {
        if (existing == null || existing.isEmpty())
            return 0;
        double cost = 0;
        for (Occupied o : existing) {
            if (o.alight() == board)
                cost += EXACT_TOUCH_BONUS; // left-adjacent match
            if (o.board() == alight)
                cost += EXACT_TOUCH_BONUS; // right-adjacent match
            if (o.alight() == board - 1)
                cost += ONE_STOP_GAP_PENALTY; // 1-stop gap on left
            if (o.board() == alight + 1)
                cost += ONE_STOP_GAP_PENALTY; // 1-stop gap on right
        }
        return cost;
    }

    static double adjacencyCost(List<Seat> w) {
        double c = 0;
        for (int k = 0; k + 1 < w.size(); k++) {
            Seat a = w.get(k), b = w.get(k + 1);
            if (a.row() == b.row()) {
                c += (b.col() - a.col() - 1) * GAP_PENALTY;
                if (b.col() - a.col() == 1 && a.type() == SeatType.AISLE && b.type() == SeatType.AISLE)
                    c += AISLE_CROSS_PENALTY; // adjacent columns but across the aisle
            } else {
                c += (b.row() - a.row()) * ROW_BREAK_PENALTY + ROW_START_PENALTY;
            }
        }
        return c;
    }

    private Assignment assign(List<Seat> w, List<PassengerRequest> pax) {
        int n = pax.size();
        Seat[] out = new Seat[n];
        boolean[] used = new boolean[n];
        for (int i = 0; i < n; i++) {
            SeatType pref = pax.get(i).preference();
            if (pref == null)
                continue;
            for (int j = 0; j < n; j++)
                if (!used[j] && w.get(j).type() == pref) {
                    out[i] = w.get(j);
                    used[j] = true;
                    break;
                }
        }
        int miss = 0;
        for (int i = 0; i < n; i++) {
            if (out[i] != null)
                continue;
            if (pax.get(i).preference() != null)
                miss++;
            for (int j = 0; j < n; j++)
                if (!used[j]) {
                    out[i] = w.get(j);
                    used[j] = true;
                    break;
                }
        }
        return new Assignment(out, miss);
    }
}