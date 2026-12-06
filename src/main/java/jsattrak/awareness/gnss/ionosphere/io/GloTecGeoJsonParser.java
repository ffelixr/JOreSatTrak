package jsattrak.awareness.gnss.ionosphere.io;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import jsattrak.awareness.gnss.ionosphere.IonosphereDataset;
import jsattrak.awareness.gnss.ionosphere.IonosphereGridEpoch;
import jsattrak.awareness.gnss.ionosphere.IonosphereProductType;

/**
 * Gson parser for NOAA SWPC GloTEC 2D GeoJSON ({@code FeatureCollection} with {@code tec},
 * {@code anomaly}, {@code quality_flag}, and {@code time}) supporting Point and Polygon centroids.
 */
public final class GloTecGeoJsonParser {

    public static final String ANOMALY_BASELINE_LABEL = "30-day median (NOAA GloTEC)";

    private static final double DEFAULT_DLAT_DEG = 2.5;
    private static final double DEFAULT_DLON_DEG = 5.0;
    private static final double SENTINEL_THRESHOLD = 9000.0;

    private GloTecGeoJsonParser() {
    }

    /**
     * Parses a single NOAA SWPC GloTEC GeoJSON {@code FeatureCollection} frame into an
     * {@link IonosphereGridEpoch}.
     */
    public static IonosphereGridEpoch parseEpoch(String json) throws IOException {
        if (json == null || json.isBlank()) {
            throw new IOException("GloTEC GeoJSON payload is empty");
        }
        JsonObject root;
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (!parsed.isJsonObject()) {
                throw new IOException("GloTEC GeoJSON root is not a JSON object");
            }
            root = parsed.getAsJsonObject();
        } catch (JsonParseException e) {
            throw new IOException("Invalid GloTEC GeoJSON: " + e.getMessage(), e);
        }
        return parseEpochObject(root);
    }

    private static IonosphereGridEpoch parseEpochObject(JsonObject root) throws IOException {

        JsonArray features = root.has("features") && root.get("features").isJsonArray()
                ? root.getAsJsonArray("features") : null;
        if (features == null || features.isEmpty()) {
            throw new IOException("GloTEC GeoJSON contains no features");
        }

        Long topLevelEpoch = parseTimestampOrNull(root, "time", "time_tag");
        Long featureEpoch = null;

        List<FeatureCell> cells = new ArrayList<>(features.size());
        TreeSet<Long> latKeys = new TreeSet<>();
        TreeSet<Long> lonKeys = new TreeSet<>();
        boolean anyAnomaly = false;

        for (JsonElement elem : features) {
            if (!elem.isJsonObject()) {
                continue;
            }
            JsonObject feat = elem.getAsJsonObject();
            double[] latLon = extractCentroidLatLon(feat.get("geometry"));
            if (latLon == null) {
                continue;
            }
            double lat = latLon[0];
            double lon = normalizeLon(latLon[1]);

            JsonObject props = feat.has("properties") && feat.get("properties").isJsonObject()
                    ? feat.getAsJsonObject("properties") : null;
            if (props == null) {
                continue;
            }
            if (featureEpoch == null) {
                featureEpoch = parseTimestampOrNull(props, "time", "time_tag");
            }

            float tec = readMetricFloat(props, "tec");
            float anomaly = readMetricFloat(props, "anomaly");
            if (Float.isFinite(anomaly)) {
                anyAnomaly = true;
            }

            long latKey = Math.round(lat * 10000.0);
            long lonKey = Math.round(lon * 10000.0);
            latKeys.add(latKey);
            lonKeys.add(lonKey);
            cells.add(new FeatureCell(lat, lon, tec, anomaly));
        }

        if (cells.isEmpty()) {
            throw new IOException("GloTEC GeoJSON contained no valid spatial features");
        }

        Long epochMillis = featureEpoch != null ? featureEpoch : topLevelEpoch;
        if (epochMillis == null) {
            throw new IOException("GloTEC GeoJSON is missing feature or root 'time' timestamp");
        }

        double[] latAxis = inferAxis(latKeys, DEFAULT_DLAT_DEG);
        double[] lonAxis = inferAxis(lonKeys, DEFAULT_DLON_DEG);

        double latStart = latAxis[0];
        double latEnd = latAxis[1];
        double dlat = latAxis[2];
        double lonStart = lonAxis[0];
        double lonEnd = lonAxis[1];
        double dlon = lonAxis[2];

        int nLat = (int) Math.round((latEnd - latStart) / dlat) + 1;
        int nLon = (int) Math.round((lonEnd - lonStart) / dlon) + 1;
        if (nLat <= 0 || nLon <= 0 || nLat > 2000 || nLon > 2000) {
            throw new IOException("Invalid inferred GloTEC grid dimensions: " + nLat + "x" + nLon);
        }

        float[][] vtecGrid = new float[nLat][nLon];
        for (float[] row : vtecGrid) {
            Arrays.fill(row, Float.NaN);
        }
        float[][] anomGrid = anyAnomaly ? new float[nLat][nLon] : null;
        if (anomGrid != null) {
            for (float[] row : anomGrid) {
                Arrays.fill(row, Float.NaN);
            }
        }

        for (FeatureCell cell : cells) {
            int i = (int) Math.round((cell.lat - latStart) / dlat);
            int j = (int) Math.round((cell.lon - lonStart) / dlon);
            if (i >= 0 && i < nLat && j >= 0 && j < nLon) {
                vtecGrid[i][j] = cell.tec;
                if (anomGrid != null) {
                    anomGrid[i][j] = cell.anomaly;
                }
            }
        }

        return new IonosphereGridEpoch(
                epochMillis,
                latStart, latEnd, dlat,
                lonStart, lonEnd, dlon,
                IonosphereGridEpoch.DEFAULT_SHELL_HEIGHT_KM,
                vtecGrid,
                null,
                anomGrid);
    }

    /**
     * Parses a series of GloTEC GeoJSON frames into a chronologically sorted {@link IonosphereDataset}.
     */
    public static IonosphereDataset parseSeries(
            List<String> jsonFrames,
            String sourceName,
            String resolvedUri) throws IOException {
        return parseSeries(jsonFrames, sourceName, resolvedUri, System.currentTimeMillis());
    }

    public static IonosphereDataset parseSeries(
            List<String> jsonFrames,
            String sourceName,
            String resolvedUri,
            long fetchedAtMillis) throws IOException {
        if (jsonFrames == null || jsonFrames.isEmpty()) {
            throw new IOException("No GloTEC GeoJSON frames provided");
        }
        List<IonosphereGridEpoch> epochs = new ArrayList<>(jsonFrames.size());
        for (String frame : jsonFrames) {
            if (frame == null || frame.isBlank()) {
                continue;
            }
            String trimmed = frame.trim();
            if (trimmed.startsWith("[")) {
                unwrapArrayFrame(trimmed, epochs);
            } else {
                epochs.add(parseEpoch(trimmed));
            }
        }
        if (epochs.isEmpty()) {
            throw new IOException("All provided GloTEC GeoJSON frames were blank");
        }
        String resolvedSource = (sourceName != null && !sourceName.isBlank())
                ? sourceName : IonosphereProductType.GLOTEC_LIVE.getDisplayName();
        return new IonosphereDataset(
                epochs,
                IonosphereProductType.GLOTEC_LIVE,
                resolvedSource,
                resolvedUri,
                fetchedAtMillis,
                IonosphereGridEpoch.DEFAULT_SHELL_HEIGHT_KM,
                IonosphereDataset.DEFAULT_EARTH_RADIUS_KM,
                ANOMALY_BASELINE_LABEL,
                List.of(),
                List.of(),
                false);
    }

    private static void unwrapArrayFrame(String jsonArrayText, List<IonosphereGridEpoch> epochs)
            throws IOException {
        JsonArray arr;
        try {
            JsonElement parsed = JsonParser.parseString(jsonArrayText);
            if (!parsed.isJsonArray()) {
                return;
            }
            arr = parsed.getAsJsonArray();
        } catch (JsonParseException e) {
            throw new IOException("Invalid GloTEC JSON array: " + e.getMessage(), e);
        }
        for (JsonElement elem : arr) {
            if (elem == null || !elem.isJsonObject()) {
                continue;
            }
            JsonObject obj = elem.getAsJsonObject();
            if (isFeatureCollectionObject(obj)) {
                epochs.add(parseEpochObject(obj));
            }
        }
    }

    private static boolean isFeatureCollectionObject(JsonObject obj) {
        if (obj.has("type") && obj.get("type").isJsonPrimitive()
                && "FeatureCollection".equalsIgnoreCase(obj.get("type").getAsString())) {
            return obj.has("features") && obj.get("features").isJsonArray();
        }
        return obj.has("features") && obj.get("features").isJsonArray();
    }

    private static double[] inferAxis(TreeSet<Long> sortedKeys, double defaultStep) {
        double start = sortedKeys.first() / 10000.0;
        double end = sortedKeys.last() / 10000.0;
        if (sortedKeys.size() < 2) {
            return new double[]{start, end, defaultStep};
        }
        double minDiff = Double.POSITIVE_INFINITY;
        Long prev = null;
        for (Long k : sortedKeys) {
            if (prev != null) {
                double diff = (k - prev) / 10000.0;
                if (diff > 1e-4 && diff < minDiff) {
                    minDiff = diff;
                }
            }
            prev = k;
        }
        double step = Double.isFinite(minDiff) ? minDiff : defaultStep;
        return new double[]{start, end, step};
    }

    private static double[] extractCentroidLatLon(JsonElement geomElem) {
        if (geomElem == null || !geomElem.isJsonObject()) {
            return null;
        }
        JsonObject geom = geomElem.getAsJsonObject();
        String type = geom.has("type") && !geom.get("type").isJsonNull()
                ? geom.get("type").getAsString() : "";
        JsonArray coords = geom.has("coordinates") && geom.get("coordinates").isJsonArray()
                ? geom.getAsJsonArray("coordinates") : null;
        if (coords == null || coords.isEmpty()) {
            return null;
        }
        if ("Point".equalsIgnoreCase(type)) {
            if (coords.size() < 2) {
                return null;
            }
            return new double[]{coords.get(1).getAsDouble(), coords.get(0).getAsDouble()};
        }
        if ("Polygon".equalsIgnoreCase(type)) {
            JsonElement ringElem = coords.get(0);
            return ringElem.isJsonArray() ? ringCentroid(ringElem.getAsJsonArray()) : null;
        }
        if ("MultiPolygon".equalsIgnoreCase(type)) {
            JsonElement polyElem = coords.get(0);
            if (polyElem.isJsonArray() && !polyElem.getAsJsonArray().isEmpty()) {
                JsonElement ringElem = polyElem.getAsJsonArray().get(0);
                return ringElem.isJsonArray() ? ringCentroid(ringElem.getAsJsonArray()) : null;
            }
        }
        return null;
    }

    private static double[] ringCentroid(JsonArray ring) {
        int n = ring.size();
        if (n == 0) {
            return null;
        }
        // GeoJSON polygon rings repeat the first vertex at the end; exclude closing duplicate
        int count = n;
        if (n > 1) {
            JsonArray first = ring.get(0).getAsJsonArray();
            JsonArray last = ring.get(n - 1).getAsJsonArray();
            if (first.size() >= 2 && last.size() >= 2
                    && Math.abs(first.get(0).getAsDouble() - last.get(0).getAsDouble()) < 1e-6
                    && Math.abs(first.get(1).getAsDouble() - last.get(1).getAsDouble()) < 1e-6) {
                count = n - 1;
            }
        }
        double sumLon = 0.0;
        double sumLat = 0.0;
        for (int i = 0; i < count; i++) {
            JsonArray pt = ring.get(i).getAsJsonArray();
            if (pt.size() < 2) {
                return null;
            }
            sumLon += pt.get(0).getAsDouble();
            sumLat += pt.get(1).getAsDouble();
        }
        return new double[]{sumLat / count, sumLon / count};
    }

    private static float readMetricFloat(JsonObject props, String key) {
        if (!props.has(key) || props.get(key).isJsonNull()) {
            return Float.NaN;
        }
        try {
            double v = props.get(key).getAsDouble();
            if (!Double.isFinite(v) || Math.abs(v) >= SENTINEL_THRESHOLD) {
                return Float.NaN;
            }
            return (float) v;
        } catch (RuntimeException e) {
            return Float.NaN;
        }
    }

    private static Long parseTimestampOrNull(JsonObject obj, String... keys) {
        for (String key : keys) {
            if (obj.has(key) && !obj.get(key).isJsonNull()) {
                JsonElement el = obj.get(key);
                if (el.isJsonPrimitive()) {
                    if (el.getAsJsonPrimitive().isNumber()) {
                        return el.getAsLong();
                    }
                    Long parsed = parseIsoTimestamp(el.getAsString());
                    if (parsed != null) {
                        return parsed;
                    }
                }
            }
        }
        return null;
    }

    static Long parseIsoTimestamp(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String s = raw.trim();
        try {
            return Instant.parse(s).toEpochMilli();
        } catch (RuntimeException ignored) {
        }
        try {
            return OffsetDateTime.parse(s).toInstant().toEpochMilli();
        } catch (RuntimeException ignored) {
        }
        try {
            String normalized = s.replace(' ', 'T');
            return LocalDateTime.parse(normalized, DateTimeFormatter.ISO_LOCAL_DATE_TIME)
                    .toInstant(ZoneOffset.UTC)
                    .toEpochMilli();
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    private static double normalizeLon(double lonDeg) {
        if (lonDeg > 180.0) {
            return (((lonDeg + 180.0) % 360.0) + 360.0) % 360.0 - 180.0;
        }
        return lonDeg;
    }

    private record FeatureCell(double lat, double lon, float tec, float anomaly) {
    }
}
