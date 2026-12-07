package jsattrak.awareness.gnss.sbas;

import com.google.gson.Gson;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Bundled offline SBAS catalog seed loaded from {@code /sbas/sbas-catalog-seed.json}.
 * Provides 5-system GEO metadata, regional coverage polygons, ground monitoring stations,
 * and initial offline informational notices.
 */
public final class SbasCatalogSeed {

    private static final String DEFAULT_RESOURCE_PATH = "/sbas/sbas-catalog-seed.json";

    private static final Map<String, Integer> TIER_RANK = Map.of(
            "CAT-I", 6,
            "LPV-200", 5,
            "APV-I", 4,
            "SoL", 3,
            "OS", 2,
            "NPA", 1,
            "Test", 0);

    private final List<SbasCoverageRegion> coverageRegions;
    private final List<SbasRimsStation> rimsStations;
    private final List<SbasGeoSatellite> seedGeos;
    private final List<SbasServiceNotice> seedNotices;

    public SbasCatalogSeed(
            List<SbasCoverageRegion> coverageRegions,
            List<SbasRimsStation> rimsStations,
            List<SbasGeoSatellite> seedGeos,
            List<SbasServiceNotice> seedNotices) {
        this.coverageRegions = coverageRegions != null ? List.copyOf(coverageRegions) : List.of();
        this.rimsStations = rimsStations != null ? List.copyOf(rimsStations) : List.of();
        this.seedGeos = seedGeos != null ? List.copyOf(seedGeos) : List.of();
        this.seedNotices = seedNotices != null ? List.copyOf(seedNotices) : List.of();
    }

    /**
     * Loads the bundled {@code /sbas/sbas-catalog-seed.json} resource.
     */
    public static SbasCatalogSeed loadDefault() {
        try (InputStream is = SbasCatalogSeed.class.getResourceAsStream(DEFAULT_RESOURCE_PATH)) {
            if (is == null) {
                throw new IllegalStateException("Missing bundled SBAS seed resource: " + DEFAULT_RESOURCE_PATH);
            }
            try (Reader reader = new InputStreamReader(is, StandardCharsets.UTF_8)) {
                SeedPayload payload = new Gson().fromJson(reader, SeedPayload.class);
                if (payload == null) {
                    throw new IllegalStateException("Empty SBAS seed resource: " + DEFAULT_RESOURCE_PATH);
                }
                return fromPayload(payload);
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load SBAS catalog seed", ex);
        }
    }

    private static SbasCatalogSeed fromPayload(SeedPayload payload) {
        List<SbasCoverageRegion> regions = new ArrayList<>();
        if (payload.coverageRegions != null) {
            for (CoverageRegionDto dto : payload.coverageRegions) {
                SbasSystem sys = SbasSystem.fromNameOrDefault(dto.system, null);
                if (sys == null || dto.polygonLatLonDeg == null) {
                    continue;
                }
                regions.add(new SbasCoverageRegion(
                        sys,
                        dto.serviceTier,
                        dto.polygonLatLonDeg,
                        dto.antimeridianCrossing));
            }
        }

        List<SbasRimsStation> stations = new ArrayList<>();
        if (payload.rimsStations != null) {
            for (RimsStationDto dto : payload.rimsStations) {
                SbasSystem sys = SbasSystem.fromNameOrDefault(dto.system, null);
                if (sys == null) {
                    continue;
                }
                stations.add(new SbasRimsStation(
                        dto.code,
                        dto.name,
                        sys,
                        dto.country,
                        dto.latDeg,
                        dto.lonDeg,
                        dto.role));
            }
        }

        List<SbasGeoSatellite> geos = new ArrayList<>();
        if (payload.seedGeos != null) {
            for (SeedGeoDto dto : payload.seedGeos) {
                SbasSystem sys = SbasSystem.fromNameOrDefault(dto.system, SbasSystem.fromPrn(dto.prn).orElse(null));
                if (sys == null) {
                    continue;
                }
                geos.add(new SbasGeoSatellite(
                        dto.prn,
                        sys,
                        dto.name,
                        dto.noradId,
                        dto.subSatelliteLonDeg,
                        0.0,
                        dto.subSatelliteLonDeg,
                        35_786_000.0,
                        Double.NaN,
                        Double.NaN,
                        false,
                        dto.mt0TestMode,
                        SbasGeoStatus.fromNameOrDefault(dto.status, SbasGeoStatus.OPERATIONAL),
                        dto.statusDetail,
                        "Bundled Seed Catalog"));
            }
        }

        List<SbasServiceNotice> notices = new ArrayList<>();
        if (payload.seedNotices != null) {
            for (SeedNoticeDto dto : payload.seedNotices) {
                SbasSystem sys = SbasSystem.fromNameOrDefault(dto.system, SbasSystem.EGNOS);
                notices.add(new SbasServiceNotice(
                        dto.noticeId,
                        sys,
                        dto.title,
                        dto.severity,
                        dto.publishedEpochMillis,
                        dto.effectiveStartMillis,
                        dto.effectiveEndMillis,
                        dto.summary,
                        dto.sourceUrl));
            }
        }

        return new SbasCatalogSeed(
                Collections.unmodifiableList(regions),
                Collections.unmodifiableList(stations),
                Collections.unmodifiableList(geos),
                Collections.unmodifiableList(notices));
    }

    public List<SbasCoverageRegion> getCoverageRegions() {
        return coverageRegions;
    }

    public List<SbasCoverageRegion> getCoverageRegions(SbasSystem system) {
        if (system == null) {
            return coverageRegions;
        }
        return coverageRegions.stream().filter(r -> r.system() == system).toList();
    }

    public List<SbasRimsStation> getRimsStations() {
        return rimsStations;
    }

    public List<SbasRimsStation> getRimsStations(SbasSystem system) {
        if (system == null) {
            return rimsStations;
        }
        return rimsStations.stream().filter(s -> s.system() == system).toList();
    }

    public List<SbasGeoSatellite> getSeedGeos() {
        return seedGeos;
    }

    public List<SbasServiceNotice> getSeedNotices() {
        return seedNotices;
    }

    /**
     * Returns {@code true} if {@code (latDeg, lonDeg)} falls inside any coverage tier for
     * {@code system} (or any system if {@code system == null}).
     */
    public boolean isCovered(SbasSystem system, double latDeg, double lonDeg) {
        for (SbasCoverageRegion region : coverageRegions) {
            if ((system == null || region.system() == system) && region.containsPoint(latDeg, lonDeg)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the highest service tier covering {@code (latDeg, lonDeg)} for {@code system},
     * or {@link Optional#empty()} if outside coverage.
     */
    public Optional<String> highestTierAt(SbasSystem system, double latDeg, double lonDeg) {
        String bestTier = null;
        int bestRank = Integer.MIN_VALUE;
        for (SbasCoverageRegion region : coverageRegions) {
            if (system != null && region.system() != system) {
                continue;
            }
            if (region.containsPoint(latDeg, lonDeg)) {
                int rank = TIER_RANK.getOrDefault(region.serviceTier(), 0);
                if (rank > bestRank) {
                    bestRank = rank;
                    bestTier = region.serviceTier();
                }
            }
        }
        return Optional.ofNullable(bestTier);
    }

    private static final class SeedPayload {
        List<SeedGeoDto> seedGeos;
        List<CoverageRegionDto> coverageRegions;
        List<RimsStationDto> rimsStations;
        List<SeedNoticeDto> seedNotices;
    }

    private static final class SeedGeoDto {
        int prn;
        String system;
        String name;
        String noradId;
        double subSatelliteLonDeg;
        boolean mt0TestMode;
        String status;
        String statusDetail;
    }

    private static final class CoverageRegionDto {
        String system;
        String serviceTier;
        List<double[]> polygonLatLonDeg;
        boolean antimeridianCrossing;
    }

    private static final class RimsStationDto {
        String code;
        String name;
        String system;
        String country;
        double latDeg;
        double lonDeg;
        String role;
    }

    private static final class SeedNoticeDto {
        String noticeId;
        String system;
        String title;
        String severity;
        long publishedEpochMillis;
        long effectiveStartMillis;
        long effectiveEndMillis;
        String summary;
        String sourceUrl;
    }
}
