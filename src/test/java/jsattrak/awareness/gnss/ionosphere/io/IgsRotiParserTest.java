package jsattrak.awareness.gnss.ionosphere.io;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Locale;
import jsattrak.awareness.gnss.ionosphere.IgsRotiMap;
import org.junit.jupiter.api.Test;

class IgsRotiParserTest {

    private static String hdr(String content, String label) {
        return String.format(Locale.US, "%-60s%s\n", content, label);
    }

    private static String buildSampleRotiFile() {
        StringBuilder sb = new StringBuilder();
        sb.append(hdr("     1.0            ROTI MAPS           GPS", "IONEX VERSION / TYPE"));
        sb.append(hdr("IGS ROTI            UWM                 20261206 120000 UTC", "PGM / RUN BY / DATE"));
        sb.append(hdr("  2026    12     6    12     0     0", "EPOCH OF FIRST MAP"));
        sb.append(hdr("    50.0  90.0   5.0", "MLAT1 / MLAT2 / DMLAT"));
        sb.append(hdr("     0.0  24.0   2.0", "MLT1 / MLT2 / DMLT"));
        sb.append(hdr("    -2", "EXPONENT"));
        sb.append(hdr("", "END OF HEADER"));

        sb.append(hdr("     1", "START OF ROTI MAP"));
        sb.append(hdr("  2026    12     6    12     0     0", "EPOCH OF CURRENT MAP"));

        // 9 MLAT rows: 50, 55, 60, 65, 70, 75, 80, 85, 90
        // 13 MLT cols: 0, 2, 4, ..., 24
        for (int i = 0; i < 9; i++) {
            double mlat = 50.0 + i * 5.0;
            sb.append(hdr(String.format(Locale.US, "  %5.1f%6.1f%6.1f%6.1f",
                    mlat, 0.0, 24.0, 2.0), "MLAT/MLT1/MLT2/DMLT"));
            StringBuilder row = new StringBuilder();
            for (int j = 0; j < 13; j++) {
                if (i == 0 && j == 0) {
                    row.append(String.format(Locale.US, "%5d", 9999));
                } else {
                    // Peak auroral oval around 65..70 MLAT (~1.65 TECU/min), quiet elsewhere (~0.12)
                    double val = (mlat >= 65.0 && mlat <= 70.0) ? 1.65 : 0.12;
                    row.append(String.format(Locale.US, "%5d", (int) Math.round(val * 100.0)));
                }
            }
            sb.append(row).append('\n');
        }
        sb.append(hdr("     1", "END OF ROTI MAP"));
        sb.append(hdr("", "END OF FILE"));
        return sb.toString();
    }

    @Test
    void detectsRotiFilesByExtensionAndHeader() throws Exception {
        byte[] rotiBytes = buildSampleRotiFile().getBytes(StandardCharsets.UTF_8);
        byte[] rotiZ = IonexParserTest.unixCompressLzw(rotiBytes);

        assertTrue(IgsRotiParser.isRotiFile(rotiBytes, "roti3400.26f"));
        assertTrue(IgsRotiParser.isRotiFile(rotiZ, "roti3400.26f.Z"));
        assertTrue(IgsRotiParser.isRotiFile(rotiBytes, "arbitrary_name.txt"));
        assertTrue(IgsRotiParser.isRotiFile(rotiZ, "arbitrary_name"));
        assertTrue(IgsRotiParser.isRotiFile(rotiZ, null));

        byte[] plainIonexHeader = hdr("     1.0            IONOSPHERE MAPS     GPS", "IONEX VERSION / TYPE")
                .getBytes(StandardCharsets.UTF_8);
        assertFalse(IgsRotiParser.isRotiFile(plainIonexHeader, "igsg3400.26i"));
    }

    @Test
    void parsesMlatMltGridHandles9999AndSamplesGeographicCoordinates() throws Exception {
        byte[] rotiZ = IonexParserTest.unixCompressLzw(
                buildSampleRotiFile().getBytes(StandardCharsets.UTF_8));

        IgsRotiMap map = IgsRotiParser.parse(
                rotiZ, "roti3400.26f.Z", "CDDIS IGS ROTI", "https://cddis.nasa.gov/roti3400.26f.Z");

        long expectedEpoch = Instant.parse("2026-12-06T12:00:00Z").toEpochMilli();
        assertEquals(expectedEpoch, map.getEpochMillis());
        assertEquals(50.0, map.getMlatStartDeg(), 1e-6);
        assertEquals(90.0, map.getMlatEndDeg(), 1e-6);
        assertEquals(5.0, map.getDmlatDeg(), 1e-6);
        assertEquals(0.0, map.getMltStartHours(), 1e-6);
        assertEquals(24.0, map.getMltEndHours(), 1e-6);
        assertEquals(2.0, map.getDmltHours(), 1e-6);
        assertTrue(map.isNorthernHemisphere());
        assertEquals(9, map.getMlatCount());
        assertEquals(13, map.getMltCount());
        assertTrue(Float.isNaN(map.getRotiTecuPerMin()[0][0]));
        assertEquals(1.65, map.getMaxRoti(), 1e-4);

        // Auroral oval (Tromso ~69.66N, 18.94E -> MLAT ~66.6 deg) should return strong ROTI
        double tromsoRoti = map.sampleAtGeo(69.66, 18.94, expectedEpoch);
        assertTrue(Double.isFinite(tromsoRoti) && tromsoRoti > 1.0,
                "Expected valid auroral ROTI at Tromso, got " + tromsoRoti);

        // Southern hemisphere must return NaN
        assertTrue(Double.isNaN(map.sampleAtGeo(-65.0, 20.0, expectedEpoch)));

        assertThrows(IOException.class, () ->
                IgsRotiParser.parse("BAD DATA".getBytes(StandardCharsets.UTF_8), "bad.26f", "Local", ""));
    }
}
