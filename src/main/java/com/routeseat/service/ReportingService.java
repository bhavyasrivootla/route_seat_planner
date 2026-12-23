package com.routeseat.service;

import com.routeseat.db.Db;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.*;
import java.util.*;

/** All analytics are SQL over bookings/stops, so they work on live data without replaying the allocator. */
public final class ReportingService {

    public record SegmentLoad(int fromSeq, String from, String to, BigDecimal km, int occupied, int seats,
                              double loadPct, boolean bottleneck) {}
    public record TripUtilization(int seats, int bookings, int seatsUsed, BigDecimal passengerKm, BigDecimal capacityKm,
                                  double utilizationPct, BigDecimal revenue, BigDecimal revenuePerSeatKm) {}
    public record SeatUsage(String label, int passengers, BigDecimal km, double pctOfRoute) {}
    public record RouteSegmentAvg(int fromSeq, String from, String to, int trips, double avgOccupied) {}

    private static final String SEGMENT_SQL =
        "SELECT s1.seq, s1.name, s2.name, (s2.km_from_start - s1.km_from_start) AS seg_km, " +
        "       COUNT(b.booking_id) AS occupied, ts.cnt AS seat_count " +
        "FROM trips t " +
        "JOIN stops s1 ON s1.route_id = t.route_id " +
        "JOIN stops s2 ON s2.route_id = t.route_id AND s2.seq = s1.seq + 1 " +
        "JOIN (SELECT trip_id, COUNT(*) cnt FROM trip_seats GROUP BY trip_id) ts ON ts.trip_id = t.trip_id " +
        "LEFT JOIN bookings b ON b.trip_id = t.trip_id AND b.status = 'CONFIRMED' " +
        "                    AND b.board_seq <= s1.seq AND b.alight_seq > s1.seq " +
        "WHERE t.trip_id = ? " +
        "GROUP BY s1.seq, s1.name, s2.name, s1.km_from_start, s2.km_from_start, ts.cnt " +
        "ORDER BY s1.seq";

    /** Per-segment seat load for one trip; the busiest segment(s) are flagged as the bottleneck. */
    public List<SegmentLoad> segmentLoads(long tripId) {
        return Db.tx(c -> {
            List<SegmentLoad> raw = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(SEGMENT_SQL)) {
                ps.setLong(1, tripId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        int occ = rs.getInt(5), seats = rs.getInt(6);
                        raw.add(new SegmentLoad(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getBigDecimal(4),
                                occ, seats, seats == 0 ? 0 : occ * 100.0 / seats, false));
                    }
                }
            }
            int max = raw.stream().mapToInt(SegmentLoad::occupied).max().orElse(0);
            List<SegmentLoad> out = new ArrayList<>();
            for (SegmentLoad s : raw)
                out.add(new SegmentLoad(s.fromSeq(), s.from(), s.to(), s.km(), s.occupied(), s.seats(), s.loadPct(), max > 0 && s.occupied() == max));
            return out;
        });
    }

    /** Seat-km sold / seat-km offered, plus revenue yield per seat-km. */
    public TripUtilization tripUtilization(long tripId) {
        return Db.tx(c -> {
            int seats; BigDecimal routeKm;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT (SELECT COUNT(*) FROM trip_seats WHERE trip_id=t.trip_id), " +
                    "(SELECT MAX(km_from_start) - MIN(km_from_start) FROM stops WHERE route_id=t.route_id) FROM trips t WHERE t.trip_id=?")) {
                ps.setLong(1, tripId);
                try (ResultSet rs = ps.executeQuery()) { rs.next(); seats = rs.getInt(1); routeKm = rs.getBigDecimal(2); }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT COUNT(*), COALESCE(SUM(sb.km_from_start - sa.km_from_start),0), COALESCE(SUM(b.fare_paid),0), COUNT(DISTINCT b.seat_id) " +
                    "FROM bookings b JOIN trips t ON t.trip_id = b.trip_id " +
                    "JOIN stops sa ON sa.route_id = t.route_id AND sa.seq = b.board_seq " +
                    "JOIN stops sb ON sb.route_id = t.route_id AND sb.seq = b.alight_seq " +
                    "WHERE b.trip_id = ? AND b.status = 'CONFIRMED'")) {
                ps.setLong(1, tripId);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    BigDecimal pkm = rs.getBigDecimal(2), rev = rs.getBigDecimal(3);
                    BigDecimal cap = routeKm.multiply(new BigDecimal(seats));
                    double util = cap.signum() == 0 ? 0 : pkm.multiply(new BigDecimal(100)).divide(cap, 2, RoundingMode.HALF_UP).doubleValue();
                    BigDecimal yield = pkm.signum() == 0 ? BigDecimal.ZERO : rev.divide(pkm, 2, RoundingMode.HALF_UP);
                    return new TripUtilization(seats, rs.getInt(1), rs.getInt(4), pkm, cap, util, rev, yield);
                }
            }
        });
    }

    /** Per-seat reuse: passengers served and km sold on each physical seat. */
    public List<SeatUsage> seatUsage(long tripId) {
        return Db.tx(c -> {
            List<SeatUsage> out = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT se.label, COUNT(b.booking_id), COALESCE(SUM(sb.km_from_start - sa.km_from_start),0), " +
                    "       (SELECT MAX(km_from_start) - MIN(km_from_start) FROM stops WHERE route_id = t.route_id) " +
                    "FROM trip_seats ts JOIN seats se ON se.seat_id = ts.seat_id JOIN trips t ON t.trip_id = ts.trip_id " +
                    "LEFT JOIN bookings b ON b.trip_id = ts.trip_id AND b.seat_id = ts.seat_id AND b.status = 'CONFIRMED' " +
                    "LEFT JOIN stops sa ON sa.route_id = t.route_id AND sa.seq = b.board_seq " +
                    "LEFT JOIN stops sb ON sb.route_id = t.route_id AND sb.seq = b.alight_seq " +
                    "WHERE ts.trip_id = ? GROUP BY ts.seat_id, se.label, se.row_no, se.col_no, t.route_id ORDER BY se.row_no, se.col_no")) {
                ps.setLong(1, tripId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        BigDecimal km = rs.getBigDecimal(3), route = rs.getBigDecimal(4);
                        out.add(new SeatUsage(rs.getString(1), rs.getInt(2), km,
                                route.signum() == 0 ? 0 : km.doubleValue() * 100 / route.doubleValue()));
                    }
                }
            }
            return out;
        });
    }

    /** Historical bottlenecks: average occupied seats per segment across all trips of a route. */
    public List<RouteSegmentAvg> routeBottlenecks(long routeId) {
        return Db.tx(c -> {
            List<RouteSegmentAvg> out = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT s1.seq, s1.name, s2.name, COUNT(DISTINCT t.trip_id), " +
                    "       COUNT(b.booking_id) / COUNT(DISTINCT t.trip_id) AS avg_occ " +
                    "FROM trips t " +
                    "JOIN stops s1 ON s1.route_id = t.route_id " +
                    "JOIN stops s2 ON s2.route_id = t.route_id AND s2.seq = s1.seq + 1 " +
                    "LEFT JOIN bookings b ON b.trip_id = t.trip_id AND b.status = 'CONFIRMED' " +
                    "                    AND b.board_seq <= s1.seq AND b.alight_seq > s1.seq " +
                    "WHERE t.route_id = ? GROUP BY s1.seq, s1.name, s2.name ORDER BY avg_occ DESC, s1.seq")) {
                ps.setLong(1, routeId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) out.add(new RouteSegmentAvg(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getDouble(5)));
                }
            }
            return out;
        });
    }

    /** Integrity audit: number of confirmed booking pairs that share a seat on overlapping segments (must be 0). */
    public int countOverlapViolations(long tripId) {
        return Db.tx(c -> {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT COUNT(*) FROM bookings a JOIN bookings b " +
                    "ON a.trip_id = b.trip_id AND a.seat_id = b.seat_id AND a.booking_id < b.booking_id " +
                    "AND a.status = 'CONFIRMED' AND b.status = 'CONFIRMED' " +
                    "AND a.board_seq < b.alight_seq AND b.board_seq < a.alight_seq WHERE a.trip_id = ?")) {
                ps.setLong(1, tripId);
                try (ResultSet rs = ps.executeQuery()) { rs.next(); return rs.getInt(1); }
            }
        });
    }
}
