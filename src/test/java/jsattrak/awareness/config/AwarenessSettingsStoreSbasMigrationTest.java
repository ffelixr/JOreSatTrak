package jsattrak.awareness.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import jsattrak.awareness.LiveAwarenessService;
import jsattrak.awareness.net.LaunchApiClient;
import jsattrak.awareness.tle.TleFeedClient;
import jsattrak.utilities.GroundStationCatalogRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class AwarenessSettingsStoreSbasMigrationTest {

    @Test
    void migratesV4SettingsToV5PreservingUserSourcesTokensAndMergingLayer5Defaults(@TempDir Path tmpDir)
            throws Exception {
        Path file = tmpDir.resolve("awareness-settings-v4.json");
        String v4Json = """
                {
                  "schemaVersion": 4,
                  "autoFetchOnStartup": true,
                  "defaultHorizonDays": 3,
                  "gnssFeedEnabled": true,
                  "ionosphereMapMetric": "TEC_ANOMALY_TECU",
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
                      "authSecret": "Token user-ll2-secret",
                      "authUsername": "",
                      "refreshIntervalMinutes": 10,
                      "syncFixedPadsToGroundStations": true
                    },
                    {
                      "id": "tle-custom-bearer",
                      "feedCategory": "TLE",
                      "displayName": "Private TLE",
                      "endpointUrl": "https://tle.example.org/gp",
                      "enabled": true,
                      "priority": 1,
                      "authMode": "BEARER_TOKEN",
                      "authKeyName": "",
                      "authSecret": "bearer-token-abc-123",
                      "authUsername": "",
                      "refreshIntervalMinutes": 15,
                      "syncFixedPadsToGroundStations": false
                    }
                  ]
                }
                """;
        Files.writeString(file, v4Json);

        AwarenessSettingsStore store = new AwarenessSettingsStore(file);
        AwarenessSettings loaded = store.load();

        assertEquals(5, AwarenessSettings.CURRENT_SCHEMA_VERSION);
        assertEquals(5, loaded.getSchemaVersion());
        assertTrue(loaded.isAutoFetchOnStartup());
        assertEquals(3, loaded.getDefaultHorizonDays());
        assertEquals("TEC_ANOMALY_TECU", loaded.getIonosphereMapMetric());

        Map<String, DataSourceConfig> byId = loaded.getSources().stream()
                .collect(Collectors.toMap(DataSourceConfig::getId, Function.identity()));

        // Existing user sources and tokens preserved untouched
        assertEquals("Token user-ll2-secret", byId.get("ll2-custom").getAuthSecret());
        assertEquals("bearer-token-abc-123", byId.get("tle-custom-bearer").getAuthSecret());

        // All 5 default Layer-5 SBAS sources merged
        String[] expectedSbasIds = {
                "celestrak-sbas-tle",
                "egnos-gsc-status",
                "egnos-gsc-notices",
                "faa-waas-status",
                "sbas-ems-archive"
        };
        for (String id : expectedSbasIds) {
            assertNotNull(byId.get(id), "Missing migrated SBAS source: " + id);
        }

        DataSourceConfig emsArchive = byId.get("sbas-ems-archive");
        assertFalse(emsArchive.isEnabled(), "sbas-ems-archive must default to disabled");
        assertEquals(DataSourceConfig.FeedCategory.SBAS_MESSAGE_ARCHIVE, emsArchive.getFeedCategory());
        assertEquals(AuthMode.NONE, emsArchive.getAuthMode());

        for (String enabledId : new String[] {
                "celestrak-sbas-tle", "egnos-gsc-status", "egnos-gsc-notices", "faa-waas-status"}) {
            DataSourceConfig cfg = byId.get(enabledId);
            assertTrue(cfg.isEnabled(), enabledId + " must default to enabled");
            assertEquals(AuthMode.NONE, cfg.getAuthMode(), enabledId + " must default to AuthMode.NONE");
        }

        // Default Layer-5 preference fields initialize cleanly
        assertEquals("EGNOS", loaded.getSbasSelectedSystem());
        assertEquals("LPV_200", loaded.getSbasAlertLimitProfile());
        assertEquals("NOMINAL_SDD", loaded.getSbasIntegrityMode());
        assertTrue(loaded.isSbasShowCoverageFootprints());
        assertTrue(loaded.isSbasShowRimsStations());
        assertFalse(loaded.isSbasShowIgpGrid());
        assertEquals(0.35, loaded.getSbasOverlayOpacity(), 1e-6);
    }

    @Test
    void defaultsAndLiveAwarenessServiceCopyRoundTripAllSevenLayer5Fields(@TempDir Path tmpDir) throws Exception {
        AwarenessSettings defaults = AwarenessSettings.createDefaults();
        assertEquals(5, defaults.getSchemaVersion());
        assertEquals("EGNOS", defaults.getSbasSelectedSystem());
        assertEquals("LPV_200", defaults.getSbasAlertLimitProfile());
        assertEquals("NOMINAL_SDD", defaults.getSbasIntegrityMode());
        assertTrue(defaults.isSbasShowCoverageFootprints());
        assertTrue(defaults.isSbasShowRimsStations());
        assertFalse(defaults.isSbasShowIgpGrid());
        assertEquals(0.35, defaults.getSbasOverlayOpacity(), 1e-6);

        AwarenessSettingsStore store = new AwarenessSettingsStore(tmpDir.resolve("awareness-settings.json"));
        GroundStationCatalogRepository gsRepo = new GroundStationCatalogRepository(
                tmpDir.resolve("base.csv").toFile(),
                tmpDir.resolve("custom.csv").toFile(),
                tmpDir.resolve("launches.csv").toFile());
        LiveAwarenessService svc = new LiveAwarenessService(
                store,
                tmpDir.resolve("awareness-cache.json"),
                new LaunchApiClient(),
                new TleFeedClient(),
                gsRepo);
        try {
            AwarenessSettings custom = AwarenessSettings.createDefaults();
            custom.setSbasSelectedSystem("WAAS");
            custom.setSbasAlertLimitProfile("APV_I");
            custom.setSbasIntegrityMode("EMS_DECODED");
            custom.setSbasShowCoverageFootprints(false);
            custom.setSbasShowRimsStations(false);
            custom.setSbasShowIgpGrid(true);
            custom.setSbasOverlayOpacity(0.75);

            svc.updateSettings(custom);
            AwarenessSettings roundTripped = svc.getSettings();
            assertEquals("WAAS", roundTripped.getSbasSelectedSystem());
            assertEquals("APV_I", roundTripped.getSbasAlertLimitProfile());
            assertEquals("EMS_DECODED", roundTripped.getSbasIntegrityMode());
            assertFalse(roundTripped.isSbasShowCoverageFootprints());
            assertFalse(roundTripped.isSbasShowRimsStations());
            assertTrue(roundTripped.isSbasShowIgpGrid());
            assertEquals(0.75, roundTripped.getSbasOverlayOpacity(), 1e-6);

            // Opacity clamping check
            AwarenessSettings clamped = AwarenessSettings.createDefaults();
            clamped.setSbasOverlayOpacity(2.5);
            assertEquals(1.0, clamped.getSbasOverlayOpacity(), 1e-6);
            clamped.setSbasOverlayOpacity(-0.5);
            assertEquals(0.0, clamped.getSbasOverlayOpacity(), 1e-6);
        } finally {
            svc.shutdown();
        }
    }
}
