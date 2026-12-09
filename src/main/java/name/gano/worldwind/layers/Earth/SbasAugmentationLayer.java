package name.gano.worldwind.layers.Earth;

import gov.nasa.worldwind.WorldWind;
import gov.nasa.worldwind.WorldWindow;
import gov.nasa.worldwind.avlist.AVKey;
import gov.nasa.worldwind.geom.LatLon;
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
import gov.nasa.worldwind.render.SurfacePolygon;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.lang.ref.WeakReference;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import jsattrak.awareness.gnss.map.SbasOverlay2DRenderer;
import jsattrak.awareness.gnss.sbas.GnssSbasService;
import jsattrak.awareness.gnss.sbas.SbasAlertLimitProfile;
import jsattrak.awareness.gnss.sbas.SbasCoverageRegion;
import jsattrak.awareness.gnss.sbas.SbasGeoSatellite;
import jsattrak.awareness.gnss.sbas.SbasGeoStatus;
import jsattrak.awareness.gnss.sbas.SbasListener;
import jsattrak.awareness.gnss.sbas.SbasProvenance;
import jsattrak.awareness.gnss.sbas.SbasRimsStation;
import jsattrak.awareness.gnss.sbas.SbasSystem;
import jsattrak.awareness.gnss.sbas.analysis.SbasAvailabilityGrid;
import jsattrak.awareness.gnss.sbas.io.SbasCorrectionSnapshot;
import jsattrak.awareness.gnss.sbas.io.SbasIgpPoint;

/**
 * WorldWind {@link RenderableLayer} rendering Layer-5 SBAS augmentation overlays:
 * regional {@link SurfacePolygon} service contours, optional global availability
 * {@link SurfaceImage} (shared RGBA rasterizer with 2D), SBAS GEO {@link PointPlacemark}s at
 * GEO altitude with nadir ground markers, RIMS/WRS {@link PointPlacemark}s, optional IGP GIVE
 * markers, and a stacked bottom-left {@link ScreenAnnotation} provenance badge.
 */
public class SbasAugmentationLayer extends RenderableLayer {

    public static final String LAYER_NAME = "SBAS Augmentation";

    private static final double DEFAULT_GEO_ALT_METERS = 35_786_000.0;
    private static final int BADGE_MARGIN_X = 12;
    private static final int BADGE_MARGIN_Y = 12;
    private static final int CONSTELLATION_LEGEND_STACK_OFFSET_Y = 48;
    private static final int IONOSPHERE_BADGE_STACK_OFFSET_Y = 48;

    private static final Color PIN_OUTLINE = new Color(10, 14, 20, 235);
    private static final Color COLOR_DEGRADED = new Color(0xFA, 0x8C, 0x16);
    private static final Color COLOR_ALERT_RED = new Color(0xE5, 0x48, 0x4D);
    private static final Color COLOR_IGP_GOOD = new Color(0x3F, 0xBF, 0x6A);
    private static final Color COLOR_IGP_MODERATE = new Color(0xFA, 0xDB, 0x14);
    private static final Color COLOR_IGP_UNMON = new Color(0x8C, 0x95, 0xA6);

    private static final Color BADGE_BG = new Color(18, 22, 28, 208);
    private static final Color BADGE_BORDER_TRAINING = new Color(217, 119, 6, 225);
    private static final Color BADGE_BORDER_CACHED = new Color(59, 130, 246, 225);
    private static final Color BADGE_BORDER_DEFAULT = new Color(255, 255, 255, 80);
    private static final Font BADGE_FONT = new Font("SansSerif", Font.PLAIN, 10);

    private static final DateTimeFormatter UTC_EPOCH_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);

    private static final Map<String, PointPlacemarkAttributes> GEO_ATTR_CACHE = new ConcurrentHashMap<>();
    private static final Map<Integer, PointPlacemarkAttributes> NADIR_ATTR_CACHE = new ConcurrentHashMap<>();
    private static final Map<Integer, PointPlacemarkAttributes> RIMS_ATTR_CACHE = new ConcurrentHashMap<>();
    private static final Map<Integer, PointPlacemarkAttributes> IGP_ATTR_CACHE = new ConcurrentHashMap<>();
    private static final Map<Integer, ShapeAttributes> NADIR_RAY_ATTR_CACHE = new ConcurrentHashMap<>();

    private final Object renderLock = new Object();
    private volatile GnssSbasService sbasService;
    private long lastSimEpochMillis;
    private boolean hasRebuildEpoch;
    private ScreenAnnotation provenanceAnnotation;

    public SbasAugmentationLayer(GnssSbasService service) {
        super();
        setName(LAYER_NAME);
        setEnabled(true); // per-window toggle defaults ON; master gate controls visibility
        setPickEnabled(false);
        this.sbasService = service;
    }

    public GnssSbasService getSbasService() {
        return sbasService;
    }

    public void setSbasService(GnssSbasService service) {
        setSbasServiceInternal(service, true);
    }

    private void setSbasServiceInternal(GnssSbasService service, boolean rebuildIfPrimed) {
        this.sbasService = service;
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
        } else if (this.sbasService != null) {
            rebuildRenderables();
        }
    }

    void setEnabled(boolean enabled, long simEpochMillis) {
        super.setEnabled(enabled);
        if (!enabled) {
            synchronized (renderLock) {
                this.lastSimEpochMillis = simEpochMillis;
                this.hasRebuildEpoch = true;
                this.provenanceAnnotation = null;
                removeAllRenderables();
            }
            return;
        }
        rebuildRenderables(simEpochMillis);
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
            GnssSbasService svc = this.sbasService;
            if (!isEnabled() || svc == null || !svc.isMapOverlayEnabled()) {
                return;
            }
            if (provenanceAnnotation != null && safeDrawableHeight(dc) > 80) {
                positionProvenanceBottomLeft(provenanceAnnotation, dc);
            }
            super.doRender(dc);
        }
    }

    /**
     * Rebuilds the SBAS contours, availability grid, GEO/RIMS/IGP placemarks, and provenance badge
     * using the service's active epoch (or the last supplied simulation epoch).
     */
    public void rebuildRenderables() {
        GnssSbasService svc = this.sbasService;
        long epoch = (svc != null && svc.getActiveEpochMillis() > 0)
                ? svc.getActiveEpochMillis()
                : this.lastSimEpochMillis;
        rebuildRenderables(epoch);
    }

    /**
     * Rebuilds all SBAS 3D renderables for {@code simEpochMillis}.
     */
    public void rebuildRenderables(long simEpochMillis) {
        GnssSbasService svc = this.sbasService;
        if (!isEnabled() || svc == null || !svc.isMapOverlayEnabled()) {
            synchronized (renderLock) {
                this.lastSimEpochMillis = simEpochMillis;
                this.hasRebuildEpoch = true;
                this.provenanceAnnotation = null;
                removeAllRenderables();
            }
            return;
        }

        List<Renderable> nextRenderables = new ArrayList<>();

        SbasAvailabilityGrid grid = svc.getAvailabilityGrid();
        SbasAlertLimitProfile profile = svc.getAlertLimitProfile() != null
                ? svc.getAlertLimitProfile()
                : SbasAlertLimitProfile.LPV_200;
        double opacity = svc.getOverlayOpacity();
        if (grid != null && opacity > 0.0) {
            BufferedImage rgba = SbasOverlay2DRenderer.renderAvailabilityRgba(grid, profile, opacity);
            if (rgba != null) {
                nextRenderables.add(new SurfaceImage(rgba, Sector.FULL_SPHERE));
            }
        }

        if (svc.isShowCoverageFootprints()) {
            boolean gridActive = (grid != null);
            for (SbasCoverageRegion region : svc.getCoverageRegions()) {
                SurfacePolygon polygon = createCoveragePolygon(region, opacity, gridActive);
                if (polygon != null) {
                    nextRenderables.add(polygon);
                }
            }
        }

        if (svc.isShowIgpGrid()) {
            for (SbasIgpPoint pt : collectActiveIgpPoints(svc)) {
                if (Double.isFinite(pt.latDeg()) && Double.isFinite(pt.lonDeg())) {
                    nextRenderables.add(createIgpPlacemark(pt));
                }
            }
        }

        if (svc.isShowRimsStations()) {
            for (SbasRimsStation rims : svc.getRimsStations()) {
                if (Double.isFinite(rims.latDeg()) && Double.isFinite(rims.lonDeg())) {
                    nextRenderables.add(createRimsPlacemark(rims));
                }
            }
        }

        for (SbasGeoSatellite geo : svc.getGeoSatellites(svc.getSelectedSystem())) {
            appendGeoRenderables(geo, nextRenderables);
        }

        SbasProvenance prov = svc.getCurrentProvenance();
        if (prov == null) {
            prov = SbasProvenance.offline();
        }
        String badgeText = formatProvenanceBadgeText(svc, prov, profile, simEpochMillis);
        ScreenAnnotation badge = createProvenanceAnnotation(badgeText, prov);
        nextRenderables.add(badge);

        synchronized (renderLock) {
            this.lastSimEpochMillis = simEpochMillis;
            this.hasRebuildEpoch = true;
            if (!isEnabled() || this.sbasService == null || !this.sbasService.isMapOverlayEnabled()) {
                this.provenanceAnnotation = null;
                removeAllRenderables();
                return;
            }
            this.provenanceAnnotation = badge;
            removeAllRenderables();
            addRenderables(nextRenderables);
        }
    }

    private static SurfacePolygon createCoveragePolygon(
            SbasCoverageRegion region,
            double opacity,
            boolean gridActive) {
        if (region == null || region.polygonLatLonDeg() == null || region.polygonLatLonDeg().size() < 3) {
            return null;
        }
        List<LatLon> locs = new ArrayList<>(region.polygonLatLonDeg().size());
        for (double[] pt : region.polygonLatLonDeg()) {
            if (pt != null && pt.length >= 2 && Double.isFinite(pt[0]) && Double.isFinite(pt[1])) {
                // Keep longitudes in [-180, 180] so WorldWind SurfacePolygon.clipWithDateline()
                // detects dateline crossings via LatLon.locationsCrossDateline() cleanly.
                locs.add(LatLon.fromDegrees(pt[0], normalizeLon180(pt[1])));
            }
        }
        if (locs.size() < 3) {
            return null;
        }

        int rgb = region.system() != null ? region.system().accentColorRgb() : 0x1E88E5;
        Color baseColor = new Color(rgb);
        double scale = Math.max(0.15, Math.min(1.0, opacity / 0.35));
        double baseFillOpacity = switch (region.serviceTier()) {
            case "CAT-I", "LPV-200" -> 0.22;
            case "APV-I", "SoL" -> 0.16;
            default -> 0.11;
        };
        if (gridActive) {
            baseFillOpacity *= 0.5;
        }

        BasicShapeAttributes attrs = new BasicShapeAttributes();
        attrs.setDrawInterior(true);
        attrs.setInteriorMaterial(new Material(baseColor));
        attrs.setInteriorOpacity(Math.max(0.05, Math.min(0.45, baseFillOpacity * scale)));
        attrs.setDrawOutline(true);
        attrs.setOutlineMaterial(new Material(baseColor));
        attrs.setOutlineOpacity(Math.max(0.45, Math.min(0.90, 0.70 * scale)));
        attrs.setOutlineWidth(strokeWidthForTier(region.serviceTier()));

        SurfacePolygon polygon = new SurfacePolygon(attrs, locs);
        String sysName = region.system() != null ? region.system().displayName() : "SBAS";
        polygon.setValue(AVKey.DISPLAY_NAME, sysName + " " + region.serviceTier());
        return polygon;
    }

    private static double strokeWidthForTier(String tier) {
        return switch (tier) {
            case "CAT-I", "LPV-200" -> 1.6;
            case "APV-I", "SoL" -> 1.25;
            default -> 1.0;
        };
    }

    private static void appendGeoRenderables(SbasGeoSatellite geo, List<Renderable> out) {
        if (geo == null || !Double.isFinite(geo.geodeticLatDeg()) || !Double.isFinite(geo.geodeticLonDeg())) {
            return;
        }
        double lat = geo.geodeticLatDeg();
        double lon = normalizeLon180(geo.geodeticLonDeg());
        double altMeters = (Double.isFinite(geo.altMeters()) && geo.altMeters() > 0.0)
                ? geo.altMeters()
                : DEFAULT_GEO_ALT_METERS;

        Position nadirPos = Position.fromDegrees(lat, lon, 0.0);
        Position geoPos = Position.fromDegrees(lat, lon, altMeters);
        Color badgeColor = geoBadgeColor(geo);

        Path nadirRay = new Path(List.of(nadirPos, geoPos));
        nadirRay.setAltitudeMode(WorldWind.ABSOLUTE);
        nadirRay.setFollowTerrain(false);
        nadirRay.setPathType(AVKey.LINEAR);
        nadirRay.setAttributes(getOrCreateNadirRayAttributes(badgeColor));
        out.add(nadirRay);

        PointPlacemark nadirPm = new PointPlacemark(nadirPos);
        nadirPm.setAltitudeMode(WorldWind.CLAMP_TO_GROUND);
        nadirPm.setAttributes(getOrCreateNadirAttributes(badgeColor));
        nadirPm.setValue(AVKey.DISPLAY_NAME, String.format(Locale.US,
                "PRN %d Nadir (%.1f\u00B0%s)", geo.prn(), Math.abs(lon), lon >= 0 ? "E" : "W"));
        out.add(nadirPm);

        PointPlacemark geoPm = new PointPlacemark(geoPos);
        geoPm.setAltitudeMode(WorldWind.ABSOLUTE);
        geoPm.setAttributes(getOrCreateGeoAttributes(badgeColor, geo.mt0TestMode()));
        String tag = "PRN " + geo.prn() + (geo.mt0TestMode() ? " MT0" : "");
        geoPm.setLabelText(tag);
        String sysName = geo.system() != null ? geo.system().displayName() : "SBAS";
        geoPm.setValue(AVKey.DISPLAY_NAME, String.format(Locale.US,
                "%s %s (%s)", sysName, tag, geo.status().displayName()));
        out.add(geoPm);
    }

    private static PointPlacemark createRimsPlacemark(SbasRimsStation rims) {
        Position pos = Position.fromDegrees(rims.latDeg(), normalizeLon180(rims.lonDeg()), 0.0);
        PointPlacemark pm = new PointPlacemark(pos);
        pm.setAltitudeMode(WorldWind.CLAMP_TO_GROUND);
        Color fill = rims.system() != null ? new Color(rims.system().accentColorRgb()) : Color.LIGHT_GRAY;
        pm.setAttributes(getOrCreateRimsAttributes(fill));
        String sysName = rims.system() != null ? rims.system().displayName() : "SBAS";
        pm.setValue(AVKey.DISPLAY_NAME, String.format(Locale.US,
                "%s \u2022 %s (%s %s)", rims.code(), rims.name(), sysName, rims.role()));
        return pm;
    }

    private static PointPlacemark createIgpPlacemark(SbasIgpPoint pt) {
        Position pos = Position.fromDegrees(pt.latDeg(), normalizeLon180(pt.lonDeg()), 0.0);
        PointPlacemark pm = new PointPlacemark(pos);
        pm.setAltitudeMode(WorldWind.CLAMP_TO_GROUND);
        Color color;
        if (!pt.isMonitored()) {
            color = COLOR_IGP_UNMON;
        } else if (pt.givei() <= 6) {
            color = COLOR_IGP_GOOD;
        } else if (pt.givei() <= 9) {
            color = COLOR_IGP_MODERATE;
        } else {
            color = COLOR_ALERT_RED;
        }
        pm.setAttributes(getOrCreateIgpAttributes(color));
        pm.setValue(AVKey.DISPLAY_NAME, String.format(Locale.US,
                "IGP %d (GIVEI %d)", pt.igpIndex(), pt.givei()));
        return pm;
    }

    private static List<SbasIgpPoint> collectActiveIgpPoints(GnssSbasService service) {
        SbasSystem selected = service.getSelectedSystem();
        Map<Integer, SbasCorrectionSnapshot> byPrn = service.getActiveCorrectionSnapshotsByPrn();
        Map<String, SbasIgpPoint> merged = new LinkedHashMap<>();
        if (byPrn != null && !byPrn.isEmpty()) {
            for (SbasCorrectionSnapshot snap : byPrn.values()) {
                if (snap == null || (selected != null && snap.system() != selected)) {
                    continue;
                }
                for (SbasIgpPoint pt : snap.igpPoints()) {
                    merged.putIfAbsent(pt.band() + ":" + pt.igpIndex(), pt);
                }
            }
        }
        if (merged.isEmpty()) {
            SbasCorrectionSnapshot active = service.getActiveCorrections();
            if (active != null && (selected == null || active.system() == selected)) {
                for (SbasIgpPoint pt : active.igpPoints()) {
                    merged.putIfAbsent(pt.band() + ":" + pt.igpIndex(), pt);
                }
            }
        }
        return List.copyOf(merged.values());
    }

    private static Color geoBadgeColor(SbasGeoSatellite geo) {
        if (geo.mt0TestMode() || geo.status() == SbasGeoStatus.TEST_DO_NOT_USE
                || geo.status() == SbasGeoStatus.UNHEALTHY) {
            return COLOR_ALERT_RED;
        }
        if (geo.status() == SbasGeoStatus.DEGRADED) {
            return COLOR_DEGRADED;
        }
        return geo.system() != null ? new Color(geo.system().accentColorRgb()) : Color.CYAN;
    }

    private static ShapeAttributes getOrCreateNadirRayAttributes(Color color) {
        return NADIR_RAY_ATTR_CACHE.computeIfAbsent(color.getRGB(), key -> {
            BasicShapeAttributes attrs = new BasicShapeAttributes();
            attrs.setDrawInterior(false);
            attrs.setDrawOutline(true);
            attrs.setOutlineMaterial(new Material(new Color(key, false)));
            attrs.setOutlineOpacity(0.35);
            attrs.setOutlineWidth(1.0);
            return attrs;
        });
    }

    private static PointPlacemarkAttributes getOrCreateGeoAttributes(Color color, boolean mt0TestMode) {
        String key = Integer.toHexString(color.getRGB()) + ":" + mt0TestMode;
        return GEO_ATTR_CACHE.computeIfAbsent(key, k -> {
            BufferedImage icon = createGeoDiamondIcon(color, mt0TestMode);
            PointPlacemarkAttributes attrs = new PointPlacemarkAttributes();
            attrs.setImage(icon);
            attrs.setImageAddress("sbas-geo-" + key);
            attrs.setImageOffset(Offset.CENTER);
            attrs.setScale(1.0);
            attrs.setLabelColor(mt0TestMode ? "ff4d48e5" : "ffffffff");
            return attrs;
        });
    }

    private static PointPlacemarkAttributes getOrCreateNadirAttributes(Color color) {
        return NADIR_ATTR_CACHE.computeIfAbsent(color.getRGB(), key -> {
            BufferedImage icon = createNadirMarkerIcon(new Color(key, true));
            PointPlacemarkAttributes attrs = new PointPlacemarkAttributes();
            attrs.setImage(icon);
            attrs.setImageAddress("sbas-nadir-" + Integer.toHexString(key));
            attrs.setImageOffset(Offset.CENTER);
            attrs.setScale(1.0);
            return attrs;
        });
    }

    private static PointPlacemarkAttributes getOrCreateRimsAttributes(Color color) {
        return RIMS_ATTR_CACHE.computeIfAbsent(color.getRGB(), key -> {
            BufferedImage icon = createRimsIcon(new Color(key, true));
            PointPlacemarkAttributes attrs = new PointPlacemarkAttributes();
            attrs.setImage(icon);
            attrs.setImageAddress("sbas-rims-" + Integer.toHexString(key));
            attrs.setImageOffset(Offset.CENTER);
            attrs.setScale(1.0);
            return attrs;
        });
    }

    private static PointPlacemarkAttributes getOrCreateIgpAttributes(Color color) {
        return IGP_ATTR_CACHE.computeIfAbsent(color.getRGB(), key -> {
            BufferedImage icon = createIgpIcon(new Color(key, true));
            PointPlacemarkAttributes attrs = new PointPlacemarkAttributes();
            attrs.setImage(icon);
            attrs.setImageAddress("sbas-igp-" + Integer.toHexString(key));
            attrs.setImageOffset(Offset.CENTER);
            attrs.setScale(1.0);
            return attrs;
        });
    }

    private static BufferedImage createGeoDiamondIcon(Color ringColor, boolean mt0TestMode) {
        int size = 20;
        double c = size * 0.5;
        double r = 6.5;
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            Path2D.Double diamond = new Path2D.Double();
            diamond.moveTo(c, c - r);
            diamond.lineTo(c + r, c);
            diamond.lineTo(c, c + r);
            diamond.lineTo(c - r, c);
            diamond.closePath();

            g.setStroke(new BasicStroke(3.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.setColor(PIN_OUTLINE);
            g.draw(diamond);

            g.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.setColor(ringColor);
            g.draw(diamond);

            if (mt0TestMode) {
                g.setStroke(new BasicStroke(3.0f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.setColor(PIN_OUTLINE);
                g.drawLine((int) Math.round(c - r), (int) Math.round(c + r),
                        (int) Math.round(c + r), (int) Math.round(c - r));
                g.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.setColor(COLOR_ALERT_RED);
                g.drawLine((int) Math.round(c - r), (int) Math.round(c + r),
                        (int) Math.round(c + r), (int) Math.round(c - r));
            }
        } finally {
            g.dispose();
        }
        return img;
    }

    private static BufferedImage createNadirMarkerIcon(Color ringColor) {
        int size = 12;
        double c = size * 0.5;
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setStroke(new BasicStroke(2.2f));
            g.setColor(PIN_OUTLINE);
            g.draw(new Ellipse2D.Double(c - 3.5, c - 3.5, 7.0, 7.0));
            g.setStroke(new BasicStroke(1.3f));
            g.setColor(ringColor);
            g.draw(new Ellipse2D.Double(c - 3.5, c - 3.5, 7.0, 7.0));
            g.fill(new Ellipse2D.Double(c - 1.2, c - 1.2, 2.4, 2.4));
        } finally {
            g.dispose();
        }
        return img;
    }

    private static BufferedImage createRimsIcon(Color fillColor) {
        int size = 10;
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            Rectangle2D.Double sq = new Rectangle2D.Double(2.0, 2.0, 6.0, 6.0);
            g.setColor(fillColor);
            g.fill(sq);
            g.setStroke(new BasicStroke(1.2f));
            g.setColor(PIN_OUTLINE);
            g.draw(sq);
        } finally {
            g.dispose();
        }
        return img;
    }

    private static BufferedImage createIgpIcon(Color fillColor) {
        int size = 8;
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setColor(PIN_OUTLINE);
            g.fillRect(1, 1, 6, 6);
            g.setColor(fillColor);
            g.fillRect(2, 2, 4, 4);
        } finally {
            g.dispose();
        }
        return img;
    }

    static String formatProvenanceBadgeText(
            GnssSbasService svc,
            SbasProvenance prov,
            SbasAlertLimitProfile profile,
            long simEpochMillis) {
        SbasSystem sys = svc != null ? svc.getSelectedSystem() : null;
        String sysLabel = sys != null ? sys.displayName() : "All SBAS";
        SbasAlertLimitProfile effProfile = profile != null ? profile : SbasAlertLimitProfile.LPV_200;
        long badgeUtc = prov.activeEpochMillis() > 0
                ? prov.activeEpochMillis()
                : (svc != null && svc.getActiveEpochMillis() > 0 ? svc.getActiveEpochMillis() : simEpochMillis);
        String utcStr = badgeUtc > 0
                ? UTC_EPOCH_FMT.format(Instant.ofEpochMilli(badgeUtc))
                : "No epoch";
        String line1 = "SBAS (" + sysLabel + " \u2022 " + effProfile.displayName() + ") \u2022 " + utcStr;
        String line2 = prov.mapBadgeSummary();
        return line1 + "\n" + line2;
    }

    private static ScreenAnnotation createProvenanceAnnotation(String text, SbasProvenance prov) {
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
            boolean hasConstellationLegend = false;
            boolean hasIonosphereBadge = false;
            for (Layer l : dc.getModel().getLayers()) {
                if (l instanceof GnssConstellationLayer cl && cl.isEnabled() && cl.getLegendAnnotation() != null) {
                    hasConstellationLegend = true;
                } else if (l instanceof IonosphereHeatmapLayer ihl
                        && ihl.isEnabled() && ihl.getProvenanceAnnotation() != null) {
                    hasIonosphereBadge = true;
                }
            }
            if (hasConstellationLegend) {
                yOffset += CONSTELLATION_LEGEND_STACK_OFFSET_Y;
            }
            if (hasIonosphereBadge) {
                yOffset += IONOSPHERE_BADGE_STACK_OFFSET_Y;
            }
        }
        int drawableH = safeDrawableHeight(dc);
        if (drawableH > 80) {
            yOffset = Math.min(yOffset, Math.max(BADGE_MARGIN_Y, drawableH - 56));
        }
        badge.setScreenPoint(new Point(BADGE_MARGIN_X + (width + 1) / 2, yOffset));
    }

    private static int safeDrawableHeight(DrawContext dc) {
        if (dc == null || dc.getGLContext() == null) {
            return 0;
        }
        try {
            return dc.getDrawableHeight();
        } catch (RuntimeException ignored) {
            return 0;
        }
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

    private static double normalizeLon180(double lonDeg) {
        double wrapped = ((lonDeg + 180.0) % 360.0 + 360.0) % 360.0 - 180.0;
        if (wrapped == -180.0 && lonDeg > 0.0) {
            return 180.0;
        }
        return wrapped;
    }

    private static final class WeakSbasListener implements SbasListener {
        private final WeakReference<ViewCoordinator> coordinatorRef;
        private final WeakReference<GnssSbasService> serviceRef;

        WeakSbasListener(ViewCoordinator coordinator, GnssSbasService service) {
            this.coordinatorRef = new WeakReference<>(coordinator);
            this.serviceRef = new WeakReference<>(service);
        }

        private ViewCoordinator resolveOrUnregister() {
            ViewCoordinator coordinator = coordinatorRef.get();
            if (coordinator == null) {
                GnssSbasService svc = serviceRef.get();
                if (svc != null) {
                    svc.removeListener(this);
                }
                return null;
            }
            return coordinator;
        }

        @Override
        public void onSbasDataChanged() {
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
        public void onSbasStatusMessage(String message, boolean isWarning) {
            resolveOrUnregister();
        }
    }

    /**
     * Weak-reference coordinator binding a 3D panel's {@link WorldWindow} and
     * {@link SbasAugmentationLayer} to {@link GnssSbasService} without pinning closed 3D windows
     * in memory.
     */
    public static final class ViewCoordinator {
        private final Object stateLock = new Object();
        private final WeakReference<WorldWindow> wwdRef;
        private final WeakReference<SbasAugmentationLayer> layerRef;
        private GnssSbasService service;
        private SbasListener listener;
        private long lastSimEpochMillis;

        public ViewCoordinator(WorldWindow wwd, SbasAugmentationLayer layer, long initialSimEpochMillis) {
            Objects.requireNonNull(wwd, "wwd");
            Objects.requireNonNull(layer, "layer");
            this.wwdRef = new WeakReference<>(wwd);
            this.layerRef = new WeakReference<>(layer);
            this.lastSimEpochMillis = initialSimEpochMillis;
        }

        public GnssSbasService getGnssSbasService() {
            synchronized (stateLock) {
                return service;
            }
        }

        public void setGnssSbasService(GnssSbasService service) {
            SbasAugmentationLayer layer = layerRef.get();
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
                    layer.setSbasServiceInternal(service, false);
                }
                if (service != null) {
                    this.listener = new WeakSbasListener(this, service);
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

        public boolean isShowSbasAugmentation() {
            SbasAugmentationLayer layer = layerRef.get();
            return layer != null && layer.isEnabled();
        }

        public void setShowSbasAugmentation(boolean enabled) {
            SbasAugmentationLayer layer = layerRef.get();
            WorldWindow wwd = wwdRef.get();
            if (layer == null) {
                return;
            }
            long epoch;
            synchronized (stateLock) {
                epoch = this.lastSimEpochMillis;
            }
            layer.setEnabled(enabled, epoch);
            if (wwd != null) {
                wwd.redraw();
            }
        }

        public void refreshSbasAugmentation() {
            SbasAugmentationLayer layer = layerRef.get();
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

        public void refreshForMjd(double mjd) {
            long simEpochMillis = LaunchSitesLayer.mjdToEpochMillis(mjd);
            synchronized (stateLock) {
                this.lastSimEpochMillis = simEpochMillis;
            }
        }

        public void dispose() {
            setGnssSbasService(null);
        }

        void onServiceStateChanged() {
            SbasAugmentationLayer layer = layerRef.get();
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
