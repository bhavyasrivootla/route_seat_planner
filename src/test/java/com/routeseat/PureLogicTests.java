package com.routeseat;

import com.routeseat.alloc.*;
import com.routeseat.fare.*;
import com.routeseat.model.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

/** DB-free checks (plain main so it runs without JUnit/network). Run: java -cp out com.routeseat.PureLogicTests */
public final class PureLogicTests {
    static int failures = 0;
    static void check(boolean ok, String name) { System.out.println((ok ? "PASS " : "FAIL ") + name); if (!ok) failures++; }

    static List<Seat> layout() {
        List<Seat> s = new ArrayList<>(); long id = 1;
        for (int r = 1; r <= 5; r++) for (int c = 1; c <= 4; c++)
            s.add(new Seat(id++, r + "" + (char) ('A' + c - 1), r, c, (c == 1 || c == 4) ? SeatType.WINDOW : SeatType.AISLE));
        return s;
    }
    static String labels(List<Seat> l) { return l.stream().map(Seat::label).toList().toString(); }

    public static void main(String[] a) {
        // overlap semantics are half-open: [1,3) and [3,5) share a seat; [1,3) and [2,4) do not
        check(!SegmentMath.overlaps(1, 3, 3, 5), "adjacent segments do not overlap");
        check(SegmentMath.overlaps(1, 3, 2, 4), "crossing segments overlap");
        check(SegmentMath.overlaps(1, 5, 2, 3), "nested segments overlap");

        SeatAllocator alloc = new SeatAllocator();
        List<Seat> seats = layout();

        // seat reuse + tight packing: Bob 3->5 should take Alice's seat (1A) not a fresh window
        List<Occupied> occ = new ArrayList<>(List.of(new Occupied(1, 1, 3)));
        List<Seat> bob = alloc.allocate(seats, occ, 3, 5, 1, 5, List.of(new PassengerRequest("Bob", SeatType.WINDOW)));
        check(bob.get(0).label().equals("1A"), "segment reuse picks tightly packed seat: " + labels(bob));

        // overlapping request must avoid the occupied seat
        List<Seat> over = alloc.allocate(seats, occ, 2, 4, 1, 5, List.of(new PassengerRequest("X", SeatType.WINDOW)));
        check(!over.get(0).label().equals("1A"), "overlap avoided: " + labels(over));

        // group of 2 gets a same-row, same-side pair
        List<Seat> pair = alloc.allocate(seats, List.of(), 1, 5, 1, 5, List.of(new PassengerRequest("P", null), new PassengerRequest("Q", null)));
        check(pair.get(0).row() == pair.get(1).row() && Math.abs(pair.get(0).col() - pair.get(1).col()) == 1
              && !(pair.get(0).type() == SeatType.AISLE && pair.get(1).type() == SeatType.AISLE), "pair adjacent same side: " + labels(pair));

        // group of 3 with a window preference
        List<Seat> trio = alloc.allocate(seats, List.of(new Occupied(1, 1, 5)), 1, 5, 1, 5,
                List.of(new PassengerRequest("C", SeatType.WINDOW), new PassengerRequest("D", null), new PassengerRequest("E", null)));
        check(trio.get(0).type() == SeatType.WINDOW && trio.stream().map(Seat::row).distinct().count() == 1, "trio same row, Carol window: " + labels(trio));

        // no seats
        List<Occupied> full = new ArrayList<>();
        for (Seat s : seats) full.add(new Occupied(s.id(), 1, 5));
        try { alloc.allocate(seats, full, 2, 3, 1, 5, List.of(new PassengerRequest("Z", null))); check(false, "full bus rejected"); }
        catch (BookingException e) { check(e.code() == BookingException.Code.NO_SEATS, "full bus rejected"); }

        check(SegmentMath.maxLoad(List.of(new Occupied(1, 1, 3), new Occupied(2, 2, 4), new Occupied(3, 3, 5)), 1, 5) == 2, "bottleneck load = 2");

        // fares: 15 km, base 20 + 6/km = 110
        FareConfig cfg = new FareConfig(1, new BigDecimal("20.00"), new BigDecimal("6.0000"), new BigDecimal("30.00"), "INR");
        List<PeakWindow> peaks = List.of(new PeakWindow("Morning peak", LocalTime.of(7, 0), LocalTime.of(10, 0),
                EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY), new BigDecimal("1.250")));
        List<DemandTier> tiers = List.of(new DemandTier(new BigDecimal("60"), new BigDecimal("1.100")), new DemandTier(new BigDecimal("80"), new BigDecimal("1.250")));
        FareCalculator calc = new FareCalculator();
        LocalDateTime mon8 = LocalDateTime.of(2026, 12, 14, 8, 0), mon13 = LocalDateTime.of(2026, 12, 14, 13, 0), sat8 = LocalDateTime.of(2026, 12, 12, 8, 0);

        FareBreakdown off = calc.calculate(new FareCalculator.Ctx(cfg, peaks, tiers, new BigDecimal("15"), mon13, new BigDecimal("10"), null));
        check(off.total().compareTo(new BigDecimal("110.00")) == 0, "off-peak fare 110.00 -> " + off.total());
        FareBreakdown pk = calc.calculate(new FareCalculator.Ctx(cfg, peaks, tiers, new BigDecimal("15"), mon8, new BigDecimal("10"), null));
        check(pk.total().compareTo(new BigDecimal("137.50")) == 0, "weekday peak x1.25 -> " + pk.total());
        FareBreakdown wk = calc.calculate(new FareCalculator.Ctx(cfg, peaks, tiers, new BigDecimal("15"), sat8, new BigDecimal("10"), null));
        check(wk.total().compareTo(new BigDecimal("110.00")) == 0, "weekend no peak -> " + wk.total());
        FareBreakdown dm = calc.calculate(new FareCalculator.Ctx(cfg, peaks, tiers, new BigDecimal("15"), mon13, new BigDecimal("85"), null));
        check(dm.total().compareTo(new BigDecimal("137.50")) == 0, "demand tier x1.25 at 85% -> " + dm.total());
        FareBreakdown mn = calc.calculate(new FareCalculator.Ctx(cfg, peaks, tiers, new BigDecimal("1"), mon13, new BigDecimal("0"), null));
        check(mn.total().compareTo(new BigDecimal("30.00")) == 0, "minimum fare floor -> " + mn.total());
        // price lock: shorten keeps peak multiplier even if re-priced off-peak context
        FareBreakdown lk = calc.calculate(new FareCalculator.Ctx(cfg, peaks, tiers, new BigDecimal("8"), mon13, pk.loadPct(), pk.lock()));
        check(lk.total().compareTo(new BigDecimal("85.00")) == 0, "price lock reused (68 x1.25) -> " + lk.total());

        System.out.println(failures == 0 ? "\nALL PASSED" : "\n" + failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }
}
