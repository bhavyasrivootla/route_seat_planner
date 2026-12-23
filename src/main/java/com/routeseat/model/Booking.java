package com.routeseat.model;
import java.math.BigDecimal;
public record Booking(long id, String ref, long tripId, long seatId, String passenger, int board, int alight,
                      String status, BigDecimal farePaid) {}
