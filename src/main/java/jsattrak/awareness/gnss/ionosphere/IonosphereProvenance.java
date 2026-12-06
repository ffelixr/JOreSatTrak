package jsattrak.awareness.gnss.ionosphere;

/**
 * Immutable structured source-attribution record describing every upstream feed, derived
 * baseline, epoch interpolation mode, and orbit/station input feeding Layer 4 views.
 */
public record IonosphereProvenance(
        String mapSourceLabel,
        String mapEpochMode,
        String anomalyBaselineLabel,
        String spaceWeatherSourceLabel,
        String dcbSourceLabel,
        String stationRotiSourceLabel,
        String polarRotiSourceLabel,
        String observerSkySourceLabel,
        boolean trainingScenario,
        boolean cached) {

    public IonosphereProvenance {
        mapSourceLabel = nonBlankOr(mapSourceLabel, "None");
        mapEpochMode = nonBlankOr(mapEpochMode, "Offline");
        anomalyBaselineLabel = nonBlankOr(anomalyBaselineLabel, "None");
        spaceWeatherSourceLabel = nonBlankOr(spaceWeatherSourceLabel, "None");
        dcbSourceLabel = nonBlankOr(dcbSourceLabel, "None");
        stationRotiSourceLabel = nonBlankOr(stationRotiSourceLabel, "None");
        polarRotiSourceLabel = nonBlankOr(polarRotiSourceLabel, "None");
        observerSkySourceLabel = nonBlankOr(observerSkySourceLabel, "None");
    }

    public static IonosphereProvenance offline() {
        return new IonosphereProvenance(
                "Offline (no map loaded)",
                "Offline",
                "None",
                "Offline",
                "None",
                "None",
                "None",
                "None",
                false,
                false);
    }

    /**
     * Single-line scannable summary for the Ionosphere tab Active Sources strip.
     */
    public String compactSummary() {
        StringBuilder sb = new StringBuilder();
        if (trainingScenario) {
            sb.append("[TRAINING] ");
        } else if (cached) {
            sb.append("[Cached] ");
        }
        sb.append("Map: ").append(mapSourceLabel).append(" (").append(mapEpochMode).append(')');
        sb.append(" | \u0394TEC: ").append(anomalyBaselineLabel);
        sb.append(" | SW: ").append(spaceWeatherSourceLabel);
        sb.append(" | DCB: ").append(dcbSourceLabel);
        sb.append(" | ROTI: ").append(stationRotiSourceLabel);
        if (!"None".equals(polarRotiSourceLabel)) {
            sb.append(" / ").append(polarRotiSourceLabel);
        }
        return sb.toString();
    }

    /**
     * Concise overlay legend line for 2D, 2D Polar, and 3D map views.
     */
    public String mapLegendLine(IonosphereMapMetric metric, IonosphereBand band) {
        IonosphereMapMetric m = metric != null ? metric : IonosphereMapMetric.VTEC_TECU;
        IonosphereBand b = band != null ? band : IonosphereBand.L1_E1;

        String prefix = trainingScenario ? "TRAINING | " : (cached ? "Cached | " : "");
        return switch (m) {
            case VTEC_TECU -> prefix + mapSourceLabel + " (" + mapEpochMode + ")";
            case SINGLE_FREQ_DELAY_M -> prefix + b.getShortLabel() + " Delay \u2022 " + mapSourceLabel + " (" + mapEpochMode + ")";
            case TEC_ANOMALY_TECU -> prefix + mapSourceLabel + " \u2022 " + anomalyBaselineLabel + " (" + mapEpochMode + ")";
            case VTEC_RMS_TECU -> prefix + "RMS \u2022 " + mapSourceLabel + " (" + mapEpochMode + ")";
            case IGS_ROTI_MAP -> (trainingScenario ? "TRAINING | " : "") + polarRotiSourceLabel + " (MLAT/MLT\u2192Geo)";
        };
    }

    private static String nonBlankOr(String value, String fallback) {
        return (value != null && !value.isBlank()) ? value.trim() : fallback;
    }
}
