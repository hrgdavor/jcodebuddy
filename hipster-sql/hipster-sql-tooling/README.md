# hipster-sql-tooling

Dev-time source generator for `hipster-sql` entities.

**Status: generation and option parity, 2026-12-03; cooperative codegen, orphan reconciliation,
generated-file skip, javac metadata positions and the run record landed 2026-12-12.** The module is wired into the reactor, discovers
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
  A compilation unit whose first line is DEC-035's file marker is generated output: it is skipped
  before parsing, from the type index and from the divergence scan alike, so a tree that generates
  into itself never parses its own output.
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
  A location is a javac position — the declaration's line from `JavaSyntaxCheck`'s line map and the
  member name's column on it — never a text search, so a Javadoc mention cannot win over the
  declaration.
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

## Cooperative codegen (DEC-020, DEC-021 § 6)

Every generated `.java` carries the DEC-021 two-line header, and the pass honours what it promises:

- **`enabled:false` freezes the file.** The pass leaves it byte for byte alone and reports
  `file_frozen`. The freeze outranks `--force`: the two say opposite things about who owns the file,
  and a file cannot be both. The escape hatch is the freeze's own opt-out — set `enabled:true`, or
  delete the header line.
- **A member the generator did not emit is the developer's.** It is carried through verbatim — the
  javac span of the declaration plus the comment attached above it, never a re-printed tree — and
  inserted before the generated type's closing brace. Deleting it is the only way back into
  regeneration. The carry-over is a fixed point: a second pass reproduces the file byte for byte.
- **An edit to a generated member is reported and reverted.** The canonical body is emitted and
  `generated_member_diverged` names the member — silently keeping the edit would leave the file
  compiling against a stale shape the next time the emitter changes. The report is a one-off: a
  healthy file stops being reported.
- **`--force`** skips reconciliation, emits the canonical text everywhere, and reports every member
  it discards as `force_discarded_member`. It is the loud escape hatch for a rename or a shape change
  the reconciliation cannot match.

**Recognition rule** (published per DEC-020's acceptance criteria): a block the generator previously
emitted is recognised by the shape it emitted — the *direct* members of the generated top-level type:
nested types (`t:Name`), methods (`m:name/arity`), constructors keyed by the class name
(`c:Name/arity`) and fields (`f:name`). A member whose identity matches a canonical one is
generator-owned; anything else in the previous file is the developer's. A member whose *identity*
changed between revisions (a renamed property's getter, a different arity) does not match, so it
reads as the developer's and is preserved; deleting it by hand, or `--force`, is the remedy. No hint
comment is emitted: it would sit outside every preserved member's range and could never be stable.

The implementation is [`CooperativePass`](src/main/java/hr/hrg/hipster/sql/tooling/coop/CooperativePass.java),
the same mechanism `hipster-entity-tooling`'s `CooperativeCodegen` implements; the engine half
(`SourceReader`, `TreeQueries.memberText`) is shared, the shape walk is in-module per the port plan's
§ 9.4. The ledger and metadata JSON are out of scope: DEC-020 governs Java source. The JSON5 header
blob is read with the pinned DEC-021 subset (`GenerationConfig.json5()`), the same reader as `--config`.

## Orphan reconciliation (port plan § 9.3)

The pass only iterates over what it discovers, so an entity that is deleted or renamed leaves
everything it ever produced behind. The pass names every piece of it — and never deletes anything on
its own:

- `orphan_metadata` — a ledger or metadata document whose FQN is no longer discovered. The agent tool
  reports it as a divergence only: a tracked ledger belongs to the project.
- `orphan_artifact` — a `.java` file under `--java-out` carrying this generator's DEC-035 file
  marker that no discovered entity owns any more. The agent tool proposes its deletion through the
  write coordinator (`FileProposal.ChangeType.DELETE`); a rename you meant to keep is a manual move.
- `ledger_missing` — an FQN the previous `manifest.json` listed but whose ledger file is gone. The
  pass refuses to bootstrap ordinals for it ("refuse to guess": a lost tracked ledger must not
  silently renumber the entity) and writes nothing for that entity until the ledger is restored or
  the stale manifest entry is dropped.
- `--check` fails on any of the three: a tree with stale output is not a clean tree, even when every
  emitted file is byte-identical. Benign reporting divergences (`ledger_bootstrapped`,
  `wildcard_import`, …) still do not fail it.
- `--prune-metadata` is the only deletion the CLI performs: an explicit flag that deletes the
  orphaned **metadata documents** and reports each one. A tracked ledger is never pruned by any
  flag, and `--check` never prunes.

Ownership is judged against the full discovery set, before any `--packages` filter: an entity that
exists but is filtered out of this pass is not an orphan, and a filtered pass cannot conclude that
anything is. Another generator's file marker is not this pass's to judge, and a hand-written file
carries no marker at all — neither is ever an orphan.

The implementation is [`OrphanScan`](src/main/java/hr/hrg/hipster/sql/tooling/orphans/OrphanScan.java);
the previous view is read before this pass overwrites the manifest, and a missing or malformed
manifest is an empty previous view — a fresh checkout never fails on it.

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

`--check` compares instead of writing and exits `1` on a difference or on an orphan divergence
(stale output). `--prune-metadata` deletes the metadata documents of entities no longer discovered.
`--run-record <file>` also writes what the pass ran with — status, roots, flags, counts and the
divergences it reported — as JSON; a failed pass records too, and `--check` never compares the
record.
`--model-dump <file>` writes the portable resolved-model JSON (entities, options, properties,
ordinals, annotations) used for model-parity checks. `--help` lists every option, including the
`--no-gen-*` forms used to override a config or package default.

## Consumer comparison project

A separate consumer project lives at `D:\wrk\java\jcodebuddy_proto\hipster-sql-proto`. It uses the
JCodeBuddy module shape: `app` owns the entities and the legacy processor output, while the private
`devrig` module owns the new generator invocation (and is skipped by install/deploy). It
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
