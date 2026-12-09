package jsattrak.awareness.gnss.sbas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import jsattrak.awareness.config.AwarenessSettings;
import jsattrak.awareness.config.AwarenessSettingsStore;
import jsattrak.awareness.config.DataSourceConfig;
import jsattrak.awareness.gnss.GnssAwarenessService;
import jsattrak.awareness.gnss.GnssCatalogEntry;
import jsattrak.awareness.gnss.GnssConstellation;
import jsattrak.awareness.gnss.GnssOrbitClass;
import jsattrak.awareness.gnss.GnssOrbitPropagator;
import jsattrak.awareness.gnss.geometry.GnssGeometryService;
import jsattrak.awareness.gnss.geometry.GnssObserverPosition;
import jsattrak.awareness.gnss.ionosphere.GnssIonosphereService;
import jsattrak.awareness.gnss.ionosphere.net.IonosphereDataClient;
import jsattrak.awareness.gnss.ionosphere.net.IonosphereDiskCache;
import jsattrak.awareness.gnss.net.GnssStationCatalogClient;
import jsattrak.awareness.gnss.sbas.analysis.SbasAvailabilityGrid;
import jsattrak.awareness.gnss.sbas.analysis.SbasProtectionLevelSolution;
import jsattrak.awareness.gnss.sbas.analysis.SbasTimelineSample;
import jsattrak.awareness.gnss.sbas.io.NmeaIntegrityLog;
import jsattrak.awareness.gnss.sbas.io.NmeaReceiverIntegrityParser;
import jsattrak.awareness.gnss.sbas.io.SbasCorrectionSnapshot;
import jsattrak.awareness.gnss.sbas.io.SbasCrc24q;
import jsattrak.awareness.gnss.sbas.io.SbasEmsParser;
import jsattrak.awareness.gnss.sbas.io.SbasTrainingScenarios;
import jsattrak.awareness.gnss.sbas.net.GeoOperatorUpdate;
import jsattrak.awareness.gnss.sbas.net.SbasDataClient;
import jsattrak.awareness.gnss.sbas.net.SbasDiskCache;
import jsattrak.awareness.gnss.stations.GnssStationService;
import jsattrak.awareness.tle.PayloadTleMatcher;
import jsattrak.gui.JSatTrak;
import jsattrak.utilities.TLE;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GnssSbasServiceTest {

    private static final long FIXED_NOW = Instant.parse("2026-12-07T12:00:00Z").toEpochMilli();
    private static final Path BUNDLED_SBAS_TLES = Path.of("data", "tle", "sbas.txt");

    @Test
    void defaultsAndOfflineStartupPropagateGeosAndComputeNominalSddWithoutNetwork(@TempDir Path tmpDir)
            throws Exception {
        JSatTrak.initOrekitData();

        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness-settings.json"));
        AwarenessSettings settings = AwarenessSettings.createDefaults();
        settings.setAutoFetchOnStartup(false);
        settings.setGnssFeedEnabled(true);
        settings.setGnssObserverLatDeg(40.4168);
        settings.setGnssObserverLonDeg(-3.7038);
        settings.setGnssObserverAltMeters(650.0);
        store.save(settings);

        GnssAwarenessService awareness = createAwarenessWithBundledGps(tmpDir, settings);
        GnssGeometryService geometry = new GnssGeometryService(awareness, store);
        SbasDiskCache diskCache = new SbasDiskCache(tmpDir.resolve("sbas-cache"));

        AtomicInteger networkCalls = new AtomicInteger(0);
        SbasDataClient countingClient = new SbasDataClient(
                java.net.http.HttpClient.newHttpClient(),
                java.time.Duration.ofSeconds(2),
                diskCache) {
            @Override
            public SbasSyncResult fetchAllEnabled(List<DataSourceConfig> sources, long nowMillis) {
                networkCalls.incrementAndGet();
                return new SbasSyncResult(Map.of(), Map.of(), List.of(), List.of(), "", "", List.of(), false);
            }
        };

        GnssSbasService service = new GnssSbasService(
                awareness,
                geometry,
                null,
                store,
                countingClient,
                diskCache,
                Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC),
                BUNDLED_SBAS_TLES);
        try {
            service.initializeAtStartup();

            assertEquals(GnssSbasService.FEED_ID, service.getFeedId());
            assertEquals(GnssSbasService.DISPLAY_NAME, service.getDisplayName());
            assertFalse(service.isMapOverlayEnabled(), "Master overlay gate must default to false");
            assertEquals(0, networkCalls.get(),
                    "initializeAtStartup() with autoFetchOnStartup=false must make zero network calls");
            assertEquals(SbasSystem.EGNOS, service.getSelectedSystem());
            assertEquals(SbasAlertLimitProfile.LPV_200, service.getAlertLimitProfile());
            assertEquals(SbasIntegrityMode.NOMINAL_SDD, service.getIntegrityMode());

            List<SbasGeoSatellite> geos = service.getGeoSatellites();
            assertTrue(geos.size() >= 10, "Expected >= 10 SBAS GEOs from seed + sbas.txt, got " + geos.size());
            List<SbasGeoSatellite> egnosGeos = service.getGeoSatellites(SbasSystem.EGNOS);
            assertTrue(egnosGeos.size() >= 3);
            assertTrue(egnosGeos.stream().anyMatch(g -> g.prn() == 121 && g.visibleAtObserver()));
            assertTrue(egnosGeos.stream().anyMatch(g -> g.prn() == 123 && g.visibleAtObserver()));
            assertTrue(egnosGeos.stream().anyMatch(g -> g.prn() == 136 && g.visibleAtObserver()));
            assertTrue(egnosGeos.stream().allMatch(g ->
                    Double.isFinite(g.geodeticLatDeg())
                            && Double.isFinite(g.geodeticLonDeg())
                            && Double.isFinite(g.elevationDeg())));

            assertFalse(service.getCoverageRegions().isEmpty());
            assertFalse(service.getRimsStations().isEmpty());
            assertFalse(service.getActiveNotices().isEmpty());

            SbasProtectionLevelSolution sol = service.getCurrentProtectionSolution();
            assertNotNull(sol);
            assertTrue(sol.available(), "Nominal SDD HPL/VPL should be available for Madrid: " + sol.unavailableReason());
            assertEquals(SbasSystem.EGNOS, sol.system());
            assertEquals(SbasIntegrityMode.NOMINAL_SDD, sol.mode());
            assertTrue(sol.hplMeters() > 0.0 && sol.hplMeters() < 40.0, "Expected HPL < 40 m, got " + sol.hplMeters());
            assertTrue(sol.vplMeters() > 0.0 && sol.vplMeters() < 35.0, "Expected VPL < 35 m, got " + sol.vplMeters());
            assertTrue(sol.isProfileSatisfied(SbasAlertLimitProfile.LPV_200));

            SbasProvenance prov = service.getCurrentProvenance();
            assertNotNull(prov);
            assertEquals("Nominal SDD", prov.integrityEngineLabel());
            assertFalse(prov.trainingScenario());
            assertFalse(prov.cached());
            assertTrue(prov.geoOrbitSourceLabel().contains("sbas.txt"));
        } finally {
            service.shutdown();
            geometry.shutdown();
            awareness.shutdown();
        }
    }

    @Test
    void trainingScenarioIsolatesProvenanceAndNoticesAndClearRestoresLiveNoticesWithoutLeakage(@TempDir Path tmpDir)
            throws Exception {
        JSatTrak.initOrekitData();

        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness-settings.json"));
        AwarenessSettings settings = AwarenessSettings.createDefaults();
        settings.setAutoFetchOnStartup(false);
        settings.setGnssFeedEnabled(true);
        store.save(settings);

        // Layer 2 has 0 GPS satellites -> training scenario must use Scenario fallbackSkyPoints cleanly
        GnssAwarenessService emptyAwareness = GnssAwarenessService.createForTest(
                tmpDir, List.of(), List.of(), Map.of(), Map.of(), List.of(), FIXED_NOW);
        emptyAwareness.syncSettingsSilently(settings);
        GnssGeometryService geometry = new GnssGeometryService(emptyAwareness, store);
        SbasDiskCache diskCache = new SbasDiskCache(tmpDir.resolve("sbas-cache"));

        SbasServiceNotice liveNotice = new SbasServiceNotice(
                "LIVE-EGNOS-01",
                SbasSystem.EGNOS,
                "Live EGNOS GSC Notice",
                "INFO",
                FIXED_NOW - 3600_000L,
                FIXED_NOW - 3600_000L,
                FIXED_NOW + 3600_000L,
                "Live operational notice from GSC.",
                "https://egnos.gsc-europa.eu/documents/service-notices");
        GeoOperatorUpdate live121 = new GeoOperatorUpdate(
                121, SbasSystem.EGNOS, SbasGeoStatus.OPERATIONAL, "Live Operational", "EGNOS GSC", FIXED_NOW);

        SbasDataClient liveClient = new SbasDataClient(
                java.net.http.HttpClient.newHttpClient(),
                java.time.Duration.ofSeconds(2),
                diskCache) {
            @Override
            public SbasSyncResult fetchAllEnabled(List<DataSourceConfig> sources, long nowMillis) {
                return new SbasSyncResult(
                        Map.of(),
                        Map.of(121, live121),
                        List.of(liveNotice),
                        List.of(),
                        "",
                        "EGNOS GSC",
                        List.of(),
                        true);
            }
        };

        GnssSbasService service = new GnssSbasService(
                emptyAwareness,
                geometry,
                null,
                store,
                liveClient,
                diskCache,
                Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC),
                BUNDLED_SBAS_TLES);

        CountDownLatch syncLatch = new CountDownLatch(1);
        service.addListener(new SbasListener() {
            @Override
            public void onSbasDataChanged() {
                if (service.getActiveNotices().stream().anyMatch(n -> "LIVE-EGNOS-01".equals(n.noticeId()))) {
                    syncLatch.countDown();
                }
            }
        });

        try {
            service.refreshNowAsync();
            assertTrue(syncLatch.await(5, TimeUnit.SECONDS), "Live sync should populate live notice");
            assertTrue(service.getActiveNotices().stream().anyMatch(n -> "LIVE-EGNOS-01".equals(n.noticeId())));

            service.activateTrainingScenario(SbasTrainingScenarios.ScenarioId.EGNOS_STORM_DEGRADED);

            assertEquals(SbasIntegrityMode.TRAINING_SCENARIO, service.getIntegrityMode());
            SbasProvenance trainProv = service.getCurrentProvenance();
            assertTrue(trainProv.trainingScenario());
            assertFalse(trainProv.cached());
            assertTrue(trainProv.crcValidFrames() > 0);
            assertEquals("Synthetic training sky", trainProv.observerSkySourceLabel());
            assertFalse(service.getFallbackSkyPoints().isEmpty());

            SbasGeoSatellite prn121 = service.getGeoSatellites().stream()
                    .filter(g -> g.prn() == 121)
                    .findFirst()
                    .orElseThrow();
            assertTrue(prn121.mt0TestMode(), "EGNOS_STORM_DEGRADED must mark PRN 121 mt0TestMode=true");
            assertEquals(SbasGeoStatus.TEST_DO_NOT_USE, prn121.status());

            // Live notice must NOT leak into training notices
            List<SbasServiceNotice> trainingNotices = service.getActiveNotices();
            assertTrue(trainingNotices.stream().anyMatch(n -> "TRAIN-EGNOS-STORM-01".equals(n.noticeId())));
            assertTrue(trainingNotices.stream().noneMatch(n -> "LIVE-EGNOS-01".equals(n.noticeId())),
                    "Live notices must not leak into training scenario");

            SbasProtectionLevelSolution stormSol = service.getCurrentProtectionSolution();
            assertTrue(stormSol.available(), "Operational PRN 123/136 should yield elevated VPL solution");
            assertTrue(stormSol.vplMeters() > 35.0,
                    "Expected elevated VPL > 35 m in storm scenario, got " + stormSol.vplMeters());
            assertFalse(stormSol.isProfileSatisfied(SbasAlertLimitProfile.LPV_200),
                    "LPV_200 must be unavailable due to elevated VPL");

            // Clear training scenario -> restores live notices & nominal provenance without training leakage
            service.clearTrainingScenario();

            assertEquals(SbasIntegrityMode.NOMINAL_SDD, service.getIntegrityMode());
            assertFalse(service.getCurrentProvenance().trainingScenario());
            assertNull(service.getActiveCorrections());
            List<SbasServiceNotice> restoredNotices = service.getActiveNotices();
            assertTrue(restoredNotices.stream().anyMatch(n -> "LIVE-EGNOS-01".equals(n.noticeId())));
            assertTrue(restoredNotices.stream().noneMatch(n -> "TRAIN-EGNOS-STORM-01".equals(n.noticeId())),
                    "Training notices must not leak after clearTrainingScenario()");

            SbasGeoSatellite restored121 = service.getGeoSatellites().stream()
                    .filter(g -> g.prn() == 121)
                    .findFirst()
                    .orElseThrow();
            assertFalse(restored121.mt0TestMode());
            assertEquals(SbasGeoStatus.OPERATIONAL, restored121.status());
        } finally {
            service.shutdown();
            geometry.shutdown();
            emptyAwareness.shutdown();
        }
    }

    @Test
    void emsImportSwitchesModePopulatesCorrectionsUpdatesProvenanceAndNotifiesListeners(@TempDir Path tmpDir)
            throws Exception {
        JSatTrak.initOrekitData();

        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness-settings.json"));
        AwarenessSettings settings = AwarenessSettings.createDefaults();
        settings.setAutoFetchOnStartup(false);
        settings.setGnssFeedEnabled(true);
        settings.setGnssObserverLatDeg(40.4168);
        settings.setGnssObserverLonDeg(-3.7038);
        settings.setGnssObserverAltMeters(650.0);
        store.save(settings);

        GnssAwarenessService awareness = createAwarenessWithBundledGps(tmpDir, settings);
        GnssGeometryService geometry = new GnssGeometryService(awareness, store);
        SbasDiskCache diskCache = new SbasDiskCache(tmpDir.resolve("sbas-cache"));
        GnssSbasService service = new GnssSbasService(
                awareness,
                geometry,
                null,
                store,
                new SbasDataClient(java.net.http.HttpClient.newHttpClient(), java.time.Duration.ofSeconds(2), diskCache),
                diskCache,
                Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC),
                BUNDLED_SBAS_TLES);

        CountDownLatch emsNotifyLatch = new CountDownLatch(1);
        AtomicBoolean notifiedOnEdt = new AtomicBoolean(false);
        service.addListener(new SbasListener() {
            @Override
            public void onSbasDataChanged() {
                if (service.getIntegrityMode() == SbasIntegrityMode.EMS_DECODED) {
                    notifiedOnEdt.set(SwingUtilities.isEventDispatchThread());
                    emsNotifyLatch.countDown();
                }
            }
        });

        try {
            Path emsPath = tmpDir.resolve("egnos-prn123-20261207.ems");
            Files.writeString(emsPath, buildNominalEuropeEmsAllGps(), StandardCharsets.UTF_8);

            service.loadEmsFile(emsPath);

            assertTrue(emsNotifyLatch.await(5, TimeUnit.SECONDS), "Listener should fire on EMS import");
            assertTrue(notifiedOnEdt.get(), "SbasListener notifications must run on the Swing EDT");
            assertEquals(SbasIntegrityMode.EMS_DECODED, service.getIntegrityMode());

            SbasCorrectionSnapshot active = service.getActiveCorrections();
            assertNotNull(active);
            assertEquals(123, active.sbasPrn());
            assertFalse(active.fastCorrections().isEmpty());
            assertFalse(active.igpPoints().isEmpty());

            SbasProvenance prov = service.getCurrentProvenance();
            assertEquals("Local EMS: egnos-prn123-20261207.ems", prov.correctionsSourceLabel());
            assertTrue(prov.crcValidFrames() > 0);
            assertFalse(prov.trainingScenario());
            assertFalse(prov.cached());

            // Live/seed notices must not masquerade as imported EMS archive notices
            assertTrue(service.getActiveNotices().isEmpty(),
                    "Seed/live notices must not leak into local EMS mode");

            SbasProtectionLevelSolution sol = service.getCurrentProtectionSolution();
            assertTrue(sol.available(), "EMS solution should be available: " + sol.unavailableReason());
            assertEquals(SbasIntegrityMode.EMS_DECODED, sol.mode());
            assertTrue(sol.hplMeters() > 0.0 && sol.hplMeters() < 40.0);
            assertTrue(sol.vplMeters() > 0.0 && sol.vplMeters() < 35.0);
        } finally {
            service.shutdown();
            geometry.shutdown();
            awareness.shutdown();
        }
    }

    @Test
    void nmeaImportSwitchesModeSetsProvenanceAndExposesReceiverBounds(@TempDir Path tmpDir) throws Exception {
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
        SbasDiskCache diskCache = new SbasDiskCache(tmpDir.resolve("sbas-cache"));
        GnssSbasService service = new GnssSbasService(
                awareness,
                geometry,
                null,
                store,
                new SbasDataClient(java.net.http.HttpClient.newHttpClient(), java.time.Duration.ofSeconds(2), diskCache),
                diskCache,
                Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC),
                BUNDLED_SBAS_TLES);

        try {
            String nmea = String.join("\n",
                    NmeaReceiverIntegrityParser.appendChecksum(
                            "GNGGA,120000.00,4333.6420,N,00128.8540,E,2,10,0.8,150.0,M,51.2,M,2.0,0123"),
                    NmeaReceiverIntegrityParser.appendChecksum(
                            "GPGSA,A,3,01,03,07,11,16,19,22,29,31,32,,,1.4,0.8,1.1,1"),
                    NmeaReceiverIntegrityParser.appendChecksum(
                            "GPGST,120000.00,1.2,1.1,0.7,15.0,0.8,0.9,1.5"),
                    NmeaReceiverIntegrityParser.appendChecksum(
                            "GPGBS,120000.00,0.8,0.9,1.5,00,0.0,0.0,0.0"))
                    + "\n";
            Path nmeaPath = tmpDir.resolve("toulouse-egnos.nmea");
            Files.writeString(nmeaPath, nmea, StandardCharsets.UTF_8);

            service.loadNmeaLogFile(nmeaPath);

            assertEquals(SbasIntegrityMode.NMEA_RECEIVER, service.getIntegrityMode());
            SbasProvenance prov = service.getCurrentProvenance();
            assertEquals("NMEA Receiver Log", prov.integrityEngineLabel());
            assertFalse(prov.trainingScenario());
            assertFalse(prov.cached());
            assertNull(service.getActiveCorrections());
            assertTrue(service.getActiveNotices().isEmpty());

            NmeaIntegrityLog log = service.getActiveNmeaLog();
            assertNotNull(log);
            assertTrue(log.isSbasFixActive());
            assertEquals("0123", log.diffStationId());

            SbasProtectionLevelSolution sol = service.getCurrentProtectionSolution();
            assertTrue(sol.available());
            assertEquals(SbasIntegrityMode.NMEA_RECEIVER, sol.mode());
            assertEquals(43.5607, service.getActiveObserver().latDeg(), 1e-4);
            assertEquals(1.4809, service.getActiveObserver().lonDeg(), 1e-4);
            assertEquals(service.getActiveObserver(), sol.observer());
            assertEquals(6.0 * Math.hypot(0.8, 0.9), sol.hplMeters(), 1e-6);
            assertEquals(5.33 * 1.5, sol.vplMeters(), 1e-6);
            assertTrue(sol.isProfileSatisfied(SbasAlertLimitProfile.LPV_200));
        } finally {
            service.shutdown();
            geometry.shutdown();
            awareness.shutdown();
        }
    }

    @Test
    void layer4StormCouplingPreferencesPersistenceAnalyticsAndCleanShutdown(@TempDir Path tmpDir)
            throws Exception {
        JSatTrak.initOrekitData();

        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness-settings.json"));
        AwarenessSettings settings = AwarenessSettings.createDefaults();
        settings.setAutoFetchOnStartup(false);
        settings.setGnssFeedEnabled(true);
        settings.setGnssObserverLatDeg(40.4168);
        settings.setGnssObserverLonDeg(-3.7038);
        settings.setGnssObserverAltMeters(650.0);
        store.save(settings);

        GnssAwarenessService awareness = createAwarenessWithBundledGps(tmpDir, settings);
        GnssGeometryService geometry = new GnssGeometryService(awareness, store);
        GnssStationService stations = new GnssStationService(
                awareness, geometry, store,
                tmpDir.resolve("stations-cache.json"),
                new GnssStationCatalogClient(),
                List.of(),
                Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC));

        IonosphereDiskCache ionoCache = new IonosphereDiskCache(tmpDir.resolve("iono-cache"));
        String kpSevere = "[[\"time_tag\",\"Kp\"],[\"2026-12-07 12:00:00\",\"7.67\"]]";
        String dstSevere = "[[\"time_tag\",\"dst\"],[\"2026-12-07 12:00:00\",\"-220\"]]";
        String f107 = "[[\"time_tag\",\"flux\"],[\"2026-12-07 12:00:00\",\"180.0\"]]";
        ionoCache.putBytes(IonosphereDiskCache.KEY_SPACE_WEATHER,
                ("{\"kp\":" + kpSevere + ",\"dst\":" + dstSevere + ",\"f107\":" + f107 + "}")
                        .getBytes(StandardCharsets.UTF_8),
                FIXED_NOW);
        GnssIonosphereService ionoService = new GnssIonosphereService(
                geometry,
                stations,
                store,
                new IonosphereDataClient(
                        java.net.http.HttpClient.newHttpClient(),
                        java.time.Duration.ofSeconds(2),
                        ionoCache,
                        host -> false),
                ionoCache,
                Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC));

        SbasDiskCache sbasCache = new SbasDiskCache(tmpDir.resolve("sbas-cache"));
        GnssSbasService service = new GnssSbasService(
                awareness,
                geometry,
                ionoService,
                store,
                new SbasDataClient(java.net.http.HttpClient.newHttpClient(), java.time.Duration.ofSeconds(2), sbasCache),
                sbasCache,
                Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC),
                BUNDLED_SBAS_TLES);

        CountDownLatch analyticsLatch = new CountDownLatch(1);
        AtomicReference<Boolean> overlayCallback = new AtomicReference<>();
        service.addListener(new SbasListener() {
            @Override
            public void onSbasDataChanged() {
                if (!service.get24hTimeline().isEmpty() && service.getAvailabilityGrid() != null) {
                    analyticsLatch.countDown();
                }
            }

            @Override
            public void onMapOverlayStateChanged(boolean enabled) {
                overlayCallback.set(enabled);
            }
        });

        try {
            // Layer 4 severe storm should couple cleanly into Nominal SDD
            SbasProtectionLevelSolution coupled = service.getCurrentProtectionSolution();
            assertTrue(coupled.available());
            assertTrue(coupled.stormCoupled(), "Layer 4 severe storm should couple into Nominal SDD");
            assertTrue(service.getCurrentProvenance().ionosphereCouplingLabel().contains("Severe Storm"));

            // Async 24h timeline & availability grid populated on worker pool
            assertTrue(analyticsLatch.await(8, TimeUnit.SECONDS),
                    "24h timeline and availability grid should compute asynchronously");
            List<SbasTimelineSample> timeline = service.get24hTimeline();
            assertEquals(145, timeline.size());
            SbasAvailabilityGrid grid = service.getAvailabilityGrid();
            assertNotNull(grid);
            assertTrue(grid.isAvailableAt(40.42, -3.70));

            // Map overlay gate callback & preference persistence
            service.setMapOverlayEnabled(true);
            SwingUtilities.invokeAndWait(() -> {});
            assertEquals(Boolean.TRUE, overlayCallback.get());

            service.setSelectedSystem(SbasSystem.WAAS);
            service.setAlertLimitProfile(SbasAlertLimitProfile.APV_I);
            service.setShowCoverageFootprints(false);
            service.setShowRimsStations(false);
            service.setShowIgpGrid(true);
            service.setOverlayOpacity(0.65);

            AwarenessSettings reloaded = store.load();
            assertEquals("WAAS", reloaded.getSbasSelectedSystem());
            assertEquals("APV_I", reloaded.getSbasAlertLimitProfile());
            assertFalse(reloaded.isSbasShowCoverageFootprints());
            assertFalse(reloaded.isSbasShowRimsStations());
            assertTrue(reloaded.isSbasShowIgpGrid());
            assertEquals(0.65, reloaded.getSbasOverlayOpacity(), 1e-6);

            // Activate periodic scheduler & verify clean non-hanging shutdown
            service.activate(false);
            assertTrue(service.isActivated());
            service.shutdown();
            assertTrue(service.isShutdown());
        } finally {
            service.shutdown();
            ionoService.shutdown();
            stations.shutdown();
            geometry.shutdown();
            awareness.shutdown();
        }
    }

    @Test
    void diskCacheOfflineOptionalArgsMt0BytesAndTrainingDayReanchoring(@TempDir Path tmpDir)
            throws Exception {
        JSatTrak.initOrekitData();

        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness-settings.json"));
        AwarenessSettings settings = AwarenessSettings.createDefaults();
        settings.setAutoFetchOnStartup(false);
        settings.setGnssFeedEnabled(true);
        store.save(settings);

        GnssAwarenessService awareness = createAwarenessWithBundledGps(tmpDir, settings);
        GnssGeometryService geometry = new GnssGeometryService(awareness, store);

        SbasDiskCache diskCache = new SbasDiskCache(tmpDir.resolve("sbas-cache"));
        diskCache.putString(SbasDiskCache.KEY_SBAS_TLES,
                Files.readString(BUNDLED_SBAS_TLES, StandardCharsets.UTF_8),
                FIXED_NOW - 30_000L);
        diskCache.putString(SbasDiskCache.KEY_EGNOS_NOTICES,
                "{\"notices\":[{\"noticeId\":\"CACHED-SN-1\",\"system\":\"EGNOS\","
                        + "\"title\":\"Cached EGNOS Advisory\",\"severity\":\"WARNING\","
                        + "\"publishedEpochMillis\":" + (FIXED_NOW - 30_000L) + "}]}",
                FIXED_NOW - 30_000L);
        diskCache.putString(SbasDiskCache.KEY_EGNOS_STATUS,
                "{\"updates\":[{\"prn\":123,\"system\":\"EGNOS\",\"status\":\"DEGRADED\","
                        + "\"statusDetail\":\"Cached Degraded\",\"sourceName\":\"EGNOS GSC\","
                        + "\"fetchedAtMillis\":" + (FIXED_NOW - 30_000L) + "}]}",
                FIXED_NOW - 30_000L);

        // Pass null awarenessService (resolved via geometryService) and null ionosphereService
        GnssSbasService service = new GnssSbasService(
                null,
                geometry,
                null,
                store,
                new SbasDataClient(java.net.http.HttpClient.newHttpClient(), java.time.Duration.ofSeconds(2), diskCache),
                diskCache,
                Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC),
                null);
        try {
            service.initializeAtStartup();
            SbasProvenance cachedProv = service.getCurrentProvenance();
            assertTrue(cachedProv.cached(), "Cache-initialized service must report cached=true");
            assertEquals("Cached SBAS TLEs", cachedProv.geoOrbitSourceLabel());
            assertTrue(service.getActiveNotices().stream().anyMatch(n -> "CACHED-SN-1".equals(n.noticeId())));

            // System = null ("All") persists "ALL" and returns all 5 systems' regions/stations
            service.setSelectedSystem(null);
            assertNull(service.getSelectedSystem());
            assertEquals("ALL", store.load().getSbasSelectedSystem());
            assertTrue(service.getCoverageRegions().size() >= 10);
            assertTrue(service.getRimsStations().size() >= 30);

            // Switch to EMS_DECODED before loading any EMS file -> must NOT fall back to Nominal SDD
            service.setIntegrityMode(SbasIntegrityMode.EMS_DECODED);
            assertFalse(service.getCurrentProtectionSolution().available());
            assertEquals("EMS File (DO-229)", service.getCurrentProvenance().integrityEngineLabel());
            assertTrue(service.getCurrentProvenance().cached());
            assertEquals("Cached Operator Status", service.getCurrentProvenance().operatorStatusSourceLabel());

            // NMEA_RECEIVER mode with cached GEO TLEs & cached operator updates reflects cached provenance
            String nmeaBytes = NmeaReceiverIntegrityParser.appendChecksum(
                    "GNGGA,120000.00,4025.0080,N,00342.2280,W,2,9,0.9,650.0,M,51.2,M,2.0,0123")
                    + "\n"
                    + NmeaReceiverIntegrityParser.appendChecksum(
                    "GPGST,120000.00,1.2,1.1,0.7,15.0,0.8,0.9,1.5") + "\n";
            service.loadNmeaBytes(nmeaBytes.getBytes(StandardCharsets.UTF_8), "cached-geo.nmea", "Local NMEA: cached-geo.nmea");
            assertTrue(service.getCurrentProvenance().cached());
            assertTrue(service.getCurrentProvenance().operatorStatusSourceLabel().contains("Cached Operator Status"));

            // Load an MT 0-only EMS payload -> GEO marked mt0TestMode and solution unavailable with MT 0 reason
            String mt0Only = emsLine(123, "26 12 07 12 00 00", 0, new byte[27]);
            service.loadEmsBytes(mt0Only.getBytes(StandardCharsets.UTF_8), "mt0-only.ems", "Local EMS: mt0-only.ems");
            SbasProtectionLevelSolution mt0Sol = service.getCurrentProtectionSolution();
            assertFalse(mt0Sol.available());
            assertTrue(mt0Sol.unavailableReason().contains("MT 0"),
                    "Expected MT 0 exclusion reason, got: " + mt0Sol.unavailableReason());

            // Activate training scenario and verify sim clock crossing UTC day boundary re-anchors scenario
            service.activateTrainingScenario(SbasTrainingScenarios.ScenarioId.WAAS_NOMINAL_NORTH_AMERICA);
            assertEquals(SbasSystem.WAAS, service.getSelectedSystem());
            long nextDayEpoch = Instant.parse("2028-05-12T15:00:00Z").toEpochMilli();
            service.updateSimEpochMillis(nextDayEpoch, false);
            long expectedDayStart = Instant.parse("2028-05-12T00:00:00Z").toEpochMilli();
            long expectedDayEnd = Instant.parse("2028-05-12T23:59:59.999Z").toEpochMilli();
            long snapEpoch = service.getActiveCorrections().epochMillis();
            assertTrue(snapEpoch >= expectedDayStart && snapEpoch <= expectedDayEnd,
                    "Training scenario should re-anchor on UTC day change");

            service.computeTimelineAndGridBlockingForTest();
            assertEquals(145, service.get24hTimeline().size());
            assertNotNull(service.getAvailabilityGrid());

            // applySettingsSnapshotWithoutSaving updates settings cleanly without error
            AwarenessSettings updated = AwarenessSettings.createDefaults();
            updated.setAutoFetchOnStartup(false);
            updated.setGnssFeedEnabled(false);
            service.applySettingsSnapshotWithoutSaving(updated);
            assertFalse(service.isRefreshing());
        } finally {
            service.shutdown();
            geometry.shutdown();
            awareness.shutdown();
        }
    }

    @Test
    void rapidModeToggleRevertProfileInvalidationAndAsyncFileCancel(@TempDir Path tmpDir) throws Exception {
        JSatTrak.initOrekitData();

        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness-settings.json"));
        AwarenessSettings settings = AwarenessSettings.createDefaults();
        settings.setAutoFetchOnStartup(false);
        settings.setGnssFeedEnabled(true);
        settings.setGnssObserverLatDeg(40.4168);
        settings.setGnssObserverLonDeg(-3.7038);
        settings.setGnssObserverAltMeters(650.0);
        store.save(settings);

        GnssAwarenessService awareness = createAwarenessWithBundledGps(tmpDir, settings);
        GnssGeometryService geometry = new GnssGeometryService(awareness, store);
        SbasDiskCache diskCache = new SbasDiskCache(tmpDir.resolve("sbas-cache"));
        GnssSbasService service = new GnssSbasService(
                awareness,
                geometry,
                null,
                store,
                new SbasDataClient(java.net.http.HttpClient.newHttpClient(), java.time.Duration.ofSeconds(2), diskCache),
                diskCache,
                Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC),
                BUNDLED_SBAS_TLES);

        CountDownLatch initialReady = new CountDownLatch(1);
        CountDownLatch revertedReady = new CountDownLatch(1);
        CountDownLatch catIReady = new CountDownLatch(1);
        CountDownLatch mask25Ready = new CountDownLatch(1);
        AtomicBoolean checkRevert = new AtomicBoolean(false);
        AtomicBoolean checkCatI = new AtomicBoolean(false);
        AtomicBoolean checkMask25 = new AtomicBoolean(false);

        service.addListener(new SbasListener() {
            @Override
            public void onSbasDataChanged() {
                SbasAvailabilityGrid g = service.getAvailabilityGrid();
                List<SbasTimelineSample> tl = service.get24hTimeline();
                if (g == null || tl.isEmpty()) {
                    return;
                }
                if (g.getMode() == SbasIntegrityMode.NOMINAL_SDD
                        && g.getProfile() == SbasAlertLimitProfile.LPV_200) {
                    initialReady.countDown();
                }
                if (checkRevert.get()
                        && !service.getCurrentProvenance().trainingScenario()
                        && g.getMode() == SbasIntegrityMode.NOMINAL_SDD) {
                    revertedReady.countDown();
                }
                if (checkCatI.get() && g.getProfile() == SbasAlertLimitProfile.CAT_I) {
                    catIReady.countDown();
                }
                if (checkMask25.get() && Math.abs(g.getElevationMaskDeg() - 25.0) < 1e-6) {
                    mask25Ready.countDown();
                }
            }
        });

        try {
            assertTrue(initialReady.await(8, TimeUnit.SECONDS),
                    "Initial NOMINAL_SDD analytics should finish");
            assertEquals(145, service.get24hTimeline().size());
            assertNotNull(service.getAvailabilityGrid());

            // 1. Critical #1: Toggle training ON then immediately revert while training analytics are in flight
            checkRevert.set(true);
            service.activateTrainingScenario(SbasTrainingScenarios.ScenarioId.EGNOS_STORM_DEGRADED);
            service.clearTrainingScenario();

            assertTrue(revertedReady.await(8, TimeUnit.SECONDS),
                    "Reverting back to NOMINAL_SDD during in-flight training analytics must recompute and commit timeline/grid");
            assertFalse(service.getCurrentProvenance().trainingScenario());
            assertEquals(145, service.get24hTimeline().size());
            SbasAvailabilityGrid revertedGrid = service.getAvailabilityGrid();
            assertNotNull(revertedGrid);
            assertEquals(SbasIntegrityMode.NOMINAL_SDD, revertedGrid.getMode());
            assertTrue(revertedGrid.isAvailableAt(40.42, -3.70));

            // 2. Important #4: Changing alert profile immediately clears stale LPV_200 analytics and recomputes CAT_I
            checkCatI.set(true);
            service.setAlertLimitProfile(SbasAlertLimitProfile.CAT_I);
            SbasAvailabilityGrid immediateCatIGrid = service.getAvailabilityGrid();
            assertTrue(immediateCatIGrid == null || immediateCatIGrid.getProfile() == SbasAlertLimitProfile.CAT_I,
                    "Prior LPV_200 grid must not linger after switching to CAT_I");
            assertTrue(catIReady.await(8, TimeUnit.SECONDS), "CAT_I analytics should recompute asynchronously");
            assertEquals(SbasAlertLimitProfile.CAT_I, service.getAvailabilityGrid().getProfile());
            assertEquals(145, service.get24hTimeline().size());

            // Changing elevation mask immediately clears stale analytics and recomputes for 25 deg
            checkMask25.set(true);
            service.setElevationMaskDeg(25.0);
            SbasAvailabilityGrid immediateMaskGrid = service.getAvailabilityGrid();
            assertTrue(immediateMaskGrid == null || Math.abs(immediateMaskGrid.getElevationMaskDeg() - 25.0) < 1e-6,
                    "Prior 5 deg grid must not linger after changing elevation mask to 25 deg");
            assertTrue(mask25Ready.await(8, TimeUnit.SECONDS), "25 deg mask analytics should recompute");
            assertEquals(25.0, service.getAvailabilityGrid().getElevationMaskDeg(), 1e-6);

            // 3. Important #2: Explicit mode switch cancels an in-flight async file import via fileLoadGeneration
            String singleDayEms = buildNominalEuropeEmsAllGps();
            StringBuilder largeEms = new StringBuilder(singleDayEms.length() * 150);
            for (int i = 0; i < 150; i++) {
                largeEms.append(singleDayEms);
            }
            Path largeEmsPath = tmpDir.resolve("large-async-cancel.ems");
            Files.writeString(largeEmsPath, largeEms.toString(), StandardCharsets.UTF_8);

            service.loadEmsFileAsync(largeEmsPath);
            service.activateTrainingScenario(SbasTrainingScenarios.ScenarioId.EGNOS_NOMINAL_EUROPE);
            Thread.sleep(250);
            assertEquals(SbasIntegrityMode.TRAINING_SCENARIO, service.getIntegrityMode(),
                    "Explicit mode switch must cancel in-flight async EMS file import");
            assertTrue(service.getCurrentProvenance().trainingScenario());
        } finally {
            service.shutdown();
            geometry.shutdown();
            awareness.shutdown();
        }
    }

    @Test
    void enforcesNominalGeoStatusNmeaFixQualityZeroValidEmsGuardAndExplicitNoticesFlag(@TempDir Path tmpDir)
            throws Exception {
        JSatTrak.initOrekitData();

        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness-settings.json"));
        AwarenessSettings settings = AwarenessSettings.createDefaults();
        settings.setAutoFetchOnStartup(false);
        settings.setGnssFeedEnabled(true);
        settings.setGnssObserverLatDeg(40.4168);
        settings.setGnssObserverLonDeg(-3.7038);
        settings.setGnssObserverAltMeters(650.0);
        store.save(settings);

        GnssAwarenessService awareness = createAwarenessWithBundledGps(tmpDir, settings);
        GnssGeometryService geometry = new GnssGeometryService(awareness, store);
        SbasDiskCache diskCache = new SbasDiskCache(tmpDir.resolve("sbas-cache"));

        AtomicReference<SbasDataClient.SbasSyncResult> nextSyncResult = new AtomicReference<>(
                new SbasDataClient.SbasSyncResult(
                        Map.of(), Map.of(), List.of(), List.of(), "", "", List.of(), false, false));
        SbasDataClient controlledClient = new SbasDataClient(
                java.net.http.HttpClient.newHttpClient(),
                java.time.Duration.ofSeconds(2),
                diskCache) {
            @Override
            public SbasSyncResult fetchAllEnabled(List<DataSourceConfig> sources, long nowMillis) {
                return nextSyncResult.get();
            }
        };

        GnssSbasService service = new GnssSbasService(
                awareness,
                geometry,
                null,
                store,
                controlledClient,
                diskCache,
                Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC),
                BUNDLED_SBAS_TLES);

        try {
            // 1. Important #1: SDCM has 3/3 MT 0 seed GEOs -> NOMINAL_SDD unavailable at Moscow
            geometry.setObserver(new GnssObserverPosition("Moscow", 55.92, 37.82, 150.0));
            service.setSelectedSystem(SbasSystem.SDCM);
            service.computeTimelineAndGridBlockingForTest();
            SbasProtectionLevelSolution sdcmSol = service.getCurrentProtectionSolution();
            assertFalse(sdcmSol.available());
            assertTrue(sdcmSol.unavailableReason().contains("No operational non-MT0 GEO for SDCM"),
                    sdcmSol.unavailableReason());
            assertTrue(service.get24hTimeline().stream().noneMatch(SbasTimelineSample::available));
            assertFalse(service.getAvailabilityGrid().isAvailableAt(55.92, 37.82));

            // 2. Important #1 + Minor #5: Live operator outage (all EGNOS GEOs TEST_DO_NOT_USE / UNHEALTHY)
            //    and explicit noticesUpdated=true clearing notices without requiring "notice" in statusSourceLabel
            geometry.setObserver(new GnssObserverPosition("Madrid", 40.4168, -3.7038, 650.0));
            service.setSelectedSystem(SbasSystem.EGNOS);
            service.computeTimelineAndGridBlockingForTest();
            assertTrue(service.getCurrentProtectionSolution().available());
            assertTrue(service.getAvailabilityGrid().isAvailableAt(40.42, -3.70));
            assertFalse(service.getActiveNotices().isEmpty(), "Seed notice should be active before sync");

            Map<Integer, GeoOperatorUpdate> egnosOutage = Map.of(
                    121, new GeoOperatorUpdate(121, SbasSystem.EGNOS, SbasGeoStatus.TEST_DO_NOT_USE, "MT0", "GSC", FIXED_NOW),
                    123, new GeoOperatorUpdate(123, SbasSystem.EGNOS, SbasGeoStatus.UNHEALTHY, "Outage", "GSC", FIXED_NOW),
                    136, new GeoOperatorUpdate(136, SbasSystem.EGNOS, SbasGeoStatus.TEST_DO_NOT_USE, "MT0", "GSC", FIXED_NOW));
            nextSyncResult.set(new SbasDataClient.SbasSyncResult(
                    Map.of(), egnosOutage, List.of(), List.of(), "", "GSC Advisory Feed", List.of(), true, true));

            CountDownLatch syncLatch = new CountDownLatch(1);
            service.addListener(new SbasListener() {
                @Override
                public void onSbasDataChanged() {
                    if (service.getLastSuccessfulSyncMillis() > 0L) {
                        syncLatch.countDown();
                    }
                }
            });
            service.refreshNowAsync();
            assertTrue(syncLatch.await(5, TimeUnit.SECONDS), "Controlled sync should complete");

            assertTrue(service.getActiveNotices().isEmpty(),
                    "Explicit noticesUpdated=true must clear prior notices even when label omits 'notice'");
            SbasProtectionLevelSolution outageSol = service.getCurrentProtectionSolution();
            assertFalse(outageSol.available());
            assertEquals("No operational non-MT0 GEO for EGNOS", outageSol.unavailableReason());
            service.computeTimelineAndGridBlockingForTest();
            assertTrue(service.get24hTimeline().stream().noneMatch(SbasTimelineSample::available));
            assertFalse(service.getAvailabilityGrid().isAvailableAt(40.42, -3.70));

            // 3. Important #2: NMEA_RECEIVER fix quality gating (Q=0 invalid, missing GGA Q=-1, Q=1 autonomous)
            String q0Nmea = String.join("\n",
                    NmeaReceiverIntegrityParser.appendChecksum(
                            "GNGGA,120000.00,4025.0080,N,00342.2280,W,0,0,9.9,650.0,M,51.2,M,,"),
                    NmeaReceiverIntegrityParser.appendChecksum(
                            "GPGST,120000.00,1.2,1.1,0.7,15.0,0.8,0.9,1.5")) + "\n";
            service.loadNmeaBytes(q0Nmea.getBytes(StandardCharsets.UTF_8), "q0.nmea", "Local NMEA: q0.nmea");
            SbasProtectionLevelSolution q0Sol = service.getCurrentProtectionSolution();
            assertFalse(q0Sol.available());
            assertFalse(q0Sol.isProfileSatisfied(SbasAlertLimitProfile.LPV_200));
            assertEquals("NMEA fix invalid (Q=0)", q0Sol.unavailableReason());

            String noGgaNmea = NmeaReceiverIntegrityParser.appendChecksum(
                    "GPGST,120000.00,1.2,1.1,0.7,15.0,0.8,0.9,1.5") + "\n";
            service.loadNmeaBytes(noGgaNmea.getBytes(StandardCharsets.UTF_8), "no-gga.nmea", "Local NMEA: no-gga.nmea");
            SbasProtectionLevelSolution noGgaSol = service.getCurrentProtectionSolution();
            assertFalse(noGgaSol.available());
            assertEquals("NMEA fix invalid (Q=-1)", noGgaSol.unavailableReason());

            String q1Nmea = String.join("\n",
                    NmeaReceiverIntegrityParser.appendChecksum(
                            "GNGGA,120000.00,4025.0080,N,00342.2280,W,1,9,0.9,650.0,M,51.2,M,,"),
                    NmeaReceiverIntegrityParser.appendChecksum(
                            "GPGST,120000.00,1.2,1.1,0.7,15.0,0.8,0.9,1.5")) + "\n";
            service.loadNmeaBytes(q1Nmea.getBytes(StandardCharsets.UTF_8), "q1.nmea", "Local NMEA: q1.nmea");
            SbasProtectionLevelSolution q1Sol = service.getCurrentProtectionSolution();
            assertFalse(q1Sol.available(), "Autonomous GPS (Q=1) must not report SBAS integrity available");
            assertFalse(q1Sol.isProfileSatisfied(SbasAlertLimitProfile.LPV_200));
            assertEquals("NMEA fix not SBAS-augmented (Q=1)", q1Sol.unavailableReason());

            // 4. Important #3: 0-valid-frame EMS PRN must NOT become OPERATIONAL or be picked by selectActiveSnapshot
            String valid123Mt0 = emsLine(123, "26 12 07 12 00 00", 0, new byte[27]);
            String valid121Hex = SbasCrc24q.encodeFrameHex64(0x53, 1, new byte[27]);
            char flipped121 = valid121Hex.charAt(12) == '0' ? '1' : '0';
            String corrupt121 = String.format(Locale.US, "%3d 26 12 07 12 00 00 %2d %s%n",
                    121, 1, valid121Hex.substring(0, 12) + flipped121 + valid121Hex.substring(13));
            String valid125Hex = SbasCrc24q.encodeFrameHex64(0x53, 1, new byte[27]);
            char flipped125 = valid125Hex.charAt(14) == '0' ? '1' : '0';
            String corrupt125 = String.format(Locale.US, "%3d 26 12 07 12 00 00 %2d %s%n",
                    125, 1, valid125Hex.substring(0, 14) + flipped125 + valid125Hex.substring(15));

            service.loadEmsBytes(
                    (corrupt121 + corrupt125 + valid123Mt0).getBytes(StandardCharsets.UTF_8),
                    "corrupt-121-125-mt0-123.ems",
                    "Local EMS: corrupt-121-125-mt0-123.ems");

            SbasGeoSatellite geo121 = service.getGeoSatellites().stream()
                    .filter(g -> g.prn() == 121).findFirst().orElseThrow();
            SbasGeoSatellite geo125 = service.getGeoSatellites().stream()
                    .filter(g -> g.prn() == 125).findFirst().orElseThrow();
            assertFalse(geo121.status().isUsable(),
                    "0-valid-frame PRN 121 must not be marked OPERATIONAL, was " + geo121.status());
            assertEquals(SbasGeoStatus.TEST_DO_NOT_USE, geo125.status(),
                    "0-valid-frame PRN 125 must remain TEST_DO_NOT_USE");
            assertEquals(123, service.getActiveCorrections().sbasPrn(),
                    "selectActiveSnapshot must skip 0-valid-frame PRN 121 and select valid PRN 123");
            assertFalse(service.getCurrentProtectionSolution().available());
            assertTrue(service.getCurrentProtectionSolution().unavailableReason().contains("MT 0"));
            assertEquals(1, service.getCurrentProvenance().crcValidFrames());
            assertEquals(2, service.getCurrentProvenance().crcRejectedFrames());
        } finally {
            service.shutdown();
            geometry.shutdown();
            awareness.shutdown();
        }
    }

    private static GnssAwarenessService createAwarenessWithBundledGps(Path tmpDir, AwarenessSettings settings)
            throws Exception {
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
                tmpDir, catalog, gpsTles, Map.of(), Map.of(), List.of(), FIXED_NOW);
        awareness.syncSettingsSilently(settings);
        return awareness;
    }

    private static String buildNominalEuropeEmsAllGps() {
        StringBuilder sb = new StringBuilder();
        // MT 1: enable GPS PRNs G01..G32 (bits 0..31 -> positions 1..32)
        byte[] mt1 = new byte[27];
        for (int pos = 1; pos <= 32; pos++) {
            SbasEmsParser.writeBits(mt1, pos - 1, 1, 1);
        }
        SbasEmsParser.writeBits(mt1, 210, 2, 1); // IODP = 1
        sb.append(emsLine(123, "26 12 07 12 00 00", 1, mt1));

        // MT 2, MT 3, MT 4: slots 0..38 with FC=0.5m, UDREI=4
        for (int mt = 2; mt <= 4; mt++) {
            byte[] p = new byte[27];
            SbasEmsParser.writeBits(p, 0, 2, 1); // IODF
            SbasEmsParser.writeBits(p, 2, 2, 1); // IODP
            for (int i = 0; i < 13; i++) {
                SbasEmsParser.writeBits(p, 4 + i * 12, 12, 4); // +0.50 m
                SbasEmsParser.writeBits(p, 160 + i * 4, 4, 4); // UDREI = 4
            }
            sb.append(emsLine(123, "26 12 07 12 00 0" + (mt - 1), mt, p));
        }

        // Band 4 (-20..+15 deg lon) and Band 5 (+20..+55 deg lon) covering European IPPs from Madrid
        // Band 4: cols -15..-5..+15, lats 25..65 -> pick a dense grid across -20..+15 x 25..65
        List<Integer> band4Indices = new ArrayList<>();
        for (double lon = -20.0; lon <= 15.0; lon += 5.0) {
            for (double lat = 25.0; lat <= 65.0; lat += 5.0) {
                SbasEmsParser.findIgpIndex(4, lat, lon).ifPresent(band4Indices::add);
            }
        }
        byte[] mt18Band4 = new byte[27];
        SbasEmsParser.writeBits(mt18Band4, 0, 4, 2); // numBands
        SbasEmsParser.writeBits(mt18Band4, 4, 4, 4); // Band 4
        SbasEmsParser.writeBits(mt18Band4, 8, 2, 1); // IODI = 1
        for (int idx1 : band4Indices) {
            SbasEmsParser.writeBits(mt18Band4, 10 + (idx1 - 1), 1, 1);
        }
        sb.append(emsLine(123, "26 12 07 12 00 04", 18, mt18Band4));

        int totalBlocks4 = (band4Indices.size() + 14) / 15;
        for (int blk = 0; blk < totalBlocks4; blk++) {
            byte[] mt26 = new byte[27];
            SbasEmsParser.writeBits(mt26, 0, 4, 4); // Band 4
            SbasEmsParser.writeBits(mt26, 4, 4, blk);
            for (int i = 0; i < 15; i++) {
                int pos = blk * 15 + i;
                if (pos < band4Indices.size()) {
                    SbasEmsParser.writeBits(mt26, 8 + i * 13, 9, 20); // 2.50 m
                    SbasEmsParser.writeBits(mt26, 8 + i * 13 + 9, 4, 6); // GIVEI = 6
                } else {
                    SbasEmsParser.writeBits(mt26, 8 + i * 13, 9, 511);
                    SbasEmsParser.writeBits(mt26, 8 + i * 13 + 9, 4, 15);
                }
            }
            SbasEmsParser.writeBits(mt26, 203, 2, 1); // IODI = 1
            sb.append(emsLine(123, String.format(Locale.US, "26 12 07 12 00 %02d", 5 + blk), 26, mt26));
        }

        // Band 5: lon +20..+25, lat 25..65 (for eastern European IPPs)
        List<Integer> band5Indices = new ArrayList<>();
        for (double lon = 20.0; lon <= 25.0; lon += 5.0) {
            for (double lat = 25.0; lat <= 65.0; lat += 5.0) {
                SbasEmsParser.findIgpIndex(5, lat, lon).ifPresent(band5Indices::add);
            }
        }
        byte[] mt18Band5 = new byte[27];
        SbasEmsParser.writeBits(mt18Band5, 0, 4, 2);
        SbasEmsParser.writeBits(mt18Band5, 4, 4, 5); // Band 5
        SbasEmsParser.writeBits(mt18Band5, 8, 2, 1); // IODI = 1
        for (int idx1 : band5Indices) {
            SbasEmsParser.writeBits(mt18Band5, 10 + (idx1 - 1), 1, 1);
        }
        sb.append(emsLine(123, "26 12 07 12 00 20", 18, mt18Band5));

        int totalBlocks5 = (band5Indices.size() + 14) / 15;
        for (int blk = 0; blk < totalBlocks5; blk++) {
            byte[] mt26 = new byte[27];
            SbasEmsParser.writeBits(mt26, 0, 4, 5); // Band 5
            SbasEmsParser.writeBits(mt26, 4, 4, blk);
            for (int i = 0; i < 15; i++) {
                int pos = blk * 15 + i;
                if (pos < band5Indices.size()) {
                    SbasEmsParser.writeBits(mt26, 8 + i * 13, 9, 20);
                    SbasEmsParser.writeBits(mt26, 8 + i * 13 + 9, 4, 6);
                } else {
                    SbasEmsParser.writeBits(mt26, 8 + i * 13, 9, 511);
                    SbasEmsParser.writeBits(mt26, 8 + i * 13 + 9, 4, 15);
                }
            }
            SbasEmsParser.writeBits(mt26, 203, 2, 1); // IODI = 1
            sb.append(emsLine(123, String.format(Locale.US, "26 12 07 12 00 %02d", 21 + blk), 26, mt26));
        }

        return sb.toString();
    }

    private static String emsLine(int prn, String dateTime, int mt, byte[] payload27) {
        return String.format(Locale.US, "%3d %s %2d %s%n",
                prn, dateTime, mt, SbasCrc24q.encodeFrameHex64(0x53, mt, payload27));
    }
}
