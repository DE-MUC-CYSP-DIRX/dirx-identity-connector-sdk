# Walkthrough: Connector SDK Security Hardening & Architecture Fixes (`28e485e`)

Target: commit `28e485e` on branch `improve-security` (34 files changed, +1060 / -147).
Current block: **Block 2 — Broad strokes**

---

## Block 1 — Intent

- [x] **Done**

*(Verbatim from [plan-sdk-security-and-architecture-fixes.md](../plan-sdk-security-and-architecture-fixes.md))*

**Problem:** The architecture review identified concrete security, JPMS modularity, resource-lifecycle, and edge-case correctness defects across `api`, `rest`, `scim`, `jdbc`, `test`, `template`, and `build.gradle.kts` (including SCIM filter injection, SSRF/credential leakage on cross-origin URLs/redirects, unwiped keystore/truststore password arrays, leaked `HttpClient` resources, broken JPMS `ServiceLoader` discovery, `SecretValue` concurrency race, and weak contract/verification tests).

**Approach:** Fix all backward-compatible security, lifecycle, JPMS, and edge-case findings across the SDK modules and strengthen unit, contract, and build convention verification, while preserving binary/source compatibility within v1 (deferring breaking v2 API redesigns to [deferred-work.md](../deferred-work.md)).

**Success signal:** `./gradlew.bat check verifyTemplate` passes cleanly with new tests proving each security, JPMS, lifecycle, and edge-case fix.

---

## Block 2 — Broad strokes

- [ ] **In progress** *(current)*

This commit hardens the v1 SDK across five main entry points without breaking binary or source compatibility:

1. [RestClient.java:149](../../rest/src/main/java/solutions/dirx/identity/connector/sdk/rest/RestClient.java#L149) — Enforces `ssl=true` against `http://` URLs, blocks cross-origin URLs and redirects from leaking auth headers, implements `AutoCloseable`, validates config/timeouts, and fixes retry/HTTP-date/jitter behavior.
2. [ScimFilterTranslator.java:40](../../scim/src/main/java/solutions/dirx/identity/connector/sdk/scim/ScimFilterTranslator.java#L40) — Validates SCIM attribute paths and non-string filter literals (booleans, `null`, JSON numbers) to prevent SCIM filter injection.
3. [TlsSupport.java:64](../../rest/src/main/java/solutions/dirx/identity/connector/sdk/rest/TlsSupport.java#L64) — Zeroes revealed keystore/truststore `char[]` passwords in `finally` blocks and wraps missing/invalid store errors as `ConnectorException(CONFIGURATION)`.
4. [SecretValue.java:95](../../api/src/main/java/solutions/dirx/identity/connector/sdk/api/model/SecretValue.java#L95) — Synchronizes `equals()` against concurrent `clear()` so secret comparison never races into `IllegalStateException`.
5. [ConnectorRegistry.java:43](../../api/src/main/java/solutions/dirx/identity/connector/sdk/api/spi/ConnectorRegistry.java#L43) — Caches `ServiceLoader.Provider` safely per owning `ClassLoader` for JPMS instantiation, paired with `provides ... with ...` declarations in `scim`, `jdbc`, and `test`.

---

## Block 3 — Security hardening (REST, SCIM, TLS, Secrets)

- [ ] **Unvisited**

External inputs and credentials now hit explicit validation boundaries before reaching HTTP, SCIM, or TLS layers: `RestClient` restricts requests to the configured origin and disables automatic redirects so auth headers cannot leak, `ScimFilterTranslator` whitelists attribute paths and JSON literal tokens, `TlsSupport` wipes password buffers in `finally`, `OAuth2ClientCredentials` prevents `extraParameters` from overriding `grant_type`, and `SecretValue` synchronizes `equals()` against `clear()`.

- [RestClient.java:149](../../rest/src/main/java/solutions/dirx/identity/connector/sdk/rest/RestClient.java#L149) — Rejects `http://` when `ConnectionSettings.ssl()` is `true`.
- [RestClient.java:367](../../rest/src/main/java/solutions/dirx/identity/connector/sdk/rest/RestClient.java#L367) — `resolve()` rejects cross-origin absolute URLs with `INVALID_REQUEST`; `build()` sets `HttpClient.Redirect.NEVER`.
- [ScimFilterTranslator.java:40](../../scim/src/main/java/solutions/dirx/identity/connector/sdk/scim/ScimFilterTranslator.java#L40) — Validates `ATTRIBUTE_PATH` and RFC 7644 / RFC 8259 `NON_STRING_VALUE` literals (lowercasing booleans/`null`, rejecting leading zeros and injected syntax).
- [TlsSupport.java:64](../../rest/src/main/java/solutions/dirx/identity/connector/sdk/rest/TlsSupport.java#L64) — Zeroes `char[]` password arrays in `finally` and catches `IllegalArgumentException` from `KeyStore.getInstance(File, char[])` as `CONFIGURATION`.
- [OAuth2ClientCredentials.java](../../rest/src/main/java/solutions/dirx/identity/connector/sdk/rest/OAuth2ClientCredentials.java) — Rejects `grant_type` override in `extraParameters` and invalidates cached tokens on `close()`.
- [SecretValue.java:95](../../api/src/main/java/solutions/dirx/identity/connector/sdk/api/model/SecretValue.java#L95) — Thread-safe `equals()` via synchronized snapshot without throwing on concurrent `clear()`.

---

## Block 4 — Resource lifecycle & REST/SCIM client correctness

- [ ] **Unvisited**

`RestClient` and `ScimConnector` now own and release their HTTP/OAuth2 resources deterministically via `AutoCloseable`, while REST/SCIM edge cases (non-idempotent 503 retries, HTTP-date `Retry-After`, jitter, positive timeout validation, single-valued `Json.apply(ADD)`, `PageCookies` bounds, SCIM paging without `totalResults`, and empty PATCH skipping) are tightened.

- [RestClient.java:200](../../rest/src/main/java/solutions/dirx/identity/connector/sdk/rest/RestClient.java#L200) — `close()` closes owned `HttpClient` and `OAuth2ClientCredentials`; `fromConfiguration()` wraps config/timeout validation into `CONFIGURATION`.
- [RestClient.java:441](../../rest/src/main/java/solutions/dirx/identity/connector/sdk/rest/RestClient.java#L441) — Case-insensitive `IDEMPOTENT` check, no `503` retry on non-idempotent methods, RFC 9110 HTTP-date `Retry-After` parsing, and retry jitter.
- [Json.java](../../rest/src/main/java/solutions/dirx/identity/connector/sdk/rest/Json.java) — `apply()` respects the `multiValued` predicate on `ADD` and rejects empty dotted path segments.
- [PageCookies.java](../../rest/src/main/java/solutions/dirx/identity/connector/sdk/rest/PageCookies.java) — Null-checks `ofToken()` and rejects negative `offset`.
- [ScimConnector.java](../../scim/src/main/java/solutions/dirx/identity/connector/sdk/scim/ScimConnector.java) — Closes `RestClient` on `close()`, guards uninitialized calls, validates `scim.endpoints`, continues paging when `totalResults` is absent, and exposes `protected filterTranslator()`.
- [ScimPatch.java](../../scim/src/main/java/solutions/dirx/identity/connector/sdk/scim/ScimPatch.java) — Skips sending empty `Operations` PATCH payloads.

---

## Block 5 — Core API model invariants & JPMS discovery

- [ ] **Unvisited**

Binary `byte[]` values in `Attribute` and `Modification` are now defensively cloned on both construction and read access (with deep `equals`/`hashCode` and null-safe varargs), substring filtering handles empty parts and case-folding length changes, and JPMS `ServiceLoader` discovery works on the module path without leaking child `ClassLoader`s.

- [Attribute.java](../../api/src/main/java/solutions/dirx/identity/connector/sdk/api/model/Attribute.java) & [Modification.java](../../api/src/main/java/solutions/dirx/identity/connector/sdk/api/model/Modification.java) — Clone `byte[]` on construction and in `values()`/`first()`, deep `equals`/`hashCode`/`toString`, null-safe varargs.
- [SearchFilter.java](../../api/src/main/java/solutions/dirx/identity/connector/sdk/api/model/SearchFilter.java) & [FilterEvaluator.java](../../api/src/main/java/solutions/dirx/identity/connector/sdk/api/model/FilterEvaluator.java) — Reject empty `Substring.any` entries; advance substring cursor by lowercased `needle.length()`.
- [ConnectorRegistry.java:43](../../api/src/main/java/solutions/dirx/identity/connector/sdk/api/spi/ConnectorRegistry.java#L43) — Stores `ServiceLoader.Provider` only when `type.getClassLoader()` matches the loading `ClassLoader`, avoiding child-loader leaks and cross-loader clobbering.
- JPMS `provides` declarations: [scim/module-info.java](../../scim/src/main/java/module-info.java), [jdbc/module-info.java](../../jdbc/src/main/java/module-info.java), [test/module-info.java](../../test/src/main/java/module-info.java).

---

## Block 6 — JDBC, test kit & template hardening

- [ ] **Unvisited**

JDBC metadata and updates now avoid wildcard schema collisions and enforce single-valued column semantics, while the shared contract test suite and reference connectors catch broken pagination, weak filters, and bad page cookies.

- [JdbcTable.java:129](../../jdbc/src/main/java/solutions/dirx/identity/connector/sdk/jdbc/JdbcTable.java#L129) — Escapes JDBC metadata LIKE wildcards (`_`, `%`) in schema names.
- [JdbcConnector.java:137](../../jdbc/src/main/java/solutions/dirx/identity/connector/sdk/jdbc/JdbcConnector.java#L137) & [JdbcConnector.java:441](../../jdbc/src/main/java/solutions/dirx/identity/connector/sdk/jdbc/JdbcConnector.java#L441) — Validates `queryTimeout >= 0`, guards `null` objectType, avoids double-reading column 1 in `search()`, treats empty `ADD` as no-op, and rejects value-specific `DELETE` with `INVALID_REQUEST`.
- [JdbcValues.java](../../jdbc/src/main/java/solutions/dirx/identity/connector/sdk/jdbc/JdbcValues.java) — Strips whitespace before boolean parsing.
- [ConnectorContractTests.java](../../test/src/main/java/solutions/dirx/identity/connector/sdk/test/ConnectorContractTests.java) — Verifies real multi-page traversal (page size, null result, repeated-cookie guard), filter exclusion, and `ADD`/`DELETE` behavior.
- [InMemoryConnector.java](../../test/src/main/java/solutions/dirx/identity/connector/sdk/test/InMemoryConnector.java) & [ExampleConnector.java](../../template/src/main/java/com/example/connector/ExampleConnector.java) — Null-safe `objectType`, negative/overflow page-cookie guards, and `Objects.deepEquals` for `byte[]` values.

---

## Block 7 — Periphery (build conventions & test suites)

- [ ] **Unvisited**

- [build.gradle.kts](../../build.gradle.kts) — `VerifySdkConventions` now fails the build if `dirx-dxi-connector-sdk-api` gains any runtime dependencies.
- [TlsSupportTest.java](../../rest/src/test/java/solutions/dirx/identity/connector/sdk/rest/TlsSupportTest.java) — New unit test covering empty TLS settings, PKCS#12 load, and missing-store/missing-alias `CONFIGURATION` wrapping.
- [ModelTest.java](../../api/src/test/java/solutions/dirx/identity/connector/sdk/api/model/ModelTest.java), [FilterEvaluatorTest.java](../../api/src/test/java/solutions/dirx/identity/connector/sdk/api/model/FilterEvaluatorTest.java), [SearchFilterTest.java](../../api/src/test/java/solutions/dirx/identity/connector/sdk/api/model/SearchFilterTest.java) — Unit tests for `SecretValue`, `Attribute`, `Modification`, `SearchFilter`, and `FilterEvaluator`.
- [RestClientTest.java](../../rest/src/test/java/solutions/dirx/identity/connector/sdk/rest/RestClientTest.java), [OAuth2ClientCredentialsTest.java](../../rest/src/test/java/solutions/dirx/identity/connector/sdk/rest/OAuth2ClientCredentialsTest.java), [JsonAndPagingTest.java](../../rest/src/test/java/solutions/dirx/identity/connector/sdk/rest/JsonAndPagingTest.java) — Unit tests for same-origin/redirect safety, SSL check, config errors, HTTP-date retry, `Json.apply`, and `PageCookies`.
- [ScimHelpersTest.java](../../scim/src/test/java/solutions/dirx/identity/connector/sdk/scim/ScimHelpersTest.java), [JdbcHelpersTest.java](../../jdbc/src/test/java/solutions/dirx/identity/connector/sdk/jdbc/JdbcHelpersTest.java), [ConnectorTestKitTest.java](../../test/src/test/java/solutions/dirx/identity/connector/sdk/test/ConnectorTestKitTest.java) — Unit and JPMS `ModuleLayer` discovery tests for SCIM, JDBC, and test kit.
