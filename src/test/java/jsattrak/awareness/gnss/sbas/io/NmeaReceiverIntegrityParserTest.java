package jsattrak.awareness.gnss.sbas.io;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class NmeaReceiverIntegrityParserTest {

    @Test
    void parsesGgaGsaGbsGstAcrossTalkersAndComputesConservativePlBounds() throws Exception {
        String nmea = String.join("\r\n",
                NmeaReceiverIntegrityParser.appendChecksum(
                        "GNGGA,150000.00,4025.2000,N,00342.0000,W,2,11,0.9,650.0,M,51.2,M,2.0,0123"),
                NmeaReceiverIntegrityParser.appendChecksum(
                        "GPGSA,A,3,01,03,06,07,09,12,17,19,,,,,1.7,0.9,1.4,1"),
                NmeaReceiverIntegrityParser.appendChecksum(
                        "GAGSA,A,3,02,05,11,,,,,,,,,,1.7,0.9,1.4,3"),
                NmeaReceiverIntegrityParser.appendChecksum(
                        "GPGBS,150000.00,0.85,0.95,1.60,14,0.001,2.4,0.3"),
                NmeaReceiverIntegrityParser.appendChecksum(
                        "GPGST,150000.00,1.10,1.30,0.90,35.0,0.70,0.80,1.50"))
                + "\r\n";

        NmeaIntegrityLog log = NmeaReceiverIntegrityParser.parse(
                nmea.getBytes(StandardCharsets.UTF_8), "egnos_receiver.nmea");

        assertEquals(5, log.validSentences());
        assertEquals(0, log.rejectedSentences());
        assertEquals(2, log.fixQuality());
        assertTrue(log.isSbasFixActive());
        assertEquals("0123", log.diffStationId());
        assertEquals(2.0, log.diffAgeSec(), 1e-6);
        assertEquals(11, log.numSatellitesUsed());
        assertEquals(40.42, log.latDeg(), 1e-4);
        assertEquals(-3.70, log.lonDeg(), 1e-4);
        assertEquals(650.0, log.altMeters(), 1e-3);
        assertEquals(0.9, log.hdop(), 1e-6);
        assertEquals(1.4, log.vdop(), 1e-6);
        assertEquals(1.7, log.pdop(), 1e-6);

        assertEquals(0.85, log.gbsErrLatMeters(), 1e-6);
        assertEquals(0.95, log.gbsErrLonMeters(), 1e-6);
        assertEquals(1.60, log.gbsErrAltMeters(), 1e-6);
        assertEquals("14", log.gbsFailedPrn());

        assertEquals(0.70, log.gstSigmaLatMeters(), 1e-6);
        assertEquals(0.80, log.gstSigmaLonMeters(), 1e-6);
        assertEquals(1.50, log.gstSigmaAltMeters(), 1e-6);

        double expectedSigmaH = Math.hypot(0.70, 0.80);
        assertEquals(expectedSigmaH, log.sigmaHorizMeters(), 1e-9);
        assertEquals(1.50, log.sigmaVertMeters(), 1e-9);
        assertEquals(6.0 * expectedSigmaH, log.estimatedHplMeters(), 1e-9);
        assertEquals(5.33 * 1.50, log.estimatedVplMeters(), 1e-9);
        assertTrue(log.hasIntegrityBounds());
        assertTrue(log.usedPrns().contains("G01"));
        assertTrue(log.usedPrns().contains("E02"));
    }

    @Test
    void skipsBadChecksumSentenceAndCountsRejectedSentences() throws Exception {
        String validGga = NmeaReceiverIntegrityParser.appendChecksum(
                "GNGGA,150000.00,4025.2000,N,00342.0000,W,2,09,1.0,650.0,M,51.2,M,1.5,0123");
        String validGst = NmeaReceiverIntegrityParser.appendChecksum(
                "GPGST,150000.00,1.00,1.10,0.80,15.0,0.60,0.80,1.40");
        String badChecksumLine = "$GPGBS,150000.00,9.99,9.99,9.99,22,0.1,5.0,1.0*FF";

        String payload = validGga + "\n" + badChecksumLine + "\n" + validGst + "\n";
        NmeaIntegrityLog log = NmeaReceiverIntegrityParser.parse(
                payload.getBytes(StandardCharsets.UTF_8), "bad_checksum.nmea");

        assertEquals(2, log.validSentences());
        assertEquals(1, log.rejectedSentences());
        assertTrue(Double.isNaN(log.gbsErrLatMeters()), "Corrupted GBS line must be skipped");
        assertEquals(6.0 * 1.0, log.estimatedHplMeters(), 1e-9);
        assertEquals(5.33 * 1.40, log.estimatedVplMeters(), 1e-9);

        assertThrows(IOException.class, () ->
                NmeaReceiverIntegrityParser.parse(
                        "$GNGGA,bad*FF\n".getBytes(StandardCharsets.UTF_8), "all_bad.nmea"));
    }

    @Test
    void clearsGbsFailedPrnOnSubsequentBlankSentenceAndRestrictsSystem5OffsetTo33To64() throws Exception {
        String nmea = String.join("\n",
                NmeaReceiverIntegrityParser.appendChecksum(
                        "GNGGA,150000.00,4025.2000,N,00342.0000,W,2,10,0.9,650.0,M,51.2,M,2.0,0123"),
                NmeaReceiverIntegrityParser.appendChecksum(
                        "GPGBS,150000.00,0.85,0.95,1.60,14,0.001,2.4,0.3"),
                NmeaReceiverIntegrityParser.appendChecksum(
                        "GPGBS,150005.00,0.40,0.50,0.90,,0.000,0.0,0.0"),
                NmeaReceiverIntegrityParser.appendChecksum(
                        "GNGSA,A,3,36,121,10,,,,,,,,,,1.5,0.8,1.2,5"))
                + "\n";

        NmeaIntegrityLog log = NmeaReceiverIntegrityParser.parse(
                nmea.getBytes(StandardCharsets.UTF_8), "gbs_clear_and_sys5.nmea");

        assertEquals("", log.gbsFailedPrn(), "Subsequent GBS with blank field 5 must clear gbsFailedPrn");
        assertTrue(log.usedPrns().contains("S123"), "NMEA SBAS slot 36 under systemId=5 must map to S123");
        assertTrue(log.usedPrns().contains("S121"), "Direct PRN 121 under systemId=5 must stay S121");
        assertTrue(log.usedPrns().contains("S10"), "Slot 10 (<33) under systemId=5 must not receive +87 offset");
    }
}
