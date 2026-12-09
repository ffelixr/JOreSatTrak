package jsattrak.awareness.gnss.sbas.io;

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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPOutputStream;
import jsattrak.awareness.gnss.sbas.SbasSystem;
import org.junit.jupiter.api.Test;

class SbasEmsParserTest {

    @Test
    void computesAndVerifiesDo229Crc24qAndDetectsEverySingleBitError() {
        byte[] payload27 = new byte[27];
        SbasEmsParser.writeBits(payload27, 0, 2, 1); // IODF
        SbasEmsParser.writeBits(payload27, 2, 2, 1); // IODP
        SbasEmsParser.writeBits(payload27, 4, 12, 10); // +1.25 m

        String hex64 = SbasCrc24q.encodeFrameHex64(0x53, 2, payload27);
        assertEquals(64, hex64.length());
        assertEquals(hex64.toUpperCase(Locale.US), hex64);

        byte[] frame32 = SbasCrc24q.decodeHex64(hex64);
        assertEquals(32, frame32.length);
        assertTrue(SbasCrc24q.verifyFrame250(frame32));
        assertEquals(0, SbasCrc24q.compute(frame32, 250));
        assertEquals(0, frame32[31] & 0x3F, "Trailing 6 pad bits must be zero");

        // Overload taking long[] payloadWords
        long[] words = new long[4];
        for (int b = 0; b < 212; b++) {
            int bit = (payload27[b >>> 3] >>> (7 - (b & 7))) & 1;
            if (bit != 0) {
                words[b >>> 6] |= 1L << (63 - (b & 63));
            }
        }
        assertEquals(hex64, SbasCrc24q.encodeFrameHex64(0x53, 2, words));

        // Flip every single bit in 0..249 and ensure CRC-24Q rejects all 250 single-bit errors
        for (int bitPos = 0; bitPos < 250; bitPos++) {
            byte[] corrupted = frame32.clone();
            corrupted[bitPos >>> 3] ^= (byte) (1 << (7 - (bitPos & 7)));
            assertFalse(SbasCrc24q.verifyFrame250(corrupted),
                    "Bit flip at position " + bitPos + " must fail CRC-24Q");
        }
    }

    @Test
    void decodesMt1Mt2Mt25Mt18Mt26AndEnforcesUdreiAndIgpMappings() throws Exception {
        StringBuilder ems = new StringBuilder();
        ems.append("# Synthetic EGNOS EMS test stream\n");
        ems.append(emsLine(123, "28 05 10 15 00 00", 1, buildMt1Payload(1, 1, 12)));
        ems.append(emsLine(123, "28 05 10 15 00 01", 2, buildMt2SamplePayload()));
        ems.append(emsLine(123, "28 05 10 15 00 02", 25, buildMt25Vel0Payload(
                1, 1, 42, 12, -6, 2, 16, 0, 0, 0, 0, 0, 0)));
        ems.append(emsLine(123, "28 05 10 15 00 03", 18, buildMt18EuropePayload(1)));
        ems.append(emsLine(123, "28 05 10 15 00 04", 26, buildMt26EuropePayload(1)));

        List<SbasCorrectionSnapshot> snapshots = SbasEmsParser.parse(
                ems.toString().getBytes(StandardCharsets.UTF_8), "egnos_test.ems", "Unit Test EMS");
        assertEquals(1, snapshots.size());

        SbasCorrectionSnapshot snap = SbasEmsParser.latestSnapshotForPrn(snapshots, 123).orElseThrow();
        assertEquals(123, snap.sbasPrn());
        assertEquals(SbasSystem.EGNOS, snap.system());
        assertEquals(Instant.parse("2028-05-10T15:00:04Z").toEpochMilli(), snap.epochMillis());
        assertTrue(snap.isOperational());
        assertFalse(snap.mt0TestMode());
        assertEquals(1, snap.iodp());
        assertEquals(1, snap.iodi());
        assertEquals(5, snap.crcValidFrames());
        assertEquals(0, snap.crcRejectedFrames());
        assertEquals("Unit Test EMS", snap.sourceName());

        // Fast corrections and UDREI eligibility gate
        SbasFastCorrection g01 = snap.fastCorrections().get("G01");
        assertNotNull(g01);
        assertEquals(1.25, g01.fcMeters(), 1e-9);
        assertEquals(4, g01.udrei());
        assertTrue(snap.isPrnEligible("G01"));

        SbasFastCorrection g10 = snap.fastCorrections().get("G10");
        assertNotNull(g10);
        assertEquals(14, g10.udrei());
        assertFalse(snap.isPrnEligible("G10"), "UDREI=14 must not be eligible");

        // Long-term corrections (MT 25 velocity code 0)
        SbasLongTermCorrection lt01 = snap.longTermCorrections().get("G01");
        assertNotNull(lt01);
        assertEquals(1.50, lt01.dxMeters(), 1e-9);
        assertEquals(-0.75, lt01.dyMeters(), 1e-9);
        assertEquals(0.25, lt01.dzMeters(), 1e-9);
        assertEquals(16 * Math.scalb(1.0, -31), lt01.daf0Sec(), 1e-16);
        assertEquals(42, lt01.iode());

        // European IGPs from Band 4 (MT 18 + MT 26)
        assertEquals(3, snap.igpPoints().size());
        SbasIgpPoint igp0 = snap.igpPoints().get(0);
        assertEquals(4, igp0.band());
        assertEquals(40.0, igp0.latDeg(), 1e-6);
        assertEquals(-5.0, igp0.lonDeg(), 1e-6);
        assertEquals(2.50, igp0.verticalDelayMeters(), 1e-9);
        assertEquals(6, igp0.givei());
    }

    @Test
    void rejectsCorruptedMt2FrameAndFlagsMt0TestMode() throws Exception {
        String validMt1 = emsLine(123, "28 05 10 15 00 00", 1, buildMt1Payload(1, 1, 12));
        String validMt2Hex = SbasCrc24q.encodeFrameHex64(0x9A, 2, buildMt2SamplePayload());
        // Flip 1 bit in the MT 2 payload hex string (character index 10)
        char flipped = validMt2Hex.charAt(10) == 'F' ? 'E' : (char) (validMt2Hex.charAt(10) ^ 1);
        if (!Character.isDigit(flipped) && (flipped < 'A' || flipped > 'F')) {
            flipped = validMt2Hex.charAt(10) == '0' ? '1' : '0';
        }
        String corruptedMt2Hex = validMt2Hex.substring(0, 10) + flipped + validMt2Hex.substring(11);
        String corruptedMt2 = String.format(Locale.US, "%3d 28 05 10 15 00 01 %2d %s%n", 123, 2, corruptedMt2Hex);

        // PRN 121 broadcasts MT 0 (Test / Don't Use)
        String mt0Line = emsLine(121, "28 05 10 15 00 02", 0, new byte[27]);

        List<SbasCorrectionSnapshot> snapshots = SbasEmsParser.parse(
                (validMt1 + corruptedMt2 + mt0Line).getBytes(StandardCharsets.UTF_8),
                "corrupt_and_mt0.ems",
                "Corrupt Test");

        SbasCorrectionSnapshot prn123 = SbasEmsParser.latestSnapshotForPrn(snapshots, 123).orElseThrow();
        assertEquals(1, prn123.crcValidFrames());
        assertEquals(1, prn123.crcRejectedFrames());
        assertTrue(prn123.fastCorrections().isEmpty(), "Corrupted MT 2 must not be applied");

        SbasCorrectionSnapshot prn121 = SbasEmsParser.latestSnapshotForPrn(snapshots, 121).orElseThrow();
        assertTrue(prn121.mt0TestMode());
        assertFalse(prn121.isOperational());
        assertFalse(prn121.isPrnEligible("G01"));
    }

    @Test
    void doesNotMarkZeroValidFramePrnAsOperationalAndPreservesRejectedCount() throws Exception {
        String valid123 = emsLine(123, "28 05 10 15 00 00", 1, buildMt1Payload(1, 1, 12));
        String valid121Hex = SbasCrc24q.encodeFrameHex64(0x53, 1, buildMt1Payload(1, 1, 12));
        char flipped = valid121Hex.charAt(12) == '0' ? '1' : '0';
        String bad121 = String.format(Locale.US, "%3d 28 05 10 15 00 00 %2d %s%n",
                121, 1, valid121Hex.substring(0, 12) + flipped + valid121Hex.substring(13));

        List<SbasCorrectionSnapshot> snapshots = SbasEmsParser.parse(
                (bad121 + valid123).getBytes(StandardCharsets.UTF_8), "zero_valid_prn.ems", "Zero Valid PRN Test");
        SbasCorrectionSnapshot prn121 = SbasEmsParser.latestSnapshotForPrn(snapshots, 121).orElseThrow();
        assertEquals(0, prn121.crcValidFrames());
        assertEquals(1, prn121.crcRejectedFrames());
        assertFalse(prn121.isOperational(), "0-valid-frame snapshot must not report isOperational()");
        assertFalse(prn121.isPrnEligible("G01"));

        SbasCorrectionSnapshot prn123 = SbasEmsParser.latestSnapshotForPrn(snapshots, 123).orElseThrow();
        assertEquals(1, prn123.crcValidFrames());
        assertTrue(prn123.isOperational());
    }

    @Test
    void decodesAdditionalMessageTypesAndBandGridBoundaries() throws Exception {
        // Verify Band 0..10 coordinate table totals (2192 total DO-229 IGPs)
        assertTrue(SbasEmsParser.igpCoordinates(0, 1).isPresent());
        assertEquals(-180.0, SbasEmsParser.igpCoordinates(0, 1).orElseThrow()[1], 1e-6);
        assertEquals(-75.0, SbasEmsParser.igpCoordinates(0, 1).orElseThrow()[0], 1e-6);
        assertEquals(85.0, SbasEmsParser.igpCoordinates(0, 28).orElseThrow()[0], 1e-6);
        assertTrue(SbasEmsParser.igpCoordinates(1, 1).isPresent());
        assertEquals(-85.0, SbasEmsParser.igpCoordinates(1, 1).orElseThrow()[0], 1e-6);
        assertEquals(-140.0, SbasEmsParser.igpCoordinates(1, 1).orElseThrow()[1], 1e-6);
        assertTrue(SbasEmsParser.igpCoordinates(8, 200).isPresent());
        assertFalse(SbasEmsParser.igpCoordinates(8, 201).isPresent(), "Band 8 has 200 IGPs");
        assertTrue(SbasEmsParser.igpCoordinates(9, 192).isPresent());
        assertEquals(85.0, SbasEmsParser.igpCoordinates(9, 192).orElseThrow()[0], 1e-6);
        assertFalse(SbasEmsParser.igpCoordinates(9, 193).isPresent());
        assertTrue(SbasEmsParser.igpCoordinates(10, 192).isPresent());
        assertEquals(-85.0, SbasEmsParser.igpCoordinates(10, 192).orElseThrow()[0], 1e-6);

        // MT 1 + MT 6 + MT 7 + MT 9 + MT 17 + MT 24 + MT 25(vel=1) + MT 27 + Band 0/1 MT 18/26
        StringBuilder ems = new StringBuilder();
        ems.append(emsLine(131, "28 05 10 15 00 00", 1, buildMt1Payload(2, 1, 12)));
        ems.append(emsLine(131, "28 05 10 15 00 01", 24, buildMt24Payload(2, 0, 3)));
        ems.append(emsLine(131, "28 05 10 15 00 02", 6, buildMt6Payload(15))); // marks G01..G12 UDREI=15
        ems.append(emsLine(131, "28 05 10 15 00 03", 7, buildMt7Payload(2)));
        ems.append(emsLine(131, "28 05 10 15 00 04", 9, new byte[27]));
        ems.append(emsLine(131, "28 05 10 15 00 05", 17, new byte[27]));
        ems.append(emsLine(131, "28 05 10 15 00 06", 25, buildMt25Vel1Payload(2, 2, 77, 16, -8, 4, 8, -4)));
        ems.append(emsLine(131, "28 05 10 15 00 07", 27, new byte[27]));

        byte[] mt18Band0 = new byte[27];
        SbasEmsParser.writeBits(mt18Band0, 0, 4, 2); // num bands
        SbasEmsParser.writeBits(mt18Band0, 4, 4, 0); // band 0
        SbasEmsParser.writeBits(mt18Band0, 8, 2, 3); // IODI=3
        SbasEmsParser.writeBits(mt18Band0, 10, 1, 1); // IGP #1 (-75, -180)
        ems.append(emsLine(131, "28 05 10 15 00 08", 18, mt18Band0));

        byte[] mt26Band0 = new byte[27];
        SbasEmsParser.writeBits(mt26Band0, 0, 4, 0);
        SbasEmsParser.writeBits(mt26Band0, 4, 4, 0);
        SbasEmsParser.writeBits(mt26Band0, 8, 9, 12); // 1.5 m
        SbasEmsParser.writeBits(mt26Band0, 17, 4, 5); // GIVEI=5
        SbasEmsParser.writeBits(mt26Band0, 203, 2, 3); // IODI=3
        ems.append(emsLine(131, "28 05 10 15 00 09", 26, mt26Band0));

        List<SbasCorrectionSnapshot> snapshots = SbasEmsParser.parse(
                ems.toString().getBytes(StandardCharsets.UTF_8), "waas_mt.ems", "WAAS MT Test");
        SbasCorrectionSnapshot snap = SbasEmsParser.latestSnapshotForPrn(snapshots, 131).orElseThrow();
        assertEquals(SbasSystem.WAAS, snap.system());
        assertEquals(10, snap.crcValidFrames());
        assertEquals(15, snap.fastCorrections().get("G01").udrei());
        assertFalse(snap.isPrnEligible("G01"));
        assertNotNull(snap.longTermCorrections().get("G02"));
        assertEquals(2.0, snap.longTermCorrections().get("G02").dxMeters(), 1e-9);
        assertEquals(-4 * Math.scalb(1.0, -39), snap.longTermCorrections().get("G02").daf1SecPerSec(), 1e-18);
        assertEquals(1, snap.messageTypeCounts().get(7));
        assertEquals(1, snap.messageTypeCounts().get(9));
        assertEquals(1, snap.messageTypeCounts().get(17));
        assertEquals(1, snap.messageTypeCounts().get(24));
        assertEquals(1, snap.messageTypeCounts().get(27));
        assertEquals(1, snap.igpPoints().size());
        assertEquals(-75.0, snap.igpPoints().get(0).latDeg(), 1e-6);
    }

    @Test
    void decompressesGzipAndUnixZAndRejectsEmptyOrInvalidStreams() throws Exception {
        String emsText = emsLine(123, "28 05 10 15 00 00", 1, buildMt1Payload(1, 1, 12))
                + emsLine(123, "28 05 10 15 00 01", 2, buildMt2SamplePayload());
        byte[] plain = emsText.getBytes(StandardCharsets.UTF_8);

        ByteArrayOutputStream gzOut = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(gzOut)) {
            gz.write(plain);
        }
        List<SbasCorrectionSnapshot> fromGz = SbasEmsParser.parse(gzOut.toByteArray(), "egnos.ems.gz", "GZIP EMS");
        assertEquals(2, fromGz.get(0).crcValidFrames());
        assertEquals(1.25, fromGz.get(0).fastCorrections().get("G01").fcMeters(), 1e-9);

        byte[] unixZ = unixCompressLzw(plain);
        List<SbasCorrectionSnapshot> fromZ = SbasEmsParser.parse(unixZ, "egnos.ems.Z", "Unix Z EMS");
        assertEquals(2, fromZ.get(0).crcValidFrames());
        assertEquals(1.25, fromZ.get(0).fastCorrections().get("G01").fcMeters(), 1e-9);

        IOException garbageEx = assertThrows(IOException.class, () ->
                SbasEmsParser.parse("NOT AN EMS FILE\nGARBAGE\n".getBytes(StandardCharsets.UTF_8), "bad.ems", "Bad"));
        assertFalse(garbageEx.getMessage().isBlank());

        assertThrows(IOException.class, () -> SbasEmsParser.parse(new byte[0], "empty.ems", "Empty"));
    }

    @Test
    void buffersOutOfOrderMt2AndMt26UntilMatchingIodpIodiArrivesAndIgnoresMismatchedIodp() throws Exception {
        // MT 2 (IODP=1) and MT 26 (IODI=1) arrive BEFORE MT 1 (IODP=1) and MT 18 (IODI=1),
        // plus an MT 2 with mismatched IODP=3 that must NOT overwrite G01.
        byte[] mt2Mismatch = new byte[27];
        SbasEmsParser.writeBits(mt2Mismatch, 0, 2, 1);
        SbasEmsParser.writeBits(mt2Mismatch, 2, 2, 3); // mismatched IODP=3
        SbasEmsParser.writeBits(mt2Mismatch, 4, 12, 80); // +10.0 m
        SbasEmsParser.writeBits(mt2Mismatch, 160, 4, 15);

        String ems = emsLine(123, "28 05 10 15 00 00", 2, buildMt2SamplePayload())
                + emsLine(123, "28 05 10 15 00 01", 26, buildMt26EuropePayload(1))
                + emsLine(123, "28 05 10 15 00 02", 1, buildMt1Payload(1, 1, 12))
                + emsLine(123, "28 05 10 15 00 03", 18, buildMt18EuropePayload(1))
                + emsLine(123, "28 05 10 15 00 04", 2, mt2Mismatch);

        List<SbasCorrectionSnapshot> snapshots = SbasEmsParser.parse(
                ems.getBytes(StandardCharsets.UTF_8), "out_of_order.ems", "Out Of Order");
        SbasCorrectionSnapshot snap = SbasEmsParser.latestSnapshotForPrn(snapshots, 123).orElseThrow();
        assertEquals(5, snap.crcValidFrames());
        assertEquals(1.25, snap.fastCorrections().get("G01").fcMeters(), 1e-9);
        assertEquals(4, snap.fastCorrections().get("G01").udrei());
        assertEquals(3, snap.igpPoints().size());
        assertEquals(2.50, snap.igpPoints().get(0).verticalDelayMeters(), 1e-9);
    }

    @Test
    void enforcesMt6PriorFcAndIodfMatchingRules() throws Exception {
        // Case (a) + alert: MT 1 enables G01..G15, no MT 2 yet; MT 6 sets G01..G04 UDREI=4, G05 UDREI=15.
        // G01..G04 must NOT be fabricated as eligible 0.0 m FCs; G05 alert must be recorded.
        byte[] mt6NoPrior = buildMt6Payload(0, 4);
        SbasEmsParser.writeBits(mt6NoPrior, 8 + 4 * 4, 4, 15); // G05 alert UDREI=15

        String caseA = emsLine(123, "28 05 10 15 00 00", 1, buildMt1Payload(1, 1, 15))
                + emsLine(123, "28 05 10 15 00 01", 6, mt6NoPrior)
                + emsLine(123, "28 05 10 15 00 02", 6, buildMt6Payload(0, 4));
        SbasCorrectionSnapshot snapA = SbasEmsParser.parse(
                caseA.getBytes(StandardCharsets.UTF_8), "mt6_no_prior.ems", "MT6 No Prior").get(0);
        assertFalse(snapA.fastCorrections().containsKey("G01"),
                "MT 6 with UDREI <= 13 must not fabricate 0.0 m FC without prior MT 2-5/24");
        assertFalse(snapA.isPrnEligible("G01"));
        assertEquals(15, snapA.fastCorrections().get("G05").udrei());
        assertFalse(snapA.isPrnEligible("G05"),
                "Prior MT 6 alert without MT 2-5/24 must not become eligible on subsequent MT 6");

        // Case (b) & (c): MT 2 sets IODF=2 (G01 +1.25 m UDREI=4; G02 -0.50 m UDREI=4).
        // 1) MT 6 with matching IODF=2 updates G01 UDREI=6 while preserving +1.25 m FC.
        // 2) MT 6 with IODF=3 updates G01 UDREI=3 while preserving +1.25 m FC.
        // 3) MT 6 with mismatched IODF=1 marks G01 UDREI=14 (Not Monitored).
        // 4) MT 6 with UDREI=15 alert always applies even if IODF=1 mismatches.
        byte[] mt6MatchIodf2 = buildMt6Payload(2, 6);
        byte[] mt6WildcardIodf3 = buildMt6Payload(3, 3);
        byte[] mt6MismatchIodf1 = buildMt6Payload(1, 2);
        SbasEmsParser.writeBits(mt6MismatchIodf1, 8 + 4, 4, 15); // G02 alert UDREI=15

        String matchAndWildcard = emsLine(123, "28 05 10 15 00 00", 1, buildMt1Payload(1, 1, 13))
                + emsLine(123, "28 05 10 15 00 01", 2, buildMt2SamplePayload())
                + emsLine(123, "28 05 10 15 00 02", 6, mt6MatchIodf2);
        SbasCorrectionSnapshot snapMatch = SbasEmsParser.parse(
                matchAndWildcard.getBytes(StandardCharsets.UTF_8), "mt6_match.ems", "MT6 Match").get(0);
        assertEquals(1.25, snapMatch.fastCorrections().get("G01").fcMeters(), 1e-9);
        assertEquals(6, snapMatch.fastCorrections().get("G01").udrei());
        assertTrue(snapMatch.isPrnEligible("G01"));

        String wildcard = matchAndWildcard
                + emsLine(123, "28 05 10 15 00 03", 6, mt6WildcardIodf3);
        SbasCorrectionSnapshot snapWildcard = SbasEmsParser.parse(
                wildcard.getBytes(StandardCharsets.UTF_8), "mt6_wildcard.ems", "MT6 Wildcard").get(0);
        assertEquals(1.25, snapWildcard.fastCorrections().get("G01").fcMeters(), 1e-9);
        assertEquals(3, snapWildcard.fastCorrections().get("G01").udrei());
        assertTrue(snapWildcard.isPrnEligible("G01"));

        String mismatch = wildcard
                + emsLine(123, "28 05 10 15 00 04", 6, mt6MismatchIodf1);
        SbasCorrectionSnapshot snapMismatch = SbasEmsParser.parse(
                mismatch.getBytes(StandardCharsets.UTF_8), "mt6_mismatch.ems", "MT6 Mismatch").get(0);
        assertEquals(14, snapMismatch.fastCorrections().get("G01").udrei(),
                "Mismatched IODF (!=3) must mark UDREI=14");
        assertFalse(snapMismatch.isPrnEligible("G01"));
        assertEquals(15, snapMismatch.fastCorrections().get("G02").udrei(),
                "UDREI >= 14 alerts must always apply");
        assertFalse(snapMismatch.isPrnEligible("G02"));
    }

    private static String emsLine(int prn, String yymmddhhmmss, int mt, byte[] payload27) {
        int preamble = 0x53;
        String hex = SbasCrc24q.encodeFrameHex64(preamble, mt, payload27);
        return String.format(Locale.US, "%3d %s %2d %s%n", prn, yymmddhhmmss, mt, hex);
    }

    private static byte[] buildMt1Payload(int iodp, int firstPrn, int lastPrn) {
        byte[] p = new byte[27];
        for (int prn = firstPrn; prn <= lastPrn; prn++) {
            SbasEmsParser.writeBits(p, prn - 1, 1, 1);
        }
        SbasEmsParser.writeBits(p, 210, 2, iodp);
        return p;
    }

    private static byte[] buildMt2SamplePayload() {
        byte[] p = new byte[27];
        SbasEmsParser.writeBits(p, 0, 2, 2); // IODF
        SbasEmsParser.writeBits(p, 2, 2, 1); // IODP
        // Slot 0 (G01): FC = +1.25 m (+10), UDREI = 4
        SbasEmsParser.writeBits(p, 4, 12, 10);
        SbasEmsParser.writeBits(p, 160, 4, 4);
        // Slots 1..8 (G02..G09): FC = -0.50 m (-4), UDREI = 4
        for (int s = 1; s <= 8; s++) {
            SbasEmsParser.writeBits(p, 4 + s * 12, 12, -4);
            SbasEmsParser.writeBits(p, 160 + s * 4, 4, 4);
        }
        // Slot 9 (G10): FC = 0.0 m, UDREI = 14 (Not Monitored)
        SbasEmsParser.writeBits(p, 4 + 9 * 12, 12, 0);
        SbasEmsParser.writeBits(p, 160 + 9 * 4, 4, 14);
        // Slots 10..12: UDREI = 15 (Do Not Use)
        for (int s = 10; s < 13; s++) {
            SbasEmsParser.writeBits(p, 160 + s * 4, 4, 15);
        }
        return p;
    }

    private static byte[] buildMt24Payload(int iodp, int blockId, int udrei) {
        byte[] p = new byte[27];
        for (int i = 0; i < 6; i++) {
            SbasEmsParser.writeBits(p, i * 12, 12, 4); // +0.5 m
            SbasEmsParser.writeBits(p, 72 + i * 4, 4, udrei);
        }
        SbasEmsParser.writeBits(p, 96, 2, iodp);
        SbasEmsParser.writeBits(p, 98, 2, blockId);
        SbasEmsParser.writeBits(p, 100, 2, 1); // IODF
        return p;
    }

    private static byte[] buildMt6Payload(int udrei) {
        return buildMt6Payload(3, udrei);
    }

    private static byte[] buildMt6Payload(int iodf, int udrei) {
        byte[] p = new byte[27];
        SbasEmsParser.writeBits(p, 0, 2, iodf);
        SbasEmsParser.writeBits(p, 2, 2, iodf);
        SbasEmsParser.writeBits(p, 4, 2, iodf);
        SbasEmsParser.writeBits(p, 6, 2, iodf);
        for (int s = 0; s < 51; s++) {
            SbasEmsParser.writeBits(p, 8 + s * 4, 4, udrei);
        }
        return p;
    }

    private static byte[] buildMt7Payload(int iodp) {
        byte[] p = new byte[27];
        SbasEmsParser.writeBits(p, 0, 4, 4); // t_lat
        SbasEmsParser.writeBits(p, 4, 2, iodp);
        return p;
    }

    private static byte[] buildMt25Vel0Payload(
            int iodp,
            int mask1, int iode1, int dx1, int dy1, int dz1, int daf0_1,
            int mask2, int iode2, int dx2, int dy2, int dz2, int daf0_2) {
        byte[] p = new byte[27];
        // Half 0 (bits 0..105): velCode=0
        SbasEmsParser.writeBits(p, 0, 1, 0);
        SbasEmsParser.writeBits(p, 1, 6, mask1);
        SbasEmsParser.writeBits(p, 7, 8, iode1);
        SbasEmsParser.writeBits(p, 15, 9, dx1);
        SbasEmsParser.writeBits(p, 24, 9, dy1);
        SbasEmsParser.writeBits(p, 33, 9, dz1);
        SbasEmsParser.writeBits(p, 42, 10, daf0_1);
        SbasEmsParser.writeBits(p, 52, 6, mask2);
        SbasEmsParser.writeBits(p, 58, 8, iode2);
        SbasEmsParser.writeBits(p, 66, 9, dx2);
        SbasEmsParser.writeBits(p, 75, 9, dy2);
        SbasEmsParser.writeBits(p, 84, 9, dz2);
        SbasEmsParser.writeBits(p, 93, 10, daf0_2);
        SbasEmsParser.writeBits(p, 103, 2, iodp);
        return p;
    }

    private static byte[] buildMt25Vel1Payload(
            int iodp, int mask, int iode, int dx, int dy, int dz, int daf0, int daf1) {
        byte[] p = new byte[27];
        SbasEmsParser.writeBits(p, 0, 1, 1); // velCode=1
        SbasEmsParser.writeBits(p, 1, 6, mask);
        SbasEmsParser.writeBits(p, 7, 8, iode);
        SbasEmsParser.writeBits(p, 15, 11, dx);
        SbasEmsParser.writeBits(p, 26, 11, dy);
        SbasEmsParser.writeBits(p, 37, 11, dz);
        SbasEmsParser.writeBits(p, 48, 11, daf0);
        SbasEmsParser.writeBits(p, 59, 8, 0); // ddx
        SbasEmsParser.writeBits(p, 67, 8, 0); // ddy
        SbasEmsParser.writeBits(p, 75, 8, 0); // ddz
        SbasEmsParser.writeBits(p, 83, 8, daf1);
        SbasEmsParser.writeBits(p, 91, 13, 3375); // 15:00 UTC = 54000s / 16
        SbasEmsParser.writeBits(p, 104, 2, iodp);
        return p;
    }

    private static byte[] buildMt18EuropePayload(int iodi) {
        byte[] p = new byte[27];
        SbasEmsParser.writeBits(p, 0, 4, 1); // 1 band
        SbasEmsParser.writeBits(p, 4, 4, 4); // Band 4 (-20..+15)
        SbasEmsParser.writeBits(p, 8, 2, iodi);
        int[] indices = {
                SbasEmsParser.findIgpIndex(4, 40.0, -5.0).orElseThrow(),
                SbasEmsParser.findIgpIndex(4, 45.0, -5.0).orElseThrow(),
                SbasEmsParser.findIgpIndex(4, 40.0, 0.0).orElseThrow()
        };
        for (int idx1 : indices) {
            SbasEmsParser.writeBits(p, 10 + (idx1 - 1), 1, 1);
        }
        return p;
    }

    private static byte[] buildMt26EuropePayload(int iodi) {
        byte[] p = new byte[27];
        SbasEmsParser.writeBits(p, 0, 4, 4); // Band 4
        SbasEmsParser.writeBits(p, 4, 4, 0); // Block 0
        int[] rawDelays = {20, 24, 22}; // 2.50 m, 3.00 m, 2.75 m
        for (int i = 0; i < rawDelays.length; i++) {
            SbasEmsParser.writeBits(p, 8 + i * 13, 9, rawDelays[i]);
            SbasEmsParser.writeBits(p, 8 + i * 13 + 9, 4, 6); // GIVEI=6
        }
        for (int i = 3; i < 15; i++) {
            SbasEmsParser.writeBits(p, 8 + i * 13 + 9, 4, 15);
        }
        SbasEmsParser.writeBits(p, 203, 2, iodi);
        return p;
    }

    private static byte[] unixCompressLzw(byte[] input) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0x1F);
        out.write(0x9D);
        int maxBits = 12;
        out.write(0x80 | maxBits);

        int bitBuf = 0;
        int bitCount = 0;
        int curBits = 9;
        int nextCode = 257;
        int maxTableSize = 1 << maxBits;

        Map<String, Integer> dict = new HashMap<>();
        for (int i = 0; i < 256; i++) {
            dict.put(String.valueOf((char) i), i);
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
