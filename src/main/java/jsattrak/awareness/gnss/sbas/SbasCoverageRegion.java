package jsattrak.awareness.gnss.sbas;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Immutable regional SBAS service coverage polygon with antimeridian-safe point-in-polygon testing.
 */
public record SbasCoverageRegion(
        SbasSystem system,
        String serviceTier,
        List<double[]> polygonLatLonDeg,
        boolean antimeridianCrossing) {

    public SbasCoverageRegion {
        serviceTier = serviceTier != null ? serviceTier : "";
        if (polygonLatLonDeg == null || polygonLatLonDeg.isEmpty()) {
            polygonLatLonDeg = List.of();
        } else {
            List<double[]> copy = new ArrayList<>(polygonLatLonDeg.size());
            for (double[] pt : polygonLatLonDeg) {
                if (pt != null && pt.length >= 2
                        && Double.isFinite(pt[0]) && Double.isFinite(pt[1])) {
                    copy.add(new double[] {pt[0], pt[1]});
                }
            }
            polygonLatLonDeg = Collections.unmodifiableList(copy);
        }
    }

    /**
     * Returns {@code true} if {@code (latDeg, lonDeg)} lies inside this polygon.
     * When {@code antimeridianCrossing} is {@code true}, polygon longitudes are unwrapped
     * continuously around the polygon's reference longitude before ray-casting.
     */
    public boolean containsPoint(double latDeg, double lonDeg) {
        if (!Double.isFinite(latDeg) || !Double.isFinite(lonDeg) || latDeg < -90.0 || latDeg > 90.0) {
            return false;
        }
        int n = polygonLatLonDeg.size();
        if (n < 3) {
            return false;
        }

        double[] lats = new double[n];
        double[] lons = new double[n];
        double minLat = Double.POSITIVE_INFINITY;
        double maxLat = Double.NEGATIVE_INFINITY;
        double minLon = Double.POSITIVE_INFINITY;
        double maxLon = Double.NEGATIVE_INFINITY;

        for (int i = 0; i < n; i++) {
            double[] vertex = polygonLatLonDeg.get(i);
            double vLat = vertex[0];
            double vLon = normalizeLon180(vertex[1]);
            if (antimeridianCrossing && i > 0) {
                double prevLon = lons[i - 1];
                vLon = prevLon + wrapDelta180(vLon - prevLon);
            }
            lats[i] = vLat;
            lons[i] = vLon;
            if (vLat < minLat) {
                minLat = vLat;
            }
            if (vLat > maxLat) {
                maxLat = vLat;
            }
            if (vLon < minLon) {
                minLon = vLon;
            }
            if (vLon > maxLon) {
                maxLon = vLon;
            }
        }

        if (latDeg < minLat || latDeg > maxLat) {
            return false;
        }

        double normQueryLon = normalizeLon180(lonDeg);
        if (!antimeridianCrossing) {
            if (normQueryLon < minLon || normQueryLon > maxLon) {
                return false;
            }
            return rayCastContains(lats, lons, latDeg, normQueryLon);
        }

        for (double shift : new double[] {0.0, 360.0, -360.0}) {
            double candidateLon = normQueryLon + shift;
            if (candidateLon >= minLon && candidateLon <= maxLon
                    && rayCastContains(lats, lons, latDeg, candidateLon)) {
                return true;
            }
        }
        return false;
    }

    private static boolean rayCastContains(double[] lats, double[] lons, double testLat, double testLon) {
        boolean inside = false;
        int n = lats.length;
        for (int i = 0, j = n - 1; i < n; j = i++) {
            double yi = lats[i];
            double yj = lats[j];
            double xi = lons[i];
            double xj = lons[j];
            boolean straddlesLat = (yi > testLat) != (yj > testLat);
            if (straddlesLat) {
                double intersectLon = xj + (testLat - yj) * (xi - xj) / (yi - yj);
                if (testLon < intersectLon) {
                    inside = !inside;
                }
            }
        }
        return inside;
    }

    private static double normalizeLon180(double lonDeg) {
        double wrapped = ((lonDeg + 180.0) % 360.0 + 360.0) % 360.0 - 180.0;
        if (wrapped == -180.0 && lonDeg > 0.0) {
            return 180.0;
        }
        return wrapped;
    }

    private static double wrapDelta180(double deltaDeg) {
        return ((deltaDeg + 180.0) % 360.0 + 360.0) % 360.0 - 180.0;
    }
}
