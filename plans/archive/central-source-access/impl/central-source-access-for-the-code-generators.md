# Progress — central-source-access-for-the-code-generators
schema: 1
updated: 2026-12-13T20:37:51.381Z   revision: 190   sha256: 1afd863b50a688cae754b5468b7c1f2841893be00077d8b3a7bc9a6a38496dcb

## Tasks
- [x] T1 Three independent surveys plus a first-hand pass over `hipster-sql` and the scripts side. Facts below are cited to the… — done 2026-12-13 verified
  detail: Three independent surveys plus a first-hand pass over `hipster-sql` and the scripts side. Facts below are cited to the file and line they were read at.
- [x] T2 `EntityDiscovery.discover` (hipster-sql, `read/EntityDiscovery.java:104`) — done 2026-12-13 verified
  detail: `.java` suffix only — yes
- [x] T3 `OrphanScan` (hipster-sql, `orphans/OrphanScan.java:193,221`) — done 2026-12-13 verified
  detail: two more walks (metadata dir, `java-out`) — —
- [x] T4 `EntityMetadataGenerator.generateInternal` (hipster-entity, `:2325`) — done 2026-12-13 verified
  detail: `.java` suffix only, no exclusion — no
- [x] T5 `EntityRulesValidator.validate` (hipster-entity, `validation/:113`) — done 2026-12-13 verified
  detail: `.java` + a generated-or-build-output predicate — —
- [x] T6 `EnumConstantOrderCli` (hipster-entity, `validation/:199`) — done 2026-12-13 verified
  detail: hand-kept skip list (`.kilo/worktrees/`, `/target/`, `.jcodebuddy/`) — —
- [x] T7 `EnumCompactionCli`, `UnifiedDiff` (hipster-entity, `validation/:138,146,168`) — done 2026-12-13 verified
  detail: more walks — —
- [x] T8 `IocGeneration.javaFiles` (hipster-ioc, `:279`) — done 2026-12-13 verified
  detail: `.java` + `.jcodebuddy` exclusion — yes
- [x] T9 `SourceFiles.findJavaFiles` (devrig, `automation/SourceFiles.java:59`) — done 2026-12-13 verified
  detail: `target`/`.jcodebuddy`/`.git` exclusions + git wildmatch via `hr.hrg:gitignore` — yes
- [x] T10 `MetadataCache` / `Staleness` (engine, `index/:263,164`) — done 2026-12-13 verified
  detail: their own walks for their own purposes — —
- [x] T11 `ProjectIndexer` (jcodebuddy-compile-plan, `:1030`) — done 2026-12-13 verified
  detail: tool walk — —
- [x] T12 hipster-sql — one pass opens each source file twice (`EntityDiscovery.read`: `Files.lines` first line for the F3… — done 2026-12-13 verified
  detail: hipster-sql — one pass opens each source file twice (`EntityDiscovery.read`: `Files.lines` first line for the F3 marker check at `:193`, then `SourceReader.read(file)` at `:174`); `EntityMetadataWriter` reads the text again for javac positions (cached per `render()` since F4, but still a second open); `CooperativePass` reads the previous file text and parses it and the canonical text (`coop/CooperativePass.java:130,141,149`); `writeOrCompare` reads the on-disk file a third time (`HipsterSqlGenerator.java:597`).
- [x] T13 hipster-entity — the walk keeps text in `ParsedUnit`/`reusedSourceByPath` for the pass (`:1824,:2306`), but everything… — done 2026-12-13 verified
  detail: hipster-entity — the walk keeps text in `ParsedUnit`/`reusedSourceByPath` for the pass (`:1824,:2306`), but everything outside that map re-reads: `CooperativeCodegen.reconcileMembers` (previous + canonical parse per emitted file, `:300-330`), `MetadataLocations.readCandidate` (artifact read-back parse, `:358`), `ViewInterfaceGenerator` (view file re-parse, `:131-136`), `EntityRulesValidator` (a second full-tree walk + parse of the same invocation, `:113-131`), `--check` (tree copy + `readJavaTree` twice, `:2022-2043`).
- [x] T14 hipster-ioc — no cache at all: `IocGeneration.index` (`:168-188`) re-reads and re-parses the whole tree every run even… — done 2026-12-13 verified
  detail: hipster-ioc — no cache at all: `IocGeneration.index` (`:168-188`) re-reads and re-parses the whole tree every run even though the engine's `MetadataCache.consume` exists for exactly this ("consume one source file into index: cached entry when current, else parse and store"); `SourceSlice.read` re-reads and re-hashes the same file per relation (`engine/index/SourceSlice.java:63-99`); `writeIfChanged` (`:294`) re-reads each impl file after reconciliation already read it.
- [x] T15 `SourceReader` — the declared single read entry point (`engine/source/SourceReader.java`): `read(Path)`,… — done 2026-12-13 verified
  detail: `SourceReader` — the declared single read entry point (`engine/source/SourceReader.java`): `read(Path)`, `readText(String)`, `readSourceText(String)`, with the two-channel verdict (`readable()` + `problemsIn`). A store wraps it without displacing any call site.
- [x] T16 The DEC-041 fact layer — `FileMetadata` (per-file facts + checksum + ranges; "no source text is stored"),… — done 2026-12-13 verified
  detail: The DEC-041 fact layer — `FileMetadata` (per-file facts + checksum + ranges; "no source text is stored"), `MetadataCache` (the tiered stat→WyHash→re-parse reuse gate, per-file JSON under `.jcodebuddy/cache/`, self-healing, with counters that prove a warm rebuild parsed nothing), `Staleness` (verdict-only gate: `UNKNOWN/UNCHANGED/TOUCHED/STALE`). This is the durable cross-pass layer — it stores facts, never text or trees, and the in-memory store composes with it rather than replacing it.
- [x] T17 `ClassIndex` / `classes.json` — the per-type model: one row per FQN (path, kind, modifiers, line, size, WyHash… — done 2026-12-13 verified
  detail: `ClassIndex` / `classes.json` — the per-type model: one row per FQN (path, kind, modifiers, line, size, WyHash checksum), sidecars `imports.json`/`mtimes.json`, extended tables (`type-refs`, `type-uses`, `artifacts`, `packages`, `modules`). Written in production by `EntityMetadataGenerator` (`:2259-2262`), `IocGeneration` (`:170`) and devrig's `MetadataAnalysis` (`:45`); read by `IndexTypeResolver`, `MetadataQuery`, hipster-ioc's `ContextReader`, `IndexMetadataProvider`, and the JS/Java report readers (markdown-view, entity-html, webview). Note the asymmetry: hipster-sql does not use `ClassIndex` at all — its discovery is its own walk — while hipster-ioc's generator "parses nothing" and reads the index.
- [x] T18 `Freshness` (`engine/fresh/`) — a ready-made change-notification vocabulary (`ChangeKind`, affected rows,… — done 2026-12-13 verified
  detail: `Freshness` (`engine/fresh/`) — a ready-made change-notification vocabulary (`ChangeKind`, affected rows, dependents-by-relation, `SAFE/STALE/UNKNOWN`, `FreshnessListener`) with zero production callers; `EngineHasNoWatcherTest` guards "the engine takes no watcher — the host observes a file and reports it". A central store should emit through this vocabulary, not invent a second one.
- [x] T19 The generator-facing SPI — `ProjectGenerator`/`ProjectContext`/`TypeResolver`/`TypeDefinition` ("metadata in, code… — done 2026-12-13 verified
  detail: The generator-facing SPI — `ProjectGenerator`/`ProjectContext`/`TypeResolver`/`TypeDefinition` ("metadata in, code out"); `IndexTypeResolver` demonstrates the target behaviour: "It reads the model and nothing else. No file is opened, no source is parsed and no classpath is consulted here." A source store lets the *pass* side feed those seams incrementally instead of each generator re-deriving them. (And note the existing cross-module seam worth promoting in the same breath: hipster-ioc already imports `CooperativeCodegen`/`DivergenceReporter` from the entity package — the shared writer helpers live in the wrong module today.)
- [x] T20 The coordination shape already exists — in devrig, private. `DevRig` is a facade over `AutomationEngine` (a registry… — done 2026-12-13 verified
  detail: The coordination shape already exists — in devrig, private. `DevRig` is a facade over `AutomationEngine` (a registry of named `Transformation`s — text in, text out — with reading and writing deliberately separate: `apply` never writes, `applyInPlace` writes only when the text changed) and `BatchProcessor` (the one place concurrency lives); `applyAllSequential` already chains transformations over one file in memory — "the file is read once … and only the last output is a candidate for writing." Around it: `SourceFiles` (the policy walker), a `runner/` package (`MetadataAnalysisRunner`, `InMemoryMetadataCacheProvider` — a hash-and-path-keyed `MetadataProvider`), and per-generator coordination (`watch/WatchedRegeneration`, `ioc/IocRegeneration`, `entity/EntityRegenerationWatcher`). This is the shape the maintainer's "core runner that coordinates the builders" generalizes — and DEC-W003's promotion rule (the generator SPI moved out of devrig the same way) is the mechanism: the coordination becomes a building block, and each project's devrig composes it with its own generators.
- [x] T21 The provider seam and the cache decisions. `MetadataProvider` (jcodebuddy-meta) is the existing metadata SPI:… — done 2026-12-13 verified
  detail: The provider seam and the cache decisions. `MetadataProvider` (jcodebuddy-meta) is the existing metadata SPI: `get(hash)`, `hasChanged(relPath, checksum)`, `listEntries()`, `listClasses()`, and `parse(relPath, bytes)` — the last a pure function that must not touch any cache (DEC-W008), because the no-cache path is the manual-mode and dependency-free-tooling fallback ("it works in a fresh checkout with no prior scan"). `IndexMetadataProvider` answers from `classes.json`; `InMemoryMetadataCacheProvider` is the in-memory shape. DEC-W006 (per-hash invalidation), DEC-W007 (the metadata model) and DEC-W009 (correlation data) frame the cache architecture, and DEC-W008's unbuilt phases — cache write-back (P1) and `get` falling back to `parse` (P1/P2) — are exactly the layers a joint facility would land. The facility's cache must layer on these decisions, not replace them: the disk/no-cache path stays the contract.
- [x] T22 `jcodebuddy-watch` — the daemon client: `FsMetaClient` (transport adapter), `FsMetaDaemonDiscovery`… — done 2026-12-13 verified
  detail: `jcodebuddy-watch` — the daemon client: `FsMetaClient` (transport adapter), `FsMetaDaemonDiscovery` (`discoverAncestor` — deepest serving root, socket only from `roots.json`), `FsMetaDaemonWatch` (subscription policy; replay refusals become one overflow batch, never a silently skipped generation), `PathFilter` (wildmatch via `hr.hrg:gitignore`).
- [x] T23 `EntityBuildState` (Design B) — the incremental baseline as a daemon-generation marker… — done 2026-12-13 verified
  detail: `EntityBuildState` (Design B) — the incremental baseline as a daemon-generation marker (`<module>/.jcodebuddy/cache/entity-build/run.json`), with server-side subfolder filtering. This is the pattern the fs-meta-backed listing follows: daemon for changes, published state for content identity.
- [x] T24 One content identity — `ContentHash`/`Wyhash64` (AGENTS.md § 0.1), which is also the hash the fs-meta trio stores, so… — done 2026-12-13 verified
  detail: One content identity — `ContentHash`/`Wyhash64` (AGENTS.md § 0.1), which is also the hash the fs-meta trio stores, so a trio-sourced listing plugs into the existing reuse checks without a second identity.
- [x] T25 The per-root socket is a change stream only. `FORMAT.socket.md` pins messages 0x01–0x16: `SUBSCRIBE` (with server-side… — done 2026-12-13 verified
  detail: The per-root socket is a change stream only. `FORMAT.socket.md` pins messages 0x01–0x16: `SUBSCRIBE` (with server-side wildmatch include/exclude filters), replay from a generation, batches, git events, state, stage/app-batch frames, ping. There is no snapshot, list, match or query frame — HELLO capability bit 0 (snapshot) is clear and the doc says the snapshot message "is not specified yet". The control plane (`roots.json` + `daemon.sock`) is root management only.
- [x] T26 The on-disk trio is readable by clients and sanctioned: `files.meta` (64-byte entries: mtime, nameHash, WyHash… — done 2026-12-13 verified
  detail: The on-disk trio is readable by clients and sanctioned: `files.meta` (64-byte entries: mtime, nameHash, WyHash `contentHash`, size), `files.txt` (sorted names), `files.json`. From `FORMAT.socket.md`: "a client that wants the whole state for the first time reads `files.meta` / `files.txt` / `files.json` directly, or asks for a snapshot message that is not specified yet." Java reads it with `FsMetaPair.loadIfPresent(<root>/.fs-meta)`; the Bun client automates the composition as `namesForRoot` (trio baseline + replay; names only, no hashes, Bun/Node-only — the Java port has no equivalent helper).
- [x] T27 CLI queries exist off-socket: `fsmeta match/find/changed/reconcile` against the on-disk trio (wildmatch, `--since`,… — done 2026-12-13 verified
  detail: CLI queries exist off-socket: `fsmeta match/find/changed/reconcile` against the on-disk trio (wildmatch, `--since`, `--json`) — usable as a subprocess, not a socket API.
- [x] T28 Caveats: an `auto`-mode root that is asleep can have a stale trio until a subscriber wakes it — the correct client… — done 2026-12-13 verified
  detail: Caveats: an `auto`-mode root that is asleep can have a stale trio until a subscriber wakes it — the correct client order is read trio → note its generation → subscribe from that generation (the wake scan arrives as the next batch); and retention bounds naive full replay (`batch-too-old`), so the trio bootstrap is not optional for a complete answer.
- [x] T29 No content query, by design — the daemon never carries file contents. That is fine: a decision that depends on bytes… — done 2026-12-13 verified
  detail: No content query, by design — the daemon never carries file contents. That is fine: a decision that depends on bytes reads the bytes (DEC-041's ladder); fs-meta's role here is names + hashes + change deltas.
- [x] T30 Today JCodeBuddy uses the daemon exclusively as (a) a live change stream and (b) an on-disk fingerprint store… — done 2026-12-13 verified
  detail: Today JCodeBuddy uses the daemon exclusively as (a) a live change stream and (b) an on-disk fingerprint store (`WatchedRegeneration` seeds in-memory fingerprints from `FsMetaPair.loadIfPresent`; `EntityBuildState` replays change sets). Nothing asks it for a file list or hashes — the generators walk. That is the gap this plan closes.
- [x] T31 Each project builds its own devrig from JCodeBuddy building blocks — a project-specific set of generators, configured… — done 2026-12-13 verified
  detail: Each project builds its own devrig from JCodeBuddy building blocks — a project-specific set of generators, configured from code and configs. devrig stays strictly private per project (AGENTS.md § 1.1); what is shared and promoted is the building blocks (DEC-W003's rule, with the generator SPI as the precedent).
- [x] T32 Generators are building blocks, not a bunch of standalone tools. Most run in a single runtime — the project's devrig —… — done 2026-12-13 verified
  detail: Generators are building blocks, not a bunch of standalone tools. Most run in a single runtime — the project's devrig — coordinated by a core runner (the promoted evolution of devrig's `DevRig`/`AutomationEngine`/`BatchProcessor`/`WatchedRegeneration` coordination). The runner owns and optimizes the joint file facility: caching (opt-in), batching, ordering, and the handoff of outputs between build steps.
- [x] T33 The joint facility is one seam under every generator: listing, accessing, reading and writing files. All file access a… — done 2026-12-13 verified
  detail: The joint facility is one seam under every generator: listing, accessing, reading and writing files. All file access a generator performs goes through it, so the runner sees every file a pass touches and can serve it from memory, batch it, or hand it to the next step.
- [x] T34 fs-meta is the cooperation bus between tools. Batches and stages are fs-meta's general machinery about files in a… — done 2026-12-13 verified
  detail: fs-meta is the cooperation bus between tools. Batches and stages are fs-meta's general machinery about files in a batch and the outputs produced; the runtime publishes what it produces through them, and non-JCodeBuddy tools cooperate over the same bus — a file-sync tool that copies compiled classes, a JS-based documentation tool that regenerates artifacts, a webview that reads metadata the generators wrote. The carriers exist today: the change stream (`webviewd`'s SSE is daemon-only), app-batch publication (`IncrementalBuildService` publishes compiled classes with WyHash identity), stages (`.fs-meta/build.json`), and the trio's published state. The facility is the in-runtime seam; fs-meta is the between-tools seam; they compose, and the facility never needs to know which external tools are listening.
- [x] T35 `SourceStore` (`jcodebuddy-generator-core`, DEC-054): the joint facility — the runner's view of the tree for one… — done 2026-12-13 verified
  detail: `SourceStore` (`jcodebuddy-generator-core`, DEC-054): the joint facility — the runner's view of the tree for one runtime session. `listSources()` applies one enumeration policy (the promoted `devrig/SourceFiles` rules: `target`/`.jcodebuddy`/`.git` exclusions, git wildmatch patterns, deterministic order) and is answered by the filesystem today, by the daemon's published state when one serves the root. `text(path)` / `read(path)` are cached for the session, keyed by path with the content hash as the validity token — the DEC-041 ladder (stat → hash → re-parse) decides reuse, `MetadataCache` supplies durable facts, `SourceReader` does the parsing it is already the only place for. Invalidation is hash-based within the session and generation-based across runs (the `EntityBuildState` marker pattern); change notification, when a host wants it, goes through the existing `Freshness` vocabulary — the store emits, it does not watch (`EngineHasNoWatcherTest` stays green).
- [x] T36 The coordinated option lives on the facility: `IoMode.DISK` (the default — every read and write goes to disk exactly… — done 2026-12-13 verified
  detail: The coordinated option lives on the facility: `IoMode.DISK` (the default — every read and write goes to disk exactly as today, bit-identical) and `IoMode.CACHED` (opt-in — reads are served from the session snapshot, and written output is recorded so the rest of the runtime — cooperative reconciliation, location collection, the write-compare, the next builder — consumes the producer's bytes instead of re-reading the file). The mode is the engine-visible `IoMode` (`hr.hrg.jcodebuddy.engine.codegen`) — the engine's pass types carry it and the engine cannot depend on the facility's module, so `SourceStore` adopts the enum rather than declaring a second. The runner configures the mode from code and configs (devrig's model); the engine's pass types (`ProjectContext`/`CodeContext`) carry it, and each generator keeps one CLI flag and one request field for its standalone use (the agent tools, `scripts/gen.js`), so the engine never guesses.
- [x] T37 Cached output is the runner's handoff: in `CACHED` mode a written artifact's bytes (path, content, WyHash) are… — done 2026-12-13 verified
  detail: Cached output is the runner's handoff: in `CACHED` mode a written artifact's bytes (path, content, WyHash) are recorded in the facility at write time. Consumers in the same runtime take them from there; when the runner enables publication, they also flow out over fs-meta — app-batch (`APP_BATCH_*` with `StageFile.Identity`, the shape `IncrementalBuildService` already publishes for compiled classes) is the current carrier; batches and stages are the general machinery about files and outputs, and the facility does not bind to one frame. A later build step or a non-JCodeBuddy tool — a file-sync tool copying compiled classes, a JS documentation tool, a webview reading metadata — then reads the producer's exact bytes without waiting for, or racing, the disk write: that is the reliability and speed claim. The disk write still happens — generated output stays committed, IDE-navigable source (AGENTS.md § 1, DEC-026) and the durable record; the handoff is a layer over it, never a replacement.
- [x] T38 The cache never fails a pass: in `CACHED` mode, any anomaly — a hash that no longer matches, a missing or corrupt… — done 2026-12-13 verified
  detail: The cache never fails a pass: in `CACHED` mode, any anomaly — a hash that no longer matches, a missing or corrupt entry, a publication refusal — falls that operation back to the disk path and reports the fallback (the divergence/diagnostics line), the rule DEC-041 D7 already states for the fact cache: "a cache is an optimization and a broken one must not fail a pass." With the flag off, none of this code runs.
- [x] T39 Runtime-scoped, runner-owned: the in-memory layer lives for the runner's session — most builders run in one runtime,… — done 2026-12-13 verified
  detail: Runtime-scoped, runner-owned: the in-memory layer lives for the runner's session — most builders run in one runtime, and the session is where cross-builder reuse happens. The runner owns its lifetime and invalidation; the durable cross-run layer stays `MetadataCache` (facts, on disk) and `ClassIndex` (types). A machine-wide cross-process cache is explicitly not the goal: `SourceReader` resets the parser by necessity, `JavaSyntaxCheck`'s wholesale-clear javadoc already records why holding a whole tree's parsed sources alive is the wrong trade, and DEC-W008's pure `parse` — the no-cache path that works in a fresh checkout with no prior scan — stays the contract the cache layers over.
- [x] T40 The walk is the fallback, not the rule: a generator must work on a bare checkout with no daemon (the CLI's contract),… — done 2026-12-13 verified
  detail: The walk is the fallback, not the rule: a generator must work on a bare checkout with no daemon (the CLI's contract), so `FileSourceLister` stays and the daemon-backed lister is an optimization that degrades to it — the same posture as `EntityBuildState` ("no daemon ⇒ `FULL` with a reason, never a claimed no-op").
- [x] T41 Add the central lister to `jcodebuddy-generator-core` (DEC-054 — the coordination home; the engine keeps its pure read… — done 2026-12-13 verified
  detail: Add the central lister to `jcodebuddy-generator-core` (DEC-054 — the coordination home; the engine keeps its pure read path): `SourceLister.javaFiles(root, patterns)` — the `devrig/SourceFiles` rules (exclusions, wildmatch via the published `hr.hrg:gitignore` artifact — no second matcher, deterministic order), general enough for a source root, a metadata directory and a generated-output directory (the three shapes `OrphanScan` walks).
- [x] T42 Port `scripts/lib/file-walk`'s test statements to Java as the shared statement of the rule (DEC-044's README names… — done 2026-12-13 verified
  detail: Port `scripts/lib/file-walk`'s test statements to Java as the shared statement of the rule (DEC-044's README names them as exactly that), so the gitignore semantics are pinned once.
- [x] T43 Migrate the scattered sites, one module at a time, starting with the cheapest: hipster-sql (`EntityDiscovery`,… — done 2026-12-13 verified
  detail: Migrate the scattered sites, one module at a time, starting with the cheapest: hipster-sql (`EntityDiscovery`, `OrphanScan`), then hipster-ioc (`IocGeneration.javaFiles`), then hipster-entity (`EntityMetadataGenerator`, the validation CLIs' hand-kept skip lists — `EnumConstantOrderCli:204` is the worst offender). `devrig/SourceFiles` delegates to the promoted lister or is deleted when the last devrig caller moves.
- [x] T44 Done means: every production `Files.walk` in the generators goes through the one lister; the exclusion/ordering rules… — done 2026-12-13 verified
  detail: Done means: every production `Files.walk` in the generators goes through the one lister; the exclusion/ordering rules live in one place; a test proves two walkers that used to disagree now agree on the same tree; `WatcherBoundaryTest` and the module gates stay green.
- [x] T45 Add the facility to `jcodebuddy-generator-core` (DEC-054): `SourceStore` with the four faces — `listSources()`,… — done 2026-12-13 verified
  detail: Add the facility to `jcodebuddy-generator-core` (DEC-054): `SourceStore` with the four faces — `listSources()`, `access(path)` (resolve/policy), `read(path)` (path-keyed text + lazily-parsed `SourceReader.Read` — `FileMetadata` facts, the DEC-041 ladder as the reuse decision, `MetadataCache` as the durable backing) and `write(path, text)` — carrying the coordinated option (`IoMode.DISK` default, `IoMode.CACHED` opt-in) and the write-side recording: in `CACHED` mode a written artifact's bytes enter the facility at write time. The write face composes with the existing single write paths (`SourceSplicer`/`EntryPoint` for splices, whole-file writes for emitters) so every output the runner coordinates is recorded once, with its WyHash. `SourceReader`'s parse stays pure (DEC-W008): the cache is a layer over it. One facility instance per runtime session (per pass for standalone CLI runs), threaded through the components.
- [x] T46 Plumb the option: the runner building block configures the mode from code and configs (devrig's model); the engine's… — done 2026-12-13 verified
  detail: Plumb the option: the runner building block configures the mode from code and configs (devrig's model); the engine's pass types (`ProjectContext` and friends) carry it; each generator exposes it as one CLI flag and one request field (naming is an open decision) for its standalone use, so the agent tools can set it too. Default off everywhere: with the flag off the facility is inert and every read/write is the disk path, bit-identical to today.
- [x] T47 Migrate hipster-sql first (smallest, and its reads are the most clearly duplicated): `EntityDiscovery` stops… — done 2026-12-13 verified
  detail: Migrate hipster-sql first (smallest, and its reads are the most clearly duplicated): `EntityDiscovery` stops double-opening (the F3 marker check reads the store's text, not a second `Files.lines`); `CooperativePass` and `writeOrCompare` consult the store for the previous text instead of `Files.readString`; `EntityMetadataWriter` takes text from the store instead of its own read; in `CACHED` mode `writeOrCompare` and `CooperativePass` consume the written bytes from the store instead of re-reading the file.
- [x] T48 Migrate hipster-ioc second (the cheapest win per agent-1's survey): `IocGeneration.index` adopts… — done 2026-12-13 verified
  detail: Migrate hipster-ioc second (the cheapest win per agent-1's survey): `IocGeneration.index` adopts `MetadataCache.consume` — cached entry when current, else parse and store — and `SourceSlice.read` takes text/hash from the store instead of re-reading and re-hashing per relation.
- [x] T49 Migrate hipster-entity third (largest): the pass snapshot replaces `reusedSourceByPath` + `ParsedUnit` as the single… — done 2026-12-13 verified
  detail: Migrate hipster-entity third (largest): the pass snapshot replaces `reusedSourceByPath` + `ParsedUnit` as the single in-memory view; `CooperativeCodegen.reconcileMembers`, `MetadataLocations.readCandidate` and `ViewInterfaceGenerator` consult it; `EntityRulesValidator` stops re-parsing the tree the generation pass is about to parse (shared snapshot — ordering question below); `--check`'s tree copy stays (it compares two trees by construction).
- [x] T50 Done means: a measured pass — the `[parse-reuse]` line and the JMH benchmarks (`ReadPathJmhBenchmark`) — shows fewer… — done 2026-12-13 verified
  detail: Done means: a measured pass — the `[parse-reuse]` line and the JMH benchmarks (`ReadPathJmhBenchmark`) — shows fewer reads/parses per file per pass with byte-identical output; every generator's existing tests pass unchanged (the facility is an optimization, never a semantic change); no test depends on a file being read twice; a test shows the facility serving both faces — a generator's written output recorded, and a later read in the same session served from it without a disk open. Plus the option's own evidence: with the flag off, a test pins the facility as inert (disk behavior unchanged); with the flag on, output is byte-identical; and a forced cache anomaly (a corrupted entry, a hash mismatch) falls back to the disk path, completes the pass, and reports the fallback.
- [x] T51 Add the composition helper to `jcodebuddy-generator-core` (DEC-054), composing `jcodebuddy-watch`'s client (the… — done 2026-12-13 verified
  detail: Add the composition helper to `jcodebuddy-generator-core` (DEC-054), composing `jcodebuddy-watch`'s client (the published-library rule, DEC-W003): `FsMetaSourceSnapshot.currentNamesWithHashes(sourceRoot, include, exclude)` — `discoverAncestor` → `FsMetaPair.loadIfPresent(<servingRoot>/.fs-meta)` → `PathFilter` → subscribe from the trio's generation → apply batches until settled → the settled map (name → entry with `contentHash`). Returns `null` (never a partial list) when there is no daemon, no valid trio, or a replay refusal — the caller falls back to `FileSourceLister` and says why, exactly like `EntityBuildState.decide`.
- [x] T52 Wire it into `SourceStore.listSources()`: when a daemon serves the root, the listing is the daemon's published state… — done 2026-12-13 verified
  detail: Wire it into `SourceStore.listSources()`: when a daemon serves the root, the listing is the daemon's published state filtered to the module's source root (the same subfolder-filter pattern `FsMetaDaemonState.includePatterns` uses); the walk remains the documented no-daemon fallback.
- [x] T53 Keep `EntityBuildState`'s generation-marker decision as it is — the snapshot is for enumeration, the marker is for… — done 2026-12-13 verified
  detail: Keep `EntityBuildState`'s generation-marker decision as it is — the snapshot is for enumeration, the marker is for incremental verdicts; they compose, neither replaces the other.
- [x] T54 Done means: with a daemon serving the project root, a generation pass lists sources without walking (a test proves it… — done 2026-12-13 verified
  detail: Done means: with a daemon serving the project root, a generation pass lists sources without walking (a test proves it — e.g. a tree made unreadable-by-walk but valid in the trio, or a counter on the lister); without a daemon, the same pass walks and produces the same model; `WatcherBoundaryTest` stays green (read-only trio use).
- [x] T55 The runner building block — `jcodebuddy-generator-core` (DEC-054 — done 2026-12-12): create the module and promote the… — done 2026-12-13 verified
  detail: The runner building block — `jcodebuddy-generator-core` (DEC-054 — done 2026-12-12): create the module and promote the coordination shape into it — `GeneratorRunner`/`AutomationEngine`'s registry + deterministic execution, `BatchProcessor`'s concurrency, the policy walker (`SourceFiles`), facts (`SourceFacts`), the watch coordination (`WatchedRegeneration`/`StalenessWatch`) — per DEC-054's dependency-checked list; what stays in devrig is project-specific (§ 1.1: `IocRegeneration`, `EntityRegenerationWatcher`, the CLIs, `MetadataAnalysisRunner`). DEC-W003's precedent: the generator SPI moved out of devrig the same way, and moved again when the engine arrived. Each project's devrig composes its own generator set from the building blocks, configures the facility from code and configs, and hands it to every builder it coordinates. The runner is where the optimization lives: caching policy, batching, ordering, publication. The record's open sub-decisions settled at implementation: the serving half stayed as proposed (`MetadataAnalysisRunner` stays in devrig; `MetadataAnalysis`/`InMemoryMetadataCacheProvider` moved to `hr.hrg.jcodebuddy.generator.metadata`), the facade was promoted as `GeneratorRunner` (the name `DevRig` belongs to the private module), and the package was renamed with the module (`hr.hrg.jcodebuddy.generator`, `.watch`, `.metadata`).
- [x] T56 Publication: when the runner enables it, a build step's written artifacts are offered over fs-meta — app-batch with… — done 2026-12-13 verified
  detail: Publication: when the runner enables it, a build step's written artifacts are offered over fs-meta — app-batch with `StageFile.Identity(hash, size, mtimeNs)` is the current carrier (`IncrementalBuildService`'s precedent for compiled classes); stages (`.fs-meta/build.json` stage folders) for staged builds. Batches and stages are the general machinery about files in a batch and the outputs produced; the facility does not bind to one frame. No daemon ⇒ the in-process handoff only; the disk write is unaffected either way.
- [x] T57 Consumption: a builder in the same runtime takes bytes from the facility — builder B reads builder A's output without… — done 2026-12-13 verified
  detail: Consumption: a builder in the same runtime takes bytes from the facility — builder B reads builder A's output without a disk round-trip. External tools consume over fs-meta (the change stream, batches) — the file-sync tool that copies compiled classes, the JS documentation tool that regenerates artifacts, the webview that reads generated metadata. Any consumer that takes handoff bytes verifies the identity before trusting it — a hash that does not match falls back to the disk read and reports it, the same rule as every other cache read here. The consumer never waits on, or races, the producer's disk write: that is the point.
- [x] T58 Done means: a two-builder run in one runtime where builder B consumes builder A's output from the facility without… — done 2026-12-13 verified
  detail: Done means: a two-builder run in one runtime where builder B consumes builder A's output from the facility without reading it from disk; a publication test against `fsmeta daemon` (the repo's existing pattern); the identity check proven (a tampered file falls back and is reported); and with the option off the run is exactly today's disk behavior.
- [x] T59 Only if P2's trio-lag profile proves insufficient (an `auto`-mode root asleep between passes can have a trio that lags… — done 2026-12-13 verified
  detail: Only if P2's trio-lag profile proves insufficient (an `auto`-mode root asleep between passes can have a trio that lags until a subscriber wakes it). The protocol already reserves the slot — HELLO capability bit 0, "the snapshot message is not specified yet" (`FORMAT.socket.md`). The addition would be a request frame carrying wildmatch include/exclude patterns, answered with the matching `(name, 64-byte entry)` pairs from the root's current state, between batches — a fs-meta-side protocol change (minor bump, clients updated together, per the fs-meta repo's own rules). Per AGENTS.md § 2, a need that lands in fs-meta is moved to fs-meta and recorded, not worked around in JCodeBuddy. This step is a decision point, not a commitment: P2 may well be enough.
- [x] T60 Package placement — `engine.source` (reading) vs a new `engine.store`. Proposal: `engine.source` for the store and… — done 2026-12-13 verified
  detail: Package placement — `engine.source` (reading) vs a new `engine.store`. Proposal: `engine.source` for the store and lister (they are read-path concerns); facts stay in `engine.index`.
- [x] T61 Facility lifetime — per runtime session (the runner owns it; cross-builder reuse) vs per `render()` pass (the pure… — done 2026-12-13 verified
  detail: Facility lifetime — per runtime session (the runner owns it; cross-builder reuse) vs per `render()` pass (the pure half of the generators) vs per CLI invocation (validation + generation together). Proposal: session-scoped for the devrig runtime; per-pass for standalone CLI runs (one facility threaded through the sub-passes).
- [x] T62 `EntityRulesValidator` sharing — it runs *before* generation in the same invocation (`generate` → `runValidation` at… — done 2026-12-13 verified
  detail: `EntityRulesValidator` sharing — it runs *before* generation in the same invocation (`generate` → `runValidation` at `EntityMetadataGenerator:1649`); sharing the snapshot means the validator's parse is the generation's first parse. Needs a decision on ordering vs the `--validate=off|report|strict` modes.
- [x] T63 hipster-sql and `ClassIndex` — hipster-sql's discovery is its own walk while hipster-ioc reads the index ("the… — done 2026-12-13 verified
  detail: hipster-sql and `ClassIndex` — hipster-sql's discovery is its own walk while hipster-ioc reads the index ("the generator it serves parses nothing"). Whether hipster-sql should adopt `ClassIndex` rows as a discovery shortcut is a separate question this plan does not decide — the store serves both shapes.
- [x] T64 Promotion of the shared writer helpers — `CooperativeCodegen`/`DivergenceReporter` live in the entity package but are… — done 2026-12-13 verified
  detail: Promotion of the shared writer helpers — `CooperativeCodegen`/`DivergenceReporter` live in the entity package but are used by hipster-ioc (and hipster-sql has its own `CooperativePass` — the F6 decision). Where they land is F6's question; the source store should be placed so F6's answer does not have to move it twice.
- [x] T65 The stray copy at the repository root — `hr/hrg/fsmeta/FsMetaDaemonClient.java` (663 lines, a copy of the fs-meta… — done 2026-12-13 verified
  detail: The stray copy at the repository root — `hr/hrg/fsmeta/FsMetaDaemonClient.java` (663 lines, a copy of the fs-meta artifact's client) sits at the repo root, outside any module's source root, compiled by nothing. AGENTS.md § 2's consumption rule is "consume the artifacts or the checkout — never a copy". Flagged, not deleted; the owner decides.
- [x] T66 The option's name — proposal `--cache-io` for the CLI flag (the repo's flag vocabulary is descriptive and short:… — done 2026-12-13 verified
  detail: The option's name — proposal `--cache-io` for the CLI flag (the repo's flag vocabulary is descriptive and short: `--incremental`, `--force`, `--prune-metadata`); the name should say "cached file access", not "source cache" — the option covers outputs too. In the runner it is a configuration knob from code and configs, not a flag.
- [x] T67 Publication posture in `CACHED` mode — proposal: the app-batch publication happens only when a daemon serves the root… — done 2026-12-13 verified
  detail: Publication posture in `CACHED` mode — proposal: the app-batch publication happens only when a daemon serves the root (the same posture as P2's listing and `EntityBuildState`); no daemon ⇒ in-process handoff only. Publishing unconditionally would make the generator's behavior depend on a host service the CLI does not require.
- [x] T68 Where the runner lives — decided 2026-12-12: a new published module `jcodebuddy/jcodebuddy-generator-core` (DEC-054 —… — done 2026-12-13 verified
  detail: Where the runner lives — decided 2026-12-12: a new published module `jcodebuddy/jcodebuddy-generator-core` (DEC-054 — implemented 2026-12-12, Trial; the maintainer's choice from this decision). The remaining sub-decisions were named in the record and settled at implementation: the serving half, the facade's name (`GeneratorRunner`), the package (`hr.hrg.jcodebuddy.generator`).
- [x] T69 How the write face composes — route writes through the existing single write paths (`SourceSplicer`/`EntryPoint` for… — done 2026-12-13 verified
  detail: How the write face composes — route writes through the existing single write paths (`SourceSplicer`/`EntryPoint` for splices; whole-file writes for emitters) or alongside them; the requirement is that every output the runner coordinates is recorded once, with its WyHash.
- [x] T70 Relationship to the DEC-W008/W006/W009 series — the facility's write side is exactly DEC-W008's unbuilt P1 (cache… — done 2026-12-13 verified
  detail: Relationship to the DEC-W008/W006/W009 series — the facility's write side is exactly DEC-W008's unbuilt P1 (cache write-back), and DISK mode is its no-cache contract. Proposal: land the facility as that decision's P1/P2 implementation rather than a parallel mechanism, and record it in the DEC series.
- [x] T71 Each step lands with its own tests and the module gates; the full suite (`bun scripts/mvn-jdk25.js`) is on request… — done 2026-12-13 verified
  detail: Each step lands with its own tests and the module gates; the full suite (`bun scripts/mvn-jdk25.js`) is on request only and is recorded as not run when it was not.
- [x] T72 P1's evidence is measured, not asserted: the `[parse-reuse]` counters and the read-path JMH benchmark before/after,… — done 2026-12-13 verified
  detail: P1's evidence is measured, not asserted: the `[parse-reuse]` counters and the read-path JMH benchmark before/after, with byte-identical generator output.
- [x] T73 P2's evidence is a live-daemon test (the repo already has the pattern: `FsMetaClientDaemonTest`,… — done 2026-12-13 verified
  detail: P2's evidence is a live-daemon test (the repo already has the pattern: `FsMetaClientDaemonTest`, `EntityBuildStateDaemonTest`, `WatchedRegenerationDaemonTest` run against `fsmeta daemon`) plus the no-daemon fallback test.
- [x] T74 P1/P3's fallback evidence is a forced-anomaly test: a corrupted cache entry or a mismatched identity must fall back to… — done 2026-12-13 verified
  detail: P1/P3's fallback evidence is a forced-anomaly test: a corrupted cache entry or a mismatched identity must fall back to the disk path, complete the pass, and report the fallback — and a run with the option off must be bit-identical to today (the facility inert). P3's evidence is a two-builder single-runtime run (builder B consumes builder A's output from the facility without a disk read) plus a publication test against `fsmeta daemon` with the identity check proven.
- [x] T75 The boundary tests that must stay green throughout: `WatcherBoundaryTest` (no production writer, no `WatchService`),… — done 2026-12-13 verified
  detail: The boundary tests that must stay green throughout: `WatcherBoundaryTest` (no production writer, no `WatchService`), `EngineHasNoWatcherTest` (the engine takes no watcher), `DependencyBoundaryTest`.

## Task details

### T1 — Three independent surveys plus a first-hand pass over `hipster-sql` and the scripts side. Facts below are cited to the…

detail: Three independent surveys plus a first-hand pass over `hipster-sql` and the scripts side. Facts below are cited to the file and line they were read at.

next: Start T1: Three independent surveys plus a first-hand pass over `hipster-sql` and the scripts side. Facts below are cited to the…

### T2 — `EntityDiscovery.discover` (hipster-sql, `read/EntityDiscovery.java:104`)

detail: `EntityDiscovery.discover` (hipster-sql, `read/EntityDiscovery.java:104`)

next: Start T2: `EntityDiscovery.discover` (hipster-sql, `read/EntityDiscovery.java:104`)

### T3 — `OrphanScan` (hipster-sql, `orphans/OrphanScan.java:193,221`)

detail: `OrphanScan` (hipster-sql, `orphans/OrphanScan.java:193,221`)

next: Start T3: `OrphanScan` (hipster-sql, `orphans/OrphanScan.java:193,221`)

### T4 — `EntityMetadataGenerator.generateInternal` (hipster-entity, `:2325`)

detail: `EntityMetadataGenerator.generateInternal` (hipster-entity, `:2325`)

next: Start T4: `EntityMetadataGenerator.generateInternal` (hipster-entity, `:2325`)

### T5 — `EntityRulesValidator.validate` (hipster-entity, `validation/:113`)

detail: `EntityRulesValidator.validate` (hipster-entity, `validation/:113`)

next: Start T5: `EntityRulesValidator.validate` (hipster-entity, `validation/:113`)

### T6 — `EnumConstantOrderCli` (hipster-entity, `validation/:199`)

detail: `EnumConstantOrderCli` (hipster-entity, `validation/:199`)

next: Start T6: `EnumConstantOrderCli` (hipster-entity, `validation/:199`)

### T7 — `EnumCompactionCli`, `UnifiedDiff` (hipster-entity, `validation/:138,146,168`)

detail: `EnumCompactionCli`, `UnifiedDiff` (hipster-entity, `validation/:138,146,168`)

next: Start T7: `EnumCompactionCli`, `UnifiedDiff` (hipster-entity, `validation/:138,146,168`)

### T8 — `IocGeneration.javaFiles` (hipster-ioc, `:279`)

detail: `IocGeneration.javaFiles` (hipster-ioc, `:279`)

next: Start T8: `IocGeneration.javaFiles` (hipster-ioc, `:279`)

### T9 — `SourceFiles.findJavaFiles` (devrig, `automation/SourceFiles.java:59`)

detail: `SourceFiles.findJavaFiles` (devrig, `automation/SourceFiles.java:59`)

next: Start T9: `SourceFiles.findJavaFiles` (devrig, `automation/SourceFiles.java:59`)

### T10 — `MetadataCache` / `Staleness` (engine, `index/:263,164`)

detail: `MetadataCache` / `Staleness` (engine, `index/:263,164`)

next: Start T10: `MetadataCache` / `Staleness` (engine, `index/:263,164`)

### T11 — `ProjectIndexer` (jcodebuddy-compile-plan, `:1030`)

detail: `ProjectIndexer` (jcodebuddy-compile-plan, `:1030`)

next: Start T11: `ProjectIndexer` (jcodebuddy-compile-plan, `:1030`)

### T12 — hipster-sql — one pass opens each source file twice (`EntityDiscovery.read`: `Files.lines` first line for the F3…

detail: hipster-sql — one pass opens each source file twice (`EntityDiscovery.read`: `Files.lines` first line for the F3 marker check at `:193`, then `SourceReader.read(file)` at `:174`); `EntityMetadataWriter` reads the text again for javac positions (cached per `render()` since F4, but still a second open); `CooperativePass` reads the previous file text and parses it and the canonical text (`coop/CooperativePass.java:130,141,149`); `writeOrCompare` reads the on-disk file a third time (`HipsterSqlGenerator.java:597`).

next: Start T12: hipster-sql — one pass opens each source file twice (`EntityDiscovery.read`: `Files.lines` first line for the F3…

### T13 — hipster-entity — the walk keeps text in `ParsedUnit`/`reusedSourceByPath` for the pass (`:1824,:2306`), but everything…

detail: hipster-entity — the walk keeps text in `ParsedUnit`/`reusedSourceByPath` for the pass (`:1824,:2306`), but everything outside that map re-reads: `CooperativeCodegen.reconcileMembers` (previous + canonical parse per emitted file, `:300-330`), `MetadataLocations.readCandidate` (artifact read-back parse, `:358`), `ViewInterfaceGenerator` (view file re-parse, `:131-136`), `EntityRulesValidator` (a second full-tree walk + parse of the same invocation, `:113-131`), `--check` (tree copy + `readJavaTree` twice, `:2022-2043`).

next: Start T13: hipster-entity — the walk keeps text in `ParsedUnit`/`reusedSourceByPath` for the pass (`:1824,:2306`), but everything…

### T14 — hipster-ioc — no cache at all: `IocGeneration.index` (`:168-188`) re-reads and re-parses the whole tree every run even…

detail: hipster-ioc — no cache at all: `IocGeneration.index` (`:168-188`) re-reads and re-parses the whole tree every run even though the engine's `MetadataCache.consume` exists for exactly this ("consume one source file into index: cached entry when current, else parse and store"); `SourceSlice.read` re-reads and re-hashes the same file per relation (`engine/index/SourceSlice.java:63-99`); `writeIfChanged` (`:294`) re-reads each impl file after reconciliation already read it.

next: Start T14: hipster-ioc — no cache at all: `IocGeneration.index` (`:168-188`) re-reads and re-parses the whole tree every run even…

### T15 — `SourceReader` — the declared single read entry point (`engine/source/SourceReader.java`): `read(Path)`,…

detail: `SourceReader` — the declared single read entry point (`engine/source/SourceReader.java`): `read(Path)`, `readText(String)`, `readSourceText(String)`, with the two-channel verdict (`readable()` + `problemsIn`). A store wraps it without displacing any call site.

next: Start T15: `SourceReader` — the declared single read entry point (`engine/source/SourceReader.java`): `read(Path)`,…

### T16 — The DEC-041 fact layer — `FileMetadata` (per-file facts + checksum + ranges; "no source text is stored"),…

detail: The DEC-041 fact layer — `FileMetadata` (per-file facts + checksum + ranges; "no source text is stored"), `MetadataCache` (the tiered stat→WyHash→re-parse reuse gate, per-file JSON under `.jcodebuddy/cache/`, self-healing, with counters that prove a warm rebuild parsed nothing), `Staleness` (verdict-only gate: `UNKNOWN/UNCHANGED/TOUCHED/STALE`). This is the durable cross-pass layer — it stores facts, never text or trees, and the in-memory store composes with it rather than replacing it.

next: Start T16: The DEC-041 fact layer — `FileMetadata` (per-file facts + checksum + ranges; "no source text is stored"),…

### T17 — `ClassIndex` / `classes.json` — the per-type model: one row per FQN (path, kind, modifiers, line, size, WyHash…

detail: `ClassIndex` / `classes.json` — the per-type model: one row per FQN (path, kind, modifiers, line, size, WyHash checksum), sidecars `imports.json`/`mtimes.json`, extended tables (`type-refs`, `type-uses`, `artifacts`, `packages`, `modules`). Written in production by `EntityMetadataGenerator` (`:2259-2262`), `IocGeneration` (`:170`) and devrig's `MetadataAnalysis` (`:45`); read by `IndexTypeResolver`, `MetadataQuery`, hipster-ioc's `ContextReader`, `IndexMetadataProvider`, and the JS/Java report readers (markdown-view, entity-html, webview). Note the asymmetry: hipster-sql does not use `ClassIndex` at all — its discovery is its own walk — while hipster-ioc's generator "parses nothing" and reads the index.

next: Start T17: `ClassIndex` / `classes.json` — the per-type model: one row per FQN (path, kind, modifiers, line, size, WyHash…

### T18 — `Freshness` (`engine/fresh/`) — a ready-made change-notification vocabulary (`ChangeKind`, affected rows,…

detail: `Freshness` (`engine/fresh/`) — a ready-made change-notification vocabulary (`ChangeKind`, affected rows, dependents-by-relation, `SAFE/STALE/UNKNOWN`, `FreshnessListener`) with zero production callers; `EngineHasNoWatcherTest` guards "the engine takes no watcher — the host observes a file and reports it". A central store should emit through this vocabulary, not invent a second one.

next: Start T18: `Freshness` (`engine/fresh/`) — a ready-made change-notification vocabulary (`ChangeKind`, affected rows,…

### T19 — The generator-facing SPI — `ProjectGenerator`/`ProjectContext`/`TypeResolver`/`TypeDefinition` ("metadata in, code…

detail: The generator-facing SPI — `ProjectGenerator`/`ProjectContext`/`TypeResolver`/`TypeDefinition` ("metadata in, code out"); `IndexTypeResolver` demonstrates the target behaviour: "It reads the model and nothing else. No file is opened, no source is parsed and no classpath is consulted here." A source store lets the *pass* side feed those seams incrementally instead of each generator re-deriving them. (And note the existing cross-module seam worth promoting in the same breath: hipster-ioc already imports `CooperativeCodegen`/`DivergenceReporter` from the entity package — the shared writer helpers live in the wrong module today.)

next: Start T19: The generator-facing SPI — `ProjectGenerator`/`ProjectContext`/`TypeResolver`/`TypeDefinition` ("metadata in, code…

### T20 — The coordination shape already exists — in devrig, private. `DevRig` is a facade over `AutomationEngine` (a registry…

detail: The coordination shape already exists — in devrig, private. `DevRig` is a facade over `AutomationEngine` (a registry of named `Transformation`s — text in, text out — with reading and writing deliberately separate: `apply` never writes, `applyInPlace` writes only when the text changed) and `BatchProcessor` (the one place concurrency lives); `applyAllSequential` already chains transformations over one file in memory — "the file is read once … and only the last output is a candidate for writing." Around it: `SourceFiles` (the policy walker), a `runner/` package (`MetadataAnalysisRunner`, `InMemoryMetadataCacheProvider` — a hash-and-path-keyed `MetadataProvider`), and per-generator coordination (`watch/WatchedRegeneration`, `ioc/IocRegeneration`, `entity/EntityRegenerationWatcher`). This is the shape the maintainer's "core runner that coordinates the builders" generalizes — and DEC-W003's promotion rule (the generator SPI moved out of devrig the same way) is the mechanism: the coordination becomes a building block, and each project's devrig composes it with its own generators.

next: Start T20: The coordination shape already exists — in devrig, private. `DevRig` is a facade over `AutomationEngine` (a registry…

### T21 — The provider seam and the cache decisions. `MetadataProvider` (jcodebuddy-meta) is the existing metadata SPI:…

detail: The provider seam and the cache decisions. `MetadataProvider` (jcodebuddy-meta) is the existing metadata SPI: `get(hash)`, `hasChanged(relPath, checksum)`, `listEntries()`, `listClasses()`, and `parse(relPath, bytes)` — the last a pure function that must not touch any cache (DEC-W008), because the no-cache path is the manual-mode and dependency-free-tooling fallback ("it works in a fresh checkout with no prior scan"). `IndexMetadataProvider` answers from `classes.json`; `InMemoryMetadataCacheProvider` is the in-memory shape. DEC-W006 (per-hash invalidation), DEC-W007 (the metadata model) and DEC-W009 (correlation data) frame the cache architecture, and DEC-W008's unbuilt phases — cache write-back (P1) and `get` falling back to `parse` (P1/P2) — are exactly the layers a joint facility would land. The facility's cache must layer on these decisions, not replace them: the disk/no-cache path stays the contract.

next: Start T21: The provider seam and the cache decisions. `MetadataProvider` (jcodebuddy-meta) is the existing metadata SPI:…

### T22 — `jcodebuddy-watch` — the daemon client: `FsMetaClient` (transport adapter), `FsMetaDaemonDiscovery`…

detail: `jcodebuddy-watch` — the daemon client: `FsMetaClient` (transport adapter), `FsMetaDaemonDiscovery` (`discoverAncestor` — deepest serving root, socket only from `roots.json`), `FsMetaDaemonWatch` (subscription policy; replay refusals become one overflow batch, never a silently skipped generation), `PathFilter` (wildmatch via `hr.hrg:gitignore`).

next: Start T22: `jcodebuddy-watch` — the daemon client: `FsMetaClient` (transport adapter), `FsMetaDaemonDiscovery`…

### T23 — `EntityBuildState` (Design B) — the incremental baseline as a daemon-generation marker…

detail: `EntityBuildState` (Design B) — the incremental baseline as a daemon-generation marker (`<module>/.jcodebuddy/cache/entity-build/run.json`), with server-side subfolder filtering. This is the pattern the fs-meta-backed listing follows: daemon for changes, published state for content identity.

next: Start T23: `EntityBuildState` (Design B) — the incremental baseline as a daemon-generation marker…

### T24 — One content identity — `ContentHash`/`Wyhash64` (AGENTS.md § 0.1), which is also the hash the fs-meta trio stores, so…

detail: One content identity — `ContentHash`/`Wyhash64` (AGENTS.md § 0.1), which is also the hash the fs-meta trio stores, so a trio-sourced listing plugs into the existing reuse checks without a second identity.

next: Start T24: One content identity — `ContentHash`/`Wyhash64` (AGENTS.md § 0.1), which is also the hash the fs-meta trio stores, so…

### T25 — The per-root socket is a change stream only. `FORMAT.socket.md` pins messages 0x01–0x16: `SUBSCRIBE` (with server-side…

detail: The per-root socket is a change stream only. `FORMAT.socket.md` pins messages 0x01–0x16: `SUBSCRIBE` (with server-side wildmatch include/exclude filters), replay from a generation, batches, git events, state, stage/app-batch frames, ping. There is no snapshot, list, match or query frame — HELLO capability bit 0 (snapshot) is clear and the doc says the snapshot message "is not specified yet". The control plane (`roots.json` + `daemon.sock`) is root management only.

next: Start T25: The per-root socket is a change stream only. `FORMAT.socket.md` pins messages 0x01–0x16: `SUBSCRIBE` (with server-side…

### T26 — The on-disk trio is readable by clients and sanctioned: `files.meta` (64-byte entries: mtime, nameHash, WyHash…

detail: The on-disk trio is readable by clients and sanctioned: `files.meta` (64-byte entries: mtime, nameHash, WyHash `contentHash`, size), `files.txt` (sorted names), `files.json`. From `FORMAT.socket.md`: "a client that wants the whole state for the first time reads `files.meta` / `files.txt` / `files.json` directly, or asks for a snapshot message that is not specified yet." Java reads it with `FsMetaPair.loadIfPresent(<root>/.fs-meta)`; the Bun client automates the composition as `namesForRoot` (trio baseline + replay; names only, no hashes, Bun/Node-only — the Java port has no equivalent helper).

next: Start T26: The on-disk trio is readable by clients and sanctioned: `files.meta` (64-byte entries: mtime, nameHash, WyHash…

### T27 — CLI queries exist off-socket: `fsmeta match/find/changed/reconcile` against the on-disk trio (wildmatch, `--since`,…

detail: CLI queries exist off-socket: `fsmeta match/find/changed/reconcile` against the on-disk trio (wildmatch, `--since`, `--json`) — usable as a subprocess, not a socket API.

next: Start T27: CLI queries exist off-socket: `fsmeta match/find/changed/reconcile` against the on-disk trio (wildmatch, `--since`,…

### T28 — Caveats: an `auto`-mode root that is asleep can have a stale trio until a subscriber wakes it — the correct client…

detail: Caveats: an `auto`-mode root that is asleep can have a stale trio until a subscriber wakes it — the correct client order is read trio → note its generation → subscribe from that generation (the wake scan arrives as the next batch); and retention bounds naive full replay (`batch-too-old`), so the trio bootstrap is not optional for a complete answer.

next: Start T28: Caveats: an `auto`-mode root that is asleep can have a stale trio until a subscriber wakes it — the correct client…

### T29 — No content query, by design — the daemon never carries file contents. That is fine: a decision that depends on bytes…

detail: No content query, by design — the daemon never carries file contents. That is fine: a decision that depends on bytes reads the bytes (DEC-041's ladder); fs-meta's role here is names + hashes + change deltas.

next: Start T29: No content query, by design — the daemon never carries file contents. That is fine: a decision that depends on bytes…

### T30 — Today JCodeBuddy uses the daemon exclusively as (a) a live change stream and (b) an on-disk fingerprint store…

detail: Today JCodeBuddy uses the daemon exclusively as (a) a live change stream and (b) an on-disk fingerprint store (`WatchedRegeneration` seeds in-memory fingerprints from `FsMetaPair.loadIfPresent`; `EntityBuildState` replays change sets). Nothing asks it for a file list or hashes — the generators walk. That is the gap this plan closes.

next: Start T30: Today JCodeBuddy uses the daemon exclusively as (a) a live change stream and (b) an on-disk fingerprint store…

### T31 — Each project builds its own devrig from JCodeBuddy building blocks — a project-specific set of generators, configured…

detail: Each project builds its own devrig from JCodeBuddy building blocks — a project-specific set of generators, configured from code and configs. devrig stays strictly private per project (AGENTS.md § 1.1); what is shared and promoted is the building blocks (DEC-W003's rule, with the generator SPI as the precedent).

next: Start T31: Each project builds its own devrig from JCodeBuddy building blocks — a project-specific set of generators, configured…

### T32 — Generators are building blocks, not a bunch of standalone tools. Most run in a single runtime — the project's devrig —…

detail: Generators are building blocks, not a bunch of standalone tools. Most run in a single runtime — the project's devrig — coordinated by a core runner (the promoted evolution of devrig's `DevRig`/`AutomationEngine`/`BatchProcessor`/`WatchedRegeneration` coordination). The runner owns and optimizes the joint file facility: caching (opt-in), batching, ordering, and the handoff of outputs between build steps.

next: Start T32: Generators are building blocks, not a bunch of standalone tools. Most run in a single runtime — the project's devrig —…

### T33 — The joint facility is one seam under every generator: listing, accessing, reading and writing files. All file access a…

detail: The joint facility is one seam under every generator: listing, accessing, reading and writing files. All file access a generator performs goes through it, so the runner sees every file a pass touches and can serve it from memory, batch it, or hand it to the next step.

next: Start T33: The joint facility is one seam under every generator: listing, accessing, reading and writing files. All file access a…

### T34 — fs-meta is the cooperation bus between tools. Batches and stages are fs-meta's general machinery about files in a…

detail: fs-meta is the cooperation bus between tools. Batches and stages are fs-meta's general machinery about files in a batch and the outputs produced; the runtime publishes what it produces through them, and non-JCodeBuddy tools cooperate over the same bus — a file-sync tool that copies compiled classes, a JS-based documentation tool that regenerates artifacts, a webview that reads metadata the generators wrote. The carriers exist today: the change stream (`webviewd`'s SSE is daemon-only), app-batch publication (`IncrementalBuildService` publishes compiled classes with WyHash identity), stages (`.fs-meta/build.json`), and the trio's published state. The facility is the in-runtime seam; fs-meta is the between-tools seam; they compose, and the facility never needs to know which external tools are listening.

next: Start T34: fs-meta is the cooperation bus between tools. Batches and stages are fs-meta's general machinery about files in a…

### T35 — `SourceStore` (`jcodebuddy-generator-core`, DEC-054): the joint facility — the runner's view of the tree for one…

detail: `SourceStore` (`jcodebuddy-generator-core`, DEC-054): the joint facility — the runner's view of the tree for one runtime session. `listSources()` applies one enumeration policy (the promoted `devrig/SourceFiles` rules: `target`/`.jcodebuddy`/`.git` exclusions, git wildmatch patterns, deterministic order) and is answered by the filesystem today, by the daemon's published state when one serves the root. `text(path)` / `read(path)` are cached for the session, keyed by path with the content hash as the validity token — the DEC-041 ladder (stat → hash → re-parse) decides reuse, `MetadataCache` supplies durable facts, `SourceReader` does the parsing it is already the only place for. Invalidation is hash-based within the session and generation-based across runs (the `EntityBuildState` marker pattern); change notification, when a host wants it, goes through the existing `Freshness` vocabulary — the store emits, it does not watch (`EngineHasNoWatcherTest` stays green).

next: Start T35: `SourceStore` (`jcodebuddy-generator-core`, DEC-054): the joint facility — the runner's view of the tree for one…

### T36 — The coordinated option lives on the facility: `IoMode.DISK` (the default — every read and write goes to disk exactly…

detail: The coordinated option lives on the facility: `IoMode.DISK` (the default — every read and write goes to disk exactly as today, bit-identical) and `IoMode.CACHED` (opt-in — reads are served from the session snapshot, and written output is recorded so the rest of the runtime — cooperative reconciliation, location collection, the write-compare, the next builder — consumes the producer's bytes instead of re-reading the file). The mode is the engine-visible `IoMode` (`hr.hrg.jcodebuddy.engine.codegen`) — the engine's pass types carry it and the engine cannot depend on the facility's module, so `SourceStore` adopts the enum rather than declaring a second. The runner configures the mode from code and configs (devrig's model); the engine's pass types (`ProjectContext`/`CodeContext`) carry it, and each generator keeps one CLI flag and one request field for its standalone use (the agent tools, `scripts/gen.js`), so the engine never guesses.

next: Start T36: The coordinated option lives on the facility: `IoMode.DISK` (the default — every read and write goes to disk exactly…

### T37 — Cached output is the runner's handoff: in `CACHED` mode a written artifact's bytes (path, content, WyHash) are…

detail: Cached output is the runner's handoff: in `CACHED` mode a written artifact's bytes (path, content, WyHash) are recorded in the facility at write time. Consumers in the same runtime take them from there; when the runner enables publication, they also flow out over fs-meta — app-batch (`APP_BATCH_*` with `StageFile.Identity`, the shape `IncrementalBuildService` already publishes for compiled classes) is the current carrier; batches and stages are the general machinery about files and outputs, and the facility does not bind to one frame. A later build step or a non-JCodeBuddy tool — a file-sync tool copying compiled classes, a JS documentation tool, a webview reading metadata — then reads the producer's exact bytes without waiting for, or racing, the disk write: that is the reliability and speed claim. The disk write still happens — generated output stays committed, IDE-navigable source (AGENTS.md § 1, DEC-026) and the durable record; the handoff is a layer over it, never a replacement.

next: Start T37: Cached output is the runner's handoff: in `CACHED` mode a written artifact's bytes (path, content, WyHash) are…

### T38 — The cache never fails a pass: in `CACHED` mode, any anomaly — a hash that no longer matches, a missing or corrupt…

detail: The cache never fails a pass: in `CACHED` mode, any anomaly — a hash that no longer matches, a missing or corrupt entry, a publication refusal — falls that operation back to the disk path and reports the fallback (the divergence/diagnostics line), the rule DEC-041 D7 already states for the fact cache: "a cache is an optimization and a broken one must not fail a pass." With the flag off, none of this code runs.

next: Start T38: The cache never fails a pass: in `CACHED` mode, any anomaly — a hash that no longer matches, a missing or corrupt…

### T39 — Runtime-scoped, runner-owned: the in-memory layer lives for the runner's session — most builders run in one runtime,…

detail: Runtime-scoped, runner-owned: the in-memory layer lives for the runner's session — most builders run in one runtime, and the session is where cross-builder reuse happens. The runner owns its lifetime and invalidation; the durable cross-run layer stays `MetadataCache` (facts, on disk) and `ClassIndex` (types). A machine-wide cross-process cache is explicitly not the goal: `SourceReader` resets the parser by necessity, `JavaSyntaxCheck`'s wholesale-clear javadoc already records why holding a whole tree's parsed sources alive is the wrong trade, and DEC-W008's pure `parse` — the no-cache path that works in a fresh checkout with no prior scan — stays the contract the cache layers over.

next: Start T39: Runtime-scoped, runner-owned: the in-memory layer lives for the runner's session — most builders run in one runtime,…

### T40 — The walk is the fallback, not the rule: a generator must work on a bare checkout with no daemon (the CLI's contract),…

detail: The walk is the fallback, not the rule: a generator must work on a bare checkout with no daemon (the CLI's contract), so `FileSourceLister` stays and the daemon-backed lister is an optimization that degrades to it — the same posture as `EntityBuildState` ("no daemon ⇒ `FULL` with a reason, never a claimed no-op").

next: Start T40: The walk is the fallback, not the rule: a generator must work on a bare checkout with no daemon (the CLI's contract),…

### T41 — Add the central lister to `jcodebuddy-generator-core` (DEC-054 — the coordination home; the engine keeps its pure read…

detail: Add the central lister to `jcodebuddy-generator-core` (DEC-054 — the coordination home; the engine keeps its pure read path): `SourceLister.javaFiles(root, patterns)` — the `devrig/SourceFiles` rules (exclusions, wildmatch via the published `hr.hrg:gitignore` artifact — no second matcher, deterministic order), general enough for a source root, a metadata directory and a generated-output directory (the three shapes `OrphanScan` walks).

next: Start T41: Add the central lister to `jcodebuddy-generator-core` (DEC-054 — the coordination home; the engine keeps its pure read…

### T42 — Port `scripts/lib/file-walk`'s test statements to Java as the shared statement of the rule (DEC-044's README names…

detail: Port `scripts/lib/file-walk`'s test statements to Java as the shared statement of the rule (DEC-044's README names them as exactly that), so the gitignore semantics are pinned once.

next: Start T42: Port `scripts/lib/file-walk`'s test statements to Java as the shared statement of the rule (DEC-044's README names…

### T43 — Migrate the scattered sites, one module at a time, starting with the cheapest: hipster-sql (`EntityDiscovery`,…

detail: Migrate the scattered sites, one module at a time, starting with the cheapest: hipster-sql (`EntityDiscovery`, `OrphanScan`), then hipster-ioc (`IocGeneration.javaFiles`), then hipster-entity (`EntityMetadataGenerator`, the validation CLIs' hand-kept skip lists — `EnumConstantOrderCli:204` is the worst offender). `devrig/SourceFiles` delegates to the promoted lister or is deleted when the last devrig caller moves.

next: Start T43: Migrate the scattered sites, one module at a time, starting with the cheapest: hipster-sql (`EntityDiscovery`,…

### T44 — Done means: every production `Files.walk` in the generators goes through the one lister; the exclusion/ordering rules…

detail: Done means: every production `Files.walk` in the generators goes through the one lister; the exclusion/ordering rules live in one place; a test proves two walkers that used to disagree now agree on the same tree; `WatcherBoundaryTest` and the module gates stay green.

next: Start T44: Done means: every production `Files.walk` in the generators goes through the one lister; the exclusion/ordering rules…

### T45 — Add the facility to `jcodebuddy-generator-core` (DEC-054): `SourceStore` with the four faces — `listSources()`,…

detail: Add the facility to `jcodebuddy-generator-core` (DEC-054): `SourceStore` with the four faces — `listSources()`, `access(path)` (resolve/policy), `read(path)` (path-keyed text + lazily-parsed `SourceReader.Read` — `FileMetadata` facts, the DEC-041 ladder as the reuse decision, `MetadataCache` as the durable backing) and `write(path, text)` — carrying the coordinated option (`IoMode.DISK` default, `IoMode.CACHED` opt-in) and the write-side recording: in `CACHED` mode a written artifact's bytes enter the facility at write time. The write face composes with the existing single write paths (`SourceSplicer`/`EntryPoint` for splices, whole-file writes for emitters) so every output the runner coordinates is recorded once, with its WyHash. `SourceReader`'s parse stays pure (DEC-W008): the cache is a layer over it. One facility instance per runtime session (per pass for standalone CLI runs), threaded through the components.

next: Start T45: Add the facility to `jcodebuddy-generator-core` (DEC-054): `SourceStore` with the four faces — `listSources()`,…

### T46 — Plumb the option: the runner building block configures the mode from code and configs (devrig's model); the engine's…

detail: Plumb the option: the runner building block configures the mode from code and configs (devrig's model); the engine's pass types (`ProjectContext` and friends) carry it; each generator exposes it as one CLI flag and one request field (naming is an open decision) for its standalone use, so the agent tools can set it too. Default off everywhere: with the flag off the facility is inert and every read/write is the disk path, bit-identical to today.

next: Start T46: Plumb the option: the runner building block configures the mode from code and configs (devrig's model); the engine's…

### T47 — Migrate hipster-sql first (smallest, and its reads are the most clearly duplicated): `EntityDiscovery` stops…

detail: Migrate hipster-sql first (smallest, and its reads are the most clearly duplicated): `EntityDiscovery` stops double-opening (the F3 marker check reads the store's text, not a second `Files.lines`); `CooperativePass` and `writeOrCompare` consult the store for the previous text instead of `Files.readString`; `EntityMetadataWriter` takes text from the store instead of its own read; in `CACHED` mode `writeOrCompare` and `CooperativePass` consume the written bytes from the store instead of re-reading the file.

next: Start T47: Migrate hipster-sql first (smallest, and its reads are the most clearly duplicated): `EntityDiscovery` stops…

### T48 — Migrate hipster-ioc second (the cheapest win per agent-1's survey): `IocGeneration.index` adopts…

detail: Migrate hipster-ioc second (the cheapest win per agent-1's survey): `IocGeneration.index` adopts `MetadataCache.consume` — cached entry when current, else parse and store — and `SourceSlice.read` takes text/hash from the store instead of re-reading and re-hashing per relation.

next: Start T48: Migrate hipster-ioc second (the cheapest win per agent-1's survey): `IocGeneration.index` adopts…

### T49 — Migrate hipster-entity third (largest): the pass snapshot replaces `reusedSourceByPath` + `ParsedUnit` as the single…

detail: Migrate hipster-entity third (largest): the pass snapshot replaces `reusedSourceByPath` + `ParsedUnit` as the single in-memory view; `CooperativeCodegen.reconcileMembers`, `MetadataLocations.readCandidate` and `ViewInterfaceGenerator` consult it; `EntityRulesValidator` stops re-parsing the tree the generation pass is about to parse (shared snapshot — ordering question below); `--check`'s tree copy stays (it compares two trees by construction).

next: Start T49: Migrate hipster-entity third (largest): the pass snapshot replaces `reusedSourceByPath` + `ParsedUnit` as the single…

### T50 — Done means: a measured pass — the `[parse-reuse]` line and the JMH benchmarks (`ReadPathJmhBenchmark`) — shows fewer…

detail: Done means: a measured pass — the `[parse-reuse]` line and the JMH benchmarks (`ReadPathJmhBenchmark`) — shows fewer reads/parses per file per pass with byte-identical output; every generator's existing tests pass unchanged (the facility is an optimization, never a semantic change); no test depends on a file being read twice; a test shows the facility serving both faces — a generator's written output recorded, and a later read in the same session served from it without a disk open. Plus the option's own evidence: with the flag off, a test pins the facility as inert (disk behavior unchanged); with the flag on, output is byte-identical; and a forced cache anomaly (a corrupted entry, a hash mismatch) falls back to the disk path, completes the pass, and reports the fallback.

next: Start T50: Done means: a measured pass — the `[parse-reuse]` line and the JMH benchmarks (`ReadPathJmhBenchmark`) — shows fewer…

### T51 — Add the composition helper to `jcodebuddy-generator-core` (DEC-054), composing `jcodebuddy-watch`'s client (the…

detail: Add the composition helper to `jcodebuddy-generator-core` (DEC-054), composing `jcodebuddy-watch`'s client (the published-library rule, DEC-W003): `FsMetaSourceSnapshot.currentNamesWithHashes(sourceRoot, include, exclude)` — `discoverAncestor` → `FsMetaPair.loadIfPresent(<servingRoot>/.fs-meta)` → `PathFilter` → subscribe from the trio's generation → apply batches until settled → the settled map (name → entry with `contentHash`). Returns `null` (never a partial list) when there is no daemon, no valid trio, or a replay refusal — the caller falls back to `FileSourceLister` and says why, exactly like `EntityBuildState.decide`.

next: Start T51: Add the composition helper to `jcodebuddy-generator-core` (DEC-054), composing `jcodebuddy-watch`'s client (the…

### T52 — Wire it into `SourceStore.listSources()`: when a daemon serves the root, the listing is the daemon's published state…

detail: Wire it into `SourceStore.listSources()`: when a daemon serves the root, the listing is the daemon's published state filtered to the module's source root (the same subfolder-filter pattern `FsMetaDaemonState.includePatterns` uses); the walk remains the documented no-daemon fallback.

next: Start T52: Wire it into `SourceStore.listSources()`: when a daemon serves the root, the listing is the daemon's published state…

### T53 — Keep `EntityBuildState`'s generation-marker decision as it is — the snapshot is for enumeration, the marker is for…

detail: Keep `EntityBuildState`'s generation-marker decision as it is — the snapshot is for enumeration, the marker is for incremental verdicts; they compose, neither replaces the other.

next: Start T53: Keep `EntityBuildState`'s generation-marker decision as it is — the snapshot is for enumeration, the marker is for…

### T54 — Done means: with a daemon serving the project root, a generation pass lists sources without walking (a test proves it…

detail: Done means: with a daemon serving the project root, a generation pass lists sources without walking (a test proves it — e.g. a tree made unreadable-by-walk but valid in the trio, or a counter on the lister); without a daemon, the same pass walks and produces the same model; `WatcherBoundaryTest` stays green (read-only trio use).

next: Start T54: Done means: with a daemon serving the project root, a generation pass lists sources without walking (a test proves it…

### T55 — The runner building block — `jcodebuddy-generator-core` (DEC-054 — done 2026-12-12): create the module and promote the…

detail: The runner building block — `jcodebuddy-generator-core` (DEC-054 — done 2026-12-12): create the module and promote the coordination shape into it — `GeneratorRunner`/`AutomationEngine`'s registry + deterministic execution, `BatchProcessor`'s concurrency, the policy walker (`SourceFiles`), facts (`SourceFacts`), the watch coordination (`WatchedRegeneration`/`StalenessWatch`) — per DEC-054's dependency-checked list; what stays in devrig is project-specific (§ 1.1: `IocRegeneration`, `EntityRegenerationWatcher`, the CLIs, `MetadataAnalysisRunner`). DEC-W003's precedent: the generator SPI moved out of devrig the same way, and moved again when the engine arrived. Each project's devrig composes its own generator set from the building blocks, configures the facility from code and configs, and hands it to every builder it coordinates. The runner is where the optimization lives: caching policy, batching, ordering, publication. The record's open sub-decisions settled at implementation: the serving half stayed as proposed (`MetadataAnalysisRunner` stays in devrig; `MetadataAnalysis`/`InMemoryMetadataCacheProvider` moved to `hr.hrg.jcodebuddy.generator.metadata`), the facade was promoted as `GeneratorRunner` (the name `DevRig` belongs to the private module), and the package was renamed with the module (`hr.hrg.jcodebuddy.generator`, `.watch`, `.metadata`).

next: Start T55: The runner building block — `jcodebuddy-generator-core` (DEC-054 — done 2026-12-12): create the module and promote the…

### T56 — Publication: when the runner enables it, a build step's written artifacts are offered over fs-meta — app-batch with…

detail: Publication: when the runner enables it, a build step's written artifacts are offered over fs-meta — app-batch with `StageFile.Identity(hash, size, mtimeNs)` is the current carrier (`IncrementalBuildService`'s precedent for compiled classes); stages (`.fs-meta/build.json` stage folders) for staged builds. Batches and stages are the general machinery about files in a batch and the outputs produced; the facility does not bind to one frame. No daemon ⇒ the in-process handoff only; the disk write is unaffected either way.

next: Start T56: Publication: when the runner enables it, a build step's written artifacts are offered over fs-meta — app-batch with…

### T57 — Consumption: a builder in the same runtime takes bytes from the facility — builder B reads builder A's output without…

detail: Consumption: a builder in the same runtime takes bytes from the facility — builder B reads builder A's output without a disk round-trip. External tools consume over fs-meta (the change stream, batches) — the file-sync tool that copies compiled classes, the JS documentation tool that regenerates artifacts, the webview that reads generated metadata. Any consumer that takes handoff bytes verifies the identity before trusting it — a hash that does not match falls back to the disk read and reports it, the same rule as every other cache read here. The consumer never waits on, or races, the producer's disk write: that is the point.

next: Start T57: Consumption: a builder in the same runtime takes bytes from the facility — builder B reads builder A's output without…

### T58 — Done means: a two-builder run in one runtime where builder B consumes builder A's output from the facility without…

detail: Done means: a two-builder run in one runtime where builder B consumes builder A's output from the facility without reading it from disk; a publication test against `fsmeta daemon` (the repo's existing pattern); the identity check proven (a tampered file falls back and is reported); and with the option off the run is exactly today's disk behavior.

next: Start T58: Done means: a two-builder run in one runtime where builder B consumes builder A's output from the facility without…

### T59 — Only if P2's trio-lag profile proves insufficient (an `auto`-mode root asleep between passes can have a trio that lags…

detail: Only if P2's trio-lag profile proves insufficient (an `auto`-mode root asleep between passes can have a trio that lags until a subscriber wakes it). The protocol already reserves the slot — HELLO capability bit 0, "the snapshot message is not specified yet" (`FORMAT.socket.md`). The addition would be a request frame carrying wildmatch include/exclude patterns, answered with the matching `(name, 64-byte entry)` pairs from the root's current state, between batches — a fs-meta-side protocol change (minor bump, clients updated together, per the fs-meta repo's own rules). Per AGENTS.md § 2, a need that lands in fs-meta is moved to fs-meta and recorded, not worked around in JCodeBuddy. This step is a decision point, not a commitment: P2 may well be enough.

next: Start T59: Only if P2's trio-lag profile proves insufficient (an `auto`-mode root asleep between passes can have a trio that lags…

### T60 — Package placement — `engine.source` (reading) vs a new `engine.store`. Proposal: `engine.source` for the store and…

detail: Package placement — `engine.source` (reading) vs a new `engine.store`. Proposal: `engine.source` for the store and lister (they are read-path concerns); facts stay in `engine.index`.

next: Start T60: Package placement — `engine.source` (reading) vs a new `engine.store`. Proposal: `engine.source` for the store and…

### T61 — Facility lifetime — per runtime session (the runner owns it; cross-builder reuse) vs per `render()` pass (the pure…

detail: Facility lifetime — per runtime session (the runner owns it; cross-builder reuse) vs per `render()` pass (the pure half of the generators) vs per CLI invocation (validation + generation together). Proposal: session-scoped for the devrig runtime; per-pass for standalone CLI runs (one facility threaded through the sub-passes).

next: Start T61: Facility lifetime — per runtime session (the runner owns it; cross-builder reuse) vs per `render()` pass (the pure…

### T62 — `EntityRulesValidator` sharing — it runs *before* generation in the same invocation (`generate` → `runValidation` at…

detail: `EntityRulesValidator` sharing — it runs *before* generation in the same invocation (`generate` → `runValidation` at `EntityMetadataGenerator:1649`); sharing the snapshot means the validator's parse is the generation's first parse. Needs a decision on ordering vs the `--validate=off|report|strict` modes.

next: Start T62: `EntityRulesValidator` sharing — it runs *before* generation in the same invocation (`generate` → `runValidation` at…

### T63 — hipster-sql and `ClassIndex` — hipster-sql's discovery is its own walk while hipster-ioc reads the index ("the…

detail: hipster-sql and `ClassIndex` — hipster-sql's discovery is its own walk while hipster-ioc reads the index ("the generator it serves parses nothing"). Whether hipster-sql should adopt `ClassIndex` rows as a discovery shortcut is a separate question this plan does not decide — the store serves both shapes.

next: Start T63: hipster-sql and `ClassIndex` — hipster-sql's discovery is its own walk while hipster-ioc reads the index ("the…

### T64 — Promotion of the shared writer helpers — `CooperativeCodegen`/`DivergenceReporter` live in the entity package but are…

detail: Promotion of the shared writer helpers — `CooperativeCodegen`/`DivergenceReporter` live in the entity package but are used by hipster-ioc (and hipster-sql has its own `CooperativePass` — the F6 decision). Where they land is F6's question; the source store should be placed so F6's answer does not have to move it twice.

next: Start T64: Promotion of the shared writer helpers — `CooperativeCodegen`/`DivergenceReporter` live in the entity package but are…

### T65 — The stray copy at the repository root — `hr/hrg/fsmeta/FsMetaDaemonClient.java` (663 lines, a copy of the fs-meta…

detail: The stray copy at the repository root — `hr/hrg/fsmeta/FsMetaDaemonClient.java` (663 lines, a copy of the fs-meta artifact's client) sits at the repo root, outside any module's source root, compiled by nothing. AGENTS.md § 2's consumption rule is "consume the artifacts or the checkout — never a copy". Flagged, not deleted; the owner decides.

next: Start T65: The stray copy at the repository root — `hr/hrg/fsmeta/FsMetaDaemonClient.java` (663 lines, a copy of the fs-meta…

### T66 — The option's name — proposal `--cache-io` for the CLI flag (the repo's flag vocabulary is descriptive and short:…

detail: The option's name — proposal `--cache-io` for the CLI flag (the repo's flag vocabulary is descriptive and short: `--incremental`, `--force`, `--prune-metadata`); the name should say "cached file access", not "source cache" — the option covers outputs too. In the runner it is a configuration knob from code and configs, not a flag.

next: Start T66: The option's name — proposal `--cache-io` for the CLI flag (the repo's flag vocabulary is descriptive and short:…

### T67 — Publication posture in `CACHED` mode — proposal: the app-batch publication happens only when a daemon serves the root…

detail: Publication posture in `CACHED` mode — proposal: the app-batch publication happens only when a daemon serves the root (the same posture as P2's listing and `EntityBuildState`); no daemon ⇒ in-process handoff only. Publishing unconditionally would make the generator's behavior depend on a host service the CLI does not require.

next: Start T67: Publication posture in `CACHED` mode — proposal: the app-batch publication happens only when a daemon serves the root…

### T68 — Where the runner lives — decided 2026-12-12: a new published module `jcodebuddy/jcodebuddy-generator-core` (DEC-054 —…

detail: Where the runner lives — decided 2026-12-12: a new published module `jcodebuddy/jcodebuddy-generator-core` (DEC-054 — implemented 2026-12-12, Trial; the maintainer's choice from this decision). The remaining sub-decisions were named in the record and settled at implementation: the serving half, the facade's name (`GeneratorRunner`), the package (`hr.hrg.jcodebuddy.generator`).

next: Start T68: Where the runner lives — decided 2026-12-12: a new published module `jcodebuddy/jcodebuddy-generator-core` (DEC-054 —…

### T69 — How the write face composes — route writes through the existing single write paths (`SourceSplicer`/`EntryPoint` for…

detail: How the write face composes — route writes through the existing single write paths (`SourceSplicer`/`EntryPoint` for splices; whole-file writes for emitters) or alongside them; the requirement is that every output the runner coordinates is recorded once, with its WyHash.

next: Start T69: How the write face composes — route writes through the existing single write paths (`SourceSplicer`/`EntryPoint` for…

### T70 — Relationship to the DEC-W008/W006/W009 series — the facility's write side is exactly DEC-W008's unbuilt P1 (cache…

detail: Relationship to the DEC-W008/W006/W009 series — the facility's write side is exactly DEC-W008's unbuilt P1 (cache write-back), and DISK mode is its no-cache contract. Proposal: land the facility as that decision's P1/P2 implementation rather than a parallel mechanism, and record it in the DEC series.

next: Start T70: Relationship to the DEC-W008/W006/W009 series — the facility's write side is exactly DEC-W008's unbuilt P1 (cache…

### T71 — Each step lands with its own tests and the module gates; the full suite (`bun scripts/mvn-jdk25.js`) is on request…

detail: Each step lands with its own tests and the module gates; the full suite (`bun scripts/mvn-jdk25.js`) is on request only and is recorded as not run when it was not.
accepts:
- Each step lands with its own tests and the module gates; the full suite (`bun scripts/mvn-jdk25.js`)

next: Start T71: Each step lands with its own tests and the module gates; the full suite (`bun scripts/mvn-jdk25.js`) is on request…

### T72 — P1's evidence is measured, not asserted: the `[parse-reuse]` counters and the read-path JMH benchmark before/after,…

detail: P1's evidence is measured, not asserted: the `[parse-reuse]` counters and the read-path JMH benchmark before/after, with byte-identical generator output.

next: Start T72: P1's evidence is measured, not asserted: the `[parse-reuse]` counters and the read-path JMH benchmark before/after,…

### T73 — P2's evidence is a live-daemon test (the repo already has the pattern: `FsMetaClientDaemonTest`,…

detail: P2's evidence is a live-daemon test (the repo already has the pattern: `FsMetaClientDaemonTest`, `EntityBuildStateDaemonTest`, `WatchedRegenerationDaemonTest` run against `fsmeta daemon`) plus the no-daemon fallback test.

next: Start T73: P2's evidence is a live-daemon test (the repo already has the pattern: `FsMetaClientDaemonTest`,…

### T74 — P1/P3's fallback evidence is a forced-anomaly test: a corrupted cache entry or a mismatched identity must fall back to…

detail: P1/P3's fallback evidence is a forced-anomaly test: a corrupted cache entry or a mismatched identity must fall back to the disk path, complete the pass, and report the fallback — and a run with the option off must be bit-identical to today (the facility inert). P3's evidence is a two-builder single-runtime run (builder B consumes builder A's output from the facility without a disk read) plus a publication test against `fsmeta daemon` with the identity check proven.

next: Start T74: P1/P3's fallback evidence is a forced-anomaly test: a corrupted cache entry or a mismatched identity must fall back to…

### T75 — The boundary tests that must stay green throughout: `WatcherBoundaryTest` (no production writer, no `WatchService`),…

detail: The boundary tests that must stay green throughout: `WatcherBoundaryTest` (no production writer, no `WatchService`), `EngineHasNoWatcherTest` (the engine takes no watcher), `DependencyBoundaryTest`.

next: Start T75: The boundary tests that must stay green throughout: `WatcherBoundaryTest` (no production writer, no `WatchService`),…

## All tasks done
goal: Implement the plan for central-source-access-for-the-code-generators
accepts:
- the verification note is recorded in the plan — `node -e "process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)"`
- the commit the note cites as T1's captured output exists — `git -C . log --oneline -1 5d0a758`
done:
open:
decisions:
evidence:
next: none — every task is done

## Open questions
- [ ] Q1 scripts/lib/file-walk/README.md:46-53 still says the Java counterpart is "deliberately not implemented yet" — stale since SourceLister landed (f3ec1a4); one-line fix, deferred out of T1's read-only scope — needs human
- [ ] Q2 dangling @see SourceFiles#findJavaFiles at AutomationEngine.java:100 — class deleted in f3ec1a4; one-line fix, deferred out of T1's read-only scope
- [ ] Q3 the plan's status line ("one step has landed — P3 … the rest is ahead") predates the P0 and P1-step-1 landings; DEC-055 carries the current status — maintainer wording to update — needs human

## Decisions

<!-- state:begin -->
```json
{
  "schema": 1,
  "tasks": [
    {
      "id": "T1",
      "title": "Three independent surveys plus a first-hand pass over `hipster-sql` and the scripts side. Facts below are cited to the…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T2",
      "title": "`EntityDiscovery.discover` (hipster-sql, `read/EntityDiscovery.java:104`)",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T3",
      "title": "`OrphanScan` (hipster-sql, `orphans/OrphanScan.java:193,221`)",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T4",
      "title": "`EntityMetadataGenerator.generateInternal` (hipster-entity, `:2325`)",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T5",
      "title": "`EntityRulesValidator.validate` (hipster-entity, `validation/:113`)",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T6",
      "title": "`EnumConstantOrderCli` (hipster-entity, `validation/:199`)",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T7",
      "title": "`EnumCompactionCli`, `UnifiedDiff` (hipster-entity, `validation/:138,146,168`)",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T8",
      "title": "`IocGeneration.javaFiles` (hipster-ioc, `:279`)",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T9",
      "title": "`SourceFiles.findJavaFiles` (devrig, `automation/SourceFiles.java:59`)",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T10",
      "title": "`MetadataCache` / `Staleness` (engine, `index/:263,164`)",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T11",
      "title": "`ProjectIndexer` (jcodebuddy-compile-plan, `:1030`)",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T12",
      "title": "hipster-sql — one pass opens each source file twice (`EntityDiscovery.read`: `Files.lines` first line for the F3…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T13",
      "title": "hipster-entity — the walk keeps text in `ParsedUnit`/`reusedSourceByPath` for the pass (`:1824,:2306`), but everything…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T14",
      "title": "hipster-ioc — no cache at all: `IocGeneration.index` (`:168-188`) re-reads and re-parses the whole tree every run even…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T15",
      "title": "`SourceReader` — the declared single read entry point (`engine/source/SourceReader.java`): `read(Path)`,…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T16",
      "title": "The DEC-041 fact layer — `FileMetadata` (per-file facts + checksum + ranges; \"no source text is stored\"),…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T17",
      "title": "`ClassIndex` / `classes.json` — the per-type model: one row per FQN (path, kind, modifiers, line, size, WyHash…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T18",
      "title": "`Freshness` (`engine/fresh/`) — a ready-made change-notification vocabulary (`ChangeKind`, affected rows,…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T19",
      "title": "The generator-facing SPI — `ProjectGenerator`/`ProjectContext`/`TypeResolver`/`TypeDefinition` (\"metadata in, code…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T20",
      "title": "The coordination shape already exists — in devrig, private. `DevRig` is a facade over `AutomationEngine` (a registry…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T21",
      "title": "The provider seam and the cache decisions. `MetadataProvider` (jcodebuddy-meta) is the existing metadata SPI:…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T22",
      "title": "`jcodebuddy-watch` — the daemon client: `FsMetaClient` (transport adapter), `FsMetaDaemonDiscovery`…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T23",
      "title": "`EntityBuildState` (Design B) — the incremental baseline as a daemon-generation marker…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T24",
      "title": "One content identity — `ContentHash`/`Wyhash64` (AGENTS.md § 0.1), which is also the hash the fs-meta trio stores, so…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T25",
      "title": "The per-root socket is a change stream only. `FORMAT.socket.md` pins messages 0x01–0x16: `SUBSCRIBE` (with server-side…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T26",
      "title": "The on-disk trio is readable by clients and sanctioned: `files.meta` (64-byte entries: mtime, nameHash, WyHash…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T27",
      "title": "CLI queries exist off-socket: `fsmeta match/find/changed/reconcile` against the on-disk trio (wildmatch, `--since`,…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T28",
      "title": "Caveats: an `auto`-mode root that is asleep can have a stale trio until a subscriber wakes it — the correct client…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T29",
      "title": "No content query, by design — the daemon never carries file contents. That is fine: a decision that depends on bytes…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T30",
      "title": "Today JCodeBuddy uses the daemon exclusively as (a) a live change stream and (b) an on-disk fingerprint store…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T31",
      "title": "Each project builds its own devrig from JCodeBuddy building blocks — a project-specific set of generators, configured…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T32",
      "title": "Generators are building blocks, not a bunch of standalone tools. Most run in a single runtime — the project's devrig —…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T33",
      "title": "The joint facility is one seam under every generator: listing, accessing, reading and writing files. All file access a…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T34",
      "title": "fs-meta is the cooperation bus between tools. Batches and stages are fs-meta's general machinery about files in a…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T35",
      "title": "`SourceStore` (`jcodebuddy-generator-core`, DEC-054): the joint facility — the runner's view of the tree for one…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T36",
      "title": "The coordinated option lives on the facility: `IoMode.DISK` (the default — every read and write goes to disk exactly…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T37",
      "title": "Cached output is the runner's handoff: in `CACHED` mode a written artifact's bytes (path, content, WyHash) are…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T38",
      "title": "The cache never fails a pass: in `CACHED` mode, any anomaly — a hash that no longer matches, a missing or corrupt…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T39",
      "title": "Runtime-scoped, runner-owned: the in-memory layer lives for the runner's session — most builders run in one runtime,…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T40",
      "title": "The walk is the fallback, not the rule: a generator must work on a bare checkout with no daemon (the CLI's contract),…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T41",
      "title": "Add the central lister to `jcodebuddy-generator-core` (DEC-054 — the coordination home; the engine keeps its pure read…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T42",
      "title": "Port `scripts/lib/file-walk`'s test statements to Java as the shared statement of the rule (DEC-044's README names…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T43",
      "title": "Migrate the scattered sites, one module at a time, starting with the cheapest: hipster-sql (`EntityDiscovery`,…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T44",
      "title": "Done means: every production `Files.walk` in the generators goes through the one lister; the exclusion/ordering rules…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T45",
      "title": "Add the facility to `jcodebuddy-generator-core` (DEC-054): `SourceStore` with the four faces — `listSources()`,…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T46",
      "title": "Plumb the option: the runner building block configures the mode from code and configs (devrig's model); the engine's…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T47",
      "title": "Migrate hipster-sql first (smallest, and its reads are the most clearly duplicated): `EntityDiscovery` stops…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T48",
      "title": "Migrate hipster-ioc second (the cheapest win per agent-1's survey): `IocGeneration.index` adopts…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T49",
      "title": "Migrate hipster-entity third (largest): the pass snapshot replaces `reusedSourceByPath` + `ParsedUnit` as the single…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T50",
      "title": "Done means: a measured pass — the `[parse-reuse]` line and the JMH benchmarks (`ReadPathJmhBenchmark`) — shows fewer…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T51",
      "title": "Add the composition helper to `jcodebuddy-generator-core` (DEC-054), composing `jcodebuddy-watch`'s client (the…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T52",
      "title": "Wire it into `SourceStore.listSources()`: when a daemon serves the root, the listing is the daemon's published state…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T53",
      "title": "Keep `EntityBuildState`'s generation-marker decision as it is — the snapshot is for enumeration, the marker is for…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T54",
      "title": "Done means: with a daemon serving the project root, a generation pass lists sources without walking (a test proves it…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T55",
      "title": "The runner building block — `jcodebuddy-generator-core` (DEC-054 — done 2026-12-12): create the module and promote the…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T56",
      "title": "Publication: when the runner enables it, a build step's written artifacts are offered over fs-meta — app-batch with…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T57",
      "title": "Consumption: a builder in the same runtime takes bytes from the facility — builder B reads builder A's output without…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T58",
      "title": "Done means: a two-builder run in one runtime where builder B consumes builder A's output from the facility without…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T59",
      "title": "Only if P2's trio-lag profile proves insufficient (an `auto`-mode root asleep between passes can have a trio that lags…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T60",
      "title": "Package placement — `engine.source` (reading) vs a new `engine.store`. Proposal: `engine.source` for the store and…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T61",
      "title": "Facility lifetime — per runtime session (the runner owns it; cross-builder reuse) vs per `render()` pass (the pure…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T62",
      "title": "`EntityRulesValidator` sharing — it runs *before* generation in the same invocation (`generate` → `runValidation` at…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T63",
      "title": "hipster-sql and `ClassIndex` — hipster-sql's discovery is its own walk while hipster-ioc reads the index (\"the…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T64",
      "title": "Promotion of the shared writer helpers — `CooperativeCodegen`/`DivergenceReporter` live in the entity package but are…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T65",
      "title": "The stray copy at the repository root — `hr/hrg/fsmeta/FsMetaDaemonClient.java` (663 lines, a copy of the fs-meta…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T66",
      "title": "The option's name — proposal `--cache-io` for the CLI flag (the repo's flag vocabulary is descriptive and short:…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T67",
      "title": "Publication posture in `CACHED` mode — proposal: the app-batch publication happens only when a daemon serves the root…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T68",
      "title": "Where the runner lives — decided 2026-12-12: a new published module `jcodebuddy/jcodebuddy-generator-core` (DEC-054 —…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T69",
      "title": "How the write face composes — route writes through the existing single write paths (`SourceSplicer`/`EntryPoint` for…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T70",
      "title": "Relationship to the DEC-W008/W006/W009 series — the facility's write side is exactly DEC-W008's unbuilt P1 (cache…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T71",
      "title": "Each step lands with its own tests and the module gates; the full suite (`bun scripts/mvn-jdk25.js`) is on request…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T72",
      "title": "P1's evidence is measured, not asserted: the `[parse-reuse]` counters and the read-path JMH benchmark before/after,…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T73",
      "title": "P2's evidence is a live-daemon test (the repo already has the pattern: `FsMetaClientDaemonTest`,…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T74",
      "title": "P1/P3's fallback evidence is a forced-anomaly test: a corrupted cache entry or a mismatched identity must fall back to…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    },
    {
      "id": "T75",
      "title": "The boundary tests that must stay green throughout: `WatcherBoundaryTest` (no production writer, no `WatchService`),…",
      "state": "done",
      "verified": true,
      "at": "2026-12-13"
    }
  ],
  "current": {
    "id": null,
    "goal": "Implement the plan for central-source-access-for-the-code-generators",
    "accepts": [
      "the verification note is recorded in the plan — `node -e \"process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)\"`",
      "the commit the note cites as T1's captured output exists — `git -C . log --oneline -1 5d0a758`"
    ],
    "done": [],
    "open": [],
    "decisions": [],
    "evidence": [],
    "next": "none — every task is done"
  }
}
```
<!-- state:end -->
