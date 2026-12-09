package jsattrak.awareness.gnss.sbas.analysis;

import java.awt.image.BufferedImage;
import jsattrak.awareness.gnss.sbas.SbasAlertLimitProfile;
import jsattrak.awareness.gnss.sbas.SbasIntegrityMode;
import jsattrak.awareness.gnss.sbas.SbasSystem;

/**
 * Global lat/lon SBAS protection-level and alert-limit availability grid (default {@code 5° × 5°}),
 * rasterizable to an RGBA {@link BufferedImage} for 2D, 2D Polar, and 3D map overlays.
 */
public final class SbasAvailabilityGrid {

    private final long epochMillis;
    private final double resolutionDeg;
    private final double elevationMaskDeg;
    private final SbasSystem system;
    private final SbasAlertLimitProfile profile;
    private final SbasIntegrityMode mode;
    private final boolean stormCoupled;
    private final int latRows;
    private final int lonCols;
    // Row-major [r * lonCols + c], lat descending (+90 -> -90), lon ascending (-180 -> +180)
    private final double[] hplMeters;
    private final double[] vplMeters;
    private final double[] lpv200HplMeters;
    private final double[] lpv200VplMeters;
    private final boolean[] available;

    SbasAvailabilityGrid(
            long epochMillis,
            double resolutionDeg,
            double elevationMaskDeg,
            SbasSystem system,
            SbasAlertLimitProfile profile,
            SbasIntegrityMode mode,
            boolean stormCoupled,
            int latRows,
            int lonCols,
            double[] hplMeters,
            double[] vplMeters,
            double[] lpv200HplMeters,
            double[] lpv200VplMeters,
            boolean[] available) {
        this.epochMillis = epochMillis;
        this.resolutionDeg = resolutionDeg;
        this.elevationMaskDeg = elevationMaskDeg;
        this.system = system;
        this.profile = profile != null ? profile : SbasAlertLimitProfile.LPV_200;
        this.mode = mode != null ? mode : SbasIntegrityMode.NOMINAL_SDD;
        this.stormCoupled = stormCoupled;
        this.latRows = latRows;
        this.lonCols = lonCols;
        this.hplMeters = hplMeters;
        this.vplMeters = vplMeters;
        this.lpv200HplMeters = lpv200HplMeters;
        this.lpv200VplMeters = lpv200VplMeters;
        this.available = available;
    }

    public long getEpochMillis() {
        return epochMillis;
    }

    public double getResolutionDeg() {
        return resolutionDeg;
    }

    public double getElevationMaskDeg() {
        return elevationMaskDeg;
    }

    public SbasSystem getSystem() {
        return system;
    }

    public SbasAlertLimitProfile getProfile() {
        return profile;
    }

    public SbasIntegrityMode getMode() {
        return mode;
    }

    public boolean isStormCoupled() {
        return stormCoupled;
    }

    public int getLatRows() {
        return latRows;
    }

    public int getLonCols() {
        return lonCols;
    }

    public boolean isAvailable(int row, int col) {
        int idx = checkedIndex(row, col);
        return idx >= 0 && available[idx];
    }

    public double getHplMeters(int row, int col) {
        int idx = checkedIndex(row, col);
        return idx >= 0 ? hplMeters[idx] : Double.NaN;
    }

    public double getVplMeters(int row, int col) {
        int idx = checkedIndex(row, col);
        return idx >= 0 ? vplMeters[idx] : Double.NaN;
    }

    public double getLpv200HplMeters(int row, int col) {
        int idx = checkedIndex(row, col);
        return idx >= 0 ? lpv200HplMeters[idx] : Double.NaN;
    }

    public double getLpv200VplMeters(int row, int col) {
        int idx = checkedIndex(row, col);
        return idx >= 0 ? lpv200VplMeters[idx] : Double.NaN;
    }

    /**
     * Evaluates whether cell {@code (row, col)} satisfies {@code target} alert limits.
     */
    public boolean isProfileSatisfied(SbasAlertLimitProfile target, int row, int col) {
        if (target == null) {
            return false;
        }
        int idx = checkedIndex(row, col);
        if (idx < 0 || !available[idx]) {
            return false;
        }
        double h = hplForProfile(target, idx);
        double v = vplForProfile(target, idx);
        return target.isSatisfiedBy(h, v);
    }

    public boolean isAvailableAt(double latDeg, double lonDeg) {
        int idx = indexAt(latDeg, lonDeg);
        return idx >= 0 && available[idx];
    }

    public double getHplAt(double latDeg, double lonDeg) {
        int idx = indexAt(latDeg, lonDeg);
        return idx >= 0 ? hplMeters[idx] : Double.NaN;
    }

    public double getVplAt(double latDeg, double lonDeg) {
        int idx = indexAt(latDeg, lonDeg);
        return idx >= 0 ? vplMeters[idx] : Double.NaN;
    }

    public boolean isProfileSatisfiedAt(SbasAlertLimitProfile target, double latDeg, double lonDeg) {
        if (target == null) {
            return false;
        }
        int idx = indexAt(latDeg, lonDeg);
        if (idx < 0 || !available[idx]) {
            return false;
        }
        double h = hplForProfile(target, idx);
        double v = vplForProfile(target, idx);
        return target.isSatisfiedBy(h, v);
    }

    /**
     * Rasterizes SBAS availability against {@code targetProfile} into a global ARGB
     * {@link BufferedImage} ({@code lonCols × latRows}) with row 0 at North (+90°) and col 0 at -180°.
     * Cells outside active SBAS coverage / monitoring are fully transparent.
     */
    public BufferedImage renderRgbaImage(SbasAlertLimitProfile targetProfile, double opacity) {
        SbasAlertLimitProfile effectiveTarget = targetProfile != null ? targetProfile : this.profile;
        int alpha = clampAlpha((int) Math.round(Math.max(0.0, Math.min(1.0, opacity)) * 255.0));
        BufferedImage img = new BufferedImage(lonCols, latRows, BufferedImage.TYPE_INT_ARGB);
        int[] argbRow = new int[lonCols];
        for (int r = 0; r < latRows; r++) {
            int offset = r * lonCols;
            for (int c = 0; c < lonCols; c++) {
                int idx = offset + c;
                if (!available[idx]) {
                    argbRow[c] = 0x00000000;
                    continue;
                }
                double h = hplForProfile(effectiveTarget, idx);
                double v = vplForProfile(effectiveTarget, idx);
                argbRow[c] = argbForCell(effectiveTarget, h, v, alpha);
            }
            img.setRGB(0, r, lonCols, 1, argbRow, 0, lonCols);
        }
        return img;
    }

    private double hplForProfile(SbasAlertLimitProfile target, int idx) {
        double base = lpv200HplMeters[idx];
        if (!Double.isFinite(base)) {
            return Double.NaN;
        }
        return base * (target.kh() / SbasAlertLimitProfile.LPV_200.kh());
    }

    private double vplForProfile(SbasAlertLimitProfile target, int idx) {
        if (Double.isNaN(target.kv())) {
            return Double.NaN;
        }
        double base = lpv200VplMeters[idx];
        if (!Double.isFinite(base)) {
            return Double.NaN;
        }
        return base * (target.kv() / SbasAlertLimitProfile.LPV_200.kv());
    }

    private static int argbForCell(SbasAlertLimitProfile target, double hplM, double vplM, int alpha) {
        if (!Double.isFinite(hplM)) {
            return 0x00000000;
        }
        double hRatio = hplM / target.halMeters();
        double maxRatio = hRatio;
        if (!Double.isNaN(target.valMeters())) {
            if (!Double.isFinite(vplM)) {
                return (alpha << 24) | 0xE5484D;
            }
            maxRatio = Math.max(maxRatio, vplM / target.valMeters());
        }
        int a = alpha << 24;
        if (maxRatio <= 0.55) {
            return a | 0x1B8A5A; // Deep pass margin
        }
        if (maxRatio <= 0.85) {
            return a | 0x52C41A; // Nominal available
        }
        if (maxRatio <= 1.0) {
            return a | 0xFADB14; // Tight margin
        }
        if (maxRatio <= 1.5) {
            return a | 0xFA8C16; // Alert limit exceeded
        }
        return a | 0xE5484D; // Severe exceedance
    }

    private int indexAt(double latDeg, double lonDeg) {
        if (!Double.isFinite(latDeg) || !Double.isFinite(lonDeg)) {
            return -1;
        }
        double wrappedLon = ((lonDeg + 180.0) % 360.0 + 360.0) % 360.0 - 180.0;
        int r = Math.max(0, Math.min(latRows - 1, (int) Math.floor((90.0 - latDeg) / resolutionDeg)));
        int c = Math.max(0, Math.min(lonCols - 1, (int) Math.floor((wrappedLon + 180.0) / resolutionDeg)));
        return r * lonCols + c;
    }

    private int checkedIndex(int row, int col) {
        if (row < 0 || row >= latRows || col < 0 || col >= lonCols) {
            return -1;
        }
        return row * lonCols + col;
    }

    private static int clampAlpha(int alpha) {
        return Math.max(0, Math.min(255, alpha));
    }
}
