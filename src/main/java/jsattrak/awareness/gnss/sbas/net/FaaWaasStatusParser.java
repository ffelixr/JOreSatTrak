package jsattrak.awareness.gnss.sbas.net;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import jsattrak.awareness.gnss.sbas.SbasGeoStatus;
import jsattrak.awareness.gnss.sbas.SbasSystem;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Parser for FAA William J. Hughes Technical Center (NSTB) WAAS GEO satellite status reports
 * (HTML tables, JSON, XML, or plain text) with explicit SPA/JS HTML shell detection.
 */
public final class FaaWaasStatusParser {

    private static final String SOURCE_NAME = "FAA WAAS NSTB";

    private FaaWaasStatusParser() {
    }

    /**
     * Parses FAA WAAS satellite status rows into {@link ParseStatusResult}.
     */
    public static ParseStatusResult parseSatelliteStatus(String content, long fetchedAtMillis) {
        if (content == null || content.isBlank()) {
            return new ParseStatusResult(Map.of(), false);
        }
        String trimmed = content.stripLeading();

        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            return new ParseStatusResult(parseJson(trimmed, fetchedAtMillis), false);
        }

        if (SbasParserUtil.looksLikeHtml(trimmed)) {
            List<SbasParserUtil.HtmlTable> tables = SbasParserUtil.extractHtmlTables(trimmed);
            Map<Integer, GeoOperatorUpdate> parsed = new LinkedHashMap<>();
            boolean hasStatusHeader = false;
            for (SbasParserUtil.HtmlTable table : tables) {
                if (SbasParserUtil.hasHeaderMatching(table.headers(), "prn", "geo", "status")) {
                    hasStatusHeader = true;
                }
                parsed.putAll(parseHtmlTable(table, fetchedAtMillis));
            }
            if (!parsed.isEmpty()) {
                return new ParseStatusResult(Map.copyOf(parsed), false);
            }
            boolean shell = SbasParserUtil.isSpaOrJsShell(trimmed, hasStatusHeader);
            return new ParseStatusResult(Map.of(), shell);
        }

        if (trimmed.startsWith("<")) {
            return new ParseStatusResult(parseXml(trimmed, fetchedAtMillis), false);
        }

        return new ParseStatusResult(parseTextLines(content, fetchedAtMillis), false);
    }

    private static Map<Integer, GeoOperatorUpdate> parseHtmlTable(
            SbasParserUtil.HtmlTable table, long fetchedAtMillis) {
        Map<Integer, GeoOperatorUpdate> out = new LinkedHashMap<>();
        int prnCol = SbasParserUtil.findColumnIndex(table.headers(), "prn");
        int statusCol = SbasParserUtil.findColumnIndex(table.headers(), "status", "state", "health");
        int geoCol = SbasParserUtil.findColumnIndex(table.headers(), "geo", "satellite", "name");
        int locCol = SbasParserUtil.findColumnIndex(table.headers(), "orbit", "location", "lon");
        boolean allowBare = prnCol >= 0;

        for (List<String> row : table.rows()) {
            String joined = String.join(" ", row);
            Integer prn;
            if (prnCol >= 0) {
                prn = resolveWaasPrn(SbasParserUtil.cellAt(row, prnCol), true);
            } else {
                prn = resolveWaasPrn(joined, allowBare);
                if (prn == null && row.size() >= 2) {
                    // Fallback only when table has no PRN header and PRN is in column 1
                    prn = resolveWaasPrn(row.get(1), true);
                }
            }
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
            String geoName = geoCol >= 0 ? SbasParserUtil.cellAt(row, geoCol) : (row.size() > 0 ? row.get(0) : "");
            String loc = locCol >= 0 ? SbasParserUtil.cellAt(row, locCol) : "";
            String detail = buildDetail(geoName, loc, statusText);
            out.put(prn, new GeoOperatorUpdate(
                    prn,
                    SbasSystem.fromPrn(prn).orElse(SbasSystem.WAAS),
                    status,
                    detail,
                    SOURCE_NAME,
                    fetchedAtMillis));
        }
        return Map.copyOf(out);
    }

    private static Map<Integer, GeoOperatorUpdate> parseJson(String json, long fetchedAtMillis) {
        try {
            JsonElement root = JsonParser.parseString(json);
            JsonArray arr = SbasParserUtil.extractJsonArray(root, "satellites", "updates", "status", "data");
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
                    prn = resolveWaasPrn(SbasParserUtil.jsonStr(obj, "prn", "sv", "id", "name"), true);
                }
                if (prn == null) {
                    continue;
                }
                String rawStatus = SbasParserUtil.jsonStr(obj, "status", "operationalStatus", "health");
                SbasGeoStatus status = SbasGeoStatus.fromNameOrDefault(rawStatus, null);
                if (status == null) {
                    status = SbasParserUtil.classifyGeoStatus(rawStatus);
                }
                if (status == null) {
                    continue;
                }
                String detail = SbasParserUtil.firstNonEmpty(
                        SbasParserUtil.jsonStr(obj, "statusDetail", "detail", "remarks"),
                        rawStatus,
                        status.displayName());
                String sourceName = SbasParserUtil.firstNonEmpty(
                        SbasParserUtil.jsonStr(obj, "sourceName"), SOURCE_NAME);
                long ts = SbasParserUtil.jsonTimestamp(obj, "fetchedAtMillis");
                out.put(prn, new GeoOperatorUpdate(
                        prn,
                        SbasSystem.fromPrn(prn).orElse(SbasSystem.WAAS),
                        status,
                        detail,
                        sourceName,
                        ts != 0L ? ts : fetchedAtMillis));
            }
            return Map.copyOf(out);
        } catch (Exception e) {
            return Map.of();
        }
    }

    private static Map<Integer, GeoOperatorUpdate> parseXml(String xml, long fetchedAtMillis) {
        try {
            Document doc = SbasParserUtil.parseSecureXml(xml);
            NodeList nodes = doc.getElementsByTagName("*");
            Map<Integer, GeoOperatorUpdate> out = new LinkedHashMap<>();
            for (int i = 0; i < nodes.getLength(); i++) {
                if (!(nodes.item(i) instanceof Element el)) {
                    continue;
                }
                Integer prn = resolveWaasPrn(SbasParserUtil.firstNonEmpty(
                        el.getAttribute("prn"),
                        SbasParserUtil.childText(el, "prn", "sv", "name")), true);
                if (prn == null) {
                    continue;
                }
                String rawStatus = SbasParserUtil.firstNonEmpty(
                        el.getAttribute("status"),
                        SbasParserUtil.childText(el, "status", "health"));
                SbasGeoStatus status = SbasParserUtil.classifyGeoStatus(rawStatus);
                if (status == null) {
                    continue;
                }
                out.put(prn, new GeoOperatorUpdate(
                        prn,
                        SbasSystem.fromPrn(prn).orElse(SbasSystem.WAAS),
                        status,
                        rawStatus,
                        SOURCE_NAME,
                        fetchedAtMillis));
            }
            return Map.copyOf(out);
        } catch (Exception e) {
            return Map.of();
        }
    }

    private static Map<Integer, GeoOperatorUpdate> parseTextLines(String content, long fetchedAtMillis) {
        Map<Integer, GeoOperatorUpdate> out = new LinkedHashMap<>();
        for (String line : content.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            Integer prn = resolveWaasPrn(trimmed, false);
            if (prn == null) {
                continue;
            }
            SbasGeoStatus status = SbasParserUtil.classifyGeoStatus(trimmed);
            if (status != null) {
                out.put(prn, new GeoOperatorUpdate(
                        prn,
                        SbasSystem.fromPrn(prn).orElse(SbasSystem.WAAS),
                        status,
                        trimmed,
                        SOURCE_NAME,
                        fetchedAtMillis));
            }
        }
        return Map.copyOf(out);
    }

    private static Integer resolveWaasPrn(String text, boolean allowBare) {
        Integer explicit = SbasParserUtil.extractSbasPrn(text, allowBare);
        if (explicit != null) {
            return explicit;
        }
        if (text == null || text.isBlank()) {
            return null;
        }
        String upper = text.toUpperCase(Locale.ROOT);
        if (upper.contains("EUTELSAT 117") || upper.contains("(CRE)")) {
            return 131;
        }
        if (upper.contains("SES-15") || upper.contains("SES 15") || upper.contains("(SM9)")) {
            return 133;
        }
        if (upper.contains("GALAXY 30") || upper.contains("(G30)")) {
            return 135;
        }
        if (upper.contains("ANIK F1R") || upper.contains("(AMR)")) {
            return 138;
        }
        return null;
    }

    private static String buildDetail(String geoName, String loc, String statusText) {
        StringBuilder sb = new StringBuilder();
        if (!statusText.isEmpty()) {
            sb.append(statusText);
        }
        if (!geoName.isEmpty() || !loc.isEmpty()) {
            if (!sb.isEmpty()) {
                sb.append(" — ");
            }
            sb.append(geoName);
            if (!loc.isEmpty()) {
                sb.append(" (").append(loc).append(')');
            }
        }
        return sb.toString();
    }
}
