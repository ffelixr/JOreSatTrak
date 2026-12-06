package jsattrak.awareness.gnss.ionosphere.io;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import jsattrak.awareness.gnss.GnssConstellation;
import jsattrak.awareness.gnss.ionosphere.IonosphereDataset;
import jsattrak.awareness.gnss.ionosphere.IonosphereGridEpoch;
import jsattrak.awareness.gnss.ionosphere.IonosphereProductType;
import jsattrak.awareness.gnss.ionosphere.ReceiverDcbEntry;
import jsattrak.awareness.gnss.ionosphere.SatelliteDcbEntry;

/**
 * Streaming IONEX 1.0 / 1.1 parser supporting global VTEC and RMS maps, ascending or descending
 * latitudes, {@code 9999} missing sentinels, satellite/receiver differential code biases, and
 * diurnal zonal median anomaly derivation.
 */
public final class IonexParser {

    public static final String ANOMALY_BASELINE_LABEL = "Diurnal zonal median (IONEX)";

    private static final int MISSING_SENTINEL = 9999;
    private static final double HOURS_PER_DAY = 24.0;
    private static final long MILLIS_PER_DAY = 86_400_000L;
    private static final Pattern NUMBER_PATTERN = Pattern.compile("[+-]?\\d+(?:\\.\\d+)?");
    private static final Pattern INT_PATTERN = Pattern.compile("[+-]?\\d+");

    private IonexParser() {
    }

    public static IonosphereDataset parse(
            byte[] raw,
            String fileName,
            IonosphereProductType type,
            String sourceName,
            String resolvedUri) throws IOException {
        return parse(raw, fileName, type, sourceName, resolvedUri, System.currentTimeMillis());
    }

    public static IonosphereDataset parse(
            byte[] raw,
            String fileName,
            IonosphereProductType type,
            String sourceName,
            String resolvedUri,
            long fetchedAtMillis) throws IOException {
        String safeName = (fileName != null && !fileName.isBlank()) ? fileName : "ionex.inx";
        byte[] decoded = IonexCompressionUtil.decompressIfNeeded(raw, safeName);

        IonosphereProductType productType = type != null ? type : IonosphereProductType.LOCAL_IONEX;
        String resolvedSource = (sourceName != null && !sourceName.isBlank())
                ? sourceName : productType.getDisplayName();

        boolean sawIonexHeader = false;
        boolean inHeader = true;
        boolean inDcbAux = false;

        int headerExponent = -1;
        double baseRadiusKm = IonosphereDataset.DEFAULT_EARTH_RADIUS_KM;
        double shellHeightKm = IonosphereGridEpoch.DEFAULT_SHELL_HEIGHT_KM;
        Double headerLat1 = null;
        Double headerLat2 = null;
        Double headerDlat = null;
        Double headerLon1 = null;
        Double headerLon2 = null;
        Double headerDlon = null;

        List<SatelliteDcbEntry> satDcbs = new ArrayList<>();
        List<ReceiverDcbEntry> rcvDcbs = new ArrayList<>();

        Map<Long, ParsedMap> tecMaps = new LinkedHashMap<>();
        Map<Long, ParsedMap> rmsMaps = new LinkedHashMap<>();

        MapBuilder activeMap = null;
        boolean skippingHgtMap = false;

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new ByteArrayInputStream(decoded), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String label = labelAt60(line);
                String data = dataPrefix60(line);

                if (inHeader) {
                    if ("IONEX VERSION / TYPE".equals(label)) {
                        sawIonexHeader = true;
                    } else if ("BASE RADIUS".equals(label)) {
                        List<Double> nums = extractDoubles(data);
                        if (!nums.isEmpty() && nums.get(0) > 0.0) {
                            baseRadiusKm = nums.get(0);
                        }
                    } else if ("HGT1 / HGT2 / DHGT".equals(label)) {
                        List<Double> nums = extractDoubles(data);
                        if (!nums.isEmpty() && nums.get(0) > 0.0) {
                            shellHeightKm = nums.get(0);
                        }
                    } else if ("LAT1 / LAT2 / DLAT".equals(label)) {
                        List<Double> nums = extractDoubles(data);
                        if (nums.size() >= 3 && nums.get(2) != 0.0) {
                            headerLat1 = nums.get(0);
                            headerLat2 = nums.get(1);
                            headerDlat = nums.get(2);
                        }
                    } else if ("LON1 / LON2 / DLON".equals(label)) {
                        List<Double> nums = extractDoubles(data);
                        if (nums.size() >= 3 && nums.get(2) != 0.0) {
                            headerLon1 = nums.get(0);
                            headerLon2 = nums.get(1);
                            headerDlon = nums.get(2);
                        }
                    } else if ("EXPONENT".equals(label)) {
                        List<Integer> ints = extractInts(data);
                        if (!ints.isEmpty()) {
                            headerExponent = ints.get(0);
                        }
                    } else if ("START OF AUX DATA".equals(label)) {
                        inDcbAux = data.toUpperCase(Locale.US).contains("DIFFERENTIAL CODE BIASES");
                    } else if ("END OF AUX DATA".equals(label)) {
                        inDcbAux = false;
                    } else if ("PRN / BIAS / RMS".equals(label) && inDcbAux) {
                        SatelliteDcbEntry entry = parseSatelliteDcbLine(data);
                        if (entry != null) {
                            satDcbs.add(entry);
                        }
                    } else if ("STATION / BIAS / RMS".equals(label) && inDcbAux) {
                        ReceiverDcbEntry entry = parseReceiverDcbLine(data);
                        if (entry != null) {
                            rcvDcbs.add(entry);
                        }
                    } else if ("END OF HEADER".equals(label)) {
                        sawIonexHeader = true;
                        inHeader = false;
                        inDcbAux = false;
                    } else if ("START OF TEC MAP".equals(label)) {
                        // Tolerate files missing explicit END OF HEADER
                        inHeader = false;
                        activeMap = new MapBuilder(false, headerExponent);
                    }
                    continue;
                }

                if (skippingHgtMap) {
                    if ("END OF HGT MAP".equals(label)) {
                        skippingHgtMap = false;
                    }
                    continue;
                }

                if ("START OF TEC MAP".equals(label)) {
                    activeMap = new MapBuilder(false, headerExponent);
                } else if ("START OF RMS MAP".equals(label)) {
                    activeMap = new MapBuilder(true, headerExponent);
                } else if ("START OF HGT MAP".equals(label)) {
                    activeMap = null;
                    skippingHgtMap = true;
                } else if ("END OF TEC MAP".equals(label) || "END OF RMS MAP".equals(label)) {
                    if (activeMap != null) {
                        ParsedMap built = activeMap.build(
                                headerLat1, headerLat2, headerDlat,
                                headerLon1, headerLon2, headerDlon,
                                safeName);
                        if (built != null) {
                            if (activeMap.isRms) {
                                rmsMaps.put(built.epochMillis, built);
                            } else {
                                tecMaps.put(built.epochMillis, built);
                            }
                        }
                        activeMap = null;
                    }
                } else if ("END OF FILE".equals(label)) {
                    break;
                } else if (activeMap != null) {
                    if ("EPOCH OF CURRENT MAP".equals(label)) {
                        activeMap.epochMillis = parseEpochMillis(data, safeName);
                    } else if ("EXPONENT".equals(label)) {
                        List<Integer> ints = extractInts(data);
                        if (!ints.isEmpty()) {
                            activeMap.exponent = ints.get(0);
                        }
                    } else if ("LAT/LON1/LON2/DLON/H".equals(label)) {
                        List<Double> nums = extractDoubles(data);
                        if (nums.size() < 4) {
                            throw new IOException("Malformed LAT/LON1/LON2/DLON/H record in '" + safeName + "': " + line);
                        }
                        double rowLat = nums.get(0);
                        double rowLon1 = nums.get(1);
                        double rowLon2 = nums.get(2);
                        double rowDlon = nums.get(3);
                        if (nums.size() >= 5 && nums.get(4) > 0.0 && shellHeightKm == IonosphereGridEpoch.DEFAULT_SHELL_HEIGHT_KM) {
                            shellHeightKm = nums.get(4);
                        }
                        activeMap.startRow(rowLat, rowLon1, rowLon2, rowDlon);
                    } else if (label.isEmpty()) {
                        activeMap.appendValues(line);
                    }
                }
            }
        }

        if (!sawIonexHeader || tecMaps.isEmpty()) {
            throw new IOException("No valid IONEX TEC maps found in '" + safeName + "'");
        }

        List<ParsedMap> sortedTec = new ArrayList<>(tecMaps.values());
        sortedTec.sort(Comparator.comparingLong(m -> m.epochMillis));

        List<float[][]> anomalies = computeDiurnalZonalAnomalies(sortedTec);
        List<IonosphereGridEpoch> epochs = new ArrayList<>(sortedTec.size());
        for (int idx = 0; idx < sortedTec.size(); idx++) {
            ParsedMap tec = sortedTec.get(idx);
            ParsedMap rms = rmsMaps.get(tec.epochMillis);
            float[][] rmsGrid = (rms != null
                    && rms.grid.length == tec.grid.length
                    && rms.grid[0].length == tec.grid[0].length)
                    ? rms.grid : null;
            epochs.add(new IonosphereGridEpoch(
                    tec.epochMillis,
                    tec.latStartDeg,
                    tec.latEndDeg,
                    tec.dlatDeg,
                    tec.lonStartDeg,
                    tec.lonEndDeg,
                    tec.dlonDeg,
                    shellHeightKm,
                    tec.grid,
                    rmsGrid,
                    anomalies.get(idx)));
        }

        return new IonosphereDataset(
                epochs,
                productType,
                resolvedSource,
                resolvedUri,
                fetchedAtMillis,
                shellHeightKm,
                baseRadiusKm,
                ANOMALY_BASELINE_LABEL,
                satDcbs,
                rcvDcbs,
                false);
    }

    /**
     * Computes diurnal zonal median anomalies across all epochs in the IONEX dataset by
     * binning finite VTEC cells by {@code (latIdx, floor((utcHour + lon / 15.0) mod 24))}.
     */
    private static List<float[][]> computeDiurnalZonalAnomalies(List<ParsedMap> maps) {
        ParsedMap ref = maps.get(0);
        int nLat = ref.grid.length;
        int nLon = ref.grid[0].length;

        @SuppressWarnings("unchecked")
        List<Float>[][] bins = new List[nLat][24];
        for (int i = 0; i < nLat; i++) {
            for (int b = 0; b < 24; b++) {
                bins[i][b] = new ArrayList<>();
            }
        }

        for (ParsedMap map : maps) {
            if (map.grid.length != nLat || map.grid[0].length != nLon) {
                continue;
            }
            double utcHour = Math.floorMod(map.epochMillis, MILLIS_PER_DAY) / 3_600_000.0;
            for (int i = 0; i < nLat; i++) {
                for (int j = 0; j < nLon; j++) {
                    float val = map.grid[i][j];
                    if (Float.isFinite(val)) {
                        double lon = map.lonStartDeg + j * map.dlonDeg;
                        int lstBin = localSolarHourBin(utcHour, lon);
                        bins[i][lstBin].add(val);
                    }
                }
            }
        }

        double[][] medians = new double[nLat][24];
        for (int i = 0; i < nLat; i++) {
            for (int b = 0; b < 24; b++) {
                medians[i][b] = median(bins[i][b]);
            }
        }

        List<float[][]> result = new ArrayList<>(maps.size());
        for (ParsedMap map : maps) {
            int rows = map.grid.length;
            int cols = map.grid[0].length;
            float[][] anom = new float[rows][cols];
            double utcHour = Math.floorMod(map.epochMillis, MILLIS_PER_DAY) / 3_600_000.0;
            for (int i = 0; i < rows; i++) {
                for (int j = 0; j < cols; j++) {
                    float val = map.grid[i][j];
                    if (Float.isFinite(val) && i < nLat) {
                        double lon = map.lonStartDeg + j * map.dlonDeg;
                        int lstBin = localSolarHourBin(utcHour, lon);
                        double med = medians[i][lstBin];
                        anom[i][j] = Double.isFinite(med) ? (float) (val - med) : Float.NaN;
                    } else {
                        anom[i][j] = Float.NaN;
                    }
                }
            }
            result.add(anom);
        }
        return result;
    }

    private static int localSolarHourBin(double utcHour, double lonDeg) {
        double lst = (((utcHour + lonDeg / 15.0) % HOURS_PER_DAY) + HOURS_PER_DAY) % HOURS_PER_DAY;
        return Math.floorMod((int) Math.floor(lst), 24);
    }

    private static double median(List<Float> values) {
        int n = values.size();
        if (n == 0) {
            return Double.NaN;
        }
        float[] sorted = new float[n];
        for (int i = 0; i < n; i++) {
            sorted[i] = values.get(i);
        }
        Arrays.sort(sorted);
        if ((n & 1) == 1) {
            return sorted[n / 2];
        }
        return 0.5 * (sorted[n / 2 - 1] + sorted[n / 2]);
    }

    private static SatelliteDcbEntry parseSatelliteDcbLine(String data) {
        String trimmed = data.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        String[] tokens = trimmed.split("\\s+");
        if (tokens.length < 2) {
            return null;
        }
        String prn;
        int numIdx;
        if (tokens[0].length() == 1 && tokens.length >= 3 && tokens[1].matches("\\d{1,2}")) {
            prn = tokens[0].toUpperCase(Locale.US) + String.format(Locale.US, "%02d", Integer.parseInt(tokens[1]));
            numIdx = 2;
        } else {
            prn = tokens[0].toUpperCase(Locale.US);
            numIdx = 1;
        }
        if (numIdx >= tokens.length) {
            return null;
        }
        Double bias = tryParseDouble(tokens[numIdx]);
        if (bias == null) {
            return null;
        }
        double rms = (numIdx + 1 < tokens.length && tryParseDouble(tokens[numIdx + 1]) != null)
                ? tryParseDouble(tokens[numIdx + 1]) : 0.0;
        GnssConstellation constellation = GnssConstellation.fromPrefix(prn.charAt(0));
        return new SatelliteDcbEntry(prn, constellation, bias, rms);
    }

    private static ReceiverDcbEntry parseReceiverDcbLine(String data) {
        String trimmed = data.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        String[] tokens = trimmed.split("\\s+");
        if (tokens.length < 2) {
            return null;
        }
        // Last two numeric tokens are bias and rms (or last one if rms omitted)
        int lastIdx = tokens.length - 1;
        Double lastNum = tryParseDouble(tokens[lastIdx]);
        if (lastNum == null) {
            return null;
        }
        Double prevNum = (lastIdx - 1 >= 1) ? tryParseDouble(tokens[lastIdx - 1]) : null;
        double biasNs;
        double rmsNs;
        if (prevNum != null) {
            biasNs = prevNum;
            rmsNs = lastNum;
        } else {
            biasNs = lastNum;
            rmsNs = 0.0;
        }

        GnssConstellation constellation = null;
        String stationCode;
        if (tokens[0].length() == 1 && tokens.length >= 3) {
            constellation = GnssConstellation.fromPrefix(tokens[0].charAt(0));
            stationCode = tokens[1];
        } else {
            stationCode = tokens[0];
        }
        return new ReceiverDcbEntry(stationCode, constellation, biasNs, rmsNs);
    }

    static String labelAt60(String line) {
        if (line == null || line.length() <= 60) {
            return "";
        }
        String candidate = line.substring(60, Math.min(line.length(), 80)).trim();
        if (candidate.isEmpty()) {
            return "";
        }
        for (int i = 0; i < candidate.length(); i++) {
            if (Character.isLetter(candidate.charAt(i))) {
                return candidate;
            }
        }
        return "";
    }

    static String dataPrefix60(String line) {
        if (line == null) {
            return "";
        }
        return line.substring(0, Math.min(line.length(), 60));
    }

    static List<Double> extractDoubles(String text) {
        List<Double> result = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return result;
        }
        Matcher m = NUMBER_PATTERN.matcher(text);
        while (m.find()) {
            result.add(Double.parseDouble(m.group()));
        }
        return result;
    }

    static List<Integer> extractInts(String text) {
        List<Integer> result = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return result;
        }
        Matcher m = INT_PATTERN.matcher(text);
        while (m.find()) {
            result.add(Integer.parseInt(m.group()));
        }
        return result;
    }

    static long parseEpochMillis(String data, String fileName) throws IOException {
        List<Integer> nums = extractInts(data);
        if (nums.size() < 6) {
            throw new IOException("Malformed IONEX epoch in '" + fileName + "': " + data.trim());
        }
        try {
            int year = nums.get(0);
            int month = nums.get(1);
            int day = nums.get(2);
            int hour = nums.get(3);
            int minute = nums.get(4);
            int second = nums.get(5);
            // IONEX sometimes encodes 24:00:00 as end-of-day
            if (hour == 24 && minute == 0 && second == 0) {
                return ZonedDateTime.of(year, month, day, 0, 0, 0, 0, ZoneOffset.UTC)
                        .plusDays(1)
                        .toInstant()
                        .toEpochMilli();
            }
            return Instant.from(ZonedDateTime.of(year, month, day, hour, minute, second, 0, ZoneOffset.UTC))
                    .toEpochMilli();
        } catch (RuntimeException e) {
            throw new IOException("Invalid IONEX epoch fields in '" + fileName + "': " + data.trim(), e);
        }
    }

    private static Double tryParseDouble(String token) {
        try {
            double v = Double.parseDouble(token);
            return Double.isFinite(v) ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private record ParsedRow(double latDeg, double lon1Deg, double lon2Deg, double dlonDeg, float[] values) {
    }

    private record ParsedMap(
            long epochMillis,
            double latStartDeg,
            double latEndDeg,
            double dlatDeg,
            double lonStartDeg,
            double lonEndDeg,
            double dlonDeg,
            float[][] grid) {
    }

    private static final class MapBuilder {
        final boolean isRms;
        int exponent;
        Long epochMillis;
        final List<ParsedRow> rows = new ArrayList<>();

        private double curLat;
        private double curLon1;
        private double curLon2;
        private double curDlon;
        private float[] curRowValues;
        private int curRowCount;

        MapBuilder(boolean isRms, int exponent) {
            this.isRms = isRms;
            this.exponent = exponent;
        }

        void startRow(double lat, double lon1, double lon2, double dlon) {
            flushRow();
            this.curLat = lat;
            this.curLon1 = lon1;
            this.curLon2 = lon2;
            this.curDlon = dlon;
            int nLon = (dlon != 0.0) ? (int) Math.round(Math.abs(lon2 - lon1) / Math.abs(dlon)) + 1 : 0;
            this.curRowValues = new float[Math.max(1, nLon)];
            Arrays.fill(this.curRowValues, Float.NaN);
            this.curRowCount = 0;
        }

        void appendValues(String line) {
            if (curRowValues == null || curRowCount >= curRowValues.length) {
                return;
            }
            double scale = Math.pow(10.0, exponent);
            List<Integer> ints = extractInts(line);
            for (int rawVal : ints) {
                if (curRowCount >= curRowValues.length) {
                    break;
                }
                curRowValues[curRowCount++] = (rawVal == MISSING_SENTINEL)
                        ? Float.NaN : (float) (rawVal * scale);
            }
        }

        void flushRow() {
            if (curRowValues != null) {
                rows.add(new ParsedRow(curLat, curLon1, curLon2, curDlon, curRowValues));
                curRowValues = null;
                curRowCount = 0;
            }
        }

        ParsedMap build(
                Double headerLat1, Double headerLat2, Double headerDlat,
                Double headerLon1, Double headerLon2, Double headerDlon,
                String fileName) throws IOException {
            flushRow();
            if (rows.isEmpty() || epochMillis == null) {
                return null;
            }
            double latStart = headerLat1 != null ? headerLat1 : rows.get(0).latDeg;
            double latEnd = headerLat2 != null ? headerLat2 : rows.get(rows.size() - 1).latDeg;
            double dlat;
            if (headerDlat != null && headerDlat != 0.0) {
                dlat = headerDlat;
            } else if (rows.size() >= 2) {
                dlat = rows.get(1).latDeg - rows.get(0).latDeg;
            } else if (latStart == latEnd) {
                dlat = 1.0;
            } else {
                throw new IOException("Unable to determine DLAT in IONEX map for '" + fileName + "'");
            }

            ParsedRow first = rows.get(0);
            double lonStart = headerLon1 != null ? headerLon1 : first.lon1Deg;
            double lonEnd = headerLon2 != null ? headerLon2 : first.lon2Deg;
            double dlon = (headerDlon != null && headerDlon != 0.0) ? headerDlon : first.dlonDeg;
            if (dlat == 0.0 || dlon == 0.0) {
                throw new IOException("Zero grid step in IONEX map for '" + fileName + "'");
            }

            int nLat = (int) Math.round(Math.abs(latEnd - latStart) / Math.abs(dlat)) + 1;
            int nLon = (int) Math.round(Math.abs(lonEnd - lonStart) / Math.abs(dlon)) + 1;
            if (nLat <= 0 || nLon <= 0 || nLat > 2000 || nLon > 2000) {
                throw new IOException("Invalid IONEX grid dimensions " + nLat + "x" + nLon + " in '" + fileName + "'");
            }

            float[][] grid = new float[nLat][nLon];
            for (float[] r : grid) {
                Arrays.fill(r, Float.NaN);
            }
            for (ParsedRow row : rows) {
                int latIdx = (int) Math.round((row.latDeg - latStart) / dlat);
                if (latIdx >= 0 && latIdx < nLat) {
                    int copyLen = Math.min(nLon, row.values.length);
                    System.arraycopy(row.values, 0, grid[latIdx], 0, copyLen);
                }
            }
            return new ParsedMap(epochMillis, latStart, latEnd, dlat, lonStart, lonEnd, dlon, grid);
        }
    }
}
