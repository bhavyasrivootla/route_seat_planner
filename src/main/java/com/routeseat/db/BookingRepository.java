package com.routeseat.db;

import com.routeseat.model.*;
import java.math.BigDecimal;
import java.sql.*;
import java.time.LocalDateTime;
import java.util.*;

public final class BookingRepository {

    /** DB clock + ttl, so expiry never depends on JVM clock skew. */
    public LocalDateTime dbNowPlus(Connection c, int seconds) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT DATE_ADD(NOW(3), INTERVAL ? SECOND)")) {
            ps.setInt(1, seconds);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return rs.getObject(1, LocalDateTime.class); }
        }
    }

    // ------------------------------------------------------------ holds
    public void insertHold(Connection c, String token, long tripId, long seatId, String passenger, int board, int alight,
                           PriceLock lock, BigDecimal quotedTotal, LocalDateTime expires) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO seat_holds (hold_token, trip_id, seat_id, passenger_name, board_seq, alight_seq, " +
                "peak_rule_name, peak_multiplier, demand_multiplier, load_pct, quoted_total, expires_at) " +
                "VALUES (?,?,?,?,?,?,?,?,?,?,?,?)")) {
            ps.setString(1, token); ps.setLong(2, tripId); ps.setLong(3, seatId); ps.setString(4, passenger);
            ps.setInt(5, board); ps.setInt(6, alight); ps.setString(7, lock.peakRuleName());
            ps.setBigDecimal(8, lock.peakMultiplier()); ps.setBigDecimal(9, lock.demandMultiplier());
            ps.setBigDecimal(10, lock.loadPct()); ps.setBigDecimal(11, quotedTotal); ps.setObject(12, expires);
            ps.executeUpdate();
        }
    }

    public Long holdTripId(Connection c, String token) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT trip_id FROM seat_holds WHERE hold_token=? LIMIT 1")) {
            ps.setString(1, token);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getLong(1) : null; }
        }
    }

    public int holdCount(Connection c, String token) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM seat_holds WHERE hold_token=?")) {
            ps.setString(1, token);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return rs.getInt(1); }
        }
    }

    /** ACTIVE and unexpired holds for a token, row-locked. */
    public List<Hold> liveHolds(Connection c, String token) throws SQLException {
        List<Hold> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT hold_id, trip_id, seat_id, passenger_name, board_seq, alight_seq, peak_rule_name, peak_multiplier, " +
                "demand_multiplier, load_pct, quoted_total, expires_at FROM seat_holds " +
                "WHERE hold_token=? AND status='ACTIVE' AND expires_at > NOW(3) ORDER BY hold_id FOR UPDATE")) {
            ps.setString(1, token);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(new Hold(rs.getLong(1), token, rs.getLong(2), rs.getLong(3), rs.getString(4),
                    rs.getInt(5), rs.getInt(6),
                    new PriceLock(rs.getString(7), rs.getBigDecimal(8), rs.getBigDecimal(9), rs.getBigDecimal(10)),
                    rs.getBigDecimal(11), rs.getObject(12, LocalDateTime.class)));
            }
        }
        return out;
    }

    public int setHoldStatus(Connection c, String token, String from, String to) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE seat_holds SET status=? WHERE hold_token=? AND status=?")) {
            ps.setString(1, to); ps.setString(2, token); ps.setString(3, from);
            return ps.executeUpdate();
        }
    }

    /** Housekeeping only; availability queries already ignore expired holds. */
    public int expireHolds(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE seat_holds SET status='EXPIRED' WHERE status='ACTIVE' AND expires_at <= NOW(3)")) {
            return ps.executeUpdate();
        }
    }

    // ------------------------------------------------------------ bookings
    public long insertBooking(Connection c, String ref, long tripId, long seatId, String passenger,
                              int board, int alight, BigDecimal fare) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO bookings (booking_ref, trip_id, seat_id, passenger_name, board_seq, alight_seq, fare_paid) " +
                "VALUES (?,?,?,?,?,?,?)", Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, ref); ps.setLong(2, tripId); ps.setLong(3, seatId); ps.setString(4, passenger);
            ps.setInt(5, board); ps.setInt(6, alight); ps.setBigDecimal(7, fare);
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) { rs.next(); return rs.getLong(1); }
        }
    }

    public Long bookingTripId(Connection c, long bookingId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT trip_id FROM bookings WHERE booking_id=?")) {
            ps.setLong(1, bookingId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getLong(1) : null; }
        }
    }

    public Booking findBookingForUpdate(Connection c, long bookingId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT booking_ref, trip_id, seat_id, passenger_name, board_seq, alight_seq, status, fare_paid " +
                "FROM bookings WHERE booking_id=? FOR UPDATE")) {
            ps.setLong(1, bookingId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                return new Booking(bookingId, rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getString(4),
                    rs.getInt(5), rs.getInt(6), rs.getString(7), rs.getBigDecimal(8));
            }
        }
    }

    public void updateBookingAlight(Connection c, long bookingId, int newAlight, BigDecimal fare) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE bookings SET alight_seq=?, fare_paid=? WHERE booking_id=?")) {
            ps.setInt(1, newAlight); ps.setBigDecimal(2, fare); ps.setLong(3, bookingId);
            ps.executeUpdate();
        }
    }

    public void cancelBooking(Connection c, long bookingId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE bookings SET status='CANCELLED' WHERE booking_id=?")) {
            ps.setLong(1, bookingId);
            ps.executeUpdate();
        }
    }

    /** True if no other confirmed booking or live hold overlaps [from, to) on this seat. */
    public boolean seatFree(Connection c, long tripId, long seatId, int from, int to, long excludeBookingId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT (SELECT COUNT(*) FROM bookings WHERE trip_id=? AND seat_id=? AND status='CONFIRMED' " +
                "         AND booking_id<>? AND board_seq<? AND alight_seq>?) + " +
                "       (SELECT COUNT(*) FROM seat_holds WHERE trip_id=? AND seat_id=? AND status='ACTIVE' " +
                "         AND expires_at > NOW(3) AND board_seq<? AND alight_seq>?)")) {
            ps.setLong(1, tripId); ps.setLong(2, seatId); ps.setLong(3, excludeBookingId); ps.setInt(4, to); ps.setInt(5, from);
            ps.setLong(6, tripId); ps.setLong(7, seatId); ps.setInt(8, to); ps.setInt(9, from);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return rs.getInt(1) == 0; }
        }
    }

    // ------------------------------------------------------------ fare snapshots & history
    public void insertBreakdown(Connection c, long bookingId, FareBreakdown f) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO fare_breakdowns (booking_id, distance_km, base_fare, distance_charge, peak_rule_name, " +
                "peak_multiplier, demand_multiplier, load_pct, subtotal, total, currency) VALUES (?,?,?,?,?,?,?,?,?,?,?)")) {
            ps.setLong(1, bookingId); bind(ps, 2, f); ps.executeUpdate();
        }
    }

    public void updateBreakdown(Connection c, long bookingId, FareBreakdown f) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE fare_breakdowns SET distance_km=?, base_fare=?, distance_charge=?, peak_rule_name=?, " +
                "peak_multiplier=?, demand_multiplier=?, load_pct=?, subtotal=?, total=?, currency=?, computed_at=NOW(3) " +
                "WHERE booking_id=?")) {
            bind(ps, 1, f); ps.setLong(11, bookingId); ps.executeUpdate();
        }
    }

    private static void bind(PreparedStatement ps, int i, FareBreakdown f) throws SQLException {
        ps.setBigDecimal(i, f.distanceKm()); ps.setBigDecimal(i + 1, f.baseFare()); ps.setBigDecimal(i + 2, f.distanceCharge());
        ps.setString(i + 3, f.peakRuleName()); ps.setBigDecimal(i + 4, f.peakMultiplier());
        ps.setBigDecimal(i + 5, f.demandMultiplier()); ps.setBigDecimal(i + 6, f.loadPct());
        ps.setBigDecimal(i + 7, f.subtotal()); ps.setBigDecimal(i + 8, f.total()); ps.setString(i + 9, f.currency());
    }

    public FareBreakdown loadBreakdown(Connection c, long bookingId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT distance_km, base_fare, distance_charge, peak_rule_name, peak_multiplier, demand_multiplier, " +
                "load_pct, subtotal, total, currency FROM fare_breakdowns WHERE booking_id=?")) {
            ps.setLong(1, bookingId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return new FareBreakdown(rs.getBigDecimal(1), rs.getBigDecimal(2), rs.getBigDecimal(3), rs.getString(4),
                    rs.getBigDecimal(5), rs.getBigDecimal(6), rs.getBigDecimal(7), rs.getBigDecimal(8), rs.getBigDecimal(9), rs.getString(10));
            }
        }
    }

    public void insertAdjustment(Connection c, long bookingId, String type, int oldAlight, int newAlight,
                                 BigDecimal oldFare, BigDecimal newFare, BigDecimal refund) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO booking_adjustments (booking_id, type, old_alight, new_alight, old_fare, new_fare, fare_delta, refund_amount) " +
                "VALUES (?,?,?,?,?,?,?,?)")) {
            ps.setLong(1, bookingId); ps.setString(2, type); ps.setInt(3, oldAlight); ps.setInt(4, newAlight);
            ps.setBigDecimal(5, oldFare); ps.setBigDecimal(6, newFare); ps.setBigDecimal(7, newFare.subtract(oldFare));
            ps.setBigDecimal(8, refund); ps.executeUpdate();
        }
    }
}
