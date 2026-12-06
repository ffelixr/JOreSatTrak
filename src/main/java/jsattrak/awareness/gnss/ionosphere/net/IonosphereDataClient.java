package jsattrak.awareness.gnss.ionosphere.net;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import jsattrak.awareness.config.DataSourceConfig;
import jsattrak.awareness.gnss.ionosphere.IgsRotiMap;
import jsattrak.awareness.gnss.ionosphere.IonosphereDataset;
import jsattrak.awareness.gnss.ionosphere.IonosphereProductType;
import jsattrak.awareness.gnss.ionosphere.SpaceWeatherSnapshot;
import jsattrak.awareness.gnss.ionosphere.io.GloTecGeoJsonParser;
import jsattrak.awareness.gnss.ionosphere.io.IgsRotiParser;
import jsattrak.awareness.gnss.ionosphere.io.IonexCompressionUtil;
import jsattrak.awareness.gnss.ionosphere.io.IonexParser;
import jsattrak.awareness.gnss.ionosphere.io.SpaceWeatherJsonParser;
import jsattrak.awareness.net.ConnectionTestResult;
import jsattrak.awareness.net.HttpRequestAuthApplier;

/**
 * Live acquisition HTTP client for NOAA GloTEC, public {@code CODE -> BKG} IONEX failover,
 * parallel NASA CDDIS IONEX + IGS ROTI with host-scoped Bearer token redirects, and NOAA SWPC
 * space-weather indices ({@code Kp}, {@code Dst}, {@code F10.7}).
 */
public class IonosphereDataClient {

    public static final String CDDIS_AUTH_WARNING =
            "CDDIS requires a NASA Earthdata Bearer Token — configure in Sources";

    private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(20);
    private static final int MAX_REDIRECTS = 5;
    private static final int MAX_GLOTEC_FRAMES = 24;
    private static final long GLOTEC_WINDOW_MS = 24L * 3_600_000L;
    private static final int PUBLIC_IONEX_LOOKBACK_DAYS = 3;
    private static final int CDDIS_IONEX_LOOKBACK_DAYS = 14;
    private static final int CDDIS_ROTI_LOOKBACK_DAYS = 5;
    private static final long GPS_EPOCH_MILLIS = 315_964_800_000L;
    private static final long MILLIS_PER_DAY = 86_400_000L;

    private static final Pattern HREF_PATTERN =
            Pattern.compile("href\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern YEAR_DOY_PATTERN = Pattern.compile("(20\\d{2})(\\d{3})");
    private static final Pattern SHORT_DOY_PATTERN = Pattern.compile("(\\d{3})0\\.(\\d{2})[if]", Pattern.CASE_INSENSITIVE);
    private static final Pattern GLOTEC_COMPACT_TS_PATTERN =
            Pattern.compile("(20\\d{2})(\\d{2})(\\d{2})[T_]?(\\d{2})(\\d{2})(\\d{2})?Z?");
    private static final Pattern SUBDIR_PATTERN = Pattern.compile("^(?:20\\d{2}|\\d{4})/$");

    /**
     * Combined result of synchronizing all enabled ionosphere and space-weather sources.
     */
    public record LiveSyncResult(
            IonosphereDataset glotecDataset,
            IonosphereDataset publicIonexDataset,
            IonosphereDataset cddisIonexDataset,
            IgsRotiMap cddisRotiMap,
            SpaceWeatherSnapshot spaceWeather,
            List<String> warnings,
            boolean anySucceeded) {

        public LiveSyncResult {
            warnings = warnings != null ? List.copyOf(warnings) : List.of();
        }
    }

    private final HttpClient httpClient;
    private final Duration requestTimeout;
    private final IonosphereDiskCache diskCache;
    private final Predicate<String> allowedAuthHostPredicate;

    public IonosphereDataClient() {
        this(HttpClient.newBuilder()
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .connectTimeout(DEFAULT_CONNECT_TIMEOUT)
                        .build(),
                DEFAULT_REQUEST_TIMEOUT,
                new IonosphereDiskCache(),
                IonosphereDataClient::isDefaultAllowedAuthHost);
    }

    public IonosphereDataClient(
            HttpClient httpClient,
            Duration requestTimeout,
            IonosphereDiskCache diskCache,
            Predicate<String> allowedAuthHostPredicate) {
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        this.requestTimeout = requestTimeout != null ? requestTimeout : DEFAULT_REQUEST_TIMEOUT;
        this.diskCache = diskCache != null ? diskCache : new IonosphereDiskCache();
        this.allowedAuthHostPredicate = allowedAuthHostPredicate != null
                ? allowedAuthHostPredicate : IonosphereDataClient::isDefaultAllowedAuthHost;
    }

    public IonosphereDiskCache getDiskCache() {
        return diskCache;
    }

    /**
     * Concurrently fetches enabled GloTEC, public {@code CODE -> BKG} IONEX, parallel CDDIS
     * IONEX + ROTI, and NOAA SWPC space-weather feeds.
     */
    public LiveSyncResult fetchAllEnabled(List<DataSourceConfig> sources, long nowMillis) {
        List<DataSourceConfig> safeSources = sources != null ? sources : List.of();
        List<DataSourceConfig> glotecSources = filterAndSort(safeSources,
                DataSourceConfig.FeedCategory.IONOSPHERE_TEC_REALTIME, s -> true);
        List<DataSourceConfig> publicIonexSources = filterAndSort(safeSources,
                DataSourceConfig.FeedCategory.IONOSPHERE_IONEX_ARCHIVE,
                s -> !"CDDIS".equalsIgnoreCase(s.getProviderScope()));
        List<DataSourceConfig> cddisSources = filterAndSort(safeSources,
                DataSourceConfig.FeedCategory.IONOSPHERE_IONEX_ARCHIVE,
                s -> "CDDIS".equalsIgnoreCase(s.getProviderScope()));
        List<DataSourceConfig> spaceWeatherSources = filterAndSort(safeSources,
                DataSourceConfig.FeedCategory.SPACE_WEATHER_INDICES, s -> true);

        ExecutorService pool = Executors.newFixedThreadPool(4, daemonFactory("ionosphere-sync-"));
        try {
            Future<FetchOutcome<IonosphereDataset>> glotecFuture =
                    pool.submit(() -> fetchGlotecPipeline(glotecSources, nowMillis));
            Future<FetchOutcome<IonosphereDataset>> publicIonexFuture =
                    pool.submit(() -> fetchPublicIonexPipeline(publicIonexSources, nowMillis));
            Future<CddisOutcome> cddisFuture =
                    pool.submit(() -> fetchCddisPipeline(cddisSources, nowMillis));
            Future<FetchOutcome<SpaceWeatherSnapshot>> swFuture =
                    pool.submit(() -> fetchSpaceWeatherPipeline(spaceWeatherSources, nowMillis));

            FetchOutcome<IonosphereDataset> glotecOut = awaitOutcome(glotecFuture, "GloTEC");
            FetchOutcome<IonosphereDataset> publicIonexOut = awaitOutcome(publicIonexFuture, "Public IONEX");
            CddisOutcome cddisOut = awaitCddisOutcome(cddisFuture);
            FetchOutcome<SpaceWeatherSnapshot> swOut = awaitOutcome(swFuture, "Space Weather");

            List<String> warnings = new ArrayList<>();
            warnings.addAll(glotecOut.warnings);
            warnings.addAll(publicIonexOut.warnings);
            warnings.addAll(cddisOut.warnings);
            warnings.addAll(swOut.warnings);

            boolean anySucceeded = glotecOut.value != null
                    || publicIonexOut.value != null
                    || cddisOut.ionex != null
                    || cddisOut.roti != null
                    || swOut.value != null;

            return new LiveSyncResult(
                    glotecOut.value,
                    publicIonexOut.value,
                    cddisOut.ionex,
                    cddisOut.roti,
                    swOut.value,
                    warnings,
                    anySucceeded);
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * Tests connectivity, redirect auth scoping, and payload parsing for a single ionosphere or
     * space-weather {@link DataSourceConfig}.
     */
    public ConnectionTestResult testConnection(DataSourceConfig config) {
        if (config == null || config.getEndpointUrl() == null || config.getEndpointUrl().isBlank()) {
            return new ConnectionTestResult(false, 0, 0, "Endpoint URL is empty");
        }
        DataSourceConfig.FeedCategory cat = config.getFeedCategory();
        if (cat == null) {
            return new ConnectionTestResult(false, 0, 0, "Unsupported feed category");
        }
        long nowMillis = System.currentTimeMillis();
        try {
            return switch (cat) {
                case IONOSPHERE_TEC_REALTIME -> testGlotecConnection(config, nowMillis);
                case IONOSPHERE_IONEX_ARCHIVE -> testIonexConnection(config, nowMillis);
                case SPACE_WEATHER_INDICES -> testSpaceWeatherConnection(config, nowMillis);
                default -> new ConnectionTestResult(false, 0, 0, "Unsupported ionosphere category: " + cat);
            };
        } catch (HttpStatusException e) {
            if ("CDDIS".equalsIgnoreCase(config.getProviderScope()) && (e.statusCode == 401 || e.statusCode == 403)) {
                return new ConnectionTestResult(false, e.statusCode, 0, CDDIS_AUTH_WARNING);
            }
            return new ConnectionTestResult(false, e.statusCode, 0, e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new ConnectionTestResult(false, 0, 0, "Connection test interrupted");
        } catch (Exception e) {
            String msg = e.getMessage();
            return new ConnectionTestResult(false, 0, 0,
                    (msg != null && !msg.isBlank()) ? msg : e.getClass().getSimpleName());
        }
    }

    private ConnectionTestResult testGlotecConnection(DataSourceConfig config, long nowMillis)
            throws IOException, InterruptedException {
        GlotecFetchResult res = fetchGlotecFromSource(config, nowMillis, 2);
        return new ConnectionTestResult(true, 200, res.dataset.getEpochCount(),
                "OK (" + res.dataset.getEpochCount() + " GloTEC epoch(s) parsed)");
    }

    private ConnectionTestResult testIonexConnection(DataSourceConfig config, long nowMillis)
            throws IOException, InterruptedException {
        if ("CDDIS".equalsIgnoreCase(config.getProviderScope())) {
            IonexFetchResult ionex = fetchCddisIonexFromSource(config, nowMillis);
            if (ionex != null) {
                return new ConnectionTestResult(true, 200, ionex.dataset.getEpochCount(),
                        "OK (" + ionex.dataset.getEpochCount() + " CDDIS IONEX epoch(s) parsed)");
            }
            RotiFetchResult roti = fetchCddisRotiFromSource(config, nowMillis);
            if (roti != null) {
                return new ConnectionTestResult(true, 200, 1,
                        "OK (IGS ROTI map parsed from " + roti.resolvedUri + ")");
            }
            return new ConnectionTestResult(false, 404, 0, "No CDDIS IONEX or ROTI files found at endpoint");
        }
        IonexFetchResult res = fetchPublicIonexFromSource(config, nowMillis);
        return new ConnectionTestResult(true, 200, res.dataset.getEpochCount(),
                "OK (" + res.dataset.getEpochCount() + " IONEX epoch(s) parsed)");
    }

    private ConnectionTestResult testSpaceWeatherConnection(DataSourceConfig config, long nowMillis)
            throws IOException, InterruptedException {
        FetchPayload payload = fetchWithManualRedirects(config.getEndpointUrl(), config);
        String body = new String(payload.bytes, StandardCharsets.UTF_8);
        String scope = resolveSpaceWeatherScope(config);
        SpaceWeatherSnapshot snap = switch (scope) {
            case "DST" -> SpaceWeatherJsonParser.parseCombined(null, body, null, nowMillis);
            case "F107" -> SpaceWeatherJsonParser.parseCombined(null, null, body, nowMillis);
            default -> SpaceWeatherJsonParser.parseCombined(body, null, null, nowMillis);
        };
        int count = switch (scope) {
            case "DST" -> snap.dstSeries().size();
            case "F107" -> snap.dstSeries().isEmpty() && Double.isFinite(snap.latestF107Sfu()) ? 1 : 0;
            default -> snap.kpSeries().size();
        };
        return new ConnectionTestResult(true, payload.statusCode, Math.max(1, count),
                "OK (" + Math.max(1, count) + " space-weather record(s) parsed)");
    }

    private FetchOutcome<IonosphereDataset> fetchGlotecPipeline(
            List<DataSourceConfig> sources, long nowMillis) {
        if (sources.isEmpty()) {
            return new FetchOutcome<>(null, List.of());
        }
        List<String> warnings = new ArrayList<>();
        for (DataSourceConfig source : sources) {
            try {
                GlotecFetchResult res = fetchGlotecFromSource(source, nowMillis, MAX_GLOTEC_FRAMES);
                diskCache.putBytes(IonosphereDiskCache.KEY_GLOTEC, res.cachedJsonBytes, nowMillis);
                return new FetchOutcome<>(res.dataset, warnings);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                warnings.add("GloTEC fetch interrupted for " + sourceLabel(source, "NOAA GloTEC"));
                return new FetchOutcome<>(null, warnings);
            } catch (Exception e) {
                warnings.add(sourceLabel(source, "NOAA GloTEC") + ": " + nonBlankError(e));
            }
        }
        return new FetchOutcome<>(null, warnings);
    }

    private GlotecFetchResult fetchGlotecFromSource(
            DataSourceConfig source, long nowMillis, int maxFrames) throws IOException, InterruptedException {
        FetchPayload root = fetchWithManualRedirects(source.getEndpointUrl(), source);
        String text = new String(root.bytes, StandardCharsets.UTF_8).trim();
        String sourceName = sourceLabel(source, "NOAA GloTEC");

        if (text.startsWith("{")) {
            IonosphereDataset ds = GloTecGeoJsonParser.parseSeries(
                    List.of(text), sourceName, root.finalUri.toString(), nowMillis);
            return new GlotecFetchResult(ds, root.bytes);
        }

        List<GlotecFrameRef> refs = List.of();
        URI listingUri = root.finalUri;
        if (text.startsWith("[")) {
            refs = parseGlotecJsonIndex(text, listingUri);
            if (refs.isEmpty()) {
                IonosphereDataset ds = GloTecGeoJsonParser.parseSeries(
                        List.of(text), sourceName, listingUri.toString(), nowMillis);
                return new GlotecFetchResult(ds, text.getBytes(StandardCharsets.UTF_8));
            }
        } else {
            String jsonIndexHref = findGlotecJsonIndexHref(text);
            if (jsonIndexHref != null) {
                URI indexUri = listingUri.resolve(jsonIndexHref);
                FetchPayload indexPayload = fetchWithManualRedirects(indexUri.toString(), source);
                listingUri = indexPayload.finalUri;
                String indexText = new String(indexPayload.bytes, StandardCharsets.UTF_8).trim();
                if (indexText.startsWith("{")) {
                    IonosphereDataset ds = GloTecGeoJsonParser.parseSeries(
                            List.of(indexText), sourceName, listingUri.toString(), nowMillis);
                    return new GlotecFetchResult(ds, indexPayload.bytes);
                }
                if (indexText.startsWith("[")) {
                    refs = parseGlotecJsonIndex(indexText, listingUri);
                    if (refs.isEmpty()) {
                        IonosphereDataset ds = GloTecGeoJsonParser.parseSeries(
                                List.of(indexText), sourceName, listingUri.toString(), nowMillis);
                        return new GlotecFetchResult(ds, indexPayload.bytes);
                    }
                }
            }
            if (refs.isEmpty()) {
                refs = parseGlotecHtmlLinks(text, listingUri);
            }
        }

        if (refs.isEmpty()) {
            throw new IOException("No GloTEC GeoJSON frames listed at " + listingUri);
        }

        List<GlotecFrameRef> selected = selectGlotecFrames(refs, maxFrames);
        List<FetchedGlotecFrame> fetchedFrames = fetchGlotecFramesBounded(selected, source);
        List<String> frames = expandFetchedGlotecFrames(fetchedFrames, source, maxFrames);
        if (frames.isEmpty()) {
            throw new IOException("All GloTEC frame downloads failed for " + sourceName);
        }

        IonosphereDataset dataset = GloTecGeoJsonParser.parseSeries(
                frames, sourceName, selected.get(selected.size() - 1).uri.toString(), nowMillis);

        JsonArray cachedArray = new JsonArray();
        for (String f : frames) {
            try {
                cachedArray.add(JsonParser.parseString(f));
            } catch (JsonParseException ignored) {
            }
        }
        byte[] cacheBytes = cachedArray.toString().getBytes(StandardCharsets.UTF_8);
        return new GlotecFetchResult(dataset, cacheBytes);
    }

    private static String findGlotecJsonIndexHref(String html) {
        String explicitIndex = findLinkMatching(html, href -> {
            String lower = href.toLowerCase(Locale.US);
            return lower.endsWith(".json") && lower.contains("index");
        });
        if (explicitIndex != null) {
            return explicitIndex;
        }
        return findLinkMatching(html, href -> {
            String lower = href.toLowerCase(Locale.US);
            return lower.endsWith(".json") && lower.contains("urt");
        });
    }

    private List<String> expandFetchedGlotecFrames(
            List<FetchedGlotecFrame> fetchedFrames, DataSourceConfig source, int maxFrames)
            throws InterruptedException {
        List<String> frames = new ArrayList<>(fetchedFrames.size());
        for (FetchedGlotecFrame fetched : fetchedFrames) {
            String trimmed = fetched.body != null ? fetched.body.trim() : "";
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.startsWith("[")) {
                try {
                    List<GlotecFrameRef> nestedRefs = parseGlotecJsonIndex(trimmed, fetched.uri);
                    if (!nestedRefs.isEmpty()) {
                        List<GlotecFrameRef> nestedSelected = selectGlotecFrames(nestedRefs, maxFrames);
                        for (FetchedGlotecFrame nested : fetchGlotecFramesBounded(nestedSelected, source)) {
                            String nestedBody = nested.body != null ? nested.body.trim() : "";
                            if (nestedBody.startsWith("{")) {
                                frames.add(nestedBody);
                            }
                        }
                        continue;
                    }
                    JsonElement parsed = JsonParser.parseString(trimmed);
                    if (parsed.isJsonArray()) {
                        for (JsonElement elem : parsed.getAsJsonArray()) {
                            if (elem != null && elem.isJsonObject()
                                    && elem.getAsJsonObject().has("features")) {
                                frames.add(elem.toString());
                            }
                        }
                    }
                } catch (IOException | JsonParseException ignored) {
                }
            } else if (trimmed.startsWith("{")) {
                frames.add(trimmed);
            }
        }
        return frames;
    }

    private List<FetchedGlotecFrame> fetchGlotecFramesBounded(List<GlotecFrameRef> selected, DataSourceConfig source)
            throws InterruptedException {
        if (selected.size() <= 1) {
            List<FetchedGlotecFrame> single = new ArrayList<>(1);
            for (GlotecFrameRef ref : selected) {
                try {
                    FetchPayload p = fetchWithManualRedirects(ref.uri.toString(), source);
                    String body = new String(p.bytes, StandardCharsets.UTF_8);
                    if (!body.isBlank()) {
                        single.add(new FetchedGlotecFrame(p.finalUri, body));
                    }
                } catch (IOException ignored) {
                }
            }
            return single;
        }

        ExecutorService framePool = Executors.newFixedThreadPool(
                Math.min(4, selected.size()), daemonFactory("glotec-frame-"));
        try {
            List<Future<FetchedGlotecFrame>> futures = new ArrayList<>(selected.size());
            for (GlotecFrameRef ref : selected) {
                futures.add(framePool.submit(() -> {
                    try {
                        FetchPayload p = fetchWithManualRedirects(ref.uri.toString(), source);
                        String body = new String(p.bytes, StandardCharsets.UTF_8);
                        return !body.isBlank() ? new FetchedGlotecFrame(p.finalUri, body) : null;
                    } catch (IOException e) {
                        return null;
                    }
                }));
            }
            List<FetchedGlotecFrame> frames = new ArrayList<>(selected.size());
            for (Future<FetchedGlotecFrame> f : futures) {
                try {
                    FetchedGlotecFrame item = f.get();
                    if (item != null) {
                        frames.add(item);
                    }
                } catch (ExecutionException ignored) {
                }
            }
            return frames;
        } finally {
            framePool.shutdownNow();
        }
    }

    static List<GlotecFrameRef> selectGlotecFrames(List<GlotecFrameRef> refs, int maxFrames) {
        List<GlotecFrameRef> sorted = new ArrayList<>(refs);
        boolean allTimestamped = sorted.stream().allMatch(r -> r.timestampMillis != null);
        if (allTimestamped) {
            sorted.sort(Comparator.comparingLong(r -> r.timestampMillis));
            long newest = sorted.get(sorted.size() - 1).timestampMillis;
            long cutoff = newest - GLOTEC_WINDOW_MS;
            List<GlotecFrameRef> window = new ArrayList<>();
            for (GlotecFrameRef r : sorted) {
                if (r.timestampMillis >= cutoff) {
                    window.add(r);
                }
            }
            if (!window.isEmpty()) {
                sorted = window;
            }
        }
        int cap = Math.max(1, maxFrames);
        if (sorted.size() <= cap) {
            return sorted;
        }
        if (cap == 1) {
            return List.of(sorted.get(sorted.size() - 1));
        }
        List<GlotecFrameRef> sampled = new ArrayList<>(cap);
        int lastIdx = sorted.size() - 1;
        for (int i = 0; i < cap; i++) {
            int idx = (int) Math.round(i * (double) lastIdx / (cap - 1));
            GlotecFrameRef candidate = sorted.get(idx);
            if (sampled.isEmpty() || sampled.get(sampled.size() - 1) != candidate) {
                sampled.add(candidate);
            }
        }
        return sampled;
    }

    private static List<GlotecFrameRef> parseGlotecJsonIndex(String json, URI baseUri) throws IOException {
        JsonArray array;
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (!parsed.isJsonArray()) {
                throw new IOException("GloTEC index is not a JSON array");
            }
            array = parsed.getAsJsonArray();
        } catch (JsonParseException e) {
            throw new IOException("Malformed GloTEC index JSON: " + e.getMessage(), e);
        }

        List<GlotecFrameRef> refs = new ArrayList<>(array.size());
        for (JsonElement elem : array) {
            if (elem.isJsonPrimitive() && elem.getAsJsonPrimitive().isString()) {
                String href = elem.getAsString().trim();
                if (!href.isEmpty()) {
                    refs.add(new GlotecFrameRef(baseUri.resolve(href), inferTimestampFromFilename(href)));
                }
            } else if (elem.isJsonObject()) {
                JsonObject obj = elem.getAsJsonObject();
                String href = firstStringField(obj, "url", "href", "path", "file");
                if (href != null && !href.isBlank()) {
                    Long ts = firstTimestampField(obj, "time_tag", "time", "timestamp");
                    if (ts == null) {
                        ts = inferTimestampFromFilename(href);
                    }
                    refs.add(new GlotecFrameRef(baseUri.resolve(href.trim()), ts));
                }
            }
        }
        return refs;
    }

    private static List<GlotecFrameRef> parseGlotecHtmlLinks(String html, URI baseUri) {
        List<GlotecFrameRef> refs = new ArrayList<>();
        Matcher m = HREF_PATTERN.matcher(html);
        while (m.find()) {
            String href = m.group(1).trim();
            String lower = href.toLowerCase(Locale.US);
            if (href.isEmpty() || href.startsWith("?") || href.startsWith("#") || href.endsWith("/")) {
                continue;
            }
            if ((lower.endsWith(".geojson") || lower.endsWith(".json")) && !lower.contains("index")) {
                refs.add(new GlotecFrameRef(baseUri.resolve(href), inferTimestampFromFilename(href)));
            }
        }
        return refs;
    }

    private FetchOutcome<IonosphereDataset> fetchPublicIonexPipeline(
            List<DataSourceConfig> sources, long nowMillis) {
        if (sources.isEmpty()) {
            return new FetchOutcome<>(null, List.of());
        }
        List<String> warnings = new ArrayList<>();
        for (DataSourceConfig source : sources) {
            try {
                IonexFetchResult res = fetchPublicIonexFromSource(source, nowMillis);
                diskCache.putBytes(IonosphereDiskCache.KEY_PUBLIC_IONEX, res.rawBytes, nowMillis);
                return new FetchOutcome<>(res.dataset, warnings);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                warnings.add("Public IONEX fetch interrupted for " + sourceLabel(source, "IONEX Mirror"));
                return new FetchOutcome<>(null, warnings);
            } catch (Exception e) {
                warnings.add(sourceLabel(source, "IONEX Mirror") + ": " + nonBlankError(e));
            }
        }
        return new FetchOutcome<>(null, warnings);
    }

    private IonexFetchResult fetchPublicIonexFromSource(DataSourceConfig source, long nowMillis)
            throws IOException, InterruptedException {
        String sourceName = sourceLabel(source, inferPublicIonexDefaultLabel(source));
        URI baseUri = URI.create(source.getEndpointUrl().trim());

        FetchPayload initial;
        try {
            initial = fetchWithManualRedirects(baseUri.toString(), source);
        } catch (HttpStatusException e) {
            if (e.statusCode == 404) {
                IonexFetchResult probed = probePublicIonexDates(baseUri, source, sourceName, nowMillis);
                if (probed != null) {
                    return probed;
                }
            }
            throw e;
        }

        if (!looksLikeHtml(initial.bytes)) {
            return parseDirectIonexPayload(initial, sourceName, nowMillis, "ionex.inx");
        }

        String html = new String(initial.bytes, StandardCharsets.UTF_8);
        List<IonexCandidate> candidates = collectIonexCandidatesFromHtml(html, initial.finalUri, false);
        if (candidates.isEmpty()) {
            // Inspect newest 2 year/GPS-week subdirectories if present
            List<URI> subdirs = collectSubdirsDescending(html, initial.finalUri, 2);
            for (URI sub : subdirs) {
                try {
                    FetchPayload subPayload = fetchWithManualRedirects(sub.toString(), source);
                    if (!looksLikeHtml(subPayload.bytes)) {
                        continue;
                    }
                    candidates = collectIonexCandidatesFromHtml(
                            new String(subPayload.bytes, StandardCharsets.UTF_8), subPayload.finalUri, false);
                    if (!candidates.isEmpty()) {
                        break;
                    }
                } catch (IOException ignored) {
                }
            }
        }

        for (IonexCandidate cand : candidates) {
            IonexFetchResult hit = tryFetchIonexCandidate(
                    cand.uri, source, sourceName, cand.productType, nowMillis);
            if (hit != null) {
                return hit;
            }
        }

        IonexFetchResult probed = probePublicIonexDates(initial.finalUri, source, sourceName, nowMillis);
        if (probed != null) {
            return probed;
        }
        throw new IOException("No valid IONEX files discovered at " + source.getEndpointUrl());
    }

    private IonexFetchResult probePublicIonexDates(
            URI baseUri, DataSourceConfig source, String sourceName, long nowMillis)
            throws IOException, InterruptedException {
        URI dirUri = ensureTrailingSlash(baseUri);
        for (int dayOffset = 0; dayOffset <= PUBLIC_IONEX_LOOKBACK_DAYS; dayOffset++) {
            long dayMillis = nowMillis - dayOffset * MILLIS_PER_DAY;
            ZonedDateTime zdt = Instant.ofEpochMilli(dayMillis).atZone(ZoneOffset.UTC);
            int year = zdt.getYear();
            int yy = year % 100;
            int doy = zdt.getDayOfYear();
            long gpsWeek = (dayMillis - GPS_EPOCH_MILLIS) / (7L * MILLIS_PER_DAY);

            List<String> relPaths = List.of(
                    String.format(Locale.US, "COD0OPSRAP_%04d%03d0000_01D_01H_GIM.INX.gz", year, doy),
                    String.format(Locale.US, "%04d/COD0OPSRAP_%04d%03d0000_01D_01H_GIM.INX.gz", year, year, doy),
                    String.format(Locale.US, "COD0OPSP1D_%04d%03d0000_01D_01H_GIM.INX.gz", year, doy),
                    String.format(Locale.US, "%04d/COD0OPSP1D_%04d%03d0000_01D_01H_GIM.INX.gz", year, year, doy),
                    String.format(Locale.US, "CODG%03d0.%02dI.Z", doy, yy),
                    String.format(Locale.US, "%04d/CODG%03d0.%02dI.Z", year, doy, yy),
                    String.format(Locale.US, "igrg%03d0.%02di.Z", doy, yy),
                    String.format(Locale.US, "%04d/igrg%03d0.%02di.Z", gpsWeek, doy, yy)
            );
            for (String rel : relPaths) {
                IonexFetchResult hit = tryFetchIonexCandidate(
                        dirUri.resolve(rel), source, sourceName, inferIonexProductType(rel), nowMillis);
                if (hit != null) {
                    return hit;
                }
            }
        }
        return null;
    }

    private CddisOutcome fetchCddisPipeline(List<DataSourceConfig> cddisSources, long nowMillis) {
        if (cddisSources.isEmpty()) {
            return new CddisOutcome(null, null, List.of());
        }
        List<String> warnings = new ArrayList<>();
        IonosphereDataset cddisIonex = null;
        IgsRotiMap cddisRoti = null;

        for (DataSourceConfig source : cddisSources) {
            try {
                if (cddisIonex == null) {
                    IonexFetchResult ionexRes = fetchCddisIonexFromSource(source, nowMillis);
                    if (ionexRes != null) {
                        cddisIonex = ionexRes.dataset;
                        diskCache.putBytes(IonosphereDiskCache.KEY_CDDIS_IONEX, ionexRes.rawBytes, nowMillis);
                    }
                }
                if (cddisRoti == null) {
                    RotiFetchResult rotiRes = fetchCddisRotiFromSource(source, nowMillis);
                    if (rotiRes != null) {
                        cddisRoti = rotiRes.rotiMap;
                        diskCache.putBytes(IonosphereDiskCache.KEY_CDDIS_ROTI, rotiRes.rawBytes, nowMillis);
                    }
                }
                if (cddisIonex != null && cddisRoti != null) {
                    break;
                }
            } catch (HttpStatusException e) {
                if (e.statusCode == 401 || e.statusCode == 403) {
                    if (!warnings.contains(CDDIS_AUTH_WARNING)) {
                        warnings.add(CDDIS_AUTH_WARNING);
                    }
                    return new CddisOutcome(cddisIonex, cddisRoti, warnings);
                }
                warnings.add(sourceLabel(source, "CDDIS IGS IONEX") + ": " + nonBlankError(e));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                warnings.add("CDDIS fetch interrupted");
                return new CddisOutcome(cddisIonex, cddisRoti, warnings);
            } catch (Exception e) {
                warnings.add(sourceLabel(source, "CDDIS IGS IONEX") + ": " + nonBlankError(e));
            }
        }
        return new CddisOutcome(cddisIonex, cddisRoti, warnings);
    }

    private IonexFetchResult fetchCddisIonexFromSource(DataSourceConfig source, long nowMillis)
            throws IOException, InterruptedException {
        String sourceName = sourceLabel(source, "CDDIS IGS IONEX");
        URI baseUri = URI.create(source.getEndpointUrl().trim());

        String html = null;
        URI htmlUri = baseUri;
        try {
            FetchPayload initial = fetchWithManualRedirects(baseUri.toString(), source);
            if (!looksLikeHtml(initial.bytes)) {
                return parseDirectIonexPayload(initial, sourceName, nowMillis, "igrg.inx");
            }
            html = new String(initial.bytes, StandardCharsets.UTF_8);
            htmlUri = initial.finalUri;
        } catch (HttpStatusException e) {
            if (e.statusCode == 401 || e.statusCode == 403) {
                throw e;
            }
            // Fall through to deterministic YYYY/DDD date probing on 404/listing-disabled
        }

        if (html != null) {
            List<IonexCandidate> candidates = collectIonexCandidatesFromHtml(html, htmlUri, true);
            for (IonexCandidate cand : candidates) {
                IonexFetchResult hit = tryFetchIonexCandidate(
                        cand.uri, source, sourceName, cand.productType, nowMillis);
                if (hit != null) {
                    return hit;
                }
            }
        }

        URI dirUri = ensureTrailingSlash(baseUri);
        // Probe latest igrg first (D-0..D-14), then fallback to igsg (D-0..D-14)
        IonexFetchResult rapid = probeCddisIonexFamily(dirUri, source, sourceName, nowMillis, true);
        if (rapid != null) {
            return rapid;
        }
        return probeCddisIonexFamily(dirUri, source, sourceName, nowMillis, false);
    }

    private static IonexFetchResult parseDirectIonexPayload(
            FetchPayload payload, String sourceName, long nowMillis, String fallbackName)
            throws IOException {
        String fileName = fileNameFromUri(payload.finalUri, fallbackName);
        IonosphereDataset ds = IonexParser.parse(
                payload.bytes, fileName, inferIonexProductType(fileName),
                sourceName, payload.finalUri.toString(), nowMillis);
        return new IonexFetchResult(ds, payload.bytes);
    }

    private IonexFetchResult probeCddisIonexFamily(
            URI dirUri, DataSourceConfig source, String sourceName, long nowMillis, boolean rapid)
            throws IOException, InterruptedException {
        for (int dayOffset = 0; dayOffset <= CDDIS_IONEX_LOOKBACK_DAYS; dayOffset++) {
            long dayMillis = nowMillis - dayOffset * MILLIS_PER_DAY;
            ZonedDateTime zdt = Instant.ofEpochMilli(dayMillis).atZone(ZoneOffset.UTC);
            int year = zdt.getYear();
            int yy = year % 100;
            int doy = zdt.getDayOfYear();

            List<String> relPaths = rapid
                    ? List.of(
                            String.format(Locale.US, "%04d/%03d/igrg%03d0.%02di.Z", year, doy, doy, yy),
                            String.format(Locale.US, "%04d/%03d/IGR0OPSRAP_%04d%03d0000_01D_02H_GIM.INX.gz",
                                    year, doy, year, doy),
                            String.format(Locale.US, "igrg%03d0.%02di.Z", doy, yy))
                    : List.of(
                            String.format(Locale.US, "%04d/%03d/igsg%03d0.%02di.Z", year, doy, doy, yy),
                            String.format(Locale.US, "%04d/%03d/IGS0OPSFIN_%04d%03d0000_01D_02H_GIM.INX.gz",
                                    year, doy, year, doy),
                            String.format(Locale.US, "igsg%03d0.%02di.Z", doy, yy));

            IonosphereProductType productType = rapid
                    ? IonosphereProductType.IONEX_RAPID : IonosphereProductType.IONEX_FINAL;
            for (String rel : relPaths) {
                IonexFetchResult hit = tryFetchIonexCandidate(
                        dirUri.resolve(rel), source, sourceName, productType, nowMillis);
                if (hit != null) {
                    return hit;
                }
            }
        }
        return null;
    }

    private RotiFetchResult fetchCddisRotiFromSource(DataSourceConfig source, long nowMillis)
            throws IOException, InterruptedException {
        String sourceName = buildRotiSourceName(source);
        URI baseUri = URI.create(source.getEndpointUrl().trim());

        try {
            FetchPayload initial = fetchWithManualRedirects(baseUri.toString(), source);
            if (!looksLikeHtml(initial.bytes)) {
                String fileName = fileNameFromUri(initial.finalUri, "roti.26f.Z");
                if (IgsRotiParser.isRotiFile(initial.bytes, fileName)) {
                    IgsRotiMap map = IgsRotiParser.parse(
                            initial.bytes, fileName, sourceName, initial.finalUri.toString());
                    return new RotiFetchResult(map, initial.bytes, initial.finalUri.toString());
                }
            } else {
                String html = new String(initial.bytes, StandardCharsets.UTF_8);
                List<RotiCandidate> candidates = collectRotiCandidatesFromHtml(html, initial.finalUri);
                for (RotiCandidate cand : candidates) {
                    RotiFetchResult hit = tryFetchRotiCandidate(cand.uri, source, sourceName);
                    if (hit != null) {
                        return hit;
                    }
                }
            }
        } catch (HttpStatusException e) {
            if (e.statusCode == 401 || e.statusCode == 403) {
                throw e;
            }
        }

        URI dirUri = ensureTrailingSlash(baseUri);
        boolean hasIonexSegment = dirUri.getPath() != null
                && dirUri.getPath().toLowerCase(Locale.US).endsWith("/ionex/");

        for (int dayOffset = 0; dayOffset <= CDDIS_ROTI_LOOKBACK_DAYS; dayOffset++) {
            long dayMillis = nowMillis - dayOffset * MILLIS_PER_DAY;
            ZonedDateTime zdt = Instant.ofEpochMilli(dayMillis).atZone(ZoneOffset.UTC);
            int year = zdt.getYear();
            int yy = year % 100;
            int doy = zdt.getDayOfYear();

            List<String> relPaths = new ArrayList<>(3);
            relPaths.add(String.format(Locale.US, "%04d/%03d/roti%03d0.%02df.Z", year, doy, doy, yy));
            if (hasIonexSegment) {
                relPaths.add(String.format(Locale.US, "../ionosphere/%04d/%03d/roti%03d0.%02df.Z",
                        year, doy, doy, yy));
            }
            relPaths.add(String.format(Locale.US, "roti%03d0.%02df.Z", doy, yy));

            for (String rel : relPaths) {
                RotiFetchResult hit = tryFetchRotiCandidate(dirUri.resolve(rel), source, sourceName);
                if (hit != null) {
                    return hit;
                }
            }
        }
        return null;
    }

    private IonexFetchResult tryFetchIonexCandidate(
            URI uri, DataSourceConfig source, String sourceName, IonosphereProductType productType, long nowMillis)
            throws IOException, InterruptedException {
        try {
            FetchPayload payload = fetchWithManualRedirects(uri.toString(), source);
            if (looksLikeHtml(payload.bytes)) {
                return null;
            }
            String fileName = fileNameFromUri(payload.finalUri, "ionex.inx");
            IonosphereDataset ds = IonexParser.parse(
                    payload.bytes, fileName, productType,
                    sourceName, payload.finalUri.toString(), nowMillis);
            return new IonexFetchResult(ds, payload.bytes);
        } catch (HttpStatusException e) {
            if (e.statusCode == 401 || e.statusCode == 403) {
                throw e;
            }
            return null;
        } catch (IOException e) {
            return null;
        }
    }

    private RotiFetchResult tryFetchRotiCandidate(URI uri, DataSourceConfig source, String sourceName)
            throws IOException, InterruptedException {
        try {
            FetchPayload payload = fetchWithManualRedirects(uri.toString(), source);
            if (looksLikeHtml(payload.bytes)) {
                return null;
            }
            String fileName = fileNameFromUri(payload.finalUri, "roti.26f.Z");
            IgsRotiMap map = IgsRotiParser.parse(payload.bytes, fileName, sourceName, payload.finalUri.toString());
            return new RotiFetchResult(map, payload.bytes, payload.finalUri.toString());
        } catch (HttpStatusException e) {
            if (e.statusCode == 401 || e.statusCode == 403) {
                throw e;
            }
            return null;
        } catch (IOException e) {
            return null;
        }
    }

    private FetchOutcome<SpaceWeatherSnapshot> fetchSpaceWeatherPipeline(
            List<DataSourceConfig> sources, long nowMillis) {
        if (sources.isEmpty()) {
            return new FetchOutcome<>(null, List.of());
        }
        Map<String, List<DataSourceConfig>> byScope = new LinkedHashMap<>();
        for (DataSourceConfig s : sources) {
            byScope.computeIfAbsent(resolveSpaceWeatherScope(s), k -> new ArrayList<>()).add(s);
        }

        List<String> warnings = new ArrayList<>();
        ScopedPayload kp = fetchSpaceWeatherScope(byScope.get("KP"), "KP", warnings);
        ScopedPayload dst = fetchSpaceWeatherScope(byScope.get("DST"), "DST", warnings);
        ScopedPayload f107 = fetchSpaceWeatherScope(byScope.get("F107"), "F107", warnings);

        if (kp.json == null && dst.json == null && f107.json == null) {
            return new FetchOutcome<>(null, warnings);
        }

        try {
            SpaceWeatherSnapshot parsed = SpaceWeatherJsonParser.parseCombined(
                    kp.json, dst.json, f107.json, nowMillis);

            String kpLabel = !parsed.kpSeries().isEmpty()
                    ? sourceLabel(kp.source, parsed.kpSourceLabel()) : "Unavailable";
            String dstLabel = !parsed.dstSeries().isEmpty()
                    ? sourceLabel(dst.source, parsed.dstSourceLabel()) : "Unavailable";
            String f107Label = Double.isFinite(parsed.latestF107Sfu())
                    ? sourceLabel(f107.source, parsed.f107SourceLabel()) : "Unavailable";

            SpaceWeatherSnapshot withProvenance = new SpaceWeatherSnapshot(
                    parsed.fetchedAtMillis(),
                    parsed.latestKp(),
                    parsed.noaaGScale(),
                    parsed.latestDstNt(),
                    parsed.latestF107Sfu(),
                    parsed.kpSeries(),
                    parsed.dstSeries(),
                    parsed.globalLevel(),
                    parsed.sourceSummary(),
                    kpLabel,
                    dstLabel,
                    f107Label);

            JsonObject combinedCache = new JsonObject();
            addJsonOrNull(combinedCache, "kp", kp.json);
            addJsonOrNull(combinedCache, "dst", dst.json);
            addJsonOrNull(combinedCache, "f107", f107.json);
            diskCache.putBytes(IonosphereDiskCache.KEY_SPACE_WEATHER,
                    combinedCache.toString().getBytes(StandardCharsets.UTF_8), nowMillis);

            return new FetchOutcome<>(withProvenance, warnings);
        } catch (IOException e) {
            warnings.add("Space Weather parse error: " + nonBlankError(e));
            return new FetchOutcome<>(null, warnings);
        }
    }

    private ScopedPayload fetchSpaceWeatherScope(
            List<DataSourceConfig> candidates, String scopeName, List<String> warnings) {
        if (candidates == null || candidates.isEmpty()) {
            return new ScopedPayload(null, null);
        }
        for (DataSourceConfig source : candidates) {
            try {
                FetchPayload payload = fetchWithManualRedirects(source.getEndpointUrl(), source);
                return new ScopedPayload(new String(payload.bytes, StandardCharsets.UTF_8), source);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                warnings.add("Space Weather (" + scopeName + ") interrupted");
                return new ScopedPayload(null, null);
            } catch (Exception e) {
                warnings.add(sourceLabel(source, scopeName) + ": " + nonBlankError(e));
            }
        }
        return new ScopedPayload(null, null);
    }

    private FetchPayload fetchWithManualRedirects(String url, DataSourceConfig source)
            throws IOException, InterruptedException {
        if (url == null || url.isBlank()) {
            throw new IOException("Endpoint URL is empty");
        }
        URI originalUri;
        try {
            originalUri = URI.create(url.trim());
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid URL: " + url, e);
        }

        URI currentUri = originalUri;
        boolean authAllowed = true;
        DataSourceConfig activeSourceForHop = source;

        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            HttpRequest request;
            try {
                request = HttpRequestAuthApplier.buildRequest(
                        currentUri.toString(), activeSourceForHop, requestTimeout);
            } catch (IllegalArgumentException e) {
                throw new IOException("Invalid request URI: " + e.getMessage(), e);
            }

            HttpResponse<byte[]> response = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
            int status = response.statusCode();
            if (status >= 200 && status < 300) {
                byte[] body = response.body() != null ? response.body() : new byte[0];
                return new FetchPayload(body, currentUri, status);
            }
            if (isRedirectStatus(status)) {
                if (hop == MAX_REDIRECTS) {
                    throw new IOException("Too many redirects (>" + MAX_REDIRECTS + ") for " + originalUri);
                }
                String location = response.headers().firstValue("Location").orElse("");
                if (location.isBlank()) {
                    throw new IOException("Redirect HTTP " + status + " without Location header from " + currentUri);
                }
                URI nextUri;
                try {
                    nextUri = currentUri.resolve(location.trim());
                } catch (IllegalArgumentException e) {
                    throw new IOException("Invalid redirect Location '" + location + "' from " + currentUri, e);
                }
                authAllowed = authAllowed
                        && shouldAttachAuthOnRedirect(currentUri, nextUri)
                        && shouldAttachAuthOnRedirect(originalUri, nextUri);
                activeSourceForHop = authAllowed ? source : null;
                currentUri = nextUri;
                continue;
            }
            throw new HttpStatusException(status, "HTTP " + status + " from " + currentUri);
        }
        throw new IOException("Redirect loop exceeded for " + originalUri);
    }

    private boolean shouldAttachAuthOnRedirect(URI originalUri, URI targetUri) {
        if (originalUri == null || targetUri == null) {
            return false;
        }
        String origScheme = originalUri.getScheme();
        String targetScheme = targetUri.getScheme();
        if (origScheme == null || targetScheme == null) {
            return false;
        }
        // Never downgrade HTTPS credentials onto plain HTTP across redirects
        if ("https".equalsIgnoreCase(origScheme) && !"https".equalsIgnoreCase(targetScheme)) {
            return false;
        }
        if (sameOrigin(originalUri, targetUri)) {
            return true;
        }
        String targetHost = targetUri.getHost();
        return targetHost != null && allowedAuthHostPredicate.test(targetHost);
    }

    private static boolean isDefaultAllowedAuthHost(String host) {
        if (host == null || host.isBlank()) {
            return false;
        }
        String lower = host.toLowerCase(Locale.US);
        return "nasa.gov".equals(lower) || lower.endsWith(".nasa.gov");
    }

    private static boolean sameOrigin(URI a, URI b) {
        if (a.getHost() == null || b.getHost() == null) {
            return false;
        }
        return a.getScheme().equalsIgnoreCase(b.getScheme())
                && a.getHost().equalsIgnoreCase(b.getHost())
                && effectivePort(a) == effectivePort(b);
    }

    private static int effectivePort(URI uri) {
        int p = uri.getPort();
        if (p >= 0) {
            return p;
        }
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private static boolean isRedirectStatus(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    private static List<IonexCandidate> collectIonexCandidatesFromHtml(
            String html, URI baseUri, boolean cddisPriority) {
        List<IonexCandidate> list = new ArrayList<>();
        Matcher m = HREF_PATTERN.matcher(html);
        while (m.find()) {
            String href = m.group(1).trim();
            if (href.isEmpty() || href.startsWith("?") || href.startsWith("#") || href.endsWith("/")) {
                continue;
            }
            String fileName = fileNameFromPath(href);
            if (!looksLikeIonexFilename(fileName)) {
                continue;
            }
            int rank = ionexRank(fileName, cddisPriority);
            long dateKey = extractFileDateKey(fileName);
            IonosphereProductType type = inferIonexProductType(fileName);
            list.add(new IonexCandidate(baseUri.resolve(href), fileName, rank, dateKey, type));
        }
        list.sort(Comparator
                .comparingInt((IonexCandidate c) -> c.rank)
                .thenComparing(Comparator.comparingLong((IonexCandidate c) -> c.dateKey).reversed())
                .thenComparing(Comparator.comparing((IonexCandidate c) -> c.fileName).reversed()));
        return list;
    }

    private static List<RotiCandidate> collectRotiCandidatesFromHtml(String html, URI baseUri) {
        List<RotiCandidate> list = new ArrayList<>();
        Matcher m = HREF_PATTERN.matcher(html);
        while (m.find()) {
            String href = m.group(1).trim();
            if (href.isEmpty() || href.startsWith("?") || href.startsWith("#") || href.endsWith("/")) {
                continue;
            }
            String fileName = fileNameFromPath(href);
            String stripped = IonexCompressionUtil.stripCompressionSuffix(fileName).toLowerCase(Locale.US);
            if (stripped.startsWith("roti") && (stripped.matches(".*\\.\\d{2}f$") || stripped.endsWith(".roti"))) {
                list.add(new RotiCandidate(baseUri.resolve(href), fileName, extractFileDateKey(fileName)));
            }
        }
        list.sort(Comparator
                .comparingLong((RotiCandidate c) -> c.dateKey).reversed()
                .thenComparing(Comparator.comparing((RotiCandidate c) -> c.fileName).reversed()));
        return list;
    }

    private static List<URI> collectSubdirsDescending(String html, URI baseUri, int limit) {
        List<String> dirs = new ArrayList<>();
        Matcher m = HREF_PATTERN.matcher(html);
        while (m.find()) {
            String href = m.group(1).trim();
            if (SUBDIR_PATTERN.matcher(href).matches()) {
                dirs.add(href);
            }
        }
        dirs.sort(Comparator.reverseOrder());
        List<URI> result = new ArrayList<>(Math.min(limit, dirs.size()));
        for (int i = 0; i < dirs.size() && i < limit; i++) {
            result.add(baseUri.resolve(dirs.get(i)));
        }
        return result;
    }

    private static boolean looksLikeIonexFilename(String fileName) {
        String stripped = IonexCompressionUtil.stripCompressionSuffix(fileName).toUpperCase(Locale.US);
        if (stripped.startsWith("ROTI") || stripped.matches(".*\\.\\d{2}F$")) {
            return false;
        }
        return stripped.endsWith(".INX")
                || stripped.matches(".*\\.\\d{2}I$")
                || stripped.contains("_GIM.INX");
    }

    private static int ionexRank(String fileName, boolean cddisPriority) {
        String upper = IonexCompressionUtil.stripCompressionSuffix(fileName).toUpperCase(Locale.US);
        if (cddisPriority) {
            if (upper.startsWith("IGRG") || upper.startsWith("IGR0OPSRAP")) {
                return 0;
            }
            if (upper.startsWith("IGSG") || upper.startsWith("IGS0OPSFIN")) {
                return 1;
            }
            return 2;
        }
        if (upper.startsWith("COD0OPSRAP")) {
            return 0;
        }
        if (upper.startsWith("COD0OPSP1D")) {
            return 1;
        }
        if (upper.startsWith("CODG")) {
            return 2;
        }
        if (upper.startsWith("IGRG") || upper.startsWith("IGR0OPSRAP")) {
            return 3;
        }
        if (upper.startsWith("COD0OPSFIN") || upper.startsWith("IGS0OPSFIN") || upper.startsWith("IGSG")) {
            return 4;
        }
        return 5;
    }

    static IonosphereProductType inferIonexProductType(String fileName) {
        String upper = IonexCompressionUtil.stripCompressionSuffix(fileName).toUpperCase(Locale.US);
        if (upper.contains("OPSP") || upper.startsWith("COPG") || upper.startsWith("C1PG") || upper.startsWith("C2PG")) {
            return IonosphereProductType.IONEX_PREDICTED;
        }
        if (upper.contains("OPSFIN") || upper.startsWith("IGSG")) {
            return IonosphereProductType.IONEX_FINAL;
        }
        return IonosphereProductType.IONEX_RAPID;
    }

    private static long extractFileDateKey(String fileName) {
        Matcher longMatch = YEAR_DOY_PATTERN.matcher(fileName);
        if (longMatch.find()) {
            long year = Long.parseLong(longMatch.group(1));
            long doy = Long.parseLong(longMatch.group(2));
            return year * 1000L + doy;
        }
        Matcher shortMatch = SHORT_DOY_PATTERN.matcher(fileName);
        if (shortMatch.find()) {
            long doy = Long.parseLong(shortMatch.group(1));
            long yy = Long.parseLong(shortMatch.group(2));
            return (2000L + yy) * 1000L + doy;
        }
        return 0L;
    }

    private static Long inferTimestampFromFilename(String href) {
        Matcher m = GLOTEC_COMPACT_TS_PATTERN.matcher(href);
        if (m.find()) {
            try {
                int year = Integer.parseInt(m.group(1));
                int month = Integer.parseInt(m.group(2));
                int day = Integer.parseInt(m.group(3));
                int hour = Integer.parseInt(m.group(4));
                int min = Integer.parseInt(m.group(5));
                int sec = m.group(6) != null ? Integer.parseInt(m.group(6)) : 0;
                return ZonedDateTime.of(year, month, day, hour, min, sec, 0, ZoneOffset.UTC)
                        .toInstant()
                        .toEpochMilli();
            } catch (RuntimeException ignored) {
            }
        }
        return null;
    }

    private static String findLinkMatching(String html, Predicate<String> hrefPredicate) {
        Matcher m = HREF_PATTERN.matcher(html);
        while (m.find()) {
            String href = m.group(1).trim();
            if (!href.isEmpty() && hrefPredicate.test(href)) {
                return href;
            }
        }
        return null;
    }

    private static String resolveSpaceWeatherScope(DataSourceConfig source) {
        String scope = source.getProviderScope().trim().toUpperCase(Locale.US);
        if ("KP".equals(scope) || "DST".equals(scope) || "F107".equals(scope)) {
            return scope;
        }
        String hint = (source.getId() + " " + source.getDisplayName() + " " + source.getEndpointUrl())
                .toLowerCase(Locale.US);
        if (hint.contains("dst")) {
            return "DST";
        }
        if (hint.contains("f10") || hint.contains("flux")) {
            return "F107";
        }
        return "KP";
    }

    private static List<DataSourceConfig> filterAndSort(
            List<DataSourceConfig> sources,
            DataSourceConfig.FeedCategory category,
            Predicate<DataSourceConfig> extraFilter) {
        return sources.stream()
                .filter(Objects::nonNull)
                .filter(DataSourceConfig::isEnabled)
                .filter(s -> s.getFeedCategory() == category)
                .filter(extraFilter)
                .sorted(Comparator.comparingInt(DataSourceConfig::getPriority))
                .toList();
    }

    private static String sourceLabel(DataSourceConfig source, String fallback) {
        if (source != null && source.getDisplayName() != null && !source.getDisplayName().isBlank()) {
            return source.getDisplayName().trim();
        }
        return fallback != null ? fallback : "Ionosphere Source";
    }

    private static String buildRotiSourceName(DataSourceConfig source) {
        String base = sourceLabel(source, "CDDIS IGS ROTI");
        if (base.toUpperCase(Locale.US).contains("ROTI")) {
            return base;
        }
        return base + " (ROTI)";
    }

    private static String inferPublicIonexDefaultLabel(DataSourceConfig source) {
        if (source != null && "BKG".equalsIgnoreCase(source.getProviderScope())) {
            return "BKG IGS IONEX";
        }
        return "CODE Rapid/Pred IONEX";
    }

    private static boolean looksLikeHtml(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return false;
        }
        if ((bytes[0] & 0xFF) == 0x1F) {
            return false; // gzip / .Z magic
        }
        int len = Math.min(bytes.length, 512);
        String prefix = new String(bytes, 0, len, StandardCharsets.UTF_8).trim().toLowerCase(Locale.US);
        return prefix.startsWith("<!doctype") || prefix.startsWith("<html") || prefix.contains("<a href");
    }

    private static URI ensureTrailingSlash(URI uri) {
        String s = uri.toString();
        return s.endsWith("/") ? uri : URI.create(s + "/");
    }

    private static String fileNameFromUri(URI uri, String fallback) {
        if (uri == null || uri.getPath() == null) {
            return fallback;
        }
        String name = fileNameFromPath(uri.getPath());
        return name.isBlank() ? fallback : name;
    }

    private static String fileNameFromPath(String path) {
        int slash = path.lastIndexOf('/');
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    private static String firstStringField(JsonObject obj, String... keys) {
        for (String key : keys) {
            if (obj.has(key) && !obj.get(key).isJsonNull() && obj.get(key).isJsonPrimitive()) {
                return obj.get(key).getAsString();
            }
        }
        return null;
    }

    private static Long firstTimestampField(JsonObject obj, String... keys) {
        for (String key : keys) {
            if (obj.has(key) && !obj.get(key).isJsonNull() && obj.get(key).isJsonPrimitive()) {
                if (obj.get(key).getAsJsonPrimitive().isNumber()) {
                    return obj.get(key).getAsLong();
                }
                Long parsed = parseIsoTimestamp(obj.get(key).getAsString());
                if (parsed != null) {
                    return parsed;
                }
            }
        }
        return null;
    }

    private static Long parseIsoTimestamp(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String s = raw.trim();
        try {
            return Instant.parse(s).toEpochMilli();
        } catch (RuntimeException ignored) {
        }
        try {
            return OffsetDateTime.parse(s).toInstant().toEpochMilli();
        } catch (RuntimeException ignored) {
        }
        try {
            String normalized = s.replace(' ', 'T');
            return LocalDateTime.parse(normalized, DateTimeFormatter.ISO_LOCAL_DATE_TIME)
                    .toInstant(ZoneOffset.UTC)
                    .toEpochMilli();
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    private static void addJsonOrNull(JsonObject target, String key, String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            target.add(key, null);
            return;
        }
        try {
            target.add(key, JsonParser.parseString(rawJson));
        } catch (JsonParseException e) {
            target.addProperty(key, rawJson);
        }
    }

    private static <T> FetchOutcome<T> awaitOutcome(Future<FetchOutcome<T>> future, String label) {
        try {
            return future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new FetchOutcome<>(null, List.of(label + " sync interrupted"));
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            return new FetchOutcome<>(null, List.of(label + ": " + nonBlankError(cause)));
        }
    }

    private static CddisOutcome awaitCddisOutcome(Future<CddisOutcome> future) {
        try {
            return future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new CddisOutcome(null, null, List.of("CDDIS sync interrupted"));
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            return new CddisOutcome(null, null, List.of("CDDIS: " + nonBlankError(cause)));
        }
    }

    private static String nonBlankError(Throwable t) {
        if (t == null) {
            return "Unknown error";
        }
        String msg = t.getMessage();
        return (msg != null && !msg.isBlank()) ? msg : t.getClass().getSimpleName();
    }

    private static ThreadFactory daemonFactory(String prefix) {
        return new ThreadFactory() {
            private int seq = 1;

            @Override
            public synchronized Thread newThread(Runnable r) {
                Thread t = new Thread(r, prefix + (seq++));
                t.setDaemon(true);
                return t;
            }
        };
    }

    record GlotecFrameRef(URI uri, Long timestampMillis) {
    }

    private record FetchedGlotecFrame(URI uri, String body) {
    }

    private record GlotecFetchResult(IonosphereDataset dataset, byte[] cachedJsonBytes) {
    }

    private record IonexFetchResult(IonosphereDataset dataset, byte[] rawBytes) {
    }

    private record RotiFetchResult(IgsRotiMap rotiMap, byte[] rawBytes, String resolvedUri) {
    }

    private record FetchPayload(byte[] bytes, URI finalUri, int statusCode) {
    }

    private record ScopedPayload(String json, DataSourceConfig source) {
    }

    private record FetchOutcome<T>(T value, List<String> warnings) {
    }

    private record CddisOutcome(IonosphereDataset ionex, IgsRotiMap roti, List<String> warnings) {
    }

    private record IonexCandidate(
            URI uri, String fileName, int rank, long dateKey, IonosphereProductType productType) {
    }

    private record RotiCandidate(URI uri, String fileName, long dateKey) {
    }

    private static final class HttpStatusException extends IOException {
        final int statusCode;

        HttpStatusException(int statusCode, String message) {
            super(message);
            this.statusCode = statusCode;
        }
    }
}
