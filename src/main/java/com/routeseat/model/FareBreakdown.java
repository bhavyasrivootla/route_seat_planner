package com.routeseat.model;
import java.math.BigDecimal;
public record FareBreakdown(BigDecimal distanceKm, BigDecimal baseFare, BigDecimal distanceCharge,
                            String peakRuleName, BigDecimal peakMultiplier, BigDecimal demandMultiplier,
                            BigDecimal loadPct, BigDecimal subtotal, BigDecimal total, String currency) {
    public PriceLock lock() { return new PriceLock(peakRuleName, peakMultiplier, demandMultiplier, loadPct); }
}
