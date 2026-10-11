# Moera Search — Agent Instructions

## Documents

- Keep all project documentation under `doc/`. Do not create documentation files in `docs/` or elsewhere.
- Format all documents with a maximum line length of 120 characters.

## Dependency injection

- Use `@Inject` on fields for dependency injection. Do not annotate constructors with `@Inject`.
- Do not pass dependencies through constructors.
