package com.routeseat.db;

import com.routeseat.BookingException;
import com.routeseat.BookingException.Code;
import com.routeseat.fare.*;
import com.routeseat.model.*;
import java.sql.*;
import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.util.*;

public final class TripRepository {

    /**
     * Concurrency gate: locks every (trip, seat) anchor row in seat_id order. Whoever holds these
     * locks is the only writer of that trip's holds/bookings, so overlap checks that follow are race-free.
     * Fixed lock order => no deadlocks between writers; READ COMMITTED => row locks only (no gap locks).
     */
    public void lockTrip(Connection c, long tripId) throws SQLException {
        int n = 0;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT seat_id FROM trip_seats WHERE trip_id=? ORDER BY seat_id FOR UPDATE")) {
            ps.setLong(1, tripId);
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) n++; }
        }
        if (n == 0) throw new BookingException(Code.NOT_FOUND, "Trip " + tripId + " not found");
    }

    public Trip loadTrip(Connection c, long tripId) throws SQLException {
        long route, vehicle, mins; LocalDateTime dep; String status;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT route_id, vehicle_id, departure_at, status, TIMESTAMPDIFF(MINUTE, NOW(3), departure_at) mins " +
                "FROM trips WHERE trip_id=?")) {
            ps.setLong(1, tripId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new BookingException(Code.NOT_FOUND, "Trip " + tripId + " not found");
                route = rs.getLong(1); vehicle = rs.getLong(2);
                dep = rs.getObject(3, LocalDateTime.class); status = rs.getString(4); mins = rs.getLong(5);
            }
        }
        List<Stop> stops = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT stop_id, seq, name, km_from_start, minutes_from_start FROM stops WHERE route_id=? ORDER BY seq")) {
            ps.setLong(1, route);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) stops.add(new Stop(rs.getLong(1), rs.getInt(2), rs.getString(3), rs.getBigDecimal(4), rs.getInt(5)));
            }
        }
        List<Seat> seats = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT s.seat_id, s.label, s.row_no, s.col_no, s.seat_type FROM seats s " +
                "JOIN trip_seats ts ON ts.seat_id = s.seat_id WHERE ts.trip_id=? ORDER BY s.row_no, s.col_no")) {
            ps.setLong(1, tripId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) seats.add(new Seat(rs.getLong(1), rs.getString(2), rs.getInt(3), rs.getInt(4), SeatType.valueOf(rs.getString(5))));
            }
        }
        return new Trip(tripId, route, vehicle, dep, status, mins, stops, seats);
    }

    /** Confirmed bookings + unexpired ACTIVE holds. Expired holds are ignored here, so no sweeper is needed for correctness. */
    public List<Occupied> loadOccupancy(Connection c, long tripId) throws SQLException {
        List<Occupied> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT seat_id, board_seq, alight_seq FROM bookings WHERE trip_id=? AND status='CONFIRMED' " +
                "UNION ALL " +
                "SELECT seat_id, board_seq, alight_seq FROM seat_holds WHERE trip_id=? AND status='ACTIVE' AND expires_at > NOW(3)")) {
            ps.setLong(1, tripId); ps.setLong(2, tripId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(new Occupied(rs.getLong(1), rs.getInt(2), rs.getInt(3)));
            }
        }
        return out;
    }

    public PricingData loadPricing(Connection c, long routeId) throws SQLException {
        FareConfig cfg;
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT base_fare, per_km_rate, min_fare, currency FROM fare_configs WHERE route_id=?")) {
            ps.setLong(1, routeId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new BookingException(Code.INVALID_STATE, "No fare config for route " + routeId);
                cfg = new FareConfig(routeId, rs.getBigDecimal(1), rs.getBigDecimal(2), rs.getBigDecimal(3), rs.getString(4));
            }
        }
        List<PeakWindow> peaks = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name, start_time, end_time, days, multiplier FROM peak_rules WHERE route_id=?")) {
            ps.setLong(1, routeId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Set<DayOfWeek> days = EnumSet.noneOf(DayOfWeek.class);
                    for (String tok : rs.getString(4).split(","))
                        for (DayOfWeek d : DayOfWeek.values()) if (d.name().startsWith(tok.trim())) days.add(d);
                    peaks.add(new PeakWindow(rs.getString(1), rs.getTime(2).toLocalTime(), rs.getTime(3).toLocalTime(), days, rs.getBigDecimal(5)));
                }
            }
        }
        List<DemandTier> tiers = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT min_load_pct, multiplier FROM demand_rules WHERE route_id=? ORDER BY min_load_pct")) {
            ps.setLong(1, routeId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) tiers.add(new DemandTier(rs.getBigDecimal(1), rs.getBigDecimal(2)));
            }
        }
        return new PricingData(cfg, peaks, tiers);
    }
}
