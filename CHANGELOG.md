# Changelog

All notable changes to this project are documented in this file.
The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the project
follows [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added

- `rest`: `RestRequest.Builder.json(JsonNode, String contentType)` for JSON bodies with a
  specific media type.
- `scim`: `scim.contentType` property to fall back to `application/json` for providers that
  reject the SCIM media type.
- `scim`: `ScimPath`, the attribute naming grammar shared by schema, read, write and filter
  code: `attr`, `attr.sub`, `attr@type[.sub]`, `urn:...:attr[.sub]` and value hints
  `{b}`, `{n}`, `{s}`. Extension names written as `urn::attr` or `urn.attr` are normalized
  to `urn:attr`; names that could inject filter or PATCH syntax are rejected.

### Changed

- `scim`: request bodies are sent as `application/scim+json` (RFC 7644, section 8.1) with
  `Accept: application/scim+json, application/json`.
- `scim`: malformed list responses (non-array `Resources`, resources without a string `id`,
  non-object payloads, non-integer paging values, missing `Resources` with
  `totalResults > 0`) fail with `malformed SCIM response` instead of being truncated silently.
- Relicensed the SDK, connector template and samples from Apache-2.0 to
  AGPL-3.0-only. Third-party components retain their original licenses.

## [1.0.0] - unreleased

### Added

- `dirx-dxi-connector-sdk-api`: JDK-only connector API (lifecycle, create/update/delete/search/test/schema
  operations, object model, filters, configuration, secrets, error codes, ServiceLoader discovery).
- `dirx-dxi-connector-sdk-test`: contract tests, test kit and in-memory reference connector.
- `dirx-dxi-connector-sdk-rest`: REST client with Basic, Bearer, API key and OAuth 2.0 client-credentials
  authentication, retries, paging helpers and HTTP error mapping.
- `dirx-dxi-connector-sdk-scim`: generic SCIM 2.0 connector.
- `dirx-dxi-connector-sdk-jdbc`: generic table-based JDBC connector.
- `dirx-dxi-connector-sdk-bom`: bill of materials.
- Samples (CSV, REST, SCIM, JDBC) and a Gradle/Maven project template.
