# Moera Search — Agent Instructions

## Documents

- Keep all project documentation under `doc/`. Do not create documentation files in `docs/` or elsewhere.
- Format all documents with a maximum line length of 120 characters.

## Dependency injection

- Use `@Inject` on fields for dependency injection. Do not annotate constructors with `@Inject`.
- Do not pass dependencies through constructors.

## Neo4j

- Use only Cypher features and procedures available in Neo4j Community Edition 2025.04+, including in migrations.
- Verify new or modified Cypher against Community Edition. If a query uses APOC, verify it with the compatible APOC
  plugin for Community Edition.
- Prefer `Values.parameters()` for passing parameters to Cypher queries. Pass nullable values directly.
- When passing more than one parameter, start the first pair on the line after `Values.parameters(`, put each
  name and value together on their own indented line, and put the closing parenthesis on a separate line.
