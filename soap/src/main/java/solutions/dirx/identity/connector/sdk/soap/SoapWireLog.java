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

import java.lang.System.Logger.Level;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.StringJoiner;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.w3c.dom.Attr;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;

/**
 * Logs SOAP request and response bodies at {@code TRACE}, with the text of sensitive elements
 * masked. An element is sensitive if its local name or its {@code name} attribute (DSML
 * {@code attr} and {@code modification}) is in the redact set; attributes named like that are
 * masked too.
 */
final class SoapWireLog {

    static final String MASK = "***";
    static final int DEFAULT_MAX_BODY_BYTES = 4096;
    static final List<String> DEFAULT_REDACT_ELEMENTS = List.of("password", "oldpassword", "userpassword",
            "secret", "token", "client_secret", "access_token", "refresh_token");

    private final System.Logger logger;
    private final boolean enabled;
    private final int maxBodyBytes;
    private final Set<String> redact;
    private final Pattern elementPattern;
    private final Pattern attributePattern;
    private final Pattern namedPattern;

    SoapWireLog(System.Logger logger, boolean enabled, int maxBodyBytes, Collection<String> extraRedact) {
        this.logger = logger;
        this.enabled = enabled;
        this.maxBodyBytes = maxBodyBytes;
        Set<String> names = new LinkedHashSet<>();
        DEFAULT_REDACT_ELEMENTS.forEach(n -> names.add(n.toLowerCase(Locale.ROOT)));
        extraRedact.stream().map(String::strip).filter(s -> !s.isEmpty())
                .forEach(n -> names.add(n.toLowerCase(Locale.ROOT)));
        this.redact = Set.copyOf(names);
        String alternatives = names.stream().map(Pattern::quote).collect(Collectors.joining("|"));
        this.elementPattern = Pattern.compile("(?i)(<(?:[\\w.-]+:)?(?:" + alternatives + ")(?:\\s[^>]*)?>)[^<]*");
        this.attributePattern = Pattern.compile("(?i)(\\s(?:[\\w.-]+:)?(?:" + alternatives
                + ")\\s*=\\s*)(\"[^\"]*\"|'[^']*')");
        this.namedPattern = Pattern.compile("(?is)(\\sname\\s*=\\s*[\"'](?:" + alternatives
                + ")[\"'][^>]*>)(.*?)(</(?:[\\w.-]+:)?(?:attr|modification)\\s*>)");
    }

    boolean active() {
        return enabled && logger.isLoggable(Level.TRACE);
    }

    void request(URI uri, String action, Document envelope) {
        if (active()) {
            logger.log(Level.TRACE, "SOAP request POST " + url(uri) + " action=\"" + action + "\"\n"
                    + truncate(redacted(envelope)));
        }
    }

    void response(URI uri, int status, String body) {
        if (active()) {
            logger.log(Level.TRACE, "SOAP response " + status + " from " + url(uri) + "\n" + truncate(redacted(body)));
        }
    }

    /** Formats a URI without user info and with masked query values. */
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

    String redacted(String body) {
        if (body.isBlank()) {
            return body;
        }
        try {
            return redacted(Xml.parse(body));
        } catch (ConnectorException e) {
            return redactText(body);
        }
    }

    String redacted(Document doc) {
        Document copy = (Document) doc.cloneNode(true);
        Element root = copy.getDocumentElement();
        if (root == null) {
            return Xml.toString(copy);
        }
        mask(root);
        return Xml.toString(root);
    }

    private void mask(Element element) {
        NamedNodeMap attributes = element.getAttributes();
        for (int i = 0; i < attributes.getLength(); i++) {
            Attr a = (Attr) attributes.item(i);
            String name = a.getLocalName() == null ? a.getName() : a.getLocalName();
            if (!"xmlns".equals(a.getPrefix()) && isSensitive(name)) {
                a.setValue(MASK);
            }
        }
        if (isSensitive(Xml.localName(element))) {
            element.setTextContent(MASK);
            return;
        }
        List<Element> children = Xml.children(element);
        if (element.hasAttribute("name") && isSensitive(element.getAttribute("name"))) {
            if (children.isEmpty()) {
                element.setTextContent(MASK);
            } else {
                children.forEach(c -> c.setTextContent(MASK));
            }
            return;
        }
        children.forEach(this::mask);
    }

    private boolean isSensitive(String name) {
        return redact.contains(name.toLowerCase(Locale.ROOT));
    }

    private String redactText(String body) {
        String text = elementPattern.matcher(body).replaceAll(m -> Matcher.quoteReplacement(m.group(1) + MASK));
        text = attributePattern.matcher(text).replaceAll(m -> Matcher.quoteReplacement(m.group(1) + "\"" + MASK + "\""));
        return namedPattern.matcher(text).replaceAll(m -> Matcher.quoteReplacement(
                m.group(1) + m.group(2).replaceAll(">[^<]+<", ">" + MASK + "<") + m.group(3)));
    }
    String truncate(String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= maxBodyBytes) {
            return text;
        }
        return new String(bytes, 0, maxBodyBytes, StandardCharsets.UTF_8)
                + "... (" + (bytes.length - maxBodyBytes) + " more bytes)";
    }
}
