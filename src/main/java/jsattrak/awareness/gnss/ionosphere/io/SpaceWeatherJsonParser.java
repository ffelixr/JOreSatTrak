package jsattrak.awareness.gnss.ionosphere.io;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import jsattrak.awareness.gnss.ionosphere.SpaceWeatherPoint;
import jsattrak.awareness.gnss.ionosphere.SpaceWeatherSnapshot;

/**
 * Gson parser for NOAA SWPC space-weather JSON feeds ({@code noaa-planetary-k-index.json},
 * {@code kyoto-dst.json}, and {@code 10cm-flux-30-day.json}), supporting both header-row arrays
 * and object-array payloads.
 */
public final class SpaceWeatherJsonParser {

    private static final long SERIES_WINDOW_MS = 72L * 3_600_000L;

    private SpaceWeatherJsonParser() {
    }

    public static SpaceWeatherSnapshot parseCombined(
            String kpJson,
            String dstJson,
            String f107Json,
            long fetchedAtMillis) throws IOException {
        List<SpaceWeatherPoint> kpSeries = parseSeriesFeed(kpJson, "Kp",
                new String[]{"kp", "kp_index", "estimated_kp"});
        List<SpaceWeatherPoint> dstSeries = parseSeriesFeed(dstJson, "Dst",
                new String[]{"dst", "dst_nt"});
        List<SpaceWeatherPoint> f107Series = parseSeriesFeed(f107Json, "F10.7",
                new String[]{"flux", "f107", "f10_7", "f10.7", "adjusted_flux", "observed_flux"});

        if (kpSeries.isEmpty() && dstSeries.isEmpty() && f107Series.isEmpty()) {
            throw new IOException("No valid Kp, Dst, or F10.7 records found in space-weather payloads");
        }

        double latestKp = kpSeries.isEmpty() ? Double.NaN : kpSeries.get(kpSeries.size() - 1).value();
        double latestDst = dstSeries.isEmpty() ? Double.NaN : dstSeries.get(dstSeries.size() - 1).value();
        double latestF107 = f107Series.isEmpty() ? Double.NaN : f107Series.get(f107Series.size() - 1).value();

        int noaaGScale = SpaceWeatherSnapshot.noaaGScaleFromKp(latestKp);
        SpaceWeatherSnapshot.DisturbanceLevel level =
                SpaceWeatherSnapshot.classifyDisturbance(latestKp, latestDst);

        String kpLabel = kpSeries.isEmpty() ? "Unavailable" : "NOAA SWPC Kp";
        String dstLabel = dstSeries.isEmpty() ? "Unavailable" : "Kyoto Dst (SWPC)";
        String f107Label = f107Series.isEmpty() ? "Unavailable" : "NOAA SWPC F10.7";

        List<String> activeNames = new ArrayList<>(3);
        if (!kpSeries.isEmpty()) {
            activeNames.add("Kp");
        }
        if (!dstSeries.isEmpty()) {
            activeNames.add("Dst");
        }
        if (!f107Series.isEmpty()) {
            activeNames.add("F10.7");
        }
        String summary = "NOAA SWPC (" + String.join(", ", activeNames) + ")";

        return new SpaceWeatherSnapshot(
                fetchedAtMillis,
                latestKp,
                noaaGScale,
                latestDst,
                latestF107,
                trimToWindow(kpSeries),
                trimToWindow(dstSeries),
                level,
                summary,
                kpLabel,
                dstLabel,
                f107Label);
    }

    private static List<SpaceWeatherPoint> parseSeriesFeed(
            String json,
            String feedLabel,
            String[] valueKeys) throws IOException {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        JsonArray array;
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (!parsed.isJsonArray()) {
                throw new IOException("Expected JSON array for " + feedLabel + " feed");
            }
            array = parsed.getAsJsonArray();
        } catch (JsonParseException e) {
            throw new IOException("Malformed JSON in " + feedLabel + " feed: " + e.getMessage(), e);
        }

        if (array.isEmpty()) {
            return List.of();
        }

        List<SpaceWeatherPoint> points = new ArrayList<>();
        JsonElement first = array.get(0);
        if (first.isJsonArray()) {
            parseHeaderRowArray(array, valueKeys, points);
        } else if (first.isJsonObject()) {
            parseObjectArray(array, valueKeys, points);
        } else {
            throw new IOException("Unsupported element type in " + feedLabel + " JSON array");
        }

        points.sort(Comparator.comparingLong(SpaceWeatherPoint::epochMillis));
        return points;
    }

    private static void parseHeaderRowArray(
            JsonArray array,
            String[] valueKeys,
            List<SpaceWeatherPoint> out) {
        JsonArray header = array.get(0).getAsJsonArray();
        Map<String, Integer> colIndex = new HashMap<>();
        for (int i = 0; i < header.size(); i++) {
            JsonElement col = header.get(i);
            if (col != null && !col.isJsonNull()) {
                colIndex.put(col.getAsString().trim().toLowerCase(Locale.US), i);
            }
        }
        int timeCol = findCol(colIndex, new String[]{"time_tag", "time", "timestamp"});
        int valCol = findCol(colIndex, valueKeys);
        if (timeCol < 0 || valCol < 0) {
            return;
        }

        for (int r = 1; r < array.size(); r++) {
            if (!array.get(r).isJsonArray()) {
                continue;
            }
            JsonArray row = array.get(r).getAsJsonArray();
            if (timeCol >= row.size() || valCol >= row.size()) {
                continue;
            }
            Long ts = parseTimeElement(row.get(timeCol));
            Double val = parseDoubleElement(row.get(valCol));
            if (ts != null && val != null) {
                out.add(new SpaceWeatherPoint(ts, val));
            }
        }
    }

    private static void parseObjectArray(
            JsonArray array,
            String[] valueKeys,
            List<SpaceWeatherPoint> out) {
        for (JsonElement elem : array) {
            if (!elem.isJsonObject()) {
                continue;
            }
            JsonObject obj = elem.getAsJsonObject();
            Long ts = findTimestampField(obj, "time_tag", "time", "timestamp");
            Double val = findDoubleField(obj, valueKeys);
            if (ts != null && val != null) {
                out.add(new SpaceWeatherPoint(ts, val));
            }
        }
    }

    private static int findCol(Map<String, Integer> colIndex, String[] candidates) {
        for (String key : candidates) {
            Integer idx = colIndex.get(key.toLowerCase(Locale.US));
            if (idx != null) {
                return idx;
            }
        }
        return -1;
    }

    private static Long findTimestampField(JsonObject obj, String... candidates) {
        for (String key : candidates) {
            for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(key)) {
                    Long ts = parseTimeElement(entry.getValue());
                    if (ts != null) {
                        return ts;
                    }
                }
            }
        }
        return null;
    }

    private static Double findDoubleField(JsonObject obj, String[] candidates) {
        for (String key : candidates) {
            for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(key)) {
                    Double v = parseDoubleElement(entry.getValue());
                    if (v != null) {
                        return v;
                    }
                }
            }
        }
        return null;
    }

    private static Long parseTimeElement(JsonElement el) {
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) {
            return null;
        }
        if (el.getAsJsonPrimitive().isNumber()) {
            return el.getAsLong();
        }
        return GloTecGeoJsonParser.parseIsoTimestamp(el.getAsString());
    }

    private static Double parseDoubleElement(JsonElement el) {
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) {
            return null;
        }
        try {
            double v = el.getAsDouble();
            return Double.isFinite(v) ? v : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static List<SpaceWeatherPoint> trimToWindow(List<SpaceWeatherPoint> points) {
        if (points.size() <= 1) {
            return points;
        }
        long latest = points.get(points.size() - 1).epochMillis();
        long cutoff = latest - SERIES_WINDOW_MS;
        List<SpaceWeatherPoint> trimmed = new ArrayList<>(points.size());
        for (SpaceWeatherPoint p : points) {
            if (p.epochMillis() >= cutoff) {
                trimmed.add(p);
            }
        }
        return trimmed;
    }
}
