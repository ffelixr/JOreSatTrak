package jsattrak.awareness.gnss.sbas.io;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import jsattrak.awareness.config.AwarenessSettings;
import jsattrak.awareness.config.AwarenessSettingsStore;
import jsattrak.awareness.gnss.GnssAwarenessService;
import jsattrak.awareness.gnss.GnssCatalogEntry;
import jsattrak.awareness.gnss.GnssConstellation;
import jsattrak.awareness.gnss.GnssOrbitClass;
import jsattrak.awareness.gnss.geometry.GnssDopSolution;
import jsattrak.awareness.gnss.geometry.GnssGeometryService;
import jsattrak.awareness.gnss.ionosphere.SpaceWeatherSnapshot.DisturbanceLevel;
import jsattrak.awareness.gnss.sbas.SbasAlertLimitProfile;
import jsattrak.awareness.gnss.sbas.SbasCatalogSeed;
import jsattrak.awareness.gnss.sbas.SbasIntegrityMode;
import jsattrak.awareness.gnss.sbas.SbasSystem;
import jsattrak.awareness.gnss.sbas.analysis.SbasProtectionLevelCalculator;
import jsattrak.awareness.gnss.sbas.analysis.SbasProtectionLevelSolution;
import jsattrak.awareness.gnss.sbas.analysis.SbasTimelineSample;
import jsattrak.awareness.tle.PayloadTleMatcher;
import jsattrak.gui.JSatTrak;
import jsattrak.utilities.TLE;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SbasTrainingScenariosTest {

    @Test
    void loadsAllThreeScenariosAnchoredToSimulationDayWithValidCrc24qFrames() throws Exception {
        long anchorSimMillis = Instant.parse("2028-05-10T15:00:00Z").toEpochMilli();
        long expectedDayStart = Instant.parse("2028-05-10T00:00:00Z").toEpochMilli();
        long expectedDayEnd = Instant.parse("2028-05-10T23:59:59.999Z").toEpochMilli();

        SbasTrainingScenarios.TrainingScenarioBundle egnosNominal =
                SbasTrainingScenarios.loadScenario(
                        SbasTrainingScenarios.ScenarioId.EGNOS_NOMINAL_EUROPE, anchorSimMillis);
        assertCommonBundleContract(egnosNominal, SbasSystem.EGNOS, expectedDayStart, expectedDayEnd);
        assertTrue(egnosNominal.observer().latDeg() > 34.0 && egnosNominal.observer().latDeg() < 60.0);
        assertTrue(egnosNominal.observer().lonDeg() > -12.0 && egnosNominal.observer().lonDeg() < 30.0);
        SbasCorrectionSnapshot egnos123 = egnosNominal.snapshotsByPrn().get(123);
        assertNotNull(egnos123);
        assertTrue(egnos123.isOperational());
        assertAll32GpsFastCorrections(egnos123, true);
        assertFalse(egnos123.igpPoints().isEmpty());
        assertTrue(egnos123.igpPoints().stream().allMatch(
                p -> p.latDeg() >= 25.0 && p.latDeg() <= 60.0 && p.lonDeg() >= -20.0 && p.lonDeg() <= 35.0));

        SbasTrainingScenarios.TrainingScenarioBundle egnosStorm =
                SbasTrainingScenarios.loadScenario(
                        SbasTrainingScenarios.ScenarioId.EGNOS_STORM_DEGRADED, anchorSimMillis);
        assertCommonBundleContract(egnosStorm, SbasSystem.EGNOS, expectedDayStart, expectedDayEnd);
        SbasCorrectionSnapshot storm121 = egnosStorm.snapshotsByPrn().get(121);
        assertNotNull(storm121);
        assertTrue(storm121.mt0TestMode(), "EGNOS_STORM_DEGRADED must flag PRN 121 as MT 0 test mode");
        assertFalse(storm121.isOperational());
        SbasCorrectionSnapshot storm123 = egnosStorm.snapshotsByPrn().get(123);
        assertNotNull(storm123);
        assertTrue(storm123.isOperational());
        assertAll32GpsFastCorrections(storm123, false);
        assertFalse(storm123.isPrnEligible("G09"), "EGNOS_STORM_DEGRADED must keep G09 UDREI=14 ineligible");
        assertTrue(storm123.igpPoints().stream().anyMatch(p -> p.givei() >= 11),
                "EGNOS_STORM_DEGRADED must include elevated GIVEI >= 11");
        assertTrue(storm123.igpPoints().stream().allMatch(
                p -> p.latDeg() >= 25.0 && p.latDeg() <= 60.0 && p.lonDeg() >= -20.0 && p.lonDeg() <= 35.0));

        SbasTrainingScenarios.TrainingScenarioBundle waasNominal =
                SbasTrainingScenarios.loadScenario(
                        SbasTrainingScenarios.ScenarioId.WAAS_NOMINAL_NORTH_AMERICA, anchorSimMillis);
        assertCommonBundleContract(waasNominal, SbasSystem.WAAS, expectedDayStart, expectedDayEnd);
        assertTrue(waasNominal.observer().latDeg() > 24.0 && waasNominal.observer().latDeg() < 55.0);
        assertTrue(waasNominal.observer().lonDeg() > -130.0 && waasNominal.observer().lonDeg() < -65.0);
        SbasCorrectionSnapshot waas131 = waasNominal.snapshotsByPrn().get(131);
        assertNotNull(waas131);
        assertTrue(waas131.isOperational());
        assertAll32GpsFastCorrections(waas131, true);
        assertFalse(waas131.igpPoints().isEmpty());
        assertTrue(waas131.igpPoints().stream().allMatch(
                p -> p.latDeg() >= 20.0 && p.latDeg() <= 60.0 && p.lonDeg() >= -140.0 && p.lonDeg() <= -60.0));
    }

    @Test
    void allThreeScenariosStayAvailableWithRealGpsOpsOrbitsAcross24Hours(@TempDir Path tmpDir) throws Exception {
        JSatTrak.initOrekitData();
        long anchorSimMillis = Instant.parse("2026-12-07T12:00:00Z").toEpochMilli();

        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness.json"));
        AwarenessSettings settings = AwarenessSettings.createDefaults();
        settings.setAutoFetchOnStartup(false);
        settings.setGnssFeedEnabled(true);
        store.save(settings);

        List<TLE> gpsTles = PayloadTleMatcher.parseThreeLineTles(
                Files.readString(Path.of("data", "tle", "gps-ops.txt"), StandardCharsets.UTF_8));
        List<GnssCatalogEntry> catalog = new ArrayList<>();
        for (TLE tle : gpsTles) {
            String name = tle.getSatName();
            int idx = name.toUpperCase(Locale.US).indexOf("PRN ");
            if (idx < 0) {
                continue;
            }
            String digits = name.substring(idx + 4).replaceAll("\\D.*", "");
            if (digits.isEmpty()) {
                continue;
            }
            int prn = Integer.parseInt(digits);
            String prnId = String.format(Locale.US, "G%02d", prn);
            int norad = PayloadTleMatcher.extractNoradId(tle);
            catalog.add(new GnssCatalogEntry(
                    prnId, GnssConstellation.GPS, prn, name, norad, "", prnId, GnssOrbitClass.MEO, "", "", ""));
        }

        GnssAwarenessService awareness = GnssAwarenessService.createForTest(
                tmpDir, catalog, gpsTles, Map.of(), Map.of(), List.of(), anchorSimMillis);
        awareness.syncSettingsSilently(settings);
        GnssGeometryService geometry = new GnssGeometryService(awareness, store);
        SbasCatalogSeed seed = SbasCatalogSeed.loadDefault();

        try {
            assertRealGpsOrbitAvailability(
                    geometry, seed, SbasTrainingScenarios.ScenarioId.EGNOS_NOMINAL_EUROPE, 123,
                    anchorSimMillis, true);
            assertRealGpsOrbitAvailability(
                    geometry, seed, SbasTrainingScenarios.ScenarioId.EGNOS_STORM_DEGRADED, 123,
                    anchorSimMillis, false);
            assertRealGpsOrbitAvailability(
                    geometry, seed, SbasTrainingScenarios.ScenarioId.WAAS_NOMINAL_NORTH_AMERICA, 131,
                    anchorSimMillis, true);
        } finally {
            geometry.shutdown();
            awareness.shutdown();
        }
    }

    private static void assertRealGpsOrbitAvailability(
            GnssGeometryService geometry,
            SbasCatalogSeed seed,
            SbasTrainingScenarios.ScenarioId scenarioId,
            int activeGeoPrn,
            long anchorSimMillis,
            boolean expectLpv200Pass) throws Exception {
        SbasTrainingScenarios.TrainingScenarioBundle bundle =
                SbasTrainingScenarios.loadScenario(scenarioId, anchorSimMillis);
        SbasCorrectionSnapshot snap = bundle.snapshotsByPrn().get(activeGeoPrn);
        assertNotNull(snap);

        GnssDopSolution dop = geometry.computePointSolutionForObserver(bundle.observer(), anchorSimMillis);
        SbasProtectionLevelSolution sol = SbasProtectionLevelCalculator.computePointSolution(
                anchorSimMillis,
                bundle.observer(),
                bundle.system(),
                SbasAlertLimitProfile.LPV_200,
                SbasIntegrityMode.TRAINING_SCENARIO,
                snap,
                dop.skyPoints(),
                seed,
                DisturbanceLevel.QUIET,
                SbasProtectionLevelCalculator.DEFAULT_ELEVATION_MASK_DEG,
                false);
        assertTrue(sol.available(), scenarioId + " must be available at Madrid/KC: " + sol.unavailableReason());
        assertTrue(sol.validSvCount() >= 4, scenarioId + " validSvCount=" + sol.validSvCount());
        assertEquals(expectLpv200Pass, sol.isProfileSatisfied(SbasAlertLimitProfile.LPV_200),
                scenarioId + " LPV-200 pass mismatch (VPL=" + sol.vplMeters() + ")");
        if (!expectLpv200Pass) {
            assertTrue(sol.vplMeters() > 35.0, "Storm scenario must exceed VAL=35 m, got " + sol.vplMeters());
        }

        List<SbasTimelineSample> timeline = SbasProtectionLevelCalculator.compute24hTimeline(
                anchorSimMillis,
                bundle.observer(),
                bundle.system(),
                SbasAlertLimitProfile.LPV_200,
                SbasIntegrityMode.TRAINING_SCENARIO,
                snap,
                epoch -> geometry.computePointSolutionForObserver(bundle.observer(), epoch).skyPoints(),
                seed,
                DisturbanceLevel.QUIET,
                SbasProtectionLevelCalculator.DEFAULT_ELEVATION_MASK_DEG,
                false);
        assertEquals(SbasProtectionLevelCalculator.SERIES_SAMPLE_COUNT, timeline.size());
        for (SbasTimelineSample sample : timeline) {
            assertTrue(sample.available(), scenarioId + " dropped unavailable at " + sample.epochMillis());
            assertTrue(sample.validSvCount() >= 4, scenarioId + " dropped < 4 SVs at " + sample.epochMillis());
            assertEquals(expectLpv200Pass, sample.lpv200Available(),
                    scenarioId + " LPV-200 mismatch at " + sample.epochMillis());
        }
    }

    private static void assertAll32GpsFastCorrections(SbasCorrectionSnapshot snap, boolean allEligible) {
        assertTrue(snap.messageTypeCounts().getOrDefault(1, 0) >= 1);
        assertTrue(snap.messageTypeCounts().getOrDefault(2, 0) >= 1);
        assertTrue(snap.messageTypeCounts().getOrDefault(3, 0) >= 1);
        assertTrue(snap.messageTypeCounts().getOrDefault(4, 0) >= 1);
        for (int p = 1; p <= 32; p++) {
            String prnId = String.format(Locale.US, "G%02d", p);
            assertTrue(snap.fastCorrections().containsKey(prnId),
                    "Missing fast correction for " + prnId + " in PRN " + snap.sbasPrn());
            if (allEligible) {
                assertTrue(snap.isPrnEligible(prnId), "Expected " + prnId + " eligible");
            }
        }
    }

    private static void assertCommonBundleContract(
            SbasTrainingScenarios.TrainingScenarioBundle bundle,
            SbasSystem expectedSystem,
            long expectedDayStart,
            long expectedDayEnd) {
        assertNotNull(bundle);
        assertEquals(expectedSystem, bundle.system());
        assertNotNull(bundle.observer());
        assertFalse(bundle.title().isBlank());
        assertFalse(bundle.description().isBlank());
        assertFalse(bundle.fallbackSkyPoints().isEmpty());
        assertFalse(bundle.notices().isEmpty());
        assertFalse(bundle.snapshotsByPrn().isEmpty());
        assertFalse(bundle.emsFrames().isEmpty());

        for (String line : bundle.emsFrames()) {
            String[] parts = line.trim().split("\\s+");
            assertEquals(9, parts.length, "Unexpected EMS frame line format: " + line);
            assertEquals("28", parts[1], "Scenario frame must anchor to 2028");
            assertEquals("05", parts[2], "Scenario frame must anchor to May");
            assertEquals("10", parts[3], "Scenario frame must anchor to day 10");
            assertEquals(64, parts[8].length());
            assertTrue(SbasCrc24q.verifyFrame250(SbasCrc24q.decodeHex64(parts[8])),
                    "Embedded EMS frame failed CRC-24Q: " + line);
        }

        bundle.snapshotsByPrn().values().forEach(snap -> {
            assertEquals(0, snap.crcRejectedFrames());
            assertTrue(snap.crcValidFrames() > 0);
            assertTrue(snap.epochMillis() >= expectedDayStart && snap.epochMillis() <= expectedDayEnd);
        });
        bundle.notices().forEach(n ->
                assertTrue(n.publishedEpochMillis() >= expectedDayStart && n.publishedEpochMillis() <= expectedDayEnd));
    }
}
