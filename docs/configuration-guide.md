# Configuration guide: the generic SCIM, JDBC and SPML connectors

This guide is for administrators who want to provision a target system with one of the
connectors that come with the SDK, **without writing code**:

| Connector | SDK Connector Name | Use it for |
|---|---|---|
| SCIM 2.0 | `scim` | Any service that offers a SCIM 2.0 API (RFC 7643/7644), for example cloud applications and identity providers |
| Database (JDBC) | `jdbc` | Accounts and groups stored in tables of a relational database |
| SPML (SOAP) | `spml` | Any service that offers SPML 1.0 or SPML 2.0 (DSML profile) over SOAP |

You configure these connectors only through properties in DirX Identity. If you need logic that
cannot be expressed in properties, see the [developer guide](developer-guide.md) instead.

Contents:

1. [Before you start](#1-before-you-start)
2. [Get the connector bundle](#2-get-the-connector-bundle)
3. [Install the bundle](#3-install-the-bundle)
4. [Create the connector configuration](#4-create-the-connector-configuration)
5. [Configure the SCIM connector](#5-configure-the-scim-connector)
6. [Configure the JDBC connector](#6-configure-the-jdbc-connector)
7. [Configure the SPML connector](#7-configure-the-spml-connector)
8. [Attribute names in workflows](#8-attribute-names-in-workflows)
9. [Troubleshooting](#9-troubleshooting)

## 1. Before you start

You need:

* DirX Identity with the Java-based Identity Server (IdS-J) and support for connectors of type
  **SDK Connector**.
* Access to the IdS-J host, to copy the bundle and restart the server.
* For SCIM: the SCIM base URL of the service and credentials (user/password, OAuth 2.0 client,
  bearer token or API key).
* For JDBC: the JDBC URL, a database user, and the JDBC driver jar of your database.
* For SPML: the URL of the SPML SOAP endpoint, credentials, the SPML version (1.0 or 2.0) and,
  for SPML 2.0, the target ID if the service has several targets.

## 2. Get the connector bundle

A *connector bundle* is a zip file with one directory that contains the connector and all
libraries it needs. If your DirX Identity delivery contains `scim-<version>-connector.zip`,
`jdbc-<version>-connector.zip` or `spml-<version>-connector.zip`, use these files and continue
with step 3.

Otherwise, build them from this repository. You need JDK 21 or newer.

```shell
git clone https://github.com/DE-MUC-CYSP-DIRX/dirx-identity-connector-sdk.git
cd dirx-identity-connector-sdk
./gradlew :dirx-dxi-connector-sdk-scim:connectorBundle :dirx-dxi-connector-sdk-jdbc:connectorBundle :dirx-dxi-connector-sdk-spml:connectorBundle
```

On Windows, use `.\gradlew.bat`. The bundles are created here:

| Bundle | File |
|---|---|
| SCIM | `scim/build/connector/scim-<version>-connector.zip` |
| JDBC | `jdbc/build/connector/jdbc-<version>-connector.zip` |
| SPML | `spml/build/connector/spml-<version>-connector.zip` |

The bundles do not contain the SDK API, because DirX Identity provides it. The JDBC bundle
does not contain a JDBC driver; you add it in step 3. Besides the connector jar, the JDBC bundle
contains `dirx-dxi-connector-sdk-jdbc-registration-<version>.jar`, which registers the connector
`jdbc`; keep it in the bundle directory. Likewise, the SPML bundle contains
`dirx-dxi-connector-sdk-spml-registration-<version>.jar`, which registers the connector `spml`.

## 3. Install the bundle

1. Unzip the bundle on the IdS-J host into `<IdS-J install>/connectors/`. This creates
   `connectors/scim/`, `connectors/jdbc/` or `connectors/spml/`.
2. **JDBC only:** copy the JDBC driver jar of your database into `connectors/jdbc/`, for
   example `postgresql-42.7.4.jar`, `mssql-jdbc-12.8.1.jre11.jar` or `ojdbc11.jar`.
3. Restart IdS-J. Loaded bundles are cached until the next restart, so restart IdS-J
   whenever you add, replace or remove files in a bundle directory.

You can install a bundle more than once under different directory names, for example
`connectors/jdbc-hr/` and `connectors/jdbc-erp/` with different drivers.

## 4. Create the connector configuration

In the DirX Identity Manager, create a Java real-time workflow whose connector is of type
**SDK Connector**. Configure the connector as follows.

### 4.1 General settings

| Setting | SCIM | JDBC | SPML |
|---|---|---|---|
| **SDK Connector Name** (`sdkConnectorName`) | `scim` | `jdbc` | `spml` |
| **Connector Bundle Path** (`sdkConnectorPath`) | `../connectors/scim` | `../connectors/jdbc` | `../connectors/spml` |
| **Default Object Type** (`defaultObjectType`) | `User` | an object type of `jdbc.tables`, for example `Account` | an object type of `spml.objectClasses`, for example `User`; any name without mappings |
| **Secret Properties** (`sdkSecretProperties`) | `bearerToken`, `apiKey` or `proxyPassword`, if you use them | usually empty | `proxyPassword`, if you use it |
| **Secret Attributes** | attributes besides `userPassword` whose values are secrets | the same | the same |

Set **Connector Bundle Path** either to a path relative to `<IdS-J install>/bin`, the IdS-J
working directory, as in the table, or to the absolute path of `<IdS-J install>/connectors/scim`
or `<IdS-J install>/connectors/jdbc`. Instead of the SDK Connector Name, you can set
**SDK Connector Class** (`sdkConnectorClass`) to
`solutions.dirx.identity.connector.sdk.scim.ScimConnector`,
`solutions.dirx.identity.connector.sdk.jdbc.JdbcConnector` or
`solutions.dirx.identity.connector.sdk.spml.SpmlConnector`.

**Object types.** Every request that the adapter passes to the connector names an object type
of the connector, such as `User` and `Group` (SCIM) or a name in `jdbc.tables` (JDBC). The
adapter takes it from the operational attribute `objecttype` of the request and uses the
**Default Object Type** only if the request has none. The channel environment property
`objecttype` (for example `SvcTSAccount`) is a DirX Identity setting and is not used for this.
If a workflow has only one object type, setting the **Default Object Type** is enough. If it has
several channels, such as accounts and groups, set the object type in each channel:

* For searches, joins and member searches, add it to the operational attributes of the
  channel's export:

  ```xml
  <spml:attr name="objecttype"><dsml:value>Group</dsml:value></spml:attr>
  ```

* For add, modify and delete requests, add a constant operational attribute mapping:

  ```xml
  <operationalAttrMapping mappingType="constant" name="objecttype"><value>Group</value></operationalAttrMapping>
  ```

### 4.2 Connection settings

The connection settings come from the connected directory and the bind profile:

| Setting | SCIM | JDBC | SPML |
|---|---|---|---|
| URL | SCIM base URL, for example `https://scim.example.com/scim/v2` | JDBC URL, for example `jdbc:postgresql://db.example.com:5432/hr` | URL of the SPML SOAP endpoint, for example `https://sap.example.com/spml/spmlservice` |
| User / password | Basic credentials, or the client id and secret for OAuth 2.0 | database user and password | HTTP Basic credentials, or the WS-Security user name token with `soap.wsSecurity=usernameToken` |
| SSL | if set, the URL (and the token URL) must use `https` | not used; configure TLS in the JDBC URL or with `jdbc.property.*` | as for SCIM |
| Key store / trust store | client certificate and trusted CAs (PKCS#12 or JKS) | not used | as for SCIM |

### 4.3 Custom properties

Everything else is configured with *custom properties*, which are name/value pairs in the
connector configuration. Sections 5, 6 and 7 list them.

* **Names** are case-insensitive: `scim.pageSize` and `SCIM.PAGESIZE` are the same property.
* **Multi-valued properties** take one value per mapping. Enter each mapping, such as
  `Account=accounts`, as a separate value of the property. Do not join several mappings into
  one value.
* **Booleans** accept `true`, `yes`, `on`, `1` and `false`, `no`, `off`, `0`.
* **Durations** are ISO-8601 durations such as `PT30S` or a number of milliseconds such as
  `30000`.
* **Secrets:** custom properties that contain secrets (`bearerToken`, `apiKey`, `proxyPassword`) must be listed
  in **Secret Properties**, so that DirX Identity treats them as secrets and passes them to the
  connector as such. The connection password and the key and trust store passwords are always
  secrets.

### 4.4 Test the configuration

Restart IdS-J, then run the connector's test operation, or start the workflow with a single
object. The test operation checks the configuration and the connection:

* SCIM reads `ServiceProviderConfig` (see `scim.testPath`).
* JDBC checks the connection (or runs `jdbc.testQuery`) and reads the metadata of every table
  in `jdbc.tables`.
* SPML sends a `schemaRequest` (SPML 1.0) or a `listTargetsRequest` (SPML 2.0).

Configuration errors are reported with the error code `CONFIGURATION` and a message that names
the property. See [Troubleshooting](#9-troubleshooting).

## 5. Configure the SCIM connector

### 5.1 Step by step

1. **Connection URL.** Enter the SCIM base URL, without the resource path: the URL below which
   the service offers `/Users`, `/Groups` and `/ServiceProviderConfig`.
2. **Authentication.** Choose the authentication with `authType`:

   | `authType` | What you configure |
   |---|---|
   | `basic` (default if a user is set) | connection user and password |
   | `oauth2` | `tokenUrl`; connection user = client id; connection password = client secret; optional `scope` and `clientCredentialsInBody=true` if the token endpoint expects the credentials in the request body |
   | `bearer` | custom property `bearerToken`, listed in **Secret Properties**; or `bearerTokenFile`, the absolute path of a file that contains the token. The connector reads the file before every request, so another process can renew the token. `bearerTokenFile` takes precedence over `bearerToken`. |
   | `apikey` | custom property `apiKey`, listed in **Secret Properties**; optional `apiKeyHeader` (default `X-API-Key`) |
   | `none` (default if no user is set) | nothing |

3. **Object types.** By default, the connector supports the object types `User` (endpoint
   `/Users`) and `Group` (endpoint `/Groups`). Keep these names, or map your own object types
   with `scim.endpoints` or `scim.resourceTypes` (see 5.3).
4. **Identifier on create.** The connector identifies objects by the SCIM `id`, which the
   service assigns. If the service expects the identifier of DirX Identity in an attribute, for
   example in `userName`, set `scim.createIdentifierAttribute=userName`.
5. **Provider quirks.** Check the table in 5.2 and set the properties your service needs.
6. **Proxy.** If the service can only be reached through an HTTP proxy, set `proxyHost` and
   `proxyPort` (default `8080`). If the proxy requires authentication, also set `proxyUser`
   and `proxyPassword` (listed in **Secret Properties**); the connector sends them with HTTP
   Basic. For `https` URLs, Java disables Basic authentication at proxies by default: start
   IdS-J with `-Djdk.http.auth.tunneling.disabledSchemes=` (empty value). Without `proxyHost`,
   the connector uses the proxy settings of the JVM (`https.proxyHost`, `https.proxyPort`,
   `http.nonProxyHosts`), if any.
7. **Test** as described in 4.4.

A minimal configuration for a standard SCIM service with OAuth 2.0:

| Property | Value |
|---|---|
| URL (connection) | `https://scim.example.com/scim/v2` |
| User / password (bind profile) | client id / client secret |
| `authType` | `oauth2` |
| `tokenUrl` | `https://login.example.com/oauth2/token` |
| `scope` | `scim.read scim.write` |

### 5.2 Adapting to the SCIM service

Many services deviate from the SCIM standard. Set these properties when you observe the
symptom:

| Symptom | Property |
|---|---|
| Errors or wrong attribute types caused by the service's `/Schemas` or `/ResourceTypes` | `scim.discovery=off`; optionally provide corrected definitions in `scim.schemaDefinitions` |
| `415 Unsupported Media Type` | `scim.contentType=application/json` |
| The service does not support `PATCH` | `scim.updateMethod=put` |
| PATCH with filters such as `emails[type eq "work"]` fails, or removing a missing value fails with `noTarget` | `scim.valuePathPatch=replaceAttribute` |
| The test fails because `/ServiceProviderConfig` does not exist | `scim.testPath` set to a path that exists, for example `Users?count=1` |
| A custom attribute is sent as a string but the service expects a number or boolean | `scim.attributeTypes`, for example `costCenter=integer` |
| A custom attribute must always be sent as an array | `scim.multiValuedAttributes` |
| Filters on a custom numeric or boolean attribute fail | `scim.nonStringAttributes` |
| Timeouts | `requestTimeout`, `connectTimeout` |

### 5.3 Object types, extensions and custom schemas

* **Different object type names.** `scim.endpoints` maps object types to endpoints, one value
  per object type: `Account=Users` and `Group=Groups`. Object types without a mapping use their
  own name as the endpoint.
* **Schema extensions.** `scim.resourceTypes` defines an object type with its endpoint, core
  schema and extensions, one value per object type:

  ```
  Account=Users;schema=urn:ietf:params:scim:schemas:core:2.0:User;extensions=urn:ietf:params:scim:schemas:extension:enterprise:2.0:User
  ```

  Separate several extensions with commas. Use `requiredExtensions=` for extensions that every
  object must have.
* **Custom schemas.** By default, the connector reads the schemas of the service from
  `/ResourceTypes` and `/Schemas` on first use (`scim.discovery=lazy`), or with `init` when the
  connector starts. If reading them fails, the connector uses the built-in RFC 7643 schemas
  and the configured definitions. If the service has no
  or broken schema endpoints, set `scim.discovery=off` and put RFC 7643 `Schema` or
  `ResourceType` definitions into `scim.schemaDefinitions`. Each value is either inline JSON or
  the path of a JSON file on the IdS-J host.

### 5.4 Property reference

| Property | Default | Meaning |
|---|---|---|
| `authType` | `basic` with a user, else `none` | `none`, `basic`, `bearer`, `apikey` or `oauth2` |
| `tokenUrl` | – | OAuth 2.0 token endpoint (`oauth2`) |
| `scope` | – | OAuth 2.0 scope (`oauth2`) |
| `clientCredentialsInBody` | `false` | send client id and secret in the token request body instead of a Basic header |
| `bearerToken` | – | bearer token (`bearer`); secret |
| `bearerTokenFile` | – | absolute path of a file with the bearer token (`bearer`), read before every request |
| `apiKey` | – | API key (`apikey`); secret |
| `apiKeyHeader` | `X-API-Key` | header that carries the API key |
| `proxyHost` | – | HTTP proxy host; without it, the JVM proxy settings apply |
| `proxyPort` | `8080` | HTTP proxy port |
| `proxyUser` | – | user for Basic authentication at the proxy |
| `proxyPassword` | – | password for Basic authentication at the proxy; secret |
| `connectTimeout` | `PT30S` | connect timeout |
| `requestTimeout` | `PT60S` | request timeout |
| `maxRetries` | `2` | retries after `429`, `502`, `503`, `504` and connection errors |
| `scim.endpoints` | `User=Users`, `Group=Groups` | multi-valued `objectType=path` |
| `scim.resourceTypes` | core `User` and `Group` | multi-valued `objectType=endpoint;schema=uri[;extensions=uri,…][;requiredExtensions=uri,…]` |
| `scim.discovery` | `lazy` | `lazy`, `init` or `off` |
| `scim.schemaDefinitions` | – | multi-valued; inline JSON or file path |
| `scim.attributeTypes` | – | multi-valued `name=type` with `string`, `boolean`, `integer`, `decimal`, `dateTime`, `binary`, `reference` or `complex` |
| `scim.multiValuedAttributes` | – | multi-valued; attributes always sent as arrays |
| `scim.nonStringAttributes` | from the schema | multi-valued; attributes written unquoted in filters |
| `scim.strictSchema` | `false` | reject attributes unknown to the schema instead of sending them |
| `scim.inferValueTypes` | `false` | send values of unknown attributes that look like booleans or numbers as such |
| `scim.createIdentifierAttribute` | – | attribute that receives the identifier on create, for example `userName` |
| `scim.updateMethod` | `patch` | `patch` or `put` |
| `scim.valuePathPatch` | `native` | `native` or `replaceAttribute` |
| `scim.pageSize` | `100` | page size of searches |
| `scim.testPath` | `ServiceProviderConfig` | path read by the test operation |
| `scim.contentType` | `application/scim+json` | content type of requests |
| `rest.logBodies` | `false` | log requests and responses at `TRACE`, with secrets masked |
| `rest.logMaxBodyBytes` | `4096` | maximum logged body size |
| `rest.logRedactFields` | – | multi-valued; further JSON fields to mask in logs |

### 5.5 Example: Users with the enterprise extension, and Groups

| Property | Value(s) |
|---|---|
| URL (connection) | `https://scim.example.com/scim/v2` |
| `authType` | `bearer` |
| `bearerToken` | the token; `bearerToken` listed in **Secret Properties** |
| `scim.resourceTypes` | `Account=Users;schema=urn:ietf:params:scim:schemas:core:2.0:User;extensions=urn:ietf:params:scim:schemas:extension:enterprise:2.0:User` |
| `scim.endpoints` | `Group=Groups` |
| `scim.createIdentifierAttribute` | `userName` |
| Default Object Type | `Account` |

Workflows then write attributes such as `userName`, `name.givenName`, `emails@work` and
`urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:department` (see section 7).
Group membership is written either on the group as `members` or on the user as `groups`.

## 6. Configure the JDBC connector

### 6.1 Step by step

1. **Driver.** Copy the driver jar into the bundle directory (step 3). Drivers register
   themselves; set `jdbc.driver` to the driver class only if yours does not.
2. **Connection.** Enter the JDBC URL as the connection URL, and the database user and password
   in the bind profile. Further driver settings go into `jdbc.property.<name>` properties, for
   example `jdbc.property.ssl=true`.
3. **Tables.** Map each object type to a table with `jdbc.tables`, one value per object type,
   for example `Account=accounts` and `Group=hr.groups`. Table names may be schema-qualified.
   The object types are the names before `=`.
4. **Key columns.** Each row is an object, identified by the value of its key column. By
   default, this is the table's primary key. If the table has no single-column primary key, set
   `jdbc.keyColumns`, for example `Group=name`. On create, the identifier from DirX Identity is
   written to the key column.
5. **Paging.** Keep the default `offset-fetch` for PostgreSQL, Oracle 12c+, SQL Server 2012+,
   Db2 and H2/HSQLDB. Set `jdbc.paging=limit-offset` for MySQL, MariaDB and SQLite.
6. **Attributes.** Every other column is an attribute with the column's name (case-insensitive).
   You only need mappings for renamed columns, complex attributes and multi-valued attributes
   (see 6.2).
7. **Test** as described in 4.4.

A minimal configuration for PostgreSQL:

| Property | Value(s) |
|---|---|
| URL (connection) | `jdbc:postgresql://db.example.com:5432/hr` |
| User / password (bind profile) | database user and password |
| `jdbc.tables` | `Account=accounts`, `Group=groups` |
| `jdbc.keyColumns` | `Group=name` (only if `groups` has no primary key) |
| Default Object Type | `Account` |

### 6.2 Complex and multi-valued attributes

* **Renamed columns and complex attributes in the main table.** `jdbc.attributeColumns` maps an
  attribute or sub-attribute to a column, one value per mapping:
  `User.userName=username`, `User.name.givenName=given_name`, `User.name.familyName=family_name`.
* **Multi-valued attributes in child tables.** `jdbc.childTables` maps a multi-valued attribute
  to a child table with a foreign-key column, one row per value:
  * `User.emails=user_email:user_id`: complex values; each other column of `user_email` is a
    sub-attribute. Rename them with `jdbc.attributeColumns`, for example
    `User.emails.value=address` and `User.emails.primary=is_primary`.
  * `User.roles=user_role:user_id:scalar`: plain values; the table must have exactly one value
    column besides the foreign key.

Example tables and configuration:

```sql
CREATE TABLE users      (id VARCHAR(64) PRIMARY KEY, username VARCHAR(100),
                         given_name VARCHAR(100), family_name VARCHAR(100));
CREATE TABLE user_email (id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                         user_id VARCHAR(64) NOT NULL REFERENCES users (id),
                         address VARCHAR(100), type VARCHAR(16), is_primary BOOLEAN);
CREATE TABLE user_role  (user_id VARCHAR(64) NOT NULL REFERENCES users (id),
                         role VARCHAR(32) NOT NULL);
```

| Property | Value(s) |
|---|---|
| `jdbc.tables` | `User=users` |
| `jdbc.attributeColumns` | `User.userName=username`, `User.name.givenName=given_name`, `User.name.familyName=family_name`, `User.emails.value=address`, `User.emails.primary=is_primary` |
| `jdbc.childTables` | `User.emails=user_email:user_id`, `User.roles=user_role:user_id:scalar` |

Each create, update and delete runs in one transaction. Deleting an object deletes its child
rows first. Renaming an object (changing the key) with child rows requires foreign keys with
`ON UPDATE CASCADE`.

### 6.3 Property reference

| Property | Default | Meaning |
|---|---|---|
| `jdbc.tables` | **required** | multi-valued `objectType=table` |
| `jdbc.keyColumns` | primary key | multi-valued `objectType=column` |
| `jdbc.attributeColumns` | – | multi-valued `objectType.attribute[.sub]=column` |
| `jdbc.childTables` | – | multi-valued `objectType.attribute=table:foreignKey[:scalar]` |
| `jdbc.driver` | – | driver class, only for drivers that are not registered as `java.sql.Driver` service |
| `jdbc.queryTimeout` | `0` (none) | statement timeout in seconds |
| `jdbc.testQuery` | – | SQL run by the test operation, for example `SELECT 1` |
| `jdbc.paging` | `offset-fetch` | `offset-fetch` or `limit-offset` |
| `jdbc.property.<name>` | – | passed to the driver as `<name>` |

### 6.4 JDBC URLs and paging by database

| Database | URL example | `jdbc.paging` |
|---|---|---|
| PostgreSQL | `jdbc:postgresql://host:5432/db` | `offset-fetch` |
| Microsoft SQL Server | `jdbc:sqlserver://host:1433;databaseName=db;encrypt=true` | `offset-fetch` |
| Oracle | `jdbc:oracle:thin:@//host:1521/service` | `offset-fetch` |
| MySQL | `jdbc:mysql://host:3306/db` | `limit-offset` |
| MariaDB | `jdbc:mariadb://host:3306/db` | `limit-offset` |

## 7. Configure the SPML connector

The SPML connector sends SPML requests in SOAP 1.1 or 1.2 envelopes. It supports add, modify,
delete, search (also lookup by identifier) and test, all synchronous. It does not support
asynchronous requests, batch, bulk, or the password and suspend capabilities.

### 7.1 Step by step

1. **Connection.** Enter the URL of the SOAP endpoint as the connection URL, and the user and
   password in the bind profile. By default they are sent as HTTP Basic authentication. For a
   WS-Security user name token instead, set `soap.wsSecurity=usernameToken` and `authType=none`.
2. **Version.** Set `spml.version` to `1` for SPML 1.0 (for example SAP NetWeaver User
   Management Engine) or keep `2` for SPML 2.0. For SPML 2.0, set `spml.targetId` if the service
   expects a target ID. Set `soap.version=1.2` only if the service requires SOAP 1.2, and
   `spml.soapAction` if it requires a SOAP action.
3. **Object types.** If the service keeps several object types apart by an object class
   attribute, map each object type to its class with `spml.objectClasses`, one value per object
   type, for example `User=sapuser` and `Group=sapgroup`. The connector adds the class on create,
   restricts searches to it, and returns found objects with their object type. Set
   `spml.objectClassAttribute` if the attribute is not `objectclass`. Without mappings, object
   types are not checked.
4. **Identifiers.** The identifier from DirX Identity is the SPML 1.0 `identifier` or the SPML
   2.0 `psoID`. For SPML 1.0, set `spml.identifierType` if the service expects a fixed
   identifier type, for example `UserIDAndOrDomainName` or a full URI. For SPML 2.0, set
   `spml.containerIds` to create objects of a type in a container.
5. **Test.** Run the test operation (4.4).

Example for SAP NetWeaver UME (SPML 1.0):

| Property | Value |
|---|---|
| URL (connection) | `https://sap.example.com/spml/spmlservice` |
| `spml.version` | `1` |
| `spml.objectClasses` | `User=sapuser`, `Group=sapgroup`, `Role=saprole` |

### 7.2 Attributes and modifications

Attributes are DSML attributes with simple values; binary values are sent as base64. Attribute
names are passed through as they are: use the names of the service. Names with a dot are read
as sub-attributes, which SPML does not have, and fail with `SCHEMA_VIOLATION`. Modifications
become DSML `add`, `replace` and `delete`; deleting single values sends `delete` with these
values.

SPML 2.0 searches are paged with the search iterator: page size `spml.pageSize` (default 100),
or the page size of DirX Identity. SPML 1.0 searches return all results at once.

### 7.3 Property reference

The SPML connector also accepts the REST properties of section 5.4 for authentication, proxy,
timeouts and retries (`authType`, `proxyHost`, `connectTimeout`, `requestTimeout`,
`maxRetries`, …).

| Property | Default | Meaning |
|---|---|---|
| `spml.version` | `2` | SPML version, `1` or `2` |
| `spml.targetId` | – | SPML 2.0 target ID of all requests |
| `spml.identifierType` | by identifier | SPML 1.0 identifier type, for example `GenericString`, `DN` or a full URI |
| `spml.soapAction` | empty | SOAP action of all requests |
| `spml.objectClasses` | – | multi-valued `objectType=class` |
| `spml.objectClassAttribute` | `objectclass` | attribute holding the object class |
| `spml.containerIds` | – | SPML 2.0 only: multi-valued `objectType=containerID` |
| `spml.pageSize` | `100` | SPML 2.0 page size of searches |
| `soap.version` | `1.1` | `1.1` or `1.2` |
| `soap.path` | – | path appended to the connection URL |
| `soap.wsSecurity` | `none` | `usernameToken` sends the connection user and password as WS-Security user name token |
| `soap.maintainSession` | `true` | send cookies set by the service with later requests |
| `soap.logBodies` | `false` | log request and response bodies at `TRACE` |
| `soap.logMaxBodyBytes` | `4096` | maximum logged body size |
| `soap.logRedactElements` | – | further element or attribute names whose values are masked in the log |

## 8. Attribute names in workflows

DirX Identity works with flat attribute names. The SDK Connector translates them into the
structured attributes of the connector:

| Name in DirX Identity | Meaning |
|---|---|
| `userName`, `displayName`, `active` | simple attribute |
| `name.givenName` | sub-attribute `givenName` of the complex attribute `name` |
| `emails@work` | `value` of the `emails` element with `type` `work` |
| `addresses@work.locality` | `locality` of the `addresses` element with `type` `work` |
| `members.value` | `value` of all elements of `members` |
| `urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:department` | attribute of a schema extension |
| `active{b}`, `level{n}`, `employeeNumber{s}` | value sent as boolean, number or string when the target schema does not define the attribute |

To use simpler names in workflows, define aliases with the multi-valued property
`flat.attributeAliases`, for example `workMail=emails@work` and
`department=urn:ietf:params:scim:schemas:extension:enterprise:2.0:User:department`.

Group membership can be mapped at the group or at the user:

* **At the group**: map `members.value` of the `Group` object type to the user identifiers.
* **At the user** (the DirX Identity default, attribute `memberOf`): set
  `flat.memberships=memberOf=Group/members.value`. DirX Identity then sends no `memberOf` to the
  user but adds or removes the user in `members` of each group listed in `memberOf`, after the
  user has been created or updated. To read `memberOf`, and for REPLACE of `memberOf`, also set
  `flat.attributeAliases=memberOf=groups.value`.

For JDBC, the attribute names are the column names, or the names mapped in 6.2. For SPML, they
are the DSML attribute names of the service (7.2).

## 9. Troubleshooting

| Message or symptom | Cause and fix |
|---|---|
| Connector `scim`/`jdbc`/`spml` not found | Check **Connector Bundle Path** and **SDK Connector Name**, and restart IdS-J after installing the bundle. For JDBC and SPML, the bundle directory must contain `dirx-dxi-connector-sdk-jdbc-registration-<version>.jar` or `dirx-dxi-connector-sdk-spml-registration-<version>.jar`. |
| `the connection URL is missing` / `the JDBC URL is required` | Set the URL in the connection settings. |
| `invalid connection URL (must be an http or https URI)` | Use the full SCIM base URL, including `https://`. |
| `SSL is required by connection settings, but URL scheme is not https` | Use an `https` URL, or clear SSL. |
| `the configuration lacks the bearerToken` (or `apiKey`, `tokenUrl`, `connection user`) | Set the property that `authType` needs (5.1); list `bearerToken` and `apiKey` in **Secret Properties**. |
| `cannot read the bearer token file …` / `the bearer token file … does not contain a valid token` | Check path and file permissions; the file must contain only the token. |
| `… failed with HTTP 407` | The proxy requires authentication: set `proxyUser` and `proxyPassword`. For `https` URLs, also start IdS-J with `-Djdk.http.auth.tunneling.disabledSchemes=` (5.1). |
| `unknown authType` | Use `none`, `basic`, `bearer`, `apikey` or `oauth2`. |
| A table or endpoint name such as `accounts,Group=groups` appears in errors | A multi-valued property contains several mappings in one value. Enter one mapping per value. |
| `… expected objectType=path but got …`, `… entries must have the form objectType=name …` | A mapping lacks the `=` or one of its sides. |
| `jdbc.tables is required` | Map at least one object type to a table. |
| `No suitable driver` or `cannot load the JDBC driver …` | Copy the driver jar into the bundle directory and restart IdS-J; check the URL prefix and `jdbc.driver`. |
| JDBC: `connect failed: … (SQLSTATE 28…)` | The database rejected the user or password of the bind profile. Messages never contain the password; secret values appear as `***`. |
| JDBC: `unsupported object type …` | The workflow uses an object type that is not in `jdbc.tables`. Check the mappings and the **Default Object Type**. |
| SCIM: `404` for an unexpected path such as `/Account` | The object type has no endpoint mapping, so its name is used as the path. Add it to `scim.endpoints` or `scim.resourceTypes`. |
| JDBC paging errors such as a syntax error near `OFFSET` | Set `jdbc.paging=limit-offset` (MySQL, MariaDB, SQLite). |
| SCIM: unexpected `400` responses | Set `rest.logBodies=true` and the log level of the connector to `TRACE`, and check the request; see 5.2 for common fixes. Switch body logging off again afterwards, because the bodies can contain personal data. |
| `scim.attributeAliases is no longer supported` | Rename the property to `flat.attributeAliases`. |
| `scim.typedReplace is no longer supported` | Use `scim.valuePathPatch`. |
| SPML: `unsupported object type …` | The workflow uses an object type that is not in `spml.objectClasses`. Check the mappings and the **Default Object Type**. |
| SPML: `unexpected SPML response …` or `SOAP fault …` | The service does not speak the configured version: check `spml.version`, `soap.version` and `spml.soapAction`. Set `soap.logBodies=true` and the log level of the connector to `TRACE` to see the requests and responses; passwords appear as `***`. |
| SPML: `asynchronous SPML execution is not supported` | The service answered `pending`. Configure it to execute requests synchronously. |

Errors returned by the target are mapped to provisioning errors such as `ALREADY_EXISTS`,
`NOT_FOUND`, `INVALID_CREDENTIALS` or `PERMISSION_DENIED`. The SCIM connector retries
temporary failures (`429`, `502`, `503`, `504`, connection errors) up to `maxRetries` times;
if they persist, and for timeouts, it reports a retryable error, so that DirX Identity retries
the operation later.
