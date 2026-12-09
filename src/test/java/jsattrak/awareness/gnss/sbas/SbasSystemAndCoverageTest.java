package jsattrak.awareness.gnss.sbas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

public class SbasSystemAndCoverageTest {

    @Test
    void resolvesPrnsToExpectedSbasSystems() {
        assertEquals(Optional.of(SbasSystem.EGNOS), SbasSystem.fromPrn(123));
        assertEquals(Optional.of(SbasSystem.EGNOS), SbasSystem.fromPrn(136));
        assertEquals(Optional.of(SbasSystem.EGNOS), SbasSystem.fromPrn(121));
        assertEquals(Optional.of(SbasSystem.WAAS), SbasSystem.fromPrn(133));
        assertEquals(Optional.of(SbasSystem.WAAS), SbasSystem.fromPrn(135));
        assertEquals(Optional.of(SbasSystem.MSAS), SbasSystem.fromPrn(129));
        assertEquals(Optional.of(SbasSystem.GAGAN), SbasSystem.fromPrn(127));
        assertEquals(Optional.of(SbasSystem.SDCM), SbasSystem.fromPrn(140));
        assertTrue(SbasSystem.fromPrn(999).isEmpty());

        for (SbasSystem sys : SbasSystem.values()) {
            assertTrue(sys.nominalUdrei() >= 0 && sys.nominalUdrei() <= 13);
            assertTrue(sys.nominalGivei() >= 0 && sys.nominalGivei() <= 14);
            assertTrue(sys.accentColorRgb() != 0);
        }
    }

    @Test
    void alertLimitProfileConstantsAndSatisfactionLogic() {
        assertEquals(40.0, SbasAlertLimitProfile.LPV_200.halMeters(), 1e-6);
        assertEquals(35.0, SbasAlertLimitProfile.LPV_200.valMeters(), 1e-6);
        assertEquals(6.0, SbasAlertLimitProfile.LPV_200.kh(), 1e-6);
        assertEquals(5.33, SbasAlertLimitProfile.LPV_200.kv(), 1e-6);

        assertTrue(SbasAlertLimitProfile.LPV_200.isSatisfiedBy(12.0, 20.0));
        assertFalse(SbasAlertLimitProfile.LPV_200.isSatisfiedBy(12.0, 36.0));
        assertFalse(SbasAlertLimitProfile.LPV_200.isSatisfiedBy(41.0, 20.0));
        assertFalse(SbasAlertLimitProfile.LPV_200.isSatisfiedBy(Double.NaN, 20.0));

        assertTrue(SbasAlertLimitProfile.NPA.isSatisfiedBy(300.0, Double.NaN));
        assertFalse(SbasAlertLimitProfile.NPA.isSatisfiedBy(600.0, Double.NaN));
        assertEquals(
                SbasAlertLimitProfile.LPV_200,
                SbasAlertLimitProfile.fromNameOrDefault("LPV-200", SbasAlertLimitProfile.NPA));
        assertEquals(
                SbasAlertLimitProfile.APV_I,
                SbasAlertLimitProfile.fromNameOrDefault("unknown", SbasAlertLimitProfile.APV_I));
    }

    @Test
    void loadsCatalogSeedWithAllSystemsStationsAndCoveragePolygons() {
        SbasCatalogSeed seed = SbasCatalogSeed.loadDefault();
        assertNotNull(seed);

        for (SbasSystem sys : SbasSystem.values()) {
            assertTrue(
                    seed.getCoverageRegions().stream().anyMatch(r -> r.system() == sys),
                    "Missing coverage region for " + sys);
            assertTrue(
                    seed.getSeedGeos().stream().anyMatch(g -> g.system() == sys),
                    "Missing seed GEO for " + sys);
        }

        assertTrue(seed.getRimsStations().size() >= 30, "Expected >= 30 RIMS/WRS/monitoring stations");
        assertTrue(seed.getRimsStations().stream()
                .anyMatch(s -> s.system() == SbasSystem.EGNOS && "MADR".equals(s.code())));
        assertTrue(seed.getRimsStations().stream()
                .anyMatch(s -> s.system() == SbasSystem.EGNOS && "TLSE".equals(s.code())));
        assertFalse(seed.getSeedNotices().isEmpty());

        // Madrid & Frankfurt inside EGNOS LPV-200 and SoL, outside WAAS
        assertTrue(seed.isCovered(SbasSystem.EGNOS, 40.42, -3.70));
        assertTrue(seed.isCovered(SbasSystem.EGNOS, 50.11, 8.68));
        assertEquals(Optional.of("LPV-200"), seed.highestTierAt(SbasSystem.EGNOS, 40.42, -3.70));
        assertEquals(Optional.of("LPV-200"), seed.highestTierAt(SbasSystem.EGNOS, 50.11, 8.68));
        assertTrue(seed.getCoverageRegions().stream()
                .anyMatch(r -> r.system() == SbasSystem.EGNOS
                        && "SoL".equals(r.serviceTier())
                        && r.containsPoint(40.42, -3.70)
                        && r.containsPoint(50.11, 8.68)));
        assertFalse(seed.isCovered(SbasSystem.WAAS, 40.42, -3.70));
        assertFalse(seed.isCovered(SbasSystem.WAAS, 50.11, 8.68));

        // Kansas City inside WAAS LPV-200, outside EGNOS
        assertTrue(seed.isCovered(SbasSystem.WAAS, 39.10, -94.58));
        assertEquals(Optional.of("LPV-200"), seed.highestTierAt(SbasSystem.WAAS, 39.10, -94.58));
        assertFalse(seed.isCovered(SbasSystem.EGNOS, 39.10, -94.58));

        // Actual sbas-catalog-seed.json SDCM OS antimeridian polygon contains both sides of +/-180
        SbasCoverageRegion sdcmOs = seed.getCoverageRegions(SbasSystem.SDCM).stream()
                .filter(r -> "OS".equals(r.serviceTier()))
                .findFirst()
                .orElseThrow();
        assertTrue(sdcmOs.antimeridianCrossing());
        assertTrue(sdcmOs.containsPoint(60.0, 165.0), "SDCM OS must contain (60.0, 165.0)");
        assertTrue(sdcmOs.containsPoint(60.0, -175.0), "SDCM OS must wrap across +/-180 to contain (60.0, -175.0)");
        assertFalse(sdcmOs.containsPoint(60.0, -165.0), "SDCM OS must exclude (60.0, -165.0) east of boundary");
        assertFalse(sdcmOs.containsPoint(40.0, 165.0), "SDCM OS must exclude (40.0, 165.0) south of boundary");
    }

    @Test
    void filtersNonFiniteVerticesInCoverageRegion() {
        SbasCoverageRegion filtered = new SbasCoverageRegion(
                SbasSystem.EGNOS,
                "OS",
                List.of(
                        new double[] {Double.NaN, 0.0},
                        new double[] {35.0, -10.0},
                        new double[] {35.0, 10.0},
                        new double[] {50.0, Double.POSITIVE_INFINITY},
                        new double[] {50.0, 10.0},
                        new double[] {50.0, -10.0}),
                false);
        assertEquals(4, filtered.polygonLatLonDeg().size());
        assertTrue(filtered.containsPoint(42.0, 0.0));
        assertFalse(filtered.containsPoint(60.0, 0.0));
    }

    @Test
    void antimeridianCrossingPolygonHandlesEastAndWestSidesCleanly() {
        SbasCoverageRegion region = new SbasCoverageRegion(
                SbasSystem.SDCM,
                "OS",
                List.of(
                        new double[] {45.0, 170.0},
                        new double[] {45.0, -170.0},
                        new double[] {65.0, -170.0},
                        new double[] {65.0, 170.0}
                ),
                true);

        assertTrue(region.containsPoint(55.0, 179.0));
        assertTrue(region.containsPoint(55.0, -179.0));
        assertFalse(region.containsPoint(55.0, 0.0));
        assertFalse(region.containsPoint(30.0, 179.0));
    }

    @Test
    void provenanceFormatsCompactAndMapBadgeSummaries() {
        SbasProvenance prov = new SbasProvenance(
                "CelesTrak SBAS",
                "EGNOS GSC",
                "EMS Decoded (EGNOS)",
                "Local EMS: egnos.ems",
                "Layer 2 Sky",
                "Layer 4 Nominal",
                1_795_132_800_000L,
                true,
                true,
                120,
                2);

        String compact = prov.compactSummary();
        String badge = prov.mapBadgeSummary();
        assertTrue(compact.contains("TRAINING"));
        assertTrue(compact.contains("CelesTrak SBAS"));
        assertTrue(compact.contains("Local EMS: egnos.ems"));
        assertTrue(compact.contains("120"));
        assertTrue(badge.contains("TRAINING"));
        assertTrue(badge.contains("EMS Decoded"));
    }
}
