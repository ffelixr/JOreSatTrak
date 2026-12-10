package jsattrak.help;

import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.net.URI;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AcademyTutorialCatalogTest {

    @Test
    void loadDefaultContainsExpectedBaseUrlAndAllGnssSbasRoutes() throws Exception {
        AcademyTutorialCatalog catalog = AcademyTutorialCatalog.loadDefault();
        assertEquals(URI.create("https://ffelixr.github.io/joresattrak-academy/"), catalog.homeUri());
        assertEquals(URI.create("https://ffelixr.github.io/joresattrak-academy/getting-started/"), catalog.gettingStartedUri());

        assertEquals(1, catalog.getTracks().size());
        AcademyTutorialCatalog.Track gnss = catalog.getTracks().get(0);
        assertEquals("gnss-sbas", gnss.id());
        assertEquals("GNSS & SBAS", gnss.label());
        assertEquals(URI.create("https://ffelixr.github.io/joresattrak-academy/gnss-sbas/"), catalog.trackOverviewUri(gnss));

        List<String> expectedSlugs = List.of(
                "01-gnss-fundamentals",
                "02-constellations-and-status",
                "03-geometry-and-dop",
                "04-reference-stations",
                "05-ionosphere",
                "06-sbas-fundamentals",
                "07-sbas-corrections-and-integrity"
        );
        assertEquals(expectedSlugs.size(), gnss.tutorials().size());
        for (int i = 0; i < expectedSlugs.size(); i++) {
            AcademyTutorialCatalog.Tutorial t = gnss.tutorials().get(i);
            assertEquals(expectedSlugs.get(i), t.slug());
            URI uri = catalog.tutorialUri(gnss, t);
            assertEquals(URI.create("https://ffelixr.github.io/joresattrak-academy/gnss-sbas/" + expectedSlugs.get(i) + "/"), uri);
            assertTrue(uri.toString().startsWith(catalog.homeUri().toString()));
        }
    }

    @Test
    void normalisesSlashesWithoutDoubleSlashes() {
        String json = """
                {
                  "baseUrl": "https://example.org/academy///",
                  "homeLabel": "Home",
                  "gettingStartedLabel": "Start",
                  "gettingStartedPath": "getting-started",
                  "tracks": [
                    {
                      "id": "orbit",
                      "label": "Orbital Mechanics",
                      "overviewLabel": "Overview",
                      "path": "orbital-mechanics",
                      "tutorials": [
                        { "slug": "/01-kepler/", "label": "01 · Kepler" }
                      ]
                    }
                  ]
                }
                """;
        AcademyTutorialCatalog catalog = AcademyTutorialCatalog.load(new StringReader(json));
        assertEquals(URI.create("https://example.org/academy/"), catalog.homeUri());
        assertEquals(URI.create("https://example.org/academy/getting-started/"), catalog.gettingStartedUri());
        AcademyTutorialCatalog.Track track = catalog.getTracks().get(0);
        assertEquals(URI.create("https://example.org/academy/orbital-mechanics/"), catalog.trackOverviewUri(track));
        assertEquals(URI.create("https://example.org/academy/orbital-mechanics/01-kepler/"),
                catalog.tutorialUri(track, track.tutorials().get(0)));
    }

    @Test
    void rejectsDuplicateTutorialSlugsWithinTrack() {
        String json = """
                {
                  "baseUrl": "https://example.org/academy",
                  "homeLabel": "Home",
                  "gettingStartedLabel": "Start",
                  "gettingStartedPath": "/getting-started/",
                  "tracks": [
                    {
                      "id": "t1",
                      "label": "Track 1",
                      "overviewLabel": "Overview",
                      "path": "/t1/",
                      "tutorials": [
                        { "slug": "01-dup", "label": "A" },
                        { "slug": "01-dup", "label": "B" }
                      ]
                    }
                  ]
                }
                """;
        assertThrows(IllegalArgumentException.class, () -> AcademyTutorialCatalog.load(new StringReader(json)));
    }

    @Test
    void rejectsNonHttpsBaseUrl() {
        String json = """
                {
                  "baseUrl": "http://example.org/academy",
                  "homeLabel": "Home",
                  "gettingStartedLabel": "Start",
                  "gettingStartedPath": "/getting-started/",
                  "tracks": []
                }
                """;
        assertThrows(IllegalArgumentException.class, () -> AcademyTutorialCatalog.load(new StringReader(json)));
    }

    @Test
    void supportsMultipleTracksInOrder() {
        String json = """
                {
                  "baseUrl": "https://example.org/academy",
                  "homeLabel": "Home",
                  "gettingStartedLabel": "Start",
                  "gettingStartedPath": "/getting-started/",
                  "tracks": [
                    { "id": "a", "label": "Track A", "overviewLabel": "Overview", "path": "/a/", "tutorials": [] },
                    { "id": "b", "label": "Track B", "overviewLabel": "Overview", "path": "/b/", "tutorials": [] }
                  ]
                }
                """;
        AcademyTutorialCatalog catalog = AcademyTutorialCatalog.load(new StringReader(json));
        assertEquals(List.of("a", "b"), catalog.getTracks().stream().map(AcademyTutorialCatalog.Track::id).toList());
    }
}
