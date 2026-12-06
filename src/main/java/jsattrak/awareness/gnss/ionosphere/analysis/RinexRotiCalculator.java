package jsattrak.awareness.gnss.ionosphere.analysis;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import jsattrak.awareness.gnss.GnssConstellation;
import jsattrak.awareness.gnss.geometry.GnssDopCalculator;
import jsattrak.awareness.gnss.geometry.GnssEphemerisProvider;
import jsattrak.awareness.gnss.stations.GnssReferenceStation;
import jsattrak.awareness.gnss.stations.obs.LocalRinexFileSource;
import jsattrak.awareness.gnss.stations.obs.RinexObservationData;
import org.orekit.gnss.MeasurementType;
import org.orekit.gnss.ObservationType;

/**
 * Dual-frequency carrier-phase Rate-of-TEC Index (ROTI) engine per Spec §6.4, with
 * ionosphere-free Melbourne-Wübbena + LLI + gross-GF cycle-slip arc splitting and
 * sliding 5-minute standard deviation windows.
 */
public final class RinexRotiCalculator {

    public static final double K_IONO_M3_PER_TECU_S2 = 40.308e16;
    public static final double SPEED_OF_LIGHT_MPS = 299_792_458.0;
    public static final long MAX_ARC_GAP_MILLIS = 60_000L;
    public static final long ROTI_WINDOW_MILLIS = 300_000L;
    public static final int MIN_ROTI_WINDOW_SAMPLES = 4;
    public static final double MW_SLIP_THRESHOLD_CYCLES = 3.0;
    public static final double GF_GROSS_SLIP_THRESHOLD_METERS = 1.5;
    private static final int MAX_EPHEMERIS_BUCKETS = 120;

    private record DualPhaseSample(
            ObservationType l1Type,
            double l1Cycles,
            ObservationType l2Type,
            double l2Cycles,
            double c1Meters,
            double c2Meters,
            double f1Hz,
            double f2Hz,
            boolean hasLli) {
    }

    private record ArcObs(
            long epochMillis,
            GnssConstellation constellation,
            ObservationType l1Type,
            ObservationType l2Type,
            double stecPhiTecu,
            double phiGfMeters,
            double nWlCycles,
            boolean hasLli,
            double elevationDeg,
            double azimuthDeg) {
    }

    private record RotSample(
            long epochMillis,
            GnssConstellation constellation,
            double rotTecuPerMin,
            double elevationDeg,
            double azimuthDeg,
            double ippLatDeg,
            double ippLonDeg) {
    }

    private record EpochSkyBucket(long epochMillis, Map<String, double[]> azElByPrn) {
    }

    private RinexRotiCalculator() {
    }

    /**
     * Computes per-satellite and station-wide 5-minute ROTI from {@code obsData}.
     */
    public static StationRotiAnalysis compute(
            RinexObservationData obsData,
            GnssReferenceStation station,
            String obsSourceLabel,
            GnssEphemerisProvider ephemerisProvider,
            double elevationMaskDeg,
            double shellHeightKm) {
        String safeStationId = resolveStationId(obsData, station);
        String safeSourceLabel = (obsSourceLabel != null && !obsSourceLabel.isBlank())
                ? obsSourceLabel.trim()
                : "Unknown";
        double effectiveMask = Double.isFinite(elevationMaskDeg)
                ? Math.max(0.0, Math.min(45.0, elevationMaskDeg))
                : 15.0;
        double effectiveShellKm = (Double.isFinite(shellHeightKm) && shellHeightKm > 0.0)
                ? shellHeightKm
                : IppSlantTecCalculator.DEFAULT_SHELL_HEIGHT_KM;

        if (obsData == null || obsData.epochs().isEmpty()) {
            return emptyAnalysis(safeStationId, safeSourceLabel, 0L, 0L,
                    effectiveMask, effectiveShellKm, false, "Unfiltered (no ephemeris)");
        }

        List<RinexObservationData.EpochRecord> epochs = new ArrayList<>(obsData.epochs());
        epochs.sort(Comparator.comparingLong(RinexObservationData.EpochRecord::epochMillis));
        long firstEpoch = epochs.get(0).epochMillis();
        long lastEpoch = epochs.get(epochs.size() - 1).epochMillis();

        double[] obsLatLonAlt = resolveStationLatLonAlt(obsData, station);
        boolean hasStationCoords = Double.isFinite(obsLatLonAlt[0]) && Double.isFinite(obsLatLonAlt[1]);

        List<EpochSkyBucket> skyBuckets = (ephemerisProvider != null && hasStationCoords)
                ? buildSkyBuckets(epochs, obsLatLonAlt, ephemerisProvider)
                : List.of();
        boolean anyEphemerisMatched = hasMatchingEphemeris(epochs, skyBuckets);
        boolean elevationFiltered = anyEphemerisMatched;
        String filterNote = elevationFiltered
                ? String.format(Locale.US, "Elevation mask \u2265 %.0f\u00b0", effectiveMask)
                : "Unfiltered (no ephemeris)";

        Map<String, ArcObs> prevByPrn = new LinkedHashMap<>();
        Map<String, Integer> arcSplitsByPrn = new LinkedHashMap<>();
        Map<String, List<RotSample>> rotByPrn = new LinkedHashMap<>();
        Map<String, GnssConstellation> constByPrn = new LinkedHashMap<>();

        for (RinexObservationData.EpochRecord rec : epochs) {
            if (rec == null || rec.satellites().isEmpty()) {
                continue;
            }
            Map<String, double[]> skyMap = skyBuckets.isEmpty()
                    ? Map.of()
                    : nearestSkyMap(skyBuckets, rec.epochMillis());

            for (Map.Entry<String, RinexObservationData.SatelliteObsSample> entry : rec.satellites().entrySet()) {
                String prn = entry.getKey();
                RinexObservationData.SatelliteObsSample sample = entry.getValue();
                if (prn == null || sample == null) {
                    continue;
                }

                double[] azEl = skyMap.get(prn);
                double azDeg = azEl != null ? azEl[0] : Double.NaN;
                double elDeg = azEl != null ? azEl[1] : Double.NaN;

                if (elevationFiltered && Double.isFinite(elDeg) && elDeg < effectiveMask) {
                    // Break active arc cleanly whenever a tracked SV dips below the elevation mask
                    prevByPrn.remove(prn);
                    continue;
                }

                GnssConstellation sys = sample.constellation() != null
                        ? sample.constellation()
                        : (!prn.isEmpty() ? GnssConstellation.fromPrefix(prn.charAt(0)) : null);
                DualPhaseSample dual = extractDualPhase(sample, sys);
                if (dual == null) {
                    continue;
                }

                double lam1 = SPEED_OF_LIGHT_MPS / dual.f1Hz();
                double lam2 = SPEED_OF_LIGHT_MPS / dual.f2Hz();
                double phiGf = lam1 * dual.l1Cycles() - lam2 * dual.l2Cycles();
                double f1Sq = dual.f1Hz() * dual.f1Hz();
                double f2Sq = dual.f2Hz() * dual.f2Hz();
                double stecPhi = ((f1Sq * f2Sq) / (K_IONO_M3_PER_TECU_S2 * (f1Sq - f2Sq))) * phiGf;

                double nWl = Double.NaN;
                if (Double.isFinite(dual.c1Meters()) && Double.isFinite(dual.c2Meters())) {
                    double wlFactor = (dual.f1Hz() - dual.f2Hz()) / (dual.f1Hz() + dual.f2Hz());
                    nWl = (dual.l1Cycles() - dual.l2Cycles())
                            - wlFactor * (dual.c1Meters() / lam1 + dual.c2Meters() / lam2);
                }

                constByPrn.putIfAbsent(prn, sys);

                ArcObs cur = new ArcObs(
                        rec.epochMillis(), sys, dual.l1Type(), dual.l2Type(),
                        stecPhi, phiGf, nWl, dual.hasLli(), elDeg, azDeg);
                ArcObs prev = prevByPrn.get(prn);
                if (prev == null) {
                    prevByPrn.put(prn, cur);
                    continue;
                }

                long dtMillis = cur.epochMillis() - prev.epochMillis();
                boolean gapBreak = dtMillis <= 0L || dtMillis > MAX_ARC_GAP_MILLIS;
                boolean typeBreak = !Objects.equals(prev.l1Type(), cur.l1Type())
                        || !Objects.equals(prev.l2Type(), cur.l2Type());
                boolean lliBreak = cur.hasLli();
                boolean mwBreak = Double.isFinite(prev.nWlCycles()) && Double.isFinite(cur.nWlCycles())
                        && Math.abs(cur.nWlCycles() - prev.nWlCycles()) > MW_SLIP_THRESHOLD_CYCLES;
                boolean gfBreak = Math.abs(cur.phiGfMeters() - prev.phiGfMeters()) > GF_GROSS_SLIP_THRESHOLD_METERS;

                if (gapBreak || typeBreak || lliBreak || mwBreak || gfBreak) {
                    arcSplitsByPrn.merge(prn, 1, Integer::sum);
                    prevByPrn.put(prn, cur);
                    continue;
                }

                double dtMinutes = dtMillis / 60_000.0;
                double rot = (cur.stecPhiTecu() - prev.stecPhiTecu()) / dtMinutes;

                double ippLat = Double.NaN;
                double ippLon = Double.NaN;
                if (hasStationCoords && Double.isFinite(elDeg) && Double.isFinite(azDeg) && elDeg >= 0.0) {
                    double[] ipp = IppSlantTecCalculator.computeIppLatLon(
                            obsLatLonAlt[0], obsLatLonAlt[1], azDeg, elDeg, effectiveShellKm);
                    ippLat = ipp[0];
                    ippLon = ipp[1];
                }

                rotByPrn.computeIfAbsent(prn, k -> new ArrayList<>())
                        .add(new RotSample(cur.epochMillis(), sys, rot, elDeg, azDeg, ippLat, ippLon));
                prevByPrn.put(prn, cur);
            }
        }

        List<SatelliteRotiSummary> summaries = new ArrayList<>();
        List<RotiEpochPoint> allEpochPoints = new ArrayList<>();
        List<Double> allValidRotis = new ArrayList<>();
        int totalSplits = 0;

        for (Map.Entry<String, List<RotSample>> e : rotByPrn.entrySet()) {
            String prn = e.getKey();
            List<RotSample> samples = e.getValue();
            if (samples.isEmpty()) {
                continue;
            }
            GnssConstellation sys = constByPrn.get(prn);
            int splits = arcSplitsByPrn.getOrDefault(prn, 0);
            totalSplits += splits;

            List<Double> svRotis = new ArrayList<>();
            double peakRoti = Double.NEGATIVE_INFINITY;
            double peakIppLat = Double.NaN;
            double peakIppLon = Double.NaN;
            double peakEl = Double.NaN;

            for (int k = 0; k < samples.size(); k++) {
                RotSample cur = samples.get(k);
                double roti = slidingWindowStdDev(samples, k);
                allEpochPoints.add(new RotiEpochPoint(
                        cur.epochMillis(),
                        prn,
                        cur.constellation(),
                        cur.rotTecuPerMin(),
                        roti,
                        cur.elevationDeg(),
                        cur.azimuthDeg(),
                        cur.ippLatDeg(),
                        cur.ippLonDeg()));
                if (Double.isFinite(roti)) {
                    svRotis.add(roti);
                    allValidRotis.add(roti);
                    if (roti > peakRoti) {
                        peakRoti = roti;
                        peakIppLat = cur.ippLatDeg();
                        peakIppLon = cur.ippLonDeg();
                        peakEl = cur.elevationDeg();
                    }
                }
            }

            double meanRoti = mean(svRotis);
            double p95Roti = percentile(svRotis, 95.0);
            double maxRoti = Double.isFinite(peakRoti) ? peakRoti : Double.NaN;
            summaries.add(new SatelliteRotiSummary(
                    prn,
                    sys,
                    samples.size(),
                    svRotis.size(),
                    splits,
                    meanRoti,
                    p95Roti,
                    maxRoti,
                    peakIppLat,
                    peakIppLon,
                    peakEl,
                    RotiSeverity.fromRoti(p95Roti),
                    RotiSeverity.fromRoti(maxRoti)));
        }

        summaries.sort(Comparator.comparing(SatelliteRotiSummary::prnId));
        allEpochPoints.sort(Comparator.comparingLong(RotiEpochPoint::epochMillis)
                .thenComparing(RotiEpochPoint::prnId));

        double stationP95 = percentile(allValidRotis, 95.0);
        double stationMax = max(allValidRotis);
        RotiSeverity stationSeverity = RotiSeverity.fromRoti(stationP95);
        RotiSeverity stationPeakSeverity = RotiSeverity.fromRoti(stationMax);

        return new StationRotiAnalysis(
                safeStationId,
                safeSourceLabel,
                firstEpoch,
                lastEpoch,
                effectiveMask,
                effectiveShellKm,
                elevationFiltered,
                filterNote,
                totalSplits,
                summaries.size(),
                stationP95,
                stationMax,
                stationSeverity,
                stationPeakSeverity,
                summaries,
                allEpochPoints);
    }

    private static DualPhaseSample extractDualPhase(
            RinexObservationData.SatelliteObsSample sample, GnssConstellation sys) {
        RinexObservationData.DualFreqObs df = sample.selectDualFreqPair();
        if (df != null) {
            double f1 = RinexObservationData.SatelliteObsSample.frequencyHz(sys, df.l1Type(), sample.glonassK());
            double f2 = RinexObservationData.SatelliteObsSample.frequencyHz(sys, df.l2Type(), sample.glonassK());
            if (f1 > 0.0 && f2 > 0.0 && Math.abs(f1 - f2) >= 1.0e6) {
                double c1Freq = RinexObservationData.SatelliteObsSample.frequencyHz(sys, df.c1Type(), sample.glonassK());
                double c2Freq = RinexObservationData.SatelliteObsSample.frequencyHz(sys, df.c2Type(), sample.glonassK());
                boolean codeBandsMatch = Math.abs(c1Freq - f1) < 1.0e6 && Math.abs(c2Freq - f2) < 1.0e6;
                boolean hasLli = ((sample.lliFlags(df.l1Type()) & 1) != 0)
                        || ((sample.lliFlags(df.l2Type()) & 1) != 0);
                return new DualPhaseSample(
                        df.l1Type(), df.l1Cycles(),
                        df.l2Type(), df.l2Cycles(),
                        codeBandsMatch ? df.c1Meters() : Double.NaN,
                        codeBandsMatch ? df.c2Meters() : Double.NaN,
                        f1, f2,
                        hasLli);
            }
        }

        // Fallback when code observations (C1 or C2) are absent, but dual-frequency carrier phases exist
        ObservationType l1Type = null;
        double f1 = Double.NaN;
        ObservationType l2Type = null;
        double f2 = Double.NaN;
        for (Map.Entry<ObservationType, Double> e : sample.values().entrySet()) {
            ObservationType t = e.getKey();
            Double v = e.getValue();
            if (t == null || t.getMeasurementType() != MeasurementType.CARRIER_PHASE
                    || v == null || !Double.isFinite(v) || v == 0.0) {
                continue;
            }
            double freq = RinexObservationData.SatelliteObsSample.frequencyHz(sys, t, sample.glonassK());
            if (!(freq > 0.0)) {
                continue;
            }
            if (l1Type == null || freq > f1 + 1.0e6) {
                if (l1Type != null && Math.abs(freq - f1) >= 1.0e6) {
                    l2Type = l1Type;
                    f2 = f1;
                }
                l1Type = t;
                f1 = freq;
            } else if (Math.abs(freq - f1) >= 1.0e6 && (l2Type == null || freq > f2 + 1.0e6)) {
                l2Type = t;
                f2 = freq;
            }
        }
        if (l1Type == null || l2Type == null) {
            return null;
        }
        double l1 = sample.phaseCycles(l1Type);
        double l2 = sample.phaseCycles(l2Type);
        if (!Double.isFinite(l1) || !Double.isFinite(l2)) {
            return null;
        }
        boolean hasLli = ((sample.lliFlags(l1Type) & 1) != 0)
                || ((sample.lliFlags(l2Type) & 1) != 0);
        return new DualPhaseSample(
                l1Type, l1, l2Type, l2,
                Double.NaN, Double.NaN,
                f1, f2, hasLli);
    }

    private static double slidingWindowStdDev(List<RotSample> samples, int endIndex) {
        long endEpoch = samples.get(endIndex).epochMillis();
        long startEpoch = endEpoch - ROTI_WINDOW_MILLIS;

        int count = 0;
        double sum = 0.0;
        for (int j = endIndex; j >= 0; j--) {
            RotSample s = samples.get(j);
            if (s.epochMillis() < startEpoch) {
                break;
            }
            if (Double.isFinite(s.rotTecuPerMin())) {
                sum += s.rotTecuPerMin();
                count++;
            }
        }
        if (count < MIN_ROTI_WINDOW_SAMPLES) {
            return Double.NaN;
        }
        double mean = sum / count;
        double sqSum = 0.0;
        for (int j = endIndex; j >= 0; j--) {
            RotSample s = samples.get(j);
            if (s.epochMillis() < startEpoch) {
                break;
            }
            if (Double.isFinite(s.rotTecuPerMin())) {
                double d = s.rotTecuPerMin() - mean;
                sqSum += d * d;
            }
        }
        return Math.sqrt(sqSum / count);
    }

    private static List<EpochSkyBucket> buildSkyBuckets(
            List<RinexObservationData.EpochRecord> epochs,
            double[] obsLatLonAlt,
            GnssEphemerisProvider ephemerisProvider) {
        List<EpochSkyBucket> buckets = new ArrayList<>();
        if (epochs.size() <= MAX_EPHEMERIS_BUCKETS) {
            long lastResolvedEpoch = Long.MIN_VALUE;
            for (RinexObservationData.EpochRecord rec : epochs) {
                if (rec == null || rec.epochMillis() == lastResolvedEpoch) {
                    continue;
                }
                lastResolvedEpoch = rec.epochMillis();
                buckets.add(resolveSkyBucket(rec.epochMillis(), obsLatLonAlt, ephemerisProvider));
            }
            return buckets;
        }

        long first = epochs.get(0).epochMillis();
        long last = epochs.get(epochs.size() - 1).epochMillis();
        long span = Math.max(1L, last - first);
        long step = Math.max(60_000L, span / MAX_EPHEMERIS_BUCKETS);
        for (long t = first; t <= last; t += step) {
            buckets.add(resolveSkyBucket(t, obsLatLonAlt, ephemerisProvider));
        }
        if (buckets.isEmpty() || buckets.get(buckets.size() - 1).epochMillis() < last) {
            buckets.add(resolveSkyBucket(last, obsLatLonAlt, ephemerisProvider));
        }
        return buckets;
    }

    private static EpochSkyBucket resolveSkyBucket(
            long epochMillis,
            double[] obsLatLonAlt,
            GnssEphemerisProvider ephemerisProvider) {
        GnssEphemerisProvider.ResolvedEpochSnapshot snap =
                ephemerisProvider.resolveSatellitesAtEpoch(epochMillis, null);
        Map<String, double[]> azElMap = new LinkedHashMap<>();
        if (snap != null && snap.candidates() != null) {
            for (GnssDopCalculator.CandidateSatellite sat : snap.candidates()) {
                if (sat == null || sat.prnId() == null
                        || !Double.isFinite(sat.satX())
                        || !Double.isFinite(sat.satY())
                        || !Double.isFinite(sat.satZ())) {
                    continue;
                }
                double[] azEl = GnssDopCalculator.computeAzEl(
                        obsLatLonAlt[0], obsLatLonAlt[1], obsLatLonAlt[2],
                        sat.satX(), sat.satY(), sat.satZ());
                azElMap.put(sat.prnId(), new double[]{azEl[0], azEl[1]});
            }
        }
        return new EpochSkyBucket(epochMillis, azElMap);
    }

    private static boolean hasMatchingEphemeris(
            List<RinexObservationData.EpochRecord> epochs,
            List<EpochSkyBucket> buckets) {
        if (buckets.isEmpty()) {
            return false;
        }
        for (RinexObservationData.EpochRecord rec : epochs) {
            if (rec == null || rec.satellites().isEmpty()) {
                continue;
            }
            Map<String, double[]> sky = nearestSkyMap(buckets, rec.epochMillis());
            for (String prn : rec.satellites().keySet()) {
                if (sky.containsKey(prn)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Map<String, double[]> nearestSkyMap(List<EpochSkyBucket> buckets, long epochMillis) {
        EpochSkyBucket best = buckets.get(0);
        long bestDiff = Math.abs(best.epochMillis() - epochMillis);
        for (int i = 1; i < buckets.size(); i++) {
            EpochSkyBucket b = buckets.get(i);
            long diff = Math.abs(b.epochMillis() - epochMillis);
            if (diff < bestDiff) {
                bestDiff = diff;
                best = b;
            }
        }
        return best.azElByPrn();
    }

    private static double[] resolveStationLatLonAlt(RinexObservationData obsData, GnssReferenceStation station) {
        if (station != null) {
            double[] monEcef = station.monumentEcef();
            if (monEcef != null && monEcef.length == 3
                    && (monEcef[0] != 0.0 || monEcef[1] != 0.0 || monEcef[2] != 0.0)) {
                return LocalRinexFileSource.ecefToGeodeticDeg(monEcef[0], monEcef[1], monEcef[2]);
            }
            if (Double.isFinite(station.latDeg()) && Double.isFinite(station.lonDeg())) {
                return new double[]{
                        station.latDeg(),
                        station.lonDeg(),
                        Double.isFinite(station.altMeters()) ? station.altMeters() : 0.0
                };
            }
        }
        if (obsData != null && obsData.header().approxEcef() != null) {
            double[] ecef = obsData.header().approxEcef();
            if (ecef.length == 3 && (ecef[0] != 0.0 || ecef[1] != 0.0 || ecef[2] != 0.0)) {
                return LocalRinexFileSource.ecefToGeodeticDeg(ecef[0], ecef[1], ecef[2]);
            }
        }
        return new double[]{Double.NaN, Double.NaN, 0.0};
    }

    private static String resolveStationId(RinexObservationData obsData, GnssReferenceStation station) {
        if (station != null && !station.stationId().isBlank()) {
            return station.stationId();
        }
        if (obsData != null && !obsData.header().markerName().isBlank()) {
            return obsData.header().markerName();
        }
        return "Unknown";
    }

    private static StationRotiAnalysis emptyAnalysis(
            String stationId,
            String sourceLabel,
            long firstEpoch,
            long lastEpoch,
            double maskDeg,
            double shellHeightKm,
            boolean elevationFiltered,
            String filterNote) {
        return new StationRotiAnalysis(
                stationId, sourceLabel, firstEpoch, lastEpoch,
                maskDeg, shellHeightKm, elevationFiltered, filterNote,
                0, 0, Double.NaN, Double.NaN,
                RotiSeverity.QUIET, RotiSeverity.QUIET,
                List.of(), List.of());
    }

    private static double mean(List<Double> values) {
        if (values == null || values.isEmpty()) {
            return Double.NaN;
        }
        double sum = 0.0;
        for (double v : values) {
            sum += v;
        }
        return sum / values.size();
    }

    private static double max(List<Double> values) {
        if (values == null || values.isEmpty()) {
            return Double.NaN;
        }
        double m = Double.NEGATIVE_INFINITY;
        for (double v : values) {
            m = Math.max(m, v);
        }
        return m;
    }

    private static double percentile(List<Double> values, double pct) {
        if (values == null || values.isEmpty()) {
            return Double.NaN;
        }
        double[] arr = new double[values.size()];
        for (int i = 0; i < values.size(); i++) {
            arr[i] = values.get(i);
        }
        Arrays.sort(arr);
        double rank = (pct / 100.0) * (arr.length - 1);
        int lo = (int) Math.floor(rank);
        int hi = Math.min(arr.length - 1, lo + 1);
        double frac = rank - lo;
        return arr[lo] * (1.0 - frac) + arr[hi] * frac;
    }
}
