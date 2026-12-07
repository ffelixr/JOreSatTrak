package jsattrak.awareness.gnss.sbas.analysis;

import jsattrak.awareness.gnss.sbas.SbasAlertLimitProfile;

/**
 * Lightweight protection-level sample for the 24-hour {@code HPL} / {@code VPL} timeline chart.
 */
public record SbasTimelineSample(
        long epochMillis,
        boolean available,
        double hplMeters,
        double vplMeters,
        int validSvCount,
        boolean lpv200Available,
        boolean apvIAvailable,
        boolean stormCoupled) {

    /**
     * Extracts a compact timeline sample from a full {@link SbasProtectionLevelSolution}.
     */
    public static SbasTimelineSample fromSolution(SbasProtectionLevelSolution solution) {
        if (solution == null) {
            return new SbasTimelineSample(0L, false, Double.NaN, Double.NaN, 0, false, false, false);
        }
        return new SbasTimelineSample(
                solution.epochMillis(),
                solution.available(),
                solution.hplMeters(),
                solution.vplMeters(),
                solution.validSvCount(),
                solution.isProfileSatisfied(SbasAlertLimitProfile.LPV_200),
                solution.isProfileSatisfied(SbasAlertLimitProfile.APV_I),
                solution.stormCoupled());
    }
}
