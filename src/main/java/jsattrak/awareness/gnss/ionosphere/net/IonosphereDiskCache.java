package jsattrak.awareness.gnss.ionosphere.net;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Bounded {@code 30 MB} LRU disk cache for live ionosphere payloads under
 * {@code ~/.joresattrak/ionosphere-cache/} with partitioned keys and atomic writes.
 */
public class IonosphereDiskCache {

    public static final long DEFAULT_MAX_BYTES = 30L * 1024L * 1024L;

    public static final String KEY_GLOTEC = "glotec-latest.json";
    public static final String KEY_PUBLIC_IONEX = "code-bkg-ionex-latest.inx";
    public static final String KEY_CDDIS_IONEX = "cddis-ionex-latest.inx";
    public static final String KEY_CDDIS_ROTI = "cddis-roti-latest.roti";
    public static final String KEY_SPACE_WEATHER = "space-weather-latest.json";

    /**
     * Immutable cached payload entry read from disk.
     */
    public record CachedBlob(String key, byte[] data, long lastModifiedMillis) {
        public CachedBlob {
            key = key != null ? key : "";
            data = data != null ? Arrays.copyOf(data, data.length) : new byte[0];
        }

        @Override
        public byte[] data() {
            return Arrays.copyOf(data, data.length);
        }
    }

    private final Path cacheDir;
    private final long maxBytes;

    public IonosphereDiskCache() {
        this(Path.of(System.getProperty("user.home"), ".joresattrak", "ionosphere-cache"), DEFAULT_MAX_BYTES);
    }

    public IonosphereDiskCache(Path cacheDir) {
        this(cacheDir, DEFAULT_MAX_BYTES);
    }

    public IonosphereDiskCache(Path cacheDir, long maxBytes) {
        this.cacheDir = Objects.requireNonNull(cacheDir, "cacheDir");
        this.maxBytes = Math.max(1L, maxBytes);
    }

    public Path getCacheDir() {
        return cacheDir;
    }

    public long getMaxBytes() {
        return maxBytes;
    }

    public synchronized void putBytes(String key, byte[] data) {
        putBytes(key, data, System.currentTimeMillis());
    }

    public synchronized void putBytes(String key, byte[] data, long timestampMillis) {
        Path target = resolveKeyPath(key);
        if (target == null || data == null || data.length == 0) {
            return;
        }
        Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp");
        try {
            Files.createDirectories(cacheDir);
            Files.write(tmp, data);
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            Files.setLastModifiedTime(target, FileTime.fromMillis(timestampMillis));
            evictIfNeeded();
        } catch (IOException ignored) {
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
            }
        }
    }

    public synchronized Optional<CachedBlob> getBytes(String key) {
        return getBytes(key, System.currentTimeMillis());
    }

    public synchronized Optional<CachedBlob> getBytes(String key, long nowMillis) {
        Path target = resolveKeyPath(key);
        if (target == null || !Files.isRegularFile(target)) {
            return Optional.empty();
        }
        try {
            byte[] bytes = Files.readAllBytes(target);
            Files.setLastModifiedTime(target, FileTime.fromMillis(nowMillis));
            return Optional.of(new CachedBlob(key, bytes, nowMillis));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    public synchronized void evictIfNeeded() {
        if (!Files.isDirectory(cacheDir)) {
            return;
        }
        List<Path> entries = new ArrayList<>();
        long totalSize = 0L;
        try (Stream<Path> walk = Files.list(cacheDir)) {
            for (Path p : walk.toList()) {
                String name = p.getFileName().toString();
                if (!Files.isRegularFile(p) || name.endsWith(".tmp")) {
                    continue;
                }
                totalSize += Files.size(p);
                entries.add(p);
            }
            if (totalSize <= maxBytes) {
                return;
            }
            entries.sort(Comparator.comparingLong(IonosphereDiskCache::lastModifiedMillisSafe));
            for (Path p : entries) {
                if (totalSize <= maxBytes) {
                    break;
                }
                long sz = Files.size(p);
                if (Files.deleteIfExists(p)) {
                    totalSize -= sz;
                }
            }
        } catch (IOException ignored) {
        }
    }

    private static long lastModifiedMillisSafe(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException e) {
            return 0L;
        }
    }

    private Path resolveKeyPath(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        String trimmed = key.trim();
        if (trimmed.contains("..") || trimmed.contains("/") || trimmed.contains("\\") || trimmed.endsWith(".tmp")) {
            return null;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (!(Character.isLetterOrDigit(c) || c == '.' || c == '-' || c == '_')) {
                return null;
            }
        }
        return cacheDir.resolve(trimmed);
    }
}
