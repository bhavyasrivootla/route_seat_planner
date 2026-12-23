package com.routeseat;

import com.routeseat.db.Db;
import com.routeseat.model.*;
import com.routeseat.service.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;

/** End-to-end walkthrough against MySQL. Usage: java -cp ... com.routeseat.Demo [tripId] */
public final class Demo {
    public static void main(String[] args) throws Exception {
        long tripId = args.length > 0 ? Long.parseLong(args[0]) : firstTrip();
        reset(tripId);
        HoldService holds = new HoldService();
        BookingService book = new BookingService();
        ReportingService rep = new ReportingService();

        section("1. Segment reuse: Alice 1->3, Bob 3->5 (both want a window)");
        var a = holds.createHold(tripId, 1, 3, List.of(new PassengerRequest("Alice", SeatType.WINDOW)), 60);
        print(a); print(book.confirm(a.token()));
        var b = holds.createHold(tripId, 3, 5, List.of(new PassengerRequest("Bob", SeatType.WINDOW)), 60);
        print(b); var bobConf = book.confirm(b.token()); print(bobConf);
        long bobId = bobConf.lines().get(0).bookingId();

        section("2. Group of 3 on 1->4 (Carol wants a window): adjacent seats preferred");
        var g = holds.createHold(tripId, 1, 4, List.of(new PassengerRequest("Carol", SeatType.WINDOW),
                new PassengerRequest("Dan", null), new PassengerRequest("Erin", null)), 60);
        print(g); print(book.confirm(g.token()));

        section("3. Hold expiry: 2s hold, confirm after 3s");
        var h = holds.createHold(tripId, 2, 4, List.of(new PassengerRequest("Frank", null)), 2);
        Thread.sleep(3000);
        try { book.confirm(h.token()); } catch (BookingException e) { System.out.println("  -> " + e.code() + ": " + e.getMessage()); }

        section("4. Concurrency: 26 simultaneous single-seat buyers for the full route 1->5");
        ExecutorService ex = Executors.newFixedThreadPool(16);
        List<Future<String>> fs = new ArrayList<>();
        for (int i = 0; i < 26; i++) {
            final int n = i;
            fs.add(ex.submit(() -> {
                try {
                    var r = holds.createHold(tripId, 1, 5, List.of(new PassengerRequest("Racer-" + n, null)), 30);
                    book.confirm(r.token());
                    return "OK";
                } catch (BookingException e) { return e.code().name(); }
            }));
        }
        Map<String, Integer> tally = new TreeMap<>();
        for (var f : fs) tally.merge(f.get(), 1, Integer::sum);
        ex.shutdown();
        System.out.println("  outcomes: " + tally + "  (expected OK=16, NO_SEATS=10)");
        System.out.println("  overlap violations in DB: " + rep.countOverlapViolations(tripId) + " (must be 0)");

        section("5. Modifications on Bob (3->5)");
        print(book.changeAlightingStop(bobId, 4));                       // shorten -> refund
        try { book.changeAlightingStop(firstBookingOf(tripId, "Alice"), 4); }  // blocked by Bob 3->4
        catch (BookingException e) { System.out.println("  -> " + e.code() + ": " + e.getMessage()); }
        print(book.cancel(bobId));                                       // frees seat for 3->4
        print(book.changeAlightingStop(firstBookingOf(tripId, "Alice"), 5)); // now succeeds, extra charge

        section("6. Reports");
        System.out.println("  Segment load (bottleneck marked *):");
        for (var s : rep.segmentLoads(tripId))
            System.out.printf("   %s -> %-16s %2d/%d seats %5.1f%% %s%n", s.from(), s.to(), s.occupied(), s.seats(), s.loadPct(), s.bottleneck() ? "*" : "");
        var u = rep.tripUtilization(tripId);
        System.out.printf("  Seat-km utilization: %s / %s = %.2f%%  | revenue %s | yield/seat-km %s | seats used %d/%d%n",
                u.passengerKm(), u.capacityKm(), u.utilizationPct(), u.revenue(), u.revenuePerSeatKm(), u.seatsUsed(), u.seats());
        System.out.print("  Per-seat passengers served: ");
        for (var s : rep.seatUsage(tripId)) System.out.print(s.label() + "=" + s.passengers() + " ");
        System.out.println();
        System.out.println("  Final overlap violations: " + rep.countOverlapViolations(tripId));
    }

    private static void section(String t) { System.out.println("\n== " + t); }

    private static void print(HoldService.Result r) {
        System.out.print("  hold " + r.token().substring(0, 8) + ": ");
        for (var a : r.assignments()) System.out.print(a.passenger() + "->" + a.seat().label() + "(" + a.seat().type() + ") ");
        var f = r.farePerPassenger();
        System.out.printf("| %s km, base %s + dist %s, peak x%s (%s), demand x%s @%s%% load => %s %s each%n",
                f.distanceKm(), f.baseFare(), f.distanceCharge(), f.peakMultiplier(), f.peakRuleName(),
                f.demandMultiplier(), f.loadPct(), f.total(), f.currency());
    }

    private static void print(BookingService.Confirmation c) {
        System.out.print("  confirmed ref " + c.ref().substring(0, 8) + ": ");
        for (var l : c.lines()) System.out.print("#" + l.bookingId() + " " + l.passenger() + " " + l.seatLabel() + " " + l.fare() + "  ");
        System.out.println("| total " + c.total());
    }

    private static void print(BookingService.Adjustment a) {
        System.out.printf("  %s: alight %d->%d, fare %s -> %s, extra charge %s, refund %s%n",
                a.type(), a.oldAlight(), a.newAlight(), a.oldFare(), a.newFare(), a.extraCharge(), a.refund());
    }

    private static long firstTrip() {
        return Db.tx(c -> { try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT MIN(trip_id) FROM trips")) { rs.next(); return rs.getLong(1); } });
    }

    private static long firstBookingOf(long tripId, String name) {
        return Db.tx(c -> { try (PreparedStatement ps = c.prepareStatement(
                "SELECT booking_id FROM bookings WHERE trip_id=? AND passenger_name=? AND status='CONFIRMED' LIMIT 1")) {
            ps.setLong(1, tripId); ps.setString(2, name);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return rs.getLong(1); } } });
    }

    /** Wipes this trip's holds/bookings so the demo is repeatable. */
    private static void reset(long tripId) {
        Db.tx(c -> {
            for (String sql : new String[] {
                "DELETE FROM booking_adjustments WHERE booking_id IN (SELECT booking_id FROM bookings WHERE trip_id=?)",
                "DELETE FROM fare_breakdowns WHERE booking_id IN (SELECT booking_id FROM bookings WHERE trip_id=?)",
                "DELETE FROM bookings WHERE trip_id=?", "DELETE FROM seat_holds WHERE trip_id=?" }) {
                try (PreparedStatement ps = c.prepareStatement(sql)) { ps.setLong(1, tripId); ps.executeUpdate(); }
            }
            return null;
        });
    }
}
