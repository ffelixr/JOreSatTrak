package jsattrak.awareness.gnss.gui;

import static org.junit.jupiter.api.Assertions.*;

import com.formdev.flatlaf.FlatDarkLaf;
import com.formdev.flatlaf.FlatLightLaf;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JComboBox;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.LookAndFeel;
import javax.swing.SortOrder;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import jsattrak.awareness.config.AwarenessSettings;
import jsattrak.awareness.config.AwarenessSettingsStore;
import jsattrak.awareness.gnss.GnssAwarenessService;
import jsattrak.awareness.gnss.GnssCatalogEntry;
import jsattrak.awareness.gnss.GnssConstellation;
import jsattrak.awareness.gnss.GnssOrbitClass;
import jsattrak.awareness.gnss.geometry.GnssGeometryService;
import jsattrak.awareness.gnss.geometry.GnssObserverPosition;
import jsattrak.awareness.gnss.sbas.GnssSbasService;
import jsattrak.awareness.gnss.sbas.SbasAlertLimitProfile;
import jsattrak.awareness.gnss.sbas.SbasListener;
import jsattrak.awareness.gnss.sbas.SbasSystem;
import jsattrak.awareness.gnss.sbas.io.SbasTrainingScenarios;
import jsattrak.awareness.gnss.sbas.net.SbasDataClient;
import jsattrak.awareness.gnss.sbas.net.SbasDiskCache;
import jsattrak.awareness.tle.PayloadTleMatcher;
import jsattrak.gui.JSatTrak;
import jsattrak.utilities.TLE;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SbasTabTest {

    private static final Instant T0 = Instant.parse("2026-12-07T15:00:00Z");
    private static final Path BUNDLED_SBAS_TLES = Path.of("data", "tle", "sbas.txt");

    @BeforeAll
    static void setupHeadless() {
        System.setProperty("java.awt.headless", "true");
        JSatTrak.initOrekitData();
    }

    @Test
    void initialStateTrainingStormMt0WarningVplUnavailableProfileSwitchAndDispose(@TempDir Path tmpDir)
            throws Exception {
        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness.json"));
        AwarenessSettings settings = AwarenessSettings.createDefaults();
        settings.setAutoFetchOnStartup(false);
        settings.setGnssFeedEnabled(true);
        settings.setGnssObserverLatDeg(40.4168);
        settings.setGnssObserverLonDeg(-3.7038);
        settings.setGnssObserverAltMeters(650.0);
        store.save(settings);

        GnssAwarenessService gnssSvc = createAwarenessWithBundledGps(tmpDir, settings);
        GnssGeometryService geometrySvc = new GnssGeometryService(gnssSvc, store);
        SbasDiskCache diskCache = new SbasDiskCache(tmpDir.resolve("sbas-cache"));

        AtomicInteger activeSbasListeners = new AtomicInteger(0);
        GnssSbasService sbasSvc = new GnssSbasService(
                gnssSvc,
                geometrySvc,
                null,
                store,
                new SbasDataClient(java.net.http.HttpClient.newHttpClient(), java.time.Duration.ofSeconds(2), diskCache),
                diskCache,
                Clock.fixed(T0, ZoneOffset.UTC),
                BUNDLED_SBAS_TLES) {
            @Override
            public void addListener(SbasListener listener) {
                super.addListener(listener);
                if (listener != null) {
                    activeSbasListeners.incrementAndGet();
                }
            }

            @Override
            public void removeListener(SbasListener listener) {
                super.removeListener(listener);
                if (listener != null) {
                    activeSbasListeners.decrementAndGet();
                }
            }
        };

        LookAndFeel prevLaf = UIManager.getLookAndFeel();
        java.util.concurrent.atomic.AtomicReference<SbasTab> tabRef = new java.util.concurrent.atomic.AtomicReference<>();
        try {
            sbasSvc.initializeAtStartup();
            sbasSvc.computeTimelineAndGridBlockingForTest();

            SwingUtilities.invokeAndWait(() -> {
                SbasTab tab = new SbasTab(sbasSvc, geometrySvc);
                tabRef.set(tab);
                assertTrue(activeSbasListeners.get() >= 1, "Expected SbasTab listener registered");

                // 1. Master Show on maps starts unchecked (false)
                assertFalse(tab.getShowOnMapsCheckBox().isSelected());
                assertFalse(sbasSvc.isMapOverlayEnabled());

                // 2. Three sub-tabs exist with exact required titles
                JTabbedPane subTabs = tab.getSubTabbedPane();
                assertEquals(3, subTabs.getTabCount());
                assertEquals("Systems & Notices", subTabs.getTitleAt(0));
                assertEquals("Protection Levels (HPL / VPL)", subTabs.getTitleAt(1));
                assertEquals("Corrections, IGPs & Learn", subTabs.getTitleAt(2));

                // 3. System selector defaults to EGNOS
                assertEquals(SbasSystem.EGNOS, tab.getSystemCombo().getSelectedItem());
                assertEquals(SbasAlertLimitProfile.LPV_200, tab.getProfileCombo().getSelectedItem());

                // Training banner starts hidden
                assertFalse(tab.getTrainingBannerPanel().isVisible());

                // Coexistence note appears only when both Layer 2 and Layer 5 overlays are enabled
                assertFalse(tab.getCoexistenceNoteLabel().isVisible());
                tab.getShowOnMapsCheckBox().doClick();
                assertTrue(sbasSvc.isMapOverlayEnabled());
                assertFalse(tab.getCoexistenceNoteLabel().isVisible());
                geometrySvc.setMapOverlayEnabled(true);
                assertTrue(tab.getCoexistenceNoteLabel().isVisible());
                tab.getShowOnMapsCheckBox().doClick();
                assertFalse(tab.getCoexistenceNoteLabel().isVisible());
                geometrySvc.setMapOverlayEnabled(false);

                // 4. Activate EGNOS_STORM_DEGRADED on the live open tab
                sbasSvc.activateTrainingScenario(SbasTrainingScenarios.ScenarioId.EGNOS_STORM_DEGRADED);
            });

            // Compute 24h timeline off-EDT and let SbasListener dispatch onto EDT
            sbasSvc.computeTimelineAndGridBlockingForTest();

            SwingUtilities.invokeAndWait(() -> {
                SbasTab tab = tabRef.get();
                assertTrue(tab.getTrainingBannerPanel().isVisible(),
                        "TRAINING SCENARIO banner must be visible");
                assertTrue(tab.getTrainingBannerLabel().getText().contains("TRAINING SCENARIO"));
                assertTrue(tab.getExitTrainingButton().isVisible());

                String provText = tab.getProvenanceSummaryText();
                assertTrue(provText.contains("TRAINING"),
                        "Expected TRAINING in provenance summary: " + provText);
                assertTrue(provText.contains("CRC ok:"),
                        "Expected CRC-valid EMS frame count in provenance summary: " + provText);

                // Verify MT 0 warning on PRN 121 in GEO table
                JTable geoTable = tab.getGeoTable();
                int prn121Row = -1;
                for (int r = 0; r < geoTable.getRowCount(); r++) {
                    Object val = geoTable.getValueAt(r, 0);
                    if (val instanceof Integer prn && prn == 121) {
                        prn121Row = r;
                        break;
                    }
                }
                assertTrue(prn121Row >= 0, "Expected PRN 121 row in GEO table");
                StringBuilder rowText = new StringBuilder();
                for (int c = 0; c < geoTable.getColumnCount(); c++) {
                    rowText.append(geoTable.getValueAt(prn121Row, c)).append(' ');
                }
                assertTrue(rowText.toString().contains("MT 0"),
                        "Expected MT 0 warning on PRN 121 row, got: " + rowText);

                // Verify notice populated and timestamps format cleanly via DateTimeFormatter
                assertTrue(tab.getNoticesTable().getRowCount() > 0, "Expected storm notice in notices table");
                String utcPub = String.valueOf(tab.getNoticesTable().getValueAt(0, 3));
                String utcWin = String.valueOf(tab.getNoticesTable().getValueAt(0, 4));
                assertEquals("12-07 00:00", utcPub);
                assertTrue(utcWin.contains("12-07 00:00 - "), utcWin);
                assertTrue(tab.getNoticeDetailArea().getText().contains("MT 0"));

                // Verify storm solution is available (with VPL > 35 m) and LPV-200 status badge is UNAVAILABLE
                assertTrue(sbasSvc.getCurrentProtectionSolution().available(),
                        "EGNOS_STORM_DEGRADED must remain available with gps-ops.txt");
                String statusBadge = tab.getProfileStatusKpiLabel().getText();
                assertTrue(statusBadge.contains("LPV-200") && statusBadge.contains("UNAVAILABLE"),
                        "Expected LPV-200 UNAVAILABLE badge, got: " + statusBadge);
                assertEquals("UNAVAILABLE", tab.getGaugePanel().getProfileStatusText(SbasAlertLimitProfile.LPV_200));
                String vplBadge = tab.getVplKpiLabel().getText();
                assertTrue(vplBadge.contains("35.0"), "Expected VAL 35.0 m in VPL badge, got: " + vplBadge);

                // Verify Corrections & IGPs tables populated from CRC-valid EMS frames
                assertTrue(tab.getCorrectionsIgpPanel().getCrcSummaryLabel().getText().contains("Valid:"));
                assertTrue(tab.getCorrectionsIgpPanel().getMtSummaryLabel().getText().contains("MT 26"));
                assertTrue(tab.getCorrectionsIgpPanel().getCorrectionsTable().getRowCount() > 0);
                assertTrue(tab.getCorrectionsIgpPanel().getIgpTable().getRowCount() > 0);
                assertTrue(tab.getSvVarianceTable().getRowCount() > 0);

                // Select PRN 121 in GEO Stream combo and verify selection survives sim-clock tick
                JComboBox<Object> prnCombo = tab.getCorrectionsIgpPanel().getPrnSelectorCombo();
                for (int i = 0; i < prnCombo.getItemCount(); i++) {
                    if (String.valueOf(prnCombo.getItemAt(i)).contains("PRN 121")) {
                        prnCombo.setSelectedIndex(i);
                        break;
                    }
                }
                assertTrue(String.valueOf(prnCombo.getSelectedItem()).contains("PRN 121"));
                tab.updateSimulationClock(T0.toEpochMilli() + 5_000L, false, TimeZone.getTimeZone("America/New_York"));
                assertEquals("12-06 19:00", String.valueOf(tab.getNoticesTable().getValueAt(0, 3)));
                assertTrue(tab.getNoticeDetailArea().getText().contains("America/New_York"));
                assertTrue(String.valueOf(prnCombo.getSelectedItem()).contains("PRN 121"),
                        "Selected PRN stream should remain selected across sim-clock ticks");

                // 5. Switching SbasAlertLimitProfile updates HAL / VAL comparison badges
                tab.getProfileCombo().setSelectedItem(SbasAlertLimitProfile.APV_I);
                assertEquals(SbasAlertLimitProfile.APV_I, sbasSvc.getAlertLimitProfile());
                assertTrue(tab.getVplKpiLabel().getText().contains("50.0"),
                        "Expected VAL 50.0 m after switching to APV-I, got: " + tab.getVplKpiLabel().getText());
                assertTrue(tab.getProfileStatusKpiLabel().getText().contains("APV-I"),
                        "Expected APV-I in status badge, got: " + tab.getProfileStatusKpiLabel().getText());

                tab.getProfileCombo().setSelectedItem(SbasAlertLimitProfile.NPA);
                assertEquals(SbasAlertLimitProfile.NPA, sbasSvc.getAlertLimitProfile());
                assertTrue(tab.getHplKpiLabel().getText().contains("556.0"),
                        "Expected HAL 556.0 m after switching to NPA, got: " + tab.getHplKpiLabel().getText());
                assertTrue(tab.getProfileStatusKpiLabel().getText().contains("NPA")
                                && tab.getProfileStatusKpiLabel().getText().contains("AVAILABLE"),
                        "Expected NPA AVAILABLE badge, got: " + tab.getProfileStatusKpiLabel().getText());

                tab.getProfileCombo().setSelectedItem(SbasAlertLimitProfile.CAT_I);
                assertEquals(SbasAlertLimitProfile.CAT_I, sbasSvc.getAlertLimitProfile());
                assertTrue(tab.getVplKpiLabel().getText().contains("10.0"),
                        "Expected VAL 10.0 m after switching to CAT-I, got: " + tab.getVplKpiLabel().getText());
                assertTrue(tab.getProfileStatusKpiLabel().getText().contains("CAT-I")
                                && tab.getProfileStatusKpiLabel().getText().contains("UNAVAILABLE"),
                        "Expected CAT-I UNAVAILABLE badge, got: " + tab.getProfileStatusKpiLabel().getText());

                // 6. Exercise FlatLaf Light & Dark rendering of all custom panels
                for (LookAndFeel laf : List.of(new FlatLightLaf(), new FlatDarkLaf())) {
                    try {
                        UIManager.setLookAndFeel(laf);
                    } catch (Exception ex) {
                        throw new RuntimeException(ex);
                    }
                    SwingUtilities.updateComponentTreeUI(tab);
                    assertPaintedNonEmpty(tab.getTimelinePanel());
                    assertPaintedNonEmpty(tab.getGaugePanel());
                    assertPaintedNonEmpty(tab.getCorrectionsIgpPanel());
                    assertPaintedNonEmpty(tab.getLearnPanel());
                }

                // 7. Exit Training button returns to Nominal SDD and hides training banner
                tab.getExitTrainingButton().doClick();
                assertFalse(sbasSvc.getCurrentProvenance().trainingScenario());
                assertFalse(tab.getTrainingBannerPanel().isVisible());

                // Learn panel scenario button activates WAAS scenario
                tab.getLearnPanel().getScenarioButton(SbasTrainingScenarios.ScenarioId.WAAS_NOMINAL_NORTH_AMERICA)
                        .doClick();
                assertEquals(SbasSystem.WAAS, sbasSvc.getSelectedSystem());
                assertTrue(tab.getTrainingBannerPanel().isVisible());

                // System combo "All Systems" sets selectedSystem(null)
                JComboBox<Object> sysCombo = tab.getSystemCombo();
                for (int i = 0; i < sysCombo.getItemCount(); i++) {
                    if (!(sysCombo.getItemAt(i) instanceof SbasSystem)) {
                        sysCombo.setSelectedIndex(i);
                        break;
                    }
                }
                assertNull(sbasSvc.getSelectedSystem());
            });
        } finally {
            SbasTab toDispose = tabRef.get();
            if (toDispose != null) {
                SwingUtilities.invokeAndWait(() -> {
                    toDispose.dispose();
                    assertEquals(0, activeSbasListeners.get(), "Expected dispose() to detach all listeners");
                });
            }
            if (prevLaf != null) {
                SwingUtilities.invokeAndWait(() -> {
                    try {
                        UIManager.setLookAndFeel(prevLaf);
                    } catch (Exception ignored) {
                    }
                });
            }
            sbasSvc.shutdown();
            geometrySvc.shutdown();
            gnssSvc.shutdown();
        }
    }

    @Test
    void numericTablesSortNumericallyAndRenderNonFiniteAsEmDash(@TempDir Path tmpDir) throws Exception {
        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness.json"));
        AwarenessSettings settings = AwarenessSettings.createDefaults();
        settings.setAutoFetchOnStartup(false);
        settings.setGnssFeedEnabled(true);
        store.save(settings);

        GnssAwarenessService gnssSvc = createAwarenessWithBundledGps(tmpDir, settings);
        GnssGeometryService geometrySvc = new GnssGeometryService(gnssSvc, store);
        SbasDiskCache diskCache = new SbasDiskCache(tmpDir.resolve("sbas-cache"));
        GnssSbasService sbasSvc = new GnssSbasService(
                gnssSvc,
                geometrySvc,
                null,
                store,
                new SbasDataClient(java.net.http.HttpClient.newHttpClient(), java.time.Duration.ofSeconds(2), diskCache),
                diskCache,
                Clock.fixed(T0, ZoneOffset.UTC),
                BUNDLED_SBAS_TLES);
        try {
            sbasSvc.initializeAtStartup();
            sbasSvc.activateTrainingScenario(SbasTrainingScenarios.ScenarioId.EGNOS_NOMINAL_EUROPE);
            SwingUtilities.invokeAndWait(() -> {
                SbasTab tab = new SbasTab(sbasSvc, geometrySvc);
                try {
                    // Test IGP table numeric sorting (Band, Lat, Lon, Delay m, GIVEI, sigma_GIVE)
                    JTable igpTable = tab.getCorrectionsIgpPanel().getIgpTable();
                    assertTrue(igpTable.getRowCount() > 2);
                    assertEquals(Integer.class, igpTable.getModel().getColumnClass(0));
                    assertEquals(Double.class, igpTable.getModel().getColumnClass(1));
                    assertEquals(Double.class, igpTable.getModel().getColumnClass(2));
                    assertEquals(Double.class, igpTable.getModel().getColumnClass(3));
                    assertEquals(Integer.class, igpTable.getModel().getColumnClass(4));
                    assertEquals(Double.class, igpTable.getModel().getColumnClass(5));

                    igpTable.getRowSorter().setSortKeys(
                            List.of(new javax.swing.RowSorter.SortKey(1, SortOrder.ASCENDING)));
                    double prevLat = Double.NEGATIVE_INFINITY;
                    for (int r = 0; r < igpTable.getRowCount(); r++) {
                        double lat = (Double) igpTable.getValueAt(r, 1);
                        assertTrue(lat >= prevLat, "Expected ascending numeric Lat sort");
                        prevLat = lat;
                    }

                    // Verify GEO PRN column sorts as Integer (not String)
                    JTable geoTable = tab.getGeoTable();
                    assertEquals(Integer.class, geoTable.getModel().getColumnClass(0));
                    assertEquals(Double.class, geoTable.getModel().getColumnClass(5));
                } finally {
                    tab.dispose();
                }
            });
        } finally {
            sbasSvc.shutdown();
            geometrySvc.shutdown();
            gnssSvc.shutdown();
        }
    }

    @Test
    void learnPanelCardsTrackViewportWidthAndWrapInsideConstrainedViewport() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            SbasLearnPanel learnPanel = new SbasLearnPanel(id -> {});
            javax.swing.JScrollPane scroll = learnPanel.getCardsScrollPane();
            assertNotNull(scroll);
            assertEquals(javax.swing.ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER,
                    scroll.getHorizontalScrollBarPolicy());

            java.awt.Component view = scroll.getViewport().getView();
            assertInstanceOf(javax.swing.Scrollable.class, view);
            javax.swing.Scrollable scrollable = (javax.swing.Scrollable) view;
            assertTrue(scrollable.getScrollableTracksViewportWidth(),
                    "Learn cards container must track viewport width for text wrapping");
            assertFalse(scrollable.getScrollableTracksViewportHeight(),
                    "Learn cards container must scroll vertically");
            assertTrue(scrollable.getScrollableUnitIncrement(new java.awt.Rectangle(0, 0, 360, 200),
                    javax.swing.SwingConstants.VERTICAL, 1) > 0);
            assertTrue(scrollable.getScrollableBlockIncrement(new java.awt.Rectangle(0, 0, 360, 200),
                    javax.swing.SwingConstants.VERTICAL, 1) > 0);

            learnPanel.setSize(360, 260);
            layoutTree(learnPanel);
            // Second layout pass reflects wrapped JTextArea heights once cards receive viewport width
            layoutTree(learnPanel);

            int viewportWidth = scroll.getViewport().getWidth();
            assertTrue(viewportWidth > 0 && viewportWidth <= 360,
                    "Expected constrained viewport width <= 360, got " + viewportWidth);
            assertEquals(viewportWidth, view.getWidth(),
                    "Cards stack width must match constrained viewport width");
            int cardCount = 0;
            for (java.awt.Component child : ((java.awt.Container) view).getComponents()) {
                assertTrue(child.getWidth() <= viewportWidth,
                        "Card width (" + child.getWidth() + ") must stay bounded to viewport width (" + viewportWidth + ")");
                if (child instanceof javax.swing.JPanel cardPanel) {
                    cardCount++;
                    for (java.awt.Component inner : cardPanel.getComponents()) {
                        if (inner instanceof javax.swing.JTextArea area) {
                            assertTrue(area.getWidth() > 0 && area.getWidth() <= viewportWidth,
                                    "Wrapped card text area width must fit viewport");
                            assertTrue(area.getHeight() >= 40,
                                    "Expected multi-line wrapped height for card paragraph, got " + area.getHeight());
                        }
                    }
                }
            }
            assertEquals(4, cardCount, "Expected 4 educational cards");
        });
    }

    private static void layoutTree(java.awt.Container c) {
        c.doLayout();
        for (java.awt.Component child : c.getComponents()) {
            if (child instanceof java.awt.Container sub) {
                layoutTree(sub);
            }
        }
    }

    private static void assertPaintedNonEmpty(javax.swing.JComponent comp) {
        comp.setSize(480, 300);
        layoutTree(comp);
        BufferedImage img = new BufferedImage(480, 300, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = img.createGraphics();
        try {
            comp.paint(g2);
        } finally {
            g2.dispose();
        }
        int first = img.getRGB(0, 0);
        boolean differs = false;
        for (int y = 0; y < img.getHeight() && !differs; y += 2) {
            for (int x = 0; x < img.getWidth(); x += 2) {
                if (img.getRGB(x, y) != first) {
                    differs = true;
                    break;
                }
            }
        }
        assertTrue(differs, "Expected non-empty paint output for " + comp.getClass().getSimpleName());
    }

    private static GnssAwarenessService createAwarenessWithBundledGps(Path tmpDir, AwarenessSettings settings)
            throws Exception {
        List<TLE> gpsTles = PayloadTleMatcher.parseThreeLineTles(
                Files.readString(Path.of("data", "tle", "gps-ops.txt"), StandardCharsets.UTF_8));
        List<GnssCatalogEntry> catalog = new ArrayList<>();
        for (TLE tle : gpsTles) {
            String name = tle.getSatName();
            int idx = name.toUpperCase(Locale.US).indexOf("PRN ");
            if (idx < 0) {
                continue;
            }
            String digits = name.substring(idx + 4).replaceAll("\\D.*", "");
            if (digits.isEmpty()) {
                continue;
            }
            int prn = Integer.parseInt(digits);
            String prnId = String.format(Locale.US, "G%02d", prn);
            int norad = PayloadTleMatcher.extractNoradId(tle);
            catalog.add(new GnssCatalogEntry(
                    prnId, GnssConstellation.GPS, prn, name, norad, "", prnId, GnssOrbitClass.MEO, "", "", ""));
        }
        GnssAwarenessService awareness = GnssAwarenessService.createForTest(
                tmpDir, catalog, gpsTles, Map.of(), Map.of(), List.of(), T0.toEpochMilli());
        awareness.syncSettingsSilently(settings);
        return awareness;
    }
}
