package com.routeseat.service;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Cancellation refund tiers by minutes before departure. Change the constants to change policy. */
public final class RefundPolicy {
    private RefundPolicy() {}

    public static int percentFor(long minutesToDeparture) {
        if (minutesToDeparture >= 60) return 100;
        if (minutesToDeparture >= 15) return 50;
        return 0;
    }

    public static BigDecimal refund(BigDecimal farePaid, long minutesToDeparture) {
        return farePaid.multiply(new BigDecimal(percentFor(minutesToDeparture)))
                .divide(new BigDecimal(100), 2, RoundingMode.HALF_UP);
    }
}
