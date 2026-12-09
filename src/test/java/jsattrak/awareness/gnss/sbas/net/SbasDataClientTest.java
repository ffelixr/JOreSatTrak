package jsattrak.awareness.gnss.sbas.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import jsattrak.awareness.config.AuthMode;
import jsattrak.awareness.config.DataSourceConfig;
import jsattrak.awareness.gnss.sbas.SbasGeoStatus;
import jsattrak.awareness.gnss.sbas.SbasServiceNotice;
import jsattrak.awareness.gnss.sbas.SbasSystem;
import jsattrak.awareness.gnss.sbas.io.SbasCrc24q;
import jsattrak.awareness.net.ConnectionTestResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SbasDataClientTest {

    private static final long FIXED_NOW = Instant.parse("2026-12-07T12:00:00Z").toEpochMilli();

    private static final String CELESTRAK_SBAS_CSV = """
            OBJECT_NAME,OBJECT_ID,EPOCH,MEAN_MOTION,ECCENTRICITY,INCLINATION,RA_OF_ASC_NODE,ARG_OF_PERICENTER,MEAN_ANOMALY,EPHEMERIS_TYPE,CLASSIFICATION_TYPE,NORAD_CAT_ID,ELEMENT_SET_NO,REV_AT_EPOCH,BSTAR,MEAN_MOTION_DOT,MEAN_MOTION_DDOT
            EUTELSAT 5 WEST B (PRN 121),2019-067A,2026-12-07T00:00:00.000000,1.00270000,.0001000,0.0500,80.0000,90.0000,120.0000,0,U,44624,999,2500,0,0,0
            ASTRA 5B,2014-011B,2026-12-07T00:00:00.000000,1.00270000,.0001500,0.0400,82.0000,95.0000,140.0000,0,U,39617,999,4500,0,0,0
            EUTELSAT 117 WEST B,2016-038A,2026-12-07T00:00:00.000000,1.00270000,.0001200,0.0300,75.0000,100.0000,200.0000,0,U,41589,999,3800,0,0,0
            SES-15,2017-026A,2026-12-07T00:00:00.000000,1.00270000,.0001100,0.0200,70.0000,110.0000,220.0000,0,U,42709,999,3400,0,0,0
            GALAXY 30,2020-056A,2026-12-07T00:00:00.000000,1.00270000,.0001000,0.0250,65.0000,115.0000,240.0000,0,U,46114,999,2200,0,0,0
            """;

    private static final String EGNOS_STATUS_HTML = """
            <html><body>
              <table>
                <tr><th>GEO</th><th>PRN</th><th>Status</th><th>Remarks</th></tr>
                <tr><td>EUTELSAT 5WB</td><td>PRN 121</td><td>Operational</td><td>GEO-3 Nominal</td></tr>
                <tr><td>ASTRA 5B</td><td>PRN 123</td><td>Test / Do Not Use</td><td>MT0 Maintenance</td></tr>
              </table>
            </body></html>
            """;

    private static final String EGNOS_NOTICES_JSON = """
            {
              "notices": [
                {
                  "noticeId": "SN-2026-101",
                  "system": "EGNOS",
                  "title": "PRN 123 Planned Switchover",
                  "severity": "WARNING",
                  "published": "2026-12-07T06:00:00Z",
                  "effectiveStart": "2026-12-07T10:00:00Z",
                  "effectiveEnd": "2026-12-07T16:00:00Z",
                  "summary": "ASTRA 5B PRN 123 broadcasting MT0 during switchover."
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
    void fetchAllEnabledMergesCelestrakTlesEgnosStatusNoticesAndWaasStatus(@TempDir Path cacheDir) throws Exception {
        String emsPayload = buildSingleFrameEmsLine(121);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/sbas/tle.csv", ex -> send(ex, 200, "text/csv", CELESTRAK_SBAS_CSV));
            server.createContext("/egnos/status", ex -> send(ex, 200, "text/html", EGNOS_STATUS_HTML));
            server.createContext("/egnos/notices", ex -> send(ex, 200, "application/json", EGNOS_NOTICES_JSON));
            server.createContext("/waas/status", ex -> send(ex, 200, "text/html", WAAS_STATUS_HTML));
            server.createContext("/ems/121.ems", ex -> send(ex, 200, "text/plain", emsPayload));
            server.start();

            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            List<DataSourceConfig> sources = List.of(
                    src("celestrak-sbas-tle", DataSourceConfig.FeedCategory.SBAS_ORBITS_TLE, "CELESTRAK",
                            "CelesTrak SBAS", base + "/sbas/tle.csv", true, 1),
                    src("egnos-gsc-status", DataSourceConfig.FeedCategory.SBAS_OPERATOR_STATUS, "EGNOS",
                            "EGNOS Status", base + "/egnos/status", true, 1),
                    src("egnos-gsc-notices", DataSourceConfig.FeedCategory.SBAS_OPERATOR_STATUS, "EGNOS_NOTICES",
                            "EGNOS Notices", base + "/egnos/notices", true, 2),
                    src("faa-waas-status", DataSourceConfig.FeedCategory.SBAS_OPERATOR_STATUS, "WAAS",
                            "FAA WAAS Status", base + "/waas/status", true, 3),
                    src("sbas-ems-archive", DataSourceConfig.FeedCategory.SBAS_MESSAGE_ARCHIVE, "EMS",
                            "EGNOS EMS", base + "/ems/121.ems", true, 1));

            SbasDiskCache cache = new SbasDiskCache(cacheDir);
            SbasDataClient client = new SbasDataClient(
                    HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build(),
                    Duration.ofSeconds(10),
                    cache);

            SbasDataClient.SbasSyncResult result = client.fetchAllEnabled(sources, FIXED_NOW);
            assertTrue(result.anySucceeded());
            assertTrue(result.warnings().isEmpty(), "Unexpected warnings: " + result.warnings());

            assertEquals(5, result.sbasTles().size());
            assertNotNull(result.sbasTles().get(121));
            assertEquals("44624", result.sbasTles().get(121).noradId());
            assertEquals(SbasSystem.EGNOS, result.sbasTles().get(121).system());
            assertNotNull(result.sbasTles().get(131));
            assertNotNull(result.sbasTles().get(133));
            assertNotNull(result.sbasTles().get(135));

            assertEquals(5, result.operatorUpdates().size());
            assertEquals(SbasGeoStatus.OPERATIONAL, result.operatorUpdates().get(121).status());
            assertEquals(SbasGeoStatus.TEST_DO_NOT_USE, result.operatorUpdates().get(123).status());
            assertEquals(SbasGeoStatus.OPERATIONAL, result.operatorUpdates().get(131).status());
            assertEquals(SbasGeoStatus.TEST_DO_NOT_USE, result.operatorUpdates().get(133).status());
            assertEquals(SbasGeoStatus.OPERATIONAL, result.operatorUpdates().get(135).status());

            assertEquals(1, result.notices().size());
            assertTrue(result.noticesUpdated(), "noticesUpdated must be true when notices feed succeeded");
            assertEquals("SN-2026-101", result.notices().get(0).noticeId());
            assertEquals("WARNING", result.notices().get(0).severity());

            assertEquals(1, result.emsSnapshots().size());
            assertEquals(121, result.emsSnapshots().get(0).sbasPrn());

            assertTrue(cache.getString(SbasDiskCache.KEY_EGNOS_NOTICES).isPresent());
            assertTrue(cache.getString(SbasDiskCache.KEY_SBAS_TLES).isPresent());

            // Verify connection test results across all 3 SBAS feed categories
            ConnectionTestResult tleTest = client.testConnection(sources.get(0));
            assertTrue(tleTest.success());
            assertEquals(5, tleTest.parsedCount());

            ConnectionTestResult noticeTest = client.testConnection(sources.get(2));
            assertTrue(noticeTest.success());
            assertEquals(1, noticeTest.parsedCount());

            ConnectionTestResult waasTest = client.testConnection(sources.get(3));
            assertTrue(waasTest.success());
            assertEquals(3, waasTest.parsedCount());

            ConnectionTestResult emsTest = client.testConnection(sources.get(4));
            assertTrue(emsTest.success());
            assertEquals(1, emsTest.parsedCount());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void preservesCachedNoticesAndEmitsNonFatalWarningOnHttp503OrHtmlShell(@TempDir Path cacheDir) throws Exception {
        AtomicInteger noticesMode = new AtomicInteger(0); // 0 = valid, 1 = 503, 2 = HTML shell
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/sbas/tle.csv", ex -> send(ex, 200, "text/csv", CELESTRAK_SBAS_CSV));
            server.createContext("/egnos/notices", ex -> {
                int mode = noticesMode.get();
                if (mode == 0) {
                    send(ex, 200, "application/json", EGNOS_NOTICES_JSON);
                } else if (mode == 1) {
                    send(ex, 503, "text/plain", "Service Unavailable");
                } else {
                    send(ex, 200, "text/html", "<html><body><div id=\"app\">Loading...</div></body></html>");
                }
            });
            server.start();

            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            List<DataSourceConfig> sources = List.of(
                    src("celestrak-sbas-tle", DataSourceConfig.FeedCategory.SBAS_ORBITS_TLE, "CELESTRAK",
                            "CelesTrak SBAS", base + "/sbas/tle.csv", true, 1),
                    src("egnos-gsc-notices", DataSourceConfig.FeedCategory.SBAS_OPERATOR_STATUS, "EGNOS_NOTICES",
                            "EGNOS Notices", base + "/egnos/notices", true, 1));

            SbasDiskCache cache = new SbasDiskCache(cacheDir);
            SbasDataClient client = new SbasDataClient(
                    HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build(),
                    Duration.ofSeconds(10),
                    cache);

            // Step 1: Populate cache with valid notices
            SbasDataClient.SbasSyncResult initial = client.fetchAllEnabled(sources, FIXED_NOW);
            assertTrue(initial.noticesUpdated());
            assertEquals(1, initial.notices().size());
            String cachedBefore = cache.getString(SbasDiskCache.KEY_EGNOS_NOTICES).orElseThrow().data();

            // Step 2: Upstream returns HTTP 503 -> cached notices preserved + non-fatal warning
            noticesMode.set(1);
            SbasDataClient.SbasSyncResult on503 = client.fetchAllEnabled(sources, FIXED_NOW + 60_000L);
            assertTrue(on503.anySucceeded());
            assertFalse(on503.noticesUpdated(), "Cached notice preservation must not claim live noticesUpdated");
            assertEquals(1, on503.notices().size(), "Cached notices must remain available on HTTP 503");
            assertEquals("SN-2026-101", on503.notices().get(0).noticeId());
            assertFalse(on503.warnings().isEmpty(), "Warning expected on HTTP 503");
            assertTrue(on503.warnings().stream().anyMatch(w -> w.contains("503")),
                    "Warning should mention 503: " + on503.warnings());
            assertEquals(cachedBefore, cache.getString(SbasDiskCache.KEY_EGNOS_NOTICES).orElseThrow().data());

            // Step 3: Upstream returns SPA/JS HTML shell -> cached notices preserved + non-fatal warning
            noticesMode.set(2);
            SbasDataClient.SbasSyncResult onShell = client.fetchAllEnabled(sources, FIXED_NOW + 120_000L);
            assertTrue(onShell.anySucceeded());
            assertEquals(1, onShell.notices().size(), "Cached notices must not be wiped on HTML shell");
            assertEquals("SN-2026-101", onShell.notices().get(0).noticeId());
            assertFalse(onShell.warnings().isEmpty(), "Warning expected on HTML shell");
            assertEquals(cachedBefore, cache.getString(SbasDiskCache.KEY_EGNOS_NOTICES).orElseThrow().data());

            ConnectionTestResult shellTest = client.testConnection(sources.get(1));
            assertFalse(shellTest.success(), "testConnection should report failure on JS/SPA HTML shell");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void sbasDiskCacheSupportsAtomicWritesAndLruEviction(@TempDir Path cacheDir) throws Exception {
        SbasDiskCache defaultCache = new SbasDiskCache();
        assertEquals(25L * 1024L * 1024L, defaultCache.getMaxBytes());
        assertEquals(
                Path.of(System.getProperty("user.home"), ".joresattrak", "sbas-cache"),
                defaultCache.getCacheDir());

        SbasDiskCache cache = new SbasDiskCache(cacheDir, 220L);
        String s1 = "A".repeat(90);
        String s2 = "B".repeat(90);
        String s3 = "C".repeat(90);

        cache.putString("item1.json", s1, 1000L);
        cache.putString("item2.json", s2, 2000L);

        // Touch item1 so item2 becomes least recently used
        Optional<SbasDiskCache.CachedEntry> read1 = cache.getString("item1.json", 3000L);
        assertTrue(read1.isPresent());
        assertEquals(s1, read1.get().data());

        // Writing item3 (total 270 > 220) evicts item2 while retaining item1 and item3
        cache.putString("item3.json", s3, 4000L);

        assertTrue(cache.getString("item1.json", 5000L).isPresent(), "Recently read item1 must stay");
        assertTrue(cache.getString("item2.json", 5000L).isEmpty(), "LRU item2 must be evicted");
        assertTrue(cache.getString("item3.json", 5000L).isPresent(), "Newly written item3 must stay");

        try (Stream<Path> files = Files.list(cacheDir)) {
            assertFalse(files.anyMatch(p -> p.getFileName().toString().endsWith(".tmp")),
                    "No .tmp artifacts may remain after atomic move");
        }
    }

    private static DataSourceConfig src(
            String id,
            DataSourceConfig.FeedCategory cat,
            String scope,
            String name,
            String url,
            boolean enabled,
            int priority) {
        return new DataSourceConfig(
                id, cat, scope, name, url, enabled, priority, AuthMode.NONE, "", "", "", 30, false);
    }

    private static void send(HttpExchange ex, int status, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", contentType + "; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static String buildSingleFrameEmsLine(int prn) {
        String hex = SbasCrc24q.encodeFrameHex64(0x53, 1, new long[]{0x8000_0000_0000_0000L});
        return prn + " 26 12 07 12 00 00 1 " + hex + "\n";
    }
}
