package jsattrak.help;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Desktop;
import java.awt.GraphicsEnvironment;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;
import java.net.URI;
import java.util.Objects;

/**
 * Builds the Help > Tutorials submenu from {@link AcademyTutorialCatalog}
 * and opens tutorial links in the user's system browser with a copyable-URL fallback dialog.
 */
public final class AcademyTutorialsMenuBuilder {

    @FunctionalInterface
    public interface BrowserOpener {
        void open(URI uri) throws IOException;
    }

    @FunctionalInterface
    public interface FallbackDialogShower {
        void show(Component parent, String title, URI uri);
    }

    private AcademyTutorialsMenuBuilder() {
    }

    public static JMenu buildDefaultTutorialsMenu(Component parent) {
        try {
            AcademyTutorialCatalog catalog = AcademyTutorialCatalog.loadDefault();
            return buildTutorialsMenu(
                    catalog,
                    parent,
                    AcademyTutorialsMenuBuilder::openInSystemBrowser,
                    AcademyTutorialsMenuBuilder::showCopyableUrlDialog);
        } catch (IOException | RuntimeException e) {
            return buildUnavailableTutorialsMenu();
        }
    }

    public static JMenu buildTutorialsMenu(
            AcademyTutorialCatalog catalog,
            Component parent,
            BrowserOpener opener,
            FallbackDialogShower fallback) {
        Objects.requireNonNull(catalog, "catalog");
        Objects.requireNonNull(opener, "opener");
        Objects.requireNonNull(fallback, "fallback");

        JMenu tutorialsMenu = new JMenu("Tutorials");
        tutorialsMenu.add(createLinkItem(catalog.getHomeLabel(), catalog.homeUri(), parent, opener, fallback));
        tutorialsMenu.add(createLinkItem(catalog.getGettingStartedLabel(), catalog.gettingStartedUri(), parent, opener, fallback));

        if (!catalog.getTracks().isEmpty()) {
            tutorialsMenu.addSeparator();
            for (AcademyTutorialCatalog.Track track : catalog.getTracks()) {
                JMenu trackMenu = new JMenu(track.label());
                trackMenu.add(createLinkItem(
                        track.overviewLabel(),
                        catalog.trackOverviewUri(track),
                        parent,
                        opener,
                        fallback));
                if (!track.tutorials().isEmpty()) {
                    trackMenu.addSeparator();
                    for (AcademyTutorialCatalog.Tutorial tutorial : track.tutorials()) {
                        trackMenu.add(createLinkItem(
                                tutorial.label(),
                                catalog.tutorialUri(track, tutorial),
                                parent,
                                opener,
                                fallback));
                    }
                }
                tutorialsMenu.add(trackMenu);
            }
        }
        return tutorialsMenu;
    }

    public static JMenu buildUnavailableTutorialsMenu() {
        JMenu tutorialsMenu = new JMenu("Tutorials");
        JMenuItem unavailable = new JMenuItem("Tutorials catalogue unavailable");
        unavailable.setEnabled(false);
        tutorialsMenu.add(unavailable);
        return tutorialsMenu;
    }

    private static JMenuItem createLinkItem(
            String label,
            URI uri,
            Component parent,
            BrowserOpener opener,
            FallbackDialogShower fallback) {
        JMenuItem item = new JMenuItem(label);
        item.setToolTipText(uri.toString());
        item.addActionListener(evt -> {
            try {
                opener.open(uri);
            } catch (IOException | RuntimeException e) {
                fallback.show(parent, label, uri);
            }
        });
        return item;
    }

    private static void openInSystemBrowser(URI uri) throws IOException {
        if (GraphicsEnvironment.isHeadless()
                || !Desktop.isDesktopSupported()
                || !Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
            throw new UnsupportedOperationException("Desktop browser launch is not supported in this environment");
        }
        Desktop.getDesktop().browse(uri);
    }

    private static void showCopyableUrlDialog(Component parent, String title, URI uri) {
        if (GraphicsEnvironment.isHeadless()) {
            return;
        }
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.add(new JLabel("Could not open your web browser automatically. Copy this URL:"), BorderLayout.NORTH);

        JTextField urlField = new JTextField(uri.toString(), 42);
        urlField.setEditable(false);
        urlField.selectAll();
        panel.add(urlField, BorderLayout.CENTER);

        JButton copyButton = new JButton("Copy URL");
        copyButton.addActionListener(e -> {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(uri.toString()), null);
            copyButton.setText("Copied");
        });
        panel.add(copyButton, BorderLayout.EAST);

        JOptionPane.showMessageDialog(
                parent,
                panel,
                title,
                JOptionPane.INFORMATION_MESSAGE);
    }
}
