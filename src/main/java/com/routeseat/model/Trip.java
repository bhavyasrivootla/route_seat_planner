package com.routeseat.model;

import com.routeseat.BookingException;
import com.routeseat.BookingException.Code;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public record Trip(long id, long routeId, long vehicleId, LocalDateTime departure, String status,
                   long minutesToDeparture, List<Stop> stops, List<Seat> seats) {

    public int firstSeq() { return stops.get(0).seq(); }
    public int lastSeq()  { return stops.get(stops.size() - 1).seq(); }

    public Stop stop(int seq) {
        for (Stop s : stops) if (s.seq() == seq) return s;
        throw new BookingException(Code.INVALID_REQUEST, "No stop with seq " + seq);
    }

    public BigDecimal distanceKm(int board, int alight) {
        return stop(alight).km().subtract(stop(board).km());
    }

    public LocalDateTime boardingTime(int board) {
        return departure.plusMinutes(stop(board).offsetMin());
    }

    public Seat seat(long seatId) {
        for (Seat s : seats) if (s.id() == seatId) return s;
        throw new BookingException(Code.NOT_FOUND, "Seat " + seatId + " not on this trip");
    }

    public void validateSegment(int board, int alight) {
        if (board < firstSeq() || alight > lastSeq() || board >= alight)
            throw new BookingException(Code.INVALID_REQUEST,
                "Invalid segment " + board + "->" + alight + " (stops " + firstSeq() + ".." + lastSeq() + ")");
    }

    public void requireBookable() {
        if (!"SCHEDULED".equals(status))
            throw new BookingException(Code.INVALID_STATE, "Trip " + id + " is " + status);
    }
}
