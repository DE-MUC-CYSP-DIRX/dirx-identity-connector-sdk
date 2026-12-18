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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.jspecify.annotations.Nullable;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.ls.DOMImplementationLS;
import org.w3c.dom.ls.LSOutput;
import org.w3c.dom.ls.LSSerializer;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;

/**
 * DOM helpers with a hardened parser: namespace aware, document type declarations are rejected,
 * external entities, external DTDs and XInclude are disabled. Only the JDK's XML API is used.
 */
public final class Xml {

    /** The namespace URI of {@code xsi} ({@code http://www.w3.org/2001/XMLSchema-instance}). */
    public static final String XSI_NAMESPACE = XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI;
    /** The namespace URI of {@code xsd} ({@code http://www.w3.org/2001/XMLSchema}). */
    public static final String XSD_NAMESPACE = XMLConstants.W3C_XML_SCHEMA_NS_URI;

    private static final DocumentBuilderFactory FACTORY = createFactory();

    private static final ErrorHandler STRICT = new ErrorHandler() {
        @Override
        public void warning(SAXParseException exception) {
            // warnings do not make a document invalid
        }

        @Override
        public void error(SAXParseException exception) throws SAXException {
            throw exception;
        }

        @Override
        public void fatalError(SAXParseException exception) throws SAXException {
            throw exception;
        }
    };

    private Xml() {
    }

    private static DocumentBuilderFactory createFactory() {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        f.setXIncludeAware(false);
        f.setExpandEntityReferences(false);
        try {
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setFeature("http://xml.org/sax/features/external-general-entities", false);
            f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            f.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        } catch (ParserConfigurationException e) {
            throw new IllegalStateException("cannot harden the XML parser", e);
        }
        f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        f.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        return f;
    }

    private static DocumentBuilder builder() {
        try {
            synchronized (FACTORY) {
                DocumentBuilder b = FACTORY.newDocumentBuilder();
                b.setErrorHandler(STRICT);
                return b;
            }
        } catch (ParserConfigurationException e) {
            throw new IllegalStateException("cannot create an XML parser", e);
        }
    }

    /**
     * Creates an empty document.
     *
     * @return the document
     */
    public static Document newDocument() {
        return builder().newDocument();
    }

    /**
     * Parses a document with the hardened parser.
     *
     * @param xml the text
     * @return the document
     * @throws ConnectorException with {@link ErrorCode#OTHER} and the message
     *                            {@code "invalid XML response: ..."} if the text is not well-formed or
     *                            contains a document type declaration
     */
    public static Document parse(String xml) throws ConnectorException {
        try {
            return builder().parse(new InputSource(new StringReader(xml)));
        } catch (SAXException | IOException e) {
            throw new ConnectorException(ErrorCode.OTHER, "invalid XML response: " + e.getMessage(), e);
        }
    }

    /**
     * Serializes a document with an XML declaration, or an element without one, as UTF-8.
     *
     * @param node the document or element
     * @return the UTF-8 bytes
     */
    public static byte[] toBytes(Node node) {
        Objects.requireNonNull(node, "node");
        Document doc = node instanceof Document d ? d : node.getOwnerDocument();
        DOMImplementationLS ls = (DOMImplementationLS) doc.getImplementation().getFeature("LS", "3.0");
        LSSerializer serializer = ls.createLSSerializer();
        serializer.getDomConfig().setParameter("xml-declaration", node instanceof Document);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        LSOutput out = ls.createLSOutput();
        out.setEncoding("UTF-8");
        out.setByteStream(bytes);
        serializer.write(node, out);
        return bytes.toByteArray();
    }

    /**
     * Serializes a document or element, see {@link #toBytes(Node)}.
     *
     * @param node the document or element
     * @return the text
     */
    public static String toString(Node node) {
        return new String(toBytes(node), StandardCharsets.UTF_8);
    }

    /**
     * Creates an element in a namespace and declares the namespace on it.
     *
     * @param doc           the owner document
     * @param namespace     the namespace URI
     * @param qualifiedName the name with prefix, for example {@code spml:addRequest}
     * @return the element
     */
    public static Element element(Document doc, String namespace, String qualifiedName) {
        Element e = doc.createElementNS(namespace, qualifiedName);
        int colon = qualifiedName.indexOf(':');
        declareNamespace(e, colon < 0 ? "" : qualifiedName.substring(0, colon), namespace);
        return e;
    }

    /**
     * Declares a namespace prefix on an element.
     *
     * @param element   the element
     * @param prefix    the prefix, empty for the default namespace
     * @param namespace the namespace URI
     */
    public static void declareNamespace(Element element, String prefix, String namespace) {
        element.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI,
                prefix.isEmpty() ? "xmlns" : "xmlns:" + prefix, namespace);
    }

    /**
     * Returns the element children of an element.
     *
     * @param parent the element
     * @return the children, in document order
     */
    public static List<Element> children(Element parent) {
        List<Element> result = new ArrayList<>();
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e) {
                result.add(e);
            }
        }
        return result;
    }

    /**
     * Returns the element children with a local name.
     *
     * @param parent    the element
     * @param namespace the namespace URI, {@code null} for any namespace
     * @param localName the local name
     * @return the children, in document order
     */
    public static List<Element> children(Element parent, @Nullable String namespace, String localName) {
        List<Element> result = new ArrayList<>();
        for (Element e : children(parent)) {
            if (is(e, namespace, localName)) {
                result.add(e);
            }
        }
        return result;
    }

    /**
     * Returns the first element child with a local name.
     *
     * @param parent    the element
     * @param namespace the namespace URI, {@code null} for any namespace
     * @param localName the local name
     * @return the child, or empty
     */
    public static Optional<Element> child(Element parent, @Nullable String namespace, String localName) {
        for (Element e : children(parent)) {
            if (is(e, namespace, localName)) {
                return Optional.of(e);
            }
        }
        return Optional.empty();
    }

    /**
     * Tests the name of an element.
     *
     * @param element   the element
     * @param namespace the namespace URI, {@code null} for any namespace
     * @param localName the local name
     * @return {@code true} if the element has this name
     */
    public static boolean is(Element element, @Nullable String namespace, String localName) {
        return localName.equals(localName(element))
                && (namespace == null || namespace.equals(element.getNamespaceURI()));
    }

    /**
     * Returns the local name of an element, also for elements created without namespace.
     *
     * @param element the element
     * @return the local name
     */
    public static String localName(Element element) {
        String local = element.getLocalName();
        if (local != null) {
            return local;
        }
        String name = element.getTagName();
        return name.substring(name.indexOf(':') + 1);
    }

    /**
     * Returns the text content of an element.
     *
     * @param element the element
     * @return the text, empty if there is none
     */
    public static String text(Element element) {
        String text = element.getTextContent();
        return text == null ? "" : text;
    }

    /**
     * Returns an attribute value without namespace.
     *
     * @param element the element
     * @param name    the attribute name
     * @return the value, or empty if the attribute is absent
     */
    public static Optional<String> attribute(Element element, String name) {
        return element.hasAttribute(name) ? Optional.of(element.getAttribute(name)) : Optional.empty();
    }
}
