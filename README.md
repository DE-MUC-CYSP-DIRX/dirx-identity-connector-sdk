# DirX Identity Connector SDK

Build provisioning connectors for [DirX Identity](https://www.dirx.solutions) in plain Java 21,
without depending on DirX Identity internals.

* **Small, stable core API.** It has no runtime implementation dependencies beyond the JDK.
  JSpecify provides nullness annotations for the public APIs.
* **Structured attribute model** with complex values, RFC 7644 paths and PATCH semantics, and
  shared helpers for value conversion, filter evaluation and modifications.
* **Helper modules** for REST/JSON, SOAP, SPML, SCIM 2.0 and JDBC targets, and a `flat` module for
  hosts and targets with flat attribute names (`name.givenName`, `emails@work`).
* **Test kit** with reusable contract tests, so you can run your connector without DirX Identity.
* **Template and samples** that build with Gradle or Maven.

Licensed under the [GNU Affero General Public License, version 3 only](LICENSE)
(`AGPL-3.0-only`). This includes the SDK, connector template and samples, except
for third-party components that retain their own licenses (see [NOTICE](NOTICE)).

When conveying covered works, you must comply with the license's corresponding-source
requirements. Modified versions that support remote user interaction must prominently
offer those users access to the corresponding source as required by section 13.
The license does not require every private fork to be published publicly. Whether an
independently written connector or a combination with a proprietary host is a covered
work requires legal assessment; no linking exception is granted here.

## Modules

All artifacts use the groupId `solutions.dirx.identity`.

| Artifact | Purpose | Dependencies |
|---|---|---|
| `dirx-dxi-connector-sdk-api` | Connector API, data model, configuration, errors, discovery | JSpecify annotations |
| `dirx-dxi-connector-sdk-test` | `ConnectorTestKit`, `ConnectorContractTests`, `InMemoryConnector` | api, JUnit 5 |
| `dirx-dxi-connector-sdk-rest` | `RestClient` with OAuth2, API key and basic authentication, TLS, retries, JSON and paging helpers | api, Jackson |
| `dirx-dxi-connector-sdk-scim` | Generic, extensible `ScimConnector` (SCIM 2.0); custom schemas and extensions through configuration | api, rest |
| `dirx-dxi-connector-sdk-jdbc` | Generic, extensible `JdbcConnector`; complex and multi-valued attributes in columns and child tables; `JdbcConnectorBase` and `SqlErrorMapper` as library for own JDBC connectors | api |
| `dirx-dxi-connector-sdk-soap` | `SoapClient` for SOAP 1.1 and 1.2 on top of `RestClient`: faults, WS-Security UsernameToken, session cookies, hardened XML parsing, masked XML wire log | api, rest |
| `dirx-dxi-connector-sdk-spml` | `SpmlClient` for SPML 1.0 and 2.0 (DSML) over SOAP, `SpmlErrorMapper`, and the generic, extensible `SpmlConnector` | api, soap |
| `dirx-dxi-connector-sdk-flat` | `FlatProjection` between the structured model and flat names, for hosts and flat-storage connectors | api, Jackson |
| `dirx-dxi-connector-sdk-bom` | Aligns the versions of all modules | – |

The SCIM connector reads the provider's schemas from `/ResourceTypes` and `/Schemas`. If a
provider returns invalid or incomplete data there, set `scim.discovery=off` (optionally with
`scim.schemaDefinitions`). See the [developer guide](docs/developer-guide.md#scim-20-dirx-dxi-connector-sdk-scim).

## Quick start

To use the generic SCIM, JDBC or SPML connector without writing code, follow the
[configuration guide](docs/configuration-guide.md). To build your own connector:

1. Copy [`template/`](template) and follow its README.
2. Implement your connector. The [developer guide](docs/developer-guide.md) explains how.
3. Run `gradle build` or `mvn verify`. This runs the contract tests and produces
   `<name>-<version>-connector.zip`.
4. Deploy the zip to DirX Identity and configure a connector of type **SDK Connector**.

A minimal connector:

```java
@ConnectorInfo(name = "hello", version = "1.0.0", objectTypes = "Account")
public class HelloConnector implements Connector, CreateOp {
    @Override public void init(ConnectorContext context) throws ConnectorException { }
    @Override public CreateResult create(CreateRequest request) throws ConnectorException {
        // call your target system here
        return CreateResult.of(request.identifier());
    }
    @Override public void close() { }
}
```

## Documentation

* [Configuration guide](docs/configuration-guide.md): install and configure the generic SCIM, JDBC and SPML connectors without writing code.
* [Developer guide](docs/developer-guide.md): concepts, operations, configuration, errors, testing, packaging and deployment.
* [API design](docs/api-design.md): the API contract and compatibility rules.
* [Samples](samples/README.md): CSV, REST, SCIM and JDBC connectors.
* [Changelog](CHANGELOG.md)

## Building the SDK

You need JDK 21 or newer. Run these from this directory:

```shell
git clone https://github.com/DE-MUC-CYSP-DIRX/dirx-identity-connector-sdk.git
cd dirx-identity-connector-sdk
./gradlew build            # compile, test, check conventions
./gradlew verifyTemplate   # build the template against the locally published SDK
./gradlew publishAllPublicationsToStagingRepository   # artifacts in build/staging-repo
```

On Windows, use `.\gradlew.bat` instead of `./gradlew`.
This is a standalone repository: no DirX Identity checkout or internal build
credentials are required. Product-specific adapters and factory data are
maintained separately and are not part of this AGPL-3.0-only SDK.

To use a Maven mirror, set `SDK_MAVEN_MIRROR_URL` (and optionally `SDK_MAVEN_MIRROR_USERNAME`
and `SDK_MAVEN_MIRROR_PASSWORD`).

## Publishing to internal Nexus

Set `NEXUS_USERNAME` and `NEXUS_PASSWORD` in the environment, then run:

```powershell
.\gradlew.bat publishAllPublicationsToNexusHostedRepository
```

This publishes the SDK modules and BOM (not the samples) to the internal
`GH_DE_MUC_CYSP_DIRX_MAVEN2_RHR` hosted repository at
`https://nexus.gsissc.myatos.net/repository/GH_DE_MUC_CYSP_DIRX_MAVEN2_RHR/`.
The version comes from `gradle.properties`.

`NEXUS_PASSWORD` accepts plain text or UTF-8 text encoded as Base64 with an
`enc:` prefix. Invalid Base64 fails the build explicitly. Base64 is encoding,
not encryption; keep credentials out of source control.

Local staging and the optional `SDK_PUBLISH_URL` release repository remain
available. Use the repository-specific task above to publish only to Nexus.

## Contributing and security

See [CONTRIBUTING.md](CONTRIBUTING.md). Report vulnerabilities as described in
[SECURITY.md](SECURITY.md). Do not use public issues for them.
