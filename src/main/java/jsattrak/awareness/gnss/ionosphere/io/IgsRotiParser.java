package jsattrak.awareness.gnss.ionosphere.io;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import jsattrak.awareness.gnss.ionosphere.IgsRotiMap;

/**
 * Parser for official IGS Rate-of-TEC Index (ROTI) IONEX-like polar files
 * ({@code rotiDDD0.YYf}, plain, {@code .gz}, or {@code .Z}).
 */
public final class IgsRotiParser {

    private static final double MISSING_SENTINEL = 9999.0;
    private static final Pattern ROTI_WORD_PATTERN = Pattern.compile("\\bROTI\\b");

    private IgsRotiParser() {
    }

    /**
     * Detects whether {@code raw} / {@code fileName} represents an official IGS ROTI file.
     */
    public static boolean isRotiFile(byte[] raw, String fileName) {
        if (fileName != null) {
            String stripped = IonexCompressionUtil.stripCompressionSuffix(fileName).toLowerCase(Locale.US);
            if (stripped.matches(".*\\.\\d{2}f$") || stripped.endsWith(".roti")) {
                return true;
            }
        }
        if (raw == null || raw.length == 0) {
            return false;
        }
        try {
            byte[] decoded = IonexCompressionUtil.decompressIfNeeded(raw, fileName);
            String probe = new String(decoded, 0, Math.min(decoded.length, 4096), StandardCharsets.UTF_8)
                    .toUpperCase(Locale.US);
            return ROTI_WORD_PATTERN.matcher(probe).find()
                    || probe.contains("START OF ROTI MAP")
                    || probe.contains("MLAT1 / MLAT2 / DMLAT")
                    || probe.contains("MLT1 / MLT2 / DMLT");
        } catch (IOException e) {
            return false;
        }
    }

    public static IgsRotiMap parse(
            byte[] raw,
            String fileName,
            String sourceName,
            String resolvedUri) throws IOException {
        String safeName = (fileName != null && !fileName.isBlank()) ? fileName : "roti.26f";
        byte[] decoded = IonexCompressionUtil.decompressIfNeeded(raw, safeName);
        String resolvedSource = (sourceName != null && !sourceName.isBlank()) ? sourceName : "IGS ROTI";

        boolean inHeader = true;
        int headerExponent = -1;
        Long firstEpochMillis = null;
        Double headerMlat1 = null;
        Double headerMlat2 = null;
        Double headerDmlat = null;
        Double headerMlt1 = null;
        Double headerMlt2 = null;
        Double headerDmlt = null;

        IgsRotiMap latestMap = null;
        RotiMapBuilder activeMap = null;

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new ByteArrayInputStream(decoded), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String label = IonexParser.labelAt60(line);
                String data = IonexParser.dataPrefix60(line);

                if (inHeader) {
                    if ("EPOCH OF FIRST MAP".equals(label)) {
                        firstEpochMillis = IonexParser.parseEpochMillis(data, safeName);
                    } else if ("MLAT1 / MLAT2 / DMLAT".equals(label) || "LAT1 / LAT2 / DLAT".equals(label)) {
                        List<Double> nums = IonexParser.extractDoubles(data);
                        if (nums.size() >= 3 && nums.get(2) != 0.0) {
                            headerMlat1 = nums.get(0);
                            headerMlat2 = nums.get(1);
                            headerDmlat = nums.get(2);
                        }
                    } else if ("MLT1 / MLT2 / DMLT".equals(label) || "LON1 / LON2 / DLON".equals(label)) {
                        List<Double> nums = IonexParser.extractDoubles(data);
                        if (nums.size() >= 3 && nums.get(2) != 0.0) {
                            headerMlt1 = nums.get(0);
                            headerMlt2 = nums.get(1);
                            headerDmlt = nums.get(2);
                        }
                    } else if ("EXPONENT".equals(label)) {
                        List<Integer> ints = IonexParser.extractInts(data);
                        if (!ints.isEmpty()) {
                            headerExponent = ints.get(0);
                        }
                    } else if ("END OF HEADER".equals(label)) {
                        inHeader = false;
                    } else if ("START OF ROTI MAP".equals(label) || "START OF TEC MAP".equals(label)) {
                        inHeader = false;
                        activeMap = new RotiMapBuilder(headerExponent, firstEpochMillis);
                    }
                    continue;
                }

                if ("START OF ROTI MAP".equals(label) || "START OF TEC MAP".equals(label)) {
                    activeMap = new RotiMapBuilder(headerExponent, firstEpochMillis);
                } else if ("END OF ROTI MAP".equals(label) || "END OF TEC MAP".equals(label)) {
                    if (activeMap != null) {
                        IgsRotiMap built = activeMap.build(
                                headerMlat1, headerMlat2, headerDmlat,
                                headerMlt1, headerMlt2, headerDmlt,
                                resolvedSource, resolvedUri, safeName);
                        if (built != null) {
                            latestMap = built;
                        }
                        activeMap = null;
                    }
                } else if ("END OF FILE".equals(label)) {
                    break;
                } else if (activeMap != null) {
                    if ("EPOCH OF CURRENT MAP".equals(label)) {
                        activeMap.epochMillis = IonexParser.parseEpochMillis(data, safeName);
                    } else if ("EXPONENT".equals(label)) {
                        List<Integer> ints = IonexParser.extractInts(data);
                        if (!ints.isEmpty()) {
                            activeMap.exponent = ints.get(0);
                        }
                    } else if ("MLAT/MLT1/MLT2/DMLT".equals(label) || "LAT/LON1/LON2/DLON/H".equals(label)) {
                        List<Double> nums = IonexParser.extractDoubles(data);
                        if (nums.size() < 4) {
                            throw new IOException("Malformed MLAT/MLT row header in '" + safeName + "': " + line);
                        }
                        activeMap.startRow(nums.get(0), nums.get(1), nums.get(2), nums.get(3));
                    } else if (label.isEmpty()) {
                        activeMap.appendValues(line);
                    }
                }
            }
        }

        if (latestMap == null) {
            throw new IOException("No valid IGS ROTI map found in '" + safeName + "'");
        }
        return latestMap;
    }

    private record RotiRow(double mlatDeg, double mlt1, double mlt2, double dmlt, float[] values) {
    }

    private static final class RotiMapBuilder {
        int exponent;
        Long epochMillis;
        final List<RotiRow> rows = new ArrayList<>();

        private double curMlat;
        private double curMlt1;
        private double curMlt2;
        private double curDmlt;
        private float[] curValues;
        private int curCount;

        RotiMapBuilder(int exponent, Long defaultEpochMillis) {
            this.exponent = exponent;
            this.epochMillis = defaultEpochMillis;
        }

        void startRow(double mlat, double mlt1, double mlt2, double dmlt) {
            flushRow();
            double[] normalizedMlt = normalizeMltRange(mlt1, mlt2, dmlt);
            this.curMlat = mlat;
            this.curMlt1 = normalizedMlt[0];
            this.curMlt2 = normalizedMlt[1];
            this.curDmlt = normalizedMlt[2];
            int nMlt = (this.curDmlt != 0.0)
                    ? (int) Math.round(Math.abs(this.curMlt2 - this.curMlt1) / Math.abs(this.curDmlt)) + 1
                    : 0;
            this.curValues = new float[Math.max(1, nMlt)];
            Arrays.fill(this.curValues, Float.NaN);
            this.curCount = 0;
        }

        void appendValues(String line) {
            if (curValues == null || curCount >= curValues.length) {
                return;
            }
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                return;
            }
            double scale = Math.pow(10.0, exponent);
            if (trimmed.indexOf('.') >= 0) {
                // Floating-point formatted ROTI values
                for (String tok : trimmed.split("\\s+")) {
                    if (curCount >= curValues.length) {
                        break;
                    }
                    try {
                        double v = Double.parseDouble(tok);
                        curValues[curCount++] = (!Double.isFinite(v) || v >= MISSING_SENTINEL - 0.5 || v < 0.0)
                                ? Float.NaN : (float) v;
                    } catch (NumberFormatException ignored) {
                        // Skip unexpected non-numeric tokens
                    }
                }
            } else {
                List<Integer> ints = IonexParser.extractInts(trimmed);
                for (int rawVal : ints) {
                    if (curCount >= curValues.length) {
                        break;
                    }
                    curValues[curCount++] = (rawVal >= MISSING_SENTINEL || rawVal < 0)
                            ? Float.NaN : (float) (rawVal * scale);
                }
            }
        }

        void flushRow() {
            if (curValues != null) {
                rows.add(new RotiRow(curMlat, curMlt1, curMlt2, curDmlt, curValues));
                curValues = null;
                curCount = 0;
            }
        }

        IgsRotiMap build(
                Double headerMlat1, Double headerMlat2, Double headerDmlat,
                Double headerMlt1, Double headerMlt2, Double headerDmlt,
                String sourceName, String resolvedUri, String fileName) throws IOException {
            flushRow();
            if (rows.isEmpty() || epochMillis == null) {
                return null;
            }
            double mlatStart = headerMlat1 != null ? headerMlat1 : rows.get(0).mlatDeg;
            double mlatEnd = headerMlat2 != null ? headerMlat2 : rows.get(rows.size() - 1).mlatDeg;
            double dmlat;
            if (headerDmlat != null && headerDmlat != 0.0) {
                dmlat = headerDmlat;
            } else if (rows.size() >= 2) {
                dmlat = rows.get(1).mlatDeg - rows.get(0).mlatDeg;
            } else {
                throw new IOException("Unable to determine DMLAT in ROTI file '" + fileName + "'");
            }

            RotiRow first = rows.get(0);
            double[] hdrMlt = (headerMlt1 != null && headerMlt2 != null && headerDmlt != null && headerDmlt != 0.0)
                    ? normalizeMltRange(headerMlt1, headerMlt2, headerDmlt)
                    : new double[]{first.mlt1, first.mlt2, first.dmlt};

            double mltStart = hdrMlt[0];
            double mltEnd = hdrMlt[1];
            double dmlt = hdrMlt[2];
            if (dmlat == 0.0 || dmlt == 0.0) {
                throw new IOException("Zero grid step in ROTI file '" + fileName + "'");
            }

            int nMlat = (int) Math.round(Math.abs(mlatEnd - mlatStart) / Math.abs(dmlat)) + 1;
            int nMlt = (int) Math.round(Math.abs(mltEnd - mltStart) / Math.abs(dmlt)) + 1;
            if (nMlat <= 0 || nMlt <= 0 || nMlat > 1000 || nMlt > 1000) {
                throw new IOException("Invalid ROTI grid dimensions " + nMlat + "x" + nMlt + " in '" + fileName + "'");
            }

            float[][] grid = new float[nMlat][nMlt];
            for (float[] r : grid) {
                Arrays.fill(r, Float.NaN);
            }
            for (RotiRow row : rows) {
                int idx = (int) Math.round((row.mlatDeg - mlatStart) / dmlat);
                if (idx >= 0 && idx < nMlat) {
                    int copyLen = Math.min(nMlt, row.values.length);
                    System.arraycopy(row.values, 0, grid[idx], 0, copyLen);
                }
            }

            boolean northern = (mlatStart >= 0.0 && mlatEnd >= 0.0) || (mlatStart + mlatEnd >= 0.0);
            return new IgsRotiMap(
                    epochMillis,
                    mlatStart, mlatEnd, dmlat,
                    mltStart, mltEnd, dmlt,
                    grid,
                    northern,
                    sourceName,
                    resolvedUri);
        }

        private static double[] normalizeMltRange(double start, double end, double step) {
            if (Math.abs(end) > 25.0 || Math.abs(start) > 25.0) {
                return new double[]{start / 15.0, end / 15.0, step / 15.0};
            }
            return new double[]{start, end, step};
        }
    }
}
