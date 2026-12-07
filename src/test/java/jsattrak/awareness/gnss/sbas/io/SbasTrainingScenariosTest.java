package jsattrak.awareness.gnss.sbas.io;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import jsattrak.awareness.gnss.sbas.SbasSystem;
import org.junit.jupiter.api.Test;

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
        assertFalse(waas131.igpPoints().isEmpty());
        assertTrue(waas131.igpPoints().stream().allMatch(
                p -> p.latDeg() >= 20.0 && p.latDeg() <= 60.0 && p.lonDeg() >= -140.0 && p.lonDeg() <= -60.0));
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
