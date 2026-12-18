/*
 * Copyright 2026 Atos Secure Digital GmbH
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License, version 3,
 * as published by the Free Software Foundation.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package solutions.dirx.identity.connector.sdk.rest;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import javax.net.ssl.SSLContext;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.RetryableConnectorException;
import solutions.dirx.identity.connector.sdk.api.config.ConnectionSettings;
import solutions.dirx.identity.connector.sdk.api.config.ConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.model.SecretValue;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/**
 * A small REST client on top of {@link HttpClient}.
 *
 * <p>Features: base URI resolution, pluggable {@link HttpAuthentication} with one automatic
 * re-authentication after {@code 401}, mapping of error responses to {@link ConnectorException}
 * via {@link HttpErrorMapper}, retries of throttled or unavailable requests (honoring
 * {@code Retry-After}), and JSON convenience methods.
 *
 * <p>A client is used by a single connector instance; it is not designed for concurrent use.
 */
public final class RestClient implements AutoCloseable {

    /** Configuration property selecting the authentication: none, basic, bearer, apikey, oauth2. */
    public static final String PROP_AUTH_TYPE = "authType";
    /** Configuration property: token endpoint for {@code oauth2}. */
    public static final String PROP_TOKEN_URL = "tokenUrl";
    /** Configuration property: requested scope for {@code oauth2}. */
    public static final String PROP_SCOPE = "scope";
    /** Configuration property: send OAuth2 client credentials in the body instead of a Basic header. */
    public static final String PROP_CLIENT_CREDENTIALS_IN_BODY = "clientCredentialsInBody";
    /** Configuration property: header name for {@code apikey}, default {@code X-API-Key}. */
    public static final String PROP_API_KEY_HEADER = "apiKeyHeader";
    /** Configuration property: connect timeout, ISO-8601 duration or milliseconds. */
    public static final String PROP_CONNECT_TIMEOUT = "connectTimeout";
    /** Configuration property: request timeout, ISO-8601 duration or milliseconds. */
    public static final String PROP_REQUEST_TIMEOUT = "requestTimeout";
    /** Configuration property: maximum number of retries of retryable failures. */
    public static final String PROP_MAX_RETRIES = "maxRetries";
    /** Configuration property: log redacted request and response headers and bodies at {@code TRACE}. */
    public static final String PROP_LOG_BODIES = "rest.logBodies";
    /** Configuration property: maximum logged body size in bytes, default 4096. */
    public static final String PROP_LOG_MAX_BODY_BYTES = "rest.logMaxBodyBytes";
    /** Configuration property (multi-valued): further JSON fields and form parameters to redact in logs. */
    public static final String PROP_LOG_REDACT_FIELDS = "rest.logRedactFields";
    /** Configuration property: absolute path of a file holding the token for {@code bearer}, read before every request. */
    public static final String PROP_BEARER_TOKEN_FILE = "bearerTokenFile";
    /** Configuration property: host name of the HTTP proxy; requests go directly to the target if not set. */
    public static final String PROP_PROXY_HOST = "proxyHost";
    /** Configuration property: port of the HTTP proxy, default 8080. */
    public static final String PROP_PROXY_PORT = "proxyPort";
    /** Configuration property: user for Basic authentication at the proxy. */
    public static final String PROP_PROXY_USER = "proxyUser";
    /** Secret configuration property: password for Basic authentication at the proxy. */
    public static final String PROP_PROXY_PASSWORD = "proxyPassword";

    private static final Set<String> IDEMPOTENT = Set.of("GET", "HEAD", "PUT", "DELETE", "OPTIONS");
    private static final Set<Integer> RETRY_STATUS = Set.of(429, 502, 503, 504);

    private final URI baseUri;
    private final HttpClient httpClient;
    private final boolean ownsHttpClient;
    private final HttpAuthentication authentication;
    private final HttpAuthentication proxyAuthentication;
    private final HttpErrorMapper errorMapper;
    private final Duration requestTimeout;
    private final Map<String, String> defaultHeaders;
    private final int maxRetries;
    private final Duration retryBackoff;
    private final Duration maxRetryDelay;
    private final WireLog log;

    private RestClient(Builder b, HttpClient httpClient, boolean ownsHttpClient, HttpAuthentication authentication) {
        this.baseUri = b.baseUri;
        this.httpClient = httpClient;
        this.ownsHttpClient = ownsHttpClient;
        this.authentication = authentication;
        this.proxyAuthentication = b.proxyAuthentication;
        this.errorMapper = b.errorMapper;
        this.requestTimeout = b.requestTimeout;
        this.defaultHeaders = Map.copyOf(b.defaultHeaders);
        this.maxRetries = b.maxRetries;
        this.retryBackoff = b.retryBackoff;
        this.maxRetryDelay = b.maxRetryDelay;
        this.log = new WireLog(b.logger, b.logBodies, b.logMaxBodyBytes, b.logRedactFields);
    }

    /**
     * Closes the underlying {@link HttpClient} (if created by this client) and invalidates any
     * cached OAuth2 token.
     */
    @Override
    public void close() {
        if (authentication instanceof OAuth2ClientCredentials oauth) {
            oauth.invalidate();
        }
        if (ownsHttpClient) {
            httpClient.close();
        }
    }

    /**
     * Creates a builder.
     *
     * @param baseUri the base URI; relative request paths are resolved against it
     * @return the builder
     */
    public static Builder builder(URI baseUri) {
        return new Builder(baseUri);
    }

    /**
     * Creates a builder preconfigured from a connector configuration.
     *
     * <p>The base URI is {@link ConnectionSettings#url()}. User and password of the connection
     * are used as Basic credentials, or as client id and secret for OAuth2. The secret
     * properties {@code bearerToken} and {@code apiKey} hold the token and key; with
     * {@code bearerTokenFile}, the bearer token is read from a file instead. TLS stores are
     * taken from the connection settings. {@code proxyHost}, {@code proxyPort}, {@code proxyUser}
     * and the secret {@code proxyPassword} configure an HTTP proxy. See the {@code PROP_*}
     * constants for further properties.
     *
     * @param config the configuration
     * @return the builder
     * @throws ConnectorException with {@link ErrorCode#CONFIGURATION} if the configuration is invalid
     */
    public static Builder fromConfiguration(ConnectorConfiguration config) throws ConnectorException {
        ConnectionSettings conn = config.connection();
        String url = conn.urlValue().orElseThrow(() ->
                new ConnectorException(ErrorCode.CONFIGURATION, "the connection URL is missing"));
        URI base = parseHttpUri(url, "connection URL");
        if (conn.ssl() && !"https".equalsIgnoreCase(base.getScheme())) {
            throw new ConnectorException(ErrorCode.CONFIGURATION,
                    "SSL is required by connection settings, but URL scheme is not https: " + url);
        }
        Builder b;
        try {
            b = builder(base)
                    .connectTimeout(config.getDuration(PROP_CONNECT_TIMEOUT, Duration.ofSeconds(30)))
                    .requestTimeout(config.getDuration(PROP_REQUEST_TIMEOUT, Duration.ofSeconds(60)))
                    .maxRetries(config.getInt(PROP_MAX_RETRIES, 2))
                    .logBodies(config.getBoolean(PROP_LOG_BODIES, false))
                    .logMaxBodyBytes(config.getInt(PROP_LOG_MAX_BODY_BYTES, WireLog.DEFAULT_MAX_BODY_BYTES))
                    .logRedactFields(config.getList(PROP_LOG_REDACT_FIELDS));
        } catch (IllegalArgumentException e) {
            throw new ConnectorException(ErrorCode.CONFIGURATION, e.getMessage(), e);
        }
        TlsSupport.sslContext(conn).ifPresent(b::sslContext);
        configureProxy(config, b);

        String type = config.get(PROP_AUTH_TYPE)
                .orElse(conn.userValue().isPresent() ? "basic" : "none")
                .trim().toLowerCase(Locale.ROOT);
        switch (type) {
            case "none" -> b.authentication(HttpAuthentication.none());
            case "basic" -> b.authentication(HttpAuthentication.basic(
                    conn.userValue().orElseThrow(() -> missing("connection user")),
                    conn.passwordValue().orElseThrow(() -> missing("connection password"))));
            case "bearer" -> {
                Optional<String> tokenFile = nonBlank(config, PROP_BEARER_TOKEN_FILE);
                b.authentication(tokenFile.isPresent()
                        ? HttpAuthentication.bearerTokenFile(absolutePath(tokenFile.get(), PROP_BEARER_TOKEN_FILE))
                        : HttpAuthentication.bearer(config.getSecret("bearerToken")
                                .orElseThrow(() -> missing("bearerToken or " + PROP_BEARER_TOKEN_FILE))));
            }
            case "apikey" -> b.authentication(HttpAuthentication.apiKey(
                    config.get(PROP_API_KEY_HEADER).orElse("X-API-Key"),
                    config.getSecret("apiKey").orElseThrow(() -> missing("apiKey"))));
            case "oauth2" -> {
                String tokenUrl = config.get(PROP_TOKEN_URL).filter(s -> !s.isBlank())
                        .orElseThrow(() -> missing(PROP_TOKEN_URL));
                URI tokenUri = parseHttpUri(tokenUrl, PROP_TOKEN_URL);
                if (conn.ssl() && !"https".equalsIgnoreCase(tokenUri.getScheme())) {
                    throw new ConnectorException(ErrorCode.CONFIGURATION,
                            "SSL is required by connection settings, but " + PROP_TOKEN_URL
                                    + " scheme is not https: " + tokenUrl);
                }
                OAuth2ClientCredentials.Builder ob = OAuth2ClientCredentials.builder(tokenUri,
                                conn.userValue().orElseThrow(() -> missing("connection user (client id)")),
                                conn.passwordValue().orElseThrow(() -> missing("connection password (client secret)")))
                        .credentialsInBody(config.getBoolean(PROP_CLIENT_CREDENTIALS_IN_BODY, false));
                config.get(PROP_SCOPE).ifPresent(ob::scope);
                b.oauth2(ob);
            }
            default -> throw new ConnectorException(ErrorCode.CONFIGURATION,
                    "unknown " + PROP_AUTH_TYPE + " '" + type + "'; expected none, basic, bearer, apikey or oauth2");
        }
        return b;
    }

    private static void configureProxy(ConnectorConfiguration config, Builder b) throws ConnectorException {
        Optional<String> host = nonBlank(config, PROP_PROXY_HOST);
        Optional<String> user = nonBlank(config, PROP_PROXY_USER);
        if (host.isEmpty()) {
            if (user.isPresent()) {
                throw missing(PROP_PROXY_HOST + " for the " + PROP_PROXY_USER);
            }
            return;
        }
        try {
            b.proxy(host.get(), config.getInt(PROP_PROXY_PORT, 8080));
        } catch (IllegalArgumentException e) {
            throw new ConnectorException(ErrorCode.CONFIGURATION, e.getMessage(), e);
        }
        if (user.isPresent()) {
            b.proxyCredentials(user.get(),
                    config.getSecret(PROP_PROXY_PASSWORD).orElseThrow(() -> missing(PROP_PROXY_PASSWORD)));
        }
    }

    private static Optional<String> nonBlank(ConnectorConfiguration config, String name) {
        return config.get(name).map(String::trim).filter(s -> !s.isEmpty());
    }

    private static Path absolutePath(String raw, String label) throws ConnectorException {
        Path path;
        try {
            path = Path.of(raw);
        } catch (InvalidPathException e) {
            throw new ConnectorException(ErrorCode.CONFIGURATION, "invalid " + label + ": " + raw, e);
        }
        if (!path.isAbsolute()) {
            throw new ConnectorException(ErrorCode.CONFIGURATION, label + " must be an absolute path: " + raw);
        }
        return path;
    }

    static HttpAuthentication proxyBasic(String user, SecretValue password) {
        Objects.requireNonNull(user, "user");
        Objects.requireNonNull(password, "password");
        return request -> {
            String token = Base64.getEncoder()
                    .encodeToString((user + ":" + password.reveal()).getBytes(StandardCharsets.UTF_8));
            request.setHeader("Proxy-Authorization", "Basic " + token);
        };
    }

    private static URI parseHttpUri(String raw, String label) throws ConnectorException {
        URI uri;
        try {
            uri = URI.create(raw);
        } catch (IllegalArgumentException e) {
            throw new ConnectorException(ErrorCode.CONFIGURATION, "invalid " + label + ": " + raw, e);
        }
        String scheme = uri.getScheme();
        if (scheme == null || uri.getHost() == null
                || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
            throw new ConnectorException(ErrorCode.CONFIGURATION,
                    "invalid " + label + " (must be an http or https URI): " + raw);
        }
        return uri;
    }

    private static ConnectorException missing(String what) {
        return new ConnectorException(ErrorCode.CONFIGURATION, "the configuration lacks the " + what);
    }

    /**
     * Returns the base URI.
     *
     * @return the base URI
     */
    public URI baseUri() {
        return baseUri;
    }

    /**
     * Resolves a path against the base URI. Absolute URIs (e.g. "next" links) are returned as is.
     *
     * @param path the path, may contain a query string
     * @return the URI
     */
    public URI resolve(String path) {
        if (path.regionMatches(true, 0, "http://", 0, 7) || path.regionMatches(true, 0, "https://", 0, 8)) {
            return URI.create(path);
        }
        String base = baseUri.toString();
        if (path.isEmpty()) {
            return baseUri;
        }
        boolean baseSlash = base.endsWith("/");
        boolean pathSlash = path.startsWith("/");
        if (baseSlash && pathSlash) {
            return URI.create(base + path.substring(1));
        }
        return URI.create(baseSlash || pathSlash ? base + path : base + "/" + path);
    }

    /**
     * Sends a request. Non-2xx responses are converted into exceptions, unless accepted via
     * {@link RestRequest.Builder#accept(int...)}.
     *
     * @param request the request
     * @return the response
     * @throws ConnectorException if the request failed
     */
    public RestResponse send(RestRequest request) throws ConnectorException {
        URI uri = uriOf(request);
        boolean reauthenticated = false;
        int attempt = 0;
        while (true) {
            RestResponse response;
            try {
                response = execute(request, uri);
            } catch (RetryableConnectorException e) {
                if (attempt < maxRetries && isIdempotent(request.method())) {
                    sleep(backoff(attempt++, Optional.empty()));
                    continue;
                }
                throw e;
            }
            int status = response.statusCode();
            if (response.isSuccess() || request.acceptedStatus().contains(status)) {
                return response;
            }
            if (status == 401 && !reauthenticated && authentication.refresh()) {
                reauthenticated = true;
                continue;
            }
            boolean retryable = status == 429
                    || (RETRY_STATUS.contains(status) && isIdempotent(request.method()));
            if (retryable && attempt < maxRetries) {
                sleep(backoff(attempt++, response.header("Retry-After")));
                continue;
            }
            Optional<ConnectorException> intercepted = request.errorInterceptor()
                    .flatMap(interceptor -> interceptor.intercept(request.method(), uri, response));
            if (intercepted.isPresent()) {
                throw intercepted.get();
            }
            throw errorMapper.map(request.method(), uri, response);
        }
    }

    /**
     * Sends a GET request and parses the JSON response.
     *
     * @param path the path
     * @return the JSON body
     * @throws ConnectorException if the request failed or the body is not JSON
     */
    public JsonNode getJson(String path) throws ConnectorException {
        return json(send(RestRequest.get(path).header("Accept", RestRequest.APPLICATION_JSON).build()));
    }

    /**
     * Sends a POST request with a JSON body and parses the JSON response.
     *
     * @param path the path
     * @param body the body
     * @return the JSON body of the response, a missing node if empty
     * @throws ConnectorException if the request failed or the body is not JSON
     */
    public JsonNode postJson(String path, JsonNode body) throws ConnectorException {
        return json(send(RestRequest.post(path).header("Accept", RestRequest.APPLICATION_JSON).json(body).build()));
    }

    /**
     * Sends a PUT request with a JSON body and parses the JSON response.
     *
     * @param path the path
     * @param body the body
     * @return the JSON body of the response, a missing node if empty
     * @throws ConnectorException if the request failed or the body is not JSON
     */
    public JsonNode putJson(String path, JsonNode body) throws ConnectorException {
        return json(send(RestRequest.put(path).header("Accept", RestRequest.APPLICATION_JSON).json(body).build()));
    }

    /**
     * Sends a PATCH request with a JSON body and parses the JSON response.
     *
     * @param path the path
     * @param body the body
     * @return the JSON body of the response, a missing node if empty
     * @throws ConnectorException if the request failed or the body is not JSON
     */
    public JsonNode patchJson(String path, JsonNode body) throws ConnectorException {
        return json(send(RestRequest.patch(path).header("Accept", RestRequest.APPLICATION_JSON).json(body).build()));
    }

    /**
     * Sends a DELETE request.
     *
     * @param path the path
     * @throws ConnectorException if the request failed
     */
    public void delete(String path) throws ConnectorException {
        send(RestRequest.delete(path).build());
    }

    /**
     * Parses the body of a response as JSON.
     *
     * @param response the response
     * @return the JSON tree, a missing node if the body is empty
     * @throws ConnectorException with {@link ErrorCode#OTHER} if the body is not JSON
     */
    public static JsonNode json(RestResponse response) throws ConnectorException {
        try {
            return response.json();
        } catch (JacksonException e) {
            throw new ConnectorException(ErrorCode.OTHER, "invalid JSON response: " + e.getOriginalMessage(), e);
        }
    }

    private URI uriOf(RestRequest request) throws ConnectorException {
        String q = request.encodedQuery();
        String path = request.path();
        URI uri;
        try {
            uri = resolve(q.isEmpty() ? path : path + (path.contains("?") ? "&" : "?") + q);
        } catch (IllegalArgumentException e) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST, "invalid request path: " + path, e);
        }
        if (!sameOrigin(baseUri, uri)) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST,
                    "request URI origin does not match base URI: " + uri.getScheme() + "://" + uri.getRawAuthority());
        }
        return uri;
    }

    private static boolean sameOrigin(URI a, URI b) {
        return equalsIgnoreCase(a.getScheme(), b.getScheme())
                && equalsIgnoreCase(a.getHost(), b.getHost())
                && effectivePort(a) == effectivePort(b);
    }

    private static int effectivePort(URI uri) {
        if (uri.getPort() != -1) {
            return uri.getPort();
        }
        String scheme = uri.getScheme();
        if ("https".equalsIgnoreCase(scheme)) {
            return 443;
        }
        if ("http".equalsIgnoreCase(scheme)) {
            return 80;
        }
        return -1;
    }

    private static boolean equalsIgnoreCase(@Nullable String a, @Nullable String b) {
        return a != null && a.equalsIgnoreCase(b);
    }

    private static boolean isIdempotent(String method) {
        return IDEMPOTENT.contains(method.toUpperCase(Locale.ROOT));
    }

    private RestResponse execute(RestRequest request, URI uri) throws ConnectorException {
        HttpRequest.Builder hb = HttpRequest.newBuilder(uri).timeout(requestTimeout);
        defaultHeaders.forEach(hb::setHeader);
        request.headers().forEach(hb::setHeader);
        Optional<byte[]> body = request.body();
        request.contentType().ifPresent(ct -> hb.setHeader("Content-Type", ct));
        hb.method(request.method(), body.map(HttpRequest.BodyPublishers::ofByteArray)
                .orElse(HttpRequest.BodyPublishers.noBody()));
        Set<String> authHeaders = Set.of();
        proxyAuthentication.apply(hb);
        if (log.isTrace()) {
            AuthenticationHeaderTracker tracker = new AuthenticationHeaderTracker(hb);
            authentication.apply(tracker);
            authHeaders = tracker.headersWritten();
        } else {
            authentication.apply(hb);
        }
        HttpRequest httpRequest = hb.build();
        long start = System.nanoTime();
        log.request(request.method(), uri, httpRequest.headers(), authHeaders, body.orElse(new byte[0]));
        try {
            HttpResponse<String> r = httpClient.send(httpRequest,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            log.exchange(request.method(), uri, r.statusCode(), start);
            log.response(request.method(), uri, r.statusCode(), r.headers(), r.body());
            return new RestResponse(r.statusCode(), r.headers(), r.body());
        } catch (IOException e) {
            log.failure(request.method(), uri, e, start);
            throw ioFailure(uri, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ConnectorException(ErrorCode.OTHER, "interrupted while calling " + uri, e);
        }
    }

    static RetryableConnectorException ioFailure(URI uri, IOException e) {
        String target = uri.getScheme() + "://" + uri.getRawAuthority() + uri.getRawPath();
        if (e instanceof HttpTimeoutException && !(e instanceof HttpConnectTimeoutException)) {
            return new RetryableConnectorException(ErrorCode.TIMEOUT, "request to " + target + " timed out", e);
        }
        String reason = e instanceof ConnectException || e instanceof HttpConnectTimeoutException
                ? "cannot connect to " : "communication with ";
        return new RetryableConnectorException(ErrorCode.CONNECTION_FAILED,
                reason + target + " failed: " + e, e);
    }

    private Duration backoff(int attempt, Optional<String> retryAfter) {
        Optional<Duration> headerDelay = retryAfter.flatMap(RestClient::parseRetryAfter);
        Duration d;
        if (headerDelay.isPresent()) {
            d = headerDelay.get();
        } else {
            Duration base = retryBackoff.multipliedBy(1L << Math.min(attempt, 16));
            long millis = base.toMillis();
            if (millis > 0) {
                long jitter = ThreadLocalRandom.current().nextLong(millis / 2, millis + 1);
                d = Duration.ofMillis(jitter);
            } else {
                d = base;
            }
        }
        return d.compareTo(maxRetryDelay) > 0 ? maxRetryDelay : d;
    }

    static Optional<Duration> parseRetryAfter(String value) {
        String trimmed = value.trim();
        try {
            return Optional.of(Duration.ofSeconds(Math.max(0, Long.parseLong(trimmed))));
        } catch (NumberFormatException ignored) {
            // Fall through to RFC 9110 HTTP-date format
        }
        try {
            Instant target = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
            Duration delay = Duration.between(Instant.now(), target);
            return Optional.of(delay.isNegative() ? Duration.ZERO : delay);
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
    }

    private static void sleep(Duration d) throws ConnectorException {
        if (d.isZero() || d.isNegative()) {
            return;
        }
        try {
            Thread.sleep(d.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ConnectorException(ErrorCode.OTHER, "interrupted while waiting for retry", e);
        }
    }

    /** Builder for {@link RestClient}. */
    public static final class Builder {
        private final URI baseUri;
        private @Nullable HttpClient httpClient;
        private HttpAuthentication authentication = HttpAuthentication.none();
        private OAuth2ClientCredentials.@Nullable Builder oauth2;
        private HttpErrorMapper errorMapper = HttpErrorMapper.DEFAULT;
        private Duration connectTimeout = Duration.ofSeconds(30);
        private Duration requestTimeout = Duration.ofSeconds(60);
        private @Nullable SSLContext sslContext;
        private @Nullable InetSocketAddress proxy;
        private HttpAuthentication proxyAuthentication = HttpAuthentication.none();
        private final Map<String, String> defaultHeaders = new LinkedHashMap<>();
        private int maxRetries = 2;
        private Duration retryBackoff = Duration.ofSeconds(1);
        private Duration maxRetryDelay = Duration.ofSeconds(30);
        private System.Logger logger = System.getLogger(RestClient.class.getName());
        private boolean logBodies;
        private int logMaxBodyBytes = WireLog.DEFAULT_MAX_BODY_BYTES;
        private final List<String> logRedactFields = new ArrayList<>();

        private Builder(URI baseUri) {
            this.baseUri = Objects.requireNonNull(baseUri, "baseUri");
        }

        /**
         * Sets the authentication.
         *
         * @param value the authentication
         * @return this builder
         */
        public Builder authentication(HttpAuthentication value) {
            this.authentication = Objects.requireNonNull(value, "authentication");
            this.oauth2 = null;
            return this;
        }

        /**
         * Uses OAuth2 client credentials. Token requests share the TLS settings of this client.
         *
         * @param value the OAuth2 builder
         * @return this builder
         */
        public Builder oauth2(OAuth2ClientCredentials.Builder value) {
            this.oauth2 = Objects.requireNonNull(value, "oauth2");
            return this;
        }

        /**
         * Sets the error mapper.
         *
         * @param value the mapper
         * @return this builder
         */
        public Builder errorMapper(HttpErrorMapper value) {
            this.errorMapper = Objects.requireNonNull(value, "errorMapper");
            return this;
        }

        /**
         * Uses an externally created HTTP client with redirects disabled. Connect timeout and SSL context
         * are then ignored.
         *
         * @param value the client
         * @return this builder
         */
        public Builder httpClient(HttpClient value) {
            this.httpClient = value;
            return this;
        }

        /**
         * Sets the connect timeout.
         *
         * @param value the timeout (must be positive)
         * @return this builder
         */
        public Builder connectTimeout(Duration value) {
            Objects.requireNonNull(value, "connectTimeout");
            if (value.isZero() || value.isNegative()) {
                throw new IllegalArgumentException("connectTimeout must be positive");
            }
            this.connectTimeout = value;
            return this;
        }

        /**
         * Sets the request timeout.
         *
         * @param value the timeout (must be positive)
         * @return this builder
         */
        public Builder requestTimeout(Duration value) {
            Objects.requireNonNull(value, "requestTimeout");
            if (value.isZero() || value.isNegative()) {
                throw new IllegalArgumentException("requestTimeout must be positive");
            }
            this.requestTimeout = value;
            return this;
        }

        /**
         * Sets the SSL context.
         *
         * @param value the context
         * @return this builder
         */
        public Builder sslContext(SSLContext value) {
            this.sslContext = value;
            return this;
        }

        /**
         * Sends all requests, including OAuth2 token requests, through an HTTP proxy. HTTPS
         * requests are tunneled with {@code CONNECT}. Ignored if an external
         * {@link #httpClient(HttpClient) HTTP client} is used. Without a proxy, the client
         * follows the JVM proxy settings ({@code https.proxyHost}, ...).
         *
         * @param host the proxy host
         * @param port the proxy port
         * @return this builder
         * @throws IllegalArgumentException if the host is blank or the port is out of range
         */
        public Builder proxy(String host, int port) {
            Objects.requireNonNull(host, "host");
            if (host.isBlank()) {
                throw new IllegalArgumentException("proxy host must not be blank");
            }
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException("proxy port must be between 1 and 65535: " + port);
            }
            this.proxy = InetSocketAddress.createUnresolved(host.strip(), port);
            return this;
        }

        /**
         * Authenticates at the proxy with HTTP Basic. The {@code Proxy-Authorization} header is
         * sent with every request and never forwarded to the target. For HTTPS targets, the JVM
         * disables Basic authentication of proxy tunnels unless the system property
         * {@code jdk.http.auth.tunneling.disabledSchemes} is set, e.g. to an empty value.
         *
         * @param user     the proxy user
         * @param password the proxy password
         * @return this builder
         */
        public Builder proxyCredentials(String user, SecretValue password) {
            this.proxyAuthentication = proxyBasic(user, password);
            return this;
        }

        /**
         * Adds a header sent with every request.
         *
         * @param name  the name
         * @param value the value
         * @return this builder
         */
        public Builder defaultHeader(String name, String value) {
            defaultHeaders.put(name, value);
            return this;
        }

        /**
         * Sets the maximum number of retries of throttled ({@code 429}) requests, or of
         * unavailable ({@code 503}) and failed requests for idempotent methods. Default 2.
         *
         * @param value the number of retries, 0 to disable
         * @return this builder
         */
        public Builder maxRetries(int value) {
            if (value < 0) {
                throw new IllegalArgumentException("maxRetries must not be negative");
            }
            this.maxRetries = value;
            return this;
        }

        /**
         * Sets the initial backoff, doubled for every retry, used when the target sends no
         * {@code Retry-After} header. Default 1 second.
         *
         * @param value the backoff
         * @return this builder
         */
        public Builder retryBackoff(Duration value) {
            this.retryBackoff = Objects.requireNonNull(value, "retryBackoff");
            return this;
        }

        /**
         * Caps the delay between retries. Default 30 seconds.
         *
         * @param value the maximum delay
         * @return this builder
         */
        public Builder maxRetryDelay(Duration value) {
            this.maxRetryDelay = Objects.requireNonNull(value, "maxRetryDelay");
            return this;
        }

        /**
         * Sets the logger of the wire log. {@code DEBUG} logs method, URL without query values,
         * status and duration of every exchange. Default is {@code System.getLogger} with the
         * name of this class; connectors pass {@code ConnectorContext.logger(...)}.
         *
         * @param value the logger
         * @return this builder
         */
        public Builder logger(System.Logger value) {
            this.logger = Objects.requireNonNull(value, "logger");
            return this;
        }

        /**
         * Enables {@code TRACE} logging of request and response headers and bodies. Credential
         * headers, headers set by the authentication and sensitive body fields are always
         * redacted. Default {@code false}.
         *
         * @param value whether to log bodies
         * @return this builder
         */
        public Builder logBodies(boolean value) {
            this.logBodies = value;
            return this;
        }

        /**
         * Sets the maximum number of logged body bytes; longer bodies are truncated. Default 4096.
         *
         * @param value the maximum (not negative)
         * @return this builder
         */
        public Builder logMaxBodyBytes(int value) {
            if (value < 0) {
                throw new IllegalArgumentException("logMaxBodyBytes must not be negative");
            }
            this.logMaxBodyBytes = value;
            return this;
        }

        /**
         * Adds JSON fields and form parameters whose values are redacted in logged bodies,
         * case-insensitive. {@code password}, {@code secret}, {@code token}, {@code client_secret},
         * {@code access_token} and {@code refresh_token} are always redacted.
         *
         * @param names the field names
         * @return this builder
         */
        public Builder logRedactFields(Collection<String> names) {
            logRedactFields.addAll(names);
            return this;
        }

        /**
         * Builds the client.
         *
         * @return the client
         * @throws IllegalArgumentException if the supplied client follows redirects
         */
        public RestClient build() {
            boolean ownsClient = httpClient == null;
            HttpClient client = httpClient;
            if (client != null && client.followRedirects() != HttpClient.Redirect.NEVER) {
                throw new IllegalArgumentException("httpClient must not follow redirects");
            }
            if (client == null) {
                HttpClient.Builder hb = HttpClient.newBuilder()
                        .connectTimeout(connectTimeout)
                        .followRedirects(HttpClient.Redirect.NEVER);
                if (sslContext != null) {
                    hb.sslContext(sslContext);
                }
                if (proxy != null) {
                    hb.proxy(ProxySelector.of(proxy));
                }
                client = hb.build();
            }
            HttpAuthentication auth = authentication;
            if (oauth2 != null) {
                auth = oauth2.httpClient(client).timeout(requestTimeout)
                        .proxyAuthentication(proxyAuthentication).build();
            }
            return new RestClient(this, client, ownsClient, auth);
        }
    }
}
