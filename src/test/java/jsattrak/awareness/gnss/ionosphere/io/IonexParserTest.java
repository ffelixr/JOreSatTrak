package jsattrak.awareness.gnss.ionosphere.io;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPOutputStream;
import jsattrak.awareness.gnss.GnssConstellation;
import jsattrak.awareness.gnss.ionosphere.IonosphereDataset;
import jsattrak.awareness.gnss.ionosphere.IonosphereGridEpoch;
import jsattrak.awareness.gnss.ionosphere.IonosphereProductType;
import jsattrak.awareness.gnss.ionosphere.ReceiverDcbEntry;
import jsattrak.awareness.gnss.ionosphere.SatelliteDcbEntry;
import org.junit.jupiter.api.Test;

class IonexParserTest {

    private static String hdr(String content, String label) {
        return String.format(Locale.US, "%-60s%s\n", content, label);
    }

    private static String buildTwoEpochIonex(boolean ascendingDlat) {
        StringBuilder sb = new StringBuilder();
        sb.append(hdr("     1.0            IONOSPHERE MAPS     GPS", "IONEX VERSION / TYPE"));
        sb.append(hdr("TEST-IONEX          UNIT TEST           20261206 120000 UTC", "PGM / RUN BY / DATE"));
        sb.append(hdr("  2026    12     6     0     0     0", "EPOCH OF FIRST MAP"));
        sb.append(hdr("  2026    12     6     2     0     0", "EPOCH OF LAST MAP"));
        sb.append(hdr("  7200", "INTERVAL"));
        sb.append(hdr("     2", "# OF MAPS IN FILE"));
        sb.append(hdr("  6371.0", "BASE RADIUS"));
        sb.append(hdr("   450.0 450.0   0.0", "HGT1 / HGT2 / DHGT"));
        if (ascendingDlat) {
            sb.append(hdr("    -5.0   5.0   2.5", "LAT1 / LAT2 / DLAT"));
        } else {
            sb.append(hdr("     5.0  -5.0  -2.5", "LAT1 / LAT2 / DLAT"));
        }
        sb.append(hdr("   -10.0  10.0   5.0", "LON1 / LON2 / DLON"));
        sb.append(hdr("    -1", "EXPONENT"));
        sb.append(hdr("DIFFERENTIAL CODE BIASES", "START OF AUX DATA"));
        sb.append(hdr("   G01    -3.456     0.120", "PRN / BIAS / RMS"));
        sb.append(hdr("   E05     1.234     0.080", "PRN / BIAS / RMS"));
        sb.append(hdr("   G  MADR     13407S012              -1.150     0.210", "STATION / BIAS / RMS"));
        sb.append(hdr("DIFFERENTIAL CODE BIASES", "END OF AUX DATA"));
        sb.append(hdr("", "END OF HEADER"));

        double[] lats = ascendingDlat
                ? new double[]{-5.0, -2.5, 0.0, 2.5, 5.0}
                : new double[]{5.0, 2.5, 0.0, -2.5, -5.0};

        // Epoch 0 (00:00 UTC) and Epoch 1 (02:00 UTC) TEC maps
        for (int m = 0; m < 2; m++) {
            int hour = m * 2;
            sb.append(hdr(String.format(Locale.US, "%6d", m + 1), "START OF TEC MAP"));
            sb.append(hdr(String.format(Locale.US, "  2026    12     6%6d     0     0", hour), "EPOCH OF CURRENT MAP"));
            for (double lat : lats) {
                sb.append(hdr(String.format(Locale.US, "  %5.1f%6.1f%6.1f%6.1f%6.1f",
                        lat, -10.0, 10.0, 5.0, 450.0), "LAT/LON1/LON2/DLON/H"));
                StringBuilder row = new StringBuilder();
                for (int j = 0; j < 5; j++) {
                    double lon = -10.0 + j * 5.0;
                    if (m == 1 && lat == 0.0 && lon == 10.0) {
                        row.append(String.format(Locale.US, "%5d", 9999));
                    } else {
                        // Base value ~20 TECU + lat/LST modulation, plus storm enhancement in epoch 1 at lat=0, lon=0
                        double valTecu = 20.0 + Math.abs(lat) * 0.4 + j * 1.0 + (m == 1 && lat == 0.0 && lon == 0.0 ? 15.0 : 0.0);
                        int scaled = (int) Math.round(valTecu * 10.0);
                        row.append(String.format(Locale.US, "%5d", scaled));
                    }
                }
                sb.append(row).append('\n');
            }
            sb.append(hdr(String.format(Locale.US, "%6d", m + 1), "END OF TEC MAP"));
        }

        // Epoch 0 and Epoch 1 RMS maps
        for (int m = 0; m < 2; m++) {
            int hour = m * 2;
            sb.append(hdr(String.format(Locale.US, "%6d", m + 1), "START OF RMS MAP"));
            sb.append(hdr(String.format(Locale.US, "  2026    12     6%6d     0     0", hour), "EPOCH OF CURRENT MAP"));
            for (double lat : lats) {
                sb.append(hdr(String.format(Locale.US, "  %5.1f%6.1f%6.1f%6.1f%6.1f",
                        lat, -10.0, 10.0, 5.0, 450.0), "LAT/LON1/LON2/DLON/H"));
                StringBuilder row = new StringBuilder();
                for (int j = 0; j < 5; j++) {
                    if (m == 1 && lat == 0.0 && j == 4) {
                        row.append(String.format(Locale.US, "%5d", 9999));
                    } else {
                        row.append(String.format(Locale.US, "%5d", 15 + m * 5 + j)); // 1.5 .. 2.4 TECU
                    }
                }
                sb.append(row).append('\n');
            }
            sb.append(hdr(String.format(Locale.US, "%6d", m + 1), "END OF RMS MAP"));
        }

        sb.append(hdr("", "END OF FILE"));
        return sb.toString();
    }

    @Test
    void parsesDescendingAndAscendingIonexWithDcbsRms9999AndDiurnalZonalAnomaly() throws Exception {
        byte[] descBytes = buildTwoEpochIonex(false).getBytes(StandardCharsets.UTF_8);
        byte[] ascBytes = buildTwoEpochIonex(true).getBytes(StandardCharsets.UTF_8);

        IonosphereDataset desc = IonexParser.parse(
                descBytes, "CODG3400.26I", IonosphereProductType.IONEX_RAPID,
                "CODE Rapid IONEX", "https://example.test/CODG3400.26I");
        IonosphereDataset asc = IonexParser.parse(
                ascBytes, "CODG3400_asc.26I", IonosphereProductType.IONEX_RAPID,
                "CODE Rapid IONEX", "https://example.test/CODG3400_asc.26I");

        assertEquals(2, desc.getEpochCount());
        assertEquals(2, asc.getEpochCount());
        assertEquals(IonosphereProductType.IONEX_RAPID, desc.getProductType());
        assertEquals("Diurnal zonal median (IONEX)", desc.getAnomalyBaselineLabel());
        assertEquals(450.0, desc.getShellHeightKm(), 1e-6);
        assertEquals(6371.0, desc.getEarthRadiusKm(), 1e-6);
        assertFalse(desc.isTrainingScenario());

        long t0 = Instant.parse("2026-12-06T00:00:00Z").toEpochMilli();
        long t1 = Instant.parse("2026-12-06T02:00:00Z").toEpochMilli();
        IonosphereGridEpoch e0 = desc.getEpochs().get(0);
        IonosphereGridEpoch e1 = desc.getEpochs().get(1);
        assertEquals(t0, e0.getEpochMillis());
        assertEquals(t1, e1.getEpochMillis());
        assertEquals(-2.5, e0.getDlatDeg(), 1e-6);
        assertEquals(2.5, asc.getEpochs().get(0).getDlatDeg(), 1e-6);

        // Verify EXPONENT = -1 scaling and 9999 -> Float.NaN
        assertEquals(22.0, e0.interpolateVtec(0.0, 0.0), 1e-4);
        assertEquals(desc.getEpochs().get(0).interpolateVtec(2.5, -5.0),
                asc.getEpochs().get(0).interpolateVtec(2.5, -5.0), 1e-4);
        assertEquals(desc.getEpochs().get(1).interpolateVtec(0.0, 0.0),
                asc.getEpochs().get(1).interpolateVtec(0.0, 0.0), 1e-4);

        // Direct cell check on 9999 sentinel in epoch 1 at lat=0.0 (idx 2), lon=10.0 (idx 4)
        assertTrue(Float.isNaN(e1.getVtecCell(2, 4)));
        assertTrue(Float.isNaN(e1.getRmsCell(2, 4)));
        assertTrue(e0.hasRmsGrid());
        assertEquals(1.5f, e0.getRmsCell(0, 0), 1e-4f);

        // Diurnal zonal median anomaly should be populated and positive at enhanced storm cell
        assertTrue(e1.hasAnomalyGrid());
        assertTrue(e1.getAnomalyCell(2, 2) > 5.0f, "Expected positive anomaly at enhanced cell");
        assertTrue(Float.isNaN(e1.getAnomalyCell(2, 4)), "Missing VTEC cell must produce NaN anomaly");

        // DCBs parsed
        assertEquals(2, desc.getSatelliteDcbs().size());
        SatelliteDcbEntry g01 = desc.getSatelliteDcbs().get(0);
        assertEquals("G01", g01.prnId());
        assertEquals(GnssConstellation.GPS, g01.constellation());
        assertEquals(-3.456, g01.biasNs(), 1e-6);
        assertEquals(0.120, g01.rmsNs(), 1e-6);

        SatelliteDcbEntry e05 = desc.getSatelliteDcbs().get(1);
        assertEquals("E05", e05.prnId());
        assertEquals(GnssConstellation.GALILEO, e05.constellation());
        assertEquals(1.234, e05.biasNs(), 1e-6);
        assertEquals(0.080, e05.rmsNs(), 1e-6);

        assertEquals(1, desc.getReceiverDcbs().size());
        ReceiverDcbEntry madr = desc.getReceiverDcbs().get(0);
        assertEquals("MADR", madr.stationCode());
        assertEquals(GnssConstellation.GPS, madr.constellation());
        assertEquals(-1.150, madr.biasNs(), 1e-6);
        assertEquals(0.210, madr.rmsNs(), 1e-6);
    }

    @Test
    void decompressesGzipAndUnixZCompressedIonexAndRejectsCorruptInput() throws Exception {
        byte[] plain = buildTwoEpochIonex(false).getBytes(StandardCharsets.UTF_8);

        ByteArrayOutputStream gzOut = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(gzOut)) {
            gz.write(plain);
        }
        IonosphereDataset fromGz = IonexParser.parse(
                gzOut.toByteArray(), "COD0OPSRAP_20263400000_01D_01H_GIM.INX.gz",
                IonosphereProductType.IONEX_RAPID, "CODE", "https://example.test/code.inx.gz");
        assertEquals(2, fromGz.getEpochCount());
        assertEquals(22.0, fromGz.getEpochs().get(0).interpolateVtec(0.0, 0.0), 1e-4);

        byte[] unixZ = unixCompressLzw(plain);
        assertEquals(plain.length, IonexCompressionUtil.decompressIfNeeded(unixZ, "igrg3400.26i.Z").length);
        assertEquals(plain.length, IonexCompressionUtil.decompressIfNeeded(unixZ, "igrg3400.26i.z").length);
        assertEquals(plain.length, IonexCompressionUtil.decompressIfNeeded(unixZ, null).length);
        assertEquals(plain.length, IonexCompressionUtil.decompressIfNeeded(unixZ, "arbitrary_name.bin").length);
        assertThrows(IOException.class, () ->
                IonexCompressionUtil.decompressIfNeeded("NOT VALID Z".getBytes(StandardCharsets.UTF_8), "corrupt.26i.z"));
        IonosphereDataset fromZ = IonexParser.parse(
                unixZ, "igrg3400.26i.Z",
                IonosphereProductType.IONEX_RAPID, "CDDIS IGS", "https://example.test/igrg3400.26i.Z");
        assertEquals(2, fromZ.getEpochCount());
        assertEquals(22.0, fromZ.getEpochs().get(0).interpolateVtec(0.0, 0.0), 1e-4);
        IonosphereDataset fromLowerZ = IonexParser.parse(
                unixZ, "igrg3400.26i.z",
                IonosphereProductType.IONEX_RAPID, "CDDIS IGS", "https://example.test/igrg3400.26i.z");
        assertEquals(2, fromLowerZ.getEpochCount());
        IonosphereDataset fromMagicOnly = IonexParser.parse(
                unixZ, "downloaded_blob",
                IonosphereProductType.IONEX_RAPID, "CDDIS IGS", "https://example.test/blob");
        assertEquals(2, fromMagicOnly.getEpochCount());

        IOException emptyEx = assertThrows(IOException.class, () ->
                IonexParser.parse(new byte[0], "empty.inx", IonosphereProductType.LOCAL_IONEX, "Local", ""));
        assertNotNull(emptyEx.getMessage());

        IOException badEx = assertThrows(IOException.class, () ->
                IonexParser.parse("NOT AN IONEX FILE\nGARBAGE".getBytes(StandardCharsets.UTF_8),
                        "bad.inx", IonosphereProductType.LOCAL_IONEX, "Local", ""));
        assertFalse(badEx.getMessage().isBlank());
    }

    @Test
    void parsesStandard16ColumnWrappedIonexRowsAcross80Columns() throws Exception {
        StringBuilder sb = new StringBuilder();
        sb.append(hdr("     1.1            IONOSPHERE MAPS     GNSS", "IONEX VERSION / TYPE"));
        sb.append(hdr("  2026    12     6    12     0     0", "EPOCH OF FIRST MAP"));
        sb.append(hdr("  2026    12     6    12     0     0", "EPOCH OF LAST MAP"));
        sb.append(hdr("  3600", "INTERVAL"));
        sb.append(hdr("     1", "# OF MAPS IN FILE"));
        sb.append(hdr("   450.0 450.0   0.0", "HGT1 / HGT2 / DHGT"));
        sb.append(hdr("     0.0   0.0   0.0", "LAT1 / LAT2 / DLAT"));
        sb.append(hdr("  -180.0 180.0  15.0", "LON1 / LON2 / DLON"));
        sb.append(hdr("    -1", "EXPONENT"));
        sb.append(hdr("", "END OF HEADER"));

        sb.append(hdr("     1", "START OF TEC MAP"));
        sb.append(hdr("  2026    12     6    12     0     0", "EPOCH OF CURRENT MAP"));
        sb.append(hdr("    0.0-180.0 180.0  15.0 450.0", "LAT/LON1/LON2/DLON/H"));
        // 25 longitudes wrapped 16 on first 80-char line + 9 on second line
        StringBuilder line1 = new StringBuilder();
        for (int j = 0; j < 16; j++) {
            line1.append(String.format(Locale.US, "%5d", 100 + j * 10));
        }
        StringBuilder line2 = new StringBuilder();
        for (int j = 16; j < 25; j++) {
            line2.append(String.format(Locale.US, "%5d", 100 + j * 10));
        }
        sb.append(line1).append('\n').append(line2).append('\n');
        sb.append(hdr("     1", "END OF TEC MAP"));
        sb.append(hdr("", "END OF FILE"));

        IonosphereDataset ds = IonexParser.parse(
                sb.toString().getBytes(StandardCharsets.UTF_8),
                "wrapped.inx", IonosphereProductType.IONEX_FINAL, "IGS Final", "");
        assertEquals(1, ds.getEpochCount());
        IonosphereGridEpoch ep = ds.getEpochs().get(0);
        assertEquals(1, ep.getLatCount());
        assertEquals(25, ep.getLonCount());
        assertEquals(10.0, ep.getVtecCell(0, 0), 1e-4);
        assertEquals(25.0, ep.getVtecCell(0, 15), 1e-4);
        assertEquals(34.0, ep.getVtecCell(0, 24), 1e-4);
    }

    /**
     * Minimal 12-bit Unix compress (.Z) LZW encoder compatible with {@link org.orekit.data.UnixCompressFilter}.
     */
    static byte[] unixCompressLzw(byte[] input) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0x1F);
        out.write(0x9D);
        int maxBits = 12;
        out.write(0x80 | maxBits); // block mode enabled, 12-bit max

        int bitBuf = 0;
        int bitCount = 0;
        int curBits = 9;
        int nextCode = 257; // 256 is CLEAR in block mode
        int maxTableSize = 1 << maxBits;

        Map<String, Integer> dict = new HashMap<>();
        for (int i = 0; i < 256; i++) {
            dict.put(String.valueOf((char) i), i);
        }

        if (input.length == 0) {
            return out.toByteArray();
        }

        String current = String.valueOf((char) (input[0] & 0xFF));
        for (int i = 1; i < input.length; i++) {
            char ch = (char) (input[i] & 0xFF);
            String candidate = current + ch;
            if (dict.containsKey(candidate)) {
                current = candidate;
            } else {
                int code = dict.get(current);
                bitBuf |= (code << bitCount);
                bitCount += curBits;
                while (bitCount >= 8) {
                    out.write(bitBuf & 0xFF);
                    bitBuf >>>= 8;
                    bitCount -= 8;
                }
                if (nextCode < maxTableSize) {
                    dict.put(candidate, nextCode++);
                    if (nextCode > (1 << curBits) && curBits < maxBits) {
                        curBits++;
                    }
                }
                current = String.valueOf(ch);
            }
        }
        int lastCode = dict.get(current);
        bitBuf |= (lastCode << bitCount);
        bitCount += curBits;
        while (bitCount > 0) {
            out.write(bitBuf & 0xFF);
            bitBuf >>>= 8;
            bitCount -= 8;
        }
        return out.toByteArray();
    }
}
