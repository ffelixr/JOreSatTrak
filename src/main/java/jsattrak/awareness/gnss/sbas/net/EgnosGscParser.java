package jsattrak.awareness.gnss.sbas.net;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import jsattrak.awareness.gnss.sbas.SbasGeoStatus;
import jsattrak.awareness.gnss.sbas.SbasServiceNotice;
import jsattrak.awareness.gnss.sbas.SbasSystem;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Parser for EGNOS Service Centre (GSC) GEO operational status and Service Notices
 * (JSON, RSS/XML, and structured HTML tables) with explicit SPA/JS HTML shell detection.
 */
public final class EgnosGscParser {

    private static final String SOURCE_NAME = "EGNOS GSC";
    private static final Pattern NOTICE_ID_PATTERN =
            Pattern.compile("^(?:SN|EGNOS|SBAS|NOTAM|N)[-_A-Z0-9]*\\d+$", Pattern.CASE_INSENSITIVE);

    private EgnosGscParser() {
    }

    /**
     * Parses EGNOS Service Notices from JSON, RSS/Atom XML, or structured HTML tables.
     */
    public static ParseNoticeResult parseNotices(String content, String sourceUrl, long fetchedAtMillis) {
        if (content == null || content.isBlank()) {
            return new ParseNoticeResult(List.of(), false);
        }
        String trimmed = content.stripLeading();
        String fallbackUrl = sourceUrl != null ? sourceUrl : "";

        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            return new ParseNoticeResult(parseNoticesJson(trimmed, fallbackUrl, fetchedAtMillis), false);
        }

        if (SbasParserUtil.looksLikeHtml(trimmed)) {
            List<SbasParserUtil.HtmlTable> tables = SbasParserUtil.extractHtmlTables(trimmed);
            List<SbasServiceNotice> parsed = new ArrayList<>();
            boolean hasNoticeHeader = false;
            for (SbasParserUtil.HtmlTable table : tables) {
                if (SbasParserUtil.hasHeaderMatching(table.headers(), "notice", "title", "subject", "severity")) {
                    hasNoticeHeader = true;
                }
                parsed.addAll(parseNoticesHtmlTable(table, fallbackUrl, fetchedAtMillis));
            }
            if (!parsed.isEmpty()) {
                return new ParseNoticeResult(List.copyOf(parsed), false);
            }
            boolean shell = SbasParserUtil.isSpaOrJsShell(trimmed, hasNoticeHeader);
            return new ParseNoticeResult(List.of(), shell);
        }

        if (trimmed.startsWith("<")) {
            List<SbasServiceNotice> xmlNotices = parseNoticesXml(trimmed, fallbackUrl, fetchedAtMillis);
            return new ParseNoticeResult(xmlNotices, false);
        }

        return new ParseNoticeResult(List.of(), false);
    }

    /**
     * Parses EGNOS GEO operational status updates from JSON, XML, structured HTML tables, or text.
     */
    public static ParseStatusResult parseStatus(String content, long fetchedAtMillis) {
        if (content == null || content.isBlank()) {
            return new ParseStatusResult(Map.of(), false);
        }
        String trimmed = content.stripLeading();

        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            return new ParseStatusResult(parseStatusJson(trimmed, fetchedAtMillis), false);
        }

        if (SbasParserUtil.looksLikeHtml(trimmed)) {
            List<SbasParserUtil.HtmlTable> tables = SbasParserUtil.extractHtmlTables(trimmed);
            Map<Integer, GeoOperatorUpdate> parsed = new LinkedHashMap<>();
            boolean hasStatusHeader = false;
            for (SbasParserUtil.HtmlTable table : tables) {
                if (SbasParserUtil.hasHeaderMatching(table.headers(), "prn", "geo", "status")) {
                    hasStatusHeader = true;
                }
                parsed.putAll(parseStatusHtmlTable(table, fetchedAtMillis));
            }
            if (!parsed.isEmpty()) {
                return new ParseStatusResult(Map.copyOf(parsed), false);
            }
            boolean shell = SbasParserUtil.isSpaOrJsShell(trimmed, hasStatusHeader);
            return new ParseStatusResult(Map.of(), shell);
        }

        if (trimmed.startsWith("<")) {
            return new ParseStatusResult(parseStatusXml(trimmed, fetchedAtMillis), false);
        }

        return new ParseStatusResult(parseStatusLines(content, fetchedAtMillis), false);
    }

    private static List<SbasServiceNotice> parseNoticesJson(
            String json, String fallbackUrl, long fetchedAtMillis) {
        try {
            JsonElement root = JsonParser.parseString(json);
            JsonArray arr = SbasParserUtil.extractJsonArray(root, "notices", "items", "serviceNotices", "data", "results");
            if (arr == null) {
                return List.of();
            }
            List<SbasServiceNotice> out = new ArrayList<>();
            int idx = 1;
            for (JsonElement el : arr) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject obj = el.getAsJsonObject();
                String title = SbasParserUtil.jsonStr(obj, "title", "subject", "name", "headline");
                String summary = SbasParserUtil.jsonStr(obj, "summary", "description", "details", "body");
                String noticeId = SbasParserUtil.jsonStr(obj, "noticeId", "id", "reference", "ref", "number");
                if (title.isEmpty() && noticeId.isEmpty() && summary.isEmpty()) {
                    continue;
                }
                if (noticeId.isEmpty()) {
                    noticeId = "EGNOS-NOTICE-" + idx;
                }
                SbasSystem system = SbasSystem.fromNameOrDefault(
                        SbasParserUtil.jsonStr(obj, "system"), SbasSystem.EGNOS);
                String severity = normalizeSeverity(
                        SbasParserUtil.jsonStr(obj, "severity", "level", "category", "type", "status"));
                long published = SbasParserUtil.jsonTimestamp(
                        obj, "publishedEpochMillis", "published", "pubDate", "date", "created");
                long start = SbasParserUtil.jsonTimestamp(
                        obj, "effectiveStartMillis", "effectiveStart", "start", "startDate", "from");
                long end = SbasParserUtil.jsonTimestamp(
                        obj, "effectiveEndMillis", "effectiveEnd", "end", "endDate", "to");
                if (published == 0L) {
                    published = start != 0L ? start : fetchedAtMillis;
                }
                String url = SbasParserUtil.firstNonEmpty(
                        SbasParserUtil.jsonStr(obj, "sourceUrl", "url", "link"), fallbackUrl);
                out.add(new SbasServiceNotice(
                        noticeId,
                        system,
                        title.isEmpty() ? noticeId : title,
                        severity,
                        published,
                        start,
                        end,
                        summary.isEmpty() ? title : summary,
                        url));
                idx++;
            }
            return List.copyOf(out);
        } catch (Exception e) {
            return List.of();
        }
    }

    private static List<SbasServiceNotice> parseNoticesXml(
            String xml, String fallbackUrl, long fetchedAtMillis) {
        try {
            Document doc = SbasParserUtil.parseSecureXml(xml);
            List<SbasServiceNotice> out = new ArrayList<>();
            String[] itemTags = {"item", "entry", "notice", "serviceNotice"};
            for (String tag : itemTags) {
                NodeList nodes = doc.getElementsByTagName(tag);
                if (nodes == null || nodes.getLength() == 0) {
                    continue;
                }
                for (int i = 0; i < nodes.getLength(); i++) {
                    if (!(nodes.item(i) instanceof Element el)) {
                        continue;
                    }
                    String title = SbasParserUtil.childText(el, "title", "subject");
                    String summary = SbasParserUtil.stripTagsAndDecode(
                            SbasParserUtil.childText(el, "description", "summary", "content"));
                    String id = SbasParserUtil.firstNonEmpty(
                            el.getAttribute("id"),
                            SbasParserUtil.childText(el, "guid", "id", "noticeId", "reference"),
                            "EGNOS-RSS-" + (i + 1));
                    if (title.isEmpty() && summary.isEmpty()) {
                        continue;
                    }
                    String rawSev = SbasParserUtil.firstNonEmpty(
                            el.getAttribute("severity"),
                            SbasParserUtil.childText(el, "severity", "category", "level"));
                    long pub = SbasParserUtil.parseTimestampMillis(
                            SbasParserUtil.childText(el, "pubDate", "published", "updated", "date"));
                    long start = SbasParserUtil.parseTimestampMillis(
                            SbasParserUtil.childText(el, "effectiveStart", "start", "from"));
                    long end = SbasParserUtil.parseTimestampMillis(
                            SbasParserUtil.childText(el, "effectiveEnd", "end", "to"));
                    if (pub == 0L) {
                        pub = start != 0L ? start : fetchedAtMillis;
                    }
                    String link = SbasParserUtil.firstNonEmpty(
                            SbasParserUtil.childText(el, "link", "sourceUrl"), fallbackUrl);
                    SbasSystem sys = SbasSystem.fromNameOrDefault(
                            SbasParserUtil.childText(el, "system"), SbasSystem.EGNOS);
                    out.add(new SbasServiceNotice(
                            id,
                            sys,
                            title.isEmpty() ? id : title,
                            normalizeSeverity(rawSev),
                            pub,
                            start,
                            end,
                            summary.isEmpty() ? title : summary,
                            link));
                }
                if (!out.isEmpty()) {
                    return List.copyOf(out);
                }
            }
            return List.of();
        } catch (Exception e) {
            return List.of();
        }
    }

    private static List<SbasServiceNotice> parseNoticesHtmlTable(
            SbasParserUtil.HtmlTable table, String fallbackUrl, long fetchedAtMillis) {
        if (table.rows().isEmpty()) {
            return List.of();
        }
        int idCol = SbasParserUtil.findColumnIndex(table.headers(), "id", "ref", "notice");
        int titleCol = SbasParserUtil.findColumnIndex(table.headers(), "title", "subject", "headline");
        int sevCol = SbasParserUtil.findColumnIndex(table.headers(), "severity", "level", "category", "type", "status");
        int startCol = SbasParserUtil.findColumnIndex(table.headers(), "effective start", "start", "from", "date", "published");
        int endCol = SbasParserUtil.findColumnIndex(table.headers(), "effective end", "end", "to", "until");
        int sumCol = SbasParserUtil.findColumnIndex(table.headers(), "summary", "description", "details");

        boolean hasRecognizedHeaders = titleCol >= 0 || sevCol >= 0 || startCol >= 0 || sumCol >= 0
                || SbasParserUtil.hasHeaderMatching(table.headers(), "notice");
        if (!table.headers().isEmpty() && !hasRecognizedHeaders) {
            return List.of();
        }

        List<SbasServiceNotice> out = new ArrayList<>();
        int idx = 1;
        for (List<String> row : table.rows()) {
            if (row.size() < 2) {
                continue;
            }
            String noticeId = SbasParserUtil.cellAt(row, idCol >= 0 ? idCol : 0);
            String title = SbasParserUtil.cellAt(row, titleCol >= 0 ? titleCol : 1);
            if (noticeId.isEmpty() && title.isEmpty()) {
                continue;
            }
            String severity = sevCol >= 0 ? normalizeSeverity(SbasParserUtil.cellAt(row, sevCol)) : "INFO";
            if (sevCol < 0 && row.size() >= 3) {
                severity = normalizeSeverity(row.get(2));
            }
            long start = startCol >= 0 ? SbasParserUtil.parseTimestampMillis(SbasParserUtil.cellAt(row, startCol)) : 0L;
            if (startCol < 0 && row.size() >= 4) {
                start = SbasParserUtil.parseTimestampMillis(row.get(3));
            }
            long end = endCol >= 0 ? SbasParserUtil.parseTimestampMillis(SbasParserUtil.cellAt(row, endCol)) : 0L;
            if (table.headers().isEmpty() && !NOTICE_ID_PATTERN.matcher(noticeId).matches() && start == 0L) {
                // Headerless tables must exhibit an explicit notice ID or parseable timestamp to be treated as notices.
                continue;
            }
            String summary = sumCol >= 0 ? SbasParserUtil.cellAt(row, sumCol)
                    : (row.size() >= 5 ? row.get(4) : title);
            if (noticeId.isEmpty()) {
                noticeId = "EGNOS-HTML-" + idx;
            }
            out.add(new SbasServiceNotice(
                    noticeId,
                    SbasSystem.EGNOS,
                    title.isEmpty() ? noticeId : title,
                    severity,
                    start != 0L ? start : fetchedAtMillis,
                    start,
                    end,
                    summary.isEmpty() ? title : summary,
                    fallbackUrl));
            idx++;
        }
        return List.copyOf(out);
    }

    private static Map<Integer, GeoOperatorUpdate> parseStatusJson(String json, long fetchedAtMillis) {
        try {
            JsonElement root = JsonParser.parseString(json);
            JsonArray arr = SbasParserUtil.extractJsonArray(root, "satellites", "geos", "updates", "status", "data");
            if (arr == null) {
                return Map.of();
            }
            Map<Integer, GeoOperatorUpdate> out = new LinkedHashMap<>();
            for (JsonElement el : arr) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject obj = el.getAsJsonObject();
                Integer prn = null;
                if (obj.has("prn") && obj.get("prn").isJsonPrimitive() && obj.get("prn").getAsJsonPrimitive().isNumber()) {
                    int val = obj.get("prn").getAsInt();
                    if (val >= 120 && val <= 158) {
                        prn = val;
                    }
                }
                if (prn == null) {
                    prn = resolveEgnosPrn(SbasParserUtil.jsonStr(obj, "prn", "sv", "id", "name", "satellite"));
                }
                if (prn == null) {
                    continue;
                }
                String rawStatus = SbasParserUtil.jsonStr(obj, "status", "operationalStatus", "health", "serviceStatus");
                SbasGeoStatus status = SbasGeoStatus.fromNameOrDefault(rawStatus, null);
                if (status == null) {
                    status = SbasParserUtil.classifyGeoStatus(rawStatus);
                }
                if (status == null) {
                    continue;
                }
                String detail = SbasParserUtil.firstNonEmpty(
                        SbasParserUtil.jsonStr(obj, "statusDetail", "detail", "remarks", "description"),
                        rawStatus,
                        status.displayName());
                String sourceName = SbasParserUtil.firstNonEmpty(
                        SbasParserUtil.jsonStr(obj, "sourceName"), SOURCE_NAME);
                long ts = SbasParserUtil.jsonTimestamp(obj, "fetchedAtMillis");
                SbasSystem sys = SbasSystem.fromNameOrDefault(
                        SbasParserUtil.jsonStr(obj, "system"),
                        SbasSystem.fromPrn(prn).orElse(SbasSystem.EGNOS));
                out.put(prn, new GeoOperatorUpdate(prn, sys, status, detail, sourceName, ts != 0L ? ts : fetchedAtMillis));
            }
            return Map.copyOf(out);
        } catch (Exception e) {
            return Map.of();
        }
    }

    private static Map<Integer, GeoOperatorUpdate> parseStatusXml(String xml, long fetchedAtMillis) {
        try {
            Document doc = SbasParserUtil.parseSecureXml(xml);
            NodeList nodes = doc.getElementsByTagName("*");
            Map<Integer, GeoOperatorUpdate> out = new LinkedHashMap<>();
            for (int i = 0; i < nodes.getLength(); i++) {
                if (!(nodes.item(i) instanceof Element el)) {
                    continue;
                }
                String prnToken = SbasParserUtil.firstNonEmpty(
                        el.getAttribute("prn"),
                        SbasParserUtil.childText(el, "prn", "sv", "name", "satellite"));
                Integer prn = resolveEgnosPrn(prnToken);
                if (prn == null) {
                    continue;
                }
                String rawStatus = SbasParserUtil.firstNonEmpty(
                        el.getAttribute("status"),
                        SbasParserUtil.childText(el, "status", "operationalStatus", "health"));
                SbasGeoStatus status = SbasParserUtil.classifyGeoStatus(rawStatus);
                if (status == null) {
                    continue;
                }
                String remarks = SbasParserUtil.firstNonEmpty(
                        el.getAttribute("remarks"),
                        SbasParserUtil.childText(el, "remarks", "detail"),
                        rawStatus);
                out.put(prn, new GeoOperatorUpdate(
                        prn,
                        SbasSystem.fromPrn(prn).orElse(SbasSystem.EGNOS),
                        status,
                        remarks,
                        SOURCE_NAME,
                        fetchedAtMillis));
            }
            return Map.copyOf(out);
        } catch (Exception e) {
            return Map.of();
        }
    }

    private static Map<Integer, GeoOperatorUpdate> parseStatusHtmlTable(
            SbasParserUtil.HtmlTable table, long fetchedAtMillis) {
        Map<Integer, GeoOperatorUpdate> out = new LinkedHashMap<>();
        int prnCol = SbasParserUtil.findColumnIndex(table.headers(), "prn");
        int statusCol = SbasParserUtil.findColumnIndex(table.headers(), "status", "health", "state");
        int remarksCol = SbasParserUtil.findColumnIndex(table.headers(), "remark", "detail", "note", "comment");
        boolean allowBare = prnCol >= 0 || SbasParserUtil.hasHeaderMatching(table.headers(), "prn");

        for (List<String> row : table.rows()) {
            String joined = String.join(" ", row);
            Integer prn = prnCol >= 0
                    ? resolveEgnosPrn(SbasParserUtil.cellAt(row, prnCol), true)
                    : resolveEgnosPrn(joined, allowBare);
            if (prn == null) {
                continue;
            }
            String statusText = statusCol >= 0 ? SbasParserUtil.cellAt(row, statusCol) : joined;
            SbasGeoStatus status = SbasParserUtil.classifyGeoStatus(statusText);
            if (status == null && statusCol >= 0) {
                status = SbasParserUtil.classifyGeoStatus(joined);
            }
            if (status == null) {
                continue;
            }
            String detail = remarksCol >= 0 && !SbasParserUtil.cellAt(row, remarksCol).isEmpty()
                    ? SbasParserUtil.cellAt(row, remarksCol)
                    : statusText;
            out.put(prn, new GeoOperatorUpdate(
                    prn,
                    SbasSystem.fromPrn(prn).orElse(SbasSystem.EGNOS),
                    status,
                    detail,
                    SOURCE_NAME,
                    fetchedAtMillis));
        }
        return Map.copyOf(out);
    }

    private static Map<Integer, GeoOperatorUpdate> parseStatusLines(String content, long fetchedAtMillis) {
        Map<Integer, GeoOperatorUpdate> out = new LinkedHashMap<>();
        for (String line : content.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            Integer prn = resolveEgnosPrn(trimmed);
            if (prn == null) {
                continue;
            }
            SbasGeoStatus status = SbasParserUtil.classifyGeoStatus(trimmed);
            if (status != null) {
                out.put(prn, new GeoOperatorUpdate(
                        prn,
                        SbasSystem.fromPrn(prn).orElse(SbasSystem.EGNOS),
                        status,
                        trimmed,
                        SOURCE_NAME,
                        fetchedAtMillis));
            }
        }
        return Map.copyOf(out);
    }

    private static Integer resolveEgnosPrn(String text) {
        return resolveEgnosPrn(text, false);
    }

    private static Integer resolveEgnosPrn(String text, boolean allowBare) {
        Integer explicit = SbasParserUtil.extractSbasPrn(text, allowBare);
        if (explicit != null) {
            return explicit;
        }
        if (text == null || text.isBlank()) {
            return null;
        }
        String upper = text.toUpperCase(Locale.ROOT);
        if (upper.contains("EUTELSAT 5") || upper.contains("5WB") || upper.contains("GEO-3")) {
            return 121;
        }
        if (upper.contains("ASTRA 5B") || upper.contains("GEO-1")) {
            return 123;
        }
        if (upper.contains("SES-5") || upper.contains("SES 5") || upper.contains("GEO-2")) {
            return 136;
        }
        if (upper.contains("INMARSAT 3-F2") || upper.contains("AOR-E")) {
            return 120;
        }
        if (upper.contains("INMARSAT 4-F2")) {
            return 126;
        }
        return null;
    }

    private static String normalizeSeverity(String raw) {
        if (raw == null || raw.isBlank()) {
            return "INFO";
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if (upper.contains("CRIT") || upper.contains("UNPLAN") || upper.contains("OUTAGE") || upper.contains("HIGH")) {
            return "CRITICAL";
        }
        if (upper.contains("WARN") || upper.contains("DEGRAD") || upper.contains("MAINT") || upper.contains("PLAN")) {
            return "WARNING";
        }
        if (upper.contains("INFO") || upper.contains("NOMINAL")) {
            return "INFO";
        }
        return upper;
    }
}
