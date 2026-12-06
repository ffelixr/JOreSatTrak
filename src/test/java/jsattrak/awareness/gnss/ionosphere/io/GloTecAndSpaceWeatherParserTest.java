package jsattrak.awareness.gnss.ionosphere.io;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import jsattrak.awareness.gnss.ionosphere.IonosphereDataset;
import jsattrak.awareness.gnss.ionosphere.IonosphereGridEpoch;
import jsattrak.awareness.gnss.ionosphere.IonosphereProductType;
import jsattrak.awareness.gnss.ionosphere.SpaceWeatherSnapshot;
import org.junit.jupiter.api.Test;

class GloTecAndSpaceWeatherParserTest {

    @Test
    void parsesGloTecPointAndPolygonGeoJsonIntoEpochAndDataset() throws Exception {
        String frame1 = """
                {
                  "type": "FeatureCollection",
                  "features": [
                    {
                      "type": "Feature",
                      "geometry": { "type": "Point", "coordinates": [-5.0, 40.0] },
                      "properties": { "tec": 24.5, "anomaly": 3.2, "quality_flag": 1, "time": "2026-12-06T12:00:00Z" }
                    },
                    {
                      "type": "Feature",
                      "geometry": { "type": "Point", "coordinates": [0.0, 40.0] },
                      "properties": { "tec": 26.0, "anomaly": 4.0, "quality_flag": 1, "time": "2026-12-06T12:00:00Z" }
                    },
                    {
                      "type": "Feature",
                      "geometry": { "type": "Point", "coordinates": [-5.0, 42.5] },
                      "properties": { "tec": 21.0, "anomaly": 1.5, "quality_flag": 0, "time": "2026-12-06T12:00:00Z" }
                    },
                    {
                      "type": "Feature",
                      "geometry": { "type": "Point", "coordinates": [0.0, 42.5] },
                      "properties": { "tec": 22.5, "anomaly": 2.0, "quality_flag": 1, "time": "2026-12-06T12:00:00Z" }
                    }
                  ]
                }
                """;

        // Polygon cell variant centered at (-5, 40), (0, 40), (-5, 42.5), (0, 42.5)
        String frame2 = """
                {
                  "type": "FeatureCollection",
                  "features": [
                    {
                      "type": "Feature",
                      "geometry": {
                        "type": "Polygon",
                        "coordinates": [[[-7.5, 38.75], [-2.5, 38.75], [-2.5, 41.25], [-7.5, 41.25], [-7.5, 38.75]]]
                      },
                      "properties": { "tec": 28.0, "anomaly": 6.5, "quality_flag": 1, "time": "2026-12-06T13:00:00Z" }
                    },
                    {
                      "type": "Feature",
                      "geometry": { "type": "Point", "coordinates": [0.0, 40.0] },
                      "properties": { "tec": 30.0, "anomaly": 7.0, "quality_flag": 1, "time": "2026-12-06T13:00:00Z" }
                    },
                    {
                      "type": "Feature",
                      "geometry": { "type": "Point", "coordinates": [-5.0, 42.5] },
                      "properties": { "tec": 25.0, "anomaly": 5.0, "quality_flag": 1, "time": "2026-12-06T13:00:00Z" }
                    },
                    {
                      "type": "Feature",
                      "geometry": { "type": "Point", "coordinates": [0.0, 42.5] },
                      "properties": { "tec": null, "anomaly": null, "quality_flag": 0, "time": "2026-12-06T13:00:00Z" }
                    }
                  ]
                }
                """;

        IonosphereGridEpoch ep1 = GloTecGeoJsonParser.parseEpoch(frame1);
        assertEquals(Instant.parse("2026-12-06T12:00:00Z").toEpochMilli(), ep1.getEpochMillis());
        assertEquals(2.5, ep1.getDlatDeg(), 1e-6);
        assertEquals(5.0, ep1.getDlonDeg(), 1e-6);
        assertEquals(24.5, ep1.interpolateVtec(40.0, -5.0), 1e-4);
        assertEquals(4.0, ep1.interpolateAnomaly(40.0, 0.0), 1e-4);

        IonosphereDataset ds = GloTecGeoJsonParser.parseSeries(
                List.of(frame2, frame1), "NOAA SWPC GloTEC", "https://services.swpc.noaa.gov/products/glotec/");
        assertEquals(2, ds.getEpochCount());
        assertEquals(IonosphereProductType.GLOTEC_LIVE, ds.getProductType());
        assertEquals("30-day median (NOAA GloTEC)", ds.getAnomalyBaselineLabel());
        assertFalse(ds.isTrainingScenario());
        assertEquals(Instant.parse("2026-12-06T12:00:00Z").toEpochMilli(), ds.getFirstEpochMillis());
        assertEquals(Instant.parse("2026-12-06T13:00:00Z").toEpochMilli(), ds.getLastEpochMillis());

        IonosphereGridEpoch ep2 = ds.getEpochs().get(1);
        assertEquals(28.0, ep2.interpolateVtec(40.0, -5.0), 1e-4);
        assertTrue(Float.isNaN(ep2.getVtecCell(1, 1)));

        assertThrows(IOException.class, () -> GloTecGeoJsonParser.parseEpoch("{bad json"));
        assertThrows(IOException.class, () -> GloTecGeoJsonParser.parseSeries(List.of(), "NOAA", ""));
    }

    @Test
    void parsesNoaaHeaderRowArraysAndObjectArraysIntoSpaceWeatherSnapshot() throws Exception {
        String kpHeaderArray = """
                [
                  ["time_tag","Kp","a_running","station_count"],
                  ["2026-12-06 06:00:00.000","3.33","18","8"],
                  ["2026-12-06 09:00:00.000","6.67","94","8"]
                ]
                """;
        String dstHeaderArray = """
                [
                  ["time_tag","dst"],
                  ["2026-12-06 08:00:00.000","-45"],
                  ["2026-12-06 09:00:00.000","-135"]
                ]
                """;
        String f107HeaderArray = """
                [
                  ["time_tag","flux"],
                  ["2026-12-05 20:00:00.000","168.4"],
                  ["2026-12-06 20:00:00.000","182.5"]
                ]
                """;

        long fetchedAt = 1_796_558_400_000L;
        SpaceWeatherSnapshot snap = SpaceWeatherJsonParser.parseCombined(
                kpHeaderArray, dstHeaderArray, f107HeaderArray, fetchedAt);

        assertEquals(fetchedAt, snap.fetchedAtMillis());
        assertEquals(6.67, snap.latestKp(), 1e-4);
        assertEquals(2, snap.noaaGScale());
        assertEquals(-135.0, snap.latestDstNt(), 1e-4);
        assertEquals(182.5, snap.latestF107Sfu(), 1e-4);
        assertEquals(SpaceWeatherSnapshot.DisturbanceLevel.STRONG_STORM, snap.globalLevel());
        assertEquals(2, snap.kpSeries().size());
        assertEquals(2, snap.dstSeries().size());
        assertTrue(snap.kpSourceLabel().contains("Kp"));
        assertTrue(snap.dstSourceLabel().contains("Dst"));
        assertTrue(snap.f107SourceLabel().contains("F10.7"));

        // Also test object-array SWPC variant
        String kpObjArray = """
                [
                  {"time_tag":"2026-12-06T09:00:00","Kp":8.33,"a_running":236,"station_count":8}
                ]
                """;
        SpaceWeatherSnapshot stormSnap = SpaceWeatherJsonParser.parseCombined(kpObjArray, null, null, fetchedAt);
        assertEquals(8.33, stormSnap.latestKp(), 1e-4);
        assertEquals(4, stormSnap.noaaGScale());
        assertTrue(Double.isNaN(stormSnap.latestDstNt()));
        assertTrue(Double.isNaN(stormSnap.latestF107Sfu()));

        assertThrows(IOException.class, () -> SpaceWeatherJsonParser.parseCombined(null, null, null, fetchedAt));
        assertThrows(IOException.class, () -> SpaceWeatherJsonParser.parseCombined("{invalid", dstHeaderArray, f107HeaderArray, fetchedAt));
    }

    @Test
    void parseSeriesSafelySkipsNonFeatureCollectionArrayPayloadsAndUnwrapsFeatureCollectionArrays()
            throws Exception {
        String validFrame = """
                {
                  "type": "FeatureCollection",
                  "features": [
                    {
                      "type": "Feature",
                      "geometry": { "type": "Point", "coordinates": [0.0, 40.0] },
                      "properties": { "tec": 22.0, "anomaly": 1.5, "time": "2026-12-06T12:00:00Z" }
                    }
                  ]
                }
                """;
        String indexArray = """
                [{"url":"/products/glotec/f1.geojson","time_tag":"2026-12-06T12:00:00Z"}]
                """;
        String wrappedFeatureCollectionArray = "[" + validFrame + "]";

        IonosphereDataset ds = GloTecGeoJsonParser.parseSeries(
                List.of(indexArray, wrappedFeatureCollectionArray),
                "NOAA SWPC GloTEC",
                "https://services.swpc.noaa.gov/products/glotec/");
        assertEquals(1, ds.getEpochCount());
        assertEquals(22.0, ds.getEpochs().get(0).interpolateVtec(40.0, 0.0), 1e-4);
    }
}
