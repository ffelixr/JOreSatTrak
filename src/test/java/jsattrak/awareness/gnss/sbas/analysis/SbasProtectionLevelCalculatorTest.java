package jsattrak.awareness.gnss.sbas.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import jsattrak.awareness.gnss.GnssConstellation;
import jsattrak.awareness.gnss.GnssDisplayStatus;
import jsattrak.awareness.gnss.geometry.GnssDopCalculator;
import jsattrak.awareness.gnss.geometry.GnssObserverPosition;
import jsattrak.awareness.gnss.geometry.GnssOrbitSource;
import jsattrak.awareness.gnss.geometry.SatelliteSkyPoint;
import jsattrak.awareness.gnss.ionosphere.SpaceWeatherSnapshot.DisturbanceLevel;
import jsattrak.awareness.gnss.sbas.SbasAlertLimitProfile;
import jsattrak.awareness.gnss.sbas.SbasCatalogSeed;
import jsattrak.awareness.gnss.sbas.SbasIntegrityMode;
import jsattrak.awareness.gnss.sbas.SbasSystem;
import jsattrak.awareness.gnss.sbas.io.SbasCorrectionSnapshot;
import jsattrak.awareness.gnss.sbas.io.SbasFastCorrection;
import jsattrak.awareness.gnss.sbas.io.SbasIgpPoint;
import jsattrak.awareness.gnss.sbas.io.SbasTrainingScenarios;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SbasProtectionLevelCalculatorTest {

    private static final long EPOCH_MILLIS = Instant.parse("2028-05-10T15:00:00Z").toEpochMilli();
    private static final GnssObserverPosition MADRID = new GnssObserverPosition("Madrid", 40.42, -3.70, 650.0);

    @Test
    void exactDo229UdreiGiveiLutsAndObliquityFactor() {
        assertEquals(0.052, SbasProtectionLevelCalculator.udreSigmaMeters(0), 1e-9);
        assertEquals(0.6096, SbasProtectionLevelCalculator.udreSigmaMeters(5), 1e-9);
        assertEquals(45.72, SbasProtectionLevelCalculator.udreSigmaMeters(13), 1e-9);
        assertTrue(Double.isNaN(SbasProtectionLevelCalculator.udreSigmaMeters(14)));
        assertTrue(Double.isNaN(SbasProtectionLevelCalculator.udreSigmaMeters(15)));
        assertTrue(Double.isNaN(SbasProtectionLevelCalculator.udreSigmaMeters(-1)));
        assertTrue(Double.isNaN(SbasProtectionLevelCalculator.udreSigmaMeters(16)));

        assertEquals(0.0084, SbasProtectionLevelCalculator.giveVarianceMeters2(0), 1e-9);
        assertEquals(0.5322, SbasProtectionLevelCalculator.giveVarianceMeters2(7), 1e-9);
        assertEquals(187.08, SbasProtectionLevelCalculator.giveVarianceMeters2(14), 1e-9);
        assertTrue(Double.isNaN(SbasProtectionLevelCalculator.giveVarianceMeters2(15)));
        assertTrue(Double.isNaN(SbasProtectionLevelCalculator.giveVarianceMeters2(-1)));
        assertTrue(Double.isNaN(SbasProtectionLevelCalculator.giveVarianceMeters2(16)));

        assertEquals(1.0, SbasProtectionLevelCalculator.ionosphericObliquity(90.0), 1e-9);
        double fpp5 = SbasProtectionLevelCalculator.ionosphericObliquity(5.0);
        assertTrue(fpp5 >= 2.9 && fpp5 <= 3.2, "Expected F_pp(5°) in [2.9, 3.2], got " + fpp5);
        assertTrue(Double.isNaN(SbasProtectionLevelCalculator.ionosphericObliquity(Double.NaN)));

        // Tropospheric & airborne error terms
        double tropo30 = SbasProtectionLevelCalculator.tropoSigmaMeters(30.0);
        assertEquals(0.12 * 1.001 / Math.sqrt(0.002001 + 0.25), tropo30, 1e-9);
        double air30 = SbasProtectionLevelCalculator.airborneSigmaMeters(30.0);
        double expectedNoise = 0.15 + 0.43 * Math.exp(-30.0 / 6.9);
        double expectedMp = 0.13 + 0.53 * Math.exp(-30.0 / 10.0);
        assertEquals(Math.hypot(expectedNoise, expectedMp), air30, 1e-9);
    }

    @Test
    void computesNominalEgnosLpv200SolutionForMadridSymmetricSky() {
        SbasCatalogSeed seed = SbasCatalogSeed.loadDefault();
        List<SatelliteSkyPoint> sky = symmetricEightGpsSky();

        SbasProtectionLevelSolution sol = SbasProtectionLevelCalculator.computePointSolution(
                EPOCH_MILLIS,
                MADRID,
                SbasSystem.EGNOS,
                SbasAlertLimitProfile.LPV_200,
                SbasIntegrityMode.NOMINAL_SDD,
                null,
                sky,
                seed,
                DisturbanceLevel.QUIET,
                5.0,
                false);

        assertTrue(sol.available());
        assertEquals("", sol.unavailableReason());
        assertEquals(8, sol.validSvCount());
        assertEquals(8, sol.totalSvCount());
        assertFalse(sol.stormCoupled());
        assertEquals("LPV-200", sol.coverageTier());
        assertTrue(sol.hplMeters() > 0.0 && sol.hplMeters() < 40.0, "HPL=" + sol.hplMeters());
        assertTrue(sol.vplMeters() > 0.0 && sol.vplMeters() < 35.0, "VPL=" + sol.vplMeters());
        assertTrue(sol.isProfileSatisfied(SbasAlertLimitProfile.LPV_200));
        assertTrue(sol.isProfileSatisfied(SbasAlertLimitProfile.APV_I));
        assertTrue(sol.isProfileSatisfied(SbasAlertLimitProfile.NPA));
        assertEquals(8, sol.satelliteEntries().size());
        assertTrue(sol.satelliteEntries().stream().allMatch(SbasSatelliteVarianceEntry::included));
    }

    @Test
    void enforcesMt0TestModeUdrei14UnmonitoredIppAndNonGpsExclusionGates() {
        SbasCatalogSeed seed = SbasCatalogSeed.loadDefault();
        List<SatelliteSkyPoint> baseSky = new ArrayList<>(symmetricEightGpsSky());
        // Add a Galileo satellite which must be excluded by L1 SBAS GPS-only rule
        baseSky.add(new SatelliteSkyPoint(
                "E11", GnssConstellation.GALILEO, GnssDisplayStatus.OPERATIONAL,
                60.0, 50.0, true, true, GnssOrbitSource.BRDC));

        // 1. MT 0 Test Mode -> strictly unavailable with reason mentioning MT 0
        SbasCorrectionSnapshot mt0Snap = new SbasCorrectionSnapshot(
                121, SbasSystem.EGNOS, EPOCH_MILLIS, true, 1, 1,
                buildFastMap(8, 4, -1), Map.of(), buildEuropeIgpGrid(6, true),
                Map.of(0, 1), 1, 0, "Test MT0");
        SbasProtectionLevelSolution mt0Sol = SbasProtectionLevelCalculator.computePointSolution(
                EPOCH_MILLIS, MADRID, SbasSystem.EGNOS, SbasAlertLimitProfile.LPV_200,
                SbasIntegrityMode.EMS_DECODED, mt0Snap, baseSky, seed,
                DisturbanceLevel.QUIET, 5.0, false);
        assertFalse(mt0Sol.available());
        assertTrue(mt0Sol.unavailableReason().contains("MT 0"),
                "Reason must mention MT 0, got: " + mt0Sol.unavailableReason());
        assertTrue(Double.isNaN(mt0Sol.hplMeters()));
        assertTrue(Double.isNaN(mt0Sol.vplMeters()));

        // 2. G01 with UDREI=14 and G02 whose 350km IPP has < 3 monitored IGPs
        // G02 is at az=45°, el=20° -> 350km IPP near (44.8°, +1.8°).
        // Provide IGPs only in [-15..0] lon and [30..43] lat so G02's IPP is outside,
        // while keeping G03..G08 (west/south/high el) well covered.
        Map<String, SbasFastCorrection> fastMap = new LinkedHashMap<>();
        fastMap.put("G01", new SbasFastCorrection("G01", 0.5, 14, 1, EPOCH_MILLIS));
        for (int i = 2; i <= 8; i++) {
            String prn = String.format("G%02d", i);
            fastMap.put(prn, new SbasFastCorrection(prn, 0.5, 4, 1, EPOCH_MILLIS));
        }

        // Put G02 far north-east (az=45°, el=15° -> IPP ~ (46.5°, +5.1°)) and G03..G08 near Madrid
        List<SatelliteSkyPoint> customSky = List.of(
                new SatelliteSkyPoint("G01", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                        180.0, 55.0, true, true, GnssOrbitSource.BRDC),
                new SatelliteSkyPoint("G02", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                        45.0, 15.0, true, true, GnssOrbitSource.BRDC),
                new SatelliteSkyPoint("G03", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                        90.0, 50.0, true, true, GnssOrbitSource.BRDC),
                new SatelliteSkyPoint("G04", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                        150.0, 45.0, true, true, GnssOrbitSource.BRDC),
                new SatelliteSkyPoint("G05", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                        210.0, 35.0, true, true, GnssOrbitSource.BRDC),
                new SatelliteSkyPoint("G06", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                        270.0, 60.0, true, true, GnssOrbitSource.BRDC),
                new SatelliteSkyPoint("G07", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                        320.0, 40.0, true, true, GnssOrbitSource.BRDC),
                new SatelliteSkyPoint("G08", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                        15.0, 75.0, true, true, GnssOrbitSource.BRDC),
                new SatelliteSkyPoint("E11", GnssConstellation.GALILEO, GnssDisplayStatus.OPERATIONAL,
                        60.0, 50.0, true, true, GnssOrbitSource.BRDC)
        );
        // Only cover lat [30..45], lon [-15..0] (so G02 IPP at ~ (46.5°, +5.1°) has < 3 surrounding IGPs;
        // also include a single GIVEI=14 IGP at (45, 5) and a GIVEI=15 / NaN IGP at (50, 5) so < 3 monitored)
        List<SbasIgpPoint> partialIgps = new ArrayList<>();
        int idx = 1;
        for (double lat = 30.0; lat <= 45.0; lat += 5.0) {
            for (double lon = -15.0; lon <= 0.0; lon += 5.0) {
                partialIgps.add(new SbasIgpPoint(4, idx++, lat, lon, 2.0, 5, EPOCH_MILLIS));
            }
        }
        partialIgps.add(new SbasIgpPoint(4, idx++, 45.0, 5.0, 2.0, 6, EPOCH_MILLIS));
        partialIgps.add(new SbasIgpPoint(4, idx++, 50.0, 5.0, Double.NaN, 6, EPOCH_MILLIS)); // invalid NaN delay
        partialIgps.add(new SbasIgpPoint(4, idx++, 50.0, 10.0, 2.0, 15, EPOCH_MILLIS)); // GIVEI=15 not monitored

        SbasCorrectionSnapshot emsSnap = new SbasCorrectionSnapshot(
                123, SbasSystem.EGNOS, EPOCH_MILLIS, false, 1, 1,
                fastMap, Map.of(), partialIgps, Map.of(1, 1, 2, 1, 18, 1, 26, 1), 4, 0, "Test EMS");

        SbasProtectionLevelSolution emsSol = SbasProtectionLevelCalculator.computePointSolution(
                EPOCH_MILLIS, MADRID, SbasSystem.EGNOS, SbasAlertLimitProfile.LPV_200,
                SbasIntegrityMode.EMS_DECODED, emsSnap, customSky, seed,
                DisturbanceLevel.QUIET, 5.0, false);

        assertTrue(emsSol.available());
        assertEquals(6, emsSol.validSvCount());

        SbasSatelliteVarianceEntry g01Entry = findEntry(emsSol, "G01");
        assertFalse(g01Entry.included());
        assertTrue(g01Entry.exclusionReason().contains("UDREI >= 14"),
                "G01 reason must mention UDREI >= 14, got: " + g01Entry.exclusionReason());

        SbasSatelliteVarianceEntry g02Entry = findEntry(emsSol, "G02");
        assertFalse(g02Entry.included());
        assertTrue(g02Entry.exclusionReason().contains("Unmonitored IPP"),
                "G02 reason must mention Unmonitored IPP, got: " + g02Entry.exclusionReason());

        SbasSatelliteVarianceEntry e11Entry = findEntry(emsSol, "E11");
        assertFalse(e11Entry.included());

        // 3. Dropping valid SVs below 4 yields available == false and hplMeters = NaN
        List<SatelliteSkyPoint> onlyFiveWithTwoExcluded = List.of(
                customSky.get(0), // G01 excluded UDREI=14
                customSky.get(1), // G02 excluded Unmonitored IPP
                customSky.get(2), // G03 valid
                customSky.get(3), // G04 valid
                customSky.get(4)  // G05 valid -> only 3 valid SVs
        );
        SbasProtectionLevelSolution underDetermined = SbasProtectionLevelCalculator.computePointSolution(
                EPOCH_MILLIS, MADRID, SbasSystem.EGNOS, SbasAlertLimitProfile.LPV_200,
                SbasIntegrityMode.EMS_DECODED, emsSnap, onlyFiveWithTwoExcluded, seed,
                DisturbanceLevel.QUIET, 5.0, false);
        assertFalse(underDetermined.available());
        assertEquals(3, underDetermined.validSvCount());
        assertTrue(Double.isNaN(underDetermined.hplMeters()));
        assertTrue(Double.isNaN(underDetermined.vplMeters()));
        assertFalse(underDetermined.isProfileSatisfied(SbasAlertLimitProfile.LPV_200));
    }

    @Test
    void couplesLayer4IonosphericStormIntoNominalSddVpl() {
        SbasCatalogSeed seed = SbasCatalogSeed.loadDefault();
        List<SatelliteSkyPoint> sky = symmetricEightGpsSky();

        SbasProtectionLevelSolution quietSol = SbasProtectionLevelCalculator.computePointSolution(
                EPOCH_MILLIS, MADRID, SbasSystem.EGNOS, SbasAlertLimitProfile.LPV_200,
                SbasIntegrityMode.NOMINAL_SDD, null, sky, seed,
                DisturbanceLevel.QUIET, 5.0, false);
        SbasProtectionLevelSolution stormSol = SbasProtectionLevelCalculator.computePointSolution(
                EPOCH_MILLIS, MADRID, SbasSystem.EGNOS, SbasAlertLimitProfile.LPV_200,
                SbasIntegrityMode.NOMINAL_SDD, null, sky, seed,
                DisturbanceLevel.SEVERE_STORM, 5.0, false);

        assertTrue(quietSol.available());
        assertFalse(quietSol.stormCoupled());
        assertTrue(stormSol.available());
        assertTrue(stormSol.stormCoupled());
        assertTrue(stormSol.vplMeters() > quietSol.vplMeters() * 1.5,
                "Expected storm VPL (" + stormSol.vplMeters() + ") >> quiet VPL (" + quietSol.vplMeters() + ")");
        assertTrue(stormSol.hplMeters() > quietSol.hplMeters() * 1.5);
    }

    @Test
    void rejectsOutsideCoverageAndSingularCoplanarGeometry() {
        SbasCatalogSeed seed = SbasCatalogSeed.loadDefault();
        List<SatelliteSkyPoint> sky = symmetricEightGpsSky();

        // 1. Antarctica (-80°, 0°) under EGNOS NOMINAL_SDD
        GnssObserverPosition antarctica = new GnssObserverPosition("Antarctica", -80.0, 0.0, 0.0);
        SbasProtectionLevelSolution outsideSol = SbasProtectionLevelCalculator.computePointSolution(
                EPOCH_MILLIS, antarctica, SbasSystem.EGNOS, SbasAlertLimitProfile.LPV_200,
                SbasIntegrityMode.NOMINAL_SDD, null, sky, seed,
                DisturbanceLevel.QUIET, 5.0, false);
        assertFalse(outsideSol.available());
        assertEquals("Outside EGNOS coverage", outsideSol.unavailableReason());
        assertTrue(Double.isNaN(outsideSol.hplMeters()));
        assertTrue(Double.isNaN(outsideSol.vplMeters()));
        assertFalse(SbasAlertLimitProfile.LPV_200.isSatisfiedBy(outsideSol.hplMeters(), outsideSol.vplMeters()));

        // 2. Co-planar satellites at identical elevation 15° (rank-3 design matrix)
        List<SatelliteSkyPoint> coplanarSky = List.of(
                new SatelliteSkyPoint("G01", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                        0.0, 15.0, true, true, GnssOrbitSource.BRDC),
                new SatelliteSkyPoint("G02", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                        90.0, 15.0, true, true, GnssOrbitSource.BRDC),
                new SatelliteSkyPoint("G03", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                        180.0, 15.0, true, true, GnssOrbitSource.BRDC),
                new SatelliteSkyPoint("G04", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                        270.0, 15.0, true, true, GnssOrbitSource.BRDC)
        );
        SbasProtectionLevelSolution singularSol = SbasProtectionLevelCalculator.computePointSolution(
                EPOCH_MILLIS, MADRID, SbasSystem.EGNOS, SbasAlertLimitProfile.LPV_200,
                SbasIntegrityMode.NOMINAL_SDD, null, coplanarSky, seed,
                DisturbanceLevel.QUIET, 5.0, false);
        assertFalse(singularSol.available());
        assertTrue(Double.isNaN(singularSol.hplMeters()));
        assertTrue(Double.isNaN(singularSol.vplMeters()));
        assertFalse(singularSol.isProfileSatisfied(SbasAlertLimitProfile.NPA));
        assertFalse(SbasAlertLimitProfile.NPA.isSatisfiedBy(singularSol.hplMeters(), singularSol.vplMeters()));
    }

    @Test
    void supportsAntimeridianIgpInterpolationThreeIgpTriangleAndBundledScenarios() throws Exception {
        // 1. Antimeridian ±180° wrap IGP interpolation + 3-IGP triangle fallback
        // Observer at (52.0°N, 179.0°E), satellite east at (el=45°, az=90°) -> IPP near (52.0°N, -177.8°)
        double[] ippTest = SbasProtectionLevelCalculator.computeIppLatLon(52.0, 179.0, 90.0, 45.0);
        assertTrue(ippTest[1] < -170.0, "Expected IPP wrapped across +180° to negative lon, got " + ippTest[1]);

        // 4 IGPs across ±180°: (50, 175), (50, -175), (55, 175), (55, -175) -> wait: 10° lon span around ±180°
        List<SbasIgpPoint> antimeridianIgps = List.of(
                new SbasIgpPoint(8, 1, 50.0, 175.0, 1.5, 4, EPOCH_MILLIS),
                new SbasIgpPoint(0, 1, 50.0, -175.0, 1.5, 4, EPOCH_MILLIS),
                new SbasIgpPoint(8, 2, 55.0, 175.0, 1.5, 4, EPOCH_MILLIS),
                new SbasIgpPoint(0, 2, 55.0, -175.0, 1.5, 4, EPOCH_MILLIS)
        );
        double[] interp4 = SbasProtectionLevelCalculator.interpolateGiveVariance(
                52.5, -179.0, antimeridianIgps);
        assertNotNull(interp4, "4-IGP bilinear interpolation must wrap cleanly across ±180°");
        assertEquals(SbasProtectionLevelCalculator.giveVarianceMeters2(4), interp4[0], 1e-9);

        // 3-IGP triangle fallback (remove NE corner (55, -175), query inside SW triangle (51.0, 177.0))
        List<SbasIgpPoint> triIgps = List.of(
                new SbasIgpPoint(8, 1, 50.0, 175.0, 1.5, 4, EPOCH_MILLIS),
                new SbasIgpPoint(0, 1, 50.0, -175.0, 1.5, 6, EPOCH_MILLIS),
                new SbasIgpPoint(8, 2, 55.0, 175.0, 1.5, 5, EPOCH_MILLIS)
        );
        double[] interpTriInside = SbasProtectionLevelCalculator.interpolateGiveVariance(51.0, 177.0, triIgps);
        assertNotNull(interpTriInside, "3-IGP triangle inside SW half must interpolate");
        assertTrue(Double.isFinite(interpTriInside[0]));
        double[] interpTriOutside = SbasProtectionLevelCalculator.interpolateGiveVariance(54.5, -176.0, triIgps);
        assertEquals(null, interpTriOutside, "Point in missing NE corner half must be Unmonitored");

        // 2. Verify bundled training scenarios integrate cleanly with SbasProtectionLevelCalculator
        SbasCatalogSeed seed = SbasCatalogSeed.loadDefault();
        SbasTrainingScenarios.TrainingScenarioBundle egnosNom =
                SbasTrainingScenarios.loadScenario(SbasTrainingScenarios.ScenarioId.EGNOS_NOMINAL_EUROPE, EPOCH_MILLIS);
        List<SatelliteSkyPoint> nomSky = toSkyPoints(egnosNom.fallbackSkyPoints());
        SbasProtectionLevelSolution nomSol = SbasProtectionLevelCalculator.computePointSolution(
                EPOCH_MILLIS, egnosNom.observer(), SbasSystem.EGNOS, SbasAlertLimitProfile.LPV_200,
                SbasIntegrityMode.TRAINING_SCENARIO, egnosNom.snapshotsByPrn().get(123),
                nomSky, seed, DisturbanceLevel.QUIET, 5.0, false);
        assertTrue(nomSol.available());
        assertTrue(nomSol.hplMeters() < 40.0, "Training EGNOS Nominal HPL=" + nomSol.hplMeters());
        assertTrue(nomSol.vplMeters() < 35.0, "Training EGNOS Nominal VPL=" + nomSol.vplMeters());
        assertTrue(nomSol.isProfileSatisfied(SbasAlertLimitProfile.LPV_200));

        SbasTrainingScenarios.TrainingScenarioBundle egnosStorm =
                SbasTrainingScenarios.loadScenario(SbasTrainingScenarios.ScenarioId.EGNOS_STORM_DEGRADED, EPOCH_MILLIS);
        List<SatelliteSkyPoint> stormSky = toSkyPoints(egnosStorm.fallbackSkyPoints());
        SbasProtectionLevelSolution stormPrn121 = SbasProtectionLevelCalculator.computePointSolution(
                EPOCH_MILLIS, egnosStorm.observer(), SbasSystem.EGNOS, SbasAlertLimitProfile.LPV_200,
                SbasIntegrityMode.TRAINING_SCENARIO, egnosStorm.snapshotsByPrn().get(121),
                stormSky, seed, DisturbanceLevel.QUIET, 5.0, false);
        assertFalse(stormPrn121.available(), "PRN 121 is MT 0");

        SbasProtectionLevelSolution stormPrn123 = SbasProtectionLevelCalculator.computePointSolution(
                EPOCH_MILLIS, egnosStorm.observer(), SbasSystem.EGNOS, SbasAlertLimitProfile.LPV_200,
                SbasIntegrityMode.TRAINING_SCENARIO, egnosStorm.snapshotsByPrn().get(123),
                stormSky, seed, DisturbanceLevel.QUIET, 5.0, false);
        assertTrue(stormPrn123.available());
        assertTrue(stormPrn123.vplMeters() > 35.0,
                "Training EGNOS Storm must exceed LPV-200 VAL=35m, got VPL=" + stormPrn123.vplMeters());
        assertFalse(stormPrn123.isProfileSatisfied(SbasAlertLimitProfile.LPV_200));

        SbasTrainingScenarios.TrainingScenarioBundle waasNom =
                SbasTrainingScenarios.loadScenario(SbasTrainingScenarios.ScenarioId.WAAS_NOMINAL_NORTH_AMERICA, EPOCH_MILLIS);
        List<SatelliteSkyPoint> waasSky = toSkyPoints(waasNom.fallbackSkyPoints());
        SbasProtectionLevelSolution waasSol = SbasProtectionLevelCalculator.computePointSolution(
                EPOCH_MILLIS, waasNom.observer(), SbasSystem.WAAS, SbasAlertLimitProfile.LPV_200,
                SbasIntegrityMode.TRAINING_SCENARIO, waasNom.snapshotsByPrn().get(131),
                waasSky, seed, DisturbanceLevel.QUIET, 5.0, false);
        assertTrue(waasSol.available());
        assertTrue(waasSol.isProfileSatisfied(SbasAlertLimitProfile.LPV_200));

        // 3. Training EMS grid illuminates Europe only where IGPs cover IPPs
        SbasAvailabilityGrid trainingGrid = SbasProtectionLevelCalculator.computeAvailabilityGrid(
                EPOCH_MILLIS, SbasSystem.EGNOS, SbasAlertLimitProfile.LPV_200,
                SbasIntegrityMode.TRAINING_SCENARIO, egnosNom.snapshotsByPrn().get(123),
                seed, DisturbanceLevel.QUIET, 5.0, true);
        assertTrue(trainingGrid.isProfileSatisfiedAt(SbasAlertLimitProfile.LPV_200, 40.42, -3.70));
        assertFalse(trainingGrid.isAvailableAt(39.10, -94.58));
    }

    @Test
    void computesGlobal5x5AvailabilityGridAndRendersRgbaImage() {
        SbasCatalogSeed seed = SbasCatalogSeed.loadDefault();
        // Build 8 MEO-altitude ECEF satellites around a European / global shell so Madrid has good geometry
        double[] obsEcef = GnssDopCalculator.geodeticToEcef(MADRID.latDeg(), MADRID.lonDeg(), MADRID.altMeters());
        List<GnssDopCalculator.CandidateSatellite> candidates = new ArrayList<>();
        double[][] azEl = {
                {25.0, 58.0}, {78.0, 34.0}, {135.0, 49.0}, {192.0, 24.0},
                {242.0, 62.0}, {295.0, 38.0}, {335.0, 22.0}, {112.0, 74.0}
        };
        for (int i = 0; i < azEl.length; i++) {
            double[] satEcef = enuOffsetFromObserver(
                    MADRID.latDeg(), MADRID.lonDeg(), obsEcef, azEl[i][0], azEl[i][1], 20_200_000.0);
            candidates.add(new GnssDopCalculator.CandidateSatellite(
                    String.format("G%02d", i + 1),
                    GnssConstellation.GPS,
                    GnssDisplayStatus.OPERATIONAL,
                    GnssOrbitSource.BRDC,
                    satEcef[0], satEcef[1], satEcef[2]));
        }

        SbasAvailabilityGrid grid = SbasProtectionLevelCalculator.computeAvailabilityGrid(
                EPOCH_MILLIS,
                SbasSystem.EGNOS,
                SbasAlertLimitProfile.LPV_200,
                SbasIntegrityMode.NOMINAL_SDD,
                null,
                candidates,
                seed,
                DisturbanceLevel.QUIET,
                5.0,
                false);

        assertEquals(36, grid.getLatRows());
        assertEquals(72, grid.getLonCols());
        assertEquals(5.0, grid.getResolutionDeg(), 1e-6);

        double madridHpl = grid.getHplAt(MADRID.latDeg(), MADRID.lonDeg());
        double madridVpl = grid.getVplAt(MADRID.latDeg(), MADRID.lonDeg());
        assertTrue(Double.isFinite(madridHpl) && madridHpl < 40.0);
        assertTrue(Double.isFinite(madridVpl) && madridVpl < 35.0);
        assertTrue(grid.isProfileSatisfiedAt(SbasAlertLimitProfile.LPV_200, MADRID.latDeg(), MADRID.lonDeg()));

        assertTrue(Double.isNaN(grid.getHplAt(-80.0, 0.0)));
        assertFalse(grid.isProfileSatisfiedAt(SbasAlertLimitProfile.LPV_200, -80.0, 0.0));

        BufferedImage img = grid.renderRgbaImage(SbasAlertLimitProfile.LPV_200, 0.5);
        assertEquals(72, img.getWidth());
        assertEquals(36, img.getHeight());
        // Madrid row/col pixel must have non-zero alpha
        int madridRow = (int) Math.floor((90.0 - MADRID.latDeg()) / 5.0);
        int madridCol = (int) Math.floor((MADRID.lonDeg() + 180.0) / 5.0);
        assertTrue(((img.getRGB(madridCol, madridRow) >>> 24) & 0xFF) > 0);
        // Antarctica pixel outside coverage must be fully transparent
        int antRow = (int) Math.floor((90.0 - (-80.0)) / 5.0);
        int antCol = (int) Math.floor((0.0 + 180.0) / 5.0);
        assertEquals(0, (img.getRGB(antCol, antRow) >>> 24) & 0xFF);
    }

    @Test
    void handlesNpaProfileTimelineSweepAndIllustrativeGrid() {
        SbasCatalogSeed seed = SbasCatalogSeed.loadDefault();
        List<SatelliteSkyPoint> sky = symmetricEightGpsSky();

        // NPA profile: K_H = 6.18, VPL = NaN, while perProfilePass still accurately reports LPV_200
        SbasProtectionLevelSolution npaSol = SbasProtectionLevelCalculator.computePointSolution(
                EPOCH_MILLIS, MADRID, SbasSystem.EGNOS, SbasAlertLimitProfile.NPA,
                SbasIntegrityMode.NOMINAL_SDD, null, sky, seed, DisturbanceLevel.QUIET, 5.0, false);
        assertTrue(npaSol.available());
        assertTrue(Double.isNaN(npaSol.vplMeters()), "NPA has no VAL / K_V so VPL must be NaN");
        assertTrue(Double.isFinite(npaSol.lpv200HplMeters()));
        assertTrue(Double.isFinite(npaSol.lpv200VplMeters()));
        assertEquals(
                npaSol.lpv200HplMeters() * (SbasAlertLimitProfile.NPA.kh() / SbasAlertLimitProfile.LPV_200.kh()),
                npaSol.hplMeters(),
                1e-9);
        assertTrue(npaSol.isAlertProfileSatisfied());
        assertTrue(npaSol.isProfileSatisfied(SbasAlertLimitProfile.LPV_200));

        // 24h timeline: 145 samples at 10-minute intervals around EPOCH_MILLIS
        List<SbasTimelineSample> timeline = SbasProtectionLevelCalculator.compute24hTimeline(
                EPOCH_MILLIS, MADRID, SbasSystem.EGNOS, SbasAlertLimitProfile.LPV_200,
                SbasIntegrityMode.NOMINAL_SDD, null, epoch -> sky, seed, DisturbanceLevel.QUIET, 5.0, false);
        assertEquals(SbasProtectionLevelCalculator.SERIES_SAMPLE_COUNT, timeline.size());
        assertEquals(EPOCH_MILLIS - SbasProtectionLevelCalculator.SERIES_LOOKBACK_MILLIS, timeline.get(0).epochMillis());
        assertEquals(
                SbasProtectionLevelCalculator.SERIES_STEP_MILLIS,
                timeline.get(1).epochMillis() - timeline.get(0).epochMillis());
        assertTrue(timeline.stream().allMatch(s -> s.available() && s.lpv200Available() && s.apvIAvailable()));

        // Global illustrative grid with system == null covers EGNOS & WAAS regions, leaves oceans transparent
        SbasAvailabilityGrid allSystemsGrid = SbasProtectionLevelCalculator.computeAvailabilityGrid(
                EPOCH_MILLIS, null, SbasAlertLimitProfile.LPV_200,
                SbasIntegrityMode.NOMINAL_SDD, null, seed, DisturbanceLevel.QUIET, 5.0, true);
        assertTrue(allSystemsGrid.isProfileSatisfiedAt(SbasAlertLimitProfile.LPV_200, 40.42, -3.70));
        assertTrue(allSystemsGrid.isProfileSatisfiedAt(SbasAlertLimitProfile.LPV_200, 39.10, -94.58));
        assertFalse(allSystemsGrid.isAvailableAt(-80.0, 0.0));
    }

    @Test
    void doesNotBridgeAcrossExplicitGivei15OrNanGridHolesAndGuardsNullPrnId() {
        // Build 5°x5° European IGP grid [30..55] x [-15..10] with GIVEI=1 at lon=-5, GIVEI=4 elsewhere,
        // distinct GIVEIs on (40,5)=5, (45,0)=6, (45,5)=7, and explicit hole (40,0) GIVEI=15.
        List<SbasIgpPoint> gridWithGivei15Hole = new ArrayList<>();
        int idx = 1;
        for (double lat = 30.0; lat <= 55.0; lat += 5.0) {
            for (double lon = -15.0; lon <= 10.0; lon += 5.0) {
                int givei = 4;
                if (lat == 40.0 && lon == 0.0) {
                    givei = 15;
                } else if (lon == -5.0) {
                    givei = 1;
                } else if (lat == 40.0 && lon == 5.0) {
                    givei = 5;
                } else if (lat == 45.0 && lon == 0.0) {
                    givei = 6;
                } else if (lat == 45.0 && lon == 5.0) {
                    givei = 7;
                }
                gridWithGivei15Hole.add(new SbasIgpPoint(4, idx++, lat, lon, 2.0, givei, EPOCH_MILLIS));
            }
        }

        // (41.0, 1.0) is in the unmonitored SW half adjacent to (40,0) GIVEI=15 -> MUST be Unmonitored (null)
        assertNull(
                SbasProtectionLevelCalculator.interpolateGiveVariance(41.0, 1.0, gridWithGivei15Hole),
                "IPP at (41.0, 1.0) outside triangle (40,5)-(45,0)-(45,5) must not bridge across (40,0) GIVEI=15");

        // (43.0, 3.0) is inside the 3-IGP triangle (40,5)-(45,0)-(45,5) with weights (0.4, 0.4, 0.2)
        double[] tri43_3 = SbasProtectionLevelCalculator.interpolateGiveVariance(43.0, 3.0, gridWithGivei15Hole);
        assertNotNull(tri43_3, "IPP at (43.0, 3.0) must resolve via 3-IGP triangle (40,5)-(45,0)-(45,5)");
        double expectedTriVar = 0.4 * SbasProtectionLevelCalculator.giveVarianceMeters2(5)
                + 0.4 * SbasProtectionLevelCalculator.giveVarianceMeters2(6)
                + 0.2 * SbasProtectionLevelCalculator.giveVarianceMeters2(7);
        assertEquals(expectedTriVar, tri43_3[0], 1e-9);

        // Same hole encoded with finite GIVEI=4 but NaN vertical delay must behave identically
        List<SbasIgpPoint> gridWithNanHole = new ArrayList<>();
        for (SbasIgpPoint p : gridWithGivei15Hole) {
            if (p.latDeg() == 40.0 && p.lonDeg() == 0.0) {
                gridWithNanHole.add(new SbasIgpPoint(p.band(), p.igpIndex(), p.latDeg(), p.lonDeg(), Double.NaN, 4, EPOCH_MILLIS));
            } else {
                gridWithNanHole.add(p);
            }
        }
        assertNull(SbasProtectionLevelCalculator.interpolateGiveVariance(41.0, 1.0, gridWithNanHole));
        double[] triNanHole = SbasProtectionLevelCalculator.interpolateGiveVariance(43.0, 3.0, gridWithNanHole);
        assertNotNull(triNanHole);
        assertEquals(expectedTriVar, triNanHole[0], 1e-9);

        // High-latitude DO-229 Band 4 transition [55..65] x [-10..0] where (55,-5) exists on 55° edge only
        List<SbasIgpPoint> highLatBand4 = List.of(
                new SbasIgpPoint(4, 1, 55.0, -10.0, 2.0, 5, EPOCH_MILLIS),
                new SbasIgpPoint(4, 2, 55.0, -5.0, 2.0, 5, EPOCH_MILLIS),
                new SbasIgpPoint(4, 3, 55.0, 0.0, 2.0, 5, EPOCH_MILLIS),
                new SbasIgpPoint(4, 4, 65.0, -10.0, 2.0, 5, EPOCH_MILLIS),
                new SbasIgpPoint(4, 5, 65.0, 0.0, 2.0, 5, EPOCH_MILLIS));
        double[] highLatInterp = SbasProtectionLevelCalculator.interpolateGiveVariance(57.0, -3.0, highLatBand4);
        assertNotNull(highLatInterp, "DO-229 55°..65° transition 10°x10° cell must interpolate cleanly");
        assertEquals(SbasProtectionLevelCalculator.giveVarianceMeters2(5), highLatInterp[0], 1e-9);

        // Null prnId in SatelliteSkyPoint must not throw NPE on Map.copyOf lookup in EMS_DECODED mode
        SbasCatalogSeed seed = SbasCatalogSeed.loadDefault();
        List<SatelliteSkyPoint> skyWithNullPrn = new ArrayList<>(symmetricEightGpsSky());
        skyWithNullPrn.add(new SatelliteSkyPoint(
                null, GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                60.0, 45.0, true, true, GnssOrbitSource.BRDC));
        SbasCorrectionSnapshot emsSnap = new SbasCorrectionSnapshot(
                123, SbasSystem.EGNOS, EPOCH_MILLIS, false, 1, 1,
                buildFastMap(8, 4, -1), Map.of(), buildEuropeIgpGrid(6, true),
                Map.of(1, 1), 1, 0, "Null PRN Test");
        SbasProtectionLevelSolution solWithNullPrn = SbasProtectionLevelCalculator.computePointSolution(
                EPOCH_MILLIS, MADRID, SbasSystem.EGNOS, SbasAlertLimitProfile.LPV_200,
                SbasIntegrityMode.EMS_DECODED, emsSnap, skyWithNullPrn, seed,
                DisturbanceLevel.QUIET, 5.0, false);
        assertTrue(solWithNullPrn.available());
        assertEquals(8, solWithNullPrn.validSvCount());
        assertEquals(9, solWithNullPrn.totalSvCount());
    }

    @Test
    void nominalSddGatesOnUsableNonMt0GeosAndRejectsNonFiniteObserverAndIgpDelay() {
        SbasCatalogSeed seed = SbasCatalogSeed.loadDefault();
        List<SatelliteSkyPoint> sky = symmetricEightGpsSky();

        // 1. Seeded SDCM has 3/3 MT 0 GEOs -> NOMINAL_SDD must be unavailable at Moscow
        GnssObserverPosition moscow = new GnssObserverPosition("Moscow", 55.92, 37.82, 150.0);
        SbasProtectionLevelSolution sdcmSol = SbasProtectionLevelCalculator.computePointSolution(
                EPOCH_MILLIS, moscow, SbasSystem.SDCM, SbasAlertLimitProfile.LPV_200,
                SbasIntegrityMode.NOMINAL_SDD, null, sky, seed, DisturbanceLevel.QUIET, 5.0, false);
        assertFalse(sdcmSol.available());
        assertTrue(sdcmSol.unavailableReason().contains("No operational non-MT0 GEO for SDCM"),
                "Unexpected SDCM reason: " + sdcmSol.unavailableReason());

        // 2. Explicit empty usable set (e.g. live EGNOS all-GEO outage) gates point, timeline, and grid
        SbasProtectionLevelSolution egnosOutageSol = SbasProtectionLevelCalculator.computePointSolution(
                EPOCH_MILLIS, MADRID, SbasSystem.EGNOS, SbasAlertLimitProfile.LPV_200,
                SbasIntegrityMode.NOMINAL_SDD, null, sky, seed, DisturbanceLevel.QUIET, 5.0, false, Set.of());
        assertFalse(egnosOutageSol.available());
        assertEquals("No operational non-MT0 GEO for EGNOS", egnosOutageSol.unavailableReason());

        List<SbasTimelineSample> outageTimeline = SbasProtectionLevelCalculator.compute24hTimeline(
                EPOCH_MILLIS, MADRID, SbasSystem.EGNOS, SbasAlertLimitProfile.LPV_200,
                SbasIntegrityMode.NOMINAL_SDD, null, epoch -> sky, seed, DisturbanceLevel.QUIET, 5.0, false, Set.of());
        assertEquals(SbasProtectionLevelCalculator.SERIES_SAMPLE_COUNT, outageTimeline.size());
        assertTrue(outageTimeline.stream().noneMatch(SbasTimelineSample::available));

        SbasAvailabilityGrid egnosOutageGrid = SbasProtectionLevelCalculator.computeAvailabilityGrid(
                EPOCH_MILLIS, SbasSystem.EGNOS, SbasAlertLimitProfile.LPV_200,
                SbasIntegrityMode.NOMINAL_SDD, null, List.of(), seed, DisturbanceLevel.QUIET, 5.0, true, Set.of());
        assertFalse(egnosOutageGrid.isAvailableAt(MADRID.latDeg(), MADRID.lonDeg()));
        BufferedImage outageImg = egnosOutageGrid.renderRgbaImage(SbasAlertLimitProfile.LPV_200, 0.5);
        int madridRow = (int) Math.floor((90.0 - MADRID.latDeg()) / 5.0);
        int madridCol = (int) Math.floor((MADRID.lonDeg() + 180.0) / 5.0);
        assertEquals(0, (outageImg.getRGB(madridCol, madridRow) >>> 24) & 0xFF,
                "All-GEO outage grid must be transparent at Madrid");

        // 3. All-systems (system == null) grid uses operational systems (Madrid OK) and omits SDCM MT0 (Novosibirsk)
        SbasAvailabilityGrid allSystemsGrid = SbasProtectionLevelCalculator.computeAvailabilityGrid(
                EPOCH_MILLIS, null, SbasAlertLimitProfile.LPV_200,
                SbasIntegrityMode.NOMINAL_SDD, null, seed, DisturbanceLevel.QUIET, 5.0, true);
        assertTrue(allSystemsGrid.isAvailableAt(MADRID.latDeg(), MADRID.lonDeg()));
        assertFalse(allSystemsGrid.isAvailableAt(55.03, 82.92),
                "SDCM-only Siberia cell must remain unavailable while SDCM GEOs are MT 0");

        // 4. Null observer returns unavailable cleanly, GnssObserverPosition rejects non-finite coordinates,
        //    and NaN/Infinite IGP delay is not monitored
        SbasProtectionLevelSolution nullObsSol = SbasProtectionLevelCalculator.computePointSolution(
                EPOCH_MILLIS, null, SbasSystem.EGNOS, SbasAlertLimitProfile.LPV_200,
                SbasIntegrityMode.NOMINAL_SDD, null, sky, seed, DisturbanceLevel.QUIET, 5.0, false);
        assertFalse(nullObsSol.available());
        assertEquals("Observer position unavailable", nullObsSol.unavailableReason());
        assertThrows(IllegalArgumentException.class,
                () -> new GnssObserverPosition("NaN", Double.NaN, -3.70, 0.0));

        assertFalse(new SbasIgpPoint(4, 1, 40.0, -5.0, Double.NaN, 5, EPOCH_MILLIS).isMonitored());
        assertFalse(new SbasIgpPoint(4, 1, 40.0, -5.0, Double.POSITIVE_INFINITY, 5, EPOCH_MILLIS).isMonitored());
        assertTrue(new SbasIgpPoint(4, 1, 40.0, -5.0, 2.0, 5, EPOCH_MILLIS).isMonitored());
    }

    private static List<SatelliteSkyPoint> symmetricEightGpsSky() {
        return List.of(
                new SatelliteSkyPoint("G01", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                        0.0, 58.0, true, true, GnssOrbitSource.BRDC),
                new SatelliteSkyPoint("G02", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                        45.0, 34.0, true, true, GnssOrbitSource.BRDC),
                new SatelliteSkyPoint("G03", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                        90.0, 49.0, true, true, GnssOrbitSource.BRDC),
                new SatelliteSkyPoint("G04", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                        135.0, 24.0, true, true, GnssOrbitSource.BRDC),
                new SatelliteSkyPoint("G05", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                        180.0, 62.0, true, true, GnssOrbitSource.BRDC),
                new SatelliteSkyPoint("G06", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                        225.0, 38.0, true, true, GnssOrbitSource.BRDC),
                new SatelliteSkyPoint("G07", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                        270.0, 20.0, true, true, GnssOrbitSource.BRDC),
                new SatelliteSkyPoint("G08", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                        315.0, 75.0, true, true, GnssOrbitSource.BRDC)
        );
    }

    private static List<SatelliteSkyPoint> toSkyPoints(List<SbasTrainingScenarios.FallbackSkyPoint> fallback) {
        return fallback.stream()
                .map(f -> new SatelliteSkyPoint(
                        f.prnId(), f.constellation(), GnssDisplayStatus.OPERATIONAL,
                        f.azimuthDeg(), f.elevationDeg(), f.elevationDeg() >= 5.0, true,
                        GnssOrbitSource.TLE_FALLBACK))
                .toList();
    }

    private static Map<String, SbasFastCorrection> buildFastMap(int count, int defaultUdrei, int overridePrnIdx) {
        Map<String, SbasFastCorrection> map = new LinkedHashMap<>();
        for (int i = 1; i <= count; i++) {
            String prn = String.format("G%02d", i);
            int u = (i == overridePrnIdx) ? 14 : defaultUdrei;
            map.put(prn, new SbasFastCorrection(prn, 0.5, u, 1, EPOCH_MILLIS));
        }
        return map;
    }

    private static List<SbasIgpPoint> buildEuropeIgpGrid(int givei, boolean monitored) {
        List<SbasIgpPoint> pts = new ArrayList<>();
        int idx = 1;
        for (double lat = 30.0; lat <= 55.0; lat += 5.0) {
            for (double lon = -15.0; lon <= 10.0; lon += 5.0) {
                pts.add(new SbasIgpPoint(4, idx++, lat, lon, 2.0, monitored ? givei : 15, EPOCH_MILLIS));
            }
        }
        return pts;
    }

    private static SbasSatelliteVarianceEntry findEntry(SbasProtectionLevelSolution sol, String prnId) {
        return sol.satelliteEntries().stream()
                .filter(e -> prnId.equals(e.prnId()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing entry for " + prnId));
    }

    private static double[] enuOffsetFromObserver(
            double latDeg, double lonDeg, double[] obsEcef, double azDeg, double elDeg, double rangeMeters) {
        double lat = Math.toRadians(latDeg);
        double lon = Math.toRadians(lonDeg);
        double az = Math.toRadians(azDeg);
        double el = Math.toRadians(elDeg);
        double uE = Math.cos(el) * Math.sin(az);
        double uN = Math.cos(el) * Math.cos(az);
        double uU = Math.sin(el);

        double sinLat = Math.sin(lat);
        double cosLat = Math.cos(lat);
        double sinLon = Math.sin(lon);
        double cosLon = Math.cos(lon);

        double dx = rangeMeters * (-sinLon * uE - sinLat * cosLon * uN + cosLat * cosLon * uU);
        double dy = rangeMeters * (cosLon * uE - sinLat * sinLon * uN + cosLat * sinLon * uU);
        double dz = rangeMeters * (cosLat * uN + sinLat * uU);
        return new double[]{obsEcef[0] + dx, obsEcef[1] + dy, obsEcef[2] + dz};
    }
}
