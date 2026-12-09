package jsattrak.awareness.gnss.sbas.analysis;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongFunction;
import jsattrak.awareness.gnss.GnssConstellation;
import jsattrak.awareness.gnss.GnssDisplayStatus;
import jsattrak.awareness.gnss.geometry.GnssDopCalculator;
import jsattrak.awareness.gnss.geometry.GnssObserverPosition;
import jsattrak.awareness.gnss.geometry.GnssOrbitSource;
import jsattrak.awareness.gnss.geometry.SatelliteSkyPoint;
import jsattrak.awareness.gnss.ionosphere.SpaceWeatherSnapshot.DisturbanceLevel;
import jsattrak.awareness.gnss.ionosphere.analysis.IppSlantTecCalculator;
import jsattrak.awareness.gnss.sbas.SbasAlertLimitProfile;
import jsattrak.awareness.gnss.sbas.SbasCatalogSeed;
import jsattrak.awareness.gnss.sbas.SbasGeoSatellite;
import jsattrak.awareness.gnss.sbas.SbasIntegrityMode;
import jsattrak.awareness.gnss.sbas.SbasSystem;
import jsattrak.awareness.gnss.sbas.io.SbasCorrectionSnapshot;
import jsattrak.awareness.gnss.sbas.io.SbasFastCorrection;
import jsattrak.awareness.gnss.sbas.io.SbasIgpPoint;
import org.hipparchus.linear.MatrixUtils;
import org.hipparchus.linear.RealMatrix;
import org.hipparchus.linear.SingularValueDecomposition;

/**
 * Pure RTCA DO-229D/E Appendix J fault-free ({@code H0}) protection level calculator ({@code HPL}/{@code VPL}),
 * 24-hour timeline evaluator, and global {@code 5° × 5°} availability grid solver.
 */
public final class SbasProtectionLevelCalculator {

    public static final double EARTH_RADIUS_KM = 6378.1363;
    public static final double IONOSPHERE_SHELL_HEIGHT_KM = 350.0;
    public static final double DEFAULT_ELEVATION_MASK_DEG = 5.0;
    public static final double DEFAULT_GRID_RESOLUTION_DEG = 5.0;

    public static final long SERIES_STEP_MILLIS = 10L * 60_000L;
    public static final long SERIES_LOOKBACK_MILLIS = 6L * 3600_000L;
    public static final int SERIES_SAMPLE_COUNT = 145;

    private static final double MIN_SINGULAR_VALUE = 1e-6;
    private static final double MAX_CONDITION_NUMBER = 1e8;

    private static final double COORD_MATCH_EPS_DEG = 1e-3;
    private static final double BARY_EPS = 1e-6;
    private static final double MID_LAT_BOUNDARY_DEG = 55.0;
    private static final double MAX_CELL_SPAN_LAT_MID_DEG = 10.5;
    private static final double MAX_CELL_SPAN_LON_MID_DEG = 10.5;
    private static final double MAX_CELL_SPAN_LAT_HIGH_DEG = 15.5;
    private static final double MAX_CELL_SPAN_LON_HIGH_DEG = 20.5;
    private static final double MAX_CELL_SPAN_LON_POLAR_DEG = 35.5;
    private static final int MAX_LOCAL_IGPS_FOR_TRIANGLE = 24;

    /** RTCA DO-229 Table A-25: UDREI 0..13 -> sigma_UDRE (meters). */
    private static final double[] UDRE_SIGMA_METERS = {
            0.052, 0.0924, 0.1848, 0.3049, 0.4327, 0.6096, 0.9144,
            1.2192, 1.8288, 2.4384, 3.6576, 7.3152, 15.24, 45.72
    };

    /** RTCA DO-229 Table A-29: GIVEI 0..14 -> sigma_GIVE^2 (meters^2 variance). */
    private static final double[] GIVE_VARIANCE_METERS2 = {
            0.0084, 0.0333, 0.0749, 0.1331, 0.2079, 0.2994, 0.4075, 0.5322,
            0.6735, 0.8315, 1.1974, 1.8709, 3.326, 20.787, 187.08
    };

    private static final List<SatelliteSkyPoint> ILLUSTRATIVE_GPS_SKY = List.of(
            new SatelliteSkyPoint("G01", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                    25.0, 58.0, true, true, GnssOrbitSource.TLE_FALLBACK),
            new SatelliteSkyPoint("G02", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                    78.0, 34.0, true, true, GnssOrbitSource.TLE_FALLBACK),
            new SatelliteSkyPoint("G03", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                    135.0, 49.0, true, true, GnssOrbitSource.TLE_FALLBACK),
            new SatelliteSkyPoint("G04", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                    192.0, 24.0, true, true, GnssOrbitSource.TLE_FALLBACK),
            new SatelliteSkyPoint("G05", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                    242.0, 62.0, true, true, GnssOrbitSource.TLE_FALLBACK),
            new SatelliteSkyPoint("G06", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                    295.0, 38.0, true, true, GnssOrbitSource.TLE_FALLBACK),
            new SatelliteSkyPoint("G07", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                    335.0, 22.0, true, true, GnssOrbitSource.TLE_FALLBACK),
            new SatelliteSkyPoint("G08", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                    112.0, 74.0, true, true, GnssOrbitSource.TLE_FALLBACK));

    private static final class DefaultSeedHolder {
        static final SbasCatalogSeed INSTANCE = SbasCatalogSeed.loadDefault();
    }

    private SbasProtectionLevelCalculator() {
    }

    /**
     * RTCA DO-229 Table A-25 lookup mapping {@code UDREI} ({@code 0..13}) to {@code σ_UDRE} (m).
     * Returns {@code Double.NaN} for {@code 14} (Not Monitored), {@code 15} (Do Not Use), or invalid indices.
     */
    public static double udreSigmaMeters(int udrei) {
        if (udrei < 0 || udrei >= UDRE_SIGMA_METERS.length) {
            return Double.NaN;
        }
        return UDRE_SIGMA_METERS[udrei];
    }

    /**
     * RTCA DO-229 Table A-29 lookup mapping {@code GIVEI} ({@code 0..14}) to {@code σ_GIVE^2} (m² variance).
     * Returns {@code Double.NaN} for {@code 15} (Not Monitored) or invalid indices.
     */
    public static double giveVarianceMeters2(int givei) {
        if (givei < 0 || givei >= GIVE_VARIANCE_METERS2.length) {
            return Double.NaN;
        }
        return GIVE_VARIANCE_METERS2[givei];
    }

    /**
     * RTCA DO-229 thin-shell ionospheric obliquity factor {@code F_pp(el)} at {@code H_I = 350.0 km}
     * and {@code R_E = 6378.1363 km}.
     */
    public static double ionosphericObliquity(double elevationDeg) {
        if (!Double.isFinite(elevationDeg)) {
            return Double.NaN;
        }
        double clampedEl = Math.max(0.0, Math.min(90.0, elevationDeg));
        double cosEl = Math.cos(Math.toRadians(clampedEl));
        double ratio = (EARTH_RADIUS_KM * cosEl) / (EARTH_RADIUS_KM + IONOSPHERE_SHELL_HEIGHT_KM);
        double denomSq = Math.max(1e-12, 1.0 - ratio * ratio);
        return 1.0 / Math.sqrt(denomSq);
    }

    /**
     * RTCA DO-229 tropospheric residual uncertainty {@code σ_tropo(el)} (meters).
     */
    public static double tropoSigmaMeters(double elevationDeg) {
        if (!Double.isFinite(elevationDeg)) {
            return Double.NaN;
        }
        double clampedEl = Math.max(0.0, Math.min(90.0, elevationDeg));
        double sinEl = Math.sin(Math.toRadians(clampedEl));
        return 0.12 * 1.001 / Math.sqrt(0.002001 + sinEl * sinEl);
    }

    /**
     * RTCA DO-229 airborne receiver noise and multipath uncertainty {@code σ_air(el)} (meters).
     */
    public static double airborneSigmaMeters(double elevationDeg) {
        if (!Double.isFinite(elevationDeg)) {
            return Double.NaN;
        }
        double clampedEl = Math.max(0.0, Math.min(90.0, elevationDeg));
        double sigmaNoise = 0.15 + 0.43 * Math.exp(-clampedEl / 6.9);
        double sigmaMp = 0.13 + 0.53 * Math.exp(-clampedEl / 10.0);
        return Math.hypot(sigmaNoise, sigmaMp);
    }

    /**
     * Computes 350 km DO-229 thin-shell Ionospheric Pierce Point {@code [latDeg, lonDeg]}.
     */
    public static double[] computeIppLatLon(
            double observerLatDeg, double observerLonDeg, double azimuthDeg, double elevationDeg) {
        return IppSlantTecCalculator.computeIppLatLon(
                observerLatDeg,
                observerLonDeg,
                azimuthDeg,
                elevationDeg,
                IONOSPHERE_SHELL_HEIGHT_KM,
                EARTH_RADIUS_KM);
    }

    /**
     * Maps Layer 4 geomagnetic disturbance level to clean {@code GIVEI} inflation steps ({@code 0..5})
     * for {@code NOMINAL_SDD} storm coupling.
     */
    public static int stormGiveiInflation(DisturbanceLevel stormLevel) {
        if (stormLevel == null) {
            return 0;
        }
        return switch (stormLevel) {
            case QUIET, UNSETTLED -> 0;
            case ACTIVE -> 1;
            case MODERATE_STORM -> 2;
            case STRONG_STORM -> 4;
            case SEVERE_STORM -> 5;
        };
    }

    /**
     * Interpolates {@code [σ_UIVE^2 (m²), effectiveGIVEI]} at {@code (ippLatDeg, ippLonDeg)} from
     * valid monitored IGPs using RTCA DO-229 4-IGP bilinear interpolation or 3-IGP triangle fallback,
     * supporting {@code ±180°} antimeridian longitude wrap. Returns {@code null} when unmonitored.
     */
    public static double[] interpolateGiveVariance(
            double ippLatDeg, double ippLonDeg, List<SbasIgpPoint> igpPoints) {
        if (!Double.isFinite(ippLatDeg) || !Double.isFinite(ippLonDeg)
                || igpPoints == null || igpPoints.isEmpty()) {
            return null;
        }
        List<SbasIgpPoint> finiteCoords = filterFiniteCoordinateIgps(igpPoints);
        return interpolateGiveVarianceFromGrid(ippLatDeg, ippLonDeg, finiteCoords);
    }

    /**
     * Returns the set of {@link SbasSystem}s having at least one usable non-{@code MT 0} GEO in
     * {@code seed} (or all systems if {@code seed} has no seed GEO entries).
     */
    public static Set<SbasSystem> usableSystemsFromSeed(SbasCatalogSeed seed) {
        if (seed == null || seed.getSeedGeos().isEmpty()) {
            return Collections.unmodifiableSet(EnumSet.allOf(SbasSystem.class));
        }
        EnumSet<SbasSystem> usable = EnumSet.noneOf(SbasSystem.class);
        for (SbasGeoSatellite geo : seed.getSeedGeos()) {
            if (geo != null && geo.system() != null && !geo.mt0TestMode() && geo.status().isUsable()) {
                usable.add(geo.system());
            }
        }
        return usable.isEmpty() ? Set.of() : Collections.unmodifiableSet(usable);
    }

    /**
     * Computes an instantaneous RTCA DO-229 protection level solution for one observer, system,
     * alert profile, integrity mode, and sky snapshot.
     */
    public static SbasProtectionLevelSolution computePointSolution(
            long epochMillis,
            GnssObserverPosition observer,
            SbasSystem system,
            SbasAlertLimitProfile profile,
            SbasIntegrityMode mode,
            SbasCorrectionSnapshot corrections,
            List<SatelliteSkyPoint> skyPoints,
            SbasCatalogSeed catalogSeed,
            DisturbanceLevel stormLevel,
            double elevationMaskDeg,
            boolean allowIllustrativeSky) {
        return computePointSolution(
                epochMillis,
                observer,
                system,
                profile,
                mode,
                corrections,
                skyPoints,
                catalogSeed,
                stormLevel,
                elevationMaskDeg,
                allowIllustrativeSky,
                null);
    }

    /**
     * Computes an instantaneous RTCA DO-229 protection level solution for one observer, system,
     * alert profile, integrity mode, and sky snapshot, gating {@code NOMINAL_SDD} on
     * {@code usableNominalSystems} (systems with at least one operational/degraded non-{@code MT 0} GEO).
     */
    public static SbasProtectionLevelSolution computePointSolution(
            long epochMillis,
            GnssObserverPosition observer,
            SbasSystem system,
            SbasAlertLimitProfile profile,
            SbasIntegrityMode mode,
            SbasCorrectionSnapshot corrections,
            List<SatelliteSkyPoint> skyPoints,
            SbasCatalogSeed catalogSeed,
            DisturbanceLevel stormLevel,
            double elevationMaskDeg,
            boolean allowIllustrativeSky,
            Set<SbasSystem> usableNominalSystems) {
        SbasAlertLimitProfile effectiveProfile = profile != null ? profile : SbasAlertLimitProfile.LPV_200;
        SbasIntegrityMode effectiveMode = mode != null ? mode : SbasIntegrityMode.NOMINAL_SDD;
        double effectiveMaskDeg = Double.isFinite(elevationMaskDeg)
                ? Math.max(0.0, elevationMaskDeg) : DEFAULT_ELEVATION_MASK_DEG;

        if (observer == null || !Double.isFinite(observer.latDeg()) || !Double.isFinite(observer.lonDeg())) {
            return SbasProtectionLevelSolution.unavailable(
                    epochMillis, observer, system, effectiveProfile, effectiveMode,
                    "Observer position unavailable", 0, 0, false, "", List.of());
        }

        SbasCatalogSeed effectiveSeed = catalogSeed != null ? catalogSeed : DefaultSeedHolder.INSTANCE;
        Set<SbasSystem> usableSystems = resolveUsableNominalSystems(usableNominalSystems, effectiveSeed);
        SbasSystem effectiveSystem = resolveSystem(system, effectiveSeed, observer, corrections, usableSystems);
        String coverageTier = effectiveSeed.highestTierAt(effectiveSystem, observer.latDeg(), observer.lonDeg())
                .orElse("Outside coverage");

        int stormInflation = (effectiveMode == SbasIntegrityMode.NOMINAL_SDD)
                ? stormGiveiInflation(stormLevel) : 0;
        boolean stormCoupled = stormInflation > 0;

        if (corrections != null && corrections.mt0TestMode()) {
            List<SatelliteSkyPoint> rawSky = skyPoints != null ? skyPoints : List.of();
            List<SbasSatelliteVarianceEntry> mt0Entries = new ArrayList<>();
            String mt0Reason = "GEO PRN " + corrections.sbasPrn() + " in MT 0 (Test / Do Not Use) mode";
            for (SatelliteSkyPoint sp : rawSky) {
                if (sp == null || !Double.isFinite(sp.elevationDeg()) || !Double.isFinite(sp.azimuthDeg())
                        || sp.elevationDeg() < 0.0) {
                    continue;
                }
                mt0Entries.add(excludedEntry(sp, Double.NaN, Double.NaN, -1, -1,
                        Double.NaN, Double.NaN, Double.NaN, Double.NaN, mt0Reason));
            }
            return SbasProtectionLevelSolution.unavailable(
                    epochMillis, observer, effectiveSystem, effectiveProfile, effectiveMode,
                    mt0Reason, 0, mt0Entries.size(), stormCoupled, coverageTier, mt0Entries);
        }

        if (effectiveMode == SbasIntegrityMode.NMEA_RECEIVER) {
            return SbasProtectionLevelSolution.unavailable(
                    epochMillis, observer, effectiveSystem, effectiveProfile, effectiveMode,
                    "NMEA receiver log mode uses receiver-reported integrity bounds",
                    0, 0, false, coverageTier, List.of());
        }

        if (effectiveMode == SbasIntegrityMode.NOMINAL_SDD) {
            if (!usableSystems.contains(effectiveSystem)) {
                return SbasProtectionLevelSolution.unavailable(
                        epochMillis, observer, effectiveSystem, effectiveProfile, effectiveMode,
                        "No operational non-MT0 GEO for " + effectiveSystem.displayName(),
                        0, 0, stormCoupled, coverageTier, List.of());
            }
            if (!effectiveSeed.isCovered(effectiveSystem, observer.latDeg(), observer.lonDeg())) {
                return SbasProtectionLevelSolution.unavailable(
                        epochMillis, observer, effectiveSystem, effectiveProfile, effectiveMode,
                        "Outside " + effectiveSystem.displayName() + " coverage",
                        0, 0, stormCoupled, "Outside coverage", List.of());
            }
        } else if (corrections == null) {
            return SbasProtectionLevelSolution.unavailable(
                    epochMillis, observer, effectiveSystem, effectiveProfile, effectiveMode,
                    "No decoded SBAS corrections available",
                    0, 0, false, coverageTier, List.of());
        }

        List<SatelliteSkyPoint> effectiveSky = (skyPoints != null && !skyPoints.isEmpty())
                ? skyPoints
                : (allowIllustrativeSky ? ILLUSTRATIVE_GPS_SKY : List.of());

        List<SbasIgpPoint> gridIgps = (effectiveMode == SbasIntegrityMode.NOMINAL_SDD)
                ? List.of()
                : filterFiniteCoordinateIgps(corrections.igpPoints());

        int nominalUdrei = effectiveSystem.nominalUdrei();
        int nominalGivei = Math.min(14, effectiveSystem.nominalGivei() + stormInflation);

        List<SbasSatelliteVarianceEntry> entries = new ArrayList<>();
        int maxSats = effectiveSky.size();
        double[] uE = new double[maxSats];
        double[] uN = new double[maxSats];
        double[] uU = new double[maxSats];
        double[] sigmaSq = new double[maxSats];
        int validCount = 0;

        for (SatelliteSkyPoint sp : effectiveSky) {
            if (sp == null || !Double.isFinite(sp.elevationDeg()) || !Double.isFinite(sp.azimuthDeg())
                    || sp.elevationDeg() < 0.0) {
                continue;
            }
            double elDeg = sp.elevationDeg();
            double azDeg = sp.azimuthDeg();

            if (elDeg < effectiveMaskDeg) {
                entries.add(excludedEntry(sp, Double.NaN, Double.NaN, -1, -1,
                        Double.NaN, Double.NaN, Double.NaN, Double.NaN, "Below elevation mask"));
                continue;
            }
            if (sp.constellation() != GnssConstellation.GPS) {
                entries.add(excludedEntry(sp, Double.NaN, Double.NaN, -1, -1,
                        Double.NaN, Double.NaN, Double.NaN, Double.NaN, "Non-GPS (L1 SBAS)"));
                continue;
            }
            if (sp.status() == GnssDisplayStatus.UNAVAILABLE || sp.status() == GnssDisplayStatus.TESTING) {
                entries.add(excludedEntry(sp, Double.NaN, Double.NaN, -1, -1,
                        Double.NaN, Double.NaN, Double.NaN, Double.NaN,
                        "SV unhealthy (" + sp.status().getDisplayLabel() + ")"));
                continue;
            }

            double sigmaTropo = tropoSigmaMeters(elDeg);
            double sigmaAir = airborneSigmaMeters(elDeg);
            double[] ipp = computeIppLatLon(observer.latDeg(), observer.lonDeg(), azDeg, elDeg);
            double fpp = ionosphericObliquity(elDeg);

            int udrei;
            if (effectiveMode == SbasIntegrityMode.NOMINAL_SDD) {
                udrei = nominalUdrei;
            } else {
                String prnId = sp.prnId();
                SbasFastCorrection fc = (prnId != null && !prnId.isBlank())
                        ? corrections.fastCorrections().get(prnId) : null;
                if (fc == null) {
                    entries.add(excludedEntry(sp, ipp[0], ipp[1], -1, -1,
                            Double.NaN, Double.NaN, sigmaAir, sigmaTropo, "No SBAS fast correction"));
                    continue;
                }
                udrei = fc.udrei();
                if (!fc.isEligible()) {
                    entries.add(excludedEntry(sp, ipp[0], ipp[1], udrei, -1,
                            Double.NaN, Double.NaN, sigmaAir, sigmaTropo,
                            udrei >= 14 ? "UDREI >= 14 (" + (udrei == 14 ? "Not Monitored" : "Do Not Use") + ")"
                                    : "Invalid UDREI (" + udrei + ")"));
                    continue;
                }
            }

            double sigmaFlt = udreSigmaMeters(udrei);
            if (!Double.isFinite(sigmaFlt)) {
                entries.add(excludedEntry(sp, ipp[0], ipp[1], udrei, -1,
                        Double.NaN, Double.NaN, sigmaAir, sigmaTropo, "UDREI >= 14 (Ineligible)"));
                continue;
            }

            int givei;
            double sigmaUive2;
            if (effectiveMode == SbasIntegrityMode.NOMINAL_SDD) {
                givei = nominalGivei;
                sigmaUive2 = giveVarianceMeters2(givei);
            } else {
                double[] giveResult = interpolateGiveVarianceFromGrid(ipp[0], ipp[1], gridIgps);
                if (giveResult == null) {
                    entries.add(excludedEntry(sp, ipp[0], ipp[1], udrei, -1,
                            sigmaFlt, Double.NaN, sigmaAir, sigmaTropo, "Unmonitored IPP (< 3 IGPs)"));
                    continue;
                }
                sigmaUive2 = giveResult[0];
                givei = (int) Math.round(giveResult[1]);
            }

            double sigmaUire2 = fpp * fpp * sigmaUive2;
            double sigmaUire = Math.sqrt(sigmaUire2);
            double totalVar = sigmaFlt * sigmaFlt + sigmaUire2 + sigmaAir * sigmaAir + sigmaTropo * sigmaTropo;
            double sigmaTotal = Math.sqrt(totalVar);
            if (!Double.isFinite(sigmaTotal) || sigmaTotal <= 0.0) {
                entries.add(excludedEntry(sp, ipp[0], ipp[1], udrei, givei,
                        sigmaFlt, sigmaUire, sigmaAir, sigmaTropo, "Non-finite variance"));
                continue;
            }

            entries.add(new SbasSatelliteVarianceEntry(
                    sp.prnId(),
                    sp.constellation(),
                    azDeg,
                    elDeg,
                    ipp[0],
                    ipp[1],
                    udrei,
                    givei,
                    sigmaFlt,
                    sigmaUire,
                    sigmaAir,
                    sigmaTropo,
                    sigmaTotal,
                    true,
                    ""));

            double elRad = Math.toRadians(elDeg);
            double azRad = Math.toRadians(azDeg);
            uE[validCount] = Math.cos(elRad) * Math.sin(azRad);
            uN[validCount] = Math.cos(elRad) * Math.cos(azRad);
            uU[validCount] = Math.sin(elRad);
            sigmaSq[validCount] = totalVar;
            validCount++;
        }

        int totalCount = entries.size();
        if (validCount < 4) {
            return SbasProtectionLevelSolution.unavailable(
                    epochMillis, observer, effectiveSystem, effectiveProfile, effectiveMode,
                    "Insufficient valid GPS satellites (" + validCount + " < 4)",
                    validCount, totalCount, stormCoupled, coverageTier, entries);
        }

        double[] dVals = solveWeightedGeometry(uE, uN, uU, sigmaSq, validCount);
        if (dVals == null) {
            return SbasProtectionLevelSolution.unavailable(
                    epochMillis, observer, effectiveSystem, effectiveProfile, effectiveMode,
                    "Singular or ill-conditioned satellite geometry",
                    validCount, totalCount, stormCoupled, coverageTier, entries);
        }

        double dMajor = dVals[0];
        double dU = dVals[1];
        double hplM = effectiveProfile.kh() * dMajor;
        double vplM = Double.isNaN(effectiveProfile.kv()) ? Double.NaN : effectiveProfile.kv() * dU;
        double lpv200HplM = SbasAlertLimitProfile.LPV_200.kh() * dMajor;
        double lpv200VplM = SbasAlertLimitProfile.LPV_200.kv() * dU;

        Map<SbasAlertLimitProfile, Boolean> perProfile = evaluateAllProfiles(dMajor, dU);

        return new SbasProtectionLevelSolution(
                epochMillis,
                observer,
                effectiveSystem,
                effectiveProfile,
                effectiveMode,
                true,
                "",
                hplM,
                vplM,
                lpv200HplM,
                lpv200VplM,
                validCount,
                totalCount,
                stormCoupled,
                coverageTier,
                perProfile,
                entries);
    }

    /**
     * Evaluates a 24-hour protection-level timeline ({@code 145} samples at {@code 10 min} steps,
     * {@code -6h .. +18h} around {@code centerEpochMillis}).
     */
    public static List<SbasTimelineSample> compute24hTimeline(
            long centerEpochMillis,
            GnssObserverPosition observer,
            SbasSystem system,
            SbasAlertLimitProfile profile,
            SbasIntegrityMode mode,
            SbasCorrectionSnapshot corrections,
            LongFunction<List<SatelliteSkyPoint>> skyProvider,
            SbasCatalogSeed catalogSeed,
            DisturbanceLevel stormLevel,
            double elevationMaskDeg,
            boolean allowIllustrativeSky) {
        return compute24hTimeline(
                centerEpochMillis,
                observer,
                system,
                profile,
                mode,
                corrections,
                skyProvider,
                catalogSeed,
                stormLevel,
                elevationMaskDeg,
                allowIllustrativeSky,
                null);
    }

    /**
     * Evaluates a 24-hour protection-level timeline ({@code 145} samples at {@code 10 min} steps,
     * {@code -6h .. +18h} around {@code centerEpochMillis}), gating {@code NOMINAL_SDD} on
     * {@code usableNominalSystems}.
     */
    public static List<SbasTimelineSample> compute24hTimeline(
            long centerEpochMillis,
            GnssObserverPosition observer,
            SbasSystem system,
            SbasAlertLimitProfile profile,
            SbasIntegrityMode mode,
            SbasCorrectionSnapshot corrections,
            LongFunction<List<SatelliteSkyPoint>> skyProvider,
            SbasCatalogSeed catalogSeed,
            DisturbanceLevel stormLevel,
            double elevationMaskDeg,
            boolean allowIllustrativeSky,
            Set<SbasSystem> usableNominalSystems) {
        long startMillis = centerEpochMillis - SERIES_LOOKBACK_MILLIS;
        List<SbasTimelineSample> samples = new ArrayList<>(SERIES_SAMPLE_COUNT);
        for (int i = 0; i < SERIES_SAMPLE_COUNT; i++) {
            long epoch = startMillis + i * SERIES_STEP_MILLIS;
            List<SatelliteSkyPoint> sky = skyProvider != null ? skyProvider.apply(epoch) : List.of();
            SbasProtectionLevelSolution sol = computePointSolution(
                    epoch, observer, system, profile, mode, corrections, sky,
                    catalogSeed, stormLevel, elevationMaskDeg, allowIllustrativeSky, usableNominalSystems);
            samples.add(SbasTimelineSample.fromSolution(sol));
        }
        return List.copyOf(samples);
    }

    /**
     * Computes a global {@code 5° × 5°} protection level and alert-limit availability grid
     * from Layer 2 ECEF satellite positions (or illustrative sky when empty and enabled).
     */
    public static SbasAvailabilityGrid computeAvailabilityGrid(
            long epochMillis,
            SbasSystem system,
            SbasAlertLimitProfile profile,
            SbasIntegrityMode mode,
            SbasCorrectionSnapshot corrections,
            List<GnssDopCalculator.CandidateSatellite> candidates,
            SbasCatalogSeed catalogSeed,
            DisturbanceLevel stormLevel,
            double elevationMaskDeg,
            boolean allowIllustrativeSky) {
        return computeAvailabilityGrid(
                epochMillis,
                system,
                profile,
                mode,
                corrections,
                candidates,
                catalogSeed,
                stormLevel,
                elevationMaskDeg,
                allowIllustrativeSky,
                DEFAULT_GRID_RESOLUTION_DEG,
                null);
    }

    /**
     * Computes a global {@code 5° × 5°} protection level and alert-limit availability grid
     * from Layer 2 ECEF satellite positions, gating {@code NOMINAL_SDD} on {@code usableNominalSystems}.
     */
    public static SbasAvailabilityGrid computeAvailabilityGrid(
            long epochMillis,
            SbasSystem system,
            SbasAlertLimitProfile profile,
            SbasIntegrityMode mode,
            SbasCorrectionSnapshot corrections,
            List<GnssDopCalculator.CandidateSatellite> candidates,
            SbasCatalogSeed catalogSeed,
            DisturbanceLevel stormLevel,
            double elevationMaskDeg,
            boolean allowIllustrativeSky,
            Set<SbasSystem> usableNominalSystems) {
        return computeAvailabilityGrid(
                epochMillis,
                system,
                profile,
                mode,
                corrections,
                candidates,
                catalogSeed,
                stormLevel,
                elevationMaskDeg,
                allowIllustrativeSky,
                DEFAULT_GRID_RESOLUTION_DEG,
                usableNominalSystems);
    }

    /**
     * Convenience overload computing a {@code 5° × 5°} availability grid without ECEF candidates
     * (useful for offline illustrative nominal coverage projections).
     */
    public static SbasAvailabilityGrid computeAvailabilityGrid(
            long epochMillis,
            SbasSystem system,
            SbasAlertLimitProfile profile,
            SbasIntegrityMode mode,
            SbasCorrectionSnapshot corrections,
            SbasCatalogSeed catalogSeed,
            DisturbanceLevel stormLevel,
            double elevationMaskDeg,
            boolean allowIllustrativeSky) {
        return computeAvailabilityGrid(
                epochMillis,
                system,
                profile,
                mode,
                corrections,
                List.of(),
                catalogSeed,
                stormLevel,
                elevationMaskDeg,
                allowIllustrativeSky,
                DEFAULT_GRID_RESOLUTION_DEG,
                null);
    }

    /**
     * Computes a global lat/lon SBAS availability grid at {@code resolutionDeg} spacing.
     */
    public static SbasAvailabilityGrid computeAvailabilityGrid(
            long epochMillis,
            SbasSystem system,
            SbasAlertLimitProfile profile,
            SbasIntegrityMode mode,
            SbasCorrectionSnapshot corrections,
            List<GnssDopCalculator.CandidateSatellite> candidates,
            SbasCatalogSeed catalogSeed,
            DisturbanceLevel stormLevel,
            double elevationMaskDeg,
            boolean allowIllustrativeSky,
            double resolutionDeg) {
        return computeAvailabilityGrid(
                epochMillis,
                system,
                profile,
                mode,
                corrections,
                candidates,
                catalogSeed,
                stormLevel,
                elevationMaskDeg,
                allowIllustrativeSky,
                resolutionDeg,
                null);
    }

    /**
     * Computes a global lat/lon SBAS availability grid at {@code resolutionDeg} spacing,
     * gating {@code NOMINAL_SDD} on {@code usableNominalSystems}.
     */
    public static SbasAvailabilityGrid computeAvailabilityGrid(
            long epochMillis,
            SbasSystem system,
            SbasAlertLimitProfile profile,
            SbasIntegrityMode mode,
            SbasCorrectionSnapshot corrections,
            List<GnssDopCalculator.CandidateSatellite> candidates,
            SbasCatalogSeed catalogSeed,
            DisturbanceLevel stormLevel,
            double elevationMaskDeg,
            boolean allowIllustrativeSky,
            double resolutionDeg,
            Set<SbasSystem> usableNominalSystems) {
        double res = (Double.isFinite(resolutionDeg) && resolutionDeg > 0.0)
                ? resolutionDeg : DEFAULT_GRID_RESOLUTION_DEG;
        int latRows = Math.max(1, (int) Math.round(180.0 / res));
        int lonCols = Math.max(1, (int) Math.round(360.0 / res));
        int totalCells = latRows * lonCols;

        SbasAlertLimitProfile effectiveProfile = profile != null ? profile : SbasAlertLimitProfile.LPV_200;
        SbasIntegrityMode effectiveMode = mode != null ? mode : SbasIntegrityMode.NOMINAL_SDD;
        double effectiveMaskDeg = Double.isFinite(elevationMaskDeg)
                ? Math.max(0.0, elevationMaskDeg) : DEFAULT_ELEVATION_MASK_DEG;
        SbasCatalogSeed effectiveSeed = catalogSeed != null ? catalogSeed : DefaultSeedHolder.INSTANCE;
        Set<SbasSystem> usableSystems = resolveUsableNominalSystems(usableNominalSystems, effectiveSeed);

        int stormInflation = (effectiveMode == SbasIntegrityMode.NOMINAL_SDD)
                ? stormGiveiInflation(stormLevel) : 0;
        boolean stormCoupled = stormInflation > 0;

        double[] hplArr = new double[totalCells];
        double[] vplArr = new double[totalCells];
        double[] lpvHplArr = new double[totalCells];
        double[] lpvVplArr = new double[totalCells];
        boolean[] availArr = new boolean[totalCells];
        Arrays.fill(hplArr, Double.NaN);
        Arrays.fill(vplArr, Double.NaN);
        Arrays.fill(lpvHplArr, Double.NaN);
        Arrays.fill(lpvVplArr, Double.NaN);

        boolean globalInvalid = (corrections != null && corrections.mt0TestMode())
                || effectiveMode == SbasIntegrityMode.NMEA_RECEIVER
                || (effectiveMode != SbasIntegrityMode.NOMINAL_SDD && corrections == null)
                || (effectiveMode == SbasIntegrityMode.NOMINAL_SDD && system != null && !usableSystems.contains(system))
                || (effectiveMode == SbasIntegrityMode.NOMINAL_SDD && system == null && usableSystems.isEmpty());
        if (globalInvalid) {
            return new SbasAvailabilityGrid(
                    epochMillis, res, effectiveMaskDeg, system, effectiveProfile, effectiveMode,
                    stormCoupled, latRows, lonCols, hplArr, vplArr, lpvHplArr, lpvVplArr, availArr);
        }

        // Pre-filter eligible GPS ECEF candidates once
        int candCap = candidates != null ? candidates.size() : 0;
        double[] satX = new double[candCap];
        double[] satY = new double[candCap];
        double[] satZ = new double[candCap];
        int[] satUdrei = new int[candCap];
        int satCount = 0;

        if (candidates != null) {
            for (GnssDopCalculator.CandidateSatellite sat : candidates) {
                if (sat == null || sat.constellation() != GnssConstellation.GPS) {
                    continue;
                }
                if (sat.status() == GnssDisplayStatus.UNAVAILABLE || sat.status() == GnssDisplayStatus.TESTING) {
                    continue;
                }
                if (!Double.isFinite(sat.satX()) || !Double.isFinite(sat.satY()) || !Double.isFinite(sat.satZ())) {
                    continue;
                }
                int udrei = -1;
                if (effectiveMode != SbasIntegrityMode.NOMINAL_SDD) {
                    String prnId = sat.prnId();
                    SbasFastCorrection fc = (prnId != null && !prnId.isBlank())
                            ? corrections.fastCorrections().get(prnId) : null;
                    if (fc == null || !fc.isEligible()) {
                        continue;
                    }
                    udrei = fc.udrei();
                }
                satX[satCount] = sat.satX();
                satY[satCount] = sat.satY();
                satZ[satCount] = sat.satZ();
                satUdrei[satCount] = udrei;
                satCount++;
            }
        }

        boolean useIllustrative = (candidates == null || candidates.isEmpty()) && allowIllustrativeSky;
        int illCap = useIllustrative ? ILLUSTRATIVE_GPS_SKY.size() : 0;
        double[] illAz = new double[illCap];
        double[] illEl = new double[illCap];
        int[] illUdrei = new int[illCap];
        int illCount = 0;
        if (useIllustrative) {
            for (SatelliteSkyPoint sp : ILLUSTRATIVE_GPS_SKY) {
                if (sp.elevationDeg() < effectiveMaskDeg) {
                    continue;
                }
                int udrei = -1;
                if (effectiveMode != SbasIntegrityMode.NOMINAL_SDD) {
                    String prnId = sp.prnId();
                    SbasFastCorrection fc = (prnId != null && !prnId.isBlank())
                            ? corrections.fastCorrections().get(prnId) : null;
                    if (fc == null || !fc.isEligible()) {
                        continue;
                    }
                    udrei = fc.udrei();
                }
                illAz[illCount] = sp.azimuthDeg();
                illEl[illCount] = sp.elevationDeg();
                illUdrei[illCount] = udrei;
                illCount++;
            }
        }

        if ((useIllustrative && illCount < 4) || (!useIllustrative && satCount < 4)) {
            return new SbasAvailabilityGrid(
                    epochMillis, res, effectiveMaskDeg, system, effectiveProfile, effectiveMode,
                    stormCoupled, latRows, lonCols, hplArr, vplArr, lpvHplArr, lpvVplArr, availArr);
        }

        List<SbasIgpPoint> gridIgps = (effectiveMode == SbasIntegrityMode.NOMINAL_SDD)
                ? List.of()
                : filterFiniteCoordinateIgps(corrections.igpPoints());

        int bufCap = Math.max(satCount, illCount);
        double[] uE = new double[bufCap];
        double[] uN = new double[bufCap];
        double[] uU = new double[bufCap];
        double[] sigmaSq = new double[bufCap];

        double[] cosLon = new double[lonCols];
        double[] sinLon = new double[lonCols];
        double[] cellLons = new double[lonCols];
        for (int c = 0; c < lonCols; c++) {
            cellLons[c] = -180.0 + (c + 0.5) * res;
            double lonRad = Math.toRadians(cellLons[c]);
            cosLon[c] = Math.cos(lonRad);
            sinLon[c] = Math.sin(lonRad);
        }

        for (int r = 0; r < latRows; r++) {
            double latDeg = 90.0 - (r + 0.5) * res;
            double latRad = Math.toRadians(latDeg);
            double sinLat = Math.sin(latRad);
            double cosLat = Math.cos(latRad);
            double primeVert = GnssDopCalculator.WGS84_A
                    / Math.sqrt(1.0 - GnssDopCalculator.WGS84_E2 * sinLat * sinLat);
            double obsZ = primeVert * (1.0 - GnssDopCalculator.WGS84_E2) * sinLat;

            for (int c = 0; c < lonCols; c++) {
                double lonDeg = cellLons[c];
                int idx = r * lonCols + c;

                SbasSystem cellSystem = system;
                if (effectiveMode == SbasIntegrityMode.NOMINAL_SDD) {
                    if (cellSystem != null) {
                        if (!usableSystems.contains(cellSystem) || !effectiveSeed.isCovered(cellSystem, latDeg, lonDeg)) {
                            continue;
                        }
                    } else {
                        cellSystem = bestCoveringUsableSystem(effectiveSeed, latDeg, lonDeg, usableSystems);
                        if (cellSystem == null) {
                            continue;
                        }
                    }
                } else if (cellSystem == null) {
                    cellSystem = corrections.system() != null ? corrections.system() : SbasSystem.EGNOS;
                }

                int nominalUdrei = cellSystem.nominalUdrei();
                int nominalGivei = Math.min(14, cellSystem.nominalGivei() + stormInflation);
                double nominalFltVar = udreSigmaMeters(nominalUdrei);
                nominalFltVar = nominalFltVar * nominalFltVar;
                double nominalGiveVar = giveVarianceMeters2(nominalGivei);

                int validCount = 0;
                if (useIllustrative) {
                    for (int i = 0; i < illCount; i++) {
                        double elDeg = illEl[i];
                        double azDeg = illAz[i];
                        double svVar = computeGridSvVariance(
                                latDeg, lonDeg, azDeg, elDeg, effectiveMode,
                                nominalFltVar, nominalGiveVar, illUdrei[i], gridIgps);
                        if (!Double.isFinite(svVar)) {
                            continue;
                        }
                        double elRad = Math.toRadians(elDeg);
                        double azRad = Math.toRadians(azDeg);
                        uE[validCount] = Math.cos(elRad) * Math.sin(azRad);
                        uN[validCount] = Math.cos(elRad) * Math.cos(azRad);
                        uU[validCount] = Math.sin(elRad);
                        sigmaSq[validCount] = svVar;
                        validCount++;
                    }
                } else {
                    double obsX = primeVert * cosLat * cosLon[c];
                    double obsY = primeVert * cosLat * sinLon[c];
                    double cLon = cosLon[c];
                    double sLon = sinLon[c];

                    for (int i = 0; i < satCount; i++) {
                        double dx = satX[i] - obsX;
                        double dy = satY[i] - obsY;
                        double dz = satZ[i] - obsZ;
                        double rangeSq = dx * dx + dy * dy + dz * dz;
                        if (rangeSq < 1.0) {
                            continue;
                        }
                        double range = Math.sqrt(rangeSq);
                        double u = cosLat * cLon * dx + cosLat * sLon * dy + sinLat * dz;
                        double elDeg = Math.toDegrees(Math.asin(Math.max(-1.0, Math.min(1.0, u / range))));
                        if (elDeg < effectiveMaskDeg) {
                            continue;
                        }
                        double e = -sLon * dx + cLon * dy;
                        double n = -sinLat * cLon * dx - sinLat * sLon * dy + cosLat * dz;
                        double azDeg = Math.toDegrees(Math.atan2(e, n));
                        if (azDeg < 0.0) {
                            azDeg += 360.0;
                        }

                        double svVar = computeGridSvVariance(
                                latDeg, lonDeg, azDeg, elDeg, effectiveMode,
                                nominalFltVar, nominalGiveVar, satUdrei[i], gridIgps);
                        if (!Double.isFinite(svVar)) {
                            continue;
                        }
                        uE[validCount] = e / range;
                        uN[validCount] = n / range;
                        uU[validCount] = u / range;
                        sigmaSq[validCount] = svVar;
                        validCount++;
                    }
                }

                if (validCount < 4) {
                    continue;
                }
                double[] dVals = solveWeightedGeometry(uE, uN, uU, sigmaSq, validCount);
                if (dVals == null) {
                    continue;
                }
                double dMajor = dVals[0];
                double dU = dVals[1];
                hplArr[idx] = effectiveProfile.kh() * dMajor;
                vplArr[idx] = Double.isNaN(effectiveProfile.kv()) ? Double.NaN : effectiveProfile.kv() * dU;
                lpvHplArr[idx] = SbasAlertLimitProfile.LPV_200.kh() * dMajor;
                lpvVplArr[idx] = SbasAlertLimitProfile.LPV_200.kv() * dU;
                availArr[idx] = true;
            }
        }

        return new SbasAvailabilityGrid(
                epochMillis, res, effectiveMaskDeg, system, effectiveProfile, effectiveMode,
                stormCoupled, latRows, lonCols, hplArr, vplArr, lpvHplArr, lpvVplArr, availArr);
    }

    private static double computeGridSvVariance(
            double latDeg,
            double lonDeg,
            double azDeg,
            double elDeg,
            SbasIntegrityMode mode,
            double nominalFltVar,
            double nominalGiveVar,
            int svUdrei,
            List<SbasIgpPoint> gridIgps) {
        double fltVar;
        double giveVar;
        if (mode == SbasIntegrityMode.NOMINAL_SDD) {
            fltVar = nominalFltVar;
            giveVar = nominalGiveVar;
        } else {
            double fltSigma = udreSigmaMeters(svUdrei);
            if (!Double.isFinite(fltSigma)) {
                return Double.NaN;
            }
            fltVar = fltSigma * fltSigma;
            double[] ipp = computeIppLatLon(latDeg, lonDeg, azDeg, elDeg);
            double[] giveRes = interpolateGiveVarianceFromGrid(ipp[0], ipp[1], gridIgps);
            if (giveRes == null) {
                return Double.NaN;
            }
            giveVar = giveRes[0];
        }
        double fpp = ionosphericObliquity(elDeg);
        double uireVar = fpp * fpp * giveVar;
        double airSigma = airborneSigmaMeters(elDeg);
        double tropoSigma = tropoSigmaMeters(elDeg);
        return fltVar + uireVar + airSigma * airSigma + tropoSigma * tropoSigma;
    }

    private static Set<SbasSystem> resolveUsableNominalSystems(
            Set<SbasSystem> usableNominalSystems, SbasCatalogSeed effectiveSeed) {
        return usableNominalSystems != null
                ? usableNominalSystems
                : usableSystemsFromSeed(effectiveSeed);
    }

    private static SbasSystem resolveSystem(
            SbasSystem requested,
            SbasCatalogSeed seed,
            GnssObserverPosition observer,
            SbasCorrectionSnapshot corrections,
            Set<SbasSystem> usableSystems) {
        if (requested != null) {
            return requested;
        }
        if (corrections != null && corrections.system() != null) {
            return corrections.system();
        }
        SbasSystem coveringUsable = bestCoveringUsableSystem(seed, observer.latDeg(), observer.lonDeg(), usableSystems);
        if (coveringUsable != null) {
            return coveringUsable;
        }
        SbasSystem covering = bestCoveringSystem(seed, observer.latDeg(), observer.lonDeg());
        return covering != null ? covering : SbasSystem.EGNOS;
    }

    private static SbasSystem bestCoveringUsableSystem(
            SbasCatalogSeed seed, double latDeg, double lonDeg, Set<SbasSystem> usableSystems) {
        SbasSystem best = null;
        int bestUdrei = Integer.MAX_VALUE;
        for (SbasSystem candidate : SbasSystem.values()) {
            if (usableSystems.contains(candidate) && seed.isCovered(candidate, latDeg, lonDeg)) {
                if (best == null || candidate.nominalUdrei() < bestUdrei) {
                    best = candidate;
                    bestUdrei = candidate.nominalUdrei();
                }
            }
        }
        return best;
    }

    private static SbasSystem bestCoveringSystem(SbasCatalogSeed seed, double latDeg, double lonDeg) {
        SbasSystem best = null;
        int bestUdrei = Integer.MAX_VALUE;
        for (SbasSystem candidate : SbasSystem.values()) {
            if (seed.isCovered(candidate, latDeg, lonDeg)) {
                if (best == null || candidate.nominalUdrei() < bestUdrei) {
                    best = candidate;
                    bestUdrei = candidate.nominalUdrei();
                }
            }
        }
        return best;
    }

    private static SbasSatelliteVarianceEntry excludedEntry(
            SatelliteSkyPoint sp,
            double ippLatDeg,
            double ippLonDeg,
            int udrei,
            int givei,
            double sigmaFlt,
            double sigmaUire,
            double sigmaAir,
            double sigmaTropo,
            String reason) {
        return new SbasSatelliteVarianceEntry(
                sp.prnId(),
                sp.constellation(),
                sp.azimuthDeg(),
                sp.elevationDeg(),
                ippLatDeg,
                ippLonDeg,
                udrei,
                givei,
                sigmaFlt,
                sigmaUire,
                sigmaAir,
                sigmaTropo,
                Double.NaN,
                false,
                reason);
    }

    private static Map<SbasAlertLimitProfile, Boolean> evaluateAllProfiles(double dMajor, double dU) {
        EnumMap<SbasAlertLimitProfile, Boolean> map = new EnumMap<>(SbasAlertLimitProfile.class);
        for (SbasAlertLimitProfile p : SbasAlertLimitProfile.values()) {
            double h = p.kh() * dMajor;
            double v = Double.isNaN(p.kv()) ? Double.NaN : p.kv() * dU;
            map.put(p, p.isSatisfiedBy(h, v));
        }
        return map;
    }

    /**
     * Solves weighted normal covariance {@code P = (G^T W G)^{-1}} via SVD and returns
     * {@code [dMajor, dU]}, or {@code null} when under-determined or singular.
     */
    private static double[] solveWeightedGeometry(
            double[] uE, double[] uN, double[] uU, double[] sigmaSq, int count) {
        if (count < 4) {
            return null;
        }
        double[][] m = new double[4][4];
        for (int i = 0; i < count; i++) {
            double var = sigmaSq[i];
            if (!Double.isFinite(var) || var <= 0.0) {
                return null;
            }
            double w = 1.0 / var;
            double g0 = -uE[i];
            double g1 = -uN[i];
            double g2 = -uU[i];
            // g3 = 1.0

            m[0][0] += w * g0 * g0;
            m[0][1] += w * g0 * g1;
            m[0][2] += w * g0 * g2;
            m[0][3] += w * g0;

            m[1][1] += w * g1 * g1;
            m[1][2] += w * g1 * g2;
            m[1][3] += w * g1;

            m[2][2] += w * g2 * g2;
            m[2][3] += w * g2;

            m[3][3] += w;
        }
        m[1][0] = m[0][1];
        m[2][0] = m[0][2];
        m[2][1] = m[1][2];
        m[3][0] = m[0][3];
        m[3][1] = m[1][3];
        m[3][2] = m[2][3];

        RealMatrix normalMatrix = MatrixUtils.createRealMatrix(m);
        SingularValueDecomposition svd = new SingularValueDecomposition(normalMatrix);
        double[] sv = svd.getSingularValues();
        double maxSv = sv[0];
        double minSv = sv[3];
        if (!Double.isFinite(maxSv) || maxSv <= 0.0 || !Double.isFinite(minSv) || minSv < MIN_SINGULAR_VALUE) {
            return null;
        }
        if (maxSv / minSv > MAX_CONDITION_NUMBER) {
            return null;
        }

        RealMatrix p = svd.getSolver().getInverse();
        double dE2 = p.getEntry(0, 0);
        double dN2 = p.getEntry(1, 1);
        double dU2 = p.getEntry(2, 2);
        double dEN = p.getEntry(0, 1);
        if (!Double.isFinite(dE2) || !Double.isFinite(dN2) || !Double.isFinite(dU2) || !Double.isFinite(dEN)
                || dE2 <= 0.0 || dN2 <= 0.0 || dU2 <= 0.0) {
            return null;
        }

        double halfDiff = 0.5 * (dE2 - dN2);
        double majorVar = 0.5 * (dE2 + dN2) + Math.hypot(halfDiff, dEN);
        double dMajor = Math.sqrt(Math.max(0.0, majorVar));
        double dU = Math.sqrt(dU2);
        if (!Double.isFinite(dMajor) || !Double.isFinite(dU)) {
            return null;
        }
        return new double[]{dMajor, dU};
    }

    private static List<SbasIgpPoint> filterFiniteCoordinateIgps(List<SbasIgpPoint> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<SbasIgpPoint> valid = new ArrayList<>(raw.size());
        for (SbasIgpPoint p : raw) {
            if (p != null && Double.isFinite(p.latDeg()) && Double.isFinite(p.lonDeg())) {
                valid.add(p);
            }
        }
        return valid;
    }

    private record LocalIgp(
            double latDeg,
            double relLonDeg,
            double giveVar,
            int givei,
            boolean monitored,
            double distSq) {
    }

    private record GridCellCandidate(
            double latLo,
            double latHi,
            double lonW,
            double lonE,
            double area,
            double distSum,
            LocalIgp sw,
            LocalIgp se,
            LocalIgp nw,
            LocalIgp ne,
            int presentCorners,
            int monitoredCorners) {
    }

    private static double[] interpolateGiveVarianceFromGrid(
            double ippLatDeg, double ippLonDeg, List<SbasIgpPoint> gridIgps) {
        if (gridIgps.size() < 3) {
            return null;
        }
        double maxLonSearch = Math.abs(ippLatDeg) >= 75.0 ? MAX_CELL_SPAN_LON_POLAR_DEG : 40.0;
        List<LocalIgp> local = new ArrayList<>();
        int monitoredCount = 0;
        for (SbasIgpPoint p : gridIgps) {
            double dLat = p.latDeg() - ippLatDeg;
            if (Math.abs(dLat) > 35.0) {
                continue;
            }
            double relLon = wrapDelta180(p.lonDeg() - ippLonDeg);
            if (Math.abs(relLon) > maxLonSearch) {
                continue;
            }
            boolean monitored = p.isMonitored()
                    && Double.isFinite(p.verticalDelayMeters())
                    && Double.isFinite(giveVarianceMeters2(p.givei()));
            double giveVar = monitored ? giveVarianceMeters2(p.givei()) : Double.NaN;
            LocalIgp candidate = new LocalIgp(
                    p.latDeg(), relLon, giveVar, p.givei(), monitored, dLat * dLat + relLon * relLon);
            int dupIdx = -1;
            for (int i = 0; i < local.size(); i++) {
                LocalIgp existing = local.get(i);
                if (Math.abs(existing.latDeg - candidate.latDeg) <= COORD_MATCH_EPS_DEG
                        && Math.abs(existing.relLonDeg - candidate.relLonDeg) <= COORD_MATCH_EPS_DEG) {
                    dupIdx = i;
                    break;
                }
            }
            if (dupIdx < 0) {
                local.add(candidate);
                if (monitored) {
                    monitoredCount++;
                }
            } else {
                LocalIgp existing = local.get(dupIdx);
                boolean mergedMonitored = existing.monitored && candidate.monitored;
                double mergedVar = mergedMonitored ? Math.max(existing.giveVar, candidate.giveVar) : Double.NaN;
                int mergedGivei = mergedMonitored ? Math.max(existing.givei, candidate.givei) : 15;
                if (existing.monitored && !mergedMonitored) {
                    monitoredCount--;
                }
                local.set(dupIdx, new LocalIgp(
                        existing.latDeg, existing.relLonDeg, mergedVar, mergedGivei,
                        mergedMonitored, existing.distSq));
            }
        }
        if (monitoredCount < 3) {
            return null;
        }

        List<GridCellCandidate> validCells = collectValidGridCells(ippLatDeg, local);
        if (!validCells.isEmpty()) {
            // Above |55°|, DO-229 transition/polar bands (e.g. 55..65° or 75..85°) can have
            // odd sub-columns on the low-lat edge only; prefer a valid non-bridging 4-IGP cell first.
            if (Math.abs(ippLatDeg) > MID_LAT_BOUNDARY_DEG) {
                double[] highLatBilinear = bestBilinearFromCells(ippLatDeg, validCells);
                if (highLatBilinear != null) {
                    return highLatBilinear;
                }
            }

            // Evaluate only the tightest enclosing non-bridging cell tier (minimum cell area).
            // Try 4-IGP bilinear then 3-IGP triangle within that tight tier, and never widen past it.
            validCells.sort(Comparator.comparingDouble(GridCellCandidate::area)
                    .thenComparingDouble(GridCellCandidate::distSum));
            double minArea = validCells.get(0).area;
            List<GridCellCandidate> tightTier = new ArrayList<>();
            for (GridCellCandidate cell : validCells) {
                if (cell.area <= minArea + 1e-4) {
                    tightTier.add(cell);
                } else {
                    break;
                }
            }
            double[] bilinear = bestBilinearFromCells(ippLatDeg, tightTier);
            if (bilinear != null) {
                return bilinear;
            }
            return bestTriangleFromCells(ippLatDeg, tightTier);
        }

        return tryNonRectangularTriangle(ippLatDeg, local);
    }

    private static List<GridCellCandidate> collectValidGridCells(double ippLatDeg, List<LocalIgp> local) {
        List<Double> lats = distinctSorted(local, true);
        List<Double> lons = distinctSorted(local, false);
        List<GridCellCandidate> out = new ArrayList<>();

        for (int i = 0; i < lats.size(); i++) {
            double latLo = lats.get(i);
            if (latLo > ippLatDeg + COORD_MATCH_EPS_DEG) {
                break;
            }
            for (int j = i + 1; j < lats.size(); j++) {
                double latHi = lats.get(j);
                double dLat = latHi - latLo;
                if (dLat < COORD_MATCH_EPS_DEG) {
                    continue;
                }
                double maxLatSpan = maxLatSpanForCell(latLo, latHi);
                if (dLat > maxLatSpan) {
                    break;
                }
                if (latHi < ippLatDeg - COORD_MATCH_EPS_DEG) {
                    continue;
                }
                double maxLonSpan = maxLonSpanForCell(latLo, latHi);

                for (int a = 0; a < lons.size(); a++) {
                    double lonW = lons.get(a);
                    if (lonW > COORD_MATCH_EPS_DEG) {
                        break;
                    }
                    for (int b = a + 1; b < lons.size(); b++) {
                        double lonE = lons.get(b);
                        double dLon = lonE - lonW;
                        if (dLon < COORD_MATCH_EPS_DEG) {
                            continue;
                        }
                        if (dLon > maxLonSpan) {
                            break;
                        }
                        if (lonE < -COORD_MATCH_EPS_DEG) {
                            continue;
                        }

                        LocalIgp sw = findCorner(local, latLo, lonW);
                        LocalIgp se = findCorner(local, latLo, lonE);
                        LocalIgp nw = findCorner(local, latHi, lonW);
                        LocalIgp ne = findCorner(local, latHi, lonE);

                        int present = (sw != null ? 1 : 0) + (se != null ? 1 : 0)
                                + (nw != null ? 1 : 0) + (ne != null ? 1 : 0);
                        if (present < 3) {
                            continue;
                        }
                        if (cellBridgesGridOrHole(latLo, latHi, lonW, lonE, local)) {
                            continue;
                        }

                        int monitored = (isMonitoredCorner(sw) ? 1 : 0)
                                + (isMonitoredCorner(se) ? 1 : 0)
                                + (isMonitoredCorner(nw) ? 1 : 0)
                                + (isMonitoredCorner(ne) ? 1 : 0);
                        double distSum = cornerDist(sw) + cornerDist(se) + cornerDist(nw) + cornerDist(ne);
                        out.add(new GridCellCandidate(
                                latLo, latHi, lonW, lonE, dLat * dLon, distSum,
                                sw, se, nw, ne, present, monitored));
                    }
                }
            }
        }
        return out;
    }

    private static boolean cellBridgesGridOrHole(
            double latLo, double latHi, double lonW, double lonE, List<LocalIgp> local) {
        boolean uniformMidLatBand = isUniformMidLatCell(latLo, latHi);
        boolean hasInterLatLeft = false;
        boolean hasInterLatRight = false;
        boolean hasInterLonBottom = false;
        boolean hasInterLonTop = false;

        for (LocalIgp p : local) {
            if (p.latDeg < latLo - COORD_MATCH_EPS_DEG || p.latDeg > latHi + COORD_MATCH_EPS_DEG
                    || p.relLonDeg < lonW - COORD_MATCH_EPS_DEG || p.relLonDeg > lonE + COORD_MATCH_EPS_DEG) {
                continue;
            }
            boolean onLatLo = Math.abs(p.latDeg - latLo) <= COORD_MATCH_EPS_DEG;
            boolean onLatHi = Math.abs(p.latDeg - latHi) <= COORD_MATCH_EPS_DEG;
            boolean onLonW = Math.abs(p.relLonDeg - lonW) <= COORD_MATCH_EPS_DEG;
            boolean onLonE = Math.abs(p.relLonDeg - lonE) <= COORD_MATCH_EPS_DEG;
            if ((onLatLo || onLatHi) && (onLonW || onLonE)) {
                continue;
            }
            // Strictly interior point (monitored or unmonitored) or unmonitored non-corner edge point
            if ((!onLatLo && !onLatHi && !onLonW && !onLonE) || !p.monitored) {
                return true;
            }
            // In |lat| <= 55° uniform 5°×5° lattice, never skip an intermediate grid row or column
            if (uniformMidLatBand) {
                return true;
            }
            if (!onLatLo && !onLatHi) {
                if (onLonW) {
                    hasInterLatLeft = true;
                }
                if (onLonE) {
                    hasInterLatRight = true;
                }
            }
            if (!onLonW && !onLonE) {
                if (onLatLo) {
                    hasInterLonBottom = true;
                }
                if (onLatHi) {
                    hasInterLonTop = true;
                }
            }
        }
        return (hasInterLatLeft && hasInterLatRight) || (hasInterLonBottom && hasInterLonTop);
    }

    private static double[] bestBilinearFromCells(double ippLatDeg, List<GridCellCandidate> cells) {
        double bestArea = Double.POSITIVE_INFINITY;
        double bestDistSum = Double.POSITIVE_INFINITY;
        double bestVar = Double.NaN;

        for (GridCellCandidate cell : cells) {
            if (cell.monitoredCorners < 4) {
                continue;
            }
            if (cell.area < bestArea - 1e-6
                    || (Math.abs(cell.area - bestArea) <= 1e-6 && cell.distSum < bestDistSum)) {
                double dLon = cell.lonE - cell.lonW;
                double dLat = cell.latHi - cell.latLo;
                double x = clamp01((0.0 - cell.lonW) / dLon);
                double y = clamp01((ippLatDeg - cell.latLo) / dLat);
                double var = (1.0 - x) * (1.0 - y) * cell.sw.giveVar
                        + x * (1.0 - y) * cell.se.giveVar
                        + (1.0 - x) * y * cell.nw.giveVar
                        + x * y * cell.ne.giveVar;
                bestArea = cell.area;
                bestDistSum = cell.distSum;
                bestVar = var;
            }
        }
        return Double.isFinite(bestVar) ? new double[]{bestVar, ceilGiveiForVariance(bestVar)} : null;
    }

    private static double[] bestTriangleFromCells(double ippLatDeg, List<GridCellCandidate> cells) {
        double bestVar = Double.NaN;
        double bestDistSum = Double.POSITIVE_INFINITY;

        for (GridCellCandidate cell : cells) {
            if (cell.monitoredCorners != 3) {
                continue;
            }
            LocalIgp[] tri = new LocalIgp[3];
            int idx = 0;
            if (isMonitoredCorner(cell.sw)) {
                tri[idx++] = cell.sw;
            }
            if (isMonitoredCorner(cell.se)) {
                tri[idx++] = cell.se;
            }
            if (isMonitoredCorner(cell.nw)) {
                tri[idx++] = cell.nw;
            }
            if (isMonitoredCorner(cell.ne)) {
                tri[idx++] = cell.ne;
            }
            if (idx != 3) {
                continue;
            }
            double var = interpolateInTriangle(ippLatDeg, tri[0], tri[1], tri[2]);
            if (Double.isFinite(var) && cell.distSum < bestDistSum) {
                bestDistSum = cell.distSum;
                bestVar = var;
            }
        }
        return Double.isFinite(bestVar) ? new double[]{bestVar, ceilGiveiForVariance(bestVar)} : null;
    }

    private static double[] tryNonRectangularTriangle(double ippLatDeg, List<LocalIgp> local) {
        List<LocalIgp> monitored = new ArrayList<>();
        for (LocalIgp p : local) {
            if (p.monitored) {
                monitored.add(p);
            }
        }
        if (monitored.size() < 3) {
            return null;
        }
        monitored.sort(Comparator.comparingDouble(LocalIgp::distSq));
        int count = Math.min(monitored.size(), MAX_LOCAL_IGPS_FOR_TRIANGLE);

        double bestArea = Double.POSITIVE_INFINITY;
        double bestDistSum = Double.POSITIVE_INFINITY;
        double bestVar = Double.NaN;

        for (int i = 0; i < count; i++) {
            LocalIgp a = monitored.get(i);
            for (int j = i + 1; j < count; j++) {
                LocalIgp b = monitored.get(j);
                for (int k = j + 1; k < count; k++) {
                    LocalIgp c = monitored.get(k);

                    double minLat = Math.min(a.latDeg, Math.min(b.latDeg, c.latDeg));
                    double maxLat = Math.max(a.latDeg, Math.max(b.latDeg, c.latDeg));
                    if (ippLatDeg < minLat - COORD_MATCH_EPS_DEG || ippLatDeg > maxLat + COORD_MATCH_EPS_DEG) {
                        continue;
                    }
                    double maxLatSpan = maxLatSpanForCell(minLat, maxLat);
                    if (maxLat - minLat > maxLatSpan) {
                        continue;
                    }

                    double minLon = Math.min(a.relLonDeg, Math.min(b.relLonDeg, c.relLonDeg));
                    double maxLon = Math.max(a.relLonDeg, Math.max(b.relLonDeg, c.relLonDeg));
                    if (0.0 < minLon - COORD_MATCH_EPS_DEG || 0.0 > maxLon + COORD_MATCH_EPS_DEG) {
                        continue;
                    }
                    double maxLonSpan = maxLonSpanForCell(minLat, maxLat);
                    if (maxLon - minLon > maxLonSpan) {
                        continue;
                    }
                    if (triangleBridgesHoleOrGrid(minLat, maxLat, minLon, maxLon, a, b, c, local)) {
                        continue;
                    }

                    double var = interpolateInTriangle(ippLatDeg, a, b, c);
                    if (!Double.isFinite(var)) {
                        continue;
                    }
                    double area = 0.5 * Math.abs((b.latDeg - c.latDeg) * (a.relLonDeg - c.relLonDeg)
                            + (c.relLonDeg - b.relLonDeg) * (a.latDeg - c.latDeg));
                    double distSum = a.distSq + b.distSq + c.distSq;
                    if (area < bestArea - 1e-6 || (Math.abs(area - bestArea) <= 1e-6 && distSum < bestDistSum)) {
                        bestArea = area;
                        bestDistSum = distSum;
                        bestVar = var;
                    }
                }
            }
        }

        return Double.isFinite(bestVar) ? new double[]{bestVar, ceilGiveiForVariance(bestVar)} : null;
    }

    private static boolean triangleBridgesHoleOrGrid(
            double minLat, double maxLat, double minLon, double maxLon,
            LocalIgp a, LocalIgp b, LocalIgp c, List<LocalIgp> local) {
        boolean uniformMidLat = isUniformMidLatCell(minLat, maxLat);
        for (LocalIgp p : local) {
            if (p == a || p == b || p == c) {
                continue;
            }
            if (p.latDeg < minLat - COORD_MATCH_EPS_DEG || p.latDeg > maxLat + COORD_MATCH_EPS_DEG
                    || p.relLonDeg < minLon - COORD_MATCH_EPS_DEG || p.relLonDeg > maxLon + COORD_MATCH_EPS_DEG) {
                continue;
            }
            if (!p.monitored) {
                // Unmonitored hole inside triangle bounding box (other than an unused 4th corner outside triangle)
                if (barycentricWeights(p.latDeg, p.relLonDeg, a, b, c) != null) {
                    return true;
                }
            } else if (uniformMidLat) {
                boolean strictInterior = p.latDeg > minLat + COORD_MATCH_EPS_DEG
                        && p.latDeg < maxLat - COORD_MATCH_EPS_DEG
                        && p.relLonDeg > minLon + COORD_MATCH_EPS_DEG
                        && p.relLonDeg < maxLon - COORD_MATCH_EPS_DEG;
                if (strictInterior) {
                    return true;
                }
            }
        }
        return false;
    }

    private static double interpolateInTriangle(double ippLatDeg, LocalIgp a, LocalIgp b, LocalIgp c) {
        double[] w = barycentricWeights(ippLatDeg, 0.0, a, b, c);
        if (w == null) {
            return Double.NaN;
        }
        return w[0] * a.giveVar + w[1] * b.giveVar + w[2] * c.giveVar;
    }

    private static double[] barycentricWeights(
            double queryLat, double queryRelLon, LocalIgp a, LocalIgp b, LocalIgp c) {
        double det = (b.latDeg - c.latDeg) * (a.relLonDeg - c.relLonDeg)
                + (c.relLonDeg - b.relLonDeg) * (a.latDeg - c.latDeg);
        if (Math.abs(det) < 1e-6) {
            return null;
        }
        double wA = ((b.latDeg - c.latDeg) * (queryRelLon - c.relLonDeg)
                + (c.relLonDeg - b.relLonDeg) * (queryLat - c.latDeg)) / det;
        double wB = ((c.latDeg - a.latDeg) * (queryRelLon - c.relLonDeg)
                + (a.relLonDeg - c.relLonDeg) * (queryLat - c.latDeg)) / det;
        double wC = 1.0 - wA - wB;
        if (wA < -BARY_EPS || wB < -BARY_EPS || wC < -BARY_EPS) {
            return null;
        }
        double cA = Math.max(0.0, wA);
        double cB = Math.max(0.0, wB);
        double cC = Math.max(0.0, wC);
        double sumW = cA + cB + cC;
        if (sumW <= 0.0) {
            return null;
        }
        return new double[]{cA / sumW, cB / sumW, cC / sumW};
    }

    private static boolean isUniformMidLatCell(double latLo, double latHi) {
        return Math.abs(latLo) <= MID_LAT_BOUNDARY_DEG + COORD_MATCH_EPS_DEG
                && Math.abs(latHi) <= MID_LAT_BOUNDARY_DEG + COORD_MATCH_EPS_DEG;
    }

    private static double maxLatSpanForCell(double latLo, double latHi) {
        return isUniformMidLatCell(latLo, latHi) ? MAX_CELL_SPAN_LAT_MID_DEG : MAX_CELL_SPAN_LAT_HIGH_DEG;
    }

    private static double maxLonSpanForCell(double latLo, double latHi) {
        if (Math.abs(latLo) >= 75.0 - COORD_MATCH_EPS_DEG || Math.abs(latHi) >= 75.0 - COORD_MATCH_EPS_DEG) {
            return MAX_CELL_SPAN_LON_POLAR_DEG;
        }
        return isUniformMidLatCell(latLo, latHi) ? MAX_CELL_SPAN_LON_MID_DEG : MAX_CELL_SPAN_LON_HIGH_DEG;
    }

    private static boolean isMonitoredCorner(LocalIgp p) {
        return p != null && p.monitored;
    }

    private static double cornerDist(LocalIgp p) {
        return p != null ? p.distSq : 0.0;
    }

    private static List<Double> distinctSorted(List<LocalIgp> local, boolean byLat) {
        double[] raw = new double[local.size()];
        for (int i = 0; i < local.size(); i++) {
            raw[i] = byLat ? local.get(i).latDeg : local.get(i).relLonDeg;
        }
        Arrays.sort(raw);
        List<Double> out = new ArrayList<>(raw.length);
        for (double v : raw) {
            if (out.isEmpty() || v - out.get(out.size() - 1) > COORD_MATCH_EPS_DEG) {
                out.add(v);
            }
        }
        return out;
    }

    private static LocalIgp findCorner(List<LocalIgp> local, double targetLat, double targetRelLon) {
        for (LocalIgp p : local) {
            if (Math.abs(p.latDeg - targetLat) <= COORD_MATCH_EPS_DEG
                    && Math.abs(p.relLonDeg - targetRelLon) <= COORD_MATCH_EPS_DEG) {
                return p;
            }
        }
        return null;
    }

    private static int ceilGiveiForVariance(double varianceM2) {
        for (int g = 0; g < GIVE_VARIANCE_METERS2.length; g++) {
            if (GIVE_VARIANCE_METERS2[g] + 1e-12 >= varianceM2) {
                return g;
            }
        }
        return GIVE_VARIANCE_METERS2.length - 1;
    }

    private static double wrapDelta180(double deltaDeg) {
        return ((deltaDeg + 180.0) % 360.0 + 360.0) % 360.0 - 180.0;
    }

    private static double clamp01(double v) {
        return Math.max(0.0, Math.min(1.0, v));
    }
}
