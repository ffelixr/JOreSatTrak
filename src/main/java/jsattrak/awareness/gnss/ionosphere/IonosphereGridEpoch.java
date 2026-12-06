package jsattrak.awareness.gnss.ionosphere;

import java.util.Arrays;
import java.util.Objects;

/**
 * Immutable single-epoch global ionospheric VTEC, RMS, and anomaly grid with
 * bilinear spatial interpolation supporting ascending/descending latitudes,
 * pole clamping, and periodic antimeridian longitude wrapping.
 */
public final class IonosphereGridEpoch {

    public static final double DEFAULT_SHELL_HEIGHT_KM = 450.0;

    private final long epochMillis;
    private final double latStartDeg;
    private final double latEndDeg;
    private final double dlatDeg;
    private final double lonStartDeg;
    private final double lonEndDeg;
    private final double dlonDeg;
    private final double shellHeightKm;
    private final float[][] vtecTecu;
    private final float[][] rmsTecu;
    private final float[][] anomalyTecu;

    private final double minVtec;
    private final double maxVtec;
    private final double meanVtec;
    private final double minAnomaly;
    private final double maxAnomaly;

    public IonosphereGridEpoch(
            long epochMillis,
            double latStartDeg,
            double latEndDeg,
            double dlatDeg,
            double lonStartDeg,
            double lonEndDeg,
            double dlonDeg,
            double shellHeightKm,
            float[][] vtecTecu,
            float[][] rmsTecu,
            float[][] anomalyTecu) {
        Objects.requireNonNull(vtecTecu, "vtecTecu");
        if (vtecTecu.length == 0 || vtecTecu[0] == null || vtecTecu[0].length == 0) {
            throw new IllegalArgumentException("vtecTecu must be non-empty");
        }
        if (dlatDeg == 0.0 || !Double.isFinite(dlatDeg)) {
            throw new IllegalArgumentException("dlatDeg must be non-zero finite: " + dlatDeg);
        }
        if (dlonDeg == 0.0 || !Double.isFinite(dlonDeg)) {
            throw new IllegalArgumentException("dlonDeg must be non-zero finite: " + dlonDeg);
        }
        this.epochMillis = epochMillis;
        this.latStartDeg = latStartDeg;
        this.latEndDeg = latEndDeg;
        this.dlatDeg = dlatDeg;
        this.lonStartDeg = lonStartDeg;
        this.lonEndDeg = lonEndDeg;
        this.dlonDeg = dlonDeg;
        this.shellHeightKm = (Double.isFinite(shellHeightKm) && shellHeightKm > 0.0)
                ? shellHeightKm : DEFAULT_SHELL_HEIGHT_KM;
        this.vtecTecu = copyGrid(vtecTecu, vtecTecu.length, vtecTecu[0].length);
        this.rmsTecu = rmsTecu != null ? copyGrid(rmsTecu, vtecTecu.length, vtecTecu[0].length) : null;
        this.anomalyTecu = anomalyTecu != null ? copyGrid(anomalyTecu, vtecTecu.length, vtecTecu[0].length) : null;

        Stats vtecStats = computeStats(this.vtecTecu);
        this.minVtec = vtecStats.min;
        this.maxVtec = vtecStats.max;
        this.meanVtec = vtecStats.mean;

        if (this.anomalyTecu != null) {
            Stats anomStats = computeStats(this.anomalyTecu);
            this.minAnomaly = anomStats.min;
            this.maxAnomaly = anomStats.max;
        } else {
            this.minAnomaly = Double.NaN;
            this.maxAnomaly = Double.NaN;
        }
    }

    /**
     * Returns a new epoch sharing all geometry and VTEC/RMS data with an updated anomaly grid.
     */
    public IonosphereGridEpoch withAnomalyGrid(float[][] newAnomalyTecu) {
        return new IonosphereGridEpoch(
                epochMillis, latStartDeg, latEndDeg, dlatDeg,
                lonStartDeg, lonEndDeg, dlonDeg, shellHeightKm,
                vtecTecu, rmsTecu, newAnomalyTecu);
    }

    public long getEpochMillis() {
        return epochMillis;
    }

    public double getLatStartDeg() {
        return latStartDeg;
    }

    public double getLatEndDeg() {
        return latEndDeg;
    }

    public double getDlatDeg() {
        return dlatDeg;
    }

    public double getLonStartDeg() {
        return lonStartDeg;
    }

    public double getLonEndDeg() {
        return lonEndDeg;
    }

    public double getDlonDeg() {
        return dlonDeg;
    }

    public double getShellHeightKm() {
        return shellHeightKm;
    }

    public int getLatCount() {
        return vtecTecu.length;
    }

    public int getLonCount() {
        return vtecTecu[0].length;
    }

    public float[][] getVtecTecu() {
        return copyGrid(vtecTecu, vtecTecu.length, vtecTecu[0].length);
    }

    public float[][] getRmsTecu() {
        return rmsTecu != null ? copyGrid(rmsTecu, rmsTecu.length, rmsTecu[0].length) : null;
    }

    public float[][] getAnomalyTecu() {
        return anomalyTecu != null ? copyGrid(anomalyTecu, anomalyTecu.length, anomalyTecu[0].length) : null;
    }

    public boolean hasRmsGrid() {
        return rmsTecu != null;
    }

    public boolean hasAnomalyGrid() {
        return anomalyTecu != null;
    }

    public float getVtecCell(int latIdx, int lonIdx) {
        return vtecTecu[latIdx][lonIdx];
    }

    public float getRmsCell(int latIdx, int lonIdx) {
        return rmsTecu != null ? rmsTecu[latIdx][lonIdx] : Float.NaN;
    }

    public float getAnomalyCell(int latIdx, int lonIdx) {
        return anomalyTecu != null ? anomalyTecu[latIdx][lonIdx] : Float.NaN;
    }

    public double getMinVtec() {
        return minVtec;
    }

    public double getMaxVtec() {
        return maxVtec;
    }

    public double getMeanVtec() {
        return meanVtec;
    }

    public double getMinAnomaly() {
        return minAnomaly;
    }

    public double getMaxAnomaly() {
        return maxAnomaly;
    }

    public double interpolateVtec(double latDeg, double lonDeg) {
        return interpolateGrid(vtecTecu, latDeg, lonDeg);
    }

    public double interpolateAnomaly(double latDeg, double lonDeg) {
        return interpolateGrid(anomalyTecu, latDeg, lonDeg);
    }

    public double interpolateRms(double latDeg, double lonDeg) {
        return interpolateGrid(rmsTecu, latDeg, lonDeg);
    }

    private double interpolateGrid(float[][] grid, double latDeg, double lonDeg) {
        if (grid == null || !Double.isFinite(latDeg) || !Double.isFinite(lonDeg)) {
            return Double.NaN;
        }
        int nLat = grid.length;
        int nLon = grid[0].length;

        double fy = (latDeg - latStartDeg) / dlatDeg;
        if (fy <= 0.0) {
            fy = 0.0;
        } else if (fy >= nLat - 1) {
            fy = nLat - 1.0;
        }
        int i0 = (int) Math.floor(fy);
        int i1 = Math.min(i0 + 1, nLat - 1);
        double wy = fy - i0;

        int j0;
        int j1;
        double wx;
        double lonSpan = nLon * Math.abs(dlonDeg);
        if (lonSpan >= 355.0) {
            double delta = dlonDeg > 0.0
                    ? (((lonDeg - lonStartDeg) % 360.0) + 360.0) % 360.0
                    : (((lonStartDeg - lonDeg) % 360.0) + 360.0) % 360.0;
            double fx = delta / Math.abs(dlonDeg);
            int periodCols = (int) Math.round(360.0 / Math.abs(dlonDeg));
            int rawJ0 = (int) Math.floor(fx);
            wx = fx - rawJ0;
            j0 = Math.floorMod(rawJ0, nLon);
            if (nLon > periodCols) {
                // Closed grid (e.g., 73 cols covering -180..+180 inclusive)
                j1 = Math.min(j0 + 1, nLon - 1);
            } else {
                // Open periodic grid (e.g., 72 cols covering -177.5..+177.5)
                j1 = (j0 + 1) % nLon;
            }
        } else {
            double fx = (lonDeg - lonStartDeg) / dlonDeg;
            if (fx <= 0.0) {
                fx = 0.0;
            } else if (fx >= nLon - 1) {
                fx = nLon - 1.0;
            }
            j0 = (int) Math.floor(fx);
            j1 = Math.min(j0 + 1, nLon - 1);
            wx = fx - j0;
        }

        return bilinearFinite(
                grid[i0][j0], grid[i0][j1],
                grid[i1][j0], grid[i1][j1],
                wx, wy);
    }

    static double bilinearFinite(
            float v00, float v01, float v10, float v11, double wx, double wy) {
        double w00 = (1.0 - wy) * (1.0 - wx);
        double w01 = (1.0 - wy) * wx;
        double w10 = wy * (1.0 - wx);
        double w11 = wy * wx;

        double sum = 0.0;
        double wSum = 0.0;
        if (Float.isFinite(v00) && w00 > 0.0) {
            sum += w00 * v00;
            wSum += w00;
        }
        if (Float.isFinite(v01) && w01 > 0.0) {
            sum += w01 * v01;
            wSum += w01;
        }
        if (Float.isFinite(v10) && w10 > 0.0) {
            sum += w10 * v10;
            wSum += w10;
        }
        if (Float.isFinite(v11) && w11 > 0.0) {
            sum += w11 * v11;
            wSum += w11;
        }
        return wSum > 0.0 ? sum / wSum : Double.NaN;
    }

    private static float[][] copyGrid(float[][] src, int expectedRows, int expectedCols) {
        if (src.length != expectedRows) {
            throw new IllegalArgumentException("Grid row count mismatch: " + src.length + " vs " + expectedRows);
        }
        float[][] copy = new float[expectedRows][];
        for (int i = 0; i < expectedRows; i++) {
            if (src[i] == null || src[i].length != expectedCols) {
                throw new IllegalArgumentException("Grid column count mismatch at row " + i);
            }
            copy[i] = Arrays.copyOf(src[i], expectedCols);
        }
        return copy;
    }

    private static Stats computeStats(float[][] grid) {
        double min = Double.POSITIVE_INFINITY;
        double max = Double.NEGATIVE_INFINITY;
        double sum = 0.0;
        long count = 0;
        for (float[] row : grid) {
            for (float v : row) {
                if (Float.isFinite(v)) {
                    if (v < min) {
                        min = v;
                    }
                    if (v > max) {
                        max = v;
                    }
                    sum += v;
                    count++;
                }
            }
        }
        if (count == 0) {
            return new Stats(Double.NaN, Double.NaN, Double.NaN);
        }
        return new Stats(min, max, sum / count);
    }

    private record Stats(double min, double max, double mean) {
    }
}
