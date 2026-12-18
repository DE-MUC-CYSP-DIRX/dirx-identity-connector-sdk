# Developer guide

This guide explains how to write, test, package and deploy a DirX Identity connector with the
Connector SDK. The formal API contract is in [api-design.md](api-design.md). To use the generic
SCIM or JDBC connector without writing code, see the
[configuration guide](configuration-guide.md).

## 1. How DirX Identity uses your connector

DirX Identity provisions identities, accounts and groups through *connectors*. A Java
real-time workflow uses a connector of type **SDK Connector** to call any connector built
with this SDK:

```
DirX Identity workflow ──► SDK Connector (host adapter) ──► your Connector ──► target system
```

The host adapter translates DirX Identity requests into the SDK model and back.

* An *add*, *modify*, *delete* or *search* request becomes a `CreateRequest`, `UpdateRequest`,
  `DeleteRequest` or `SearchRequest`.
* Your `ConnectorException`s become provisioning errors. Workflows react to them, for example
  by modifying an existing object when a create fails with `ALREADY_EXISTS`.
* Encrypted passwords and other secrets are decrypted before your connector sees them, and they
  are passed as `SecretValue`s.

Your connector depends only on `dirx-dxi-connector-sdk-api`, which DirX Identity provides at
runtime.

## 2. Getting started

1. Copy [`template/`](../template). It builds with Gradle or with Maven.
2. Rename the project, the package and `ExampleConnector`.
3. Update `META-INF/services/solutions.dirx.identity.connector.sdk.api.Connector`.
4. Replace `ExampleClient` with the client of your target system.
5. Run `gradle build` or `mvn verify`.

The [samples](../samples/README.md) show complete connectors for CSV files, a proprietary
REST API, SCIM 2.0 and JDBC.

## 3. Connector lifecycle

```java
@ConnectorInfo(name = "acme", version = "1.0.0", displayName = "ACME HR",
        description = "Provisions ACME HR accounts", objectTypes = {"Account", "Group"})
public class AcmeConnector implements Connector, CreateOp, UpdateOp, DeleteOp, SearchOp, TestOp {
    public AcmeConnector() { }                       // public no-arg constructor
    @Override public void init(ConnectorContext context) throws ConnectorException { /* ... */ }
    @Override public void close() { /* ... */ }      // release resources, never throw
    // operations ...
}
```

* The host calls the constructor, then `init` once, then any number of operations, and
  finally `close`.
* **An instance is never used by two threads at the same time.** The host creates one
  instance per worker thread, so you need no locking inside the instance. You can share
  expensive, thread-safe resources (HTTP clients, connection pools) through static holders,
  keyed by the configuration.
* `init` validates the configuration and connects.
  * Throw `ConnectorException(ErrorCode.CONFIGURATION, ...)` for invalid settings.
  * Throw `RetryableConnectorException` if the target is temporarily unavailable. The host
    then retries later instead of failing the workflow.

### Discovery

DirX Identity finds connectors through `java.util.ServiceLoader`. You need two things:

* The file `META-INF/services/solutions.dirx.identity.connector.sdk.api.Connector` with the fully
  qualified class name. Use one line per connector if a jar contains several.
* The `@ConnectorInfo` annotation. Its `name` is the value an administrator enters as the
  **SDK Connector Name**. Choose a stable, lowercase name, such as `acme-hr`.

## 4. Operations

Implement only the operation interfaces that your target supports. DirX Identity reports
calls to missing operations as "unsupported operation".

| Interface | Implement it to |
|---|---|
| `CreateOp` | create objects. Return the final identifier, for example the generated ID, with `CreateResult.of(id)`. |
| `UpdateOp` | apply attribute modifications. Return `UpdateResult.unchanged()`, or `UpdateResult.renamed(newId)` if the identifier changed. |
| `DeleteOp` | delete objects. |
| `SearchOp` | read and search objects. Stream them to the `ResultHandler`, and return `SearchResult.done()` or `SearchResult.nextPage(cookie)`. |
| `TestOp` | do a cheap connectivity check. |
| `SchemaOp` | describe object types and attributes (optional). |
| `ActionOp` | run a named action such as a stored procedure (SPML `extendedRequest`; since API 2.1). Hosts with API 2.0 cannot load a class that implements it: if your connector must run there too, implement it in a subclass that you do not register in `META-INF/services` and configure by class name. |

### Object types and identifiers

SDK packages are `@NullMarked` using JSpecify: values are non-null unless annotated
`@Nullable`. The JSpecify annotations are exposed on the consumer compile API so connectors
can use these contracts in IDEs and static nullness checkers; they add no runtime behavior.

* `request.objectType()` names the kind of object, such as `Account` or `Group`. It is
  `null` if neither the workflow nor the connector configuration (`defaultObjectType`) sets
  one. Reject object types you do not support with `UNSUPPORTED_OPERATION`.
* `Identifier` is the object's key in the target system. Its `IdentifierType` is one of
  `DN`, `GUID`, `URN`, `EMAIL`, `OID` or `GENERIC`. Use whatever is natural for the target,
  and return the same form from `search`.

### Attributes and modifications

The attribute model is structured and protocol-neutral. RFC 7643 and RFC 7644 define what values,
paths and modifications mean; your connector decides how they are stored in the target.

* Attribute names compare case-insensitively. Attributes of a schema extension carry the schema
  URN: `urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:department`.
* Scalar values are `String`, `byte[]`, `Boolean`, `Integer`, `Long`, `BigDecimal`, `Instant` or
  `SecretValue`. A **`ComplexValue`** holds named sub-attributes, for example
  `name = {givenName, familyName}` or one element of `emails = [{type=work, value=…}, …]`.
* **Convert values with your target schema.** Hosts may send strings for typed attributes, for
  example `"true"` for a boolean. Call `ValueConversion.convert(name, value, attributeInfo)`
  before you write a value or a filter literal; it throws `SCHEMA_VIOLATION` without the value
  in the message. A scalar for a complex attribute with a `value` sub-attribute becomes
  `{value=…}`.
* A `Modification` has an `AttributePath`: `attr`, `attr.sub`, `attr[filter]` or
  `attr[filter].sub` (RFC 7644 path notation). `Modification.Operation` follows RFC 7644
  section 3.5.2:
  * `ADD` adds values. Values that are already present change nothing. On a single-valued
    attribute it sets the value.
  * `REPLACE` replaces all values, or the selected elements or sub-attributes.
  * `REMOVE` takes no values and unassigns the attribute, sub-attribute or selected elements.
    `Modification.removeValues("roles", "a")` builds `roles[value eq "a"]`.
  * A selector that matches nothing is no change for `REMOVE` and `NO_SUCH_ATTRIBUTE` for `ADD`
    and `REPLACE`.
  * Apply the modifications of an update in order and atomically.
* **Helpers.** `ModificationApplier.apply(object, modifications, objectClass)` implements all
  these rules on a `ConnectorObject`, including the `primary` reset and mutability checks. Use it
  if your target has no partial updates: read, apply, write. `FilterEvaluator` and
  `AttributeProjection` evaluate filters and `attributesToGet` with the same rules.
* **Targets without complex attributes.** Call `StructureCheck.requireScalar(request)` in
  `create`, `update` and `search`. It rejects `ComplexValue`s, sub-attribute paths and element
  filters with `INVALID_REQUEST`, and lets `removeValues` selectors pass;
  `StructureCheck.matchingValues` evaluates them. The template does this.
* A password change is a `REPLACE` with a `SecretValue`. Call `reveal()` only where you need
  the clear text, and never log it. `SecretValue.toString()` prints `****`. A `ComplexValue`
  never contains a `SecretValue`.
### Search

* `scope()` is one of these:
  * `OBJECT`: read the single object identified by `base()`. Return nothing if it does not
    exist; this is not an error.
  * `ONE_LEVEL` or `SUBTREE`: search below `base()`, or everything if `base()` is `null`.
    For flat targets the two are the same.
* `filter()` is `null` (everything) or a `SearchFilter` tree. You can handle it in three ways:
  * Push it down to the target. Implement `FilterTranslator<T>` and throw
    `UNSUPPORTED_OPERATION` from the parts the target cannot express.
  * Evaluate it locally with `FilterEvaluator.matches(filter, object)`.
  * Combine both. Push down what you can, and evaluate the full filter locally afterwards.
* `filter()` leaves may name sub-attributes (`name.givenName`). `ElementMatch` requires one element
  of a multi-valued complex attribute to satisfy its whole condition, for example
  `emails[type eq "work" and value eq "x"]`. A comparison on a multi-valued attribute is true if
  any value satisfies it.
* `attributesToGet()` is empty for the default set of attributes. Entries are `attr` or
  `attr.sub`; `attr.sub` returns `attr` with only the requested sub-attributes. Use
  `request.isRequested(name)` to check whether an attribute is needed, and
  `AttributeProjection.project(object, attributesToGet)` to project a full object.
* **Paging.** If `pageSize()` is greater than 0, return at most that many objects. Then
  return `SearchResult.nextPage(cookie)`. The cookie is an opaque string, for example an
  offset or the target's continuation token, and comes back in `pageCookie()`. The REST
  module's `PageCookies` encodes offsets and tokens for you.
* Stop as soon as `ResultHandler.handle(...)` returns `false`.

## 5. Configuration

`ConnectorContext.configuration()` gives you the settings that the administrator entered for
the connector in DirX Identity.

```java
ConnectorConfiguration cfg = context.configuration();
ConnectionSettings conn = cfg.connection();        // url, server, port, user, password, ssl, key/trust store
String url   = conn.urlValue().orElseThrow(() -> new ConnectorException(ErrorCode.CONFIGURATION, "url missing"));
int    size  = cfg.getInt("pageSize", 100);
Duration t   = cfg.getDuration("timeout", Duration.ofSeconds(30));
List<String> groups = cfg.getList("defaultGroups");
Optional<SecretValue> apiKey = cfg.getSecret("apiKey");
```

* **Connection settings** come from the connected directory and the bind profile in DirX
  Identity: server, port, user, password and SSL. The connection `url` is entered directly.
* **Custom properties** are added to the connector configuration as name/value pairs, and
  you read them with `get`, `getInt` and so on. Property names compare case-insensitively.
* **Secrets.** `password`, `keyStorePassword` and `trustStorePassword` are always secrets.
  To mark other properties as secrets, list them in the connector property
  `sdkSecretProperties`. Read them with `getSecret`.
* `MapConnectorConfiguration.builder()` creates configurations for tests and standalone use.

Document every property your connector supports, for example in its README.

## 6. Errors

Throw `ConnectorException` with the `ErrorCode` that matches the situation. DirX Identity
workflows depend on these codes.

| Situation | `ErrorCode` |
|---|---|
| The object to create already exists | `ALREADY_EXISTS` |
| The object to update, delete or read does not exist | `NOT_FOUND` |
| A value to add already exists and the target cannot ignore it | `ATTRIBUTE_OR_VALUE_EXISTS` |
| `ADD` or `REPLACE` with a selector that matches no element | `NO_SUCH_ATTRIBUTE` |
| The target rejects the data (missing or invalid attribute, a value that does not fit the type) | `SCHEMA_VIOLATION` |
| The request makes no sense, for example a missing identifier, an invalid cookie or a path the target cannot store | `INVALID_REQUEST` |
| Operation, object type or filter not supported | `UNSUPPORTED_OPERATION` |
| Authentication failed | `INVALID_CREDENTIALS` |
| Not authorized | `PERMISSION_DENIED` |
| Target unreachable | `CONNECTION_FAILED` (consider `RetryableConnectorException`) |
| Timeout | `TIMEOUT` |
| Invalid connector configuration | `CONFIGURATION` |
| Anything else | `OTHER` |

* Use `RetryableConnectorException` for temporary problems, such as HTTP 429/503 or a lost
  connection. Make sure retrying the operation is safe.
* Unexpected runtime exceptions are reported as `OTHER`, and their stack trace is logged.
* The helper modules map errors for you: `HttpErrorMapper`, `ScimErrorMapper` and
  `SqlErrorMapper`.
* Never include secrets in error messages.

## 7. Logging

Use `context.logger(MyConnector.class)`, which returns a `java.lang.System.Logger`. DirX
Identity routes these messages to its server log. Log at `DEBUG` or `TRACE` for request
details, and never log `SecretValue.reveal()`.

## 8. Helper modules

### REST (`dirx-dxi-connector-sdk-rest`)

`RestClient.fromConfiguration(...)` builds a client for JSON APIs. It is based on
`java.net.http` and Jackson, and provides the following:

* Authentication through `authType`: basic (user/password from the connection), bearer
  (`bearerToken`, or `bearerTokenFile` read before every request), API
  key (`apiKeyHeader`) or OAuth 2.0 client credentials (`tokenUrl`, `scope`,
  `clientCredentialsInBody`).
* TLS with the key store and trust store from the connection settings.
* HTTP proxy (`proxyHost`, `proxyPort`, `proxyUser`, `proxyPassword`), also for OAuth 2.0
  token requests; otherwise the JVM proxy settings apply.
* Timeouts (`connectTimeout`, `requestTimeout`) and retries (`maxRetries`) for 429/503
  responses and connection errors.
* `Json` helpers, `PageCookies` for offset and token paging, and `HttpErrorMapper`.
* Wire logging through `RestClient.Builder.logger(...)`; pass `context.logger(RestClient.class)`.
  `DEBUG` logs method, URL without query values, status and duration of every exchange.
  With `rest.logBodies=true`, `TRACE` also logs headers and bodies, truncated to
  `rest.logMaxBodyBytes` (default 4096). `Authorization`, `Cookie`, `Set-Cookie`, API-key
  headers and every header set by the authentication are always masked, as are the JSON
  fields and form parameters `password`, `secret`, `token`, `client_secret`, `access_token`
  and `refresh_token` (case-insensitive). `rest.logRedactFields` adds further field names.
  SCIM PATCH operation values addressed by these names, including namespaced attributes and
  subattributes, and selector literals comparing these names are also masked.
  Body logs can still contain personal data; enable them only for troubleshooting.

See the `rest` sample.

### SCIM 2.0 (`dirx-dxi-connector-sdk-scim`)

`ScimConnector` is a complete SCIM 2.0 connector. Custom schemas, schema extensions and
object types are configuration only: the connector maps the structured model to SCIM JSON and
takes the attribute types from a schema model. You can still extend it through its protected
hooks for logic that is not mapping logic, for example derived attributes.

| SDK | SCIM JSON |
|---|---|
| `userName = "x"` | `"userName":"x"` |
| `name = ComplexValue{givenName="x"}` | `"name":{"givenName":"x"}` |
| `emails = [ComplexValue{type=work, value=x, primary=true}, …]` | `"emails":[{"type":"work","value":"x","primary":true}, …]` |
| `urn:…:enterprise:2.0:User:department = "d"` | `"urn:…:enterprise:2.0:User":{"department":"d"}`, URI added to `schemas` |
| `urn:…:enterprise:2.0:User:manager = ComplexValue{value="42"}` or `"42"` | `"urn:…:enterprise:2.0:User":{"manager":{"value":"42"}}` |
| `active = Boolean.TRUE` or `"true"` | `"active":true` (schema type `boolean`) |

Resources are read the same way: complex attributes as `ComplexValue`, extension attributes under
their qualified names, values by schema type (`dateTime` as `Instant`, `decimal` as
`BigDecimal`). The schema model combines the RFC 7643 core schemas, the definitions discovered
through `/ResourceTypes` and `/Schemas`, and the configured definitions; `schema()` reports
complex attributes with their sub-attributes. Values that do not fit the schema type fail with
`SCHEMA_VIOLATION`. Flat names such as `emails@work` are not SCIM names; hosts that use them go
through the `flat` module.

Each update is one PATCH request with one operation per modification (`add`, `replace`,
`remove`, with RFC 7644 paths such as `emails[type eq "work"].value`), which the provider
applies atomically. A `noTarget` answer becomes `NO_SUCH_ATTRIBUTE`.

| Property | Meaning |
|---|---|
| `scim.resourceTypes` | Resource types of object types, for example `Account=Users;schema=urn:ietf:params:scim:schemas:core:2.0:User;extensions=urn:ietf:params:scim:schemas:extension:enterprise:2.0:User` (also `requiredExtensions=`) |
| `scim.endpoints` | Object type to endpoint mappings, one value per object type, for example `Account=/Users` and `Group=/Groups` |
| `scim.discovery` | Schema discovery: `lazy` (default), `init` or `off` |
| `scim.schemaDefinitions` | RFC 7643 `Schema` and `ResourceType` definitions, inline JSON or file paths |
| `scim.attributeTypes` | Attribute type overrides, for example `costCenter=integer` |
| `scim.multiValuedAttributes` | Attributes that are always sent as arrays |
| `scim.nonStringAttributes` | Attributes written unquoted in filters |
| `scim.strictSchema` | Reject attributes unknown to the schema model |
| `scim.inferValueTypes` | Send values of unknown attributes that look like booleans or numbers as such |
| `scim.valuePathPatch` | PATCH with selector paths: `native` (default) sends them; `replaceAttribute` reads the resource, applies the update with `ModificationApplier` and sends one `replace` (or `remove`) of the final value per touched attribute, with `If-Match` when the provider returned an `ETag` |
| `scim.createIdentifierAttribute` | Attribute that receives the identifier on create |
| `scim.updateMethod` | `PATCH` (default) or `PUT` |
| `scim.pageSize` | Default page size |
| `scim.testPath` | Path used by `test()` |
| `scim.contentType` | Content type of requests, `application/scim+json` (default) or `application/json` |

`scim.valuePathPatch=replaceAttribute` is for providers that do not support selector paths in
PATCH or answer an unmatched `remove` with `noTarget`. Without `ETag` support at the provider, a
write by another client between the read and the PATCH can be overwritten.

The revision 1 properties `scim.attributeAliases` (now `flat.attributeAliases`) and
`scim.typedReplace` (now `scim.valuePathPatch`) are rejected with `CONFIGURATION`.
Group membership can be written from both sides:

* On a Group, write `members` with `{value=<user id>}` elements. Members are added and removed
  with PATCH, for example `remove` on `members[value eq "<id>"]`.
* On a User, write `groups` with `{value=<group id>}` elements or plain group ids: ADD, REPLACE,
  REMOVE of `groups`, and REMOVE of `groups[value eq "<id>" or …]` (as built by
  `Modification.removeValues`); other paths fail with `INVALID_REQUEST`. `groups` is read-only in RFC 7643, so
  the connector sends no `groups` to `/Users`; instead it sends one `PATCH` of `members` per
  changed group to the endpoint of the resource type with the core Group schema (`Groups` by
  default). On create, this happens after the user has been created. `REPLACE` and `REMOVE`
  compare with the current `groups` of the user; ADD alone does not read them. The group updates
  are not atomic: if one fails, the error names the groups that were and were not changed, and
  updates already applied stay. The reported schema keeps `groups` read-only.

Some providers return invalid or incomplete data from `/Schemas`. Set `scim.discovery=off`
for them; the connector then uses the built-in core schemas and, if needed, the definitions
in `scim.schemaDefinitions` (for example a corrected copy of the provider's `/Schemas`
response).

The REST properties apply as well. See the `scim` sample for a configuration-only setup
of the enterprise extension with qualified names.

### JDBC (`dirx-dxi-connector-sdk-jdbc`)

`JdbcConnector` maps object types to tables. It translates filters to parameterized SQL and
pages with `OFFSET`/`FETCH`.

The module is also a library. `JdbcConnectorBase` contains the runtime that `JdbcConnector` is
built on, for connectors with their own table or procedure logic: configuration of the
connection (`url`, `user`, `password` and `driverPropertyName` can be overridden), driver
loading, one lazily opened connection (`connection()`, `closeConnection()`, hooks `connected` and
`disconnected`), `prepare` with timeout and `bind`, `test()`, and `failure`/`mapError`, which map
`SQLException`s with `SqlErrorMapper` and replace the password and secret driver properties with
`***`. It does not synchronize. A failed login when connecting is `INVALID_CREDENTIALS`, any other
connection failure a retryable `CONNECTION_FAILED`.

The module jar registers no connector, so that a connector built on it registers only itself in
its own `META-INF/services/solutions.dirx.identity.connector.sdk.api.Connector`. The generic
connector is registered by a separate jar in the `jdbc` bundle (on the module path, the module
still provides it).

| Property | Meaning |
|---|---|
| `jdbc.tables` | Object type to table mapping |
| `jdbc.keyColumns` | Key column per table |
| `jdbc.attributeColumns` | Optional: sub-attribute of a single-valued complex attribute in a main-table column, or a renamed column, for example `User.name.givenName=given_name` |
| `jdbc.childTables` | Optional: multi-valued attribute in a child table with a foreign-key column, one row per value, for example `User.emails=user_email:user_id` (complex, one column per sub-attribute) or `User.roles=user_role:user_id:scalar` |
| `jdbc.driver` | Optional JDBC driver class; it is instantiated and used directly. Without it, a driver registered as `java.sql.Driver` service that accepts the URL is used, else `DriverManager` |
| `jdbc.queryTimeout` | Query timeout |
| `jdbc.testQuery` | Query used by `test()` |
| `jdbc.paging` | Paging mode |
| `jdbc.property.*` | Passed to the JDBC driver; secret ones are revealed only for the driver |

`SqlErrorMapper` takes the SQLSTATE from the chain of `getNextException()`. It maps timeouts
(`SQLTimeoutException`, `HYT00`, `HYT01`) to retryable `TIMEOUT`; login failures (class `28`,
`SQLInvalidAuthorizationSpecException`, SQL Server 18456, Oracle `ORA-01017`) to
`INVALID_CREDENTIALS`; unique violations to `ALREADY_EXISTS` and other class `23` and class `22`
errors to `SCHEMA_VIOLATION`; class `42` to `PERMISSION_DENIED` (`42501`) or `INVALID_REQUEST`,
class `07` to `INVALID_REQUEST`, class `0A` to `UNSUPPORTED_OPERATION`, and connection errors to
retryable `CONNECTION_FAILED`. Messages have the form `<operation> failed: <message> (SQLSTATE
<state>)`.

`REMOVE` of a column is unconditional; `REMOVE` with a selector works on child tables only. Values
are converted to the column types (`BigDecimal` for `DECIMAL`/`NUMERIC`, `Instant` for timestamps,
read and written in UTC). Updates of an object run in one transaction; `ElementMatch` filters
become `EXISTS` subqueries on the child table.

The connection URL is the JDBC URL. Bundle the JDBC driver with your connector. See the
`jdbc` sample for extension points such as soft delete and custom SQL.

### SOAP (`dirx-dxi-connector-sdk-soap`)

`SoapClient` sends SOAP 1.1 and 1.2 requests over a `RestClient`, so authentication, TLS, proxy,
timeouts and retries are those of the REST module. It uses the JDK DOM only, with no generated
WSDL classes: build the payload element with the `Xml` helpers, and read the first element of
the response `Body` that `call` returns.

```java
SoapClient soap = SoapClient.fromConfiguration(config).logger(ctx.logger(SoapClient.class)).build();
Document doc = Xml.newDocument();
Element request = Xml.element(doc, "urn:example", "ex:getUser");
Element response = soap.call("urn:example#getUser", request);
```

* SOAP 1.1 posts `text/xml` with a `SOAPAction` header; SOAP 1.2 posts `application/soap+xml`
  with the `action` parameter.
* A `Fault` becomes a `SoapFaultException` (a `ConnectorException`) with fault code, subcode,
  reason and detail; `Client`/`Sender` faults are `INVALID_REQUEST`, others `OTHER`. HTTP errors
  without a fault are mapped like REST errors (for example 401 `INVALID_CREDENTIALS`, 503
  retryable `CONNECTION_FAILED`), or by the mapper set with `SoapClient.Builder.errorMapper`.
  The mapper sees the body with the XML elements and attributes masked that the body log masks
  (see below). Free text, HTML form values and JSON in error bodies are not masked. With
  `SoapClient.builder(RestClient)`, statuses that the REST client maps itself (such as 401 and
  503) use that client's mapper and unmasked bodies.
* Responses are parsed namespace-aware; DOCTYPE declarations and external entities are rejected
  (`OTHER`, "invalid XML response").
* Cookies set by the service are sent back with later requests of the same client.
* The REST body logging is off; with `soap.logBodies=true`, `TRACE` logs the XML bodies. The text
  of elements named `password`, `oldpassword`, `userpassword`, `secret`, `token`, `client_secret`,
  `access_token` or `refresh_token`, of attributes with these names, and of the values of DSML
  `attr`/`modification` elements whose `name` is one of them, is replaced by `***`
  (case-insensitive). The WS-Security `Password` element is always masked.

| Property | Default | Meaning |
|---|---|---|
| `soap.version` | `1.1` | `1.1` or `1.2` |
| `soap.path` | – | Path appended to the connection URL |
| `soap.wsSecurity` | `none` | `usernameToken` adds a WS-Security `UsernameToken` with `PasswordText` from the connection user and password; set `authType=none` to omit HTTP Basic authentication |
| `soap.maintainSession` | `true` | Keep the cookies set by the service |
| `soap.logBodies` | `false` | Log request and response bodies at `TRACE` |
| `soap.logMaxBodyBytes` | `4096` | Maximum logged body size |
| `soap.logRedactElements` | – | Further element or DSML attribute names to mask |

The REST properties apply as well. There is no generic SOAP connector: SOAP services are
WSDL-specific, so connectors build their requests on `SoapClient`.

### SPML (`dirx-dxi-connector-sdk-spml`)

`SpmlClient` speaks SPML 1.0 (DSML 2.0 attributes) and SPML 2.0 (DSML profile) over a
`SoapClient`: `add`, `modify`, `delete`, `lookup`, `search`, `iterate`, `closeIterator` and
`test` (`schemaRequest` for 1.0, `listTargetsRequest` for 2.0). Every request is synchronous and
has its own `requestID`. Attributes, modifications and filters use the DSML 2.0 namespace
`urn:oasis:names:tc:DSML:2:0:core` (SPML 1.0 wraps values in its own `attr` and `modification`
elements). Binary values are sent as `xsi:type="xsd:base64Binary"` and read back as `byte[]` when
`xsi:type` or the unqualified `type` attribute is `base64Binary`; other values are text. A failed
response becomes a `ConnectorException` by `SpmlErrorMapper`, with the message
`<request> failed: <error>: <errorMessage>`. For `error="…customError"` the `customError`
attribute is mapped instead:

| SPML error (part after `#`, case-insensitive) | Error code |
|---|---|
| `noSuchIdentifier`, `NO_SUCH_OBJECT` | `NOT_FOUND` |
| `alreadyExists`, `OBJECT_ALREADY_EXISTS` | `ALREADY_EXISTS` |
| `ATTRIBUTE_OR_VALUE_EXISTS` | `ATTRIBUTE_OR_VALUE_EXISTS` |
| `NO_SUCH_ATTRIBUTE`, `NO_SUCH_ATTRIBUTE_VALUE` | `NO_SUCH_ATTRIBUTE` |
| `malformedRequest`, `invalidIdentifier`, `unsupportedIdentifierType`, `invalidContainment`, `containerNotEmpty`, `missingIdentifier`, `noSuchRequest`, `resultSetTooLarge`, `textValueNotAllowed`, `elementValueNotAllowed` | `INVALID_REQUEST` |
| `unsupportedOperation`, `unsupportedExecutionMode`, `unsupportedExecutionType`, `unsupportedSelectionType`, `unsupportedProfile`, `unsupportedSearchOperation` | `UNSUPPORTED_OPERATION` |
| `FAILED.TEMPORARY` | retryable `OTHER` |
| other | `OTHER` |

A `pending` result is `UNSUPPORTED_OPERATION`: asynchronous execution, batch, bulk, the password
and suspend capabilities and the XSD profile are not supported.

`SpmlConnector` is a generic connector on top of it, registered as `spml`. Object types map to
object classes: the class is added on create, searches are restricted to it, and found objects
get the type of their class. Modifications take plain attribute names; `REMOVE` (also with the
value selector of `Modification.removeValues`) becomes DSML `delete`. Sub-attributes, other
selectors and complex values fail with `SCHEMA_VIOLATION`. A search with scope `OBJECT` and a
base is a lookup. SPML 2.0 searches page with the search iterator, whose ID is encoded in the page
cookie; SPML 1.0 returns all results at once. Not-equal, greater-than and less-than filters are
unsupported because DSML cannot express their multi-valued matching semantics. Extend it through
`createClient`, `client()`, `objectClass`, `toSpml` and `typed`, or override the operations.

As with `jdbc`, the module jar registers no connector; the `spml` bundle contains a separate
registration jar.

| Property | Default | Meaning |
|---|---|---|
| `spml.version` | `2` | SPML version, `1` or `2` |
| `spml.targetId` | – | SPML 2.0 `targetID` of all requests |
| `spml.identifierType` | by identifier type | SPML 1.0 identifier type, a fragment such as `GenericString` or a full URI; without it, `DN`, `GUID`, `URN` and `EMailAddress` identifiers get these types, others `GenericString` |
| `spml.soapAction` | empty | SOAP action of all requests |
| `spml.objectClasses` | – | Multi-valued `objectType=class`, for example `User=sapuser` |
| `spml.objectClassAttribute` | `objectclass` | Attribute holding the object class |
| `spml.containerIds` | – | SPML 2.0 only: multi-valued `objectType=ID` of the container of new objects |
| `spml.pageSize` | `100` | SPML 2.0 page size of searches without page size |

The SOAP and REST properties apply as well.

### Flat projection (`dirx-dxi-connector-sdk-flat`)

`FlatProjection` converts between the structured model and flat name/value pairs in both
directions. Hosts with flat attribute names, such as the DirX Identity adapter, and connectors
that store flat columns, such as the `csv` sample, use it. The SCIM, REST and JDBC modules do not
depend on it.

| Flat name | Structured |
|---|---|
| `name.givenName` | sub-attribute `givenName` of the single-valued complex `name` |
| `emails@work`, `addresses@work.locality` | `value` (or `locality`) of the `emails` (`addresses`) element with `type` `work`; one value per typed name |
| `members.value` | `value` of all elements of a multi-valued complex attribute |
| `emails` with JSON object strings | complex values, lossless; read back only when requested |
| `urn:…:User:department`, `urn:…:User.department`, `urn:…:User::department` | qualified `urn:…:User:department` |
| `active{b}`, `level{n}`, `employeeNumber{s}` | hint: value as `Boolean`, number or `String` where the target schema does not describe the attribute |

```java
FlatProjection p = FlatProjection.create(schema, configuration);   // schema may be null
List<Attribute> structured = p.toStructured(objectType, flatAttributes);
Set<String> needed = p.requiredAttributes(objectType, flatModifications);
List<Modification> mods = p.toStructuredModifications(objectType, flatModifications, current);
List<Attribute> flat = p.toFlat(objectType, connectorObject.attributes(), requestedFlatNames);
```

`FlatModification` carries DSML semantics (`ADD`, `REPLACE`, `DELETE` with or without values).
Some of them depend on the current object, for example DELETE of a value of a single-valued
attribute or an upsert of `emails@work`; `requiredAttributes` names the attributes the host must
read first. The read and the update are not one transaction.

| Property | Meaning |
|---|---|
| `flat.attributeAliases` | Simple names for flat names, for example `workMail=emails@work`; applied on write, read, in filters and requested attributes |
| `flat.jsonAttributes` | Attributes whose flat values are JSON object strings when there is no schema |
| `flat.memberships` | Member attributes kept at the member but stored at the group, `memberAttribute=GroupObjectType/groupFlatName`, for example `memberOf=Group/members.value`; see `FlatMembership` |

`FlatMembership` serves hosts whose mappings keep the membership at the member, as DirX Identity
does by default with `memberOf`. The host removes the member attribute from the request of the
member (`isMembership`) and, after creating or updating the member, sends the updates of
`forCreate` or `forUpdate`: one per group, with ADD or DELETE of the member's identifier on the
group attribute. REPLACE and DELETE without values need the current values
(`requiredAttributes`); read them through an alias such as `memberOf=groups.value`. The schema
of the connector is not changed: the SCIM `groups` attribute stays read-only.

## 9. Testing

Add `dirx-dxi-connector-sdk-test` as a test dependency.

* **Contract tests.** Extend `ConnectorContractTests` and implement `newConnector()`,
  `configuration()`, `objectType()` and `newObject(suffix)`. Override `sampleModification()`,
  `filterMatching(...)` and `pageSize()` as needed. The inherited tests check the behavior
  DirX Identity relies on: create/read/update/delete, error codes for missing and existing
  objects, filters, paging and early termination. If `schema()` reports the complex attributes
  of the test kit's schema fixture (`name`, `emails`, `roles`), the structured cases of RFC 7644
  PATCH semantics run as well. Run them against a test instance of your
  target, or against a local fake.
* **Test kit.** `ConnectorTestKit.open(connector, configuration)` gives you a convenient,
  synchronous API (`create`, `update`, `read`, `search`, `searchAll`, `delete`) for your own
  tests. `TestConnectorContext` captures log output.
* **In-memory connector.** `InMemoryConnector` is a reference implementation of the contract,
  with an optional `Schema` for complex attributes. It is useful when you test code that
  consumes connectors.

## 10. Packaging and deployment

The template builds a **connector bundle**, `<name>-<version>-connector.zip`. It contains a
directory `<name>/` with your jar and all its runtime dependencies (helper modules,
libraries, JDBC drivers). It does not contain the SDK API, which DirX Identity provides.

To deploy it:

1. Unzip the bundle on the DirX Identity server into `<IdS-J install>/connectors/`. This
   creates the directory `connectors/<name>/`.
2. In the DirX Identity Manager, create a Java real-time workflow whose connector is of type
   **SDK Connector**, and configure it:

   | Property | Value |
   |---|---|
   | SDK Connector Name | the `@ConnectorInfo` name (or set **SDK Connector Class** instead) |
   | Connector Bundle Path | `../connectors/<name>` (relative to `<IdS-J install>/bin`), or the absolute path of `<IdS-J install>/connectors/<name>` |
   | Default Object Type | the object type used when the workflow does not send one |
   | Secret Properties | comma-separated names of custom properties that contain secrets |
   | Secret Attributes | attributes besides `userPassword` whose values are secrets |
   | Connection | URL, or server/port from the connected directory and user/password from the bind profile |

   Add your custom properties to the connector configuration.
3. Restart the Java-based Identity Server (IdS-J) after you install or replace a bundle.

The bundle is loaded in an **isolated, child-first class loader**. Your libraries take
precedence over those of the server, and only the JDK and the SDK API are shared. Several
connector configurations that point to the same bundle share one class loader. The thread
context class loader is set to the bundle loader during every call, so libraries that use
`ServiceLoader` (JDBC drivers, JSON providers) work as expected.

## 11. Compatibility and versioning

* The SDK follows semantic versioning. Connectors built against `1.x` run on every DirX
  Identity release that ships SDK API `1.y` with `y >= x`.
* New capabilities are added as new interfaces. Request records get new optional components
  without breaking existing connectors.
* Build against the lowest SDK version that has the features you need. Use the BOM to align
  module versions.

## 12. Checklist

- [ ] Public no-arg constructor, `@ConnectorInfo` and the `META-INF/services` entry
- [ ] `init` fails fast with `CONFIGURATION` and uses `RetryableConnectorException` for outages
- [ ] Only the supported operation interfaces are implemented
- [ ] `ALREADY_EXISTS` and `NOT_FOUND` are reported correctly; other errors are mapped
- [ ] Search honors scope, filter, `attributesToGet`, paging and early termination
- [ ] Values are converted with the target schema; structured input is mapped or rejected with `StructureCheck`
- [ ] Secrets are never logged or included in messages
- [ ] Contract tests pass
- [ ] Supported properties are documented
