---
title: "ADR 0001: Protocol-neutral structured attribute model in the SDK API"
template: decision-record
version: 1.4.0
status: final
created: "2026-12-09"
updated: "2026-12-09"
sources:
  - docs/api-design.md
  - _bmad-output/plan-scim-mapping-driven-schema.md
  - api/src/main/java/solutions/dirx/identity/connector/sdk/api/model/Attribute.java
  - api/src/main/java/solutions/dirx/identity/connector/sdk/api/model/Modification.java
  - api/src/main/java/solutions/dirx/identity/connector/sdk/api/model/Schema.java
  - scim/src/main/java/solutions/dirx/identity/connector/sdk/scim/ScimPath.java
  - jdbc/src/main/java/solutions/dirx/identity/connector/sdk/jdbc/JdbcValues.java
  - samples/csv/src/main/java/solutions/dirx/identity/connector/sdk/samples/csv/CsvConnector.java
  - dxi:components/provisioning/libraries/dirx-dxi-connector-sdk-adapter (SpmlToSdk, SdkToSpml, SdkConnectorAdapter)
  - https://www.rfc-editor.org/rfc/rfc7644#section-3.5.2
---

# ADR 0001: Protocol-neutral structured attribute model in the SDK API

## Status

Accepted on 2026-12-09 in the design discussion on the mapping-driven SCIM plan, including the
review of the same day (neutral model, conversion in connectors, `flat` for connectors, no
deviation from RFC 7644). The decision applies before the first release of the 1.x API.

## Context

* The SDK API (`docs/api-design.md`, section 5) carries flat attributes. A value is a `String`,
  `byte[]`, `Boolean`, `Integer`, `Long` or `SecretValue`. `Schema.AttributeType` has no complex
  type and no sub-attributes. `Modification` has ADD, REPLACE and DELETE with values, with
  DSML-like semantics.
* The mapping-driven SCIM work (P1–P8) therefore puts the structure into the attribute name.
  `ScimPath` parses `name.givenName`, `emails@work.value`, `urn:…:User:department` and type hints
  (`{b}`, `{n}`, `{s}`) inside the SCIM connector.
* That grammar comes from DirX Identity mappings. DirX Identity works with SPML/DSML internally.
  The DirX adapter (`SpmlToSdk`, `SdkToSpml`) copies DSML attributes one to one to SDK attributes.
* The SDK will also serve IAM Next (new, JSON-native), Evidian IGA and Evidian Orbion. All three
  hosts are built in-house and can be adapted; each connects through its own adapter, as DirX
  Identity does.
* A JSON-native host must flatten its objects into the DirX grammar. The connector then parses
  them back. The round trip loses data: elements without `type`, two elements with the same
  `type`, element correlation (`primary`), and names that contain dots.
* Structured data is not a SCIM concern. A JDBC target stores a complex attribute in columns or
  in a child table, a CSV file in flat columns, a REST target in JSON of its own shape. Each
  connector converts values to the types of its target already (`JdbcValues` parses strings for
  numeric and boolean columns).
* The 1.x API is not released. Incompatible changes cost nothing outside this repository and the
  DirX adapter.

## Decision drivers

1. One connector serves all hosts without loss of data.
2. The API model is protocol-neutral. SCIM is one target among JDBC, CSV, REST and others.
3. Standards first: RFC 7643 attribute characteristics and RFC 7644 paths, filters and PATCH
   semantics, without SDK-specific deviations.
4. Connectors own the conversion to their target system; hosts own their naming conventions.
5. Reuse of P1–P8 work; no big-bang rewrite.
6. The `api` module stays JDK-only and small.

## Options considered

| Option | Where the flat names are translated | For | Against |
|---|---|---|---|
| A. Keep the flat grammar in the SCIM connector (status quo) | SCIM connector | No new work; P1–P8 done | DirX convention in a generic connector; lossy for JSON-native hosts; each connector repeats the grammar |
| B. Structured API, no flat support | Nowhere; every host and connector flattens itself | Lossless; simple API | DirX mappings and the adapter must change at once; CSV-like connectors invent their own flattening |
| C. Structured API plus a reusable flat projection | DirX adapter and flat-storage connectors (CSV), through an optional SDK module | Lossless for JSON hosts; DirX mappings keep working; one flattening for hosts and connectors | Two layers to specify and test; larger API |
| D. Generic JSON (`JsonNode`) attribute values | Connector and host | Maximum freedom | JSON is a protocol choice, not a neutral model; Jackson in `api` breaks driver 6; untyped |

## Decision

We will make the SDK API a protocol-neutral, structured, typed model (option C). RFC 7643 and
RFC 7644 define its semantics because they are the identity-management standard for structured
attributes. The model is plain Java; it has no JSON and no SCIM wire concepts.

* **ComplexValue:** an attribute value may be a `ComplexValue`, a set of named sub-attributes. A
  sub-attribute is an `Attribute`, so complex values can nest. A `ComplexValue` must not contain
  a `SecretValue`.
* **Scalar types:** the API adds `BigDecimal` and `Instant` to the scalar value types.
* **Schema:** `Schema.AttributeType` adds `COMPLEX`, `DECIMAL` and `DATE_TIME`. `AttributeInfo`
  adds `subAttributes`, `canonicalValues` and `caseExact`, with the RFC 7643 meaning.
* **Conversion in connectors:** each connector converts API values to the types of its target
  system, driven by the target schema (SCIM schema, column types, file format). A shared helper
  in `api` defines the lossless conversions, so all connectors convert the same way. A value
  that cannot be converted fails with `SCHEMA_VIOLATION`.
* **AttributePath:** a new type in `api.model` addresses an attribute, an optional value
  selector and an optional sub-attribute. Its text form is the RFC 7644 path, for example
  `emails[type eq "work"].value`. The text form is a notation, not a wire format: JDBC renders a
  path as SQL, SCIM as a PATCH path.
* **Modifications:** `Modification` has the RFC 7644 operations ADD, REPLACE and REMOVE on an
  `AttributePath`, with the semantics of RFC 7644, section 3.5.2, and no deviation. REMOVE
  takes no values; removing specific values uses a selector (`members[value eq "42"]`). Path
  forms without RFC semantics are rejected with `INVALID_REQUEST`. Mutability follows RFC 7643:
  read-only attributes cannot be modified, immutable attributes accept ADD only while unassigned.
* **Filters:** `SearchFilter` leaves accept `attr.sub` paths, and comparison values are typed.
  A new `ElementMatch` node selects elements of a multi-valued attribute (RFC 7644 `valuePath`).
  New `NotEquals`, `GreaterThan` and `LessThan` nodes cover RFC 7644 `ne`, `gt` and `lt`, which
  cannot be rewritten into existing nodes without changing their meaning on multi-valued
  attributes.
* **Extension attributes:** an attribute of a schema extension has its fully qualified name, for
  example `urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:department`. Connectors
  without schema extensions use simple names.
* **Flat projection:** a new optional module `dirx-dxi-connector-sdk-flat` converts between the
  structured model and flat name/value pairs in both directions. It holds the DirX grammar
  (`name.givenName`, `emails@work`, URN separator variants, `{b}`/`{n}`/`{s}` hints), the read
  naming and the flat schema. It also maps DSML update semantics (DELETE of a value on a
  single-valued attribute, REPLACE of a typed element) to RFC 7644 operations, using the
  current object where needed. The DirX adapter uses it on the host side; connectors with flat
  storage (CSV) use it on the target side. The SCIM, REST and JDBC connectors do not use it.
* **Structured API only:** the connector API offers only the structured model; there is no flat
  variant of the API. Each host (DirX Identity, IAM Next, Evidian IGA, Evidian Orbion)
  implements an adapter from its internal model to the structured API. `flat` is a library a
  host adapter may use, not a second API.
* **Connectors without complex support** reject a `ComplexValue`, a sub-attribute path, and a
  selector other than a `value` selector on a multi-valued scalar, with `INVALID_REQUEST`.
  `value` selectors (`roles[value eq "admin"]`, built by `Modification.removeValues`) stay
  allowed, because they are the only way to remove single values.

Option C won because it satisfies drivers 1–4, keeps the DirX mappings, and gives flat-storage
connectors a tested flattening. It also reuses most of P1–P8 (driver 5). Option D failed drivers
2 and 6. Option A failed drivers 1, 2 and 4. Option B failed driver 5 and leaves CSV-like
connectors without a common flattening.

## Consequences

* **Easier:** IAM Next and other JSON hosts use the SCIM and REST connectors without a naming
  convention. Lossless round trips of multi-valued complex attributes. JDBC can store complex
  attributes in columns and child tables. One flattening implementation for the DirX adapter and
  for CSV-like connectors.
* **Harder:** every host needs an adapter to the structured API; Evidian IGA and Orbion build
  their own. Connector authors handle `ComplexValue`, paths and selectors. The in-memory test
  connector, `FilterEvaluator` and the contract tests must support them. RFC 7644 semantics
  differ from DSML: REPLACE on a selector with no match fails, and REMOVE has no values.
* **Cost:**
  * The SCIM reader, writer, PATCH builder, filter translator and membership logic change from
    `ScimPath` to `AttributePath`. The SCIM value conversion (P4) stays in the connector.
  * The SCIM read names change from `emails@work` to complex values.
  * Every connector changes from DELETE-with-values to REMOVE with selectors. JDBC loses its
    value-conditional DELETE on single-valued columns.
  * The DirX adapter must call the flat projection and must read the current object for some
    DSML updates. `SpmlToSdk` produces flat modifications for the projection instead of SDK
    modifications.
* **Follow-up work:** the revised plan
  [plan-scim-mapping-driven-schema.md](../../_bmad-output/plan-scim-mapping-driven-schema.md),
  phases S1–S8. The DirX adapter integration (S7) happens in the dxi repository.
* **Accepted risk:** the flat projection needs a schema (from `SchemaOp` or the host) to know
  the multiplicity of plain names. Without a schema, plain names are treated as multi-valued.

## Confirmation

* The SCIM contract tests pass with structured values, without the flat module on the classpath.
* `ModificationApplierTest` has one case per RFC 7644 section 3.5.2 rule, and the SCIM, JDBC
  and in-memory connectors produce the same result for each case.
* A round-trip test shows the same result through `flat` and the SCIM connector as the P1–P8
  naming table: write a flat name, read it back, and get the same name and value.
* The DirX adapter tests (`SdkConnectorAdapterTest`, `TemplateBundleE2ETest`) pass with the
  projection.
* A code search finds no `@`-type or `{b}` hint parsing in the SCIM, REST and JDBC modules.

## Links

* [API design](../api-design.md), sections 5 and 9.
* [Revised plan: mapping-driven SCIM connector](../../_bmad-output/plan-scim-mapping-driven-schema.md).
* RFC 7643 (SCIM core schema), section 2.3.8, section 2.4 and section 7.
* [RFC 7644 (SCIM protocol)](https://www.rfc-editor.org/rfc/rfc7644), section 3.4.2 (filters)
  and section 3.5.2 (PATCH).
