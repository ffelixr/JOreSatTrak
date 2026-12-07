package jsattrak.awareness.gnss.sbas.io;

import com.google.gson.Gson;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import jsattrak.awareness.gnss.GnssConstellation;
import jsattrak.awareness.gnss.geometry.GnssObserverPosition;
import jsattrak.awareness.gnss.sbas.SbasServiceNotice;
import jsattrak.awareness.gnss.sbas.SbasSystem;

/**
 * Loader for the 3 bundled offline SBAS training scenarios anchored dynamically to {@code 00:00 UTC}
 * of the active simulation day, decoding embedded CRC-24Q-verified DO-229 EMS frames via
 * {@link SbasEmsParser}.
 */
public final class SbasTrainingScenarios {

    private static final long MILLIS_PER_HOUR = 3_600_000L;
    private static final long MILLIS_PER_DAY = 86_400_000L;
    private static final Gson GSON = new Gson();

    private SbasTrainingScenarios() {
    }

    public enum ScenarioId {
        EGNOS_NOMINAL_EUROPE(
                "EGNOS Nominal Europe",
                "/sbas/scenarios/egnos-nominal-europe.json",
                SbasSystem.EGNOS),
        EGNOS_STORM_DEGRADED(
                "EGNOS Storm / VPL Exceedance",
                "/sbas/scenarios/egnos-storm-degraded.json",
                SbasSystem.EGNOS),
        WAAS_NOMINAL_NORTH_AMERICA(
                "WAAS Nominal North America",
                "/sbas/scenarios/waas-nominal-north-america.json",
                SbasSystem.WAAS);

        private final String displayName;
        private final String resourcePath;
        private final SbasSystem defaultSystem;

        ScenarioId(String displayName, String resourcePath, SbasSystem defaultSystem) {
            this.displayName = displayName;
            this.resourcePath = resourcePath;
            this.defaultSystem = defaultSystem;
        }

        public String displayName() {
            return displayName;
        }

        public String resourcePath() {
            return resourcePath;
        }

        public SbasSystem defaultSystem() {
            return defaultSystem;
        }
    }

    /**
     * Representative fallback GNSS sky point embedded in a training bundle for use only when
     * Layer 2 has no loaded orbits.
     */
    public record FallbackSkyPoint(
            String prnId,
            GnssConstellation constellation,
            double azimuthDeg,
            double elevationDeg) {
    }

    /**
     * Complete offline SBAS training bundle anchored to a UTC simulation day.
     */
    public record TrainingScenarioBundle(
            ScenarioId scenarioId,
            SbasSystem system,
            GnssObserverPosition observer,
            Map<Integer, SbasCorrectionSnapshot> snapshotsByPrn,
            List<SbasServiceNotice> notices,
            List<FallbackSkyPoint> fallbackSkyPoints,
            List<String> emsFrames,
            String title,
            String description) {

        public TrainingScenarioBundle {
            snapshotsByPrn = snapshotsByPrn != null
                    ? Collections.unmodifiableMap(new LinkedHashMap<>(snapshotsByPrn))
                    : Map.of();
            notices = notices != null ? List.copyOf(notices) : List.of();
            fallbackSkyPoints = fallbackSkyPoints != null ? List.copyOf(fallbackSkyPoints) : List.of();
            emsFrames = emsFrames != null ? List.copyOf(emsFrames) : List.of();
            title = title != null ? title : "";
            description = description != null ? description : "";
        }
    }

    /**
     * Loads and decodes {@code id} anchored to {@code 00:00 UTC} of the UTC day containing
     * {@code anchorSimMillis}.
     */
    public static TrainingScenarioBundle loadScenario(
            ScenarioId id, long anchorSimMillis) throws IOException {
        if (id == null) {
            throw new IllegalArgumentException("ScenarioId must not be null");
        }
        String resourcePath = id.resourcePath();
        ScenarioJson dto;
        try (InputStream in = SbasTrainingScenarios.class.getResourceAsStream(resourcePath)) {
            if (in == null) {
                throw new IOException("Missing bundled SBAS scenario resource: " + resourcePath);
            }
            try (InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                dto = GSON.fromJson(reader, ScenarioJson.class);
            }
        } catch (RuntimeException ex) {
            throw new IOException("Failed to parse SBAS scenario '" + resourcePath + "': " + ex.getMessage(), ex);
        }
        if (dto == null || dto.emsFrames == null || dto.emsFrames.isEmpty()) {
            throw new IOException("SBAS scenario '" + resourcePath + "' contains no EMS frames");
        }

        long dayStartUtc = Math.floorDiv(anchorSimMillis, MILLIS_PER_DAY) * MILLIS_PER_DAY;
        SbasSystem system = SbasSystem.fromNameOrDefault(dto.system, id.defaultSystem());
        String title = (dto.title != null && !dto.title.isBlank()) ? dto.title : id.displayName();
        String description = dto.description != null ? dto.description : "";

        GnssObserverPosition observer = dto.observer != null
                ? new GnssObserverPosition(
                        dto.observer.label,
                        dto.observer.latDeg,
                        dto.observer.lonDeg,
                        dto.observer.altMeters)
                : new GnssObserverPosition("Madrid", 40.42, -3.70, 650.0);

        List<String> anchoredEmsLines = new ArrayList<>(dto.emsFrames.size());
        StringBuilder emsText = new StringBuilder();
        for (EmsFrameJson frame : dto.emsFrames) {
            long frameEpochMillis = dayStartUtc + frame.relativeSeconds * 1000L;
            ZonedDateTime utc = Instant.ofEpochMilli(frameEpochMillis).atZone(ZoneOffset.UTC);
            int yy = utc.getYear() % 100;
            String line = String.format(
                    Locale.US,
                    "%3d %02d %02d %02d %02d %02d %02d %2d %s",
                    frame.prn,
                    yy,
                    utc.getMonthValue(),
                    utc.getDayOfMonth(),
                    utc.getHour(),
                    utc.getMinute(),
                    utc.getSecond(),
                    frame.mt,
                    frame.hex64 != null ? frame.hex64.trim() : "");
            anchoredEmsLines.add(line);
            emsText.append(line).append('\n');
        }

        List<SbasCorrectionSnapshot> decoded = SbasEmsParser.parse(
                emsText.toString().getBytes(StandardCharsets.UTF_8),
                resourcePath,
                title);
        Map<Integer, SbasCorrectionSnapshot> snapshotsByPrn = new LinkedHashMap<>();
        for (SbasCorrectionSnapshot snap : decoded) {
            snapshotsByPrn.put(snap.sbasPrn(), snap);
        }

        List<SbasServiceNotice> notices = new ArrayList<>();
        if (dto.notices != null) {
            for (NoticeJson n : dto.notices) {
                long start = dayStartUtc + Math.round(n.relativeStartHour * MILLIS_PER_HOUR);
                long end = dayStartUtc + Math.round(n.relativeEndHour * MILLIS_PER_HOUR);
                long pub = dayStartUtc + Math.round(n.relativePublishedHour * MILLIS_PER_HOUR);
                notices.add(new SbasServiceNotice(
                        n.noticeId,
                        system,
                        n.title,
                        n.severity,
                        pub,
                        start,
                        end,
                        n.summary,
                        n.sourceUrl));
            }
        }

        List<FallbackSkyPoint> skyPoints = new ArrayList<>();
        if (dto.fallbackSkyPoints != null) {
            for (SkyPointJson sp : dto.fallbackSkyPoints) {
                GnssConstellation c = (sp.prnId != null && !sp.prnId.isEmpty())
                        ? GnssConstellation.fromPrefix(sp.prnId.charAt(0))
                        : GnssConstellation.GPS;
                skyPoints.add(new FallbackSkyPoint(sp.prnId, c, sp.azimuthDeg, sp.elevationDeg));
            }
        }

        return new TrainingScenarioBundle(
                id,
                system,
                observer,
                snapshotsByPrn,
                notices,
                skyPoints,
                anchoredEmsLines,
                title,
                description);
    }

    private static final class ScenarioJson {
        String title;
        String description;
        String system;
        ObserverJson observer;
        List<SkyPointJson> fallbackSkyPoints;
        List<NoticeJson> notices;
        List<EmsFrameJson> emsFrames;
    }

    private static final class ObserverJson {
        String label;
        double latDeg;
        double lonDeg;
        double altMeters;
    }

    private static final class SkyPointJson {
        String prnId;
        double azimuthDeg;
        double elevationDeg;
    }

    private static final class NoticeJson {
        String noticeId;
        String severity;
        double relativePublishedHour;
        double relativeStartHour;
        double relativeEndHour;
        String title;
        String summary;
        String sourceUrl;
    }

    private static final class EmsFrameJson {
        int prn;
        long relativeSeconds;
        int mt;
        String hex64;
    }
}
