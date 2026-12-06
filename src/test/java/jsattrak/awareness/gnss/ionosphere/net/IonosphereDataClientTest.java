package jsattrak.awareness.gnss.ionosphere.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPOutputStream;
import jsattrak.awareness.config.AuthMode;
import jsattrak.awareness.config.DataSourceConfig;
import jsattrak.awareness.net.ConnectionTestResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IonosphereDataClientTest {

    private static final long FIXED_NOW = Instant.parse("2026-12-06T12:00:00Z").toEpochMilli();

    @Test
    void publicCodeToBkgFailoverPopulatesPublicIonexWithBkgProvenance(@TempDir Path cacheDir) throws Exception {
        byte[] bkgIonexZ = unixCompressLzw(buildMinimalIonexBytes(24.0));

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/code/", exchange -> {
                exchange.sendResponseHeaders(500, -1);
                exchange.close();
            });
            server.createContext("/bkg/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                if (path.endsWith("/bkg/")) {
                    sendHtml(exchange, """
                            <html><body>
                            <a href="igrg3400.26i.Z">igrg3400.26i.Z</a>
                            </body></html>
                            """);
                } else if (path.endsWith("igrg3400.26i.Z")) {
                    sendBytes(exchange, 200, "application/x-compress", bkgIonexZ);
                } else {
                    exchange.sendResponseHeaders(404, -1);
                    exchange.close();
                }
            });
            server.start();
            String base = "http://127.0.0.1:" + server.getAddress().getPort();

            DataSourceConfig code = new DataSourceConfig(
                    "code", DataSourceConfig.FeedCategory.IONOSPHERE_IONEX_ARCHIVE, "CODE",
                    "CODE Rapid/Pred IONEX", base + "/code/", true, 1,
                    AuthMode.NONE, "", "", "", 360, false);
            DataSourceConfig bkg = new DataSourceConfig(
                    "bkg", DataSourceConfig.FeedCategory.IONOSPHERE_IONEX_ARCHIVE, "BKG",
                    "BKG IGS IONEX", base + "/bkg/", true, 2,
                    AuthMode.NONE, "", "", "", 360, false);

            IonosphereDiskCache cache = new IonosphereDiskCache(cacheDir);
            IonosphereDataClient client = new IonosphereDataClient(
                    HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build(),
                    Duration.ofSeconds(10),
                    cache,
                    host -> false);

            IonosphereDataClient.LiveSyncResult result = client.fetchAllEnabled(List.of(code, bkg), FIXED_NOW);
            assertTrue(result.anySucceeded());
            assertNotNull(result.publicIonexDataset());
            assertTrue(result.publicIonexDataset().getSourceName().contains("BKG"),
                    "Expected BKG in sourceName, got: " + result.publicIonexDataset().getSourceName());
            assertTrue(result.publicIonexDataset().getResolvedUri().endsWith("/bkg/igrg3400.26i.Z"));
            assertEquals(24.0, result.publicIonexDataset().getEpochs().get(0).interpolateVtec(0.0, 0.0), 0.2);
            assertNull(result.cddisIonexDataset());
            assertNull(result.cddisRotiMap());
            assertTrue(cache.getBytes(IonosphereDiskCache.KEY_PUBLIC_IONEX).isPresent());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void parallelCddisFetchPopulatesBothPublicIonexAndCddisIonexAndRoti(@TempDir Path cacheDir) throws Exception {
        byte[] codeGz = gzip(buildMinimalIonexBytes(20.0));
        byte[] cddisIonexZ = unixCompressLzw(buildMinimalIonexBytes(32.0));
        byte[] cddisRotiZ = unixCompressLzw(buildMinimalRotiBytes());
        AtomicReference<String> cddisAuthHeader = new AtomicReference<>();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/code/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                if (path.endsWith("/code/")) {
                    sendHtml(exchange, "<a href=\"COD0OPSRAP_20263400000_01D_01H_GIM.INX.gz\">COD0OPSRAP</a>");
                } else if (path.endsWith("COD0OPSRAP_20263400000_01D_01H_GIM.INX.gz")) {
                    sendBytes(exchange, 200, "application/gzip", codeGz);
                } else {
                    exchange.sendResponseHeaders(404, -1);
                    exchange.close();
                }
            });
            server.createContext("/cddis/", exchange -> {
                cddisAuthHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
                String path = exchange.getRequestURI().getPath();
                if (path.endsWith("/cddis/")) {
                    sendHtml(exchange, """
                            <html><body>
                            <a href="2026/340/igrg3400.26i.Z">igrg3400.26i.Z</a>
                            <a href="2026/340/roti3400.26f.Z">roti3400.26f.Z</a>
                            </body></html>
                            """);
                } else if (path.endsWith("igrg3400.26i.Z")) {
                    sendBytes(exchange, 200, "application/x-compress", cddisIonexZ);
                } else if (path.endsWith("roti3400.26f.Z")) {
                    sendBytes(exchange, 200, "application/x-compress", cddisRotiZ);
                } else {
                    exchange.sendResponseHeaders(404, -1);
                    exchange.close();
                }
            });
            server.start();
            String base = "http://127.0.0.1:" + server.getAddress().getPort();

            DataSourceConfig code = new DataSourceConfig(
                    "code", DataSourceConfig.FeedCategory.IONOSPHERE_IONEX_ARCHIVE, "CODE",
                    "CODE Rapid/Pred IONEX", base + "/code/", true, 1,
                    AuthMode.NONE, "", "", "", 360, false);
            DataSourceConfig cddis = new DataSourceConfig(
                    "cddis", DataSourceConfig.FeedCategory.IONOSPHERE_IONEX_ARCHIVE, "CDDIS",
                    "CDDIS IGS IONEX", base + "/cddis/", true, 3,
                    AuthMode.BEARER_TOKEN, "", "secret-earthdata-jwt", "", 360, false);

            IonosphereDiskCache cache = new IonosphereDiskCache(cacheDir);
            IonosphereDataClient client = new IonosphereDataClient(
                    HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build(),
                    Duration.ofSeconds(10),
                    cache,
                    host -> false);

            IonosphereDataClient.LiveSyncResult result = client.fetchAllEnabled(List.of(code, cddis), FIXED_NOW);
            assertTrue(result.anySucceeded());
            assertNotNull(result.publicIonexDataset(), "Public CODE IONEX must be populated");
            assertNotNull(result.cddisIonexDataset(), "Parallel CDDIS IONEX must be populated");
            assertNotNull(result.cddisRotiMap(), "Parallel CDDIS ROTI must be populated");
            assertEquals("Bearer secret-earthdata-jwt", cddisAuthHeader.get());
            assertTrue(result.publicIonexDataset().getSourceName().contains("CODE"));
            assertTrue(result.cddisIonexDataset().getSourceName().contains("CDDIS"));
            assertTrue(result.cddisRotiMap().getSourceName().contains("CDDIS"));
            assertTrue(result.cddisRotiMap().getMaxRoti() > 1.0);
            assertTrue(cache.getBytes(IonosphereDiskCache.KEY_PUBLIC_IONEX).isPresent());
            assertTrue(cache.getBytes(IonosphereDiskCache.KEY_CDDIS_IONEX).isPresent());
            assertTrue(cache.getBytes(IonosphereDiskCache.KEY_CDDIS_ROTI).isPresent());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void cddisRedirectScopesBearerTokenAnd401WarnsWithoutFailingPublicSync(@TempDir Path cacheDir) throws Exception {
        byte[] cddisIonexZ = unixCompressLzw(buildMinimalIonexBytes(29.0));
        byte[] cddisRotiZ = unixCompressLzw(buildMinimalRotiBytes());
        byte[] codeGz = gzip(buildMinimalIonexBytes(21.0));

        AtomicReference<String> allowedHostAuth = new AtomicReference<>();
        AtomicReference<String> untrustedHostAuth = new AtomicReference<>("UNSET");

        HttpServer originServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        HttpServer trustedAuthServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        HttpServer untrustedServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            int trustedPort = trustedAuthServer.getAddress().getPort();
            int untrustedPort = untrustedServer.getAddress().getPort();

            // 1) Allowed NASA/auth redirect host (localhost:trustedPort) preserves Bearer token
            trustedAuthServer.createContext("/earthdata/igrg3400.26i.Z", exchange -> {
                allowedHostAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
                sendBytes(exchange, 200, "application/x-compress", cddisIonexZ);
            });
            // 2) Untrusted third-party host (127.0.0.1:untrustedPort) must NOT receive Bearer token
            untrustedServer.createContext("/mirror/roti3400.26f.Z", exchange -> {
                untrustedHostAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
                sendBytes(exchange, 200, "application/x-compress", cddisRotiZ);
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
                            "http://127.0.0.1:" + untrustedPort + "/mirror/roti3400.26f.Z");
                    exchange.sendResponseHeaders(302, -1);
                    exchange.close();
                } else {
                    exchange.sendResponseHeaders(404, -1);
                    exchange.close();
                }
            });

            originServer.createContext("/cddis-401/", exchange -> {
                exchange.sendResponseHeaders(401, -1);
                exchange.close();
            });
            originServer.createContext("/cddis-403/", exchange -> {
                exchange.sendResponseHeaders(403, -1);
                exchange.close();
            });
            originServer.createContext("/code/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                if (path.endsWith("/code/")) {
                    sendHtml(exchange, "<a href=\"CODG3400.26I.gz\">CODG</a>");
                } else if (path.endsWith("CODG3400.26I.gz")) {
                    sendBytes(exchange, 200, "application/gzip", codeGz);
                } else {
                    exchange.sendResponseHeaders(404, -1);
                    exchange.close();
                }
            });
            originServer.createContext("/glotec/", exchange -> {
                sendJson(exchange, 200, sampleGloTecFrame("2026-12-06T12:00:00Z", 22.0));
            });

            originServer.start();
            trustedAuthServer.start();
            untrustedServer.start();

            String originBase = "http://127.0.0.1:" + originServer.getAddress().getPort();
            IonosphereDataClient client = new IonosphereDataClient(
                    HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build(),
                    Duration.ofSeconds(10),
                    new IonosphereDiskCache(cacheDir),
                    "localhost"::equalsIgnoreCase);

            DataSourceConfig cddisRedirect = new DataSourceConfig(
                    "cddis", DataSourceConfig.FeedCategory.IONOSPHERE_IONEX_ARCHIVE, "CDDIS",
                    "CDDIS IGS IONEX", originBase + "/cddis/", true, 3,
                    AuthMode.BEARER_TOKEN, "", "my-token-123", "", 360, false);

            IonosphereDataClient.LiveSyncResult redirectRes = client.fetchAllEnabled(List.of(cddisRedirect), FIXED_NOW);
            assertNotNull(redirectRes.cddisIonexDataset());
            assertNotNull(redirectRes.cddisRotiMap());
            assertEquals("Bearer my-token-123", allowedHostAuth.get(),
                    "Allowed auth redirect host must preserve Bearer token");
            assertNull(untrustedHostAuth.get(),
                    "Untrusted third-party redirect host must strip Authorization header");

            // Now verify HTTP 401 on CDDIS warns cleanly without failing public GloTEC + CODE sync
            DataSourceConfig glotec = new DataSourceConfig(
                    "glotec", DataSourceConfig.FeedCategory.IONOSPHERE_TEC_REALTIME, "NOAA",
                    "NOAA GloTEC", originBase + "/glotec/", true, 1,
                    AuthMode.NONE, "", "", "", 30, false);
            DataSourceConfig code = new DataSourceConfig(
                    "code", DataSourceConfig.FeedCategory.IONOSPHERE_IONEX_ARCHIVE, "CODE",
                    "CODE Rapid IONEX", originBase + "/code/", true, 1,
                    AuthMode.NONE, "", "", "", 360, false);
            DataSourceConfig cddis401 = new DataSourceConfig(
                    "cddis401", DataSourceConfig.FeedCategory.IONOSPHERE_IONEX_ARCHIVE, "CDDIS",
                    "CDDIS IGS IONEX", originBase + "/cddis-401/", true, 3,
                    AuthMode.BEARER_TOKEN, "", "bad-token", "", 360, false);

            IonosphereDataClient.LiveSyncResult partialRes = client.fetchAllEnabled(
                    List.of(glotec, code, cddis401), FIXED_NOW);
            assertTrue(partialRes.anySucceeded());
            assertNotNull(partialRes.glotecDataset());
            assertNotNull(partialRes.publicIonexDataset());
            assertNull(partialRes.cddisIonexDataset());
            assertTrue(partialRes.warnings().stream().anyMatch(
                    w -> w.contains("CDDIS requires a NASA Earthdata Bearer Token — configure in Sources")),
                    "Expected CDDIS 401 warning, got: " + partialRes.warnings());

            ConnectionTestResult test401 = client.testConnection(cddis401);
            assertFalse(test401.success());
            assertEquals(401, test401.httpStatus());
            assertTrue(test401.message().contains("CDDIS requires a NASA Earthdata Bearer Token"));

            DataSourceConfig cddis403 = new DataSourceConfig(
                    "cddis403", DataSourceConfig.FeedCategory.IONOSPHERE_IONEX_ARCHIVE, "CDDIS",
                    "CDDIS IGS IONEX", originBase + "/cddis-403/", true, 3,
                    AuthMode.BEARER_TOKEN, "", "expired-token", "", 360, false);
            IonosphereDataClient.LiveSyncResult partial403 = client.fetchAllEnabled(
                    List.of(code, cddis403), FIXED_NOW);
            assertTrue(partial403.anySucceeded());
            assertNotNull(partial403.publicIonexDataset());
            assertNull(partial403.cddisIonexDataset());
            assertTrue(partial403.warnings().stream().anyMatch(
                    w -> w.contains("CDDIS requires a NASA Earthdata Bearer Token — configure in Sources")));
        } finally {
            originServer.stop(0);
            trustedAuthServer.stop(0);
            untrustedServer.stop(0);
        }
    }

    @Test
    void glotecCaps40TimestampsToAtMost24FramesSubsampledAcross24HoursAndFetchesSpaceWeather(@TempDir Path cacheDir)
            throws Exception {
        AtomicInteger frameDownloads = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/glotec/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                if (path.endsWith("/glotec/")) {
                    StringBuilder indexJson = new StringBuilder("[");
                    Instant start = Instant.parse("2026-12-05T12:00:00Z");
                    for (int i = 0; i < 40; i++) {
                        // 40 frames spaced every 36 minutes across the last 24h
                        Instant ts = start.plusSeconds(i * 36L * 60L);
                        if (i > 0) {
                            indexJson.append(',');
                        }
                        indexJson.append(String.format(Locale.US,
                                "{\"url\":\"/glotec/frames/f%02d.geojson\",\"time_tag\":\"%s\"}",
                                i, ts.toString()));
                    }
                    indexJson.append(']');
                    sendJson(exchange, 200, indexJson.toString());
                } else if (path.startsWith("/glotec/frames/f") && path.endsWith(".geojson")) {
                    frameDownloads.incrementAndGet();
                    int idx = Integer.parseInt(path.replaceAll(".*f(\\d+)\\.geojson$", "$1"));
                    Instant ts = Instant.parse("2026-12-05T12:00:00Z").plusSeconds(idx * 36L * 60L);
                    sendJson(exchange, 200, sampleGloTecFrame(ts.toString(), 20.0 + idx * 0.25));
                } else {
                    exchange.sendResponseHeaders(404, -1);
                    exchange.close();
                }
            });

            server.createContext("/swpc/kp.json", exchange -> sendJson(exchange, 200, """
                    [["time_tag","Kp"],["2026-12-06 09:00:00.000","5.33"]]
                    """));
            server.createContext("/swpc/dst.json", exchange -> sendJson(exchange, 200, """
                    [["time_tag","dst"],["2026-12-06 11:00:00.000","-68"]]
                    """));
            server.createContext("/swpc/f107.json", exchange -> sendJson(exchange, 200, """
                    [["time_tag","flux"],["2026-12-06 11:00:00.000","182.5"]]
                    """));
            server.start();
            String base = "http://127.0.0.1:" + server.getAddress().getPort();

            DataSourceConfig glotec = new DataSourceConfig(
                    "glotec", DataSourceConfig.FeedCategory.IONOSPHERE_TEC_REALTIME, "NOAA",
                    "NOAA GloTEC", base + "/glotec/", true, 1, AuthMode.NONE, "", "", "", 30, false);
            DataSourceConfig kp = new DataSourceConfig(
                    "kp", DataSourceConfig.FeedCategory.SPACE_WEATHER_INDICES, "KP",
                    "NOAA SWPC Kp", base + "/swpc/kp.json", true, 1, AuthMode.NONE, "", "", "", 30, false);
            DataSourceConfig dst = new DataSourceConfig(
                    "dst", DataSourceConfig.FeedCategory.SPACE_WEATHER_INDICES, "DST",
                    "Kyoto Dst (SWPC)", base + "/swpc/dst.json", true, 2, AuthMode.NONE, "", "", "", 30, false);
            DataSourceConfig f107 = new DataSourceConfig(
                    "f107", DataSourceConfig.FeedCategory.SPACE_WEATHER_INDICES, "F107",
                    "NOAA SWPC F10.7", base + "/swpc/f107.json", true, 3, AuthMode.NONE, "", "", "", 30, false);

            IonosphereDiskCache cache = new IonosphereDiskCache(cacheDir);
            IonosphereDataClient client = new IonosphereDataClient(
                    HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build(),
                    Duration.ofSeconds(10),
                    cache,
                    host -> false);

            IonosphereDataClient.LiveSyncResult result = client.fetchAllEnabled(
                    List.of(glotec, kp, dst, f107), FIXED_NOW);
            assertTrue(result.anySucceeded());
            assertNotNull(result.glotecDataset());
            assertTrue(frameDownloads.get() <= 24,
                    "Expected at most 24 downloaded GloTEC frames, got " + frameDownloads.get());
            assertEquals(24, result.glotecDataset().getEpochCount());
            assertEquals(Instant.parse("2026-12-05T12:00:00Z").toEpochMilli(),
                    result.glotecDataset().getFirstEpochMillis());
            assertEquals(Instant.parse("2026-12-05T12:00:00Z").plusSeconds(39 * 36L * 60L).toEpochMilli(),
                    result.glotecDataset().getLastEpochMillis());

            assertNotNull(result.spaceWeather());
            assertEquals(5.33, result.spaceWeather().latestKp(), 1e-4);
            assertEquals(-68.0, result.spaceWeather().latestDstNt(), 1e-4);
            assertEquals(182.5, result.spaceWeather().latestF107Sfu(), 1e-4);
            assertEquals("NOAA SWPC Kp", result.spaceWeather().kpSourceLabel());
            assertEquals("Kyoto Dst (SWPC)", result.spaceWeather().dstSourceLabel());
            assertEquals("NOAA SWPC F10.7", result.spaceWeather().f107SourceLabel());

            ConnectionTestResult swTest = client.testConnection(kp);
            assertTrue(swTest.success());
            assertEquals(1, swTest.parsedCount());

            ConnectionTestResult glotecTest = client.testConnection(glotec);
            assertTrue(glotecTest.success());
            assertTrue(glotecTest.parsedCount() >= 1);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void glotecHtmlDirectoryWithGeojson2dUrtJsonExpandsIndexInsteadOfParsingIndexAsGeoJson(@TempDir Path cacheDir)
            throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/glotec/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                if (path.endsWith("/glotec/")) {
                    sendHtml(exchange, """
                            <html><body>
                            <a href="geojson_2d_urt.json">geojson_2d_urt.json</a>
                            <a href="glotec_20261206T100000Z.geojson">glotec_20261206T100000Z.geojson</a>
                            <a href="glotec_20261206T110000Z.geojson">glotec_20261206T110000Z.geojson</a>
                            </body></html>
                            """);
                } else if (path.endsWith("/glotec/geojson_2d_urt.json")) {
                    sendJson(exchange, 200, """
                            [
                              {"url":"/glotec/frames/urt_1100.geojson","time_tag":"2026-12-06T11:00:00Z"},
                              {"url":"/glotec/frames/urt_1200.geojson","time_tag":"2026-12-06T12:00:00Z"}
                            ]
                            """);
                } else if (path.endsWith("/glotec/frames/urt_1100.geojson")) {
                    sendJson(exchange, 200, sampleGloTecFrame("2026-12-06T11:00:00Z", 21.0));
                } else if (path.endsWith("/glotec/frames/urt_1200.geojson")) {
                    sendJson(exchange, 200, sampleGloTecFrame("2026-12-06T12:00:00Z", 26.5));
                } else if (path.endsWith("glotec_20261206T100000Z.geojson")) {
                    sendJson(exchange, 200, sampleGloTecFrame("2026-12-06T10:00:00Z", 18.0));
                } else if (path.endsWith("glotec_20261206T110000Z.geojson")) {
                    sendJson(exchange, 200, sampleGloTecFrame("2026-12-06T11:00:00Z", 21.0));
                } else {
                    exchange.sendResponseHeaders(404, -1);
                    exchange.close();
                }
            });
            server.start();
            String base = "http://127.0.0.1:" + server.getAddress().getPort();

            DataSourceConfig glotec = new DataSourceConfig(
                    "glotec", DataSourceConfig.FeedCategory.IONOSPHERE_TEC_REALTIME, "NOAA",
                    "NOAA GloTEC", base + "/glotec/", true, 1, AuthMode.NONE, "", "", "", 30, false);
            IonosphereDataClient client = new IonosphereDataClient(
                    HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build(),
                    Duration.ofSeconds(10),
                    new IonosphereDiskCache(cacheDir),
                    host -> false);

            IonosphereDataClient.LiveSyncResult result = client.fetchAllEnabled(List.of(glotec), FIXED_NOW);
            assertTrue(result.anySucceeded(), "Expected GloTEC sync to succeed, warnings=" + result.warnings());
            assertNotNull(result.glotecDataset());
            assertEquals(2, result.glotecDataset().getEpochCount());
            assertEquals(Instant.parse("2026-12-06T12:00:00Z").toEpochMilli(),
                    result.glotecDataset().getLastEpochMillis());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void multiHopRedirectBounceDoesNotReattachBearerTokenAfterUntrustedHop(@TempDir Path cacheDir) throws Exception {
        byte[] cddisIonexZ = unixCompressLzw(buildMinimalIonexBytes(27.0));
        AtomicReference<String> untrustedHopAuth = new AtomicReference<>("UNSET");
        AtomicReference<String> finalTrustedHopAuth = new AtomicReference<>("UNSET");

        HttpServer originServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        HttpServer untrustedServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        HttpServer trustedAuthServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            int untrustedPort = untrustedServer.getAddress().getPort();
            int trustedPort = trustedAuthServer.getAddress().getPort();

            originServer.createContext("/cddis/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                if (path.endsWith("/cddis/")) {
                    sendHtml(exchange, "<a href=\"2026/340/igrg3400.26i.Z\">igrg3400.26i.Z</a>");
                } else if (path.endsWith("igrg3400.26i.Z")) {
                    exchange.getResponseHeaders().add("Location",
                            "http://127.0.0.1:" + untrustedPort + "/bounce");
                    exchange.sendResponseHeaders(302, -1);
                    exchange.close();
                } else {
                    exchange.sendResponseHeaders(404, -1);
                    exchange.close();
                }
            });

            untrustedServer.createContext("/bounce", exchange -> {
                untrustedHopAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
                exchange.getResponseHeaders().add("Location",
                        "http://localhost:" + trustedPort + "/earthdata/igrg3400.26i.Z");
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
            });

            trustedAuthServer.createContext("/earthdata/igrg3400.26i.Z", exchange -> {
                finalTrustedHopAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
                sendBytes(exchange, 200, "application/x-compress", cddisIonexZ);
            });

            originServer.start();
            untrustedServer.start();
            trustedAuthServer.start();

            String originBase = "http://127.0.0.1:" + originServer.getAddress().getPort();
            IonosphereDataClient client = new IonosphereDataClient(
                    HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build(),
                    Duration.ofSeconds(10),
                    new IonosphereDiskCache(cacheDir),
                    "localhost"::equalsIgnoreCase);

            DataSourceConfig cddis = new DataSourceConfig(
                    "cddis", DataSourceConfig.FeedCategory.IONOSPHERE_IONEX_ARCHIVE, "CDDIS",
                    "CDDIS IGS IONEX", originBase + "/cddis/", true, 3,
                    AuthMode.BEARER_TOKEN, "", "secret-bounce-token", "", 360, false);

            IonosphereDataClient.LiveSyncResult result = client.fetchAllEnabled(List.of(cddis), FIXED_NOW);
            assertNotNull(result.cddisIonexDataset());
            assertNull(untrustedHopAuth.get(), "Untrusted intermediate hop must not receive Bearer token");
            assertNull(finalTrustedHopAuth.get(),
                    "Trusted hop after an untrusted redirect hop must NOT re-attach Bearer token");
        } finally {
            originServer.stop(0);
            untrustedServer.stop(0);
            trustedAuthServer.stop(0);
        }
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

    private static String sampleGloTecFrame(String isoTime, double baseTec) {
        return String.format(Locale.US, """
                {
                  "type": "FeatureCollection",
                  "features": [
                    {
                      "type": "Feature",
                      "geometry": { "type": "Point", "coordinates": [-5.0, 40.0] },
                      "properties": { "tec": %.2f, "anomaly": 2.1, "quality_flag": 1, "time": "%s" }
                    },
                    {
                      "type": "Feature",
                      "geometry": { "type": "Point", "coordinates": [0.0, 40.0] },
                      "properties": { "tec": %.2f, "anomaly": 2.5, "quality_flag": 1, "time": "%s" }
                    },
                    {
                      "type": "Feature",
                      "geometry": { "type": "Point", "coordinates": [-5.0, 42.5] },
                      "properties": { "tec": %.2f, "anomaly": 1.8, "quality_flag": 1, "time": "%s" }
                    },
                    {
                      "type": "Feature",
                      "geometry": { "type": "Point", "coordinates": [0.0, 42.5] },
                      "properties": { "tec": %.2f, "anomaly": 1.9, "quality_flag": 1, "time": "%s" }
                    }
                  ]
                }
                """, baseTec, isoTime, baseTec + 1.0, isoTime, baseTec - 1.0, isoTime, baseTec, isoTime);
    }

    private static byte[] buildMinimalIonexBytes(double baseTecu) {
        StringBuilder sb = new StringBuilder();
        sb.append(hdr("     1.0            IONOSPHERE MAPS     GPS", "IONEX VERSION / TYPE"));
        sb.append(hdr("  2026    12     6    12     0     0", "EPOCH OF FIRST MAP"));
        sb.append(hdr("  2026    12     6    12     0     0", "EPOCH OF LAST MAP"));
        sb.append(hdr("     1", "# OF MAPS IN FILE"));
        sb.append(hdr("  6371.0", "BASE RADIUS"));
        sb.append(hdr("   450.0 450.0   0.0", "HGT1 / HGT2 / DHGT"));
        sb.append(hdr("     5.0  -5.0  -5.0", "LAT1 / LAT2 / DLAT"));
        sb.append(hdr("   -10.0  10.0  10.0", "LON1 / LON2 / DLON"));
        sb.append(hdr("    -1", "EXPONENT"));
        sb.append(hdr("", "END OF HEADER"));
        sb.append(hdr("     1", "START OF TEC MAP"));
        sb.append(hdr("  2026    12     6    12     0     0", "EPOCH OF CURRENT MAP"));
        for (double lat : new double[]{5.0, 0.0, -5.0}) {
            sb.append(hdr(String.format(Locale.US, "  %5.1f%6.1f%6.1f%6.1f%6.1f",
                    lat, -10.0, 10.0, 10.0, 450.0), "LAT/LON1/LON2/DLON/H"));
            int scaled = (int) Math.round(baseTecu * 10.0);
            sb.append(String.format(Locale.US, "%5d%5d%5d\n", scaled, scaled, scaled));
        }
        sb.append(hdr("     1", "END OF TEC MAP"));
        sb.append(hdr("", "END OF FILE"));
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] buildMinimalRotiBytes() {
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
            sb.append(String.format(Locale.US, "%5d%5d%5d\n", v, v, v));
        }
        sb.append(hdr("     1", "END OF ROTI MAP"));
        sb.append(hdr("", "END OF FILE"));
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String hdr(String content, String label) {
        return String.format(Locale.US, "%-60s%s\n", content, label);
    }

    private static byte[] gzip(byte[] raw) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
            gz.write(raw);
        }
        return out.toByteArray();
    }

    /**
     * Minimal 12-bit Unix compress (.Z) LZW encoder compatible with Orekit UnixCompressFilter.
     */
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
}
