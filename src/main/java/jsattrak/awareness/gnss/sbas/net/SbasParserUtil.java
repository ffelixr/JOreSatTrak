package jsattrak.awareness.gnss.sbas.net;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.StringReader;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import jsattrak.awareness.gnss.sbas.SbasGeoStatus;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

/**
 * Shared HTML, XML, JSON, timestamp, and PRN parsing helpers for SBAS operator status and notice parsers.
 */
final class SbasParserUtil {

    private static final Pattern TABLE_PATTERN =
            Pattern.compile("<table\\b[^>]*>((?:(?!<table\\b).)*?)</table>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern TR_PATTERN =
            Pattern.compile("<tr\\b[^>]*>(.*?)</tr>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern CELL_PATTERN =
            Pattern.compile("<t[hd]\\b[^>]*>(.*?)</t[hd]>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern TH_PATTERN =
            Pattern.compile("<th\\b[^>]*>(.*?)</th>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern PRN_EXPLICIT_PATTERN =
            Pattern.compile("\\b(?:PRN\\s*[-:]?\\s*|S)(1[2-5]\\d)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern PRN_BARE_PATTERN =
            Pattern.compile("(?<![.\\d])\\b(1[2-5]\\d)\\b(?![.\\d])");
    private static final Pattern TEST_WORD_PATTERN =
            Pattern.compile("\\bTEST\\b", Pattern.CASE_INSENSITIVE);
    private static final DateTimeFormatter SPACE_UTC_SECONDS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US);
    private static final DateTimeFormatter SPACE_UTC_MINUTES =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US);
    private static final DateTimeFormatter SLASH_UTC_SECONDS =
            DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm:ss", Locale.US);

    record HtmlTable(List<String> headers, List<List<String>> rows) {
    }

    private SbasParserUtil() {
    }

    static boolean looksLikeHtml(String text) {
        if (text == null) {
            return false;
        }
        String lower = text.stripLeading().toLowerCase(Locale.ROOT);
        return lower.startsWith("<!doctype html")
                || lower.startsWith("<html")
                || lower.startsWith("<head")
                || lower.startsWith("<body")
                || lower.startsWith("<div")
                || lower.startsWith("<table")
                || (lower.contains("<html") && lower.contains("</html>"));
    }

    static boolean isSpaOrJsShell(String html, boolean hasExpectedTableHeader) {
        if (html == null) {
            return false;
        }
        String lower = html.toLowerCase(Locale.ROOT);
        boolean hasSpaMarker = lower.contains("id=\"app\"")
                || lower.contains("id='app'")
                || lower.contains("id=\"root\"")
                || lower.contains("id='root'")
                || lower.contains("ng-app")
                || lower.contains("data-reactroot")
                || lower.contains("__next_data__")
                || lower.contains("__nuxt__")
                || lower.contains("<noscript")
                || lower.contains("enable javascript")
                || lower.contains("loading...");
        if (hasSpaMarker) {
            return true;
        }
        if (hasExpectedTableHeader) {
            return false;
        }
        // An HTML page with zero parsed entries and no recognizable table header is treated as a portal/JS shell.
        return !lower.contains("no active service notices") && !lower.contains("no service notices");
    }

    static List<HtmlTable> extractHtmlTables(String html) {
        if (html == null || html.isEmpty()) {
            return List.of();
        }
        List<HtmlTable> tables = new ArrayList<>();
        Matcher tableMatcher = TABLE_PATTERN.matcher(html);
        while (tableMatcher.find()) {
            String tableBody = tableMatcher.group(1);
            List<String> headers = List.of();
            List<List<String>> rows = new ArrayList<>();
            Matcher trMatcher = TR_PATTERN.matcher(tableBody);
            while (trMatcher.find()) {
                String rawRow = trMatcher.group(1);
                boolean hasTh = TH_PATTERN.matcher(rawRow).find();
                List<String> cells = new ArrayList<>();
                Matcher cellMatcher = CELL_PATTERN.matcher(rawRow);
                while (cellMatcher.find()) {
                    cells.add(stripTagsAndDecode(cellMatcher.group(1)));
                }
                if (cells.isEmpty()) {
                    continue;
                }
                if (hasTh && headers.isEmpty() && !rawRow.toLowerCase(Locale.ROOT).contains("<td")) {
                    headers = List.copyOf(cells);
                } else if (rawRow.toLowerCase(Locale.ROOT).contains("<td")) {
                    rows.add(List.copyOf(cells));
                }
            }
            if (!headers.isEmpty() || !rows.isEmpty()) {
                tables.add(new HtmlTable(headers, List.copyOf(rows)));
            }
        }
        return List.copyOf(tables);
    }

    static String stripTagsAndDecode(String fragment) {
        if (fragment == null || fragment.isEmpty()) {
            return "";
        }
        String text = fragment
                .replaceAll("<[^>]+>", " ")
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replaceAll("\\s+", " ")
                .trim();
        return text;
    }

    static Document parseSecureXml(String xml) throws Exception {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        dbf.setXIncludeAware(false);
        dbf.setExpandEntityReferences(false);
        return dbf.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
    }

    static String childText(Element parent, String... tags) {
        for (String tag : tags) {
            NodeList list = parent.getElementsByTagName(tag);
            if (list != null && list.getLength() > 0 && list.item(0).getTextContent() != null) {
                String text = list.item(0).getTextContent().trim();
                if (!text.isEmpty()) {
                    return text;
                }
            }
        }
        return "";
    }

    static long parseTimestampMillis(String raw) {
        if (raw == null || raw.isBlank()) {
            return 0L;
        }
        String trimmed = raw.trim();
        if (trimmed.matches("\\d{10,16}")) {
            try {
                long v = Long.parseLong(trimmed);
                return trimmed.length() <= 10 ? v * 1000L : v;
            } catch (NumberFormatException ignored) {
            }
        }
        try {
            return Instant.parse(trimmed).toEpochMilli();
        } catch (Exception ignored) {
        }
        try {
            return ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli();
        } catch (Exception ignored) {
        }
        try {
            return ZonedDateTime.parse(trimmed, DateTimeFormatter.ISO_DATE_TIME).toInstant().toEpochMilli();
        } catch (Exception ignored) {
        }
        for (DateTimeFormatter fmt : List.of(SPACE_UTC_SECONDS, SPACE_UTC_MINUTES, SLASH_UTC_SECONDS)) {
            try {
                return LocalDateTime.parse(trimmed, fmt).toInstant(ZoneOffset.UTC).toEpochMilli();
            } catch (Exception ignored) {
            }
        }
        try {
            return LocalDate.parse(trimmed, DateTimeFormatter.ISO_LOCAL_DATE)
                    .atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
        } catch (Exception ignored) {
        }
        return 0L;
    }

    static SbasGeoStatus classifyGeoStatus(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String upper = text.toUpperCase(Locale.ROOT).trim();
        if (upper.contains("TEST_DO_NOT_USE")
                || upper.contains("DO NOT USE")
                || upper.contains("DONT USE")
                || upper.contains("DON'T USE")
                || upper.contains("MT0")
                || upper.contains("MT 0")
                || upper.contains("COMMISSIONING")
                || upper.contains("IN TEST")
                || upper.contains("TEST MODE")
                || TEST_WORD_PATTERN.matcher(upper).find()) {
            return SbasGeoStatus.TEST_DO_NOT_USE;
        }
        if (upper.contains("NOT OPERATIONAL")
                || upper.contains("NON-OPERATIONAL")
                || upper.contains("NON OPERATIONAL")
                || upper.contains("OUT OF SERVICE")
                || upper.contains("UNHEALTHY")
                || upper.contains("UNUSABLE")
                || upper.contains("NOT USABLE")
                || upper.contains("UNAVAILABLE")
                || upper.contains("NOT AVAILABLE")
                || upper.contains("OFFLINE")
                || upper.contains("FAILED")
                || upper.contains("DISCONTINUED")) {
            return SbasGeoStatus.UNHEALTHY;
        }
        if (upper.contains("DEGRADED")
                || upper.contains("CAUTION")
                || upper.contains("PARTIAL")
                || upper.contains("LIMITED")) {
            return SbasGeoStatus.DEGRADED;
        }
        if (upper.contains("OPERATIONAL")
                || upper.contains("NOMINAL")
                || upper.contains("HEALTHY")
                || upper.contains("USABLE")
                || upper.contains("ACTIVE")
                || upper.contains("NORMAL")) {
            return SbasGeoStatus.OPERATIONAL;
        }
        if (upper.contains("UNKNOWN")) {
            return SbasGeoStatus.UNKNOWN;
        }
        return null;
    }

    static Integer extractSbasPrn(String text, boolean allowBarePrn) {
        if (text == null || text.isBlank()) {
            return null;
        }
        Matcher m = PRN_EXPLICIT_PATTERN.matcher(text);
        if (m.find()) {
            int prn = Integer.parseInt(m.group(1));
            if (prn >= 120 && prn <= 158) {
                return prn;
            }
        }
        if (allowBarePrn) {
            Matcher bare = PRN_BARE_PATTERN.matcher(text);
            if (bare.find()) {
                int prn = Integer.parseInt(bare.group(1));
                if (prn >= 120 && prn <= 158) {
                    return prn;
                }
            }
        }
        return null;
    }

    static String jsonStr(JsonObject obj, String... keys) {
        if (obj == null) {
            return "";
        }
        for (String key : keys) {
            if (obj.has(key) && !obj.get(key).isJsonNull()) {
                JsonElement el = obj.get(key);
                if (el.isJsonPrimitive()) {
                    return el.getAsString().trim();
                }
            }
        }
        return "";
    }

    static long jsonTimestamp(JsonObject obj, String... keys) {
        if (obj == null) {
            return 0L;
        }
        for (String key : keys) {
            if (obj.has(key) && !obj.get(key).isJsonNull()) {
                JsonElement el = obj.get(key);
                if (el.isJsonPrimitive()) {
                    if (el.getAsJsonPrimitive().isNumber()) {
                        return el.getAsLong();
                    }
                    long parsed = parseTimestampMillis(el.getAsString());
                    if (parsed != 0L) {
                        return parsed;
                    }
                }
            }
        }
        return 0L;
    }

    static String firstNonEmpty(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return "";
    }

    static JsonArray extractJsonArray(JsonElement root, String... keys) {
        if (root == null || root.isJsonNull()) {
            return null;
        }
        if (root.isJsonArray()) {
            return root.getAsJsonArray();
        }
        if (root.isJsonObject()) {
            JsonObject obj = root.getAsJsonObject();
            for (String key : keys) {
                if (obj.has(key) && obj.get(key).isJsonArray()) {
                    return obj.getAsJsonArray(key);
                }
            }
        }
        return null;
    }

    static int findColumnIndex(List<String> headers, String... keywords) {
        for (int i = 0; i < headers.size(); i++) {
            String h = headers.get(i).toLowerCase(Locale.ROOT);
            for (String kw : keywords) {
                if (h.contains(kw)) {
                    return i;
                }
            }
        }
        return -1;
    }

    static boolean hasHeaderMatching(List<String> headers, String... keywords) {
        return findColumnIndex(headers, keywords) >= 0;
    }

    static String cellAt(List<String> row, int idx) {
        return (idx >= 0 && idx < row.size()) ? row.get(idx) : "";
    }
}
