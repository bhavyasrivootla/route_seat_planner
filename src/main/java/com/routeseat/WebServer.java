package com.routeseat;

import com.routeseat.db.Db;
import com.routeseat.model.PassengerRequest;
import com.routeseat.service.BookingService;
import com.routeseat.service.HoldService;
import com.routeseat.service.ReportingService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.*;
import java.util.concurrent.*;

public class WebServer {

    private record UserInfo(long id, String name, String email, String role) {
    }

    public static void main(String[] args) throws Exception {
        long tripId = firstTrip();
        HttpServer server = HttpServer.create(new InetSocketAddress(8081), 0);

        // 1. Serve the single-page app HTML (login + sidebar dashboard)
        server.createContext("/", exchange -> {
            Path htmlPath = Path.of("src/main/resources/web/index.html");
            byte[] bytes = Files.readAllBytes(htmlPath);
            send(exchange, 200, "text/html; charset=UTF-8", bytes);
        });

        // 2. Register API
        server.createContext("/api/register", exchange -> {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                send(exchange, 405, "text/plain", "Method Not Allowed".getBytes(StandardCharsets.UTF_8));
                return;
            }
            Map<String, String> p = parseQuery(exchange);
            String name = p.getOrDefault("name", "").trim();
            String email = p.getOrDefault("email", "").trim().toLowerCase();
            String pass = p.getOrDefault("password", "");
            if (name.isEmpty() || email.isEmpty() || pass.length() < 4) {
                send(exchange, 400, "application/json",
                        "{\"ok\":false,\"error\":\"Name, email, and password (min 4 chars) are required.\"}"
                                .getBytes(StandardCharsets.UTF_8));
                return;
            }
            try {
                String hash = hashPassword(pass);
                Db.tx(c -> {
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO users(full_name, email, password_hash, role) VALUES (?, ?, ?, 'USER')")) {
                        ps.setString(1, name);
                        ps.setString(2, email);
                        ps.setString(3, hash);
                        ps.executeUpdate();
                    }
                    return null;
                });
                send(exchange, 200, "application/json", "{\"ok\":true}".getBytes(StandardCharsets.UTF_8));
            } catch (Exception e) {
                send(exchange, 409, "application/json",
                        "{\"ok\":false,\"error\":\"Email already registered or database error.\"}"
                                .getBytes(StandardCharsets.UTF_8));
            }
        });

        // 3. Login API (persists session token in MySQL)
        server.createContext("/api/login", exchange -> {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                send(exchange, 405, "text/plain", "Method Not Allowed".getBytes(StandardCharsets.UTF_8));
                return;
            }
            Map<String, String> p = parseQuery(exchange);
            String email = p.getOrDefault("email", "").trim().toLowerCase();
            String pass = p.getOrDefault("password", "");
            String hash = hashPassword(pass);

            UserInfo user = Db.tx(c -> {
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT user_id, full_name, email, role FROM users WHERE email = ? AND password_hash = ?")) {
                    ps.setString(1, email);
                    ps.setString(2, hash);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            return new UserInfo(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4));
                        }
                        return null;
                    }
                }
            });

            if (user == null) {
                send(exchange, 401, "application/json",
                        "{\"ok\":false,\"error\":\"Invalid email or password.\"}".getBytes(StandardCharsets.UTF_8));
                return;
            }
            String token = UUID.randomUUID().toString();
            Db.tx(c -> {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO sessions(token, user_id) VALUES (?, ?)")) {
                    ps.setString(1, token);
                    ps.setLong(2, user.id());
                    ps.executeUpdate();
                }
                return null;
            });
            String json = String.format(
                    "{\"ok\":true,\"token\":\"%s\",\"name\":\"%s\",\"email\":\"%s\",\"role\":\"%s\"}",
                    token, escape(user.name()), escape(user.email()), escape(user.role()));
            send(exchange, 200, "application/json", json.getBytes(StandardCharsets.UTF_8));
        });

        // 4. Current User Check
        server.createContext("/api/me", exchange -> {
            UserInfo user = authUser(exchange);
            if (user == null) {
                send(exchange, 401, "application/json", "{\"ok\":false}".getBytes(StandardCharsets.UTF_8));
                return;
            }
            String json = String.format(
                    "{\"ok\":true,\"name\":\"%s\",\"email\":\"%s\",\"role\":\"%s\"}",
                    escape(user.name()), escape(user.email()), escape(user.role()));
            send(exchange, 200, "application/json", json.getBytes(StandardCharsets.UTF_8));
        });

        // 5. Logout API (deletes session token from MySQL)
        server.createContext("/api/logout", exchange -> {
            String token = extractToken(exchange);
            if (token != null) {
                Db.tx(c -> {
                    try (PreparedStatement ps = c.prepareStatement(
                            "DELETE FROM sessions WHERE token = ?")) {
                        ps.setString(1, token);
                        ps.executeUpdate();
                    }
                    return null;
                });
            }
            send(exchange, 200, "application/json", "{\"ok\":true}".getBytes(StandardCharsets.UTF_8));
        });

        // 6. Seat-Segment Matrix API
        server.createContext("/api/matrix", exchange -> {
            if (authUser(exchange) == null) {
                send(exchange, 401, "application/json",
                        "{\"error\":\"Unauthorized\"}".getBytes(StandardCharsets.UTF_8));
                return;
            }
            try {
                ReportingService rep = new ReportingService();
                int overlaps = rep.countOverlapViolations(tripId);
                String json = buildMatrixJson(tripId, overlaps);
                send(exchange, 200, "application/json", json.getBytes(StandardCharsets.UTF_8));
            } catch (Exception e) {
                e.printStackTrace();
                send(exchange, 500, "application/json",
                        ("{\"error\":\"" + escape(e.getMessage()) + "\"}").getBytes(StandardCharsets.UTF_8));
            }
        });

        // 7. Live Race Mode API (ADMIN ONLY)
        server.createContext("/api/race", exchange -> {
            UserInfo user = authUser(exchange);
            if (user == null) {
                send(exchange, 401, "application/json",
                        "{\"error\":\"Unauthorized\"}".getBytes(StandardCharsets.UTF_8));
                return;
            }
            if (!"ADMIN".equals(user.role())) {
                send(exchange, 403, "application/json",
                        "{\"error\":\"Admin role required\"}".getBytes(StandardCharsets.UTF_8));
                return;
            }
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                send(exchange, 405, "text/plain", "Method Not Allowed".getBytes(StandardCharsets.UTF_8));
                return;
            }
            Map<String, String> p = parseQuery(exchange);
            int buyers = Math.min(100, Math.max(1, Integer.parseInt(p.getOrDefault("buyers", "30"))));
            try {
                Map<String, Integer> outcomes = runRace(tripId, buyers);
                int overlaps = new ReportingService().countOverlapViolations(tripId);
                String json = String.format(
                        "{\"buyers\":%d,\"ok\":%d,\"noSeats\":%d,\"other\":%d,\"overlaps\":%d}",
                        buyers,
                        outcomes.getOrDefault("OK", 0),
                        outcomes.getOrDefault("NO_SEATS", 0),
                        outcomes.getOrDefault("OTHER", 0),
                        overlaps);
                send(exchange, 200, "application/json", json.getBytes(StandardCharsets.UTF_8));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                send(exchange, 500, "application/json",
                        "{\"error\":\"Race interrupted\"}".getBytes(StandardCharsets.UTF_8));
            }
        });

        // 8. Reset Bus API (ADMIN ONLY)
        server.createContext("/api/reset", exchange -> {
            UserInfo user = authUser(exchange);
            if (user == null) {
                send(exchange, 401, "application/json",
                        "{\"error\":\"Unauthorized\"}".getBytes(StandardCharsets.UTF_8));
                return;
            }
            if (!"ADMIN".equals(user.role())) {
                send(exchange, 403, "application/json",
                        "{\"error\":\"Admin role required\"}".getBytes(StandardCharsets.UTF_8));
                return;
            }
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                send(exchange, 405, "text/plain", "Method Not Allowed".getBytes(StandardCharsets.UTF_8));
                return;
            }
            Db.tx(c -> {
                for (String sql : new String[] {
                        "DELETE FROM booking_adjustments WHERE booking_id IN (SELECT booking_id FROM bookings WHERE trip_id=?)",
                        "DELETE FROM fare_breakdowns WHERE booking_id IN (SELECT booking_id FROM bookings WHERE trip_id=?)",
                        "DELETE FROM bookings WHERE trip_id=?",
                        "DELETE FROM seat_holds WHERE trip_id=?"
                }) {
                    try (PreparedStatement ps = c.prepareStatement(sql)) {
                        ps.setLong(1, tripId);
                        ps.executeUpdate();
                    }
                }
                return null;
            });
            send(exchange, 200, "application/json", "{\"ok\":true}".getBytes(StandardCharsets.UTF_8));
        });

        // 9. Book Segment API
        server.createContext("/api/book", exchange -> {
            UserInfo user = authUser(exchange);
            if (user == null) {
                send(exchange, 401, "application/json",
                        "{\"ok\":false,\"error\":\"Unauthorized\"}".getBytes(StandardCharsets.UTF_8));
                return;
            }
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                send(exchange, 405, "text/plain", "Method Not Allowed".getBytes(StandardCharsets.UTF_8));
                return;
            }
            Map<String, String> p = parseQuery(exchange);
            String name = p.getOrDefault("name", user.name()).trim();
            int from = Integer.parseInt(p.getOrDefault("from", "1"));
            int to = Integer.parseInt(p.getOrDefault("to", "5"));
            try {
                HoldService holds = new HoldService();
                BookingService book = new BookingService();
                var res = holds.createHold(tripId, from, to,
                        List.of(new PassengerRequest(name.isEmpty() ? user.name() : name, null)), 60);
                var conf = book.confirm(res.token());
                var line = conf.lines().get(0);
                String json = String.format(
                        "{\"ok\":true,\"passenger\":\"%s\",\"seat\":\"%s\",\"fare\":\"%s\"}",
                        escape(line.passenger()), escape(line.seatLabel()), escape(String.valueOf(line.fare())));
                send(exchange, 200, "application/json", json.getBytes(StandardCharsets.UTF_8));
            } catch (BookingException be) {
                String json = String.format("{\"ok\":false,\"error\":\"%s: %s\"}",
                        escape(be.code().name()), escape(be.getMessage()));
                send(exchange, 409, "application/json", json.getBytes(StandardCharsets.UTF_8));
            } catch (Exception e) {
                String json = String.format("{\"ok\":false,\"error\":\"%s\"}", escape(e.getMessage()));
                send(exchange, 500, "application/json", json.getBytes(StandardCharsets.UTF_8));
            }
        });

        // 10. List All Confirmed Bookings API
        server.createContext("/api/bookings", exchange -> {
            if (authUser(exchange) == null) {
                send(exchange, 401, "application/json",
                        "{\"error\":\"Unauthorized\"}".getBytes(StandardCharsets.UTF_8));
                return;
            }
            String json = Db.tx(c -> {
                StringBuilder sb = new StringBuilder("[");
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT b.booking_id, b.passenger_name, se.label, b.board_seq, b.alight_seq, " +
                                "       s1.name, s2.name, b.fare_amount " +
                                "FROM bookings b " +
                                "JOIN seats se ON se.seat_id = b.seat_id " +
                                "JOIN trips t ON t.trip_id = b.trip_id " +
                                "JOIN stops s1 ON s1.route_id = t.route_id AND s1.seq = b.board_seq " +
                                "JOIN stops s2 ON s2.route_id = t.route_id AND s2.seq = b.alight_seq " +
                                "WHERE b.trip_id = ? AND b.status = 'CONFIRMED' " +
                                "ORDER BY b.booking_id DESC")) {
                    ps.setLong(1, tripId);
                    try (ResultSet rs = ps.executeQuery()) {
                        boolean first = true;
                        while (rs.next()) {
                            if (!first)
                                sb.append(",");
                            first = false;
                            sb.append("{\"id\":").append(rs.getLong(1))
                                    .append(",\"passenger\":\"").append(escape(rs.getString(2))).append("\"")
                                    .append(",\"seat\":\"").append(escape(rs.getString(3))).append("\"")
                                    .append(",\"boardSeq\":").append(rs.getInt(4))
                                    .append(",\"alightSeq\":").append(rs.getInt(5))
                                    .append(",\"from\":\"").append(escape(rs.getString(6))).append("\"")
                                    .append(",\"to\":\"").append(escape(rs.getString(7))).append("\"")
                                    .append(",\"fare\":\"").append(rs.getBigDecimal(8)).append("\"}");
                        }
                    }
                }
                sb.append("]");
                return sb.toString();
            });
            send(exchange, 200, "application/json", json.getBytes(StandardCharsets.UTF_8));
        });

        // 11. Cancel Booking API (POST /api/cancel?id=123)
        server.createContext("/api/cancel", exchange -> {
            if (authUser(exchange) == null) {
                send(exchange, 401, "application/json",
                        "{\"ok\":false,\"error\":\"Unauthorized\"}".getBytes(StandardCharsets.UTF_8));
                return;
            }
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                send(exchange, 405, "text/plain", "Method Not Allowed".getBytes(StandardCharsets.UTF_8));
                return;
            }
            long id = Long.parseLong(parseQuery(exchange).getOrDefault("id", "0"));
            try {
                BookingService book = new BookingService();
                var adj = book.cancel(id);
                String json = String.format(
                        "{\"ok\":true,\"refund\":\"%s\",\"oldFare\":\"%s\"}",
                        escape(String.valueOf(adj.refund())), escape(String.valueOf(adj.oldFare())));
                send(exchange, 200, "application/json", json.getBytes(StandardCharsets.UTF_8));
            } catch (Exception e) {
                send(exchange, 400, "application/json",
                        ("{\"ok\":false,\"error\":\"" + escape(e.getMessage()) + "\"}")
                                .getBytes(StandardCharsets.UTF_8));
            }
        });

        // 12. Shorten/Extend Alighting Stop API (POST /api/shorten?id=123&to=3)
        server.createContext("/api/shorten", exchange -> {
            if (authUser(exchange) == null) {
                send(exchange, 401, "application/json",
                        "{\"ok\":false,\"error\":\"Unauthorized\"}".getBytes(StandardCharsets.UTF_8));
                return;
            }
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                send(exchange, 405, "text/plain", "Method Not Allowed".getBytes(StandardCharsets.UTF_8));
                return;
            }
            Map<String, String> p = parseQuery(exchange);
            long id = Long.parseLong(p.getOrDefault("id", "0"));
            int to = Integer.parseInt(p.getOrDefault("to", "0"));
            try {
                BookingService book = new BookingService();
                var adj = book.changeAlightingStop(id, to);
                String json = String.format(
                        "{\"ok\":true,\"type\":\"%s\",\"newFare\":\"%s\",\"extra\":\"%s\",\"refund\":\"%s\"}",
                        escape(String.valueOf(adj.type())),
                        escape(String.valueOf(adj.newFare())),
                        escape(String.valueOf(adj.extraCharge())),
                        escape(String.valueOf(adj.refund())));
                send(exchange, 200, "application/json", json.getBytes(StandardCharsets.UTF_8));
            } catch (Exception e) {
                send(exchange, 409, "application/json",
                        ("{\"ok\":false,\"error\":\"" + escape(e.getMessage()) + "\"}")
                                .getBytes(StandardCharsets.UTF_8));
            }
        });

        // 13. Analytics & Bottleneck Reports API
        server.createContext("/api/reports", exchange -> {
            if (authUser(exchange) == null) {
                send(exchange, 401, "application/json",
                        "{\"error\":\"Unauthorized\"}".getBytes(StandardCharsets.UTF_8));
                return;
            }
            try {
                ReportingService rep = new ReportingService();
                var segments = rep.segmentLoads(tripId);
                var util = rep.tripUtilization(tripId);
                var seats = rep.seatUsage(tripId);

                StringBuilder sb = new StringBuilder();
                sb.append("{\"utilization\":{")
                        .append("\"passengerKm\":\"").append(util.passengerKm()).append("\",")
                        .append("\"capacityKm\":\"").append(util.capacityKm()).append("\",")
                        .append("\"utilizationPct\":").append(String.format(Locale.US, "%.2f", util.utilizationPct()))
                        .append(",")
                        .append("\"revenue\":\"").append(util.revenue()).append("\",")
                        .append("\"yieldPerSeatKm\":\"").append(util.revenuePerSeatKm()).append("\",")
                        .append("\"seatsUsed\":").append(util.seatsUsed()).append(",")
                        .append("\"seats\":").append(util.seats())
                        .append("},\"segments\":[");

                for (int i = 0; i < segments.size(); i++) {
                    var s = segments.get(i);
                    if (i > 0)
                        sb.append(",");
                    sb.append("{\"from\":\"").append(escape(s.from())).append("\",")
                            .append("\"to\":\"").append(escape(s.to())).append("\",")
                            .append("\"occupied\":").append(s.occupied()).append(",")
                            .append("\"seats\":").append(s.seats()).append(",")
                            .append("\"loadPct\":").append(String.format(Locale.US, "%.1f", s.loadPct())).append(",")
                            .append("\"bottleneck\":").append(s.bottleneck()).append("}");
                }

                sb.append("],\"seatUsage\":[");
                for (int i = 0; i < seats.size(); i++) {
                    var su = seats.get(i);
                    if (i > 0)
                        sb.append(",");
                    sb.append("{\"label\":\"").append(escape(su.label())).append("\",")
                            .append("\"passengers\":").append(su.passengers()).append("}");
                }
                sb.append("]}");

                send(exchange, 200, "application/json", sb.toString().getBytes(StandardCharsets.UTF_8));
            } catch (Exception e) {
                e.printStackTrace();
                send(exchange, 500, "application/json",
                        ("{\"error\":\"" + escape(e.getMessage()) + "\"}").getBytes(StandardCharsets.UTF_8));
            }
        });

        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        System.out.println("Route Seat Planner running at http://localhost:8081 (tripId=" + tripId + ")");
    }

    private static UserInfo authUser(HttpExchange ex) {
        String token = extractToken(ex);
        if (token == null)
            return null;
        return Db.tx(c -> {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT u.user_id, u.full_name, u.email, u.role " +
                            "FROM sessions s JOIN users u ON u.user_id = s.user_id " +
                            "WHERE s.token = ?")) {
                ps.setString(1, token);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        return new UserInfo(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4));
                    }
                    return null;
                }
            }
        });
    }

    private static String extractToken(HttpExchange ex) {
        String h = ex.getRequestHeaders().getFirst("Authorization");
        if (h != null && h.startsWith("Bearer ")) {
            return h.substring(7).trim();
        }
        return null;
    }

    private static String hashPassword(String password) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] bytes = md.digest(("rsp_salt_" + password).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : bytes)
                sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static Map<String, String> parseQuery(HttpExchange ex) {
        Map<String, String> params = new HashMap<>();
        String q = ex.getRequestURI().getQuery();
        if (q != null) {
            for (String pair : q.split("&")) {
                String[] kv = pair.split("=", 2);
                if (kv.length == 2) {
                    params.put(kv[0], URLDecoder.decode(kv[1], StandardCharsets.UTF_8));
                }
            }
        }
        return params;
    }

    private static Map<String, Integer> runRace(long tripId, int buyers) throws InterruptedException {
        ExecutorService pool = Executors.newFixedThreadPool(buyers);
        CountDownLatch ready = new CountDownLatch(buyers);
        CountDownLatch go = new CountDownLatch(1);
        ConcurrentHashMap<String, Integer> counts = new ConcurrentHashMap<>();
        HoldService holds = new HoldService();
        BookingService book = new BookingService();

        for (int i = 0; i < buyers; i++) {
            final int id = i + 1;
            pool.submit(() -> {
                ready.countDown();
                try {
                    go.await();
                    var res = holds.createHold(tripId, 1, 5,
                            List.of(new PassengerRequest("RaceBuyer-" + id, null)), 120);
                    book.confirm(res.token());
                    counts.merge("OK", 1, Integer::sum);
                } catch (BookingException be) {
                    counts.merge(be.code().name(), 1, Integer::sum);
                } catch (Exception e) {
                    counts.merge("OTHER", 1, Integer::sum);
                }
            });
        }
        ready.await();
        go.countDown();
        pool.shutdown();
        pool.awaitTermination(30, TimeUnit.SECONDS);
        return counts;
    }

    private static String buildMatrixJson(long tripId, int overlaps) {
        return Db.tx(c -> {
            StringBuilder sb = new StringBuilder();
            sb.append("{\"tripId\":").append(tripId)
                    .append(",\"overlaps\":").append(overlaps)
                    .append(",\"stops\":[");

            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT s.seq, s.name FROM stops s JOIN trips t ON t.route_id = s.route_id " +
                            "WHERE t.trip_id = ? ORDER BY s.seq")) {
                ps.setLong(1, tripId);
                try (ResultSet rs = ps.executeQuery()) {
                    boolean first = true;
                    while (rs.next()) {
                        if (!first)
                            sb.append(",");
                        first = false;
                        sb.append("{\"seq\":").append(rs.getInt(1))
                                .append(",\"name\":\"").append(escape(rs.getString(2))).append("\"}");
                    }
                }
            }

            sb.append("],\"seats\":[");
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT se.seat_id, se.label, se.seat_type FROM trip_seats ts " +
                            "JOIN seats se ON se.seat_id = ts.seat_id " +
                            "WHERE ts.trip_id = ? ORDER BY se.row_no, se.col_no")) {
                ps.setLong(1, tripId);
                try (ResultSet rs = ps.executeQuery()) {
                    boolean first = true;
                    while (rs.next()) {
                        if (!first)
                            sb.append(",");
                        first = false;
                        sb.append("{\"id\":").append(rs.getLong(1))
                                .append(",\"label\":\"").append(escape(rs.getString(2))).append("\"")
                                .append(",\"type\":\"").append(escape(rs.getString(3))).append("\"}");
                    }
                }
            }

            sb.append("],\"occupied\":[");
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT seat_id, board_seq, alight_seq, passenger_name " +
                            "FROM bookings WHERE trip_id = ? AND status = 'CONFIRMED'")) {
                ps.setLong(1, tripId);
                try (ResultSet rs = ps.executeQuery()) {
                    boolean first = true;
                    while (rs.next()) {
                        if (!first)
                            sb.append(",");
                        first = false;
                        sb.append("{\"seatId\":").append(rs.getLong(1))
                                .append(",\"boardSeq\":").append(rs.getInt(2))
                                .append(",\"alightSeq\":").append(rs.getInt(3))
                                .append(",\"kind\":\"").append(escape(rs.getString(4))).append("\"}");
                    }
                }
            }

            sb.append("]}");
            return sb.toString();
        });
    }

    private static long firstTrip() {
        return Db.tx(c -> {
            try (Statement s = c.createStatement();
                    ResultSet rs = s.executeQuery("SELECT MIN(trip_id) FROM trips")) {
                rs.next();
                return rs.getLong(1);
            }
        });
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static void send(HttpExchange ex, int status, String contentType, byte[] body) throws IOException {
        ex.getResponseHeaders().set("Content-Type", contentType);
        ex.sendResponseHeaders(status, body.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(body);
        }
    }
}