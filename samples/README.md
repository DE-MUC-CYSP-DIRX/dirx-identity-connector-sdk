# Connector SDK samples

Runnable sample connectors that show the typical ways of building a connector with the SDK.
Every sample has a contract test based on `ConnectorContractTests` and runs without external
systems (temporary files, an in-process HTTP server or an in-memory HSQLDB database).

| Sample | Connector name | Shows |
|---|---|---|
| [`csv`](csv) | `sample-csv` | Implementing all operations from scratch: schema, filtering with `FilterEvaluator`, updates with `ModificationApplier`, paging cookies, rename, error mapping, locking and atomic file updates. Column names are flat names (`name.givenName`, `emails@work`) mapped with the `flat` module; `csv.jsonColumns` lists columns with JSON object strings. A write the columns cannot represent fails with `SCHEMA_VIOLATION`. |
| [`rest`](rest) | `sample-rest` | A connector for a proprietary JSON API using the REST helpers (`RestClient`, `Json`, `PageCookies`): filter push-down with client-side evaluation, read-modify-write updates with `Json.apply`, JSON objects as complex values. |
| [`scim`](scim) | `sample-scim-enterprise` | Configuring the generic `ScimConnector` for the SCIM enterprise extension (`scim.resourceTypes`) with schema-qualified extension names such as `urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:employeeNumber`, with a subclass only for a derived attribute. |
| [`jdbc`](jdbc) | `sample-jdbc-softdelete` | Customizing the generic `JdbcConnector`: soft delete with a status column, extra search conditions, custom SQL via `execute`/`prepare`. |

Build and test all samples from the `sdk` directory:

```shell
./gradlew :dirx-dxi-connector-sdk-sample-csv:build :dirx-dxi-connector-sdk-sample-rest:build \
          :dirx-dxi-connector-sdk-sample-scim:build :dirx-dxi-connector-sdk-sample-jdbc:build
```

Each connector is registered for `java.util.ServiceLoader` in
`src/main/resources/META-INF/services/solutions.dirx.identity.connector.sdk.api.Connector` and is
annotated with `@ConnectorInfo`; this is all that is needed for DirX Identity to discover it.
The `jdbc` module registers no connector itself, so a bundle built from the `jdbc` sample (its jar
and runtime dependencies) registers only `SoftDeleteJdbcConnector`, not the generic `jdbc`
connector as well.

The samples are not published as Maven artifacts.

The samples show how to write connectors. To use the generic SCIM or JDBC connector as is, with
configuration only, see the [configuration guide](../docs/configuration-guide.md).
