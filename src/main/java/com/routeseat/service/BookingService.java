package com.routeseat.service;

import com.routeseat.BookingException;
import com.routeseat.BookingException.Code;
import com.routeseat.db.*;
import com.routeseat.fare.*;
import com.routeseat.model.*;
import java.math.BigDecimal;
import java.util.*;

/** Phase 2 of checkout (confirm) plus post-booking changes (alighting-stop change, cancellation). */
public final class BookingService {
    public record Line(long bookingId, String passenger, String seatLabel, BigDecimal fare) {}
    public record Confirmation(String ref, List<Line> lines, BigDecimal total) {}
    public record Adjustment(String type, int oldAlight, int newAlight, BigDecimal oldFare, BigDecimal newFare,
                             BigDecimal extraCharge, BigDecimal refund) {}

    private final TripRepository trips = new TripRepository();
    private final BookingRepository bookings = new BookingRepository();
    private final FareCalculator calculator;

    public BookingService() { this(new FareCalculator()); }
    public BookingService(FareCalculator calculator) { this.calculator = calculator; }

    // ------------------------------------------------------------------ confirm
    public Confirmation confirm(String token) {
        Long tripId = Db.tx(c -> bookings.holdTripId(c, token));
        if (tripId == null) throw new BookingException(Code.NOT_FOUND, "Unknown hold token");

        return Db.tx(c -> {
            trips.lockTrip(c, tripId);
            Trip trip = trips.loadTrip(c, tripId);
            PricingData pd = trips.loadPricing(c, trip.routeId());

            List<Hold> holds = bookings.liveHolds(c, token);
            if (holds.isEmpty() || holds.size() < bookings.holdCount(c, token))
                throw new BookingException(Code.HOLD_EXPIRED, "Hold expired, released, or already confirmed");

            String ref = UUID.randomUUID().toString();
            List<Line> lines = new ArrayList<>();
            BigDecimal total = BigDecimal.ZERO;
            for (Hold h : holds) {
                // Re-price with the multipliers frozen at hold time (the quote the customer saw is honoured)
                FareBreakdown fb = calculator.calculate(new FareCalculator.Ctx(pd.config(), pd.peaks(), pd.tiers(),
                        trip.distanceKm(h.board(), h.alight()), trip.boardingTime(h.board()), h.lock().loadPct(), h.lock()));
                long id = bookings.insertBooking(c, ref, tripId, h.seatId(), h.passenger(), h.board(), h.alight(), fb.total());
                bookings.insertBreakdown(c, id, fb);
                lines.add(new Line(id, h.passenger(), trip.seat(h.seatId()).label(), fb.total()));
                total = total.add(fb.total());
            }
            bookings.setHoldStatus(c, token, "ACTIVE", "CONVERTED");
            return new Confirmation(ref, lines, total);
        });
    }

    // ------------------------------------------------------------------ change alighting stop
    /**
     * Shorten: always possible, difference refunded in full (price lock kept).
     * Extend: only if the same seat is free on [oldAlight, newAlight); otherwise SEGMENT_UNAVAILABLE
     * reporting how far the seat could be extended. Extra charge = new fare - old fare under the same price lock.
     */
    public Adjustment changeAlightingStop(long bookingId, int newAlight) {
        Long tripId = Db.tx(c -> bookings.bookingTripId(c, bookingId));
        if (tripId == null) throw new BookingException(Code.NOT_FOUND, "Booking " + bookingId + " not found");

        return Db.tx(c -> {
            trips.lockTrip(c, tripId);
            Booking b = bookings.findBookingForUpdate(c, bookingId);
            if (!"CONFIRMED".equals(b.status())) throw new BookingException(Code.INVALID_STATE, "Booking is " + b.status());
            if (newAlight == b.alight()) throw new BookingException(Code.INVALID_REQUEST, "Alighting stop unchanged");
            Trip trip = trips.loadTrip(c, tripId);
            trip.validateSegment(b.board(), newAlight);

            boolean extending = newAlight > b.alight();
            if (extending && !bookings.seatFree(c, tripId, b.seatId(), b.alight(), newAlight, b.id())) {
                int reach = b.alight();
                while (reach < newAlight && bookings.seatFree(c, tripId, b.seatId(), b.alight(), reach + 1, b.id())) reach++;
                throw new BookingException(Code.SEGMENT_UNAVAILABLE, "Seat " + trip.seat(b.seatId()).label()
                    + " is not free until stop " + newAlight + "; farthest possible extension is stop " + reach);
            }

            PricingData pd = trips.loadPricing(c, trip.routeId());
            FareBreakdown old = bookings.loadBreakdown(c, bookingId);
            FareBreakdown now = calculator.calculate(new FareCalculator.Ctx(pd.config(), pd.peaks(), pd.tiers(),
                    trip.distanceKm(b.board(), newAlight), trip.boardingTime(b.board()), old.loadPct(), old.lock()));

            BigDecimal delta = now.total().subtract(old.total());
            BigDecimal refund = delta.signum() < 0 ? delta.negate() : BigDecimal.ZERO;
            BigDecimal extra = delta.signum() > 0 ? delta : BigDecimal.ZERO;

            bookings.updateBookingAlight(c, bookingId, newAlight, now.total());
            bookings.updateBreakdown(c, bookingId, now);
            bookings.insertAdjustment(c, bookingId, extending ? "EXTEND" : "SHORTEN", b.alight(), newAlight,
                    old.total(), now.total(), refund);
            return new Adjustment(extending ? "EXTEND" : "SHORTEN", b.alight(), newAlight, old.total(), now.total(), extra, refund);
        });
    }

    // ------------------------------------------------------------------ cancel
    /** Cancels one passenger (so a group can be partially cancelled). The seat segment is freed immediately. */
    public Adjustment cancel(long bookingId) {
        Long tripId = Db.tx(c -> bookings.bookingTripId(c, bookingId));
        if (tripId == null) throw new BookingException(Code.NOT_FOUND, "Booking " + bookingId + " not found");

        return Db.tx(c -> {
            trips.lockTrip(c, tripId);
            Booking b = bookings.findBookingForUpdate(c, bookingId);
            if (!"CONFIRMED".equals(b.status())) throw new BookingException(Code.INVALID_STATE, "Booking is " + b.status());
            Trip trip = trips.loadTrip(c, tripId);

            BigDecimal refund = RefundPolicy.refund(b.farePaid(), trip.minutesToDeparture());
            bookings.cancelBooking(c, bookingId);
            bookings.insertAdjustment(c, bookingId, "CANCEL", b.alight(), b.alight(), b.farePaid(), BigDecimal.ZERO, refund);
            return new Adjustment("CANCEL", b.alight(), b.alight(), b.farePaid(), BigDecimal.ZERO, BigDecimal.ZERO, refund);
        });
    }
}
