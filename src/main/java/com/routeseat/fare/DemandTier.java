package com.routeseat.fare;
import java.math.BigDecimal;
public record DemandTier(BigDecimal minLoadPct, BigDecimal multiplier) {}
