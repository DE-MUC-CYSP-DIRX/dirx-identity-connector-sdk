---
title: 'Mapping-driven SCIM connector on a protocol-neutral structured SDK attribute model'
type: feature
ticket: ''
created: '2026-12-09'
updated: '2026-12-09'
revision: 3
status: built
review: quick
review_source: pinned
lenses_ran: [quick]
baseline_revision: 'c975606'
risk: medium
context:
  - docs/adr/0001-structured-attribute-model.md
  - docs/api-design.md
  - api/src/main/java/solutions/dirx/identity/connector/sdk/api/model/
  - scim/src/main/java/solutions/dirx/identity/connector/sdk/scim/
  - rest/src/main/java/solutions/dirx/identity/connector/sdk/rest/
  - jdbc/src/main/java/solutions/dirx/identity/connector/sdk/jdbc/
  - samples/csv/src/main/java/solutions/dirx/identity/connector/sdk/samples/csv/
  - test/src/main/java/solutions/dirx/identity/connector/sdk/test/
  - samples/scim/
  - 'dxi:components/provisioning/libraries/dirx-dxi-connector-sdk-adapter (SpmlToSdk, SdkToSpml, SdkConnectorAdapter)'
  - 'dxi-identity@0304fb8 fix(scim): port customer compatibility fixes to v9'
  - 'dxi-identity@9b85f7f fix(logging): enhance logging for REST requests and responses'
  - 'dxi-identity@d4aee86 fix(scim): enhance SCIM request transformation for nested attributes'
  - 'https://www.rfc-editor.org/rfc/rfc7644#section-3.5.2'
---

## Revision history

| Rev | Date | Content | State |
|---|---|---|---|
| 1 | 2026-12-09 | Flat-name design: the SCIM connector parses DirX mapping names (`name.givenName`, `emails@work`, `urn:…:User:dept`, `{b}` hints). Phases P1–P8. | Implemented, `759cf05`…`c975606` |
| 2 | 2026-12-09 | [ADR 0001](../docs/adr/0001-structured-attribute-model.md): structured SDK API; flat grammar in a host-side module `flat`; connectors do not convert strings; two SDK deviations from RFC 7644. | Superseded by revision 3, not implemented |
| 3 | 2026-12-09 | Review of revision 2: the model is protocol-neutral (JDBC and CSV benefit, not only SCIM); connectors convert values for their target; `flat` is two-way and also serves flat-storage connectors (CSV); modifications follow RFC 7644 section 3.5.2 without deviation. Phases S1–S8. | Ready for development |

Revision 1 is kept as [plan-scim-mapping-driven-schema.v1.md](plan-scim-mapping-driven-schema.v1.md).
The decisions of revisions 1 and 2 and their status are listed under [Decisions](#decisions).

## Intent

**Problem:** Revision 1 lets DirX Identity mappings define the SCIM resource structure, but it
does so in the attribute *name*. The SDK API carries only flat scalar attributes, so the SCIM
connector parses a DirX-specific naming grammar. IAM Next (JSON-native), Evidian IGA and
Evidian Orbion would have to flatten their objects into that grammar, and the connector parses
them back. The round trip loses data (untyped elements, two elements of the same type, element
correlation, dots in names). Other connectors cannot use structured data at all: JDBC could
store a complex attribute in columns or a child table, but the API cannot express it.

**Approach:** The SDK API carries a protocol-neutral, structured, typed model (`ComplexValue`,
`AttributePath`). RFC 7643 defines the attribute characteristics and RFC 7644 the paths,
filters and modification semantics, without SDK deviations. Each connector maps the model to
its target: SCIM to JSON and PATCH, JDBC to columns and child tables, CSV to flat columns. Each
connector converts values to the types of its target with a shared conversion helper. The DirX
naming grammar becomes a reusable, two-way *flat projection* (new optional module `flat`). The
DirX adapter uses it on the host side; the CSV connector uses it on the target side. The SCIM
connector keeps everything that is protocol logic from revision 1: media types, response
validation, schema model and discovery, resource types, value conversion, PATCH building,
membership, logging.

**Success signal:**
* A JSON-native host provisions a user with two untyped `addresses`, `emails` with `primary`,
  the enterprise extension and a custom extension attribute through the unmodified
  `ScimConnector`, and reads the same structure back.
* The same structured user is stored by `JdbcConnector` with `emails` in a child table, and
  filters on `emails[type eq "work"]` work in SQL.
* The DirX adapter, through `flat`, provisions the revision 1 naming table (`emails@work`,
  `urn:…:User:department`, `active` as boolean) unchanged.
* `./gradlew.bat check verifyTemplate` passes.

## Principles

* **Standards first, without deviation.** RFC 7643 attribute characteristics, RFC 7644 paths,
  filters and PATCH semantics. Where RFC 7644 defines no semantics for a path form, the SDK
  rejects it with `INVALID_REQUEST` instead of inventing one. Where the RFC is ambiguous,
  section 1.6 states the reading and the text it rests on.
* **Protocol-neutral model.** The API is plain Java. RFC 7643/7644 define its meaning, not its
  representation. JSON exists only inside connectors that speak JSON (SCIM, REST) and in the
  JSON object strings of `flat`.
* **Connectors convert for their target.** The API carries typed values. Each connector converts
  them to the types of its target system with the shared `ValueConversion` rules and its own
  target schema.
* **Structured API only.** The connector API has no flat variant. Every host (DirX Identity,
  IAM Next, Evidian IGA, Evidian Orbion) implements its own adapter to the structured API;
  `flat` is an optional library for such adapters.
* **Host conventions stay on the host side.** No connector module parses `@type` names or
  `{b}`/`{n}`/`{s}` hints, except through `flat` for flat storage (CSV).
* **Evolve, do not revert.** Revision 3 starts from `c975606`. Code moves or is reworked in
  place; working protocol logic is kept.

## Gap analysis (revision 1, still valid)

The gaps against the dxi-identity fixes are unchanged; revision 1 closed them. Revision 3 changes
*where* gaps 3, 6, 7 and 9 are closed.

| # | dxi-identity change | Closed by | Revision 3 |
|---|---|---|---|
| 1 | `application/scim+json` content type and `Accept` | P1 | unchanged |
| 2 | Strict ListResponse/resource validation | P1 | unchanged |
| 3 | Filter names for typed and extension attributes; unquoted values by type | P5 | Connector renders `AttributePath`/`ElementMatch` and converts literals by schema type; `flat` translates flat names |
| 4 | Boolean and number scalars in responses | – | unchanged |
| 5 | Request values typed by hints or schema | P4 | unchanged in the connector (`ValueConversion` by SCIM schema type); hints in `flat` |
| 6 | Nested, typed and extension names on create; RFC 7644 PATCH paths | P2, P4 | Connector receives `ComplexValue` and paths; `flat` parses the grammar |
| 7 | Symmetric read naming | P5 | Connector returns `ComplexValue`; `flat` produces flat read names |
| 8 | Redacted wire logging | P7 | unchanged |
| 9 | No code for new schemas; `SchemaOp` | P3, P6 | `SchemaOp` reports complex attributes with sub-attributes; `flat` derives the flat schema |

## What happens to P1–P8

| Phase (commit) | Content | Revision 3 |
|---|---|---|
| P1 (`759cf05`) | Media types, response validation, `RestRequest.Builder.json(node, contentType)` | **Keep** |
| P2 (`d746639`) | `ScimPath` grammar | **Split.** The parser (URN separator normalization, `@type`, hints) moves to `flat` as `FlatName`. SCIM rendering (PATCH path, filter `valuePath`, `attributes` parameter) is reimplemented over `AttributePath` in package-private `ScimPaths`. `ScimPath` is deleted. |
| P3 (`ac6bb31`) | `ScimSchemaModel`, built-in schemas, discovery, definition files, `SchemaOp` | **Keep.** Lookup keys change from `ScimPath` to `AttributePath`. `toSchema()` reports complex attributes with `subAttributes`, `canonicalValues` and `caseExact` instead of flattened entries. |
| P4 (`995bee7`) | `ScimResourceWriter`, value conversion, `schemas` array, `ScimPatch` | **Rework.** JSON is built from `ComplexValue`. The value conversion stays in the connector and moves onto the shared `ValueConversion` rules plus SCIM specifics (`scim.inferValueTypes`). `@type` merging moves to `flat`. `ScimPatch` maps RFC operations one to one. |
| P5 (`9c75a3d`) | `ScimResourceReader`, `attributes` parameter, filter resolver | **Rework.** The reader returns `ComplexValue`. Flat read naming moves to `flat`. |
| P6 (`ddb49ff`) | `scim.resourceTypes`, `scim.attributeAliases`, config-only enterprise sample | **Keep** resource types and sample. **Move** aliases to `flat` (`flat.attributeAliases`); aliases target flat names such as `workMail=emails@work`. |
| P7 (`2c3ee4b`) | Redacted wire logging | **Keep** |
| P8 (`c975606`) | User `groups` → Group `members` PATCH | **Keep** the Group PATCH logic. The input contract changes (section 2, Membership). |

## Target design

### 1. API model (S1)

All types are in `solutions.dirx.identity.connector.sdk.api.model`. The module stays JDK-only.
Nothing in this section is SCIM-specific; SCIM, JDBC, CSV and REST map it in sections 2–4.

#### 1.1 Values

Scalar values: `String`, `byte[]`, `Boolean`, `Integer`, `Long`, `BigDecimal`, `Instant`,
`SecretValue`. Structured value: `ComplexValue`.

* `ComplexValue(List<Attribute> attributes)`: sub-attributes with unique names, compared
  case-insensitively. Lookup `attribute(name)`, `first(name)`; factory `ComplexValue.of(...)`.
* Nesting is allowed by the type. Connectors reject depths their target cannot represent with
  `INVALID_REQUEST` (SCIM: one level, RFC 7643 section 2.3.8).
* A `ComplexValue` must not contain a `SecretValue` at any depth. The constructor throws
  `IllegalArgumentException`. Secrets stay top-level attributes.
* `equals`/`hashCode` (structural equality): sub-attribute names case-insensitive, sub-attribute
  order ignored, values compared in order with `Attribute` value equality. Matching (section
  1.5) is a different, schema-aware relation.

#### 1.2 Schema

* `AttributeType` adds `DECIMAL`, `DATE_TIME`, `COMPLEX`.
* `AttributeInfo` adds `List<AttributeInfo> subAttributes` (only for `COMPLEX`),
  `List<String> canonicalValues` (for example `work`, `home` for `emails.type`) and
  `boolean caseExact` (default `false`), with the RFC 7643 section 7 meaning.
* Existing factory methods stay; new `withSubAttributes(...)`, `withCanonicalValues(...)`,
  `asCaseExact()`.

#### 1.3 Value conversion

`ValueConversion.convert(String attributeName, Object value, AttributeInfo target)` converts a
value to the Java type of `target`. Connectors call it with their *target* schema before they
write values or render filter literals. It throws `ConnectorException(SCHEMA_VIOLATION)` naming
the attribute but not the value. `JdbcValues` already uses `SCHEMA_VIOLATION` for this case.

| Target type | Accepted values | Result |
|---|---|---|
| `STRING` | `String`, `Boolean`, `Integer`, `Long`, `BigDecimal`, `Instant`, `byte[]`, `SecretValue` | canonical text (`true`, `42`, `BigDecimal.toPlainString()`, `Instant.toString()`, Base64 for `byte[]`); `SecretValue` stays a `SecretValue` |
| `BOOLEAN` | `Boolean`; `String` `true`/`false` (trimmed, case-insensitive) | `Boolean` |
| `INTEGER`, `LONG` | `Integer`, `Long`; `BigDecimal` and `String` if integral and in range | `Integer` or `Long` |
| `DECIMAL` | `Integer`, `Long`, `BigDecimal`; `String` in `BigDecimal` syntax | `BigDecimal` |
| `DATE_TIME` | `Instant`; `String` in ISO 8601 with offset (`OffsetDateTime.parse`) | `Instant` |
| `BINARY` | `byte[]`; `String` in Base64 | `byte[]` |
| `SECRET` | `SecretValue`; `String` | `SecretValue` |
| `COMPLEX` | `ComplexValue` (sub-attributes converted recursively); a scalar if `target` has a `value` sub-attribute | `ComplexValue`; a scalar becomes `{value=<converted scalar>}` (RFC 7643 section 2.4) |

* An attribute unknown to the target schema keeps its value unchanged.
* Connectors may add target-specific rules on top, for example SCIM `scim.inferValueTypes` for
  unknown attributes or JDBC SQL types. They must not contradict the table.

#### 1.4 Paths and filters

`AttributePath(String attribute, @Nullable SearchFilter selector, @Nullable String subAttribute)`:

* `attribute` is a simple name or a fully qualified extension name
  (`urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:department`). The URN prefix ends
  at the last `:`; attribute names cannot contain `:`. Connectors without schema extensions use
  simple names only.
* `selector` is allowed on multi-valued attributes only (RFC 7644 `valuePath`). On a multi-valued
  complex attribute, its leaves name sub-attributes. On a multi-valued scalar attribute, its
  leaves name `value`, the value itself (RFC 7644 section 3.5.2.2, "a complex filter is
  specified comparing a value").
* `subAttribute` is allowed on complex attributes only.
* `parse(String)` and `toString()` use the RFC 7644 path notation (`PATH = attrPath /
  valuePath [subAttr]`): `attr`, `attr.sub`, `attr[filter]`, `attr[filter].sub`, each with an
  optional URN prefix. `parse` rejects other forms with `IllegalArgumentException`. The notation
  is used in code, configuration and messages; connectors render paths in their own form (SCIM
  PATCH path, SQL).

`SearchFilter` changes:

* Comparison values become typed: `Object value` holding a scalar type of section 1.1 except
  `SecretValue` and `byte[]`. The factories in `Filters` accept `String` and typed values.
  Connectors convert literals with `ValueConversion` against their target schema.
* Leaf `attribute` components are opaque strings at construction. They accept `attr` and
  `attr.sub` with an optional URN prefix. Connectors validate them. A flat host can therefore
  build a filter with flat names and hand it to `flat`.
* New node `ElementMatch(String attribute, SearchFilter condition)` (RFC 7644 `valuePath` in a
  filter). SCIM renders it as `attr[condition]`, JDBC as one `EXISTS` subquery.
  `FilterTranslator<T>` gets a default `elementMatch` method that throws
  `UNSUPPORTED_OPERATION`.
* New nodes `NotEquals`, `GreaterThan` and `LessThan` for RFC 7644 `ne`, `gt` and `lt`. They
  are not rewritten into `Not`/`And` compositions, because RFC 7644 evaluates each comparison
  per value of a multi-valued attribute (section 1.5): for values `[1, 2]`, `gt 1` is true but
  `ge 1 and not eq 1` is false. `toLdapString` renders them as compositions for logging only.
  `FilterTranslator<T>` gets default methods for the new nodes that throw
  `UNSUPPORTED_OPERATION`.
* Supported RFC 7644 filter subset (for `parse` and selectors): `eq`, `ne`, `co`, `sw`, `ew`,
  `pr`, `gt`, `ge`, `lt`, `le`, `and`, `or`, `not`, parentheses, and literals `true`, `false`,
  numbers and quoted strings. `null` literals are rejected. Round trips are semantic, not
  textual.

#### 1.5 Matching rules

One rule set for `FilterEvaluator`, `ModificationApplier`, selector evaluation and the "already
contains" check of ADD. Every connector that evaluates locally uses these helpers; connectors
that push evaluation to the target (SQL, SCIM) document where the target deviates (for example
database collation).

* Attribute and sub-attribute names: case-insensitive.
* Strings: case-insensitive unless the schema marks the attribute `caseExact`. Unknown
  attributes: case-insensitive (today's `FilterEvaluator` behavior).
* Numbers: `Integer`, `Long` and `BigDecimal` compare by numeric value. `Instant` by instant.
  `byte[]` by content. `SecretValue` never matches anything.
* A given `ComplexValue` is *contained* in an element if every given sub-attribute has a
  matching value in the element (subset match).
* Before comparing, a given value is converted with `ValueConversion` to the schema type of the
  attribute it is compared with (or to the Java type of the stored value if the attribute is
  unknown). A value that cannot be converted matches nothing.
* Each comparison (`eq`, `ne`, `gt`, …) is evaluated per value. A comparison on a multi-valued
  attribute is true if *any* value satisfies it (RFC 7644 section 3.4.2.2), so `ne "x"` is true
  for `["x", "y"]`. `Not` negates the whole comparison.
* A leaf filter on `attr.sub` of a multi-valued attribute is true if *any* element matches.
  Two leaves in an `And` may match different elements. `ElementMatch` requires *one* element
  to satisfy the whole condition.

#### 1.6 Modifications (RFC 7644 section 3.5.2)

`Modification(Operation operation, AttributePath path, List<Object> values)` with
`Operation { ADD, REPLACE, REMOVE }`.

* ADD and REPLACE need at least one value ("The operation MUST contain a value member"). REMOVE
  takes no values; removing specific values uses a selector. The constructor throws
  `IllegalArgumentException` otherwise.
* A single-valued target with more than one value fails with `INVALID_REQUEST`.
* Every modification has a path. Path-less RFC operations (`value` holds attributes of the
  resource) are expressed as one modification per attribute.
* Factories: `add(String path, Object... values)`, `replace(String path, Object... values)`,
  `remove(String path)`, and `removeValues(String attribute, Object... values)`. The latter
  builds the selector: scalars become `value eq v1 or value eq v2`; `ComplexValue`s become
  `(s1 eq a and s2 eq b) or …` over their scalar sub-attributes. `byte[]` and nested complex
  values throw `IllegalArgumentException`.
* The modifications of one update are applied in order, each to the result of the previous one,
  and atomically: if one fails, none takes effect. A connector that cannot be atomic documents
  it and reports which modifications were applied (SCIM membership, section 2).

The table cites RFC 7644 section 3.5.2 by operation and bullet number: *add n* is the n-th
bullet of section 3.5.2.1, *remove n* of 3.5.2.2, *replace n* of 3.5.2.3. "Unassign" means the
attribute has no value afterwards.

| Target | ADD | REPLACE | REMOVE |
|---|---|---|---|
| Single-valued scalar `attr` | set; replaces an existing value (add 5, add 7) | set (replace 2) | unassign (remove 2) |
| Multi-valued scalar `attr` | add values not yet contained (add 4, add 8) | replace all values (replace 3) | unassign (remove 3) |
| Multi-valued scalar `attr[sel]` | `INVALID_REQUEST` | replace each matching value by the given value (replace 6); no match: `NO_SUCH_ATTRIBUTE` (replace 8) | remove matching values (remove 4); no match: no change |
| Single-valued complex `attr` | given sub-attributes replace or add, others unchanged (add 3, add 5; see reading 1) | same (replace 5) | unassign (remove 2) |
| Single-valued complex `attr.sub` | rules of the sub-attribute; creates `attr` if unassigned (add 2) | same (replace 4) | unassign `sub` (remove 2) |
| Multi-valued complex `attr` | add elements not yet contained (add 4, add 8) | replace all elements (replace 3) | unassign (remove 3) |
| Multi-valued complex `attr[sel]` | given sub-attributes replace or add in every matching element (add 3, add 7; see reading 4); no match: `NO_SUCH_ATTRIBUTE` | replace every matching element by the given element (replace 6); no match: `NO_SUCH_ATTRIBUTE` (replace 8) | remove matching elements (remove 5); no match: no change |
| Multi-valued complex `attr[sel].sub` | set `sub` in every matching element (add 5, add 7; see reading 4); no match: `NO_SUCH_ATTRIBUTE` | set `sub` in every matching element (replace 7); no match: `NO_SUCH_ATTRIBUTE` (replace 8) | unassign `sub` in every matching element (see reading 2); no match: no change |
| Multi-valued complex `attr.sub` (no selector) | `INVALID_REQUEST` | `INVALID_REQUEST` | `INVALID_REQUEST` |

Further rules:

* REPLACE of an unassigned attribute behaves like ADD (replace 4).
* If ADD or REPLACE sets `primary` to `true` in an element of a multi-valued complex attribute
  whose schema has a `BOOLEAN` sub-attribute `primary`, the other elements get `primary=false`
  (RFC 7644 section 3.5.2).
* A complex value without sub-attributes, and a multi-valued attribute without values, are
  unassigned (remove 4, remove 5).
* Mutability follows RFC 7643 section 2.2 and RFC 7644 section 3.5.2, mapped to `AttributeInfo`:
  an attribute that is neither `creatable` nor `updatable` (`readOnly`) cannot be modified; an
  attribute that is `creatable` but not `updatable` (`immutable`) accepts only ADD while it is
  unassigned ("a client MAY add a value to an immutable attribute if the attribute had no
  previous value"). Unassigning a `required` attribute is not allowed either. Violations fail
  with `SCHEMA_VIOLATION`.

Readings where RFC 7644 is not explicit:

1. ADD on a single-valued complex attribute merges sub-attributes like REPLACE (replace 5). Add 3
   requires "a set of sub-attributes" and add 5 replaces "the existing value" of single-valued
   attributes. The sub-attributes are the single-valued attributes replaced here.
2. REMOVE on `attr[sel].sub` applies remove 2 to the sub-attribute of each selected element.
3. REMOVE with a selector that matches nothing succeeds without change. The member-removal
   example in section 3.5.2.2 says so ("If the user was not a member of this group, no changes
   should be made to the resource, and a success response should be returned"). The general
   `noTarget` description in section 3.12 ("a filter that yields no match") is read as covering
   REPLACE (replace 8) and ADD with a selector.
4. ADD with a selector on a multi-valued complex attribute resolves the target location like
   REPLACE: the selected elements, or their sub-attribute. A filter cannot describe a new
   element, so add 2 ("the attribute and value are added") does not apply, and no match is
   `noTarget`. ADD with a selector on a multi-valued scalar attribute has no target location
   that could take a value and fails with `INVALID_REQUEST`.

#### 1.7 Helpers

* `ModificationApplier.apply(ConnectorObject current, List<Modification> mods,
  @Nullable ObjectClassInfo schema)` applies section 1.6 to a copy and returns the result.
  For attributes unknown to the schema (or all, with `schema == null`) the multiplicity follows
  from the path: an `attr.sub` path makes `attr` a single-valued complex attribute (the only
  form in which that path is valid); otherwise the attribute is multi-valued, and complex if a
  value is a `ComplexValue`. This matches the no-schema mode of `flat` (section 3). Used by
  `InMemoryConnector`, the CSV connector, the SCIM PUT and `replaceAttribute` paths, and any
  connector without native partial updates.
* `FilterEvaluator.matches(filter, object, @Nullable ObjectClassInfo schema)` implements
  section 1.5. The existing two-argument method delegates with `null`.
* `AttributeProjection.project(ConnectorObject, Set<String> attributesToGet)`: see section 1.8.
* `StructureCheck.requireScalar(...)` for connectors without complex support. It rejects
  `ComplexValue`, paths with selector or sub-attribute, and `ElementMatch` with
  `INVALID_REQUEST`. Selectors on `value` of multi-valued scalars (`removeValues`) stay allowed;
  `StructureCheck.matchingValues(...)` evaluates them for such connectors.

#### 1.8 attributesToGet

* Entries are `attr` or `attr.sub` (no selectors).
* `attr.sub` returns `attr` as a `ComplexValue` (each element for multi-valued) with only the
  requested sub-attributes. It never returns a dotted attribute name.
* When `attr` and `attr.sub` are both requested, `attr` wins (full value).
* Connectors evaluate filters on the full object, then project.
* `SearchRequest.isRequested(name)` becomes path-aware: true for `attr` if `attr` or any
  `attr.sub` is requested. New `requestedSubAttributes(attr)`.

### 2. SCIM connector (S3)

Input and output are the structured model. The connector maps it to SCIM JSON and converts
values to the SCIM schema types.

| SDK | SCIM JSON |
|---|---|
| `userName = "x"` | `"userName":"x"` |
| `name = ComplexValue{givenName="x"}` | `"name":{"givenName":"x"}` |
| `emails = [ComplexValue{type=work, value=x, primary=true}, …]` | `"emails":[{"type":"work","value":"x","primary":true}, …]` |
| `urn:…:enterprise:2.0:User:department = "d"` | `"urn:…:User":{"department":"d"}`, URI added to `schemas` |
| `urn:…:enterprise:2.0:User:manager = ComplexValue{value="42"}` or `"42"` | `"urn:…:User":{"manager":{"value":"42"}}` |
| `active = Boolean.TRUE` or `"true"` | `"active":true` (schema type `boolean`) |

* **Write.** `ScimResourceWriter` converts each value with `ValueConversion` against the SCIM
  schema model (discovered, built-in, `scim.schemaDefinitions`, `scim.attributeTypes`), then
  renders `String` → string, `Boolean` → boolean, numbers → number, `Instant` → `dateTime`
  string, `byte[]` → Base64, `ComplexValue` → object, `SecretValue` → revealed string. Unknown
  attributes keep their Java type; with `scim.inferValueTypes=true`, strings that look like
  booleans or numbers are sent as such (P4, unchanged). The schema decides array versus single
  value. Complex values nested deeper than one level raise `INVALID_REQUEST`.
* **PATCH.** `ScimPatch` maps each `Modification` to one PATCH operation: `op` is `add`,
  `replace` or `remove`; `path` is the `AttributePath` rendered by `ScimPaths`; `value` is a
  single JSON value for single-valued targets and selector targets, an array for multi-valued
  targets; `remove` has no `value`. All modifications of one update go into one PATCH request,
  which the provider applies atomically (RFC 7644 section 3.5.2).
  * The connector does not reorder, merge or emulate operations.
  * Provider `400` with `scimType` `noTarget` maps to `NO_SUCH_ATTRIBUTE`. Because the request
    is atomic, the connector never reports success for it, not even when the failing operation
    is a `remove` that RFC 7644 defines as a successful no-op (section 1.6, reading 3).
    Providers that answer such a `remove` with `noTarget` need
    `scim.valuePathPatch=replaceAttribute`.
* **`scim.valuePathPatch = native | replaceAttribute`** (replaces revision 1
  `scim.typedReplace`). `native` (default) sends selector paths as above. `replaceAttribute` is
  for providers that do not support `valuePath` in PATCH paths, or answer unmatched `remove`s
  with `noTarget`. If an update contains a modification with a selector, the connector:
  1. reads the resource once, with `attributes` set to every attribute the update touches;
  2. applies *all* modifications of the update in order to that snapshot with
     `ModificationApplier` (a failure, such as `NO_SUCH_ATTRIBUTE` for replace 8, ends the
     update before anything is sent);
  3. sends one PATCH request with one `replace` of the final value (or `remove` if no value is
     left) per touched attribute, with `If-Match` when the read returned an `ETag`.
  The result is the RFC result and the update stays atomic. Without `ETag` support, a write by
  another client between read and PATCH can be overwritten; the documentation states this.
* **PUT.** With `scim.updateMethod=put` the connector reads the resource, applies all
  modifications with `ModificationApplier` and sends `PUT` (unchanged logic, new applier).
* **Read.** `ScimResourceReader` returns complex attributes as `ComplexValue` and extension
  attributes under their qualified names. No flattening. JSON values become Java values by
  schema type: `dateTime` → `Instant`, `decimal` → `BigDecimal`, `binary` → `byte[]`, otherwise
  by JSON type (P5 rules). `attributes` parameter entries are the paths of section 1.8; the
  connector applies `AttributeProjection` to the response.
* **Filters.** `ScimFilterTranslator` renders sub-attribute paths, qualified names and
  `ElementMatch` as `valuePath`. Literals are converted with `ValueConversion` against the
  schema type (or `scim.nonStringAttributes`), then rendered: strings and `dateTime` quoted,
  booleans and numbers unquoted.
* **Schema.** `schema()` reports complex attributes with `subAttributes`, `canonicalValues` and
  `caseExact`; extension attributes under qualified names; `DECIMAL`, `DATE_TIME` and `COMPLEX`.
* **Membership (P8).** On a User, `groups` accepts:
  * ADD and REPLACE with `ComplexValue{value=<groupId>}` values or plain group IDs (converted to
    `{value}` by section 1.3);
  * REMOVE on `groups` (leave all groups);
  * REMOVE on `groups[sel]` where `sel` is one or more `value eq "<groupId>"` joined with `or`
    (what `removeValues("groups", …)` builds).
  * Any other path raises `INVALID_REQUEST`.
  * The connector reads the current groups when the operation needs them (REPLACE, REMOVE),
    applies the modifications with `ModificationApplier` and diffs the result against the
    current set. The applier gets a membership view of the schema in which `groups` is a
    writable multi-valued complex attribute with a `value` sub-attribute; the reported schema
    keeps `groups` read-only, as RFC 7643 defines it. The resulting Group PATCH requests and
    the partial-failure report stay as in P8. Membership updates are not atomic across groups;
    the report names the applied part.
* **Configuration changes:**
  * `scim.attributeAliases` → `flat.attributeAliases`;
  * `scim.typedReplace` → `scim.valuePathPatch` (`filter` → `native`; `removeAdd` →
    `replaceAttribute`, now lossless).
  * The connector rejects the old names with `CONFIGURATION` and a message naming the
    replacement. All other `scim.*` properties stay, including `scim.attributeTypes`,
    `scim.nonStringAttributes` and `scim.inferValueTypes`.
* **Protected hooks** keep their signatures where they do not mention `ScimPath`;
  `resolve(objectType, name)` becomes `resolve(objectType, AttributePath)`.

### 3. Flat projection module (S4)

New module `dirx-dxi-connector-sdk-flat`, package `solutions.dirx.identity.connector.sdk.flat`.
Dependencies: `api`, Jackson (for JSON object strings). It converts between the structured model
and flat name/value pairs in both directions. Users: the DirX adapter (host side) and the CSV
connector (target side). The SCIM, REST and JDBC modules do not depend on it.

```java
FlatProjection p = FlatProjection.create(schema, configuration);        // schema may be null
List<Attribute>    a = p.toStructured(objectType, flatAttributes);      // create; names are flat strings
Set<String>        r = p.requiredAttributes(objectType, flatMods);      // current values the update needs
List<Modification> m = p.toStructuredModifications(objectType, flatMods, current); // current: null if r is empty
SearchFilter       f = p.toStructured(objectType, flatFilter);          // leaves hold flat names
Set<String>        g = p.toStructuredAttributesToGet(objectType, flatNames);
List<Attribute>    o = p.toFlat(objectType, structuredAttributes, flatNames); // read; requested names or CSV columns
Schema             s = p.toFlat(schema);                                // flat schema for hosts
Schema             d = FlatProjection.deriveSchema(objectType, flatNames, jsonNames); // structured schema from flat names (CSV)
```

* `FlatModification(FlatModification.Operation operation, String name, List<Object> values)`
  with `Operation { ADD, REPLACE, DELETE }` and DSML semantics: REPLACE without values clears,
  DELETE with values removes those values. Flat names (`emails@work`, `active{b}`) are not valid
  `AttributePath`s, so updates need this type. `Attribute` names and filter leaves are opaque
  strings, so create and search do not.
* **Grammar:** the revision 1 grammar, moved from `ScimPath` as `FlatName`:
  `[schemaUri (":"|"::"|".")] attr ["@" type] ["." sub] [hint]`. The selector sub-attribute for
  `@type` is `type`.
* **Values:** flat values stay `String`; the connector converts them (section 1.3). Hints
  produce Java types: `{b}` → `Boolean`, `{n}` → `Long` or `BigDecimal`, `{s}` → `String`. They
  matter where the target schema does not describe the attribute; where it does, the
  connector's conversion has the last word. Invalid hinted values raise `INVALID_REQUEST`
  without the value. Read values become canonical text with the `STRING` rules of section 1.3.
* **Aliases:** `flat.attributeAliases` (`alias=flatName`, moved from P6), applied on write,
  read, filter and attributes to get.
* **Typed names are single-valued.** `emails@work` stands for the value of *the* `work`
  element. ADD and REPLACE of a typed name update the existing element or create one (upsert);
  more than one value raises `INVALID_REQUEST`. If the target holds several `work` elements,
  REPLACE sets all of them (replace 7) and read returns all values, so a host must accept
  several values for a typed name on read.

**Create and read** (revision 1 naming table, flat → structured):

| Flat name | Create | Filter `eq "x"` | Attributes to get | Read back |
|---|---|---|---|---|
| `name.givenName` | `name = {givenName}` | `name.givenName eq "x"` | `name.givenName` | `name.givenName` |
| `emails@work` | `emails = [{type=work, value}]` | `ElementMatch(emails, type eq "work" and value eq "x")` | `emails` | `emails@work` |
| `addresses@work.locality` | element `{type=work, locality}`, merged with the other `addresses@work.*` names of the request | `ElementMatch(addresses, type eq "work" and locality eq "x")` | `addresses` | `addresses@work.locality` |
| `members.value` | `members = [{value=a},{value=b}]` | `members.value eq "x"` | `members.value` | `members.value` |
| `emails` (JSON object strings) | parsed to `ComplexValue`s | `emails eq "x"` | `emails` | `emails`, only if requested explicitly |
| `urn:…:User.department`, `urn:…:User::department` | qualified `urn:…:User:department` | qualified | qualified | `urn:…:User:department` |
| `active` | `"true"` (the connector converts by its schema) | `active eq "true"` | `active` | `"true"` |
| `employeeNumber{s}` | `String` | `String` literal | `employeeNumber` | `employeeNumber` |

Read naming follows revision 1 (decision 1): typed elements → `attr@type[.sub]`; untyped
elements → `attr.sub` with values aggregated across elements (lossy; request bare `attr` for a
lossless read); bare `attr` on explicit request → JSON object strings.

**Update** (DSML → RFC 7644). `x` is the value, `—` means no values. **cur** marks cells that
need the current value of the attribute; `requiredAttributes` lists those attributes and the
host reads them before it calls `toStructuredModifications`.

| Flat name | ADD x | REPLACE x | REPLACE — | DELETE x | DELETE — |
|---|---|---|---|---|---|
| single-valued scalar `title` | ADD `title` x | REPLACE `title` x | REMOVE `title` | **cur**: REMOVE `title` if the current value matches x, otherwise nothing | REMOVE `title` |
| multi-valued scalar `roles` (and unknown names without schema) | ADD `roles` x… | REPLACE `roles` x… | REMOVE `roles` | REMOVE `roles[value eq "x" or …]` | REMOVE `roles` |
| `name.givenName` | ADD `name.givenName` x | REPLACE `name.givenName` x | REMOVE `name.givenName` | **cur**: REMOVE `name.givenName` if the current value matches x | REMOVE `name.givenName` |
| `emails@work` | **cur**: REPLACE `emails[type eq "work"].value` x if a `work` element exists, otherwise ADD `emails` `{type=work, value=x}` | as ADD x | REMOVE `emails[type eq "work"]` | REMOVE `emails[type eq "work" and value eq "x"]` | REMOVE `emails[type eq "work"]` |
| `addresses@work.locality` | **cur**: REPLACE `addresses[type eq "work"].locality` x if a `work` element exists, otherwise ADD `addresses` `{type=work, locality=x}` merged with the other `addresses@work.*` names of the request | as ADD x | REMOVE `addresses[type eq "work"].locality` | REMOVE `addresses[type eq "work" and locality eq "x"].locality` | REMOVE `addresses[type eq "work"].locality` |
| `members`, `members.value`, `groups`, `groups.value` | ADD `members` `{value=x}`… | REPLACE `members` `{value=x}`… | REMOVE `members` | REMOVE `members[value eq "x" or …]` | REMOVE `members` |
| `emails` (JSON object strings) | ADD `emails` parsed values | REPLACE `emails` parsed values | REMOVE `emails` | REMOVE `emails[(<eq of each scalar sub-attribute of x>) or …]` | REMOVE `emails` |
| qualified `urn:…:User.department` | as the scalar rows, with the qualified name | | | | |

* DELETE x of a single-valued attribute has no RFC 7644 counterpart (remove 2 ignores values).
  `flat` reproduces the DSML result from the current value; it sends nothing if the value does
  not match, as `JdbcConnector` did before.
* **cur** comparisons convert x with `ValueConversion` to the type of the current value before
  matching with section 1.5, so `"true"` matches `Boolean.TRUE`.
* `toStructuredModifications` simulates the update: it keeps a working copy of `current` and
  applies each produced modification with `ModificationApplier` before it translates the next
  flat modification. Two upserts of an absent `emails@work` therefore give one ADD and one
  REPLACE, and a DELETE after a REPLACE tests the new value.
* The **cur** cells make the update lossless: the `work` element keeps its other sub-attributes
  (`primary`, `display`), and no REPLACE on a selector fails with `NO_SUCH_ATTRIBUTE` unless
  another writer changes the object between read and update.
* **Accepted risk:** the read and the update are not one transaction; the SDK has no version
  precondition on updates. If another writer changes the attribute in between, a **cur**
  decision can be wrong (for example, REMOVE `title` after the value changed from x to y). The
  window is one read-update cycle of the adapter. See open questions.
* `toStructuredModifications` throws `IllegalArgumentException` if `requiredAttributes` is not
  empty and `current` is `null`.

**Without schema** (no `SchemaOp` and no host schema):

* Plain and qualified names are multi-valued scalars; URN separators are normalized.
* `a.b` maps to a single-valued complex `a`.
* `a@type[.sub]` maps to a multi-valued complex `a` (RFC 7643 section 2.4 defines `type` for
  multi-valued attributes).
* Bare `a` with JSON object strings maps to a multi-valued complex `a` only if `a` is declared
  as a JSON name (`jsonNames` of `deriveSchema`, `flat.jsonAttributes` in the configuration);
  otherwise it is a multi-valued scalar holding the strings.
* Hints apply; all other values stay `String`. `byte[]` values flatten to Base64 (section 1.3),
  also inside JSON object strings.

**Flat schema:** `toFlat(schema)` lists `attr`, `attr.sub`, and `attr@<canonical>[.sub]` for
each canonical `type` value. A complex attribute is typed as its `value` sub-attribute. Typed
names are single-valued; `attr.sub` of a multi-valued complex attribute is multi-valued.

### 4. Other connectors and the test kit (S2, S5, S8)

**Test kit (S2).**
* `InMemoryConnector` takes an optional `Schema` (constructor or configuration) and supports
  `ComplexValue`, paths and projections through `ModificationApplier`, `FilterEvaluator` and
  `AttributeProjection`.
* `ConnectorContractTests` gain a case per cell of the section 1.6 table. Complex cases run only
  if the schema declares a `COMPLEX` attribute; the test kit ships a schema fixture with `name`
  (single-valued complex), `emails` (multi-valued complex with `primary`) and `roles`
  (multi-valued scalar) and runs the cases against `InMemoryConnector`.

**REST (S5).** `rest.Json`: `toAttributes` maps JSON objects to `ComplexValue` and arrays of
objects to multi-valued `ComplexValue`s (no more JSON strings or dotted names).
`toObject(attributes, @Nullable ObjectClassInfo schema)` converts values with `ValueConversion`
and renders arrays for multi-valued attributes; without schema, arrays only for more than one
value. The REST sample keeps `StructureCheck.requireScalar` until it adopts the structured
mapping.

**CSV sample (S5).** The connector uses `flat` on the target side:
* The column names are flat names. New property `csv.jsonColumns` lists the columns that hold
  JSON object strings. `FlatProjection.deriveSchema(objectType, columns, jsonColumns)` gives the
  structured schema that `schema()` reports (`name.givenName` → single-valued complex `name`,
  `emails@work` → multi-valued complex `emails`, a JSON column `emails` → multi-valued complex,
  plain columns → multi-valued scalars as today).
* Read: the row becomes flat attributes (multiple values split at `csv.valueSeparator`), then
  `toStructured`. Filters use `FilterEvaluator` on the structured object.
* Create and update: `ModificationApplier` on the structured object, then
  `toFlat(objectType, attributes, columns)` writes the row. A JSON column keeps untyped elements
  lossless.
* **Representability check:** before writing, the connector converts the flat row back with
  `toStructured` and compares it with the structured object (section 1.1 equality). If they
  differ (for example two `work` emails for a single-valued `emails@work` column, or a
  `primary` sub-attribute without a column), the write fails with `SCHEMA_VIOLATION` naming the
  attribute. Data is never dropped silently.
* Without flat-style column names the behavior is unchanged, except that DELETE with values
  becomes REMOVE with a `value` selector.

**JDBC (S5: semantics).** `JdbcConnector` switches to ADD/REPLACE/REMOVE. REMOVE of a column is
unconditional (remove 2); the value-conditional DELETE goes away. `REMOVE attr[value eq …]` is
rejected for single-valued columns. `JdbcValues.toParameter` uses `ValueConversion` for the
column's attribute type and adds `BigDecimal` and `Instant` (`TIMESTAMP WITH TIME ZONE`, and
`TIMESTAMP` read and written in UTC). Structured input is rejected with `StructureCheck` until
S8.

**JDBC structured mapping (S8).** Optional configuration maps complex and multi-valued
attributes to columns and child tables:

| Property | Example | Meaning |
|---|---|---|
| `jdbc.attributeColumns` | `User.name.givenName=given_name` | sub-attribute of a single-valued complex attribute in a main-table column; also renames simple attributes |
| `jdbc.childTables` | `User.emails=user_email:user_id`, `User.roles=user_role:user_id:scalar` | multi-valued attribute in a child table with a foreign-key column; one row per value. The suffix `:scalar` makes it a multi-valued scalar; otherwise it is multi-valued complex |

* The child table's columns other than the foreign key and generated keys are the
  sub-attributes, named like the columns unless `jdbc.attributeColumns` renames them
  (`User.emails.value=address`). A `:scalar` child table must have exactly one such column;
  otherwise configuration fails with `CONFIGURATION`. A complex child table may have one column
  (elements with only `value`).
* `schema()` reports the mapped attributes as `COMPLEX` or multi-valued, typed by column types.
* Read: the main row plus one query per child table and page (`WHERE fk IN (…)`).
* Filters: a leaf on a child attribute becomes `EXISTS (SELECT 1 FROM child c WHERE c.fk =
  t.key AND …)`, one subquery per leaf; `ElementMatch` becomes one subquery with the whole
  condition. Both follow section 1.5.
* Modifications run in one transaction and follow the section 1.6 table:

| Modification | SQL |
|---|---|
| ADD/REPLACE `name` or `name.sub` (main table) | `UPDATE` of the given sub-attribute columns |
| REMOVE `name` / `name.sub` | sub-attribute columns / one column set to `NULL` |
| ADD `emails` | `INSERT` of elements not yet contained |
| REPLACE `emails` | `DELETE` all child rows, then `INSERT` |
| REMOVE `emails` | `DELETE` all child rows |
| ADD `emails[sel]` | `UPDATE … SET <given sub-attribute columns> WHERE fk = ? AND <sel>`; 0 rows: `NO_SUCH_ATTRIBUTE` and rollback |
| ADD `emails[sel].sub` | `UPDATE … SET sub = ? WHERE fk = ? AND <sel>`; 0 rows: `NO_SUCH_ATTRIBUTE` and rollback |
| REPLACE `emails[sel]` | `UPDATE … SET <all sub-attribute columns, given or NULL> WHERE fk = ? AND <sel>`; 0 rows: `NO_SUCH_ATTRIBUTE` and rollback |
| REPLACE `emails[sel].sub` | `UPDATE … SET sub = ? WHERE fk = ? AND <sel>`; 0 rows: `NO_SUCH_ATTRIBUTE` and rollback |
| REMOVE `emails[sel]` | `DELETE … WHERE fk = ? AND <sel>` |
| REMOVE `emails[sel].sub` | `UPDATE … SET sub = NULL WHERE fk = ? AND <sel>` |
| `primary=true` in an element | additional `UPDATE … SET primary = false WHERE fk = ? AND NOT <element>` |

* Delete of an object deletes its child rows first.
* `<sel>` is translated by `SqlFilterTranslator`, as search filters are.
* Without the new properties the connector behaves as after S5.

**Template (S5).** Calls `StructureCheck.requireScalar` on create, update and search.

### 5. DirX adapter (S7, dxi repository)

* `SdkConnectorAdapter` creates one `FlatProjection` per connector instance. The schema comes
  from `SchemaOp` (cached) or is absent (section 3, Without schema).
* `SpmlToSdk.modifications` produces `FlatModification`s instead of `Modification`s. The adapter
  asks `requiredAttributes`; if it is not empty, it reads the object with those attributes
  (`SearchOp` by identifier) and passes it to `toStructuredModifications`.
* `SpmlToSdk.attributes` and `filter` stay; the adapter passes their results through the
  projection. Search results go through `toFlat` with the requested names.
* `getSchema` returns `toFlat(schema)` mapped to SPML.

## Compatibility

* The `api` module changes incompatibly: `Modification.Operation.DELETE` becomes `REMOVE`
  without values; `Modification` targets an `AttributePath`; filter values are typed;
  `SearchFilter` has new permitted subtypes (`ElementMatch`, `NotEquals`, `GreaterThan`,
  `LessThan`); new value types and `AttributeInfo` components.
  This is allowed because 1.x is not released (ADR 0001). `docs/api-design.md` sections 5 and 9
  are updated in S1.
* Hosts that send DELETE with values now send REMOVE with a selector (`removeValues`) or go
  through `flat`.
* JDBC: REMOVE of a single-valued column is unconditional.
* SCIM read names change from flat names to complex values. Hosts that need flat names use
  `flat`.
* `scim.attributeAliases` and `scim.typedReplace` are rejected with a message naming the
  replacement (section 2).
* CSV: column names that contain `.` or `@` are now flat names with structure. Files whose
  plain column names contain these characters need renamed columns.
* `CHANGELOG.md` replaces the revision 1 entries of the unreleased version with the revision 3
  behavior.

## Work breakdown

| Phase | Content | Main files | Depends on |
|---|---|---|---|
| S1 API model | Sections 1.1–1.8; `api-design.md` | `api/…/model/*`, `api/…/SearchRequest.java` | – |
| S2 Test kit | `InMemoryConnector` with schema; contract cases and schema fixture | `test/…` | S1 |
| S3 SCIM connector | Section 2; adapt tests and `FakeScimServer` (structured resources, RFC PATCH semantics, `noTarget`) | `scim/…` | S1 |
| S4 Flat module | Section 3; `FlatName` from `ScimPath`; read naming from P5; aliases from P6 | `flat/…` (new), `settings.gradle.kts`, BOM | S1; S3 for round-trip tests |
| S5 Other connectors | `rest.Json` structured mapping; CSV with `flat`; JDBC REMOVE semantics and value types; `StructureCheck` in REST sample and template | `rest/…`, `jdbc/…`, `samples/*`, `template/…` | S1; S4 for CSV |
| S6 Docs and samples | README, developer guide (structured model, conversion, `flat`), enterprise sample with qualified names, samples README, CHANGELOG | docs, samples | S3, S4, S5 |
| S7 DirX adapter | Section 5 | dxi repository | S4 |
| S8 JDBC structured mapping | Section 4, JDBC structured mapping; contract cases with a child-table fixture | `jdbc/…` | S1, S2, S5 |

S2, S3 and S5 (without CSV) can run in parallel after S1. S8 can ship after the SCIM work.

## Test plan

* `AttributePathTest`: parse/render of all RFC 7644 path forms with URN prefixes and the filter
  subset of section 1.4; `value` selectors on multi-valued scalars; rejection of invalid and
  injected paths and of `null` literals.
* `ValueConversionTest`: every row of the section 1.3 table (including `byte[]` ↔ Base64),
  range and syntax failures as `SCHEMA_VIOLATION` without the value in the message, scalar to
  `{value}`.
* `ModificationApplierTest`: one case per cell of the section 1.6 table and per further rule
  and reading, including `NO_SUCH_ATTRIBUTE` for replace 8 and for ADD with an unmatched
  selector, merge for ADD with a matching selector, no change for unmatched REMOVE, `primary`
  reset, atomicity (a failing second modification leaves the object unchanged), readOnly,
  immutable (ADD allowed only while unassigned) and `required`, and unknown attributes without
  schema (`attr.sub` path gives a single-valued complex).
* `Modification`: value-count rules per operation; `removeValues` selectors for scalars and
  complex values.
* `FilterEvaluatorTest`: section 1.5 rules: `caseExact`, numeric equality across types, given
  values converted to the attribute type, leaf on `attr.sub` versus `ElementMatch` with two
  elements, `SecretValue` never matching; `NotEquals`, `GreaterThan` and `LessThan` on
  multi-valued attributes (`[1, 2]`: `gt 1` true, `ne 1` true, `not (eq 1)` false).
* `AttributeProjectionTest`: section 1.8 rules, shared fixtures reused by SCIM and in-memory.
* `ComplexValue`: structural equality, immutability (`byte[]` copies), nested `SecretValue`
  rejected.
* SCIM:
  * writer/reader round trip of the section 2 table, including conversion of `"true"` to a
    boolean by schema type; lossless untyped multi-valued complex values;
  * `ScimPatch`: one PATCH operation per modification for each section 1.6 cell; one request
    per update; `noTarget` always as `NO_SUCH_ATTRIBUTE`; `scim.valuePathPatch=replaceAttribute`
    gives the same results as `ModificationApplier` with one read and one PATCH per update,
    sends `If-Match` when an `ETag` was read, and sends nothing if a modification fails; PUT
    path;
  * filter translation of `ne`, `gt` and `lt` as native operators;
  * `FakeScimServer` implements RFC 7644 section 3.5.2 through `ModificationApplier`;
  * filters with `ElementMatch` and literals converted by schema type;
  * schema report with sub-attributes;
  * membership: every allowed operation and path, `INVALID_REQUEST` for others, selector
    removal of one group leaving the others, while the reported schema keeps `groups`
    read-only;
  * old property names raise `CONFIGURATION`.
  * Revision 1 tests for media types, response validation, discovery and logging stay
    unchanged.
* `flat`:
  * `FlatNameTest` (moved `ScimPathTest`);
  * create/read and update tables of section 3, cell by cell, including the **cur** cells with
    and without an existing element and the `IllegalArgumentException` without `current`;
  * sequential simulation: two upserts of an absent typed name give ADD then REPLACE; DELETE
    after REPLACE tests the new value; `"true"` matches a current `Boolean.TRUE`;
  * hints on attributes with and without target schema;
  * the no-schema mode and `deriveSchema`;
  * round trip flat → `FlatProjection` → `ScimConnector` → `FakeScimServer` → flat for every
    row of the create/read table.
* CSV: structured round trip through flat column names; `csv.jsonColumns` column; a write that
  the columns cannot represent fails with `SCHEMA_VIOLATION` and leaves the file unchanged;
  plain files unchanged.
* JDBC: S5 semantics (unconditional REMOVE, new value types); S8 contract cases on a child-table
  fixture in `TestDatabase` with a complex and a `:scalar` child table, `CONFIGURATION` for a
  `:scalar` table with two value columns, filters with `ElementMatch` as `EXISTS`, ADD and
  REPLACE with selectors, rollback on `NO_SUCH_ATTRIBUTE`.
* Contract tests: SCIM, in-memory, CSV and (S8) JDBC with the schema fixture; template rejects
  structured input.
* Architecture check: a test fails if the `scim`, `rest` or `jdbc` module or the template
  contains `@`-type or hint parsing or depends on `flat`.
* Gate: `./gradlew.bat check verifyTemplate`.
* S7 (dxi): `SdkConnectorAdapterTest`, `TemplateBundleE2ETest`.

## Decisions

Revision 1 decisions (2026-12-09), status in revision 3:

1. **Typed read naming only**: now the read naming of `flat`. Connector reads are structured.
2. **Discovery `lazy` by default**: unchanged.
3. **Typed REPLACE on a filter path; `removeAdd` option**: the filter path stays the default
   (`scim.valuePathPatch=native`); `removeAdd` becomes the lossless `replaceAttribute`.
4. **Properties plus RFC 7643 JSON; no proprietary mapping format**: unchanged.
5. **Inline JSON or file path for `scim.schemaDefinitions`**: unchanged.
6. **Membership in both directions**: unchanged; input contract per section 2.

Revision 2 decisions (2026-12-09), status in revision 3:

7. **Structured API**: kept; ADR 0001 now states it as a protocol-neutral model.
8. **Evolve from `c975606`, no revert**: kept.
9. **`flat` is an optional SDK module**: kept; it now also serves flat-storage connectors.
10. **`BigDecimal` and `Instant`** as new scalar types: kept.
11. **Typed values are authoritative; connectors do not coerce strings**: **reversed** by
    decision 17.
12. **Filter comparison values are typed**: kept; connectors convert them like values.
13. **No `SecretValue` inside `ComplexValue`** in 1.x: kept.
14. **`caseExact` in `AttributeInfo`**, default `false`; one matching rule set: kept.
15. **SDK deviations from RFC 7644 PATCH semantics**: **reversed** by decision 19. "Remove
    without a match is a no-op" was never a deviation (section 1.6, reading 3).

Revision 3 decisions (2026-12-09, review of revision 2):

16. **Protocol-neutral model.** RFC 7643/7644 define meaning, not representation. Each connector
    maps the model to its target (sections 2–4).
17. **Conversion in connectors** with the shared `ValueConversion` rules and the target schema;
    failures are `SCHEMA_VIOLATION`. A scalar for a complex attribute with a `value`
    sub-attribute becomes `{value}`.
18. **`flat` is two-way** and serves the DirX adapter and the CSV connector.
19. **RFC 7644 section 3.5.2 without deviation**: ADD, REPLACE, REMOVE; REMOVE without values;
    path forms without RFC semantics rejected; four documented readings where the RFC is not
    explicit (section 1.6).
20. **DSML semantics are reproduced in `flat`** with the current object (**cur** cells), not in
    the API. Typed flat names are single-valued and upserted.
21. **JDBC structured mapping** through main-table columns and child tables (S8), after the SCIM
    work.

Revision 3 decisions (2026-12-09, review of the first revision 3 draft):

22. **Real `NotEquals`, `GreaterThan` and `LessThan` filter nodes**, because rewrites into
    `Not`/`And` break the per-value semantics on multi-valued attributes.
23. **ADD with a selector resolves the target like REPLACE** (reading 4); no match is
    `NO_SUCH_ATTRIBUTE`.
24. **Mutability per RFC 7643**: readOnly (neither creatable nor updatable) rejects all
    modifications; immutable (creatable only) accepts ADD while unassigned.
25. **Provider `noTarget` is always `NO_SUCH_ATTRIBUTE`**; the atomic batch is never reported as
    successful. Non-compliant providers use `replaceAttribute`.
26. **`replaceAttribute` works per update**: one read, all modifications applied, one PATCH,
    `If-Match` when available.
27. **`flat` simulates updates sequentially** on a working copy of the current object.
28. **CSV writes must be representable** (round-trip check, otherwise `SCHEMA_VIOLATION`);
    JSON columns are declared with `csv.jsonColumns`. JDBC scalar child tables are declared
    with `:scalar`.

Revision 3 decisions (2026-12-09, product owner):

29. **Structured API only.** The SDK offers no flat variant of the connector API. Evidian IGA
    and Evidian Orbion implement their own adapters to the structured API, as DirX Identity
    (S7) and IAM Next do. Their adapters are outside this plan; they may use `flat`.

## Open questions

* `Instant` loses the original offset of an `xsd:dateTime`. Is `OffsetDateTime` needed?
  Owner: S1 implementer. Revisit if a target compares timestamps textually.
* Typed flat names are single-valued (decision 20). Do existing DirX mappings rely on several
  elements with the same `type`, for example two `work` emails? Owner: DirX adapter (S7).
* DSML DELETE of a non-matching value on a single-valued attribute: `flat` sends nothing (old
  JDBC behavior). Does DirX expect `NO_SUCH_ATTRIBUTE` instead? Owner: DirX adapter (S7).
* JDBC `TIMESTAMP` without time zone is read and written in UTC (S5). Is a configurable zone
  needed? Owner: S5 implementer.
* `UpdateRequest` has no optimistic-concurrency precondition. The **cur** cells of `flat` and
  `scim.valuePathPatch=replaceAttribute` read before they write, so a concurrent writer can
  make them act on stale data (section 3, accepted risk). Should `UpdateRequest` carry an
  optional version (SCIM `ETag`, JDBC version column) that connectors check and that fails
  with a new error code on conflict? Owner: S1 implementer with the host teams.

## Review Triage Log

| # | Lens | Location | Finding | Verdict | Route | Evidence |
|---|---|---|---|---|---|---|
| 1 | quick | `JdbcConnector.setSelected`/`resetPrimary` | primary reset after the selector UPDATE uses non-null-safe `NOT (<sel>)`: clears the just-updated element when the update changes a selector column; misses NULL-column elements | medium | patch | reset runs after `update(...)` with `NOT (` + `where.sql()` + `)`; `SqlFilterTranslator` emits `"type" = ?` |
| 2 | quick | `JdbcConnector.contains`/`element` | ADD "not yet contained" uses exact row match instead of the section 1.5 subset match | medium | patch | `element()` adds `IS NULL` for every column not given |
| 3 | quick | `ScimConnector.sendReplaceAttribute` | `replace` of a single-valued complex final value merges on the provider, so removed sub-attributes survive | medium | patch | one `REPLACE attr` per touched attribute; RFC 7644 replace 5 leaves unspecified sub-attributes |
| 4 | quick | `ScimConnector.create` | `AttributePath.parse` outside `resolvePath` try: invalid names throw `IllegalArgumentException` | medium | patch | line 657 parses before `resolvePath` wraps |
| 5 | quick | `ModificationApplier.subAttribute` | schema-less `attr.sub` on an attribute with several complex values keeps only the first element | medium | patch | `firstComplex(cur)` + `List.of(element)` |
| 6 | quick | `ScimFilterTranslator.literal` | typed `Boolean`/`Number` literals on attributes unknown to the schema are quoted as strings | medium | patch | `model.type` defaults to `STRING`; section 1.3 keeps unknown values unchanged |
| 7 | quick | `StructureCheck.requireScalar(SearchRequest)` | filter leaves with a sub-attribute are not rejected | low | patch | `requireScalarFilter` default branch accepts every leaf |
| 8 | quick | `FilterSyntax.substring` | crash with all parts empty | false | reject | `parts.getFirst()` only runs when `parts.size() == 1`; empty list yields `()` |
| 9 | quick | `ModificationApplier.whole` | REPLACE/ADD deduplicate the given values among themselves with the subset match, dropping explicit elements | low | patch | `Matching.contains(result, v, …)` with `result` including earlier given values |
| 10 | quick | `FlatProjection.toStructured` | JSON column after typed column duplicates typed elements; CSV writes fail depending on column order | medium | patch | bare complex branch `addAll` without merge; `mergeTyped` only merges when typed comes second |
| 11 | quick | `FlatProjection.deriveSchema` | plain `a` next to `a@type` silently becomes complex though not declared JSON; documented exception never thrown | medium | patch | `multiComplex` contains `a`, so plain `a` gets `MULTI` kind matching the typed names |
| 12 | quick | `ConnectorContractTests` | missing section 1.6 cells: ADD/REMOVE `emails.value` without selector; ADD and REMOVE `emails[sel].sub` without match | low | patch | only REPLACE `emails.value` and REPLACE `emails[sel].value` no-match are present |
| 13 | quick | `samples/rest` `UserApiConnector` | sample adopted the structured mapping instead of `StructureCheck` | false | reject | plan section 4 keeps `StructureCheck` only "until it adopts the structured mapping"; no doc claims otherwise |

All patch findings were fixed with tests; the gate (`gradlew check verifyTemplate`) passes. S7 (DirX adapter) belongs to the dxi repository and is not part of this build.
