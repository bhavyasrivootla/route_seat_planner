package com.routeseat.service;

import com.routeseat.BookingException;
import com.routeseat.BookingException.Code;
import com.routeseat.alloc.SeatAllocator;
import com.routeseat.alloc.SegmentMath;
import com.routeseat.db.*;
import com.routeseat.fare.*;
import com.routeseat.model.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.*;

/** Phase 1 of checkout: pick seats, quote a price, and reserve both for a short TTL. */
public final class HoldService {
    public record Assignment(String passenger, Seat seat) {}
    public record Result(String token, List<Assignment> assignments, FareBreakdown farePerPassenger,
                         BigDecimal total, LocalDateTime expiresAt) {}

    private final TripRepository trips = new TripRepository();
    private final BookingRepository bookings = new BookingRepository();
    private final SeatAllocator allocator = new SeatAllocator();
    private final FareCalculator calculator;

    public HoldService() { this(new FareCalculator()); }
    public HoldService(FareCalculator calculator) { this.calculator = calculator; }

    public Result createHold(long tripId, int board, int alight, List<PassengerRequest> pax, int ttlSeconds) {
        return Db.tx(c -> {
            trips.lockTrip(c, tripId);                       // serialise writers for this trip
            Trip trip = trips.loadTrip(c, tripId);
            trip.requireBookable();
            trip.validateSegment(board, alight);

            List<Occupied> occ = trips.loadOccupancy(c, tripId);   // bookings + unexpired holds, read under lock
            List<Seat> seats = allocator.allocate(trip.seats(), occ, board, alight, trip.firstSeq(), trip.lastSeq(), pax);

            PricingData pd = trips.loadPricing(c, trip.routeId());
            BigDecimal loadPct = new BigDecimal(SegmentMath.maxLoad(occ, board, alight) * 100)
                    .divide(new BigDecimal(trip.seats().size()), 2, RoundingMode.HALF_UP);
            FareBreakdown fare = calculator.calculate(new FareCalculator.Ctx(pd.config(), pd.peaks(), pd.tiers(),
                    trip.distanceKm(board, alight), trip.boardingTime(board), loadPct, null));

            LocalDateTime expires = bookings.dbNowPlus(c, ttlSeconds);
            String token = UUID.randomUUID().toString();
            List<Assignment> out = new ArrayList<>();
            for (int i = 0; i < pax.size(); i++) {
                bookings.insertHold(c, token, tripId, seats.get(i).id(), pax.get(i).name(), board, alight,
                        fare.lock(), fare.total(), expires);
                out.add(new Assignment(pax.get(i).name(), seats.get(i)));
            }
            return new Result(token, out, fare, fare.total().multiply(new BigDecimal(pax.size())), expires);
        });
    }

    public void release(String token) {
        Db.tx(c -> bookings.setHoldStatus(c, token, "ACTIVE", "RELEASED"));
    }
}
