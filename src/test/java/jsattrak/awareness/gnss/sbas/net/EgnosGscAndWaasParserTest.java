package jsattrak.awareness.gnss.sbas.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import jsattrak.awareness.gnss.sbas.SbasGeoStatus;
import jsattrak.awareness.gnss.sbas.SbasServiceNotice;
import jsattrak.awareness.gnss.sbas.SbasSystem;
import org.junit.jupiter.api.Test;

class EgnosGscAndWaasParserTest {

    private static final long FETCHED_AT = Instant.parse("2026-12-07T10:00:00Z").toEpochMilli();

    @Test
    void parsesEgnosServiceNoticesFromJsonHtmlTableAndRssFixtures() {
        String json = """
                {
                  "notices": [
                    {
                      "noticeId": "SN-2026-041",
                      "system": "EGNOS",
                      "title": "PRN 121 Planned Maintenance Window",
                      "severity": "WARNING",
                      "published": "2026-12-06T08:00:00Z",
                      "effectiveStart": "2026-12-07T02:00:00Z",
                      "effectiveEnd": "2026-12-07T06:00:00Z",
                      "summary": "EUTELSAT 5WB PRN 121 MT0 test broadcast during uplink switchover.",
                      "sourceUrl": "https://egnos.gsc-europa.eu/notices/sn-2026-041"
                    },
                    {
                      "noticeId": "SN-2026-042",
                      "title": "EGNOS V2.4.2 Nominal Operation",
                      "severity": "INFO",
                      "effectiveStart": "2026-12-07T00:00:00Z",
                      "summary": "All EGNOS LPV-200 services nominal."
                    }
                  ]
                }
                """;
        ParseNoticeResult jsonRes = EgnosGscParser.parseNotices(
                json, "https://egnos.gsc-europa.eu/documents/service-notices", FETCHED_AT);
        assertFalse(jsonRes.htmlShellDetected());
        assertEquals(2, jsonRes.notices().size());

        SbasServiceNotice first = jsonRes.notices().get(0);
        assertEquals("SN-2026-041", first.noticeId());
        assertEquals(SbasSystem.EGNOS, first.system());
        assertEquals("WARNING", first.severity());
        assertEquals("PRN 121 Planned Maintenance Window", first.title());
        assertEquals(Instant.parse("2026-12-07T02:00:00Z").toEpochMilli(), first.effectiveStartMillis());
        assertEquals(Instant.parse("2026-12-07T06:00:00Z").toEpochMilli(), first.effectiveEndMillis());

        String rss = """
                <?xml version="1.0" encoding="UTF-8"?>
                <rss version="2.0">
                  <channel>
                    <title>EGNOS Service Notices</title>
                    <item>
                      <guid>SN-2026-050</guid>
                      <title>PRN 123 Unplanned Signal Degradation</title>
                      <category>CRITICAL</category>
                      <pubDate>2026-12-07T09:15:00Z</pubDate>
                      <description>ASTRA 5B PRN 123 degraded for 12 minutes.</description>
                      <link>https://egnos.gsc-europa.eu/notices/sn-2026-050</link>
                    </item>
                  </channel>
                </rss>
                """;
        ParseNoticeResult rssRes = EgnosGscParser.parseNotices(
                rss, "https://egnos.gsc-europa.eu/notices.rss", FETCHED_AT);
        assertFalse(rssRes.htmlShellDetected());
        assertEquals(1, rssRes.notices().size());
        assertEquals("SN-2026-050", rssRes.notices().get(0).noticeId());
        assertEquals("CRITICAL", rssRes.notices().get(0).severity());
        assertEquals("PRN 123 Unplanned Signal Degradation", rssRes.notices().get(0).title());

        String htmlTable = """
                <!DOCTYPE html>
                <html>
                <body>
                  <table class="service-notices">
                    <thead>
                      <tr>
                        <th>Notice ID</th>
                        <th>Title</th>
                        <th>Severity</th>
                        <th>Effective Start</th>
                        <th>Summary</th>
                      </tr>
                    </thead>
                    <tbody>
                      <tr>
                        <td>SN-2026-060</td>
                        <td>PRN 136 Ranging Maintenance</td>
                        <td>WARNING</td>
                        <td>2026-12-07 11:00:00</td>
                        <td>SES-5 PRN 136 scheduled ranging check.</td>
                      </tr>
                    </tbody>
                  </table>
                </body>
                </html>
                """;
        ParseNoticeResult htmlRes = EgnosGscParser.parseNotices(
                htmlTable, "https://egnos.gsc-europa.eu/documents/service-notices", FETCHED_AT);
        assertFalse(htmlRes.htmlShellDetected());
        assertEquals(1, htmlRes.notices().size());
        SbasServiceNotice htmlNotice = htmlRes.notices().get(0);
        assertEquals("SN-2026-060", htmlNotice.noticeId());
        assertEquals("WARNING", htmlNotice.severity());
        assertEquals("PRN 136 Ranging Maintenance", htmlNotice.title());
        assertEquals(Instant.parse("2026-12-07T11:00:00Z").toEpochMilli(), htmlNotice.effectiveStartMillis());
    }

    @Test
    void detectsSpaHtmlShellDistinctFromValidEmptyNoticeJson() {
        String spaShell = "<html><body><div id=\"app\">Loading...</div></body></html>";
        ParseNoticeResult shellResult = EgnosGscParser.parseNotices(
                spaShell, "https://egnos.gsc-europa.eu/documents/service-notices", FETCHED_AT);
        assertTrue(shellResult.htmlShellDetected(), "SPA/JS shell must set htmlShellDetected=true");
        assertTrue(shellResult.notices().isEmpty());

        ParseStatusResult statusShellResult = EgnosGscParser.parseStatus(spaShell, FETCHED_AT);
        assertTrue(statusShellResult.htmlShellDetected(), "Status SPA/JS shell must set htmlShellDetected=true");
        assertTrue(statusShellResult.updatesByPrn().isEmpty());

        ParseNoticeResult emptyArrayJson = EgnosGscParser.parseNotices(
                "[]", "https://egnos.gsc-europa.eu/api/notices", FETCHED_AT);
        assertFalse(emptyArrayJson.htmlShellDetected(), "Valid empty JSON array must not trigger htmlShellDetected");
        assertTrue(emptyArrayJson.notices().isEmpty());

        ParseNoticeResult emptyWrapperJson = EgnosGscParser.parseNotices(
                "{\"notices\": []}", "https://egnos.gsc-europa.eu/api/notices", FETCHED_AT);
        assertFalse(emptyWrapperJson.htmlShellDetected(), "Valid empty notices JSON must not trigger htmlShellDetected");
        assertTrue(emptyWrapperJson.notices().isEmpty());
    }

    @Test
    void parsesEgnosGscGeoStatusTableAndJson() {
        String egnosHtml = """
                <html>
                <body>
                  <table>
                    <tr><th>GEO</th><th>PRN</th><th>Status</th><th>Remarks</th></tr>
                    <tr><td>EUTELSAT 5WB</td><td>PRN 121</td><td>Operational</td><td>GEO-3 Nominal</td></tr>
                    <tr><td>ASTRA 5B</td><td>PRN 123</td><td>Test / Do Not Use</td><td>MT0 broadcast</td></tr>
                    <tr><td>SES-5</td><td>PRN 136</td><td>Degraded</td><td>Reduced iono grid</td></tr>
                  </table>
                </body>
                </html>
                """;
        ParseStatusResult res = EgnosGscParser.parseStatus(egnosHtml, FETCHED_AT);
        assertFalse(res.htmlShellDetected());
        assertEquals(3, res.updatesByPrn().size());
        assertEquals(SbasGeoStatus.OPERATIONAL, res.updatesByPrn().get(121).status());
        assertEquals(SbasSystem.EGNOS, res.updatesByPrn().get(121).system());
        assertEquals(SbasGeoStatus.TEST_DO_NOT_USE, res.updatesByPrn().get(123).status());
        assertEquals(SbasGeoStatus.DEGRADED, res.updatesByPrn().get(136).status());
    }

    @Test
    void parsesFaaWaasStatusHtmlFixtureWithExactGeoStatusMapping() {
        String waasHtml = """
                <!DOCTYPE HTML PUBLIC "-//W3C//DTD HTML 4.01 Transitional//EN">
                <html>
                <head><title>FAA WAAS Satellite Status</title></head>
                <body>
                  <h2>WAAS GEO Satellite Status</h2>
                  <table border="1">
                    <tr>
                      <th>GEO</th>
                      <th>PRN</th>
                      <th>Orbit Location</th>
                      <th>Status</th>
                    </tr>
                    <tr>
                      <td>Eutelsat 117WB (CRE)</td>
                      <td>131</td>
                      <td>116.8W</td>
                      <td>Operational</td>
                    </tr>
                    <tr>
                      <td>SES-15 (SM9)</td>
                      <td>PRN 133</td>
                      <td>129.0W</td>
                      <td>Test</td>
                    </tr>
                    <tr>
                      <td>Galaxy 30 (G30)</td>
                      <td>135</td>
                      <td>125.0W</td>
                      <td>Operational</td>
                    </tr>
                    <tr>
                      <td>Anik F1R (AMR)</td>
                      <td>138</td>
                      <td>107.3W</td>
                      <td>Out of Service</td>
                    </tr>
                  </table>
                </body>
                </html>
                """;
        ParseStatusResult res = FaaWaasStatusParser.parseSatelliteStatus(waasHtml, FETCHED_AT);
        assertFalse(res.htmlShellDetected());
        assertEquals(4, res.updatesByPrn().size());

        GeoOperatorUpdate prn131 = res.updatesByPrn().get(131);
        assertNotNull(prn131);
        assertEquals(SbasSystem.WAAS, prn131.system());
        assertEquals(SbasGeoStatus.OPERATIONAL, prn131.status());

        GeoOperatorUpdate prn133 = res.updatesByPrn().get(133);
        assertNotNull(prn133);
        assertEquals(SbasSystem.WAAS, prn133.system());
        assertEquals(SbasGeoStatus.TEST_DO_NOT_USE, prn133.status());

        GeoOperatorUpdate prn135 = res.updatesByPrn().get(135);
        assertNotNull(prn135);
        assertEquals(SbasSystem.WAAS, prn135.system());
        assertEquals(SbasGeoStatus.OPERATIONAL, prn135.status());

        GeoOperatorUpdate prn138 = res.updatesByPrn().get(138);
        assertNotNull(prn138);
        assertEquals(SbasSystem.WAAS, prn138.system());
        assertEquals(SbasGeoStatus.UNHEALTHY, prn138.status());

        ParseStatusResult waasShell = FaaWaasStatusParser.parseSatelliteStatus(
                "<html><body><div id=\"root\">Loading...</div></body></html>", FETCHED_AT);
        assertTrue(waasShell.htmlShellDetected());
        assertTrue(waasShell.updatesByPrn().isEmpty());
    }

    @Test
    void rejectsLayoutNavigationTablesAsNoticesAndRejectsDecimalLongitudesAsPrn() {
        String shellWithLayoutTable = """
                <!DOCTYPE html>
                <html>
                <body>
                  <table class="nav-layout">
                    <tr><th>Section</th><th>Link</th></tr>
                    <tr><td>Home</td><td>EGNOS Portal</td></tr>
                    <tr><td>Login</td><td>Sign in to view notices</td></tr>
                  </table>
                  <div id="app">Loading...</div>
                </body>
                </html>
                """;
        ParseNoticeResult shellRes = EgnosGscParser.parseNotices(
                shellWithLayoutTable, "https://egnos.gsc-europa.eu/documents/service-notices", FETCHED_AT);
        assertTrue(shellRes.htmlShellDetected(),
                "HTML portal shell with generic 2-column layout table must trigger htmlShellDetected");
        assertTrue(shellRes.notices().isEmpty(),
                "Generic 2-column layout table must not produce bogus notices");

        String shellWithHeaderlessTable = """
                <html>
                <body>
                  <table>
                    <tr><td>Navigation</td><td>Service Centre</td></tr>
                  </table>
                </body>
                </html>
                """;
        ParseNoticeResult headerlessRes = EgnosGscParser.parseNotices(
                shellWithHeaderlessTable, "https://egnos.gsc-europa.eu/documents/service-notices", FETCHED_AT);
        assertTrue(headerlessRes.htmlShellDetected());
        assertTrue(headerlessRes.notices().isEmpty());

        String waasWithEmptyPrnAndLonInCol1 = """
                <html>
                <body>
                  <table>
                    <tr><th>GEO</th><th>Orbit Location</th><th>PRN</th><th>Status</th></tr>
                    <tr><td>Unknown GEO</td><td>129.0W</td><td></td><td>Operational</td></tr>
                    <tr><td>Unknown GEO 2</td><td>133.5W</td><td>N/A</td><td>Operational</td></tr>
                    <tr><td>Galaxy 30</td><td>125.0W</td><td>135</td><td>Operational</td></tr>
                  </table>
                </body>
                </html>
                """;
        ParseStatusResult waasRes = FaaWaasStatusParser.parseSatelliteStatus(waasWithEmptyPrnAndLonInCol1, FETCHED_AT);
        assertFalse(waasRes.htmlShellDetected());
        assertFalse(waasRes.updatesByPrn().containsKey(129),
                "Orbit longitude 129.0W must not be misread as PRN 129");
        assertFalse(waasRes.updatesByPrn().containsKey(133),
                "Orbit longitude 133.5W must not be misread as PRN 133");
        assertEquals(1, waasRes.updatesByPrn().size());
        assertEquals(SbasGeoStatus.OPERATIONAL, waasRes.updatesByPrn().get(135).status());
    }
}
