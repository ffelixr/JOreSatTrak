package jsattrak.awareness.gnss.sbas.io;

import java.util.Locale;

/**
 * RTCA DO-229D/E 24-bit CRC-24Q encoder and frame verifier for 250-bit SBAS navigation messages
 * padded to 256 bits (32 bytes / 64 hex characters in EMS archives).
 */
public final class SbasCrc24q {

    /** RTCA DO-229 / RTCM3 CRC-24Q generator polynomial: x^24 + x^23 + x^18 + ... + x + 1. */
    public static final int POLYNOMIAL = 0x1864CFB;
    private static final int POLYNOMIAL_LOW24 = POLYNOMIAL & 0xFFFFFF;
    private static final int MESSAGE_BITS = 226;
    private static final int FRAME_BITS = 250;
    private static final int FRAME_BYTES = 32;
    private static final char[] HEX_UPPER = "0123456789ABCDEF".toCharArray();

    private SbasCrc24q() {
    }

    /**
     * Computes MSB-first CRC-24Q over {@code bitLength} bits of {@code msgBytes} (init {@code 0x000000}).
     */
    public static int compute(byte[] msgBytes, int bitLength) {
        if (msgBytes == null) {
            throw new IllegalArgumentException("msgBytes must not be null");
        }
        if (bitLength < 0 || ((bitLength + 7) / 8) > msgBytes.length) {
            throw new IllegalArgumentException(
                    "Invalid bitLength=" + bitLength + " for byte array length " + msgBytes.length);
        }
        int crc = 0;
        for (int i = 0; i < bitLength; i++) {
            int bit = (msgBytes[i >>> 3] >>> (7 - (i & 7))) & 1;
            int msb = (crc >>> 23) & 1;
            crc = (crc << 1) & 0xFFFFFF;
            if ((msb ^ bit) != 0) {
                crc ^= POLYNOMIAL_LOW24;
            }
        }
        return crc & 0xFFFFFF;
    }

    /**
     * Verifies a 250-bit SBAS frame stored MSB-aligned in a 32-byte EMS frame buffer.
     */
    public static boolean verifyFrame250(byte[] frame32Bytes) {
        if (frame32Bytes == null || frame32Bytes.length < FRAME_BYTES) {
            return false;
        }
        return compute(frame32Bytes, FRAME_BITS) == 0;
    }

    /**
     * Encodes an 8-bit preamble, 6-bit Message Type, and 27-byte MSB-aligned 212-bit payload,
     * appending the 24-bit CRC-24Q parity and 6 trailing zero pad bits into 64 uppercase hex chars.
     */
    public static String encodeFrameHex64(int preamble8, int mt6, byte[] payload212Bits) {
        byte[] frame = new byte[FRAME_BYTES];
        writeBits(frame, 0, 8, preamble8 & 0xFFL);
        writeBits(frame, 8, 6, mt6 & 0x3FL);
        if (payload212Bits != null) {
            int maxBits = Math.min(212, payload212Bits.length * 8);
            for (int i = 0; i < maxBits; i++) {
                int bit = (payload212Bits[i >>> 3] >>> (7 - (i & 7))) & 1;
                if (bit != 0) {
                    int dst = 14 + i;
                    frame[dst >>> 3] |= (byte) (1 << (7 - (dst & 7)));
                }
            }
        }
        int crc = compute(frame, MESSAGE_BITS);
        writeBits(frame, MESSAGE_BITS, 24, crc & 0xFFFFFFL);
        // Bits 250..255 remain zero padding bits.
        return encodeHex(frame);
    }

    /**
     * Encodes an 8-bit preamble, 6-bit Message Type, and big-endian 64-bit payload words (first
     * 212 bits used) into a CRC-24Q verified 64-character uppercase EMS hex string.
     */
    public static String encodeFrameHex64(int preamble8, int mt6, long[] payloadWords) {
        byte[] payload27 = new byte[27];
        if (payloadWords != null) {
            int bitPos = 0;
            for (long word : payloadWords) {
                for (int b = 63; b >= 0 && bitPos < 212; b--, bitPos++) {
                    if (((word >>> b) & 1L) != 0L) {
                        payload27[bitPos >>> 3] |= (byte) (1 << (7 - (bitPos & 7)));
                    }
                }
            }
        }
        return encodeFrameHex64(preamble8, mt6, payload27);
    }

    /**
     * Decodes a 64-character hex EMS frame into 32 bytes.
     */
    public static byte[] decodeHex64(String hex64) {
        if (hex64 == null) {
            throw new IllegalArgumentException("EMS hex frame must not be null");
        }
        String trimmed = hex64.trim();
        if (trimmed.length() != FRAME_BYTES * 2) {
            throw new IllegalArgumentException("Expected 64 hex characters, got " + trimmed.length());
        }
        byte[] out = new byte[FRAME_BYTES];
        for (int i = 0; i < FRAME_BYTES; i++) {
            int hi = Character.digit(trimmed.charAt(i * 2), 16);
            int lo = Character.digit(trimmed.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) {
                throw new IllegalArgumentException("Invalid hex character in EMS frame: " + trimmed);
            }
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    /**
     * Formats {@code bytes} as uppercase hexadecimal.
     */
    public static String encodeHex(byte[] bytes) {
        if (bytes == null) {
            return "";
        }
        char[] chars = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            chars[i * 2] = HEX_UPPER[v >>> 4];
            chars[i * 2 + 1] = HEX_UPPER[v & 0x0F];
        }
        return new String(chars).toUpperCase(Locale.US);
    }

    static void writeBits(byte[] buf, int startBit, int bitLength, long value) {
        for (int i = 0; i < bitLength; i++) {
            int bit = (int) ((value >>> (bitLength - 1 - i)) & 1L);
            int dst = startBit + i;
            if (bit != 0) {
                buf[dst >>> 3] |= (byte) (1 << (7 - (dst & 7)));
            } else {
                buf[dst >>> 3] &= (byte) ~(1 << (7 - (dst & 7)));
            }
        }
    }
}
