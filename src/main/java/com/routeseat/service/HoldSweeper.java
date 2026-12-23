package com.routeseat.service;

import com.routeseat.db.BookingRepository;
import com.routeseat.db.Db;
import java.util.concurrent.*;

/** Periodically flips lapsed ACTIVE holds to EXPIRED. Housekeeping/audit only: availability already ignores expired holds. */
public final class HoldSweeper implements AutoCloseable {
    private final BookingRepository bookings = new BookingRepository();
    private final ScheduledExecutorService ses = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "hold-sweeper"); t.setDaemon(true); return t; });

    public HoldSweeper start(long periodSeconds) {
        ses.scheduleAtFixedRate(() -> {
            try {
                int n = Db.tx(c -> bookings.expireHolds(c));
                if (n > 0) System.out.println("[sweeper] expired " + n + " hold(s)");
            } catch (RuntimeException e) {
                System.err.println("[sweeper] " + e.getMessage());
            }
        }, periodSeconds, periodSeconds, TimeUnit.SECONDS);
        return this;
    }

    @Override public void close() { ses.shutdownNow(); }
}
