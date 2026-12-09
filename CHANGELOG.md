# Changelog

All notable changes to this project are documented in this file.
The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the project
follows [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added

- `scim`: user-side group membership. `groups` and `groups.value` (group ids) of a User are
  written as one `PATCH` of `members` per changed group (`add` of `[{"value": userId}]`,
  `remove` of `members[value eq "userId"]`) on the endpoint of the core Group resource type;
  on create after the user exists, for `REPLACE` and value-less `DELETE` compared with the
  user's current `groups`. A failed group update reports the changed and unchanged group ids;
  applied updates are not rolled back.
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
- `scim`: `ScimPath`, the attribute naming grammar shared by schema, read, write and filter
  code: `attr`, `attr.sub`, `attr@type[.sub]`, `urn:...:attr[.sub]` and value hints
  `{b}`, `{n}`, `{s}`. Extension names written as `urn::attr` or `urn.attr` are normalized
  to `urn:attr`; names that could inject filter or PATCH syntax are rejected.
- `scim`: schema model (`ScimSchemaModel`, `ScimAttributeDefinition`, `ScimResourceType`)
  built from the RFC 7643 core User, Group and EnterpriseUser definitions shipped in the jar,
  schema discovery (`scim.discovery=lazy|init|off`, default `lazy`: `GET /ResourceTypes` and
  `GET /Schemas` once per connector instance, falling back to the built-in definitions on
  failure), RFC 7643 definitions in `scim.schemaDefinitions` (inline JSON or file path) and
  attribute type overrides in `scim.attributeTypes` (`name=type`). New protected hooks
  `schemaModel()` and `resolve(objectType, name)`.
- `scim`: `ScimConnector` implements `SchemaOp` and reports the attributes of the schema model
  under their mapping names (`emails`, `emails.value`, `emails@work`, `urn:…:department`), with
  types, multi-valued, required and mutability flags.
- `scim`: mapping-driven write path. Create, PUT and PATCH accept typed names
  (`emails@work`, `addresses@home.locality`), sub-attributes of multi-valued complex attributes
  (`emails.value`, `members.value`) and extension names (`urn:…:employeeNumber`,
  `urn:…:manager.value`); names of the same type merge into one element, extension attributes
  go into the extension object and its URI into `schemas`. Typed ADD is sent as `add` of a new
  element, typed REPLACE as `replace` on `emails[type eq "work"].value`, or with
  `scim.typedReplace=removeAdd` as `remove` plus `add` for providers that answer `noTarget`.
- `scim`: `scim.strictSchema=true` rejects attributes unknown to the schema model, and
  `scim.inferValueTypes=true` sends values of unknown attributes that look like booleans or
  numbers as JSON booleans and numbers.
- `scim`: `ScimFilterTranslator(Function<String, ScimPath>, Predicate<ScimPath>)` resolves
  filter attribute names: typed names become value paths
  (`emails[type eq "work" and value eq "x"]`), extension names are normalized to `urn:…:attr`,
  and hints `{b}`/`{n}` write values unquoted. New protected hook
  `filterTranslator(objectType)` resolves names and value types per object type.
- `scim`: `scim.resourceTypes` defines object types by resource type
  (`Account=Users;schema=urn:…:core:2.0:User;extensions=urn:…:enterprise:2.0:User`, also
  `requiredExtensions=`), overriding discovered and defined resource types of the same name.
- `scim`: `scim.attributeAliases` (`department=urn:…:enterprise:2.0:User:department`) maps
  simple names to attribute names on write, read, in filters, requested attributes and the
  other attribute properties; a name built from an alias keeps its type, sub-attribute and hint
  (`workMail.primary` for `workMail=emails@work`). `ScimSchemaModel.Builder.alias` and
  `ScimSchemaModel.readName` expose them.

### Changed

- `scim`: request bodies are sent as `application/scim+json` (RFC 7644, section 8.1) with
  `Accept: application/scim+json, application/json`.
- `scim`: malformed list responses (non-array `Resources`, resources without a string `id`,
  non-object payloads, non-integer paging values, missing `Resources` with
  `totalResults > 0`) fail with `malformed SCIM response` instead of being truncated silently.
- `scim`: endpoints, `schemas` URIs and multi-valued attributes come from the schema model.
  `scim.multiValuedAttributes` now adds to the multi-valued attributes of the model instead of
  replacing the defaults. Without `scim.nonStringAttributes`, filter values of boolean, integer
  and decimal attributes of the model are written unquoted (previously only `active`).
- `scim`: values are written with the types of the schema model: boolean, integer and decimal
  attributes as JSON booleans and numbers (`"true"` becomes `true`), date-time and binary
  values are validated, plain values of complex attributes become `{"value": …}` (e.g. group
  `members`). Invalid values fail with `INVALID_REQUEST` before a request is sent; the message
  names the attribute but not the value. `{s}` keeps a value a string (`employeeNumber{s}`).
- `scim`: PUT updates keep unmapped sub-attributes of typed elements (e.g. `primary`) and drop
  extension URIs from `schemas` when the extension object becomes empty.
- `scim`: resources are read with the names the write path accepts instead of
  `Json.toAttributes` names: typed elements as `emails@work` and `addresses@home.locality`
  (previously JSON object strings under `emails`), untyped elements and references as
  `emails.value` and `members.value`, extension attributes as `urn:…:employeeNumber`
  (previously `urn:….User.employeeNumber`-style dotted names). Elements are returned as JSON
  object strings under the bare name (`emails`) only if that name is requested explicitly.
  Requested attributes are translated for the `attributes` parameter (`emails@work` becomes
  `emails`) and matched by canonical name.
- `samples/scim`: the enterprise sample is configuration only (`scim.resourceTypes`,
  `scim.attributeAliases`, `scim.createIdentifierAttribute`, see
  `EnterpriseScimConnector.PROPERTIES`); the subclass only derives `displayName`. The
  `manager` alias now addresses `manager.value` as defined by RFC 7643. The contract tests run
  against the generic `ScimConnector` with this configuration.
- `scim`: `groups` of a User is no longer sent to `/Users`, where providers reject or ignore
  it; it is translated into Group `PATCH` requests. PUT updates of users omit the read-only
  `groups`.
- `scim`: schema discovery adds up to two GET requests per connector instance; set
  `scim.discovery=off` for providers whose `/Schemas` returns invalid data.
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
