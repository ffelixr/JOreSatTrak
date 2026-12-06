package jsattrak.awareness.gnss.ionosphere;

import java.util.Objects;

/**
 * Result of sampling an {@link IonosphereDataset} at a target UTC epoch, carrying the
 * effective spatial grid alongside exact/interpolated/clamped epoch metadata and baseline labels.
 */
public record SampledIonosphereGrid(
        IonosphereGridEpoch grid,
        long requestedEpochMillis,
        long effectiveEpochMillis,
        boolean exactEpoch,
        boolean interpolated,
        boolean clamped,
        String sourceLabel,
        String anomalyBaselineLabel) {

    public SampledIonosphereGrid {
        Objects.requireNonNull(grid, "grid");
        sourceLabel = sourceLabel != null ? sourceLabel : "";
        anomalyBaselineLabel = anomalyBaselineLabel != null ? anomalyBaselineLabel : "";
    }

    public IonosphereGridEpoch getGrid() {
        return grid;
    }

    public boolean isExactEpoch() {
        return exactEpoch;
    }

    public boolean isInterpolated() {
        return interpolated;
    }

    public boolean isClamped() {
        return clamped;
    }

    public String epochModeLabel() {
        if (clamped) {
            return "Clamped";
        }
        if (interpolated) {
            return "Interpolated";
        }
        return "Exact";
    }

    public double interpolateVtec(double latDeg, double lonDeg) {
        return grid.interpolateVtec(latDeg, lonDeg);
    }

    public double interpolateAnomaly(double latDeg, double lonDeg) {
        return grid.interpolateAnomaly(latDeg, lonDeg);
    }

    public double interpolateRms(double latDeg, double lonDeg) {
        return grid.interpolateRms(latDeg, lonDeg);
    }

    public double interpolateMetric(IonosphereMapMetric metric, IonosphereBand band, double latDeg, double lonDeg) {
        if (metric == null) {
            return Double.NaN;
        }
        return switch (metric) {
            case VTEC_TECU -> grid.interpolateVtec(latDeg, lonDeg);
            case SINGLE_FREQ_DELAY_M -> {
                double vtec = grid.interpolateVtec(latDeg, lonDeg);
                IonosphereBand effectiveBand = band != null ? band : IonosphereBand.L1_E1;
                yield effectiveBand.delayMetersForTecu(vtec);
            }
            case TEC_ANOMALY_TECU -> grid.interpolateAnomaly(latDeg, lonDeg);
            case VTEC_RMS_TECU -> grid.interpolateRms(latDeg, lonDeg);
            case IGS_ROTI_MAP -> Double.NaN;
        };
    }
}
