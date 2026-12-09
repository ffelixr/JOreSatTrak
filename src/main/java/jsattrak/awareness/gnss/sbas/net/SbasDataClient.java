package jsattrak.awareness.gnss.sbas.net;

import com.google.gson.Gson;
import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import jsattrak.awareness.config.DataSourceConfig;
import jsattrak.awareness.gnss.sbas.SbasCatalogSeed;
import jsattrak.awareness.gnss.sbas.SbasGeoSatellite;
import jsattrak.awareness.gnss.sbas.SbasServiceNotice;
import jsattrak.awareness.gnss.sbas.SbasSystem;
import jsattrak.awareness.gnss.sbas.io.SbasCorrectionSnapshot;
import jsattrak.awareness.gnss.sbas.io.SbasEmsParser;
import jsattrak.awareness.net.ConnectionTestResult;
import jsattrak.awareness.net.HttpRequestAuthApplier;
import jsattrak.awareness.tle.PayloadTleMatcher;
import jsattrak.utilities.OmmDataLoader;
import jsattrak.utilities.TLE;

/**
 * Live acquisition HTTP client for SBAS GEO TLEs (CelesTrak {@code GROUP=sbas}),
 * operator status/notices (EGNOS GSC and FAA WAAS NSTB), and optional EMS message archives,
 * backed by a bounded {@code 25 MB} {@link SbasDiskCache}.
 */
public class SbasDataClient {

    public static final String SCOPE_CELESTRAK = "CELESTRAK";
    public static final String SCOPE_EGNOS = "EGNOS";
    public static final String SCOPE_EGNOS_NOTICES = "EGNOS_NOTICES";
    public static final String SCOPE_WAAS = "WAAS";
    public static final String SCOPE_EMS = "EMS";

    private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(20);
    private static final Pattern HREF_PATTERN =
            Pattern.compile("href\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Gson GSON = new Gson();
    private static final Map<Integer, Integer> NORAD_TO_PRN = buildNoradToPrnMap();
    private static final Map<String, Integer> NAME_TO_PRN = buildNameToPrnMap();

    /**
     * Resolved SBAS GEO TLE entry keyed by SBAS PRN.
     */
    public record TleEntry(
            int prn,
            SbasSystem system,
            String noradId,
            String name,
            TLE tle,
            String sourceLabel) {

        public TleEntry {
            if (system == null) {
                system = SbasSystem.fromPrn(prn).orElse(null);
            }
            noradId = noradId != null ? noradId : "";
            name = name != null ? name : "";
            sourceLabel = sourceLabel != null ? sourceLabel : "";
        }
    }

    /**
     * Combined result of synchronizing all enabled SBAS sources.
     */
    public record SbasSyncResult(
            Map<Integer, TleEntry> sbasTles,
            Map<Integer, GeoOperatorUpdate> operatorUpdates,
            List<SbasServiceNotice> notices,
            List<SbasCorrectionSnapshot> emsSnapshots,
            String tleSourceLabel,
            String statusSourceLabel,
            List<String> warnings,
            boolean anySucceeded,
            boolean noticesUpdated) {

        public SbasSyncResult {
            sbasTles = sbasTles != null ? Map.copyOf(sbasTles) : Map.of();
            operatorUpdates = operatorUpdates != null ? Map.copyOf(operatorUpdates) : Map.of();
            notices = notices != null ? List.copyOf(notices) : List.of();
            emsSnapshots = emsSnapshots != null ? List.copyOf(emsSnapshots) : List.of();
            tleSourceLabel = tleSourceLabel != null ? tleSourceLabel : "";
            statusSourceLabel = statusSourceLabel != null ? statusSourceLabel : "";
            warnings = warnings != null ? List.copyOf(warnings) : List.of();
        }

        public SbasSyncResult(
                Map<Integer, TleEntry> sbasTles,
                Map<Integer, GeoOperatorUpdate> operatorUpdates,
                List<SbasServiceNotice> notices,
                List<SbasCorrectionSnapshot> emsSnapshots,
                String tleSourceLabel,
                String statusSourceLabel,
                List<String> warnings,
                boolean anySucceeded) {
            this(
                    sbasTles,
                    operatorUpdates,
                    notices,
                    emsSnapshots,
                    tleSourceLabel,
                    statusSourceLabel,
                    warnings,
                    anySucceeded,
                    notices != null && !notices.isEmpty());
        }
    }

    private final HttpClient httpClient;
    private final Duration requestTimeout;
    private final SbasDiskCache diskCache;

    public SbasDataClient() {
        this(HttpClient.newBuilder()
                        .followRedirects(HttpClient.Redirect.NORMAL)
                        .connectTimeout(DEFAULT_CONNECT_TIMEOUT)
                        .build(),
                DEFAULT_REQUEST_TIMEOUT,
                new SbasDiskCache());
    }

    public SbasDataClient(HttpClient httpClient, Duration requestTimeout, SbasDiskCache diskCache) {
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        this.requestTimeout = requestTimeout != null ? requestTimeout : DEFAULT_REQUEST_TIMEOUT;
        this.diskCache = diskCache != null ? diskCache : new SbasDiskCache();
    }

    public SbasDiskCache getDiskCache() {
        return diskCache;
    }

    /**
     * Synchronizes all enabled SBAS TLE, operator status/notice, and optional EMS archive feeds.
     * Preserves disk-cached notices and status whenever an upstream returns HTTP 5xx or an HTML/JS shell.
     */
    public SbasSyncResult fetchAllEnabled(List<DataSourceConfig> sources, long nowMillis) {
        List<DataSourceConfig> safeSources = sources != null ? sources : List.of();
        List<DataSourceConfig> tleSources = filterAndSort(safeSources, DataSourceConfig.FeedCategory.SBAS_ORBITS_TLE);
        List<DataSourceConfig> statusSources = filterAndSort(safeSources, DataSourceConfig.FeedCategory.SBAS_OPERATOR_STATUS);
        List<DataSourceConfig> emsSources = filterAndSort(safeSources, DataSourceConfig.FeedCategory.SBAS_MESSAGE_ARCHIVE);

        Map<Integer, TleEntry> sbasTles = new TreeMap<>();
        Map<Integer, GeoOperatorUpdate> operatorUpdates = new TreeMap<>();
        List<SbasServiceNotice> notices = new ArrayList<>();
        List<SbasCorrectionSnapshot> emsSnapshots = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        List<String> statusLabels = new ArrayList<>();
        String tleSourceLabel = "";
        boolean anySucceeded = false;
        boolean noticesUpdated = false;

        // 1. SBAS GEO TLEs
        if (!tleSources.isEmpty()) {
            tleSourceLabel = fetchTlesWithFallback(tleSources, nowMillis, sbasTles, warnings);
            if (!sbasTles.isEmpty() && !tleSourceLabel.startsWith("Cached")) {
                anySucceeded = true;
            }
        }

        // 2. Operator Status & Notices (EGNOS, EGNOS_NOTICES, WAAS fetched independently by scope)
        Map<String, List<DataSourceConfig>> byScope = groupStatusByScope(statusSources);
        for (Map.Entry<String, List<DataSourceConfig>> entry : byScope.entrySet()) {
            String scope = entry.getKey();
            List<DataSourceConfig> scopeList = entry.getValue();
            switch (scope) {
                case SCOPE_EGNOS_NOTICES -> {
                    String used = fetchEgnosNotices(scopeList, nowMillis, notices, warnings);
                    if (used != null) {
                        statusLabels.add(used);
                        anySucceeded = true;
                        noticesUpdated = true;
                    }
                }
                case SCOPE_WAAS -> {
                    String used = fetchStatusScope(
                            scopeList, nowMillis, SbasDiskCache.KEY_WAAS_STATUS, false, operatorUpdates, warnings);
                    if (used != null) {
                        statusLabels.add(used);
                        anySucceeded = true;
                    }
                }
                default -> {
                    String used = fetchStatusScope(
                            scopeList, nowMillis, SbasDiskCache.KEY_EGNOS_STATUS, true, operatorUpdates, warnings);
                    if (used != null) {
                        statusLabels.add(used);
                        anySucceeded = true;
                    }
                }
            }
        }

        // 3. Optional SBAS EMS Archive
        if (!emsSources.isEmpty()) {
            if (fetchEmsArchive(emsSources, emsSnapshots, warnings)) {
                anySucceeded = true;
            }
        }

        return new SbasSyncResult(
                sbasTles,
                operatorUpdates,
                notices,
                emsSnapshots,
                tleSourceLabel,
                String.join(" + ", statusLabels),
                warnings,
                anySucceeded,
                noticesUpdated);
    }

    /**
     * Tests connectivity and payload parsing for a single SBAS {@link DataSourceConfig}.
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
                case SBAS_ORBITS_TLE -> testTleConnection(config);
                case SBAS_OPERATOR_STATUS -> testOperatorStatusConnection(config, nowMillis);
                case SBAS_MESSAGE_ARCHIVE -> testEmsArchiveConnection(config);
                default -> new ConnectionTestResult(false, 0, 0, "Unsupported SBAS category: " + cat);
            };
        } catch (HttpStatusException e) {
            return new ConnectionTestResult(false, e.statusCode, 0, "HTTP " + e.statusCode);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new ConnectionTestResult(false, 0, 0, "Connection test interrupted");
        } catch (Exception e) {
            String msg = e.getMessage();
            return new ConnectionTestResult(false, 0, 0,
                    (msg != null && !msg.isBlank()) ? msg : e.getClass().getSimpleName());
        }
    }

    private ConnectionTestResult testTleConnection(DataSourceConfig config)
            throws IOException, InterruptedException {
        HttpResponse<String> response = sendTleGetWithCelesTrakFallback(config.getEndpointUrl(), config);
        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            return new ConnectionTestResult(false, status, 0, "HTTP " + status);
        }
        String body = response.body() != null ? response.body() : "";
        if (SbasParserUtil.looksLikeHtml(body)) {
            return new ConnectionTestResult(false, status, 0, "HTML response received; expected OMM CSV or 3LE text");
        }
        Map<Integer, TleEntry> parsed = parseSbasTles(body, sourceLabel(config));
        if (parsed.isEmpty()) {
            return new ConnectionTestResult(false, status, 0, "No SBAS GEO TLEs parsed");
        }
        return new ConnectionTestResult(true, status, parsed.size(),
                "OK (" + parsed.size() + " SBAS GEO TLE(s) parsed)");
    }

    private ConnectionTestResult testOperatorStatusConnection(DataSourceConfig config, long nowMillis)
            throws IOException, InterruptedException {
        String url = config.getEndpointUrl().trim();
        HttpResponse<String> response = sendGetStringResponse(url, config);
        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            return new ConnectionTestResult(false, status, 0, "HTTP " + status);
        }
        String body = response.body() != null ? response.body() : "";
        String scope = resolveOperatorScope(config);
        if (SCOPE_EGNOS_NOTICES.equals(scope)) {
            ParseNoticeResult res = EgnosGscParser.parseNotices(body, url, nowMillis);
            if (res.htmlShellDetected()) {
                return new ConnectionTestResult(false, status, 0,
                        "EGNOS GSC returned a JS/SPA HTML shell (cached notices preserved)");
            }
            return new ConnectionTestResult(true, status, res.notices().size(),
                    "OK (" + res.notices().size() + " EGNOS notice(s) parsed)");
        }
        if (SCOPE_WAAS.equals(scope)) {
            ParseStatusResult res = FaaWaasStatusParser.parseSatelliteStatus(body, nowMillis);
            if (res.htmlShellDetected()) {
                return new ConnectionTestResult(false, status, 0, "FAA WAAS returned a JS/SPA HTML shell");
            }
            if (res.updatesByPrn().isEmpty()) {
                return new ConnectionTestResult(false, status, 0, "No WAAS GEO status rows parsed");
            }
            return new ConnectionTestResult(true, status, res.updatesByPrn().size(),
                    "OK (" + res.updatesByPrn().size() + " WAAS GEO status row(s) parsed)");
        }
        ParseStatusResult res = EgnosGscParser.parseStatus(body, nowMillis);
        if (res.htmlShellDetected()) {
            return new ConnectionTestResult(false, status, 0, "EGNOS GSC returned a JS/SPA HTML shell");
        }
        if (res.updatesByPrn().isEmpty()) {
            return new ConnectionTestResult(false, status, 0, "No EGNOS GEO status rows parsed");
        }
        return new ConnectionTestResult(true, status, res.updatesByPrn().size(),
                "OK (" + res.updatesByPrn().size() + " EGNOS GEO status row(s) parsed)");
    }

    private ConnectionTestResult testEmsArchiveConnection(DataSourceConfig config)
            throws IOException, InterruptedException {
        List<SbasCorrectionSnapshot> snapshots = fetchEmsFromSource(config);
        return new ConnectionTestResult(true, 200, snapshots.size(),
                "OK (" + snapshots.size() + " SBAS PRN EMS snapshot(s) decoded)");
    }

    private String fetchTlesWithFallback(
            List<DataSourceConfig> sources,
            long nowMillis,
            Map<Integer, TleEntry> out,
            List<String> warnings) {
        String lastError = null;
        for (DataSourceConfig source : sources) {
            try {
                HttpResponse<String> response = sendTleGetWithCelesTrakFallback(source.getEndpointUrl(), source);
                int status = response.statusCode();
                if (status < 200 || status >= 300) {
                    lastError = sourceLabel(source) + " returned HTTP " + status;
                    continue;
                }
                String body = response.body() != null ? response.body() : "";
                if (SbasParserUtil.looksLikeHtml(body)) {
                    lastError = sourceLabel(source) + " returned an HTML page instead of SBAS TLE data";
                    continue;
                }
                Map<Integer, TleEntry> parsed = parseSbasTles(body, sourceLabel(source));
                if (parsed.isEmpty()) {
                    lastError = sourceLabel(source) + " contained no recognizable SBAS GEO TLEs";
                    continue;
                }
                out.putAll(parsed);
                diskCache.putString(SbasDiskCache.KEY_SBAS_TLES, body, nowMillis);
                return sourceLabel(source);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                lastError = "SBAS TLE fetch interrupted";
                break;
            } catch (Exception e) {
                lastError = sourceLabel(source) + ": " + safeMsg(e);
            }
        }

        Optional<SbasDiskCache.CachedEntry> cached = diskCache.getString(SbasDiskCache.KEY_SBAS_TLES, nowMillis);
        if (cached.isPresent()) {
            try {
                Map<Integer, TleEntry> cachedParsed = parseSbasTles(cached.get().data(), "Cached SBAS TLEs");
                if (!cachedParsed.isEmpty()) {
                    out.putAll(cachedParsed);
                    warnings.add((lastError != null ? lastError : "SBAS TLE fetch failed")
                            + " — using cached SBAS TLEs");
                    return "Cached SBAS TLEs";
                }
            } catch (IOException ignored) {
            }
        }
        if (lastError != null) {
            warnings.add(lastError);
        }
        return "";
    }

    private String fetchEgnosNotices(
            List<DataSourceConfig> sources,
            long nowMillis,
            List<SbasServiceNotice> noticesOut,
            List<String> warnings) {
        String lastError = null;
        for (DataSourceConfig source : sources) {
            String url = source.getEndpointUrl() != null ? source.getEndpointUrl().trim() : "";
            if (url.isEmpty()) {
                continue;
            }
            try {
                HttpResponse<String> response = sendGetStringResponse(url, source);
                int status = response.statusCode();
                if (status < 200 || status >= 300) {
                    lastError = sourceLabel(source) + " returned HTTP " + status;
                    continue;
                }
                String body = response.body() != null ? response.body() : "";
                ParseNoticeResult parsed = EgnosGscParser.parseNotices(body, url, nowMillis);
                if (parsed.htmlShellDetected()) {
                    lastError = sourceLabel(source) + " returned a JS/SPA HTML shell";
                    continue;
                }
                noticesOut.addAll(parsed.notices());
                if (!parsed.notices().isEmpty() || isExplicitJsonContainer(body)) {
                    diskCache.putString(
                            SbasDiskCache.KEY_EGNOS_NOTICES,
                            serializeNoticesJson(parsed.notices()),
                            nowMillis);
                }
                return sourceLabel(source);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                lastError = "EGNOS notices fetch interrupted";
                break;
            } catch (Exception e) {
                lastError = sourceLabel(source) + ": " + safeMsg(e);
            }
        }

        Optional<SbasDiskCache.CachedEntry> cached = diskCache.getString(SbasDiskCache.KEY_EGNOS_NOTICES, nowMillis);
        if (cached.isPresent()) {
            ParseNoticeResult cachedParsed = EgnosGscParser.parseNotices(
                    cached.get().data(), "", nowMillis);
            if (!cachedParsed.htmlShellDetected()) {
                noticesOut.addAll(cachedParsed.notices());
                warnings.add((lastError != null ? lastError : "EGNOS notices unavailable")
                        + " — preserving cached notices");
                return null;
            }
        }
        if (lastError != null) {
            warnings.add(lastError);
        }
        return null;
    }

    private String fetchStatusScope(
            List<DataSourceConfig> sources,
            long nowMillis,
            String cacheKey,
            boolean egnos,
            Map<Integer, GeoOperatorUpdate> updatesOut,
            List<String> warnings) {
        String lastError = null;
        for (DataSourceConfig source : sources) {
            String url = source.getEndpointUrl() != null ? source.getEndpointUrl().trim() : "";
            if (url.isEmpty()) {
                continue;
            }
            try {
                HttpResponse<String> response = sendGetStringResponse(url, source);
                int status = response.statusCode();
                if (status < 200 || status >= 300) {
                    lastError = sourceLabel(source) + " returned HTTP " + status;
                    continue;
                }
                String body = response.body() != null ? response.body() : "";
                ParseStatusResult parsed = egnos
                        ? EgnosGscParser.parseStatus(body, nowMillis)
                        : FaaWaasStatusParser.parseSatelliteStatus(body, nowMillis);
                if (parsed.htmlShellDetected()) {
                    lastError = sourceLabel(source) + " returned a JS/SPA HTML shell";
                    continue;
                }
                if (parsed.updatesByPrn().isEmpty()) {
                    lastError = sourceLabel(source) + " yielded no GEO status rows";
                    continue;
                }
                updatesOut.putAll(parsed.updatesByPrn());
                diskCache.putString(cacheKey, serializeStatusUpdatesJson(parsed.updatesByPrn()), nowMillis);
                return sourceLabel(source);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                lastError = "Status fetch interrupted";
                break;
            } catch (Exception e) {
                lastError = sourceLabel(source) + ": " + safeMsg(e);
            }
        }

        Optional<SbasDiskCache.CachedEntry> cached = diskCache.getString(cacheKey, nowMillis);
        if (cached.isPresent()) {
            ParseStatusResult cachedParsed = egnos
                    ? EgnosGscParser.parseStatus(cached.get().data(), nowMillis)
                    : FaaWaasStatusParser.parseSatelliteStatus(cached.get().data(), nowMillis);
            if (!cachedParsed.htmlShellDetected() && !cachedParsed.updatesByPrn().isEmpty()) {
                updatesOut.putAll(cachedParsed.updatesByPrn());
                warnings.add((lastError != null ? lastError : "Operator status unavailable")
                        + " — preserving cached status");
                return null;
            }
        }
        if (lastError != null) {
            warnings.add(lastError);
        }
        return null;
    }

    private boolean fetchEmsArchive(
            List<DataSourceConfig> sources,
            List<SbasCorrectionSnapshot> snapshotsOut,
            List<String> warnings) {
        for (DataSourceConfig source : sources) {
            try {
                List<SbasCorrectionSnapshot> parsed = fetchEmsFromSource(source);
                if (!parsed.isEmpty()) {
                    snapshotsOut.addAll(parsed);
                    return true;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                warnings.add(sourceLabel(source) + " interrupted");
                return false;
            } catch (Exception e) {
                warnings.add(sourceLabel(source) + ": " + safeMsg(e));
            }
        }
        return false;
    }

    private List<SbasCorrectionSnapshot> fetchEmsFromSource(DataSourceConfig source)
            throws IOException, InterruptedException {
        String url = source.getEndpointUrl().trim();
        byte[] rawBytes = sendGetBytes(url, source);
        String fileName = extractFileName(url);
        if (looksLikeDirectoryListing(rawBytes, fileName)) {
            String html = new String(rawBytes, StandardCharsets.UTF_8);
            String resolved = resolveLatestEmsLink(url, html);
            if (resolved == null) {
                throw new IOException("No .ems or .sbs archive links found at " + sourceLabel(source));
            }
            rawBytes = sendGetBytes(resolved, source);
            fileName = extractFileName(resolved);
        }
        return SbasEmsParser.parse(rawBytes, fileName, sourceLabel(source));
    }

    private HttpResponse<String> sendTleGetWithCelesTrakFallback(String url, DataSourceConfig source)
            throws IOException, InterruptedException {
        HttpResponse<String> response = sendGetStringResponse(url, source);
        int status = response.statusCode();
        String body = response.body();
        String lower = url != null ? url.toLowerCase(Locale.ROOT) : "";
        boolean isCelesTrakTle = lower.contains("celestrak.org")
                && lower.contains("gp.php")
                && lower.contains("format=tle");
        boolean noGpData = status >= 200 && status < 300
                && body != null
                && body.trim().startsWith("No GP data found");
        if (isCelesTrakTle && (status == 404 || noGpData)) {
            String csvUrl = url.replaceAll("(?i)FORMAT=tle", "FORMAT=csv");
            return sendGetStringResponse(csvUrl, source);
        }
        return response;
    }

    private HttpResponse<String> sendGetStringResponse(String url, DataSourceConfig source)
            throws IOException, InterruptedException {
        HttpRequest request;
        try {
            request = HttpRequestAuthApplier.buildRequest(url, source, requestTimeout);
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid endpoint URL: " + e.getMessage(), e);
        }
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private byte[] sendGetBytes(String url, DataSourceConfig source)
            throws IOException, InterruptedException {
        HttpRequest request;
        try {
            request = HttpRequestAuthApplier.buildRequest(url, source, requestTimeout);
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid endpoint URL: " + e.getMessage(), e);
        }
        HttpResponse<byte[]> response = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            throw new HttpStatusException(status);
        }
        return response.body() != null ? response.body() : new byte[0];
    }

    /**
     * Parses CelesTrak OMM CSV or 3-line TLE text into SBAS GEO {@link TleEntry} records keyed by PRN.
     */
    public static Map<Integer, TleEntry> parseSbasTles(String body, String sourceLabel) throws IOException {
        if (body == null || body.isBlank()) {
            return Map.of();
        }
        String cleaned = (!body.isEmpty() && body.charAt(0) == '\uFEFF') ? body.substring(1) : body;
        String firstLine = firstNonEmptyLine(cleaned);
        List<TLE> rawTles;
        if (isOmmCsvHeader(firstLine)) {
            try {
                rawTles = OmmDataLoader.parseOmmCsv(new StringReader(cleaned));
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException("Failed to parse SBAS OMM CSV: " + e.getMessage(), e);
            }
        } else {
            rawTles = PayloadTleMatcher.parseThreeLineTles(cleaned);
        }

        Map<Integer, TleEntry> byPrn = new TreeMap<>();
        for (TLE tle : rawTles) {
            if (tle == null) {
                continue;
            }
            Integer prn = resolvePrnFromTle(tle);
            if (prn == null || SbasSystem.fromPrn(prn).isEmpty()) {
                continue;
            }
            int noradInt = PayloadTleMatcher.extractNoradId(tle);
            String noradId = noradInt > 0 ? Integer.toString(noradInt) : "";
            String name = tle.getSatName() != null ? tle.getSatName().trim() : ("PRN " + prn);
            byPrn.putIfAbsent(prn, new TleEntry(
                    prn,
                    SbasSystem.fromPrn(prn).orElse(null),
                    noradId,
                    name,
                    tle,
                    sourceLabel));
        }
        return Map.copyOf(byPrn);
    }

    private static Integer resolvePrnFromTle(TLE tle) {
        String name = tle.getSatName() != null ? tle.getSatName() : "";
        Integer explicit = SbasParserUtil.extractSbasPrn(name, false);
        if (explicit != null) {
            return explicit;
        }
        int norad = PayloadTleMatcher.extractNoradId(tle);
        if (norad > 0 && NORAD_TO_PRN.containsKey(norad)) {
            return NORAD_TO_PRN.get(norad);
        }
        String upper = name.toUpperCase(Locale.ROOT);
        for (Map.Entry<String, Integer> entry : NAME_TO_PRN.entrySet()) {
            if (upper.contains(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static Map<Integer, Integer> buildNoradToPrnMap() {
        Map<Integer, Integer> map = new LinkedHashMap<>();
        try {
            for (SbasGeoSatellite geo : SbasCatalogSeed.loadDefault().getSeedGeos()) {
                if (geo.noradId() != null && !geo.noradId().isBlank()) {
                    try {
                        map.put(Integer.parseInt(geo.noradId().trim()), geo.prn());
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        } catch (RuntimeException ignored) {
        }
        // Historical / alternate operational SBAS GEO NORAD IDs on CelesTrak GROUP=sbas
        map.putIfAbsent(24307, 120); // INMARSAT 3-F2 (EGNOS)
        map.putIfAbsent(26863, 124); // ARTEMIS (EGNOS)
        map.putIfAbsent(28899, 126); // INMARSAT 4-F2 (EGNOS)
        map.putIfAbsent(28868, 138); // ANIK F1R (WAAS)
        map.putIfAbsent(28937, 137); // MTSAT-2 (MSAS)
        map.putIfAbsent(42965, 137); // QZS-4 / MSAS backup
        return Map.copyOf(map);
    }

    private static Map<String, Integer> buildNameToPrnMap() {
        Map<String, Integer> map = new LinkedHashMap<>();
        map.put("EUTELSAT 5 WEST B", 121);
        map.put("ASTRA 5B", 123);
        map.put("SES-5", 136);
        map.put("SES 5", 136);
        map.put("EUTELSAT 117 WEST B", 131);
        map.put("SES-15", 133);
        map.put("SES 15", 133);
        map.put("GALAXY 30", 135);
        map.put("ANIK F1R", 138);
        map.put("QZS-3", 129);
        map.put("MICHIBIKI-3", 129);
        map.put("MTSAT-2", 137);
        map.put("GSAT-8", 127);
        map.put("GSAT-10", 128);
        map.put("GSAT-15", 139);
        map.put("LUCH 5B", 125);
        map.put("LUCH 5A", 140);
        map.put("LUCH 5V", 141);
        return Map.copyOf(map);
    }

    private static List<DataSourceConfig> filterAndSort(
            List<DataSourceConfig> sources, DataSourceConfig.FeedCategory category) {
        return sources.stream()
                .filter(Objects::nonNull)
                .filter(DataSourceConfig::isEnabled)
                .filter(s -> s.getFeedCategory() == category)
                .sorted(Comparator.comparingInt(DataSourceConfig::getPriority))
                .toList();
    }

    private static Map<String, List<DataSourceConfig>> groupStatusByScope(List<DataSourceConfig> statusSources) {
        Map<String, List<DataSourceConfig>> grouped = new LinkedHashMap<>();
        for (DataSourceConfig src : statusSources) {
            String scope = resolveOperatorScope(src);
            grouped.computeIfAbsent(scope, k -> new ArrayList<>()).add(src);
        }
        return grouped;
    }

    private static String resolveOperatorScope(DataSourceConfig src) {
        String raw = src.getProviderScope() != null
                ? src.getProviderScope().trim().toUpperCase(Locale.ROOT)
                : "";
        if (!raw.isEmpty()) {
            return raw;
        }
        String url = src.getEndpointUrl() != null ? src.getEndpointUrl().toLowerCase(Locale.ROOT) : "";
        if (url.contains("waas") || url.contains("nstb")) {
            return SCOPE_WAAS;
        }
        if (url.contains("notice")) {
            return SCOPE_EGNOS_NOTICES;
        }
        return SCOPE_EGNOS;
    }

    private static String serializeNoticesJson(List<SbasServiceNotice> notices) {
        return GSON.toJson(Map.of("notices", notices));
    }

    private static String serializeStatusUpdatesJson(Map<Integer, GeoOperatorUpdate> updatesByPrn) {
        return GSON.toJson(Map.of("updates", new ArrayList<>(updatesByPrn.values())));
    }

    private static boolean isExplicitJsonContainer(String body) {
        String trimmed = body != null ? body.stripLeading() : "";
        return trimmed.startsWith("[") || trimmed.startsWith("{");
    }

    private static boolean isOmmCsvHeader(String line) {
        if (line == null || line.isEmpty()) {
            return false;
        }
        String upper = line.toUpperCase(Locale.ROOT);
        return upper.startsWith("OBJECT_NAME,")
                || (upper.contains("OBJECT_NAME") && upper.contains("NORAD_CAT_ID") && upper.contains(","));
    }

    private static String firstNonEmptyLine(String text) {
        for (String line : text.split("\\R")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                return trimmed;
            }
        }
        return "";
    }

    private static boolean looksLikeDirectoryListing(byte[] bytes, String fileName) {
        String lowerFile = fileName.toLowerCase(Locale.ROOT);
        if (lowerFile.endsWith(".ems") || lowerFile.endsWith(".ems.gz")
                || lowerFile.endsWith(".sbs") || lowerFile.endsWith(".sbs.gz")
                || lowerFile.endsWith(".z")) {
            return false;
        }
        String prefix = new String(bytes, 0, Math.min(bytes.length, 512), StandardCharsets.UTF_8);
        return SbasParserUtil.looksLikeHtml(prefix);
    }

    private static String resolveLatestEmsLink(String baseUrl, String html) {
        URI baseUri = URI.create(baseUrl);
        Matcher m = HREF_PATTERN.matcher(html);
        List<String> candidates = new ArrayList<>();
        while (m.find()) {
            String href = m.group(1).trim();
            String lower = href.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".ems") || lower.endsWith(".ems.gz") || lower.endsWith(".ems.z")
                    || lower.endsWith(".sbs") || lower.endsWith(".sbs.gz") || lower.endsWith(".sbs.z")) {
                candidates.add(href);
            }
        }
        if (candidates.isEmpty()) {
            return null;
        }
        candidates.sort(Comparator.reverseOrder());
        return baseUri.resolve(candidates.get(0)).toString();
    }

    private static String extractFileName(String url) {
        try {
            String path = URI.create(url).getPath();
            if (path != null && !path.isEmpty()) {
                int slash = path.lastIndexOf('/');
                if (slash >= 0 && slash + 1 < path.length()) {
                    return path.substring(slash + 1);
                }
            }
        } catch (IllegalArgumentException ignored) {
        }
        return "archive.ems";
    }

    private static String sourceLabel(DataSourceConfig source) {
        String name = source.getDisplayName();
        if (name != null && !name.isBlank()) {
            return name;
        }
        String id = source.getId();
        return (id != null && !id.isBlank()) ? id : source.getEndpointUrl();
    }

    private static String safeMsg(Exception e) {
        String msg = e.getMessage();
        return (msg != null && !msg.isBlank()) ? msg : e.getClass().getSimpleName();
    }

    private static final class HttpStatusException extends IOException {
        final int statusCode;

        HttpStatusException(int statusCode) {
            super("HTTP " + statusCode);
            this.statusCode = statusCode;
        }
    }
}
