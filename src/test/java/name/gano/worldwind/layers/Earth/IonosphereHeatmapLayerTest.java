package name.gano.worldwind.layers.Earth;

import static org.junit.jupiter.api.Assertions.*;

import gov.nasa.worldwind.Model;
import gov.nasa.worldwind.WorldWind;
import gov.nasa.worldwind.WorldWindow;
import gov.nasa.worldwind.geom.Sector;
import gov.nasa.worldwind.globes.Earth;
import gov.nasa.worldwind.layers.LayerList;
import gov.nasa.worldwind.render.DrawContextImpl;
import gov.nasa.worldwind.render.Path;
import gov.nasa.worldwind.render.PointPlacemark;
import gov.nasa.worldwind.render.Renderable;
import gov.nasa.worldwind.render.ScreenAnnotation;
import gov.nasa.worldwind.render.SurfaceImage;
import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.lang.ref.WeakReference;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.AbstractButton;
import javax.swing.JCheckBox;
import javax.swing.SwingUtilities;
import jsattrak.awareness.config.AwarenessSettings;
import jsattrak.awareness.config.AwarenessSettingsStore;
import jsattrak.awareness.config.DataSourceConfig;
import jsattrak.awareness.gnss.GnssAwarenessService;
import jsattrak.awareness.gnss.geometry.GnssGeometryService;
import jsattrak.awareness.gnss.geometry.GnssObserverPosition;
import jsattrak.awareness.gnss.ionosphere.GnssIonosphereService;
import jsattrak.awareness.gnss.ionosphere.IonosphereBand;
import jsattrak.awareness.gnss.ionosphere.IonosphereDatasetChoice;
import jsattrak.awareness.gnss.ionosphere.IonosphereMapMetric;
import jsattrak.awareness.gnss.ionosphere.IonosphereProvenance;
import jsattrak.awareness.gnss.ionosphere.analysis.ObserverIonosphereAnalysis;
import jsattrak.awareness.gnss.ionosphere.net.IonosphereDataClient;
import jsattrak.awareness.gnss.ionosphere.net.IonosphereDiskCache;
import jsattrak.awareness.gnss.net.GnssStationCatalogClient;
import jsattrak.awareness.gnss.stations.GnssStationService;
import jsattrak.gui.JSatTrak;
import jsattrak.gui.JThreeDViewPropPanel;
import jsattrak.utilities.J3DEarthComponent;
import name.gano.worldwind.geom.ECIRadialGrid;
import name.gano.worldwind.view.AutoClipBasicOrbitView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IonosphereHeatmapLayerTest {

    static {
        System.setProperty("java.awt.headless", "true");
        WorldWind.setOfflineMode(true);
    }

    private static final long FIXED_NOW = Instant.parse("2026-12-06T12:00:00Z").toEpochMilli();

    @Test
    void rendersSurfaceImageProvenanceBadgeAndIppsRespectingMasterAndPerWindowGates(@TempDir java.nio.file.Path tmpDir) {
        JSatTrak.initOrekitData();
        ServiceHarness harness = createHarness(tmpDir);
        try {
            GnssIonosphereService iono = harness.iono();
            harness.geometry().setObserver(new GnssObserverPosition("Madrid", 40.4168, -3.7038, 650.0));
            iono.setSelectedDatasetChoice(IonosphereDatasetChoice.TRAINING_G4_STORM);

            IonosphereHeatmapLayer layer = new IonosphereHeatmapLayer(iono);
            assertEquals(IonosphereHeatmapLayer.LAYER_NAME, layer.getName());
            assertTrue(layer.isEnabled(), "Per-window toggle must default to true");
            assertFalse(iono.isMapOverlayEnabled(), "Master gate must default to false");

            // 1. Master gate OFF -> 0 renderables
            layer.rebuildRenderables();
            assertEquals(0, layer.getNumRenderables());
            assertNull(layer.getProvenanceAnnotation());

            // 2. Master gate ON with TRAINING_G4_STORM -> FULL_SPHERE SurfaceImage + provenance ScreenAnnotation
            iono.setMapOverlayEnabled(true);
            iono.setMapMetric(IonosphereMapMetric.VTEC_TECU);
            layer.rebuildRenderables();

            List<SurfaceImage> images = collectRenderables(layer, SurfaceImage.class);
            assertEquals(1, images.size(), "Expected one global SurfaceImage");
            assertEquals(Sector.FULL_SPHERE, images.get(0).getSector());

            List<ScreenAnnotation> badges = collectRenderables(layer, ScreenAnnotation.class);
            assertEquals(1, badges.size(), "Expected bottom-left provenance ScreenAnnotation in renderables");
            ScreenAnnotation badge = badges.get(0);
            assertSame(badge, layer.getProvenanceAnnotation());
            String badgeText = badge.getText();
            assertNotNull(badgeText);
            assertTrue(badgeText.contains("TRAINING: G4 Storm"),
                    "Provenance badge must contain TRAINING: G4 Storm, got: " + badgeText);
            assertTrue(badgeText.contains(IonosphereMapMetric.VTEC_TECU.getDisplayName()),
                    "Provenance badge must contain active metric, got: " + badgeText);
            assertTrue(badgeText.contains("UTC"),
                    "Provenance badge must include UTC epoch, got: " + badgeText);

            // Verify bottom-left placement keeps left edge inside viewport
            IonosphereHeatmapLayer.positionProvenanceBottomLeft(badge, new DrawContextImpl());
            int estW = IonosphereHeatmapLayer.estimateBadgeWidth(
                    badge.getAttributes().getFont(), badge.getText(), badge.getAttributes().getInsets());
            int leftEdge = badge.getScreenPoint().x - estW / 2;
            assertTrue(leftEdge >= 8, "Expected bottom-left badge inside left edge, got " + leftEdge);

            // Metric switching updates badge and keeps SurfaceImage for TEC_ANOMALY_TECU & IGS_ROTI_MAP
            iono.setMapMetric(IonosphereMapMetric.TEC_ANOMALY_TECU);
            layer.rebuildRenderables();
            assertEquals(1, collectRenderables(layer, SurfaceImage.class).size());
            assertTrue(layer.getProvenanceAnnotation().getText().contains(
                    IonosphereMapMetric.TEC_ANOMALY_TECU.getDisplayName()));

            iono.setMapMetric(IonosphereMapMetric.IGS_ROTI_MAP);
            layer.rebuildRenderables();
            assertEquals(1, collectRenderables(layer, SurfaceImage.class).size());
            assertTrue(layer.getProvenanceAnnotation().getText().contains(
                    IonosphereMapMetric.IGS_ROTI_MAP.getDisplayName()));

            // 3. isShowIpps() == true adds IPP PointPlacemarks at shellHeightKm * 1000.0 m & Path rays
            iono.setMapMetric(IonosphereMapMetric.VTEC_TECU);
            iono.setShowIpps(true);
            layer.rebuildRenderables();

            ObserverIonosphereAnalysis analysis = iono.getActiveObserverAnalysis();
            assertNotNull(analysis);
            assertFalse(analysis.ippSamples().isEmpty(), "Training storm scenario must provide IPP samples");
            double expectedShellAltMeters = analysis.shellHeightKm() * 1000.0;

            List<PointPlacemark> ippMarkers = collectRenderables(layer, PointPlacemark.class);
            assertEquals(analysis.ippSamples().size(), ippMarkers.size(),
                    "Expected one PointPlacemark per IPP sample");
            assertTrue(ippMarkers.stream().allMatch(p -> p.getAltitudeMode() == WorldWind.ABSOLUTE));
            assertTrue(ippMarkers.stream().allMatch(
                    p -> Math.abs(p.getPosition().getElevation() - expectedShellAltMeters) < 1e-3));
            assertEquals(analysis.ippSamples().size(), collectRenderables(layer, Path.class).size(),
                    "Expected observer-to-IPP Path rays");

            // 4. Disabling per-window toggle removes all renderables cleanly
            layer.setEnabled(false);
            assertEquals(0, layer.getNumRenderables());
            assertNull(layer.getProvenanceAnnotation());

            layer.setEnabled(true);
            assertTrue(layer.getNumRenderables() > 0, "Re-enabling per-window toggle must restore renderables");
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void viewCoordinatorHoldsWeakReferencesUnregistersOnDisposeAndAllowsGcReclamation(@TempDir java.nio.file.Path tmpDir)
            throws Exception {
        JSatTrak.initOrekitData();
        ServiceHarness harness = createHarness(tmpDir);
        try {
            GnssIonosphereService iono = harness.iono();
            iono.setSelectedDatasetChoice(IonosphereDatasetChoice.TRAINING_G4_STORM);
            iono.setMapOverlayEnabled(true);

            LayerList layers = new LayerList();
            IonosphereHeatmapLayer layer = new IonosphereHeatmapLayer(null);
            layers.add(layer);

            AtomicInteger redrawCount = new AtomicInteger();
            WorldWindow stubWwd = createStubWorldWindow(layers, redrawCount);

            IonosphereHeatmapLayer.ViewCoordinator coordinator =
                    new IonosphereHeatmapLayer.ViewCoordinator(stubWwd, layer, FIXED_NOW);
            coordinator.setGnssIonosphereService(iono);

            assertTrue(coordinator.isShowIonosphereHeatmap());
            assertEquals(1, collectRenderables(layer, SurfaceImage.class).size());

            coordinator.setShowIonosphereHeatmap(false);
            assertFalse(coordinator.isShowIonosphereHeatmap());
            assertEquals(0, layer.getNumRenderables());

            coordinator.setShowIonosphereHeatmap(true);
            assertTrue(coordinator.isShowIonosphereHeatmap());
            assertEquals(1, collectRenderables(layer, SurfaceImage.class).size());

            // dispose() unregisters listener and clears renderables
            coordinator.dispose();
            assertEquals(0, layer.getNumRenderables());
            int redrawsAfterDispose = redrawCount.get();
            iono.setMapMetric(IonosphereMapMetric.VTEC_RMS_TECU);
            SwingUtilities.invokeAndWait(() -> { });
            assertEquals(redrawsAfterDispose, redrawCount.get(),
                    "Disposed coordinator must not receive service notifications");

            // WeakReference GC hygiene when closed 3D window drops references without explicit dispose()
            IonosphereHeatmapLayer layer2 = new IonosphereHeatmapLayer(null);
            IonosphereHeatmapLayer.ViewCoordinator coord2 =
                    new IonosphereHeatmapLayer.ViewCoordinator(stubWwd, layer2, FIXED_NOW);
            coord2.setGnssIonosphereService(iono);
            assertTrue(layer2.getNumRenderables() > 0);

            WeakReference<IonosphereHeatmapLayer.ViewCoordinator> coordRef = new WeakReference<>(coord2);
            WeakReference<IonosphereHeatmapLayer> layerRef = new WeakReference<>(layer2);
            coord2 = null;
            layer2 = null;

            for (int i = 0; i < 60 && (coordRef.get() != null || layerRef.get() != null); i++) {
                System.gc();
                Thread.sleep(20);
            }
            assertNull(coordRef.get(), "ViewCoordinator must be GC-eligible when window drops reference");
            assertNull(layerRef.get(), "IonosphereHeatmapLayer must not be pinned by service/coordinator");

            // Triggering service notification after GC must safely unregister dead weak listener
            iono.setMapMetric(IonosphereMapMetric.VTEC_TECU);
            SwingUtilities.invokeAndWait(() -> { });
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void threeDViewPropPanelSynchronizesIonosphereHeatmapCheckbox(@TempDir java.nio.file.Path tmpDir) {
        JSatTrak.initOrekitData();
        ServiceHarness harness = createHarness(tmpDir);
        try {
            GnssIonosphereService iono = harness.iono();
            LayerList layers = new LayerList();
            IonosphereHeatmapLayer layer = new IonosphereHeatmapLayer(null);
            layers.add(layer);
            WorldWindow stubWwd = createStubWorldWindow(layers, new AtomicInteger());

            IonosphereHeatmapLayer.ViewCoordinator coordinator =
                    new IonosphereHeatmapLayer.ViewCoordinator(stubWwd, layer, FIXED_NOW);
            coordinator.setGnssIonosphereService(iono);

            StubEarthComponent comp = new StubEarthComponent(stubWwd, layers, coordinator);
            assertTrue(comp.isShowIonosphereHeatmap(), "Default per-window toggle must be true");

            JThreeDViewPropPanel propPanel = new JThreeDViewPropPanel(null, comp, stubWwd);
            JCheckBox cb = findCheckBox(propPanel, "Ionosphere Heatmap");
            assertNotNull(cb, "JThreeDViewPropPanel must have 'Ionosphere Heatmap' checkbox");
            assertTrue(cb.isSelected());

            cb.setSelected(false);
            AbstractButton applyBtn = findButton(propPanel, "Apply");
            assertNotNull(applyBtn);
            applyBtn.doClick();
            assertFalse(comp.isShowIonosphereHeatmap(), "Apply must persist unchecked state to 3D component");

            cb.setSelected(true);
            applyBtn.doClick();
            assertTrue(comp.isShowIonosphereHeatmap(), "Apply must persist checked state to 3D component");
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void viewCoordinatorAttachRebuildsOnceAndIgsRotiBadgeUsesPolarRotiSourceWhenRotiMapNull(
            @TempDir java.nio.file.Path tmpDir) {
        JSatTrak.initOrekitData();
        ServiceHarness harness = createHarness(tmpDir);
        try {
            GnssIonosphereService svc1 = harness.iono();
            svc1.setSelectedDatasetChoice(IonosphereDatasetChoice.TRAINING_G4_STORM);
            svc1.setMapOverlayEnabled(true);

            AtomicInteger rebuildCount = new AtomicInteger();
            IonosphereHeatmapLayer layer = new IonosphereHeatmapLayer(null) {
                @Override
                public void rebuildRenderables(long simEpochMillis) {
                    rebuildCount.incrementAndGet();
                    super.rebuildRenderables(simEpochMillis);
                }
            };
            LayerList layers = new LayerList();
            layers.add(layer);
            WorldWindow stubWwd = createStubWorldWindow(layers, new AtomicInteger());

            IonosphereHeatmapLayer.ViewCoordinator coordinator =
                    new IonosphereHeatmapLayer.ViewCoordinator(stubWwd, layer, FIXED_NOW);
            // Prime hasRebuildEpoch = true on layer
            coordinator.setGnssIonosphereService(svc1);
            assertEquals(1, rebuildCount.get(), "Initial attach must rebuild exactly once");

            // Switching to a second service when hasRebuildEpoch == true must still rebuild once, not twice
            ServiceHarness harness2 = createHarness(tmpDir.resolve("second"));
            try {
                GnssIonosphereService svc2 = harness2.iono();
                svc2.setSelectedDatasetChoice(IonosphereDatasetChoice.TRAINING_QUIET_DAY);
                svc2.setMapOverlayEnabled(true);

                rebuildCount.set(0);
                coordinator.setGnssIonosphereService(svc2);
                assertEquals(1, rebuildCount.get(),
                        "Re-attaching service when layer already rebuilt must rebuild once, not twice");
            } finally {
                coordinator.dispose();
                harness2.shutdown();
            }

            // Badge formatting for IGS_ROTI_MAP when rotiMap == null must use polarRotiSourceLabel(), not mapSourceLabel()
            IonosphereProvenance prov = new IonosphereProvenance(
                    "NOAA SWPC GloTEC (Live + Anomaly)", "Exact", "30-day median (NOAA GloTEC)",
                    "NOAA Kp", "CODE DCB", "None", "None", "None", false, false);
            String badge = IonosphereHeatmapLayer.formatProvenanceBadgeText(
                    svc1, prov, null, null, IonosphereMapMetric.IGS_ROTI_MAP, IonosphereBand.L1_E1, FIXED_NOW);
            assertFalse(badge.contains("NOAA SWPC GloTEC"),
                    "IGS_ROTI_MAP badge with null rotiMap must not attribute to TEC mapSourceLabel: " + badge);
            assertTrue(badge.contains("None"),
                    "IGS_ROTI_MAP badge with null rotiMap must show polarRotiSourceLabel ('None'): " + badge);
        } finally {
            harness.shutdown();
        }
    }

    private static WorldWindow createStubWorldWindow(LayerList layers, AtomicInteger redrawCount) {
        AutoClipBasicOrbitView orbitView = new AutoClipBasicOrbitView();
        orbitView.setGlobe(new Earth());
        Model model = (Model) Proxy.newProxyInstance(
                Model.class.getClassLoader(),
                new Class<?>[]{Model.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getLayers" -> layers;
                    case "getGlobe" -> orbitView.getGlobe();
                    default -> null;
                });
        return (WorldWindow) Proxy.newProxyInstance(
                WorldWindow.class.getClassLoader(),
                new Class<?>[]{WorldWindow.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getView" -> orbitView;
                    case "getModel" -> model;
                    case "redraw" -> {
                        redrawCount.incrementAndGet();
                        yield null;
                    }
                    default -> null;
                });
    }

    private static <T extends Renderable> List<T> collectRenderables(IonosphereHeatmapLayer layer, Class<T> type) {
        List<T> out = new ArrayList<>();
        for (Renderable r : layer.getRenderables()) {
            if (type.isInstance(r)) {
                out.add(type.cast(r));
            }
        }
        return out;
    }

    private static JCheckBox findCheckBox(Container root, String text) {
        for (Component comp : root.getComponents()) {
            if (comp instanceof JCheckBox cb && text.equals(cb.getText())) {
                return cb;
            }
            if (comp instanceof Container child) {
                JCheckBox found = findCheckBox(child, text);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static AbstractButton findButton(Container root, String text) {
        for (Component comp : root.getComponents()) {
            if (comp instanceof AbstractButton btn && text.equals(btn.getText())) {
                return btn;
            }
            if (comp instanceof Container child) {
                AbstractButton found = findButton(child, text);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private record ServiceHarness(
            GnssAwarenessService awareness,
            GnssGeometryService geometry,
            GnssStationService stations,
            GnssIonosphereService iono) {
        void shutdown() {
            iono.shutdown();
            stations.shutdown();
            geometry.shutdown();
            awareness.shutdown();
        }
    }

    private static ServiceHarness createHarness(java.nio.file.Path tmpDir) {
        try {
            AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness-settings.json"));
            AwarenessSettings settings = AwarenessSettings.createDefaults();
            settings.setAutoFetchOnStartup(false);
            settings.setGnssFeedEnabled(true);
            store.save(settings);

            GnssAwarenessService awareness = GnssAwarenessService.createForTest(
                    tmpDir, List.of(), List.of(), Map.of(), Map.of(), List.of(), FIXED_NOW);
            awareness.syncSettingsSilently(settings);
            GnssGeometryService geometry = new GnssGeometryService(awareness, store);
            GnssStationService stations = new GnssStationService(
                    awareness, geometry, store,
                    tmpDir.resolve("stations-cache.json"),
                    new GnssStationCatalogClient(),
                    List.of(),
                    Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC));
            IonosphereDiskCache diskCache = new IonosphereDiskCache(tmpDir.resolve("iono-cache"));
            IonosphereDataClient client = new IonosphereDataClient(
                    java.net.http.HttpClient.newHttpClient(),
                    java.time.Duration.ofSeconds(2),
                    diskCache,
                    host -> false) {
                @Override
                public LiveSyncResult fetchAllEnabled(List<DataSourceConfig> sources, long nowMillis) {
                    return new LiveSyncResult(null, null, null, null, null, List.of(), false);
                }
            };
            GnssIonosphereService iono = new GnssIonosphereService(geometry, stations, store, client, diskCache);
            return new ServiceHarness(awareness, geometry, stations, iono);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static final class StubEarthComponent implements J3DEarthComponent {
        private final WorldWindow wwd;
        private final LayerList layers;
        private final IonosphereHeatmapLayer.ViewCoordinator coordinator;
        private final ECIRadialGrid radialGrid = new ECIRadialGrid();

        StubEarthComponent(WorldWindow wwd, LayerList layers, IonosphereHeatmapLayer.ViewCoordinator coordinator) {
            this.wwd = wwd;
            this.layers = layers;
            this.coordinator = coordinator;
        }

        @Override public void setGnssIonosphereService(GnssIonosphereService service) {
            coordinator.setGnssIonosphereService(service);
        }
        @Override public boolean isShowIonosphereHeatmap() {
            return coordinator.isShowIonosphereHeatmap();
        }
        @Override public void setShowIonosphereHeatmap(boolean enabled) {
            coordinator.setShowIonosphereHeatmap(enabled);
        }
        @Override public void refreshIonosphereHeatmap() {
            coordinator.refreshIonosphereHeatmap();
        }
        @Override public void dispose() { coordinator.dispose(); }

        @Override public boolean getTerrainProfileEnabled() { return false; }
        @Override public String getTerrainProfileSat() { return ""; }
        @Override public double getTerrainProfileLongSpan() { return 10.0; }
        @Override public void setTerrainProfileSat(String terrainProfileSat) {}
        @Override public void setTerrainProfileLongSpan(double terrainProfileLongSpan) {}
        @Override public void setTerrainProfileEnabled(boolean enabled) {}
        @Override public boolean isViewModeECI() { return true; }
        @Override public void setViewModeECI(boolean viewModeECI) {}
        @Override public JSatTrak getApp() { return null; }
        @Override public WorldWindow getWwd() { return wwd; }
        @Override public String getDialogTitle() { return "3D Test"; }
        @Override public int getWwdWidth() { return 600; }
        @Override public int getWwdHeight() { return 400; }
        @Override public Point getWwdLocationOnScreen() { return new Point(0, 0); }
        @Override public LayerList getLayerList() { return layers; }
        @Override public void setOrbitFarClipDistance(double clipDist) {}
        @Override public void setOrbitNearClipDistance(double clipDist) {}
        @Override public double getOrbitFarClipDistance() { return -1; }
        @Override public double getOrbitNearClipDistance() { return -1; }
        @Override public boolean isModelViewMode() { return false; }
        @Override public void setModelViewMode(boolean modelViewMode) {}
        @Override public String getModelViewString() { return ""; }
        @Override public void setModelViewString(String modelViewString) {}
        @Override public double getModelViewNearClip() { return 10000; }
        @Override public void setModelViewNearClip(double modelViewNearClip) {}
        @Override public double getModelViewFarClip() { return 5e7; }
        @Override public void setModelViewFarClip(double modelViewFarClip) {}
        @Override public void resetWWJdisplay() {}
        @Override public boolean isSmoothViewChanges() { return true; }
        @Override public void setSmoothViewChanges(boolean smoothViewChanges) {}
        @Override public void setSunShadingOn(boolean useSunShading) {}
        @Override public boolean isSunShadingOn() { return false; }
        @Override public void setAmbientLightLevel(int level) {}
        @Override public int getAmbientLightLevel() { return 50; }
        @Override public boolean isLensFlareEnabled() { return false; }
        @Override public void setLensFlare(boolean enabled) {}
        @Override public name.gano.worldwind.layers.Earth.EcefTimeDepRenderableLayer getEcefTimeDepRenderableLayer() { return null; }
        @Override public ECIRadialGrid getEciRadialGrid() { return radialGrid; }
        @Override public boolean isGsToSatViewMode() { return false; }
        @Override public void setGsToSatViewMode(boolean gsToSatViewMode) {}
        @Override public String getGsToSatGroundStation() { return ""; }
        @Override public void setGsToSatGroundStation(String gsName) {}
        @Override public String getGsToSatSatellite() { return ""; }
        @Override public void setGsToSatSatellite(String satName) {}
        @Override public boolean isGsToSatClampToHorizon() { return true; }
        @Override public void setGsToSatClampToHorizon(boolean clampToHorizon) {}
        @Override public boolean isGsToSatShowHud() { return true; }
        @Override public void setGsToSatShowHud(boolean showHud) {}
        @Override public void setAwarenessService(jsattrak.awareness.LiveAwarenessService service) {}
        @Override public void centerOnLatLon(double latDeg, double lonDeg) {}
        @Override public boolean isShowUpcomingLaunches() { return false; }
        @Override public void setShowUpcomingLaunches(boolean enabled) {}
        @Override public void refreshLaunchOverlay(long simEpochMillis) {}
    }
}
