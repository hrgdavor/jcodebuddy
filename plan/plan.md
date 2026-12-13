# Central source access for the code generators

> **Status: planned 2026-12-12; open.** The direction is the maintainer's: centralize how the code
> generators reach the file system, so that (a) sources can be cached in memory, (b) file listing can
> be answered by querying the fs-meta daemon's published state instead of walking the tree, and (c)
> one **joint facility** — listing, accessing, reading and writing files — sits under every
> generator, so the core runner that coordinates the builders can optimize across them: cached
> results, outputs handed between build steps without waiting on the disk round-trip, and
> cooperation with non-JCodeBuddy tools over fs-meta. The cache is opt-in: the disk read/write path
> stays the default and the fallback, because a cache that may be buggy must never be the only way a
> pass completes. This plan is the survey that justifies the direction and the steps that take it;
> one step has landed — P3's runner building block, as DEC-054 (done 2026-12-12) — the rest is ahead.
>
> **Scope.** The three generators and their shared infrastructure: `hipster-entity/hipster-entity-tooling`,
> `hipster-ioc/hipster-ioc-tooling`, `hipster-sql/hipster-sql-tooling`, the engine
> (`jcodebuddy/jcodebuddy-core`, `hr.hrg.jcodebuddy.engine.*`), the daemon client
> (`jcodebuddy/jcodebuddy-watch`), and the dev-time orchestrator (`devrig` — the owner of the only
> existing policy walker **and of the coordination shape this plan generalizes**; it stays private,
> its rules and its coordination get promoted, DEC-W003). The promoted coordination and the facility
> have a home decided 2026-12-12: **`jcodebuddy/jcodebuddy-generator-core`** (DEC-054 — implemented
> 2026-12-12, Trial).
> The frozen `java-watch*` group is out of scope by rule.

## The survey (2026-12-12, read-only)

Three independent surveys plus a first-hand pass over `hipster-sql` and the scripts side. Facts below
are cited to the file and line they were read at.

> **Re-verified 2026-12-13 against the landed tree (T1).** Every citation below was re-read after the
> plan's landing commits — `f3ec1a4` (the lister and the generator migrations), `b3b577e` (the
> facility), `e12eb6c` (IoMode) — and against `D:\wrk\core\fs-meta`. What still holds: §2's
> duplicated-open claims in full, re-cited at the landed tree — `EntityDiscovery.java:192` (the
> marker check's `Files.lines`) + `:173` (`SourceReader.read`; the survey's :193/:174 shifted one
> line), `CooperativePass.java:130,141,149` and `HipsterSqlGenerator.java:597` exact,
> `EntityMetadataWriter.java:263` the re-read — with the `SourceStore` migration still open
> (DEC-055); and §3's engine seams. What moved under the survey: **§1's table is the
> pre-migration state** — every generator walk site it lists now goes through `SourceLister`
> (`f3ec1a4`, P0 step 3: `EntityDiscovery.java:107`, `OrphanScan.java:195,220`,
> `EntityMetadataGenerator.java:2329`, `EntityRulesValidator.java:118`,
> `EnumConstantOrderCli.java:205`, `EnumCompactionCli.java:142`, `IocGeneration.java:172`),
> `devrig`'s `SourceFiles`/`DevRig` are gone (deleted in `f3ec1a4`; `DevRig` survives only as a
> brainstorm sample under `doc/`) and the policy rules live on in `jcodebuddy-generator-core`
> (DEC-054); the walks that remain are own-purpose and none of them is source enumeration — the
> engine's (`MetadataCache:263`, `Staleness:164`), the tools' (`ProjectIndexer:1030`,
> `LedgerMain:323,335`, the compile-side `CompiledLedger:299`, `CachingNameEnvironment:491,1105`), a
> site the table missed (`TypeOracle.java:46`, a `.class`-file scan of classpath entries), and the
> tree machinery this plan keeps (`EntityMetadataGenerator:2023,2037,2059` the `--check` tree copy,
> `UnifiedDiff:146,168` scratch copy/delete, `WatchedRegeneration.scanTree:449` the fingerprint hash
> scan). **§3's devrig bullet describes the pre-promotion split** — the coordination is published in
> `jcodebuddy-generator-core` (`GeneratorRunner`, `AutomationEngine`, `BatchProcessor`, `watch/`,
> `metadata/`; its POM depends on `jcodebuddy-core`, `jcodebuddy-watch`, `jcodebuddy-meta`, `fs-meta`
> and `gitignore`); devrig keeps only the project-specific pieces. **§4's "no query frame" is
> superseded** — fs-meta pins `QUERY` `0x17`–`QUERY_JSON` `0x1a` (protocol `0x0109`,
> `FORMAT.socket.md:159,162,584,745`) and control-plane `query.*` (`FORMAT.daemon.md:447-450`,
> § 4d); the socket `QUERY` is one-shot, never wakes a sleeping root and answers the last published
> generation (`FORMAT.socket.md:584-597`) — the P4 caveat exactly; the snapshot message is still
> "not specified yet" (`FORMAT.socket.md:654,772`). And "nothing asks the daemon for a file list" is
> superseded by `SourceLister` itself — trio + replay + event stream (`SourceLister.java:43-52`), the
> walk kept as the warned no-daemon fallback (`:53-60,:407`), the rules library-owned with `.kilo`
> added to the exclusions (`:67-79,:128-131`), and the ported `scripts/lib/file-walk` statements as
> its pinned tests (`:111-114`). That port leaves one recorded statement stale:
> `scripts/lib/file-walk/README.md:46-53` still says the Java counterpart is "deliberately not
> implemented yet" — the section needs a follow-up edit, recorded here rather than fixed in this
> read-only pass. The status line above predates the P0 and P1-step-1 landings; DEC-055 carries the
> current step status.
>
> **T2 re-verified the `EntityDiscovery.discover` row of §1's table (2026-12-13).** The row's claims
> hold against the committed pre-migration state — `63b6f2b` (2026-12-05), the last revision that
> touched the file before `f3ec1a4`: the walk filtered on the `.java` suffix and sorted by path
> string, so "`.java` suffix only / Sorted: yes" is exact. The row's `:104` citation, however,
> matches no committed revision — the walk sat at `:92` in `63b6f2b` — so the survey most plausibly
> read a working tree mid-migration (`f3ec1a4` landed the same evening, 23:48); the landed successor
> is the `SourceLister.javaFiles` call at `EntityDiscovery.java:107`, as cited above. One
> inaccuracy surfaced while re-reading, recorded here rather than fixed in this pass: `SourceLister`'s
> javadoc says `EntityDiscovery` took "every `.java` with no exclusions and no order" — the "no
> order" half is wrong about this site (every hipster-sql revision sorts by path string); the "no
> exclusions" half and the row itself stand.
>
> **T3 re-verified the `OrphanScan` row of §1's table (2026-12-13).** The row's description — "two
> more walks (metadata dir, `java-out`)" — holds in the landed tree: `scanMetadataDirectory` (called
> for both the `.ledger.json` and `.metadata.json` outputs, `OrphanScan.java:172,174`) lists via
> `SourceLister.files(directory, "*" + suffix)` at `:195`, and `scanArtifacts` lists the generated
> tree via `SourceLister.javaFiles(javaOut)` at `:220` — the metadata-dir and java-out shapes,
> exactly as the note above cites. The row's `:193,221` citation, however, matches no committed
> revision: the file was **born in `f3ec1a4`** — its whole history is that one commit — already
> carrying the lister calls, so the survey must have read an uncommitted working-tree draft in which
> the raw walks sat at those lines; in the committed file `:193` is the comment line above the first
> call and `:221` the loop line after the second. The "Sorted: —" column claimed nothing, and every
> lister face sorts by path string anyway.
>
> **T4 re-verified the `EntityMetadataGenerator.generateInternal` row of §1's table (2026-12-13).**
> The row holds exactly against the committed pre-migration tree (`f3ec1a4^`): the walk sits at
> `:2325` — `Files.walk(sourceRoot)` filtered on the `.java` suffix alone, no exclusions and no
> `.sorted` before the `forEach`, inside `generateInternal` (which begins at `:2230`) — so the
> citation, "`.java` suffix only, no exclusion" and "Sorted: no" are all exact. Unlike the two
> hipster-sql rows, the survey's hipster-entity citation held against git. The landed successor is
> `SourceLister.javaFiles(sourceRoot)` at `EntityMetadataGenerator.java:2329`, as the note above
> cites; the in-code comment there restates that the old walk was unordered, and `SourceLister`'s
> javadoc clause about this site ("walked unsorted, so a report's lines could reorder between runs")
> is correct — unlike the `EntityDiscovery` clause T2 flagged.

### 1. Filesystem walking is scattered, and the walkers disagree

Every generator owns its own `Files.walk`, and no two agree on what "the sources of this module"
means:

| Site                                                                           | Filter / exclusions                                                                 | Sorted |
| ------------------------------------------------------------------------------ | ----------------------------------------------------------------------------------- | ------ |
| `EntityDiscovery.discover` (hipster-sql, `read/EntityDiscovery.java:104`)      | `.java` suffix only                                                                 | yes    |
| `OrphanScan` (hipster-sql, `orphans/OrphanScan.java:193,221`)                  | two more walks (metadata dir, `java-out`)                                           | —      |
| `EntityMetadataGenerator.generateInternal` (hipster-entity, `:2325`)           | `.java` suffix only, no exclusion                                                   | no     |
| `EntityRulesValidator.validate` (hipster-entity, `validation/:113`)            | `.java` + a generated-or-build-output predicate                                     | —      |
| `EnumConstantOrderCli` (hipster-entity, `validation/:199`)                     | **hand-kept skip list** (`.kilo/worktrees/`, `/target/`, `.jcodebuddy/`)            | —      |
| `EnumCompactionCli`, `UnifiedDiff` (hipster-entity, `validation/:138,146,168`) | more walks                                                                          | —      |
| `IocGeneration.javaFiles` (hipster-ioc, `:279`)                                | `.java` + `.jcodebuddy` exclusion                                                   | yes    |
| `SourceFiles.findJavaFiles` (devrig, `automation/SourceFiles.java:59`)         | `target`/`.jcodebuddy`/`.git` exclusions + **git wildmatch** via `hr.hrg:gitignore` | yes    |
| `MetadataCache` / `Staleness` (engine, `index/:263,164`)                       | their own walks for their own purposes                                              | —      |
| `ProjectIndexer` (jcodebuddy-compile-plan, `:1030`)                            | tool walk                                                                           | —      |

The only walker that knows the repository's rules (exclusions, wildmatch, deterministic order) is
`devrig`'s `SourceFiles` — and `devrig` is strictly private: no other module may depend on it
(AGENTS.md § 1.1, DEC-W003). That is exactly why the rules were re-invented at every other site.
DEC-051 makes wildmatch the only dialect, and the Bun side already has its centralized answer —
`scripts/lib/file-walk` (gitignore semantics, ignored directories not entered); its README records
the Java counterpart as **deliberately not built yet**: "write it when something actually needs it,
and against these tests as the shared statement of the rule" (DEC-044). This plan is that something.

### 2. The same file is read and parsed two to five times per pass

`SourceReader` is declared "the one place the generator reads an existing source file" — and it
deliberately caches **nothing**: the per-thread OpenRewrite parser is `reset()` after every parse
(`SourceReader.java:389`), because the parser caches parsed sources and refuses a second set
declaring the same FQNs. Consequences per generator:

- **hipster-sql** — one pass opens each source file twice (`EntityDiscovery.read`:
  `Files.lines` first line for the F3 marker check at `:193`, then `SourceReader.read(file)` at
  `:174`); `EntityMetadataWriter` reads the text again for javac positions (cached per `render()`
  since F4, but still a second open); `CooperativePass` reads the previous file text and parses it
  **and** the canonical text (`coop/CooperativePass.java:130,141,149`); `writeOrCompare` reads the
  on-disk file a third time (`HipsterSqlGenerator.java:597`).
- **hipster-entity** — the walk keeps text in `ParsedUnit`/`reusedSourceByPath` for the pass
  (`:1824,:2306`), but everything outside that map re-reads: `CooperativeCodegen.reconcileMembers`
  (previous + canonical parse per emitted file, `:300-330`), `MetadataLocations.readCandidate`
  (artifact read-back parse, `:358`), `ViewInterfaceGenerator` (view file re-parse, `:131-136`),
  `EntityRulesValidator` (**a second full-tree walk + parse of the same invocation**, `:113-131`),
  `--check` (tree copy + `readJavaTree` twice, `:2022-2043`).
- **hipster-ioc** — **no cache at all**: `IocGeneration.index` (`:168-188`) re-reads and re-parses
  the whole tree every run even though the engine's `MetadataCache.consume` exists for exactly this
  ("consume one source file into index: cached entry when current, else parse and store");
  `SourceSlice.read` re-reads **and re-hashes** the same file per relation (`engine/index/SourceSlice.java:63-99`);
  `writeIfChanged` (`:294`) re-reads each impl file after reconciliation already read it.

The only in-memory caches in the engine are `JavaSyntaxCheck.CACHE` (keyed by the **full source
text**, capped at 128, invalidated by wholesale `clear()`, and `synchronized` — javac is the serial
part, ~24% of a parse) and hipster-entity's pass-local `reusedSourceByPath`. Neither is a source
store.

### 3. What already exists to build on

The engine is not empty ground — there are seams, and the plan reuses them instead of inventing:

- **`SourceReader`** — the declared single read entry point (`engine/source/SourceReader.java`):
  `read(Path)`, `readText(String)`, `readSourceText(String)`, with the two-channel verdict
  (`readable()` + `problemsIn`). A store wraps it without displacing any call site.
- **The DEC-041 fact layer** — `FileMetadata` (per-file facts + checksum + ranges; "no source text
  is stored"), `MetadataCache` (the tiered stat→WyHash→re-parse reuse gate, per-file JSON under
  `.jcodebuddy/cache/`, self-healing, with counters that prove a warm rebuild parsed nothing),
  `Staleness` (verdict-only gate: `UNKNOWN/UNCHANGED/TOUCHED/STALE`). This is the durable
  cross-pass layer — it stores facts, never text or trees, and the in-memory store composes with it
  rather than replacing it.
- **`ClassIndex` / `classes.json`** — the per-type model: one row per FQN (path, kind, modifiers,
  line, size, **WyHash checksum**), sidecars `imports.json`/`mtimes.json`, extended tables
  (`type-refs`, `type-uses`, `artifacts`, `packages`, `modules`). Written in production by
  `EntityMetadataGenerator` (`:2259-2262`), `IocGeneration` (`:170`) and devrig's
  `MetadataAnalysis` (`:45`); read by `IndexTypeResolver`, `MetadataQuery`, hipster-ioc's
  `ContextReader`, `IndexMetadataProvider`, and the JS/Java report readers (markdown-view,
  entity-html, webview). Note the asymmetry: **hipster-sql does not use `ClassIndex` at all** — its
  discovery is its own walk — while hipster-ioc's generator "parses nothing" and reads the index.
- **`Freshness`** (`engine/fresh/`) — a ready-made change-notification vocabulary (`ChangeKind`,
  affected rows, dependents-by-relation, `SAFE/STALE/UNKNOWN`, `FreshnessListener`) with **zero
  production callers**; `EngineHasNoWatcherTest` guards "the engine takes no watcher — the host
  observes a file and reports it". A central store should emit through this vocabulary, not invent
  a second one.
- **The generator-facing SPI** — `ProjectGenerator`/`ProjectContext`/`TypeResolver`/`TypeDefinition`
  ("metadata in, code out"); `IndexTypeResolver` demonstrates the target behaviour: "It reads the
  model and nothing else. No file is opened, no source is parsed and no classpath is consulted
  here." A source store lets the *pass* side feed those seams incrementally instead of each
  generator re-deriving them. (And note the existing cross-module seam worth promoting in the same
  breath: hipster-ioc already imports `CooperativeCodegen`/`DivergenceReporter` from the **entity**
  package — the shared writer helpers live in the wrong module today.)
- **The coordination shape already exists — in devrig, private.** `DevRig` is a facade over
  `AutomationEngine` (a registry of named `Transformation`s — text in, text out — with reading and
  writing deliberately separate: `apply` never writes, `applyInPlace` writes only when the text
  changed) and `BatchProcessor` (the one place concurrency lives); `applyAllSequential` already
  chains transformations over one file **in memory** — "the file is read once … and only the last
  output is a candidate for writing." Around it: `SourceFiles` (the policy walker), a `runner/`
  package (`MetadataAnalysisRunner`, `InMemoryMetadataCacheProvider` — a hash-and-path-keyed
  `MetadataProvider`), and per-generator coordination (`watch/WatchedRegeneration`,
  `ioc/IocRegeneration`, `entity/EntityRegenerationWatcher`). This is the shape the maintainer's
  "core runner that coordinates the builders" generalizes — and DEC-W003's promotion rule (the
  generator SPI moved out of devrig the same way) is the mechanism: the coordination becomes a
  building block, and each project's devrig composes it with its own generators.
- **The provider seam and the cache decisions.** `MetadataProvider` (jcodebuddy-meta) is the
  existing metadata SPI: `get(hash)`, `hasChanged(relPath, checksum)`, `listEntries()`,
  `listClasses()`, and `parse(relPath, bytes)` — the last a **pure function that must not touch any
  cache** (DEC-W008), because the no-cache path is the manual-mode and dependency-free-tooling
  fallback ("it works in a fresh checkout with no prior scan"). `IndexMetadataProvider` answers
  from `classes.json`; `InMemoryMetadataCacheProvider` is the in-memory shape. DEC-W006 (per-hash
  invalidation), DEC-W007 (the metadata model) and DEC-W009 (correlation data) frame the cache
  architecture, and DEC-W008's unbuilt phases — cache write-back (P1) and `get` falling back to
  `parse` (P1/P2) — are exactly the layers a joint facility would land. The facility's cache must
  layer on these decisions, not replace them: the disk/no-cache path stays the contract.
- **`jcodebuddy-watch`** — the daemon client: `FsMetaClient` (transport adapter),
  `FsMetaDaemonDiscovery` (`discoverAncestor` — deepest serving root, socket only from
  `roots.json`), `FsMetaDaemonWatch` (subscription policy; replay refusals become one overflow
  batch, never a silently skipped generation), `PathFilter` (wildmatch via `hr.hrg:gitignore`).
- **`EntityBuildState`** (Design B) — the incremental baseline as a daemon-generation marker
  (`<module>/.jcodebuddy/cache/entity-build/run.json`), with server-side subfolder filtering. This
  is the pattern the fs-meta-backed listing follows: daemon for changes, published state for
  content identity.
- **One content identity** — `ContentHash`/`Wyhash64` (AGENTS.md § 0.1), which is also the hash
  the fs-meta trio stores, so a trio-sourced listing plugs into the existing reuse checks without
  a second identity.

### 4. What the fs-meta daemon can and cannot answer (verified against `D:\wrk\core\fs-meta`)

- **The per-root socket is a change stream only.** `FORMAT.socket.md` pins messages 0x01–0x16:
  `SUBSCRIBE` (with server-side wildmatch include/exclude filters), replay from a generation,
  batches, git events, state, stage/app-batch frames, ping. There is **no snapshot, list, match or
  query frame** — HELLO capability bit 0 (snapshot) is clear and the doc says the snapshot message
  "is not specified yet". The control plane (`roots.json` + `daemon.sock`) is root management only.
- **The on-disk trio is readable by clients and sanctioned**: `files.meta` (64-byte entries: mtime,
  nameHash, **WyHash `contentHash`**, size), `files.txt` (sorted names), `files.json`. From
  `FORMAT.socket.md`: "a client that wants the whole state for the first time reads
  `files.meta` / `files.txt` / `files.json` directly, or asks for a snapshot message that is not
  specified yet." Java reads it with `FsMetaPair.loadIfPresent(<root>/.fs-meta)`; the Bun client
  automates the composition as `namesForRoot` (trio baseline + replay; **names only, no hashes**,
  Bun/Node-only — the Java port has no equivalent helper).
- **CLI queries exist off-socket**: `fsmeta match/find/changed/reconcile` against the on-disk trio
  (wildmatch, `--since`, `--json`) — usable as a subprocess, not a socket API.
- **Caveats**: an `auto`-mode root that is asleep can have a stale trio until a subscriber wakes it
  — the correct client order is **read trio → note its generation → subscribe from that generation**
  (the wake scan arrives as the next batch); and retention bounds naive full replay
  (`batch-too-old`), so the trio bootstrap is not optional for a complete answer.
- **No content query, by design** — the daemon never carries file contents. That is fine: a
  decision that depends on bytes reads the bytes (DEC-041's ladder); fs-meta's role here is names +
  hashes + change deltas.
- **Today JCodeBuddy uses the daemon exclusively as (a) a live change stream and (b) an on-disk
  fingerprint store** (`WatchedRegeneration` seeds in-memory fingerprints from
  `FsMetaPair.loadIfPresent`; `EntityBuildState` replays change sets). Nothing asks it for a file
  list or hashes — the generators walk. That is the gap this plan closes.

## Where this is going: the composition model

The direction is not "three tools that share a cache". It is the composition model devrig already
exhibits, generalized:

- **Each project builds its own devrig** from JCodeBuddy building blocks — a project-specific set
  of generators, configured from code and configs. devrig stays strictly private per project
  (AGENTS.md § 1.1); what is shared and promoted is the **building blocks** (DEC-W003's rule, with
  the generator SPI as the precedent).
- **Generators are building blocks, not a bunch of standalone tools.** Most run in a single runtime
  — the project's devrig — coordinated by a **core runner** (the promoted evolution of devrig's
  `DevRig`/`AutomationEngine`/`BatchProcessor`/`WatchedRegeneration` coordination). The runner owns
  and optimizes the joint file facility: caching (opt-in), batching, ordering, and the handoff of
  outputs between build steps.
- **The joint facility** is one seam under every generator: **listing, accessing, reading and
  writing files**. All file access a generator performs goes through it, so the runner sees every
  file a pass touches and can serve it from memory, batch it, or hand it to the next step.
- **fs-meta is the cooperation bus between tools.** Batches and stages are fs-meta's general
  machinery about files in a batch and the outputs produced; the runtime publishes what it produces
  through them, and **non-JCodeBuddy tools cooperate over the same bus** — a file-sync tool that
  copies compiled classes, a JS-based documentation tool that regenerates artifacts, a webview that
  reads metadata the generators wrote. The carriers exist today: the change stream (`webviewd`'s
  SSE is daemon-only), app-batch publication (`IncrementalBuildService` publishes compiled classes
  with WyHash identity), stages (`.fs-meta/build.json`), and the trio's published state. The
  facility is the in-runtime seam; fs-meta is the between-tools seam; they compose, and the
  facility never needs to know which external tools are listening.

## The target shape

One joint facility in `jcodebuddy-generator-core` (DEC-054) — owned and configured by the runner — two listing implementations:

```
  project devrig runner      composes the project's generators; owns + configures the facility
    joint file facility (jcodebuddy-generator-core building block)
      Mode: DISK (default) | CACHED (opt-in)     the coordinated file-access option
      list() / access() / read() / write()       one seam, every generator
        ├ text/bytes/LST cache                   runtime-scoped, keyed path + content hash
        ├ output handoff                         written bytes recorded; publication when enabled
        └ listSources()                          enumeration policy in one place
             ├ FileSourceLister                  centralized Files.walk (gitignore/wildmatch, DEC-051)
             └ FsMetaSourceLister                trio + replay from the serving daemon (P2)
    durable layers: ClassIndex + sidecars (engine.index); MetadataCache / FileMetadata (DEC-041)
    fs-meta cooperation bus: batches/stages/trio — external tools (sync, docs, webview)
```

- **`SourceStore`** (`jcodebuddy-generator-core`, DEC-054): the joint facility — the runner's view of
  the tree for one runtime session. `listSources()` applies one enumeration policy (the promoted
  `devrig/SourceFiles` rules:
  `target`/`.jcodebuddy`/`.git` exclusions, git wildmatch patterns, deterministic order) and is
  answered by the filesystem today, by the daemon's published state when one serves the root.
  `text(path)` / `read(path)` are cached for the session, keyed by path with the content hash as the
  validity token — the DEC-041 ladder (stat → hash → re-parse) decides reuse, `MetadataCache`
  supplies durable facts, `SourceReader` does the parsing it is already the only place for.
  Invalidation is hash-based within the session and generation-based across runs (the
  `EntityBuildState` marker pattern); change notification, when a host wants it, goes through the
  existing `Freshness` vocabulary — the store emits, it does not watch (`EngineHasNoWatcherTest`
  stays green).
- **The coordinated option lives on the facility**: `IoMode.DISK` (the default —
  every read and write goes to disk exactly as today, bit-identical) and `IoMode.CACHED`
  (opt-in — reads are served from the session snapshot, and written output is recorded so the rest
  of the runtime — cooperative reconciliation, location collection, the write-compare, the next
  builder — consumes the producer's bytes instead of re-reading the file). The mode is the
  engine-visible `IoMode` (`hr.hrg.jcodebuddy.engine.codegen`) — the engine's pass types carry it and
  the engine cannot depend on the facility's module, so `SourceStore` adopts the enum rather than
  declaring a second. The runner configures the mode from code and configs (devrig's model); the
  engine's pass types (`ProjectContext`/`CodeContext`) carry it, and each generator keeps one CLI flag
  and one request field for its standalone use (the agent tools, `scripts/gen.js`), so the engine
  never guesses.
- **Cached output is the runner's handoff**: in `CACHED` mode a written artifact's bytes
  (path, content, WyHash) are recorded in the facility at write time. Consumers in the same runtime
  take them from there; when the runner enables publication, they also flow out over fs-meta —
  app-batch (`APP_BATCH_*` with `StageFile.Identity`, the shape `IncrementalBuildService` already
  publishes for compiled classes) is the current carrier; batches and stages are the general
  machinery about files and outputs, and the facility does not bind to one frame. A later build
  step or a **non-JCodeBuddy tool** — a file-sync tool copying compiled classes, a JS documentation
  tool, a webview reading metadata — then reads the producer's exact bytes without waiting for, or
  racing, the disk write: that is the reliability and speed claim. The disk write still happens —
  generated output stays committed, IDE-navigable source (AGENTS.md § 1, DEC-026) and the durable
  record; the handoff is a layer over it, never a replacement.
- **The cache never fails a pass**: in `CACHED` mode, any anomaly — a hash that no longer matches,
  a missing or corrupt entry, a publication refusal — falls that operation back to the disk path
  and reports the fallback (the divergence/diagnostics line), the rule DEC-041 D7 already states
  for the fact cache: "a cache is an optimization and a broken one must not fail a pass." With
  the flag off, none of this code runs.
- **Runtime-scoped, runner-owned**: the in-memory layer lives for the runner's session — most
  builders run in one runtime, and the session is where cross-builder reuse happens. The runner owns
  its lifetime and invalidation; the durable cross-run layer stays `MetadataCache` (facts, on disk)
  and `ClassIndex` (types). A machine-wide cross-process cache is explicitly **not** the goal:
  `SourceReader` resets the parser by necessity, `JavaSyntaxCheck`'s wholesale-clear javadoc already
  records why holding a whole tree's parsed sources alive is the wrong trade, and DEC-W008's pure
  `parse` — the no-cache path that works in a fresh checkout with no prior scan — stays the contract
  the cache layers over.
- **The walk is the fallback, not the rule**: a generator must work on a bare checkout with no
  daemon (the CLI's contract), so `FileSourceLister` stays and the daemon-backed lister is an
  optimization that degrades to it — the same posture as `EntityBuildState` ("no daemon ⇒ `FULL`
  with a reason, never a claimed no-op").

Rules honored throughout: WyHash only (§ 0.1); wildmatch only (DEC-051); no production `WatchService`
and no production trio writer (`WatcherBoundaryTest` stays green — the store **reads** the trio,
never publishes); the facility and the runner are building blocks in published modules
**`jcodebuddy-generator-core`** (DEC-054), over `jcodebuddy-core` and `jcodebuddy-watch` — each
project's devrig composes and configures them, and none of it requires a `devrig` dependency
(AGENTS.md § 1.1, DEC-W003's promotion rule); generators stay testable without a filesystem (the `ProjectGenerator`
SPI shape); DEC-W008's pure `parse` contract stays intact — the cache is a layer over the no-cache
path, never in front of it; "a decision that depends on bytes reads the bytes" (DEC-041) — the
daemon supplies names and hashes, never replaces the read.

## Steps

### P0 — One enumerator, promoted out of devrig

1. Add the central lister to `jcodebuddy-generator-core` (DEC-054 — the coordination home; the
   engine keeps its pure read path):
   `SourceLister.javaFiles(root, patterns)` — the `devrig/SourceFiles` rules (exclusions, wildmatch
   via the published `hr.hrg:gitignore` artifact — no second matcher, deterministic order), general
   enough for a source root, a metadata directory and a generated-output directory (the three shapes
   `OrphanScan` walks).
2. Port `scripts/lib/file-walk`'s test statements to Java as the shared statement of the rule
   (DEC-044's README names them as exactly that), so the gitignore semantics are pinned once.
3. Migrate the scattered sites, one module at a time, starting with the cheapest: hipster-sql
   (`EntityDiscovery`, `OrphanScan`), then hipster-ioc (`IocGeneration.javaFiles`), then
   hipster-entity (`EntityMetadataGenerator`, the validation CLIs' hand-kept skip lists —
   `EnumConstantOrderCli:204` is the worst offender). `devrig/SourceFiles` delegates to the
   promoted lister or is deleted when the last devrig caller moves.
4. **Done means:** every production `Files.walk` in the generators goes through the one lister;
   the exclusion/ordering rules live in one place; a test proves two walkers that used to disagree
   now agree on the same tree; `WatcherBoundaryTest` and the module gates stay green.

### P1 — The joint facility (listing, reading, writing — one seam) and the coordinated option

1. Add the facility to `jcodebuddy-generator-core` (DEC-054): `SourceStore` with the four faces — `listSources()`,
   `access(path)` (resolve/policy), `read(path)` (path-keyed text + lazily-parsed `SourceReader.Read`
   + `FileMetadata` facts, the DEC-041 ladder as the reuse decision, `MetadataCache` as the durable
   backing) and `write(path, text)` — carrying the coordinated option (`IoMode.DISK` default,
   `IoMode.CACHED` opt-in) and the write-side recording: in `CACHED` mode a written artifact's bytes
   enter the facility at write time. The write face composes with the existing single write paths
   (`SourceSplicer`/`EntryPoint` for splices, whole-file writes for emitters) so every output the
   runner coordinates is recorded once, with its WyHash. `SourceReader`'s parse stays pure (DEC-W008):
   the cache is a layer over it. One facility instance per runtime session (per pass for standalone
   CLI runs), threaded through the components.
2. Plumb the option: the runner building block configures the mode from code and configs (devrig's
   model); the engine's pass types (`ProjectContext` and friends) carry it; each generator exposes
   it as one CLI flag and one request field (naming is an open decision) for its standalone use, so
   the agent tools can set it too. Default off everywhere: with the flag off the facility is inert
   and every read/write is the disk path, bit-identical to today.
3. Migrate **hipster-sql first** (smallest, and its reads are the most clearly duplicated):
   `EntityDiscovery` stops double-opening (the F3 marker check reads the store's text, not a
   second `Files.lines`); `CooperativePass` and `writeOrCompare` consult the store for the previous
   text instead of `Files.readString`; `EntityMetadataWriter` takes text from the store instead of
   its own read; in `CACHED` mode `writeOrCompare` and `CooperativePass` consume the written bytes
   from the store instead of re-reading the file.
4. Migrate **hipster-ioc second** (the cheapest win per agent-1's survey): `IocGeneration.index`
   adopts `MetadataCache.consume` — cached entry when current, else parse and store — and
   `SourceSlice.read` takes text/hash from the store instead of re-reading and re-hashing per
   relation.
5. Migrate **hipster-entity third** (largest): the pass snapshot replaces `reusedSourceByPath` +
   `ParsedUnit` as the single in-memory view; `CooperativeCodegen.reconcileMembers`,
   `MetadataLocations.readCandidate` and `ViewInterfaceGenerator` consult it; `EntityRulesValidator`
   stops re-parsing the tree the generation pass is about to parse (shared snapshot — ordering
   question below); `--check`'s tree copy stays (it compares two trees by construction).
6. **Done means:** a measured pass — the `[parse-reuse]` line and the JMH benchmarks
   (`ReadPathJmhBenchmark`) — shows fewer reads/parses per file per pass with byte-identical
   output; every generator's existing tests pass unchanged (the facility is an optimization, never a
   semantic change); no test depends on a file being read twice; a test shows the facility serving
   both faces — a generator's written output recorded, and a later read in the same session served
   from it without a disk open. Plus the option's own evidence: with the flag off, a test pins the
   facility as inert (disk behavior unchanged); with the flag on, output is byte-identical; and a
   forced cache anomaly (a corrupted entry, a hash mismatch) falls back to the disk path, completes
   the pass, and reports the fallback.

### P2 — Listing from the daemon instead of walking

1. Add the composition helper to **`jcodebuddy-generator-core`** (DEC-054), composing
   **`jcodebuddy-watch`**'s client (the published-library rule, DEC-W003):
   `FsMetaSourceSnapshot.currentNamesWithHashes(sourceRoot, include, exclude)` —
   `discoverAncestor` → `FsMetaPair.loadIfPresent(<servingRoot>/.fs-meta)` → `PathFilter` →
   subscribe from the trio's generation → apply batches until settled → the settled map
   (name → entry with `contentHash`). Returns `null` (never a partial list) when there is no
   daemon, no valid trio, or a replay refusal — the caller falls back to `FileSourceLister` and
   says why, exactly like `EntityBuildState.decide`.
2. Wire it into `SourceStore.listSources()`: when a daemon serves the root, the listing is the
   daemon's published state filtered to the module's source root (the same subfolder-filter pattern
   `FsMetaDaemonState.includePatterns` uses); the walk remains the documented no-daemon fallback.
3. Keep `EntityBuildState`'s generation-marker decision as it is — the snapshot is for
   **enumeration**, the marker is for **incremental verdicts**; they compose, neither replaces the
   other.
4. **Done means:** with a daemon serving the project root, a generation pass lists sources without
   walking (a test proves it — e.g. a tree made unreadable-by-walk but valid in the trio, or a
   counter on the lister); without a daemon, the same pass walks and produces the same model;
   `WatcherBoundaryTest` stays green (read-only trio use).

### P3 — The runner and the cooperation bus

The production side lands with P1 — the facility records what a build step wrote, with its WyHash.
This step promotes the coordination and connects the facility to fs-meta's general batches/stages
machinery, so the runtime cooperates with tools outside JCodeBuddy. The external consumers' side is
theirs, not the facility's: it lands when a staged build or an external tool needs it.

1. **The runner building block — `jcodebuddy-generator-core` (DEC-054 — done 2026-12-12)**: create the
   module and promote the coordination shape into it — `GeneratorRunner`/`AutomationEngine`'s registry +
   deterministic execution, `BatchProcessor`'s concurrency, the policy walker (`SourceFiles`), facts
   (`SourceFacts`), the watch coordination (`WatchedRegeneration`/`StalenessWatch`) — per DEC-054's
   dependency-checked list; what stays in devrig is project-specific (§ 1.1: `IocRegeneration`,
   `EntityRegenerationWatcher`, the CLIs, `MetadataAnalysisRunner`). DEC-W003's precedent: the generator SPI moved out of
   devrig the same way, and moved again when the engine arrived. Each project's devrig composes its
   own generator set from the building blocks, configures the facility from code and configs, and
   hands it to every builder it coordinates. The runner is where the optimization lives: caching
   policy, batching, ordering, publication. The record's open sub-decisions settled at implementation:
   the serving half stayed as proposed (`MetadataAnalysisRunner` stays in devrig;
   `MetadataAnalysis`/`InMemoryMetadataCacheProvider` moved to `hr.hrg.jcodebuddy.generator.metadata`),
   the facade was promoted as `GeneratorRunner` (the name `DevRig` belongs to the private module), and
   the package was renamed with the module (`hr.hrg.jcodebuddy.generator`, `.watch`, `.metadata`).
2. **Publication**: when the runner enables it, a build step's written artifacts are offered over
   fs-meta — app-batch with `StageFile.Identity(hash, size, mtimeNs)` is the current carrier
   (`IncrementalBuildService`'s precedent for compiled classes); stages (`.fs-meta/build.json`
   stage folders) for staged builds. Batches and stages are the general machinery about files in a
   batch and the outputs produced; the facility does not bind to one frame. No daemon ⇒ the
   in-process handoff only; the disk write is unaffected either way.
3. **Consumption**: a builder in the same runtime takes bytes from the facility — builder B reads
   builder A's output without a disk round-trip. External tools consume over fs-meta (the change
   stream, batches) — the file-sync tool that copies compiled classes, the JS documentation tool that
   regenerates artifacts, the webview that reads generated metadata. Any consumer that takes handoff
   bytes **verifies the identity before trusting it** — a hash that does not match falls back to the
   disk read and reports it, the same rule as every other cache read here. The consumer never waits
   on, or races, the producer's disk write: that is the point.
4. **Done means:** a two-builder run in one runtime where builder B consumes builder A's output from
   the facility without reading it from disk; a publication test against `fsmeta daemon` (the repo's
   existing pattern); the identity check proven (a tampered file falls back and is reported); and
   with the option off the run is exactly today's disk behavior.

### P4 — (Conditional, fs-meta side) A snapshot/query frame

Only if P2's trio-lag profile proves insufficient (an `auto`-mode root asleep between passes can
have a trio that lags until a subscriber wakes it). The protocol already reserves the slot — HELLO
capability bit 0, "the snapshot message is not specified yet" (`FORMAT.socket.md`). The addition
would be a request frame carrying wildmatch include/exclude patterns, answered with the matching
`(name, 64-byte entry)` pairs from the root's current state, between batches — a fs-meta-side
protocol change (minor bump, clients updated together, per the fs-meta repo's own rules). Per
AGENTS.md § 2, a need that lands in fs-meta is **moved to fs-meta and recorded**, not worked
around in JCodeBuddy. This step is a decision point, not a commitment: P2 may well be enough.

## Open decisions

> **Settled by the maintainer, 2026-12-12**, before P1 implementation began. The proposals below are
> kept as the reasoning behind each call. Decisions #4 (hipster-sql and `ClassIndex`), #5 (promotion of
> the shared writer helpers — F6's question) and #6 (the stray root copy) stay open.
>
> - **Mode / reading-path default:** DISK with CACHED opt-in — inert by default, bit-identical to today
>   until a generator opts in (the target shape's `Mode: DISK (default) | CACHED (opt-in)`).
> - **#2 Facility lifetime:** session-scoped for the devrig runtime, per-pass for standalone CLI runs; the
>   hash-keyed cache keeps a session-scoped instance correct under the watcher's regeneration.
> - **#3 `EntityRulesValidator` sharing:** context-scoped — the generation pass shares its snapshot (no
>   re-parse), the `--validate` modes stay independent and validate the tree as found. This settles the
>   ordering question: the two contexts never share a snapshot lifecycle.
> - **#7 The option's name:** `--cache-io` (one CLI flag + matching request field).
> - **#8 Publication posture:** opt-in — publication rides the mode flag (only in `CACHED`), and per the
>   proposal happens only when a daemon serves the root; no daemon ⇒ in-process handoff only.
> - **#10 Write-face composition:** through the existing single write paths — `SourceSplicer`/`EntryPoint`
>   for splices, whole-file writes for emitters — so every coordinated output is recorded once with its WyHash.
> - **#11 DEC record:** a new DEC realizing DEC-W008's P1/P2, cross-referencing W008/W006/W009.
> - **#1 Package placement:** follows DEC-054 — `jcodebuddy-generator-core`, package
>   `hr.hrg.jcodebuddy.generator` — superseding the `engine.source` proposal.

1. **Package placement** — `engine.source` (reading) vs a new `engine.store`. Proposal:
   `engine.source` for the store and lister (they are read-path concerns); facts stay in
   `engine.index`.
2. **Facility lifetime** — per runtime session (the runner owns it; cross-builder reuse) vs per
   `render()` pass (the pure half of the generators) vs per CLI invocation (validation + generation
   together). Proposal: session-scoped for the devrig runtime; per-pass for standalone CLI runs (one
   facility threaded through the sub-passes).
3. **`EntityRulesValidator` sharing** — it runs *before* generation in the same invocation
   (`generate` → `runValidation` at `EntityMetadataGenerator:1649`); sharing the snapshot means
   the validator's parse is the generation's first parse. Needs a decision on ordering vs the
   `--validate=off|report|strict` modes.
4. **hipster-sql and `ClassIndex`** — hipster-sql's discovery is its own walk while hipster-ioc
   reads the index ("the generator it serves parses nothing"). Whether hipster-sql should adopt
   `ClassIndex` rows as a discovery shortcut is a separate question this plan does not decide —
   the store serves both shapes.
5. **Promotion of the shared writer helpers** — `CooperativeCodegen`/`DivergenceReporter` live in
   the entity package but are used by hipster-ioc (and hipster-sql has its own
   `CooperativePass` — the F6 decision). Where they land is F6's question; the source store should
   be placed so F6's answer does not have to move it twice.
6. **The stray copy at the repository root** — `hr/hrg/fsmeta/FsMetaDaemonClient.java` (663 lines,
   a copy of the fs-meta artifact's client) sits at the repo root, outside any module's source
   root, compiled by nothing. AGENTS.md § 2's consumption rule is "consume the artifacts or the
   checkout — never a copy". Flagged, not deleted; the owner decides.
7. **The option's name** — proposal `--cache-io` for the CLI flag (the repo's flag vocabulary is
   descriptive and short: `--incremental`, `--force`, `--prune-metadata`); the name should say
   "cached file access", not "source cache" — the option covers outputs too. In the runner it is a
   configuration knob from code and configs, not a flag.
8. **Publication posture in `CACHED` mode** — proposal: the app-batch publication happens only
   when a daemon serves the root (the same posture as P2's listing and `EntityBuildState`); no
   daemon ⇒ in-process handoff only. Publishing unconditionally would make the generator's
   behavior depend on a host service the CLI does not require.
9. **Where the runner lives** — **decided 2026-12-12: a new published module
   `jcodebuddy/jcodebuddy-generator-core`** (DEC-054 — implemented 2026-12-12, Trial; the
   maintainer's choice from this decision). The remaining sub-decisions were named in the record and
   settled at implementation: the serving half, the facade's name (`GeneratorRunner`), the package
   (`hr.hrg.jcodebuddy.generator`).
10. **How the write face composes** — route writes through the existing single write paths
    (`SourceSplicer`/`EntryPoint` for splices; whole-file writes for emitters) or alongside them; the
    requirement is that every output the runner coordinates is recorded once, with its WyHash.
11. **Relationship to the DEC-W008/W006/W009 series** — the facility's write side is exactly
    DEC-W008's unbuilt P1 (cache write-back), and DISK mode is its no-cache contract. Proposal: land
    the facility as that decision's P1/P2 implementation rather than a parallel mechanism, and record
    it in the DEC series.

## Verification

- Each step lands with its own tests and the module gates; the full suite (`bun scripts/mvn-jdk25.js`)
  is on request only and is recorded as not run when it was not.
- P1's evidence is measured, not asserted: the `[parse-reuse]` counters and the read-path JMH
  benchmark before/after, with byte-identical generator output.
- P2's evidence is a live-daemon test (the repo already has the pattern: `FsMetaClientDaemonTest`,
  `EntityBuildStateDaemonTest`, `WatchedRegenerationDaemonTest` run against `fsmeta daemon`) plus
  the no-daemon fallback test.
- P1/P3's fallback evidence is a forced-anomaly test: a corrupted cache entry or a mismatched
  identity must fall back to the disk path, complete the pass, and report the fallback — and a run
  with the option off must be bit-identical to today (the facility inert). P3's evidence is a
  two-builder single-runtime run (builder B consumes builder A's output from the facility without a
  disk read) plus a publication test against `fsmeta daemon` with the identity check proven.
- The boundary tests that must stay green throughout: `WatcherBoundaryTest` (no production writer,
  no `WatchService`), `EngineHasNoWatcherTest` (the engine takes no watcher), `DependencyBoundaryTest`.
