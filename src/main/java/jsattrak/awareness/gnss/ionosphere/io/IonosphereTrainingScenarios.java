package jsattrak.awareness.gnss.ionosphere.io;

import com.google.gson.Gson;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import jsattrak.awareness.gnss.GnssConstellation;
import jsattrak.awareness.gnss.ionosphere.IgsRotiMap;
import jsattrak.awareness.gnss.ionosphere.IonosphereDataset;
import jsattrak.awareness.gnss.ionosphere.IonosphereGridEpoch;
import jsattrak.awareness.gnss.ionosphere.IonosphereProductType;
import jsattrak.awareness.gnss.ionosphere.ReceiverDcbEntry;
import jsattrak.awareness.gnss.ionosphere.SatelliteDcbEntry;
import jsattrak.awareness.gnss.ionosphere.SpaceWeatherPoint;
import jsattrak.awareness.gnss.ionosphere.SpaceWeatherSnapshot;

/**
 * Loader for bundled offline ionosphere training scenarios ({@code Quiet Solar Day} and
 * {@code G4 Geomagnetic Storm}) anchored dynamically to {@code 00:00 UTC} of the active
 * simulation day.
 */
public final class IonosphereTrainingScenarios {

    public static final String QUIET_RESOURCE = "/ionosphere/scenarios/training-quiet-day.json";
    public static final String STORM_RESOURCE = "/ionosphere/scenarios/training-g4-storm.json";

    private static final long MILLIS_PER_HOUR = 3_600_000L;
    private static final long MILLIS_PER_DAY = 86_400_000L;
    private static final Gson GSON = new Gson();

    private IonosphereTrainingScenarios() {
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
     * Single timestamped station ROTI sample inside {@link SampleStationRotiTrace}.
     */
    public record SampleRotiPoint(long epochMillis, String prnId, double rotiTecuPerMin) {
    }

    /**
     * Representative station ROTI trace bundled with a training scenario.
     */
    public record SampleStationRotiTrace(
            String stationCode,
            String stationName,
            double latDeg,
            double lonDeg,
            double maxRoti,
            double p95Roti,
            List<SampleRotiPoint> points) {

        public SampleStationRotiTrace {
            points = points != null ? List.copyOf(points) : List.of();
        }
    }

    /**
     * Complete offline training scenario payload anchored to a specific UTC simulation day.
     */
    public record TrainingScenarioBundle(
            IonosphereDataset dataset,
            SpaceWeatherSnapshot spaceWeather,
            IgsRotiMap polarRotiMap,
            List<FallbackSkyPoint> fallbackSkyPoints,
            SampleStationRotiTrace sampleStationRoti) {

        public TrainingScenarioBundle {
            fallbackSkyPoints = fallbackSkyPoints != null ? List.copyOf(fallbackSkyPoints) : List.of();
        }
    }

    public static TrainingScenarioBundle loadQuietDay(long anchorSimMillis) throws IOException {
        return loadScenario(QUIET_RESOURCE, IonosphereProductType.TRAINING_QUIET, anchorSimMillis);
    }

    public static TrainingScenarioBundle loadG4Storm(long anchorSimMillis) throws IOException {
        return loadScenario(STORM_RESOURCE, IonosphereProductType.TRAINING_STORM, anchorSimMillis);
    }

    private static TrainingScenarioBundle loadScenario(
            String resourcePath,
            IonosphereProductType expectedType,
            long anchorSimMillis) throws IOException {
        ScenarioJson dto;
        try (InputStream in = IonosphereTrainingScenarios.class.getResourceAsStream(resourcePath)) {
            if (in == null) {
                throw new IOException("Missing bundled training scenario resource: " + resourcePath);
            }
            try (InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                dto = GSON.fromJson(reader, ScenarioJson.class);
            }
        } catch (RuntimeException e) {
            throw new IOException("Failed to parse training scenario '" + resourcePath + "': " + e.getMessage(), e);
        }
        if (dto == null || dto.epochs == null || dto.epochs.isEmpty()) {
            throw new IOException("Training scenario '" + resourcePath + "' contains no epochs");
        }

        long dayStartUtc = Math.floorDiv(anchorSimMillis, MILLIS_PER_DAY) * MILLIS_PER_DAY;
        double shellKm = dto.shellHeightKm > 0.0 ? dto.shellHeightKm : IonosphereGridEpoch.DEFAULT_SHELL_HEIGHT_KM;
        double earthKm = dto.earthRadiusKm > 0.0 ? dto.earthRadiusKm : IonosphereDataset.DEFAULT_EARTH_RADIUS_KM;

        List<IonosphereGridEpoch> epochs = new ArrayList<>(dto.epochs.size());
        for (EpochJson ep : dto.epochs) {
            long epochMillis = dayStartUtc + Math.round(ep.relativeHour * MILLIS_PER_HOUR);
            epochs.add(new IonosphereGridEpoch(
                    epochMillis,
                    dto.latStartDeg, dto.latEndDeg, dto.dlatDeg,
                    dto.lonStartDeg, dto.lonEndDeg, dto.dlonDeg,
                    shellKm,
                    ep.vtecTecu,
                    ep.rmsTecu,
                    ep.anomalyTecu));
        }

        List<SatelliteDcbEntry> satDcbs = new ArrayList<>();
        if (dto.satelliteDcbs != null) {
            for (SatDcbJson s : dto.satelliteDcbs) {
                GnssConstellation c = (s.prnId != null && !s.prnId.isEmpty())
                        ? GnssConstellation.fromPrefix(s.prnId.charAt(0)) : null;
                satDcbs.add(new SatelliteDcbEntry(s.prnId, c, s.biasNs, s.rmsNs));
            }
        }

        List<ReceiverDcbEntry> rcvDcbs = new ArrayList<>();
        if (dto.receiverDcbs != null) {
            for (RcvDcbJson r : dto.receiverDcbs) {
                GnssConstellation c = (r.systemPrefix != null && !r.systemPrefix.isEmpty())
                        ? GnssConstellation.fromPrefix(r.systemPrefix.charAt(0)) : GnssConstellation.GPS;
                rcvDcbs.add(new ReceiverDcbEntry(r.stationCode, c, r.biasNs, r.rmsNs));
            }
        }

        IonosphereDataset dataset = new IonosphereDataset(
                epochs,
                expectedType,
                dto.sourceName,
                "classpath:" + resourcePath,
                anchorSimMillis,
                shellKm,
                earthKm,
                dto.anomalyBaselineLabel,
                satDcbs,
                rcvDcbs,
                true);

        SpaceWeatherSnapshot spaceWeather = buildSpaceWeather(dto, dayStartUtc, anchorSimMillis);
        IgsRotiMap polarRoti = buildPolarRoti(dto, dayStartUtc);

        List<FallbackSkyPoint> skyPoints = new ArrayList<>();
        if (dto.fallbackSkyPoints != null) {
            for (SkyPointJson sp : dto.fallbackSkyPoints) {
                GnssConstellation c = (sp.prnId != null && !sp.prnId.isEmpty())
                        ? GnssConstellation.fromPrefix(sp.prnId.charAt(0)) : null;
                skyPoints.add(new FallbackSkyPoint(sp.prnId, c, sp.azimuthDeg, sp.elevationDeg));
            }
        }

        SampleStationRotiTrace stationRoti = buildStationRoti(dto, dayStartUtc);
        return new TrainingScenarioBundle(dataset, spaceWeather, polarRoti, skyPoints, stationRoti);
    }

    private static SpaceWeatherSnapshot buildSpaceWeather(
            ScenarioJson dto, long dayStartUtc, long anchorSimMillis) {
        SwJson sw = dto.spaceWeather;
        if (sw == null) {
            return new SpaceWeatherSnapshot(
                    anchorSimMillis, Double.NaN, 0, Double.NaN, Double.NaN,
                    List.of(), List.of(), SpaceWeatherSnapshot.DisturbanceLevel.QUIET,
                    dto.sourceName);
        }
        List<SpaceWeatherPoint> kpSeries = anchorSeries(sw.kpSeries, dayStartUtc);
        List<SpaceWeatherPoint> dstSeries = anchorSeries(sw.dstSeries, dayStartUtc);
        int gScale = SpaceWeatherSnapshot.noaaGScaleFromKp(sw.latestKp);
        SpaceWeatherSnapshot.DisturbanceLevel level =
                SpaceWeatherSnapshot.classifyDisturbance(sw.latestKp, sw.latestDstNt);
        String label = dto.sourceName;
        return new SpaceWeatherSnapshot(
                anchorSimMillis,
                sw.latestKp,
                gScale,
                sw.latestDstNt,
                sw.latestF107Sfu,
                kpSeries,
                dstSeries,
                level,
                label,
                label,
                label,
                label);
    }

    private static List<SpaceWeatherPoint> anchorSeries(List<SwPointJson> raw, long dayStartUtc) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<SpaceWeatherPoint> out = new ArrayList<>(raw.size());
        for (SwPointJson p : raw) {
            out.add(new SpaceWeatherPoint(dayStartUtc + Math.round(p.relativeHour * MILLIS_PER_HOUR), p.value));
        }
        return out;
    }

    private static IgsRotiMap buildPolarRoti(ScenarioJson dto, long dayStartUtc) {
        PolarRotiJson r = dto.polarRoti;
        if (r == null || r.rotiTecuPerMin == null) {
            return null;
        }
        long epochMillis = dayStartUtc + Math.round(r.relativeHour * MILLIS_PER_HOUR);
        return new IgsRotiMap(
                epochMillis,
                r.mlatStartDeg, r.mlatEndDeg, r.dmlatDeg,
                r.mltStartHours, r.mltEndHours, r.dmltHours,
                r.rotiTecuPerMin,
                true,
                r.sourceName != null ? r.sourceName : dto.sourceName,
                "classpath:" + dto.sourceName);
    }

    private static SampleStationRotiTrace buildStationRoti(ScenarioJson dto, long dayStartUtc) {
        StationRotiJson sr = dto.sampleStationRoti;
        if (sr == null) {
            return null;
        }
        List<SampleRotiPoint> points = new ArrayList<>();
        if (sr.points != null) {
            for (StationRotiPointJson p : sr.points) {
                long epochMillis = dayStartUtc + Math.round(p.relativeHour * MILLIS_PER_HOUR);
                points.add(new SampleRotiPoint(epochMillis, p.prnId, p.rotiTecuPerMin));
            }
        }
        return new SampleStationRotiTrace(
                sr.stationCode, sr.stationName,
                sr.latDeg, sr.lonDeg,
                sr.maxRoti, sr.p95Roti,
                points);
    }

    private static final class ScenarioJson {
        String sourceName;
        String anomalyBaselineLabel;
        double latStartDeg;
        double latEndDeg;
        double dlatDeg;
        double lonStartDeg;
        double lonEndDeg;
        double dlonDeg;
        double shellHeightKm;
        double earthRadiusKm;
        List<EpochJson> epochs;
        List<SatDcbJson> satelliteDcbs;
        List<RcvDcbJson> receiverDcbs;
        SwJson spaceWeather;
        PolarRotiJson polarRoti;
        List<SkyPointJson> fallbackSkyPoints;
        StationRotiJson sampleStationRoti;
    }

    private static final class EpochJson {
        double relativeHour;
        float[][] vtecTecu;
        float[][] rmsTecu;
        float[][] anomalyTecu;
    }

    private static final class SatDcbJson {
        String prnId;
        double biasNs;
        double rmsNs;
    }

    private static final class RcvDcbJson {
        String stationCode;
        String systemPrefix;
        double biasNs;
        double rmsNs;
    }

    private static final class SwJson {
        double latestKp;
        double latestDstNt;
        double latestF107Sfu;
        List<SwPointJson> kpSeries;
        List<SwPointJson> dstSeries;
    }

    private static final class SwPointJson {
        double relativeHour;
        double value;
    }

    private static final class PolarRotiJson {
        double relativeHour;
        double mlatStartDeg;
        double mlatEndDeg;
        double dmlatDeg;
        double mltStartHours;
        double mltEndHours;
        double dmltHours;
        String sourceName;
        float[][] rotiTecuPerMin;
    }

    private static final class SkyPointJson {
        String prnId;
        double azimuthDeg;
        double elevationDeg;
    }

    private static final class StationRotiJson {
        String stationCode;
        String stationName;
        double latDeg;
        double lonDeg;
        double maxRoti;
        double p95Roti;
        List<StationRotiPointJson> points;
    }

    private static final class StationRotiPointJson {
        double relativeHour;
        String prnId;
        double rotiTecuPerMin;
    }
}
