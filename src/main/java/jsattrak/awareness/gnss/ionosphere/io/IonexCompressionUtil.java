package jsattrak.awareness.gnss.ionosphere.io;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.zip.GZIPInputStream;
import org.orekit.data.DataSource;
import org.orekit.data.UnixCompressFilter;

/**
 * Automatic stream decompressor for plain, GZIP ({@code .gz}), and Unix LZW compress
 * ({@code .Z}) IONEX and IGS ROTI payloads.
 */
public final class IonexCompressionUtil {

    private IonexCompressionUtil() {
    }

    /**
     * Decompresses {@code raw} if GZIP ({@code 0x1F 0x8B} or {@code .gz}) or Unix compress
     * ({@code 0x1F 0x9D} or {@code .Z}) is detected; otherwise returns {@code raw} unchanged.
     */
    public static byte[] decompressIfNeeded(byte[] raw, String fileName) throws IOException {
        String safeName = (fileName != null && !fileName.isBlank()) ? fileName : "payload.inx";
        if (raw == null || raw.length == 0) {
            throw new IOException("Empty payload for '" + safeName + "'");
        }
        String lower = safeName.toLowerCase(Locale.US);

        if (isGzipMagic(raw) || lower.endsWith(".gz")) {
            try (GZIPInputStream gis = new GZIPInputStream(new ByteArrayInputStream(raw));
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                gis.transferTo(out);
                byte[] decoded = out.toByteArray();
                if (decoded.length == 0) {
                    throw new IOException("Decompressed GZIP payload is empty: '" + safeName + "'");
                }
                return decoded;
            } catch (IOException e) {
                throw new IOException("Failed to decompress GZIP payload '" + safeName + "': " + e.getMessage(), e);
            }
        }

        if (isUnixCompressMagic(raw) || lower.endsWith(".z")) {
            String filterName;
            if (safeName.endsWith(".Z")) {
                filterName = safeName;
            } else if (lower.endsWith(".z")) {
                filterName = safeName.substring(0, safeName.length() - 2) + ".Z";
            } else {
                filterName = safeName + ".Z";
            }
            try {
                DataSource compressed = new DataSource(filterName, () -> new ByteArrayInputStream(raw));
                DataSource filtered = new UnixCompressFilter().filter(compressed);
                try (InputStream in = filtered.getOpener().openStreamOnce();
                     ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                    in.transferTo(out);
                    byte[] decoded = out.toByteArray();
                    if (decoded.length == 0) {
                        throw new IOException("Decompressed Unix .Z payload is empty: '" + safeName + "'");
                    }
                    return decoded;
                }
            } catch (IOException e) {
                throw new IOException("Failed to decompress Unix .Z payload '" + safeName + "': " + e.getMessage(), e);
            } catch (RuntimeException e) {
                throw new IOException("Failed to decompress Unix .Z payload '" + safeName + "': " + e.getMessage(), e);
            }
        }

        return raw;
    }

    /**
     * Strips trailing {@code .gz} or {@code .Z} compression suffixes from a filename.
     */
    public static String stripCompressionSuffix(String fileName) {
        if (fileName == null) {
            return "";
        }
        String lower = fileName.toLowerCase(Locale.US);
        if (lower.endsWith(".gz")) {
            return fileName.substring(0, fileName.length() - 3);
        }
        if (lower.endsWith(".z")) {
            return fileName.substring(0, fileName.length() - 2);
        }
        return fileName;
    }

    private static boolean isGzipMagic(byte[] bytes) {
        return bytes.length >= 2 && (bytes[0] & 0xFF) == 0x1F && (bytes[1] & 0xFF) == 0x8B;
    }

    private static boolean isUnixCompressMagic(byte[] bytes) {
        return bytes.length >= 2 && (bytes[0] & 0xFF) == 0x1F && (bytes[1] & 0xFF) == 0x9D;
    }
}
