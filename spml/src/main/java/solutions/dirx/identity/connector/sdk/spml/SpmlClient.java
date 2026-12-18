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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.AttributeProjection;
import solutions.dirx.identity.connector.sdk.api.model.ConnectorObject;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.IdentifierType;
import solutions.dirx.identity.connector.sdk.api.model.SearchFilter;
import solutions.dirx.identity.connector.sdk.api.model.SearchScope;
import solutions.dirx.identity.connector.sdk.soap.SoapClient;
import solutions.dirx.identity.connector.sdk.soap.Xml;

/**
 * An SPML 1.0 or 2.0 client over SOAP. Requests are executed synchronously; a pending response
 * fails with {@link ErrorCode#UNSUPPORTED_OPERATION}. Failed responses are mapped with
 * {@link SpmlErrorMapper}, SOAP faults are thrown as
 * {@link solutions.dirx.identity.connector.sdk.soap.SoapFaultException}.
 *
 * <p><b>SPML 1.0</b> identifies objects with {@code <identifier type="urn:oasis:names:tc:SPML:1:0#T">},
 * where {@code T} is the configured identifier type or follows the {@link IdentifierType}:
 * {@code DN}, {@code GUID}, {@code URN}, {@code EMailAddress}, {@code OID}, or
 * {@code GenericString} for {@link IdentifierType#GENERIC}. Searches have no scope and are not
 * paged; lookups are searches with the identifier as search base.
 *
 * <p><b>SPML 2.0</b> identifies objects with {@code <psoID ID targetID>} and uses the DSML profile
 * for data, modifications and filters, and the search capability for searches, with an iterator
 * for further pages.
 */
public class SpmlClient implements AutoCloseable {

    /** The prefix of SPML 1.0 identifier types. */
    public static final String V1_IDENTIFIER_TYPE_PREFIX = "urn:oasis:names:tc:SPML:1:0#";

    private static final String PREFIX = "spml";
    private static final String SEARCH_PREFIX = "search";

    private static final Map<IdentifierType, String> V1_TYPES = Map.of(
            IdentifierType.DN, "DN",
            IdentifierType.GUID, "GUID",
            IdentifierType.URN, "URN",
            IdentifierType.EMAIL, "EMailAddress",
            IdentifierType.OID, "OID",
            IdentifierType.GENERIC, "GenericString");

    private final SoapClient soap;
    private final SpmlVersion version;
    private final @Nullable String targetId;
    private final @Nullable String v1IdentifierType;
    private final String soapAction;

    /**
     * Creates a client. It owns the SOAP client and closes it.
     *
     * @param soap             the SOAP client
     * @param version          the SPML version
     * @param targetId         the SPML 2.0 target ID, or {@code null} to omit it
     * @param v1IdentifierType the SPML 1.0 identifier type for all identifiers, as URI or as
     *                         fragment such as {@code GenericString}; {@code null} to follow the
     *                         identifier types
     * @param soapAction       the SOAP action of all requests, empty for none
     */
    public SpmlClient(SoapClient soap, SpmlVersion version, @Nullable String targetId,
                      @Nullable String v1IdentifierType, String soapAction) {
        this.soap = Objects.requireNonNull(soap, "soap");
        this.version = Objects.requireNonNull(version, "version");
        this.targetId = blankToNull(targetId);
        String type = blankToNull(v1IdentifierType);
        this.v1IdentifierType = type == null || type.contains(":") ? type : V1_IDENTIFIER_TYPE_PREFIX + type;
        this.soapAction = Objects.requireNonNull(soapAction, "soapAction");
    }

    private static @Nullable String blankToNull(@Nullable String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    /**
     * Returns the SPML version.
     *
     * @return the version
     */
    public SpmlVersion version() {
        return version;
    }

    /**
     * Returns the SOAP client.
     *
     * @return the SOAP client
     */
    public SoapClient soapClient() {
        return soap;
    }

    /**
     * Adds an object.
     *
     * @param identifier  the identifier, or {@code null} to let the target assign it
     * @param containerId the SPML 2.0 container ID, or {@code null}
     * @param attributes  the attributes
     * @return the identifier returned by the target, or the given one
     * @throws ConnectorException if the request failed; {@link ErrorCode#SCHEMA_VIOLATION} for
     *                            complex values, {@link ErrorCode#UNSUPPORTED_OPERATION} for a
     *                            container with SPML 1.0
     */
    public Identifier add(@Nullable Identifier identifier, @Nullable String containerId, List<Attribute> attributes)
            throws ConnectorException {
        Request r = new Request("addRequest");
        if (version == SpmlVersion.V1) {
            if (containerId != null) {
                throw new ConnectorException(ErrorCode.UNSUPPORTED_OPERATION, "SPML 1.0 has no containers");
            }
            if (identifier != null) {
                r.root.appendChild(v1Identifier(r.doc, "identifier", identifier));
            }
            Element attrs = r.core("attributes");
            for (Attribute a : attributes) {
                attrs.appendChild(data(r.doc, "attr", a.name(), a.values()));
            }
            r.root.appendChild(attrs);
        } else {
            r.root.setAttribute("returnData", "identifier");
            if (targetId != null) {
                r.root.setAttribute("targetID", targetId);
            }
            if (identifier != null) {
                r.root.appendChild(psoId(r.doc, "psoID", identifier.value()));
            }
            if (containerId != null) {
                r.root.appendChild(psoId(r.doc, "containerID", containerId));
            }
            Element data = r.core("data");
            for (Attribute a : attributes) {
                data.appendChild(data(r.doc, "attr", a.name(), a.values()));
            }
            r.root.appendChild(data);
        }
        Element response = send(r, "addResponse");
        Optional<Identifier> returned = version == SpmlVersion.V1
                ? Xml.child(response, null, "identifier").flatMap(this::readV1Identifier)
                : Xml.child(response, null, "pso").flatMap(p -> Xml.child(p, null, "psoID"))
                        .map(p -> p.getAttribute("ID")).filter(s -> !s.isEmpty())
                        .map(id -> new Identifier(id, identifier == null ? IdentifierType.GENERIC : identifier.type()));
        if (returned.isPresent()) {
            return returned.get();
        }
        if (identifier == null) {
            throw new ConnectorException(ErrorCode.OTHER, "the addResponse contains no identifier");
        }
        return identifier;
    }

    /**
     * Modifies an object.
     *
     * @param identifier    the identifier
     * @param modifications the modifications
     * @throws ConnectorException if the request failed; {@link ErrorCode#SCHEMA_VIOLATION} for
     *                            complex values
     */
    public void modify(Identifier identifier, List<SpmlModification> modifications) throws ConnectorException {
        Request r = new Request("modifyRequest");
        if (version == SpmlVersion.V1) {
            r.root.appendChild(v1Identifier(r.doc, "identifier", identifier));
            Element mods = r.core("modifications");
            for (SpmlModification m : modifications) {
                mods.appendChild(dsmlModification(r.doc, m));
            }
            r.root.appendChild(mods);
        } else {
            r.root.setAttribute("returnData", "identifier");
            r.root.appendChild(psoId(r.doc, "psoID", identifier.value()));
            for (SpmlModification m : modifications) {
                Element mod = r.core("modification");
                mod.setAttribute("modificationMode", m.operation().dsmlName());
                mod.appendChild(dsmlModification(r.doc, m));
                r.root.appendChild(mod);
            }
        }
        send(r, "modifyResponse");
    }

    private Element dsmlModification(Document doc, SpmlModification m) throws ConnectorException {
        Element e = data(doc, "modification", m.name(), m.values());
        e.setAttribute("operation", m.operation().dsmlName());
        return e;
    }

    /**
     * Deletes an object.
     *
     * @param identifier the identifier
     * @throws ConnectorException if the request failed
     */
    public void delete(Identifier identifier) throws ConnectorException {
        Request r = new Request("deleteRequest");
        if (version == SpmlVersion.V1) {
            r.root.appendChild(v1Identifier(r.doc, "identifier", identifier));
        } else {
            r.root.appendChild(psoId(r.doc, "psoID", identifier.value()));
        }
        send(r, "deleteResponse");
    }

    /**
     * Reads an object.
     *
     * @param identifier the identifier
     * @param attributes the attributes to return; empty for all
     * @return the object, or empty if the target reports that it does not exist
     * @throws ConnectorException if the request failed
     */
    public Optional<ConnectorObject> lookup(Identifier identifier, Set<String> attributes) throws ConnectorException {
        try {
            if (version == SpmlVersion.V1) {
                List<ConnectorObject> found = search(identifier, SearchScope.OBJECT, null, attributes, 0).objects();
                return found.stream().filter(o -> o.identifier().value().equals(identifier.value()))
                        .findFirst();
            }
            Request r = new Request("lookupRequest");
            r.root.setAttribute("returnData", "everything");
            r.root.appendChild(psoId(r.doc, "psoID", identifier.value()));
            Element response = send(r, "lookupResponse");
            Optional<Element> pso = Xml.child(response, null, "pso");
            if (pso.isEmpty()) {
                return Optional.empty();
            }
            return readPso(pso.get(), identifier.type()).map(o -> AttributeProjection.project(o, attributes));
        } catch (ConnectorException e) {
            if (e.getErrorCode() == ErrorCode.NOT_FOUND) {
                return Optional.empty();
            }
            throw e;
        }
    }

    /**
     * Searches objects. SPML 1.0 ignores the scope and the maximum and returns all results.
     *
     * @param base       the search base, or {@code null} for the whole target
     * @param scope      the scope below the base (SPML 2.0)
     * @param filter     the filter, or {@code null} for all objects
     * @param attributes the attributes to return; empty for all
     * @param maxSelect  the maximum number of objects of the first page (SPML 2.0), 0 for the
     *                   target's default
     * @return the first page
     * @throws ConnectorException if the request failed
     */
    public SpmlPage search(@Nullable Identifier base, SearchScope scope, @Nullable SearchFilter filter,
                           Set<String> attributes, int maxSelect) throws ConnectorException {
        Objects.requireNonNull(scope, "scope");
        if (version == SpmlVersion.V1) {
            Request r = new Request("searchRequest");
            if (base != null) {
                r.root.appendChild(v1Identifier(r.doc, "searchBase", base));
            }
            if (filter != null) {
                Element f = r.core("filter");
                f.appendChild(new DsmlFilterTranslator(r.doc, dsml()).translate(filter));
                r.root.appendChild(f);
            }
            if (!attributes.isEmpty()) {
                Element attrs = r.core("attributes");
                for (String name : attributes) {
                    Element a = r.doc.createElementNS(dsml(), Dsml.PREFIX + ":attribute");
                    a.setAttribute("name", name);
                    attrs.appendChild(a);
                }
                r.root.appendChild(attrs);
            }
            Element response = send(r, "searchResponse");
            List<ConnectorObject> objects = new ArrayList<>();
            for (Element entry : Xml.children(response, null, "searchResultEntry")) {
                Optional<Identifier> id = Xml.child(entry, null, "identifier").flatMap(this::readV1Identifier);
                if (id.isEmpty()) {
                    continue;
                }
                Optional<Element> attributesElement = Xml.child(entry, null, "attributes");
                List<Attribute> attrs = attributesElement.isPresent()
                        ? Dsml.attributes(attributesElement.get()) : List.of();
                objects.add(AttributeProjection.project(new ConnectorObject(null, id.get(), attrs), attributes));
            }
            return new SpmlPage(objects, null);
        }
        Request r = new Request(SpmlVersion.V2_SEARCH_NAMESPACE, SEARCH_PREFIX, "searchRequest");
        r.root.setAttribute("returnData", "everything");
        if (maxSelect > 0) {
            r.root.setAttribute("maxSelect", Integer.toString(maxSelect));
        }
        Element query = r.doc.createElementNS(SpmlVersion.V2_SEARCH_NAMESPACE, SEARCH_PREFIX + ":query");
        if (targetId != null) {
            query.setAttribute("targetID", targetId);
        }
        if (base != null) {
            query.setAttribute("scope", switch (scope) {
                case OBJECT -> "pso";
                case ONE_LEVEL -> "oneLevel";
                case SUBTREE -> "subTree";
            });
        }
        if (filter != null) {
            Element f = r.doc.createElementNS(dsml(), Dsml.PREFIX + ":filter");
            f.appendChild(new DsmlFilterTranslator(r.doc, dsml()).translate(filter));
            query.appendChild(f);
        }
        if (base != null) {
            // the search schema appends basePsoID, in its own namespace, after the open content
            Element basePsoId = r.doc.createElementNS(SpmlVersion.V2_SEARCH_NAMESPACE, SEARCH_PREFIX + ":basePsoID");
            basePsoId.setAttribute("ID", base.value());
            if (targetId != null) {
                basePsoId.setAttribute("targetID", targetId);
            }
            query.appendChild(basePsoId);
        }
        r.root.appendChild(query);
        return page(send(r, "searchResponse"), attributes);
    }

    /**
     * Fetches the next page of an SPML 2.0 search.
     *
     * @param iteratorId the iterator of the previous page
     * @return the page
     * @throws ConnectorException if the request failed, for example for an unknown iterator
     */
    public SpmlPage iterate(String iteratorId) throws ConnectorException {
        Request r = iteratorRequest("iterateRequest", iteratorId);
        return page(send(r, "iterateResponse"), Set.of());
    }

    /**
     * Releases the iterator of an SPML 2.0 search.
     *
     * @param iteratorId the iterator
     * @throws ConnectorException if the request failed
     */
    public void closeIterator(String iteratorId) throws ConnectorException {
        send(iteratorRequest("closeIteratorRequest", iteratorId), "closeIteratorResponse");
    }

    private Request iteratorRequest(String name, String iteratorId) throws ConnectorException {
        if (version == SpmlVersion.V1) {
            throw new ConnectorException(ErrorCode.UNSUPPORTED_OPERATION, "SPML 1.0 has no search iterators");
        }
        Request r = new Request(SpmlVersion.V2_SEARCH_NAMESPACE, SEARCH_PREFIX, name);
        Element iterator = r.doc.createElementNS(SpmlVersion.V2_SEARCH_NAMESPACE, SEARCH_PREFIX + ":iterator");
        iterator.setAttribute("ID", iteratorId);
        r.root.appendChild(iterator);
        return r;
    }

    private SpmlPage page(Element response, Set<String> attributes) throws ConnectorException {
        List<ConnectorObject> objects = new ArrayList<>();
        for (Element pso : Xml.children(response, null, "pso")) {
            Optional<ConnectorObject> object = readPso(pso, IdentifierType.GENERIC);
            object.ifPresent(o -> objects.add(AttributeProjection.project(o, attributes)));
        }
        String iterator = Xml.child(response, null, "iterator").map(i -> i.getAttribute("ID"))
                .filter(s -> !s.isEmpty()).orElse(null);
        return new SpmlPage(objects, iterator);
    }

    /**
     * Tests the connection: SPML 1.0 sends a {@code schemaRequest}, SPML 2.0 a
     * {@code listTargetsRequest}.
     *
     * @throws ConnectorException if the request failed
     */
    public void test() throws ConnectorException {
        if (version == SpmlVersion.V1) {
            send(new Request("schemaRequest"), "schemaResponse");
        } else {
            send(new Request("listTargetsRequest"), "listTargetsResponse");
        }
    }

    /**
     * Sends a request and checks the result. Subclasses may use it for requests of other
     * capabilities.
     *
     * @param request          the request element
     * @param expectedResponse the local name of the expected response element
     * @return the response element
     * @throws ConnectorException if the request failed, the response is pending, or it is not
     *                            the expected response
     */
    protected Element call(Element request, String expectedResponse) throws ConnectorException {
        Element response = soap.call(soapAction, request);
        String name = Xml.localName(response);
        String operation = Xml.localName(request);
        if (!name.equals(expectedResponse)) {
            throw new ConnectorException(ErrorCode.OTHER,
                    "unexpected SPML response to " + operation + ": " + name + " instead of " + expectedResponse);
        }
        String status = version == SpmlVersion.V1
                ? response.getAttribute("result")
                : response.getAttribute("status");
        String outcome = status.substring(status.lastIndexOf('#') + 1).strip().toLowerCase(Locale.ROOT);
        switch (outcome) {
            case "success" -> {
                return response;
            }
            case "pending" -> throw new ConnectorException(ErrorCode.UNSUPPORTED_OPERATION,
                    "asynchronous SPML execution is not supported (" + operation + " is pending)");
            default -> {
                String error = response.hasAttribute("error") ? response.getAttribute("error") : null;
                if (error != null && error.endsWith("customError") && !response.getAttribute("customError").isBlank()) {
                    error = response.getAttribute("customError");
                }
                List<Element> messages = Xml.children(response, null, "errorMessage");
                String message = messages.isEmpty() ? null : String.join("; ", messages.stream().map(Xml::text).toList());
                if (outcome.isEmpty() && error == null && message == null) {
                    throw new ConnectorException(ErrorCode.OTHER, operation + " failed: the response has no status");
                }
                throw SpmlErrorMapper.map(operation, error, message);
            }
        }
    }

    private Element send(Request r, String expectedResponse) throws ConnectorException {
        return call(r.root, expectedResponse);
    }

    private String dsml() {
        return version.dsmlNamespace();
    }

    /** SPML 1.0 declares {@code attr} and {@code modification} in its own namespace, SPML 2.0 in DSML's. */
    private Element data(Document doc, String localName, String name, List<Object> values) throws ConnectorException {
        return version == SpmlVersion.V1
                ? Dsml.valued(doc, version.namespace(), PREFIX + ":" + localName, dsml(), name, values)
                : Dsml.valued(doc, dsml(), Dsml.PREFIX + ":" + localName, dsml(), name, values);
    }

    private Element psoId(Document doc, String name, String id) {
        Element e = doc.createElementNS(version.namespace(), PREFIX + ":" + name);
        e.setAttribute("ID", id);
        if (targetId != null) {
            e.setAttribute("targetID", targetId);
        }
        return e;
    }

    private Element v1Identifier(Document doc, String name, Identifier identifier) {
        Element e = doc.createElementNS(version.namespace(), PREFIX + ":" + name);
        e.setAttribute("type", v1IdentifierType != null
                ? v1IdentifierType : V1_IDENTIFIER_TYPE_PREFIX + V1_TYPES.get(identifier.type()));
        Element id = doc.createElementNS(version.namespace(), PREFIX + ":id");
        id.setTextContent(identifier.value());
        e.appendChild(id);
        return e;
    }

    private Optional<Identifier> readV1Identifier(Element identifier) {
        Optional<String> id = Xml.child(identifier, null, "id").map(Xml::text).map(String::strip)
                .filter(s -> !s.isEmpty());
        if (id.isEmpty()) {
            return Optional.empty();
        }
        String type = identifier.getAttribute("type");
        String fragment = type.substring(type.lastIndexOf('#') + 1);
        IdentifierType t = V1_TYPES.entrySet().stream().filter(e -> e.getValue().equalsIgnoreCase(fragment))
                .map(Map.Entry::getKey).findFirst().orElse(IdentifierType.GENERIC);
        return Optional.of(new Identifier(id.get(), t));
    }

    private Optional<ConnectorObject> readPso(Element pso, IdentifierType type) throws ConnectorException {
        String id = Xml.child(pso, null, "psoID").map(p -> p.getAttribute("ID")).orElse("");
        if (id.isEmpty()) {
            return Optional.empty();
        }
        Optional<Element> data = Xml.child(pso, null, "data");
        List<Attribute> attrs = data.isPresent() ? Dsml.attributes(data.get()) : List.of();
        return Optional.of(new ConnectorObject(null, new Identifier(id, type), attrs));
    }

    /** Closes the SOAP client. */
    @Override
    public void close() {
        soap.close();
    }

    /** A request element in its own document. */
    private final class Request {

        final Document doc = Xml.newDocument();
        final Element root;

        Request(String localName) {
            this(version.namespace(), PREFIX, localName);
        }

        Request(String namespace, String prefix, String localName) {
            root = Xml.element(doc, namespace, prefix + ":" + localName);
            if (!namespace.equals(version.namespace())) {
                Xml.declareNamespace(root, PREFIX, version.namespace());
            }
            Xml.declareNamespace(root, Dsml.PREFIX, dsml());
            doc.appendChild(root);
            root.setAttribute("requestID", UUID.randomUUID().toString());
            if (version == SpmlVersion.V2) {
                root.setAttribute("executionMode", "synchronous");
            }
        }

        Element core(String localName) {
            return doc.createElementNS(version.namespace(), PREFIX + ":" + localName);
        }
    }
}
