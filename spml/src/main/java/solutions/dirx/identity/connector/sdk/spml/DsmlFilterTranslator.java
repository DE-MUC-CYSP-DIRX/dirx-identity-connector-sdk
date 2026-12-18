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

package solutions.dirx.identity.connector.sdk.spml;

import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.model.ComplexValue;
import solutions.dirx.identity.connector.sdk.api.model.FilterTranslator;
import solutions.dirx.identity.connector.sdk.api.model.SecretValue;

/**
 * Translates search filters to DSML v2 filter elements ({@code and}, {@code or}, {@code not},
 * {@code equalityMatch}, {@code substrings}, {@code greaterOrEqual}, {@code lessOrEqual},
 * {@code present}, {@code approxMatch}). Not-equal, greater-than and less-than are composed:
 * {@code ne} as {@code not(equalityMatch)}, {@code gt} as {@code and(greaterOrEqual, not(equalityMatch))},
 * {@code lt} accordingly. Element matches are not supported; secret and complex values are
 * rejected with {@link ErrorCode#INVALID_REQUEST}.
 */
public final class DsmlFilterTranslator implements FilterTranslator<Element> {

    private final Document doc;
    private final String ns;

    /**
     * Creates a translator.
     *
     * @param doc       the document that owns the created elements
     * @param namespace the DSML namespace URI, see {@link SpmlVersion#dsmlNamespace()}
     */
    public DsmlFilterTranslator(Document doc, String namespace) {
        this.doc = Objects.requireNonNull(doc, "doc");
        this.ns = Objects.requireNonNull(namespace, "namespace");
    }

    private Element element(String localName) {
        return doc.createElementNS(ns, Dsml.PREFIX + ":" + localName);
    }

    private Element named(String localName, String attribute) {
        Element e = element(localName);
        e.setAttribute("name", attribute);
        return e;
    }

    private Element valued(String localName, String attribute, Object value) throws ConnectorException {
        if (value instanceof SecretValue || value instanceof ComplexValue) {
            throw new ConnectorException(ErrorCode.INVALID_REQUEST,
                    "filters on '" + attribute + "' cannot use " + value.getClass().getSimpleName() + " values");
        }
        Element e = named(localName, attribute);
        Dsml.appendValue(e, ns, attribute, value);
        return e;
    }

    private Element text(String localName, String value) {
        Element e = element(localName);
        e.setTextContent(value);
        return e;
    }

    private Element group(String localName, List<Element> operands) {
        Element e = element(localName);
        operands.forEach(e::appendChild);
        return e;
    }

    @Override
    public Element and(List<Element> operands) {
        return group("and", operands);
    }

    @Override
    public Element or(List<Element> operands) {
        return group("or", operands);
    }

    @Override
    public Element not(Element operand) {
        return group("not", List.of(operand));
    }

    @Override
    public Element equalTo(String attribute, Object value) throws ConnectorException {
        return valued("equalityMatch", attribute, value);
    }

    @Override
    public Element present(String attribute) {
        return named("present", attribute);
    }

    @Override
    public Element substring(String attribute, @Nullable String initial, List<String> any, @Nullable String fin) {
        Element e = named("substrings", attribute);
        if (initial != null) {
            e.appendChild(text("initial", initial));
        }
        for (String a : any) {
            e.appendChild(text("any", a));
        }
        if (fin != null) {
            e.appendChild(text("final", fin));
        }
        return e;
    }

    @Override
    public Element greaterOrEqual(String attribute, Object value) throws ConnectorException {
        return valued("greaterOrEqual", attribute, value);
    }

    @Override
    public Element lessOrEqual(String attribute, Object value) throws ConnectorException {
        return valued("lessOrEqual", attribute, value);
    }

    @Override
    public Element approx(String attribute, String value) throws ConnectorException {
        return valued("approxMatch", attribute, value);
    }

    @Override
    public Element notEqualTo(String attribute, Object value) throws ConnectorException {
        return not(equalTo(attribute, value));
    }

    @Override
    public Element greaterThan(String attribute, Object value) throws ConnectorException {
        return and(List.of(greaterOrEqual(attribute, value), not(equalTo(attribute, value))));
    }

    @Override
    public Element lessThan(String attribute, Object value) throws ConnectorException {
        return and(List.of(lessOrEqual(attribute, value), not(equalTo(attribute, value))));
    }
}
