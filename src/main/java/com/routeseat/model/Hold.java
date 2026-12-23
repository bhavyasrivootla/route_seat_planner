package com.routeseat.model;
import java.math.BigDecimal;
import java.time.LocalDateTime;
public record Hold(long id, String token, long tripId, long seatId, String passenger, int board, int alight,
                   PriceLock lock, BigDecimal quotedTotal, LocalDateTime expiresAt) {}
