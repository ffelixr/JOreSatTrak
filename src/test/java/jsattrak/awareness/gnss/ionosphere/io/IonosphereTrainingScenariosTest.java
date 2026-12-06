package jsattrak.awareness.gnss.ionosphere.io;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import jsattrak.awareness.gnss.ionosphere.IonosphereGridEpoch;
import jsattrak.awareness.gnss.ionosphere.IonosphereProductType;
import org.junit.jupiter.api.Test;

class IonosphereTrainingScenariosTest {

    @Test
    void loadsQuietDayAndG4StormAnchoredToArbitrarySimulationDay() throws Exception {
        long anchorSimMillis = Instant.parse("2028-03-15T14:30:00Z").toEpochMilli();
        long expectedDayStart = Instant.parse("2028-03-15T00:00:00Z").toEpochMilli();
        long expectedDayEnd = Instant.parse("2028-03-15T23:00:00Z").toEpochMilli();

        IonosphereTrainingScenarios.TrainingScenarioBundle quiet =
                IonosphereTrainingScenarios.loadQuietDay(anchorSimMillis);
        assertNotNull(quiet);
        assertNotNull(quiet.dataset());
        assertEquals(IonosphereProductType.TRAINING_QUIET, quiet.dataset().getProductType());
        assertTrue(quiet.dataset().isTrainingScenario());
        assertTrue(quiet.dataset().getSourceName().contains("TRAINING: Quiet Day"));
        assertEquals(24, quiet.dataset().getEpochCount());
        assertEquals(expectedDayStart, quiet.dataset().getFirstEpochMillis());
        assertEquals(expectedDayEnd, quiet.dataset().getLastEpochMillis());
        for (int h = 0; h < 24; h++) {
            assertEquals(expectedDayStart + h * 3_600_000L, quiet.dataset().getEpochs().get(h).getEpochMillis());
        }

        double quietPeakVtec = quiet.dataset().getEpochs().stream()
                .mapToDouble(IonosphereGridEpoch::getMaxVtec)
                .max()
                .orElse(0.0);
        assertTrue(quietPeakVtec >= 25.0 && quietPeakVtec <= 45.0,
                "Expected Quiet Day peak VTEC in [25, 45] TECU, got " + quietPeakVtec);
        assertTrue(quiet.spaceWeather().latestKp() < 2.0);
        assertEquals(0, quiet.spaceWeather().noaaGScale());
        assertFalse(quiet.dataset().getSatelliteDcbs().isEmpty());
        assertFalse(quiet.fallbackSkyPoints().isEmpty());
        assertNotNull(quiet.polarRotiMap());
        assertTrue(quiet.polarRotiMap().getMaxRoti() < 0.25);

        IonosphereTrainingScenarios.TrainingScenarioBundle storm =
                IonosphereTrainingScenarios.loadG4Storm(anchorSimMillis);
        assertNotNull(storm);
        assertNotNull(storm.dataset());
        assertEquals(IonosphereProductType.TRAINING_STORM, storm.dataset().getProductType());
        assertTrue(storm.dataset().isTrainingScenario());
        assertTrue(storm.dataset().getSourceName().contains("TRAINING: G4 Storm"));
        assertEquals(24, storm.dataset().getEpochCount());
        assertEquals(expectedDayStart, storm.dataset().getFirstEpochMillis());
        assertEquals(expectedDayEnd, storm.dataset().getLastEpochMillis());

        double stormPeakVtec = storm.dataset().getEpochs().stream()
                .mapToDouble(IonosphereGridEpoch::getMaxVtec)
                .max()
                .orElse(0.0);
        double stormMaxAnomaly = storm.dataset().getEpochs().stream()
                .mapToDouble(IonosphereGridEpoch::getMaxAnomaly)
                .max()
                .orElse(0.0);
        assertTrue(stormPeakVtec > 110.0, "Expected Storm peak VTEC > 110 TECU, got " + stormPeakVtec);
        assertTrue(stormMaxAnomaly >= 40.0, "Expected Storm max anomaly >= 40 TECU, got " + stormMaxAnomaly);
        assertTrue(storm.spaceWeather().latestKp() >= 8.0);
        assertEquals(4, storm.spaceWeather().noaaGScale());
        assertTrue(storm.spaceWeather().latestDstNt() <= -250.0);
        assertNotNull(storm.polarRotiMap());
        assertTrue(storm.polarRotiMap().getMaxRoti() >= 1.5);
        assertFalse(storm.dataset().getSatelliteDcbs().isEmpty());
        assertFalse(storm.fallbackSkyPoints().isEmpty());
        assertNotNull(storm.sampleStationRoti());
        assertTrue(storm.sampleStationRoti().maxRoti() >= 1.5);
        assertFalse(storm.sampleStationRoti().points().isEmpty());
        assertTrue(storm.polarRotiMap().getEpochMillis() >= expectedDayStart
                && storm.polarRotiMap().getEpochMillis() <= expectedDayEnd + 3_600_000L);
        assertTrue(storm.spaceWeather().kpSeries().stream()
                .allMatch(p -> p.epochMillis() >= expectedDayStart && p.epochMillis() <= expectedDayEnd));
        assertTrue(storm.sampleStationRoti().points().stream()
                .allMatch(p -> p.epochMillis() >= expectedDayStart && p.epochMillis() <= expectedDayEnd));
    }
}
