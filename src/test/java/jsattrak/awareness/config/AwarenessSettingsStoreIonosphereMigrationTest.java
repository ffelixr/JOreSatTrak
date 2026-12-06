package jsattrak.awareness.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class AwarenessSettingsStoreIonosphereMigrationTest {

    @Test
    void migratesV3SettingsToV4PreservingCustomTokensAndMergingLayer4Defaults(@TempDir Path tmpDir) throws Exception {
        Path file = tmpDir.resolve("awareness-settings-v3.json");
        String v3Json = """
                {
                  "schemaVersion": 3,
                  "autoFetchOnStartup": true,
                  "defaultHorizonDays": 3,
                  "gnssFeedEnabled": true,
                  "sources": [
                    {
                      "id": "ll2-custom",
                      "feedCategory": "LAUNCH",
                      "displayName": "Custom LL2",
                      "endpointUrl": "https://ll.example.org/2.2.0/launch/",
                      "enabled": true,
                      "priority": 1,
                      "authMode": "API_KEY_HEADER",
                      "authKeyName": "Authorization",
                      "authSecret": "Token my-secret-ll2",
                      "authUsername": "",
                      "refreshIntervalMinutes": 10,
                      "syncFixedPadsToGroundStations": true
                    },
                    {
                      "id": "tle-custom",
                      "feedCategory": "TLE",
                      "displayName": "Private TLE",
                      "endpointUrl": "https://tle.example.org/gp",
                      "enabled": true,
                      "priority": 1,
                      "authMode": "BEARER_TOKEN",
                      "authKeyName": "",
                      "authSecret": "tle-bearer-token-999",
                      "authUsername": "",
                      "refreshIntervalMinutes": 15,
                      "syncFixedPadsToGroundStations": false
                    }
                  ]
                }
                """;
        Files.writeString(file, v3Json);

        AwarenessSettingsStore store = new AwarenessSettingsStore(file);
        AwarenessSettings loaded = store.load();

        assertEquals(4, AwarenessSettings.CURRENT_SCHEMA_VERSION);
        assertEquals(4, loaded.getSchemaVersion());
        assertTrue(loaded.isAutoFetchOnStartup());
        assertEquals(3, loaded.getDefaultHorizonDays());

        Map<String, DataSourceConfig> byId = loaded.getSources().stream()
                .collect(Collectors.toMap(DataSourceConfig::getId, Function.identity()));

        // Existing custom sources & tokens preserved intact
        assertEquals("Token my-secret-ll2", byId.get("ll2-custom").getAuthSecret());
        assertEquals("tle-bearer-token-999", byId.get("tle-custom").getAuthSecret());

        // All 7 default Layer-4 sources merged
        String[] expectedIds = {
                "noaa-glotec-live",
                "code-ionex-rapid",
                "bkg-igs-ionex",
                "cddis-igs-ionex",
                "noaa-swpc-kp",
                "noaa-swpc-dst",
                "noaa-swpc-f107"
        };
        for (String id : expectedIds) {
            assertNotNull(byId.get(id), "Missing migrated source: " + id);
        }

        DataSourceConfig cddis = byId.get("cddis-igs-ionex");
        assertFalse(cddis.isEnabled(), "NASA CDDIS must default to disabled");
        assertEquals(AuthMode.BEARER_TOKEN, cddis.getAuthMode());
        assertEquals(DataSourceConfig.FeedCategory.IONOSPHERE_IONEX_ARCHIVE, cddis.getFeedCategory());

        for (String id : new String[]{
                "noaa-glotec-live", "code-ionex-rapid", "bkg-igs-ionex",
                "noaa-swpc-kp", "noaa-swpc-dst", "noaa-swpc-f107"}) {
            DataSourceConfig cfg = byId.get(id);
            assertTrue(cfg.isEnabled(), id + " must default to enabled");
            assertEquals(AuthMode.NONE, cfg.getAuthMode(), id + " must default to AuthMode.NONE");
        }

        // Default Layer-4 preference fields initialize cleanly
        assertEquals("VTEC_TECU", loaded.getIonosphereMapMetric());
        assertEquals("L1_E1", loaded.getIonosphereBand());
        assertEquals(0.45, loaded.getIonosphereHeatmapOpacity(), 1e-6);
        assertFalse(loaded.isIonosphereSyncSimClock());
        assertFalse(loaded.isIonosphereShowIpps());
        assertEquals(15.0, loaded.getIonosphereRotiElevMaskDeg(), 1e-6);
    }

    @Test
    void defaultsInitializeLayer4FieldsAndRoundTrip(@TempDir Path tmpDir) throws Exception {
        AwarenessSettings defaults = AwarenessSettings.createDefaults();
        assertEquals(4, defaults.getSchemaVersion());
        assertEquals("VTEC_TECU", defaults.getIonosphereMapMetric());
        assertEquals("L1_E1", defaults.getIonosphereBand());
        assertEquals(0.45, defaults.getIonosphereHeatmapOpacity(), 1e-6);
        assertFalse(defaults.isIonosphereSyncSimClock());
        assertFalse(defaults.isIonosphereShowIpps());
        assertEquals(15.0, defaults.getIonosphereRotiElevMaskDeg(), 1e-6);

        defaults.setIonosphereMapMetric("TEC_ANOMALY_TECU");
        defaults.setIonosphereBand("L5_E5A");
        defaults.setIonosphereHeatmapOpacity(0.65);
        defaults.setIonosphereSyncSimClock(true);
        defaults.setIonosphereShowIpps(true);
        defaults.setIonosphereRotiElevMaskDeg(20.0);

        Path file = tmpDir.resolve("roundtrip-v4.json");
        AwarenessSettingsStore store = new AwarenessSettingsStore(file);
        store.save(defaults);
        AwarenessSettings reloaded = store.load();

        assertEquals("TEC_ANOMALY_TECU", reloaded.getIonosphereMapMetric());
        assertEquals("L5_E5A", reloaded.getIonosphereBand());
        assertEquals(0.65, reloaded.getIonosphereHeatmapOpacity(), 1e-6);
        assertTrue(reloaded.isIonosphereSyncSimClock());
        assertTrue(reloaded.isIonosphereShowIpps());
        assertEquals(20.0, reloaded.getIonosphereRotiElevMaskDeg(), 1e-6);
    }
}
