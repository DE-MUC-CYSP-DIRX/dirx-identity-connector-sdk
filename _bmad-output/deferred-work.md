- source_plan: _bmad-output/plan-sdk-security-and-architecture-fixes.md
  summary: Re-evaluate public Java record types and sealed SearchFilter source-compatibility contract for SDK v2
  evidence: Adding record components or sealed subtypes breaks Java 21 record patterns and exhaustive switch; changing public types is a breaking v2 redesign.

- source_plan: _bmad-output/plan-sdk-security-and-architecture-fixes.md
  summary: Align ConnectorConfiguration.getSecret(String) exception contract with SecretResolver.resolve(String) throws ConnectorException
  evidence: Adding a checked throws clause to ConnectorConfiguration.getSecret(String) breaks binary/source compatibility in v1.

- source_plan: _bmad-output/plan-sdk-security-and-architecture-fixes.md
  summary: Separate InMemoryConnector from JUnit-coupled ConnectorContractTests (and remove InMemoryConnector from test-kit META-INF/services pollution)
  evidence: Splitting or moving public classes/artifacts is a breaking packaging change suited for a coordinated SDK release.

- source_plan: _bmad-output/plan-sdk-security-and-architecture-fixes.md
  summary: Decouple ScimConnector and JdbcConnector concrete @ConnectorInfo registrations from extensible abstract base classes so subclasses can opt out of write capabilities
  evidence: Changing the class hierarchy and implemented capability interfaces of public ScimConnector/JdbcConnector is a breaking v2 redesign.

- source_plan: _bmad-output/plan-sdk-security-and-architecture-fixes.md
  summary: Add RetryableConnectorException.retryAfter() duration and automated japicmp/revapi binary compatibility checking against published releases
  evidence: Requires adding new API surface and a published Maven baseline artifact in CI.

- source_plan: _bmad-output/plan-scim-mapping-driven-schema.md
  summary: Add ConnectorContext.configurationDirectory() so connectors can resolve relative configuration file paths (e.g. scim.schemaDefinitions) against a host-provided directory
  evidence: Adding API surface to ConnectorContext needs host support in DirX Identity; until then relative paths resolve against the JVM working directory.
