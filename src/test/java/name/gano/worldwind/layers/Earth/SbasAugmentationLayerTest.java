package name.gano.worldwind.layers.Earth;

import static org.junit.jupiter.api.Assertions.*;

import gov.nasa.worldwind.Model;
import gov.nasa.worldwind.WorldWind;
import gov.nasa.worldwind.WorldWindow;
import gov.nasa.worldwind.geom.LatLon;
import gov.nasa.worldwind.geom.Sector;
import gov.nasa.worldwind.globes.Earth;
import gov.nasa.worldwind.layers.LayerList;
import gov.nasa.worldwind.render.DrawContextImpl;
import gov.nasa.worldwind.render.PointPlacemark;
import gov.nasa.worldwind.render.Renderable;
import gov.nasa.worldwind.render.ScreenAnnotation;
import gov.nasa.worldwind.render.SurfaceImage;
import gov.nasa.worldwind.render.SurfacePolygon;
import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.lang.ref.WeakReference;
import java.lang.reflect.Proxy;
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
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.AbstractButton;
import javax.swing.JCheckBox;
import javax.swing.SwingUtilities;
import jsattrak.awareness.config.AwarenessSettings;
import jsattrak.awareness.config.AwarenessSettingsStore;
import jsattrak.awareness.config.DataSourceConfig;
import jsattrak.awareness.gnss.GnssAwarenessService;
import jsattrak.awareness.gnss.GnssCatalogEntry;
import jsattrak.awareness.gnss.GnssConstellation;
import jsattrak.awareness.gnss.GnssOrbitClass;
import jsattrak.awareness.gnss.geometry.GnssGeometryService;
import jsattrak.awareness.gnss.ionosphere.GnssIonosphereService;
import jsattrak.awareness.gnss.ionosphere.IonosphereDatasetChoice;
import jsattrak.awareness.gnss.ionosphere.net.IonosphereDataClient;
import jsattrak.awareness.gnss.ionosphere.net.IonosphereDiskCache;
import jsattrak.awareness.gnss.net.GnssStationCatalogClient;
import jsattrak.awareness.gnss.sbas.GnssSbasService;
import jsattrak.awareness.gnss.sbas.SbasGeoSatellite;
import jsattrak.awareness.gnss.sbas.SbasListener;
import jsattrak.awareness.gnss.sbas.SbasSystem;
import jsattrak.awareness.gnss.sbas.io.SbasTrainingScenarios;
import jsattrak.awareness.gnss.sbas.net.SbasDataClient;
import jsattrak.awareness.gnss.sbas.net.SbasDiskCache;
import jsattrak.awareness.gnss.stations.GnssStationService;
import jsattrak.awareness.tle.PayloadTleMatcher;
import jsattrak.gui.JSatTrak;
import jsattrak.gui.JThreeDViewPropPanel;
import jsattrak.utilities.J3DEarthComponent;
import jsattrak.utilities.TLE;
import name.gano.worldwind.geom.ECIRadialGrid;
import name.gano.worldwind.view.AutoClipBasicOrbitView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SbasAugmentationLayerTest {

    static {
        System.setProperty("java.awt.headless", "true");
        WorldWind.setOfflineMode(true);
    }

    private static final long FIXED_NOW = Instant.parse("2026-12-07T12:00:00Z").toEpochMilli();
    private static final Path BUNDLED_SBAS_TLES = Path.of("data", "tle", "sbas.txt");

    @Test
    void rendersContoursGeoPlacemarksProvenanceBadgeAndRespectsGates(@TempDir Path tmpDir) throws Exception {
        JSatTrak.initOrekitData();
        SbasHarness harness = createHarness(tmpDir);
        try {
            GnssSbasService sbas = harness.sbas();
            sbas.setSelectedSystem(SbasSystem.EGNOS);
            sbas.setShowCoverageFootprints(true);
            sbas.setShowRimsStations(true);
            sbas.computeTimelineAndGridBlockingForTest();

            SbasAugmentationLayer layer = new SbasAugmentationLayer(sbas);
            assertEquals(SbasAugmentationLayer.LAYER_NAME, layer.getName());
            assertTrue(layer.isEnabled(), "Per-window toggle must default to true");
            assertFalse(sbas.isMapOverlayEnabled(), "Master gate must default to false");

            // 1. Master gate OFF -> 0 renderables
            layer.rebuildRenderables();
            assertEquals(0, layer.getNumRenderables());
            assertNull(layer.getProvenanceAnnotation());

            // 2. Master gate ON -> SurfacePolygon contours, SurfaceImage, GEO + nadir + RIMS PointPlacemarks, ScreenAnnotation
            sbas.setMapOverlayEnabled(true);
            layer.rebuildRenderables();

            List<SurfacePolygon> polygons = collectRenderables(layer, SurfacePolygon.class);
            assertEquals(sbas.getCoverageRegions().size(), polygons.size(),
                    "Expected one SurfacePolygon per active SBAS coverage region");

            List<SurfaceImage> images = collectRenderables(layer, SurfaceImage.class);
            assertEquals(1, images.size(), "Expected global availability SurfaceImage when grid is computed");
            assertEquals(Sector.FULL_SPHERE, images.get(0).getSector());

            List<PointPlacemark> placemarks = collectRenderables(layer, PointPlacemark.class);
            List<SbasGeoSatellite> geos = sbas.getGeoSatellites(SbasSystem.EGNOS);
            long geoAltitudeMarkers = placemarks.stream()
                    .filter(p -> p.getAltitudeMode() == WorldWind.ABSOLUTE
                            && p.getPosition().getElevation() > 10_000_000.0)
                    .count();
            assertEquals(geos.size(), geoAltitudeMarkers,
                    "Expected one high-altitude GEO PointPlacemark per SBAS GEO");

            long groundMarkers = placemarks.stream()
                    .filter(p -> p.getAltitudeMode() == WorldWind.CLAMP_TO_GROUND)
                    .count();
            assertEquals(geos.size() + sbas.getRimsStations().size(), groundMarkers,
                    "Expected nadir ground marker per GEO plus RIMS stations");

            List<ScreenAnnotation> badges = collectRenderables(layer, ScreenAnnotation.class);
            assertEquals(1, badges.size(), "Expected bottom-left provenance ScreenAnnotation");
            ScreenAnnotation badge = badges.get(0);
            assertSame(badge, layer.getProvenanceAnnotation());
            assertTrue(badge.getText().contains("EGNOS"),
                    "Provenance badge must display active system EGNOS, got: " + badge.getText());
            assertTrue(badge.getText().contains("Nominal SDD"),
                    "Provenance badge must display provenance engine/source label, got: " + badge.getText());

            // Training scenario must show TRAINING badge and active system
            sbas.activateTrainingScenario(SbasTrainingScenarios.ScenarioId.WAAS_NOMINAL_NORTH_AMERICA);
            layer.rebuildRenderables();
            ScreenAnnotation trainingBadge = layer.getProvenanceAnnotation();
            assertNotNull(trainingBadge);
            assertTrue(trainingBadge.getText().contains("WAAS"),
                    "Training badge must show active system WAAS, got: " + trainingBadge.getText());
            assertTrue(trainingBadge.getText().contains("TRAINING"),
                    "Training badge must display TRAINING indicator, got: " + trainingBadge.getText());

            // SDCM antimeridian polygon vertices must stay normalized in [-180, 180] for WorldWind dateline clipping
            sbas.clearTrainingScenario();
            sbas.setSelectedSystem(SbasSystem.SDCM);
            layer.rebuildRenderables();
            List<SurfacePolygon> sdcmPolygons = collectRenderables(layer, SurfacePolygon.class);
            assertFalse(sdcmPolygons.isEmpty());
            for (SurfacePolygon poly : sdcmPolygons) {
                for (LatLon ll : poly.getLocations()) {
                    assertTrue(ll.getLongitude().degrees >= -180.0 && ll.getLongitude().degrees <= 180.0,
                            "Vertex longitude must remain in [-180, 180] for WorldWind dateline clipping: "
                                    + ll.getLongitude().degrees);
                }
            }

            // 3. Disabling per-window toggle removes all renderables cleanly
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
    void bottomLeftProvenanceBadgeStacksAboveConstellationAndIonosphereInsideViewport(@TempDir Path tmpDir)
            throws Exception {
        JSatTrak.initOrekitData();
        SbasHarness harness = createHarness(tmpDir);
        try {
            GnssSbasService sbas = harness.sbas();
            sbas.setMapOverlayEnabled(true);
            SbasAugmentationLayer sbasLayer = new SbasAugmentationLayer(sbas);
            sbasLayer.rebuildRenderables();

            GnssIonosphereService iono = harness.iono();
            iono.setSelectedDatasetChoice(IonosphereDatasetChoice.TRAINING_G4_STORM);
            iono.setMapOverlayEnabled(true);
            IonosphereHeatmapLayer ionoLayer = new IonosphereHeatmapLayer(iono);
            ionoLayer.rebuildRenderables();

            GnssConstellationLayer constLayer = new GnssConstellationLayer(harness.awareness());
            harness.awareness().setMapOverlayEnabled(true);
            constLayer.rebuildRenderables(FIXED_NOW);

            LayerList layers = new LayerList();
            layers.add(constLayer);
            layers.add(ionoLayer);
            layers.add(sbasLayer);

            DrawContextImpl dc = createDrawContextWithLayers(layers);
            ScreenAnnotation badge = sbasLayer.getProvenanceAnnotation();
            assertNotNull(badge);

            SbasAugmentationLayer.positionProvenanceBottomLeft(badge, dc);
            int ySolo;
            LayerList soloLayers = new LayerList();
            soloLayers.add(sbasLayer);
            ScreenAnnotation soloCopy = sbasLayer.getProvenanceAnnotation();
            SbasAugmentationLayer.positionProvenanceBottomLeft(soloCopy, createDrawContextWithLayers(soloLayers));
            ySolo = soloCopy.getScreenPoint().y;

            SbasAugmentationLayer.positionProvenanceBottomLeft(badge, dc);
            int yStacked = badge.getScreenPoint().y;
            assertTrue(yStacked > ySolo + 70,
                    "SBAS badge must stack cleanly above both Constellation and Ionosphere badges (solo="
                            + ySolo + ", stacked=" + yStacked + ")");

            int estW = SbasAugmentationLayer.estimateBadgeWidth(
                    badge.getAttributes().getFont(), badge.getText(), badge.getAttributes().getInsets());
            int leftEdge = badge.getScreenPoint().x - estW / 2;
            assertTrue(leftEdge >= 8, "Expected bottom-left badge inside left margin, got " + leftEdge);
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void viewCoordinatorHoldsWeakReferencesUnregistersOnDisposeAndAllowsGcReclamation(@TempDir Path tmpDir)
            throws Exception {
        JSatTrak.initOrekitData();
        SbasHarness harness = createHarness(tmpDir);
        try {
            GnssSbasService sbas = harness.sbas();
            sbas.setSelectedSystem(SbasSystem.EGNOS);
            sbas.setMapOverlayEnabled(true);

            LayerList layers = new LayerList();
            SbasAugmentationLayer layer = new SbasAugmentationLayer(null);
            layers.add(layer);

            AtomicInteger redrawCount = new AtomicInteger();
            WorldWindow stubWwd = createStubWorldWindow(layers, redrawCount);

            SbasAugmentationLayer.ViewCoordinator coordinator =
                    new SbasAugmentationLayer.ViewCoordinator(stubWwd, layer, FIXED_NOW);
            coordinator.setGnssSbasService(sbas);

            assertTrue(coordinator.isShowSbasAugmentation());
            assertFalse(collectRenderables(layer, SurfacePolygon.class).isEmpty());

            coordinator.setShowSbasAugmentation(false);
            assertFalse(coordinator.isShowSbasAugmentation());
            assertEquals(0, layer.getNumRenderables());

            coordinator.setShowSbasAugmentation(true);
            assertTrue(coordinator.isShowSbasAugmentation());
            assertFalse(collectRenderables(layer, SurfacePolygon.class).isEmpty());

            // dispose() unregisters listener and clears renderables
            coordinator.dispose();
            assertEquals(0, layer.getNumRenderables());
            int redrawsAfterDispose = redrawCount.get();
            sbas.setSelectedSystem(SbasSystem.WAAS);
            SwingUtilities.invokeAndWait(() -> { });
            assertEquals(redrawsAfterDispose, redrawCount.get(),
                    "Disposed coordinator must not receive service notifications");

            // WeakReference GC hygiene when closed 3D window drops references without explicit dispose()
            SbasAugmentationLayer layer2 = new SbasAugmentationLayer(null);
            SbasAugmentationLayer.ViewCoordinator coord2 =
                    new SbasAugmentationLayer.ViewCoordinator(stubWwd, layer2, FIXED_NOW);
            coord2.setGnssSbasService(sbas);
            assertTrue(layer2.getNumRenderables() > 0);
            int listenersWithCoord2 = harness.sbas().getTrackedListenerCount();

            WeakReference<SbasAugmentationLayer.ViewCoordinator> coordRef = new WeakReference<>(coord2);
            WeakReference<SbasAugmentationLayer> layerRef = new WeakReference<>(layer2);
            coord2 = null;
            layer2 = null;

            for (int i = 0; i < 60 && (coordRef.get() != null || layerRef.get() != null); i++) {
                System.gc();
                Thread.sleep(20);
            }
            assertNull(coordRef.get(), "ViewCoordinator must be GC-eligible when window drops reference");
            assertNull(layerRef.get(), "SbasAugmentationLayer must not be pinned by service/coordinator");

            // Triggering service notification after GC must safely unregister dead weak listener
            sbas.setSelectedSystem(SbasSystem.MSAS);
            SwingUtilities.invokeAndWait(() -> { });
            assertTrue(harness.sbas().getTrackedListenerCount() < listenersWithCoord2,
                    "Dead weak listener must unregister on next service notification");
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void threeDViewPropPanelSynchronizesSbasAugmentationCheckbox(@TempDir Path tmpDir) throws Exception {
        JSatTrak.initOrekitData();
        SbasHarness harness = createHarness(tmpDir);
        try {
            GnssSbasService sbas = harness.sbas();
            LayerList layers = new LayerList();
            SbasAugmentationLayer layer = new SbasAugmentationLayer(null);
            layers.add(layer);
            WorldWindow stubWwd = createStubWorldWindow(layers, new AtomicInteger());

            SbasAugmentationLayer.ViewCoordinator coordinator =
                    new SbasAugmentationLayer.ViewCoordinator(stubWwd, layer, FIXED_NOW);
            coordinator.setGnssSbasService(sbas);

            StubEarthComponent comp = new StubEarthComponent(stubWwd, layers, coordinator);
            assertTrue(comp.isShowSbasAugmentation(), "Default per-window toggle must be true");

            JThreeDViewPropPanel propPanel = new JThreeDViewPropPanel(null, comp, stubWwd);
            JCheckBox cb = findCheckBox(propPanel, "SBAS Augmentation");
            assertNotNull(cb, "JThreeDViewPropPanel must have 'SBAS Augmentation' checkbox");
            assertTrue(cb.isSelected());

            cb.setSelected(false);
            AbstractButton applyBtn = findButton(propPanel, "Apply");
            assertNotNull(applyBtn);
            applyBtn.doClick();
            assertFalse(comp.isShowSbasAugmentation(), "Apply must persist unchecked state to 3D component");

            cb.setSelected(true);
            applyBtn.doClick();
            assertTrue(comp.isShowSbasAugmentation(), "Apply must persist checked state to 3D component");

            // Enabling showSbasAugmentation on ViewCoordinator must trigger exactly one rebuildRenderables pass
            AtomicInteger rebuildCount = new AtomicInteger();
            SbasAugmentationLayer countedLayer = new SbasAugmentationLayer(null) {
                @Override
                public void rebuildRenderables(long simEpochMillis) {
                    rebuildCount.incrementAndGet();
                    super.rebuildRenderables(simEpochMillis);
                }
            };
            SbasAugmentationLayer.ViewCoordinator countedCoord =
                    new SbasAugmentationLayer.ViewCoordinator(stubWwd, countedLayer, FIXED_NOW);
            countedCoord.setGnssSbasService(sbas);
            countedCoord.setShowSbasAugmentation(false);
            rebuildCount.set(0);
            countedCoord.setShowSbasAugmentation(true);
            assertEquals(1, rebuildCount.get(),
                    "setShowSbasAugmentation(true) must rebuild renderables once, not twice");
            countedCoord.dispose();
        } finally {
            harness.shutdown();
        }
    }

    private static DrawContextImpl createDrawContextWithLayers(LayerList layers) {
        DrawContextImpl dc = new DrawContextImpl();
        Model model = (Model) Proxy.newProxyInstance(
                Model.class.getClassLoader(),
                new Class<?>[]{Model.class},
                (p, m, a) -> "getLayers".equals(m.getName()) ? layers : null);
        dc.setModel(model);
        return dc;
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

    private static <T extends Renderable> List<T> collectRenderables(SbasAugmentationLayer layer, Class<T> type) {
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

    private static final class TrackingSbasService extends GnssSbasService {
        private final java.util.Set<SbasListener> trackedListeners =
                java.util.Collections.synchronizedSet(new java.util.HashSet<>());

        TrackingSbasService(
                GnssAwarenessService awarenessService,
                GnssGeometryService geometryService,
                GnssIonosphereService ionosphereService,
                AwarenessSettingsStore settingsStore,
                SbasDataClient dataClient,
                SbasDiskCache diskCache,
                Clock clock,
                Path sbasTleFallbackPath) {
            super(awarenessService, geometryService, ionosphereService, settingsStore,
                    dataClient, diskCache, clock, sbasTleFallbackPath);
        }

        @Override
        public void addListener(SbasListener listener) {
            super.addListener(listener);
            if (listener != null) {
                trackedListeners.add(listener);
            }
        }

        @Override
        public void removeListener(SbasListener listener) {
            super.removeListener(listener);
            if (listener != null) {
                trackedListeners.remove(listener);
            }
        }

        int getTrackedListenerCount() {
            return trackedListeners.size();
        }
    }

    private record SbasHarness(
            GnssAwarenessService awareness,
            GnssGeometryService geometry,
            GnssStationService stations,
            GnssIonosphereService iono,
            TrackingSbasService sbas) {
        void shutdown() {
            sbas.shutdown();
            iono.shutdown();
            stations.shutdown();
            geometry.shutdown();
            awareness.shutdown();
        }
    }

    private static SbasHarness createHarness(Path tmpDir) throws Exception {
        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness-settings.json"));
        AwarenessSettings settings = AwarenessSettings.createDefaults();
        settings.setAutoFetchOnStartup(false);
        settings.setGnssFeedEnabled(true);
        settings.setGnssObserverLatDeg(40.42);
        settings.setGnssObserverLonDeg(-3.70);
        settings.setGnssObserverAltMeters(650.0);
        store.save(settings);

        List<TLE> gpsTles = PayloadTleMatcher.parseThreeLineTles(
                Files.readString(Path.of("data", "tle", "gps-ops.txt"), StandardCharsets.UTF_8));
        List<GnssCatalogEntry> gpsCatalog = new ArrayList<>();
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
            gpsCatalog.add(new GnssCatalogEntry(
                    prnId, GnssConstellation.GPS, prn, name, norad, "", prnId, GnssOrbitClass.MEO, "", "", ""));
        }

        GnssAwarenessService awareness = GnssAwarenessService.createForTest(
                tmpDir, gpsCatalog, gpsTles, Map.of(), Map.of(), List.of(), FIXED_NOW);
        awareness.syncSettingsSilently(settings);
        GnssGeometryService geometry = new GnssGeometryService(awareness, store);
        GnssStationService stations = new GnssStationService(
                awareness, geometry, store,
                tmpDir.resolve("stations-cache.json"),
                new GnssStationCatalogClient(),
                List.of(),
                Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC));
        IonosphereDiskCache ionoCache = new IonosphereDiskCache(tmpDir.resolve("iono-cache"));
        IonosphereDataClient ionoClient = new IonosphereDataClient(
                java.net.http.HttpClient.newHttpClient(),
                java.time.Duration.ofSeconds(2),
                ionoCache,
                host -> false) {
            @Override
            public LiveSyncResult fetchAllEnabled(List<DataSourceConfig> sources, long nowMillis) {
                return new LiveSyncResult(null, null, null, null, null, List.of(), false);
            }
        };
        GnssIonosphereService iono = new GnssIonosphereService(geometry, stations, store, ionoClient, ionoCache);

        SbasDiskCache sbasCache = new SbasDiskCache(tmpDir.resolve("sbas-cache"));
        SbasDataClient sbasClient = new SbasDataClient(
                java.net.http.HttpClient.newHttpClient(),
                java.time.Duration.ofSeconds(2),
                sbasCache) {
            @Override
            public SbasSyncResult fetchAllEnabled(List<DataSourceConfig> sources, long nowMillis) {
                return new SbasSyncResult(Map.of(), Map.of(), List.of(), List.of(), "", "", List.of(), false);
            }
        };
        TrackingSbasService sbas = new TrackingSbasService(
                awareness,
                geometry,
                iono,
                store,
                sbasClient,
                sbasCache,
                Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneOffset.UTC),
                BUNDLED_SBAS_TLES);
        return new SbasHarness(awareness, geometry, stations, iono, sbas);
    }

    private static final class StubEarthComponent implements J3DEarthComponent {
        private final WorldWindow wwd;
        private final LayerList layers;
        private final SbasAugmentationLayer.ViewCoordinator coordinator;
        private final ECIRadialGrid radialGrid = new ECIRadialGrid();

        StubEarthComponent(WorldWindow wwd, LayerList layers, SbasAugmentationLayer.ViewCoordinator coordinator) {
            this.wwd = wwd;
            this.layers = layers;
            this.coordinator = coordinator;
        }

        @Override public void setGnssSbasService(GnssSbasService service) {
            coordinator.setGnssSbasService(service);
        }
        @Override public boolean isShowSbasAugmentation() {
            return coordinator.isShowSbasAugmentation();
        }
        @Override public void setShowSbasAugmentation(boolean enabled) {
            coordinator.setShowSbasAugmentation(enabled);
        }
        @Override public void refreshSbasAugmentation() {
            coordinator.refreshSbasAugmentation();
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
