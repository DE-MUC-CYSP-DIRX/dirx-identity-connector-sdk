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
import java.net.URI;
import java.net.http.HttpHeaders;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Wire logging of {@link RestClient}: one {@code DEBUG} line per exchange (method, URL without
 * query values, status, duration) and, if enabled, {@code TRACE} lines with redacted headers
 * and bodies.
 */
final class WireLog {

    /** The replacement of redacted values. */
    static final String MASK = "***";
    /** The default maximum of logged body bytes. */
    static final int DEFAULT_MAX_BODY_BYTES = 4096;
    /** JSON fields and form parameters that are always redacted. */
    static final Set<String> DEFAULT_REDACTED_FIELDS = Set.of("password", "secret", "token", "client_secret",
            "access_token", "refresh_token");
    private static final Set<String> REDACTED_HEADERS = Set.of("authorization", "proxy-authorization", "cookie",
            "set-cookie", "x-api-key");
    private static final List<String> SENSITIVE_HEADER_PARTS = List.of("api-key", "apikey", "api_key", "token",
            "secret", "password");

    private final System.Logger logger;
    private final boolean bodies;
    private final int maxBodyBytes;
    private final Set<String> fields;

    private final Pattern formField;
    private final Pattern jsonField;
    private final Pattern scimPathValue;

    WireLog(System.Logger logger, boolean bodies, int maxBodyBytes, Collection<String> extraFields) {
        this.logger = logger;
        this.bodies = bodies;
        this.maxBodyBytes = maxBodyBytes;
        Set<String> f = new TreeSet<>(DEFAULT_REDACTED_FIELDS);
        extraFields.stream().map(String::strip).filter(s -> !s.isEmpty()).map(WireLog::lower).forEach(f::add);
        this.fields = Set.copyOf(f);

        String names = fields.stream().map(Pattern::quote).collect(Collectors.joining("|"));
        this.formField = Pattern.compile("(?i)((?:^|[&?\\s])(?:" + names + ")=)[^&\\s]*");
        this.jsonField = Pattern.compile("(?i)(\"(?:" + names + ")\"\\s*:\\s*)(\"(?:[^\"\\\\]|\\\\.)*\"|[^,}\\]\\s]+)");
        this.scimPathValue = Pattern.compile("(?i)(\\b(?:" + names
                + ")\\s+(?:eq|ne|co|sw|ew|gt|ge|lt|le)\\s+)(\"(?:[^\"\\\\]|\\\\.)*\"|[^\\s)]+)");
    }

    boolean isDebug() {
        return logger.isLoggable(System.Logger.Level.DEBUG);
    }

    boolean isTrace() {
        return bodies && logger.isLoggable(System.Logger.Level.TRACE);
    }

    void exchange(String method, URI uri, int status, long startNanos) {
        if (isDebug()) {
            logger.log(System.Logger.Level.DEBUG, "{0} {1} -> {2} ({3} ms)", method, url(uri),
                    String.valueOf(status), String.valueOf(millis(startNanos)));
        }
    }

    void failure(String method, URI uri, IOException e, long startNanos) {
        if (isDebug()) {
            logger.log(System.Logger.Level.DEBUG, "{0} {1} -> {2} ({3} ms)", method, url(uri),
                    e.getClass().getSimpleName(), String.valueOf(millis(startNanos)));
        }
    }

    void request(String method, URI uri, HttpHeaders requestHeaders, Set<String> authHeaders, byte[] body) {
        if (isTrace()) {
            logger.log(System.Logger.Level.TRACE, "{0} {1} request headers: {2}, body: {3}", method, url(uri),
                    headers(requestHeaders, authHeaders), body(new String(body, StandardCharsets.UTF_8)));
        }
    }

    void response(String method, URI uri, int status, HttpHeaders responseHeaders, String body) {
        if (isTrace()) {
            logger.log(System.Logger.Level.TRACE, "{0} {1} response {2} headers: {3}, body: {4}", method, url(uri),
                    String.valueOf(status), headers(responseHeaders, Set.of()), body(body));
        }
    }

    private static long millis(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    /** {@return the URL without user info and query values, e.g. {@code https://h/Users?filter=***}} */
    static String url(URI uri) {
        StringBuilder sb = new StringBuilder();
        sb.append(uri.getScheme()).append("://").append(uri.getHost());
        if (uri.getPort() != -1) {
            sb.append(':').append(uri.getPort());
        }
        sb.append(uri.getRawPath() == null ? "" : uri.getRawPath());
        String query = uri.getRawQuery();
        if (query != null && !query.isEmpty()) {
            StringJoiner joiner = new StringJoiner("&", "?", "");
            for (String parameter : query.split("&")) {
                int eq = parameter.indexOf('=');
                joiner.add(eq < 0 ? parameter : parameter.substring(0, eq) + "=" + MASK);
            }
            sb.append(joiner);
        }
        return sb.toString();
    }

    /**
     * Formats headers, masking the values of credential headers.
     *
     * @param values      the headers
     * @param alsoRedact  lower-case names of further headers to mask, e.g. those set by the authentication
     */
    static String headers(HttpHeaders values, Set<String> alsoRedact) {
        StringJoiner joiner = new StringJoiner(", ", "{", "}");
        for (Map.Entry<String, List<String>> e : values.map().entrySet()) {
            boolean mask = isSensitiveHeader(e.getKey()) || alsoRedact.contains(lower(e.getKey()));
            String value = mask ? MASK : String.join(",", e.getValue());
            joiner.add(e.getKey() + ": " + value);
        }
        return joiner.toString();
    }

    private static boolean isSensitiveHeader(String name) {
        String n = lower(name);
        return REDACTED_HEADERS.contains(n) || SENSITIVE_HEADER_PARTS.stream().anyMatch(n::contains);
    }

    /** Redacts sensitive fields of a JSON or form body and truncates it. */
    String body(String body) {
        if (body.isEmpty()) {
            return "(empty)";
        }
        String redacted;
        String text = body.strip();
        JsonNode tree = null;
        if (text.startsWith("{") || text.startsWith("[")) {
            try {
                tree = Json.mapper().readTree(text);
            } catch (JacksonException e) {
                tree = null;
            }
        }
        if (tree != null && tree.isContainer()) {
            redact(tree);
            redacted = tree.toString();
        } else {
            redacted = replace(jsonField, "\"" + MASK + "\"", replace(formField, MASK, body));
        }
        byte[] bytes = redacted.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= maxBodyBytes) {
            return redacted;
        }
        return new String(bytes, 0, maxBodyBytes, StandardCharsets.UTF_8) + "... (" + (bytes.length - maxBodyBytes)
                + " more bytes)";
    }

    private static String replace(Pattern pattern, String mask, String text) {
        Matcher m = pattern.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(sb, Matcher.quoteReplacement(m.group(1) + mask));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private void redact(JsonNode node) {
        if (node instanceof ObjectNode object) {
            String scimPath = "";
            for (String name : object.propertyNames()) {
                if (name.equalsIgnoreCase("path") && object.get(name).isString()) {
                    scimPath = object.get(name).asString();
                    break;
                }
            }
            boolean sensitivePath = isSensitivePath(scimPath);
            for (String name : List.copyOf(object.propertyNames())) {
                if (fields.contains(lower(name))) {
                    object.put(name, MASK);
                } else if (name.equalsIgnoreCase("path") && object.get(name).isString()) {
                    object.put(name, redactScimPath(object.get(name).asString()));
                } else if (sensitivePath && name.equalsIgnoreCase("value")) {
                    object.put(name, MASK);
                } else {
                    redact(object.get(name));
                }
            }
        } else if (node instanceof ArrayNode array) {
            array.values().forEach(this::redact);
        }
    }

    private String redactScimPath(String path) {
        return replace(scimPathValue, "\"" + MASK + "\"", path);
    }

    private boolean isSensitivePath(String path) {
        StringBuilder attributePath = new StringBuilder();
        boolean inSelector = false;
        boolean quoted = false;
        boolean escaped = false;
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (inSelector) {
                if (escaped) {
                    escaped = false;
                } else if (quoted && c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    quoted = !quoted;
                } else if (!quoted && c == ']') {
                    inSelector = false;
                }
            } else if (c == '[') {
                inSelector = true;
            } else {
                attributePath.append(c);
            }
        }
        for (String attribute : attributePath.toString().split("[.:]")) {
            if (fields.contains(lower(attribute))) {
                return true;
            }
        }
        return false;
    }

    private static String lower(String s) {
        return s.toLowerCase(Locale.ROOT);
    }
}