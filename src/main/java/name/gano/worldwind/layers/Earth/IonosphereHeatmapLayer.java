package name.gano.worldwind.layers.Earth;

import gov.nasa.worldwind.WorldWind;
import gov.nasa.worldwind.WorldWindow;
import gov.nasa.worldwind.avlist.AVKey;
import gov.nasa.worldwind.geom.Position;
import gov.nasa.worldwind.geom.Sector;
import gov.nasa.worldwind.layers.Layer;
import gov.nasa.worldwind.layers.RenderableLayer;
import gov.nasa.worldwind.render.AnnotationAttributes;
import gov.nasa.worldwind.render.BasicShapeAttributes;
import gov.nasa.worldwind.render.DrawContext;
import gov.nasa.worldwind.render.Material;
import gov.nasa.worldwind.render.Offset;
import gov.nasa.worldwind.render.Path;
import gov.nasa.worldwind.render.PointPlacemark;
import gov.nasa.worldwind.render.PointPlacemarkAttributes;
import gov.nasa.worldwind.render.Renderable;
import gov.nasa.worldwind.render.ScreenAnnotation;
import gov.nasa.worldwind.render.ShapeAttributes;
import gov.nasa.worldwind.render.SurfaceImage;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.image.BufferedImage;
import java.lang.ref.WeakReference;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import jsattrak.awareness.gnss.geometry.GnssObserverPosition;
import jsattrak.awareness.gnss.ionosphere.GnssIonosphereService;
import jsattrak.awareness.gnss.ionosphere.IgsRotiMap;
import jsattrak.awareness.gnss.ionosphere.IonosphereBand;
import jsattrak.awareness.gnss.ionosphere.IonosphereListener;
import jsattrak.awareness.gnss.ionosphere.IonosphereMapMetric;
import jsattrak.awareness.gnss.ionosphere.IonosphereProvenance;
import jsattrak.awareness.gnss.ionosphere.SampledIonosphereGrid;
import jsattrak.awareness.gnss.ionosphere.analysis.ObserverIonosphereAnalysis;
import jsattrak.awareness.gnss.ionosphere.analysis.SatelliteIppSample;
import jsattrak.awareness.gnss.map.IonosphereHeatmap2DRenderer;

/**
 * WorldWind {@link RenderableLayer} rendering the global GNSS ionospheric heatmap
 * ({@link SurfaceImage} over {@link Sector#FULL_SPHERE}), optional 3D Ionospheric Pierce Point
 * (IPP) {@link PointPlacemark}s at shell altitude and observer-to-IPP {@link Path} rays, plus an
 * always-visible bottom-left {@link ScreenAnnotation} provenance badge.
 */
public class IonosphereHeatmapLayer extends RenderableLayer {

    public static final String LAYER_NAME = "Ionosphere Heatmap";

    private static final double DEFAULT_SHELL_HEIGHT_KM = 450.0;
    private static final int BADGE_MARGIN_X = 12;
    private static final int BADGE_MARGIN_Y = 12;
    private static final int CONSTELLATION_LEGEND_STACK_OFFSET_Y = 48;

    private static final Color IPP_FALLBACK_COLOR = new Color(0x00, 0xE5, 0xFF, 245);
    private static final Color IPP_OUTLINE = new Color(10, 14, 20, 235);
    private static final Color BADGE_BG = new Color(18, 22, 28, 208);
    private static final Color BADGE_BORDER_TRAINING = new Color(217, 119, 6, 225);
    private static final Color BADGE_BORDER_CACHED = new Color(59, 130, 246, 225);
    private static final Color BADGE_BORDER_DEFAULT = new Color(255, 255, 255, 80);
    private static final Font BADGE_FONT = new Font("SansSerif", Font.PLAIN, 10);

    private static final DateTimeFormatter UTC_EPOCH_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);

    private static final Map<Integer, PointPlacemarkAttributes> IPP_ATTR_CACHE = new ConcurrentHashMap<>();
    private static final ShapeAttributes RAY_ATTRIBUTES = createRayAttributes();

    private final Object renderLock = new Object();
    private volatile GnssIonosphereService ionosphereService;
    private long lastSimEpochMillis;
    private boolean hasRebuildEpoch;
    private ScreenAnnotation provenanceAnnotation;

    public IonosphereHeatmapLayer(GnssIonosphereService service) {
        super();
        setName(LAYER_NAME);
        setEnabled(true); // per-window toggle defaults ON; master gate controls visibility
        setPickEnabled(false);
        this.ionosphereService = service;
    }

    public GnssIonosphereService getIonosphereService() {
        return ionosphereService;
    }

    public void setIonosphereService(GnssIonosphereService service) {
        setIonosphereServiceInternal(service, true);
    }

    private void setIonosphereServiceInternal(GnssIonosphereService service, boolean rebuildIfPrimed) {
        this.ionosphereService = service;
        long epoch;
        boolean shouldRebuild;
        synchronized (renderLock) {
            if (service == null) {
                provenanceAnnotation = null;
                removeAllRenderables();
                return;
            }
            shouldRebuild = rebuildIfPrimed && this.hasRebuildEpoch;
            epoch = this.lastSimEpochMillis;
        }
        if (shouldRebuild) {
            rebuildRenderables(epoch);
        }
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        long epoch;
        boolean shouldRebuild;
        synchronized (renderLock) {
            if (!enabled) {
                provenanceAnnotation = null;
                removeAllRenderables();
                return;
            }
            shouldRebuild = this.hasRebuildEpoch;
            epoch = this.lastSimEpochMillis;
        }
        if (shouldRebuild) {
            rebuildRenderables(epoch);
        } else if (this.ionosphereService != null) {
            rebuildRenderables();
        }
    }

    @Override
    public int getNumRenderables() {
        synchronized (renderLock) {
            return super.getNumRenderables();
        }
    }

    @Override
    public Iterable<Renderable> getRenderables() {
        synchronized (renderLock) {
            List<Renderable> snapshot = new ArrayList<>();
            for (Renderable r : super.getRenderables()) {
                snapshot.add(r);
            }
            return List.copyOf(snapshot);
        }
    }

    ScreenAnnotation getProvenanceAnnotation() {
        synchronized (renderLock) {
            return provenanceAnnotation;
        }
    }

    @Override
    protected void doPreRender(DrawContext dc) {
        synchronized (renderLock) {
            super.doPreRender(dc);
        }
    }

    @Override
    protected void doPick(DrawContext dc, Point pickPoint) {
        synchronized (renderLock) {
            super.doPick(dc, pickPoint);
        }
    }

    @Override
    protected void doRender(DrawContext dc) {
        synchronized (renderLock) {
            GnssIonosphereService svc = this.ionosphereService;
            if (!isEnabled() || svc == null || !svc.isMapOverlayEnabled()) {
                return;
            }
            if (provenanceAnnotation != null && dc != null && dc.getDrawableHeight() > 80) {
                positionProvenanceBottomLeft(provenanceAnnotation, dc);
            }
            super.doRender(dc);
        }
    }

    /**
     * Rebuilds the global heatmap, optional 3D IPPs, and provenance badge using the service's
     * active epoch (or the last supplied simulation epoch).
     */
    public void rebuildRenderables() {
        GnssIonosphereService svc = this.ionosphereService;
        long epoch = (svc != null && svc.getActiveEpochMillis() > 0)
                ? svc.getActiveEpochMillis()
                : this.lastSimEpochMillis;
        rebuildRenderables(epoch);
    }

    /**
     * Rebuilds the {@link SurfaceImage} (via {@link IonosphereHeatmap2DRenderer#renderGlobalRgbaImage}),
     * optional 3D IPP {@link PointPlacemark}s and observer-to-IPP {@link Path}s, and bottom-left
     * {@link ScreenAnnotation} provenance badge.
     */
    public void rebuildRenderables(long simEpochMillis) {
        GnssIonosphereService svc = this.ionosphereService;
        if (!isEnabled() || svc == null || !svc.isMapOverlayEnabled()) {
            synchronized (renderLock) {
                this.lastSimEpochMillis = simEpochMillis;
                this.hasRebuildEpoch = true;
                this.provenanceAnnotation = null;
                removeAllRenderables();
            }
            return;
        }

        IonosphereMapMetric metric = svc.getMapMetric() != null
                ? svc.getMapMetric() : IonosphereMapMetric.VTEC_TECU;
        IonosphereBand band = svc.getBand() != null
                ? svc.getBand() : IonosphereBand.L1_E1;
        SampledIonosphereGrid sampledGrid = svc.getCurrentSampledGrid();
        IgsRotiMap rotiMap = svc.getActivePolarRotiMap();
        double opacity = svc.getHeatmapOpacity();
        long activeUtc = resolveActiveUtcMillis(svc, sampledGrid, rotiMap, metric, simEpochMillis);

        List<Renderable> nextRenderables = new ArrayList<>();
        BufferedImage rgba = IonosphereHeatmap2DRenderer.renderGlobalRgbaImage(
                sampledGrid, rotiMap, metric, band, opacity, activeUtc);
        if (rgba != null) {
            nextRenderables.add(new SurfaceImage(rgba, Sector.FULL_SPHERE));
        }

        if (svc.isShowIpps()) {
            appendIppRenderables(svc, nextRenderables);
        }

        IonosphereProvenance prov = svc.getCurrentProvenance();
        if (prov == null) {
            prov = IonosphereProvenance.offline();
        }
        String badgeText = formatProvenanceBadgeText(svc, prov, sampledGrid, rotiMap, metric, band, activeUtc);
        ScreenAnnotation badge = createProvenanceAnnotation(badgeText, prov);
        nextRenderables.add(badge);

        synchronized (renderLock) {
            this.lastSimEpochMillis = simEpochMillis;
            this.hasRebuildEpoch = true;
            if (!isEnabled() || this.ionosphereService == null || !this.ionosphereService.isMapOverlayEnabled()) {
                this.provenanceAnnotation = null;
                removeAllRenderables();
                return;
            }
            this.provenanceAnnotation = badge;
            removeAllRenderables();
            addRenderables(nextRenderables);
        }
    }

    private static void appendIppRenderables(GnssIonosphereService svc, List<Renderable> out) {
        ObserverIonosphereAnalysis analysis = svc.getActiveObserverAnalysis();
        if (analysis == null || analysis.ippSamples().isEmpty()) {
            return;
        }
        double shellHeightKm = (Double.isFinite(analysis.shellHeightKm()) && analysis.shellHeightKm() > 0.0)
                ? analysis.shellHeightKm()
                : DEFAULT_SHELL_HEIGHT_KM;
        double shellAltMeters = shellHeightKm * 1000.0;

        GnssObserverPosition obs = analysis.observer() != null ? analysis.observer() : svc.getActiveObserver();
        Position obsPos = (obs != null && Double.isFinite(obs.latDeg()) && Double.isFinite(obs.lonDeg()))
                ? Position.fromDegrees(
                        obs.latDeg(),
                        obs.lonDeg(),
                        Double.isFinite(obs.altMeters()) ? obs.altMeters() : 0.0)
                : null;

        for (SatelliteIppSample sample : analysis.ippSamples()) {
            if (sample == null || !Double.isFinite(sample.ippLatDeg()) || !Double.isFinite(sample.ippLonDeg())) {
                continue;
            }
            Position ippPos = Position.fromDegrees(sample.ippLatDeg(), sample.ippLonDeg(), shellAltMeters);
            if (obsPos != null) {
                Path ray = new Path(List.of(obsPos, ippPos));
                ray.setAltitudeMode(WorldWind.ABSOLUTE);
                ray.setFollowTerrain(false);
                ray.setPathType(AVKey.LINEAR);
                ray.setAttributes(RAY_ATTRIBUTES);
                out.add(ray);
            }

            PointPlacemark pm = new PointPlacemark(ippPos);
            pm.setAltitudeMode(WorldWind.ABSOLUTE);
            pm.setAttributes(getOrCreateIppAttributes(sample.vtecAtIppTecu()));
            if (sample.prnId() != null && !sample.prnId().isBlank()) {
                String prn = sample.prnId().trim();
                pm.setLabelText(prn);
                pm.setValue(AVKey.DISPLAY_NAME, String.format(Locale.US, "IPP %s (El %.0f\u00B0)",
                        prn, sample.elevationDeg()));
            }
            out.add(pm);
        }
    }

    private static PointPlacemarkAttributes getOrCreateIppAttributes(double vtecTecu) {
        int argb = Double.isFinite(vtecTecu)
                ? IonosphereHeatmap2DRenderer.argbForMetric(IonosphereMapMetric.VTEC_TECU, vtecTecu, 245)
                : IPP_FALLBACK_COLOR.getRGB();
        if ((argb >>> 24) == 0) {
            argb = IPP_FALLBACK_COLOR.getRGB();
        }
        return IPP_ATTR_CACHE.computeIfAbsent(argb, key -> {
            Color c = new Color(key, true);
            BufferedImage icon = createIppIcon(c);
            PointPlacemarkAttributes attrs = new PointPlacemarkAttributes();
            attrs.setImage(icon);
            attrs.setImageAddress("iono-ipp-" + Integer.toHexString(key));
            attrs.setImageOffset(Offset.CENTER);
            attrs.setScale(1.0);
            attrs.setLabelColor("ffffffff");
            return attrs;
        });
    }

    private static BufferedImage createIppIcon(Color ringColor) {
        int size = 16;
        double c = size * 0.5;
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setStroke(new BasicStroke(2.6f));
            g.setColor(IPP_OUTLINE);
            g.draw(new Ellipse2D.Double(c - 5.0, c - 5.0, 10.0, 10.0));

            g.setStroke(new BasicStroke(1.5f));
            g.setColor(ringColor);
            g.draw(new Ellipse2D.Double(c - 5.0, c - 5.0, 10.0, 10.0));
            g.fill(new Ellipse2D.Double(c - 1.5, c - 1.5, 3.0, 3.0));
        } finally {
            g.dispose();
        }
        return img;
    }

    private static ShapeAttributes createRayAttributes() {
        BasicShapeAttributes attrs = new BasicShapeAttributes();
        attrs.setDrawInterior(false);
        attrs.setDrawOutline(true);
        attrs.setOutlineMaterial(new Material(new Color(0, 229, 255)));
        attrs.setOutlineOpacity(0.45);
        attrs.setOutlineWidth(1.1);
        return attrs;
    }

    static String formatProvenanceBadgeText(
            GnssIonosphereService svc,
            IonosphereProvenance prov,
            SampledIonosphereGrid sampledGrid,
            IgsRotiMap rotiMap,
            IonosphereMapMetric metric,
            IonosphereBand band,
            long activeUtc) {
        String metricLine = switch (metric) {
            case VTEC_TECU -> metric.getDisplayName() + " (" + metric.getUnit() + ")";
            case SINGLE_FREQ_DELAY_M -> metric.getDisplayName() + " \u00B7 "
                    + band.getShortLabel() + " (" + metric.getUnit() + ")";
            case TEC_ANOMALY_TECU -> metric.getDisplayName() + " (" + metric.getUnit() + ")";
            case VTEC_RMS_TECU -> metric.getDisplayName() + " (" + metric.getUnit() + ")";
            case IGS_ROTI_MAP -> metric.getDisplayName() + " (" + metric.getUnit() + ")";
        };

        String sourceLabel = (metric == IonosphereMapMetric.IGS_ROTI_MAP)
                ? prov.polarRotiSourceLabel()
                : prov.mapSourceLabel();
        String modeLabel = (metric == IonosphereMapMetric.IGS_ROTI_MAP)
                ? (rotiMap != null ? "Exact" : prov.mapEpochMode())
                : (sampledGrid != null ? sampledGrid.epochModeLabel() : prov.mapEpochMode());
        long badgeUtc = resolveBadgeUtcMillis(svc, sampledGrid, rotiMap, metric, activeUtc);
        String utcStr = badgeUtc > 0
                ? UTC_EPOCH_FMT.format(Instant.ofEpochMilli(badgeUtc))
                : "No epoch";

        StringBuilder line2 = new StringBuilder();
        if (!prov.trainingScenario() && prov.cached()) {
            line2.append("[Cached] ");
        }
        line2.append(sourceLabel).append(" (").append(modeLabel).append(')');
        if (metric == IonosphereMapMetric.TEC_ANOMALY_TECU && !"None".equals(prov.anomalyBaselineLabel())) {
            line2.append(" \u2022 ").append(prov.anomalyBaselineLabel());
        }
        line2.append(" \u2022 ").append(utcStr);

        return metricLine + "\n" + line2;
    }

    private static ScreenAnnotation createProvenanceAnnotation(String text, IonosphereProvenance prov) {
        AnnotationAttributes attr = new AnnotationAttributes();
        attr.setFrameShape(AVKey.SHAPE_RECTANGLE);
        attr.setCornerRadius(6);
        attr.setLeader(AVKey.SHAPE_NONE);
        attr.setAdjustWidthToText(AVKey.SIZE_FIT_TEXT);
        attr.setInsets(new Insets(4, 8, 4, 8));
        attr.setFont(BADGE_FONT);
        attr.setTextColor(Color.WHITE);
        attr.setTextAlign(AVKey.LEFT);
        attr.setBackgroundColor(BADGE_BG);
        attr.setBorderColor(prov.trainingScenario()
                ? BADGE_BORDER_TRAINING
                : (prov.cached() ? BADGE_BORDER_CACHED : BADGE_BORDER_DEFAULT));
        attr.setBorderWidth(prov.trainingScenario() || prov.cached() ? 1.4 : 1.0);
        int estimatedWidth = estimateBadgeWidth(attr.getFont(), text, attr.getInsets());
        ScreenAnnotation ann = new ScreenAnnotation(
                text,
                new Point(BADGE_MARGIN_X + (estimatedWidth + 1) / 2, BADGE_MARGIN_Y),
                attr);
        ann.setAlwaysOnTop(true);
        ann.setPickEnabled(false);
        return ann;
    }

    static void positionProvenanceBottomLeft(ScreenAnnotation badge, DrawContext dc) {
        if (badge == null || dc == null) {
            return;
        }
        int width = 0;
        try {
            Dimension pref = badge.getPreferredSize(dc);
            if (pref != null && pref.width > 0) {
                width = pref.width;
            }
        } catch (RuntimeException ignored) {
            // Fall back to Java2D font measurement if called outside a GL text-renderer context
        }
        if (width <= 0) {
            AnnotationAttributes attrs = badge.getAttributes();
            width = estimateBadgeWidth(
                    attrs != null ? attrs.getFont() : null,
                    badge.getText(),
                    attrs != null ? attrs.getInsets() : null);
        }
        int yOffset = BADGE_MARGIN_Y;
        if (dc.getModel() != null && dc.getModel().getLayers() != null) {
            for (Layer l : dc.getModel().getLayers()) {
                if (l instanceof GnssConstellationLayer cl && cl.isEnabled() && cl.getLegendAnnotation() != null) {
                    yOffset += CONSTELLATION_LEGEND_STACK_OFFSET_Y;
                    break;
                }
            }
        }
        badge.setScreenPoint(new Point(BADGE_MARGIN_X + (width + 1) / 2, yOffset));
    }

    static int estimateBadgeWidth(Font font, String text, Insets insets) {
        Font effectiveFont = font != null ? font : BADGE_FONT;
        int horizInsets = insets != null ? (insets.left + insets.right) : 16;
        BufferedImage probe = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = probe.createGraphics();
        try {
            g.setFont(effectiveFont);
            var fm = g.getFontMetrics();
            int maxLine = 0;
            if (text != null) {
                for (String line : text.split("\\R")) {
                    maxLine = Math.max(maxLine, fm.stringWidth(line));
                }
            }
            return Math.max(140, maxLine + horizInsets + 6);
        } finally {
            g.dispose();
        }
    }

    private static long resolveActiveUtcMillis(
            GnssIonosphereService service,
            SampledIonosphereGrid sampledGrid,
            IgsRotiMap rotiMap,
            IonosphereMapMetric metric,
            long simEpochMillis) {
        if (metric == IonosphereMapMetric.IGS_ROTI_MAP) {
            long svcEpoch = service.getActiveEpochMillis();
            if (svcEpoch > 0) {
                return svcEpoch;
            }
            if (simEpochMillis > 0) {
                return simEpochMillis;
            }
            return rotiMap != null ? rotiMap.getEpochMillis() : 0L;
        }
        if (sampledGrid != null) {
            return sampledGrid.effectiveEpochMillis();
        }
        long svcEpoch = service.getActiveEpochMillis();
        return svcEpoch > 0 ? svcEpoch : Math.max(0L, simEpochMillis);
    }

    private static long resolveBadgeUtcMillis(
            GnssIonosphereService service,
            SampledIonosphereGrid sampledGrid,
            IgsRotiMap rotiMap,
            IonosphereMapMetric metric,
            long activeUtc) {
        if (metric == IonosphereMapMetric.IGS_ROTI_MAP && rotiMap != null) {
            return rotiMap.getEpochMillis();
        }
        if (sampledGrid != null) {
            return sampledGrid.effectiveEpochMillis();
        }
        long svcEpoch = service.getActiveEpochMillis();
        return svcEpoch > 0 ? svcEpoch : activeUtc;
    }

    private static final class WeakIonosphereListener implements IonosphereListener {
        private final WeakReference<ViewCoordinator> coordinatorRef;
        private final WeakReference<GnssIonosphereService> serviceRef;

        WeakIonosphereListener(ViewCoordinator coordinator, GnssIonosphereService service) {
            this.coordinatorRef = new WeakReference<>(coordinator);
            this.serviceRef = new WeakReference<>(service);
        }

        private ViewCoordinator resolveOrUnregister() {
            ViewCoordinator coordinator = coordinatorRef.get();
            if (coordinator == null) {
                GnssIonosphereService svc = serviceRef.get();
                if (svc != null) {
                    svc.removeListener(this);
                }
                return null;
            }
            return coordinator;
        }

        @Override
        public void onIonosphereDataChanged() {
            ViewCoordinator c = resolveOrUnregister();
            if (c != null) {
                c.onServiceStateChanged();
            }
        }

        @Override
        public void onMapOverlayStateChanged(boolean enabled) {
            ViewCoordinator c = resolveOrUnregister();
            if (c != null) {
                c.onServiceStateChanged();
            }
        }

        @Override
        public void onIonosphereStatusMessage(String message, boolean isWarning) {
            resolveOrUnregister();
        }
    }

    /**
     * Weak-reference coordinator binding a 3D panel's {@link WorldWindow} and
     * {@link IonosphereHeatmapLayer} to {@link GnssIonosphereService} without pinning closed
     * 3D windows in memory.
     */
    public static final class ViewCoordinator {
        private final Object stateLock = new Object();
        private final WeakReference<WorldWindow> wwdRef;
        private final WeakReference<IonosphereHeatmapLayer> layerRef;
        private GnssIonosphereService service;
        private IonosphereListener listener;
        private long lastSimEpochMillis;

        public ViewCoordinator(WorldWindow wwd, IonosphereHeatmapLayer layer, long initialSimEpochMillis) {
            Objects.requireNonNull(wwd, "wwd");
            Objects.requireNonNull(layer, "layer");
            this.wwdRef = new WeakReference<>(wwd);
            this.layerRef = new WeakReference<>(layer);
            this.lastSimEpochMillis = initialSimEpochMillis;
        }

        public GnssIonosphereService getGnssIonosphereService() {
            synchronized (stateLock) {
                return service;
            }
        }

        public void setGnssIonosphereService(GnssIonosphereService service) {
            IonosphereHeatmapLayer layer = layerRef.get();
            WorldWindow wwd = wwdRef.get();
            synchronized (stateLock) {
                if (this.service == service) {
                    return;
                }
                if (this.service != null && this.listener != null) {
                    this.service.removeListener(this.listener);
                }
                this.service = service;
                if (layer != null) {
                    layer.setIonosphereServiceInternal(service, false);
                }
                if (service != null) {
                    this.listener = new WeakIonosphereListener(this, service);
                    service.addListener(this.listener);
                    if (layer != null) {
                        layer.rebuildRenderables(this.lastSimEpochMillis);
                    }
                } else {
                    this.listener = null;
                }
            }
            if (wwd != null) {
                wwd.redraw();
            }
        }

        public boolean isShowIonosphereHeatmap() {
            IonosphereHeatmapLayer layer = layerRef.get();
            return layer != null && layer.isEnabled();
        }

        public void setShowIonosphereHeatmap(boolean enabled) {
            IonosphereHeatmapLayer layer = layerRef.get();
            WorldWindow wwd = wwdRef.get();
            if (layer == null) {
                return;
            }
            layer.setEnabled(enabled);
            synchronized (stateLock) {
                layer.rebuildRenderables(this.lastSimEpochMillis);
            }
            if (wwd != null) {
                wwd.redraw();
            }
        }

        public void refreshIonosphereHeatmap() {
            IonosphereHeatmapLayer layer = layerRef.get();
            WorldWindow wwd = wwdRef.get();
            if (layer == null) {
                return;
            }
            synchronized (stateLock) {
                long epoch = (this.service != null && this.service.getActiveEpochMillis() > 0)
                        ? this.service.getActiveEpochMillis()
                        : this.lastSimEpochMillis;
                this.lastSimEpochMillis = epoch;
                layer.rebuildRenderables(epoch);
            }
            if (wwd != null) {
                wwd.redraw();
            }
        }

        public void refreshIonosphereHeatmap(long simEpochMillis) {
            IonosphereHeatmapLayer layer = layerRef.get();
            WorldWindow wwd = wwdRef.get();
            if (layer == null) {
                return;
            }
            synchronized (stateLock) {
                this.lastSimEpochMillis = simEpochMillis;
                layer.rebuildRenderables(simEpochMillis);
            }
            if (wwd != null) {
                wwd.redraw();
            }
        }

        public void refreshForMjd(double mjd) {
            long simEpochMillis = LaunchSitesLayer.mjdToEpochMillis(mjd);
            synchronized (stateLock) {
                this.lastSimEpochMillis = simEpochMillis;
            }
        }

        public void dispose() {
            setGnssIonosphereService(null);
        }

        void onServiceStateChanged() {
            IonosphereHeatmapLayer layer = layerRef.get();
            WorldWindow wwd = wwdRef.get();
            if (layer == null || wwd == null) {
                dispose();
                return;
            }
            synchronized (stateLock) {
                if (this.service == null) {
                    return;
                }
                long epoch = this.service.getActiveEpochMillis() > 0
                        ? this.service.getActiveEpochMillis()
                        : this.lastSimEpochMillis;
                this.lastSimEpochMillis = epoch;
                layer.rebuildRenderables(epoch);
            }
            wwd.redraw();
        }
    }
}
