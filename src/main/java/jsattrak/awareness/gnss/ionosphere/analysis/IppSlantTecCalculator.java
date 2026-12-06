package jsattrak.awareness.gnss.ionosphere.analysis;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import jsattrak.awareness.gnss.geometry.GnssObserverPosition;
import jsattrak.awareness.gnss.geometry.SatelliteSkyPoint;
import jsattrak.awareness.gnss.ionosphere.IonosphereBand;
import jsattrak.awareness.gnss.ionosphere.IonosphereDataset;
import jsattrak.awareness.gnss.ionosphere.IonosphereGridEpoch;
import jsattrak.awareness.gnss.ionosphere.SampledIonosphereGrid;

/**
 * Pure Modified Single-Layer Model (MSLM) Ionospheric Pierce Point (IPP), obliquity mapping
 * factor {@code M(el)}, slant TEC, and multi-band first-order range delay calculator.
 */
public final class IppSlantTecCalculator {

    public static final double DEFAULT_EARTH_RADIUS_KM = 6371.0;
    public static final double DEFAULT_SHELL_HEIGHT_KM = 450.0;
    private static final double SERIES_REFERENCE_MASK_DEG = 15.0;
    private static final DateTimeFormatter UTC_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);

    private IppSlantTecCalculator() {
    }

    /**
     * MSLM slant-to-vertical mapping factor {@code M(el) = 1 / cos(z')} using {@code R_E = 6371.0 km}.
     */
    public static double mappingFactor(double elevationDeg, double shellHeightKm) {
        return mappingFactor(elevationDeg, shellHeightKm, DEFAULT_EARTH_RADIUS_KM);
    }

    /**
     * MSLM slant-to-vertical mapping factor {@code M(el) = 1 / cos(z')}.
     */
    public static double mappingFactor(double elevationDeg, double shellHeightKm, double earthRadiusKm) {
        if (!Double.isFinite(elevationDeg)) {
            return Double.NaN;
        }
        double zPrime = offNadirAngleRad(elevationDeg, shellHeightKm, earthRadiusKm);
        return 1.0 / Math.max(1e-6, Math.cos(zPrime));
    }

    /**
     * Computes thin-shell IPP geodetic coordinates {@code [latDeg, lonDeg]} using {@code R_E = 6371.0 km}.
     */
    public static double[] computeIppLatLon(
            double observerLatDeg,
            double observerLonDeg,
            double azimuthDeg,
            double elevationDeg,
            double shellHeightKm) {
        return computeIppLatLon(
                observerLatDeg, observerLonDeg, azimuthDeg, elevationDeg, shellHeightKm, DEFAULT_EARTH_RADIUS_KM);
    }

    /**
     * Computes thin-shell IPP geodetic coordinates {@code [latDeg, lonDeg]} via Spec §6.2 spherical geometry.
     */
    public static double[] computeIppLatLon(
            double observerLatDeg,
            double observerLonDeg,
            double azimuthDeg,
            double elevationDeg,
            double shellHeightKm,
            double earthRadiusKm) {
        if (!Double.isFinite(observerLatDeg) || !Double.isFinite(observerLonDeg)
                || !Double.isFinite(azimuthDeg) || !Double.isFinite(elevationDeg)) {
            return new double[]{Double.NaN, Double.NaN};
        }
        double clampedEl = clampElevationDeg(elevationDeg);
        double elRad = Math.toRadians(clampedEl);
        double zPrime = offNadirAngleRad(clampedEl, shellHeightKm, earthRadiusKm);
        double psi = (Math.PI / 2.0) - elRad - zPrime;

        double phiU = Math.toRadians(Math.max(-90.0, Math.min(90.0, observerLatDeg)));
        double lamU = Math.toRadians(observerLonDeg);
        double azRad = Math.toRadians(azimuthDeg);

        double sinPsi = Math.sin(psi);
        double cosPsi = Math.cos(psi);
        double sinPhiU = Math.sin(phiU);
        double cosPhiU = Math.cos(phiU);

        double sinPhiIpp = clampUnit(sinPhiU * cosPsi + cosPhiU * sinPsi * Math.cos(azRad));
        double phiIpp = Math.asin(sinPhiIpp);
        double lamIpp = lamU + Math.atan2(
                Math.sin(azRad) * sinPsi * cosPhiU,
                cosPsi - sinPhiU * sinPhiIpp);

        double latDeg = Math.toDegrees(phiIpp);
        double lonDeg = normalizeLonDeg(Math.toDegrees(lamIpp));
        return new double[]{latDeg, lonDeg};
    }

    /**
     * Evaluates observer vertical TEC/delay and per-satellite IPP slant TEC and delays at {@code epochMillis}.
     */
    public static ObserverIonosphereAnalysis analyze(
            IonosphereDataset dataset,
            long epochMillis,
            GnssObserverPosition observer,
            IonosphereBand band,
            List<SatelliteSkyPoint> skyPoints,
            String skySourceLabel,
            boolean illustrativeSky) {
        IonosphereBand effectiveBand = band != null ? band : IonosphereBand.L1_E1;
        String safeSkySource = skySourceLabel != null ? skySourceLabel : "";

        if (dataset == null || observer == null) {
            return new ObserverIonosphereAnalysis(
                    epochMillis, epochMillis, observer, effectiveBand, DEFAULT_SHELL_HEIGHT_KM,
                    Double.NaN, Double.NaN, Double.NaN,
                    Double.NaN, Double.NaN, Double.NaN, Double.NaN,
                    Double.NaN, Double.NaN, List.of(),
                    safeSkySource, illustrativeSky, "Offline", "", "",
                    "No ionosphere dataset or observer available");
        }

        SampledIonosphereGrid sampled = dataset.sampleAt(epochMillis);
        double shellHeightKm = dataset.getShellHeightKm();
        double earthRadiusKm = dataset.getEarthRadiusKm();

        double obsVtec = sampled.interpolateVtec(observer.latDeg(), observer.lonDeg());
        double obsAnom = sampled.interpolateAnomaly(observer.latDeg(), observer.lonDeg());
        double obsRms = sampled.interpolateRms(observer.latDeg(), observer.lonDeg());

        double obsZenithDelay = effectiveBand.delayMetersForTecu(obsVtec);
        double obsL1Delay = IonosphereBand.L1_E1.delayMetersForTecu(obsVtec);
        double obsL2Delay = IonosphereBand.L2.delayMetersForTecu(obsVtec);
        double obsL5Delay = IonosphereBand.L5_E5A.delayMetersForTecu(obsVtec);

        List<SatelliteIppSample> ippSamples = new ArrayList<>();
        double maxSlantTec = Double.NEGATIVE_INFINITY;
        double maxSlantDelay = Double.NEGATIVE_INFINITY;

        if (skyPoints != null) {
            for (SatelliteSkyPoint sp : skyPoints) {
                if (sp == null || !sp.aboveMask()
                        || !Double.isFinite(sp.elevationDeg()) || !Double.isFinite(sp.azimuthDeg())
                        || sp.elevationDeg() < 0.0) {
                    continue;
                }
                double[] ipp = computeIppLatLon(
                        observer.latDeg(), observer.lonDeg(),
                        sp.azimuthDeg(), sp.elevationDeg(),
                        shellHeightKm, earthRadiusKm);
                double m = mappingFactor(sp.elevationDeg(), shellHeightKm, earthRadiusKm);
                double vtecAtIpp = sampled.interpolateVtec(ipp[0], ipp[1]);
                double anomAtIpp = sampled.interpolateAnomaly(ipp[0], ipp[1]);
                double stec = (Double.isFinite(vtecAtIpp) && Double.isFinite(m)) ? m * vtecAtIpp : Double.NaN;

                double selDelay = effectiveBand.delayMetersForTecu(stec);
                double l1Delay = IonosphereBand.L1_E1.delayMetersForTecu(stec);
                double l2Delay = IonosphereBand.L2.delayMetersForTecu(stec);
                double l5Delay = IonosphereBand.L5_E5A.delayMetersForTecu(stec);

                if (Double.isFinite(stec) && stec > maxSlantTec) {
                    maxSlantTec = stec;
                }
                if (Double.isFinite(selDelay) && selDelay > maxSlantDelay) {
                    maxSlantDelay = selDelay;
                }

                ippSamples.add(new SatelliteIppSample(
                        sp.prnId(),
                        sp.constellation(),
                        sp.status(),
                        sp.azimuthDeg(),
                        sp.elevationDeg(),
                        ipp[0],
                        ipp[1],
                        m,
                        vtecAtIpp,
                        anomAtIpp,
                        stec,
                        selDelay,
                        l1Delay,
                        l2Delay,
                        l5Delay,
                        sp.orbitSource()));
            }
        }

        double resolvedMaxSlantTec = Double.isFinite(maxSlantTec) ? maxSlantTec : Double.NaN;
        double resolvedMaxSlantDelay = Double.isFinite(maxSlantDelay) ? maxSlantDelay : Double.NaN;

        String statusNote = "";
        if (illustrativeSky) {
            statusNote = "Illustrative current-sky geometry (not historical positions at "
                    + UTC_FORMAT.format(Instant.ofEpochMilli(epochMillis)) + ")";
        } else if (ippSamples.isEmpty()) {
            statusNote = "No matching ephemeris for "
                    + UTC_FORMAT.format(Instant.ofEpochMilli(epochMillis))
                    + " \u2014 load RINEX Nav/SP3 in GNSS Geometry";
        }

        return new ObserverIonosphereAnalysis(
                epochMillis,
                sampled.effectiveEpochMillis(),
                observer,
                effectiveBand,
                shellHeightKm,
                obsVtec,
                obsAnom,
                obsRms,
                obsZenithDelay,
                obsL1Delay,
                obsL2Delay,
                obsL5Delay,
                resolvedMaxSlantTec,
                resolvedMaxSlantDelay,
                ippSamples,
                safeSkySource,
                illustrativeSky,
                sampled.epochModeLabel(),
                sampled.sourceLabel(),
                sampled.anomalyBaselineLabel(),
                statusNote);
    }

    /**
     * Computes an observer VTEC, anomaly, and delay time-series across all epochs in {@code dataset}.
     */
    public static List<ObserverTimeSeriesPoint> computeSeries(
            IonosphereDataset dataset,
            GnssObserverPosition observer,
            IonosphereBand band) {
        if (dataset == null || observer == null) {
            return List.of();
        }
        IonosphereBand effectiveBand = band != null ? band : IonosphereBand.L1_E1;
        double slantScale = mappingFactor(
                SERIES_REFERENCE_MASK_DEG, dataset.getShellHeightKm(), dataset.getEarthRadiusKm());
        List<IonosphereGridEpoch> epochs = dataset.getEpochs();
        List<ObserverTimeSeriesPoint> out = new ArrayList<>(epochs.size());
        for (IonosphereGridEpoch ep : epochs) {
            double vtec = ep.interpolateVtec(observer.latDeg(), observer.lonDeg());
            double anom = ep.interpolateAnomaly(observer.latDeg(), observer.lonDeg());
            double rms = ep.interpolateRms(observer.latDeg(), observer.lonDeg());
            double zenithDelay = effectiveBand.delayMetersForTecu(vtec);
            double slantDelay = Double.isFinite(zenithDelay) ? slantScale * zenithDelay : Double.NaN;
            out.add(new ObserverTimeSeriesPoint(
                    ep.getEpochMillis(), vtec, anom, rms, zenithDelay, slantDelay));
        }
        return List.copyOf(out);
    }

    private static double offNadirAngleRad(double elevationDeg, double shellHeightKm, double earthRadiusKm) {
        double elRad = Math.toRadians(clampElevationDeg(elevationDeg));
        double re = (Double.isFinite(earthRadiusKm) && earthRadiusKm > 0.0) ? earthRadiusKm : DEFAULT_EARTH_RADIUS_KM;
        double h = (Double.isFinite(shellHeightKm) && shellHeightKm > 0.0) ? shellHeightKm : DEFAULT_SHELL_HEIGHT_KM;
        double sinZPrime = clampUnit((re / (re + h)) * Math.cos(elRad));
        return Math.asin(sinZPrime);
    }

    private static double clampElevationDeg(double elDeg) {
        return Math.max(0.0, Math.min(90.0, elDeg));
    }

    private static double clampUnit(double v) {
        return Math.max(-1.0, Math.min(1.0, v));
    }

    private static double normalizeLonDeg(double lonDeg) {
        return (((lonDeg + 180.0) % 360.0) + 360.0) % 360.0 - 180.0;
    }
}
