package com.routeseat.fare;

import com.routeseat.model.FareBreakdown;
import com.routeseat.model.PriceLock;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Rule pipeline: base -> distance -> peak(time-of-day) -> demand(load) -> total with floor.
 * Add/replace rules by passing your own list. When ctx.locked() is set, peak/demand rules reuse the
 * frozen multipliers instead of re-evaluating (used at hold confirmation and for fare differences).
 */
public final class FareCalculator {

    public record Ctx(FareConfig config, List<PeakWindow> peaks, List<DemandTier> tiers,
                      BigDecimal distanceKm, LocalDateTime boardingTime, BigDecimal loadPct, PriceLock locked) {}

    public static final class Draft {
        public BigDecimal base = BigDecimal.ZERO, distance = BigDecimal.ZERO,
                subtotal = BigDecimal.ZERO, total = BigDecimal.ZERO;
        public BigDecimal peakMult = BigDecimal.ONE, demandMult = BigDecimal.ONE;
        public String peakName = "NONE";
    }

    @FunctionalInterface
    public interface FareRule { void apply(Ctx ctx, Draft d); }

    private final List<FareRule> rules;

    public FareCalculator() {
        this(List.of(new BaseFareRule(), new DistanceFareRule(), new PeakTimeRule(), new DemandRule(), new TotalWithFloorRule()));
    }

    public FareCalculator(List<FareRule> rules) { this.rules = List.copyOf(rules); }

    public FareBreakdown calculate(Ctx ctx) {
        Draft d = new Draft();
        for (FareRule r : rules) r.apply(ctx, d);
        return new FareBreakdown(ctx.distanceKm(), d.base, d.distance, d.peakName, d.peakMult, d.demandMult,
                ctx.loadPct(), d.subtotal, d.total, ctx.config().currency());
    }

    // ------------------------------------------------------------------ rules

    public static final class BaseFareRule implements FareRule {
        public void apply(Ctx ctx, Draft d) { d.base = ctx.config().baseFare(); d.subtotal = d.base; }
    }

    public static final class DistanceFareRule implements FareRule {
        public void apply(Ctx ctx, Draft d) {
            d.distance = ctx.distanceKm().multiply(ctx.config().perKmRate()).setScale(2, RoundingMode.HALF_UP);
            d.subtotal = d.base.add(d.distance);
        }
    }

    /** Peak window is matched on the boarding time at the passenger's own stop. */
    public static final class PeakTimeRule implements FareRule {
        public void apply(Ctx ctx, Draft d) {
            if (ctx.locked() != null) {
                d.peakMult = ctx.locked().peakMultiplier();
                d.peakName = ctx.locked().peakRuleName();
                return;
            }
            PeakWindow best = null;
            for (PeakWindow w : ctx.peaks()) {
                boolean day = w.days().contains(ctx.boardingTime().getDayOfWeek());
                boolean time = !ctx.boardingTime().toLocalTime().isBefore(w.start())
                            && ctx.boardingTime().toLocalTime().isBefore(w.end());
                if (day && time && (best == null || w.multiplier().compareTo(best.multiplier()) > 0)) best = w;
            }
            if (best != null) { d.peakMult = best.multiplier(); d.peakName = best.name(); }
        }
    }

    /** Uses the load of the busiest segment inside the requested range at quote time. */
    public static final class DemandRule implements FareRule {
        public void apply(Ctx ctx, Draft d) {
            if (ctx.locked() != null) { d.demandMult = ctx.locked().demandMultiplier(); return; }
            DemandTier best = null;
            for (DemandTier t : ctx.tiers()) {
                if (ctx.loadPct().compareTo(t.minLoadPct()) >= 0
                        && (best == null || t.minLoadPct().compareTo(best.minLoadPct()) > 0)) best = t;
            }
            if (best != null) d.demandMult = best.multiplier();
        }
    }

    public static final class TotalWithFloorRule implements FareRule {
        public void apply(Ctx ctx, Draft d) {
            BigDecimal raw = d.subtotal.multiply(d.peakMult).multiply(d.demandMult).setScale(2, RoundingMode.HALF_UP);
            d.total = raw.max(ctx.config().minFare());
        }
    }
}
