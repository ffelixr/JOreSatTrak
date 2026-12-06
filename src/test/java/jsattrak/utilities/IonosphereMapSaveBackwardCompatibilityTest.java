package jsattrak.utilities;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.Dimension;
import javax.swing.JInternalFrame;
import jsattrak.gui.J2DEarthPanel;
import jsattrak.gui.J2DPolarEarthPanel;
import jsattrak.gui.TwoDPolarViewPropertiesPanel;
import jsattrak.gui.TwoDViewPropertiesPanel;
import org.junit.jupiter.api.Test;

class IonosphereMapSaveBackwardCompatibilityTest {

    @Test
    void deserializesLegacyNullShowIonosphereHeatmapAsTrueAndRoundTripsExplicitFalse() {
        // 1. 2D Equirectangular panel: legacy .jst omits showIonosphereHeatmap (null) -> resolves to true
        J2DEarthPanel panel2d = new J2DEarthPanel();
        assertTrue(panel2d.isShowIonosphereHeatmap(), "J2DEarthPanel default must be true");

        J2DEarthPanelSave save2d = new J2DEarthPanelSave(panel2d, 10, 20, new Dimension(600, 300));
        assertEquals(Boolean.TRUE, save2d.getShowIonosphereHeatmap());
        save2d.setShowIonosphereHeatmap(null);
        assertTrue(J2DEarthPanelSave.resolveShowIonosphereHeatmapDefault(save2d.getShowIonosphereHeatmap()));

        J2DEarthPanel restoredLegacy2d = new J2DEarthPanel();
        restoredLegacy2d.setShowIonosphereHeatmap(false);
        save2d.copySettings2PanelAndFrame(restoredLegacy2d, new JInternalFrame());
        assertTrue(restoredLegacy2d.isShowIonosphereHeatmap(), "Legacy null must restore as true");

        // Round-trip explicit false for 2D
        panel2d.setShowIonosphereHeatmap(false);
        J2DEarthPanelSave save2dFalse = new J2DEarthPanelSave(panel2d, 10, 20, new Dimension(600, 300));
        assertEquals(Boolean.FALSE, save2dFalse.getShowIonosphereHeatmap());
        J2DEarthPanel restoredFalse2d = new J2DEarthPanel();
        assertTrue(restoredFalse2d.isShowIonosphereHeatmap());
        save2dFalse.copySettings2PanelAndFrame(restoredFalse2d, new JInternalFrame());
        assertFalse(restoredFalse2d.isShowIonosphereHeatmap(), "Explicit false must round-trip as false");

        // 2. 2D Polar panel: legacy .jst omits showIonosphereHeatmap (null) -> resolves to true
        J2DPolarEarthPanel panelPolar = new J2DPolarEarthPanel();
        assertTrue(panelPolar.isShowIonosphereHeatmap(), "J2DPolarEarthPanel default must be true");

        J2DPolarEarthPanelSave savePolar = new J2DPolarEarthPanelSave(panelPolar, 15, 25, new Dimension(500, 500));
        assertEquals(Boolean.TRUE, savePolar.getShowIonosphereHeatmap());
        savePolar.setShowIonosphereHeatmap(null);
        assertTrue(J2DPolarEarthPanelSave.resolveShowIonosphereHeatmapDefault(savePolar.getShowIonosphereHeatmap()));

        J2DPolarEarthPanel restoredLegacyPolar = new J2DPolarEarthPanel();
        restoredLegacyPolar.setShowIonosphereHeatmap(false);
        savePolar.copySettings2PanelAndFrame(restoredLegacyPolar, new JInternalFrame());
        assertTrue(restoredLegacyPolar.isShowIonosphereHeatmap(), "Legacy polar null must restore as true");

        // Round-trip explicit false for 2D Polar
        panelPolar.setShowIonosphereHeatmap(false);
        J2DPolarEarthPanelSave savePolarFalse = new J2DPolarEarthPanelSave(panelPolar, 15, 25, new Dimension(500, 500));
        assertEquals(Boolean.FALSE, savePolarFalse.getShowIonosphereHeatmap());
        J2DPolarEarthPanel restoredFalsePolar = new J2DPolarEarthPanel();
        assertTrue(restoredFalsePolar.isShowIonosphereHeatmap());
        savePolarFalse.copySettings2PanelAndFrame(restoredFalsePolar, new JInternalFrame());
        assertFalse(restoredFalsePolar.isShowIonosphereHeatmap(), "Explicit polar false must round-trip as false");

        // 3. Property panels synchronize showIonosphereHeatmap
        panel2d.setShowIonosphereHeatmap(false);
        TwoDViewPropertiesPanel prop2d = new TwoDViewPropertiesPanel(panel2d, null);
        panel2d.setShowIonosphereHeatmap(true);
        prop2d.saveSettings();
        assertFalse(panel2d.isShowIonosphereHeatmap(), "TwoDViewPropertiesPanel must apply saved checkbox state");

        panelPolar.setShowIonosphereHeatmap(false);
        TwoDPolarViewPropertiesPanel propPolar = new TwoDPolarViewPropertiesPanel(panelPolar, null);
        panelPolar.setShowIonosphereHeatmap(true);
        propPolar.saveSettings();
        assertFalse(panelPolar.isShowIonosphereHeatmap(),
                "TwoDPolarViewPropertiesPanel must apply saved checkbox state");
    }
}
