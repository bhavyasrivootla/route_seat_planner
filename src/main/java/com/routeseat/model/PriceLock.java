package com.routeseat.model;
import java.math.BigDecimal;
/** Multipliers frozen at quote time so confirmation and later changes are priced consistently. */
public record PriceLock(String peakRuleName, BigDecimal peakMultiplier, BigDecimal demandMultiplier, BigDecimal loadPct) {}
