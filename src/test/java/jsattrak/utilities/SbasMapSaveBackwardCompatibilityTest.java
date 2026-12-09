package jsattrak.utilities;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.Dimension;
import javax.swing.JInternalFrame;
import jsattrak.gui.J2DEarthPanel;
import jsattrak.gui.J2DPolarEarthPanel;
import jsattrak.gui.TwoDPolarViewPropertiesPanel;
import jsattrak.gui.TwoDViewPropertiesPanel;
import org.junit.jupiter.api.Test;

class SbasMapSaveBackwardCompatibilityTest {

    @Test
    void deserializesLegacyNullShowSbasAugmentationAsTrueAndRoundTripsExplicitFalse() {
        // 1. 2D Equirectangular panel: legacy .jst omits showSbasAugmentation (null) -> resolves to true
        J2DEarthPanel panel2d = new J2DEarthPanel();
        assertTrue(panel2d.isShowSbasAugmentation(), "J2DEarthPanel default must be true");

        J2DEarthPanelSave save2d = new J2DEarthPanelSave(panel2d, 10, 20, new Dimension(600, 300));
        assertEquals(Boolean.TRUE, save2d.getShowSbasAugmentation());
        save2d.setShowSbasAugmentation(null);
        assertTrue(J2DEarthPanelSave.resolveShowSbasAugmentationDefault(save2d.getShowSbasAugmentation()));

        J2DEarthPanel restoredLegacy2d = new J2DEarthPanel();
        restoredLegacy2d.setShowSbasAugmentation(false);
        save2d.copySettings2PanelAndFrame(restoredLegacy2d, new JInternalFrame());
        assertTrue(restoredLegacy2d.isShowSbasAugmentation(), "Legacy null must restore as true");

        // Round-trip explicit false for 2D
        panel2d.setShowSbasAugmentation(false);
        J2DEarthPanelSave save2dFalse = new J2DEarthPanelSave(panel2d, 10, 20, new Dimension(600, 300));
        assertEquals(Boolean.FALSE, save2dFalse.getShowSbasAugmentation());
        J2DEarthPanel restoredFalse2d = new J2DEarthPanel();
        assertTrue(restoredFalse2d.isShowSbasAugmentation());
        save2dFalse.copySettings2PanelAndFrame(restoredFalse2d, new JInternalFrame());
        assertFalse(restoredFalse2d.isShowSbasAugmentation(), "Explicit false must round-trip as false");

        // 2. 2D Polar panel: legacy .jst omits showSbasAugmentation (null) -> resolves to true
        J2DPolarEarthPanel panelPolar = new J2DPolarEarthPanel();
        assertTrue(panelPolar.isShowSbasAugmentation(), "J2DPolarEarthPanel default must be true");

        J2DPolarEarthPanelSave savePolar = new J2DPolarEarthPanelSave(panelPolar, 15, 25, new Dimension(500, 500));
        assertEquals(Boolean.TRUE, savePolar.getShowSbasAugmentation());
        savePolar.setShowSbasAugmentation(null);
        assertTrue(J2DPolarEarthPanelSave.resolveShowSbasAugmentationDefault(savePolar.getShowSbasAugmentation()));

        J2DPolarEarthPanel restoredLegacyPolar = new J2DPolarEarthPanel();
        restoredLegacyPolar.setShowSbasAugmentation(false);
        savePolar.copySettings2PanelAndFrame(restoredLegacyPolar, new JInternalFrame());
        assertTrue(restoredLegacyPolar.isShowSbasAugmentation(), "Legacy polar null must restore as true");

        // Round-trip explicit false for 2D Polar
        panelPolar.setShowSbasAugmentation(false);
        J2DPolarEarthPanelSave savePolarFalse = new J2DPolarEarthPanelSave(panelPolar, 15, 25, new Dimension(500, 500));
        assertEquals(Boolean.FALSE, savePolarFalse.getShowSbasAugmentation());
        J2DPolarEarthPanel restoredFalsePolar = new J2DPolarEarthPanel();
        assertTrue(restoredFalsePolar.isShowSbasAugmentation());
        savePolarFalse.copySettings2PanelAndFrame(restoredFalsePolar, new JInternalFrame());
        assertFalse(restoredFalsePolar.isShowSbasAugmentation(), "Explicit polar false must round-trip as false");

        // 3. Property panels synchronize showSbasAugmentation
        panel2d.setShowSbasAugmentation(false);
        TwoDViewPropertiesPanel prop2d = new TwoDViewPropertiesPanel(panel2d, null);
        panel2d.setShowSbasAugmentation(true);
        prop2d.saveSettings();
        assertFalse(panel2d.isShowSbasAugmentation(), "TwoDViewPropertiesPanel must apply saved checkbox state");

        panelPolar.setShowSbasAugmentation(false);
        TwoDPolarViewPropertiesPanel propPolar = new TwoDPolarViewPropertiesPanel(panelPolar, null);
        panelPolar.setShowSbasAugmentation(true);
        propPolar.saveSettings();
        assertFalse(panelPolar.isShowSbasAugmentation(),
                "TwoDPolarViewPropertiesPanel must apply saved checkbox state");
    }
}
