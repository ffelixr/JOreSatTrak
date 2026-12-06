package jsattrak.awareness.gnss.ionosphere;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

public class GeomagneticCoordUtilTest {

    @Test
    void centeredIgrf2025NorthPoleMapsToNinetyDegreesMlat() {
        long utc = 1_796_558_400_000L; // 2026-12-06 12:00 UTC
        double[] coords = GeomagneticCoordUtil.geoToMlatMlt(80.8, -72.8, utc);
        assertEquals(2, coords.length);
        assertTrue(coords[0] >= 89.5 && coords[0] <= 90.0,
                "Expected MLAT in [89.5, 90.0], got " + coords[0]);
        assertTrue(coords[1] >= 0.0 && coords[1] < 24.0,
                "Expected normalized MLT in [0, 24), got " + coords[1]);
    }

    @Test
    void southernHemisphereMapsNegativeMlatAndReturnsNaNForNorthernRotiMap() {
        long utc = 1_796_558_400_000L;
        double[] southCoords = GeomagneticCoordUtil.geoToMlatMlt(-65.0, 120.0, utc);
        assertTrue(southCoords[0] < 0.0, "Expected negative MLAT, got " + southCoords[0]);

        int nMlat = 21; // 50 .. 90 step 2 deg
        int nMlt = 24;  // 0 .. 23 step 1 h
        float[][] grid = new float[nMlat][nMlt];
        for (int i = 0; i < nMlat; i++) {
            for (int j = 0; j < nMlt; j++) {
                grid[i][j] = (float) (0.2 + 0.05 * i);
            }
        }
        IgsRotiMap rotiMap = new IgsRotiMap(
                utc, 50.0, 90.0, 2.0, 0.0, 23.0, 1.0,
                grid, true, "CDDIS IGS ROTI", "https://cddis.nasa.gov/roti");

        assertTrue(Double.isNaN(rotiMap.sampleAtGeo(-65.0, 120.0, utc)));
        double northVal = rotiMap.sampleAtGeo(69.6, 18.9, utc); // Tromso auroral oval
        assertTrue(Double.isFinite(northVal) && northVal > 0.0,
                "Expected finite northern ROTI value, got " + northVal);
    }

    @Test
    void mltStaysNormalizedAndAdvancesBySixHoursAcrossSixUtcHours() {
        long utc0 = 1_796_515_200_000L; // 2026-12-06 00:00 UTC
        double lat = 65.0;
        double lon = 15.0;

        for (int hour = 0; hour < 24; hour++) {
            double[] c = GeomagneticCoordUtil.geoToMlatMlt(lat, lon, utc0 + hour * 3600_000L);
            assertTrue(c[1] >= 0.0 && c[1] < 24.0, "MLT out of range: " + c[1]);
        }

        double mlt0 = GeomagneticCoordUtil.geoToMlatMlt(lat, lon, utc0 + 6L * 3600_000L)[1];
        double mlt6 = GeomagneticCoordUtil.geoToMlatMlt(lat, lon, utc0 + 12L * 3600_000L)[1];
        double delta = ((mlt6 - mlt0) + 24.0) % 24.0;
        assertEquals(6.0, delta, 0.25, "MLT should advance by ~6h over 6 UTC hours");
    }
}
