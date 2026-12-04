# hipster-sql-tooling

Dev-time source generator for `hipster-sql` entities.

**Status: generation and option parity, 2026-12-03.** The module is wired into the reactor, discovers
`@HipsterEntity` interfaces through the JCodeBuddy engine (including annotated super-interfaces and
`package-info.java` options), and emits `<Entity>Visitor`, `<Entity>Immutable`, `<Entity>Update`,
`<Entity>Builder`, `<Entity>Meta` and `AllEntitiesInPackage` according to the legacy option
precedence. Metadata and the ordinal ledger are part of the same pass. The JCodeBuddy agent tool that
proposes these files is
[`jcodebuddy-tool-hipster-sql`](../../jcodebuddy/jcodebuddy-tool-hipster-sql/pom.xml); it calls the
same `HipsterSqlGenerator.render(...)` and never writes the tree itself.

The legacy annotation processor lives in the external `java-hipster-sql-1` checkout and remains the
reference/oracle. This module does not modify it or the `hipster-sql` runtime (the runtime has only the
approved `HipsterSqlUtil.annotation` fix).

## What is implemented

- `EntityDiscovery` — reads a source root through `SourceReader`/`TreeQueries`, indexes every type,
  finds top-level `@HipsterEntity` interfaces, and walks `extends` recursively. A non-static wildcard
  import (`import java.util.*;`) is reported as a `wildcard_import` divergence and copied verbatim
  into every generated file, so a type that only the wildcard resolves still compiles there. An annotated
  super-interface contributes its accessors before the subtype's own; an unannotated one contributes
  nothing (the legacy `makeProps` rule). A cycle is an `inheritance_cycle` divergence and the entity is
  not generated; unresolved/ambiguous supertypes and import conflicts are reported, never guessed.
- Package options — `package-info.java`'s `@HipsterEntity` is read and applied to every entity in the
  package, below the entity annotation and above the CLI/config defaults.
- `EntityModel` / `PropertyModel` — package, simple name, FQN, table, source path, imports, accessors,
  accessor annotations, the `@Id` primary, the SQL/Mongo column name (`@Column(name)` /
  `@HipsterColumn(name)`), `defaultColumnsRequired`/`@HipsterColumn(required=...)`,
  `@HipsterColumn(sql=...)`, `customType`/`customTypeKey`, `@JsonIgnore`, the declaring source file of
  each accessor, and whether the entity carries `@JsonTypeInfo`.
- Serializer details — `@JsonIgnore` accessors are skipped by the direct Jackson serializers and by
  Mongo `encode`; `@JsonTypeInfo` writes the `@type` discriminator (`Immutable`/`Update`) and the
  `_t` field (Mongo `encode`). `@HipsterColumn(sql=...)` reaches `ColumnMeta`'s column SQL, and
  `customType`/`customTypeKey` select the registered `ICustomType` handler.
- `JavaSourceWriter` — LF by default, four-space indent, explicit `blank(n)`, one final newline, no
  trailing whitespace.
- `ImportCollector` — imports the simple names the emitted type text needs; no wildcard imports.
- `VisitorEmitter` — `<Entity>Visitor` with one `visit(...)` over non-transient, non-`keepRest`
  accessors, when `genVisitor` is on.
- `ImmutableEmitter` — `<Entity>Immutable` with fields, empty/all-args/copy constructors, getters and
  both `getValue` forms; a `@Transient` property keeps its field/getter and gets the legacy void
  setter, but is excluded from the all-args and copy constructors. `--gen-json` adds
  `@JsonCreator`/`@JsonProperty` and the direct Jackson `serialize` implementation; a `@Id` property
  drives `equals`/`hashCode`; accessor annotations are copied and initial values are emitted.
- `UpdateEmitter` / `BuilderEmitter` — `<Entity>Update` with change-set bits and setters, optional
  Jackson serialization, and `inspectChange`'s unchanged-value guard; the fluent `<Entity>Builder`
  that builds an Immutable. When `genJson` is on, the Builder also carries the legacy
  `@JsonSerialize(using = DirectSerializer.class)` annotation and `IDirectSerializerReady` marker
  (the `serialize` method itself is inherited from `Update`).
- `MetaEmitter` / `AllEntitiesEmitter` — `<Entity>Meta` with sections selected independently:
  `genSql` (`fromResultSet`/`visitResult`, type handlers), `genJson` (mapper), `genMongo`
  (`encode`/`decode`, `mongoSkipNull`, `mongoUseFieldName`), `genAnnotations` (`ColumnMeta`
  annotations), `genVisitor` (the visitor type parameter and `visitResult`) and `genUpdate`
  (`getImplClasses`, `getUpdateClass`, `mutableCopy`). `@Transient` properties are excluded from the
  column set, `COLUMN_COUNT`, the arrays, the type handlers and the result-set reads. The class
  Javadoc carries the legacy usage examples (EntitySource, Dao, Cache, listener, and visitor when
  enabled). The package registry is emitted only for entities with `genMeta`.
- `EntityMetadataWriter` — per-entity `*.metadata.json` (identity, source hash, table, primary,
  package options source, effective options, locations/`declaredIn`, supertypes/inputs, fields with
  ordinals/annotations, artifacts) + `manifest.json`; no source text.
- `OrdinalLedger` — append-only `<Entity>.ledger.json`, bootstrap/append/refused removal, explicit
  `--allow-reorder` renumbering, atomic write.
- `HipsterSqlGenerator` — a pure `render(RenderRequest)` pass (no writes) plus the CLI over it.

## Options and precedence

The legacy order is preserved: **entity `@HipsterEntity` → `package-info.java` `@HipsterEntity` →
CLI/`--config` defaults → built-in defaults**. The built-in defaults are the processor's: `genMeta`
on, everything else off (`genVisitor` is opt-in, `genSql` is opt-in).

Options: `genJson`, `genMeta`, `genUpdate`, `genBuilder`, `genVisitor`, `genSql`, `genMongo`,
`genAnnotations`, `inspectChange`, `mongoSkipNull`, `mongoUseFieldName`, `columnMetaClass`.
`@HipsterEntity` writes them as `BooleanEnum` values; `DEFAULT` inherits from the next level, exactly
as the processor did and without its static-field leak.

`--config` is a JSON5 document in the DEC-021 subset:

```json5
{
  format: 1,
  columnMetaClass: "hr.hrg.hipster.entity.ColumnMeta",
  defaults: { genMeta: true, genVisitor: false, genSql: false },
  packages: ["com.example.entities"],
}
```

The tool's conventional config path is `.jcodebuddy/conf/hipster-sql.json5`.

## Run

Build and test:

```bash
JAVA_HOME=/path/to/jdk-25 mvn -o -f hipster-sql/hipster-sql-tooling/pom.xml test
```

Run the pass against the fixtures:

```bash
java -cp "hipster-sql/hipster-sql-tooling/target/classes:$(cat hipster-sql/hipster-sql-tooling/target/cp.txt)" \
  hr.hrg.hipster.sql.tooling.HipsterSqlGenerator \
  --source-root hipster-sql/hipster-sql-tooling/src/test/resources/fixtures/basic/src \
  --java-out .tmp/hipster-sql-out \
  --gen-visitor
```

`--check` compares instead of writing and exits `1` on a difference. `--model-dump <file>` writes
the portable resolved-model JSON (entities, options, properties, ordinals, annotations) used for
model-parity checks. `--help` lists every option, including the `--no-gen-*` forms used to override a
config or package default.

## Consumer comparison project

A separate consumer project lives at `D:\wrk\java\jcodebuddy_proto\hipster-sql-proto`. It uses the
JCodeBuddy module shape: `app` owns the entities and the legacy processor output, while the private
`project-automation` module owns the new generator invocation (and is skipped by install/deploy). It
has entities including `@Transient`, `keepRest`, nested entities and package options, runs the legacy
processor into `app/generated-old/java`, runs this tooling into `generated-new/java`, and compares the
two trees by compiling both and diffing `javap -public` output. See its `README.md`.

## Scope boundary

- The generated code targets Java 8, because `hipster-sql` is a Java 8 runtime.
- The tooling itself is Java 25, like the rest of JCodeBuddy.
- A `@HipsterColumn(skip = true)` accessor is kept out of the ordinal/columns/Visitor, but
  `Immutable`/`Update` still implement its getter and metadata records it under
  `skippedAccessors`.
- A nested `@HipsterEntity` is supported: its source FQN stays `pkg.Outer.Item`, the generated classes
  live in the legacy `pkg.Outer_` package, and generated references use the qualified `Outer.Item`
  type, matching the processor.
- `LegacyOracleTest` compares the generated API shape (type declarations, supertypes, public/protected
  fields and method signatures) against frozen legacy-processor output under
  `fixtures/<case>/expected/legacy` for the `basic`, `transient`, `wildcard`, `annotations`, `skip`,
  `inheritance` and `nested` fixtures. It intentionally ignores formatting, parameter names and the
  skipped-accessor pass-through; it is a structural oracle, not a byte-for-byte diff. The `cycle`
  fixture has no oracle because `javac` rejects it before the processor runs.
- An annotation is matched by its resolved type, not its simple name: explicit import, wildcard
  package or same package must resolve to the expected FQN. A project-local `@Id`, `@Column`,
  `@Transient`, `@JsonIgnore` or `@HipsterColumn` is ignored; [`AnnotationNamespaceTest`](src/test/java/hr/hrg/hipster/sql/tooling/AnnotationNamespaceTest.java)
  pins that with colliding annotation types.
- `MetadataConsumerTest` builds an entity/field/artifact view from the metadata JSON alone, never
  parsing generated Java; `MetadataSchemaTest` freezes the basic fixture's metadata documents;
  `LedgerRecoveryTest` covers an orphan ledger file (ignored) and a corrupt ledger (the pass refuses
  before writing Java).
- `--model-dump` writes the portable resolved model; watch/incremental mode is not implemented yet.
