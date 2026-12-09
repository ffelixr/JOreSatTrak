package jsattrak.help;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable catalogue of JOreSatTrak Academy tutorial tracks and links,
 * loaded from a bundled JSON resource so new tracks and tutorials require no Java changes.
 */
public final class AcademyTutorialCatalog {

    public static final String DEFAULT_RESOURCE_PATH = "/jsattrak/help/academy-tutorials.json";

    public record Tutorial(String slug, String label) {
        public Tutorial {
            slug = normaliseSegment(requireNonBlank(slug, "tutorial.slug"));
            label = requireNonBlank(label, "tutorial.label");
        }
    }

    public record Track(String id, String label, String overviewLabel, String path, List<Tutorial> tutorials) {
        public Track {
            id = requireNonBlank(id, "track.id");
            label = requireNonBlank(label, "track.label");
            overviewLabel = requireNonBlank(overviewLabel, "track.overviewLabel");
            path = normaliseSegment(requireNonBlank(path, "track.path"));
            tutorials = List.copyOf(Objects.requireNonNull(tutorials, "track.tutorials"));
        }
    }

    private final String baseUrl;
    private final String homeLabel;
    private final String gettingStartedLabel;
    private final String gettingStartedPath;
    private final List<Track> tracks;

    private AcademyTutorialCatalog(
            String baseUrl,
            String homeLabel,
            String gettingStartedLabel,
            String gettingStartedPath,
            List<Track> tracks) {
        this.baseUrl = normaliseBaseUrl(baseUrl);
        this.homeLabel = requireNonBlank(homeLabel, "homeLabel");
        this.gettingStartedLabel = requireNonBlank(gettingStartedLabel, "gettingStartedLabel");
        this.gettingStartedPath = normaliseSegment(requireNonBlank(gettingStartedPath, "gettingStartedPath"));
        this.tracks = List.copyOf(Objects.requireNonNull(tracks, "tracks"));
        validateAllUris();
    }

    public static AcademyTutorialCatalog loadDefault() throws IOException {
        InputStream stream = AcademyTutorialCatalog.class.getResourceAsStream(DEFAULT_RESOURCE_PATH);
        if (stream == null) {
            throw new IOException("Missing tutorial catalogue resource: " + DEFAULT_RESOURCE_PATH);
        }
        try (Reader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            return load(reader);
        }
    }

    public static AcademyTutorialCatalog load(Reader reader) {
        Objects.requireNonNull(reader, "reader");
        CatalogDto dto;
        try {
            dto = new Gson().fromJson(reader, CatalogDto.class);
        } catch (JsonParseException e) {
            throw new IllegalArgumentException("Invalid academy tutorials JSON", e);
        }
        if (dto == null) {
            throw new IllegalArgumentException("Empty academy tutorials JSON");
        }

        List<Track> builtTracks = new ArrayList<>();
        Set<String> seenTrackIds = new HashSet<>();
        if (dto.tracks != null) {
            for (TrackDto tDto : dto.tracks) {
                if (tDto == null) {
                    throw new IllegalArgumentException("Null track entry in academy tutorials JSON");
                }
                List<Tutorial> builtTutorials = new ArrayList<>();
                Set<String> seenSlugs = new HashSet<>();
                if (tDto.tutorials != null) {
                    for (TutorialDto tutDto : tDto.tutorials) {
                        if (tutDto == null) {
                            throw new IllegalArgumentException("Null tutorial entry in track " + tDto.id);
                        }
                        Tutorial tutorial = new Tutorial(tutDto.slug, tutDto.label);
                        if (!seenSlugs.add(tutorial.slug())) {
                            throw new IllegalArgumentException(
                                    "Duplicate tutorial slug '" + tutorial.slug() + "' in track '" + tDto.id + "'");
                        }
                        builtTutorials.add(tutorial);
                    }
                }
                Track track = new Track(tDto.id, tDto.label, tDto.overviewLabel, tDto.path, builtTutorials);
                if (!seenTrackIds.add(track.id())) {
                    throw new IllegalArgumentException("Duplicate track id '" + track.id() + "'");
                }
                builtTracks.add(track);
            }
        }

        return new AcademyTutorialCatalog(
                dto.baseUrl,
                dto.homeLabel,
                dto.gettingStartedLabel,
                dto.gettingStartedPath,
                builtTracks);
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public String getHomeLabel() {
        return homeLabel;
    }

    public String getGettingStartedLabel() {
        return gettingStartedLabel;
    }

    public List<Track> getTracks() {
        return tracks;
    }

    public URI homeUri() {
        return URI.create(baseUrl + "/");
    }

    public URI gettingStartedUri() {
        return URI.create(baseUrl + "/" + gettingStartedPath + "/");
    }

    public URI trackOverviewUri(Track track) {
        Objects.requireNonNull(track, "track");
        return URI.create(baseUrl + "/" + track.path() + "/");
    }

    public URI tutorialUri(Track track, Tutorial tutorial) {
        Objects.requireNonNull(track, "track");
        Objects.requireNonNull(tutorial, "tutorial");
        return URI.create(baseUrl + "/" + track.path() + "/" + tutorial.slug() + "/");
    }

    private void validateAllUris() {
        String homePrefix = homeUri().toString();
        assertUnderBase(gettingStartedUri(), homePrefix);
        for (Track track : tracks) {
            assertUnderBase(trackOverviewUri(track), homePrefix);
            for (Tutorial tutorial : track.tutorials()) {
                assertUnderBase(tutorialUri(track, tutorial), homePrefix);
            }
        }
    }

    private static void assertUnderBase(URI uri, String homePrefix) {
        URI normalised = uri.normalize();
        if (!normalised.toString().startsWith(homePrefix)) {
            throw new IllegalArgumentException("Resolved URI escapes base URL: " + uri);
        }
    }

    private static String normaliseBaseUrl(String raw) {
        String trimmed = requireNonBlank(raw, "baseUrl").trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Malformed baseUrl: " + raw, e);
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalArgumentException("baseUrl must be a valid https URI: " + raw);
        }
        return trimmed;
    }

    private static String normaliseSegment(String raw) {
        String s = raw.trim();
        while (s.startsWith("/")) {
            s = s.substring(1);
        }
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        if (s.isEmpty() || s.contains("..")) {
            throw new IllegalArgumentException("Invalid URL path segment: " + raw);
        }
        return s;
    }

    private static String requireNonBlank(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing or blank field: " + fieldName);
        }
        return value.trim();
    }

    private static final class CatalogDto {
        String baseUrl;
        String homeLabel;
        String gettingStartedLabel;
        String gettingStartedPath;
        List<TrackDto> tracks;
    }

    private static final class TrackDto {
        String id;
        String label;
        String overviewLabel;
        String path;
        List<TutorialDto> tutorials;
    }

    private static final class TutorialDto {
        String slug;
        String label;
    }
}
