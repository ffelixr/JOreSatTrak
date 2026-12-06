package jsattrak.awareness.gnss.ionosphere;

import java.util.Arrays;
import java.util.Objects;

/**
 * Immutable official IGS Rate-of-TEC Index (ROTI) polar grid in geomagnetic coordinates
 * ({@code MLAT x MLT}), transformable to geographic coordinates at any UTC epoch via
 * {@link GeomagneticCoordUtil}.
 */
public final class IgsRotiMap {

    private final long epochMillis;
    private final double mlatStartDeg;
    private final double mlatEndDeg;
    private final double dmlatDeg;
    private final double mltStartHours;
    private final double mltEndHours;
    private final double dmltHours;
    private final float[][] rotiTecuPerMin;
    private final boolean northernHemisphere;
    private final String sourceName;
    private final String resolvedUri;

    private final double maxRoti;
    private final double meanRoti;

    public IgsRotiMap(
            long epochMillis,
            double mlatStartDeg,
            double mlatEndDeg,
            double dmlatDeg,
            double mltStartHours,
            double mltEndHours,
            double dmltHours,
            float[][] rotiTecuPerMin,
            boolean northernHemisphere,
            String sourceName,
            String resolvedUri) {
        Objects.requireNonNull(rotiTecuPerMin, "rotiTecuPerMin");
        if (rotiTecuPerMin.length == 0 || rotiTecuPerMin[0] == null || rotiTecuPerMin[0].length == 0) {
            throw new IllegalArgumentException("rotiTecuPerMin must be non-empty");
        }
        if (dmlatDeg == 0.0 || !Double.isFinite(dmlatDeg)) {
            throw new IllegalArgumentException("dmlatDeg must be non-zero finite");
        }
        if (dmltHours == 0.0 || !Double.isFinite(dmltHours)) {
            throw new IllegalArgumentException("dmltHours must be non-zero finite");
        }
        this.epochMillis = epochMillis;
        this.mlatStartDeg = mlatStartDeg;
        this.mlatEndDeg = mlatEndDeg;
        this.dmlatDeg = dmlatDeg;
        this.mltStartHours = mltStartHours;
        this.mltEndHours = mltEndHours;
        this.dmltHours = dmltHours;
        this.rotiTecuPerMin = copyGrid(rotiTecuPerMin);
        this.northernHemisphere = northernHemisphere;
        this.sourceName = sourceName != null ? sourceName : "IGS ROTI";
        this.resolvedUri = resolvedUri != null ? resolvedUri : "";

        double max = Double.NEGATIVE_INFINITY;
        double sum = 0.0;
        long count = 0;
        for (float[] row : this.rotiTecuPerMin) {
            for (float v : row) {
                if (Float.isFinite(v)) {
                    if (v > max) {
                        max = v;
                    }
                    sum += v;
                    count++;
                }
            }
        }
        this.maxRoti = count > 0 ? max : Double.NaN;
        this.meanRoti = count > 0 ? (sum / count) : Double.NaN;
    }

    public long getEpochMillis() {
        return epochMillis;
    }

    public double getMlatStartDeg() {
        return mlatStartDeg;
    }

    public double getMlatEndDeg() {
        return mlatEndDeg;
    }

    public double getDmlatDeg() {
        return dmlatDeg;
    }

    public double getMltStartHours() {
        return mltStartHours;
    }

    public double getMltEndHours() {
        return mltEndHours;
    }

    public double getDmltHours() {
        return dmltHours;
    }

    public int getMlatCount() {
        return rotiTecuPerMin.length;
    }

    public int getMltCount() {
        return rotiTecuPerMin[0].length;
    }

    public float[][] getRotiTecuPerMin() {
        return copyGrid(rotiTecuPerMin);
    }

    public boolean isNorthernHemisphere() {
        return northernHemisphere;
    }

    public String getSourceName() {
        return sourceName;
    }

    public String getResolvedUri() {
        return resolvedUri;
    }

    public double getMaxRoti() {
        return maxRoti;
    }

    public double getMeanRoti() {
        return meanRoti;
    }

    /**
     * Converts geographic coordinates at {@code utcMillis} to geomagnetic {@code (MLAT, MLT)}
     * and bilinearly samples the polar ROTI grid, returning {@code Double.NaN} outside the
     * covered hemisphere or MLAT range.
     */
    public double sampleAtGeo(double geoLatDeg, double geoLonDeg, long utcMillis) {
        double[] mlatMlt = GeomagneticCoordUtil.geoToMlatMlt(geoLatDeg, geoLonDeg, utcMillis);
        return sampleAtMlatMlt(mlatMlt[0], mlatMlt[1]);
    }

    /**
     * Bilinearly samples the ROTI grid directly at geomagnetic {@code (mlatDeg, mltHours)}.
     */
    public double sampleAtMlatMlt(double mlatDeg, double mltHours) {
        if (!Double.isFinite(mlatDeg) || !Double.isFinite(mltHours)) {
            return Double.NaN;
        }
        if (northernHemisphere && mlatDeg < 0.0) {
            return Double.NaN;
        }
        if (!northernHemisphere && mlatDeg > 0.0) {
            return Double.NaN;
        }
        double minMlat = Math.min(mlatStartDeg, mlatEndDeg);
        double maxMlat = Math.max(mlatStartDeg, mlatEndDeg);
        if (mlatDeg < minMlat || mlatDeg > maxMlat) {
            return Double.NaN;
        }

        int nMlat = rotiTecuPerMin.length;
        int nMlt = rotiTecuPerMin[0].length;

        double fy = (mlatDeg - mlatStartDeg) / dmlatDeg;
        fy = Math.max(0.0, Math.min(nMlat - 1.0, fy));
        int i0 = (int) Math.floor(fy);
        int i1 = Math.min(i0 + 1, nMlat - 1);
        double wy = fy - i0;

        int j0;
        int j1;
        double wx;
        double stepMlt = Math.abs(dmltHours);
        if (nMlt * stepMlt >= 23.5) {
            double delta = dmltHours > 0.0
                    ? (((mltHours - mltStartHours) % 24.0) + 24.0) % 24.0
                    : (((mltStartHours - mltHours) % 24.0) + 24.0) % 24.0;
            double fx = delta / stepMlt;
            int periodCols = (int) Math.round(24.0 / stepMlt);
            int rawJ0 = (int) Math.floor(fx);
            wx = fx - rawJ0;
            j0 = Math.floorMod(rawJ0, nMlt);
            j1 = (nMlt > periodCols) ? Math.min(j0 + 1, nMlt - 1) : (j0 + 1) % nMlt;
        } else {
            double fx = (mltHours - mltStartHours) / dmltHours;
            fx = Math.max(0.0, Math.min(nMlt - 1.0, fx));
            j0 = (int) Math.floor(fx);
            j1 = Math.min(j0 + 1, nMlt - 1);
            wx = fx - j0;
        }

        return IonosphereGridEpoch.bilinearFinite(
                rotiTecuPerMin[i0][j0], rotiTecuPerMin[i0][j1],
                rotiTecuPerMin[i1][j0], rotiTecuPerMin[i1][j1],
                wx, wy);
    }

    private static float[][] copyGrid(float[][] src) {
        int cols = src[0].length;
        float[][] copy = new float[src.length][];
        for (int i = 0; i < src.length; i++) {
            if (src[i] == null || src[i].length != cols) {
                throw new IllegalArgumentException("ROTI grid column mismatch at row " + i);
            }
            copy[i] = Arrays.copyOf(src[i], cols);
        }
        return copy;
    }
}
