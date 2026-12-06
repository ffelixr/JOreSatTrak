package jsattrak.awareness.gnss.ionosphere;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import jsattrak.awareness.gnss.GnssConstellation;
import org.junit.jupiter.api.Test;

public class IonosphereDatasetInterpolationTest {

    @Test
    void bandDelayFactorsMatchOneOverFSquaredPhysics() {
        assertEquals(1.6237, IonosphereBand.L1_E1.delayMetersForTecu(10.0), 1e-3);
        assertEquals(2.674, IonosphereBand.L2.delayMetersForTecu(10.0), 1e-3);
        // 40.308e16 / (1176.45e6)^2 * 10.0 = 2.912355 m
        assertEquals(2.9124, IonosphereBand.L5_E5A.delayMetersForTecu(10.0), 1e-3);
        assertEquals(1.654, IonosphereBand.B1I.delayMetersForTecu(10.0), 1e-3);
    }

    @Test
    void bilinearInterpolationHandlesDescendingAndAscendingLatitudesIdentically() {
        double latDescStart = 87.5;
        double latDescEnd = -87.5;
        double dlatDesc = -2.5;
        int nLat = 71;
        int nLon = 73; // -180 .. +180 by 5 deg

        float[][] descVtec = new float[nLat][nLon];
        float[][] ascVtec = new float[nLat][nLon];
        for (int i = 0; i < nLat; i++) {
            double latFromNorth = 87.5 - i * 2.5;
            for (int j = 0; j < nLon; j++) {
                double lon = -180.0 + j * 5.0;
                float val = (float) (20.0 + 0.3 * latFromNorth + 5.0 * Math.cos(Math.toRadians(lon)));
                descVtec[i][j] = val;
                ascVtec[nLat - 1 - i][j] = val;
            }
        }

        long epoch = 1_796_558_400_000L;
        IonosphereGridEpoch descGrid = new IonosphereGridEpoch(
                epoch, latDescStart, latDescEnd, dlatDesc, -180.0, 180.0, 5.0, 450.0,
                descVtec, null, null);
        IonosphereGridEpoch ascGrid = new IonosphereGridEpoch(
                epoch, -87.5, 87.5, 2.5, -180.0, 180.0, 5.0, 450.0,
                ascVtec, null, null);

        double[][] probes = {
                {40.4, -3.7},
                {-23.5, 142.3},
                {0.0, 0.0},
                {89.5, 22.0},   // North pole clamp
                {-89.5, -45.0}  // South pole clamp
        };
        for (double[] p : probes) {
            assertEquals(
                    descGrid.interpolateVtec(p[0], p[1]),
                    ascGrid.interpolateVtec(p[0], p[1]),
                    1e-4,
                    "Mismatch at lat=" + p[0] + ", lon=" + p[1]);
        }
    }

    @Test
    void antimeridianWrappingInterpolatesSmoothlyBetweenPlus1775AndMinus1775() {
        // 72-column grid centered at -177.5 .. +177.5 step 5.0 deg
        int nLat = 3;
        int nLon = 72;
        float[][] vtec = new float[nLat][nLon];
        for (int i = 0; i < nLat; i++) {
            for (int j = 0; j < nLon; j++) {
                vtec[i][j] = 10.0f;
            }
            vtec[i][0] = 40.0f;  // -177.5 deg
            vtec[i][71] = 20.0f; // +177.5 deg
        }
        IonosphereGridEpoch grid = new IonosphereGridEpoch(
                1_796_558_400_000L, 10.0, -10.0, -10.0, -177.5, 177.5, 5.0, 450.0,
                vtec, null, null);

        assertEquals(30.0, grid.interpolateVtec(0.0, 180.0), 1e-4);
        assertEquals(30.0, grid.interpolateVtec(0.0, -180.0), 1e-4);
        assertEquals(25.0, grid.interpolateVtec(0.0, 178.75), 1e-4);
        assertEquals(35.0, grid.interpolateVtec(0.0, -178.75), 1e-4);
    }

    @Test
    void sunFixedCorotatingTemporalInterpolationTracksMovingPeakAcrossTwoHourStep() {
        long t0 = 1_796_558_400_000L; // 2026-12-06 12:00 UTC
        long t1 = t0 + 2L * 3600_000L; // +2 hours
        long mid = t0 + 3600_000L;     // +1 hour midpoint

        IonosphereGridEpoch e0 = buildPeakGrid(t0, 0.0);    // Peak at lon=0 deg
        IonosphereGridEpoch e1 = buildPeakGrid(t1, -30.0);  // Sun moved 30 deg west in 2h

        IonosphereDataset dataset = new IonosphereDataset(
                List.of(e0, e1),
                IonosphereProductType.IONEX_RAPID,
                "CODE Rapid IONEX",
                "https://www.aiub.unibe.ch/download/CODE/",
                t0,
                450.0,
                6371.0,
                "Diurnal zonal median (IONEX)",
                List.of(new SatelliteDcbEntry("G01", GnssConstellation.GPS, -3.51, 0.12)),
                List.of(),
                false);

        SampledIonosphereGrid exact = dataset.sampleAt(t0 + 500L);
        assertTrue(exact.exactEpoch());
        assertFalse(exact.interpolated());
        assertFalse(exact.clamped());

        SampledIonosphereGrid sampled = dataset.sampleAt(mid);
        assertTrue(sampled.interpolated());
        assertFalse(sampled.clamped());
        assertFalse(sampled.exactEpoch());
        assertEquals(mid, sampled.effectiveEpochMillis());
        // At mid (+1h), sun is at -15 deg; corotating shift aligns e0(0 deg) and e1(-30 deg) cleanly to 60 TECU
        assertEquals(60.0, sampled.interpolateVtec(0.0, -15.0), 1e-2);
    }

    @Test
    void outOfBoundsAndLargeGapsClampToNearestEpoch() {
        long t0 = 1_796_558_400_000L;
        long t1 = t0 + 5L * 3600_000L; // 5-hour gap > 4 h limit

        IonosphereGridEpoch e0 = buildUniformGrid(t0, 18.0f);
        IonosphereGridEpoch e1 = buildUniformGrid(t1, 42.0f);
        IonosphereDataset dataset = new IonosphereDataset(
                List.of(e0, e1),
                IonosphereProductType.GLOTEC_LIVE,
                "NOAA GloTEC",
                "https://services.swpc.noaa.gov/products/glotec/",
                t0,
                450.0,
                6371.0,
                "30-day median (NOAA GloTEC)",
                List.of(),
                List.of(),
                false);

        SampledIonosphereGrid before = dataset.sampleAt(t0 - 3600_000L);
        assertTrue(before.clamped());
        assertFalse(before.interpolated());
        assertEquals(t0, before.effectiveEpochMillis());
        assertEquals(18.0, before.interpolateVtec(0.0, 0.0), 1e-4);

        SampledIonosphereGrid after = dataset.sampleAt(t1 + 3600_000L);
        assertTrue(after.clamped());
        assertEquals(t1, after.effectiveEpochMillis());
        assertEquals(42.0, after.interpolateVtec(0.0, 0.0), 1e-4);

        // Inside 5h gap (>4h) clamps to closer epoch without interpolating
        SampledIonosphereGrid gapNearE1 = dataset.sampleAt(t0 + 4L * 3600_000L);
        assertTrue(gapNearE1.clamped());
        assertFalse(gapNearE1.interpolated());
        assertEquals(t1, gapNearE1.effectiveEpochMillis());
        assertEquals(42.0, gapNearE1.interpolateVtec(0.0, 0.0), 1e-4);
    }

    @Test
    void nanCellsAreHandledGracefullyWithoutCorruptingValidRegions() {
        int nLat = 5;
        int nLon = 72;
        float[][] vtec = new float[nLat][nLon];
        for (int i = 0; i < nLat; i++) {
            for (int j = 0; j < nLon; j++) {
                vtec[i][j] = 25.0f;
            }
        }
        // Inject isolated NaN at (latIdx=0, lonIdx=10) and full 2x2 NaN hole around (latIdx=3..4, lonIdx=30..31)
        vtec[0][10] = Float.NaN;
        vtec[3][30] = Float.NaN;
        vtec[3][31] = Float.NaN;
        vtec[4][30] = Float.NaN;
        vtec[4][31] = Float.NaN;

        IonosphereGridEpoch grid = new IonosphereGridEpoch(
                1_796_558_400_000L, 10.0, -10.0, -5.0, -177.5, 177.5, 5.0, 450.0,
                vtec, null, null);

        // Distant valid region stays completely unaffected
        assertEquals(25.0, grid.interpolateVtec(0.0, 0.0), 1e-4);
        assertEquals(25.0, grid.getMeanVtec(), 1e-4);
        // Inside 2x2 NaN hole returns NaN gracefully without throwing
        double lon30 = -177.5 + 30 * 5.0;
        assertTrue(Double.isNaN(grid.interpolateVtec(-7.5, lon30 + 2.5)));
    }

    @Test
    void dcbSpaceWeatherAndProvenanceHelpersProduceExpectedValues() {
        SatelliteDcbEntry dcb = new SatelliteDcbEntry("G01", GnssConstellation.GPS, 3.51, 0.15);
        assertEquals(3.51 * 0.299792458, dcb.biasMeters(), 1e-6);
        assertEquals(10.0, dcb.equivalentTecuL1L2(), 1e-6);

        assertEquals(0, SpaceWeatherSnapshot.noaaGScaleFromKp(4.7));
        assertEquals(1, SpaceWeatherSnapshot.noaaGScaleFromKp(5.0));
        assertEquals(2, SpaceWeatherSnapshot.noaaGScaleFromKp(6.3));
        assertEquals(3, SpaceWeatherSnapshot.noaaGScaleFromKp(7.7));
        assertEquals(4, SpaceWeatherSnapshot.noaaGScaleFromKp(8.3));
        assertEquals(5, SpaceWeatherSnapshot.noaaGScaleFromKp(9.0));

        IonosphereProvenance prov = new IonosphereProvenance(
                "NOAA GloTEC (Live)", "Exact", "30-day median (NOAA GloTEC)",
                "SWPC Kp/Dst/F10.7", "CODE Rapid", "MADR (Live RINEX)",
                "CDDIS IGS ROTI", "Layer 2 BRDC", false, false);
        String summary = prov.compactSummary();
        assertTrue(summary.contains("NOAA GloTEC"));
        assertTrue(summary.contains("Exact"));
        assertTrue(summary.contains("CODE Rapid"));
        assertTrue(prov.mapLegendLine(IonosphereMapMetric.VTEC_TECU, IonosphereBand.L1_E1)
                .contains("NOAA GloTEC"));
    }

    private static IonosphereGridEpoch buildUniformGrid(long epoch, float val) {
        int nLat = 7;
        int nLon = 72;
        float[][] vtec = new float[nLat][nLon];
        for (int i = 0; i < nLat; i++) {
            for (int j = 0; j < nLon; j++) {
                vtec[i][j] = val;
            }
        }
        return new IonosphereGridEpoch(
                epoch, 15.0, -15.0, -5.0, -177.5, 177.5, 5.0, 450.0,
                vtec, null, null);
    }

    private static IonosphereGridEpoch buildPeakGrid(long epoch, double peakLonDeg) {
        int nLat = 7;
        int nLon = 72;
        float[][] vtec = new float[nLat][nLon];
        for (int i = 0; i < nLat; i++) {
            for (int j = 0; j < nLon; j++) {
                double lon = -180.0 + j * 5.0;
                double dlon = ((lon - peakLonDeg + 540.0) % 360.0) - 180.0;
                double peak = 50.0 * Math.exp(-(dlon * dlon) / (2.0 * 10.0 * 10.0));
                vtec[i][j] = (float) (10.0 + peak);
            }
        }
        return new IonosphereGridEpoch(
                epoch, 15.0, -15.0, -5.0, -180.0, 175.0, 5.0, 450.0,
                vtec, null, null);
    }
}
