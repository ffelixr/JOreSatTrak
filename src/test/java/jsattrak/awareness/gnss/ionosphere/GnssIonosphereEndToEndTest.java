package jsattrak.awareness.gnss.ionosphere;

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
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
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
import java.util.HashMap;
import java.util.Hashtable;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPOutputStream;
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
import jsattrak.awareness.gnss.ionosphere.analysis.RotiSeverity;
import jsattrak.awareness.gnss.ionosphere.analysis.StationRotiAnalysis;
import jsattrak.awareness.gnss.ionosphere.net.IonosphereDataClient;
import jsattrak.awareness.gnss.ionosphere.net.IonosphereDiskCache;
import jsattrak.awareness.gnss.map.IonosphereHeatmap2DRenderer;
import jsattrak.awareness.gnss.net.GnssStationCatalogClient;
import jsattrak.awareness.gnss.stations.GnssStationService;
import jsattrak.gui.J2DEarthPanel;
import jsattrak.gui.J2DPolarEarthPanel;
import jsattrak.gui.JSatTrak;
import jsattrak.utilities.TLE;
import name.gano.astro.bodies.Sun;
import name.gano.astro.time.Time;
import name.gano.worldwind.layers.Earth.IonosphereHeatmapLayer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Full end-to-end Layer-4 Ionosphere &amp; Space Weather pipeline verification:
 * mock HttpServer (GloTEC, CODE IONEX+DCB, CDDIS Bearer redirect + ROTI, SWPC indices),
 * live provenance, dataset view switching, dual-frequency RINEX ROTI without clipping storm
 * scintillation, Training G4 Storm across 2D / 2D Polar / 3D renderables, JSatTrak lifecycle API,
 * Layer 4 help docs, and clean thread shutdown.
 */
class GnssIonosphereEndToEndTest {

    static {
        System.setProperty("java.awt.headless", "true");
        WorldWind.setOfflineMode(true);
    }

    private static final long FIXED_NOW = Instant.parse("2026-12-06T12:00:00Z").toEpochMilli();

    @Test
    void fullPipelineLiveSyncDatasetSwitchRinexRotiTrainingRenderablesAndCleanShutdown(@TempDir Path tmpDir)
            throws Exception {
        JSatTrak.initOrekitData();

        byte[] codeIonexGz = gzip(buildGlobalIonexBytes(26.0, -3.456));
        byte[] cddisIonexZ = unixCompressLzw(buildGlobalIonexBytes(31.5, -2.100));
        byte[] cddisRotiZ = unixCompressLzw(buildPolarRotiBytes());
        AtomicReference<String> cddisAuthHeader = new AtomicReference<>();

        HttpServer originServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        HttpServer trustedAuthServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            int trustedPort = trustedAuthServer.getAddress().getPort();

            trustedAuthServer.createContext("/earthdata/igrg3400.26i.Z", exchange -> {
                cddisAuthHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
                sendBytes(exchange, 200, "application/x-compress", cddisIonexZ);
            });
            trustedAuthServer.createContext("/earthdata/roti3400.26f.Z", exchange -> {
                sendBytes(exchange, 200, "application/x-compress", cddisRotiZ);
            });

            originServer.createContext("/glotec/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                if (path.endsWith("/glotec/")) {
                    sendJson(exchange, 200,
                            "[{\"url\":\"/glotec/frame0.geojson\",\"time_tag\":\"2026-12-06T12:00:00Z\"}]");
                } else if (path.endsWith("frame0.geojson")) {
                    sendJson(exchange, 200, sampleGlotecGeoJson("2026-12-06T12:00:00Z", 24.5, 4.8));
                } else {
                    exchange.sendResponseHeaders(404, -1);
                    exchange.close();
                }
            });

            originServer.createContext("/code/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                if (path.endsWith("/code/")) {
                    sendHtml(exchange,
                            "<a href=\"COD0OPSRAP_20263400000_01D_01H_GIM.INX.gz\">COD0OPSRAP</a>");
                } else if (path.endsWith("COD0OPSRAP_20263400000_01D_01H_GIM.INX.gz")) {
                    sendBytes(exchange, 200, "application/gzip", codeIonexGz);
                } else {
                    exchange.sendResponseHeaders(404, -1);
                    exchange.close();
                }
            });

            originServer.createContext("/cddis/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                if (path.endsWith("/cddis/")) {
                    sendHtml(exchange, """
                            <a href="2026/340/igrg3400.26i.Z">igrg3400.26i.Z</a>
                            <a href="2026/340/roti3400.26f.Z">roti3400.26f.Z</a>
                            """);
                } else if (path.endsWith("igrg3400.26i.Z")) {
                    exchange.getResponseHeaders().add("Location",
                            "http://localhost:" + trustedPort + "/earthdata/igrg3400.26i.Z");
                    exchange.sendResponseHeaders(302, -1);
                    exchange.close();
                } else if (path.endsWith("roti3400.26f.Z")) {
                    exchange.getResponseHeaders().add("Location",
                            "http://localhost:" + trustedPort + "/earthdata/roti3400.26f.Z");
                    exchange.sendResponseHeaders(302, -1);
                    exchange.close();
                } else {
                    exchange.sendResponseHeaders(404, -1);
                    exchange.close();
                }
            });

            originServer.createContext("/swpc/kp.json", exchange -> sendJson(exchange, 200,
                    "[[\"time_tag\",\"Kp\"],[\"2026-12-06 12:00:00\",\"5.33\"]]"));
            originServer.createContext("/swpc/dst.json", exchange -> sendJson(exchange, 200,
                    "[[\"time_tag\",\"dst\"],[\"2026-12-06 12:00:00\",\"-68\"]]"));
            originServer.createContext("/swpc/f107.json", exchange -> sendJson(exchange, 200,
                    "[[\"time_tag\",\"flux\"],[\"2026-12-06 12:00:00\",\"182.5\"]]"));

            originServer.start();
            trustedAuthServer.start();

            String base = "http://127.0.0.1:" + originServer.getAddress().getPort();

            AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness-settings.json"));
            AwarenessSettings settings = AwarenessSettings.createDefaults();
            settings.setAutoFetchOnStartup(false);
            settings.setGnssFeedEnabled(true);
            settings.setSources(List.of(
                    new DataSourceConfig(
                            "noaa-glotec-live", DataSourceConfig.FeedCategory.IONOSPHERE_TEC_REALTIME, "NOAA",
                            "NOAA SWPC GloTEC (Live + Anomaly)", base + "/glotec/", true, 1,
                            AuthMode.NONE, "", "", "", 30, false),
                    new DataSourceConfig(
                            "code-ionex-rapid", DataSourceConfig.FeedCategory.IONOSPHERE_IONEX_ARCHIVE, "CODE",
                            "CODE / AIUB IONEX (Rapid / Pred + DCBs)", base + "/code/", true, 1,
                            AuthMode.NONE, "", "", "", 360, false),
                    new DataSourceConfig(
                            "cddis-igs-ionex", DataSourceConfig.FeedCategory.IONOSPHERE_IONEX_ARCHIVE, "CDDIS",
                            "NASA CDDIS IONEX & IGS ROTI (Earthdata)", base + "/cddis/", true, 3,
                            AuthMode.BEARER_TOKEN, "", "earthdata-e2e-token", "", 360, false),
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

            List<GnssCatalogEntry> cat = List.of();
            GnssAwarenessService awareness = GnssAwarenessService.createForTest(
                    tmpDir, cat, List.of(), Map.of(), Map.of(), List.of(), FIXED_NOW);
            awareness.syncSettingsSilently(settings);

            GnssGeometryService geometry = new GnssGeometryService(awareness, store);
            geometry.setObserver(new GnssObserverPosition("Madrid", 40.4168, -3.7038, 650.0));
            GnssStationService stations = new GnssStationService(
                    awareness, geometry, store,
                    tmpDir.resolve("stations-cache.json"),
                    new GnssStationCatalogClient(),
                    List.of(),
                    Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC));

            IonosphereDiskCache diskCache = new IonosphereDiskCache(tmpDir.resolve("iono-cache"));
            IonosphereDataClient dataClient = new IonosphereDataClient(
                    HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build(),
                    Duration.ofSeconds(10),
                    diskCache,
                    "localhost"::equalsIgnoreCase);

            GnssIonosphereService service = new GnssIonosphereService(
                    geometry, stations, store, dataClient, diskCache,
                    Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC));

            try {
                // 1 & 2. Live sync succeeds -> verify provenance across GloTEC, SWPC, CODE DCBs, CDDIS Polar ROTI
                CountDownLatch liveSyncLatch = new CountDownLatch(1);
                CountDownLatch rotiLatch = new CountDownLatch(1);
                service.addListener(new IonosphereListener() {
                    @Override
                    public void onIonosphereDataChanged() {
                        if (service.getActiveDataset() != null
                                && service.getActiveSpaceWeather() != null
                                && !service.getActiveDcbs().isEmpty()
                                && service.getActivePolarRotiMap() != null) {
                            liveSyncLatch.countDown();
                        }
                        if (service.getActiveStationRoti() != null
                                && "TRO100NOR".equals(service.getActiveStationRoti().stationId())) {
                            rotiLatch.countDown();
                        }
                    }
                });

                service.refreshNowAsync();
                assertTrue(liveSyncLatch.await(10, TimeUnit.SECONDS), "Live ionosphere sync timed out");
                assertEquals("Bearer earthdata-e2e-token", cddisAuthHeader.get(),
                        "CDDIS Bearer redirect should preserve Authorization on trusted host");

                IonosphereProvenance liveProv = service.getCurrentProvenance();
                assertNotNull(liveProv);
                assertFalse(liveProv.trainingScenario());
                assertFalse(liveProv.cached());
                assertTrue(liveProv.mapSourceLabel().contains("NOAA") && liveProv.mapSourceLabel().contains("GloTEC"),
                        "Expected NOAA GloTEC map provenance, got: " + liveProv.mapSourceLabel());
                assertEquals("30-day median (NOAA GloTEC)", liveProv.anomalyBaselineLabel());
                assertTrue(liveProv.spaceWeatherSourceLabel().contains("Kp")
                        && liveProv.spaceWeatherSourceLabel().contains("Dst")
                        && liveProv.spaceWeatherSourceLabel().contains("F10.7"),
                        "Expected SWPC indices provenance, got: " + liveProv.spaceWeatherSourceLabel());
                assertTrue(liveProv.dcbSourceLabel().contains("CODE"),
                        "Expected CODE DCBs provenance, got: " + liveProv.dcbSourceLabel());
                assertEquals(-3.456, service.getActiveDcbs().get(0).biasNs(), 1e-3);
                assertTrue(liveProv.polarRotiSourceLabel().contains("CDDIS"),
                        "Expected CDDIS Polar ROTI provenance, got: " + liveProv.polarRotiSourceLabel());

                // 3. Switch to Live: IGS/CODE IONEX -> provenance updates to CODE + Diurnal zonal median and preserves DCBs
                service.setSelectedDatasetChoice(IonosphereDatasetChoice.LIVE_PUBLIC_IONEX);
                IonosphereProvenance codeProv = service.getCurrentProvenance();
                assertTrue(codeProv.mapSourceLabel().contains("CODE"),
                        "Expected CODE map provenance, got: " + codeProv.mapSourceLabel());
                assertEquals("Diurnal zonal median (IONEX)", codeProv.anomalyBaselineLabel());
                assertTrue(codeProv.dcbSourceLabel().contains("CODE"),
                        "Expected CODE DCBs preserved, got: " + codeProv.dcbSourceLabel());
                assertEquals(-3.456, service.getActiveDcbs().get(0).biasNs(), 1e-3);

                // 4. Feed synthetic dual-frequency storm RINEX through Layer 3 -> RinexRotiCalculator without clipping
                Path rnxFile = tmpDir.resolve("TRO100NOR.rnx");
                Files.writeString(rnxFile, buildStormDualFreqRinex("TRO100NOR"), StandardCharsets.UTF_8);
                stations.loadLocalObservationFilesAsync(List.of(rnxFile));
                assertTrue(rotiLatch.await(10, TimeUnit.SECONDS), "Timed out waiting for Layer 3 -> ROTI recompute");

                StationRotiAnalysis stationRoti = service.getActiveStationRoti();
                assertNotNull(stationRoti);
                assertEquals("TRO100NOR", stationRoti.stationId());
                assertEquals(RotiSeverity.SEVERE, stationRoti.severity());
                assertTrue(stationRoti.maxRotiTecuPerMin() >= 1.5,
                        "Storm scintillation must not be clipped; got maxRoti=" + stationRoti.maxRotiTecuPerMin());
                assertEquals(0, stationRoti.totalArcSplits(),
                        "Rapid storm scintillation must not falsely trip cycle-slip arc splitting");

                IonosphereProvenance rotiProv = service.getCurrentProvenance();
                assertTrue(rotiProv.stationRotiSourceLabel().contains("TRO100NOR"),
                        "Expected TRO100NOR in stationRotiSourceLabel, got: " + rotiProv.stationRotiSourceLabel());

                // 5. Switch to Training: G4 Storm -> every provenance field swaps to training & valid 2D / Polar / 3D renderables
                service.setSelectedDatasetChoice(IonosphereDatasetChoice.TRAINING_G4_STORM);
                service.setMapOverlayEnabled(true);
                service.setShowIpps(true);

                IonosphereProvenance stormProv = service.getCurrentProvenance();
                assertTrue(stormProv.trainingScenario());
                assertFalse(stormProv.cached());
                assertTrue(stormProv.mapSourceLabel().contains("TRAINING: G4 Storm"), stormProv.mapSourceLabel());
                assertTrue(stormProv.spaceWeatherSourceLabel().contains("TRAINING: G4 Storm"),
                        stormProv.spaceWeatherSourceLabel());
                assertTrue(stormProv.dcbSourceLabel().contains("TRAINING: G4 Storm"), stormProv.dcbSourceLabel());
                assertTrue(stormProv.stationRotiSourceLabel().contains("TRAINING: G4 Storm"),
                        stormProv.stationRotiSourceLabel());
                assertTrue(stormProv.polarRotiSourceLabel().contains("TRAINING: G4 Storm"),
                        stormProv.polarRotiSourceLabel());

                // 2D Equirectangular panel & renderer
                Time julian = new Time();
                julian.set(FIXED_NOW);
                Sun sun = new Sun(julian.getMJD());
                J2DEarthPanel panel2d = new J2DEarthPanel(new Hashtable<>(), new Hashtable<>(),
                        null, null, null, julian, sun, null);
                panel2d.setGnssIonosphereService(service);
                assertEquals(service, panel2d.getGnssIonosphereService());

                IonosphereHeatmap2DRenderer renderer2d = new IonosphereHeatmap2DRenderer();
                BufferedImage img2d = new BufferedImage(360, 180, BufferedImage.TYPE_INT_ARGB);
                Graphics2D g2d = img2d.createGraphics();
                int drawn2d = renderer2d.paintEquirectangularHeatmap(
                        g2d, service, true, FIXED_NOW, new Rectangle(0, 0, 360, 180), -180.0, 180.0, -90.0, 90.0);
                g2d.dispose();
                assertTrue(drawn2d > 0, "Expected 2D equirectangular heatmap render");

                // 2D Polar panel & renderer
                J2DPolarEarthPanel panelPolar = new J2DPolarEarthPanel(new Hashtable<>(), new Hashtable<>(),
                        null, null, null, julian, sun, null);
                panelPolar.setGnssIonosphereService(service);
                assertEquals(service, panelPolar.getGnssIonosphereService());

                BufferedImage imgPolar = new BufferedImage(240, 240, BufferedImage.TYPE_INT_ARGB);
                Graphics2D gPolar = imgPolar.createGraphics();
                int drawnPolar = renderer2d.paintPolarDiscHeatmap(
                        gPolar, service, true, FIXED_NOW, +1, 120, 120, 100, 120, 120, 90.0);
                gPolar.dispose();
                assertTrue(drawnPolar > 0, "Expected 2D polar disc heatmap render");

                // 3D IonosphereHeatmapLayer
                IonosphereHeatmapLayer layer3d = new IonosphereHeatmapLayer(service);
                layer3d.rebuildRenderables(service.getActiveEpochMillis());
                List<Renderable> renderables3d = new ArrayList<>();
                layer3d.getRenderables().forEach(renderables3d::add);
                assertTrue(renderables3d.stream().anyMatch(SurfaceImage.class::isInstance),
                        "Expected 3D SurfaceImage");
                assertTrue(renderables3d.stream().anyMatch(ScreenAnnotation.class::isInstance),
                        "Expected 3D provenance ScreenAnnotation");
                assertTrue(renderables3d.stream().anyMatch(PointPlacemark.class::isInstance),
                        "Expected 3D IPP PointPlacemark");
                assertTrue(renderables3d.stream().anyMatch(gov.nasa.worldwind.render.Path.class::isInstance),
                        "Expected 3D observer-to-IPP Path");
                ScreenAnnotation badge = renderables3d.stream()
                        .filter(ScreenAnnotation.class::isInstance)
                        .map(ScreenAnnotation.class::cast)
                        .findFirst()
                        .orElseThrow();
                assertTrue(badge.getText().contains("TRAINING: G4 Storm"));

                // Detach panels cleanly
                panel2d.setGnssIonosphereService(null);
                panelPolar.setGnssIonosphereService(null);
                layer3d.setIonosphereService(null);

                // 6. Verify JSatTrak lifecycle API & Layer 4 help docs
                assertNotNull(JSatTrak.class.getMethod("getGnssIonosphereService"));
                String helpHtml = JSatTrak.buildGnssHelpHtml();
                assertTrue(helpHtml.contains("Layer 4"), "Expected Layer 4 section in buildGnssHelpHtml()");
                assertTrue(helpHtml.contains("TEC") && helpHtml.contains("ROTI"),
                        "Expected TEC and ROTI docs in buildGnssHelpHtml()");
                assertTrue(helpHtml.contains("CDDIS") && helpHtml.contains("Training"),
                        "Expected CDDIS and Training docs in buildGnssHelpHtml()");
            } finally {
                // 7. Clean shutdown leaves zero dangling ionosphere/GNSS non-daemon threads
                service.shutdown();
                stations.shutdown();
                geometry.shutdown();
                awareness.shutdown();
                assertTrue(service.isShutdown());

                assertNoDanglingServiceThreads();
            }
        } finally {
            originServer.stop(0);
            trustedAuthServer.stop(0);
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
                if (t.getName() != null && t.getName().startsWith("gnss-ionosphere-")) {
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
                    || (t.getName() != null && t.getName().startsWith("gnss-ionosphere-"))) {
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
                || name.startsWith("ionosphere-")
                || name.startsWith("glotec-")
                || name.startsWith("LiveAwareness-");
    }

    private static String sampleGlotecGeoJson(String isoTime, double baseTec, double baseAnomaly) {
        StringBuilder features = new StringBuilder();
        double[] lats = {-60.0, 0.0, 60.0};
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
                                + "\"properties\":{\"tec\":%.2f,\"anomaly\":%.2f,\"quality_flag\":1,\"time\":\"%s\"}}",
                        lon, lat, baseTec, baseAnomaly, isoTime));
            }
        }
        return "{\"type\":\"FeatureCollection\",\"features\":[" + features + "]}";
    }

    private static byte[] buildGlobalIonexBytes(double eqTecu, double g01BiasNs) {
        StringBuilder sb = new StringBuilder();
        sb.append(hdr("     1.0            IONOSPHERE MAPS     GNSS", "IONEX VERSION / TYPE"));
        sb.append(hdr("  2026    12     6    12     0     0", "EPOCH OF FIRST MAP"));
        sb.append(hdr("  2026    12     6    12     0     0", "EPOCH OF LAST MAP"));
        sb.append(hdr("     1", "# OF MAPS IN FILE"));
        sb.append(hdr("  6371.0", "BASE RADIUS"));
        sb.append(hdr("   450.0 450.0   0.0", "HGT1 / HGT2 / DHGT"));
        sb.append(hdr("    87.5 -87.5 -87.5", "LAT1 / LAT2 / DLAT"));
        sb.append(hdr("  -180.0 180.0 180.0", "LON1 / LON2 / DLON"));
        sb.append(hdr("    -1", "EXPONENT"));
        sb.append(hdr("DIFFERENTIAL CODE BIASES", "START OF AUX DATA"));
        sb.append(hdr(String.format(Locale.US, "   G01               %9.3f %9.3f", g01BiasNs, 0.120), "PRN / BIAS / RMS"));
        sb.append(hdr("DIFFERENTIAL CODE BIASES", "END OF AUX DATA"));
        sb.append(hdr("", "END OF HEADER"));
        sb.append(hdr("     1", "START OF TEC MAP"));
        sb.append(hdr("  2026    12     6    12     0     0", "EPOCH OF CURRENT MAP"));
        for (double lat : new double[]{87.5, 0.0, -87.5}) {
            sb.append(hdr(String.format(Locale.US, "  %6.1f%6.1f%6.1f%6.1f%6.1f",
                    lat, -180.0, 180.0, 180.0, 450.0), "LAT/LON1/LON2/DLON/H"));
            int scaled = (int) Math.round((lat == 0.0 ? eqTecu : eqTecu * 0.4) * 10.0);
            sb.append(String.format(Locale.US, "%5d%5d%5d%n", scaled, scaled + 10, scaled));
        }
        sb.append(hdr("     1", "END OF TEC MAP"));
        sb.append(hdr("", "END OF FILE"));
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] buildPolarRotiBytes() {
        StringBuilder sb = new StringBuilder();
        sb.append(hdr("     1.0            ROTI MAPS           GPS", "IONEX VERSION / TYPE"));
        sb.append(hdr("  2026    12     6    12     0     0", "EPOCH OF FIRST MAP"));
        sb.append(hdr("    60.0  70.0   5.0", "MLAT1 / MLAT2 / DMLAT"));
        sb.append(hdr("     0.0  24.0  12.0", "MLT1 / MLT2 / DMLT"));
        sb.append(hdr("    -2", "EXPONENT"));
        sb.append(hdr("", "END OF HEADER"));
        sb.append(hdr("     1", "START OF ROTI MAP"));
        sb.append(hdr("  2026    12     6    12     0     0", "EPOCH OF CURRENT MAP"));
        for (double mlat : new double[]{60.0, 65.0, 70.0}) {
            sb.append(hdr(String.format(Locale.US, "  %5.1f%6.1f%6.1f%6.1f",
                    mlat, 0.0, 24.0, 12.0), "MLAT/MLT1/MLT2/DMLT"));
            int v = (mlat == 65.0) ? 145 : 15;
            sb.append(String.format(Locale.US, "%5d%5d%5d%n", v, v, v));
        }
        sb.append(hdr("     1", "END OF ROTI MAP"));
        sb.append(hdr("", "END OF FILE"));
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String buildStormDualFreqRinex(String marker) {
        StringBuilder sb = new StringBuilder();
        sb.append(rnxHdr("     3.04           OBSERVATION DATA    M", "RINEX VERSION / TYPE"));
        sb.append(rnxHdr("TEST                TEST                20261206 120000 UTC", "PGM / RUN BY / DATE"));
        sb.append(rnxHdr(marker, "MARKER NAME"));
        sb.append(rnxHdr("001", "MARKER NUMBER"));
        sb.append(rnxHdr("GEODETIC", "MARKER TYPE"));
        sb.append(rnxHdr("TESTOBS             TESTAGENCY", "OBSERVER / AGENCY"));
        sb.append(rnxHdr("001                 SEPT POLARX5        5.5.0", "REC # / TYPE / VERS"));
        sb.append(rnxHdr("002                 AOAD/M_T            NONE", "ANT # / TYPE"));
        sb.append(rnxHdr(String.format(Locale.US, "%14.4f%14.4f%14.4f", 2102928.0, 721619.0, 5958196.0),
                "APPROX POSITION XYZ"));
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

        // 30 epochs (15 min) with +-1.5 TECU rapid oscillation per 30 s step -> SEVERE ROTI without MW/GF false trip
        for (int i = 0; i < 30; i++) {
            int totalSec = i * 30;
            int min = totalSec / 60;
            int sec = totalSec % 60;
            sb.append(String.format(Locale.US, "> 2026 12 06 12 %02d %2d.0000000  0  1\n", min, sec));
            double stec = 30.0 + ((i % 2 == 0) ? 0.0 : 1.5);
            double iono1 = (40.308e16 / (f1 * f1)) * stec;
            double iono2 = (40.308e16 / (f2 * f2)) * stec;
            double rho = 21_500_000.0 + i * 120.0;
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

    private static String hdr(String content, String label) {
        return String.format(Locale.US, "%-60s%s%n", content, label);
    }

    private static String rnxHdr(String content, String label) {
        return String.format(Locale.US, "%-60s%s\n", content, label);
    }

    private static void sendHtml(HttpExchange exchange, String html) throws IOException {
        sendBytes(exchange, 200, "text/html; charset=utf-8", html.getBytes(StandardCharsets.UTF_8));
    }

    private static void sendJson(HttpExchange exchange, int status, String json) throws IOException {
        sendBytes(exchange, status, "application/json", json.getBytes(StandardCharsets.UTF_8));
    }

    private static void sendBytes(HttpExchange exchange, int status, String contentType, byte[] data)
            throws IOException {
        exchange.getResponseHeaders().add("Content-Type", contentType);
        exchange.sendResponseHeaders(status, data.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(data);
        }
        exchange.close();
    }

    private static byte[] gzip(byte[] raw) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
            gz.write(raw);
        }
        return out.toByteArray();
    }

    private static byte[] unixCompressLzw(byte[] input) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0x1F);
        out.write(0x9D);
        int maxBits = 12;
        out.write(0x80 | maxBits);

        int bitBuf = 0;
        int bitCount = 0;
        int curBits = 9;
        int nextCode = 257;
        int maxTableSize = 1 << maxBits;

        Map<String, Integer> dict = new HashMap<>();
        for (int i = 0; i < 256; i++) {
            dict.put(String.valueOf((char) i), i);
        }
        if (input.length == 0) {
            return out.toByteArray();
        }

        String current = String.valueOf((char) (input[0] & 0xFF));
        for (int i = 1; i < input.length; i++) {
            char ch = (char) (input[i] & 0xFF);
            String candidate = current + ch;
            if (dict.containsKey(candidate)) {
                current = candidate;
            } else {
                int code = dict.get(current);
                bitBuf |= (code << bitCount);
                bitCount += curBits;
                while (bitCount >= 8) {
                    out.write(bitBuf & 0xFF);
                    bitBuf >>>= 8;
                    bitCount -= 8;
                }
                if (nextCode < maxTableSize) {
                    dict.put(candidate, nextCode++);
                    if (nextCode > (1 << curBits) && curBits < maxBits) {
                        curBits++;
                    }
                }
                current = String.valueOf(ch);
            }
        }
        int lastCode = dict.get(current);
        bitBuf |= (lastCode << bitCount);
        bitCount += curBits;
        while (bitCount > 0) {
            out.write(bitBuf & 0xFF);
            bitBuf >>>= 8;
            bitCount -= 8;
        }
        return out.toByteArray();
    }

    @Test
    void savingLiveDataSourcesRefreshesIonosphereEvenWhenMapOverlayUncheckedAndRespectsGnssFeedEnabled(
            @TempDir Path tmpDir) throws Exception {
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
        GnssStationService stations = new GnssStationService(
                gnssSvc, geometry, store, tmpDir.resolve("stations.json"),
                new GnssStationCatalogClient(), List.of(),
                Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC));
        IonosphereDiskCache diskCache = new IonosphereDiskCache(tmpDir.resolve("iono-cache"));

        AtomicInteger refreshCalls = new AtomicInteger();
        GnssIonosphereService ionoSvc = new GnssIonosphereService(
                geometry, stations, store, null, diskCache) {
            @Override
            public void refreshNowAsync() {
                AwarenessSettings s = store.load();
                if (s.isGnssFeedEnabled()) {
                    refreshCalls.incrementAndGet();
                }
            }
        };
        try {
            assertFalse(ionoSvc.isMapOverlayEnabled(), "Show on maps defaults to false");
            assertFalse(ionoSvc.isActivated());
            JSatTrak.handleLiveDataSourcesSaved(liveSvc, ionoSvc);
            assertTrue(ionoSvc.isActivated(),
                    "Saving Live Data Sources with gnssFeedEnabled=true must activate ionosphere service");
            assertEquals(1, refreshCalls.get(),
                    "Saving Live Data Sources must refresh ionosphere even when Show on maps is unchecked");

            // Now disable gnssFeedEnabled and verify refresh is skipped
            settings.setGnssFeedEnabled(false);
            store.save(settings);
            liveSvc.updateSettings(settings);
            JSatTrak.handleLiveDataSourcesSaved(liveSvc, ionoSvc);
            assertEquals(1, refreshCalls.get(),
                    "Disabled gnssFeedEnabled must not trigger ionosphere refresh");
        } finally {
            ionoSvc.shutdown();
            stations.shutdown();
            geometry.shutdown();
            gnssSvc.shutdown();
            liveSvc.shutdown();
        }
    }
}
