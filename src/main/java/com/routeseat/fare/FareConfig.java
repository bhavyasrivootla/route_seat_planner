package com.routeseat.fare;
import java.math.BigDecimal;
public record FareConfig(long routeId, BigDecimal baseFare, BigDecimal perKmRate, BigDecimal minFare, String currency) {}
