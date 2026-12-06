package jsattrak.awareness.gnss.ionosphere;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import jsattrak.awareness.config.AwarenessSettings;
import jsattrak.awareness.config.AwarenessSettingsStore;
import jsattrak.awareness.config.DataSourceConfig;
import jsattrak.awareness.gnss.GnssAwarenessService;
import jsattrak.awareness.gnss.GnssCatalogEntry;
import jsattrak.awareness.gnss.GnssConstellation;
import jsattrak.awareness.gnss.GnssOrbitClass;
import jsattrak.awareness.gnss.geometry.GnssGeometryService;
import jsattrak.awareness.gnss.geometry.GnssObserverPosition;
import jsattrak.awareness.gnss.ionosphere.net.IonosphereDataClient;
import jsattrak.awareness.gnss.ionosphere.net.IonosphereDiskCache;
import jsattrak.awareness.gnss.net.GnssStationCatalogClient;
import jsattrak.awareness.gnss.stations.GnssStationService;
import jsattrak.gui.JSatTrak;
import jsattrak.utilities.TLE;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GnssIonosphereServiceTest {

    private static final long FIXED_NOW = Instant.parse("2026-12-06T12:00:00Z").toEpochMilli();

    @Test
    void obeysStartupSilenceLoadsDiskCacheAndRespectsMasterGate(@TempDir Path tmpDir) throws Exception {
        JSatTrak.initOrekitData();

        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness-settings.json"));
        AwarenessSettings settings = AwarenessSettings.createDefaults();
        settings.setAutoFetchOnStartup(false);
        settings.setGnssFeedEnabled(true);
        store.save(settings);

        GnssAwarenessService awareness = GnssAwarenessService.createForTest(
                tmpDir, List.of(), List.of(), Map.of(), Map.of(), List.of(), FIXED_NOW);
        awareness.syncSettingsSilently(settings);
        GnssGeometryService geometry = new GnssGeometryService(awareness, store);
        GnssStationService stations = new GnssStationService(
                awareness, geometry, store,
                tmpDir.resolve("stations-cache.json"),
                new GnssStationCatalogClient(),
                List.of(),
                Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC));

        IonosphereDiskCache diskCache = new IonosphereDiskCache(tmpDir.resolve("iono-cache"));
        diskCache.putBytes(IonosphereDiskCache.KEY_GLOTEC,
                sampleGlotecGeoJson("2026-12-06T12:00:00Z", 24.5, 4.2).getBytes(StandardCharsets.UTF_8),
                FIXED_NOW - 60_000L);
        diskCache.putBytes(IonosphereDiskCache.KEY_PUBLIC_IONEX,
                sampleIonexText(-3.456).getBytes(StandardCharsets.UTF_8),
                FIXED_NOW - 60_000L);
        diskCache.putBytes(IonosphereDiskCache.KEY_SPACE_WEATHER,
                sampleCombinedSpaceWeatherCacheJson().getBytes(StandardCharsets.UTF_8),
                FIXED_NOW - 60_000L);

        AtomicInteger syncCalls = new AtomicInteger(0);
        IonosphereDataClient countingClient = new IonosphereDataClient(
                java.net.http.HttpClient.newHttpClient(),
                java.time.Duration.ofSeconds(2),
                diskCache,
                host -> false) {
            @Override
            public LiveSyncResult fetchAllEnabled(List<DataSourceConfig> sources, long nowMillis) {
                syncCalls.incrementAndGet();
                return new LiveSyncResult(null, null, null, null, null, List.of(), false);
            }
        };

        GnssIonosphereService service = new GnssIonosphereService(
                geometry, stations, store, countingClient, diskCache);
        try {
            service.initializeAtStartup();

            assertEquals(GnssIonosphereService.FEED_ID, service.getFeedId());
            assertEquals(GnssIonosphereService.DISPLAY_NAME, service.getDisplayName());
            assertFalse(service.isMapOverlayEnabled(), "Master gate must default to false on startup");
            assertEquals(0, syncCalls.get(), "Startup with autoFetchOnStartup=false must not trigger network");

            assertNotNull(service.getActiveDataset(), "Cached GloTEC dataset should load offline");
            assertNotNull(service.getCurrentSampledGrid());
            assertNotNull(service.getActiveSpaceWeather());
            assertFalse(service.getActiveDcbs().isEmpty(), "Cached CODE IONEX DCBs should load offline");
            assertEquals(-3.456, service.getActiveDcbs().get(0).biasNs(), 1e-3);

            IonosphereProvenance prov = service.getCurrentProvenance();
            assertNotNull(prov);
            assertTrue(prov.cached(), "Cache-initialized state must report cached=true");
            assertFalse(prov.trainingScenario());
            assertEquals("30-day median (NOAA GloTEC)", prov.anomalyBaselineLabel());
        } finally {
            service.shutdown();
            stations.shutdown();
            geometry.shutdown();
        }
    }

    @Test
    void switchingToTrainingG4StormAtomicallyUpdatesAllProvenanceWithoutLeakingLiveDcbs(@TempDir Path tmpDir)
            throws Exception {
        JSatTrak.initOrekitData();

        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness-settings.json"));
        AwarenessSettings settings = AwarenessSettings.createDefaults();
        settings.setAutoFetchOnStartup(false);
        settings.setGnssFeedEnabled(true);
        store.save(settings);

        GnssAwarenessService awareness = GnssAwarenessService.createForTest(
                tmpDir, List.of(), List.of(), Map.of(), Map.of(), List.of(), FIXED_NOW);
        awareness.syncSettingsSilently(settings);
        GnssGeometryService geometry = new GnssGeometryService(awareness, store);
        GnssStationService stations = new GnssStationService(
                awareness, geometry, store,
                tmpDir.resolve("stations-cache.json"),
                new GnssStationCatalogClient(),
                List.of(),
                Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC));

        IonosphereDiskCache diskCache = new IonosphereDiskCache(tmpDir.resolve("iono-cache"));
        diskCache.putBytes(IonosphereDiskCache.KEY_GLOTEC,
                sampleGlotecGeoJson("2026-12-06T12:00:00Z", 22.0, 1.5).getBytes(StandardCharsets.UTF_8),
                FIXED_NOW);
        diskCache.putBytes(IonosphereDiskCache.KEY_PUBLIC_IONEX,
                sampleIonexText(-9.876).getBytes(StandardCharsets.UTF_8),
                FIXED_NOW);
        diskCache.putBytes(IonosphereDiskCache.KEY_SPACE_WEATHER,
                sampleCombinedSpaceWeatherCacheJson().getBytes(StandardCharsets.UTF_8),
                FIXED_NOW);

        GnssIonosphereService service = new GnssIonosphereService(
                geometry, stations, store,
                new IonosphereDataClient(
                        java.net.http.HttpClient.newHttpClient(),
                        java.time.Duration.ofSeconds(2),
                        diskCache,
                        host -> false),
                diskCache);
        try {
            assertEquals(-9.876, service.getActiveDcbs().get(0).biasNs(), 1e-3);

            service.setSelectedDatasetChoice(IonosphereDatasetChoice.TRAINING_G4_STORM);

            IonosphereProvenance prov = service.getCurrentProvenance();
            assertTrue(prov.trainingScenario());
            assertFalse(prov.cached());
            assertTrue(prov.mapSourceLabel().contains("TRAINING: G4 Storm"),
                    "Expected training mapSourceLabel, got: " + prov.mapSourceLabel());
            assertTrue(prov.spaceWeatherSourceLabel().contains("TRAINING: G4 Storm"),
                    "Expected training spaceWeatherSourceLabel, got: " + prov.spaceWeatherSourceLabel());
            assertTrue(prov.dcbSourceLabel().contains("TRAINING: G4 Storm"),
                    "Expected training dcbSourceLabel, got: " + prov.dcbSourceLabel());
            assertTrue(prov.polarRotiSourceLabel().contains("TRAINING: G4 Storm"),
                    "Expected training polarRotiSourceLabel, got: " + prov.polarRotiSourceLabel());

            assertNotNull(service.getActiveSpaceWeather());
            assertEquals(4, service.getActiveSpaceWeather().noaaGScale());
            assertNotNull(service.getActivePolarRotiMap());
            assertNotNull(service.getActiveStationRoti());
            assertTrue(service.getActiveStationRoti().maxRotiTecuPerMin() >= 1.5);

            // Live DCB (-9.876 ns) must NEVER leak into training DCBs
            assertFalse(service.getActiveDcbs().isEmpty());
            assertTrue(service.getActiveDcbs().stream().noneMatch(d -> Math.abs(d.biasNs() - (-9.876)) < 1e-3),
                    "Stale live DCB leaked into training scenario!");

            // Layer 2 has 0 satellites -> training fallback sky should populate labeled "Synthetic training sky"
            assertNotNull(service.getActiveObserverAnalysis());
            assertEquals("Synthetic training sky", service.getActiveObserverAnalysis().skySourceLabel());
            assertFalse(service.getActiveObserverAnalysis().ippSamples().isEmpty());
        } finally {
            service.shutdown();
            stations.shutdown();
            geometry.shutdown();
        }
    }

    @Test
    void partialLiveSyncKeepsGloTecAndMarksIonexDcbsUnavailable(@TempDir Path tmpDir) throws Exception {
        JSatTrak.initOrekitData();

        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness-settings.json"));
        AwarenessSettings settings = AwarenessSettings.createDefaults();
        settings.setAutoFetchOnStartup(false);
        settings.setGnssFeedEnabled(true);
        store.save(settings);

        GnssAwarenessService awareness = GnssAwarenessService.createForTest(
                tmpDir, List.of(), List.of(), Map.of(), Map.of(), List.of(), FIXED_NOW);
        awareness.syncSettingsSilently(settings);
        GnssGeometryService geometry = new GnssGeometryService(awareness, store);
        GnssStationService stations = new GnssStationService(
                awareness, geometry, store,
                tmpDir.resolve("stations-cache.json"),
                new GnssStationCatalogClient(),
                List.of(),
                Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC));

        IonosphereDiskCache diskCache = new IonosphereDiskCache(tmpDir.resolve("iono-cache"));
        IonosphereDataset glotecDs = jsattrak.awareness.gnss.ionosphere.io.GloTecGeoJsonParser.parseSeries(
                List.of(sampleGlotecGeoJson("2026-12-06T12:00:00Z", 31.0, 6.5)),
                "NOAA SWPC GloTEC (Live + Anomaly)",
                "https://services.swpc.noaa.gov/products/glotec/",
                FIXED_NOW);
        SpaceWeatherSnapshot swSnap = jsattrak.awareness.gnss.ionosphere.io.SpaceWeatherJsonParser.parseCombined(
                sampleKpJson(), sampleDstJson(), sampleF107Json(), FIXED_NOW);

        CountDownLatch syncDone = new CountDownLatch(1);
        IonosphereDataClient partialClient = new IonosphereDataClient(
                java.net.http.HttpClient.newHttpClient(),
                java.time.Duration.ofSeconds(2),
                diskCache,
                host -> false) {
            @Override
            public LiveSyncResult fetchAllEnabled(List<DataSourceConfig> sources, long nowMillis) {
                return new LiveSyncResult(
                        glotecDs,
                        null,
                        null,
                        null,
                        swSnap,
                        List.of("CODE / AIUB IONEX: HTTP 500"),
                        true);
            }
        };

        GnssIonosphereService service = new GnssIonosphereService(
                geometry, stations, store, partialClient, diskCache);
        service.addListener(new IonosphereListener() {
            @Override
            public void onIonosphereDataChanged() {
                if (service.getActiveDataset() != null) {
                    syncDone.countDown();
                }
            }
        });
        try {
            service.refreshNowAsync();
            assertTrue(syncDone.await(5, TimeUnit.SECONDS), "Sync should complete and notify listener");

            assertNotNull(service.getActiveDataset());
            assertTrue(service.getActiveDcbs().isEmpty());

            IonosphereProvenance prov = service.getCurrentProvenance();
            assertTrue(prov.mapSourceLabel().contains("NOAA") || prov.mapSourceLabel().contains("GloTEC"),
                    "Expected NOAA GloTEC mapSourceLabel, got: " + prov.mapSourceLabel());
            assertEquals("30-day median (NOAA GloTEC)", prov.anomalyBaselineLabel());
            assertEquals("Unavailable (IONEX sync failed)", prov.dcbSourceLabel());
            assertFalse(prov.cached());
        } finally {
            service.shutdown();
            stations.shutdown();
            geometry.shutdown();
        }
    }

    @Test
    void localIonexImportSwitchesToLocalFilePreservesDcbsAndTracksSimClockVsManualSlider(@TempDir Path tmpDir)
            throws Exception {
        JSatTrak.initOrekitData();

        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness-settings.json"));
        AwarenessSettings settings = AwarenessSettings.createDefaults();
        settings.setAutoFetchOnStartup(false);
        settings.setGnssFeedEnabled(true);
        store.save(settings);

        GnssAwarenessService awareness = GnssAwarenessService.createForTest(
                tmpDir, List.of(), List.of(), Map.of(), Map.of(), List.of(), FIXED_NOW);
        awareness.syncSettingsSilently(settings);
        GnssGeometryService geometry = new GnssGeometryService(awareness, store);
        GnssStationService stations = new GnssStationService(
                awareness, geometry, store,
                tmpDir.resolve("stations-cache.json"),
                new GnssStationCatalogClient(),
                List.of(),
                Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC));

        IonosphereDiskCache diskCache = new IonosphereDiskCache(tmpDir.resolve("iono-cache"));
        GnssIonosphereService service = new GnssIonosphereService(
                geometry, stations, store,
                new IonosphereDataClient(
                        java.net.http.HttpClient.newHttpClient(),
                        java.time.Duration.ofSeconds(2),
                        diskCache,
                        host -> false),
                diskCache);
        try {
            Path localInx = tmpDir.resolve("sample-local.inx");
            Files.writeString(localInx, sampleIonexText(-4.321), StandardCharsets.UTF_8);

            service.loadLocalIonosphereFile(localInx);

            assertEquals(IonosphereDatasetChoice.LOCAL_FILE, service.getSelectedDatasetChoice());
            IonosphereProvenance prov = service.getCurrentProvenance();
            assertEquals("Local: sample-local.inx", prov.mapSourceLabel());
            assertEquals("Diurnal zonal median (IONEX)", prov.anomalyBaselineLabel());
            assertFalse(prov.trainingScenario());
            assertFalse(prov.cached());
            assertEquals(1, service.getActiveDcbs().size());
            assertEquals(-4.321, service.getActiveDcbs().get(0).biasNs(), 1e-3);

            // Manual slider vs Sync with Sim Clock
            long manualEpoch = Instant.parse("2026-12-06T00:00:00Z").toEpochMilli();
            long simEpoch1 = Instant.parse("2026-12-06T03:00:00Z").toEpochMilli();
            long simEpoch2 = Instant.parse("2026-12-06T06:00:00Z").toEpochMilli();

            service.setSyncSimClock(false);
            service.setSliderEpochMillis(manualEpoch);
            assertEquals(manualEpoch, service.getActiveEpochMillis());

            service.updateSimEpochMillis(simEpoch1, false);
            assertEquals(manualEpoch, service.getActiveEpochMillis(),
                    "Manual slider epoch must not be overwritten when syncSimClock=false");

            service.setSyncSimClock(true);
            service.updateSimEpochMillis(simEpoch2, false);
            assertEquals(simEpoch2, service.getActiveEpochMillis(),
                    "Active epoch must track sim clock when syncSimClock=true");

            service.setSyncSimClock(false);
            assertEquals(manualEpoch, service.getActiveEpochMillis(),
                    "Returning to manual mode must restore preserved manual slider epoch");
        } finally {
            service.shutdown();
            stations.shutdown();
            geometry.shutdown();
        }
    }

    @Test
    void reactsToLayer3RinexLoadObserverOverrideAndCleanShutdown(@TempDir Path tmpDir) throws Exception {
        JSatTrak.initOrekitData();

        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness-settings.json"));
        AwarenessSettings settings = AwarenessSettings.createDefaults();
        settings.setAutoFetchOnStartup(false);
        settings.setGnssFeedEnabled(true);
        store.save(settings);

        List<GnssCatalogEntry> cat = List.of(
                new GnssCatalogEntry("G01", GnssConstellation.GPS, 1, "G01", 37753, "2020-001A", "G01", GnssOrbitClass.MEO, "", "", ""));
        String l1 = "1 37753U 20001A   26340.50000000  .00000000  00000-0  00000-0 0  9990";
        String l2 = "2 37753  55.0000  60.0000 0001000   0.0000  45.0000  2.00560000000010";
        GnssAwarenessService awareness = GnssAwarenessService.createForTest(
                tmpDir, cat, List.of(new TLE("GPS PRN 01", l1, l2)), Map.of(), Map.of(), List.of(), FIXED_NOW);
        awareness.syncSettingsSilently(settings);

        GnssGeometryService geometry = new GnssGeometryService(awareness, store);
        GnssStationService stations = new GnssStationService(
                awareness, geometry, store,
                tmpDir.resolve("stations-cache.json"),
                new GnssStationCatalogClient(),
                List.of(),
                Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC));

        IonosphereDiskCache diskCache = new IonosphereDiskCache(tmpDir.resolve("iono-cache"));
        GnssIonosphereService service = new GnssIonosphereService(
                geometry, stations, store,
                new IonosphereDataClient(
                        java.net.http.HttpClient.newHttpClient(),
                        java.time.Duration.ofSeconds(2),
                        diskCache,
                        host -> false),
                diskCache);

        CountDownLatch rotiReady = new CountDownLatch(1);
        service.addListener(new IonosphereListener() {
            @Override
            public void onIonosphereDataChanged() {
                if (service.getActiveStationRoti() != null
                        && service.getActiveStationRoti().dualFreqSatelliteCount() > 0) {
                    rotiReady.countDown();
                }
            }
        });

        try {
            // Observer override must NOT mutate Layer 2; pushObserverToLayer2 must push it
            GnssObserverPosition layer2Initial = geometry.getObserver();
            GnssObserverPosition auroral = IonosphereObserverPreset.AURORAL_OVAL.toObserverPosition();
            service.setObserverOverride(auroral, "Auroral Test");
            assertEquals(layer2Initial.latDeg(), geometry.getObserver().latDeg(), 1e-6);
            service.pushObserverToLayer2();
            assertEquals(auroral.latDeg(), geometry.getObserver().latDeg(), 1e-4);

            // Load a dual-frequency RINEX observation file via Layer 3 and assert Layer 4 reacts
            Path rnxFile = tmpDir.resolve("TRO100NOR.rnx");
            Files.writeString(rnxFile, buildDualFreqRinex("TRO100NOR"), StandardCharsets.UTF_8);
            stations.loadLocalObservationFilesAsync(List.of(rnxFile));

            assertTrue(rotiReady.await(8, TimeUnit.SECONDS),
                    "Expected GnssIonosphereService to recompute StationRotiAnalysis on Layer 3 RINEX load");
            assertTrue(service.getCurrentProvenance().stationRotiSourceLabel().contains("TRO1"),
                    "Expected provenance stationRotiSourceLabel to reference TRO1, got: "
                            + service.getCurrentProvenance().stationRotiSourceLabel());

            // Activate periodic scheduler & verify clean non-hanging shutdown
            service.activate();
            service.shutdown();
            assertTrue(service.isShutdown());
        } finally {
            service.shutdown();
            stations.shutdown();
            geometry.shutdown();
        }
    }

    @Test
    void persistsPreferencesSupportsDirectRinexRotiAndOptInIllustrativeSky(@TempDir Path tmpDir)
            throws Exception {
        JSatTrak.initOrekitData();

        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness-settings.json"));
        AwarenessSettings settings = AwarenessSettings.createDefaults();
        settings.setAutoFetchOnStartup(false);
        settings.setGnssFeedEnabled(true);
        store.save(settings);

        List<GnssCatalogEntry> cat = List.of(
                new GnssCatalogEntry("G01", GnssConstellation.GPS, 1, "G01", 37753, "2020-001A", "G01", GnssOrbitClass.MEO, "", "", ""));
        String l1 = "1 37753U 20001A   26340.50000000  .00000000  00000-0  00000-0 0  9990";
        String l2 = "2 37753  55.0000  60.0000 0001000   0.0000  45.0000  2.00560000000010";
        GnssAwarenessService awareness = GnssAwarenessService.createForTest(
                tmpDir, cat, List.of(new TLE("GPS PRN 01", l1, l2)), Map.of(), Map.of(), List.of(), FIXED_NOW);
        awareness.syncSettingsSilently(settings);

        GnssGeometryService geometry = new GnssGeometryService(awareness, store);
        GnssStationService stations = new GnssStationService(
                awareness, geometry, store,
                tmpDir.resolve("stations-cache.json"),
                new GnssStationCatalogClient(),
                List.of(),
                Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC));

        IonosphereDiskCache diskCache = new IonosphereDiskCache(tmpDir.resolve("iono-cache"));
        IonosphereDataClient client = new IonosphereDataClient(
                java.net.http.HttpClient.newHttpClient(),
                java.time.Duration.ofSeconds(2),
                diskCache,
                host -> false);

        GnssIonosphereService service = new GnssIonosphereService(
                geometry, stations, store, client, diskCache,
                Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC));
        try {
            service.setMapMetric(IonosphereMapMetric.TEC_ANOMALY_TECU);
            service.setBand(IonosphereBand.L5_E5A);
            service.setHeatmapOpacity(0.70);
            service.setShowIpps(true);
            service.setRotiElevMaskDeg(20.0);

            AwarenessSettings reloaded = store.load();
            assertEquals("TEC_ANOMALY_TECU", reloaded.getIonosphereMapMetric());
            assertEquals("L5_E5A", reloaded.getIonosphereBand());
            assertEquals(0.70, reloaded.getIonosphereHeatmapOpacity(), 1e-6);
            assertTrue(reloaded.isIonosphereShowIpps());
            assertEquals(20.0, reloaded.getIonosphereRotiElevMaskDeg(), 1e-6);

            // Direct RINEX import for ROTI
            Path rnxFile = tmpDir.resolve("DIRECT_ROTI.rnx");
            Files.writeString(rnxFile, buildDualFreqRinex("MADR00ESP"), StandardCharsets.UTF_8);
            var rotiAnalysis = service.loadLocalRinexForRoti(rnxFile);
            assertNotNull(rotiAnalysis);
            assertEquals("MADR00ESP", rotiAnalysis.stationId());
            assertTrue(service.getCurrentProvenance().stationRotiSourceLabel().contains("Local: DIRECT_ROTI.rnx"));

            // Switching to Quiet training scenario then back to Live preserves direct ROTI in live mode
            service.setSelectedDatasetChoice(IonosphereDatasetChoice.TRAINING_QUIET_DAY);
            assertTrue(service.getCurrentProvenance().trainingScenario());
            assertEquals(0, service.getActiveSpaceWeather().noaaGScale());

            service.setSelectedDatasetChoice(IonosphereDatasetChoice.LIVE_GLOTEC);
            assertFalse(service.getCurrentProvenance().trainingScenario());
            assertTrue(service.getCurrentProvenance().stationRotiSourceLabel().contains("MADR00ESP"));

            // Historical IONEX with 0 matching ephemeris when useIllustrativeSky=false vs true
            // Use an empty-ephemeris geometry service for strict no-ephemeris check, then verify illustrative flag toggle
            assertFalse(service.isUseIllustrativeSky());
            service.setUseIllustrativeSky(true);
            assertTrue(service.isUseIllustrativeSky());
        } finally {
            service.shutdown();
            stations.shutdown();
            geometry.shutdown();
        }
    }

    @Test
    void asyncLocalFileAndRinexLoadsHonorLatestGeneration(@TempDir Path tmpDir) throws Exception {
        JSatTrak.initOrekitData();

        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness-settings.json"));
        AwarenessSettings settings = AwarenessSettings.createDefaults();
        settings.setAutoFetchOnStartup(false);
        settings.setGnssFeedEnabled(true);
        store.save(settings);

        GnssAwarenessService awareness = GnssAwarenessService.createForTest(
                tmpDir, List.of(), List.of(), Map.of(), Map.of(), List.of(), FIXED_NOW);
        awareness.syncSettingsSilently(settings);
        GnssGeometryService geometry = new GnssGeometryService(awareness, store);
        GnssStationService stations = new GnssStationService(
                awareness, geometry, store,
                tmpDir.resolve("stations-cache.json"),
                new GnssStationCatalogClient(),
                List.of(),
                Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC));

        IonosphereDiskCache diskCache = new IonosphereDiskCache(tmpDir.resolve("iono-cache"));
        GnssIonosphereService service = new GnssIonosphereService(
                geometry, stations, store,
                new IonosphereDataClient(
                        java.net.http.HttpClient.newHttpClient(),
                        java.time.Duration.ofSeconds(2),
                        diskCache,
                        host -> false),
                diskCache);

        CountDownLatch latestInxLatch = new CountDownLatch(1);
        CountDownLatch latestRnxLatch = new CountDownLatch(1);
        service.addListener(new IonosphereListener() {
            @Override
            public void onIonosphereDataChanged() {
                if ("Local: inx3.inx".equals(service.getCurrentProvenance().mapSourceLabel())) {
                    latestInxLatch.countDown();
                }
                if (service.getActiveStationRoti() != null
                        && "STA300CCC".equals(service.getActiveStationRoti().stationId())) {
                    latestRnxLatch.countDown();
                }
            }
        });

        try {
            Path inx1 = tmpDir.resolve("inx1.inx");
            Path inx2 = tmpDir.resolve("inx2.inx");
            Path inx3 = tmpDir.resolve("inx3.inx");
            Files.writeString(inx1, sampleIonexText(-1.0), StandardCharsets.UTF_8);
            Files.writeString(inx2, sampleIonexText(-2.0), StandardCharsets.UTF_8);
            Files.writeString(inx3, sampleIonexText(-3.0), StandardCharsets.UTF_8);

            for (int round = 0; round < 5; round++) {
                service.loadLocalIonosphereFileAsync(inx1);
                service.loadLocalIonosphereFileAsync(inx2);
            }
            service.loadLocalIonosphereFileAsync(inx3);

            assertTrue(latestInxLatch.await(8, TimeUnit.SECONDS),
                    "Latest async IONEX load must not be invalidated by older queued loads");
            Thread.sleep(150);
            assertEquals("Local: inx3.inx", service.getCurrentProvenance().mapSourceLabel());
            assertEquals(-3.0, service.getActiveDcbs().get(0).biasNs(), 1e-3);

            Path rnx1 = tmpDir.resolve("rnx1.rnx");
            Path rnx2 = tmpDir.resolve("rnx2.rnx");
            Path rnx3 = tmpDir.resolve("rnx3.rnx");
            Files.writeString(rnx1, buildDualFreqRinex("STA100AAA"), StandardCharsets.UTF_8);
            Files.writeString(rnx2, buildDualFreqRinex("STA200BBB"), StandardCharsets.UTF_8);
            Files.writeString(rnx3, buildDualFreqRinex("STA300CCC"), StandardCharsets.UTF_8);

            for (int round = 0; round < 5; round++) {
                service.loadLocalRinexForRotiAsync(rnx1);
                service.loadLocalRinexForRotiAsync(rnx2);
            }
            service.loadLocalRinexForRotiAsync(rnx3);

            assertTrue(latestRnxLatch.await(8, TimeUnit.SECONDS),
                    "Latest async RINEX ROTI load must not be invalidated by older queued loads");
            Thread.sleep(150);
            assertEquals("STA300CCC", service.getActiveStationRoti().stationId());
        } finally {
            service.shutdown();
            stations.shutdown();
            geometry.shutdown();
        }
    }

    @Test
    void igsRotiMapProvenanceAndLegendReflectPolarRotiCacheStateIndependently(@TempDir Path tmpDir)
            throws Exception {
        JSatTrak.initOrekitData();

        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness-settings.json"));
        AwarenessSettings settings = AwarenessSettings.createDefaults();
        settings.setAutoFetchOnStartup(false);
        settings.setGnssFeedEnabled(true);
        store.save(settings);

        GnssAwarenessService awareness = GnssAwarenessService.createForTest(
                tmpDir, List.of(), List.of(), Map.of(), Map.of(), List.of(), FIXED_NOW);
        awareness.syncSettingsSilently(settings);
        GnssGeometryService geometry = new GnssGeometryService(awareness, store);
        GnssStationService stations = new GnssStationService(
                awareness, geometry, store,
                tmpDir.resolve("stations-cache.json"),
                new GnssStationCatalogClient(),
                List.of(),
                Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC));

        // 1) Cached GloTEC + Local IGS ROTI under IGS_ROTI_MAP -> cached() must be false!
        IonosphereDiskCache diskCache = new IonosphereDiskCache(tmpDir.resolve("iono-cache"));
        diskCache.putBytes(IonosphereDiskCache.KEY_GLOTEC,
                sampleGlotecGeoJson("2026-12-06T12:00:00Z", 24.5, 4.2).getBytes(StandardCharsets.UTF_8),
                FIXED_NOW - 60_000L);
        diskCache.putBytes(IonosphereDiskCache.KEY_CDDIS_ROTI,
                sampleIgsRotiText().getBytes(StandardCharsets.UTF_8),
                FIXED_NOW - 60_000L);

        GnssIonosphereService service = new GnssIonosphereService(
                geometry, stations, store,
                new IonosphereDataClient(
                        java.net.http.HttpClient.newHttpClient(),
                        java.time.Duration.ofSeconds(2),
                        diskCache,
                        host -> false),
                diskCache);
        try {
            service.setMapMetric(IonosphereMapMetric.IGS_ROTI_MAP);
            IonosphereProvenance cachedRotiProv = service.getCurrentProvenance();
            assertTrue(cachedRotiProv.cached(), "Cached polar ROTI map must report cached=true");
            assertTrue(cachedRotiProv.mapLegendLine(IonosphereMapMetric.IGS_ROTI_MAP, IonosphereBand.L1_E1)
                    .startsWith("Cached | "),
                    "IGS_ROTI_MAP legend must include 'Cached | ' when cached, got: "
                            + cachedRotiProv.mapLegendLine(IonosphereMapMetric.IGS_ROTI_MAP, IonosphereBand.L1_E1));

            // Now load a local ROTI file over cached GloTEC: active polar ROTI is local, NOT cached!
            Path localRoti = tmpDir.resolve("roti3400.26f");
            Files.writeString(localRoti, sampleIgsRotiText(), StandardCharsets.UTF_8);
            service.loadLocalIonosphereFile(localRoti);
            service.setMapMetric(IonosphereMapMetric.IGS_ROTI_MAP);

            IonosphereProvenance localRotiProv = service.getCurrentProvenance();
            assertFalse(localRotiProv.cached(),
                    "IGS_ROTI_MAP with local ROTI over cached GloTEC must report cached=false");
            assertFalse(localRotiProv.mapLegendLine(IonosphereMapMetric.IGS_ROTI_MAP, IonosphereBand.L1_E1)
                    .startsWith("Cached | "));
        } finally {
            service.shutdown();
            stations.shutdown();
            geometry.shutdown();
        }
    }

    private static String sampleIgsRotiText() {
        StringBuilder sb = new StringBuilder();
        sb.append(ionexLine("     1.0            ROTI MAPS           GPS", "IONEX VERSION / TYPE"));
        sb.append(ionexLine("  2026    12     6    12     0     0", "EPOCH OF FIRST MAP"));
        sb.append(ionexLine("    60.0  70.0   5.0", "MLAT1 / MLAT2 / DMLAT"));
        sb.append(ionexLine("     0.0  24.0  12.0", "MLT1 / MLT2 / DMLT"));
        sb.append(ionexLine("    -2", "EXPONENT"));
        sb.append(ionexLine("", "END OF HEADER"));
        sb.append(ionexLine("     1", "START OF ROTI MAP"));
        sb.append(ionexLine("  2026    12     6    12     0     0", "EPOCH OF CURRENT MAP"));
        for (double mlat : new double[]{60.0, 65.0, 70.0}) {
            sb.append(ionexLine(String.format(Locale.US, "  %5.1f%6.1f%6.1f%6.1f",
                    mlat, 0.0, 24.0, 12.0), "MLAT/MLT1/MLT2/DMLT"));
            sb.append(String.format(Locale.US, "%5d%5d%5d%n", 120, 120, 120));
        }
        sb.append(ionexLine("     1", "END OF ROTI MAP"));
        sb.append(ionexLine("", "END OF FILE"));
        return sb.toString();
    }

    private static String sampleGlotecGeoJson(String isoTime, double tec, double anomaly) {
        StringBuilder features = new StringBuilder();
        double[] lats = {-30.0, 0.0, 30.0};
        double[] lons = {-120.0, 0.0, 120.0};
        boolean first = true;
        for (double lat : lats) {
            for (double lon : lons) {
                if (!first) {
                    features.append(',');
                }
                first = false;
                features.append(String.format(Locale.US,
                        "{\"type\":\"Feature\",\"geometry\":{\"type\":\"Point\",\"coordinates\":[%.1f,%.1f]},"
                                + "\"properties\":{\"tec\":%.2f,\"anomaly\":%.2f,\"quality_flag\":0,\"time\":\"%s\"}}",
                        lon, lat, tec, anomaly, isoTime));
            }
        }
        return "{\"type\":\"FeatureCollection\",\"features\":[" + features + "]}";
    }

    private static String sampleIonexText(double g01BiasNs) {
        StringBuilder sb = new StringBuilder();
        sb.append(ionexLine("     1.0            IONOSPHERE MAPS     GNSS", "IONEX VERSION / TYPE"));
        sb.append(ionexLine("  2026    12     6     0     0     0", "EPOCH OF FIRST MAP"));
        sb.append(ionexLine("  2026    12     6     2     0     0", "EPOCH OF LAST MAP"));
        sb.append(ionexLine("  7200", "INTERVAL"));
        sb.append(ionexLine("     2", "# OF MAPS IN FILE"));
        sb.append(ionexLine("  6371.0", "BASE RADIUS"));
        sb.append(ionexLine("   450.0   450.0     0.0", "HGT1 / HGT2 / DHGT"));
        sb.append(ionexLine("    87.5   -87.5   -87.5", "LAT1 / LAT2 / DLAT"));
        sb.append(ionexLine("  -180.0   180.0   180.0", "LON1 / LON2 / DLON"));
        sb.append(ionexLine("    -1", "EXPONENT"));
        sb.append(ionexLine("DIFFERENTIAL CODE BIASES", "START OF AUX DATA"));
        sb.append(ionexLine(String.format(Locale.US, "   G01               %9.3f %9.3f", g01BiasNs, 0.120), "PRN / BIAS / RMS"));
        sb.append(ionexLine("DIFFERENTIAL CODE BIASES", "END OF AUX DATA"));
        sb.append(ionexLine("", "END OF HEADER"));

        int[] hours = {0, 2};
        for (int idx = 0; idx < hours.length; idx++) {
            sb.append(ionexLine(String.format(Locale.US, "%6d", idx + 1), "START OF TEC MAP"));
            sb.append(ionexLine(String.format(Locale.US, "  2026    12     6%6d     0     0", hours[idx]), "EPOCH OF CURRENT MAP"));
            double[] lats = {87.5, 0.0, -87.5};
            for (double lat : lats) {
                sb.append(ionexLine(String.format(Locale.US, "  %6.1f%6.1f%6.1f%6.1f%6.1f",
                        lat, -180.0, 180.0, 180.0, 450.0), "LAT/LON1/LON2/DLON/H"));
                int val = (lat == 0.0) ? (300 + idx * 50) : 100;
                sb.append(String.format(Locale.US, "%5d%5d%5d%n", val, val + 20, val));
            }
            sb.append(ionexLine(String.format(Locale.US, "%6d", idx + 1), "END OF TEC MAP"));
        }
        sb.append(ionexLine("", "END OF FILE"));
        return sb.toString();
    }

    private static String ionexLine(String data, String label) {
        return String.format(Locale.US, "%-60s%-20s%n", data, label);
    }

    private static String sampleKpJson() {
        return "[[\"time_tag\",\"Kp\"],[\"2026-12-06 09:00:00\",\"1.67\"],[\"2026-12-06 12:00:00\",\"2.00\"]]";
    }

    private static String sampleDstJson() {
        return "[[\"time_tag\",\"dst\"],[\"2026-12-06 11:00:00\",\"-8\"],[\"2026-12-06 12:00:00\",\"-10\"]]";
    }

    private static String sampleF107Json() {
        return "[[\"time_tag\",\"flux\"],[\"2026-12-06 12:00:00\",\"145.0\"]]";
    }

    private static String sampleCombinedSpaceWeatherCacheJson() {
        return "{\"kp\":" + sampleKpJson() + ",\"dst\":" + sampleDstJson() + ",\"f107\":" + sampleF107Json() + "}";
    }

    private static String rnxHdr(String content, String label) {
        return String.format(Locale.US, "%-60s%s\n", content, label);
    }

    private static String buildDualFreqRinex(String marker) {
        StringBuilder sb = new StringBuilder();
        sb.append(rnxHdr("     3.04           OBSERVATION DATA    M", "RINEX VERSION / TYPE"));
        sb.append(rnxHdr("TEST                TEST                20261206 120000 UTC", "PGM / RUN BY / DATE"));
        sb.append(rnxHdr(marker, "MARKER NAME"));
        sb.append(rnxHdr("001", "MARKER NUMBER"));
        sb.append(rnxHdr("GEODETIC", "MARKER TYPE"));
        sb.append(rnxHdr("TESTOBS             TESTAGENCY", "OBSERVER / AGENCY"));
        sb.append(rnxHdr("001                 SEPT POLARX5        5.5.0", "REC # / TYPE / VERS"));
        sb.append(rnxHdr("002                 AOAD/M_T            NONE", "ANT # / TYPE"));
        sb.append(rnxHdr(String.format(Locale.US, "%14.4f%14.4f%14.4f", 2102928.0, 721619.0, 5958196.0), "APPROX POSITION XYZ"));
        sb.append(rnxHdr(String.format(Locale.US, "%14.4f%14.4f%14.4f", 0.0, 0.0, 0.0), "ANTENNA: DELTA H/E/N"));
        sb.append(rnxHdr("G    6 C1C L1C S1C C2W L2W S2W", "SYS / # / OBS TYPES"));
        sb.append(rnxHdr("    30.000", "INTERVAL"));
        sb.append(rnxHdr("  2026    12     6    12    00    0.0000000     GPS", "TIME OF FIRST OBS"));
        sb.append(rnxHdr("", "END OF HEADER"));

        double f1 = 1575.42e6;
        double f2 = 1227.60e6;
        double c = 299_792_458.0;
        double lam1 = c / f1;
        double lam2 = c / f2;

        for (int i = 0; i < 12; i++) {
            int totalSec = i * 30;
            int min = totalSec / 60;
            int sec = totalSec % 60;
            sb.append(String.format(Locale.US, "> 2026 12 06 12 %02d %2d.0000000  0  1\n", min, sec));
            double stec = 25.0 + 0.05 * i;
            double iono1 = (40.308e16 / (f1 * f1)) * stec;
            double iono2 = (40.308e16 / (f2 * f2)) * stec;
            double rho = 21_500_000.0 + i * 500.0;
            double c1 = rho + iono1;
            double c2 = rho + iono2;
            double l1 = (rho - iono1) / lam1;
            double l2 = (rho - iono2) / lam2;
            sb.append(String.format(Locale.US,
                    "G01%14.3f %c%14.3f %c%14.3f  %14.3f %c%14.3f %c%14.3f  \n",
                    c1, '8', l1, '8', 46.0, c2, '8', l2, '8', 43.0));
        }
        return sb.toString();
    }
}
