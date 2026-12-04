# Fixtures and the frozen legacy oracle

Each fixture has its inputs under `<case>/src`. The following fixtures also have
`<case>/expected/legacy`, frozen from the external legacy annotation processor
(`hipster-processor` 1.3.4) and used by `LegacyOracleTest`:

- `basic`
- `transient`
- `wildcard`
- `annotations`
- `skip`
- `inheritance`
- `nested` (frozen under `demo/Outer_`, the legacy generated package)
- `namespaces` (custom annotations with the library simple names; the legacy processor ignores them too)

`cycle` has no legacy oracle: `javac` rejects the cyclic inheritance before any processor runs.
The new pass's cycle divergence is covered by `InheritanceAndOptionsTest` instead.

`basic/expected/metadata` is the frozen metadata schema snapshot (`MetadataSchemaTest`): the
manifest and both entity documents, including line locations and the JSON-only `column` field.

The legacy files were generated with:

```
javac -cp <processor/target/classes>:<hipster-sql 1.3.3>:<javapoet>:<persistence-api>:<jackson-annotations>:<slf4j> \
      -processor hr.hrg.hipster.processor.HipsterDaoProcessor -proc:only \
      -s <out>/gen -d <out>/classes <case>/src/**/*.java
```

`LegacyOracleTest` compares the new output against those files structurally: type declarations,
supertypes, public/protected fields and method signatures. Formatting, Javadoc, parameter names and
the skipped-accessor pass-through are intentionally not compared. Regenerate an oracle only when the
legacy behavior is deliberately being re-frozen; the files are test data, not generated sources for
this module.
