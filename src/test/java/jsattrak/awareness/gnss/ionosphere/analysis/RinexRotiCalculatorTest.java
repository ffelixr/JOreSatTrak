package jsattrak.awareness.gnss.ionosphere.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import jsattrak.awareness.config.AwarenessSettingsStore;
import jsattrak.awareness.gnss.GnssAwarenessService;
import jsattrak.awareness.gnss.GnssConstellation;
import jsattrak.awareness.gnss.geometry.GnssDopCalculator;
import jsattrak.awareness.gnss.geometry.GnssEphemerisProvider;
import jsattrak.awareness.gnss.geometry.GnssGeometryService;
import jsattrak.awareness.gnss.stations.GnssReferenceStation;
import jsattrak.awareness.gnss.stations.GnssStationListener;
import jsattrak.awareness.gnss.stations.GnssStationNetwork;
import jsattrak.awareness.gnss.stations.GnssStationService;
import jsattrak.awareness.gnss.stations.GnssStationStatus;
import jsattrak.awareness.gnss.stations.analysis.GnssStationAnalysis;
import jsattrak.awareness.gnss.stations.obs.GnssObservationSource;
import jsattrak.awareness.gnss.stations.obs.RinexObservationData;
import jsattrak.gui.JSatTrak;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.orekit.gnss.ObservationType;
import org.orekit.gnss.PredefinedObservationType;

class RinexRotiCalculatorTest {

    private static final double SPEED_OF_LIGHT = 299_792_458.0;
    private static final double K_IONO = 40.308e16;
    private static final double F1_GPS = 1575.42e6;
    private static final double F2_GPS = 1227.60e6;
    private static final double LAM1_GPS = SPEED_OF_LIGHT / F1_GPS;
    private static final double LAM2_GPS = SPEED_OF_LIGHT / F2_GPS;

    @Test
    void calmTrackYieldsQuietRotiBelowPointZeroFive() {
        long t0 = Instant.parse("2024-06-01T00:15:00Z").toEpochMilli();
        GnssReferenceStation station = testStation(t0);

        List<RinexObservationData.EpochRecord> epochs = new ArrayList<>();
        for (int i = 0; i < 40; i++) { // 20 minutes at 30 s
            long ep = t0 + i * 30_000L;
            double rho = 21_500_000.0 + i * 120.0;
            double stec = 15.0 + 0.005 * i; // slow background drift 0.01 TECU/min
            epochs.add(epochRecord(ep, "G01", gpsL1L2Sample("G01", rho, stec, 0.0, 0)));
        }

        RinexObservationData data = buildData(station, epochs);
        StationRotiAnalysis analysis = RinexRotiCalculator.compute(
                data, station, "Synthetic Calm", null, 15.0, 450.0);

        assertEquals("Synthetic Calm", analysis.obsSourceLabel());
        assertFalse(analysis.elevationFiltered());
        assertEquals("Unfiltered (no ephemeris)", analysis.elevationFilterNote());
        assertEquals(RotiSeverity.QUIET, analysis.severity());
        assertTrue(analysis.maxRotiTecuPerMin() < 0.05,
                "Expected calm ROTI < 0.05, got " + analysis.maxRotiTecuPerMin());
        assertEquals(0, analysis.totalArcSplits());
    }

    @Test
    void severeStormScintillationSurvivesArcSplittingWithoutFalseMwOrGfTrip() {
        long t0 = Instant.parse("2024-06-01T00:15:00Z").toEpochMilli();
        GnssReferenceStation station = testStation(t0);

        // Rapid +-1.5 TECU oscillation per 30 s step -> |dPhi_GF| ~ 0.16 m (< 1.5 m), zero MW jump
        List<RinexObservationData.EpochRecord> epochs = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            long ep = t0 + i * 30_000L;
            double rho = 21_500_000.0 + i * 120.0;
            double stec = 30.0 + ((i % 2 == 0) ? 0.0 : 1.5);
            epochs.add(epochRecord(ep, "G01", gpsL1L2Sample("G01", rho, stec, 0.0, 0)));
        }

        RinexObservationData data = buildData(station, epochs);
        StationRotiAnalysis analysis = RinexRotiCalculator.compute(
                data, station, "Synthetic Severe Storm", null, 15.0, 450.0);

        assertEquals(0, analysis.totalArcSplits(),
                "True storm scintillation must not trigger false MW or GF arc splits");
        assertEquals(RotiSeverity.SEVERE, analysis.severity());
        assertTrue(analysis.p95RotiTecuPerMin() >= 1.5,
                "Expected SEVERE ROTI >= 1.5 TECU/min, got " + analysis.p95RotiTecuPerMin());
        assertTrue(analysis.maxRotiTecuPerMin() >= 1.5);
    }

    @Test
    void splitsArcsAtFiveCycleSlipLliFlagAndDataGapWithZeroFalseRotiSpike() {
        long t0 = Instant.parse("2024-06-01T00:15:00Z").toEpochMilli();
        GnssReferenceStation station = testStation(t0);

        List<RinexObservationData.EpochRecord> epochs = new ArrayList<>();
        long currentEpoch = t0;
        double l1OffsetCycles = 0.0;
        for (int i = 0; i < 45; i++) {
            if (i == 30) {
                // Inject a 120 s data gap (> 60 s)
                currentEpoch += 90_000L;
            }
            if (i == 12) {
                // Inject 5-cycle L1 slip (|dN_WL| = 5.0 > 3.0) with LLI = 0
                l1OffsetCycles += 5.0;
            }
            int lli = (i == 22) ? 1 : 0;
            if (i == 22) {
                // Also shift L1 at LLI = 1 event to verify clean reset
                l1OffsetCycles += 2.0;
            }
            double rho = 21_500_000.0 + i * 100.0;
            double stec = 18.0; // constant TEC
            epochs.add(epochRecord(currentEpoch, "G01", gpsL1L2Sample("G01", rho, stec, l1OffsetCycles, lli)));
            currentEpoch += 30_000L;
        }

        RinexObservationData data = buildData(station, epochs);
        StationRotiAnalysis analysis = RinexRotiCalculator.compute(
                data, station, "Synthetic Slip+Gap", null, 15.0, 450.0);

        assertEquals(3, analysis.totalArcSplits(),
                "Expected 3 arc splits (5-cycle MW slip, LLI=1, and 120 s gap)");
        assertEquals(RotiSeverity.QUIET, analysis.severity());
        assertTrue(analysis.maxRotiTecuPerMin() < 0.05,
                "Expected zero false ROTI spike (< 0.05), got " + analysis.maxRotiTecuPerMin());
    }

    @Test
    void excludesLowElevationSatelliteWhenEphemerisSupplied(@TempDir Path tmpDir) throws Exception {
        JSatTrak.initOrekitData();
        long t0 = Instant.parse("2024-06-01T00:15:00Z").toEpochMilli();
        GnssReferenceStation station = testStation(t0);

        // SP3 with G01 at el = 45 deg (above 15 deg mask) and G02 at el = 8 deg (below 15 deg mask)
        Path sp3File = tmpDir.resolve("roti_mask.sp3");
        Files.writeString(sp3File, buildSp3TwoSvs(station.latDeg(), station.lonDeg(), station.altMeters()),
                StandardCharsets.UTF_8);
        GnssEphemerisProvider ephemerisProvider = new GnssEphemerisProvider();
        ephemerisProvider.loadLocalFile(sp3File);

        List<RinexObservationData.EpochRecord> epochs = new ArrayList<>();
        for (int i = 0; i < 30; i++) { // 15 min at 30 s
            long ep = t0 + i * 30_000L;
            double rho = 21_500_000.0 + i * 50.0;
            Map<String, RinexObservationData.SatelliteObsSample> sats = new LinkedHashMap<>();
            // G01 calm above mask
            sats.put("G01", gpsL1L2Sample("G01", rho, 14.0, 0.0, 0));
            // G02 noisy below mask (8 deg) -> must be excluded when mask=15 deg
            sats.put("G02", gpsL1L2Sample("G02", rho, 20.0 + ((i % 2 == 0) ? 0.0 : 2.0), 0.0, 0));
            epochs.add(new RinexObservationData.EpochRecord(ep, 0.0, sats));
        }

        RinexObservationData data = buildData(station, epochs);
        StationRotiAnalysis filtered = RinexRotiCalculator.compute(
                data, station, "SP3-Filtered", ephemerisProvider, 15.0, 450.0);

        assertTrue(filtered.elevationFiltered());
        assertFalse(filtered.elevationFilterNote().contains("Unfiltered"));
        assertEquals(1, filtered.satelliteSummaries().size(),
                "G02 at 8 deg must be excluded by 15 deg elevation mask");
        assertEquals("G01", filtered.satelliteSummaries().get(0).prnId());
        assertEquals(RotiSeverity.QUIET, filtered.severity());
        assertTrue(Double.isFinite(filtered.satelliteSummaries().get(0).peakIppLatDeg()));
        assertTrue(Double.isFinite(filtered.satelliteSummaries().get(0).peakIppLonDeg()));

        // Without ephemeris, falls back cleanly with explicit provenance note
        StationRotiAnalysis unfiltered = RinexRotiCalculator.compute(
                data, station, "No-Ephemeris", null, 15.0, 450.0);
        assertFalse(unfiltered.elevationFiltered());
        assertEquals("Unfiltered (no ephemeris)", unfiltered.elevationFilterNote());
        assertEquals(2, unfiltered.satelliteSummaries().size());
    }

    @Test
    void phaseOnlyObsFallsBackToGrossGfJumpGuardWithoutCode() {
        long t0 = Instant.parse("2024-06-01T00:15:00Z").toEpochMilli();
        GnssReferenceStation station = testStation(t0);

        List<RinexObservationData.EpochRecord> epochs = new ArrayList<>();
        double l1SlipCycles = 0.0;
        for (int i = 0; i < 30; i++) {
            long ep = t0 + i * 30_000L;
            double rho = 21_500_000.0 + i * 100.0;
            if (i == 15) {
                // 10-cycle L1 jump (~1.90 m GF jump > 1.5 m) with NO pseudorange present
                l1SlipCycles += 10.0;
            }
            double i1 = (K_IONO / (F1_GPS * F1_GPS)) * 12.0;
            double i2 = (K_IONO / (F2_GPS * F2_GPS)) * 12.0;
            RinexObservationData.SatelliteObsSample phaseOnly = new RinexObservationData.SatelliteObsSample(
                    "G05",
                    GnssConstellation.GPS,
                    Map.of(
                            PredefinedObservationType.L1C, (rho - i1) / LAM1_GPS + l1SlipCycles,
                            PredefinedObservationType.L2W, (rho - i2) / LAM2_GPS),
                    Map.of(),
                    Map.of(),
                    false,
                    null);
            epochs.add(epochRecord(ep, "G05", phaseOnly));
        }

        RinexObservationData data = buildData(station, epochs);
        StationRotiAnalysis analysis = RinexRotiCalculator.compute(
                data, station, "Phase-Only", null, 15.0, 450.0);

        assertEquals(1, analysis.totalArcSplits());
        assertEquals(RotiSeverity.QUIET, analysis.severity());
        assertTrue(analysis.maxRotiTecuPerMin() < 0.05);
    }

    @Test
    void gnssStationServiceExposesLoadedObservationDataAndStationReadOnly(@TempDir Path tmpDir) throws Exception {
        JSatTrak.initOrekitData();
        long t0 = Instant.parse("2024-06-01T00:15:00Z").toEpochMilli();
        GnssReferenceStation station = testStation(t0);
        List<RinexObservationData.EpochRecord> epochs = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            epochs.add(epochRecord(t0 + i * 30_000L, "G01",
                    gpsL1L2Sample("G01", 21_500_000.0 + i * 50.0, 14.0, 0.0, 0)));
        }
        RinexObservationData obs = buildData(station, epochs);

        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("settings.json"));
        GnssAwarenessService awareness = GnssAwarenessService.createForTest(
                tmpDir, List.of(), List.of(), Map.of(), Map.of(), List.of());
        GnssGeometryService geometry = new GnssGeometryService(awareness, store);
        GnssObservationSource mockObsSource = new GnssObservationSource() {
            @Override public String getSourceId() { return "mock"; }
            @Override public String getDisplayName() { return "Mock"; }
            @Override public boolean supportsNetwork(GnssStationNetwork network) { return true; }
            @Override public boolean isRealTimeStream() { return false; }
            @Override public ObservationFetchResult fetchObservations(GnssReferenceStation st, ObservationQuery q) {
                return new ObservationFetchResult(station, obs, "Mock", "mock://obs", t0, "RNX3");
            }
        };
        GnssStationService stationService = new GnssStationService(
                awareness, geometry, store, tmpDir.resolve("stations.json"),
                null, List.of(mockObsSource), null);
        try {
            assertEquals(null, stationService.getLoadedObservationData());
            assertEquals(null, stationService.getLoadedObservationStation());

            CountDownLatch loadedLatch = new CountDownLatch(1);
            stationService.addListener(new GnssStationListener() {
                @Override
                public void onInspectionUpdated(GnssStationAnalysis analysis) {
                    if (analysis != null) {
                        loadedLatch.countDown();
                    }
                }
            });
            stationService.selectStation(station.stationId());
            stationService.fetchSelectedStationObservationsAsync();
            assertTrue(loadedLatch.await(5, TimeUnit.SECONDS));

            assertEquals(obs, stationService.getLoadedObservationData());
            assertEquals(station.stationId(), stationService.getLoadedObservationStation().stationId());

            StationRotiAnalysis roti = RinexRotiCalculator.compute(
                    stationService.getLoadedObservationData(),
                    stationService.getLoadedObservationStation(),
                    stationService.getLoadedObsSourceName(),
                    null, 15.0, 450.0);
            assertEquals(station.stationId(), roti.stationId());
            assertEquals("Mock", roti.obsSourceLabel());
            assertEquals(RotiSeverity.QUIET, roti.severity());
        } finally {
            stationService.shutdown();
            geometry.shutdown();
        }
    }

    private static GnssReferenceStation testStation(long epoch) {
        double lat = 40.4292;
        double lon = -4.2497;
        double alt = 829.5;
        double[] ecef = GnssDopCalculator.geodeticToEcef(lat, lon, alt);
        return new GnssReferenceStation(
                "MADR00ESP", "MADR", "Madrid", "ESP", GnssStationNetwork.IGS,
                EnumSet.of(GnssStationNetwork.IGS), lat, lon, alt, ecef,
                "SEPT POLARX5", "5.5.0", "AOAD/M_T", "NONE",
                EnumSet.of(GnssConstellation.GPS), List.of(), epoch, 10, Double.NaN,
                GnssStationStatus.ONLINE, "");
    }

    private static RinexObservationData buildData(
            GnssReferenceStation station, List<RinexObservationData.EpochRecord> epochs) {
        long first = epochs.get(0).epochMillis();
        long last = epochs.get(epochs.size() - 1).epochMillis();
        RinexObservationData.HeaderSummary hdr = new RinexObservationData.HeaderSummary(
                station.stationId(), station.receiverModel(), station.receiverFirmware(),
                station.antennaModel(), station.monumentEcef(), 30.0, first, last,
                "DBHZ", new EnumMap<>(GnssConstellation.class), List.of());
        return new RinexObservationData(hdr, epochs);
    }

    private static RinexObservationData.EpochRecord epochRecord(
            long epochMillis, String prn, RinexObservationData.SatelliteObsSample sample) {
        return new RinexObservationData.EpochRecord(epochMillis, 0.0, Map.of(prn, sample));
    }

    private static RinexObservationData.SatelliteObsSample gpsL1L2Sample(
            String prnId, double rhoMeters, double stecTecu, double l1SlipCycles, int lli1) {
        double i1 = (K_IONO / (F1_GPS * F1_GPS)) * stecTecu;
        double i2 = (K_IONO / (F2_GPS * F2_GPS)) * stecTecu;
        double c1 = rhoMeters + i1;
        double c2 = rhoMeters + i2;
        double l1 = (rhoMeters - i1) / LAM1_GPS + l1SlipCycles;
        double l2 = (rhoMeters - i2) / LAM2_GPS;
        Map<ObservationType, Integer> lliMap = lli1 != 0
                ? Map.of(PredefinedObservationType.L1C, lli1)
                : Map.of();
        return new RinexObservationData.SatelliteObsSample(
                prnId,
                GnssConstellation.GPS,
                Map.of(
                        PredefinedObservationType.C1C, c1,
                        PredefinedObservationType.L1C, l1,
                        PredefinedObservationType.C2W, c2,
                        PredefinedObservationType.L2W, l2,
                        PredefinedObservationType.S1C, 45.0,
                        PredefinedObservationType.S2W, 42.0),
                lliMap,
                Map.of(),
                false,
                null);
    }

    private static String buildSp3TwoSvs(double latDeg, double lonDeg, double altM) {
        StringBuilder sb = new StringBuilder();
        sb.append("#cP2024  6  1  0  0  0.00000000       9 ORBIT IGS20 HLM  IGS\n");
        sb.append("## 2316 518400.00000000   900.00000000 60462 0.0000000000000\n");
        sb.append("+    2   G01G02  0  0  0  0  0  0  0  0  0  0  0  0  0  0  0\n");
        for (int i = 0; i < 4; i++) {
            sb.append("+          0  0  0  0  0  0  0  0  0  0  0  0  0  0  0  0  0\n");
        }
        for (int i = 0; i < 5; i++) {
            sb.append("++         0  0  0  0  0  0  0  0  0  0  0  0  0  0  0  0  0\n");
        }
        sb.append("%c G  cc GPS ccc cccc cccc cccc cccc ccccc ccccc ccccc ccccc\n");
        sb.append("%c cc cc ccc ccc cccc cccc cccc cccc ccccc ccccc ccccc ccccc\n");
        sb.append("%f  1.2500000  1.025000000  0.00000000000  0.000000000000000\n");
        sb.append("%f  0.0000000  0.000000000  0.00000000000  0.000000000000000\n");
        sb.append("%i    0    0    0    0      0      0      0      0         0\n");
        sb.append("%i    0    0    0    0      0      0      0      0         0\n");
        for (int i = 0; i < 4; i++) {
            sb.append("/* ROTI mask test\n");
        }
        double[][] defs = {
                {45.0, 45.0},   // G01: 45 deg elevation
                {180.0, 8.0}    // G02: 8 deg elevation
        };
        String[] names = {"PG01", "PG02"};
        for (int step = 0; step < 9; step++) {
            int min = step * 15;
            sb.append(String.format(Locale.US, "*  2024  6  1 %2d %2d  0.00000000%n", min / 60, min % 60));
            for (int k = 0; k < names.length; k++) {
                double[] p = enuPointToEcefKm(latDeg, lonDeg, altM, defs[k][0], defs[k][1], 21_500_000.0);
                sb.append(String.format(Locale.US, "%s%14.6f%14.6f%14.6f%14.6f%n", names[k], p[0], p[1], p[2], 10.0));
            }
        }
        sb.append("EOF\n");
        return sb.toString();
    }

    private static double[] enuPointToEcefKm(
            double latDeg, double lonDeg, double altM,
            double azDeg, double elDeg, double rangeM) {
        double[] obs = GnssDopCalculator.geodeticToEcef(latDeg, lonDeg, altM);
        double az = Math.toRadians(azDeg);
        double el = Math.toRadians(elDeg);
        double e = rangeM * Math.cos(el) * Math.sin(az);
        double n = rangeM * Math.cos(el) * Math.cos(az);
        double u = rangeM * Math.sin(el);
        double lat = Math.toRadians(latDeg);
        double lon = Math.toRadians(lonDeg);
        double sinLat = Math.sin(lat), cosLat = Math.cos(lat);
        double sinLon = Math.sin(lon), cosLon = Math.cos(lon);
        double dx = -sinLon * e - sinLat * cosLon * n + cosLat * cosLon * u;
        double dy = cosLon * e - sinLat * sinLon * n + cosLat * sinLon * u;
        double dz = cosLat * n + sinLat * u;
        return new double[]{(obs[0] + dx) / 1000.0, (obs[1] + dy) / 1000.0, (obs[2] + dz) / 1000.0};
    }

    @Test
    void phaseOnlyFallbackResolvesNullConstellationAndDualFreqUsesPhaseFrequencies() {
        long t0 = Instant.parse("2024-06-01T00:15:00Z").toEpochMilli();
        GnssReferenceStation station = testStation(t0);

        // 1) Phase-only sample with sample.constellation() == null for Galileo E05 (E1 + E5a)
        double fE1 = 1575.42e6;
        double fE5a = 1176.45e6;
        double lamE1 = SPEED_OF_LIGHT / fE1;
        double lamE5a = SPEED_OF_LIGHT / fE5a;

        List<RinexObservationData.EpochRecord> nullConstEpochs = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            long ep = t0 + i * 30_000L;
            double rho = 23_200_000.0 + i * 90.0;
            double stec = 25.0 + ((i % 2 == 0) ? 0.0 : 1.5);
            double i1 = (K_IONO / (fE1 * fE1)) * stec;
            double i5 = (K_IONO / (fE5a * fE5a)) * stec;
            RinexObservationData.SatelliteObsSample nullSysPhaseOnly = new RinexObservationData.SatelliteObsSample(
                    "E05",
                    null,
                    Map.of(
                            PredefinedObservationType.L1C, (rho - i1) / lamE1,
                            PredefinedObservationType.L5X, (rho - i5) / lamE5a),
                    Map.of(),
                    Map.of(),
                    false,
                    null);
            nullConstEpochs.add(epochRecord(ep, "E05", nullSysPhaseOnly));
        }

        StationRotiAnalysis nullConstAnalysis = RinexRotiCalculator.compute(
                buildData(station, nullConstEpochs), station, "Null-Const-PhaseOnly", null, 15.0, 450.0);
        assertEquals(1, nullConstAnalysis.dualFreqSatelliteCount(),
                "Phase-only fallback must resolve constellation from PRN prefix 'E' when sample.constellation() is null");
        assertEquals(GnssConstellation.GALILEO, nullConstAnalysis.satelliteSummaries().get(0).constellation());
        assertEquals(RotiSeverity.SEVERE, nullConstAnalysis.severity());

        // 2) Mismatched code/phase band on GPS: C1C+L1C paired with C2W (1227.60 MHz) + L5X (1176.45 MHz)
        // Constant STEC = 20.0 TECU, changing range rho, with exact L5X geometry-free scaling -> ZERO false ROT/ROTI!
        // If f2 were erroneously taken from C2W (1227.60 MHz), phiGf would vary or scale wrong, or MW would falsely slip!
        List<RinexObservationData.EpochRecord> mismatchedEpochs = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            long ep = t0 + i * 30_000L;
            double rho = 21_500_000.0 + i * 500.0;
            double stec = 20.0; // strictly constant STEC -> true ROT = 0, true ROTI = 0
            double i1 = (K_IONO / (F1_GPS * F1_GPS)) * stec;
            double i2 = (K_IONO / (F2_GPS * F2_GPS)) * stec;
            double i5 = (K_IONO / (fE5a * fE5a)) * stec;
            RinexObservationData.SatelliteObsSample mixed = new RinexObservationData.SatelliteObsSample(
                    "G08",
                    GnssConstellation.GPS,
                    Map.of(
                            PredefinedObservationType.C1C, rho + i1,
                            PredefinedObservationType.L1C, (rho - i1) / LAM1_GPS,
                            PredefinedObservationType.C2W, rho + i2,
                            PredefinedObservationType.L5X, (rho - i5) / lamE5a),
                    Map.of(),
                    Map.of(),
                    false,
                    null);
            mismatchedEpochs.add(epochRecord(ep, "G08", mixed));
        }

        StationRotiAnalysis mismatchedAnalysis = RinexRotiCalculator.compute(
                buildData(station, mismatchedEpochs), station, "Mixed-C2W-L5X", null, 15.0, 450.0);
        assertEquals(1, mismatchedAnalysis.dualFreqSatelliteCount());
        assertEquals(0, mismatchedAnalysis.totalArcSplits(),
                "Mismatched C2W/L5X must not trigger false MW cycle slips from mismatched code/phase frequencies");
        assertTrue(mismatchedAnalysis.maxRotiTecuPerMin() < 1e-4,
                "Expected ~0 ROTI when using L5X phase frequency for constant STEC, got "
                        + mismatchedAnalysis.maxRotiTecuPerMin());
    }
}
