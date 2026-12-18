# Changelog

All notable changes to this project are documented in this file.
The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the project
follows [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added

- New modules `soap` and `spml`, hence version 2.5.0; the connector API and the other modules
  are unchanged. `soap`: `SoapClient` for SOAP 1.1 and 1.2 on top of `RestClient` (same
  authentication, TLS, proxy, timeouts and retries), JDK DOM only, with `SoapFaultException`
  (`Client`/`Sender` faults are `INVALID_REQUEST`), a configurable mapper of HTTP errors without
  a fault (`SoapClient.Builder.errorMapper`) that sees redacted bodies, WS-Security `UsernameToken`
  (`soap.wsSecurity`), session cookies (`soap.maintainSession`), hardened XML parsing (no
  DOCTYPE, no external entities) and `TRACE` body logging (`soap.logBodies`) that masks
  passwords, also in DSML attributes. `spml`: `SpmlClient` for SPML 1.0 and SPML 2.0 (DSML
  profile, search capability with iterator), `SpmlErrorMapper`, `DsmlFilterTranslator`, and the
  generic, extensible `SpmlConnector` (`spml`), shipped as `spml-<version>-connector.zip` with a
  separate registration jar like `jdbc`. Only synchronous execution; no batch, bulk, password or
  suspend capabilities.
- `jdbc`: the module is now also a library for own JDBC connectors. New abstract
  `JdbcConnectorBase` with the shared runtime of `JdbcConnector`: connection configuration with
  overridable `url`/`user`/`password`/`driverPropertyName`, driver loading, one lazily opened
  connection with the hooks `connected`/`disconnected`, `prepare`/`bind` with timeout, `test()`,
  `secrets()` and `failure`/`mapError`. `SqlErrorMapper` gains `map(String, SQLException,
  Collection<String>)`, which replaces secret values with `***` in the message and the cause, and
  `sqlState(SQLException)`. It now takes the SQLSTATE from the `getNextException()` chain and
  also maps `HYT00`/`HYT01` to retryable `TIMEOUT`, `SQLInvalidAuthorizationSpecException`, SQL
  Server error 18456 and Oracle `ORA-01017` to `INVALID_CREDENTIALS`, duplicates reported as
  `SQLIntegrityConstraintViolationException` or with "unique"/"duplicate" in the message to
  `ALREADY_EXISTS`, and class `07` to `INVALID_REQUEST`. New public API in `jdbc`, hence
  version 2.4.0; the connector API is unchanged and `jdbc` still runs with API 2.0.
- `rest`: HTTP proxy support with properties `proxyHost`, `proxyPort` (default 8080),
  `proxyUser` and secret `proxyPassword` (preemptive Basic proxy authentication, also for OAuth2
  token requests), and `RestClient.Builder.proxy(...)`/`proxyCredentials(...)`. Bearer token
  from a file with property `bearerTokenFile` and `HttpAuthentication.bearerTokenFile(Path)`;
  the file is read before every request. HTTP `407` maps to `INVALID_CREDENTIALS`. Both close
  gaps to the DirX Identity 9.0 SCIM connector. New public API in `rest`, hence version 2.3.0;
  the connector API is unchanged.
- `flat`: `FlatMembership` and property `flat.memberships` (for example
  `memberOf=Group/members.value`) for membership kept at the member: the host turns the values
  of the member attribute into ADD or DELETE of the member on each group. New public API in
  `flat`, hence version 2.2.0; the connector API is unchanged.
- `api`: capability `ActionOp` (`ActionRequest`, `ActionResult`) for named target actions such as
  stored procedures; DirX Identity maps SPML `extendedRequest` to it. New API, hence version
  2.1.0. A class that implements it cannot be loaded by hosts with API 2.0.
- `scim`, `jdbc`: Gradle task `connectorBundle` builds deployable bundles of the generic
  connectors (`scim-<version>-connector.zip`, `jdbc-<version>-connector.zip`); `assemble` runs
  it. New [configuration guide](docs/configuration-guide.md) for administrators who use these
  connectors without writing code.
- `api`: protocol-neutral structured attribute model (ADR 0001). `ComplexValue` for complex
  attributes; scalar types `BigDecimal` and `Instant`; `AttributeInfo` with sub-attributes,
  canonical values and `caseExact`, and the types `DECIMAL`, `DATE_TIME` and `COMPLEX`;
  `AttributePath` in RFC 7644 path notation (`attr`, `attr.sub`, `attr[filter]`,
  `attr[filter].sub`, optional URN prefix); typed filter values and the filter nodes
  `ElementMatch`, `NotEquals`, `GreaterThan` and `LessThan`.
- `api`: shared helpers with one set of matching rules: `ValueConversion` (string `"true"` to
  boolean, scalar to `{value}`, failures as `SCHEMA_VIOLATION` without the value),
  `ModificationApplier` (RFC 7644 section 3.5.2 including `primary` reset and mutability),
  `FilterEvaluator` with schema, `AttributeProjection` for `attr.sub` in `attributesToGet`, and
  `StructureCheck` for connectors whose target stores only scalars.
- `flat`: new module `dirx-dxi-connector-sdk-flat`. `FlatProjection` converts between the
  structured model and flat names (`name.givenName`, `emails@work`, `addresses@work.locality`,
  `members.value`, JSON object strings, `urn:…:User.department`, hints `{b}`, `{n}`, `{s}`) in
  both directions, for hosts and flat-storage connectors. `FlatModification` carries DSML update
  semantics; `requiredAttributes` names the current values an update needs. Properties
  `flat.attributeAliases` (replaces `scim.attributeAliases`) and `flat.jsonAttributes`.
- `test`: `InMemoryConnector` with an optional `Schema`; contract cases for complex and
  multi-valued attributes, selectors and `primary` reset, which run when the connector's schema
  matches the fixture `ConnectorContractTests.structuredSchema`.
- `jdbc`: `jdbc.attributeColumns` (sub-attributes of single-valued complex attributes in
  main-table columns, column renames) and `jdbc.childTables` (multi-valued complex or `:scalar`
  attributes in child tables). Filters on child attributes become `EXISTS` subqueries; updates
  run in one transaction.
- `scim`: `scim.valuePathPatch=native|replaceAttribute` (replaces `scim.typedReplace`).
  `replaceAttribute` reads the resource once, applies the update with `ModificationApplier` and
  sends one PATCH with a `replace` (or `remove`) of the final value per touched attribute, with
  `If-Match` when an `ETag` was read; nothing is sent if a modification fails.
- `scim`: user-side group membership. `groups` of a User (`{value=<group id>}` elements or plain
  ids) is written as one `PATCH` of `members` per changed group on the endpoint of the core
  Group resource type: ADD and REPLACE, REMOVE of `groups`, and REMOVE of
  `groups[value eq "<id>" or …]`; other paths fail with `INVALID_REQUEST`. On create this
  happens after the user exists. A failed group update reports the changed and unchanged group
  ids; applied updates are not rolled back.
- `rest`: redacted wire logging through `System.Logger` (`RestClient.Builder.logger`):
  `DEBUG` logs method, URL without query values, status and duration; `TRACE` logs headers
  and bodies when `rest.logBodies=true`, truncated to `rest.logMaxBodyBytes` (default 4096).
  Credential headers, headers set by the authentication and the fields `password`, `secret`,
  `token`, `client_secret`, `access_token` and `refresh_token` are always masked; further
  fields via `rest.logRedactFields`. `ScimConnector` logs to `context.logger(RestClient.class)`.
- `rest`: `RestRequest.Builder.json(JsonNode, String contentType)` for JSON bodies with a
  specific media type.
- `scim`: `scim.contentType` property to fall back to `application/json` for providers that
  reject the SCIM media type.
- `scim`: schema model (`ScimSchemaModel`, `ScimAttributeDefinition`, `ScimResourceType`)
  built from the RFC 7643 core User, Group and EnterpriseUser definitions shipped in the jar,
  schema discovery (`scim.discovery=lazy|init|off`, default `lazy`: `GET /ResourceTypes` and
  `GET /Schemas` once per connector instance, falling back to the built-in definitions on
  failure), RFC 7643 definitions in `scim.schemaDefinitions` (inline JSON or file path) and
  attribute type overrides in `scim.attributeTypes` (`name=type`). New protected hooks
  `schemaModel()` and `resolve(objectType, AttributePath)`.
- `scim`: `ScimConnector` implements `SchemaOp` and reports complex attributes with
  sub-attributes, canonical values and `caseExact`, and extension attributes under their
  qualified names, with types, multi-valued, required and mutability flags.
- `scim`: `scim.strictSchema=true` rejects attributes unknown to the schema model, and
  `scim.inferValueTypes=true` sends values of unknown attributes that look like booleans or
  numbers as JSON booleans and numbers.
- `scim`: `scim.resourceTypes` defines object types by resource type
  (`Account=Users;schema=urn:…:core:2.0:User;extensions=urn:…:enterprise:2.0:User`, also
  `requiredExtensions=`), overriding discovered and defined resource types of the same name.

### Changed

- `jdbc`: the module jar no longer registers `JdbcConnector` in
  `META-INF/services`, so that a connector that bundles the module registers only itself. The
  `jdbc` bundle (`connectorBundle`) contains a separate registration jar
  `dirx-dxi-connector-sdk-jdbc-registration-<version>.jar`; on the module path, the module still
  provides the connector. Connectors that extend `JdbcConnector` keep their own registration.
- `jdbc`: `JdbcConnector` reports connection failures other than a failed login as retryable
  `CONNECTION_FAILED`, also when `test()` finds the connection invalid; it redacts the password
  and secret `jdbc.property.*` values in messages; and it instantiates the `jdbc.driver` class and
  connects with it directly instead of only loading it. Without `jdbc.driver`, a driver registered
  as `java.sql.Driver` service of the connector's class loader is preferred over `DriverManager`.
  A `jdbc.driver` that cannot be loaded reports `cannot load the JDBC driver …`.
- `jdbc`: `SqlErrorMapper.isConnectionFailure` also returns `true` for a class `08` SQLSTATE taken from
  the `getNextException` chain (the first non-empty one) and for `SQLTransientConnectionException`.
- `api` (incompatible, 1.x is unreleased): `Modification` has RFC 7644 semantics with
  `Operation { ADD, REPLACE, REMOVE }` and an `AttributePath`. `DELETE` is gone: REMOVE takes no
  values, and `Modification.removeValues(attribute, values…)` removes specific values with a
  selector. ADD of a present value and REMOVE with an unmatched selector change nothing; ADD or
  REPLACE with an unmatched selector fail with `NO_SUCH_ATTRIBUTE`. Filter comparison values
  are typed.
- `scim`: input and output are the structured model. Complex attributes are `ComplexValue`s,
  extension attributes use qualified names (`urn:…:enterprise:2.0:User:department`), and
  values are converted to the schema types (`"true"` becomes `true`); values that do not fit
  fail with `SCHEMA_VIOLATION` before a request is sent, naming the attribute but not the value.
  Flat names (`emails@work`, `name.givenName` as attribute name, hints) are no longer accepted;
  hosts that use them go through `flat`.
- `scim`: each update is one PATCH request with one operation per modification and RFC 7644
  paths (`emails[type eq "work"].value`); `noTarget` maps to `NO_SUCH_ATTRIBUTE`. PUT updates
  apply the modifications with `ModificationApplier` and send `If-Match` when an `ETag` was read.
- `scim`: filters render sub-attribute paths, qualified names and `ElementMatch` as value
  paths, with `ne`, `gt` and `lt` as native operators and literals converted by schema type.
- `scim`: `scim.attributeAliases` and `scim.typedReplace` are rejected with `CONFIGURATION`
  and a message naming `flat.attributeAliases` and `scim.valuePathPatch`.
- `scim`: request bodies are sent as `application/scim+json` (RFC 7644, section 8.1) with
  `Accept: application/scim+json, application/json`.
- `scim`: malformed list responses (non-array `Resources`, resources without a string `id`,
  non-object payloads, non-integer paging values, missing `Resources` with
  `totalResults > 0`) fail with `malformed SCIM response` instead of being truncated silently.
- `scim`: endpoints, `schemas` URIs and multi-valued attributes come from the schema model.
  `scim.multiValuedAttributes` now adds to the multi-valued attributes of the model instead of
  replacing the defaults.
- `scim`: `groups` of a User is no longer sent to `/Users`, where providers reject or ignore
  it; it is translated into Group `PATCH` requests. The reported schema keeps `groups`
  read-only.
- `scim`: schema discovery adds up to two GET requests per connector instance; set
  `scim.discovery=off` for providers whose `/Schemas` returns invalid data.
- `rest`: `Json.toAttributes` maps JSON objects to `ComplexValue`s and arrays of objects to
  multi-valued `ComplexValue`s; `Json.toObject` converts values with the schema.
- `jdbc`: REMOVE of a column is unconditional (the value-conditional DELETE is gone); values
  are converted to the column types, including `BigDecimal` and `Instant` (timestamps in UTC).
- `samples/scim`: the enterprise sample is configuration only (`scim.resourceTypes`,
  `scim.createIdentifierAttribute`, see `EnterpriseScimConnector.PROPERTIES`) and uses the
  qualified extension names; `manager` is a `ComplexValue` with `value`. The subclass only
  derives `displayName`.
- `samples/csv`: column names are flat names mapped with `flat`; `csv.jsonColumns` lists columns
  with JSON object strings. Plain column names that contain `.` or `@` must be renamed. A write
  that the columns cannot represent fails with `SCHEMA_VIOLATION` and leaves the file unchanged.
- `template`: rejects structured input with `StructureCheck` and applies modifications with
  RFC 7644 semantics.
- Relicensed the SDK, connector template and samples from Apache-2.0 to
  AGPL-3.0-only. Third-party components retain their original licenses.

## [1.0.0] - unreleased

### Added

- `scim`: user-side group membership. `groups` and `groups.value` (group ids) of a User are
  written as one `PATCH` of `members` per changed group (`add` of `[{"value": userId}]`,
  `remove` of `members[value eq "userId"]`) on the endpoint of the core Group resource type;
  on create after the user exists, for `REPLACE` and value-less `DELETE` compared with the
  user's current `groups`. A failed group update reports the changed and unchanged group ids;
  applied updates are not rolled back.
- `dirx-dxi-connector-sdk-api`: JDK-only connector API (lifecycle, create/update/delete/search/test/schema
  operations, object model, filters, configuration, secrets, error codes, ServiceLoader discovery).
- `dirx-dxi-connector-sdk-test`: contract tests, test kit and in-memory reference connector.
- `dirx-dxi-connector-sdk-rest`: REST client with Basic, Bearer, API key and OAuth 2.0 client-credentials
  authentication, retries, paging helpers and HTTP error mapping.
- `dirx-dxi-connector-sdk-scim`: generic SCIM 2.0 connector.
- `dirx-dxi-connector-sdk-jdbc`: generic table-based JDBC connector.
- `dirx-dxi-connector-sdk-bom`: bill of materials.
- Samples (CSV, REST, SCIM, JDBC) and a Gradle/Maven project template.
