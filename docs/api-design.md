# DirX Identity Connector SDK – API Design

Status: draft v1 · Java 21 · License: AGPL-3.0-only

## 1. Goals

* Let customers write a provisioning connector for DirX Identity in plain Java,
  **without** depending on any DirX Identity internal library.
* Keep the core API **dependency-free** (JDK only), small and stable.
* Make connectors testable outside DirX Identity (unit tests, contract test kit,
  standalone runner).
* Offer optional helper modules for the most common target types
  (REST/JSON, SCIM 2.0, JDBC).

Non-goals for v1: event/change listening (sync), reconciliation scheduling,
UI/configuration editors, migration of existing DirX Identity connectors.

## 2. Modules and coordinates

| Module (artifactId) | Package | Dependencies |
|---|---|---|
| `dirx-dxi-connector-sdk-api` | `solutions.dirx.identity.connector.sdk.api[.model\|.config\|.spi]` | JDK only |
| `dirx-dxi-connector-sdk-test` | `solutions.dirx.identity.connector.sdk.test` | api, JUnit 5 (API) |
| `dirx-dxi-connector-sdk-rest` | `solutions.dirx.identity.connector.sdk.rest` | api, `java.net.http`, Jackson |
| `dirx-dxi-connector-sdk-scim` | `solutions.dirx.identity.connector.sdk.scim` | api, rest |
| `dirx-dxi-connector-sdk-jdbc` | `solutions.dirx.identity.connector.sdk.jdbc` | api, `java.sql` |
| `dirx-dxi-connector-sdk-flat` | `solutions.dirx.identity.connector.sdk.flat` | api, Jackson; optional projection between the structured model and flat names (section 5) |
| `dirx-dxi-connector-sdk-soap` | `solutions.dirx.identity.connector.sdk.soap` | api, rest, `java.xml` |
| `dirx-dxi-connector-sdk-spml` | `solutions.dirx.identity.connector.sdk.spml` | api, soap |
| `dirx-dxi-connector-sdk-bom` | – | BOM aligning all module versions |

groupId: `solutions.dirx.identity`. All public types live below
`solutions.dirx.identity.connector.sdk`. This rule is enforced by a build check.

## 3. Lifecycle and threading

```java
public interface Connector extends AutoCloseable {
    void init(ConnectorContext context) throws ConnectorException;
    @Override void close();
}
```

* The host creates the connector through its **public no-arg constructor**. It then
  calls `init` exactly once, followed by any number of operations, and finally `close`.
* **One instance is used by one thread at a time.** A multi-threaded host,
  DirX Identity included, creates one instance per worker thread. Connectors therefore do
  not need internal synchronization. Expensive resources such as HTTP clients and
  connection pools can be shared through static, thread-safe holders if needed.
* `init` must fail fast on invalid configuration, using `ErrorCode.CONFIGURATION`.
  It must throw `RetryableConnectorException` if the target is only temporarily
  unreachable.

## 4. Operations (capability interfaces)

A connector implements only the operations it supports. The host discovers
capabilities via `instanceof`. Unsupported operations surface as
`ErrorCode.UNSUPPORTED_OPERATION`.

| Interface | Method | Notes |
|---|---|---|
| `CreateOp` | `CreateResult create(CreateRequest r)` | returns the final identifier, plus optional generated attributes |
| `UpdateOp` | `UpdateResult update(UpdateRequest r)` | attribute-level modifications; may return a new identifier (rename) |
| `DeleteOp` | `void delete(DeleteRequest r)` | |
| `SearchOp` | `SearchResult search(SearchRequest r, ResultHandler h)` | streaming via handler, optional paging |
| `SchemaOp` | `Schema schema()` | optional schema discovery |
| `TestOp` | `void test()` | connectivity check used by "test connection" |
| `ActionOp` | `ActionResult execute(ActionRequest r)` | named target action, e.g. a stored procedure; SPML `extendedRequest`; since 2.1 |

The request and result types are immutable records. New optional fields can be added in
minor versions without breaking implementors.

```java
record CreateRequest(String objectType, Identifier identifier,
                     List<Attribute> attributes, OperationOptions options) {}
record UpdateRequest(String objectType, Identifier identifier,
                     List<Modification> modifications, OperationOptions options) {}
record DeleteRequest(String objectType, Identifier identifier, OperationOptions options) {}
record SearchRequest(String objectType, Identifier base, SearchScope scope,
                     SearchFilter filter /* null = all */,
                     Set<String> attributesToGet /* empty = default set */,
                     int pageSize /* 0 = unpaged */, String pageCookie,
                     OperationOptions options) {}
```

`ResultHandler.handle(ConnectorObject)` returns `false` to stop the search early.
`SearchResult` carries an optional `nextPageCookie` (`null` means no more pages).

Password changes are ordinary `REPLACE` modifications of an attribute whose values are
`SecretValue`s. Batch requests are split by the host into single operations, so
connectors need not implement batching.

## 5. Data model (`...api.model`)

The model is protocol-neutral and structured ([ADR 0001](adr/0001-structured-attribute-model.md)).
RFC 7643 and RFC 7644 define the meaning of values, paths, filters and modifications, not their
representation; each connector maps the model to its target (SCIM resources, SQL columns and
child tables, CSV columns, JSON).

* **`Identifier(String value, IdentifierType type)`**: the identifier of an object in
  the target. `IdentifierType` is one of `DN, GUID, URN, EMAIL, OID, GENERIC`.
* **`Attribute(String name, List<Object> values)`**
  * Scalar values are `String`, `byte[]`, `Boolean`, `Integer`, `Long`, `BigDecimal`,
    `Instant` and `SecretValue`. The structured value is `ComplexValue`.
  * Names are simple (`title`) or qualified with a schema URN
    (`urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:department`). Name comparison
    is case-insensitive.
  * Helpers: `Attribute.of(name, values...)`, `first()`, `firstString()`, `strings()`, `isEmpty()`.
* **`ComplexValue(List<Attribute> attributes)`**: named sub-attributes (`name = {givenName,
  familyName}`, one element of `emails`). Equality is structural: names case-insensitive, order
  of sub-attributes ignored. A `ComplexValue` never contains a `SecretValue`. Nesting is allowed
  by the type; connectors reject depths their target cannot store with `INVALID_REQUEST`.
* **`AttributePath(String attribute, SearchFilter selector, String subAttribute)`**: the RFC 7644
  path notation `attr`, `attr.sub`, `attr[filter]`, `attr[filter].sub`, each with an optional
  URN prefix. `AttributePath.parse` rejects other forms. A selector is allowed on multi-valued
  attributes only; on a multi-valued scalar its leaves name `value`.
* **`Modification(Operation operation, AttributePath path, List<Object> values)`**
  * `Operation` is one of `ADD`, `REPLACE`, `REMOVE` with RFC 7644 section 3.5.2 semantics.
    ADD and REPLACE need values; REMOVE takes none.
  * `Modification.removeValues(attribute, values...)` removes specific values through a
    selector (`roles[value eq "a"]`, `emails[type eq "work" and value eq "x"]`).
  * The modifications of an update apply in order and atomically. ADD of a value that is already
    present and REMOVE with a selector that matches nothing change nothing. REPLACE or ADD with a
    selector that matches nothing fails with `NO_SUCH_ATTRIBUTE`.
  * `ModificationApplier.apply(object, modifications, objectClass)` implements the rules for
    connectors without native partial updates, including the `primary` reset and mutability
    checks.
* **`ConnectorObject(String objectType, Identifier identifier, List<Attribute> attributes)`**
  * Provides case-insensitive `attribute(name)` lookup and a builder.
* **`SearchFilter`**: a sealed AST.
  * Node types: `And`, `Or`, `Not`, `Equals`, `NotEquals`, `Present`,
    `Substring(initial, any[], final)`, `GreaterThan`, `GreaterOrEqual`, `LessThan`,
    `LessOrEqual`, `Approx`, and `ElementMatch(attribute, condition)` (one element of a
    multi-valued complex attribute satisfies the whole condition).
  * Comparison values are typed scalars. Leaves name `attr` or `attr.sub`; a comparison on a
    multi-valued attribute is true if any value satisfies it.
  * The `Filters` factory builds filters, and `SearchFilter.toLdapString()` renders them
    for debugging.
  * Connectors translate filters with Java 21 pattern-matching `switch`, or with
    `FilterTranslator<T>` for reuse. `FilterEvaluator.matches(filter, object, objectClass)`
    evaluates them locally with the shared matching rules (strings case-insensitive unless
    `caseExact`, numbers by value).
* **`SearchScope`**: one of `OBJECT`, `ONE_LEVEL`, `SUBTREE`.
* **`OperationOptions`**: a case-insensitive, read-only multi-value map of per-request
  options supplied by the host, such as `pagesize`, `sortattribute` and `sortorder`.
* **`SearchRequest.attributesToGet`** holds `attr` or `attr.sub`. `attr.sub` returns `attr` as a
  `ComplexValue` with only the requested sub-attributes; `AttributeProjection` implements this.
* **`Schema` / `ObjectClassInfo` / `AttributeInfo`**: the result of schema discovery.
  `AttributeInfo` carries name, type (including `DECIMAL`, `DATE_TIME` and `COMPLEX`),
  multi-valued, required, creatable, updatable and readable flags, the sub-attributes of a
  complex attribute, canonical values and `caseExact`.
* **`ValueConversion`** converts a value to the type of an `AttributeInfo` (for example the string
  `"true"` to `Boolean.TRUE`, a scalar to `{value}` for a complex attribute with a `value`
  sub-attribute). Connectors call it with their target schema; failures are `SCHEMA_VIOLATION`
  without the value in the message.
* **`StructureCheck`** rejects structured input with `INVALID_REQUEST` in connectors whose target
  stores only scalars.

Hosts with flat attribute names, such as the DirX Identity adapter, and connectors with flat
storage, such as CSV files, use the optional `flat` module. It translates names like
`name.givenName`, `emails@work` and `active{b}` to and from the structured model and reproduces
DSML update semantics with the current object. Connector modules do not depend on it.

## 6. Configuration and secrets (`...api.config`)

`ConnectorContext` provides:

```java
String instanceName();
ConnectorConfiguration configuration();
System.Logger logger(Class<?> c);     // routed by the host to its logging system
```

`ConnectorConfiguration` provides:

* Typed access to properties:
  * `Optional<String> get(name)`, `String require(name)`
  * `int getInt(name, def)`, `boolean getBoolean(name, def)`, `Duration getDuration(name, def)`
  * `List<String> getList(name)` for multi-value properties
  * `Optional<SecretValue> getSecret(name)`
  * `Set<String> names()`
* `ConnectionSettings connection()`: the standard endpoint settings. These are `url`,
  `server`, `port`, `user`, `password` (a `SecretValue`), `ssl`, `keyStore*` and `trustStore*`.

`SecretValue` (package `...api.model`, because secrets also appear as attribute values):

* `toString()` always returns `****`.
* `reveal()` returns the clear text, and `clear()` wipes it.
* The host decrypts secrets **before** handing them to the connector. A connector never
  sees host-specific encryption formats.
* Secrets in arbitrary properties are resolved by the host through the
  `spi.SecretResolver` hook.

`MapConnectorConfiguration` is a simple map-backed implementation for tests and
standalone use.

## 7. Errors

* `ConnectorException(ErrorCode code, String message, Throwable cause)` is a checked
  exception.
* `RetryableConnectorException extends ConnectorException` marks a temporary failure.
  The host may retry the operation later.

`ErrorCode` values:

* `ALREADY_EXISTS`, `NOT_FOUND`
* `ATTRIBUTE_OR_VALUE_EXISTS`, `NO_SUCH_ATTRIBUTE`, `SCHEMA_VIOLATION`
* `INVALID_REQUEST`, `UNSUPPORTED_OPERATION`
* `INVALID_CREDENTIALS`, `PERMISSION_DENIED`
* `CONNECTION_FAILED`, `TIMEOUT`, `CONFIGURATION`, `OTHER`

## 8. Discovery and metadata (`...api.spi`)

* Connectors are registered through `ServiceLoader`, in
  `META-INF/services/solutions.dirx.identity.connector.sdk.api.Connector`.
* Each connector is annotated with
  `@ConnectorInfo(name, version, displayName, description, objectTypes)`.
* `ConnectorRegistry` lists the available connectors and finds one by `name` or class
  name, without instantiating anything. It returns `ConnectorRegistry.Descriptor` records;
  `Descriptor.newInstance()` creates the connector.
* `SecretResolver` is a host-side SPI for resolving encrypted property values.

## 9. Compatibility rules

* The SDK uses semantic versioning. The `api` module keeps binary compatibility within a
  major version.
* Capability interfaces are never changed incompatibly. New capabilities are added as
  new interfaces.
* Records only receive new components together with a compatible secondary constructor.
* Before the first 1.x release, the `api` module may still change incompatibly (ADR 0001). The
  structured model replaced `DELETE` with values by `REMOVE` with selectors, attribute names
  by `AttributePath` in `Modification`, and untyped by typed filter values.
