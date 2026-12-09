/*
 * J3DEarthPanel.java
 * =====================================================================
 *   This file is part of JSatTrak.
 *
 *   Copyright 2007-2013 Shawn E. Gano
 *   
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *   
 *       http://www.apache.org/licenses/LICENSE-2.0
 *   
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 * =====================================================================
 *
 * Created on October 21, 2007, 8:15 PM
 */
package jsattrak.gui;

import gov.nasa.worldwind.Configuration;
import jsattrak.objects.GroundStation;
import gov.nasa.worldwind.Model;
import gov.nasa.worldwind.WorldWind;
import gov.nasa.worldwind.WorldWindow;
import gov.nasa.worldwind.avlist.AVKey;
import gov.nasa.worldwind.awt.AWTInputHandler;
import gov.nasa.worldwind.awt.WorldWindowGLCanvas;
import gov.nasa.worldwind.event.PositionEvent;
import gov.nasa.worldwind.event.PositionListener;
import gov.nasa.worldwindx.examples.WMSLayersPanel;
import gov.nasa.worldwind.examples.sunlight.AtmosphereLayer;
import gov.nasa.worldwind.examples.sunlight.LensFlareLayer;
import gov.nasa.worldwind.examples.sunlight.RectangularNormalTessellator;
import gov.nasa.worldwind.examples.sunlight.SunPositionProvider;
import gov.nasa.worldwind.geom.Angle;
import gov.nasa.worldwind.geom.LatLon;
import gov.nasa.worldwind.geom.Position;
import gov.nasa.worldwind.geom.Vec4;
import gov.nasa.worldwind.layers.CompassLayer;
import gov.nasa.worldwind.layers.Earth.CountryBoundariesLayer;
import gov.nasa.worldwind.layers.Earth.USGSUrbanAreaOrtho;
import gov.nasa.worldwind.layers.Layer;
import gov.nasa.worldwind.layers.LayerList;
import gov.nasa.worldwind.layers.Earth.OSMCycleMapLayer;
import gov.nasa.worldwind.layers.Earth.OSMMapnikLayer;
import gov.nasa.worldwind.layers.RenderableLayer;
import gov.nasa.worldwind.layers.SkyGradientLayer;
import gov.nasa.worldwind.layers.StarsLayer;
import gov.nasa.worldwind.layers.TerrainProfileLayer;
import gov.nasa.worldwind.layers.TiledImageLayer;
import gov.nasa.worldwind.layers.ViewControlsLayer;
import gov.nasa.worldwind.layers.ViewControlsSelectListener;
import gov.nasa.worldwind.layers.WorldMapLayer;
import gov.nasa.worldwind.layers.placename.PlaceNameLayer;
import gov.nasa.worldwind.render.Polyline;
import gov.nasa.worldwind.util.StatusBar;
import gov.nasa.worldwind.view.orbit.BasicOrbitView;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.GraphicsEnvironment;
import java.awt.GridLayout;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Robot;
import java.awt.Toolkit;
import java.awt.event.ActionEvent;
import java.awt.image.BufferedImage;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.io.File;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Hashtable;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JRootPane;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.UIManager;
import javax.swing.border.TitledBorder;
import javax.swing.event.ChangeEvent;
import javax.swing.event.ChangeListener;
import jsattrak.awareness.LiveAwarenessService;
import jsattrak.awareness.gnss.GnssAwarenessService;
import jsattrak.coverage.CoverageAnalyzer;
import jsattrak.objects.AbstractSatellite;
import jsattrak.utilities.ECEFModelRenderable;
import jsattrak.awareness.gnss.geometry.GnssGeometryService;
import jsattrak.awareness.gnss.ionosphere.GnssIonosphereService;
import jsattrak.awareness.gnss.sbas.GnssSbasService;
import jsattrak.awareness.gnss.stations.GnssStationService;
import jsattrak.utilities.J3DEarthComponent;
import jsattrak.utilities.OrbitModelRenderable;
import name.gano.file.SaveImageFile;
import name.gano.swingx.fullscreen.ToggleFullscreen;
import name.gano.worldwind.WwjUtils;
import name.gano.worldwind.geom.ECIRadialGrid;
import name.gano.worldwind.layers.Earth.CoverageRenderableLayer;
import name.gano.worldwind.layers.Earth.ECEFRenderableLayer;
import name.gano.worldwind.layers.Earth.ECIRenderableLayer;
import name.gano.worldwind.layers.Earth.EcefTimeDepRenderableLayer;
import name.gano.worldwind.layers.Earth.GnssConstellationLayer;
import name.gano.worldwind.layers.Earth.GnssDopHeatmapLayer;
import name.gano.worldwind.layers.Earth.GnssStationsLayer;
import name.gano.worldwind.layers.Earth.GroundStationHudLayer;
import name.gano.worldwind.layers.Earth.IonosphereHeatmapLayer;
import name.gano.worldwind.layers.Earth.LaunchSitesLayer;
import name.gano.worldwind.layers.Earth.SbasAugmentationLayer;
import name.gano.worldwind.sunshader.CustomSunPositionProvider;
import name.gano.worldwind.view.AutoClipBasicOrbitView;
import name.gano.worldwind.view.BasicModelView3;
import name.gano.worldwind.view.BasicModelViewInputHandler3;
import name.gano.worldwind.view.GroundStationToSatView;
import name.gano.worldwind.view.GroundStationViewInputHandler;

/**
 *
 * @author  Shawn
 */
public class J3DEarthPanel extends javax.swing.JPanel implements J3DEarthComponent
{

    private WorldWindowGLCanvas wwd; //WorldWindowGLCanvas wwd; or WorldWindowGLJPanel if an internal window

    JDialog parent; // parent dialog
//    private boolean internalWindow;
//    JInternalFrame parentInternal; // parent dialog
//    JDialog parentExternal; // parent dialog

    StatusBar statusBar;
    
    ECIRenderableLayer eciLayer; // ECI layer for plotting in ECI coordinates
    ECEFRenderableLayer ecefLayer; // ECEF layer for plotting in ECEF coordinates
    EcefTimeDepRenderableLayer timeDepLayer;
    OrbitModelRenderable orbitModel; // renderable object for plotting
    ECEFModelRenderable ecefModel;
    // terrain profile layer
    TerrainProfileLayer terrainProfileLayer;
    
    CoverageRenderableLayer cel;
    
    private boolean viewModeECI = true; // view mode - ECI (true) or ECEF (false)
    
    // Web Map Servers
    private static final String[] servers = new String[]{
            "http://neowms.sci.gsfc.nasa.gov/wms/wms",
            "http://mapserver.flightgear.org/cgi-bin/landcover",
            "http://wms.jpl.nasa.gov/wms.cgi",
            "http://labs.metacarta.com/wms/vmap0",

    };
    
    
    // parent app
    private JSatTrak app; // used to force repaints
    // Star layer - for rotation if in ECI
    StarsLayer starsLayer;
    Hashtable<String, AbstractSatellite> satHash;
    Hashtable<String, GroundStation> gsHash;
        
    
    // options 
    private String terrainProfileSat = "";
    private double terrainProfileLongSpan = 10.0;
    
    // view mode options
    private boolean modelViewMode = false; // default false
    private String modelViewString = ""; // to hold name of satellite to view when modelViewMode=true
    private double modelViewNearClip = 10000; // clipping pland for when in Model View mode
    private double modelViewFarClip = 5.0E7;
    private boolean gsToSatViewMode = false;
    private String gsToSatGroundStation = "";
    private String gsToSatSatellite = "";
    private boolean gsToSatClampToHorizon = true;
    private boolean gsToSatShowHud = true;
    private GroundStationHudLayer gsHudLayer;
    private LaunchSitesLayer launchSitesLayer;
    private LaunchSitesLayer.ViewCoordinator launchCoordinator;
    private GnssConstellationLayer gnssConstellationLayer;
    private GnssConstellationLayer.ViewCoordinator gnssCoordinator;
    private GnssDopHeatmapLayer gnssDopHeatmapLayer;
    private GnssDopHeatmapLayer.ViewCoordinator gnssDopCoordinator;
    private IonosphereHeatmapLayer ionosphereHeatmapLayer;
    private IonosphereHeatmapLayer.ViewCoordinator ionosphereCoordinator;
    private SbasAugmentationLayer sbasAugmentationLayer;
    private SbasAugmentationLayer.ViewCoordinator sbasCoordinator;
    private GnssStationsLayer gnssStationsLayer;
    private GnssStationsLayer.ViewCoordinator gnssStationsCoordinator;
    private boolean smoothViewChanges = true; // for 3D view smoothing (only is set after model/earth view has been changed -needs to be fixed)
    // near/far clipping plane distances for 3d windows (can effect render speed and if full orbit is shown)
     private double farClippingPlaneDistOrbit = -1;//200000000d; // good out to geo, but slow for LEO, using AutoClipping plane view I made works better
     private double nearClippingPlaneDistOrbit = -1; // -1 value Means auto adjusting

    ViewControlsLayer viewControlsLayer;

    // sun shader
    private RectangularNormalTessellator tessellator;
    private LensFlareLayer lensFlareLayer;
    private AtmosphereLayer atmosphereLayer;
    private SunPositionProvider spp;
    private boolean sunShadingOn = false; // controls if sun shading is used

    // ECI grid
    private ECIRadialGrid eciRadialGrid = new ECIRadialGrid();

    /** Creates new form J3DEarthPanel
     * @param parent
     * @param satHash
     * @param gsHash
     * @param currentMJD
     * @param app 
     */
    public J3DEarthPanel(JDialog parent, Hashtable<String, AbstractSatellite> satHash, Hashtable<String, GroundStation> gsHash, double currentMJD, JSatTrak app)
    {
        this.parent = parent;
        this.app = app;
        this.satHash = satHash;
        this.gsHash = gsHash;
        
        initComponents();

        // set default initial view
        Configuration.setValue(AVKey.INITIAL_LATITUDE, 38.0);
        Configuration.setValue(AVKey.INITIAL_LONGITUDE, -90.0);
        Configuration.setValue(AVKey.INITIAL_ALTITUDE, 1.913445320360136E7);
        Configuration.setValue(AVKey.INITIAL_HEADING, 0.0);
        Configuration.setValue(AVKey.INITIAL_PITCH, 0.0);

        // Use normal/shading tessellator
        // sun shading needs this
        Configuration.setValue(AVKey.TESSELLATOR_CLASS_NAME, RectangularNormalTessellator.class.getName());

        // create WorldWindowGLCanvas
        wwd = new WorldWindowGLCanvas();
        
        // add WWJ to panel
        //
        wwd.setPreferredSize(new java.awt.Dimension(600, 400));
        this.add(wwd, java.awt.BorderLayout.CENTER);
        //wwd.setModel(new BasicModel());

        // turn network loading off -- this is a global switch
        //gov.nasa.worldwind.WorldWind.getNetworkStatus().setOfflineMode(true);

        Model m = (Model) WorldWind.createConfigurationComponent(AVKey.MODEL_CLASS_NAME);
        // m.setLayers(layerList);
        m.setShowWireframeExterior(false);
        m.setShowWireframeInterior(false);
        m.setShowTessellationBoundingVolumes(false);
        
        // add political boundary layer
        m.getLayers().add(new CountryBoundariesLayer());
        // open maps
        OSMMapnikLayer ol = new OSMMapnikLayer();
        ol.setEnabled(false);  // off by default
        m.getLayers().add(ol);
        OSMCycleMapLayer ol2 = new OSMCycleMapLayer();
        ol2.setEnabled(false);  // off by default
        m.getLayers().add(ol2);

         // Add view controls layer and select listener - New in WWJ V0.6
        viewControlsLayer = new ViewControlsLayer();
        viewControlsLayer.setLayout(AVKey.VERTICAL); // VOTD change from LAYOUT_VERTICAL (9/june/09)
        viewControlsLayer.setScale(6/10d);
        viewControlsLayer.setPosition(AVKey.SOUTHEAST); // put it on the right side
        viewControlsLayer.setLocationOffset( new Vec4(15,35,0,0));
        viewControlsLayer.setEnabled(true); // turn off by default
        m.getLayers().add(viewControlsLayer);
        //insertBeforeCompass(wwd, viewControlsLayer);
        //getLayerPanel().update(wwd);
        this.getWwd().addSelectListener(new ViewControlsSelectListener(wwd, viewControlsLayer));

        // set default layer visabiliy
        for (Layer layer : m.getLayers())
        {
            if (layer instanceof TiledImageLayer)
            {
                ((TiledImageLayer) layer).setDrawTileBoundaries(false);
            }
            if (layer instanceof CompassLayer)
            {
                ((CompassLayer) layer).setShowTilt(true);
                ((CompassLayer) layer).setEnabled(false);
            }
            if (layer instanceof PlaceNameLayer)
            {
                ((PlaceNameLayer) layer).setEnabled(false); // off
            }
            if (layer instanceof WorldMapLayer)
            {
                ((WorldMapLayer) layer).setEnabled(false); // off
            }
            if (layer instanceof USGSUrbanAreaOrtho)
            {
                ((USGSUrbanAreaOrtho) layer).setEnabled(false); // off
            }
            // save star layer
            if (layer instanceof StarsLayer)
            {
                starsLayer = (StarsLayer) layer;
            }
            if(layer instanceof CountryBoundariesLayer)
            {
                ((CountryBoundariesLayer) layer).setEnabled(false); // off by default
            }
        } // for layers


        wwd.setModel(m);

        // Coverage Data Layer
        cel = new CoverageRenderableLayer(app.getCoverageAnalyzer());
        //cel.setEnabled(false); // off by default
        m.getLayers().add(cel); // add Layer

        // add EcefTimeDepRenderableLayer layer
        timeDepLayer = new EcefTimeDepRenderableLayer(currentMJD,app);
        m.getLayers().add(timeDepLayer);
        
        // add ECI Layer -- FOR SOME REASON IF BEFORE EFEF and turned off ECEF Orbits don't show up!! Coverage effecting this too, strange
        eciLayer = new ECIRenderableLayer(currentMJD); // create ECI layer
        orbitModel = new OrbitModelRenderable(satHash, wwd.getModel().getGlobe());
        eciLayer.addRenderable(orbitModel); // add renderable object
        eciLayer.setCurrentMJD(currentMJD); // update time again after adding renderable
        m.getLayers().add(eciLayer); // add ECI Layer
        eciLayer.addRenderable(eciRadialGrid); // add grid (optional if it is on or not)

        // add ECEF Layer
        ecefLayer = new ECEFRenderableLayer(); // create ECEF layer
        ecefModel = new ECEFModelRenderable(satHash, gsHash, wwd.getModel().getGlobe());
        ecefLayer.addRenderable(ecefModel); // add renderable object
        m.getLayers().add(ecefLayer); // add ECI Layer

        // add Ground Station to Sat HUD Layer
        gsHudLayer = new GroundStationHudLayer();
        gsHudLayer.setEnabled(false);
        m.getLayers().add(gsHudLayer);
        
        // add terrain profile layer
        terrainProfileLayer = new TerrainProfileLayer();
        m.getLayers().add(terrainProfileLayer); // add ECI Layer
        terrainProfileLayer.setEventSource(this.getWwd());
        
        // ini start and end - to avoid null calculations
        terrainProfileLayer.setStartLatLon(LatLon.fromDegrees(0.0, 0.0));
        terrainProfileLayer.setEndLatLon(LatLon.fromDegrees(50.0, 50.0));
        
        terrainProfileLayer.setFollow( TerrainProfileLayer.FOLLOW_NONE );
        terrainProfileLayer.setEnabled( false ); // off by default
        
        RenderableLayer latLongLinesLayer = createLatLongLinesLayer();
        latLongLinesLayer.setName("Lat/Long Lines");
        latLongLinesLayer.setEnabled(false);
        //insertBeforeCompass(this.getWwd(), latLongLinesLayer);
        m.getLayers().add(latLongLinesLayer); // add ECI Layer

        // Add DOP and ionosphere heatmaps beneath ground sites & GNSS satellites so markers stay sharp
        gnssDopHeatmapLayer = new GnssDopHeatmapLayer(null);
        m.getLayers().add(gnssDopHeatmapLayer);
        gnssDopCoordinator = new GnssDopHeatmapLayer.ViewCoordinator(
                wwd,
                gnssDopHeatmapLayer,
                LaunchSitesLayer.mjdToEpochMillis(currentMJD));

        ionosphereHeatmapLayer = new IonosphereHeatmapLayer(null);
        m.getLayers().add(ionosphereHeatmapLayer);
        ionosphereCoordinator = new IonosphereHeatmapLayer.ViewCoordinator(
                wwd,
                ionosphereHeatmapLayer,
                LaunchSitesLayer.mjdToEpochMillis(currentMJD));

        sbasAugmentationLayer = new SbasAugmentationLayer(null);
        m.getLayers().add(sbasAugmentationLayer);
        sbasCoordinator = new SbasAugmentationLayer.ViewCoordinator(
                wwd,
                sbasAugmentationLayer,
                LaunchSitesLayer.mjdToEpochMillis(currentMJD));

        launchSitesLayer = new LaunchSitesLayer(null);
        m.getLayers().add(launchSitesLayer);
        launchCoordinator = new LaunchSitesLayer.ViewCoordinator(
                wwd,
                launchSitesLayer,
                LaunchSitesLayer.mjdToEpochMillis(currentMJD));

        gnssConstellationLayer = new GnssConstellationLayer(null);
        m.getLayers().add(gnssConstellationLayer);
        gnssCoordinator = new GnssConstellationLayer.ViewCoordinator(
                wwd,
                gnssConstellationLayer,
                LaunchSitesLayer.mjdToEpochMillis(currentMJD));

        gnssStationsLayer = new GnssStationsLayer(null);
        m.getLayers().add(gnssStationsLayer);
        gnssStationsCoordinator = new GnssStationsLayer.ViewCoordinator(
                wwd,
                gnssStationsLayer);
        
        // add the WWJ status bar at the bottom
        statusBar = new StatusBar();
        this.add(statusBar, java.awt.BorderLayout.PAGE_END);
        statusBar.setEventSource(wwd);
        
        // if ECI update star field rotation
        // update star field based on date (any mode)
//        if(viewModeECI)
//        {
            starsLayer.setLongitudeOffset(Angle.fromDegrees(-eciLayer.getRotateECIdeg()));
//        }

          // SUN SHADING -------------

        // set the sun provider to the shader
        spp = new CustomSunPositionProvider(app.getSun());

        // Replace sky gradient with this atmosphere layer when using sun shading
        this.atmosphereLayer = new AtmosphereLayer();

        // Add lens flare layer
        this.lensFlareLayer = LensFlareLayer.getPresetInstance(LensFlareLayer.PRESET_BOLD);
        this.getWwd().getModel().getLayers().add(this.lensFlareLayer);

        // Get tessellator
        this.tessellator = (RectangularNormalTessellator)getWwd().getModel().getGlobe().getTessellator();
        // set default colors for shading
        //this.tessellator.setLightColor(Color.WHITE); //this.colorButton.getBackground());
        //this.tessellator.setAmbientColor(Color.BLACK); //this.ambientButton.getBackground());
        this.tessellator.setAmbientColor(new Color(0.50f, 0.50f, 0.50f));

        // Add position listener to update light direction relative to the eye
        getWwd().addPositionListener(new PositionListener()
        {
            Vec4 eyePoint;

            public void moved(PositionEvent event)
            {
                if(eyePoint == null || eyePoint.distanceTo3(getWwd().getView().getEyePoint()) > 1000)
                {
                    update(true);
                    eyePoint = getWwd().getView().getEyePoint();
                    if (launchCoordinator != null)
                    {
                        launchCoordinator.onViewMoved();
                    }
                    if (gnssStationsCoordinator != null)
                    {
                        gnssStationsCoordinator.onViewMoved();
                    }
                }
            }
        });

        setSunShadingOn(true); // enable sun shading by default
        // END Sun Shading -------------

        // correct clipping plane -- so entire orbits are shown - maybe make variable?
        setupView(); // setup needed viewing specs and use of AutoClipBasicOrbitView

    } // constructor

    // Update worldwind wun shading
    private void update(boolean redraw)
    {
        if(sunShadingOn) //this.enableCheckBox.isSelected())
        {
            // Compute Sun position according to current date and time
            LatLon sunPos = spp.getPosition();
            Vec4 sun = getWwd().getModel().getGlobe().computePointFromPosition(new Position(sunPos, 0)).normalize3();

            Vec4 light = sun.getNegative3();
            this.tessellator.setLightDirection(light);
            this.lensFlareLayer.setSunDirection(sun);
            this.atmosphereLayer.setSunDirection(sun);

            // Redraw if needed
            if(redraw)
            {
                this.getWwd().redraw();
            }
        } // if sun Shading
        
    } // update - for sun shading

    public void setSunShadingOn(boolean useSunShading)
    {
        if(useSunShading == sunShadingOn)
        {
            return; // nothing to do
        }

        sunShadingOn = useSunShading;

        if(sunShadingOn)
        {
            // enable shading - use special atmosphere
            for(int i = 0; i < this.getWwd().getModel().getLayers().size(); i++)
            {
                Layer l = this.getWwd().getModel().getLayers().get(i);
                if(l instanceof SkyGradientLayer)
                {
                    this.getWwd().getModel().getLayers().set(i, this.atmosphereLayer);
                }
            }
        }
        else
        {
            // disable shading
            // Turn off lighting
            this.tessellator.setLightDirection(null);
            this.lensFlareLayer.setSunDirection(null);
            this.atmosphereLayer.setSunDirection(null);

            // use standard atmosphere
            for(int i = 0; i < this.getWwd().getModel().getLayers().size(); i++)
            {
                Layer l = this.getWwd().getModel().getLayers().get(i);
                if(l instanceof AtmosphereLayer)
                {
                    this.getWwd().getModel().getLayers().set(i, new SkyGradientLayer());
                }
            }
            
        } // if/else shading

        this.update(true); // redraw
    } // setSunShadingOn

    public boolean isSunShadingOn()
    {
        return sunShadingOn;
    }

     /**
     * set the ambient light level for sun shading
     * @param level 0-100
     */
    public void setAmbientLightLevel(int level)
    {
        this.tessellator.setAmbientColor(new Color(level/100.0f,level/100.0f,level/100.0f) );

        this.update(true);
    }

    /**
     *
     * @return ambient light level 0-100
     */
    public int getAmbientLightLevel()
    {
        return (int) Math.round( 100.0*this.tessellator.getAmbientColor().getRed()/255.0 );
    }

    /**
     * if lens flair rendering is enabeled
     * @return
     */
    public boolean isLensFlareEnabled()
    {
        return lensFlareLayer.isEnabled();
    }

    /**
     * Set if the lens flair and sun are rendered if sun shading is enabeled
     * @param enabled
     */
    public void setLensFlare(boolean enabled)
    {
        lensFlareLayer.setEnabled(enabled);
    }

    private RenderableLayer createLatLongLinesLayer()
    {
        RenderableLayer shapeLayer = new RenderableLayer();

            // Generate meridians
            ArrayList<Position> positions = new ArrayList<Position>(3);
            double height = 30e3; // 10e3 default
            for (double lon = -180; lon < 180; lon += 10)
            {
                Angle longitude = Angle.fromDegrees(lon);
                positions.clear();
                positions.add(new Position(Angle.NEG90, longitude, height));
                positions.add(new Position(Angle.ZERO, longitude, height));
                positions.add(new Position(Angle.POS90, longitude, height));
                Polyline polyline = new Polyline(positions);
                polyline.setFollowTerrain(false);
                polyline.setNumSubsegments(30);
                
                if(lon == -180 || lon == 0)
                {
                    polyline.setColor(new Color(1f, 1f, 0f, 0.5f)); // yellow
                }
                else
                {
                    polyline.setColor(new Color(1f, 1f, 1f, 0.5f));
                }
                
                shapeLayer.addRenderable(polyline);
            }

            // Generate parallels
            for (double lat = -80; lat < 90; lat += 10)
            {
                Angle latitude = Angle.fromDegrees(lat);
                positions.clear();
                positions.add(new Position(latitude, Angle.NEG180, height));
                positions.add(new Position(latitude, Angle.ZERO, height));
                positions.add(new Position(latitude, Angle.POS180, height));
                Polyline polyline = new Polyline(positions);
                polyline.setPathType(Polyline.LINEAR);
                polyline.setFollowTerrain(false);
                polyline.setNumSubsegments(30);
                
                if(lat == 0)
                {
                    polyline.setColor(new Color(1f, 1f, 0f, 0.5f));
                }
                else
                {
                    polyline.setColor(new Color(1f, 1f, 1f, 0.5f));
                }
                
                shapeLayer.addRenderable(polyline);
            }

            return shapeLayer;
    }

    /** This method is called from within the constructor to
     * initialize the form.
     * WARNING: Do NOT modify this code. The content of this method is
     * always regenerated by the Form Editor.
     */
    // <editor-fold defaultstate="collapsed" desc="Generated Code">//GEN-BEGIN:initComponents
    private void initComponents() {

        jToolBar1 = new javax.swing.JToolBar();
        viewPropButton = new javax.swing.JButton();
        globeLayersButton = new javax.swing.JButton();
        wmsButton = new javax.swing.JButton();
        terrainProfileButton = new javax.swing.JButton();
        screenCaptureButton = new javax.swing.JButton();
        genMovieButton = new javax.swing.JButton();
        fullScreenButton = new javax.swing.JButton();
        wwjPanel = new javax.swing.JPanel();
        jPanel2 = new javax.swing.JPanel();

        setMinimumSize(new java.awt.Dimension(50, 50));
        setPreferredSize(new java.awt.Dimension(50, 50));
        setLayout(new java.awt.BorderLayout());

        jToolBar1.setFloatable(false);
        jToolBar1.setRollover(true);

        viewPropButton.setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/other/eye24.png"))); // NOI18N
        viewPropButton.setToolTipText("View Properties"); // NOI18N
        viewPropButton.setFocusable(false);
        viewPropButton.setHorizontalTextPosition(javax.swing.SwingConstants.CENTER);
        viewPropButton.setVerticalTextPosition(javax.swing.SwingConstants.BOTTOM);
        viewPropButton.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                viewPropButtonActionPerformed(evt);
            }
        });
        jToolBar1.add(viewPropButton);

        globeLayersButton.setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/other/applications-internet.png"))); // NOI18N
        globeLayersButton.setToolTipText("Globe Layers"); // NOI18N
        globeLayersButton.setFocusable(false);
        globeLayersButton.setHorizontalTextPosition(javax.swing.SwingConstants.CENTER);
        globeLayersButton.setVerticalTextPosition(javax.swing.SwingConstants.BOTTOM);
        globeLayersButton.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                globeLayersButtonActionPerformed(evt);
            }
        });
        jToolBar1.add(globeLayersButton);

        wmsButton.setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/other/folder-remote.png"))); // NOI18N
        wmsButton.setToolTipText("Manage Web Map Services"); // NOI18N
        wmsButton.setFocusable(false);
        wmsButton.setHorizontalTextPosition(javax.swing.SwingConstants.CENTER);
        wmsButton.setVerticalTextPosition(javax.swing.SwingConstants.BOTTOM);
        wmsButton.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                wmsButtonActionPerformed(evt);
            }
        });
        jToolBar1.add(wmsButton);

        terrainProfileButton.setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/gnome_2_18/stock_chart-autoformat.png"))); // NOI18N
        terrainProfileButton.setToolTipText("Terrain Profiler"); // NOI18N
        terrainProfileButton.setFocusable(false);
        terrainProfileButton.setHorizontalTextPosition(javax.swing.SwingConstants.CENTER);
        terrainProfileButton.setVerticalTextPosition(javax.swing.SwingConstants.BOTTOM);
        terrainProfileButton.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                terrainProfileButtonActionPerformed(evt);
            }
        });
        jToolBar1.add(terrainProfileButton);

        screenCaptureButton.setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/gnome_2_18/applets-screenshooter22.png"))); // NOI18N
        screenCaptureButton.setToolTipText("Screenshot"); // NOI18N
        screenCaptureButton.setFocusable(false);
        screenCaptureButton.setHorizontalTextPosition(javax.swing.SwingConstants.CENTER);
        screenCaptureButton.setVerticalTextPosition(javax.swing.SwingConstants.BOTTOM);
        screenCaptureButton.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                screenCaptureButtonActionPerformed(evt);
            }
        });
        jToolBar1.add(screenCaptureButton);

        genMovieButton.setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/other/applications-multimedia.png"))); // NOI18N
        genMovieButton.setToolTipText("Create Movie"); // NOI18N
        genMovieButton.setFocusable(false);
        genMovieButton.setHorizontalTextPosition(javax.swing.SwingConstants.CENTER);
        genMovieButton.setVerticalTextPosition(javax.swing.SwingConstants.BOTTOM);
        genMovieButton.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                genMovieButtonActionPerformed(evt);
            }
        });
        jToolBar1.add(genMovieButton);

        fullScreenButton.setIcon(new javax.swing.ImageIcon(getClass().getResource("/icons/other/view-fullscreen.png"))); // NOI18N
        fullScreenButton.setToolTipText("Fullscreen Mode - press Esc to exit");
        fullScreenButton.setFocusable(false);
        fullScreenButton.setHorizontalTextPosition(javax.swing.SwingConstants.CENTER);
        fullScreenButton.setVerticalTextPosition(javax.swing.SwingConstants.BOTTOM);
        fullScreenButton.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                fullScreenButtonActionPerformed(evt);
            }
        });
        jToolBar1.add(fullScreenButton);

        add(jToolBar1, java.awt.BorderLayout.PAGE_START);

        wwjPanel.setBackground(new java.awt.Color(0, 0, 0));
        wwjPanel.setLayout(new java.awt.BorderLayout());
        add(wwjPanel, java.awt.BorderLayout.CENTER);

        jPanel2.setPreferredSize(new java.awt.Dimension(100, 15));

        javax.swing.GroupLayout jPanel2Layout = new javax.swing.GroupLayout(jPanel2);
        jPanel2.setLayout(jPanel2Layout);
        jPanel2Layout.setHorizontalGroup(
            jPanel2Layout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
            .addGap(0, 400, Short.MAX_VALUE)
        );
        jPanel2Layout.setVerticalGroup(
            jPanel2Layout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
            .addGap(0, 15, Short.MAX_VALUE)
        );

        add(jPanel2, java.awt.BorderLayout.PAGE_END);
    }// </editor-fold>//GEN-END:initComponents
    private void globeLayersButtonActionPerformed(java.awt.event.ActionEvent evt)//GEN-FIRST:event_globeLayersButtonActionPerformed
    {//GEN-HEADEREND:event_globeLayersButtonActionPerformed
        // create globe layers dialog
        String windowName = "Globe Layers";

        JDialog iframe = new JDialog(parent, windowName, false); // parent, title, modal

        //iframe.setContentPane(newPanel);
        Container cp = iframe.getContentPane();

        // get layers on Globe 
        LayerList layerList = wwd.getModel().getLayers();

        // create panel of layers check boxes
        JPanel westContainer = new JPanel(new BorderLayout());
        {
            JPanel westPanel = new JPanel(new GridLayout(0, 1, 0, 10));
            westPanel.setBorder(BorderFactory.createEmptyBorder(9, 9, 9, 9));
            {
                JPanel layersPanel = new JPanel(new GridLayout(0, 1, 0, layerList.size()));
                layersPanel.setBorder(new TitledBorder("Layers"));
                for (Layer currentLayer : layerList)
                {
                    LayerAction la = new LayerAction(currentLayer, currentLayer.isEnabled(), wwd);
                    JCheckBox jcb = new JCheckBox(la);
                    jcb.setSelected(la.selected);
                    layersPanel.add(jcb);
                }
                westPanel.add(layersPanel);
                westContainer.add(westPanel, BorderLayout.NORTH);
            }
        }

        // add layer list to model (for listening)
        wwd.getModel().setLayers(layerList);

        // make scroll pane
        JScrollPane jsp = new JScrollPane(westContainer);
        //jsp.add(westContainer);
        // add to dialog
        cp.add(jsp);

        iframe.setSize(200+50, 350+40);

        Point p = parent.getLocation();
        iframe.setLocation(p.x + 15, p.y + 15);

        setLookandFeel(iframe);

        iframe.setVisible(true);
        
    }//GEN-LAST:event_globeLayersButtonActionPerformed
    private int previousTabIndex = 0;

    private void wmsButtonActionPerformed(java.awt.event.ActionEvent evt)//GEN-FIRST:event_wmsButtonActionPerformed
    {//GEN-HEADEREND:event_wmsButtonActionPerformed
        WMSManagementDialog dialog = new WMSManagementDialog(parent, wwd);
        setLookandFeel(dialog);
        dialog.setVisible(true);
    }//GEN-LAST:event_wmsButtonActionPerformed

    private void screenCaptureButtonActionPerformed(java.awt.event.ActionEvent evt)//GEN-FIRST:event_screenCaptureButtonActionPerformed
    {//GEN-HEADEREND:event_screenCaptureButtonActionPerformed
        createScreenCapture();
    }//GEN-LAST:event_screenCaptureButtonActionPerformed

    private void viewPropButtonActionPerformed(java.awt.event.ActionEvent evt)//GEN-FIRST:event_viewPropButtonActionPerformed
    {//GEN-HEADEREND:event_viewPropButtonActionPerformed
        // create create Sat Settings panel
        JThreeDViewPropPanel newPanel = new JThreeDViewPropPanel(app, this, wwd);

        //String windowName = prop.getName().trim() + " - Settings"; // set name - trim excess spaces
        String windowName = "3D View Settings"; // set name - trim excess spaces

        // create new internal frame window
        JDialog iframe = new JDialog(parent, windowName, false);

        iframe.setContentPane(newPanel); // set contents pane
        iframe.setSize(220+330, 260+65+280); // set size w,h
        
        Point p = this.getLocationOnScreen();
        iframe.setLocation(p.x + 15, p.y + 55);
        
        newPanel.setParentDialog(iframe); // save parent for closing

        setLookandFeel(iframe);
        
        iframe.setVisible(true);
        
            
    }//GEN-LAST:event_viewPropButtonActionPerformed

    private void setLookandFeel(JDialog iframe)
    {
        // set icon
        iframe.setIconImage(Toolkit.getDefaultToolkit().getImage(getClass().getResource("/icons/logo/JOreSatTrak_logo_16.png")));
        ////// SEG 23 March 2009 ///////////////////////////////
        // Check look and feel to see if this JDialog should have a deocrated window
        boolean canBeDecoratedByLAF = UIManager.getLookAndFeel().getSupportsWindowDecorations();
        if(canBeDecoratedByLAF != iframe.isUndecorated())
        {
            //boolean wasVisible = iframe.isVisible();
            //iframe.setVisible(false);
            iframe.dispose();
            if(!canBeDecoratedByLAF) //|| wasOriginallyDecoratedByOS
            {
                // see the java docs under the method
                // JFrame.setDefaultLookAndFeelDecorated(boolean
                // value) for description of these 2 lines:
                iframe.setUndecorated(false);
                iframe.getRootPane().setWindowDecorationStyle(JRootPane.NONE);

            }
            else
            {
                iframe.setUndecorated(true);
                iframe.getRootPane().setWindowDecorationStyle(JRootPane.FRAME);
            }
        }
        ///////////////////////////////// window decoration check
    } // setLookandFeel

    private void genMovieButtonActionPerformed(java.awt.event.ActionEvent evt)//GEN-FIRST:event_genMovieButtonActionPerformed
    {//GEN-HEADEREND:event_genMovieButtonActionPerformed
        JCreateMovieDialog panel = new JCreateMovieDialog(app, false, this, app);
        Point p = this.getLocationOnScreen();
        panel.setLocation(p.x + 15, p.y + 55);
        setLookandFeel(panel);
        panel.setVisible(true);
    }//GEN-LAST:event_genMovieButtonActionPerformed

    private void terrainProfileButtonActionPerformed(java.awt.event.ActionEvent evt)//GEN-FIRST:event_terrainProfileButtonActionPerformed
    {//GEN-HEADEREND:event_terrainProfileButtonActionPerformed
        JTerrainProfileDialog panel = new JTerrainProfileDialog(app, false, app, this);
        Point p = this.getLocationOnScreen();
        panel.setLocation(p.x + 15, p.y + 55);
        setLookandFeel(panel);
        panel.setVisible(true);
}//GEN-LAST:event_terrainProfileButtonActionPerformed

private void fullScreenButtonActionPerformed(java.awt.event.ActionEvent evt) {//GEN-FIRST:event_fullScreenButtonActionPerformed
//Get the default graphics configuration from the graphics environment
		new ToggleFullscreen(GraphicsEnvironment.getLocalGraphicsEnvironment()
				.getDefaultScreenDevice(),wwd, this);
}//GEN-LAST:event_fullScreenButtonActionPerformed

    private WMSLayersPanel addWMSTab(int position, String server, JTabbedPane tabbedPane)
    {
        // Add a server to the tabbed dialog.
        try
        {
            WMSLayersPanel layersPanel = new WMSLayersPanel(wwd, server, new Dimension(200, 200)); // min size
            tabbedPane.add(layersPanel, BorderLayout.CENTER);
            String title = layersPanel.getServerDisplayString();
            tabbedPane.setTitleAt(position, title != null && title.length() > 0 ? title : server);

            // Add a listener to notice wms layer selections and tell the layer panel to reflect the new state.
                // this should only run when layer dialog is open?
            layersPanel.addPropertyChangeListener("LayersPanelUpdated", new PropertyChangeListener()
                    {

                        public void propertyChange(PropertyChangeEvent propertyChangeEvent)
                        {
                        //AppFrame.this.getLayerPanel().update(AppFrame.this.getWwd());
                        }
                    });

            return layersPanel;
        }
        catch (URISyntaxException e)
        {
            JOptionPane.showMessageDialog(null, "Server URL is invalid", "Invalid Server URL",
                    JOptionPane.ERROR_MESSAGE);
            tabbedPane.setSelectedIndex(previousTabIndex);
            return null;
        }
    } // addWMStab
    // Variables declaration - do not modify//GEN-BEGIN:variables
    private javax.swing.JButton fullScreenButton;
    private javax.swing.JButton genMovieButton;
    private javax.swing.JButton globeLayersButton;
    private javax.swing.JPanel jPanel2;
    private javax.swing.JToolBar jToolBar1;
    private javax.swing.JButton screenCaptureButton;
    private javax.swing.JButton terrainProfileButton;
    private javax.swing.JButton viewPropButton;
    private javax.swing.JButton wmsButton;
    private javax.swing.JPanel wwjPanel;
    // End of variables declaration//GEN-END:variables

    public boolean isViewModeECI()
    {
        return viewModeECI;
    }

    public void setViewModeECI(boolean viewModeECI)
    {
        this.viewModeECI = viewModeECI;
        
        // take care of which view mode to use
        if(viewModeECI)
        {
            // update stars
            starsLayer.setLongitudeOffset(Angle.fromDegrees(-eciLayer.getRotateECIdeg()));
        }
        else
        {
            starsLayer.setLongitudeOffset(Angle.fromDegrees(0.0)); // reset to normal
        }
        
    }

    public

    // parent app
    JSatTrak getApp()
    {
        return app;
    }

    public WorldWindow getWwd()
    {
        return wwd;
    }
    
    public int getWwdWidth()
    {
        return wwd.getWidth();
    }
    
    public int getWwdHeight()
    {
        return wwd.getHeight();
    }
    
    public Point getWwdLocationOnScreen()
    {
        return wwd.getLocationOnScreen();
    }

    public String getTerrainProfileSat()
    {
        return terrainProfileSat;
    }

    public void setTerrainProfileSat(String terrainProfileSat)
    {
        this.terrainProfileSat = terrainProfileSat;
    }

    public double getTerrainProfileLongSpan()
    {
        return terrainProfileLongSpan;
    }

    public void setTerrainProfileLongSpan(double terrainProfileLongSpan)
    {
        this.terrainProfileLongSpan = terrainProfileLongSpan;
    }

    public boolean isModelViewMode()
    {
        return modelViewMode;
    }

    public void setModelViewMode(boolean viewMode)
    {
        // see if it is changed?
        if(viewMode == modelViewMode && (!viewMode || !gsToSatViewMode))
        {
            // no change, then do nothing
            return;
        }
        
        // save state
        this.modelViewMode = viewMode;
        if (viewMode)
        {
            this.gsToSatViewMode = false;
        }
        
        // setup correct view
        setupView();
        
    } // setModelViewMode

    public String getModelViewString()
    {
        return modelViewString;
    }

    public void setModelViewString(String modelString)
    {
        // if changed model name and mode view active need to update model
        if(!modelViewString.equalsIgnoreCase(modelString) && modelViewMode)
        {
            this.modelViewString = modelString; // save first
            setupView();
        }
        
        this.modelViewString = modelString;
    }

    @Override
    public boolean isGsToSatViewMode()
    {
        return gsToSatViewMode;
    }

    @Override
    public void setGsToSatViewMode(boolean gsToSatViewMode)
    {
        if (this.gsToSatViewMode == gsToSatViewMode && (!gsToSatViewMode || !modelViewMode))
        {
            return;
        }
        this.gsToSatViewMode = gsToSatViewMode;
        if (gsToSatViewMode)
        {
            this.modelViewMode = false;
        }
        setupView();
    }

    @Override
    public String getGsToSatGroundStation()
    {
        return gsToSatGroundStation;
    }

    @Override
    public void setGsToSatGroundStation(String gsName)
    {
        if (gsName == null)
        {
            gsName = "";
        }
        boolean changed = !this.gsToSatGroundStation.equalsIgnoreCase(gsName);
        this.gsToSatGroundStation = gsName;
        if (changed && gsToSatViewMode)
        {
            setupView();
        }
    }

    @Override
    public String getGsToSatSatellite()
    {
        return gsToSatSatellite;
    }

    @Override
    public void setGsToSatSatellite(String satName)
    {
        if (satName == null)
        {
            satName = "";
        }
        boolean changed = !this.gsToSatSatellite.equalsIgnoreCase(satName);
        this.gsToSatSatellite = satName;
        if (changed && gsToSatViewMode)
        {
            setupView();
        }
    }

    @Override
    public boolean isGsToSatClampToHorizon()
    {
        return gsToSatClampToHorizon;
    }

    @Override
    public void setGsToSatClampToHorizon(boolean clampToHorizon)
    {
        this.gsToSatClampToHorizon = clampToHorizon;
        if (wwd.getView() instanceof GroundStationToSatView)
        {
            ((GroundStationToSatView) wwd.getView()).setClampToHorizon(clampToHorizon);
        }
    }

    @Override
    public boolean isGsToSatShowHud()
    {
        return gsToSatShowHud;
    }

    @Override
    public void setGsToSatShowHud(boolean showHud)
    {
        this.gsToSatShowHud = showHud;
        if (gsHudLayer != null)
        {
            gsHudLayer.setShowHud(showHud);
        }
    }

    public double getModelViewNearClip()
    {
        return modelViewNearClip;
    }

    public void setModelViewNearClip(double modelViewNearClip)
    {
        this.modelViewNearClip = modelViewNearClip;
    }

    public double getModelViewFarClip()
    {
        return modelViewFarClip;
    }

    public void setModelViewFarClip(double modelViewFarClip)
    {
        this.modelViewFarClip = modelViewFarClip;
    }
    
    private void setupView()
    {
        if(modelViewMode == false && gsToSatViewMode == false)
        { // Earth View mode
            if (gsHudLayer != null)
            {
                gsHudLayer.setEnabled(false);
            }
            if (viewControlsLayer != null)
            {
                viewControlsLayer.setEnabled(true);
            }
            AutoClipBasicOrbitView bov = new AutoClipBasicOrbitView();
            wwd.setView(bov);
            
            // remove the rest of the old input handler  (does this need a remove of hover listener? - maybe it is now completely removed?)
            wwd.getInputHandler().setEventSource(null);
            
            AWTInputHandler awth = new AWTInputHandler();
            awth.setEventSource(wwd);
            wwd.setInputHandler(awth);
            awth.setSmoothViewChanges(smoothViewChanges); // FALSE MAKES THE VIEW FAST!! -- MIGHT WANT TO MAKE IT GUI Chooseable
                        
            // change class for inputHandler
            Configuration.setValue(AVKey.INPUT_HANDLER_CLASS_NAME, 
                        AWTInputHandler.class.getName());

            // re-setup control layer handler
            this.getWwd().addSelectListener(new ViewControlsSelectListener(wwd, viewControlsLayer));
            
        } // Earth View mode
        else if (gsToSatViewMode)
        { // Ground Station to Satellite View mode
            this.setViewModeECI(false);

            if (!gsHash.containsKey(gsToSatGroundStation) && !gsHash.isEmpty())
            {
                gsToSatGroundStation = gsHash.keySet().iterator().next();
            }
            if (!satHash.containsKey(gsToSatSatellite) && !satHash.isEmpty())
            {
                gsToSatSatellite = satHash.keySet().iterator().next();
            }

            if (!gsHash.containsKey(gsToSatGroundStation) || !satHash.containsKey(gsToSatSatellite))
            {
                System.out.println("NO Current Ground Station or Satellite Selected, can't switch to GS->Sat Mode: "
                        + gsToSatGroundStation + " -> " + gsToSatSatellite);
                return;
            }

            GroundStation gs = gsHash.get(gsToSatGroundStation);
            AbstractSatellite sat = satHash.get(gsToSatSatellite);

            GroundStationToSatView gsView = new GroundStationToSatView(gs, sat, gsToSatClampToHorizon);

            if (wwd.getInputHandler() instanceof AWTInputHandler)
            {
                ((AWTInputHandler) wwd.getInputHandler()).removeHoverSelectListener();
            }
            else if (wwd.getInputHandler() instanceof BasicModelViewInputHandler3)
            {
                ((BasicModelViewInputHandler3) wwd.getInputHandler()).removeHoverSelectListener();
            }

            wwd.setView(gsView);
            wwd.getInputHandler().setEventSource(null);

            GroundStationViewInputHandler gih = new GroundStationViewInputHandler();
            gih.setEventSource(wwd);
            wwd.setInputHandler(gih);
            gih.setSmoothViewChanges(smoothViewChanges);

            Configuration.setValue(AVKey.INPUT_HANDLER_CLASS_NAME,
                    GroundStationViewInputHandler.class.getName());

            if (gsHudLayer != null)
            {
                gsHudLayer.setShowHud(gsToSatShowHud);
                gsHudLayer.setEnabled(true);
            }
            if (viewControlsLayer != null)
            {
                viewControlsLayer.setEnabled(false);
            }
        }
        else
        { // Model View mode
            if (gsHudLayer != null)
            {
                gsHudLayer.setEnabled(false);
            }
            if (viewControlsLayer != null)
            {
                viewControlsLayer.setEnabled(true);
            }
            // TEST NEW VIEW -- TO MAKE WORK MUST TURN OFF ECI!
            this.setViewModeECI(false);

            if(!satHash.containsKey(modelViewString))
            {
                System.out.println("NO Current Satellite Selected, can't switch to Model Mode: " + modelViewString);
                return;
            }

            AbstractSatellite sat = satHash.get(modelViewString);

            BasicModelView3 bmv = new BasicModelView3(sat);
            
            // remove the old hover listener -- depending on this instance of the input handler class type
            if( wwd.getInputHandler() instanceof AWTInputHandler)
            {
                ((AWTInputHandler) wwd.getInputHandler()).removeHoverSelectListener();
            }
            else if( wwd.getInputHandler() instanceof BasicModelViewInputHandler3)
            {
                ((BasicModelViewInputHandler3) wwd.getInputHandler()).removeHoverSelectListener();
            }
            
            // set view
            wwd.setView(bmv);

            // remove the rest of the old input handler
            wwd.getInputHandler().setEventSource(null);
             
            // add new input handler
            BasicModelViewInputHandler3 mih = new BasicModelViewInputHandler3();
            mih.setEventSource(wwd);
            wwd.setInputHandler(mih);
            
            // view smooth?
            mih.setSmoothViewChanges(smoothViewChanges); // FALSE MAKES THE VIEW FAST!!

            // settings for great closeups!
            bmv.setZoom(900000);
            bmv.setPitch(Angle.fromDegrees(45));
            
            // change class for inputHandler
            Configuration.setValue(AVKey.INPUT_HANDLER_CLASS_NAME, 
                        BasicModelViewInputHandler3.class.getName());

            // re-setup control layer handler
            this.getWwd().addSelectListener(new ViewControlsSelectListener(wwd, viewControlsLayer));
            
        } // model view mode

        if (launchCoordinator != null)
        {
            launchCoordinator.reattachSelectListener();
        }
        if (gnssCoordinator != null)
        {
            gnssCoordinator.reattachSelectListener();
        }
        if (gnssDopCoordinator != null)
        {
            gnssDopCoordinator.reattachPickListener();
        }
        if (gnssStationsCoordinator != null)
        {
            gnssStationsCoordinator.reattachSelectListener();
        }
        
    } // setupView

    /**
     * @return the smoothViewChanges
     */
    public boolean isSmoothViewChanges()
    {
        return smoothViewChanges;
    }

   /**
     * @param smoothViewChanges the smoothViewChanges to set
     */
    @Override
    public void setSmoothViewChanges(boolean smoothViewChanges)
    {
        if(smoothViewChanges == this.smoothViewChanges)
        {
            return; //nothing to do
        }

        this.smoothViewChanges = smoothViewChanges;
        setupView();
    }

    /**
     * @return the eciRadialGrid
     */
    public ECIRadialGrid getEciRadialGrid()
    {
        return eciRadialGrid;
    }
//    public void setWwd(WorldWindowGLCanvas wwd)
//    {
//        this.wwd = wwd;
//    }
    
    // End of variables declaration
    // inner class for layers list
    private static class LayerAction extends AbstractAction
    {

        private Layer layer;
        private boolean selected;
        private WorldWindowGLCanvas wwd;

        public LayerAction(Layer layer, boolean selected, WorldWindowGLCanvas wwd)
        {
            super(layer.getName());
            this.layer = layer;
            this.selected = selected;
            this.layer.setEnabled(this.selected);
            this.wwd = wwd;
        }

        public void actionPerformed(ActionEvent actionEvent)
        {
            if (((JCheckBox) actionEvent.getSource()).isSelected())
            {
                this.layer.setEnabled(true);
            }
            else
            {
                this.layer.setEnabled(false);
            }

            wwd.repaint();
        }
    }  // LayerAction

    public void setMJD(double mjd)
    {
               
        if(viewModeECI)
        {
            // Hmm need to do something to keet the ECI view moving even after user interaction
            // seems to work after you click off globe after messing with it
            // this fixes the problem:
            wwd.getView().stopMovement(); //seems to fix prop in v0.5
            wwd.getView().stopAnimations();
            
            // update rotation of view and Stars
            double theta0 = eciLayer.getRotateECIdeg();

            // UPDATE TIME
            eciLayer.setCurrentMJD(mjd);

            double thetaf = eciLayer.getRotateECIdeg(); // degrees

            // move view

            //Quaternion q0 = ((BasicOrbitView) wwd.getView()).getRotation();
            //Vec4 vec = ((BasicOrbitView) wwd.getView()).getEyePoint();
            
            //Position pos = ((BasicOrbitView) wwd.getView()).getCurrentEyePosition();
            Position pos = ((BasicOrbitView) wwd.getView()).getCenterPosition(); // WORKS
            
            // amount to rotate the globe (degrees) around poles axis
            double rotateEarthDelta = thetaf - theta0; // deg

            //Quaternion q = Quaternion.fromRotationYPR(Angle.fromDegrees(0), Angle.fromDegrees(rotateEarthDelta), Angle.fromDegrees(0.0));
            // rotate the earth around z axis by rotateEarthDelta
            //double[][] rz = MathUtils.R_z(rotateEarthDelta*Math.PI/180);
            //double[] newEyePos = MathUtils.mult(rz, new double[] {vec.x,vec.y,vec.z});
//            Angle newLon = pos.getLongitude().addDegrees(-rotateEarthDelta);
//            Position newPos = new Position(pos.getLatitude(),newLon,pos.getElevation());
            
            //Position newPos = pos.add(new Position(Angle.fromDegrees(0),Angle.fromDegrees(-rotateEarthDelta),0.0));
            Position newPos = pos.add(new Position(Angle.fromDegrees(0),Angle.fromDegrees(-rotateEarthDelta),0.0)); // WORKS
            
            // rotation in 3D space is "added" to the quaternion by quaternion multiplication
//            try // try around it to prevent problems when running the simulation and then opening a new 3D window (this is called before the wwj is initalized)
//            {
                //((BasicOrbitView) wwd.getView()).setRotation(q0.multiply(q));
            // BUG -- ALWATS REORIENTS VIEW TO NORTH UP AND NO TILT!  -- fixed 15  Jul 2008 SEG
                //((BasicOrbitView) wwd.getView()).setEyePosition(newPos);
               ((BasicOrbitView) wwd.getView()).setCenterPosition(newPos); // WORKS  -- fixed 15  Jul 2008 SEG
//            }
//            catch(Exception e)
//            {
//                // do nothing, it will catch up next update
//            }

            // star layer
            starsLayer.setLongitudeOffset(Angle.fromDegrees(-eciLayer.getRotateECIdeg()));
            
        } // if ECI
        else
        {
            // EFEC - just update time
            eciLayer.setCurrentMJD(mjd);
            
            // star layer
            starsLayer.setLongitudeOffset(Angle.fromDegrees(-eciLayer.getRotateECIdeg()));
        }
        
        
        // if needed update terrain profile layer
        if (terrainProfileLayer.isEnabled())
        {
            try
            {
                AbstractSatellite sat = satHash.get(terrainProfileSat);
                double[] lla = sat.getLLA();
                terrainProfileLayer.setStartLatLon(LatLon.fromRadians(lla[0], lla[1] - terrainProfileLongSpan * Math.PI / 180.0));
                terrainProfileLayer.setEndLatLon(LatLon.fromRadians(lla[0], lla[1] + terrainProfileLongSpan * Math.PI / 180.0));
            }
            catch (Exception e)
            {
            }
        } // terrain profil layer
        
        // debug - reset view to follow sat
        //setViewCenter(15000000); // set this only if user has picked a satellite to follow!

        // update layer that needs time updates
        timeDepLayer.setCurrentMJD(mjd);

        if (launchCoordinator != null)
        {
            launchCoordinator.refreshForMjd(mjd);
        }
        if (gnssCoordinator != null)
        {
            gnssCoordinator.refreshForMjd(mjd);
        }
        if (gnssDopCoordinator != null)
        {
            gnssDopCoordinator.refreshForMjd(mjd);
        }
        if (ionosphereCoordinator != null)
        {
            ionosphereCoordinator.refreshForMjd(mjd);
        }
        if (sbasCoordinator != null)
        {
            sbasCoordinator.refreshForMjd(mjd);
        }
        
    } // set MJD

    public void repaintWWJ()
    {
        //wwd.redraw(); // may not force repaint when it is slow to repaint (thus skiped)
        this.update(false); // shader update when updating time??
        wwd.redrawNow(); //force it to happen now -- needed when plotting coverage data 
    }

    // screen capture
     // routine to do the screen capture:
    public void createScreenCapture()
    {
        try
        {
            //capture the whole screen
            //BufferedImage screencapture = new Robot().createScreenCapture(
            //      new Rectangle(Toolkit.getDefaultToolkit().getScreenSize()) );

            // just the framePanel	 // viewsTabbedPane frame3d
            Point pt = new Point();
            int width = 0;
            int height = 0;

            // Get location on screen / width / height
            pt = wwd.getLocationOnScreen();
            width = wwd.getWidth();
            height = wwd.getHeight();

            // not a possible size
            if (height <= 0 || width <= 0)
            {
                // no screen shot
                JOptionPane.showInternalMessageDialog(this, "A Screenshot was not possible - too small of size", "ERROR", JOptionPane.ERROR_MESSAGE);
                return;
            }

            // full app screen shot
            //BufferedImage screencapture = new Robot().createScreenCapture(
            //			   new Rectangle( mainFrame.getX()+viewsTabbedPane.getX(), mainFrame.getY(),
            //					   viewsTabbedPane.getWidth(), mainFrame.getHeight() ) );
            // scree shot of just window
            BufferedImage screencapture = new Robot().createScreenCapture(
                    new Rectangle(pt.x, pt.y, width, height));


            //    	Create a file chooser
            final JFileChooser fc = new JFileChooser();
            jsattrak.utilities.CustomFileFilter pngFilter = new jsattrak.utilities.CustomFileFilter("png", "*.png");
            fc.addChoosableFileFilter(pngFilter);
            jsattrak.utilities.CustomFileFilter jpgFilter = new jsattrak.utilities.CustomFileFilter("jpg", "*.jpg");
            fc.addChoosableFileFilter(jpgFilter);
            
            fc.setDialogTitle("Save Screenshot");
            int returnVal = fc.showSaveDialog(this);
            
            if (returnVal == JFileChooser.APPROVE_OPTION)
            {
                File file = fc.getSelectedFile();

                String fileExtension = "png"; // default
                if (fc.getFileFilter() == pngFilter)
                {
                    fileExtension = "png";
                }
                if (fc.getFileFilter() == jpgFilter)
                {
                    fileExtension = "jpg";
                }

                String extension = getExtension(file);
                if (extension != null)
                {
                    fileExtension = extension;
                }
                else
                {
                    // append the extension
                    file = new File(file.getAbsolutePath() + "." + fileExtension);
                //System.out.println("path="+file.getAbsolutePath());
                }

                //addMessagetoLog("Screenshot saved: " + file.getAbsolutePath());
                // save file
                //File file = new File("screencapture.png");
                //ImageIO.write(screencapture, fileExtension, file); // old way
                //System.out.println("Saved!" + fileExtension );
                // new way---
                Exception e = SaveImageFile.saveImage(fileExtension, file, screencapture, 0.9f); // the last one is the compression quality (1=best)
                if(e != null)
                {
                    System.out.println("ERROR SCREEN CAPTURE:" + e.toString());
                    return;
                }

            }
            else
            {
            //log.append("Open command cancelled by user." + newline);
            }


        }
        catch (Exception e4)
        {
            System.out.println("ERROR SCREEN CAPTURE:" + e4.toString());
        }
    } // createScreenCapture

    public static String getExtension(File f)
    {
        String ext = null;
        String s = f.getName();
        int i = s.lastIndexOf('.');

        if (i > 0 && i < s.length() - 1)
        {
            ext = s.substring(i + 1).toLowerCase();
        }
        return ext;
    } // getExtension
    
    public void closeWindow()
    {
        dispose();
        try
        {
            parent.dispose(); // could setClosed(true)
        }
        catch(Exception e){}
    }
    
    public JDialog getParentDialog()
    {
        return parent;
    }
    
    public String getDialogTitle()
    {
        return parent.getTitle();
    }
    
    public void setTerrainProfileEnabled(boolean enabled)
    {
        terrainProfileLayer.setEnabled(enabled);
        
        if (enabled) // try to update data
        {
            try
            {
                AbstractSatellite sat = satHash.get(terrainProfileSat);
                double[] lla = sat.getLLA();
                terrainProfileLayer.setStartLatLon(LatLon.fromRadians(lla[0], lla[1] - terrainProfileLongSpan * Math.PI / 180.0));
                terrainProfileLayer.setEndLatLon(LatLon.fromRadians(lla[0], lla[1] + terrainProfileLongSpan * Math.PI / 180.0));
            }
            catch (Exception e)
            {
            }
        } // terrain profil layer
    }
    
    public boolean getTerrainProfileEnabled()
    {
        return terrainProfileLayer.isEnabled();
    }
    
    public LayerList getLayerList()
    {
        return wwd.getModel().getLayers();
    }
    
    public void setOrbitFarClipDistance(double clipDist)
    {
        farClippingPlaneDistOrbit = clipDist;
    }

    public double getOrbitFarClipDistance()
    {
        return farClippingPlaneDistOrbit;
    }
    
    public void setOrbitNearClipDistance(double clipDist)
    {
        nearClippingPlaneDistOrbit = clipDist;
    }

    public double getOrbitNearClipDistance()
    {
        return nearClippingPlaneDistOrbit;
    }
    
    public void updateCoverageLayerObject(CoverageAnalyzer ca)
    {
        cel.updateNewCoverageObject(ca);
    }
    
    // debug method called from the command line
    public void setViewCenter(int zoomDist)
    {
//        Open 3D view
//        open command shell 
//        enter:  jsattrak.getThreeDWindowVec().get(0).setViewCenter(1500000);
//        see result and text output in log console
        System.out.println("Test setting view center position");
        
        AbstractSatellite sat = app.getSatHash().get("ISS (ZARYA)             ");
        
        ((BasicOrbitView)wwd.getView()).setCenterPosition(Position.fromRadians(sat.getLatitude(),sat.getLongitude() ,sat.getAltitude() ));
        
        // calculate heading of satellite (for a model to face or for camera as here)
        //double[] lla = sat.getGroundTrackLlaLeadPt(0); // NEED NEXT POINT OR Velcity?
        //Angle heading = LatLon.greatCircleAzimuth(LatLon.fromRadians(sat.getLatitude(), sat.getLongitude()), LatLon.fromRadians(lla[0], lla[1]));
        // COULD CALCULATE ABOVE using MOD position and MOD Velocity and:
        // lla = GeoFunctions.GeodeticLLA(posMOD,julDate-AstroConst.JDminusMJD); // posMOD+deltaTime*velMOD, julDate_deltaTime
        
        ((BasicOrbitView)wwd.getView()).setZoom(zoomDist);
        ((BasicOrbitView)wwd.getView()).setHeading(Angle.fromDegrees(0.0));
        ((BasicOrbitView)wwd.getView()).setPitch(Angle.fromDegrees(45.0));
        wwd.redraw();
        
    } // setViewCenter
    
    public void resetWWJdisplay()
    {
        
        wwd.setSize(100, 100);
        this.add(wwd, java.awt.BorderLayout.CENTER);

        //  BUG if resume from Full screen mouse not over window, wwj takes up whole frame
  
        // repaint!
        super.repaint();
    }

    public EcefTimeDepRenderableLayer getEcefTimeDepRenderableLayer()
    {
        return timeDepLayer;
    } //getEcefTimeDepRenderableLayer

    @Override
    public void setAwarenessService(LiveAwarenessService service)
    {
        if (launchCoordinator != null)
        {
            launchCoordinator.setAwarenessService(service);
        }
    }

    public LiveAwarenessService getAwarenessService()
    {
        return launchCoordinator != null ? launchCoordinator.getAwarenessService() : null;
    }

    @Override
    public void centerOnLatLon(double latDeg, double lonDeg)
    {
        if (!modelViewMode && !gsToSatViewMode)
        {
            LaunchSitesLayer.centerOrbitViewOnLatLon(wwd, latDeg, lonDeg);
        }
    }

    @Override
    public boolean isShowUpcomingLaunches()
    {
        return launchCoordinator != null && launchCoordinator.isShowUpcomingLaunches();
    }

    @Override
    public void setShowUpcomingLaunches(boolean enabled)
    {
        if (launchCoordinator != null)
        {
            launchCoordinator.setShowUpcomingLaunches(enabled);
        }
    }

    @Override
    public void refreshLaunchOverlay(long simEpochMillis)
    {
        if (launchCoordinator != null)
        {
            launchCoordinator.refreshLaunchOverlay(simEpochMillis);
        }
    }

    @Override
    public void setGnssAwarenessService(GnssAwarenessService service)
    {
        if (gnssCoordinator != null)
        {
            gnssCoordinator.setGnssAwarenessService(service);
        }
    }

    public GnssAwarenessService getGnssAwarenessService()
    {
        return gnssCoordinator != null ? gnssCoordinator.getGnssAwarenessService() : null;
    }

    @Override
    public boolean isShowGnssConstellations()
    {
        return gnssCoordinator != null && gnssCoordinator.isShowGnssConstellations();
    }

    @Override
    public void setShowGnssConstellations(boolean enabled)
    {
        if (gnssCoordinator != null)
        {
            gnssCoordinator.setShowGnssConstellations(enabled);
        }
    }

    @Override
    public void refreshGnssOverlay(long simEpochMillis)
    {
        if (gnssCoordinator != null)
        {
            gnssCoordinator.refreshGnssOverlay(simEpochMillis);
        }
    }

    @Override
    public void setGnssGeometryService(GnssGeometryService service)
    {
        java.util.function.BooleanSupplier suppress = () -> service != null && service.isPickOnMapMode();
        if (launchCoordinator != null)
        {
            launchCoordinator.setPickSuppressionCheck(suppress);
        }
        if (gnssCoordinator != null)
        {
            gnssCoordinator.setPickSuppressionCheck(suppress);
        }
        if (gnssDopCoordinator != null)
        {
            gnssDopCoordinator.setGnssGeometryService(service);
        }
        if (gnssStationsCoordinator != null)
        {
            gnssStationsCoordinator.setPickSuppressionCheck(suppress);
        }
    }

    @Override
    public boolean isShowGnssDopHeatmap()
    {
        return gnssDopCoordinator != null && gnssDopCoordinator.isShowGnssDopHeatmap();
    }

    @Override
    public void setShowGnssDopHeatmap(boolean enabled)
    {
        if (gnssDopCoordinator != null)
        {
            gnssDopCoordinator.setShowGnssDopHeatmap(enabled);
        }
    }

    @Override
    public void refreshGnssDopHeatmap(long simEpochMillis)
    {
        if (gnssDopCoordinator != null)
        {
            gnssDopCoordinator.refreshGnssDopHeatmap(simEpochMillis);
        }
    }

    @Override
    public void setGnssStationService(GnssStationService service)
    {
        if (gnssStationsCoordinator != null)
        {
            gnssStationsCoordinator.setStationService(service);
        }
    }

    @Override
    public boolean isShowGnssStations()
    {
        return gnssStationsCoordinator != null && gnssStationsCoordinator.isShowGnssStations();
    }

    @Override
    public void setShowGnssStations(boolean enabled)
    {
        if (gnssStationsCoordinator != null)
        {
            gnssStationsCoordinator.setShowGnssStations(enabled);
        }
    }

    @Override
    public void refreshGnssStationsOverlay()
    {
        if (gnssStationsCoordinator != null)
        {
            gnssStationsCoordinator.refreshGnssStationsOverlay();
        }
    }

    @Override
    public void setGnssIonosphereService(GnssIonosphereService service)
    {
        if (ionosphereCoordinator != null)
        {
            ionosphereCoordinator.setGnssIonosphereService(service);
        }
    }

    @Override
    public boolean isShowIonosphereHeatmap()
    {
        return ionosphereCoordinator != null && ionosphereCoordinator.isShowIonosphereHeatmap();
    }

    @Override
    public void setShowIonosphereHeatmap(boolean enabled)
    {
        if (ionosphereCoordinator != null)
        {
            ionosphereCoordinator.setShowIonosphereHeatmap(enabled);
        }
    }

    @Override
    public void refreshIonosphereHeatmap()
    {
        if (ionosphereCoordinator != null)
        {
            ionosphereCoordinator.refreshIonosphereHeatmap();
        }
    }

    @Override
    public void setGnssSbasService(GnssSbasService service)
    {
        if (sbasCoordinator != null)
        {
            sbasCoordinator.setGnssSbasService(service);
        }
    }

    @Override
    public boolean isShowSbasAugmentation()
    {
        return sbasCoordinator != null && sbasCoordinator.isShowSbasAugmentation();
    }

    @Override
    public void setShowSbasAugmentation(boolean enabled)
    {
        if (sbasCoordinator != null)
        {
            sbasCoordinator.setShowSbasAugmentation(enabled);
        }
    }

    @Override
    public void refreshSbasAugmentation()
    {
        if (sbasCoordinator != null)
        {
            sbasCoordinator.refreshSbasAugmentation();
        }
    }

    @Override
    public void dispose()
    {
        if (launchCoordinator != null)
        {
            launchCoordinator.dispose();
        }
        if (gnssCoordinator != null)
        {
            gnssCoordinator.dispose();
        }
        if (gnssDopCoordinator != null)
        {
            gnssDopCoordinator.dispose();
        }
        if (ionosphereCoordinator != null)
        {
            ionosphereCoordinator.dispose();
        }
        if (sbasCoordinator != null)
        {
            sbasCoordinator.dispose();
        }
        if (gnssStationsCoordinator != null)
        {
            gnssStationsCoordinator.dispose();
        }
    }

}
