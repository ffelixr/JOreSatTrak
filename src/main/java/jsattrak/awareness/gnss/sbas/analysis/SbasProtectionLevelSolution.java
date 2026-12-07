package jsattrak.awareness.gnss.sbas.analysis;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import jsattrak.awareness.gnss.geometry.GnssObserverPosition;
import jsattrak.awareness.gnss.sbas.SbasAlertLimitProfile;
import jsattrak.awareness.gnss.sbas.SbasIntegrityMode;
import jsattrak.awareness.gnss.sbas.SbasSystem;

/**
 * Immutable instantaneous RTCA DO-229 fault-free (H0) protection level solution ({@code HPL}/{@code VPL}),
 * alert limit evaluations, and per-satellite variance breakdown.
 */
public record SbasProtectionLevelSolution(
        long epochMillis,
        GnssObserverPosition observer,
        SbasSystem system,
        SbasAlertLimitProfile profile,
        SbasIntegrityMode mode,
        boolean available,
        String unavailableReason,
        double hplMeters,
        double vplMeters,
        double lpv200HplMeters,
        double lpv200VplMeters,
        int validSvCount,
        int totalSvCount,
        boolean stormCoupled,
        String coverageTier,
        Map<SbasAlertLimitProfile, Boolean> perProfilePass,
        List<SbasSatelliteVarianceEntry> satelliteEntries) {

    public SbasProtectionLevelSolution {
        profile = profile != null ? profile : SbasAlertLimitProfile.LPV_200;
        mode = mode != null ? mode : SbasIntegrityMode.NOMINAL_SDD;
        unavailableReason = unavailableReason != null ? unavailableReason : "";
        coverageTier = coverageTier != null ? coverageTier : "";

        EnumMap<SbasAlertLimitProfile, Boolean> passCopy = new EnumMap<>(SbasAlertLimitProfile.class);
        for (SbasAlertLimitProfile p : SbasAlertLimitProfile.values()) {
            boolean pass = available && perProfilePass != null && Boolean.TRUE.equals(perProfilePass.get(p));
            passCopy.put(p, pass);
        }
        perProfilePass = Collections.unmodifiableMap(passCopy);
        satelliteEntries = satelliteEntries != null ? List.copyOf(satelliteEntries) : List.of();
    }

    /**
     * Convenience constructor deriving {@code lpv200HplMeters} and {@code lpv200VplMeters}
     * from the active profile's multipliers when available.
     */
    public SbasProtectionLevelSolution(
            long epochMillis,
            GnssObserverPosition observer,
            SbasSystem system,
            SbasAlertLimitProfile profile,
            SbasIntegrityMode mode,
            boolean available,
            String unavailableReason,
            double hplMeters,
            double vplMeters,
            int validSvCount,
            int totalSvCount,
            boolean stormCoupled,
            String coverageTier,
            Map<SbasAlertLimitProfile, Boolean> perProfilePass,
            List<SbasSatelliteVarianceEntry> satelliteEntries) {
        this(
                epochMillis,
                observer,
                system,
                profile,
                mode,
                available,
                unavailableReason,
                hplMeters,
                vplMeters,
                deriveLpv200Hpl(available, profile, hplMeters),
                deriveLpv200Vpl(available, profile, vplMeters),
                validSvCount,
                totalSvCount,
                stormCoupled,
                coverageTier,
                perProfilePass,
                satelliteEntries);
    }

    private static double deriveLpv200Hpl(boolean available, SbasAlertLimitProfile profile, double hplMeters) {
        if (!available || !Double.isFinite(hplMeters)) {
            return Double.NaN;
        }
        SbasAlertLimitProfile effective = profile != null ? profile : SbasAlertLimitProfile.LPV_200;
        if (Double.compare(effective.kh(), SbasAlertLimitProfile.LPV_200.kh()) == 0) {
            return hplMeters;
        }
        return hplMeters * (SbasAlertLimitProfile.LPV_200.kh() / effective.kh());
    }

    private static double deriveLpv200Vpl(boolean available, SbasAlertLimitProfile profile, double vplMeters) {
        if (!available || !Double.isFinite(vplMeters)) {
            return Double.NaN;
        }
        SbasAlertLimitProfile effective = profile != null ? profile : SbasAlertLimitProfile.LPV_200;
        if (Double.isNaN(effective.kv())) {
            return Double.NaN;
        }
        return vplMeters * (SbasAlertLimitProfile.LPV_200.kv() / effective.kv());
    }

    /**
     * Returns {@code true} when this solution is available and satisfies the active {@link #profile()}.
     */
    public boolean isAlertProfileSatisfied() {
        return isProfileSatisfied(profile);
    }

    /**
     * Returns {@code true} when this solution is available and satisfies {@code target}.
     */
    public boolean isProfileSatisfied(SbasAlertLimitProfile target) {
        return target != null && available && Boolean.TRUE.equals(perProfilePass.get(target));
    }

    /**
     * Constructs an unavailable protection-level solution with {@code NaN} protection levels
     * and all alert limit profiles marked {@code false}.
     */
    public static SbasProtectionLevelSolution unavailable(
            long epochMillis,
            GnssObserverPosition observer,
            SbasSystem system,
            SbasAlertLimitProfile profile,
            SbasIntegrityMode mode,
            String reason,
            int validSvCount,
            int totalSvCount,
            boolean stormCoupled,
            String coverageTier,
            List<SbasSatelliteVarianceEntry> satelliteEntries) {
        return new SbasProtectionLevelSolution(
                epochMillis,
                observer,
                system,
                profile,
                mode,
                false,
                reason,
                Double.NaN,
                Double.NaN,
                Double.NaN,
                Double.NaN,
                validSvCount,
                totalSvCount,
                stormCoupled,
                coverageTier,
                Map.of(),
                satelliteEntries);
    }
}
