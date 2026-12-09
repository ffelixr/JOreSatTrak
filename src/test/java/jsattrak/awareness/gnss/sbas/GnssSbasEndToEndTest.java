package jsattrak.awareness.gnss.sbas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import gov.nasa.worldwind.WorldWind;
import gov.nasa.worldwind.render.PointPlacemark;
import gov.nasa.worldwind.render.Renderable;
import gov.nasa.worldwind.render.ScreenAnnotation;
import gov.nasa.worldwind.render.SurfaceImage;
import gov.nasa.worldwind.render.SurfacePolygon;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Hashtable;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import jsattrak.awareness.LiveAwarenessService;
import jsattrak.awareness.config.AuthMode;
import jsattrak.awareness.config.AwarenessSettings;
import jsattrak.awareness.config.AwarenessSettingsStore;
import jsattrak.awareness.config.DataSourceConfig;
import jsattrak.awareness.gnss.GnssAwarenessService;
import jsattrak.awareness.gnss.GnssCatalogEntry;
import jsattrak.awareness.gnss.GnssConstellation;
import jsattrak.awareness.gnss.GnssOrbitClass;
import jsattrak.awareness.gnss.geometry.GnssGeometryService;
import jsattrak.awareness.gnss.geometry.GnssObserverPosition;
import jsattrak.awareness.gnss.ionosphere.GnssIonosphereService;
import jsattrak.awareness.gnss.ionosphere.IonosphereDatasetChoice;
import jsattrak.awareness.gnss.ionosphere.net.IonosphereDataClient;
import jsattrak.awareness.gnss.ionosphere.net.IonosphereDiskCache;
import jsattrak.awareness.gnss.map.SbasOverlay2DRenderer;
import jsattrak.awareness.gnss.net.GnssStationCatalogClient;
import jsattrak.awareness.gnss.sbas.analysis.SbasProtectionLevelSolution;
import jsattrak.awareness.gnss.sbas.analysis.SbasSatelliteVarianceEntry;
import jsattrak.awareness.gnss.sbas.io.SbasCorrectionSnapshot;
import jsattrak.awareness.gnss.sbas.io.SbasCrc24q;
import jsattrak.awareness.gnss.sbas.io.SbasEmsParser;
import jsattrak.awareness.gnss.sbas.io.SbasTrainingScenarios;
import jsattrak.awareness.gnss.sbas.net.SbasDataClient;
import jsattrak.awareness.gnss.sbas.net.SbasDiskCache;
import jsattrak.awareness.gnss.stations.GnssStationService;
import jsattrak.awareness.tle.PayloadTleMatcher;
import jsattrak.gui.J2DEarthPanel;
import jsattrak.gui.J2DPolarEarthPanel;
import jsattrak.gui.JSatTrak;
import jsattrak.utilities.TLE;
import name.gano.astro.bodies.Sun;
import name.gano.astro.time.Time;
import name.gano.worldwind.layers.Earth.SbasAugmentationLayer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Full end-to-end Layer-5 SBAS Augmentation &amp; Integrity pipeline verification:
 * mock HttpServer (CelesTrak SBAS TLEs, EGNOS GSC status + Service Notices, FAA WAAS status),
 * Nominal SDD HPL/VPL for European observer (LPV-200 AVAILABLE), Layer 4 storm coupling,
 * CRC-24Q EMS decode with MT 0 GEO and UDREI=14 exclusion, Training scenario EGNOS_STORM_DEGRADED
 * across 2D / 2D Polar / 3D renderables, JSatTrak lifecycle API &amp; Layer 5 help docs, and clean shutdown.
 */
class GnssSbasEndToEndTest {

    static {
        System.setProperty("java.awt.headless", "true");
        WorldWind.setOfflineMode(true);
    }

    @BeforeAll
    static void initOrekit() {
        JSatTrak.initOrekitData();
    }

    private static final long FIXED_NOW = Instant.parse("2026-12-07T12:00:00Z").toEpochMilli();
    private static final Path BUNDLED_SBAS_TLES = Path.of("data", "tle", "sbas.txt");

    private static final String EGNOS_STATUS_HTML = """
            <html><body>
              <table>
                <tr><th>GEO</th><th>PRN</th><th>Status</th><th>Remarks</th></tr>
                <tr><td>EUTELSAT 5WB</td><td>PRN 121</td><td>Operational</td><td>GEO-3 Nominal</td></tr>
                <tr><td>ASTRA 5B</td><td>PRN 123</td><td>Degraded</td><td>Reduced iono grid</td></tr>
                <tr><td>SES-5</td><td>PRN 136</td><td>Operational</td><td>GEO-2 Nominal</td></tr>
              </table>
            </body></html>
            """;

    private static final String EGNOS_NOTICES_JSON = """
            {
              "notices": [
                {
                  "noticeId": "SN-2026-201",
                  "system": "EGNOS",
                  "title": "PRN 123 Planned Ranging Test",
                  "severity": "WARNING",
                  "published": "2026-12-07T06:00:00Z",
                  "effectiveStart": "2026-12-07T08:00:00Z",
                  "effectiveEnd": "2026-12-07T18:00:00Z",
                  "summary": "ASTRA 5B PRN 123 operating under advisory notice."
                }
              ]
            }
            """;

    private static final String WAAS_STATUS_HTML = """
            <html><body>
              <table>
                <tr><th>GEO</th><th>PRN</th><th>Status</th></tr>
                <tr><td>Eutelsat 117WB</td><td>131</td><td>Operational</td></tr>
                <tr><td>SES-15</td><td>133</td><td>Test</td></tr>
                <tr><td>Galaxy 30</td><td>135</td><td>Operational</td></tr>
              </table>
            </body></html>
            """;

    @Test
    void fullPipelineLiveSyncEmsDecodeLayer4CouplingTrainingRenderablesAndCleanShutdown(@TempDir Path tmpDir)
            throws Exception {
        JSatTrak.initOrekitData();

        String sbasTleBody = Files.readString(BUNDLED_SBAS_TLES, StandardCharsets.UTF_8);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/sbas/tle.txt", ex -> sendText(ex, 200, "text/plain; charset=utf-8", sbasTleBody));
            server.createContext("/egnos/status", ex -> sendText(ex, 200, "text/html; charset=utf-8", EGNOS_STATUS_HTML));
            server.createContext("/egnos/notices", ex -> sendText(ex, 200, "application/json", EGNOS_NOTICES_JSON));
            server.createContext("/waas/status", ex -> sendText(ex, 200, "text/html; charset=utf-8", WAAS_STATUS_HTML));
            server.createContext("/swpc/kp.json", ex -> sendText(ex, 200, "application/json",
                    "[[\"time_tag\",\"Kp\"],[\"2026-12-07 12:00:00\",\"2.00\"]]"));
            server.createContext("/swpc/dst.json", ex -> sendText(ex, 200, "application/json",
                    "[[\"time_tag\",\"dst\"],[\"2026-12-07 12:00:00\",\"-12\"]]"));
            server.createContext("/swpc/f107.json", ex -> sendText(ex, 200, "application/json",
                    "[[\"time_tag\",\"flux\"],[\"2026-12-07 12:00:00\",\"125.0\"]]"));
            server.start();

            String base = "http://127.0.0.1:" + server.getAddress().getPort();

            AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness-settings.json"));
            AwarenessSettings settings = AwarenessSettings.createDefaults();
            settings.setAutoFetchOnStartup(false);
            settings.setGnssFeedEnabled(true);
            settings.setGnssObserverLatDeg(40.4168);
            settings.setGnssObserverLonDeg(-3.7038);
            settings.setGnssObserverAltMeters(650.0);
            settings.setSources(List.of(
                    new DataSourceConfig(
                            "celestrak-sbas-tle", DataSourceConfig.FeedCategory.SBAS_ORBITS_TLE, "CELESTRAK",
                            "CelesTrak SBAS GEO TLEs", base + "/sbas/tle.txt", true, 1,
                            AuthMode.NONE, "", "", "", 60, false),
                    new DataSourceConfig(
                            "egnos-gsc-status", DataSourceConfig.FeedCategory.SBAS_OPERATOR_STATUS, "EGNOS",
                            "EGNOS Service Centre (Status)", base + "/egnos/status", true, 1,
                            AuthMode.NONE, "", "", "", 30, false),
                    new DataSourceConfig(
                            "egnos-gsc-notices", DataSourceConfig.FeedCategory.SBAS_OPERATOR_STATUS, "EGNOS_NOTICES",
                            "EGNOS Service Centre Notices", base + "/egnos/notices", true, 2,
                            AuthMode.NONE, "", "", "", 60, false),
                    new DataSourceConfig(
                            "faa-waas-status", DataSourceConfig.FeedCategory.SBAS_OPERATOR_STATUS, "WAAS",
                            "FAA WAAS NSTB Satellite Status", base + "/waas/status", true, 3,
                            AuthMode.NONE, "", "", "", 30, false),
                    new DataSourceConfig(
                            "noaa-swpc-kp", DataSourceConfig.FeedCategory.SPACE_WEATHER_INDICES, "KP",
                            "NOAA SWPC Planetary Kp Index", base + "/swpc/kp.json", true, 1,
                            AuthMode.NONE, "", "", "", 30, false),
                    new DataSourceConfig(
                            "noaa-swpc-dst", DataSourceConfig.FeedCategory.SPACE_WEATHER_INDICES, "DST",
                            "NOAA SWPC / Kyoto Dst Index", base + "/swpc/dst.json", true, 2,
                            AuthMode.NONE, "", "", "", 30, false),
                    new DataSourceConfig(
                            "noaa-swpc-f107", DataSourceConfig.FeedCategory.SPACE_WEATHER_INDICES, "F107",
                            "NOAA SWPC 10.7 cm Solar Flux (F10.7)", base + "/swpc/f107.json", true, 3,
                            AuthMode.NONE, "", "", "", 30, false)));
            store.save(settings);

            GnssAwarenessService awareness = createAwarenessWithBundledGps(tmpDir, settings);
            GnssGeometryService geometry = new GnssGeometryService(awareness, store);
            geometry.setObserver(new GnssObserverPosition("Madrid", 40.4168, -3.7038, 650.0));
            GnssStationService stations = new GnssStationService(
                    awareness,
                    geometry,
                    store,
                    tmpDir.resolve("stations-cache.json"),
                    new GnssStationCatalogClient(),
                    List.of(),
                    Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC));

            IonosphereDiskCache ionoCache = new IonosphereDiskCache(tmpDir.resolve("iono-cache"));
            GnssIonosphereService ionoService = new GnssIonosphereService(
                    geometry,
                    stations,
                    store,
                    new IonosphereDataClient(
                            HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build(),
                            Duration.ofSeconds(10),
                            ionoCache,
                            host -> false),
                    ionoCache,
                    Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC));

            SbasDiskCache sbasCache = new SbasDiskCache(tmpDir.resolve("sbas-cache"));
            SbasDataClient sbasClient = new SbasDataClient(
                    HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build(),
                    Duration.ofSeconds(10),
                    sbasCache);
            GnssSbasService sbasService = new GnssSbasService(
                    awareness,
                    geometry,
                    ionoService,
                    store,
                    sbasClient,
                    sbasCache,
                    Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC),
                    BUNDLED_SBAS_TLES);

            try {
                // 1 & 2. Live sync populates EGNOS & WAAS GEOs and notices, computing Nominal SDD HPL/VPL (LPV-200 AVAILABLE)
                CountDownLatch liveSyncLatch = new CountDownLatch(1);
                CountDownLatch stormCoupledLatch = new CountDownLatch(1);
                CountDownLatch stormClearedLatch = new CountDownLatch(1);
                sbasService.addListener(new SbasListener() {
                    @Override
                    public void onSbasDataChanged() {
                        if (sbasService.getLastSuccessfulSyncMillis() > 0L
                                && sbasService.getActiveNotices().stream()
                                        .anyMatch(n -> "SN-2026-201".equals(n.noticeId()))) {
                            liveSyncLatch.countDown();
                        }
                        SbasProtectionLevelSolution sol = sbasService.getCurrentProtectionSolution();
                        if (sol != null && sol.mode() == SbasIntegrityMode.NOMINAL_SDD) {
                            if (sol.stormCoupled()) {
                                stormCoupledLatch.countDown();
                            } else if (stormCoupledLatch.getCount() == 0L) {
                                stormClearedLatch.countDown();
                            }
                        }
                    }
                });

                sbasService.refreshNowAsync();
                assertTrue(liveSyncLatch.await(10, TimeUnit.SECONDS),
                        "Live SBAS sync timed out; status=" + sbasService.getLastStatusMessage()
                                + ", warnings=" + sbasService.getLastSyncWarnings()
                                + ", notices=" + sbasService.getActiveNotices());

                List<SbasGeoSatellite> egnosGeos = sbasService.getGeoSatellites(SbasSystem.EGNOS);
                assertTrue(egnosGeos.stream().anyMatch(g -> g.prn() == 121 && g.status() == SbasGeoStatus.OPERATIONAL));
                assertTrue(egnosGeos.stream().anyMatch(g -> g.prn() == 123 && g.status() == SbasGeoStatus.DEGRADED));
                assertTrue(egnosGeos.stream().anyMatch(g -> g.prn() == 136 && g.status() == SbasGeoStatus.OPERATIONAL));

                List<SbasGeoSatellite> waasGeos = sbasService.getGeoSatellites(SbasSystem.WAAS);
                assertTrue(waasGeos.stream().anyMatch(g -> g.prn() == 131 && g.status() == SbasGeoStatus.OPERATIONAL));
                assertTrue(waasGeos.stream().anyMatch(g -> g.prn() == 133 && g.status() == SbasGeoStatus.TEST_DO_NOT_USE));
                assertTrue(waasGeos.stream().anyMatch(g -> g.prn() == 135 && g.status() == SbasGeoStatus.OPERATIONAL));

                assertTrue(sbasService.getActiveNotices().stream().anyMatch(n -> "SN-2026-201".equals(n.noticeId())));

                SbasProtectionLevelSolution liveSol = sbasService.getCurrentProtectionSolution();
                assertNotNull(liveSol);
                assertTrue(liveSol.available(), "Expected Nominal SDD solution for Madrid: " + liveSol.unavailableReason());
                assertEquals(SbasIntegrityMode.NOMINAL_SDD, liveSol.mode());
                assertTrue(liveSol.isProfileSatisfied(SbasAlertLimitProfile.LPV_200), "Expected LPV-200 AVAILABLE");
                assertTrue(liveSol.hplMeters() > 0.0 && liveSol.hplMeters() < 40.0,
                        "Expected HPL < 40 m, got " + liveSol.hplMeters());
                assertTrue(liveSol.vplMeters() > 0.0 && liveSol.vplMeters() < 35.0,
                        "Expected VPL < 35 m, got " + liveSol.vplMeters());

                SbasProvenance liveProv = sbasService.getCurrentProvenance();
                assertFalse(liveProv.trainingScenario());
                assertFalse(liveProv.cached());
                assertEquals("Nominal SDD", liveProv.integrityEngineLabel());
                assertTrue(liveProv.geoOrbitSourceLabel().contains("CelesTrak"), liveProv.geoOrbitSourceLabel());
                assertTrue(liveProv.operatorStatusSourceLabel().contains("EGNOS")
                        && liveProv.operatorStatusSourceLabel().contains("WAAS"),
                        liveProv.operatorStatusSourceLabel());

                // Verify Layer 4 -> Layer 5 storm coupling in Nominal SDD
                double quietVpl = liveSol.vplMeters();
                ionoService.setSelectedDatasetChoice(IonosphereDatasetChoice.TRAINING_G4_STORM);
                assertTrue(stormCoupledLatch.await(10, TimeUnit.SECONDS), "Layer 4 storm coupling timed out");
                SbasProtectionLevelSolution stormCoupledSol = sbasService.getCurrentProtectionSolution();
                assertTrue(stormCoupledSol.stormCoupled());
                assertTrue(stormCoupledSol.vplMeters() > quietVpl,
                        "Layer 4 severe storm should increase Nominal SDD VPL");
                assertTrue(sbasService.getCurrentProvenance().ionosphereCouplingLabel().contains("Severe Storm"));

                ionoService.setSelectedDatasetChoice(IonosphereDatasetChoice.TRAINING_QUIET_DAY);
                assertTrue(stormClearedLatch.await(10, TimeUnit.SECONDS), "Layer 4 storm recovery timed out");

                // 3. Import CRC-24Q-valid .ems payload:
                //    - PRN 121 broadcasts MT 0 (strictly excluded GEO)
                //    - PRN 123 broadcasts MT 1, MT 2-4, MT 25, MT 18/26, with one visible GPS PRN set to UDREI=14
                String excludedPrnId = liveSol.satelliteEntries().stream()
                        .filter(SbasSatelliteVarianceEntry::included)
                        .map(SbasSatelliteVarianceEntry::prnId)
                        .findFirst()
                        .orElse("G01");
                int excludedPrnNum = Integer.parseInt(excludedPrnId.substring(1));

                Path emsFile = tmpDir.resolve("egnos-e2e.ems");
                Files.writeString(emsFile, buildEmsPayloadWithMt0AndUdrei14(excludedPrnNum), StandardCharsets.UTF_8);
                sbasService.loadEmsFile(emsFile);

                assertEquals(SbasIntegrityMode.EMS_DECODED, sbasService.getIntegrityMode());
                SbasProvenance emsProv = sbasService.getCurrentProvenance();
                assertFalse(emsProv.trainingScenario());
                assertFalse(emsProv.cached());
                assertEquals(SbasIntegrityMode.EMS_DECODED.displayName(), emsProv.integrityEngineLabel());
                assertTrue(emsProv.correctionsSourceLabel().contains("egnos-e2e.ems"),
                        emsProv.correctionsSourceLabel());
                assertTrue(emsProv.crcValidFrames() > 0);
                assertEquals(0, emsProv.crcRejectedFrames());

                SbasCorrectionSnapshot activeCorr = sbasService.getActiveCorrections();
                assertNotNull(activeCorr);
                assertEquals(123, activeCorr.sbasPrn(), "Operational PRN 123 must be selected over MT 0 PRN 121");
                assertFalse(activeCorr.fastCorrections().isEmpty());
                assertFalse(activeCorr.longTermCorrections().isEmpty());
                assertFalse(activeCorr.igpPoints().isEmpty());
                assertFalse(activeCorr.isPrnEligible(excludedPrnId),
                        excludedPrnId + " with UDREI=14 must be ineligible");

                SbasGeoSatellite mt0Geo = sbasService.getGeoSatellites(SbasSystem.EGNOS).stream()
                        .filter(g -> g.prn() == 121)
                        .findFirst()
                        .orElseThrow();
                assertTrue(mt0Geo.mt0TestMode(), "PRN 121 broadcasting MT 0 must be flagged mt0TestMode=true");
                assertEquals(SbasGeoStatus.TEST_DO_NOT_USE, mt0Geo.status());

                SbasProtectionLevelSolution emsSol = sbasService.getCurrentProtectionSolution();
                assertNotNull(emsSol);
                assertTrue(emsSol.available(), "EMS solution should be available: " + emsSol.unavailableReason());
                assertEquals(SbasIntegrityMode.EMS_DECODED, emsSol.mode());
                SbasSatelliteVarianceEntry excludedEntry = emsSol.satelliteEntries().stream()
                        .filter(e -> excludedPrnId.equals(e.prnId()))
                        .findFirst()
                        .orElseThrow();
                assertEquals(14, excludedEntry.udrei());
                assertFalse(excludedEntry.included(), "UDREI=14 satellite must be strictly excluded from protection level");
                assertTrue(excludedEntry.exclusionReason().contains("UDREI >= 14"),
                        excludedEntry.exclusionReason());

                // 4a. Activate EGNOS_NOMINAL_EUROPE under real gps-ops.txt orbits -> LPV-200 AVAILABLE
                sbasService.activateTrainingScenario(SbasTrainingScenarios.ScenarioId.EGNOS_NOMINAL_EUROPE);
                sbasService.computeTimelineAndGridBlockingForTest();
                assertEquals(SbasIntegrityMode.TRAINING_SCENARIO, sbasService.getIntegrityMode());
                SbasProtectionLevelSolution trainNomSol = sbasService.getCurrentProtectionSolution();
                assertNotNull(trainNomSol);
                assertTrue(trainNomSol.available(),
                        "EGNOS_NOMINAL_EUROPE must be available with gps-ops.txt: " + trainNomSol.unavailableReason());
                assertTrue(trainNomSol.validSvCount() >= 4, "validSvCount=" + trainNomSol.validSvCount());
                assertTrue(trainNomSol.isProfileSatisfied(SbasAlertLimitProfile.LPV_200),
                        "EGNOS_NOMINAL_EUROPE must satisfy LPV-200 with gps-ops.txt");
                assertEquals(145, sbasService.get24hTimeline().size());
                assertTrue(sbasService.get24hTimeline().stream().allMatch(s ->
                        s.available() && s.validSvCount() >= 4 && s.lpv200Available()),
                        "EGNOS_NOMINAL_EUROPE 24h timeline must remain LPV-200 available with >= 4 SVs");

                // 4b. Activate EGNOS_STORM_DEGRADED -> available with VPL > 35m (LPV-200 UNAVAILABLE), TRAINING provenance & 2D / 2D Polar / 3D renderables
                sbasService.activateTrainingScenario(SbasTrainingScenarios.ScenarioId.EGNOS_STORM_DEGRADED);
                sbasService.setMapOverlayEnabled(true);
                sbasService.setShowIgpGrid(true);
                sbasService.computeTimelineAndGridBlockingForTest();

                assertEquals(SbasIntegrityMode.TRAINING_SCENARIO, sbasService.getIntegrityMode());
                SbasProtectionLevelSolution trainStormSol = sbasService.getCurrentProtectionSolution();
                assertNotNull(trainStormSol);
                assertTrue(trainStormSol.available(),
                        "EGNOS_STORM_DEGRADED must stay available with gps-ops.txt: " + trainStormSol.unavailableReason());
                assertTrue(trainStormSol.validSvCount() >= 4, "validSvCount=" + trainStormSol.validSvCount());
                assertTrue(trainStormSol.vplMeters() > 35.0,
                        "EGNOS_STORM_DEGRADED must have VPL > 35 m at Madrid, got " + trainStormSol.vplMeters());
                assertFalse(trainStormSol.isProfileSatisfied(SbasAlertLimitProfile.LPV_200),
                        "EGNOS_STORM_DEGRADED must report LPV-200 UNAVAILABLE");
                assertEquals(145, sbasService.get24hTimeline().size());
                assertTrue(sbasService.get24hTimeline().stream().allMatch(s ->
                        s.available() && s.validSvCount() >= 4 && !s.lpv200Available()),
                        "EGNOS_STORM_DEGRADED 24h timeline must stay available with >= 4 SVs and LPV-200 unavailable");
                SbasProvenance trainProv = sbasService.getCurrentProvenance();
                assertTrue(trainProv.trainingScenario());
                assertFalse(trainProv.cached());
                assertTrue(trainProv.integrityEngineLabel().contains("Training Scenario"),
                        trainProv.integrityEngineLabel());
                assertTrue(trainProv.mapBadgeSummary().contains("TRAINING"), trainProv.mapBadgeSummary());

                Time julian = new Time();
                julian.set(FIXED_NOW);
                Sun sun = new Sun(julian.getMJD());

                // 2D Equirectangular
                J2DEarthPanel panel2d = new J2DEarthPanel(new Hashtable<>(), new Hashtable<>(),
                        null, null, null, julian, sun, null);
                panel2d.setGnssSbasService(sbasService);
                assertEquals(sbasService, panel2d.getGnssSbasService());

                SbasOverlay2DRenderer renderer2d = new SbasOverlay2DRenderer();
                BufferedImage img2d = new BufferedImage(720, 360, BufferedImage.TYPE_INT_ARGB);
                Graphics2D g2d = img2d.createGraphics();
                Rectangle rect2d = new Rectangle(0, 0, 720, 360);
                int drawn2d = renderer2d.paintEquirectangular(
                        g2d, sbasService, true, rect2d, -180.0, 180.0, -90.0, 90.0);
                renderer2d.paintProvenanceLegend(g2d, sbasService, true, 0, rect2d);
                g2d.dispose();
                assertTrue(drawn2d > 0, "Expected 2D SBAS equirectangular render");
                assertTrue(renderer2d.getLastLegendText().contains("TRAINING"),
                        "Expected TRAINING in 2D SBAS legend: " + renderer2d.getLastLegendText());

                // 2D Polar
                J2DPolarEarthPanel panelPolar = new J2DPolarEarthPanel(new Hashtable<>(), new Hashtable<>(),
                        null, null, null, julian, sun, null);
                panelPolar.setGnssSbasService(sbasService);
                assertEquals(sbasService, panelPolar.getGnssSbasService());

                BufferedImage imgPolar = new BufferedImage(300, 300, BufferedImage.TYPE_INT_ARGB);
                Graphics2D gPolar = imgPolar.createGraphics();
                int drawnPolar = renderer2d.paintPolar(
                        gPolar, sbasService, true, +1, 150, 150, 130, 150, 150, 90.0);
                renderer2d.paintProvenanceLegend(gPolar, sbasService, true, 24, new Rectangle(0, 0, 300, 300));
                gPolar.dispose();
                assertTrue(drawnPolar > 0, "Expected 2D polar SBAS render");
                assertTrue(renderer2d.getLastLegendText().contains("TRAINING"),
                        "Expected TRAINING in 2D polar SBAS legend: " + renderer2d.getLastLegendText());

                // 3D SbasAugmentationLayer
                SbasAugmentationLayer layer3d = new SbasAugmentationLayer(sbasService);
                layer3d.rebuildRenderables(sbasService.getActiveEpochMillis());
                List<Renderable> renderables3d = new ArrayList<>();
                layer3d.getRenderables().forEach(renderables3d::add);
                assertTrue(renderables3d.stream().anyMatch(SurfaceImage.class::isInstance),
                        "Expected 3D availability SurfaceImage");
                assertTrue(renderables3d.stream().anyMatch(SurfacePolygon.class::isInstance),
                        "Expected 3D coverage SurfacePolygon");
                assertTrue(renderables3d.stream().anyMatch(PointPlacemark.class::isInstance),
                        "Expected 3D GEO/RIMS/IGP PointPlacemark");
                assertTrue(renderables3d.stream().anyMatch(gov.nasa.worldwind.render.Path.class::isInstance),
                        "Expected 3D GEO nadir Path");
                ScreenAnnotation badge = renderables3d.stream()
                        .filter(ScreenAnnotation.class::isInstance)
                        .map(ScreenAnnotation.class::cast)
                        .findFirst()
                        .orElseThrow();
                assertTrue(badge.getText().contains("TRAINING"), badge.getText());

                // Detach panels and layer cleanly
                panel2d.setGnssSbasService(null);
                panelPolar.setGnssSbasService(null);
                layer3d.setSbasService(null);

                // Verify JSatTrak lifecycle API & Layer 5 help docs
                assertNotNull(JSatTrak.class.getMethod("getGnssSbasService"));
                String helpHtml = JSatTrak.buildGnssHelpHtml();
                assertTrue(helpHtml.contains("Layer 5"), "Expected Layer 5 section in buildGnssHelpHtml()");
                assertTrue(helpHtml.contains("EGNOS") && helpHtml.contains("WAAS")
                        && helpHtml.contains("MSAS") && helpHtml.contains("GAGAN") && helpHtml.contains("SDCM"),
                        "Expected all 5 SBAS systems in buildGnssHelpHtml()");
                assertTrue(helpHtml.contains("Service Notices") && helpHtml.contains("EMS") && helpHtml.contains("NMEA"),
                        "Expected Service Notices, EMS, and NMEA docs in buildGnssHelpHtml()");
                assertTrue(helpHtml.contains("HPL") && helpHtml.contains("VPL")
                        && helpHtml.contains("HAL") && helpHtml.contains("VAL"),
                        "Expected DO-229 HPL/VPL vs HAL/VAL docs in buildGnssHelpHtml()");
                assertTrue(helpHtml.contains("Training"), "Expected Training Scenarios docs in buildGnssHelpHtml()");
            } finally {
                // 5. Clean shutdown leaves zero dangling non-daemon threads
                sbasService.shutdown();
                ionoService.shutdown();
                stations.shutdown();
                geometry.shutdown();
                awareness.shutdown();
                assertTrue(sbasService.isShutdown());

                assertNoDanglingServiceThreads();
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void savingLiveDataSourcesRefreshesSbasAndRespectsGnssFeedEnabled(@TempDir Path tmpDir) throws Exception {
        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness.json"));
        AwarenessSettings settings = AwarenessSettings.createDefaults();
        settings.setAutoFetchOnStartup(false);
        settings.setGnssFeedEnabled(true);
        store.save(settings);

        LiveAwarenessService liveSvc = LiveAwarenessService.createForTestWithLaunches(tmpDir, List.of());
        liveSvc.updateSettings(settings);
        GnssAwarenessService gnssSvc = GnssAwarenessService.createForTest(
                tmpDir, List.of(), List.of(), Map.of(), Map.of(), List.of(), FIXED_NOW);
        gnssSvc.syncSettingsSilently(settings);
        GnssGeometryService geometry = new GnssGeometryService(gnssSvc, store);
        SbasDiskCache diskCache = new SbasDiskCache(tmpDir.resolve("sbas-cache"));

        AtomicInteger refreshCalls = new AtomicInteger();
        GnssSbasService sbasSvc = new GnssSbasService(
                gnssSvc, geometry, null, store,
                new SbasDataClient(HttpClient.newHttpClient(), Duration.ofSeconds(2), diskCache),
                diskCache,
                Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC),
                BUNDLED_SBAS_TLES) {
            @Override
            public void refreshNowAsync() {
                AwarenessSettings s = store.load();
                if (s.isGnssFeedEnabled()) {
                    refreshCalls.incrementAndGet();
                }
            }
        };
        try {
            assertFalse(sbasSvc.isActivated());
            JSatTrak.handleLiveDataSourcesSaved(liveSvc, null, sbasSvc);
            assertTrue(sbasSvc.isActivated(),
                    "Saving Live Data Sources with gnssFeedEnabled=true must activate SBAS service");
            assertEquals(1, refreshCalls.get(),
                    "Saving Live Data Sources must refresh SBAS when gnssFeedEnabled=true");

            settings.setGnssFeedEnabled(false);
            store.save(settings);
            liveSvc.updateSettings(settings);
            JSatTrak.handleLiveDataSourcesSaved(liveSvc, null, sbasSvc);
            assertEquals(1, refreshCalls.get(),
                    "Disabled gnssFeedEnabled must not trigger SBAS refresh");
        } finally {
            sbasSvc.shutdown();
            geometry.shutdown();
            gnssSvc.shutdown();
            liveSvc.shutdown();
            assertNoDanglingServiceThreads();
        }
    }

    private static void assertNoDanglingServiceThreads() throws InterruptedException {
        long deadline = System.currentTimeMillis() + 3_000L;
        while (System.currentTimeMillis() < deadline) {
            boolean anyDangling = false;
            for (Thread t : Thread.getAllStackTraces().keySet()) {
                if (!t.isAlive()) {
                    continue;
                }
                if (!t.isDaemon() && isServiceThreadName(t.getName())) {
                    anyDangling = true;
                    break;
                }
                if (t.getName() != null
                        && (t.getName().startsWith("gnss-sbas-") || t.getName().startsWith("gnss-ionosphere-"))) {
                    anyDangling = true;
                    break;
                }
            }
            if (!anyDangling) {
                return;
            }
            Thread.sleep(50L);
        }
        List<String> remaining = new ArrayList<>();
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (!t.isAlive()) {
                continue;
            }
            if ((!t.isDaemon() && isServiceThreadName(t.getName()))
                    || (t.getName() != null
                            && (t.getName().startsWith("gnss-sbas-")
                                    || t.getName().startsWith("gnss-ionosphere-")))) {
                remaining.add(t.getName() + " (daemon=" + t.isDaemon() + ")");
            }
        }
        assertTrue(remaining.isEmpty(), "Dangling service threads remained after shutdown: " + remaining);
    }

    private static boolean isServiceThreadName(String name) {
        if (name == null) {
            return false;
        }
        return name.startsWith("gnss-")
                || name.startsWith("sbas-")
                || name.startsWith("ionosphere-")
                || name.startsWith("glotec-")
                || name.startsWith("LiveAwareness-");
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

    private static String buildEmsPayloadWithMt0AndUdrei14(int excludedGpsPrn) {
        StringBuilder sb = new StringBuilder();
        // PRN 121 broadcasts MT 0 (Test / Do Not Use)
        sb.append(emsLine(121, "26 12 07 12 00 00", 0, new byte[27]));

        // PRN 123 broadcasts MT 1 enabling GPS PRNs G01..G32 (bits 0..31 -> positions 1..32)
        byte[] mt1 = new byte[27];
        for (int pos = 1; pos <= 32; pos++) {
            SbasEmsParser.writeBits(mt1, pos - 1, 1, 1);
        }
        SbasEmsParser.writeBits(mt1, 210, 2, 1); // IODP = 1
        sb.append(emsLine(123, "26 12 07 12 00 00", 1, mt1));

        // MT 2 (slots 0..12 -> G01..G13), MT 3 (13..25 -> G14..G26), MT 4 (26..38 -> G27..G32)
        for (int mt = 2; mt <= 4; mt++) {
            byte[] p = new byte[27];
            SbasEmsParser.writeBits(p, 0, 2, 1); // IODF
            SbasEmsParser.writeBits(p, 2, 2, 1); // IODP
            int baseSlot = (mt - 2) * 13;
            for (int i = 0; i < 13; i++) {
                int prnNum = baseSlot + i + 1;
                int udrei = (prnNum == excludedGpsPrn) ? 14 : 4;
                SbasEmsParser.writeBits(p, 4 + i * 12, 12, 4); // +0.50 m
                SbasEmsParser.writeBits(p, 160 + i * 4, 4, udrei);
            }
            sb.append(emsLine(123, "26 12 07 12 00 0" + (mt - 1), mt, p));
        }

        // MT 25 (velocity code 0): long-term corrections for G01 (PRN mask index 1)
        byte[] mt25 = new byte[27];
        SbasEmsParser.writeBits(mt25, 0, 1, 0); // velocity code = 0
        SbasEmsParser.writeBits(mt25, 1, 6, 1); // PRN mask index 1 -> G01
        SbasEmsParser.writeBits(mt25, 7, 8, 42); // IODE
        SbasEmsParser.writeBits(mt25, 15, 9, 8); // dx = +1.00 m
        SbasEmsParser.writeBits(mt25, 24, 9, -4); // dy = -0.50 m
        SbasEmsParser.writeBits(mt25, 33, 9, 4); // dz = +0.50 m
        SbasEmsParser.writeBits(mt25, 42, 10, 8); // daf0
        SbasEmsParser.writeBits(mt25, 103, 2, 1); // IODP = 1 (bits 103..104 in velCode=0 half)
        sb.append(emsLine(123, "26 12 07 12 00 04", 25, mt25));

        // Band 4 (-20..+15 deg lon) and Band 5 (+20..+25 deg lon) covering European IPPs from Madrid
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
        sb.append(emsLine(123, "26 12 07 12 00 05", 18, mt18Band4));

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
            sb.append(emsLine(123, String.format(Locale.US, "26 12 07 12 00 %02d", 6 + blk), 26, mt26));
        }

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

    private static void sendText(HttpExchange exchange, int status, String contentType, String body)
            throws IOException {
        byte[] data = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", contentType);
        exchange.sendResponseHeaders(status, data.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(data);
        }
        exchange.close();
    }
}
