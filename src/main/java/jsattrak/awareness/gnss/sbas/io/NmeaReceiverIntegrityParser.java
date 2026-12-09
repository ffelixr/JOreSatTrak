package jsattrak.awareness.gnss.sbas.io;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Parser for NMEA-0183 receiver integrity logs ({@code GGA}, {@code GSA}, {@code GBS}, {@code GST})
 * across {@code GP}, {@code GN}, {@code GL}, and {@code GA} talkers with strict {@code *XX} XOR
 * checksum validation.
 */
public final class NmeaReceiverIntegrityParser {

    private static final double KH_CONSERVATIVE = 6.0;
    private static final double KV_CONSERVATIVE = 5.33;

    private NmeaReceiverIntegrityParser() {
    }

    /**
     * Parses raw NMEA-0183 log bytes into an immutable {@link NmeaIntegrityLog}.
     *
     * @throws IOException when input is empty or contains zero checksum-valid NMEA sentences
     */
    public static NmeaIntegrityLog parse(byte[] rawBytes, String sourceName) throws IOException {
        String safeSource = (sourceName != null && !sourceName.isBlank())
                ? sourceName.trim() : "NMEA Receiver Log";
        if (rawBytes == null || rawBytes.length == 0) {
            throw new IOException("Empty NMEA receiver log: '" + safeSource + "'");
        }

        int validSentences = 0;
        int rejectedSentences = 0;
        Map<String, Integer> counts = new TreeMap<>();

        int fixQuality = -1;
        String diffStationId = "";
        double diffAgeSec = Double.NaN;
        int numSatellitesUsed = 0;
        double latDeg = Double.NaN;
        double lonDeg = Double.NaN;
        double altMeters = Double.NaN;
        double hdop = Double.NaN;
        double vdop = Double.NaN;
        double pdop = Double.NaN;

        double gstRms = Double.NaN;
        double gstStdMajor = Double.NaN;
        double gstStdMinor = Double.NaN;
        double gstSigmaLat = Double.NaN;
        double gstSigmaLon = Double.NaN;
        double gstSigmaAlt = Double.NaN;

        double gbsErrLat = Double.NaN;
        double gbsErrLon = Double.NaN;
        double gbsErrAlt = Double.NaN;
        String gbsFailedPrn = "";

        Set<String> usedPrns = new LinkedHashSet<>();

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new ByteArrayInputStream(rawBytes), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                if (!trimmed.startsWith("$")) {
                    continue;
                }
                if (!verifyChecksum(trimmed)) {
                    rejectedSentences++;
                    continue;
                }

                validSentences++;
                int starIdx = trimmed.lastIndexOf('*');
                String body = trimmed.substring(1, starIdx);
                String[] fields = body.split(",", -1);
                if (fields.length == 0 || fields[0].length() < 3) {
                    continue;
                }
                String tag = fields[0].toUpperCase(Locale.US);
                String talker = tag.length() >= 5 ? tag.substring(0, 2) : "GN";
                String sentenceType = tag.length() >= 5 ? tag.substring(2) : tag;
                counts.merge(sentenceType, 1, Integer::sum);

                switch (sentenceType) {
                    case "GGA" -> {
                        if (fields.length > 5) {
                            double parsedLat = parseNmeaCoordinate(fields[2], fields[3]);
                            double parsedLon = parseNmeaCoordinate(fields[4], fields[5]);
                            if (Double.isFinite(parsedLat)) {
                                latDeg = parsedLat;
                            }
                            if (Double.isFinite(parsedLon)) {
                                lonDeg = parsedLon;
                            }
                        }
                        if (fields.length > 6) {
                            int q = parseIntOrDefault(fields[6], -1);
                            if (q >= 0) {
                                fixQuality = q;
                            }
                        }
                        if (fields.length > 7) {
                            int sats = parseIntOrDefault(fields[7], -1);
                            if (sats >= 0) {
                                numSatellitesUsed = sats;
                            }
                        }
                        if (fields.length > 8) {
                            double h = parseDoubleOrNaN(fields[8]);
                            if (Double.isFinite(h)) {
                                hdop = h;
                            }
                        }
                        if (fields.length > 9) {
                            double a = parseDoubleOrNaN(fields[9]);
                            if (Double.isFinite(a)) {
                                altMeters = a;
                            }
                        }
                        if (fields.length > 13) {
                            double age = parseDoubleOrNaN(fields[13]);
                            if (Double.isFinite(age)) {
                                diffAgeSec = age;
                            }
                        }
                        if (fields.length > 14 && !fields[14].isBlank()) {
                            diffStationId = fields[14].trim();
                        }
                    }
                    case "GSA" -> {
                        String sysId = fields.length > 18 ? fields[18].trim() : "";
                        for (int i = 3; i <= 14 && i < fields.length; i++) {
                            String prn = formatGsaPrn(talker, fields[i], sysId);
                            if (prn != null) {
                                usedPrns.add(prn);
                            }
                        }
                        if (fields.length > 15) {
                            double p = parseDoubleOrNaN(fields[15]);
                            if (Double.isFinite(p)) {
                                pdop = p;
                            }
                        }
                        if (fields.length > 16) {
                            double h = parseDoubleOrNaN(fields[16]);
                            if (Double.isFinite(h)) {
                                hdop = h;
                            }
                        }
                        if (fields.length > 17) {
                            double v = parseDoubleOrNaN(fields[17]);
                            if (Double.isFinite(v)) {
                                vdop = v;
                            }
                        }
                    }
                    case "GBS" -> {
                        if (fields.length > 2) {
                            gbsErrLat = parseDoubleOrNaN(fields[2]);
                        }
                        if (fields.length > 3) {
                            gbsErrLon = parseDoubleOrNaN(fields[3]);
                        }
                        if (fields.length > 4) {
                            gbsErrAlt = parseDoubleOrNaN(fields[4]);
                        }
                        if (fields.length > 5 && !fields[5].isBlank()) {
                            gbsFailedPrn = fields[5].trim();
                        } else {
                            gbsFailedPrn = "";
                        }
                    }
                    case "GST" -> {
                        if (fields.length > 2) {
                            gstRms = parseDoubleOrNaN(fields[2]);
                        }
                        if (fields.length > 3) {
                            gstStdMajor = parseDoubleOrNaN(fields[3]);
                        }
                        if (fields.length > 4) {
                            gstStdMinor = parseDoubleOrNaN(fields[4]);
                        }
                        if (fields.length > 6) {
                            gstSigmaLat = parseDoubleOrNaN(fields[6]);
                        }
                        if (fields.length > 7) {
                            gstSigmaLon = parseDoubleOrNaN(fields[7]);
                        }
                        if (fields.length > 8) {
                            gstSigmaAlt = parseDoubleOrNaN(fields[8]);
                        }
                    }
                    default -> {
                        // Other NMEA sentence types (RMC, GSV, VTG) are valid checksum lines but ignored.
                    }
                }
            }
        }

        if (validSentences == 0) {
            throw new IOException("No valid NMEA-0183 sentences found in '" + safeSource
                    + "' (rejected checksums: " + rejectedSentences + ")");
        }

        double sigmaHoriz = Double.NaN;
        if (Double.isFinite(gstSigmaLat) && Double.isFinite(gstSigmaLon)) {
            sigmaHoriz = Math.hypot(gstSigmaLat, gstSigmaLon);
        } else if (Double.isFinite(gstStdMajor)) {
            sigmaHoriz = gstStdMajor;
        } else if (Double.isFinite(gbsErrLat) && Double.isFinite(gbsErrLon)) {
            sigmaHoriz = Math.hypot(gbsErrLat, gbsErrLon);
        }

        double sigmaVert = Double.NaN;
        if (Double.isFinite(gstSigmaAlt)) {
            sigmaVert = gstSigmaAlt;
        } else if (Double.isFinite(gbsErrAlt)) {
            sigmaVert = gbsErrAlt;
        }

        double estHpl = Double.isFinite(sigmaHoriz) ? KH_CONSERVATIVE * sigmaHoriz : Double.NaN;
        double estVpl = Double.isFinite(sigmaVert) ? KV_CONSERVATIVE * sigmaVert : Double.NaN;

        return new NmeaIntegrityLog(
                safeSource,
                validSentences,
                rejectedSentences,
                counts,
                fixQuality,
                diffStationId,
                diffAgeSec,
                numSatellitesUsed,
                latDeg,
                lonDeg,
                altMeters,
                hdop,
                vdop,
                pdop,
                gstRms,
                gstStdMajor,
                gstStdMinor,
                gstSigmaLat,
                gstSigmaLon,
                gstSigmaAlt,
                gbsErrLat,
                gbsErrLon,
                gbsErrAlt,
                gbsFailedPrn,
                sigmaHoriz,
                sigmaVert,
                estHpl,
                estVpl,
                List.copyOf(usedPrns));
    }

    /**
     * Validates an NMEA-0183 {@code $...*XX} XOR checksum sentence.
     */
    public static boolean verifyChecksum(String sentence) {
        if (sentence == null) {
            return false;
        }
        String trimmed = sentence.trim();
        if (!trimmed.startsWith("$")) {
            return false;
        }
        int starIdx = trimmed.lastIndexOf('*');
        if (starIdx <= 1 || starIdx + 3 != trimmed.length()) {
            return false;
        }
        int expected;
        try {
            expected = Integer.parseInt(trimmed.substring(starIdx + 1), 16);
        } catch (NumberFormatException ex) {
            return false;
        }
        int xor = 0;
        for (int i = 1; i < starIdx; i++) {
            xor ^= (trimmed.charAt(i) & 0xFF);
        }
        return (xor & 0xFF) == (expected & 0xFF);
    }

    /**
     * Appends {@code *XX} NMEA XOR checksum to a sentence body (with or without leading {@code $}).
     */
    public static String appendChecksum(String body) {
        String clean = body.startsWith("$") ? body.substring(1) : body;
        int starIdx = clean.indexOf('*');
        if (starIdx >= 0) {
            clean = clean.substring(0, starIdx);
        }
        int xor = 0;
        for (int i = 0; i < clean.length(); i++) {
            xor ^= (clean.charAt(i) & 0xFF);
        }
        return String.format(Locale.US, "$%s*%02X", clean, xor & 0xFF);
    }

    private static double parseNmeaCoordinate(String ddmm, String hemi) {
        if (ddmm == null || ddmm.isBlank()) {
            return Double.NaN;
        }
        try {
            int dot = ddmm.indexOf('.');
            int degDigits = (dot >= 0 ? dot : ddmm.length()) - 2;
            if (degDigits <= 0) {
                return Double.NaN;
            }
            double deg = Double.parseDouble(ddmm.substring(0, degDigits));
            double min = Double.parseDouble(ddmm.substring(degDigits));
            double val = deg + min / 60.0;
            if ("S".equalsIgnoreCase(hemi) || "W".equalsIgnoreCase(hemi)) {
                val = -val;
            }
            return val;
        } catch (RuntimeException ex) {
            return Double.NaN;
        }
    }

    private static String formatGsaPrn(String talker, String rawSv, String systemId) {
        if (rawSv == null || rawSv.isBlank()) {
            return null;
        }
        int num = parseIntOrDefault(rawSv, -1);
        if (num <= 0) {
            return null;
        }
        char prefix;
        if ("1".equals(systemId)) {
            prefix = 'G';
        } else if ("2".equals(systemId)) {
            prefix = 'R';
            if (num > 64) {
                num -= 64;
            }
        } else if ("3".equals(systemId)) {
            prefix = 'E';
        } else if ("4".equals(systemId)) {
            prefix = 'C';
        } else if ("5".equals(systemId)) {
            prefix = 'S';
            if (num >= 33 && num <= 64) {
                num += 87;
            }
        } else if ("GA".equals(talker)) {
            prefix = 'E';
        } else if ("GL".equals(talker)) {
            prefix = 'R';
            if (num > 64) {
                num -= 64;
            }
        } else if ("GB".equals(talker)) {
            prefix = 'C';
        } else if (num >= 33 && num <= 64) {
            prefix = 'S';
            num += 87;
        } else if (num >= 65 && num <= 96) {
            prefix = 'R';
            num -= 64;
        } else {
            prefix = 'G';
        }
        return prefix == 'S' ? ("S" + num) : String.format(Locale.US, "%c%02d", prefix, num);
    }

    private static int parseIntOrDefault(String token, int fallback) {
        if (token == null || token.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(token.trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static double parseDoubleOrNaN(String token) {
        if (token == null || token.isBlank()) {
            return Double.NaN;
        }
        try {
            return Double.parseDouble(token.trim());
        } catch (NumberFormatException ex) {
            return Double.NaN;
        }
    }
}
