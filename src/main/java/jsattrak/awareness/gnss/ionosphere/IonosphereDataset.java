package jsattrak.awareness.gnss.ionosphere;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Immutable multi-epoch ionospheric TEC dataset with IONEX sun-fixed corotating temporal
 * interpolation and differential code bias metadata.
 */
public final class IonosphereDataset {

    public static final double DEFAULT_EARTH_RADIUS_KM = 6371.0;
    public static final long EXACT_EPOCH_TOLERANCE_MS = 1000L;
    public static final long MAX_INTERPOLATION_GAP_MS = 4L * 3600_000L;
    private static final double SOLAR_ROTATION_DEG_PER_HOUR = 15.0;

    private final List<IonosphereGridEpoch> epochs;
    private final IonosphereProductType productType;
    private final String sourceName;
    private final String resolvedUri;
    private final long fetchedAtMillis;
    private final double shellHeightKm;
    private final double earthRadiusKm;
    private final String anomalyBaselineLabel;
    private final List<SatelliteDcbEntry> satelliteDcbs;
    private final List<ReceiverDcbEntry> receiverDcbs;
    private final boolean trainingScenario;

    public IonosphereDataset(
            List<IonosphereGridEpoch> epochs,
            IonosphereProductType productType,
            String sourceName,
            String resolvedUri,
            long fetchedAtMillis,
            double shellHeightKm,
            double earthRadiusKm,
            String anomalyBaselineLabel,
            List<SatelliteDcbEntry> satelliteDcbs,
            List<ReceiverDcbEntry> receiverDcbs,
            boolean trainingScenario) {
        Objects.requireNonNull(epochs, "epochs");
        List<IonosphereGridEpoch> sorted = new ArrayList<>();
        for (IonosphereGridEpoch epoch : epochs) {
            if (epoch != null) {
                sorted.add(epoch);
            }
        }
        if (sorted.isEmpty()) {
            throw new IllegalArgumentException("IonosphereDataset requires at least one epoch");
        }
        sorted.sort(Comparator.comparingLong(IonosphereGridEpoch::getEpochMillis));
        this.epochs = List.copyOf(sorted);
        this.productType = Objects.requireNonNull(productType, "productType");
        this.sourceName = sourceName != null ? sourceName : productType.getDisplayName();
        this.resolvedUri = resolvedUri != null ? resolvedUri : "";
        this.fetchedAtMillis = fetchedAtMillis;
        this.shellHeightKm = (Double.isFinite(shellHeightKm) && shellHeightKm > 0.0)
                ? shellHeightKm : IonosphereGridEpoch.DEFAULT_SHELL_HEIGHT_KM;
        this.earthRadiusKm = (Double.isFinite(earthRadiusKm) && earthRadiusKm > 0.0)
                ? earthRadiusKm : DEFAULT_EARTH_RADIUS_KM;
        this.anomalyBaselineLabel = anomalyBaselineLabel != null ? anomalyBaselineLabel : "";
        this.satelliteDcbs = satelliteDcbs != null ? List.copyOf(satelliteDcbs) : List.of();
        this.receiverDcbs = receiverDcbs != null ? List.copyOf(receiverDcbs) : List.of();
        this.trainingScenario = trainingScenario;
    }

    public List<IonosphereGridEpoch> getEpochs() {
        return epochs;
    }

    public int getEpochCount() {
        return epochs.size();
    }

    public long getFirstEpochMillis() {
        return epochs.get(0).getEpochMillis();
    }

    public long getLastEpochMillis() {
        return epochs.get(epochs.size() - 1).getEpochMillis();
    }

    public IonosphereProductType getProductType() {
        return productType;
    }

    public String getSourceName() {
        return sourceName;
    }

    public String getResolvedUri() {
        return resolvedUri;
    }

    public long getFetchedAtMillis() {
        return fetchedAtMillis;
    }

    public double getShellHeightKm() {
        return shellHeightKm;
    }

    public double getEarthRadiusKm() {
        return earthRadiusKm;
    }

    public String getAnomalyBaselineLabel() {
        return anomalyBaselineLabel;
    }

    public List<SatelliteDcbEntry> getSatelliteDcbs() {
        return satelliteDcbs;
    }

    public List<ReceiverDcbEntry> getReceiverDcbs() {
        return receiverDcbs;
    }

    public boolean isTrainingScenario() {
        return trainingScenario;
    }

    /**
     * Samples the dataset at {@code epochMillis} using IONEX sun-fixed corotating temporal
     * interpolation within {@code <= 4 hours}, or clamps to the nearest epoch outside bounds
     * or across larger gaps.
     */
    public SampledIonosphereGrid sampleAt(long epochMillis) {
        IonosphereGridEpoch closest = epochs.get(0);
        long closestDiff = Math.abs(closest.getEpochMillis() - epochMillis);
        for (int i = 1; i < epochs.size(); i++) {
            IonosphereGridEpoch candidate = epochs.get(i);
            long diff = Math.abs(candidate.getEpochMillis() - epochMillis);
            if (diff < closestDiff) {
                closest = candidate;
                closestDiff = diff;
            }
        }
        if (closestDiff <= EXACT_EPOCH_TOLERANCE_MS) {
            return new SampledIonosphereGrid(
                    closest, epochMillis, closest.getEpochMillis(),
                    true, false, false, sourceName, anomalyBaselineLabel);
        }

        IonosphereGridEpoch first = epochs.get(0);
        if (epochMillis < first.getEpochMillis()) {
            return new SampledIonosphereGrid(
                    first, epochMillis, first.getEpochMillis(),
                    false, false, true, sourceName, anomalyBaselineLabel);
        }
        IonosphereGridEpoch last = epochs.get(epochs.size() - 1);
        if (epochMillis > last.getEpochMillis()) {
            return new SampledIonosphereGrid(
                    last, epochMillis, last.getEpochMillis(),
                    false, false, true, sourceName, anomalyBaselineLabel);
        }

        for (int i = 0; i < epochs.size() - 1; i++) {
            IonosphereGridEpoch e0 = epochs.get(i);
            IonosphereGridEpoch e1 = epochs.get(i + 1);
            long t0 = e0.getEpochMillis();
            long t1 = e1.getEpochMillis();
            if (epochMillis >= t0 && epochMillis <= t1) {
                long gap = t1 - t0;
                if (gap <= 0L || gap > MAX_INTERPOLATION_GAP_MS) {
                    IonosphereGridEpoch nearest = (epochMillis - t0 <= t1 - epochMillis) ? e0 : e1;
                    return new SampledIonosphereGrid(
                            nearest, epochMillis, nearest.getEpochMillis(),
                            false, false, true, sourceName, anomalyBaselineLabel);
                }
                IonosphereGridEpoch interp = interpolateSunFixed(e0, e1, epochMillis);
                return new SampledIonosphereGrid(
                        interp, epochMillis, epochMillis,
                        false, true, false, sourceName, anomalyBaselineLabel);
            }
        }

        return new SampledIonosphereGrid(
                closest, epochMillis, closest.getEpochMillis(),
                false, false, true, sourceName, anomalyBaselineLabel);
    }

    private static IonosphereGridEpoch interpolateSunFixed(
            IonosphereGridEpoch e0, IonosphereGridEpoch e1, long targetEpochMillis) {
        long t0 = e0.getEpochMillis();
        long t1 = e1.getEpochMillis();
        double w = (double) (targetEpochMillis - t0) / (double) (t1 - t0);
        double shift0Deg = ((targetEpochMillis - t0) / 3_600_000.0) * SOLAR_ROTATION_DEG_PER_HOUR;
        double shift1Deg = ((targetEpochMillis - t1) / 3_600_000.0) * SOLAR_ROTATION_DEG_PER_HOUR;

        int nLat = e0.getLatCount();
        int nLon = e0.getLonCount();
        double latStart = e0.getLatStartDeg();
        double dlat = e0.getDlatDeg();
        double lonStart = e0.getLonStartDeg();
        double dlon = e0.getDlonDeg();

        float[][] vtec = new float[nLat][nLon];
        boolean hasRms = e0.hasRmsGrid() && e1.hasRmsGrid();
        boolean hasAnomaly = e0.hasAnomalyGrid() && e1.hasAnomalyGrid();
        float[][] rms = hasRms ? new float[nLat][nLon] : null;
        float[][] anomaly = hasAnomaly ? new float[nLat][nLon] : null;

        for (int i = 0; i < nLat; i++) {
            double lat = latStart + i * dlat;
            for (int j = 0; j < nLon; j++) {
                double lon = lonStart + j * dlon;
                double lon0 = normalizeLonDeg(lon + shift0Deg);
                double lon1 = normalizeLonDeg(lon + shift1Deg);

                double v0 = e0.interpolateVtec(lat, lon0);
                double v1 = e1.interpolateVtec(lat, lon1);
                vtec[i][j] = blendFinite(v0, v1, w);

                if (hasRms) {
                    double r0 = e0.interpolateRms(lat, lon0);
                    double r1 = e1.interpolateRms(lat, lon1);
                    rms[i][j] = blendFinite(r0, r1, w);
                }
                if (hasAnomaly) {
                    double a0 = e0.interpolateAnomaly(lat, lon0);
                    double a1 = e1.interpolateAnomaly(lat, lon1);
                    anomaly[i][j] = blendFinite(a0, a1, w);
                }
            }
        }

        return new IonosphereGridEpoch(
                targetEpochMillis,
                e0.getLatStartDeg(),
                e0.getLatEndDeg(),
                e0.getDlatDeg(),
                e0.getLonStartDeg(),
                e0.getLonEndDeg(),
                e0.getDlonDeg(),
                e0.getShellHeightKm(),
                vtec,
                rms,
                anomaly);
    }

    private static float blendFinite(double v0, double v1, double w) {
        if (Double.isFinite(v0) && Double.isFinite(v1)) {
            return (float) ((1.0 - w) * v0 + w * v1);
        }
        return Float.NaN;
    }

    static double normalizeLonDeg(double lonDeg) {
        return (((lonDeg + 180.0) % 360.0) + 360.0) % 360.0 - 180.0;
    }
}
