---
title: 'Connector SDK Security Hardening & Architecture Fixes'
type: bugfix
ticket: ''
created: '2026-12-08'
status: built
baseline_revision: 'c0bb79968152f60dc1572a8623f6d05b006370aa'
route: full
route_source: auto
risk: medium
review: quick
review_source: pinned
lenses_ran: [quick]
review_loop_iteration: 0
context:
  - docs/api-design.md
  - build.gradle.kts
---

<frozen-after-approval reason="human-owned intent — do not modify unless human renegotiates">

## Intent

**Problem:** The architecture review identified concrete security, JPMS modularity, resource-lifecycle, and edge-case correctness defects across `api`, `rest`, `scim`, `jdbc`, `test`, `template`, and `build.gradle.kts` (including SCIM filter injection, SSRF/credential leakage on cross-origin URLs/redirects, unwiped keystore/truststore password arrays, leaked `HttpClient` resources, broken JPMS `ServiceLoader` discovery, `SecretValue` concurrency race, and weak contract/verification tests).

**Approach:** Fix all backward-compatible security, lifecycle, JPMS, and edge-case findings across the SDK modules and strengthen unit, contract, and build convention verification, while preserving binary/source compatibility within v1 (deferring breaking v2 API redesigns to `_bmad-output/deferred-work.md`).

**Success signal:** `./gradlew.bat check verifyTemplate` passes cleanly with new tests proving each security, JPMS, lifecycle, and edge-case fix.

## Boundaries & Constraints

**Always:**
- Preserve binary and source compatibility for all public v1 `api` types and capability interfaces.
- Keep `dirx-dxi-connector-sdk-api` dependency-free at runtime (JDK 21 only + compile-only JSpecify).
- Include the AGPL-3.0-only license header in every new or modified Java file and satisfy `verifySdkConventions` and `-Xlint:all -Werror`.
- Keep all code changes under `solutions.dirx.identity.connector.sdk` (except `template/`).
- Never stage or modify `_bmad/` files when committing.

**Never:**
- Make breaking v2 API changes (replacing public `record` types, adding checked exceptions to `ConnectorConfiguration.getSecret`, splitting `InMemoryConnector` out of `sdk-test`, or breaking `ScimConnector`/`JdbcConnector` class hierarchies).
- Introduce third-party runtime dependencies into `api`.

## I/O & Edge-Case Matrix

| ID | Scenario | Input / State | Expected Output / Behavior | Error Handling |
|----|----------|--------------|---------------------------|----------------|
| SEC-01 | SCIM non-string filter injection | `Filters.equals("active", "true or userName pr")` | Rejected before query generation | Throws `IllegalArgumentException` / `ConnectorException(INVALID_REQUEST)` |
| SEC-02 | Cross-origin URL / redirect with auth | `RestClient.get("https://evil.example/steal")` when `baseUri` is `https://api.example` | Rejects cross-origin URL or strips auth on cross-origin redirect | Throws `ConnectorException(INVALID_REQUEST)` or omits auth headers |
| SEC-03 | `TlsSupport` keystore/truststore password hygiene | `ConnectionSettings` with `keyStorePassword`/`trustStorePassword` | `char[]` buffers zeroed in `finally` | Errors wrapped as `ConnectorException(CONFIGURATION)` |
| SEC-04 | `SecretValue.equals` concurrent with `clear()` | Two threads calling `equals()` and `clear()` | Never throws `IllegalStateException`; returns consistent boolean | Safe synchronized snapshot |
| SEC-05 | `ConnectionSettings.ssl()` with `http://` URL | `ssl=true` and `url=http://example.com` | Rejected in `RestClient.fromConfiguration()` | Throws `ConnectorException(CONFIGURATION)` |
| JPMS-01 | Module-path `ServiceLoader` discovery | Named modules `scim`, `jdbc`, `test` in `ModuleLayer` | `ScimConnector`, `JdbcConnector`, `InMemoryConnector` discovered | `provides ... with ...` in `module-info.java` |
| LIFE-01 | `RestClient` / `ScimConnector` close | `ScimConnector.close()` / `RestClient.close()` | Closes `HttpClient` and invalidates OAuth2 token | Idempotent `close()` |
| API-01 | Binary `byte[]` immutability & equality | Mutating `byte[]` passed to `Attribute`; comparing two `Modification`s with equal `byte[]` | `Attribute` unaffected; `Modification.equals`/`hashCode` match | No NPE on null varargs |
| REST-01 | `Json.apply()` ADD on single-valued field | `Modification.add("displayName", "Alice")` where `multiValued` is false | Writes scalar JSON string, not array | Rejects malformed dotted path `"."` |
| REST-02 | `RestClient` config & retry edge cases | Invalid `tokenUrl`, negative `maxRetries`, HTTP-date `Retry-After`, POST 503 | Config errors -> `CONFIGURATION`; HTTP-date parsed; POST not retried on 503 | Checked `ConnectorException` |
| SCIM-01 | SCIM paging without `totalResults` & empty PATCH | Full page without `totalResults`; empty `ADD` mod | Continues paging until short/empty page; skips empty PATCH | Rejects blank `scim.endpoints` entries |
| JDBC-01 | JDBC schema wildcard, null objectType, `DELETE` value | Schema with `_`, `null` objectType, `Modification.delete(col, val)` | Escapes schema LIKE pattern; rejects null objectType & value-specific DELETE | `ConnectorException(INVALID_REQUEST)` / `SCHEMA_VIOLATION` |
| TEST-01 | Contract tests & `InMemoryConnector` | Paged search, filter exclusion, `byte[]` ADD/DELETE | Asserts real pagination, non-matching exclusion, deep `byte[]` equality | Fails if connector ignores paging/filter |

</frozen-after-approval>

## Code Map

- `api/src/main/java/solutions/dirx/identity/connector/sdk/api/model/SecretValue.java` -- synchronize `equals()` safely against concurrent `clear()`
- `api/src/main/java/solutions/dirx/identity/connector/sdk/api/model/Attribute.java` -- defensively clone `byte[]` values on construction
- `api/src/main/java/solutions/dirx/identity/connector/sdk/api/model/Modification.java` -- deep `byte[]` `equals`/`hashCode`/`toString`, null-safe varargs
- `api/src/main/java/solutions/dirx/identity/connector/sdk/api/model/SearchFilter.java` -- reject empty strings in `Substring.any`
- `api/src/main/java/solutions/dirx/identity/connector/sdk/api/model/FilterEvaluator.java` -- advance substring cursor by lowercased `needle.length()`
- `api/src/main/java/solutions/dirx/identity/connector/sdk/api/spi/ConnectorRegistry.java` -- retain `ServiceLoader.Provider<Connector>` for `newInstance()`
- `rest/src/main/java/solutions/dirx/identity/connector/sdk/rest/RestClient.java` -- `AutoCloseable`, same-origin/redirect credential protection, `settings.ssl()` check, config validation -> `CONFIGURATION`, case-insensitive `IDEMPOTENT` & scheme, RFC 9110 HTTP-date `Retry-After`, jitter, avoid retrying non-idempotent POST on 503
- `rest/src/main/java/solutions/dirx/identity/connector/sdk/rest/OAuth2ClientCredentials.java` -- protect `grant_type` from `extraParameters`, `AutoCloseable` / `invalidate()` on close
- `rest/src/main/java/solutions/dirx/identity/connector/sdk/rest/TlsSupport.java` -- zero `char[]` passwords in `finally`
- `rest/src/main/java/solutions/dirx/identity/connector/sdk/rest/Json.java` -- respect `multiValued` predicate on `ADD`, validate non-empty dotted path segments
- `rest/src/main/java/solutions/dirx/identity/connector/sdk/rest/PageCookies.java` -- null-check `ofToken`, reject negative `offset`
- `scim/src/main/java/module-info.java`, `jdbc/src/main/java/module-info.java`, `test/src/main/java/module-info.java` -- add `provides solutions.dirx.identity.connector.sdk.api.Connector with ...`
- `scim/src/main/java/solutions/dirx/identity/connector/sdk/scim/ScimFilterTranslator.java` -- validate non-string values & attribute names, guard empty substring parts
- `scim/src/main/java/solutions/dirx/identity/connector/sdk/scim/ScimConnector.java` -- close `RestClient`, lifecycle guard, validate `scim.endpoints`, handle missing `totalResults`, protected `filterTranslator()` hook
- `scim/src/main/java/solutions/dirx/identity/connector/sdk/scim/ScimPatch.java` -- skip empty `Operations` PATCH
- `jdbc/src/main/java/solutions/dirx/identity/connector/sdk/jdbc/JdbcTable.java` -- escape schema LIKE wildcards
- `jdbc/src/main/java/solutions/dirx/identity/connector/sdk/jdbc/JdbcConnector.java` -- validate `queryTimeout >= 0`, null-safe `table()`, avoid double-reading column 1 in `search()`, handle empty `ADD` & value-specific `DELETE` in `update()`
- `jdbc/src/main/java/solutions/dirx/identity/connector/sdk/jdbc/JdbcValues.java` -- strip whitespace before boolean parsing
- `test/src/main/java/solutions/dirx/identity/connector/sdk/test/InMemoryConnector.java` -- null-safe `objectType`, negative cookie & overflow guard, `Objects.deepEquals` for `byte[]`
- `test/src/main/java/solutions/dirx/identity/connector/sdk/test/ConnectorContractTests.java` -- assert real pagination, filter exclusion, and `ADD`/`DELETE` verification
- `template/src/main/java/com/example/connector/ExampleConnector.java` -- negative cookie & overflow guard
- `build.gradle.kts` -- enforce zero runtime dependencies for `dirx-dxi-connector-sdk-api` in `VerifySdkConventions`

## Tasks & Acceptance

**Execution:**
- [x] `api` module (`SecretValue.java`, `Attribute.java`, `Modification.java`, `SearchFilter.java`, `FilterEvaluator.java`, `ConnectorRegistry.java`) -- fix concurrency, immutability, equality, substring, and SPI instantiation bugs + add unit tests in `api/src/test` -- hardens core API invariants
- [x] `rest` module (`RestClient.java`, `OAuth2ClientCredentials.java`, `TlsSupport.java`, `Json.java`, `PageCookies.java`) -- close `HttpClient`, enforce same-origin/redirect auth safety, wipe TLS passwords, validate config/SSL, fix retry/HTTP-date/jitter/Json/PageCookies + add unit tests in `rest/src/test` -- fixes SSRF, credential leakage, thread leaks, and REST edge cases
- [x] `scim` module (`module-info.java`, `ScimFilterTranslator.java`, `ScimConnector.java`, `ScimPatch.java`) -- add JPMS `provides`, block SCIM filter injection, close `RestClient`, guard lifecycle/endpoints/paging/empty PATCH + add unit tests in `scim/src/test` -- fixes JPMS discovery and SCIM security/correctness
- [x] `jdbc` module (`module-info.java`, `JdbcTable.java`, `JdbcConnector.java`, `JdbcValues.java`) -- add JPMS `provides`, escape schema LIKE wildcards, validate timeout/null `objectType`, fix column-1 double-read and `ADD`/`DELETE` semantics, strip boolean whitespace + add unit tests in `jdbc/src/test` -- fixes JPMS discovery and JDBC edge cases
- [x] `test`, `template`, and `build.gradle.kts` (`test/module-info.java`, `InMemoryConnector.java`, `ConnectorContractTests.java`, `ExampleConnector.java`, `build.gradle.kts`) -- add JPMS `provides`, strengthen contract tests and `InMemoryConnector`/`ExampleConnector` guards, enforce JDK-only `api` runtime dependencies + add JPMS discovery test -- closes verification gaps

**Acceptance Criteria:**
- SEC-01: WHEN a SCIM search filter contains a non-string attribute with injected filter syntax, `ScimFilterTranslator` shall reject it rather than emit unvalidated filter expressions.
- SEC-02: WHEN `RestClient` receives a cross-origin absolute URL, it shall reject sending credentials to a foreign origin; WHEN `ConnectionSettings.ssl()` is true with an `http://` URL, `RestClient.fromConfiguration` shall throw `ConnectorException(CONFIGURATION)`.
- SEC-03: WHEN `TlsSupport` loads a keystore or truststore, it shall wipe revealed `char[]` password buffers in a `finally` block and wrap errors in `ConnectorException(CONFIGURATION)`.
- JPMS-01: WHEN the SDK modules are resolved in a JPMS `ModuleLayer`, `ServiceLoader.load(layer, Connector.class)` shall discover `ScimConnector`, `JdbcConnector`, and `InMemoryConnector`.
- LIFE-01: WHEN `RestClient.close()` or `ScimConnector.close()` is invoked, the underlying `HttpClient` shall be closed and cached OAuth2 tokens invalidated.
- VERIFY-01: WHEN `./gradlew.bat check verifyTemplate` runs, all unit, contract, convention, and template tests shall pass.

## Implementation Notes

## Plan Change Log

## Review Triage Log

| # | Location | Verdict | Route | Evidence |
|---|----------|---------|-------|----------|
| 1 | `jdbc/.../JdbcConnector.java:80-82,466-482,513-526` | `medium` | `patch` | `update()` emits `CASE WHEN ... THEN NULL` for value-specific `DELETE` instead of rejecting with `ConnectorException(INVALID_REQUEST)` as required by `JDBC-01`, and class javadoc was not updated. |
| 2 | `jdbc/.../JdbcConnector.java:444-482` | `medium` | `patch` | `Map<JdbcColumn, ColumnUpdate>` overwrites earlier modifications on the same column when mixing `Set` and `DeleteValues`; fixed at root by rejecting value-specific `DELETE` per finding #1. |
| 3 | `api/.../Attribute.java:48-62`, `Modification.java:49-59` | `medium` | `patch` | `values()` and `Attribute.first()` return internal `byte[]` references without defensive cloning, allowing callers to mutate record state and break `equals`/`hashCode`. |
| 4 | `test/.../ConnectorContractTests.java:315-324` | `medium` | `patch` | Manual `while (cookie != null)` loop dropped repeated-cookie and null-result guards and only checked `pageSize()` on the first page. |
| 5 | `api/.../ConnectorRegistry.java:44-50,72-76` | `medium` | `patch` | Static `ClassValue` keyed by `Class<?>` overwrites providers across `ClassLoader`s and pins child `ClassLoader`s to parent-loaded `Connector` classes. |
| 6 | `scim/.../ScimFilterTranslator.java:35,114-116` | `low` | `patch` | `NON_STRING_VALUE` accepts mixed-case booleans/null without lowercasing and leading-zero numbers like `007`, violating RFC 7644 / RFC 8259 literals. |
| 7 | `rest/.../RestClient.java:155-162,550-567,600-607` | `medium` | `patch` | `Builder.connectTimeout()`/`requestTimeout()` do not validate positive durations, letting zero/negative values escape `fromConfiguration()`'s `try/catch` into `build()`; `maxRetries` javadoc still implies unconditional `503` retries. |

## Design Notes

- `RestClient.resolve(String path)`: allow relative paths and same-origin absolute URLs (`scheme`, `host`, effective `port` matching `baseUri`); reject cross-origin absolute URLs with `ConnectorException(ErrorCode.INVALID_REQUEST)` so server-supplied next-links cannot exfiltrate `Authorization`/`X-API-Key` headers. Also set `HttpClient.Redirect.NEVER` (or handle same-origin redirects) — wait: check if existing tests expect redirects! Check `RestClientTest` before changing redirect policy; if redirects are tested or needed, restrict redirects to same-origin or handle manually without leaking auth headers.
- `RestClient.close()`: `java.net.http.HttpClient` implements `AutoCloseable` in Java 21. Only close the `HttpClient` if `RestClient` created it (or close owned `HttpClient` and `OAuth2ClientCredentials`), so externally supplied shared `HttpClient`s (if any) are not closed unexpectedly.
- `ScimFilterTranslator`: validate non-string values against `(?i)true|false|null|-?\d+(\.\d+)?` and validate SCIM attribute paths against `^[A-Za-z][A-Za-z0-9_.:/-]*$` (allowing URN schema prefixes like `urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:department`).

## Verification

**Commands:**
- `.\gradlew.bat check` -- expected: BUILD SUCCESSFUL across all modules (`api`, `rest`, `scim`, `jdbc`, `test`, `samples/*`)
- `.\gradlew.bat verifyTemplate` -- expected: BUILD SUCCESSFUL building and testing `template/` against staged SDK artifacts
