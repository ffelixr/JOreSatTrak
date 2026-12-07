package jsattrak.awareness.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import jsattrak.awareness.gnss.GnssConstellation;
import jsattrak.awareness.gnss.GnssDisplayStatus;

/**
 * Persists {@link AwarenessSettings} as pretty-printed JSON with owner-only POSIX permissions.
 */
public class AwarenessSettingsStore {

    private static final Set<PosixFilePermission> OWNER_READ_WRITE =
            PosixFilePermissions.fromString("rw-------");

    private final Path settingsPath;
    private final Gson gson;

    public AwarenessSettingsStore(Path settingsPath) {
        this.settingsPath = Objects.requireNonNull(settingsPath, "settingsPath");
        this.gson = new GsonBuilder().setPrettyPrinting().create();
    }

    public static AwarenessSettingsStore createDefault() {
        Path path = Path.of(System.getProperty("user.home"), ".joresattrak", "awareness-settings.json");
        return new AwarenessSettingsStore(path);
    }

    public Path getSettingsPath() {
        return settingsPath;
    }

    /**
     * Loads persisted settings, falling back to {@link AwarenessSettings#createDefaults()}
     * when the file is missing, unreadable, malformed JSON, or contains null required fields.
     */
    public AwarenessSettings load() {
        if (!Files.exists(settingsPath)) {
            return AwarenessSettings.createDefaults();
        }
        try {
            String raw = Files.readString(settingsPath, StandardCharsets.UTF_8);
            if (raw == null || raw.isBlank()) {
                return AwarenessSettings.createDefaults();
            }
            AwarenessSettings parsed = gson.fromJson(raw, AwarenessSettings.class);
            if (!isValid(parsed)) {
                return AwarenessSettings.createDefaults();
            }
            return migrateAndNormalize(parsed);
        } catch (IOException | JsonParseException ex) {
            return AwarenessSettings.createDefaults();
        }
    }

    private static AwarenessSettings migrateAndNormalize(AwarenessSettings settings) {
        List<DataSourceConfig> sources = new ArrayList<>(settings.getSources());
        int schemaVersion = settings.getSchemaVersion();
        boolean isPreGnssSchema = schemaVersion < 2;
        boolean isPreGnssStationsSchema = schemaVersion < 3;
        boolean isPreIonosphereSchema = schemaVersion < 4;
        boolean isPreSbasSchema = schemaVersion < AwarenessSettings.CURRENT_SCHEMA_VERSION;
        boolean hasAnyGnssSource = sources.stream().anyMatch(s -> s.getFeedCategory() != null
                && s.getFeedCategory().name().startsWith("GNSS_"));
        if (isPreGnssSchema && !hasAnyGnssSource) {
            sources.addAll(AwarenessSettings.createDefaultGnssSources());
        }
        boolean hasStationCatalog = sources.stream().anyMatch(s ->
                s.getFeedCategory() == DataSourceConfig.FeedCategory.GNSS_STATION_CATALOG);
        boolean hasObsArchive = sources.stream().anyMatch(s ->
                s.getFeedCategory() == DataSourceConfig.FeedCategory.GNSS_OBSERVATION_ARCHIVE);
        if (isPreGnssStationsSchema && (!hasStationCatalog || !hasObsArchive)) {
            for (DataSourceConfig def : AwarenessSettings.createDefaultGnssStationSources()) {
                if ((def.getFeedCategory() == DataSourceConfig.FeedCategory.GNSS_STATION_CATALOG && !hasStationCatalog)
                        || (def.getFeedCategory() == DataSourceConfig.FeedCategory.GNSS_OBSERVATION_ARCHIVE && !hasObsArchive)) {
                    sources.add(def);
                }
            }
        }
        if (isPreIonosphereSchema || isPreSbasSchema) {
            Set<String> existingIds = new HashSet<>();
            for (DataSourceConfig existing : sources) {
                if (existing != null && existing.getId() != null) {
                    existingIds.add(existing.getId());
                }
            }
            if (isPreIonosphereSchema) {
                for (DataSourceConfig def : AwarenessSettings.createDefaultIonosphereSources()) {
                    if (!existingIds.contains(def.getId())) {
                        sources.add(def);
                        existingIds.add(def.getId());
                    }
                }
            }
            if (isPreSbasSchema) {
                for (DataSourceConfig def : AwarenessSettings.createDefaultSbasSources()) {
                    if (!existingIds.contains(def.getId())) {
                        sources.add(def);
                        existingIds.add(def.getId());
                    }
                }
            }
        }
        settings.setSchemaVersion(AwarenessSettings.CURRENT_SCHEMA_VERSION);
        boolean hasUfCors = sources.stream().anyMatch(s ->
                s.getFeedCategory() == DataSourceConfig.FeedCategory.GNSS_STATION_CATALOG
                        && s.getEndpointUrl() != null
                        && s.getEndpointUrl().toLowerCase(java.util.Locale.US).contains("ufcors_site_list.txt"));
        for (DataSourceConfig source : sources) {
            if (source.getProviderScope() == null) {
                source.setProviderScope("");
            }
            if (source.getEndpointUrl() != null) {
                String trimmedUrl = source.getEndpointUrl().trim();
                if (trimmedUrl.equalsIgnoreCase("https://celestrak.org/NORAD/elements/gp.php?GROUP=last-30-days&FORMAT=tle")) {
                    source.setEndpointUrl("https://celestrak.org/NORAD/elements/gp.php?GROUP=last-30-days&FORMAT=csv");
                } else if (trimmedUrl.equalsIgnoreCase("https://www.navcen.uscg.gov/sites/default/files/gps/nanu/")) {
                    source.setEndpointUrl("https://www.navcen.uscg.gov/gps-constellation");
                } else if (trimmedUrl.equalsIgnoreCase("https://www.gsc-europa.eu/system-service-status/nagu-information")) {
                    source.setEndpointUrl("https://www.gsc-europa.eu/system-status/user-notifications");
                }
            }
            if (source.getFeedCategory() == DataSourceConfig.FeedCategory.GNSS_STATION_CATALOG
                    && source.getEndpointUrl() != null
                    && source.getEndpointUrl().trim().equalsIgnoreCase("https://geodesy.noaa.gov/CORS/All_CORS.txt")) {
                if (hasUfCors) {
                    source.setEndpointUrl("https://noaa-cors-pds.s3.amazonaws.com/coord/coord_20/itrf2020_geo.comp.txt");
                    if ("NOAA CORS Station List".equals(source.getDisplayName())) {
                        source.setDisplayName("NOAA CORS ITRF2020 Coordinates (AWS S3)");
                    }
                } else {
                    source.setEndpointUrl("https://geodesy.noaa.gov/CORS/UFCORS_site_list.txt");
                    if ("NOAA CORS Station List".equals(source.getDisplayName())) {
                        source.setDisplayName("NOAA CORS Site List (UFCORS)");
                    }
                    hasUfCors = true;
                }
            }
        }
        settings.setSources(sources);

        Map<String, Boolean> constellations = new LinkedHashMap<>(AwarenessSettings.defaultConstellationMap());
        constellations.putAll(settings.getGnssConstellationEnabled());
        for (GnssConstellation c : GnssConstellation.layer1ActiveValues()) {
            constellations.putIfAbsent(c.name(), Boolean.TRUE);
        }
        settings.setGnssConstellationEnabled(constellations);

        Map<String, Boolean> statuses = new LinkedHashMap<>(AwarenessSettings.defaultStatusFilterMap());
        statuses.putAll(settings.getGnssStatusFilter());
        for (GnssDisplayStatus s : GnssDisplayStatus.values()) {
            statuses.putIfAbsent(s.name(), Boolean.TRUE);
        }
        settings.setGnssStatusFilter(statuses);
        return settings;
    }

    /**
     * Persists settings atomically with owner-only ({@code rw-------}) POSIX permissions where supported.
     */
    public void save(AwarenessSettings settings) throws IOException {
        Objects.requireNonNull(settings, "settings");
        Path absoluteTarget = settingsPath.toAbsolutePath();
        Path parent = absoluteTarget.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        if (settings.getSchemaVersion() < AwarenessSettings.CURRENT_SCHEMA_VERSION) {
            settings.setSchemaVersion(AwarenessSettings.CURRENT_SCHEMA_VERSION);
        }
        String json = gson.toJson(settings);
        Path tempFile = createSecureTempFile(parent);
        try {
            Files.writeString(tempFile, json, StandardCharsets.UTF_8);
            applyOwnerOnlyPermissions(tempFile);
            Files.move(tempFile, absoluteTarget, StandardCopyOption.REPLACE_EXISTING);
            applyOwnerOnlyPermissions(absoluteTarget);
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    private static boolean isValid(AwarenessSettings settings) {
        if (settings == null || settings.getSources() == null || settings.getDefaultHorizonDays() <= 0) {
            return false;
        }
        for (DataSourceConfig source : settings.getSources()) {
            if (source == null
                    || source.getId() == null
                    || source.getFeedCategory() == null
                    || source.getEndpointUrl() == null
                    || source.getAuthMode() == null) {
                return false;
            }
        }
        return true;
    }

    private static Path createSecureTempFile(Path parent) throws IOException {
        if (supportsPosix(parent)) {
            try {
                return Files.createTempFile(
                        parent,
                        "awareness-settings-",
                        ".tmp",
                        PosixFilePermissions.asFileAttribute(OWNER_READ_WRITE)
                );
            } catch (UnsupportedOperationException ignored) {
                // Fall through to standard temp file creation on non-POSIX filesystems
            }
        }
        return Files.createTempFile(parent, "awareness-settings-", ".tmp");
    }

    private static void applyOwnerOnlyPermissions(Path path) throws IOException {
        if (!supportsPosix(path)) {
            return;
        }
        try {
            Files.setPosixFilePermissions(path, OWNER_READ_WRITE);
        } catch (UnsupportedOperationException ignored) {
            // Non-POSIX filesystem (e.g., Windows)
        }
    }

    private static boolean supportsPosix(Path path) {
        return path != null && Files.getFileAttributeView(path, PosixFileAttributeView.class) != null;
    }
}
