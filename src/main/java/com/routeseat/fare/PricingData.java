package com.routeseat.fare;
import java.util.List;
public record PricingData(FareConfig config, List<PeakWindow> peaks, List<DemandTier> tiers) {}
