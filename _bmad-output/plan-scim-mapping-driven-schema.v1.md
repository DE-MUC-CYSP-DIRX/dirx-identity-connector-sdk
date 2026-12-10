---
title: 'Mapping-driven SCIM connector (custom schemas without development) (revision 1, superseded by revision 2)'
type: feature
ticket: ''
created: '2026-12-09'
status: superseded
baseline_revision: 'ff9369f'
risk: medium
context:
  - scim/src/main/java/solutions/dirx/identity/connector/sdk/scim/
  - rest/src/main/java/solutions/dirx/identity/connector/sdk/rest/
  - samples/scim/
  - docs/developer-guide.md
  - 'dxi-identity@0304fb8 fix(scim): port customer compatibility fixes to v9'
  - 'dxi-identity@9b85f7f fix(logging): enhance logging for REST requests and responses'
  - 'dxi-identity@d4aee86 fix(scim): enhance SCIM request transformation for nested attributes'
---

## Intent

**Problem:** The SDK `ScimConnector` encodes the SCIM resource structure in Java. Supporting a
schema extension or custom resource (e.g. the enterprise extension) requires a subclass such as
`samples/scim/EnterpriseScimConnector`, which hard-codes the extension URI, the attribute list,
the endpoint, the `schemas` array, and renames attributes in `toResource`, `toConnectorObject`
and `update`. The flexibility we added to the classic DirX Identity SCIM framework
(dxi-identity `0304fb8`, `d4aee86`, `9b85f7f`) has not been carried over.

**Approach:** Let the attribute names produced by the DirX Identity mapping define where a
value goes in the SCIM resource, and let the type information come from the SCIM schema
(built-in RFC 7643 core schemas, provider discovery through `/Schemas` and `/ResourceTypes`, a
schema file, or properties). All operations (create, PUT, PATCH, read, filter, `attributes`
parameter, schema discovery) use one model, so the names you read are the names you write.

**Success signal:** You can provision a custom extension, for example
`urn:acme:scim:schemas:extension:hr:2.0:User:costCenter`, typed multi-valued values
(`emails@work`) and booleans (`active`) with the unmodified `ScimConnector` and configuration
only. The enterprise sample runs without the subclass, and `./gradlew.bat check verifyTemplate`
passes.

## Principles

* **Standards first.** Use RFC 7643/7644 constructs wherever possible: schema and resource type
  definitions, PATCH paths, filter syntax and media types. Properties exist only for small
  adjustments that have no standard representation. There is no proprietary mapping format.

## Gap analysis: dxi-identity fixes vs. SDK today

| # | dxi-identity change | SDK status (evidence) | Gap |
|---|---|---|---|
| 1 | `application/scim+json` request content type. `Accept: application/scim+json, application/json` (0304fb8, `CXFRSSender`, `ScimCommandProducer`) | `ScimConnector.createClient` sets the default `Accept` header, but `RestClient.postJson/putJson/patchJson` override it with `Accept: application/json` and `RestRequest.Builder.json()` always sends `Content-Type: application/json` | **Yes.** Strict providers reject these requests. |
| 2 | Strict response validation: `Resources` must be an array of objects, each with a non-empty string `id`; a non-object payload is an error; numeric paging values; a ListResponse without `Resources` is valid only with `totalResults == 0` (0304fb8, `ScimRspEvaluator`) | `search()` iterates `page.path("Resources").values()`. A non-array `Resources` is silently treated as an empty page, which ends the search as if it were complete. `toConnectorObject` accepts non-string ids. | **Partial.** Silent truncation of search results is possible. |
| 3 | DSML filter → SCIM filter with escaping and validation (0304fb8) | `ScimFilterTranslator` covers the whole filter tree and escapes values. Better than the old implementation. | Attribute names are passed through unchanged. Typed and extension names cannot be filtered. Unquoted value types come from a separate list (`scim.nonStringAttributes`), not from the schema. |
| 4 | Boolean and number scalars in responses (0304fb8) | `Json.toValue` already handles them. | No |
| 5 | Request values typed with `{b}`/`{n}`/`{s}` hints or inference (d4aee86) | Values are sent with their Java type. Values from a mapping are usually strings, so `"active":"true"` is sent instead of `true`. | **Yes** |
| 6 | Nested `a.b`, typed multi-valued `a@type` / `a@type.sub`, extension URNs `urn:…:User:attr`, `urn:…:User.attr` and `urn:…:User::attr` on create; RFC 7644 PATCH paths (`emails[type eq "work"].value`, `urn:…:User:attr`) (d4aee86) | Only dotted names are supported. Complex multi-valued values are possible only as JSON object strings. **Bug:** `Json.set` splits on `.`, so `urn:…:enterprise:2.0:User.department` (the name the read path produces) becomes `{"urn:…:enterprise:2":{"0:User":{"department":…}}}`. The PATCH path uses `.` instead of `:`. `schemas` does not list extension URIs. | **Yes** |
| 7 | Symmetric read naming: typed elements are flattened to `attr@type.sub` and `value` is omitted (d4aee86) | `Json.toAttributes` turns arrays of complex values into JSON strings. Extension attributes come back as `urn:…:User.department`. Read names do not match the names you write. | **Yes** |
| 8 | Debug logging of request and response payloads (9b85f7f) | `RestClient` has no wire logging at all. | **Yes.** The old implementation also logs passwords and tokens. Do not port it as is; add redaction. |
| 9 | (implicit) No code needed for new schemas | `schemas(objectType)` returns no URIs for custom endpoints. Object types are fixed in `@ConnectorInfo`. No `SchemaOp`. | **Yes** |

## Target design

### 1. Attribute naming grammar (the mapping contract)

DirX Identity mappings produce attribute names in this grammar. It is a superset of the
dxi-identity grammar, so existing mappings keep working:

```
name       := [ schemaUri sep ] attrPath [ typeHint ]
schemaUri  := "urn:" … (absolute URI, e.g. urn:ietf:params:scim:schemas:extension:enterprise:2.0:User)
sep        := ":" | "::" | "."           ("." only directly after the resource segment, e.g. ...:2.0:User.dept)
attrPath   := attr [ "@" type ] [ "." subAttr ]
typeHint   := "{b}" | "{n}" | "{s}"      (optional per-name override of the schema type)
```

The canonical separator is `:`. Inputs with `.` or `::` are normalized, which fixes the current
URN dot-splitting bug (gap 6).

| Mapping name | Create/PUT JSON | PATCH `path` | Filter (`eq "x"`) | Read name |
|---|---|---|---|---|
| `userName` | `"userName":"x"` | `userName` | `userName eq "x"` | `userName` |
| `name.givenName` | `"name":{"givenName":"x"}` | `name.givenName` | `name.givenName eq "x"` | `name.givenName` |
| `emails@work` | `"emails":[{"type":"work","value":"x"}]` | `emails[type eq "work"].value` | `emails[type eq "work" and value eq "x"]` | `emails@work` |
| `addresses@work.locality` | `"addresses":[{"type":"work","locality":"x"}]` | `addresses[type eq "work"].locality` | `addresses[type eq "work" and locality eq "x"]` | `addresses@work.locality` |
| `members.value` | `"members":[{"value":"a"},{"value":"b"}]` | `members` (value objects) | `members.value eq "x"` | `members.value` |
| `emails` (whole elements as JSON object strings) | array of objects | `emails` | `emails eq "x"` | `emails`, only if requested explicitly (see Read path) |
| `urn:…:enterprise:2.0:User:department` | `"urn:…:User":{"department":"x"}`, URI added to `schemas` | `urn:…:User:department` | `urn:…:User:department eq "x"` | `urn:…:User:department` |
| `urn:…:enterprise:2.0:User:manager.value` | `"urn:…:User":{"manager":{"value":"x"}}` | `urn:…:User:manager.value` | same | same |
| `active` (schema type boolean) | `"active":true` | value `true` | `active eq true` | `active` |
| `employeeNumber{s}` | forced string | | | `employeeNumber` |

New package-private/public helper `ScimPath`: parses a name into
`(schemaUri?, attribute, type?, subAttribute?, hint?)` and renders it as a JSON location, a
PATCH path, a filter `attrPath`/`valuePath`, an `attributes` query parameter entry, and a
canonical read name.

### 2. Schema model (where the type information comes from)

New `ScimSchemaModel`: for each object type, a resource type (endpoint, core schema, extension
schemas with their `required` flag) and attribute definitions with the RFC 7643 §7 fields
(`type`, `multiValued`, `subAttributes`, `mutability`, `returned`, `caseExact`). Sources are
merged in this order; a later source overrides an earlier one:

1. **Built-in** RFC 7643 definitions of the core User and Group schemas and the EnterpriseUser
   extension, shipped as a JSON resource in the jar. This preserves today's defaults:
   `DEFAULT_MULTI_VALUED`, and `active` as a boolean.
2. **Discovery** (`scim.discovery = lazy | init | off`, **default `lazy`**, decision 2):
   `GET /ResourceTypes` and `GET /Schemas` on the first operation that needs the model, cached
   per connector instance. A 401/403/404/501 response or an unparsable document logs a warning
   and falls back to the built-in definitions; discovery never blocks provisioning. The README
   and developer guide explain how to set `scim.discovery=off` (optionally with
   `scim.schemaDefinitions`) when a provider's `/Schemas` returns invalid or incomplete data.
3. **Definition file(s)** (`scim.schemaDefinitions`, multi-valued; each value is inline JSON if
   it starts with `{` or `[`, otherwise a file path; decision 5) in the RFC 7643 format: `Schema` (§7) and
   `ResourceType` (§6) resources, either as single resources or as the ListResponse returned by
   `/Schemas` and `/ResourceTypes`. The same parser handles discovery and files. This covers
   providers without discovery or with incorrect discovery data, and needs no new
   configuration language (decision 4: no proprietary mapping format).
4. **Properties** for small adjustments: the existing `scim.multiValuedAttributes` and
   `scim.nonStringAttributes`, plus the new `scim.attributeTypes`
   (`name=boolean|integer|decimal|string|dateTime|binary|reference|complex`).
5. **Name hints** (`{b}`/`{n}`/`{s}`) for each value.

Unknown attributes pass through as strings, as today. With `scim.strictSchema=true`, they are
rejected with `INVALID_REQUEST`.

### 3. Resource and object types

* New `scim.resourceTypes` (multi-valued), for example
  `Account=Users;schema=urn:ietf:params:scim:schemas:core:2.0:User;extensions=urn:ietf:params:scim:schemas:extension:enterprise:2.0:User`.
  It is merged with `scim.endpoints` (kept for compatibility) and with discovered resource types.
* `schemas` on create/PUT = the core schema, plus required extensions, plus every extension
  whose attributes are present (RFC 7643 §3). Today this is empty for custom endpoints.
* Optional `scim.attributeAliases` (multi-valued),
  `department=urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:department`. The alias
  applies on write, read, filter and `attributesToGet`. It lets existing mappings keep flat names
  and replaces the renaming logic of `EnterpriseScimConnector`.

### 4. Value conversion (gap 5)

Values are converted by the schema type, which the hint can override:

* boolean: `true`/`false`, case-insensitive
* integer: `Long`
* decimal: JSON number from a `BigDecimal` string
* dateTime: validated xsd:dateTime string
* binary: Base64
* reference and string: unchanged
* complex: JSON object string, or assembled from sub-attribute names

An invalid value raises `ConnectorException(INVALID_REQUEST)` naming the attribute. The value is
never echoed, because it could be a secret. **We do not port blind `isNumeric` inference**: it
would turn `employeeNumber "00042"` into `42`. It is available as opt-in only
(`scim.inferValueTypes=true`).

### 5. Write path

* New `ScimResourceWriter`, used by `toResource` and PUT read-modify-write. It replaces
  `Json.toObject`, `Json.apply` and `expandComplexValues` inside the SCIM module:
  * Several `emails@…` names merge into one array, with one element per type.
  * Sub-attributes of the same type merge into the same element.
  * Whole elements as JSON object strings are still accepted.
* `ScimPatch` becomes path-aware and builds paths through `ScimPath`:
  * ADD of a typed value is sent as `add` on `emails` with `[{"type":"work","value":…}]`. This
    avoids `noTarget` when the element does not exist yet.
  * REPLACE of a typed name is controlled by `scim.typedReplace = filter | removeAdd`
    (decision 3):
    * `filter` (default): `replace` on `emails[type eq "work"].value`. If no element of that
      type exists, the provider may return `400 noTarget`; this error is passed through.
    * `removeAdd`: `remove` on `emails[type eq "work"]`, then `add` on `emails` with
      `[{"type":"work","value":…}]`, in the same PATCH request. Use it for providers that return
      `noTarget`. Sub-attributes of the element that are not mapped (e.g. `primary`) are lost.
    * A REPLACE without values is sent as `remove` on `emails[type eq "work"]` in both styles.
  * DELETE with values of a typed name is sent as `remove` on
    `emails[type eq "work" and value eq "x"]`.
  * Extension paths use `urn:…:attr`.
* Media types (gap 1): requests send `Content-Type: application/scim+json` and
  `Accept: application/scim+json, application/json`. `scim.contentType` lets lenient or broken
  providers fall back to `application/json`. This needs additive `rest` API:
  `RestRequest.Builder.json(JsonNode, String contentType)`. `ScimConnector` builds its requests
  through `client.send(...)` instead of `postJson`/`putJson`/`patchJson`.

### 6. Read path

* New `ScimResourceReader`, replacing `Json.toAttributes` in `toConnectorObject`. There is one
  naming scheme only (decision 1: `typed`, no `legacy` mode, no `scim.attributeNaming` property):
  * Complex multi-valued elements with `type` are returned as `attr@type[.sub]` (`value` is
    omitted).
  * Elements without `type` are returned as `attr.sub`, with all values of the sub-attribute
    across elements (e.g. `members.value`, `members.display`).
  * Extension attributes use the canonical `urn:…:attr`.
  * These are the same names the write path accepts.
  * Note: for untyped elements with several sub-attributes (e.g. two `addresses` without
    `type`), `attr.sub` loses which values belong to the same element. If the mapping requests
    the bare name `attr` explicitly, the reader also returns each element as a JSON object
    string under `attr`, the same form the writer accepts. This keeps such cases lossless
    without a separate naming mode.
* Response validation (gap 2):
  * `Resources` must be an array of objects with a non-empty string `id`.
  * A non-object payload is an error.
  * A missing `Resources` is accepted only if `totalResults` is 0 or missing and the page is
    empty.
  * Errors are reported as `ConnectorException(OTHER, "malformed SCIM response: …")`. Results are
    never silently truncated.
* The `attributes` query parameter is translated through `ScimPath` and aliases. `emails@work`
  becomes `emails`, and an extension name becomes `urn:…:attr`. `isRequested` matches canonical
  names.

### 7. Filters (gap 3)

`ScimFilterTranslator` gets an attribute resolver (name → `ScimPath`) and a type lookup from the
model:

* Typed names render as `valuePath`, for example `emails[type eq "work" and value eq "x"]`.
* Extension names render as `urn:…:attr`.
* Unquoted values (boolean, number) follow the schema type. `scim.nonStringAttributes` remains
  as an override.
* The existing injection validation stays. `ATTRIBUTE_PATH` is applied to the resolved path,
  not to the raw mapping name.

### 8. Schema discovery for the host (`SchemaOp`)

`ScimConnector` additionally implements `SchemaOp`. Adding an interface is binary compatible.
`schema()` reports the model's attributes under their canonical mapping names (`emails@work`
cannot be enumerated, so it reports `emails` and `emails.value`, and the type variants when
`canonicalValues` exist). Type mapping:

| SCIM | SDK |
|---|---|
| boolean | `BOOLEAN` |
| integer | `LONG` |
| binary | `BINARY` |
| `password` attribute | `SECRET` |
| `mutability=readOnly` | `asReadOnly()` |
| `multiValued` | `asMultiValued()` |

This lets the mapping editor offer the target attributes.

### 9. Logging (gap 8, a safer port of 9b85f7f)

Logging is added to `RestClient` through `System.Logger`. The logger comes from
`ConnectorContext.logger(...)`, so DirX Identity routes it into its own logging. It is passed to
the `RestClient` builder and defaults to `System.getLogger`. This adds no dependency and works
with JPMS:

* `DEBUG`: method, URL without query values, status and duration.
* `TRACE`: headers and bodies, truncated to `rest.logMaxBodyBytes` (default 4096), only when
  `rest.logBodies=true`.
* Always redacted: the `Authorization`, `Cookie`, `Set-Cookie` and API-key headers, and the JSON
  fields `password`, `secret`, `token`, `client_secret` and `access_token`, case-insensitive and
  configurable through `rest.logRedactFields`.

### 10. Extension hooks stay

The protected hooks keep their signatures: `endpoint`, `schemas`, `isMultiValued`, `toResource`,
`toConnectorObject`, `filterTranslator` and `createClient`. Their default implementations
delegate to the model. New protected hooks are `schemaModel()` and `resolve(objectType, name)`.
Subclasses remain possible for logic that is not mapping logic, for example deriving
`displayName`.

### 11. Group membership in both directions (decision 6)

* Group side: the mapping writes `members.value` on the Group object type. This uses the normal
  write path; members are added and removed through PATCH on `members[value eq "<id>"]`.
* User side: `User.groups` is read-only in RFC 7643 §4.1.2. Modifications of `groups` or
  `groups.value` on a User are therefore never sent to `/Users`. Instead they become one
  `PATCH /Groups/{groupId}` per changed group, with `add` on `members` (`[{"value":"<userId>"}]`)
  or `remove` on `members[value eq "<userId>"]`. This replaces `processUserToGroups` of the old
  framework. No property is needed because the standard makes it unambiguous.
  * On create, `groups` values are applied after the user has been created and its `id` is
    known.
  * REPLACE reads the current `groups` of the user and computes the groups to add and remove.
  * The group endpoint is the endpoint of the resource type that uses the core Group schema
    (`Groups` by default).
  * The updates are not atomic across groups. When one PATCH fails, the connector reports the
    error with the ids of the groups that were and were not changed. Patches already applied
    are not rolled back.
  * On read, `groups.value` (and `groups.display`) is returned as usual.

## Compatibility

* No change to the `api` module. `rest` changes are additive. New classes in `scim`. The class
  hierarchy is unchanged; see the deferred item in `deferred-work.md`.
* Default behavior changes (to be listed in `CHANGELOG.md`):
  * The content type is `application/scim+json`. The fallback property is `scim.contentType`.
  * String values of attributes the schema declares as boolean or integer (e.g. `active`) are
    converted. This fixes a bug.
  * Malformed list responses now fail instead of being truncated.
* Names with `@`, `{x}` or URN `:` attributes were not supported before, so supporting them does
  not change existing mappings.
* `urn:…:User.attr` was already broken on write. It is now normalized on write.
* Read names change to `typed` naming (decision 1). The 1.1.0 read naming is removed without
  a compatibility mode, because version 1 is not in productive use yet.
* Schema discovery is on (`lazy`) by default (decision 2). It adds up to two GET requests per
  connector instance.
* `groups` on a User was sent to `/Users`, where providers reject or ignore it. It is now
  translated into Group PATCH requests (decision 6).

## Work breakdown

| Phase | Content | Main files | Depends on |
|---|---|---|---|
| P1 Compatibility port | Media types; response validation; `RestRequest.Builder.json(node, contentType)` | `rest/RestRequest.java`, `scim/ScimConnector.java` | – |
| P2 Naming | `ScimPath` parser and renderer; URN normalization (bug fix) | `scim/ScimPath.java` (new) | – |
| P3 Schema model | Built-in core JSON, properties, definition files, discovery, `SchemaOp` | `scim/ScimSchemaModel.java`, `scim/ScimAttributeDefinition.java`, `scim/src/main/resources/…/core-schemas.json` (new) | P2 |
| P4 Write | `ScimResourceWriter`, value conversion, `schemas` array, path-aware `ScimPatch`, PUT apply | `scim/ScimResourceWriter.java` (new), `ScimPatch.java`, `ScimConnector.java` | P1–P3 |
| P5 Read and filter | `ScimResourceReader`, `attributes` parameter, resolver in `ScimFilterTranslator` | `scim/ScimResourceReader.java` (new), `ScimFilterTranslator.java`, `ScimConnector.java` | P2, P3 |
| P6 Config and sample | `scim.resourceTypes`, `scim.attributeAliases`; enterprise sample becomes configuration only (keep the subclass only for `displayName` derivation); documentation, including a README/developer-guide note on `scim.discovery=off` for providers with invalid `/Schemas` data | `samples/scim/*`, `README.md`, `docs/developer-guide.md`, `samples/README.md`, `CHANGELOG.md`, `ScimConnector` Javadoc table | P4, P5 |
| P7 Logging | Redacted `System.Logger` wire logging | `rest/RestClient.java` | – |
| P8 Membership | User-side membership (`groups` on a User) translated into PATCH of Group `members`, as `processUserToGroups` did; no configuration (design section 11) | `ScimConnector.java`, `scim/ScimMembership.java` (new) | P4 |

P1, P2 and P7 can start in parallel.

## Test plan

* `ScimPathTest`: table-driven over the naming table above, including normalization of the
  `::` and `.` URN forms and rejection of invalid or injected names.
* Round-trip test: for each name/value pair, write with the writer, read with the reader in
  with the reader, and expect the same name and value.
* `ScimPatch` tests for typed ADD, REPLACE (both `scim.typedReplace` styles) and DELETE,
  extension paths and typed values.
* Value conversion tests: boolean, integer and decimal; invalid values with no value in the
  error message; `{s}` keeping leading zeros.
* `FakeScimServer` extensions:
  * a strict media-type mode that rejects `application/json` requests
  * `/Schemas` and `/ResourceTypes` endpoints
  * extension objects in stored resources
  * `valuePath` filters, at least `type eq` combined with `and`
* Port the scenarios from dxi-identity `ScimCompatibilityTest`:
  * a non-array `Resources`
  * a resource without an id
  * a scalar payload
  * an empty ListResponse
  * an `application/json` response to a `scim+json` request
  * numeric paging values
* Contract tests (`ConnectorContractTests`) run against a configuration-only enterprise
  setup. They replace the dependency on the subclass in `EnterpriseScimConnectorContractTest`.
* A logging redaction test that captures `System.Logger` output.
* Membership tests against `FakeScimServer`: group-side `members.value` add, remove and replace;
  user-side `groups` on create, add, delete and replace (expected Group PATCH requests); a
  partial failure reports the changed and unchanged group ids.
* Gate: `./gradlew.bat check verifyTemplate`.

## Decisions (all resolved 2026-12-09)

1. ~~**Default read naming**~~ **Decided (2026-12-09): `typed` naming only.** Version 1 is not
   in use, so the behavior change is acceptable. The `legacy` mode is dropped.
2. ~~**Default discovery**~~ **Decided (2026-12-09): `lazy` by default**, with a README note on
   setting `scim.discovery=off` when `/Schemas` does not return valid data.
3. ~~**Typed REPLACE style**~~ **Decided (2026-12-09): replace on a filter path by default;
   `scim.typedReplace=removeAdd` as an option.** No automatic retry on `noTarget`.
4. ~~**Configuration format**~~ **Decided (2026-12-09): properties for small adjustments plus
   RFC 7643 JSON** (`Schema` and `ResourceType` resources, as returned by `/Schemas` and
   `/ResourceTypes`). No proprietary mapping format. Standards are used wherever possible.
5. ~~**Host constraints**~~ **Decided (2026-12-09): inline JSON or file path, detected
   automatically.** The DirX Identity host can store multi-line property values. Each value of
   the multi-valued `scim.schemaDefinitions` that starts with `{` or `[` is parsed as inline
   RFC 7643 JSON. Any other value is a file path, resolved against the JVM working directory.
   A host configuration directory API (`ConnectorContext.configurationDirectory()`) is deferred.
6. ~~**Membership direction (P8)**~~ **Decided (2026-12-09): in scope, both directions.**
   User-side `groups` modifications are translated automatically into Group `members` PATCH
   requests (design section 11).
