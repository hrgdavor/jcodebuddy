# Progress — Central source access for the code generators
schema: 1
updated: 2026-12-13T08:27:04+01:00   revision: 1   sha256:

## Tasks
- [>] T1 Add the central source lister SourceLister.javaFiles(root, patterns) to jcodebuddy-generator-core — doing
- [ ] T2 Port scripts/lib/file-walk's test statements to Java as the shared statement of the gitignore rule
- [ ] T3 Migrate scattered Files.walk sites to the one lister module by module: hipster-sql, hipster-ioc, hipster-entity
- [ ] T4 P0 done: every production Files.walk goes through the one lister; rules in one place; boundary tests and gates green
- [ ] T5 Add SourceStore with the four faces (listSources, access, read, write) and the coordinated IoMode option
- [ ] T6 Plumb the --cache-io option: runner config, engine pass types, one CLI flag and request field per generator
- [ ] T7 Migrate hipster-sql to the store: EntityDiscovery, CooperativePass, writeOrCompare, EntityMetadataWriter
- [ ] T8 Migrate hipster-ioc: IocGeneration.index adopts MetadataCache.consume; SourceSlice.read reads from the store
- [ ] T9 Migrate hipster-entity: a shared pass snapshot replaces reusedSourceByPath and ParsedUnit across the generators
- [ ] T10 P1 done: measured fewer reads/parses per pass, byte-identical output, inert-by-default and fallback evidence
- [ ] T11 Add FsMetaSourceSnapshot.currentNamesWithHashes composing jcodebuddy-watch's daemon client
- [ ] T12 Wire the daemon snapshot into SourceStore.listSources() with FileSourceLister as the no-daemon fallback
- [ ] T13 Keep EntityBuildState's generation-marker decision unchanged: enumeration and incremental verdicts compose
- [ ] T14 P2 done: daemon-served listing without walking; no-daemon fallback produces the same model; boundary test green
- [~] T15 Runner building block in jcodebuddy-generator-core: GeneratorRunner, AutomationEngine, BatchProcessor — claimed done (DEC-054, 2026-12-12)
- [ ] T16 Publication: build-step written artifacts offered over fs-meta (app-batch, stages) when the runner enables it
- [ ] T17 Consumption: builder B takes builder A's output bytes from the facility; external tools consume over fs-meta
- [ ] T18 P3 done: two-builder handoff without disk read; publication test; identity check proven; option-off bit-identical
- [!] T19 Conditional fs-meta snapshot/query frame (HELLO capability bit 0) — blocked: conditional on P2's trio-lag evidence

## T1 — current task
goal: Add SourceLister.javaFiles(root, patterns) to jcodebuddy-generator-core with the promoted devrig/SourceFiles rules.
accepts:
- bun scripts/mvn-fast.js --fast
done:
open:
- Implement SourceLister.javaFiles(root, patterns) in jcodebuddy-generator-core with the devrig/SourceFiles exclusions, wildmatch via hr.hrg:gitignore, and deterministic order.
decisions:
- D1 — the lister is added to jcodebuddy-generator-core, package hr.hrg.jcodebuddy.generator (DEC-054).
evidence:
next: implement SourceLister.javaFiles in jcodebuddy-generator-core.

## Task details
### T1 — Add the central source lister SourceLister.javaFiles(root, patterns) to jcodebuddy-generator-core
detail: Add the central lister to jcodebuddy-generator-core (DEC-054 — the coordination home; the engine keeps its pure read path): SourceLister.javaFiles(root, patterns) — the devrig/SourceFiles rules (exclusions, wildmatch via the published hr.hrg:gitignore artifact — no second matcher, deterministic order), general enough for a source root, a metadata directory and a generated-output directory (the three shapes OrphanScan walks).
accepts:
- bun scripts/mvn-fast.js --fast

### T2 — Port scripts/lib/file-walk's test statements to Java as the shared statement of the gitignore rule
detail: Port scripts/lib/file-walk's test statements to Java as the shared statement of the rule (DEC-044's README names them as exactly that), so the gitignore semantics are pinned once.
accepts:
- bun scripts/mvn-fast.js --fast

### T3 — Migrate scattered Files.walk sites to the one lister module by module: hipster-sql, hipster-ioc, hipster-entity
detail: Migrate the scattered sites, one module at a time, starting with the cheapest: hipster-sql (EntityDiscovery, OrphanScan), then hipster-ioc (IocGeneration.javaFiles), then hipster-entity (EntityMetadataGenerator, the validation CLIs' hand-kept skip lists — EnumConstantOrderCli:204 is the worst offender). devrig/SourceFiles delegates to the promoted lister or is deleted when the last devrig caller moves.
accepts:
- bun scripts/mvn-fast.js --fast

### T4 — P0 done: every production Files.walk goes through the one lister; rules in one place; boundary tests and gates green
detail: Done means: every production Files.walk in the generators goes through the one lister; the exclusion/ordering rules live in one place; a test proves two walkers that used to disagree now agree on the same tree; WatcherBoundaryTest and the module gates stay green.
accepts:
- bun scripts/mvn-fast.js --fast --tests WatcherBoundaryTest

### T5 — Add SourceStore with the four faces (listSources, access, read, write) and the coordinated IoMode option
detail: Add the facility to jcodebuddy-generator-core (DEC-054): SourceStore with the four faces — listSources(), access(path) (resolve/policy), read(path) (path-keyed text + lazily-parsed SourceReader.Read + FileMetadata facts, the DEC-041 ladder as the reuse decision, MetadataCache as the durable backing) and write(path, text) — carrying the coordinated option (IoMode.DISK default, IoMode.CACHED opt-in) and the write-side recording: in CACHED mode a written artifact's bytes enter the facility at write time. The write face composes with the existing single write paths (SourceSplicer/EntryPoint for splices, whole-file writes for emitters) so every output the runner coordinates is recorded once, with its WyHash. SourceReader's parse stays pure (DEC-W008): the cache is a layer over it. One facility instance per runtime session (per pass for standalone CLI runs), threaded through the components.
accepts:
- bun scripts/mvn-fast.js --fast

### T6 — Plumb the --cache-io option: runner config, engine pass types, one CLI flag and request field per generator
detail: Plumb the option: the runner building block configures the mode from code and configs (devrig's model); the engine's pass types (ProjectContext and friends) carry it; each generator exposes it as one CLI flag and one request field (naming settled as --cache-io) for its standalone use, so the agent tools can set it too. Default off everywhere: with the flag off the facility is inert and every read/write is the disk path, bit-identical to today.
accepts:
- bun scripts/mvn-fast.js --fast

### T7 — Migrate hipster-sql to the store: EntityDiscovery, CooperativePass, writeOrCompare, EntityMetadataWriter
detail: Migrate hipster-sql first (smallest, and its reads are the most clearly duplicated): EntityDiscovery stops double-opening (the F3 marker check reads the store's text, not a second Files.lines); CooperativePass and writeOrCompare consult the store for the previous text instead of Files.readString; EntityMetadataWriter takes text from the store instead of its own read; in CACHED mode writeOrCompare and CooperativePass consume the written bytes from the store instead of re-reading the file.
accepts:
- bun scripts/mvn-fast.js --fast

### T8 — Migrate hipster-ioc: IocGeneration.index adopts MetadataCache.consume; SourceSlice.read reads from the store
detail: Migrate hipster-ioc second (the cheapest win per agent-1's survey): IocGeneration.index adopts MetadataCache.consume — cached entry when current, else parse and store — and SourceSlice.read takes text/hash from the store instead of re-reading and re-hashing per relation.
accepts:
- bun scripts/mvn-fast.js --fast

### T9 — Migrate hipster-entity: a shared pass snapshot replaces reusedSourceByPath and ParsedUnit across the generators
detail: Migrate hipster-entity third (largest): the pass snapshot replaces reusedSourceByPath + ParsedUnit as the single in-memory view; CooperativeCodegen.reconcileMembers, MetadataLocations.readCandidate and ViewInterfaceGenerator consult it; EntityRulesValidator stops re-parsing the tree the generation pass is about to parse (shared snapshot — context-scoped per the settled decision); --check's tree copy stays (it compares two trees by construction).
accepts:
- bun scripts/mvn-fast.js --fast

### T10 — P1 done: measured fewer reads/parses per pass, byte-identical output, inert-by-default and fallback evidence
detail: Done means: a measured pass — the [parse-reuse] line and the JMH benchmarks (ReadPathJmhBenchmark) — shows fewer reads/parses per file per pass with byte-identical output; every generator's existing tests pass unchanged (the facility is an optimization, never a semantic change); no test depends on a file being read twice; a test shows the facility serving both faces — a generator's written output recorded, and a later read in the same session served from it without a disk open. Plus the option's own evidence: with the flag off, a test pins the facility as inert (disk behavior unchanged); with the flag on, output is byte-identical; and a forced cache anomaly (a corrupted entry, a hash mismatch) falls back to the disk path, completes the pass, and reports the fallback.
accepts:
- bun scripts/mvn-fast.js --fast

### T11 — Add FsMetaSourceSnapshot.currentNamesWithHashes composing jcodebuddy-watch's daemon client
detail: Add the composition helper to jcodebuddy-generator-core (DEC-054), composing jcodebuddy-watch's client (the published-library rule, DEC-W003): FsMetaSourceSnapshot.currentNamesWithHashes(sourceRoot, include, exclude) — discoverAncestor → FsMetaPair.loadIfPresent(<servingRoot>/.fs-meta) → PathFilter → subscribe from the trio's generation → apply batches until settled → the settled map (name → entry with contentHash). Returns null (never a partial list) when there is no daemon, no valid trio, or a replay refusal — the caller falls back to FileSourceLister and says why, exactly like EntityBuildState.decide.
accepts:
- bun scripts/mvn-fast.js --fast

### T12 — Wire the daemon snapshot into SourceStore.listSources() with FileSourceLister as the no-daemon fallback
detail: Wire it into SourceStore.listSources(): when a daemon serves the root, the listing is the daemon's published state filtered to the module's source root (the same subfolder-filter pattern FsMetaDaemonState.includePatterns uses); the walk remains the documented no-daemon fallback.
accepts:
- bun scripts/mvn-fast.js --fast

### T13 — Keep EntityBuildState's generation-marker decision unchanged: enumeration and incremental verdicts compose
detail: Keep EntityBuildState's generation-marker decision as it is — the snapshot is for enumeration, the marker is for incremental verdicts; they compose, neither replaces the other.
accepts:
- bun scripts/mvn-fast.js --fast

### T14 — P2 done: daemon-served listing without walking; no-daemon fallback produces the same model; boundary test green
detail: Done means: with a daemon serving the project root, a generation pass lists sources without walking (a test proves it — e.g. a tree made unreadable-by-walk but valid in the trio, or a counter on the lister); without a daemon, the same pass walks and produces the same model; WatcherBoundaryTest stays green (read-only trio use).
accepts:
- bun scripts/mvn-fast.js --fast --tests WatcherBoundaryTest

### T15 — Runner building block in jcodebuddy-generator-core: GeneratorRunner, AutomationEngine, BatchProcessor
detail: The runner building block — jcodebuddy-generator-core (DEC-054 — done 2026-12-12): create the module and promote the coordination shape into it — GeneratorRunner/AutomationEngine's registry + deterministic execution, BatchProcessor's concurrency, the policy walker (SourceFiles), facts (SourceFacts), the watch coordination (WatchedRegeneration/StalenessWatch) — per DEC-054's dependency-checked list; what stays in devrig is project-specific (IocRegeneration, EntityRegenerationWatcher, the CLIs, MetadataAnalysisRunner). Each project's devrig composes its own generator set from the building blocks, configures the facility from code and configs, and hands it to every builder it coordinates. The runner is where the optimization lives: caching policy, batching, ordering, publication. Settled at implementation: MetadataAnalysisRunner stays in devrig; MetadataAnalysis/InMemoryMetadataCacheProvider moved to hr.hrg.jcodebuddy.generator.metadata; the facade was promoted as GeneratorRunner (the name DevRig belongs to the private module); the package was renamed with the module (hr.hrg.jcodebuddy.generator, .watch, .metadata).
accepts:
- bun scripts/mvn-fast.js --fast

### T16 — Publication: build-step written artifacts offered over fs-meta (app-batch, stages) when the runner enables it
detail: Publication: when the runner enables it, a build step's written artifacts are offered over fs-meta — app-batch with StageFile.Identity(hash, size, mtimeNs) is the current carrier (IncrementalBuildService's precedent for compiled classes); stages (.fs-meta/build.json stage folders) for staged builds. Batches and stages are the general machinery about files in a batch and the outputs produced; the facility does not bind to one frame. No daemon means the in-process handoff only; the disk write is unaffected either way.
accepts:
- bun scripts/mvn-fast.js --fast

### T17 — Consumption: builder B takes builder A's output bytes from the facility; external tools consume over fs-meta
detail: Consumption: a builder in the same runtime takes bytes from the facility — builder B reads builder A's output without a disk round-trip. External tools consume over fs-meta (the change stream, batches) — the file-sync tool that copies compiled classes, the JS documentation tool that regenerates artifacts, the webview that reads generated metadata. Any consumer that takes handoff bytes verifies the identity before trusting it — a hash that does not match falls back to the disk read and reports it. The consumer never waits on, or races, the producer's disk write: that is the point.
accepts:
- bun scripts/mvn-fast.js --fast

### T18 — P3 done: two-builder handoff without disk read; publication test; identity check proven; option-off bit-identical
detail: Done means: a two-builder run in one runtime where builder B consumes builder A's output from the facility without reading it from disk; a publication test against fsmeta daemon (the repo's existing pattern); the identity check proven (a tampered file falls back and is reported); and with the option off the run is exactly today's disk behavior.
accepts:
- bun scripts/mvn-fast.js --fast

### T19 — Conditional fs-meta snapshot/query frame (HELLO capability bit 0)
detail: Only if P2's trio-lag profile proves insufficient (an auto-mode root asleep between passes can have a trio that lags until a subscriber wakes it). The protocol already reserves the slot — HELLO capability bit 0, "the snapshot message is not specified yet" (FORMAT.socket.md). The addition would be a request frame carrying wildmatch include/exclude patterns, answered with the matching (name, 64-byte entry) pairs from the root's current state, between batches — a fs-meta-side protocol change (minor bump, clients updated together, per the fs-meta repo's own rules). Per AGENTS.md, a need that lands in fs-meta is moved to fs-meta and recorded, not worked around in JCodeBuddy. This step is a decision point, not a commitment: P2 may well be enough.
accepts: unknown — no acceptance check supplied

## Open questions
- [ ] Q1 Should hipster-sql adopt ClassIndex rows as a discovery shortcut, or keep its own walk? (plan open decision #4) — needs human
- [ ] Q2 Where do the shared writer helpers land — CooperativeCodegen/DivergenceReporter (entity package, used by hipster-ioc) and hipster-sql's CooperativePass? (plan open decision #5, F6) — needs human
- [ ] Q3 What should happen to the stray root copy hr/hrg/fsmeta/FsMetaDaemonClient.java (663 lines, outside any source root, compiled by nothing)? (plan open decision #6) — needs human
- [ ] Q4 Which command runs the fs-meta daemon tests (FsMetaClientDaemonTest, EntityBuildStateDaemonTest, WatchedRegenerationDaemonTest) against a live fsmeta daemon, for the P2/P3 listing and publication evidence? — needs human
- [ ] Q5 Which command produces P1's measured parse-reuse / read-path JMH evidence (ReadPathJmhBenchmark before/after)? — needs human
- [ ] Q6 T19 supplies no acceptance check and is conditional on P2's trio-lag profile; what is the check, if and when it lands? — needs human

## Decisions
- D1 Facility lives in jcodebuddy-generator-core, package hr.hrg.jcodebuddy.generator — because DEC-054 settled the placement, superseding the engine.source proposal — 2026-12-12
- D2 Reading-path default is IoMode.DISK with CACHED opt-in — because a cache that may be buggy must never be the only way a pass completes, and output stays bit-identical until a generator opts in — 2026-12-12
- D3 Facility lifetime is session-scoped for the devrig runtime and per-pass for standalone CLI runs — because the hash-keyed cache keeps a session instance correct under the watcher's regeneration — 2026-12-12
- D4 EntityRulesValidator sharing is context-scoped: the generation pass shares its snapshot, the --validate modes stay independent — because the two contexts never share a snapshot lifecycle — 2026-12-12
- D5 The option is named --cache-io (one CLI flag plus matching request field) — because the name must say cached file access, not source cache; the option covers outputs too — 2026-12-12
- D6 Publication is opt-in, rides the mode flag, and happens only when a daemon serves the root — because publishing unconditionally would make generator behavior depend on a host service the CLI does not require — 2026-12-12
- D7 The write face composes through the existing single write paths (SourceSplicer/EntryPoint for splices, whole-file writes for emitters) — because every coordinated output must be recorded once with its WyHash — 2026-12-12
- D8 The facility lands as DEC-W008's P1/P2 implementation in a new DEC cross-referencing W008/W006/W009 — because DISK mode is the no-cache contract and a parallel mechanism would duplicate it — 2026-12-12