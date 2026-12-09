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

package solutions.dirx.identity.connector.sdk.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import solutions.dirx.identity.connector.sdk.api.Connector;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.CreateOp;
import solutions.dirx.identity.connector.sdk.api.CreateRequest;
import solutions.dirx.identity.connector.sdk.api.CreateResult;
import solutions.dirx.identity.connector.sdk.api.DeleteOp;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.SchemaOp;
import solutions.dirx.identity.connector.sdk.api.SearchOp;
import solutions.dirx.identity.connector.sdk.api.SearchRequest;
import solutions.dirx.identity.connector.sdk.api.SearchResult;
import solutions.dirx.identity.connector.sdk.api.TestOp;
import solutions.dirx.identity.connector.sdk.api.UpdateOp;
import solutions.dirx.identity.connector.sdk.api.config.ConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.ComplexValue;
import solutions.dirx.identity.connector.sdk.api.model.ConnectorObject;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.api.model.ModificationApplier;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeInfo;
import solutions.dirx.identity.connector.sdk.api.model.Schema.AttributeType;
import solutions.dirx.identity.connector.sdk.api.model.Schema.ObjectClassInfo;
import solutions.dirx.identity.connector.sdk.api.model.SearchFilter;
import solutions.dirx.identity.connector.sdk.api.model.SecretValue;
import solutions.dirx.identity.connector.sdk.api.model.ValueConversion;

/**
 * Contract tests every connector should pass. Extend this class in your test sources and
 * implement the abstract methods:
 *
 * <pre>{@code
 * class MyConnectorContractTest extends ConnectorContractTests {
 *     protected Connector newConnector() { return new MyConnector(); }
 *     protected ConnectorConfiguration configuration() { return MapConnectorConfiguration.of(Map.of(...)); }
 *     protected String objectType() { return "user"; }
 *     protected CreateRequest newObject(String suffix) {
 *         return new CreateRequest("user", Identifier.of("test-" + suffix),
 *                 List.of(Attribute.of("mail", suffix + "@example.com")));
 *     }
 * }
 * }</pre>
 *
 * <p>Tests for operations the connector does not implement are skipped. The tests create
 * objects with unique identifiers and delete them afterwards, so they can also run against
 * a real test system.
 */
public abstract class ConnectorContractTests {

    private @Nullable ConnectorTestKit kit;
    private final List<Identifier> created = new ArrayList<>();

    public ConnectorContractTests() {
    }

    /**
     * Creates a new, uninitialized connector instance.
     *
     * @return the connector
     */
    protected abstract Connector newConnector();

    /**
     * Returns the configuration for the connector under test.
     *
     * @return the configuration
     */
    protected abstract ConnectorConfiguration configuration();

    /**
     * Returns the object type used by the tests.
     *
     * @return the object type
     */
    protected abstract String objectType();

    /**
     * Returns a request that creates a new, valid object. Each suffix must lead to a distinct
     * object, for example by appending it to the identifier and unique attributes.
     *
     * @param suffix a unique suffix
     * @return the request
     */
    protected abstract CreateRequest newObject(String suffix);

    /**
     * Returns a modification applied by the update tests. Use a single-valued
     * {@link Modification.Operation#REPLACE REPLACE} of an attribute the target returns on read.
     *
     * @return the modification, or {@code null} to skip the update tests
     */
    protected @Nullable Modification sampleModification() {
        return null;
    }

    /**
     * Returns a filter that matches the object created by {@link #newObject(String)}, used by
     * the filter test.
     *
     * @param request the create request
     * @return the filter, or {@code null} to skip the filter test
     */
    protected @Nullable SearchFilter filterMatching(CreateRequest request) {
        return null;
    }

    /**
     * Returns a valid request for an object that does not match the given filter.
     *
     * @param request the matching request
     * @param filter the filter returned by {@link #filterMatching(CreateRequest)}
     * @param suffix a unique suffix for the nonmatching object
     * @return the request, or {@code null} to skip the nonmatching-object assertion
     */
    protected @Nullable CreateRequest nonMatchingObject(CreateRequest request, SearchFilter filter, String suffix) {
        return null;
    }

    /**
     * Returns the names of the attributes that the tests compare after create. By default,
     * these are all attributes of the create request that do not contain secrets.
     *
     * @param request the create request
     * @return the attribute names
     */
    protected List<String> verifiedAttributes(CreateRequest request) {
        return request.attributes().stream()
                .filter(a -> a.values().stream().noneMatch(SecretValue.class::isInstance))
                .map(Attribute::name)
                .toList();
    }

    /**
     * Returns the page size used by the paging test.
     *
     * @return the page size, at least 1
     */
    protected int pageSize() {
        return 2;
    }

    /**
     * Indicates whether the connector supports paging.
     *
     * @return {@code true} to enforce page limits and continuation cookies
     */
    protected boolean supportsPaging() {
        return false;
    }

    /**
     * Returns the kit driving the connector under test. Available in the test methods of
     * subclasses.
     *
     * @return the kit
     */
    protected final ConnectorTestKit kit() {
        return kit;
    }

    @BeforeEach
    void openConnector() throws ConnectorException {
        kit = ConnectorTestKit.open(newConnector(), configuration());
    }

    @AfterEach
    void cleanUpAndClose() {
        if (kit == null) {
            return;
        }
        try {
            if (kit.supports(DeleteOp.class)) {
                for (Identifier id : created) {
                    try {
                        kit.delete(objectType(), id);
                    } catch (ConnectorException e) {
                        // already deleted by the test
                    }
                }
            }
        } finally {
            created.clear();
            kit.close();
        }
    }

    @Test
    void closeCanBeCalledTwice() throws ConnectorException {
        Connector connector = newConnector();
        connector.init(new TestConnectorContext("close-test", configuration()));
        connector.close();
        connector.close();
    }

    @Test
    void testOperationSucceeds() throws ConnectorException {
        assumeTrue(kit.supports(TestOp.class), "TestOp not implemented");
        kit.test();
    }

    @Test
    void schemaIsAvailable() throws ConnectorException {
        assumeTrue(kit.supports(SchemaOp.class), "SchemaOp not implemented");
        assertNotNull(kit.schema(), "schema()");
    }

    @Test
    void createdObjectCanBeRead() throws ConnectorException {
        assumeCapabilities(CreateOp.class, SearchOp.class);
        CreateRequest request = newObject(suffix());
        Identifier id = create(request);
        ConnectorObject object = kit.read(objectType(), id)
                .orElseGet(() -> fail("Created object " + id + " not found"));
        for (String name : verifiedAttributes(request)) {
            List<String> expected = request.attribute(name).map(Attribute::strings).orElse(List.of());
            List<String> actual = object.attribute(name).map(Attribute::strings).orElse(List.of());
            assertEquals(lower(expected), lower(actual), "values of " + name);
        }
    }

    @Test
    void createOfExistingObjectFailsWithAlreadyExists() throws ConnectorException {
        assumeCapabilities(CreateOp.class);
        CreateRequest request = newObject(suffix());
        assumeTrue(request.identifier() != null, "target assigns identifiers");
        create(request);
        assertErrorCode(ErrorCode.ALREADY_EXISTS, () -> kit.create(request));
    }

    @Test
    void updatedValueCanBeRead() throws ConnectorException {
        assumeCapabilities(CreateOp.class, UpdateOp.class, SearchOp.class);
        Modification mod = sampleModification();
        assumeTrue(mod != null, "no sample modification");
        Identifier id = create(newObject(suffix()));
        Identifier current = Optional.ofNullable(kit.update(objectType(), id, mod).identifier()).orElse(id);
        replaceCreated(id, current);
        ConnectorObject object = kit.read(objectType(), current)
                .orElseGet(() -> fail("Updated object " + current + " not found"));
        String name = mod.path().attribute();
        String sub = mod.path().subAttribute();
        List<Object> values = object.attribute(name).map(Attribute::values).orElse(List.of());
        if (sub != null) {
            values = values.stream()
                    .flatMap(v -> v instanceof ComplexValue c ? c.attribute(sub).stream() : Stream.empty())
                    .flatMap(a -> a.values().stream())
                    .toList();
        }
        List<String> actual = lower(values.stream().map(ValueConversion::toText).toList());
        List<String> modValues = lower(mod.values().stream().map(ValueConversion::toText).toList());
        switch (mod.operation()) {
            case REPLACE -> assertEquals(modValues, actual, "values of " + name);
            case ADD -> assertTrue(actual.containsAll(modValues), "added values missing from " + name);
            case REMOVE -> {
                if (!mod.path().hasSelector()) {
                    assertTrue(actual.isEmpty(), "expected " + name + " to be removed");
                }
            }
        }
    }

    @Test
    void updateOfMissingObjectFailsWithNotFound() {
        assumeCapabilities(UpdateOp.class);
        Modification mod = sampleModification();
        assumeTrue(mod != null, "no sample modification");
        assertErrorCode(ErrorCode.NOT_FOUND, () -> kit.update(objectType(), missingIdentifier(), mod));
    }

    @Test
    void deletedObjectIsGone() throws ConnectorException {
        assumeCapabilities(CreateOp.class, DeleteOp.class, SearchOp.class);
        Identifier id = create(newObject(suffix()));
        kit.delete(objectType(), id);
        created.remove(id);
        assertTrue(kit.read(objectType(), id).isEmpty(), "object still exists after delete");
    }

    @Test
    void deleteOfMissingObjectFailsWithNotFound() {
        assumeCapabilities(DeleteOp.class);
        assertErrorCode(ErrorCode.NOT_FOUND, () -> kit.delete(objectType(), missingIdentifier()));
    }

    @Test
    void readOfMissingObjectIsEmpty() throws ConnectorException {
        assumeCapabilities(SearchOp.class);
        assertTrue(kit.read(objectType(), missingIdentifier()).isEmpty());
    }

    @Test
    void pagedSearchReturnsAllObjects() throws ConnectorException {
        assumeCapabilities(CreateOp.class, SearchOp.class);
        int count = pageSize() * 2 + 1;
        List<Identifier> ids = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            ids.add(create(newObject(suffix())));
        }
        SearchRequest firstRequest = SearchRequest.of(objectType(), null).withPage(pageSize(), null);
        List<ConnectorObject> firstPage = new ArrayList<>();
        SearchResult firstResult = ((SearchOp) kit.connector()).search(firstRequest, o -> {
            firstPage.add(o);
            return true;
        });
        assertNotNull(firstResult, "search returned null SearchResult");
        if (supportsPaging()) {
            assertTrue(firstPage.size() <= pageSize(), "first page exceeded pageSize");
            assertTrue(firstResult.hasMorePages(), "paged search returned all objects on the first page");
        }

        List<ConnectorObject> all = new ArrayList<>(firstPage);
        String cookie = firstResult.nextPageCookie();
        while (cookie != null) {
            List<ConnectorObject> page = new ArrayList<>();
            SearchResult res = ((SearchOp) kit.connector()).search(
                    firstRequest.withPage(pageSize(), cookie), o -> {
                        page.add(o);
                        return true;
                    });
            assertNotNull(res, "paged search returned null SearchResult");
            if (supportsPaging()) {
                assertTrue(page.size() <= pageSize(), "page exceeded pageSize");
            }
            all.addAll(page);
            String nextCookie = res.nextPageCookie();
            assertFalse(cookie.equals(nextCookie), "paged search returned the same page cookie twice: " + cookie);
            cookie = nextCookie;
        }
        List<String> found = all.stream()
                .map(o -> o.identifier().value().toLowerCase(Locale.ROOT))
                .toList();
        for (Identifier id : ids) {
            assertTrue(found.contains(id.value().toLowerCase(Locale.ROOT)), "paged search misses " + id);
        }
        assertEquals(found.size(), found.stream().distinct().count(), "paged search returned duplicates");
    }

    @Test
    void searchHandlerCanStopEarly() throws ConnectorException {
        assumeCapabilities(CreateOp.class, SearchOp.class);
        create(newObject(suffix()));
        create(newObject(suffix()));
        int[] calls = {0};
        ((SearchOp) kit.connector()).search(SearchRequest.of(objectType(), null), o -> {
            calls[0]++;
            return false;
        });
        assertEquals(1, calls[0], "handler called after it returned false");
    }

    @Test
    void filterFindsCreatedObject() throws ConnectorException {
        assumeCapabilities(CreateOp.class, SearchOp.class);
        CreateRequest request = newObject(suffix());
        SearchFilter filter = filterMatching(request);
        assumeTrue(filter != null, "no filter for the filter test");
        Identifier id = create(request);
        CreateRequest nonMatching = nonMatchingObject(request, filter, suffix());
        Identifier other = nonMatching == null ? null : create(nonMatching);
        List<ConnectorObject> hits = kit.search(objectType(), filter);
        assertTrue(hits.stream().anyMatch(o -> o.identifier().value().equalsIgnoreCase(id.value())),
                "filter " + filter.toLdapString() + " does not find " + id);
        if (other != null) {
            assertFalse(hits.stream().anyMatch(o -> o.identifier().value().equalsIgnoreCase(other.value())),
                    "filter " + filter.toLdapString() + " unexpectedly matched " + other);
        }
    }

    /**
     * Returns the schema fixture of the structured-attribute tests: {@code name} (single-valued
     * complex with {@code givenName} and {@code familyName}), {@code emails} (multi-valued complex
     * with {@code value}, {@code type} and boolean {@code primary}) and {@code roles}
     * (multi-valued string). A connector runs these tests if its schema declares {@code name},
     * {@code emails} and {@code roles} for {@link #objectType()} like this fixture, see
     * {@link #supportsStructuredAttributes()}.
     *
     * @param objectType the object type
     * @return the object class
     */
    public static ObjectClassInfo structuredSchema(String objectType) {
        return ObjectClassInfo.of(objectType,
                AttributeInfo.complex("name", AttributeInfo.of("givenName", AttributeType.STRING),
                        AttributeInfo.of("familyName", AttributeType.STRING)),
                AttributeInfo.complex("emails", AttributeInfo.of("value", AttributeType.STRING),
                        AttributeInfo.of("type", AttributeType.STRING),
                        AttributeInfo.of("primary", AttributeType.BOOLEAN)).asMultiValued(),
                AttributeInfo.of("roles", AttributeType.STRING).asMultiValued());
    }

    /**
     * Tells whether the structured-attribute tests run: by default, if the connector's schema
     * declares the complex attributes {@code name} and {@code emails} and the multi-valued
     * attribute {@code roles} of {@link #structuredSchema(String)} for {@link #objectType()}.
     *
     * @return {@code true} to run the tests
     * @throws ConnectorException if the schema cannot be read
     */
    protected boolean supportsStructuredAttributes() throws ConnectorException {
        if (!kit.supports(SchemaOp.class)) {
            return false;
        }
        Optional<ObjectClassInfo> oc = kit.schema().objectClass(objectType());
        return oc.isPresent()
                && oc.get().attribute("name").map(AttributeInfo::isComplex).orElse(false)
                && oc.get().attribute("emails").map(a -> a.isComplex() && a.multiValued()).orElse(false)
                && oc.get().attribute("roles").map(AttributeInfo::multiValued).orElse(false);
    }

    /**
     * Returns the structured attributes added to {@link #newObject(String)} by the
     * structured-attribute tests. The tests expect exactly these values: two emails (one
     * {@code work} with {@code primary=true}, one {@code home}), a name and two roles.
     *
     * @param suffix the unique suffix of the object
     * @return the attributes
     */
    protected List<Attribute> structuredAttributes(String suffix) {
        return List.of(
                Attribute.of("name", ComplexValue.of("givenName", "Barbara", "familyName", "Jensen")),
                new Attribute("emails", List.of(
                        ComplexValue.of("value", "work-" + suffix + "@example.com", "type", "work", "primary", true),
                        ComplexValue.of("value", "home-" + suffix + "@example.com", "type", "home"))),
                new Attribute("roles", List.of("admin", "user")));
    }

    @Test
    void structuredMultiValuedScalar() throws ConnectorException {
        assertStructuredUpdate(Modification.add("roles", "auditor", "admin"));
        assertStructuredUpdate(Modification.replace("roles", "auditor"));
        assertStructuredUpdate(Modification.remove("roles"));
        assertStructuredUpdate(Modification.replace("roles[value eq \"admin\"]", "owner"));
        assertStructuredUpdate(Modification.removeValues("roles", "admin"));
        assertStructuredUpdate(Modification.removeValues("roles", "nobody"));
        assertStructuredFailure(ErrorCode.NO_SUCH_ATTRIBUTE, Modification.replace("roles[value eq \"nobody\"]", "x"));
        assertStructuredFailure(ErrorCode.INVALID_REQUEST, Modification.add("roles[value eq \"admin\"]", "x"));
    }

    @Test
    void structuredSingleValuedComplex() throws ConnectorException {
        assertStructuredUpdate(Modification.add("name", ComplexValue.of("givenName", "Babs")));
        assertStructuredUpdate(Modification.replace("name", ComplexValue.of("familyName", "Smith")));
        assertStructuredUpdate(Modification.remove("name"));
        assertStructuredUpdate(Modification.add("name.givenName", "Babs"));
        assertStructuredUpdate(Modification.replace("name.familyName", "Smith"));
        assertStructuredUpdate(Modification.remove("name.givenName"));
    }

    @Test
    void structuredMultiValuedComplex() throws ConnectorException {
        ComplexValue other = ComplexValue.of("value", "other@example.com", "type", "other");
        assertStructuredUpdate(Modification.add("emails", other));
        assertStructuredUpdate(Modification.replace("emails", other));
        assertStructuredUpdate(Modification.remove("emails"));
        assertStructuredFailure(ErrorCode.INVALID_REQUEST, Modification.replace("emails.value", "x@example.com"));
        assertStructuredFailure(ErrorCode.INVALID_REQUEST, Modification.add("emails.value", "x@example.com"));
        assertStructuredFailure(ErrorCode.INVALID_REQUEST, Modification.remove("emails.value"));
    }

    @Test
    void structuredMultiValuedComplexWithSelector() throws ConnectorException {
        assertStructuredUpdate(Modification.add("emails[type eq \"home\"]", ComplexValue.of("value", "new@example.com")));
        assertStructuredUpdate(Modification.replace("emails[type eq \"home\"]",
                ComplexValue.of("value", "new@example.com", "type", "home")));
        assertStructuredUpdate(Modification.remove("emails[type eq \"home\"]"));
        assertStructuredUpdate(Modification.remove("emails[type eq \"other\"]"));
        assertStructuredUpdate(Modification.replace("emails[type eq \"home\"].value", "new@example.com"));
        assertStructuredUpdate(Modification.add("emails[type eq \"home\"].value", "new@example.com"));
        assertStructuredUpdate(Modification.remove("emails[type eq \"work\"].primary"));
        assertStructuredUpdate(Modification.remove("emails[type eq \"other\"].value"));
        assertStructuredFailure(ErrorCode.NO_SUCH_ATTRIBUTE, Modification.replace("emails[type eq \"other\"]",
                ComplexValue.of("value", "x@example.com")));
        assertStructuredFailure(ErrorCode.NO_SUCH_ATTRIBUTE, Modification.add("emails[type eq \"other\"]",
                ComplexValue.of("value", "x@example.com")));
        assertStructuredFailure(ErrorCode.NO_SUCH_ATTRIBUTE,
                Modification.replace("emails[type eq \"other\"].value", "x@example.com"));
        assertStructuredFailure(ErrorCode.NO_SUCH_ATTRIBUTE,
                Modification.add("emails[type eq \"other\"].value", "x@example.com"));
    }

    @Test
    void structuredPrimaryIsReset() throws ConnectorException {
        assertStructuredUpdate(Modification.replace("emails[type eq \"home\"].primary", true));
    }

    @Test
    void structuredFilterAndProjection() throws ConnectorException {
        assumeStructured();
        String suffix = suffix();
        Identifier id = create(structuredObject(suffix));
        SearchFilter element = new SearchFilter.ElementMatch("emails",
                new SearchFilter.And(List.of(new SearchFilter.Equals("type", "work"),
                        new SearchFilter.Equals("primary", Boolean.TRUE))));
        assertTrue(kit.search(objectType(), element).stream().anyMatch(o -> o.identifier().equals(id)),
                "element filter does not find " + id);
        SearchFilter wrong = new SearchFilter.ElementMatch("emails",
                new SearchFilter.And(List.of(new SearchFilter.Equals("type", "home"),
                        new SearchFilter.Equals("primary", Boolean.TRUE))));
        assertFalse(kit.search(objectType(), wrong).stream().anyMatch(o -> o.identifier().equals(id)),
                "element filter matched across elements of " + id);
        assertTrue(kit.search(objectType(), new SearchFilter.Equals("name.familyName", "Jensen")).stream()
                .anyMatch(o -> o.identifier().equals(id)), "sub-attribute filter does not find " + id);
        List<ConnectorObject> hits = new ArrayList<>();
        ((SearchOp) kit.connector()).search(SearchRequest.read(objectType(), id)
                .withAttributesToGet(java.util.Set.of("name.givenName")), o -> hits.add(o));
        assertEquals(1, hits.size(), "read of " + id);
        assertEquals(List.of(ComplexValue.of("givenName", "Barbara")),
                hits.getFirst().attribute("name").map(Attribute::values).orElse(List.of()), "projection of name");
        assertTrue(hits.getFirst().attribute("emails").isEmpty(), "projection returned emails");
    }

    private void assumeStructured() throws ConnectorException {
        assumeCapabilities(CreateOp.class, UpdateOp.class, SearchOp.class);
        assumeTrue(supportsStructuredAttributes(), "schema has no structured attributes");
    }

    private CreateRequest structuredObject(String suffix) {
        CreateRequest base = newObject(suffix);
        List<Attribute> attributes = new ArrayList<>(base.attributes());
        attributes.addAll(structuredAttributes(suffix));
        return new CreateRequest(base.objectType(), base.identifier(), attributes, base.options());
    }

    private void assertStructuredUpdate(Modification... modifications) throws ConnectorException {
        assumeStructured();
        Identifier id = create(structuredObject(suffix()));
        ConnectorObject before = kit.read(objectType(), id).orElseGet(() -> fail("Created object " + id + " not found"));
        ObjectClassInfo fixture = structuredSchema(objectType());
        ConnectorObject expected = ModificationApplier.apply(before, List.of(modifications), fixture);
        Identifier current = Optional.ofNullable(kit.update(objectType(), id, modifications).identifier()).orElse(id);
        replaceCreated(id, current);
        ConnectorObject after = kit.read(objectType(), current)
                .orElseGet(() -> fail("Updated object " + current + " not found"));
        for (AttributeInfo attr : fixture.attributes()) {
            assertEquals(normalized(expected, attr), normalized(after, attr),
                    () -> "values of " + attr.name() + " after " + List.of(modifications));
        }
    }

    private void assertStructuredFailure(ErrorCode code, Modification modification) throws ConnectorException {
        assumeStructured();
        Identifier id = create(structuredObject(suffix()));
        ConnectorObject before = kit.read(objectType(), id).orElseGet(() -> fail("Created object " + id + " not found"));
        assertErrorCode(code, () -> kit.update(objectType(), id, modification));
        ConnectorObject after = kit.read(objectType(), id).orElseGet(() -> fail("Object " + id + " not found"));
        for (AttributeInfo attr : structuredSchema(objectType()).attributes()) {
            assertEquals(normalized(before, attr), normalized(after, attr),
                    () -> "failed " + modification + " changed " + attr.name());
        }
    }

    private static List<String> normalized(ConnectorObject object, AttributeInfo attr) throws ConnectorException {
        List<Object> values = object.attribute(attr.name()).map(Attribute::values).orElse(List.of());
        List<String> result = new ArrayList<>();
        for (Object v : ValueConversion.convertAll(attr.name(), values, attr)) {
            result.add(v instanceof ComplexValue cv ? canonical(cv) : ValueConversion.toText(v));
        }
        return result.stream().sorted().toList();
    }

    private static String canonical(ComplexValue value) {
        return value.attributes().stream()
                .map(a -> a.name().toLowerCase(Locale.ROOT) + "=" + a.values().stream()
                        .map(ValueConversion::toText).sorted().toList())
                .sorted()
                .toList()
                .toString();
    }

    /**
     * Returns an identifier of an object that does not exist.
     *
     * @return the identifier
     */
    protected Identifier missingIdentifier() {
        CreateRequest template = newObject("missing-" + suffix());
        return template.identifier() != null ? template.identifier() : Identifier.of("missing-" + suffix());
    }

    /**
     * Creates an object and registers it for deletion after the test.
     *
     * @param request the request
     * @return the identifier of the new object
     * @throws ConnectorException on failure
     */
    protected final Identifier create(CreateRequest request) throws ConnectorException {
        CreateResult result = kit.create(request);
        Identifier id = result.identifier() != null ? result.identifier() : request.identifier();
        assertNotNull(id, "create returned no identifier and the request had none");
        created.add(id);
        return id;
    }

    private void replaceCreated(Identifier oldId, Identifier newId) {
        if (!oldId.equals(newId)) {
            created.remove(oldId);
            created.add(newId);
        }
    }

    private void assumeCapabilities(Class<?>... operations) {
        for (Class<?> op : operations) {
            assumeTrue(kit.supports(op), op.getSimpleName() + " not implemented");
        }
    }

    private static void assertErrorCode(ErrorCode expected, ThrowingCall call) {
        ConnectorException e = assertThrows(ConnectorException.class, call::run);
        assertEquals(expected, e.getErrorCode(), () -> "error code of " + e);
    }

    private static List<String> lower(List<String> values) {
        return values.stream().map(v -> v.toLowerCase(Locale.ROOT)).sorted().toList();
    }

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    @FunctionalInterface
    private interface ThrowingCall {
        void run() throws ConnectorException;
    }
}
