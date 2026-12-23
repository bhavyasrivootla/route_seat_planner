package com.routeseat.db;

import java.sql.*;

/** Minimal JDBC helper. Use a pool (e.g. HikariCP) in production; DriverManager keeps the demo dependency-free. */
public final class Db {
    private Db() {}

    @FunctionalInterface
    public interface SqlWork<R> { R run(Connection c) throws SQLException; }

    private static String env(String k, String d) { String v = System.getenv(k); return v == null ? d : v; }

    public static Connection open() throws SQLException {
        return DriverManager.getConnection(
            env("RSP_DB_URL", "jdbc:mysql://localhost:3306/route_seat_planner?serverTimezone=UTC&useSSL=false&allowPublicKeyRetrieval=true"),
            env("RSP_DB_USER", "root"), env("RSP_DB_PASS", ""));
    }

    /**
     * Runs work in one READ COMMITTED transaction (commit on success, rollback on any failure).
     * Deadlock (1213) / lock-wait timeout (1205) are retried up to 3 times; domain exceptions pass through.
     */
    public static <R> R tx(SqlWork<R> work) {
        int attempt = 0;
        while (true) {
            attempt++;
            try (Connection c = open()) {
                c.setAutoCommit(false);
                c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
                try {
                    R r = work.run(c);
                    c.commit();
                    return r;
                } catch (SQLException | RuntimeException e) {
                    try { c.rollback(); } catch (SQLException ignored) { }
                    throw e;
                }
            } catch (SQLException e) {
                if (attempt < 3 && (e.getErrorCode() == 1213 || e.getErrorCode() == 1205)) {
                    try { Thread.sleep(50L * attempt); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                    continue;
                }
                throw new RuntimeException("Database error: " + e.getMessage(), e);
            }
        }
    }
}
