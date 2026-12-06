package jsattrak.awareness.gnss.ionosphere.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IonosphereDiskCacheTest {

    @Test
    void atomicWriteAndReadRoundTripPreservesPartitionIsolation(@TempDir Path tempDir) throws Exception {
        IonosphereDiskCache cache = new IonosphereDiskCache(tempDir);
        assertEquals(30L * 1024L * 1024L, cache.getMaxBytes());

        byte[] glotec = "{\"type\":\"FeatureCollection\"}".getBytes(StandardCharsets.UTF_8);
        byte[] codeIonex = "CODE_IONEX_BYTES".getBytes(StandardCharsets.UTF_8);
        byte[] cddisIonex = "CDDIS_IONEX_BYTES".getBytes(StandardCharsets.UTF_8);
        byte[] cddisRoti = "CDDIS_ROTI_BYTES".getBytes(StandardCharsets.UTF_8);
        byte[] spaceWeather = "{\"kp\":[]}".getBytes(StandardCharsets.UTF_8);

        cache.putBytes(IonosphereDiskCache.KEY_GLOTEC, glotec);
        cache.putBytes(IonosphereDiskCache.KEY_PUBLIC_IONEX, codeIonex);
        cache.putBytes(IonosphereDiskCache.KEY_CDDIS_IONEX, cddisIonex);
        cache.putBytes(IonosphereDiskCache.KEY_CDDIS_ROTI, cddisRoti);
        cache.putBytes(IonosphereDiskCache.KEY_SPACE_WEATHER, spaceWeather);

        assertArrayEquals(glotec, cache.getBytes(IonosphereDiskCache.KEY_GLOTEC).orElseThrow().data());
        assertArrayEquals(codeIonex, cache.getBytes(IonosphereDiskCache.KEY_PUBLIC_IONEX).orElseThrow().data());
        assertArrayEquals(cddisIonex, cache.getBytes(IonosphereDiskCache.KEY_CDDIS_IONEX).orElseThrow().data());
        assertArrayEquals(cddisRoti, cache.getBytes(IonosphereDiskCache.KEY_CDDIS_ROTI).orElseThrow().data());
        assertArrayEquals(spaceWeather, cache.getBytes(IonosphereDiskCache.KEY_SPACE_WEATHER).orElseThrow().data());

        byte[] updatedCode = "BKG_IONEX_BYTES".getBytes(StandardCharsets.UTF_8);
        cache.putBytes(IonosphereDiskCache.KEY_PUBLIC_IONEX, updatedCode);
        assertArrayEquals(updatedCode, cache.getBytes(IonosphereDiskCache.KEY_PUBLIC_IONEX).orElseThrow().data());
        assertArrayEquals(cddisIonex, cache.getBytes(IonosphereDiskCache.KEY_CDDIS_IONEX).orElseThrow().data());

        try (Stream<Path> files = Files.list(tempDir)) {
            assertFalse(files.anyMatch(p -> p.getFileName().toString().endsWith(".tmp")),
                    "No .tmp artifacts should remain after atomic move");
        }

        assertEquals(Optional.empty(), cache.getBytes(null));
        assertEquals(Optional.empty(), cache.getBytes("   "));
        assertEquals(Optional.empty(), cache.getBytes("missing-key.bin"));
    }

    @Test
    void lruEvictionRemovesLeastRecentlyAccessedEntriesWhenExceedingMaxBytes(@TempDir Path tempDir) {
        IonosphereDiskCache cache = new IonosphereDiskCache(tempDir, 250L);

        byte[] b1 = new byte[100];
        byte[] b2 = new byte[100];
        byte[] b3 = new byte[100];
        b1[0] = 1;
        b2[0] = 2;
        b3[0] = 3;

        cache.putBytes("k1.dat", b1, 1000L);
        cache.putBytes("k2.dat", b2, 2000L);

        // Touch k1 so k2 becomes least recently used
        Optional<IonosphereDiskCache.CachedBlob> k1Read = cache.getBytes("k1.dat", 3000L);
        assertTrue(k1Read.isPresent());
        assertEquals(1, k1Read.get().data()[0]);

        // Writing k3 (total 300 > 250) must evict k2 while preserving k1 and k3
        cache.putBytes("k3.dat", b3, 4000L);

        assertTrue(cache.getBytes("k1.dat", 5000L).isPresent(), "Recently read k1 must remain");
        assertTrue(cache.getBytes("k2.dat", 5000L).isEmpty(), "Least recently used k2 must be evicted");
        assertTrue(cache.getBytes("k3.dat", 5000L).isPresent(), "Newly written k3 must remain");
    }

    @Test
    void evictIfNeededEnforcesLimitAfterExternalFileCreation(@TempDir Path tempDir) throws Exception {
        IonosphereDiskCache cache = new IonosphereDiskCache(tempDir, 150L);
        cache.putBytes("a.dat", new byte[70], 1000L);
        cache.putBytes("b.dat", new byte[70], 2000L);

        Path extra = tempDir.resolve("c.dat");
        Files.write(extra, new byte[70]);
        Files.setLastModifiedTime(extra, java.nio.file.attribute.FileTime.fromMillis(3000L));

        cache.evictIfNeeded();

        assertTrue(cache.getBytes("a.dat", 4000L).isEmpty(), "Oldest entry a.dat should be evicted");
        assertTrue(cache.getBytes("b.dat", 4000L).isPresent());
        assertTrue(cache.getBytes("c.dat", 4000L).isPresent());
    }
}
