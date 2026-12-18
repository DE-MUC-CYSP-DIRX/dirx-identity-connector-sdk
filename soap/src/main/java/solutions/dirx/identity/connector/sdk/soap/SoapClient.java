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

package solutions.dirx.identity.connector.sdk.soap;

import java.net.URI;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.config.ConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.model.SecretValue;
import solutions.dirx.identity.connector.sdk.rest.HttpErrorMapper;
import solutions.dirx.identity.connector.sdk.rest.RestClient;
import solutions.dirx.identity.connector.sdk.rest.RestRequest;
import solutions.dirx.identity.connector.sdk.rest.RestResponse;

/**
 * A SOAP 1.1/1.2 client on top of {@link RestClient}, which provides authentication, TLS, proxy,
 * timeouts and retries. The client wraps a payload element into an envelope, posts it, and
 * returns the first element of the response body. SOAP faults become
 * {@link SoapFaultException}s, other HTTP errors are mapped by an {@link HttpErrorMapper}
 * (default like by the REST client) that sees the response body with sensitive values masked.
 *
 * <p>Configuration properties, in addition to those of {@link RestClient#fromConfiguration}:
 * <table>
 * <caption>SOAP client properties</caption>
 * <tr><th>Property</th><th>Default</th><th>Meaning</th></tr>
 * <tr><td>{@code soap.version}</td><td>{@code 1.1}</td><td>{@code 1.1} or {@code 1.2}</td></tr>
 * <tr><td>{@code soap.path}</td><td>none</td><td>path appended to the connection URL</td></tr>
 * <tr><td>{@code soap.wsSecurity}</td><td>{@code none}</td><td>{@code usernameToken} adds a
 *     WS-Security UsernameToken (PasswordText) with the connection user and password; set
 *     {@code authType=none} to omit HTTP Basic authentication</td></tr>
 * <tr><td>{@code soap.maintainSession}</td><td>{@code true}</td><td>keep cookies set by the
 *     service and send them with later requests</td></tr>
 * <tr><td>{@code soap.logBodies}</td><td>{@code false}</td><td>log request and response bodies at
 *     {@code TRACE}</td></tr>
 * <tr><td>{@code soap.logMaxBodyBytes}</td><td>{@code 4096}</td><td>maximum logged body size</td></tr>
 * <tr><td>{@code soap.logRedactElements}</td><td>none</td><td>additional element or DSML attribute
 *     names whose values are masked in logs and in bodies passed to the error mapper</td></tr>
 * </table>
 *
 * <p>The client is thread-safe; the cookie jar is shared by all calls.
 */
public final class SoapClient implements AutoCloseable {

    /** Property: SOAP version, {@code 1.1} (default) or {@code 1.2}. */
    public static final String PROP_VERSION = "soap.version";
    /** Property: path appended to the connection URL. */
    public static final String PROP_PATH = "soap.path";
    /** Property: WS-Security, {@code none} (default) or {@code usernameToken}. */
    public static final String PROP_WS_SECURITY = "soap.wsSecurity";
    /** Property: keep session cookies, default {@code true}. */
    public static final String PROP_MAINTAIN_SESSION = "soap.maintainSession";
    /** Property: log bodies at {@code TRACE}, default {@code false}. */
    public static final String PROP_LOG_BODIES = "soap.logBodies";
    /** Property: maximum logged body size in bytes, default 4096. */
    public static final String PROP_LOG_MAX_BODY_BYTES = "soap.logMaxBodyBytes";
    /** Property: additional element names masked in logs and error-mapper bodies. */
    public static final String PROP_LOG_REDACT_ELEMENTS = "soap.logRedactElements";

    /** The WS-Security 1.0 namespace URI. */
    public static final String WSSE_NAMESPACE =
            "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd";
    /** The {@code Type} of a plain text password in a UsernameToken. */
    public static final String PASSWORD_TEXT =
            "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0#PasswordText";

    private final RestClient rest;
    private final SoapVersion version;
    private final String path;
    private final @Nullable String tokenUser;
    private final @Nullable SecretValue tokenPassword;
    private final boolean maintainSession;
    private final SoapWireLog wireLog;
    private final HttpErrorMapper errorMapper;
    private final System.Logger logger;
    private final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ORIGINAL_SERVER);

    private SoapClient(Builder b, RestClient rest) {
        this.rest = rest;
        this.version = b.version;
        this.path = b.path;
        this.tokenUser = b.tokenUser;
        this.tokenPassword = b.tokenPassword;
        this.maintainSession = b.maintainSession;
        this.logger = b.logger;
        this.wireLog = wireLog(b);
        this.errorMapper = redacting(b.errorMapper, wireLog);
    }

    /**
     * Creates a builder from the connector configuration: the REST client settings (URL,
     * authentication, TLS, proxy, timeouts, retries) and the {@code soap.*} properties.
     *
     * @param config the configuration
     * @return the builder
     * @throws ConnectorException with {@link ErrorCode#CONFIGURATION} if a property is invalid
     */
    public static Builder fromConfiguration(ConnectorConfiguration config) throws ConnectorException {
        Builder b = new Builder(RestClient.fromConfiguration(config), null);
        Optional<String> v = config.get(PROP_VERSION);
        if (v.isPresent()) {
            try {
                b.version(SoapVersion.of(v.get()));
            } catch (IllegalArgumentException e) {
                throw new ConnectorException(ErrorCode.CONFIGURATION, e.getMessage(), e);
            }
        }
        config.get(PROP_PATH).ifPresent(b::path);
        String wsSecurity = config.get(PROP_WS_SECURITY).orElse("none").strip();
        if (wsSecurity.equalsIgnoreCase("usernameToken")) {
            String user = config.connection().userValue()
                    .orElseThrow(() -> new ConnectorException(ErrorCode.CONFIGURATION,
                            PROP_WS_SECURITY + "=usernameToken requires the connection user"));
            SecretValue password = config.connection().passwordValue()
                    .orElseThrow(() -> new ConnectorException(ErrorCode.CONFIGURATION,
                            PROP_WS_SECURITY + "=usernameToken requires the connection password"));
            b.usernameToken(user, password);
        } else if (!wsSecurity.equalsIgnoreCase("none")) {
            throw new ConnectorException(ErrorCode.CONFIGURATION,
                    "unknown " + PROP_WS_SECURITY + " '" + wsSecurity + "'; expected none or usernameToken");
        }
        b.maintainSession(config.getBoolean(PROP_MAINTAIN_SESSION, true));
        b.logBodies(config.getBoolean(PROP_LOG_BODIES, false));
        int max = config.getInt(PROP_LOG_MAX_BODY_BYTES, SoapWireLog.DEFAULT_MAX_BODY_BYTES);
        if (max < 0) {
            throw new ConnectorException(ErrorCode.CONFIGURATION, PROP_LOG_MAX_BODY_BYTES + " must not be negative");
        }
        b.logMaxBodyBytes(max);
        b.logRedactElements(config.getList(PROP_LOG_REDACT_ELEMENTS));
        return b;
    }

    /**
     * Creates a builder for an existing REST client, which the SOAP client then owns and closes.
     * Build the REST client with {@code logBodies(false)}: the SOAP client logs XML bodies itself.
     *
     * @param rest the REST client
     * @return the builder
     */
    public static Builder builder(RestClient rest) {
        return new Builder(null, Objects.requireNonNull(rest, "rest"));
    }

    /**
     * Returns the SOAP version.
     *
     * @return the version
     */
    public SoapVersion version() {
        return version;
    }

    /**
     * Returns the underlying REST client.
     *
     * @return the REST client
     */
    public RestClient restClient() {
        return rest;
    }

    /**
     * Returns the endpoint URI.
     *
     * @return the URI
     */
    public URI endpoint() {
        return rest.resolve(path);
    }

    /**
     * Calls an operation without additional headers.
     *
     * @param action  the SOAP action, empty for none
     * @param payload the body element; it is copied into the envelope
     * @return the first element of the response body
     * @throws SoapFaultException if the service returned a fault
     * @throws ConnectorException if the request failed or the response is not a SOAP envelope
     */
    public Element call(String action, Element payload) throws ConnectorException {
        return call(action, payload, List.of());
    }

    /**
     * Calls an operation.
     *
     * @param action  the SOAP action, empty for none
     * @param payload the body element; it is copied into the envelope
     * @param headers additional header elements; they are copied into the envelope
     * @return the first element of the response body
     * @throws SoapFaultException if the service returned a fault
     * @throws ConnectorException if the request failed or the response is not a SOAP envelope
     */
    public Element call(String action, Element payload, List<Element> headers) throws ConnectorException {
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(payload, "payload");
        Document envelope = envelope(payload, headers);
        URI uri = endpoint();
        wireLog.request(uri, action, envelope);
        RestRequest.Builder request = RestRequest.post(path)
                .body(Xml.toBytes(envelope), version.contentType(action))
                .errorInterceptor(this::interceptError);
        if (version == SoapVersion.V1_1) {
            request.header("SOAPAction", "\"" + action + "\"");
        }
        String cookie = cookieHeader(uri);
        if (cookie != null) {
            request.header("Cookie", cookie);
        }
        RestResponse response = rest.send(request.build());
        wireLog.response(uri, response.statusCode(), response.body());
        if (maintainSession) {
            storeCookies(uri, response);
        }
        return body(uri, response);
    }

    private Document envelope(Element payload, List<Element> headers) {
        String ns = version.namespace();
        Document doc = Xml.newDocument();
        Element env = Xml.element(doc, ns, "soap:Envelope");
        doc.appendChild(env);
        List<Element> all = new ArrayList<>();
        if (tokenUser != null && tokenPassword != null) {
            all.add(usernameToken(doc, tokenUser, tokenPassword));
        }
        for (Element h : headers) {
            all.add((Element) doc.importNode(h, true));
        }
        if (!all.isEmpty()) {
            Element header = doc.createElementNS(ns, "soap:Header");
            all.forEach(header::appendChild);
            env.appendChild(header);
        }
        Element body = doc.createElementNS(ns, "soap:Body");
        body.appendChild(doc.importNode(payload, true));
        env.appendChild(body);
        return doc;
    }

    private Element usernameToken(Document doc, String user, SecretValue password) {
        Element security = Xml.element(doc, WSSE_NAMESPACE, "wsse:Security");
        security.setAttributeNS(version.namespace(), "soap:mustUnderstand", version == SoapVersion.V1_1 ? "1" : "true");
        Element token = doc.createElementNS(WSSE_NAMESPACE, "wsse:UsernameToken");
        Element name = doc.createElementNS(WSSE_NAMESPACE, "wsse:Username");
        name.setTextContent(user);
        Element pw = doc.createElementNS(WSSE_NAMESPACE, "wsse:Password");
        pw.setAttribute("Type", PASSWORD_TEXT);
        pw.setTextContent(password.reveal());
        token.appendChild(name);
        token.appendChild(pw);
        security.appendChild(token);
        return security;
    }

    private Element body(URI uri, RestResponse response) throws ConnectorException {
        Document doc;
        try {
            doc = Xml.parse(response.body());
        } catch (ConnectorException e) {
            if (!response.isSuccess()) {
                throw errorMapper.map("POST", uri, response);
            }
            throw e;
        }
        Element env = doc.getDocumentElement();
        String ns = version.namespace();
        if (!Xml.is(env, ns, "Envelope")) {
            if (!response.isSuccess()) {
                throw errorMapper.map("POST", uri, response);
            }
            throw new ConnectorException(ErrorCode.OTHER, "invalid SOAP response: the root element is not a SOAP "
                    + version.label() + " Envelope but {" + env.getNamespaceURI() + "}" + Xml.localName(env));
        }
        Element body = Xml.child(env, ns, "Body").orElseThrow(
                () -> new ConnectorException(ErrorCode.OTHER, "invalid SOAP response: the envelope has no Body"));
        Optional<Element> first = Xml.children(body).stream().findFirst();
        if (first.isPresent() && Xml.is(first.get(), ns, "Fault")) {
            throw fault(first.get());
        }
        if (!response.isSuccess()) {
            throw errorMapper.map("POST", uri, response);
        }
        return first.orElseThrow(() -> new ConnectorException(ErrorCode.OTHER, "invalid SOAP response: empty Body"));
    }

    private Optional<ConnectorException> interceptError(String method, URI uri, RestResponse response) {
        wireLog.response(uri, response.statusCode(), response.body());
        if (maintainSession) {
            storeCookies(uri, response);
        }
        Optional<SoapFaultException> soapFault = soapFault(response.body());
        if (soapFault.isPresent()) {
            return Optional.of(soapFault.get());
        }
        if (response.statusCode() == 400 || response.statusCode() == 500) {
            return Optional.of(errorMapper.map(method, uri, response));
        }
        return Optional.empty();
    }

    private Optional<SoapFaultException> soapFault(String responseBody) {
        Document doc;
        try {
            doc = Xml.parse(responseBody);
        } catch (ConnectorException e) {
            return Optional.empty();
        }
        Element env = doc.getDocumentElement();
        String ns = version.namespace();
        if (!Xml.is(env, ns, "Envelope")) {
            return Optional.empty();
        }
        Optional<Element> body = Xml.child(env, ns, "Body");
        if (body.isEmpty()) {
            return Optional.empty();
        }
        return Xml.children(body.get()).stream().filter(child -> Xml.is(child, ns, "Fault"))
                .findFirst().map(this::fault);
    }

    private static SoapWireLog wireLog(Builder b) {
        return new SoapWireLog(b.logger, b.logBodies, b.logMaxBodyBytes, b.redact);
    }

    /** Wraps a mapper so that it sees the response body with sensitive values masked. */
    private static HttpErrorMapper redacting(HttpErrorMapper mapper, SoapWireLog log) {
        return (method, uri, response) -> mapper.map(method, uri,
                new RestResponse(response.statusCode(), response.headers(), log.redacted(response.body())));
    }

    private SoapFaultException fault(Element fault) {
        if (version == SoapVersion.V1_1) {
            String code = Xml.child(fault, null, "faultcode").map(Xml::text).map(String::strip).orElse("Server");
            String reason = Xml.child(fault, null, "faultstring").map(Xml::text).orElse("");
            return new SoapFaultException(code, null, reason, Xml.child(fault, null, "detail").orElse(null));
        }
        String ns = version.namespace();
        Optional<Element> code = Xml.child(fault, ns, "Code");
        String value = code.flatMap(c -> Xml.child(c, ns, "Value")).map(Xml::text).map(String::strip)
                .orElse("Receiver");
        String subcode = code.flatMap(c -> Xml.child(c, ns, "Subcode")).flatMap(s -> Xml.child(s, ns, "Value"))
                .map(Xml::text).map(String::strip).orElse(null);
        String reason = Xml.child(fault, ns, "Reason").flatMap(r -> Xml.child(r, ns, "Text")).map(Xml::text)
                .orElse("");
        return new SoapFaultException(value, subcode, reason, Xml.child(fault, ns, "Detail").orElse(null));
    }

    private @Nullable String cookieHeader(URI uri) {
        if (!maintainSession) {
            return null;
        }
        Map<String, List<String>> headers;
        try {
            synchronized (cookies) {
                headers = cookies.get(uri, Map.of());
            }
        } catch (java.io.IOException e) {
            logger.log(System.Logger.Level.WARNING, "Could not read SOAP session cookies", e);
            return null;
        }
        List<String> values = headers.get("Cookie");
        return values == null || values.isEmpty() ? null : String.join("; ", values);
    }

    private void storeCookies(URI uri, RestResponse response) {
        List<String> values = response.headers().allValues("Set-Cookie");
        if (values.isEmpty()) {
            return;
        }
        try {
            synchronized (cookies) {
                cookies.put(uri, Map.of("Set-Cookie", values));
            }
        } catch (java.io.IOException e) {
            logger.log(System.Logger.Level.WARNING, "Could not store SOAP session cookies", e);
        }
    }

    /** Closes the underlying REST client. */
    @Override
    public void close() {
        rest.close();
        logger.log(System.Logger.Level.DEBUG, "SOAP client closed");
    }

    /** Builder of a {@link SoapClient}. */
    public static final class Builder {

        private final RestClient.@Nullable Builder restBuilder;
        private final @Nullable RestClient rest;
        private SoapVersion version = SoapVersion.V1_1;
        private String path = "";
        private @Nullable String tokenUser;
        private @Nullable SecretValue tokenPassword;
        private boolean maintainSession = true;
        private System.Logger logger = System.getLogger(SoapClient.class.getName());
        private boolean logBodies;
        private int logMaxBodyBytes = SoapWireLog.DEFAULT_MAX_BODY_BYTES;
        private List<String> redact = List.of();
        private HttpErrorMapper errorMapper = HttpErrorMapper.DEFAULT;

        private Builder(RestClient.@Nullable Builder restBuilder, @Nullable RestClient rest) {
            this.restBuilder = restBuilder;
            this.rest = rest;
        }

        /**
         * Returns the builder of the REST client for further settings, for example TLS or
         * timeouts. Its error mapper is replaced by {@link #errorMapper(HttpErrorMapper)}.
         *
         * @return the REST client builder
         * @throws IllegalStateException if the builder was created for an existing REST client
         */
        public RestClient.Builder rest() {
            if (restBuilder == null) {
                throw new IllegalStateException("the builder was created for an existing REST client");
            }
            return restBuilder;
        }

        /**
         * Sets the SOAP version.
         *
         * @param value the version
         * @return this builder
         */
        public Builder version(SoapVersion value) {
            this.version = Objects.requireNonNull(value, "version");
            return this;
        }

        /**
         * Sets the path appended to the base URI.
         *
         * @param value the path, empty for none
         * @return this builder
         */
        public Builder path(String value) {
            this.path = Objects.requireNonNull(value, "path").strip();
            return this;
        }

        /**
         * Adds a WS-Security UsernameToken with a plain text password to every request.
         *
         * @param user     the user name
         * @param password the password
         * @return this builder
         */
        public Builder usernameToken(String user, SecretValue password) {
            this.tokenUser = Objects.requireNonNull(user, "user");
            this.tokenPassword = Objects.requireNonNull(password, "password");
            return this;
        }

        /**
         * Sets whether cookies set by the service are sent with later requests.
         *
         * @param value {@code true} to keep the session (default)
         * @return this builder
         */
        public Builder maintainSession(boolean value) {
            this.maintainSession = value;
            return this;
        }

        /**
         * Sets the logger, for example {@code context.logger(SoapClient.class)}. It is also used
         * by a REST client created from the configuration.
         *
         * @param value the logger
         * @return this builder
         */
        public Builder logger(System.Logger value) {
            this.logger = Objects.requireNonNull(value, "logger");
            return this;
        }

        /**
         * Sets whether bodies are logged at {@code TRACE}.
         *
         * @param value {@code true} to log bodies
         * @return this builder
         */
        public Builder logBodies(boolean value) {
            this.logBodies = value;
            return this;
        }

        /**
         * Sets the maximum number of logged body bytes.
         *
         * @param value the maximum, default 4096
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
         * Adds element or DSML attribute names whose values are masked in logs and in bodies
         * passed to the {@link #errorMapper(HttpErrorMapper) error mapper}, in addition to
         * {@code password}, {@code oldpassword}, {@code userpassword}, {@code secret},
         * {@code token}, {@code client_secret}, {@code access_token} and {@code refresh_token}.
         *
         * @param names the names, case-insensitive
         * @return this builder
         */
        public Builder logRedactElements(Collection<String> names) {
            this.redact = List.copyOf(names);
            return this;
        }

        /**
         * Sets the mapper of HTTP errors that carry no SOAP fault, default
         * {@link HttpErrorMapper#DEFAULT}. The mapper sees the response body with the values masked
         * that the body log masks. If this builder creates the REST client, the mapper also maps
         * the statuses that the REST client handles itself, such as 401 and 503; with
         * {@link SoapClient#builder(RestClient)} the REST client's own mapper handles those.
         *
         * @param value the mapper
         * @return this builder
         */
        public Builder errorMapper(HttpErrorMapper value) {
            this.errorMapper = Objects.requireNonNull(value, "errorMapper");
            return this;
        }

        /**
         * Builds the client.
         *
         * @return the client
         */
        public SoapClient build() {
            RestClient client = rest;
            if (client == null) {
                client = Objects.requireNonNull(restBuilder).logBodies(false).logger(logger)
                        .errorMapper(redacting(errorMapper, wireLog(this))).build();
            }
            return new SoapClient(this, client);
        }
    }
}
