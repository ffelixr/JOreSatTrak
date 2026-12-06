package jsattrak.awareness.gnss.ionosphere;

/**
 * Centered IGRF-2025 geomagnetic dipole coordinate conversion between geographic
 * {@code (lat, lon, UTC)} and geomagnetic {@code (MLAT, MLT)}.
 */
public final class GeomagneticCoordUtil {

    /** Centered IGRF-2025 geomagnetic North Pole latitude (degrees). */
    public static final double POLE_LAT_DEG = 80.8;

    /** Centered IGRF-2025 geomagnetic North Pole longitude (degrees East; 72.8 deg W). */
    public static final double POLE_LON_DEG = -72.8;

    private static final double SIN_POLE_LAT = Math.sin(Math.toRadians(POLE_LAT_DEG));
    private static final double COS_POLE_LAT = Math.cos(Math.toRadians(POLE_LAT_DEG));
    private static final long MILLIS_PER_DAY = 86_400_000L;

    private GeomagneticCoordUtil() {
    }

    /**
     * Converts geographic coordinates and UTC epoch to centered-dipole geomagnetic latitude
     * ({@code mlatDeg} in {@code [-90, 90]}) and magnetic local time ({@code mltHours} in {@code [0, 24)}).
     *
     * @return {@code double[]{mlatDeg, mltHours}}
     */
    public static double[] geoToMlatMlt(double geoLatDeg, double geoLonDeg, long utcMillis) {
        if (!Double.isFinite(geoLatDeg) || !Double.isFinite(geoLonDeg)) {
            return new double[]{Double.NaN, Double.NaN};
        }

        double[] pointDipole = geoToDipoleLatLon(geoLatDeg, geoLonDeg);
        double mlatDeg = pointDipole[0];
        double pointDipoleLonDeg = pointDipole[1];

        double utcHours = Math.floorMod(utcMillis, MILLIS_PER_DAY) / 3_600_000.0;
        double subsolarGeoLonDeg = (12.0 - utcHours) * 15.0;
        double subsolarDipoleLonDeg = geoToDipoleLatLon(0.0, subsolarGeoLonDeg)[1];

        double subsolarDipoleLonOffsetHours = (pointDipoleLonDeg - subsolarDipoleLonDeg) / 15.0;
        double mltHours = ((subsolarDipoleLonOffsetHours + 12.0) % 24.0 + 24.0) % 24.0;
        if (mltHours >= 24.0) {
            mltHours = 0.0;
        }
        return new double[]{mlatDeg, mltHours};
    }

    private static double[] geoToDipoleLatLon(double geoLatDeg, double geoLonDeg) {
        double latRad = Math.toRadians(geoLatDeg);
        double dLonRad = Math.toRadians(geoLonDeg - POLE_LON_DEG);

        double sinLat = Math.sin(latRad);
        double cosLat = Math.cos(latRad);
        double cosDLon = Math.cos(dLonRad);
        double sinDLon = Math.sin(dLonRad);

        double xm = cosLat * SIN_POLE_LAT * cosDLon - sinLat * COS_POLE_LAT;
        double ym = cosLat * sinDLon;
        double zm = cosLat * COS_POLE_LAT * cosDLon + sinLat * SIN_POLE_LAT;
        double clampedZm = Math.max(-1.0, Math.min(1.0, zm));

        double mlatDeg = Math.toDegrees(Math.asin(clampedZm));
        double mlonDeg = Math.toDegrees(Math.atan2(ym, xm));
        return new double[]{mlatDeg, mlonDeg};
    }
}
