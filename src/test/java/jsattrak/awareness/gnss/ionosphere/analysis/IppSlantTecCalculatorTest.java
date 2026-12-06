package jsattrak.awareness.gnss.ionosphere.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import jsattrak.awareness.config.AwarenessSettingsStore;
import jsattrak.awareness.gnss.BroadcastHealthRecord;
import jsattrak.awareness.gnss.GnssAwarenessService;
import jsattrak.awareness.gnss.GnssCatalogEntry;
import jsattrak.awareness.gnss.GnssConstellation;
import jsattrak.awareness.gnss.GnssDisplayStatus;
import jsattrak.awareness.gnss.GnssOrbitClass;
import jsattrak.awareness.gnss.geometry.GnssDopSolution;
import jsattrak.awareness.gnss.geometry.GnssGeometryListener;
import jsattrak.awareness.gnss.geometry.GnssGeometryService;
import jsattrak.awareness.gnss.geometry.GnssObserverPosition;
import jsattrak.awareness.gnss.geometry.GnssOrbitSource;
import jsattrak.awareness.gnss.geometry.SatelliteSkyPoint;
import jsattrak.awareness.gnss.ionosphere.IonosphereBand;
import jsattrak.awareness.gnss.ionosphere.IonosphereDataset;
import jsattrak.awareness.gnss.ionosphere.IonosphereGridEpoch;
import jsattrak.awareness.gnss.ionosphere.IonosphereProductType;
import jsattrak.gui.JSatTrak;
import jsattrak.utilities.TLE;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IppSlantTecCalculatorTest {

    @Test
    void mappingFactorFollowsExactMslmGeometry() {
        assertEquals(1.0, IppSlantTecCalculator.mappingFactor(90.0, 450.0), 1e-6);

        // Exact Spec §6.2 MSLM: R_E = 6371.0 km, H = 450.0 km, el = 10 deg -> 1 / cos(asin(6371/6821 * cos(10°))) = 2.549069
        double m10 = IppSlantTecCalculator.mappingFactor(10.0, 450.0);
        assertEquals(2.5491, m10, 1e-3);
        assertTrue(IppSlantTecCalculator.mappingFactor(30.0, 450.0) < m10);
        assertTrue(IppSlantTecCalculator.mappingFactor(30.0, 450.0) > 1.0);
    }

    @Test
    void ippAtZenithMatchesObserverAndDueNorthShiftsLatitudeSymmetrically() {
        double obsLat = 40.42;
        double obsLon = -3.70;
        double[] zenithIpp = IppSlantTecCalculator.computeIppLatLon(obsLat, obsLon, 123.0, 90.0, 450.0);
        assertEquals(obsLat, zenithIpp[0], 1e-6);
        assertEquals(obsLon, zenithIpp[1], 1e-6);

        double[] northIpp = IppSlantTecCalculator.computeIppLatLon(obsLat, obsLon, 0.0, 30.0, 450.0);
        assertTrue(northIpp[0] > obsLat, "Due north IPP must shift north in latitude");
        assertEquals(obsLon, northIpp[1], 1e-6);

        double[] southIpp = IppSlantTecCalculator.computeIppLatLon(obsLat, obsLon, 180.0, 30.0, 450.0);
        assertEquals(obsLat - southIpp[0], northIpp[0] - obsLat, 1e-6);
        assertEquals(obsLon, southIpp[1], 1e-6);
    }

    @Test
    void computesSlantTecMultiBandDelaysProvenanceAndEmptySkyMode() {
        long t0 = Instant.parse("2026-12-06T12:00:00Z").toEpochMilli();
        long t1 = t0 + 3600_000L;
        IonosphereDataset dataset = buildUniformDataset(t0, t1, 25.0f, 8.0f);
        GnssObserverPosition observer = new GnssObserverPosition("Madrid", 40.42, -3.70, 650.0);

        List<SatelliteSkyPoint> skyPoints = List.of(
                new SatelliteSkyPoint("G01", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                        0.0, 90.0, true, true, GnssOrbitSource.BRDC),
                new SatelliteSkyPoint("E11", GnssConstellation.GALILEO, GnssDisplayStatus.OPERATIONAL,
                        180.0, 30.0, true, true, GnssOrbitSource.SP3),
                new SatelliteSkyPoint("G09", GnssConstellation.GPS, GnssDisplayStatus.OPERATIONAL,
                        90.0, 5.0, false, false, GnssOrbitSource.BRDC)
        );

        String skyLabel = "Layer 2 BRDC/SP3";
        ObserverIonosphereAnalysis analysis = IppSlantTecCalculator.analyze(
                dataset, t0, observer, IonosphereBand.L5_E5A, skyPoints, skyLabel, false);

        assertEquals(25.0, analysis.observerVtecTecu(), 1e-4);
        assertEquals(8.0, analysis.observerAnomalyTecu(), 1e-4);
        assertEquals(IonosphereBand.L5_E5A.delayMetersForTecu(25.0), analysis.observerZenithDelayM(), 1e-4);
        assertEquals(skyLabel, analysis.skySourceLabel());
        assertFalse(analysis.illustrativeSky());
        assertEquals(2, analysis.ippSamples().size(), "Only above-mask satellites should yield IPP samples");

        SatelliteIppSample g01 = analysis.ippSamples().get(0);
        assertEquals("G01", g01.prnId());
        assertEquals(1.0, g01.mappingFactor(), 1e-6);
        assertEquals(25.0, g01.slantTecTecu(), 1e-4);
        assertEquals(IonosphereBand.L1_E1.delayMetersForTecu(25.0), g01.l1DelayM(), 1e-4);
        assertEquals(IonosphereBand.L2.delayMetersForTecu(25.0), g01.l2DelayM(), 1e-4);
        assertEquals(IonosphereBand.L5_E5A.delayMetersForTecu(25.0), g01.l5DelayM(), 1e-4);
        assertEquals(g01.l5DelayM(), g01.selectedBandDelayM(), 1e-6);

        SatelliteIppSample e11 = analysis.ippSamples().get(1);
        double m30 = IppSlantTecCalculator.mappingFactor(30.0, 450.0);
        assertEquals(m30, e11.mappingFactor(), 1e-6);
        assertEquals(m30 * 25.0, e11.slantTecTecu(), 1e-4);
        assertEquals(IonosphereBand.L5_E5A.delayMetersForTecu(e11.slantTecTecu()), e11.selectedBandDelayM(), 1e-4);
        assertEquals(e11.slantTecTecu(), analysis.maxSlantTecTecu(), 1e-4);

        // Empty-sky historical mode still reports observer zenith VTEC and delay cleanly
        ObserverIonosphereAnalysis emptySky = IppSlantTecCalculator.analyze(
                dataset, t0, observer, IonosphereBand.L1_E1, List.of(), "No matching ephemeris", false);
        assertEquals(25.0, emptySky.observerVtecTecu(), 1e-4);
        assertEquals(IonosphereBand.L1_E1.delayMetersForTecu(25.0), emptySky.observerZenithDelayM(), 1e-4);
        assertTrue(emptySky.ippSamples().isEmpty());
        assertTrue(Double.isNaN(emptySky.maxSlantTecTecu()));
        assertEquals("No matching ephemeris", emptySky.skySourceLabel());
        assertFalse(emptySky.statusNote().isBlank());

        // Series across dataset epochs
        List<ObserverTimeSeriesPoint> series = IppSlantTecCalculator.computeSeries(dataset, observer, IonosphereBand.L1_E1);
        assertEquals(2, series.size());
        assertEquals(t0, series.get(0).epochMillis());
        assertEquals(t1, series.get(1).epochMillis());
        assertEquals(25.0, series.get(0).observerVtecTecu(), 1e-4);
        assertTrue(series.get(0).maxVisibleSlantDelayM() >= series.get(0).observerZenithDelayM());
    }

    @Test
    void geometryServiceCustomObserverQueryIsPureReadOnly(@TempDir Path tmpDir) throws Exception {
        JSatTrak.initOrekitData();
        long t0 = Instant.parse("2026-11-21T00:00:00Z").toEpochMilli();
        List<GnssCatalogEntry> catalog = List.of(
                new GnssCatalogEntry("G01", GnssConstellation.GPS, 1, "G01", 37753, "2020-001A", "G01", GnssOrbitClass.MEO, "", "", ""));
        String l1 = "1 37753U 20001A   26325.00000000  .00000000  00000-0  00000-0 0  9990";
        String l2 = "2 37753  55.0000  40.0000 0001000   0.0000  20.0000  2.00560000000010";
        List<TLE> tles = List.of(new TLE("GPS PRN 01", l1, l2));
        Map<String, BroadcastHealthRecord> health = Map.of(
                "G01", new BroadcastHealthRecord("G01", GnssConstellation.GPS, "LNAV", t0, 0, true, "OK"));

        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("settings.json"));
        GnssAwarenessService awareness = GnssAwarenessService.createForTest(
                tmpDir, catalog, tles, health, Map.of(), List.of());
        GnssGeometryService geometry = new GnssGeometryService(awareness, store);
        try {
            GnssObserverPosition primary = new GnssObserverPosition("Primary", 0.0, 0.0, 0.0);
            geometry.setObserver(primary);
            assertNull(geometry.getLatestPointSolution());

            AtomicInteger listenerCalls = new AtomicInteger(0);
            geometry.addListener(new GnssGeometryListener() {
                @Override
                public void onGeometryDataChanged() {
                    listenerCalls.incrementAndGet();
                }

                @Override
                public void onObserverChanged(GnssObserverPosition newObserver) {
                    listenerCalls.incrementAndGet();
                }
            });

            GnssObserverPosition custom = new GnssObserverPosition("Auroral", 69.6, 18.9, 100.0);
            GnssDopSolution customSol = geometry.computePointSolutionForObserver(custom, t0);

            assertNotNull(customSol);
            assertEquals(custom, customSol.observer());
            assertEquals(primary, geometry.getObserver());
            assertNull(geometry.getLatestPointSolution(),
                    "computePointSolutionForObserver must never mutate latestPointSolution");
            assertEquals(0, listenerCalls.get(),
                    "computePointSolutionForObserver must never notify geometry listeners");
        } finally {
            geometry.shutdown();
        }
    }

    private static IonosphereDataset buildUniformDataset(long t0, long t1, float vtecVal, float anomVal) {
        int nLat = 3;
        int nLon = 5;
        float[][] vtec = new float[nLat][nLon];
        float[][] anom = new float[nLat][nLon];
        for (int i = 0; i < nLat; i++) {
            for (int j = 0; j < nLon; j++) {
                vtec[i][j] = vtecVal;
                anom[i][j] = anomVal;
            }
        }
        IonosphereGridEpoch e0 = new IonosphereGridEpoch(
                t0, -90.0, 90.0, 90.0, -180.0, 180.0, 90.0, 450.0, vtec, null, anom);
        IonosphereGridEpoch e1 = new IonosphereGridEpoch(
                t1, -90.0, 90.0, 90.0, -180.0, 180.0, 90.0, 450.0, vtec, null, anom);
        return new IonosphereDataset(
                List.of(e0, e1),
                IonosphereProductType.GLOTEC_LIVE,
                "Test GloTEC",
                "mem://test",
                t0,
                450.0,
                6371.0,
                "30-day median",
                List.of(),
                List.of(),
                false);
    }
}
