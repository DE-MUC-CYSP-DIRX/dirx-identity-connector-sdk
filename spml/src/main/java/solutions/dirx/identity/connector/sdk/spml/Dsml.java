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

import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.ComplexValue;
import solutions.dirx.identity.connector.sdk.api.model.SecretValue;
import solutions.dirx.identity.connector.sdk.soap.Xml;

/** Reading and writing of DSML attributes and values. */
final class Dsml {

    static final String PREFIX = "dsml";

    private Dsml() {
    }

    /**
     * Creates an {@code attr} or {@code modification} element with {@code dsml:value} children.
     *
     * @param qualifiedName the prefixed name of the element in namespace {@code ns}
     * @param valueNs       the DSML namespace of the values
     */
    static Element valued(Document doc, String ns, String qualifiedName, String valueNs, String name,
                          List<Object> values) throws ConnectorException {
        Element e = doc.createElementNS(ns, qualifiedName);
        e.setAttribute("name", name);
        for (Object v : values) {
            appendValue(e, valueNs, name, v);
        }
        return e;
    }

    /**
     * Appends a {@code dsml:value}. Binary values are base64 encoded with
     * {@code xsi:type="xsd:base64Binary"}; secrets are revealed; complex values are rejected.
     */
    static void appendValue(Element parent, String ns, String name, Object value) throws ConnectorException {
        Document doc = parent.getOwnerDocument();
        Element v = doc.createElementNS(ns, PREFIX + ":value");
        switch (value) {
            case ComplexValue c -> throw new ConnectorException(ErrorCode.SCHEMA_VIOLATION,
                    "attribute '" + name + "' has a complex value; SPML attributes take simple values only");
            case byte[] bytes -> {
                Xml.declareNamespace(v, "xsi", Xml.XSI_NAMESPACE);
                Xml.declareNamespace(v, "xsd", Xml.XSD_NAMESPACE);
                v.setAttributeNS(Xml.XSI_NAMESPACE, "xsi:type", "xsd:base64Binary");
                v.setTextContent(Base64.getEncoder().encodeToString(bytes));
            }
            case SecretValue s -> v.setTextContent(s.reveal());
            default -> v.setTextContent(Attribute.asString(value));
        }
        parent.appendChild(v);
    }

    /**
     * Reads the value children of an element; base64Binary values ({@code xsi:type} or the
     * unqualified {@code type} attribute used by DirX) become {@code byte[]}.
     */
    static List<Object> values(Element parent) throws ConnectorException {
        List<Object> values = new ArrayList<>();
        for (Element v : Xml.children(parent, null, "value")) {
            String type = v.hasAttributeNS(Xml.XSI_NAMESPACE, "type")
                    ? v.getAttributeNS(Xml.XSI_NAMESPACE, "type")
                    : v.getAttribute("type");
            String text = Xml.text(v);
            if (type.substring(type.indexOf(':') + 1).toLowerCase(Locale.ROOT).equals("base64binary")) {
                try {
                    values.add(Base64.getDecoder().decode(text.replaceAll("\\s", "")));
                } catch (IllegalArgumentException e) {
                    throw new ConnectorException(ErrorCode.OTHER,
                            "attribute '" + parent.getAttribute("name") + "' has an invalid base64Binary value", e);
                }
            } else {
                values.add(text);
            }
        }
        return values;
    }

    /** Reads the {@code attr} children of an element; attributes with the same name are merged. */
    static List<Attribute> attributes(Element parent) throws ConnectorException {
        Map<String, List<Object>> merged = new LinkedHashMap<>();
        Map<String, String> names = new LinkedHashMap<>();
        for (Element attr : Xml.children(parent, null, "attr")) {
            String name = attr.getAttribute("name");
            if (name.isEmpty()) {
                continue;
            }
            String key = name.toLowerCase(Locale.ROOT);
            names.putIfAbsent(key, name);
            merged.computeIfAbsent(key, k -> new ArrayList<>()).addAll(values(attr));
        }
        List<Attribute> result = new ArrayList<>();
        merged.forEach((key, values) -> result.add(new Attribute(names.get(key), values)));
        return result;
    }
}
