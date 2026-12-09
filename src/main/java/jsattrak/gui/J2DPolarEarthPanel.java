/**
 * =====================================================================
 *   This file is part of JSatTrak / JOreSatTrak.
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
 */

package jsattrak.gui;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.GridLayout;
import java.awt.Point;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.ComponentEvent;
import java.awt.event.ComponentListener;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.image.BufferedImage;
import java.io.Serializable;
import java.util.Hashtable;
import javax.swing.ButtonGroup;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import javax.swing.border.BevelBorder;
import jsattrak.awareness.AwarenessStateListener;
import jsattrak.awareness.LiveAwarenessService;
import jsattrak.awareness.gnss.GnssAwarenessService;
import jsattrak.awareness.gnss.GnssStateListener;
import jsattrak.awareness.gnss.geometry.GnssGeometryListener;
import jsattrak.awareness.gnss.geometry.GnssGeometryService;
import jsattrak.awareness.gnss.ionosphere.GnssIonosphereService;
import jsattrak.awareness.gnss.ionosphere.IonosphereListener;
import jsattrak.awareness.gnss.map.GnssDopHeatmap2DRenderer;
import jsattrak.awareness.gnss.map.GnssOverlay2DRenderer;
import jsattrak.awareness.gnss.map.GnssStationsOverlay2DRenderer;
import jsattrak.awareness.gnss.map.IonosphereHeatmap2DRenderer;
import jsattrak.awareness.gnss.map.SbasOverlay2DRenderer;
import jsattrak.awareness.gnss.sbas.GnssSbasService;
import jsattrak.awareness.gnss.sbas.SbasListener;
import jsattrak.awareness.gnss.stations.GnssStationListener;
import jsattrak.awareness.gnss.stations.GnssStationService;
import jsattrak.awareness.map.LaunchOverlay2DRenderer;
import jsattrak.objects.AbstractSatellite;
import jsattrak.objects.GroundStation;
import jsattrak.utilities.LandMassRegions;
import name.gano.astro.bodies.Sun;
import name.gano.astro.time.Time;

/**
 * Container JPanel for the 2D Polar Projection Window.
 */
public class J2DPolarEarthPanel extends JPanel implements ComponentListener, Serializable
{
    private Color backgroundColor = Color.DARK_GRAY;
    private J2dPolarEarthLabel polarLabel;

    public transient JPopupMenu popup;
    private transient JRadioButtonMenuItem northPoleMenu, southPoleMenu, dualPoleMenu;
    private transient JMenuItem latlonLinesMenu, toggleCoastlinesMenu, resetViewMenu, moreOptionsMenu;
    private transient JMenu overlaysMenu;
    private transient JCheckBoxMenuItem upcomingLaunchesMenuItem;
    private transient JCheckBoxMenuItem gnssConstellationsMenuItem;
    private transient JCheckBoxMenuItem gnssDopHeatmapMenuItem;
    private transient JCheckBoxMenuItem gnssStationsMenuItem;
    private transient JCheckBoxMenuItem ionosphereHeatmapMenuItem;
    private transient JCheckBoxMenuItem sbasAugmentationMenuItem;

    private transient JToggleButton zoomInToggleButton;
    private transient JToggleButton zoomOutToggleButton;
    private transient JToggleButton recenterToggleButton;

    private transient Time currentTime;
    private transient JSatTrak app;
    private Sun sun;

    private LandMassRegions landMass = new LandMassRegions();

    private boolean showUpcomingLaunches = true;
    private boolean showGnssConstellations = true;
    private boolean showGnssDopHeatmap = true;
    private boolean showGnssStations = true;
    private boolean showIonosphereHeatmap = true;
    private boolean showSbasAugmentation = true;
    private transient LiveAwarenessService awarenessService;
    private transient AwarenessStateListener awarenessListener;
    private transient LaunchOverlay2DRenderer overlayRenderer = new LaunchOverlay2DRenderer();
    private transient GnssAwarenessService gnssAwarenessService;
    private transient GnssStateListener gnssAwarenessListener;
    private transient GnssOverlay2DRenderer gnssOverlayRenderer = new GnssOverlay2DRenderer();
    private transient GnssGeometryService gnssGeometryService;
    private transient GnssGeometryListener gnssGeometryListener;
    private transient GnssDopHeatmap2DRenderer gnssDopHeatmapRenderer = new GnssDopHeatmap2DRenderer();
    private transient GnssStationService gnssStationService;
    private transient GnssStationListener gnssStationListener;
    private transient GnssStationsOverlay2DRenderer gnssStationsOverlayRenderer = new GnssStationsOverlay2DRenderer();
    private transient GnssIonosphereService gnssIonosphereService;
    private transient IonosphereListener gnssIonosphereListener;
    private transient IonosphereHeatmap2DRenderer ionosphereHeatmapRenderer = new IonosphereHeatmap2DRenderer();
    private transient GnssSbasService gnssSbasService;
    private transient SbasListener gnssSbasListener;
    private transient SbasOverlay2DRenderer sbasOverlayRenderer = new SbasOverlay2DRenderer();

    public J2DPolarEarthPanel()
    {
        super(true);
        Hashtable<String, AbstractSatellite> satHash = new Hashtable<String, AbstractSatellite>();
        Hashtable<String, GroundStation> gsHash = new Hashtable<String, GroundStation>();
        iniObject(satHash, gsHash);
    }

    public J2DPolarEarthPanel(
            Hashtable<String, AbstractSatellite> satHash,
            Hashtable<String, GroundStation> gsHash,
            JToggleButton zoomInToggleButton,
            JToggleButton zoomOutToggleButton,
            JToggleButton recenterToggleButton,
            Time currentTime,
            Sun sun,
            JSatTrak app)
    {
        super(true);
        this.currentTime = currentTime;
        this.app = app;
        this.sun = sun;
        this.zoomInToggleButton = zoomInToggleButton;
        this.zoomOutToggleButton = zoomOutToggleButton;
        this.recenterToggleButton = recenterToggleButton;

        iniObject(satHash, gsHash);
        this.setBackground(backgroundColor);
    }

    private void iniObject(Hashtable<String, AbstractSatellite> satHash, Hashtable<String, GroundStation> gsHash)
    {
        // Enable vector landmass outlines by default for the polar view
        try
        {
            landMass.setRegionOptions(true, "worldlandmass.rl", new Color(180, 210, 190));
        }
        catch (Exception e)
        {
            // Ignore if region file is missing in headless test environment
        }

        polarLabel = new J2dPolarEarthLabel(satHash, gsHash, backgroundColor, currentTime, sun, this);
        polarLabel.setHorizontalAlignment(JLabel.CENTER);

        super.addComponentListener(this);
        setLayout(new GridLayout(1, 1));
        add(polarLabel);

        setMinimumSize(new Dimension(0, 0));
        setMaximumSize(new Dimension(0, 0));

        // Build Popup Menu
        popup = new JPopupMenu();
        ActionListener menuListener = new ActionListener()
        {
            @Override
            public void actionPerformed(ActionEvent event)
            {
                Object src = event.getSource();
                if (src == northPoleMenu)
                {
                    setPolarMode(J2dPolarEarthLabel.MODE_NORTH);
                }
                else if (src == southPoleMenu)
                {
                    setPolarMode(J2dPolarEarthLabel.MODE_SOUTH);
                }
                else if (src == dualPoleMenu)
                {
                    setPolarMode(J2dPolarEarthLabel.MODE_DUAL);
                }
                else if (src == latlonLinesMenu)
                {
                    polarLabel.showLatLong = !polarLabel.showLatLong;
                    polarLabel.repaint();
                }
                else if (src == toggleCoastlinesMenu)
                {
                    setRegionDrawingOptions(!isRegionDrawOn(), getRegionFileName(), getRegionLineColor());
                }
                else if (src == resetViewMenu)
                {
                    polarLabel.resetZoomAndPan();
                    polarLabel.repaint();
                }
                else if (src == upcomingLaunchesMenuItem)
                {
                    setShowUpcomingLaunches(upcomingLaunchesMenuItem.isSelected());
                }
                else if (src == gnssConstellationsMenuItem)
                {
                    setShowGnssConstellations(gnssConstellationsMenuItem.isSelected());
                }
                else if (src == gnssDopHeatmapMenuItem)
                {
                    setShowGnssDopHeatmap(gnssDopHeatmapMenuItem.isSelected());
                }
                else if (src == gnssStationsMenuItem)
                {
                    setShowGnssStations(gnssStationsMenuItem.isSelected());
                }
                else if (src == ionosphereHeatmapMenuItem)
                {
                    setShowIonosphereHeatmap(ionosphereHeatmapMenuItem.isSelected());
                }
                else if (src == sbasAugmentationMenuItem)
                {
                    setShowSbasAugmentation(sbasAugmentationMenuItem.isSelected());
                }
                else if (src == moreOptionsMenu)
                {
                    if (getApp() != null)
                    {
                        getApp().open2dPolarWindowOptions(J2DPolarEarthPanel.this);
                    }
                }
            }
        };

        ButtonGroup poleGroup = new ButtonGroup();
        northPoleMenu = new JRadioButtonMenuItem("North Pole View", true);
        southPoleMenu = new JRadioButtonMenuItem("South Pole View", false);
        dualPoleMenu = new JRadioButtonMenuItem("Dual Pole View (North & South)", false);
        poleGroup.add(northPoleMenu);
        poleGroup.add(southPoleMenu);
        poleGroup.add(dualPoleMenu);

        northPoleMenu.addActionListener(menuListener);
        southPoleMenu.addActionListener(menuListener);
        dualPoleMenu.addActionListener(menuListener);

        popup.add(northPoleMenu);
        popup.add(southPoleMenu);
        popup.add(dualPoleMenu);
        popup.addSeparator();

        latlonLinesMenu = new JMenuItem("Toggle Lat/Lon Grid");
        latlonLinesMenu.addActionListener(menuListener);
        popup.add(latlonLinesMenu);

        toggleCoastlinesMenu = new JMenuItem("Toggle Coastlines");
        toggleCoastlinesMenu.addActionListener(menuListener);
        popup.add(toggleCoastlinesMenu);

        resetViewMenu = new JMenuItem("Reset Zoom / View");
        resetViewMenu.addActionListener(menuListener);
        popup.add(resetViewMenu);

        overlaysMenu = new JMenu("Overlays");
        upcomingLaunchesMenuItem = new JCheckBoxMenuItem("Upcoming Launches", showUpcomingLaunches);
        upcomingLaunchesMenuItem.addActionListener(menuListener);
        overlaysMenu.add(upcomingLaunchesMenuItem);
        gnssConstellationsMenuItem = new JCheckBoxMenuItem("GNSS Constellations", showGnssConstellations);
        gnssConstellationsMenuItem.addActionListener(menuListener);
        overlaysMenu.add(gnssConstellationsMenuItem);

        gnssDopHeatmapMenuItem = new JCheckBoxMenuItem("GNSS DOP Heatmap", showGnssDopHeatmap);
        gnssDopHeatmapMenuItem.addActionListener(menuListener);
        overlaysMenu.add(gnssDopHeatmapMenuItem);

        gnssStationsMenuItem = new JCheckBoxMenuItem("GNSS Reference Stations", showGnssStations);
        gnssStationsMenuItem.addActionListener(menuListener);
        overlaysMenu.add(gnssStationsMenuItem);

        ionosphereHeatmapMenuItem = new JCheckBoxMenuItem("Ionosphere Heatmap", showIonosphereHeatmap);
        ionosphereHeatmapMenuItem.addActionListener(menuListener);
        overlaysMenu.add(ionosphereHeatmapMenuItem);

        sbasAugmentationMenuItem = new JCheckBoxMenuItem("SBAS Augmentation", showSbasAugmentation);
        sbasAugmentationMenuItem.addActionListener(menuListener);
        overlaysMenu.add(sbasAugmentationMenuItem);
        popup.add(overlaysMenu);

        popup.addSeparator();

        moreOptionsMenu = new JMenuItem("More Options...");
        moreOptionsMenu.addActionListener(menuListener);
        popup.add(moreOptionsMenu);

        popup.setBorder(new BevelBorder(BevelBorder.RAISED));

        MousePopupListener mouseHandler = new MousePopupListener();
        addMouseListener(mouseHandler);
        addMouseMotionListener(mouseHandler);
        addMouseWheelListener(mouseHandler);
    }

    class MousePopupListener extends MouseAdapter
    {
        private Point lastDragPt = null;

        @Override
        public void mousePressed(MouseEvent e)
        {
            checkPopup(e);
            lastDragPt = e.getPoint();

            if (e.getButton() == MouseEvent.BUTTON2)
            {
                double[] ll = polarLabel.findLLFromScreenXY(e.getX(), e.getY());
                if (ll != null)
                {
                    System.out.println(String.format("Polar Loc (Lat, Lon): %.3f, %.3f", ll[0], ll[1]));
                }
                if (zoomInToggleButton != null)
                {
                    zoomInToggleButton.setSelected(false);
                }
                if (zoomOutToggleButton != null)
                {
                    zoomOutToggleButton.setSelected(false);
                }
                if (recenterToggleButton != null)
                {
                    recenterToggleButton.setSelected(false);
                }
            }

            if (e.getButton() == MouseEvent.BUTTON1)
            {
                if (zoomInToggleButton != null && zoomInToggleButton.isSelected())
                {
                    zoomAtPoint(e.getX(), e.getY(), true);
                }
                else if (zoomOutToggleButton != null && zoomOutToggleButton.isSelected())
                {
                    zoomAtPoint(e.getX(), e.getY(), false);
                }
                else if (recenterToggleButton != null && recenterToggleButton.isSelected())
                {
                    recenterAtPoint(e.getX(), e.getY());
                }
                else if (e.getClickCount() == 2)
                {
                    polarLabel.resetZoomAndPan();
                    polarLabel.repaint();
                }
            }
        }

        @Override
        public void mouseClicked(MouseEvent e)
        {
            checkPopup(e);
            if (!e.isPopupTrigger()
                    && e.getButton() == MouseEvent.BUTTON1
                    && e.getClickCount() == 1
                    && !isZoomOrRecenterModeActive())
            {
                Point pt = SwingUtilities.convertPoint(J2DPolarEarthPanel.this, e.getPoint(), polarLabel);
                if (gnssGeometryService != null && gnssGeometryService.isPickOnMapMode())
                {
                    double[] ll = polarLabel.findLLFromScreenXY(pt.x, pt.y);
                    if (ll != null && Double.isFinite(ll[0]) && Double.isFinite(ll[1]))
                    {
                        gnssGeometryService.completeMapPick(ll[0], ll[1]);
                        polarLabel.repaint();
                        return;
                    }
                }
                boolean handled = getOverlayRenderer().handleLeftClick(
                                pt.x, pt.y, 14.0, awarenessService, showUpcomingLaunches)
                        || getGnssOverlayRenderer().handleLeftClick(
                                pt.x, pt.y, 12.0, gnssAwarenessService, showGnssConstellations)
                        || getGnssStationsOverlayRenderer().handleLeftClick(
                                pt.x, pt.y, 12.0, gnssStationService, gnssGeometryService, showGnssStations, true);
                if (handled)
                {
                    polarLabel.repaint();
                }
            }
        }

        @Override
        public void mouseReleased(MouseEvent e)
        {
            checkPopup(e);
            lastDragPt = null;
        }

        @Override
        public void mouseDragged(MouseEvent e)
        {
            if (lastDragPt != null && !e.isPopupTrigger())
            {
                int dx = e.getX() - lastDragPt.x;
                int dy = e.getY() - lastDragPt.y;
                lastDragPt = e.getPoint();

                int[][] discs = polarLabel.computeDiscGeometries(polarLabel.getWidth(), polarLabel.getHeight());
                if (discs.length > 0 && discs[0][3] > 0)
                {
                    double radius = discs[0][3];
                    polarLabel.setPanXNorm(polarLabel.getPanXNorm() + dx / radius);
                    polarLabel.setPanYNorm(polarLabel.getPanYNorm() + dy / radius);
                    polarLabel.repaint();
                }
            }
        }

        @Override
        public void mouseMoved(MouseEvent e)
        {
            Point pt = SwingUtilities.convertPoint(J2DPolarEarthPanel.this, e.getPoint(), polarLabel);
            long simEpoch = currentTime != null ? currentTime.getTimeInMillis() : System.currentTimeMillis();
            getOverlayRenderer().updateHoverTooltip(
                    J2DPolarEarthPanel.this,
                    pt.x,
                    pt.y,
                    14.0,
                    awarenessService,
                    showUpcomingLaunches,
                    simEpoch);
            if (J2DPolarEarthPanel.this.getToolTipText() == null)
            {
                getGnssOverlayRenderer().updateHoverTooltip(
                        J2DPolarEarthPanel.this,
                        pt.x,
                        pt.y,
                        12.0,
                        gnssAwarenessService,
                        showGnssConstellations);
            }
            if (J2DPolarEarthPanel.this.getToolTipText() == null)
            {
                getGnssStationsOverlayRenderer().updateHoverTooltip(
                        J2DPolarEarthPanel.this,
                        pt.x,
                        pt.y,
                        12.0,
                        gnssStationService,
                        showGnssStations,
                        true);
            }
            if (J2DPolarEarthPanel.this.getToolTipText() == null)
            {
                getSbasOverlayRenderer().updateHoverTooltip(
                        J2DPolarEarthPanel.this,
                        pt.x,
                        pt.y,
                        12.0,
                        gnssSbasService,
                        showSbasAugmentation,
                        true);
            }

            double[] ll = polarLabel.findLLFromScreenXY(pt.x, pt.y);
            if (J2DPolarEarthPanel.this.getToolTipText() == null && ll != null && gnssSbasService != null)
            {
                String sbasTip = getSbasOverlayRenderer().formatHoverTooltip(
                        gnssSbasService, showSbasAugmentation, ll[0], ll[1]);
                if (sbasTip != null)
                {
                    setToolTipText(sbasTip);
                }
            }
            if (J2DPolarEarthPanel.this.getToolTipText() == null && ll != null && gnssIonosphereService != null)
            {
                String tip = getIonosphereHeatmapRenderer().formatHoverTooltip(
                        gnssIonosphereService, showIonosphereHeatmap, ll[0], ll[1]);
                if (tip != null)
                {
                    setToolTipText(tip);
                }
            }
            if (ll != null)
            {
                String ns = ll[0] >= 0 ? "N" : "S";
                String ew = ll[1] >= 0 ? "E" : "W";
                polarLabel.setHoverCoordString(
                        String.format("%.2f\u00B0%s, %.2f\u00B0%s", Math.abs(ll[0]), ns, Math.abs(ll[1]), ew));
            }
            else
            {
                polarLabel.setHoverCoordString("");
            }
            polarLabel.repaint();
        }

        @Override
        public void mouseExited(MouseEvent e)
        {
            setToolTipText(null);
            polarLabel.setHoverCoordString("");
            polarLabel.repaint();
        }

        @Override
        public void mouseWheelMoved(MouseWheelEvent e)
        {
            boolean zoomIn = e.getWheelRotation() < 0;
            zoomAtPoint(e.getX(), e.getY(), zoomIn);
        }

        private void zoomAtPoint(int x, int y, boolean zoomIn)
        {
            double oldZoom = polarLabel.getZoomFactor();
            double mult = polarLabel.getZoomIncrementMultiplier();
            double newZoom = zoomIn ? (oldZoom * mult) : (oldZoom / mult);
            if (newZoom <= 1.0001)
            {
                polarLabel.resetZoomAndPan();
            }
            else
            {
                polarLabel.setZoomFactor(newZoom);
            }
            polarLabel.repaint();
        }

        private void recenterAtPoint(int x, int y)
        {
            int[][] discs = polarLabel.computeDiscGeometries(polarLabel.getWidth(), polarLabel.getHeight());
            for (int[] d : discs)
            {
                int cx = d[1];
                int cy = d[2];
                int r = d[3];
                if (Math.hypot(x - cx, y - cy) <= r && r > 0)
                {
                    double dxNorm = (cx - x) / (double) r;
                    double dyNorm = (cy - y) / (double) r;
                    polarLabel.setPanXNorm(polarLabel.getPanXNorm() + dxNorm);
                    polarLabel.setPanYNorm(polarLabel.getPanYNorm() + dyNorm);
                    polarLabel.repaint();
                    break;
                }
            }
        }

        private void checkPopup(MouseEvent e)
        {
            if (e.isPopupTrigger())
            {
                syncPopupRadioButtons();
                popup.show(J2DPolarEarthPanel.this, e.getX(), e.getY());
            }
        }
    }

    private boolean isZoomOrRecenterModeActive()
    {
        return (zoomInToggleButton != null && zoomInToggleButton.isSelected())
                || (zoomOutToggleButton != null && zoomOutToggleButton.isSelected())
                || (recenterToggleButton != null && recenterToggleButton.isSelected());
    }

    private void syncPopupRadioButtons()
    {
        if (upcomingLaunchesMenuItem != null)
        {
            upcomingLaunchesMenuItem.setSelected(showUpcomingLaunches);
        }
        if (gnssConstellationsMenuItem != null)
        {
            gnssConstellationsMenuItem.setSelected(showGnssConstellations);
        }
        if (gnssDopHeatmapMenuItem != null)
        {
            gnssDopHeatmapMenuItem.setSelected(showGnssDopHeatmap);
        }
        if (gnssStationsMenuItem != null)
        {
            gnssStationsMenuItem.setSelected(showGnssStations);
        }
        if (ionosphereHeatmapMenuItem != null)
        {
            ionosphereHeatmapMenuItem.setSelected(showIonosphereHeatmap);
        }
        if (sbasAugmentationMenuItem != null)
        {
            sbasAugmentationMenuItem.setSelected(showSbasAugmentation);
        }
        if (northPoleMenu == null)
        {
            return;
        }
        int mode = polarLabel.getPolarMode();
        northPoleMenu.setSelected(mode == J2dPolarEarthLabel.MODE_NORTH);
        southPoleMenu.setSelected(mode == J2dPolarEarthLabel.MODE_SOUTH);
        dualPoleMenu.setSelected(mode == J2dPolarEarthLabel.MODE_DUAL);
    }

    @Override
    public void componentResized(ComponentEvent e)
    {
        polarLabel.repaint();
    }

    @Override
    public void componentHidden(ComponentEvent e)
    {
    }

    @Override
    public void componentMoved(ComponentEvent e)
    {
    }

    @Override
    public void componentShown(ComponentEvent e)
    {
    }

    public BufferedImage offScreenRender()
    {
        int w = Math.max(1, this.getWidth());
        int h = Math.max(1, this.getHeight());
        BufferedImage buff = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics g = buff.getGraphics();
        polarLabel.paintComponent(g);
        g.dispose();
        return buff;
    }

    // Delegated properties
    public JSatTrak getApp()
    {
        return app;
    }

    public J2dPolarEarthLabel getPolarLabel()
    {
        return polarLabel;
    }

    public LandMassRegions getLandMass()
    {
        return landMass;
    }

    public void setSatHashTable(Hashtable<String, AbstractSatellite> satHash)
    {
        polarLabel.setSatHashTable(satHash);
    }

    public int getPolarMode()
    {
        return polarLabel.getPolarMode();
    }

    public void setPolarMode(int mode)
    {
        polarLabel.setPolarMode(mode);
        syncPopupRadioButtons();
        polarLabel.repaint();
    }

    public double getMinAbsLatitudeDeg()
    {
        return polarLabel.getMinAbsLatitudeDeg();
    }

    public void setMinAbsLatitudeDeg(double minAbsLatDeg)
    {
        polarLabel.setMinAbsLatitudeDeg(minAbsLatDeg);
        polarLabel.repaint();
    }

    public double getZoomFactor()
    {
        return polarLabel.getZoomFactor();
    }

    public void setZoomFactor(double zoomFactor)
    {
        polarLabel.setZoomFactor(zoomFactor);
        polarLabel.repaint();
    }

    public double getZoomIncrementMultiplier()
    {
        return polarLabel.getZoomIncrementMultiplier();
    }

    public void setZoomIncrementMultiplier(double mult)
    {
        polarLabel.setZoomIncrementMultiplier(mult);
    }

    public double getPanXNorm()
    {
        return polarLabel.getPanXNorm();
    }

    public void setPanXNorm(double panXNorm)
    {
        polarLabel.setPanXNorm(panXNorm);
    }

    public double getPanYNorm()
    {
        return polarLabel.getPanYNorm();
    }

    public void setPanYNorm(double panYNorm)
    {
        polarLabel.setPanYNorm(panYNorm);
    }

    public boolean getShowLatLonLines()
    {
        return polarLabel.showLatLong;
    }

    public void setShowLatLonLines(boolean show)
    {
        polarLabel.showLatLong = show;
        polarLabel.repaint();
    }

    public Color getBackgroundColor()
    {
        return backgroundColor;
    }

    public void setBackgroundColor(Color backgroundColor)
    {
        this.backgroundColor = backgroundColor;
        this.setBackground(backgroundColor);
        if (polarLabel != null)
        {
            polarLabel.setBackgroundColor(backgroundColor);
            polarLabel.repaint();
        }
    }

    public Color getDiscBackgroundColor()
    {
        return polarLabel.getDiscBackgroundColor();
    }

    public void setDiscBackgroundColor(Color color)
    {
        polarLabel.setDiscBackgroundColor(color);
        polarLabel.repaint();
    }

    public Color getGridColor()
    {
        return polarLabel.getGridColor();
    }

    public void setGridColor(Color color)
    {
        polarLabel.setGridColor(color);
        polarLabel.repaint();
    }

    public boolean isShowDateTime()
    {
        return polarLabel.isShowDateTime();
    }

    public void setShowDateTime(boolean showDateTime)
    {
        polarLabel.setShowDateTime(showDateTime);
    }

    public int getXDateTimeOffset()
    {
        return polarLabel.getXDateTimeOffset();
    }

    public void setXDateTimeOffset(int offset)
    {
        polarLabel.setXDateTimeOffset(offset);
    }

    public int getYDateTimeOffset()
    {
        return polarLabel.getYDateTimeOffset();
    }

    public void setYDateTimeOffset(int offset)
    {
        polarLabel.setYDateTimeOffset(offset);
    }

    public Color getDateTimeColor()
    {
        return polarLabel.getDateTimeColor();
    }

    public void setDateTimeColor(Color color)
    {
        polarLabel.setDateTimeColor(color);
    }

    public boolean isDrawSun()
    {
        return polarLabel.isDrawSun();
    }

    public void setDrawSun(boolean drawSun)
    {
        polarLabel.setDrawSun(drawSun);
    }

    public Color getSunColor()
    {
        return polarLabel.getSunColor();
    }

    public void setSunColor(Color sunColor)
    {
        polarLabel.setSunColor(sunColor);
    }

    public int getNumPtsSunFootPrint()
    {
        return polarLabel.getNumPtsSunFootPrint();
    }

    public void setNumPtsSunFootPrint(int numPts)
    {
        polarLabel.setNumPtsSunFootPrint(numPts);
    }

    public float getSunAlpha()
    {
        return polarLabel.getSunAlpha();
    }

    public void setSunAlpha(float sunAlpha)
    {
        polarLabel.setSunAlpha(sunAlpha);
    }

    public String getPathRegionFiles()
    {
        return landMass.getRootDir();
    }

    public String getRegionFileName()
    {
        return landMass.getDataFileName();
    }

    public boolean isRegionDrawOn()
    {
        return landMass.isShowLandMassOutlines();
    }

    public Color getRegionLineColor()
    {
        return landMass.getLandOutlineColor();
    }

    public void setRegionDrawingOptions(boolean show, String fileName, Color color)
    {
        landMass.setRegionOptions(show, fileName, color);
        polarLabel.repaint();
    }

    public float getDrawingLineWidth()
    {
        return polarLabel.getDrawingLineWidth();
    }

    public void setDrawingLineWidth(float lineWidth)
    {
        polarLabel.setDrawingLineWidth(lineWidth);
    }

    public float getTextLabelFontSize()
    {
        return polarLabel.getTextLabelFontSize();
    }

    public void setTextLabelFontSize(float fontSize)
    {
        polarLabel.setTextLabelFontSize(fontSize);
    }

    public boolean isShowUpcomingLaunches()
    {
        return showUpcomingLaunches;
    }

    public void setShowUpcomingLaunches(boolean show)
    {
        this.showUpcomingLaunches = show;
        if (upcomingLaunchesMenuItem != null)
        {
            upcomingLaunchesMenuItem.setSelected(show);
        }
        if (polarLabel != null)
        {
            polarLabel.repaint();
        }
    }

    public void centerOnLatLon(double latDeg, double lonDeg)
    {
        if (!Double.isFinite(latDeg) || !Double.isFinite(lonDeg) || polarLabel == null)
        {
            return;
        }
        double clampedLat = Math.max(-90.0, Math.min(90.0, latDeg));
        int mode = polarLabel.getPolarMode();
        int targetPoleSign;
        if (mode == J2dPolarEarthLabel.MODE_DUAL)
        {
            targetPoleSign = (clampedLat >= 0.0) ? +1 : -1;
        }
        else if (clampedLat < 0.0 && mode == J2dPolarEarthLabel.MODE_NORTH)
        {
            setPolarMode(J2dPolarEarthLabel.MODE_SOUTH);
            targetPoleSign = -1;
        }
        else if (clampedLat > 0.0 && mode == J2dPolarEarthLabel.MODE_SOUTH)
        {
            setPolarMode(J2dPolarEarthLabel.MODE_NORTH);
            targetPoleSign = +1;
        }
        else
        {
            targetPoleSign = (polarLabel.getPolarMode() == J2dPolarEarthLabel.MODE_SOUTH) ? -1 : +1;
        }

        polarLabel.resetZoomAndPan();
        double maxAng = polarLabel.getMaxAngularRadiusDeg();
        double colatDeg = 90.0 - targetPoleSign * clampedLat;
        double normDist = Math.min(1.0, Math.max(0.0, colatDeg / maxAng));
        double lonRad = Math.toRadians(lonDeg);
        polarLabel.setPanXNorm(-normDist * Math.sin(lonRad));
        polarLabel.setPanYNorm(-targetPoleSign * normDist * Math.cos(lonRad));
        polarLabel.repaint();
    }

    public void setAwarenessService(LiveAwarenessService service)
    {
        if (this.awarenessService == service)
        {
            return;
        }
        if (this.awarenessService != null && this.awarenessListener != null)
        {
            this.awarenessService.removeListener(this.awarenessListener);
        }
        this.awarenessService = service;
        if (service != null)
        {
            this.awarenessListener = LaunchOverlay2DRenderer.createRepaintListener(polarLabel);
            service.addListener(this.awarenessListener);
        }
        else
        {
            this.awarenessListener = null;
        }
        if (polarLabel != null)
        {
            polarLabel.repaint();
        }
    }

    public LiveAwarenessService getAwarenessService()
    {
        return awarenessService;
    }

    public LaunchOverlay2DRenderer getOverlayRenderer()
    {
        if (overlayRenderer == null)
        {
            overlayRenderer = new LaunchOverlay2DRenderer();
        }
        return overlayRenderer;
    }

    public boolean isShowGnssConstellations()
    {
        return showGnssConstellations;
    }

    public void setShowGnssConstellations(boolean show)
    {
        this.showGnssConstellations = show;
        if (gnssConstellationsMenuItem != null)
        {
            gnssConstellationsMenuItem.setSelected(show);
        }
        if (polarLabel != null)
        {
            polarLabel.repaint();
        }
    }

    public void setGnssAwarenessService(GnssAwarenessService service)
    {
        if (this.gnssAwarenessService == service)
        {
            return;
        }
        if (this.gnssAwarenessService != null && this.gnssAwarenessListener != null)
        {
            this.gnssAwarenessService.removeListener(this.gnssAwarenessListener);
        }
        this.gnssAwarenessService = service;
        if (service != null)
        {
            this.gnssAwarenessListener = GnssOverlay2DRenderer.createRepaintListener(polarLabel);
            service.addListener(this.gnssAwarenessListener);
        }
        else
        {
            this.gnssAwarenessListener = null;
        }
        if (polarLabel != null)
        {
            polarLabel.repaint();
        }
    }

    public GnssAwarenessService getGnssAwarenessService()
    {
        return gnssAwarenessService;
    }

    public GnssOverlay2DRenderer getGnssOverlayRenderer()
    {
        if (gnssOverlayRenderer == null)
        {
            gnssOverlayRenderer = new GnssOverlay2DRenderer();
        }
        return gnssOverlayRenderer;
    }

    public boolean isShowGnssDopHeatmap()
    {
        return showGnssDopHeatmap;
    }

    public void setShowGnssDopHeatmap(boolean show)
    {
        this.showGnssDopHeatmap = show;
        if (gnssDopHeatmapMenuItem != null)
        {
            gnssDopHeatmapMenuItem.setSelected(show);
        }
        if (polarLabel != null)
        {
            polarLabel.repaint();
        }
    }

    public void setGnssGeometryService(GnssGeometryService service)
    {
        if (this.gnssGeometryService == service)
        {
            return;
        }
        if (this.gnssGeometryService != null && this.gnssGeometryListener != null)
        {
            this.gnssGeometryService.removeListener(this.gnssGeometryListener);
        }
        this.gnssGeometryService = service;
        if (service != null)
        {
            this.gnssGeometryListener = GnssDopHeatmap2DRenderer.createRepaintListener(polarLabel);
            service.addListener(this.gnssGeometryListener);
        }
        else
        {
            this.gnssGeometryListener = null;
        }
        if (polarLabel != null)
        {
            polarLabel.repaint();
        }
    }

    public GnssGeometryService getGnssGeometryService()
    {
        return gnssGeometryService;
    }

    public GnssDopHeatmap2DRenderer getGnssDopHeatmapRenderer()
    {
        if (gnssDopHeatmapRenderer == null)
        {
            gnssDopHeatmapRenderer = new GnssDopHeatmap2DRenderer();
        }
        return gnssDopHeatmapRenderer;
    }

    public boolean isShowGnssStations()
    {
        return showGnssStations;
    }

    public void setShowGnssStations(boolean show)
    {
        this.showGnssStations = show;
        if (gnssStationsMenuItem != null)
        {
            gnssStationsMenuItem.setSelected(show);
        }
        if (polarLabel != null)
        {
            polarLabel.repaint();
        }
    }

    public void setGnssStationService(GnssStationService service)
    {
        if (this.gnssStationService == service)
        {
            return;
        }
        if (this.gnssStationService != null && this.gnssStationListener != null)
        {
            this.gnssStationService.removeListener(this.gnssStationListener);
        }
        this.gnssStationService = service;
        if (service != null)
        {
            this.gnssStationListener = GnssStationsOverlay2DRenderer.createRepaintListener(polarLabel);
            service.addListener(this.gnssStationListener);
        }
        else
        {
            this.gnssStationListener = null;
        }
        if (polarLabel != null)
        {
            polarLabel.repaint();
        }
    }

    public GnssStationService getGnssStationService()
    {
        return gnssStationService;
    }

    public GnssStationsOverlay2DRenderer getGnssStationsOverlayRenderer()
    {
        if (gnssStationsOverlayRenderer == null)
        {
            gnssStationsOverlayRenderer = new GnssStationsOverlay2DRenderer();
        }
        return gnssStationsOverlayRenderer;
    }

    public boolean isShowIonosphereHeatmap()
    {
        return showIonosphereHeatmap;
    }

    public void setShowIonosphereHeatmap(boolean show)
    {
        this.showIonosphereHeatmap = show;
        if (ionosphereHeatmapMenuItem != null)
        {
            ionosphereHeatmapMenuItem.setSelected(show);
        }
        if (polarLabel != null)
        {
            polarLabel.repaint();
        }
    }

    public void setGnssIonosphereService(GnssIonosphereService service)
    {
        if (this.gnssIonosphereService == service)
        {
            return;
        }
        if (this.gnssIonosphereService != null && this.gnssIonosphereListener != null)
        {
            this.gnssIonosphereService.removeListener(this.gnssIonosphereListener);
        }
        this.gnssIonosphereService = service;
        if (service != null)
        {
            this.gnssIonosphereListener = IonosphereHeatmap2DRenderer.createRepaintListener(polarLabel);
            service.addListener(this.gnssIonosphereListener);
        }
        else
        {
            this.gnssIonosphereListener = null;
        }
        if (polarLabel != null)
        {
            polarLabel.repaint();
        }
    }

    public GnssIonosphereService getGnssIonosphereService()
    {
        return gnssIonosphereService;
    }

    public IonosphereHeatmap2DRenderer getIonosphereHeatmapRenderer()
    {
        if (ionosphereHeatmapRenderer == null)
        {
            ionosphereHeatmapRenderer = new IonosphereHeatmap2DRenderer();
        }
        return ionosphereHeatmapRenderer;
    }

    public boolean isShowSbasAugmentation()
    {
        return showSbasAugmentation;
    }

    public void setShowSbasAugmentation(boolean show)
    {
        this.showSbasAugmentation = show;
        if (sbasAugmentationMenuItem != null)
        {
            sbasAugmentationMenuItem.setSelected(show);
        }
        if (polarLabel != null)
        {
            polarLabel.repaint();
        }
    }

    public void setGnssSbasService(GnssSbasService service)
    {
        if (this.gnssSbasService == service)
        {
            return;
        }
        if (this.gnssSbasService != null && this.gnssSbasListener != null)
        {
            this.gnssSbasService.removeListener(this.gnssSbasListener);
        }
        this.gnssSbasService = service;
        if (service != null)
        {
            this.gnssSbasListener = SbasOverlay2DRenderer.createRepaintListener(polarLabel);
            service.addListener(this.gnssSbasListener);
        }
        else
        {
            this.gnssSbasListener = null;
        }
        if (polarLabel != null)
        {
            polarLabel.repaint();
        }
    }

    public GnssSbasService getGnssSbasService()
    {
        return gnssSbasService;
    }

    public SbasOverlay2DRenderer getSbasOverlayRenderer()
    {
        if (sbasOverlayRenderer == null)
        {
            sbasOverlayRenderer = new SbasOverlay2DRenderer();
        }
        return sbasOverlayRenderer;
    }
}
