package jsattrak.awareness.gnss.sbas;

/**
 * Immutable structured source-attribution record describing every upstream GEO TLE feed,
 * operator status/notice feed, integrity engine mode, correction/IGP input, observer sky
 * source, ionosphere storm coupling, and CRC verification count driving Layer 5 views.
 */
public record SbasProvenance(
        String geoOrbitSourceLabel,
        String operatorStatusSourceLabel,
        String integrityEngineLabel,
        String correctionsSourceLabel,
        String observerSkySourceLabel,
        String ionosphereCouplingLabel,
        long activeEpochMillis,
        boolean cached,
        boolean trainingScenario,
        int crcValidFrames,
        int crcRejectedFrames) {

    public SbasProvenance {
        geoOrbitSourceLabel = nonBlankOr(geoOrbitSourceLabel, "Bundled Seed TLE");
        operatorStatusSourceLabel = nonBlankOr(operatorStatusSourceLabel, "Offline Seed");
        integrityEngineLabel = nonBlankOr(integrityEngineLabel, "Nominal SDD");
        correctionsSourceLabel = nonBlankOr(correctionsSourceLabel, "None");
        observerSkySourceLabel = nonBlankOr(observerSkySourceLabel, "None");
        ionosphereCouplingLabel = nonBlankOr(ionosphereCouplingLabel, "None");
        crcValidFrames = Math.max(0, crcValidFrames);
        crcRejectedFrames = Math.max(0, crcRejectedFrames);
    }

    public static SbasProvenance offline() {
        return new SbasProvenance(
                "Bundled Seed TLE",
                "Offline Seed",
                "Nominal SDD",
                "None",
                "Layer 2 Sky",
                "None",
                0L,
                false,
                false,
                0,
                0);
    }

    /**
     * Single-line scannable summary for the SBAS tab Active Sources provenance strip.
     */
    public String compactSummary() {
        StringBuilder sb = new StringBuilder();
        if (trainingScenario) {
            sb.append("[TRAINING] ");
        } else if (cached) {
            sb.append("[Cached] ");
        }
        sb.append("Engine: ").append(integrityEngineLabel);
        sb.append(" | GEO: ").append(geoOrbitSourceLabel);
        sb.append(" | Status: ").append(operatorStatusSourceLabel);
        sb.append(" | Corr: ").append(correctionsSourceLabel);
        if (crcValidFrames > 0 || crcRejectedFrames > 0) {
            sb.append(" (CRC ok: ").append(crcValidFrames);
            if (crcRejectedFrames > 0) {
                sb.append(", rej: ").append(crcRejectedFrames);
            }
            sb.append(')');
        }
        sb.append(" | Sky: ").append(observerSkySourceLabel);
        if (!"None".equalsIgnoreCase(ionosphereCouplingLabel)) {
            sb.append(" | Iono: ").append(ionosphereCouplingLabel);
        }
        return sb.toString();
    }

    /**
     * Concise overlay legend line for 2D, 2D Polar, and 3D map views.
     */
    public String mapBadgeSummary() {
        StringBuilder sb = new StringBuilder();
        if (trainingScenario) {
            sb.append("TRAINING | ");
        } else if (cached) {
            sb.append("Cached | ");
        }
        sb.append(integrityEngineLabel);
        sb.append(" \u2022 GEO: ").append(geoOrbitSourceLabel);
        sb.append(" \u2022 Status: ").append(operatorStatusSourceLabel);
        if (!"None".equalsIgnoreCase(correctionsSourceLabel)) {
            sb.append(" \u2022 Corr: ").append(correctionsSourceLabel);
        }
        if (crcValidFrames > 0 || crcRejectedFrames > 0) {
            sb.append(" \u2022 CRC ").append(crcValidFrames);
            if (crcRejectedFrames > 0) {
                sb.append('/').append(crcRejectedFrames).append(" rej");
            }
        }
        if (!"None".equalsIgnoreCase(ionosphereCouplingLabel)) {
            sb.append(" \u2022 ").append(ionosphereCouplingLabel);
        }
        return sb.toString();
    }

    private static String nonBlankOr(String value, String fallback) {
        return (value != null && !value.isBlank()) ? value.trim() : fallback;
    }
}
