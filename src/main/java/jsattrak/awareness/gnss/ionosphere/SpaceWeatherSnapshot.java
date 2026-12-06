package jsattrak.awareness.gnss.ionosphere;

import java.util.List;

/**
 * Immutable geomagnetic and solar space-weather snapshot covering Kp, NOAA G-scale,
 * Kyoto Dst, and F10.7 solar flux.
 */
public record SpaceWeatherSnapshot(
        long fetchedAtMillis,
        double latestKp,
        int noaaGScale,
        double latestDstNt,
        double latestF107Sfu,
        List<SpaceWeatherPoint> kpSeries,
        List<SpaceWeatherPoint> dstSeries,
        DisturbanceLevel globalLevel,
        String sourceSummary,
        String kpSourceLabel,
        String dstSourceLabel,
        String f107SourceLabel) {

    /**
     * Global geomagnetic disturbance level derived from Kp / Dst.
     */
    public enum DisturbanceLevel {
        QUIET("Quiet"),
        UNSETTLED("Unsettled"),
        ACTIVE("Active"),
        MODERATE_STORM("Moderate Storm"),
        STRONG_STORM("Strong Storm"),
        SEVERE_STORM("Severe Storm");

        private final String displayName;

        DisturbanceLevel(String displayName) {
            this.displayName = displayName;
        }

        public String getDisplayName() {
            return displayName;
        }
    }

    /**
     * Combined ionospheric disturbance tier per Spec §6.3 (Kp, |ΔTEC|, ROTI).
     */
    public enum ConditionSeverity {
        QUIET("Quiet"),
        MODERATE("Moderate"),
        DISTURBED("Disturbed"),
        SEVERE("Severe");

        private final String displayName;

        ConditionSeverity(String displayName) {
            this.displayName = displayName;
        }

        public String getDisplayName() {
            return displayName;
        }
    }

    public SpaceWeatherSnapshot {
        kpSeries = kpSeries != null ? List.copyOf(kpSeries) : List.of();
        dstSeries = dstSeries != null ? List.copyOf(dstSeries) : List.of();
        globalLevel = globalLevel != null ? globalLevel : classifyDisturbance(latestKp, latestDstNt);
        sourceSummary = sourceSummary != null ? sourceSummary : "";
        kpSourceLabel = kpSourceLabel != null ? kpSourceLabel : sourceSummary;
        dstSourceLabel = dstSourceLabel != null ? dstSourceLabel : sourceSummary;
        f107SourceLabel = f107SourceLabel != null ? f107SourceLabel : sourceSummary;
    }

    public SpaceWeatherSnapshot(
            long fetchedAtMillis,
            double latestKp,
            int noaaGScale,
            double latestDstNt,
            double latestF107Sfu,
            List<SpaceWeatherPoint> kpSeries,
            List<SpaceWeatherPoint> dstSeries,
            DisturbanceLevel globalLevel,
            String sourceSummary) {
        this(fetchedAtMillis, latestKp, noaaGScale, latestDstNt, latestF107Sfu,
                kpSeries, dstSeries, globalLevel, sourceSummary,
                sourceSummary, sourceSummary, sourceSummary);
    }

    /**
     * Maps planetary Kp index to the official NOAA Geomagnetic Storm G-scale (0..5).
     */
    public static int noaaGScaleFromKp(double kp) {
        if (!Double.isFinite(kp) || kp < 5.0) {
            return 0;
        }
        if (kp < 6.0) {
            return 1;
        }
        if (kp < 7.0) {
            return 2;
        }
        if (kp < 8.0) {
            return 3;
        }
        if (kp < 9.0) {
            return 4;
        }
        return 5;
    }

    public static DisturbanceLevel classifyDisturbance(double kp, double dstNt) {
        boolean hasKp = Double.isFinite(kp);
        boolean hasDst = Double.isFinite(dstNt);
        if ((hasKp && kp >= 7.0) || (hasDst && dstNt <= -200.0)) {
            return DisturbanceLevel.SEVERE_STORM;
        }
        if ((hasKp && kp >= 6.0) || (hasDst && dstNt <= -100.0)) {
            return DisturbanceLevel.STRONG_STORM;
        }
        if ((hasKp && kp >= 5.0) || (hasDst && dstNt <= -50.0)) {
            return DisturbanceLevel.MODERATE_STORM;
        }
        if (hasKp && kp >= 4.0) {
            return DisturbanceLevel.ACTIVE;
        }
        if (hasKp && kp >= 3.0) {
            return DisturbanceLevel.UNSETTLED;
        }
        return DisturbanceLevel.QUIET;
    }

    /**
     * Classifies combined ionospheric condition severity per Spec §6.3 thresholds.
     */
    public static ConditionSeverity classifyConditionSeverity(double kp, double absDeltaTec, double roti) {
        boolean severeKp = Double.isFinite(kp) && kp >= 7.0;
        boolean severeTec = Double.isFinite(absDeltaTec) && absDeltaTec >= 35.0;
        boolean severeRoti = Double.isFinite(roti) && roti >= 1.00;
        if (severeKp || severeTec || severeRoti) {
            return ConditionSeverity.SEVERE;
        }

        boolean disturbedKp = Double.isFinite(kp) && kp >= 5.0;
        boolean disturbedTec = Double.isFinite(absDeltaTec) && absDeltaTec >= 20.0;
        boolean disturbedRoti = Double.isFinite(roti) && roti >= 0.50;
        if (disturbedKp || disturbedTec || disturbedRoti) {
            return ConditionSeverity.DISTURBED;
        }

        boolean moderateKp = Double.isFinite(kp) && kp >= 4.0;
        boolean moderateTec = Double.isFinite(absDeltaTec) && absDeltaTec >= 10.0;
        boolean moderateRoti = Double.isFinite(roti) && roti >= 0.25;
        if (moderateKp || moderateTec || moderateRoti) {
            return ConditionSeverity.MODERATE;
        }
        return ConditionSeverity.QUIET;
    }
}
