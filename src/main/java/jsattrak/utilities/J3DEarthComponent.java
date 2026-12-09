/*
 *  Interface for 3D view windows (both internal and dialogs)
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
 */

package jsattrak.utilities;

import gov.nasa.worldwind.WorldWindow;
import gov.nasa.worldwind.layers.LayerList;
import java.awt.Point;
import jsattrak.awareness.LiveAwarenessService;
import jsattrak.awareness.gnss.GnssAwarenessService;
import jsattrak.awareness.gnss.geometry.GnssGeometryService;
import jsattrak.awareness.gnss.ionosphere.GnssIonosphereService;
import jsattrak.awareness.gnss.sbas.GnssSbasService;
import jsattrak.awareness.gnss.stations.GnssStationService;
import jsattrak.gui.JSatTrak;
import name.gano.worldwind.geom.ECIRadialGrid;
import name.gano.worldwind.layers.Earth.EcefTimeDepRenderableLayer;

/**
 *
 * @author sgano
 */
public interface  J3DEarthComponent 
{
    public boolean getTerrainProfileEnabled();
    public String getTerrainProfileSat();
    public double getTerrainProfileLongSpan();
    public void setTerrainProfileSat(String terrainProfileSat);
    public void setTerrainProfileLongSpan(double terrainProfileLongSpan);
    public void setTerrainProfileEnabled(boolean enabled);
    public boolean isViewModeECI();
    public void setViewModeECI(boolean viewModeECI);
    public JSatTrak getApp();
    public WorldWindow getWwd();
    public String getDialogTitle();
    public int getWwdWidth();
    public int getWwdHeight();
    public Point getWwdLocationOnScreen();
    public LayerList getLayerList();
    public void setOrbitFarClipDistance(double clipDist);
    public void setOrbitNearClipDistance(double clipDist);
    public double getOrbitFarClipDistance();
    public double getOrbitNearClipDistance();
    public boolean isModelViewMode();
    public void setModelViewMode(boolean modelViewMode);
    public String getModelViewString();
    public void setModelViewString(String modelViewString);
    public double getModelViewNearClip();
    public void setModelViewNearClip(double modelViewNearClip);
    public double getModelViewFarClip();
    public void setModelViewFarClip(double modelViewFarClip);
    public void resetWWJdisplay();
    public boolean isSmoothViewChanges();
    public void setSmoothViewChanges(boolean smoothViewChanges);
    // sun shading
    public void setSunShadingOn(boolean useSunShading);
    public boolean isSunShadingOn();
    public void setAmbientLightLevel(int level);
    public int getAmbientLightLevel();
    public boolean isLensFlareEnabled();
    public void setLensFlare(boolean enabled);
    public EcefTimeDepRenderableLayer getEcefTimeDepRenderableLayer();
    // grid
    public ECIRadialGrid getEciRadialGrid();
    // Ground Station to Satellite view mode
    public boolean isGsToSatViewMode();
    public void setGsToSatViewMode(boolean gsToSatViewMode);
    public String getGsToSatGroundStation();
    public void setGsToSatGroundStation(String gsName);
    public String getGsToSatSatellite();
    public void setGsToSatSatellite(String satName);
    public boolean isGsToSatClampToHorizon();
    public void setGsToSatClampToHorizon(boolean clampToHorizon);
    public boolean isGsToSatShowHud();
    public void setGsToSatShowHud(boolean showHud);
    // Live Awareness launch overlay
    public void setAwarenessService(LiveAwarenessService service);
    public void centerOnLatLon(double latDeg, double lonDeg);
    public boolean isShowUpcomingLaunches();
    public void setShowUpcomingLaunches(boolean enabled);
    public void refreshLaunchOverlay(long simEpochMillis);
    // Live Awareness GNSS constellation overlay
    public default void setGnssAwarenessService(GnssAwarenessService service) {}
    public default boolean isShowGnssConstellations() { return false; }
    public default void setShowGnssConstellations(boolean enabled) {}
    public default void refreshGnssOverlay(long simEpochMillis) {}
    // Live Awareness GNSS DOP heatmap overlay (Layer 2)
    public default void setGnssGeometryService(GnssGeometryService service) {}
    public default boolean isShowGnssDopHeatmap() { return false; }
    public default void setShowGnssDopHeatmap(boolean enabled) {}
    public default void refreshGnssDopHeatmap(long simEpochMillis) {}
    // Live Awareness GNSS reference stations overlay (Layer 3)
    public default void setGnssStationService(GnssStationService service) {}
    public default boolean isShowGnssStations() { return false; }
    public default void setShowGnssStations(boolean enabled) {}
    public default void refreshGnssStationsOverlay() {}
    // Live Awareness GNSS ionosphere heatmap overlay (Layer 4)
    public default void setGnssIonosphereService(GnssIonosphereService service) {}
    public default boolean isShowIonosphereHeatmap() { return false; }
    public default void setShowIonosphereHeatmap(boolean enabled) {}
    public default void refreshIonosphereHeatmap() {}
    // Live Awareness GNSS SBAS augmentation overlay (Layer 5)
    public default void setGnssSbasService(GnssSbasService service) {}
    public default boolean isShowSbasAugmentation() { return false; }
    public default void setShowSbasAugmentation(boolean enabled) {}
    public default void refreshSbasAugmentation() {}
    public void dispose();

}
