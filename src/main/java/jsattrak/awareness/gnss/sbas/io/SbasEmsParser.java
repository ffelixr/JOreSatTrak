package jsattrak.awareness.gnss.sbas.io;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeMap;
import jsattrak.awareness.gnss.ionosphere.io.IonexCompressionUtil;
import jsattrak.awareness.gnss.sbas.SbasSystem;

/**
 * RTCA DO-229D/E 1 Hz SBAS EMS message decoder supporting plain, {@code .gz}, and {@code .Z}
 * streams with strict CRC-24Q verification and decoding of Message Types
 * {@code 0, 1, 2-5, 6, 7, 9, 17, 18, 24, 25, 26, 27}.
 */
public final class SbasEmsParser {

    private static final double SCALE_0_125 = 0.125;
    private static final double SCALE_DAF0 = Math.scalb(1.0, -31);
    private static final double SCALE_DAF1 = Math.scalb(1.0, -39);
    private static final long MILLIS_PER_DAY = 86_400_000L;
    private static final int MAX_PRN_MASK_SLOTS = 51;
    private static final int MAX_IGPS_PER_BAND = 201;

    private static final double[][][] IGP_COORDS = buildIgpCoordinateTable();
    private static final int[] BAND_MAX_IGP = {
            201, 201, 201, 201, 201, 201, 201, 201, 200, 192, 192
    };

    private SbasEmsParser() {
    }

    /**
     * Parses an EMS / SBS byte stream (plain, {@code .gz}, or {@code .Z}) into per-PRN decoded
     * {@link SbasCorrectionSnapshot} records sorted by SBAS PRN.
     *
     * @throws IOException when decompression fails or zero CRC-valid EMS frames are found
     */
    public static List<SbasCorrectionSnapshot> parse(
            byte[] rawBytes, String fileName, String sourceName) throws IOException {
        String safeSource = (sourceName != null && !sourceName.isBlank())
                ? sourceName.trim()
                : (fileName != null && !fileName.isBlank() ? fileName.trim() : "EMS Archive");
        byte[] decoded = IonexCompressionUtil.decompressIfNeeded(rawBytes, fileName);

        Map<Integer, PrnDecoderState> statesByPrn = new TreeMap<>();
        int totalValidFrames = 0;
        int totalRejectedFrames = 0;

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new ByteArrayInputStream(decoded), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()
                        || trimmed.startsWith("#")
                        || trimmed.startsWith("%")
                        || trimmed.startsWith("//")) {
                    continue;
                }
                String[] parts = trimmed.split("\\s+");
                if (parts.length < 9) {
                    continue;
                }
                Integer sbasPrn = parseSbasPrn(parts[0]);
                Long epochMillis = parseEmsTimestamp(parts[1], parts[2], parts[3], parts[4], parts[5], parts[6]);
                Integer lineMt = parseIntSafe(parts[7]);
                if (sbasPrn == null || epochMillis == null || lineMt == null) {
                    continue;
                }

                PrnDecoderState state = statesByPrn.computeIfAbsent(sbasPrn, PrnDecoderState::new);
                String hex64 = parts[8].trim();
                byte[] frame;
                try {
                    frame = SbasCrc24q.decodeHex64(hex64);
                } catch (IllegalArgumentException ex) {
                    state.crcRejectedFrames++;
                    totalRejectedFrames++;
                    continue;
                }

                if (!SbasCrc24q.verifyFrame250(frame)) {
                    state.crcRejectedFrames++;
                    totalRejectedFrames++;
                    continue;
                }

                int decodedMt = (int) readUnsignedBits(frame, 8, 6);
                if (decodedMt != lineMt) {
                    state.crcRejectedFrames++;
                    totalRejectedFrames++;
                    continue;
                }

                totalValidFrames++;
                state.crcValidFrames++;
                state.latestEpochMillis = Math.max(state.latestEpochMillis, epochMillis);
                state.messageTypeCounts.merge(decodedMt, 1, Integer::sum);
                decodeFrame(decodedMt, frame, epochMillis, state);
            }
        }

        if (totalValidFrames == 0) {
            throw new IOException("No valid CRC-24Q EMS frames found in '" + safeSource
                    + "' (rejected frames: " + totalRejectedFrames + ")");
        }

        List<SbasCorrectionSnapshot> snapshots = new ArrayList<>(statesByPrn.size());
        for (PrnDecoderState state : statesByPrn.values()) {
            snapshots.add(state.toSnapshot(safeSource));
        }
        snapshots.sort(Comparator.comparingInt(SbasCorrectionSnapshot::sbasPrn));
        return List.copyOf(snapshots);
    }

    /**
     * Finds the latest snapshot matching {@code sbasPrn} in {@code snapshots}.
     */
    public static Optional<SbasCorrectionSnapshot> latestSnapshotForPrn(
            List<SbasCorrectionSnapshot> snapshots, int sbasPrn) {
        if (snapshots == null || snapshots.isEmpty()) {
            return Optional.empty();
        }
        SbasCorrectionSnapshot best = null;
        for (SbasCorrectionSnapshot s : snapshots) {
            if (s != null && s.sbasPrn() == sbasPrn) {
                if (best == null || s.epochMillis() >= best.epochMillis()) {
                    best = s;
                }
            }
        }
        return Optional.ofNullable(best);
    }

    /**
     * Reads {@code bitLength} unsigned bits MSB-first from {@code bytes} starting at 0-based
     * {@code startBit}.
     */
    public static long readUnsignedBits(byte[] bytes, int startBit, int bitLength) {
        if (bytes == null || bitLength < 0 || bitLength > 63 || startBit < 0
                || ((startBit + bitLength + 7) / 8) > bytes.length) {
            throw new IllegalArgumentException(
                    "Invalid bit read range: startBit=" + startBit + ", bitLength=" + bitLength);
        }
        long val = 0L;
        for (int i = 0; i < bitLength; i++) {
            int bitPos = startBit + i;
            int bit = (bytes[bitPos >>> 3] >>> (7 - (bitPos & 7))) & 1;
            val = (val << 1) | bit;
        }
        return val;
    }

    /**
     * Reads {@code bitLength} two's-complement signed bits MSB-first from {@code bytes}.
     */
    public static long readSignedBits(byte[] bytes, int startBit, int bitLength) {
        if (bitLength <= 0 || bitLength > 63) {
            throw new IllegalArgumentException("bitLength must be in [1, 63], got " + bitLength);
        }
        long val = readUnsignedBits(bytes, startBit, bitLength);
        long signBit = 1L << (bitLength - 1);
        if ((val & signBit) != 0L) {
            val |= -(1L << bitLength);
        }
        return val;
    }

    /**
     * Writes the lowest {@code bitLength} bits of {@code value} MSB-first into {@code bytes}
     * starting at 0-based {@code startBit}.
     */
    public static void writeBits(byte[] bytes, int startBit, int bitLength, long value) {
        if (bytes == null || bitLength < 0 || bitLength > 64 || startBit < 0
                || ((startBit + bitLength + 7) / 8) > bytes.length) {
            throw new IllegalArgumentException(
                    "Invalid bit write range: startBit=" + startBit + ", bitLength=" + bitLength);
        }
        SbasCrc24q.writeBits(bytes, startBit, bitLength, value);
    }

    /**
     * Maps a 1-based DO-229 Table A-1 PRN mask bit position ({@code 1..210}) to a canonical PRN
     * identifier (e.g. {@code "G01"}, {@code "R01"}, {@code "S120"}).
     */
    public static String prnIdFromMaskPosition(int maskPos1Based) {
        if (maskPos1Based >= 1 && maskPos1Based <= 37) {
            return String.format(Locale.US, "G%02d", maskPos1Based);
        }
        if (maskPos1Based >= 38 && maskPos1Based <= 61) {
            return String.format(Locale.US, "R%02d", maskPos1Based - 37);
        }
        if (maskPos1Based >= 120 && maskPos1Based <= 158) {
            return "S" + maskPos1Based;
        }
        return "PRN" + maskPos1Based;
    }

    /**
     * Returns {@code {latDeg, lonDeg}} for DO-229 Appendix A IGP {@code band} ({@code 0..10}) and
     * 1-based {@code igpIndex} ({@code 1..201}), or {@link Optional#empty()} if out of range.
     */
    public static Optional<double[]> igpCoordinates(int band, int igpIndex1Based) {
        if (band < 0 || band > 10) {
            return Optional.empty();
        }
        if (igpIndex1Based < 1 || igpIndex1Based > BAND_MAX_IGP[band]) {
            return Optional.empty();
        }
        double[] coords = IGP_COORDS[band][igpIndex1Based];
        return Optional.of(new double[]{coords[0], coords[1]});
    }

    /**
     * Finds the 1-based IGP index inside {@code band} matching {@code (latDeg, lonDeg)}.
     */
    public static OptionalInt findIgpIndex(int band, double latDeg, double lonDeg) {
        if (band < 0 || band > 10) {
            return OptionalInt.empty();
        }
        int max = BAND_MAX_IGP[band];
        for (int idx = 1; idx <= max; idx++) {
            double[] c = IGP_COORDS[band][idx];
            if (Math.abs(c[0] - latDeg) < 1e-6 && Math.abs(c[1] - lonDeg) < 1e-6) {
                return OptionalInt.of(idx);
            }
        }
        return OptionalInt.empty();
    }

    private static void decodeFrame(int mt, byte[] frame, long epochMillis, PrnDecoderState state) {
        switch (mt) {
            case 0 -> state.mt0TestMode = true;
            case 1 -> decodeMt1(frame, state);
            case 2, 3, 4, 5 -> decodeMt2To5(mt, frame, epochMillis, state);
            case 6 -> decodeMt6(frame, epochMillis, state);
            case 7 -> decodeMt7(frame);
            case 9 -> decodeMt9(frame);
            case 17 -> decodeMt17(frame);
            case 18 -> decodeMt18(frame, state);
            case 24 -> decodeMt24(frame, epochMillis, state);
            case 25 -> decodeMt25(frame, epochMillis, state);
            case 26 -> decodeMt26(frame, epochMillis, state);
            case 27 -> decodeMt27(frame);
            default -> {
                // Other auxiliary message types (e.g. MT 10, 12, 28, 63) are counted but not required.
            }
        }
    }

    private static void decodeMt1(byte[] frame, PrnDecoderState state) {
        List<String> mask = new ArrayList<>();
        for (int pos = 1; pos <= 210 && mask.size() < MAX_PRN_MASK_SLOTS; pos++) {
            if (readUnsignedBits(frame, 14 + (pos - 1), 1) == 1L) {
                mask.add(prnIdFromMaskPosition(pos));
            }
        }
        int iodp = (int) readUnsignedBits(frame, 224, 2);
        boolean changed = !state.hasMask || state.iodp != iodp || !state.prnMask.equals(mask);
        state.hasMask = true;
        state.iodp = iodp;
        state.prnMask = mask;
        if (changed) {
            state.fastCorrections.clear();
            state.prnsWithFastCorrection.clear();
            state.longTermCorrections.clear();
        }
        applyPendingForIodp(state, iodp);
    }

    private static void decodeMt2To5(int mt, byte[] frame, long epochMillis, PrnDecoderState state) {
        int iodf = (int) readUnsignedBits(frame, 14, 2);
        int iodp = (int) readUnsignedBits(frame, 16, 2);
        int startSlot = (mt - 2) * 13;
        double[] fcs = new double[13];
        int[] udreis = new int[13];
        for (int i = 0; i < 13; i++) {
            fcs[i] = readSignedBits(frame, 18 + i * 12, 12) * SCALE_0_125;
            udreis[i] = (int) readUnsignedBits(frame, 174 + i * 4, 4);
        }
        PendingFastBlock block = new PendingFastBlock(startSlot, 13, iodf, fcs, udreis, epochMillis);
        if (state.hasMask && state.iodp == iodp) {
            applyFastBlock(state, block);
        } else {
            state.pendingFastBlocks.computeIfAbsent(iodp, k -> new ArrayList<>()).add(block);
        }
    }

    private static void decodeMt6(byte[] frame, long epochMillis, PrnDecoderState state) {
        int[] iodfs = {
                (int) readUnsignedBits(frame, 14, 2),
                (int) readUnsignedBits(frame, 16, 2),
                (int) readUnsignedBits(frame, 18, 2),
                (int) readUnsignedBits(frame, 20, 2)
        };
        if (!state.hasMask) {
            return;
        }
        int count = Math.min(MAX_PRN_MASK_SLOTS, state.prnMask.size());
        for (int slot = 0; slot < count; slot++) {
            int udrei = (int) readUnsignedBits(frame, 22 + slot * 4, 4);
            String prnId = state.prnMask.get(slot);
            int iodf = iodfs[Math.min(3, slot / 13)];
            SbasFastCorrection prev = state.fastCorrections.get(prnId);
            if (udrei >= 14) {
                double prevFc = (prev != null && state.prnsWithFastCorrection.contains(prnId))
                        ? prev.fcMeters() : 0.0;
                int effectiveIodf = (prev != null && state.prnsWithFastCorrection.contains(prnId))
                        ? prev.iodf() : iodf;
                state.fastCorrections.put(
                        prnId, new SbasFastCorrection(prnId, prevFc, udrei, effectiveIodf, epochMillis));
            } else if (prev != null && state.prnsWithFastCorrection.contains(prnId)) {
                if (iodf == 3 || prev.iodf() == iodf) {
                    state.fastCorrections.put(
                            prnId, new SbasFastCorrection(prnId, prev.fcMeters(), udrei, prev.iodf(), epochMillis));
                } else {
                    // Per RTCA DO-229 A.4.4.3 / A.4.5.1, an IODF mismatch invalidates the prior FC.
                    state.fastCorrections.put(
                            prnId, new SbasFastCorrection(prnId, prev.fcMeters(), 14, prev.iodf(), epochMillis));
                }
            }
        }
    }

    private static void decodeMt7(byte[] frame) {
        readUnsignedBits(frame, 14, 4); // t_lat
        readUnsignedBits(frame, 18, 2); // iodp
    }

    private static void decodeMt9(byte[] frame) {
        readUnsignedBits(frame, 22, 13); // t0
        readUnsignedBits(frame, 35, 4);  // ura
        readSignedBits(frame, 39, 30);   // XG
        readSignedBits(frame, 69, 30);   // YG
        readSignedBits(frame, 99, 25);   // ZG
    }

    private static void decodeMt17(byte[] frame) {
        for (int i = 0; i < 3; i++) {
            int base = 14 + i * 67;
            readUnsignedBits(frame, base + 2, 8);  // PRN
            readUnsignedBits(frame, base + 10, 8); // health
        }
    }

    private static void decodeMt18(byte[] frame, PrnDecoderState state) {
        readUnsignedBits(frame, 14, 4); // numBands
        int band = (int) readUnsignedBits(frame, 18, 4);
        int iodi = (int) readUnsignedBits(frame, 22, 2);
        if (band < 0 || band > 10) {
            return;
        }
        int maxIdx = BAND_MAX_IGP[band];
        List<Integer> activeIndices = new ArrayList<>();
        for (int idx = 1; idx <= maxIdx; idx++) {
            if (readUnsignedBits(frame, 24 + (idx - 1), 1) == 1L) {
                activeIndices.add(idx);
            }
        }
        state.iodi = iodi;
        IgpBandMask existing = state.igpMasksByBand.get(band);
        boolean changed = existing == null || existing.iodi != iodi || !existing.activeIndices.equals(activeIndices);
        state.igpMasksByBand.put(band, new IgpBandMask(band, iodi, activeIndices));
        if (changed) {
            state.igpPointsByKey.entrySet().removeIf(e -> e.getKey().band == band);
        }

        Map<Integer, List<PendingMt26Block>> pendingByIodi = state.pendingMt26ByBand.get(band);
        if (pendingByIodi != null) {
            List<PendingMt26Block> matching = pendingByIodi.remove(iodi);
            if (matching != null) {
                for (PendingMt26Block blk : matching) {
                    applyMt26Block(state, band, activeIndices, blk);
                }
            }
        }
    }

    private static void decodeMt24(byte[] frame, long epochMillis, PrnDecoderState state) {
        double[] fcs = new double[6];
        int[] udreis = new int[6];
        for (int i = 0; i < 6; i++) {
            fcs[i] = readSignedBits(frame, 14 + i * 12, 12) * SCALE_0_125;
            udreis[i] = (int) readUnsignedBits(frame, 86 + i * 4, 4);
        }
        int iodp = (int) readUnsignedBits(frame, 110, 2);
        int blockId = (int) readUnsignedBits(frame, 112, 2);
        int iodf = (int) readUnsignedBits(frame, 114, 2);

        PendingFastBlock fastBlock = new PendingFastBlock(blockId * 13, 6, iodf, fcs, udreis, epochMillis);
        if (state.hasMask && state.iodp == iodp) {
            applyFastBlock(state, fastBlock);
        } else {
            state.pendingFastBlocks.computeIfAbsent(iodp, k -> new ArrayList<>()).add(fastBlock);
        }

        decodeLongTermHalf(frame, 120, epochMillis, state);
    }

    private static void decodeMt25(byte[] frame, long epochMillis, PrnDecoderState state) {
        decodeLongTermHalf(frame, 14, epochMillis, state);
        decodeLongTermHalf(frame, 120, epochMillis, state);
    }

    private static void decodeLongTermHalf(
            byte[] frame, int startBit, long epochMillis, PrnDecoderState state) {
        int velCode = (int) readUnsignedBits(frame, startBit, 1);
        if (velCode == 0) {
            int maskA = (int) readUnsignedBits(frame, startBit + 1, 6);
            int iodeA = (int) readUnsignedBits(frame, startBit + 7, 8);
            double dxA = readSignedBits(frame, startBit + 15, 9) * SCALE_0_125;
            double dyA = readSignedBits(frame, startBit + 24, 9) * SCALE_0_125;
            double dzA = readSignedBits(frame, startBit + 33, 9) * SCALE_0_125;
            double daf0A = readSignedBits(frame, startBit + 42, 10) * SCALE_DAF0;

            int maskB = (int) readUnsignedBits(frame, startBit + 52, 6);
            int iodeB = (int) readUnsignedBits(frame, startBit + 58, 8);
            double dxB = readSignedBits(frame, startBit + 66, 9) * SCALE_0_125;
            double dyB = readSignedBits(frame, startBit + 75, 9) * SCALE_0_125;
            double dzB = readSignedBits(frame, startBit + 84, 9) * SCALE_0_125;
            double daf0B = readSignedBits(frame, startBit + 93, 10) * SCALE_DAF0;

            int iodp = (int) readUnsignedBits(frame, startBit + 103, 2);
            if (maskA > 0) {
                acceptLongTerm(state, iodp,
                        new PendingLongTerm(maskA, iodeA, dxA, dyA, dzA, daf0A, 0.0, epochMillis));
            }
            if (maskB > 0) {
                acceptLongTerm(state, iodp,
                        new PendingLongTerm(maskB, iodeB, dxB, dyB, dzB, daf0B, 0.0, epochMillis));
            }
        } else {
            int mask = (int) readUnsignedBits(frame, startBit + 1, 6);
            int iode = (int) readUnsignedBits(frame, startBit + 7, 8);
            double dx = readSignedBits(frame, startBit + 15, 11) * SCALE_0_125;
            double dy = readSignedBits(frame, startBit + 26, 11) * SCALE_0_125;
            double dz = readSignedBits(frame, startBit + 37, 11) * SCALE_0_125;
            double daf0 = readSignedBits(frame, startBit + 48, 11) * SCALE_DAF0;
            // ddx/ddy/ddz at +59, +67, +75 (8 bits each, 2^-11 m/s)
            double daf1 = readSignedBits(frame, startBit + 83, 8) * SCALE_DAF1;
            long t0Sec = readUnsignedBits(frame, startBit + 91, 13) * 16L;
            int iodp = (int) readUnsignedBits(frame, startBit + 104, 2);
            long tocMillis = resolveTocMillis(epochMillis, t0Sec);
            if (mask > 0) {
                acceptLongTerm(state, iodp,
                        new PendingLongTerm(mask, iode, dx, dy, dz, daf0, daf1, tocMillis));
            }
        }
    }

    private static void decodeMt26(byte[] frame, long epochMillis, PrnDecoderState state) {
        int band = (int) readUnsignedBits(frame, 14, 4);
        int blockId = (int) readUnsignedBits(frame, 18, 4);
        if (band < 0 || band > 10) {
            return;
        }
        double[] delays = new double[15];
        int[] giveis = new int[15];
        for (int i = 0; i < 15; i++) {
            int rawDelay = (int) readUnsignedBits(frame, 22 + i * 13, 9);
            delays[i] = rawDelay == 511 ? Double.NaN : rawDelay * SCALE_0_125;
            giveis[i] = (int) readUnsignedBits(frame, 22 + i * 13 + 9, 4);
        }
        int iodi = (int) readUnsignedBits(frame, 217, 2);
        PendingMt26Block blk = new PendingMt26Block(blockId, delays, giveis, epochMillis);

        IgpBandMask mask = state.igpMasksByBand.get(band);
        if (mask != null && mask.iodi == iodi) {
            applyMt26Block(state, band, mask.activeIndices, blk);
        } else {
            state.pendingMt26ByBand
                    .computeIfAbsent(band, k -> new HashMap<>())
                    .computeIfAbsent(iodi, k -> new ArrayList<>())
                    .add(blk);
        }
    }

    private static void decodeMt27(byte[] frame) {
        readUnsignedBits(frame, 14, 4); // IODS
        readUnsignedBits(frame, 24, 3); // numRegions
    }

    private static void applyFastBlock(PrnDecoderState state, PendingFastBlock block) {
        for (int i = 0; i < block.count; i++) {
            int slot = block.startSlot + i;
            if (slot < 0 || slot >= state.prnMask.size()) {
                break;
            }
            String prnId = state.prnMask.get(slot);
            state.prnsWithFastCorrection.add(prnId);
            state.fastCorrections.put(
                    prnId,
                    new SbasFastCorrection(prnId, block.fcMeters[i], block.udrei[i], block.iodf, block.epochMillis));
        }
    }

    private static void acceptLongTerm(PrnDecoderState state, int iodp, PendingLongTerm lt) {
        if (state.hasMask && state.iodp == iodp) {
            applyLongTerm(state, lt);
        } else {
            state.pendingLongTerm.computeIfAbsent(iodp, k -> new ArrayList<>()).add(lt);
        }
    }

    private static void applyLongTerm(PrnDecoderState state, PendingLongTerm lt) {
        int slot = lt.prnMaskNo - 1;
        if (slot < 0 || slot >= state.prnMask.size()) {
            return;
        }
        String prnId = state.prnMask.get(slot);
        state.longTermCorrections.put(
                prnId,
                new SbasLongTermCorrection(
                        prnId, lt.dx, lt.dy, lt.dz, lt.daf0, lt.daf1, lt.iode, lt.tocMillis));
    }

    private static void applyPendingForIodp(PrnDecoderState state, int iodp) {
        List<PendingFastBlock> pendingFasts = state.pendingFastBlocks.remove(iodp);
        if (pendingFasts != null) {
            for (PendingFastBlock blk : pendingFasts) {
                applyFastBlock(state, blk);
            }
        }
        List<PendingLongTerm> pendingLts = state.pendingLongTerm.remove(iodp);
        if (pendingLts != null) {
            for (PendingLongTerm lt : pendingLts) {
                applyLongTerm(state, lt);
            }
        }
    }

    private static void applyMt26Block(
            PrnDecoderState state, int band, List<Integer> activeIndices, PendingMt26Block blk) {
        int baseActive = blk.blockId * 15;
        for (int i = 0; i < 15; i++) {
            int activePos = baseActive + i;
            if (activePos >= activeIndices.size()) {
                break;
            }
            int igpIndex = activeIndices.get(activePos);
            Optional<double[]> coordsOpt = igpCoordinates(band, igpIndex);
            if (coordsOpt.isEmpty()) {
                continue;
            }
            double[] coords = coordsOpt.get();
            IgpKey key = new IgpKey(band, igpIndex);
            state.igpPointsByKey.put(
                    key,
                    new SbasIgpPoint(
                            band,
                            igpIndex,
                            coords[0],
                            coords[1],
                            blk.delays[i],
                            blk.giveis[i],
                            blk.epochMillis));
        }
    }

    private static long resolveTocMillis(long msgEpochMillis, long t0SecOfDay) {
        long dayStart = Math.floorDiv(msgEpochMillis, MILLIS_PER_DAY) * MILLIS_PER_DAY;
        long candidate = dayStart + t0SecOfDay * 1000L;
        if (candidate - msgEpochMillis > MILLIS_PER_DAY / 2) {
            candidate -= MILLIS_PER_DAY;
        } else if (msgEpochMillis - candidate > MILLIS_PER_DAY / 2) {
            candidate += MILLIS_PER_DAY;
        }
        return candidate;
    }

    private static Integer parseSbasPrn(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        String clean = token.trim().toUpperCase(Locale.US);
        if (clean.startsWith("S") && clean.length() > 1) {
            clean = clean.substring(1);
        }
        return parseIntSafe(clean);
    }

    private static Long parseEmsTimestamp(
            String yyTok, String mmTok, String ddTok, String hhTok, String minTok, String secTok) {
        Integer yy = parseIntSafe(yyTok);
        Integer mm = parseIntSafe(mmTok);
        Integer dd = parseIntSafe(ddTok);
        Integer hh = parseIntSafe(hhTok);
        Integer min = parseIntSafe(minTok);
        Integer sec = parseIntSafe(secTok);
        if (yy == null || mm == null || dd == null || hh == null || min == null || sec == null) {
            return null;
        }
        int year = yy >= 100 ? yy : (yy >= 80 ? 1900 + yy : 2000 + yy);
        try {
            return ZonedDateTime.of(year, mm, dd, hh, min, sec, 0, ZoneOffset.UTC)
                    .toInstant()
                    .toEpochMilli();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static Integer parseIntSafe(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(token.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static double[][][] buildIgpCoordinateTable() {
        double[] x1 = {-75, -65, -55, -50, -45, -40, -35, -30, -25, -20, -15, -10, -5, 0,
                5, 10, 15, 20, 25, 30, 35, 40, 45, 50, 55, 65, 75, 85};
        double[] x2 = {-55, -50, -45, -40, -35, -30, -25, -20, -15, -10, -5, 0,
                5, 10, 15, 20, 25, 30, 35, 40, 45, 50, 55};
        double[] x3 = {-75, -65, -55, -50, -45, -40, -35, -30, -25, -20, -15, -10, -5, 0,
                5, 10, 15, 20, 25, 30, 35, 40, 45, 50, 55, 65, 75};
        double[] x4 = {-85, -75, -65, -55, -50, -45, -40, -35, -30, -25, -20, -15, -10, -5, 0,
                5, 10, 15, 20, 25, 30, 35, 40, 45, 50, 55, 65, 75};

        double[][][] bands0to8Cols = {
                {x1, x2, x3, x2, x3, x2, x3, x2}, // Band 0 (-180 .. -145)
                {x4, x2, x3, x2, x3, x2, x3, x2}, // Band 1 (-140 .. -105)
                {x3, x2, x1, x2, x3, x2, x3, x2}, // Band 2 (-100 .. -65)
                {x3, x2, x4, x2, x3, x2, x3, x2}, // Band 3 ( -60 .. -25)
                {x3, x2, x3, x2, x1, x2, x3, x2}, // Band 4 ( -20 .. +15)
                {x3, x2, x3, x2, x4, x2, x3, x2}, // Band 5 ( +20 .. +55)
                {x3, x2, x3, x2, x3, x2, x1, x2}, // Band 6 ( +60 .. +95)
                {x3, x2, x3, x2, x3, x2, x4, x2}, // Band 7 (+100 .. +135)
                {x3, x2, x3, x2, x3, x2, x3, x2}  // Band 8 (+140 .. +175)
        };

        double[][][] table = new double[11][MAX_IGPS_PER_BAND + 1][2];
        for (int band = 0; band <= 8; band++) {
            int idx = 1;
            double lonBase = -180.0 + band * 40.0;
            for (int col = 0; col < 8; col++) {
                double lon = lonBase + col * 5.0;
                double[] lats = bands0to8Cols[band][col];
                for (double lat : lats) {
                    table[band][idx][0] = lat;
                    table[band][idx][1] = lon;
                    idx++;
                }
            }
        }

        double[] x5 = new double[72];
        for (int i = 0; i < 72; i++) {
            x5[i] = -180.0 + i * 5.0;
        }
        double[] x6 = new double[36];
        for (int i = 0; i < 36; i++) {
            x6[i] = -180.0 + i * 10.0;
        }
        double[] x7 = {-180, -150, -120, -90, -60, -30, 0, 30, 60, 90, 120, 150};
        double[] x8 = {-170, -140, -110, -80, -50, -20, 10, 40, 70, 100, 130, 160};

        // Band 9: North Polar (+60, +65, +70, +75, +85)
        fillPolarBand(table[9], new double[]{60, 65, 70, 75, 85}, new double[][]{x5, x6, x6, x6, x7});
        // Band 10: South Polar (-60, -65, -70, -75, -85)
        fillPolarBand(table[10], new double[]{-60, -65, -70, -75, -85}, new double[][]{x5, x6, x6, x6, x8});

        return table;
    }

    private static void fillPolarBand(double[][] bandTable, double[] lats, double[][] lonRows) {
        int idx = 1;
        for (int r = 0; r < lats.length; r++) {
            double lat = lats[r];
            for (double lon : lonRows[r]) {
                bandTable[idx][0] = lat;
                bandTable[idx][1] = lon;
                idx++;
            }
        }
    }

    private static final class PrnDecoderState {
        final int sbasPrn;
        long latestEpochMillis = Long.MIN_VALUE;
        boolean mt0TestMode;
        boolean hasMask;
        int iodp = -1;
        int iodi = -1;
        List<String> prnMask = List.of();
        final Map<String, SbasFastCorrection> fastCorrections = new LinkedHashMap<>();
        final Set<String> prnsWithFastCorrection = new HashSet<>();
        final Map<String, SbasLongTermCorrection> longTermCorrections = new LinkedHashMap<>();
        final Map<Integer, IgpBandMask> igpMasksByBand = new HashMap<>();
        final Map<IgpKey, SbasIgpPoint> igpPointsByKey = new LinkedHashMap<>();
        final Map<Integer, Integer> messageTypeCounts = new TreeMap<>();
        final Map<Integer, List<PendingFastBlock>> pendingFastBlocks = new HashMap<>();
        final Map<Integer, List<PendingLongTerm>> pendingLongTerm = new HashMap<>();
        final Map<Integer, Map<Integer, List<PendingMt26Block>>> pendingMt26ByBand = new HashMap<>();
        int crcValidFrames;
        int crcRejectedFrames;

        PrnDecoderState(int sbasPrn) {
            this.sbasPrn = sbasPrn;
        }

        SbasCorrectionSnapshot toSnapshot(String sourceName) {
            long epoch = latestEpochMillis == Long.MIN_VALUE ? 0L : latestEpochMillis;
            List<SbasIgpPoint> igps = new ArrayList<>(igpPointsByKey.values());
            igps.sort(Comparator.comparingInt(SbasIgpPoint::band).thenComparingInt(SbasIgpPoint::igpIndex));
            return new SbasCorrectionSnapshot(
                    sbasPrn,
                    SbasSystem.fromPrn(sbasPrn).orElse(null),
                    epoch,
                    mt0TestMode,
                    iodp,
                    iodi,
                    fastCorrections,
                    longTermCorrections,
                    igps,
                    messageTypeCounts,
                    crcValidFrames,
                    crcRejectedFrames,
                    sourceName);
        }
    }

    private record PendingFastBlock(
            int startSlot,
            int count,
            int iodf,
            double[] fcMeters,
            int[] udrei,
            long epochMillis) {
    }

    private record PendingLongTerm(
            int prnMaskNo,
            int iode,
            double dx,
            double dy,
            double dz,
            double daf0,
            double daf1,
            long tocMillis) {
    }

    private record IgpBandMask(int band, int iodi, List<Integer> activeIndices) {
    }

    private record PendingMt26Block(int blockId, double[] delays, int[] giveis, long epochMillis) {
    }

    private record IgpKey(int band, int igpIndex) {
    }
}
