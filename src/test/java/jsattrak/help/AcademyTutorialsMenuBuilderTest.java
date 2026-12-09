package jsattrak.help;

import org.junit.jupiter.api.Test;

import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JSeparator;
import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AcademyTutorialsMenuBuilderTest {

    @Test
    void buildsExpectedHierarchyAndOpensUrlsOnClick() throws Exception {
        AcademyTutorialCatalog catalog = AcademyTutorialCatalog.loadDefault();
        List<URI> opened = new ArrayList<>();
        List<URI> fallbacks = new ArrayList<>();

        JMenu menu = AcademyTutorialsMenuBuilder.buildTutorialsMenu(
                catalog, null, opened::add, (parent, title, uri) -> fallbacks.add(uri));

        assertEquals("Tutorials", menu.getText());
        assertEquals(4, menu.getMenuComponentCount());
        JMenuItem homeItem = (JMenuItem) menu.getMenuComponent(0);
        JMenuItem startItem = (JMenuItem) menu.getMenuComponent(1);
        assertInstanceOf(JSeparator.class, menu.getMenuComponent(2));
        JMenu gnssMenu = (JMenu) menu.getMenuComponent(3);

        assertEquals("Academy home", homeItem.getText());
        assertEquals("Getting started", startItem.getText());
        assertEquals("GNSS & SBAS", gnssMenu.getText());
        assertEquals(9, gnssMenu.getMenuComponentCount());

        homeItem.doClick();
        startItem.doClick();
        ((JMenuItem) gnssMenu.getMenuComponent(0)).doClick();
        ((JMenuItem) gnssMenu.getMenuComponent(2)).doClick();

        assertEquals(List.of(
                URI.create("https://ffelixr.github.io/joresattrak-academy/"),
                URI.create("https://ffelixr.github.io/joresattrak-academy/getting-started/"),
                URI.create("https://ffelixr.github.io/joresattrak-academy/gnss-sbas/"),
                URI.create("https://ffelixr.github.io/joresattrak-academy/gnss-sbas/01-gnss-fundamentals/")
        ), opened);
        assertTrue(fallbacks.isEmpty());
    }

    @Test
    void showsFallbackDialogWhenBrowserLaunchFails() throws Exception {
        AcademyTutorialCatalog catalog = AcademyTutorialCatalog.loadDefault();
        List<URI> fallbacks = new ArrayList<>();

        JMenu menu = AcademyTutorialsMenuBuilder.buildTutorialsMenu(
                catalog,
                null,
                uri -> {
                    throw new IOException("No browser");
                },
                (parent, title, uri) -> fallbacks.add(uri));

        ((JMenuItem) menu.getMenuComponent(0)).doClick();
        assertEquals(List.of(URI.create("https://ffelixr.github.io/joresattrak-academy/")), fallbacks);
    }

    @Test
    void buildsMultipleTrackSubmenusInOrder() {
        String json = """
                {
                  "baseUrl": "https://example.org/academy",
                  "homeLabel": "Academy home",
                  "gettingStartedLabel": "Getting started",
                  "gettingStartedPath": "/getting-started/",
                  "tracks": [
                    { "id": "t1", "label": "Track One", "overviewLabel": "Overview", "path": "/t1/", "tutorials": [] },
                    { "id": "t2", "label": "Track Two", "overviewLabel": "Overview", "path": "/t2/", "tutorials": [] }
                  ]
                }
                """;
        AcademyTutorialCatalog catalog = AcademyTutorialCatalog.load(new StringReader(json));
        JMenu menu = AcademyTutorialsMenuBuilder.buildTutorialsMenu(
                catalog, null, uri -> {}, (p, t, u) -> {});

        assertEquals(5, menu.getMenuComponentCount());
        assertEquals("Track One", ((JMenu) menu.getMenuComponent(3)).getText());
        assertEquals("Track Two", ((JMenu) menu.getMenuComponent(4)).getText());
    }

    @Test
    void unavailableMenuDegradesGracefullyWithoutThrowing() {
        JMenu menu = AcademyTutorialsMenuBuilder.buildUnavailableTutorialsMenu();
        assertEquals("Tutorials", menu.getText());
        assertEquals(1, menu.getMenuComponentCount());
        assertFalse(((JMenuItem) menu.getMenuComponent(0)).isEnabled());
    }
}
