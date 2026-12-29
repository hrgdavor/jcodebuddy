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
>
> **T19 re-verified the generator-facing SPI bullet of §3 (2026-12-13).** Every claim holds against the
> landed tree. The four types live in `jcodebuddy-core` — `ProjectGenerator` and `ProjectContext` in
> `hr.hrg.jcodebuddy.engine.codegen`, `TypeResolver` and `TypeDefinition` in `hr.hrg.jcodebuddy.engine.query`
> (the step 3.0i promotion AGENTS.md § 1.1 records; the bullet names no module, and these types have moved
> twice since the survey began — out of `devrig`, then into the engine). "Metadata in, code out" is verbatim
> at `ProjectGenerator.java:6`, and the interface contract backs the framing: `generate` returns and never
> writes, and `ProjectGenerator` deliberately does not extend `CodeGenerator` — the javadoc's own words for
> the split are "the two are not shades of one thing" (`ProjectGenerator.java:8`). The
> `IndexTypeResolver` quote is verbatim at `IndexTypeResolver.java:20-21`, and the behaviour holds on reading
> the file, not just the javadoc: its only imports are `engine.index` and `java.util`, `resolve` delegates to
> `MetadataQuery.answer` and projects a `ClassRecord` row into a `TypeDefinition` — no `Files`, no parser, no
> classpath anywhere in its 140 lines.
> The cross-module seam holds and is wider than the bullet's "already imports" suggests:
> `CooperativeCodegen`/`DivergenceReporter` live in `hipster-entity-tooling` (package
> `hr.hrg.hipster.entity.tooling`), and hipster-ioc consumes them in four main files —
> `IocContextGenerator.java:3-4` imports both, `ContextReader.java:3` and `DependencyOrder.java:3` import
> `DivergenceReporter`, `IocGeneration.java:197-198` names it by FQN inline — plus one test
> (`IocContextGeneratorTest.java:3`), over a real reactor dependency (`hipster-ioc-tooling/pom.xml:34`).
> The bullet's forward half ("a source store lets the *pass* side feed those seams") is design intent with
> nothing in the tree to re-verify: `SourceStore` is still unbuilt (P1; DEC-055 open, per the T1 note above).
>
> **T20 re-verified the devrig coordination bullet of §3 (2026-12-13).** The bullet describes the
> pre-promotion split — the T1 note above already records that the coordination moved — and every element
> of it checks out against the landed tree, now in its published home. The mechanism claims are exact:
> `AutomationEngine` is an engine over a registry (`TransformationRegistry`, `AutomationEngine.java:41`) of
> named `Transformation`s — text in, text out (`transformation.apply(source)`, :318) — with reading and
> writing separate exactly as the bullet says: `apply` never writes (:66-82, javadoc :24-25), `applyInPlace`
> writes only when the text changed (:89-95, the `result.changed()` gate), and the engine has no thread
> pool — "Concurrency lives in the batch processor, which is the only thing that needs it" (javadoc
> :31-34) — confirmed from the other side: the `ExecutorService` is in `BatchProcessor` (:79, :104) and
> nowhere else. The `applyAllSequential` quote is verbatim at `AutomationEngine.java:131-132` ("The file is
> read once and the transformations are chained *in memory*; only the last output is a candidate for
> writing") and the body proves it (:149-168 — one `Read.of` per file, the chain in memory via `runChain`,
> a single write at the end, only when `writeInPlace` and the text differs). Where each named type lives
> today: `AutomationEngine`/`BatchProcessor`/`Transformation` (with `TransformationRegistry`, `SourceFacts`,
> `SourceLister`) and the promoted facade — `GeneratorRunner`; the name `DevRig` belongs to the private
> module — are published in `jcodebuddy-generator-core` (`hr.hrg.jcodebuddy.generator`, DEC-054); `DevRig`
> and `SourceFiles` are gone from the tracked tree (`DevRig` survives only as a brainstorm sample under
> `doc/brainstorm/rewrite-migration/05-automation/`, as the T1 note records); `WatchedRegeneration` moved
> to `generator/watch/` and `InMemoryMetadataCacheProvider` to `generator/metadata/` — the latter still
> `implements MetadataProvider` (:8) — while `MetadataAnalysisRunner`, `IocRegeneration` and
> `EntityRegenerationWatcher` stay in devrig: exactly the split DEC-054's record settled. DEC-W003 exists
> as cited (`doc/architecture/decisions-watch/DEC-W003.md`), and its promotion rule is the mechanism the
> bullet names — the generator SPI's two moves are the precedent, and this coordination is the rule's
> third application.
>
> **T21 re-verified the §3 provider-seam bullet (2026-12-13).** Every claim holds against the landed
> tree. `MetadataProvider` is in `jcodebuddy-meta` (`hr.hrg.jcodebuddy.meta`), and the bullet's method
> list is exact: `get(hash)` (:25), `hasChanged(relPath, checksum)` (:36), `listEntries()` (:28),
> `listClasses()` (:39), `parse(relPath, bytes)` (:70). The purity claim is the interface's own contract
> — "It must not read or write a cache, an index or any other backing store, so the same bytes always
> produce the same entry and a caller may use it in a fresh checkout with no daemon and no prior scan"
> (javadoc :50-52) — and DEC-W008 states it identically (:108: "MUST NOT write to any cache, index, or
> backing store. It is a pure function"). The quoted "works in a fresh checkout with no prior scan" is
> verbatim at `InMemoryMetadataCacheProvider.java:73`. `IndexMetadataProvider` answers from
> `classes.json` through the engine's `ClassIndex` — the in-memory form of
> `<module>/.jcodebuddy/index/classes.json` (`ClassIndex.FILE_NAME`, :84; `of(ClassIndex)`, :51) — and
> it is where DEC-W008's original requirement is finally met: the interface's default `parse` now
> delegates to `IndexMetadataProvider.parseSource` (MetadataProvider :70-72; the amendment is recorded
> at :54-62), because the maintainer moved the source reader into the engine and allowed this module to
> depend on it (2026-10-03). `InMemoryMetadataCacheProvider` is the in-memory shape — keyed by both
> content hash and path ("Records one entry under both keys it is asked by", :82-84), and its `parse`
> override consults no cache, not even its own map (:70-73). The four DEC records exist as characterized:
> DEC-W006 ("Metadata cache with per-hash invalidation…"), DEC-W007 ("Unified source metadata model…"),
> DEC-W009 the in-RAM relations store for correlation data — its :151: "correlation data MUST be stored
> in the arena index, not in cache entries" — and DEC-W008, whose status stays **Proposed** with the
> unbuilt phases verbatim: "P1 (cache write-back), P1/P2 (`get` falling back to `parse`) and P2+ are…"
> (:72; the phase list at :167-169). DEC-W008's closing sentence is the bullet's last claim: "Cache
> write-back and cache-read-with-fallback MAY be layered on later without changing the `parse` method
> signature or semantics" (:219) — the facility's cache layers on these decisions, and the disk/no-cache
> path stays the contract.
>
> **T22 re-verified the §3 `jcodebuddy-watch` bullet (2026-12-13).** Every claim holds against the landed
> tree. All four named types live in the module (`hr.hrg.jcodebuddy.watch`), beside the bullet's silent
> fifth — `WatchBatch`, the batch type. `FsMetaClient` is the transport adapter as described: its javadoc
> records that `hr.hrg:fs-meta` owns the protocol ("framing, the subscribe forms, replay refusals, the
> stage and app-batch frames and the change decoding") and that the class "used to implement all of that
> a second time… Now it only translates" (:12-16); the POM pins `hr.hrg:fs-meta:0.3.16` and comments that
> the module "must not carry a second implementation of the wire" (:21-24).
> `FsMetaDaemonDiscovery.discoverAncestor` answers "which served root contains this directory?" with the
> **deepest** one (:37, :119; :271 — "The deepest record whose canonical root is `child` or one of its
> ancestors"), and the socket path comes from a `roots.json` record (:20-21), with the sibling rule that a
> root "must not silently attach to a parent's daemon" (:36). `FsMetaDaemonWatch`'s policy is the bullet's
> own words: "the protocol's two refusals are handled explicitly, never by skipping: the consumer is told
> the change set may be incomplete (one overflow batch…)", and "a silently skipped generation would be a
> quietly wrong index, which is the one outcome the format forbids" (:19-22) — proven in code at :405-407
> (one `WatchBatch` overflow handed to the listener, then resubscribe at the daemon's head). `PathFilter`
> is wildmatch via the published artifact, not a second matcher: it imports `hr.hrg.gitignore.GitIgnoreFile`
> (:3) and matches "with git's wildmatch semantics, never the JDK's" (:13); the POM carries
> `hr.hrg:gitignore:0.3.5` under the comment "DEC-051: wildmatch, not globs. This module carries no
> matcher of its own." (:19, :30-34).
>
> **T23 re-verified the §3 `EntityBuildState` bullet (2026-12-13).** Every claim holds against the landed
> tree. `EntityBuildState` lives in `hipster-entity-tooling` with the shape Design B describes (AGENTS.md
> § 2, 2026-11-07): the incremental state behind `--incremental` "as a **daemon-generation marker**"
> (javadoc :22-23), keeping "one small JSON document — `<module>/.jcodebuddy/cache/entity-build/run.json`
> — and nothing else" (:25-26; `STATE_DIRECTORY`/`RUN_FILE`/format `jcodebuddy-entity-build/2` at
> :103-109), recording "which daemon generation the last successful pass left behind" (:43). The
> server-side subfolder filtering is exact: a module's cache "is **not** a second root — it filters the
> serving root's stream to its own source-root subfolder with the protocol's own `SUBSCRIBE` include
> patterns" (:48-50), via `FsMetaDaemonState.includePatterns` (`FsMetaDaemonState.java:232`, tested in
> both `EntityBuildStateTest:509-520` and the live-daemon `EntityBuildStateDaemonTest:151`). The
> bullet's pattern claim — daemon for changes, published state for content identity — is the class's own
> posture: "There is no `files.meta`/`files.txt`/`files.json` and no `FsMetaWriter` call. The tree's file
> fingerprints live in the daemon's trio for the daemon root… The daemon is the tracker, and a second
> tracker is exactly what this repository does not allow" (:41-44). The decision ladder backs the posture
> the plan cites elsewhere: no daemon ⇒ `FULL` with an actionable reason, never a claimed no-op (:58-61);
> a no-op writes nothing, so "the state can cost a pass, never hide one" (:76-78). The bullet's forward
> half ("the pattern the fs-meta-backed listing follows") is design intent — P2's `FsMetaSourceSnapshot`
> does not exist yet — and P2 step 3 explicitly keeps this decision as it is: the marker is for
> incremental verdicts, the snapshot for enumeration.
>
> **T24 re-verified the §3 "one content identity" bullet (2026-12-13).** Every claim holds against the
> landed tree, from both sides. The Java side is `ContentHash` with the vendored `Wyhash64` beside it —
> both in `hr.hrg.jcodebuddy.engine.index` (`jcodebuddy-core`), exactly where AGENTS.md § 0.1 names them:
> "A file's content identity: `Wyhash64` over its bytes, with CRLF normalised to LF first (DEC-029)"
> (`ContentHash.java:10-11`), `ALGO = "wyhash64"` / `NORMALIZE = "lf"` (:34-37), the value "16 lowercase
> hex characters" rendered `String.format("%016x", Wyhash64.hash(0, normalisedContent))` (:43-55), and
> the algorithm "vendored in {@link Wyhash64} and pinned to library-produced golden vectors by
> {@code ContentHashTest}" (:24-25). The fs-meta side stores the same identity — verified first-hand
> against `D:\wrk\core\fs-meta`: the trio's hash is "`wyhash64`, seed 0 — Zig `std.hash.Wyhash`, the hash
> project's definition (`hr.hrg:wyhash`)" (FORMAT.md:14), each entry's `contentHash` is "`wyhash64(content)`,
> per §12" (:139), the `HASH_LF` flag records "contentHash was over LF-normalised content" (:162), and
> `files.json` names it (`hash.content`/`hash.name` = `"wyhash64"`, :189-190; :272, :277). The plug-in
> claim is the code's own: the trio entry's `contentHash`/`sizeBytes` is the change classification ("a
> different `contentHash`/`sizeBytes` is a real change, equal content with a moved mtime is `TOUCHED` and
> is deliberately ignored" — `WatchedRegeneration.java:331-333`, compared at :368/:394, carried into the
> trio record at :430), and the bridge helper says it outright: "The watch system does not need its own
> hash: the fs-meta batch carries the changes, and when a hash is genuinely needed it is the repository's
> one identity, so the value compares with a module's class index and an incremental marker instead of
> being a third answer" (:528-534; the helper delegates to `ContentHash.of`, :536-538 — and its javadoc
> records that it "replaced a SHA-1 helper", :532: AGENTS.md § 0.1's scar, in situ). A trio-sourced
> listing therefore plugs into the existing reuse checks without a second identity: the two renderings —
> the trio's u64 and the engine's 16-hex string — are the same WyHash64 seed-0 value over LF-normalised
> bytes.
>
> **T25 re-verified the §4 per-root-socket bullet (2026-12-13) — the first verdict of "partly
> superseded", exactly as the T1 note recorded.** The positive inventory holds in full against
> `D:\wrk\core\fs-meta\FORMAT.socket.md`: every frame the bullet names sits at the code it names —
> `HELLO` `0x01` … `SUBSCRIBE` `0x06` (with `from_batch` replay, "the last batch the client has
> applied", and "optionally followed by filter patterns"), `PING`/`PONG` `0x07`/`0x08`, `STATE` `0x09`,
> `GIT_EVENT` `0x0a`, the stage family `0x0b`–`0x12`, the app-batch family `0x13`–`0x15`, `CLIENT_INFO`
> `0x16` (:137-158 — the bullet's enumeration skips `CLIENT_INFO`, which sits inside its own
> `0x01–0x16` range). The SUBSCRIBE filters are server-side wildmatch include/exclude as claimed: the
> filter section is include_count/exclude_count with "Exclude wins over include" (:208-218), and
> "Pattern syntax is git's `wildmatch` (the same matcher as `gitignore` and the `glob` query)" (:221).
> The snapshot claims hold verbatim: the doc offers to read "files.meta / files.txt / files.json
> directly, or asks for a snapshot message that is not specified yet" (:654), and "Bit 0 (`snapshot`)
> is clear for the same reason — the snapshot message is not specified yet" (:771-772), with the HELLO
> capability byte "bit 0 = snapshot, bit 1 = changes_hash" (:713) advertised as `capabilities = 0`
> (:768). What has moved is the bullet's two negatives, both superseded in the T1 note and confirmed
> here first-hand: the socket now pins a QUERY family — `QUERY` `0x17`, `QUERY_ENTRY` `0x18`,
> `QUERY_END` `0x19`, `QUERY_JSON` `0x1a` (:159-162), protocol `0x0109`, running the CLI's
> `match`/`find`/`changed`/`reconcile` "against the root's **on-disk trio**" (:582-585) — and the
> control plane is no longer root management only: §4d adds `query.match`/`query.find`/`query.changed`/
> `query.reconcile` over `daemon.sock` (FORMAT.daemon.md:447-450, :708-723). The T1 note's P4 caveat
> is verbatim: a query "never subscribes, so it never wakes a sleeping root: the answer is the last
> **published** generation" (:595-597) — a client that needs the tree as it is *now* must subscribe,
> which wakes the root (:596-597). So "pins messages 0x01–0x16" and "There is no snapshot, list, match
> or query frame" are both stale text — the table extends to `0x1a`, and of the sentence's negatives
> only the snapshot half still holds. Recorded here rather than fixed in this read-only pass, as with
> the T2/T3 row citations; P4's premise is unchanged — a QUERY frame answers the last published
> generation, never the tree as it is now.
>
> **T26 re-verified the §4 on-disk-trio bullet (2026-12-13).** Every claim holds against
> `D:\wrk\core\fs-meta`. The trio is the sanctioned client-readable state — the quote is verbatim
> (FORMAT.socket.md:654, re-cited in the T25 note) — and the format doc describes the three files as
> "the names, one per line, in name order — the debuggable half" (FORMAT.md:35; "sorted by name" :71)
> and "one 64-byte entry per name, sorted by `(nameHash, name)` — the half programs read" (:36, :66,
> :131), with `entrySize` pinned to `64` (:183, :213, :305) and the entry layout carrying the
> bullet's four fields: `mtimeNs`/`sizeBytes`/`contentHash` as the first 24 bytes (:150),
> `contentHash` = `wyhash64(content)` at offset 16 (:139 — verified first-hand in T24), `nameHash` at
> offset 24 (:140). `files.json` is the sidekick that makes the binary self-describing and
> torn-publish-detectable (:39, :200-218 — T24's citations). Java reads it with `FsMetaPair.loadIfPresent`
> on the `<root>/.fs-meta` directory as the bullet says — `WatchedRegeneration.java:408-410`,
> `SourceLister.java:334-336`, `EntityBuildStateDaemonTest.java:110` (`root.resolve(".fs-meta")`) —
> through the published `hr.hrg:fs-meta` artifact, never a copy. `namesForRoot` is the fs-meta
> checkout's own Bun/Node client, `js/daemon.mjs:1374`: "one call: resolve the served root, read the
> trio as a baseline when available, replay what the daemon has after it, and return the current
> names" (:22-24) — trio baseline + replay, and the answer is names only ("Names are
> workspace-relative, `/`-separated, sorted… directories are omitted" :1366-1367; the baseline rides
> as `baseline?.names`, :1391), with `null` — never a partial list — when nothing trustworthy exists
> (:1382, :1398-1399, :1402). "Bun/Node-only" holds: the trio reader is the Node one, and without it
> the fallback is a replay from 0, "complete only while the daemon still retains batch 1" (:1363-1364).
> The Java port has no equivalent helper — `namesForRoot` matches no `.java` file in the checkout —
> and the Java-side composition that does exist is JCodeBuddy's own `SourceLister`: a rules-carrying
> maintained view (trio + replay + event stream, warned no-daemon fallback; SourceLister.java:43-60,
> recorded in the T1 note), not a raw names helper.
>
> **T27 re-verified the §4 CLI-query bullet (2026-12-13).** The positive claims hold first-hand against
> `D:\wrk\core\fs-meta`: the four commands are the CLI's documented query surface — `fsmeta match
> <root> <pattern> [--since <ts>] [--json]  # git wildmatch; no '/' = basename at any depth`, `find`
> the same matches paths-only, `changed <root> <since> [--json]`, `reconcile <root> <from> [to]
> [--json] [--baseline <root>] [--include] [--exclude]` (README.md:115-118) — and they run against the
> on-disk trio ("The CLI answers four questions about a root by reading its trio", FORMAT.socket.md:582;
> the implementation is `src/query.zig`, per the checkout's own archived plan, query-glob-changed.md:3).
> Wildmatch is the dialect (README:115 "git wildmatch"; FORMAT.md:624 — `glob` is a deprecated alias of
> `match`), `--since` takes ISO-8601 or relative `1h`/`30m`/`2d` (FORMAT.socket.md:610), and `--json`
> is the documented machine path (README:158-159; reconcile's one `{"name", "kind"}` object per change,
> :174). Two refinements the bullet compresses: `changed` takes its `since` positionally, not as a flag
> (README:117), and the queries are subprocess-usable *and* socket-reachable — the T25 note's QUERY
> frames answer with the CLI's own document "byte for byte" (FORMAT.socket.md:633-634), and the control
> plane carries `query.match`/`find`/`changed`/`reconcile` (FORMAT.daemon.md:447-450, §4d :708-723). So
> "not a socket API" was true when written — the checkout's archive records the original socket variant
> as superseded by `SUBSCRIBE` + batches (plans/archive/README.md:28) — but the QUERY frames now
> provide that path, and the dichotomy no longer holds: the CLI remains a valid subprocess, no longer
> the only door.
>
> **T28 re-verified the §4 caveats bullet (2026-12-13).** All three hold first-hand. The sleep
> semantics: an `asleep` root has "no watcher, no open tree handles, only the last published generation
> kept" (FORMAT.daemon.md:17, :131), and only `auto` roots sleep when idle — "Idle sleeps only `auto`,
> and only with no listening clients" (:150; `idle_timeout_ms`, :376) — so its trio is the last
> published generation, not the live tree, until something wakes it. The client order is the bullet's
> exactly — read trio → note its generation → subscribe from that generation: `namesForRoot` "reads the
> root's trio as the baseline at generation `g` (when the reader is available)" (README.md:291), and "the
> replay asks only for the batches after `g`" (daemon.mjs:1360), implemented as
> `trioBaseline(record, fsMeta)` then `fromBatch = baseline?.generation ?? 0n`
> (daemon.mjs:1384-1385), because "the trio supplies the state at generation `g` and the replay supplies
> only the changes after `g`" (:31-33). The wake path: "An `auto` root that was asleep is handled by the
> same path: subscribing wakes it, and the wake scan is published as a batch on top of the trio"
> (:34-35; the same at :1362 — "the wake scan arrives as the next batch") — and a query never wakes it, so "the answer is the last **published**
> generation" until a subscriber or a control-plane `wake` moves it (FORMAT.socket.md:595-597).
> Retention: `batch-too-old` is "`from_batch + 1` is below the oldest retained batch, so replay cannot
> start where the client asked" (FORMAT.socket.md:765), and a replay from 0 without a trio baseline "is
> complete only while the daemon still retains batch 1" (daemon.mjs:1363-1364) — the trio bootstrap is
> not optional for a complete answer, exactly as the bullet says.
>
> **T29 re-verified the §4 "no content query" bullet (2026-12-13).** Both halves hold first-hand. The
> wire's content silence is documented design, not an omission: FORMAT.socket.md § "What the wire
> deliberately does not carry" (:649) opens with "**File contents.** A client that needs a file's bytes
> asks the host OS, not the engine; the engine hashes on request (§ 12) and reports the hash, not the
> data" (:651-652) — and its sibling items are the trio's own bytes (:653-654, the T25/T26 citations)
> and clock ordering (:655-656). "A decision that depends on bytes reads the bytes" is the document's
> own model of the consumer: per-entry work may start the moment its `CHANGE_ENTRY` arrives — "reading
> the file's bytes (or opening it for the host tool that will use it) and hashing/parsing them"
> (:668-671) — because "the independent work is a pure function of (entry, file bytes)" (:691). What
> fs-meta does carry is exactly the bullet's triad: names (`files.txt`, "the names, one per line, in
> name order", FORMAT.md:35; `CHANGE_ENTRY` = 64-byte entry + name bytes, socket.md:139;
> `APP_BATCH_FILE` = id + change bit + name, :156), hashes (entry `contentHash`/`nameHash`, FORMAT.md:139-140
> — T24/T26; the engine "reports the hash, not the data"), and change deltas ("A batch entry is an
> ordinary § 5 entry for the **new** state of the name, with one change bit set in `flags`", FORMAT.md:423,
> the renamed/moved bits at :429, :433). DEC-041 exists as the cross-reference claims: "Metadata is
> layered — a file-local base set that carries its own hash, and everything else derived from it"
> (Accepted, 2026-10-03, DEC-041.md:1-4) — the layering the plan's §3 calls the tiered
> stat→WyHash→re-parse reuse gate, and AGENTS.md § 0.1's "cheap first tier (DEC-041)". A decision that
> needs bytes climbs that ladder to the bytes themselves; fs-meta's role — names, hashes, deltas — is
> exactly what the bullet says it is.
>
> **T30 re-verified the §4 "today JCodeBuddy uses the daemon" bullet (2026-12-13) — partly
> superseded, as the T1 note recorded.** The two surviving uses hold first-hand. (a) Live change
> stream: `WatchedRegeneration` seeds before subscribing — "Seed before subscribing: the state is what
> decides whether an arriving batch contains real changes" (`WatchedRegeneration.java:167-168`) — from
> the trio via `readTrio` → `FsMetaPair.loadIfPresent` (:169, :408-410), with `this.state = trio !=
> null ? entriesOf(trio) : scanTree()` and `seededGeneration = trio.config().generation()` (:176-177),
> subscribing "from the generation the state describes, not from zero" (:181-184 — the T28 client
> order). (b) On-disk fingerprint store: `EntityBuildState` replays change sets from the recorded
> generation with the subfolder filter (javadoc :66-70 — the T23 note). "Nothing asks it for … hashes"
> also holds on the query side: no QUERY frame or query helper is used anywhere in `jcodebuddy-watch`'s
> or `jcodebuddy-generator-core`'s main sources (zero grep matches) — hashes are read from the trio or
> computed from the OS bytes (the T24 bridge), never asked of the daemon. What has moved is "Nothing
> asks it for a file list — the generators walk": superseded by `SourceLister` itself (T1 note;
> `SourceLister.java:43-52`, read in the T26 note) — "The full tree list comes from the fs-meta
> daemon… seeded from the daemon's published state… replayed up to the settle point, and then kept
> current by the daemon's events… the tree itself is not enumerated locally while a daemon can
> answer", with the walk kept as the warned no-daemon fallback (:53-60) — and every generator walk
> site now goes through it (f3ec1a4, T1 note). So the bullet's gap statement describes the
> pre-`SourceLister` state: the plan's P0 has already closed the file-list half, and P2's
> `FsMetaSourceSnapshot` (T23 note: not yet built) generalizes it into the facility.
>
> **T31 re-verified the §5 "each project builds its own devrig" bullet (2026-12-13).** The policy half
> is the rule itself, enforced by the build: AGENTS.md § 1.1 applies "to: every `devrig` module, in this
> repository and in every project that consumes JCodeBuddy, including the driver projects under `proto/`",
> with four absolute clauses — never installed, never deployed or published, no other project may depend
> on it, reusable parts promoted instead — and first-hand `devrig/pom.xml` switches both publishing goals
> off (`maven-install-plugin` and `maven-deploy-plugin`, each `<skip>true</skip>`, :127-129, :134-136),
> with `DevRigIsolationTest` existing (in hipster-entity-tooling's test tree), the check AGENTS.md says
> "asserts all of it". The project-specific set is the module's whole content: seven main classes —
> `RuntimeTypeView`, `cli/MetadataCli`, `cli/MetadataStaleCli`, `ioc/IocRegeneration`,
> `ioc/IocRegenerationWatcher`, `entity/EntityRegenerationWatcher`, `runner/MetadataAnalysisRunner` —
> this project's generators and coordination, while the building blocks moved to
> `jcodebuddy-generator-core` (T20). "Configured from code and configs": the code half is the CLIs and
> engine coordination (T20); the configs half is the repository's committed-configuration home, the
> per-module `.jcodebuddy/conf/` (AGENTS.md § 2 — e.g. `hipster-entity-example/.jcodebuddy/conf/`
> carries `README.md` and `converters.json`); devrig itself holds no `.jcodebuddy/conf/` (glob: no
> files), so this module's configuration surface today is code. The promotion rule is DEC-W003 (T20),
> and the SPI precedent is written in AGENTS.md § 1.1: "The precedent is the generator SPI —
> `CodeGenerator`, `CodeContext`, `CodeContextImpl`, `TypeResolver`, `TypeDefinition` — promoted out of
> `devrig` when `java-watch-agent` turned out to need it", then moved again into `jcodebuddy-core` as
> `engine.codegen`/`engine.query` (step 3.0i) — the home T19 verified.
>
> **T32 re-verified the §5 "generators are building blocks" bullet (2026-12-13).** The core runner exists
> and its javadoc states the bullet's claim: `GeneratorRunner` is "The integration point: one place a
> caller reaches the engine, the registry and the batch processor" (`GeneratorRunner.java:8`), and it was
> "Promoted out of `devrig` as `GeneratorRunner` (DEC-054, 2026-12-12): the name `DevRig` belongs to each
> project's private dev-time module (§ 1.1), and the facade a project composes its generator set around is
> this one — published, so every project's devrig can depend on it instead of re-implementing the
> coordination" (:36-39) — the promoted evolution the bullet names, with the sketch's four defects fixed
> deliberately (:11-31; the sketch `05-automation/DevRig.java` and the old `AutomationEngine`/
> `BatchProcessor` sketches live in `doc/brainstorm/rewrite-migration/05-automation/`). The other
> coordination names all exist in `jcodebuddy-generator-core`: `AutomationEngine` — "An engine over a
> registry… given a source root it does that for every Java file in a deterministic order" (:20-22), and
> "The engine has no thread pool… Concurrency lives in the batch processor… and the engine stays
> deterministic — which is what makes `applyAllSequential` mean anything" (:31-34; T20 cited :131-132) —
> ordering and batching; `BatchProcessor` — threaded `process`/`processSequential`/`processInPlace`
> (`BatchProcessorTest.java:38-66`); `watch/WatchedRegeneration` (T23). The joint file facility is
> `SourceStore` — "The joint source facility: the runner's one view of the tree for a runtime session —
> listing, reading and writing through a single seam that every generator is composed against (plan
> `central-source-access` P1, DEC-054)" (:21-23) — and all four of the bullet's items are there: caching
> is opt-in — "`IoMode#DISK` is the default and is inert… `IoMode#CACHED` is opt-in", and "The runner
> configures the mode from code and configs; the engine's pass types carry it; each generator keeps one
> CLI flag (`--cache-io`)… this class adds an optimisation, never a semantic change" (:56-61 — the same
> "code and configs" phrasing as T31's bullet); batching, the batch processor; ordering, the engine's
> deterministic order and `applyAllSequential`; and the handoff — "one `write(path, text)` that records
> what was written so the rest of the runtime consumes the producer's bytes instead of re-reading the
> file" (:32-33; recorded as path + content + WyHash "so a later read in the same session is served from
> them", :51-52). `read()` carries "the DEC-041 ladder (stat → hash → re-parse) as the reuse decision and
> `MetadataCache` as the durable backing" (:48-50 — T29). "Most run in a single runtime — the project's
> devrig" holds through the same promotion citation: generators are SPI implementations (T19) that each
> project's devrig composes around this published facade rather than standalone tools — though each keeps
> one CLI flag and one request field for its standalone use (:59-60).
>
> **T33 re-verified the §5 "joint facility is one seam" bullet (2026-12-13) — the seam and its mechanism
> are landed; the universality is the invariant the plan establishes.** The facility is `SourceStore`
> (T32's citations stand): "listing, reading and writing through a single seam that every generator is
> composed against (plan `central-source-access` P1, DEC-054)" (:21-23), with the operations the bullet
> lists — `listSources()` ("one `listSources()` enumeration policy", :31), `read(path)` ("path-keyed text
> plus a lazily-parsed `SourceReader.Read` and the `FileMetadata` facts, the DEC-041 ladder (stat → hash
> → re-parse) as the reuse decision and `MetadataCache` as the durable backing", :48-50), and
> `write(path, text)` recording path + content + WyHash (:51-52) — over the factories `disk(root)` and
> `cached(root, derived)` / `cached(root, cache)` (:95-109), with the mode type published in
> `engine.codegen` (`IoMode.java:6` names `SourceStore` as what acts on it). The runner-side mechanism is
> landed and tested: "reads are served from the session snapshot and written output is recorded" (:57-58
> — served from memory); the write recording is the handoff ("so the rest of the runtime consumes the
> producer's bytes instead of re-reading the file", :32-33); batching is `BatchProcessor` and the runner
> is `GeneratorRunner` (T32). What the grep records is the universality: repo-wide, `SourceStore` is
> referenced only by its own source, its own test (`SourceStoreTest.java` — 17 references across both
> modes, the session view and the write recording), and `IoMode`'s javadoc — no hipster-* generator, no
> devrig, no runner class composes against it yet. So "all file access a generator performs goes through
> it" is the contract the facility establishes and the plan's migration steps realize, not a fact of
> today's tree — which is precisely the survey's §1/§2 problem state (every generator owns its walk; a
> file is read two to five times per pass) that the seam replaces. For a composed generator the "runner
> sees every file a pass touches" property holds by construction: the store is the only path.
>
> **T34 re-verified the §5 "fs-meta is the cooperation bus" bullet (2026-12-13).** All four named
> carriers exist first-hand. (1) The change stream — `webviewd`'s SSE is daemon-only: W7d is recorded
> done ("`ProjectEventStream` no longer starts a [watcher]… `webviewd` gained the `jcodebuddy-watch`
> client", plans/java-watch-to-fs-meta.md:316-319), plans/README.md:10 lists "webviewd SSE is
> daemon-only" among the green W7a-W7d, the host contract names the route ("stream file-change events
> (SSE) — `GET /api/v1/events` — `webviewd` (fs-meta daemon required)",
> webview/doc/webview-host-api.md:35), and doc/architecture/fs-meta-roots.md:38 gives
> `ProjectEventStream` (`webviewd` SSE) its discover/filter. (2) App-batch publication with WyHash
> identity — `IncrementalBuildService` "published N generated file(s) with their content hash" via
> `publishStageFiles` (:561-563; "not published (no stage connection)" :565-566), the identity being
> "the WyHash of its raw bytes, its size, and its modification time", with "the stage that owns class
> output declar[es] `hashMode: none`" (:570-576), and "The WyHash identity (AGENTS.md § 0.1) of every
> `.class` under the module outputs" (:690). (3) Stages — `.fs-meta/build.json` is where "Each stage
> declares its output folders" (FORMAT.socket.md:436; FORMAT.md:355; fs-meta README:83 — "§ APP_BATCHES
> is the contract"), and app batches are refused on a root with no `build.json` (fs-meta AGENTS.md:110).
> (4) The trio's published state — the T25/T26/T28-T30 notes. The bus's users are real too: the webview
> reading metadata the generators wrote (webviewd "already serves pages under `/page/` and streams
> fs-meta changes under `/api/v1/events`", plans/metadata-web-reports.md:82; the ioc graph page — "A
> metadata change updates the live page without rebuilding or reloading it", hipster-ioc-graph/README.md:33),
> a JS-based tool over the same shared wire contract ("(Bun standalone and Java `webviewd`); the wire
> contract and conformance fixtures are shared", plans/metadata-web-reports.md:20), and — for a
> file-sync tool copying compiled classes — the very carrier (2) publishes. The compose claim is the
> store's own decoupling: SourceStore "is not a watcher and not a second parser… It starts no
> `WatchService` and publishes no fs-meta trio (`WatcherBoundaryTest` stays green — the store reads the
> tree, it does not observe it)" (:35-38) — the in-runtime seam never needs to know which external tools
> are listening; publication and subscription live in the runtime layers above it.
>
> **T35 re-verified the §5 `SourceStore` bullet (2026-12-13).** Each clause holds first-hand, with two
> observations recorded. The facility is the runner's session view (T32/T33: :21-23, DEC-054).
> `listSources()` applies the one enumeration policy — :128-131: "the one enumeration policy
> ({@link SourceLister}: the {@code target}/{@code .jcodebuddy}/{@code .git} exclusions, git wildmatch,
> deterministic order)" — implemented as `SourceLister.javaFiles(root)` (:133-135), with the pattern
> overload "narrowed by git wildmatch patterns (DEC-051)" (:137-139). The rules are the promoted
> `devrig/SourceFiles` rules: SourceLister :111-114 — "The statements the rule is pinned by are
> `scripts/lib/file-walk`'s tests, ported to `SourceListerTest`… together with the vectors `SourceFiles`
> carried when it was devrig's walker" — with the exclusions at :118-131: the library's
> `DEFAULT_IGNORED` ("`.git` is git's own directory, `.fs-meta` is the trio") plus this repository's three
> additions `target`, `.jcodebuddy` **and `.kilo`** ("a full nested checkout of this tree" — the bullet
> names the first two and `.git`; `.kilo` is a third addition it does not list), the tree's own
> `.gitignore` files layering on "with git's precedence (deepest wins)", `*.java` as "git's
> case-sensitive wildmatch" (:133-134), "sorted by path" (:150). "Answered by the filesystem today, by
> the daemon's published state when one serves the root" is SourceLister's landed behavior — `files()`
> answers with "the daemon's maintained list when one is serving the root" (:148-150; the
> `DaemonBackedTree` views :136-140; `SourceListerDaemonTest` "witness[es] that the daemon-seeded list
> and the walk agree, and that events maintain it" :113-114; T26/T30) — while SourceStore's own javadoc
> parenthetical (:45-46, "the filesystem walk; a daemon-backed lister is plan P2's addition, degrading to
> this one") lags that landed behavior; recorded, not fixed. `text(path)`/`read(path)` both exist
> (:168-170, :185-199): CACHED consults the path-keyed session snapshot first, and "the DEC-041 ladder
> decides reuse: a `stat` that has not moved serves the entry with no read of the source and no hash; a
> moved `stat` whose content hash still matches is a touch, not a change…; anything else re-reads. A miss
> falls to the disk, and the durable `MetadataCache` supplies the facts when its entry is current, so a
> warm rebuild parses nothing" (:177-181) — the content hash as the validity token, `MetadataCache` as
> the durable facts, and parsing that "stays in `SourceReader`, the one place the generator reads
> existing source" (:37-38, T32). Invalidation: hash-based within the session is `serveIfValid`
> (:188-193, :177-180); generation-based across runs is the `EntityBuildState` marker pattern (T23:
> `run.json` + replay from the recorded generation) — the store's own cross-run durability is
> "`MetadataCache` (facts, on disk) and `ClassIndex` (types)" (:39-41); the store does not consult daemon
> generation itself. Change notification: `EngineHasNoWatcherTest` exists (engine/fresh:29 — "the engine
> takes no watcher" :17; "The engine publishes what a change means; the *host* observes the file"
> :19-20), and the no-watch property is `WatcherBoundaryTest` plus SourceLister :106-109 ("this class is
> not a watcher… the daemon is the watcher, and this class is its client") — but the `Freshness`
> vocabulary has zero consumers and no reference in generator-core (grep: no matches), so "goes through
> the existing `Freshness` vocabulary" is the ready contract (plan §3), not current wiring: the store
> emits nothing yet, and watches nothing.
>
> **T36 re-verified the §5 "coordinated option" bullet (2026-12-13).** The enum is landed and its
> javadoc is the bullet's own claim: `IoMode` (`hr.hrg.jcodebuddy.engine.codegen`, IoMode.java:1) is "the
> coordinated file-access mode a generation pass runs under — the option the engine's pass types
> (`ProjectContext` and `CodeContext`) carry, and the joint source facility (`SourceStore` in
> `jcodebuddy-generator-core`) acts on" (:4-6); "`DISK` is the default and the inert one: every read and
> write goes to disk exactly as it would without the facility, bit-identical… `CACHED` is the opt-in:
> reads are served from the session snapshot and written output is recorded, so the rest of the runtime
> consumes the producer's bytes instead of re-reading the file. The cache never fails a pass — an
> anomaly falls that operation back to the disk path and is reported (DEC-041 D7, DEC-055)" (:8-12). The
> one-enum claim is verbatim too: "The enum lives in the engine because the pass types that carry it are
> published here, and the engine cannot depend on the facility's module — the dependency runs one way
> only… The facility adopts this type rather than declaring its own, so there is one mode, not two"
> (:14-18) — and SourceStore indeed adopts it (`import hr.hrg.jcodebuddy.engine.codegen.IoMode;`,
> SourceStore.java:3; the `mode` field :74; the factories :96, :104, :109). The pass types carry it with
> DISK as the default: `ProjectContext` takes an `ioMode` record component (:36-39) with DISK-defaulted
> conveniences (:45-60); `CodeContext` declares `default IoMode getIoMode() { return IoMode.DISK; }`
> (:45-50); `CodeContextImpl` carries the component and exposes it (:23-30, :75). The decision record is
> DEC-055 — "The option's name (#7): `--cache-io` (one CLI flag + matching request field)" (:89) — with
> the plumbing recorded as open: "**Open:** the runner configuring the mode from code and configs, each
> generator's `--cache-io` [flag]" (:22; P1 step 2, :158), while SourceStore's javadoc states the
> contract ("The runner configures the mode from code and configs; the engine's pass types carry it;
> each generator keeps one CLI flag (`--cache-io`) and one request field for its standalone use, so the
> engine never guesses", :58-60). Two accuracies the grep records: the `--cache-io` flag and request
> field are settled and designed but not yet in any generator CLI or in `scripts/gen.js` (repo-wide
> grep: the name appears only in plan/decision files and SourceStore's javadoc), and the consumer list
> ("cooperative reconciliation, location collection, the write-compare, the next builder") is what
> CACHED enables for the steps that re-read today (plan §2) — the semantics are verbatim in IoMode :10-11
> and SourceStore :32-33, but no generator composes against the facility yet (T33).
>
> **T37 re-verified the §5 "cached output is the runner's handoff" bullet (2026-12-13).** The bullet is
> nearly verbatim `SourceStore`'s own write face, and everything holds first-hand. Face 4 (:280-290):
> "In `IoMode#CACHED` the written bytes — path, content, WyHash — are recorded in the session snapshot at
> write time, so a later read in the same session (a cooperative reconciliation, a location collection,
> the next builder) is served the producer's exact bytes without waiting for, or racing, the disk write.
> The disk write still happens: generated output stays committed, IDE-navigable source (AGENTS.md § 1,
> DEC-026) and the durable record; the handoff is a layer over it, never a replacement." The
> implementation matches the javadoc: `write()` writes to disk unconditionally (`Files.writeString`,
> :300), then in CACHED records the `Contents` — path, module-relative path, text, `contentHash(text)`,
> size, lastModified — into the session (:302-308); "the write face composes with the existing single
> write paths — `SourceSplicer`/`EntryPoint` for splices, whole-file writes for emitters — so every
> output the runner coordinates is recorded once, with its WyHash" (:288-290). One enumeration nuance:
> the javadoc names three same-runtime consumers (cooperative reconciliation, location collection, the
> next builder); the bullet adds a fourth — the write-compare — a real re-read site (plan §2:
> `writeOrCompare` reads the on-disk file a third time) but not one the javadoc names. The publication
> half holds as described: the facility does not bind to one frame — the grep finds exactly one fs-meta
> mention in `SourceStore`, the boundary line ("publishes no fs-meta trio (`WatcherBoundaryTest` stays
> green — the store reads the tree, it does not observe it)", :36-37), with zero code references to
> `FsMeta`/`APP_BATCH`/`StageFile`/publication — publication is left to the runtime layers, and the
> current carrier for compiled classes is the one T34 verified: `IncrementalBuildService`'s stage
> publication "with their content hash" (:561-563), identity `FsMetaDaemonWatch.StageFile.Identity` =
> WyHash of the raw bytes + size + mtime (:578-585), riding fs-meta's APP_BATCH contract (fs-meta
> README:83 "§ APP_BATCHES is the contract"; T25/T27/T29). So "when the runner enables publication, they
> also flow out over fs-meta" is a conditional the facility deliberately leaves unbound, and the
> reliability-and-speed claim ("reads the producer's exact bytes without waiting for, or racing, the disk
> write") is the javadoc's own wording, implemented by the write-time recording and the session-snapshot
> serving.
>
> **T38 re-verified the §5 "cache never fails a pass" bullet (2026-12-13).** The section exists and is
> nearly verbatim the bullet: SourceStore's "The cache never fails a pass" (:63-69) — "In `CACHED` mode
> any anomaly — a hash that no longer matches, a missing or corrupt durable entry, a stat that cannot be
> taken — falls that operation back to the disk path and reports the fallback through `problems()`, the
> rule DEC-041 D7 already states for the fact cache: a cache is an optimisation and a broken one must not
> fail a pass. Counters (`contentReads()`, `sessionHits()`, `parseCount()`, `fallbackCount()`) let a test
> *prove* a warm pass served from memory rather than assert it." The mechanism is implemented: the
> `problems` field — "Anomaly reports — the fallback line DEC-041 D7 requires; never empty unless nothing
> went wrong" (:79-80) — `problems()` ("The anomaly reports accumulated so far — the fallback line, empty
> when nothing went wrong", :313-315, T37), and the test seam "A caching facility over a caller-supplied
> durable cache — the seam a test injects an anomaly through" (:107-109). Two quote precisions. (1) The
> bullet's third anomaly is "a publication refusal"; the javadoc's third is "a stat that cannot be taken".
> A publication refusal is not a facility anomaly — the facility publishes nothing (T37: its one fs-meta
> mention is the boundary line :36-37) — a refusal is handled by the publishing layer (IncrementalBuildService
> reports "not published (no stage connection)" and continues, :565-566, T34). (2) The bullet's quoted
> sentence "a cache is an optimization and a broken one must not fail a pass" is SourceStore's phrasing
> of D7's rule, not D7's verbatim words: DEC-041 D7 states "an unreadable entry is recomputed rather than
> fatal… A missing, corrupt or older-format entry costs a parse; it never fails a pass and never changes
> an answer" (DEC-041.md:107-110) — the substance ("never fails a pass") is D7's own, and D7's anomaly
> list (missing, corrupt, older-format) matches the facility's missing/corrupt entries. "With the flag
> off, none of this code runs" holds: DISK is "the default and is inert… none of the caching code below
> runs" (:56-57), "An inert facility: every access is the disk path, bit-identical to today" (:94), and
> the durable cache is `null` in DISK (:75). The bullet's "(the divergence/diagnostics line)" maps to the
> `problems()` fallback line — a string list, not DEC-022's structured divergence records.
>
> **T39 re-verified the §5 "runtime-scoped, runner-owned" bullet (2026-12-13).** The session-scope
> sentence is SourceStore's own, verbatim: "A machine-wide cross-process cache is explicitly not the
> goal: the in-memory layer lives for the runner's session, and the durable cross-run layers stay
> `MetadataCache` (facts, on disk) and `ClassIndex` (types)" (:39-41) — and cross-builder reuse is the
> session itself: the write face records written bytes "so a later read in the same session (a
> cooperative reconciliation, a location collection, the next builder) is served the producer's exact
> bytes" (:283-284, T37). The runner owns lifetime and invalidation as a stated contract — the session
> is "one entry per file this facility has read or written, keyed by resolved path" (:77-78),
> invalidation is the DEC-041 ladder's hash check (:177-181, T35) — though no runner-side composition
> exists yet (T33: zero SourceStore references outside the facility), so the ownership is the javadoc's,
> and the factories (:94-110) are the construction seam. The three "why not machine-wide" supports all
> hold: SourceReader resets the parser by necessity — "The parser caches the sources it has parsed and
> refuses a second set declaring the same fully qualified names… without the reset, the second read of
> any type fails and every generator sees 'unparseable' for its own previous output" (:381-388),
> `parser.reset()` at :389 (plan §2's citation); JavaSyntaxCheck's CACHE javadoc records the trade —
> "Bounded rather than unbounded… clearing is preferable to holding a whole tree's parsed sources
> alive" (:110-112), `MAX_CACHED` 128 (:114), the whole-cache `CACHE.clear()` (:300-301), synchronized
> over the shared compiler statics (:286-291) — "wholesale-clear" being the plan's name for that clear;
> and DEC-W008's pure parse is the contract the cache layers over: "`parse` MUST NOT write to any
> cache… It is a pure function from (relativePath, sourceBytes) to CacheEntry" (DEC-W008.md:108), the
> CLI "MUST work in a fresh checkout with no daemon, no cache folder, and no prior `scan` invocation"
> (:112, :215), and SourceStore sits "over" it: "DEC-W008's pure `parse` contract is a layer this cache
> sits over, never in front of" (:37-38, T32).
>
> **T40 re-verified the §5 "the walk is the fallback, not the rule" bullet (2026-12-13).** The posture
> is landed and the quote is verbatim substance. The walk is the fallback inside SourceLister: it answers
> with "the daemon's maintained list when one is serving the root" (:148-150, T35), and its own walk is
> a documented, warned no-daemon fallback — "an unreadable path fails the fallback scan rather than
> being left out silently ('a scan that cannot see part of the tree must say so')" (:103-105), "this
> class is not a watcher… the daemon is the watcher, and this class is its client" (:106-109; T26/T30),
> with warned roots re-arming when a view opens (:142-143). The bare-checkout contract is recorded:
> DEC-W008's CLI "MUST work in a fresh checkout with no daemon, no cache folder, and no prior `scan`
> invocation" (DEC-W008.md:112, :215 — T39). One naming accuracy: `FileSourceLister` is a plan-diagram
> name, not a landed class — the repo-wide grep finds zero `.java` matches; the name appears in the plan
> diagram ("├ FileSourceLister — centralized Files.walk (gitignore/wildmatch, DEC-051)", plan:806), in
> the P2 fallback step ("the caller falls back to `FileSourceLister` and says why, exactly like
> `EntityBuildState.decide`", plan:945 / impl T12), and in DEC-055:170 ("the daemon-backed lister —
> plan P2; `FileSourceLister` (via `SourceLister`) stays the fallback") — the walk that landed is
> SourceLister's internal fallback scan, and DEC-055 itself positions FileSourceLister as "via
> SourceLister". "The daemon-backed lister is an optimization that degrades to it" holds on both sides:
> the landed SourceLister degrades to the warned walk, and the P2 composition (FsMetaSourceSnapshot,
> not yet built — T23) is designed to return "null (never a partial list) when there is no daemon, no
> valid trio, or a replay refusal" and fall back with a reason (impl T12; DEC-055:170; SourceStore :45-46
> "a daemon-backed lister is plan P2's addition, degrading to this one" — T35 noted that parenthetical
> lags the landed daemon-first lister). The EntityBuildState quote is verbatim substance: "**No
> daemon** — there is no baseline and no event stream, so the answer is Mode#FULL with an actionable
> reason. A full pass is the safe fallback, and `--incremental` never claims a no-op it cannot prove"
> (EntityBuildState.java:58-60); the refusal cases join it — "batch-too-old/batch-gap… or any transport
> failure — Mode#FULL… an incomplete change set is never silently skipped" (:71-73) — and the runtime
> reason string carries it (:394).
>
> **T41 re-verified P0 step 1 — the central lister (2026-12-13).** Landed: `SourceLister` is in
> `jcodebuddy-generator-core` (package `hr.hrg.jcodebuddy.generator`), both faces — `javaFiles(Path
> root)` (:179) and the varargs pattern face `javaFiles(Path root, String... patterns)` (:189, "the
> shape the batch runner uses"). DEC-054's coordination home holds (T32: GeneratorRunner promotion);
> the engine keeps its pure read path — "Parsing stays in SourceReader, the only place generators read
> existing source" (SourceStore :37-38, T32/T39). The `devrig/SourceFiles` rules are what landed —
> SourceFiles itself is gone (repo-wide glob: the only `SourceFiles.java` is a `.tmp/head` scratch
> copy, T26); generator-core's pom comment still names it ("SourceFiles matches with the matcher the
> gitignore project…", pom :58) — stale naming recorded. Exclusions: "`.gitignore` is the definition of
> 'not ours' (DEC-051), consulted through the published `hr.hrg:gitignore` artifact" (:80-81; imports
> :9-10). No second matcher: patterns are "matched with git's `wildmatch` against the path relative to
> the root" (:87-88), the Java face is "git's case-sensitive wildmatch, not a Java-side suffix check"
> (:176-177), and the root pom pins the artifact (`gitignore.version` 0.3.3, pom.xml :31;
> dependencyManagement :326-332 "DEC-051: glob is abandoned"). Deterministic order: results are "sorted
> by path string, so a report is reproducible" (:96, :150, :473). General enough for the three shapes —
> and a real consumer proves it: OrphanScan imports SourceLister (OrphanScan.java :5) and walks a
> source root (discovery), the metadata directories (ledger/metadata document) and the generated-output
> directory (`--java-out` artifacts) (:22-24, :30-36, :39-40).
>
> **T42 re-verified P0 step 2 — the file-walk test-statement port (2026-12-13).** The port landed, and
> the naming is verbatim from all three sides. `scripts/lib/file-walk/index.test.js` exists (the file
> DEC-044 names: "against the same cases `scripts/lib/file-walk/index.test.js` states", DEC-044.md:61;
> "its tests are the cases a Java port would have to satisfy", :71), and file-walk's README names them
> "as the shared statement of the rule" (:52-53). On the Java side, `SourceListerTest` carries them:
> "This class carries two sets of statements. The first is what `SourceFiles` held when it was devrig's
> walker… The second is ported from `scripts/lib/file-walk`'s tests — DEC-044 named them as exactly the
> shared statement of the ignore rule, and P0 of the central-source-access plan is the moment the Java
> side was written against them" (SourceListerTest.java:24-28); the ported section is headed "the
> statements ported from scripts/lib/file-walk" (:146), carrying the VS Code / node_modules case
> file-walk exists for (:150-163), nested re-inclusion and precedence (:172-175), the not-entered
> ignored directory (:186), the sorted remainder (:245-246), and the tarball / no-gitignore case (:268).
> The port recorded its two non-transferred statements rather than dropping them silently: the JS
> extension filter is case-insensitive while "this side's pattern face is git's case-sensitive
> wildmatch, which the artifact's conformance vectors pin", and `isIgnored`'s one-path verdict is "a
> question the artifact's own conformance vectors already pin for every port, so the lister's faces are
> the walk" (:28-33). The agreement test is "the statement the plan asks for: one tree on which the ten
> walkers used to disagree, and the single answer they now share" (:35-36). Two staleness records: the
> plan's impl checkbox for this step is still unchecked (plan/impl :7) though the ported statements are
> in the test, and file-walk's README still says of the Java side "recorded and not built… deliberately
> not implemented yet" (:46-53) — true when written, now superseded by SourceLister (T41) and this port.
> The README's caution ("a second implementation of `.gitignore` semantics is a second place for them to
> be subtly wrong") is honored because the Java side consults the published artifact rather than
> reimplementing (T41), and the ported statements pin the rule once, as the bullet asks.
>
> **T43 re-verified P0 step 3 — the scattered-sites migration (2026-12-13).** The migration landed:
> every named site now imports the promoted lister (repo-wide grep of `import
> hr.hrg.jcodebuddy.generator.SourceLister` — eight tree matches): hipster-sql's `EntityDiscovery` (:9)
> and `OrphanScan` (:5, T41), hipster-ioc's `IocGeneration` (:5), hipster-entity's `EntityMetadataGenerator`
> (:17) and the validation CLIs — `EnumConstantOrderCli` (:3), `EnumCompactionCli` (:7),
> `EntityRulesValidator` (:4) — plus `MetadataAnalysis` in generator-core itself (:7), a consumer the
> bullet does not name. The worst-offender claim is verbatim at the named line: EnumConstantOrderCli's
> comment records "the hand-kept skip list (.kilo/worktrees/, /target/, .jcodebuddy/) is gone — those
> exclusions are the lister's scan options now, the tree's own .gitignore rules apply too, and the skip
> list's blind spot (a root-level target/ was never skipped, because 'target/…' contains no '/target/')
> cannot bite" (:201-204), with `SourceLister.javaFiles(repo)` at :205 — the substring blind spot is the
> "worst offender" the bullet names. The SourceFiles clause took its deletion branch: "SourceFiles" has
> zero matches across devrig's Java sources (the last caller moved), and the class is gone from the tree
> — the only `SourceFiles.java` anywhere is a `.tmp/head` scratch copy (T26/T41). SourceLister's own
> javadoc still carries the pre-migration inventory as its motivation ("IocGeneration.javaFiles skipped
> `.jcodebuddy` with a substring test on the whole absolute path; `EntityMetadataGenerator` walked
> unsorted, so a report's lines could reorder", :35-36) — historical text, consistent with the migrated
> call sites.
>
> **T44 re-verified P0 step 4 — the done-means (2026-12-13).** Three of the four clauses hold
> first-hand; the first needs a precision. The discovery walks are unified: hipster-ioc's and devrig's
> src/main carry no production `Files.walk` at all, and every migrated site goes through the lister
> (T41-T43). What remains in the generator modules' production code are non-discovery operations the
> lister — a source-listing facility with gitignore rules and deterministic order — does not cover:
> EntityMetadataGenerator's compare-harness helpers (copyJavaTree :2022-2030, readJavaTree :2032-2044,
> deleteTree :2055-2064), UnifiedDiff's scratch management (copyTree :142-159 skipping `.git`, deleteTree
> :164-175 tolerating git's read-only files), TypeOracle's classpath scan (TypeOracle.of :42-58, walking
> directory entries for `.class` files, jars via `JarFile`), and WatchedRegeneration's state hash
> (scanTree :446-462, `walkFileTree` over the source root honoring the fs-meta scan options and filter —
> the daemon-coordinated path, "the state a pass leaves behind"). Under the discovery reading the done
> criterion holds; under a literal "every production `Files.walk`" reading those four sites are
> exceptions. The rules live in one place: SourceLister's exclusion/ordering rules (:80-96, T41), and
> the fixed exclusions "are the fs-meta library's scan options (its two default names plus the three
> added through its ignoring builder), not a Java-side name list" (SourceListerTest :267-272). The
> agreement test exists — `theTreeTheWalkersDisagreedAboutNowHasOneAnswer` (SourceListerTest :234) —
> but its count differs from the bullet's: it enumerates four legacy walkers (EntityDiscovery,
> IocGeneration.javaFiles, EntityMetadataGenerator, EnumConstantOrderCli, :237-243) and the class
> javadoc frames it as "the ten walkers used to disagree" (:35-36, the survey's count); the bullet's
> "two walkers" matches neither. WatcherBoundaryTest exists (jcodebuddy-watch's test tree); "stay green"
> is a standing gate requirement — this verification changes no code, so the gates cannot regress from
> it, and the full suite is on demand per the repo rule.
>
> **T45 re-verified P1 step 1 — the facility (2026-12-13).** `SourceStore` is in `jcodebuddy-generator-core`
> (package `hr.hrg.jcodebuddy.generator`, DEC-054's coordination home, T32), and the four faces are
> exactly as the bullet lists, each with its own section: face 1 listing (:126) — `listSources()` (:133)
> and `listSources(String... patterns)` (:138, "narrowed by git wildmatch patterns (DEC-051)"), "the
> enumeration policy in one place, answered today by SourceLister" (:45); face 2 resolve/policy (:142) —
> `access(Path)` (:152); face 3 reading (:160) — `text(Path)` (:168) and `read(Path)` (:185), returning a
> `Contents` that is "one file as the session sees it: its text, a lazily-parsed `SourceReader.Read`, and
> its `FileMetadata` facts" (:173-174), with "the DEC-041 ladder (stat → hash → re-parse) as the reuse
> decision" (:49; T35's hash check :177-181) and `MetadataCache` as the durable backing (the
> `durableFacts`/`storeDurable` fields :394; the cache is `null` in DISK :75); face 4 writing (:278) —
> `write(Path, String)` (:294), with the CACHED write-side recording (:302-308, T37) and "the write face
> composes with the existing single write paths — `SourceSplicer`/`EntryPoint` for splices, whole-file
> writes for emitters… recorded once, with its WyHash" (:288-290, T37). The lazy parse is real: the
> `Contents` holds `parsed`/`facts` fields (:387, :390) and `parsed()`/`facts()` assemble on demand
> (:446-470). The coordinated option (IoMode.DISK default, CACHED opt-in) and the pure-parse layering
> are verified at T36/T32/T39 — "DEC-W008's pure `parse` contract is a layer this cache sits *over*,
> never in front of" (:37-38). The last clause is a contract, not wiring: "one facility instance per
> runtime session" is the javadoc's session scope (:39-40, T39) and the factories (:94-110) are the
> construction seam, but no component threads a SourceStore yet (T33: zero references outside the
> facility), and the runner-side configuration plus the per-generator flags remain open (DEC-055 :22,
> T36/T39); "per pass for standalone CLI runs" is the same contract in CLI shape.
>
> **T46 re-verified P1 step 2 — plumbing the option (2026-12-13).** Split state, precisely. What landed:
> the pass types carry the mode (T36 — ProjectContext's ioMode component, CodeContext's `default
> getIoMode() → IoMode.DISK`, CodeContextImpl), and default-off is real at the enum level: DISK "is the
> default and is inert: every read and write goes to disk exactly as today, bit-identical, and none of
> the caching code below runs" (SourceStore :56-57), "An inert facility: every access is the disk path,
> bit-identical to today" (:94), and the DISK read is "a straight disk read — no session entry, no
> durable lookup, bit-identical to opening the file by hand" (:176-177). What has not landed: the
> runner-side configuration — a grep of IoMode/cacheIo/cache-io across generator-core's whole main
> package matches only SourceStore itself (zero in GeneratorRunner, AutomationEngine, BatchProcessor),
> and no generator CLI or agent tool carries the flag (T36's repo-wide grep). That is exactly the open
> work DEC-055 records: "**Open:** the runner configuring the mode from code and configs, each
> generator's `--cache-io` [flag]" (:22; P1 step 2, :158; the plan's impl T6 is unchecked), with the
> contract stated at SourceStore :58-60. One correction to the bullet: the parenthetical "(naming is an
> open decision)" is stale — DEC-055 has settled the name: "**The option's name (#7):** `--cache-io`
> (one CLI flag + matching request field)" (:89); what is open is the plumbing, not the name. The
> companion decisions match the earlier notes: facility lifetime (#2) "session-scoped for the devrig
> runtime, per-pass for standalone CLI runs" (:84-85 — T45's clause), and write-face composition (#10)
> through `SourceSplicer`/`EntryPoint` plus whole-file emitters, "recorded once, with its WyHash"
> (:90-91 — T37/T45). "devrig's model" (the runner configuring from code and configs) is the devrig
> configuration model of T31/T32.
>
> **T47 re-verified P1 step 3 — hipster-sql first (2026-12-13).** The step is open, and its description
> of the status quo is accurate at all four sites. Zero `SourceStore` references in hipster-sql (grep)
> — consistent with T33 (no generator composes against the facility yet) — and each named site still
> does its own disk read: EntityDiscovery's marker check opens the file with `Files.lines(file, UTF_8)`
> (EntityDiscovery.java :188-192 — "True when the file's first line is a DEC-035 file marker"), the
> double-opening the bullet names (marker check plus the parse open); `writeOrCompare` compares against
> a fresh `Files.readString(target)` (HipsterSqlGenerator.java :597 — `Files.isRegularFile(target) &&
> Files.readString(target).equals(text)`) even though the text is already carried in `file.text()`
> (:290), then `Files.writeString` (:609) — plan §2's "reads the on-disk file a third time" (T35);
> `CooperativePass.reconcile` reads the previous text with `Files.readString(target, UTF_8)`
> (CooperativePass.java :130) and parses it via `SourceReader.readSourceText(previousText)` (:141);
> `EntityMetadataWriter` does its own `Files.readString(source, UTF_8)` (:263, "The declaring file's
> text, read at most once per pass"). All four target behaviors — the marker check reading the store's
> text, the previous-text consultation through the store, the metadata writer taking text from the
> store, and the CACHED-mode consumption of written bytes — are the planned migration, not wired yet,
> exactly as T33/T35 recorded. "Its reads are the most clearly duplicated" is evidenced by the four
> distinct re-read sites in one module; "smallest" is a plan-side characterization.
>
> **T48 re-verified P1 step 4 — hipster-ioc second (2026-12-13).** The step is open; both adoptions are
> planned, not landed, and the status quo the bullet describes is accurate. `IocGeneration.index` exists
> (IocGeneration.java :168) and still reads each file itself (`Files.readString(file, UTF_8)`, :174) —
> no `MetadataCache`/`consume` reference in the class — while the seam it is to adopt is real:
> `MetadataCache.consume(ClassIndex, String, Path, boolean, …)` is landed (MetadataCache.java :197,
> T35's durable backing). `SourceSlice.read` is likewise unchanged: it reads the declaring file and
> verifies it per call ("the slice is verified in the same breath as it is taken", SourceSlice.java
> :17-18), and its one production caller is hipster-ioc's `ContextReader`, which calls it **per
> relation** (`SourceSlice.read(index, context, relation)`, ContextReader.java :349) — the per-relation
> re-read-and-re-hash the bullet names. Consistent with T33 (no generator composes against the facility
> yet). One structural note the bullet leaves implicit: `SourceSlice` lives in the engine
> (`hr.hrg.jcodebuddy.engine.index`), and the dependency runs one way only (generator-core → core,
> T36), so "takes text/hash from the store" must arrive through a seam or overload rather than an
> engine-side reference to the facility. "The cheapest win per agent-1's survey" is a plan-side
> characterization (the surveying agent's judgment; no independent artifact in the tree).
>
> **T49 re-verified P1 step 5 — hipster-entity third (2026-12-13).** The step is open; every named
> symbol exists, the status quo is as described, and nothing consults the store yet (T33: zero
> SourceStore references module-wide). The in-memory view the pass snapshot is to replace is real:
> `ParsedUnit` is a record in EntityMetadataGenerator (:1825), `reusedSourceByPath` a LinkedHashMap
> populated per unit (:2307, :2348, :2538), with the units list threaded through the pass (:2301,
> :2406, :2425, :2482). The three consult targets exist: `CooperativeCodegen.reconcileMembers`
> (:238/:283/:300, with the whole-family call sites — FieldBoilerplateGenerator :131, ValidationGenerator
> :475, the four View*Generator classes), `MetadataLocations.readCandidate` (:324, called at :184 —
> plan §2's re-read site, T34/T37), and `ViewInterfaceGenerator` (:55, reached from
> EntityMetadataGenerator :2927). `EntityRulesValidator` still parses the tree itself — "It parses the
> whole source set first and then offers the units to every rule" (:20-22), `SourceReader.readText(source)`
> at :134 — the re-parse the bullet names; the ordering question it parenthesises is settled by DEC-055
> #3 (T46 :86-88): "context-scoped — the generation pass shares its snapshot (no re-parse), the
> `--validate` modes stay independent and validate the tree as found. This settles the ordering question:
> the two contexts never share a snapshot lifecycle." The `--check` clause holds as a stay-put: the tree
> copy is structural — "`--check` is a comparison, not a pass: the temporary tree is the only thing
> written" (:988), "a full reference pass into a temporary copy, compared with the committed [tree]"
> (:1912), copyJavaTree into the temp (:1924, :1995) with readJavaTree on both sides (:1930/:1933,
> :2032) — two trees by construction, so the migration leaves it. "Largest" is evidenced by
> EntityMetadataGenerator's 6536 lines alone.
>
> **T50 re-verified P1 step 6 — the done-means (2026-12-13).** Split exactly as the decision records
> state: the facility's own evidence is landed and pinned; the measured pass is open. The four "option's
> own evidence" tests are all in `SourceStoreTest`, and the decisions README attributes them explicitly:
> "`SourceStoreTest` pins the step-1 done-means (both faces served, inert when off, byte-identical when
> on, forced-anomaly fallback); the migration (steps 3–5) and the `[parse-reuse]` / JMH measurement are
> open" (decisions/README.md :155) — both faces served: `writtenOutputIsServedFromMemoryWithoutReadingTheDisk`
> (SourceStoreTest :71 — the written output recorded, the later read served without a disk open); inert
> when off: `diskModeIsInertAndReflectsTheFileOnDisk` (:116); byte-identical when on:
> `cachedModeWritesBytesIdenticalToADirectWrite` (:136); forced anomaly:
> `aCorruptDurableEntryFallsBackToDiskAndIsReported` (:154 — a corrupted entry falls back and is
> reported) and `aFileChangedAfterCachingIsRereadNotServedStale` (:176 — the hash-mismatch shape), with
> the anomaly-injection seam at SourceStore :107-109 (T38). The measured-pass apparatus also exists:
> the `[parse-reuse]` counters and printed line are in EntityMetadataGenerator ("The parse-reuse
> counters of one pass (E10): the measurement the step's gate is stated in", :2103; "Printed on every
> pass", :3030; `System.out.println("[parse-reuse] " + …)` at :3036), and `ReadPathJmhBenchmark` exists
> (test scope). But the measurement itself is open, exactly as DEC-055 records it: "the `[parse-reuse]`
> counters and `ReadPathJmhBenchmark`. *(Open — P1 steps 2–5.)*" (:189; :24, :161), and the pass still
> parses the whole source set — "The pass still parses the whole source set in the MVP — E10 is the
> parse-reuse step" (EntityMetadataGenerator :1888) — so "fewer reads/parses per file per pass" is not
> yet demonstrable. "Every generator's existing tests pass unchanged" and "no test depends on a file
> being read twice" are migration criteria; the facility-level counterpart of the latter is
> `aSecondReadOfTheSameFileIsASessionHitNotADiskRead` (:101), and the optimization-not-semantic-change
> posture is the DISK-inert guarantee (T38/T46).
>
> **T51 re-verified P2 step 1 — the composition helper (2026-12-13).** The step is open:
> `FsMetaSourceSnapshot` does not exist (repo-wide glob: zero files — consistent with T23's "not yet
> built" and the impl's unchecked T12), and the dependency edge it composes over is landed:
> jcodebuddy-generator-core's pom depends on `jcodebuddy-watch` (:36; :31 "jcodebuddy-watch does not
> depend on the engine"). Most pipeline stages map to landed primitives: `discoverAncestor`
> (FsMetaDaemonDiscovery.java :126, testable form :131), `PathFilter.of(includes, excludes)`
> (PathFilter.java :30-31, gitignore-based), subscribe-from-the-trio's-generation and batch application
> (`FsMetaDaemonWatch`'s constructor `(PathFilter, Path socket, long fromBatch, Consumer<WatchBatch>)`
> :165/:174; `toWatchBatch` :303; "A project without a `.fs-meta/build.json` declaration refuses the
> frames" :89), over `FsMetaClient` (:26). Two design-stage names the grep records: `FsMetaPair` does
> not exist as a type in jcodebuddy-watch's main (zero matches — the module's FsMeta types are
> FsMetaClient, FsMetaDaemonDiscovery, FsMetaDaemonWatch), so `FsMetaPair.loadIfPresent(<servingRoot>/.fs-meta)`
> names a helper to be built (or a design-stage name for the discovery/attach behaviour); and the
> caller-side contract — "Returns `null` (never a partial list)… the caller falls back to
> `FileSourceLister` and says why, exactly like `EntityBuildState.decide`" — is impl T12's design text:
> EntityBuildState's posture is landed (T40: :58-60), but `FileSourceLister` is a plan-diagram name
> (T40: zero `.java` matches; DEC-055:170 "via `SourceLister`"), and the landed fallback is
> SourceLister's warned walk (T40/T41).
>
> **T52 re-verified P2 step 2 — the listSources wiring (2026-12-13).** The wiring's behavior is landed
> — via SourceLister, not a new helper: `listSources()` delegates to `SourceLister.javaFiles(root)`
> (SourceStore.java :133-135, javadoc :128-131 — "the one enumeration policy (SourceLister: the
> target/.jcodebuddy/.git exclusions, git wildmatch, deterministic order)"), and SourceLister is
> daemon-first: "the daemon first, the walk only when it cannot answer" — the maintained view is
> "seeded from the daemon's published state", "replayed up to the settle point", then kept current by
> the daemon's events (SourceLister.java :43-52; open :248-254), and "the own walk code is the
> documented no-daemon fallback, and taking it warns" (:53-59; fallback scan :564-571, "the two name
> sources cannot drift"). The subfolder filtering, however, is not the pattern the bullet names:
> SourceLister filters client-side by the daemon-root prefix — "The daemon serves the project root, and
> root may be a folder under it… the view keeps them root-relative by prefixing" (:253-254), "a name
> outside the prefix is not this view's" (:371), prefix-membership checks (:394-399) — and a grep finds
> no `FsMetaDaemonState.includePatterns` (nor `FsMetaDaemonState`) in SourceLister; the includePatterns
> pattern is EntityBuildState's server-side subscription filter (T23 :232; AGENTS.md Design B). The
> literal helper wiring is also still open: `FsMetaSourceSnapshot` does not exist (T51), impl T12 is
> unchecked. And SourceStore's javadoc parenthetical "a daemon-backed lister is plan P2's addition,
> degrading to this one" (:45-46) lags the landed daemon-first SourceLister — T35 recorded this; this
> step's behavior is what SourceLister already does.
>
> **T53 re-verified P2 step 3 — keep the marker decision (2026-12-13).** A keep-as-is step, and the
> current state matches it. EntityBuildState's generation-marker decision is intact: the one state file
> is "a daemon-generation marker, not a trio" (EntityBuildState.java :105-106, RUN_FILE = "run.json"
> :106), recording "which daemon generation the last successful pass left behind" (:43), with decide()
> (:384) returning Mode#FULL/NOOP/INCREMENTAL with actionable reasons (:47-76) and publish() recording
> the post-pass generation (:80-87). The two concerns are separate, so neither replaces the other: a
> grep finds zero snapshot/enumeration/listSources/SourceStore references in EntityBuildState — the
> marker verdict reads the daemon's generation and replays with the subfolder filter (:66-67, T23
> :232), while enumeration is SourceStore.listSources/SourceLister's concern (T52), and the snapshot
> helper does not exist yet (T51). They compose through the daemon (both read its generation) without
> one replacing the other.
>
> **T54 re-verified P2 step 4 — the done-means (2026-12-13).** Backed by `SourceListerDaemonTest`
> (jcodebuddy-generator-core, against the real Zig fs-meta daemon), whose three statements — "in the order
> the directive gave them (maintainer, 2026-12-12)", :32 — are the done-means: (1) "The daemon answers the
> full list" — the view opened from the daemon's trio and replay lists the tree, the lister's rules applied
> over the daemon's names (:34-38); (2) "The events maintain it" — "No walk happens in between — the view
> is the daemon's state, kept current by its stream" (:40-41), the without-walking proof; (3) "One answer"
> — "At every point the list served from the daemon's view equals the list the public face answers (the
> walk — the test daemon is invisible to default discovery)… one rule applied over two name sources"
> (:42-44), the no-daemon walk agreeing. Two recorded accuracies: the without-walking proof is the
> event-maintenance statement, not the bullet's illustrative "unreadable tree / counter on the lister"
> mechanism (no such mechanism is found in the test); and the test witnesses list/name agreement (the same
> list), so "produces the same model" is the plan's phrasing — list agreement is its precondition. The
> test is opt-in (skipped without `FSMETA_BIN`, :27-30, "the ordinary test run does not depend on a native
> toolchain"). `WatcherBoundaryTest` stays green (T44), and read-only trio use is the boundary: the daemon
> is the only trio writer (WatchedRegenerationDaemonTest :27, :113-114 "no JCodeBuddy process may publish
> the trio any more"; SourceLister :108 "WatcherBoundaryTest holds that line").
>
> **T55 re-verified the runner building block (DEC-054 — done 2026-12-13).** The promotion is landed and
> the done-date is the record's own: GeneratorRunner's javadoc — "Promoted out of `devrig` as
> `GeneratorRunner` (DEC-054, 2026-12-12): the name `DevRig` belongs to each project's private dev-time
> module (§ 1.1), and the facade a project composes its generator set around is this one — published, so
> every project's devrig can depend on it instead of re-implementing the coordination"
> (GeneratorRunner.java :36-39); DEC-054.md exists. Every named building block is in the module
> (`hr.hrg.jcodebuddy.generator`): `GeneratorRunner`, `AutomationEngine`, `BatchProcessor`, `SourceFacts`
> (final class :38), `watch/WatchedRegeneration`, `watch/StalenessWatch` (:38), and the serving half
> `metadata/MetadataAnalysis` + `metadata/InMemoryMetadataCacheProvider` — the package rename
> (`.generator`, `.watch`, `.metadata`) holds. The runner is the coordination point: "one place a caller
> reaches the engine, the registry and the batch processor" (:8), over an `AutomationEngine` +
> `BatchProcessor` (:43-44). What stays in devrig is project-specific (§ 1.1) and all four are there:
> `MetadataAnalysisRunner` (:12), `IocRegeneration` (:40), `IocRegenerationWatcher` (:28),
> `EntityRegenerationWatcher` (:56). One name the bullet uses for the *former* devrig class: the policy
> walker is **`SourceLister`**, "promoted out of devrig's `SourceFiles` (DEC-054)" (SourceLister.java
> :40; SourceListerTest :24/:54 "what `SourceFiles` held/carried") — `SourceFiles` is no longer a class,
> and AutomationEngine's `@see SourceFiles#findJavaFiles(Path)` (:100) is a stale reference to the old
> name (recorded, not fixed). DEC-W003's precedent (the generator SPI promoted out of devrig, moved again
> when the engine arrived) is AGENTS.md § 1.1's own account.
>
> **T56 re-verified the publication bullet (2026-12-13).** The machinery is landed and the carrier is
> exact: `FsMetaDaemonWatch.StageFile(String name, Identity identity)` with the nested
> `record Identity(long hash, long size, long mtimeNs)` (FsMetaDaemonWatch.java :109-111) — the
> `StageFile.Identity(hash, size, mtimeNs)` the bullet names — and `publishStageFiles` "publishes produced
> files with their identities, so the daemon does not read every generated file again" (:115), sending an
> app-batch with identity (:128-138, `appBatchFileWithIdentity(…, hash, size, mtimeNs)` at a `STAGE_LEVEL
> + 1`). The precedent is real: `IncrementalBuildService` offers compiled classes the same way —
> `published.add(new FsMetaDaemonWatch.StageFile(name, identityOf(absolute)))` and `new StageFile.Identity(hash,
> bytes.length, mtimeNs)` (IncrementalBuildService.java :556, :585, under `publishStageFiles` at :561).
> Stages are the `.fs-meta/build.json` frame: "A project without a `.fs-meta/build.json` declaration
> refuses the frames" (:89). The no-daemon clause holds in the code: `publishStageFiles` returns `false`
> when `client == null` (:121-123) — publication is a best-effort offer, so the disk write (made by the
> caller) is unaffected either way, and the handoff stays in-process. What is *not* landed is the runner
> side: a grep of jcodebuddy-generator-core's main finds no `publishStageFiles`/`StageFile` reference —
> GeneratorRunner/AutomationEngine do not yet offer a generation pass's artifacts, so "when the runner
> enables it" is the design (publication is the runner's designated responsibility per T55), not current
> wiring. The general-machinery framing is the bullet's own: a mixed batch would be "two rules on one
> frame set for no gain" (:117-118), so the facility binds no single frame.
>
> **T57 re-verified the consumption bullet (2026-12-13).** The same-runtime handoff is landed and is the
> facility's read face: `SourceStore.read(path)` is "one file as the session sees it", and "in
> `IoMode#CACHED` the session snapshot is consulted first" (SourceStore.java :172-185, :177) — so builder
> B reads builder A's recorded output from the session without a disk round-trip, which is exactly what
> `SourceStoreTest` pins: `writtenOutputIsServedFromMemoryWithoutReadingTheDisk` (:71) and
> `aSecondReadOfTheSameFileIsASessionHitNotADiskRead` (:101) (T50). The verify-before-trust rule is the
> DEC-041 ladder on that face — "a `stat` that has not moved serves the entry with no read of the source
> and no hash; a moved `stat` whose content hash still matches is a touch, not a change…; anything else
> re-reads" (:178-180) — "the same rule as every other cache read here" (T38: "the cache never fails a
> pass", :63-69), and a mismatch falls back to the disk and is reported:
> `aCorruptDurableEntryFallsBackToDiskAndIsReported` (:154) and `aFileChangedAfterCachingIsRereadNotServedStale`
> (:176) (T50). External consumption runs over fs-meta's change stream/batches (`FsMetaDaemonWatch`,
> T22/T52); the concrete landed consumer is the webview reading generated metadata (T34: webviewd's SSE
> stream requires the daemon) — the file-sync tool that copies compiled classes and the JS documentation
> tool that regenerates artifacts are the bullet's illustrative examples of that same pattern. "The
> consumer never waits on, or races, the producer's disk write" is the design the session-snapshot model
> buys: the read face consults the session, not the producer's in-flight disk write.
>
> **T58 re-verified P2 step 4 — the handoff done-means (2026-12-13).** Three of the four proofs are
> pinned in `SourceStoreTest`, and the fourth is open. The two-builder consumption is demonstrated at the
> facility level under the section literally headed "the done means: both faces served" (:68):
> `writtenOutputIsServedFromMemoryWithoutReadingTheDisk` (:71) writes `A_CLASS` (standing in for builder
> A's output), reads it back in the same runtime, and asserts `contentReads() == 0` / `sessionHits() == 1`
> — "the read was served from the bytes the write recorded: no source was read from disk" (:79-82) — i.e.
> builder B consumes builder A's output without a disk round-trip; a literal two-generator integration run
> is the done-means framing beyond this single-store proof. The identity check is proven:
> `aCorruptDurableEntryFallsBackToDiskAndIsReported` (:154) and `aFileChangedAfterCachingIsRereadNotServedStale`
> (:176) (T50) — a tampered/corrupt entry falls back to the disk and is reported. "With the option off the
> run is exactly today's disk behavior": `diskModeIsInertAndReflectsTheFileOnDisk` (:116) and
> `cachedModeWritesBytesIdenticalToADirectWrite` (:136) (T50). The open item is the publication test
> against `fsmeta daemon`: a grep of every `*Test.java` finds **no** `publishStageFiles`/`StageFile`
> reference, so no test yet exercises the publication face against a real daemon — the machinery exists
> (T56) and the repo's existing pattern is the opt-in `FSMETA_BIN` daemon test (SourceListerDaemonTest
> :27-30, WatchedRegenerationDaemonTest, StalenessWatchCliAgreementTest), which such a test would follow.
>
> **T59 re-verified P4 — the conditional snapshot/query frame (2026-12-13).** A decision point, and the
> reserved slot is real in the fs-meta checkout: `FORMAT.socket.md`'s HELLO payload is `u8 capabilities`
> with "bit 0 = snapshot, bit 1 = changes_hash, bits 2..7 reserved" (:713), and the snapshot message is
> indeed open — "asks for a snapshot message that is not specified yet" (:654), "the snapshot message is
> not specified yet" (:772), with "a reserved bit never silently ignored" (:775, refused as
> `unsupported-capability`). So the protocol reserves exactly the slot the bullet names, and the frame
> itself is (correctly) unspecified — this is the conditional addition, not a landed one. The related
> existing command is `QUERY` (`0x17`, carrying `pattern_len`/`since_len`/`from`/`to` and a filter section,
> :159; T25 recorded 0x17–0x1a as superseding). The trio-lag trigger — "an `auto`-mode root asleep between
> passes can have a trio that lags until a subscriber wakes it" — is the design-stage characterization
> that would justify the step ("only if P2's trio-lag profile proves insufficient"), not a landed artifact.
> One citation accuracy: the bullet's "Per AGENTS.md § 2, a need that lands in fs-meta is moved to fs-meta
> and recorded, not worked around in JCodeBuddy" is a paraphrase — that exact sentence is not in AGENTS.md;
> the § 2 grounding is the frozen-`java-watch*` bullet ("a step that appears to need a `java-watch*` change
> is the signal to move that need to `fs-meta`… and to record the move; it is not a reason to edit the
> frozen group") plus the wider "reported, never worked around" principle (plans/unified-plan.md :217,
> DEC-027). "P2 may well be enough" leaves the step correctly open.
>
> **T60 re-verified the package-placement decision (2026-12-13).** This is the plan's decision #1 (Open
> decisions, :1424-1426): "`engine.source` (reading) vs a new `engine.store`. Proposal: `engine.source`
> for the store and lister (they are read-path concerns); facts stay in `engine.index`." The proposal is
> recorded but was settled and superseded — the maintainer settled the open decisions on 2026-12-12
> (:1404), and #1 "follows DEC-054 — `jcodebuddy-generator-core`, package `hr.hrg.jcodebuddy.generator` —
> superseding the `engine.source` proposal" (:1421-1422). The landed placement confirms the call:
> `SourceStore`, `SourceLister` and `SourceFacts` are all in `hr.hrg.jcodebuddy.generator` (T55), while
> `engine.source` holds the read/splice concerns instead (SourceReader, JavaSyntaxCheck, TreeQueries,
> SourceSplicer, EntryPoint, JavacPositions) and `engine.index` holds the index/metadata facts (ClassIndex,
> ClassRecord, MetadataCache, Staleness, SourceSlice, ContentHash, TypeFacts, AnnotationFacts). So the
> proposal's split (store+lister → `engine.source`, facts → `engine.index`) did not land as written: the
> facility's own `SourceFacts` sits with the store and lister in the generator package, and `engine.index`
> keeps the pre-existing index facts.
>
> **T61 re-verified the facility-lifetime decision (2026-12-13).** This is the plan's decision #2 (Open
> decisions, :1427-1430): "per runtime session (the runner owns it; cross-builder reuse) vs per
> `render()` pass (the pure half of the generators) vs per CLI invocation (validation + generation
> together). Proposal: session-scoped for the devrig runtime; per-pass for standalone CLI runs (one
> facility threaded through the sub-passes)." The proposal is recorded but was settled — the maintainer
> settled the open decisions on 2026-12-12 (:1404), and #2 is "session-scoped for the devrig runtime,
> per-pass for standalone CLI runs; the hash-keyed cache keeps a session-scoped instance correct under the
> watcher's regeneration" (:1410-1411). The landed lifetime confirms the settled call: SourceStore's
> in-memory layer "lives for the runner's session", and "a machine-wide cross-process cache is explicitly
> not the goal" (SourceStore.java :39-41) — session-scoped, the runner owns it; the write face records the
> bytes "so a later read in the same session is served from them" (:51-52) — the cross-builder reuse; the
> durable cross-run layers "stay `MetadataCache` (facts, on disk) and `ClassIndex` (types)" (:40-41) — the
> hash-keyed durable cache that keeps a session instance correct across regeneration. The runner
> "configures the mode from code and configs" and each generator keeps its `--cache-io` flag for
> standalone use (:58-60) — the per-pass / standalone half of the decision.
>
> **T62 re-verified the EntityRulesValidator-sharing decision (2026-12-13).** This is the plan's decision
> #3 (Open decisions, :1431-1434): the validator "runs *before* generation in the same invocation
> (`generate` → `runValidation`…); sharing the snapshot means the validator's parse is the generation's
> first parse. Needs a decision on ordering vs the `--validate=off|report|strict` modes." The ordering
> and the modes are real: `runValidation(sourceRoot)` is called at EntityMetadataGenerator :1650 (the plan
> cites :1649 — a one-line drift; a second call site is :2074), and `--validate[=MODE]` "run[s] the entity
> rules before writing (MODE: OFF, REPORT, STRICT)" (:1361), "Bare --validate means REPORT: print and
> continue. STRICT refuses" (:1362; modes parsed/uppercased at :888-893). The decision was settled
> 2026-12-12 (blockquote :1412-1414, matching DEC-055 #3, T46/T49): "context-scoped — the generation pass
> shares its snapshot (no re-parse), the `--validate` modes stay independent and validate the tree as
> found. This settles the ordering question: the two contexts never share a snapshot lifecycle." The
> sharing is not yet wired: EntityRulesValidator still parses the tree itself ("It parses the whole source
> set first…", :20-22, `SourceReader.readText` :134 — T49), so the settled context-scoped shape is the
> target, not the current state.
>
> **T63 re-verified the hipster-sql/ClassIndex decision (2026-12-13).** This is the plan's decision #4
> (Open decisions, :1435-1438), and it **stays open** — the maintainer settled the others on 2026-12-12,
> but "#4 (hipster-sql and `ClassIndex`), #5 (promotion of the shared writer helpers — F6's question) and
> #6 (the stray root copy) stay open" (:1405-1406); the plan "does not decide" whether hipster-sql adopts
> `ClassIndex` rows as a discovery shortcut. The two shapes the bullet contrasts are real: hipster-sql's
> discovery is its own walk (`EntityDiscovery.discover`, `read/EntityDiscovery.java:104` — `.java` suffix
> only, sorted; the plan's § 1 table), while hipster-ioc's generator reads the index and "parses nothing"
> — `IocContextGenerator` "[takes] an index, and it parses nothing. What it still reads is the file it
> <em>writes</em>, because cooperative [codegen…]" (IocContextGenerator.java :25), with `ContextReader`
> reading the `ClassIndex` rows (:67, :85) and `IocGeneration.index` building it (`ClassIndex.forPass`,
> :168-170). The bullet's quote ("the generator it serves parses nothing") is that `IocContextGenerator`
> line. "The store serves both shapes" is the plan's stance — the store is placed so the open #4/#5
> answers do not force a second move (cf. decision #5, :1439-1442).
>
> **T64 re-verified the shared-writer-helpers decision (2026-12-13).** This is the plan's decision #5
> (Open decisions, :1439-1442), and it **stays open** — "Where they land is F6's question" (:1405-1406
> lists "#5 (promotion of the shared writer helpers — F6's question)" among the open decisions). The
> cross-package usage the bullet describes is real: `CooperativeCodegen` (CooperativeCodegen.java :74) and
> `DivergenceReporter` (DivergenceReporter.java :48, which already "implements
> `hr.hrg.jcodebuddy.engine.DiagnosticSink`") both live in the entity package
> (`hr.hrg.hipster.entity.tooling`), and hipster-ioc imports both — `IocContextGenerator` runs generated
> text "through `CooperativeCodegen#reconcileMembers`" (:35, :102-103) and threads `DivergenceReporter`
> through `ContextReader`/`DependencyOrder`/`IocGeneration` (:3-4, :72, :197-198) — while hipster-sql has
> its own `CooperativePass` (CooperativePass.java :78, T47) rather than sharing `CooperativeCodegen`. The
> bullet's closing stance — "the source store should be placed so F6's answer does not have to move it
> twice" — is what decision #1's settled placement already delivers: the store landed in
> `hr.hrg.jcodebuddy.generator` (DEC-054, T60), outside the entity package.
>
> **T65 re-verified the stray-root-copy decision (2026-12-13).** This is the plan's decision #6 (Open
> decisions, :1516-1518), and it **stays open** — the maintainer's settled note lists "#6 (the stray root
> copy)" among the decisions that "stay open" (:1479), and the bullet is explicit: "Flagged, not deleted;
> the owner decides." The facts on the ground match the bullet: `hr/hrg/fsmeta/FsMetaDaemonClient.java`
> exists at the repository root — 663 lines (the read confirms "of 663") — with `package hr.hrg.fsmeta`
> (:3) and the javadoc "The Java client for the fs-meta daemon's Unix-socket protocol
> (`FORMAT.socket.md`)" — "a transport, not a watcher or a policy" (:18-21). It sits in the root-level
> `hr/` tree, outside every module's source root, so nothing compiles it. The consumption rule the bullet
> cites is real: AGENTS.md § 2's fs-meta bullet — "Consume the artifacts or the checkout — never a copy."
> So the stray copy is exactly what that rule forbids, and the plan leaves the call to the owner.
>
> **T66 re-verified the option's-name decision (2026-12-13).** This is the plan's decision #7 (Open
> decisions, :1531), and it was **settled** — the maintainer's note records "#7 The option's name:
> `--cache-io` (one CLI flag + matching request field)" (:1499); #7 is not in the "stay open" list
> (:1477-1479, which names only #4/#5/#6). The bullet's rationale matches the landed contract: the name
> says "cached file access", not "source cache", because the option covers outputs too — SourceStore's
> write face "record[s] the written bytes (path, content, WyHash) in `CACHED` mode" (SourceStore.java
> :51-52) — and in the runner "it is a configuration knob from code and configs, not a flag" (:58, "The
> runner configures the mode from code and configs"). The cited flag vocabulary is real and short:
> `--incremental` and `--force` are EntityMetadataGenerator CLI flags (:80, :79; parsed :937, :919) and
> `--prune-metadata` is HipsterSqlGenerator's (:202, :623; OrphanScan :25). One current-state note: the
> `--cache-io` flag itself is not yet wired into any generator CLI — a repo-wide grep finds it only in
> SourceStore's javadoc (:59, "each generator keeps one CLI flag"), matching T36's finding; the name is
> settled, the wiring pending.
>
> **T67 re-verified the publication-posture decision (2026-12-13).** This is the plan's decision #8 (Open
> decisions, :1549-1551), and it was **settled** — the maintainer's note records "#8 Publication posture:
> opt-in — publication rides the mode flag (only in `CACHED`), and per the proposal happens only when a
> daemon serves the root; no daemon ⇒ in-process handoff only" (:1514-1515); #8 is not in the "stay open"
> list (:1477-1479, which names only #4/#5/#6). The landed machinery enforces exactly this posture:
> `FsMetaDaemonWatch.publishStageFiles` (:120) returns `false` when no daemon serves the root — the
> `client == null` guard at :121-123 (T56) — so publication is daemon-conditional, never unconditional.
> The "same posture as P2's listing and `EntityBuildState`" parallel holds: `SourceLister` is
> daemon-first with a warned walk fallback (T52) and `EntityBuildState` is a daemon-generation marker
> (T53), so publication rides the same daemon-or-not condition. "No daemon ⇒ in-process handoff only" is
> the session snapshot (SourceStore, T57), and the disk write is unaffected either way (:1476). The
> rationale — unconditional publication "would make the generator's behavior depend on a host service the
> CLI does not require" — is why the posture is opt-in. Current state: the machinery exists but the
> runner-side enablement is not yet wired (zero `publishStageFiles`/`StageFile` references in
> generator-core main, T56), and the publication test against a real daemon is still open (T58).
>
> **T68 re-verified the where-the-runner-lives decision (2026-12-13).** This is the plan's decision #9
> (Open decisions, :1569), and it is **decided**, not open — the item itself records "decided 2026-12-12:
> a new published module `jcodebuddy/jcodebuddy-generator-core` (DEC-054 …; the maintainer's choice from
> this decision)." The record is DEC-054.md (Status: Trial, Date 2026-12-12, "Owners: maintainer (module
> choice 2026-12-12); implemented 2026-12-12", :3-5), whose Decision is to "Create a published module
> **`jcodebuddy/jcodebuddy-generator-core`** … the module placement is the maintainer's choice of 2026-12-12,
> from the plan's open decision #9" (:36-38). The module is published, not devrig: its pom describes it as
> "Published so every project's devrig can depend on it; the devrig modules themselves stay private
> (§ 1.1)" (jcodebuddy-generator-core/pom.xml :16). The three sub-decisions "named in the record and
> settled at implementation" all verify: the **serving half** of the `runner/` package — "MetadataAnalysisRunner
> stays in devrig (serving wiring, MetadataServer/MetadataMcpServer startup); MetadataAnalysis and
> InMemoryMetadataCacheProvider moved … to hr.hrg.jcodebuddy.generator.metadata" (DEC-054 :67-69, matching
> T55); the **facade's name** — "promoted as GeneratorRunner" (:70-72, the class T55 found at :8 "one
> place a caller reaches the engine, the registry and the batch processor"); and the **package** —
> "hr.hrg.jcodebuddy.generator" (:73-76, T60).
>
> **T69 re-verified the write-face-composition decision (2026-12-13).** This is the plan's decision #10
> (Open decisions, :1590-1592), and it was **settled** — the maintainer's note records "#10 Write-face
> composition: through the existing single write paths — `SourceSplicer`/`EntryPoint` for splices,
> whole-file writes for emitters — so every coordinated output is recorded once with its WyHash"
> (:1548-1549); #10 is not in the "stay open" list (:1477-1479, which names only #4/#5/#6). The landed
> write face enforces exactly this: `SourceStore.write` is documented as "Write one file through the
> facility's single write path. In `IoMode#CACHED` the written bytes — path, content, WyHash — are
> recorded in the session snapshot at write time" (SourceStore.java :281-282, "with its WyHash" :290),
> and the hash it records is the repository's one content hash — "WyHash64 over the LF-normalised UTF-8
> bytes … the same value `ContentHash#of(Path)` computes" (:346-347, computed at :350 via `ContentHash`).
> The splice paths the decision names are real and single: `SourceSplicer` and `EntryPoint` both live in
> `engine.source` (T60's glob; AGENTS.md — "SourceSplicer, the single one, in `jcodebuddy-core`'s
> `engine.source`"). So every coordinated output is recorded once, with its WyHash, through the existing
> write paths.
>
> **T70 re-verified the DEC-W008/W006/W009-relationship decision (2026-12-13).** This is the plan's
> decision #11 (Open decisions, :1608), and it was **settled** — the maintainer's note records "#11 DEC
> record: a new DEC realizing DEC-W008's P1/P2, cross-referencing W008/W006/W009" (:1565). The
> relationship the bullet describes is real on both sides. DEC-W008's P1 is indeed the unbuilt cache
> write-back: its status "stays **Proposed**: P1 (cache write-back), P1/P2 (`get` falling back to
> `parse`) and P2+ are still unbuilt" (DEC-W008.md :72-73), "`parse` MUST NOT write to any cache… Cache
> write-back is a separate concern (P1…)" (:108), and "Persisting `CacheEntry` records by hash… is
> deferred to P1. A `MetadataCacheWriter` component will handle write-back" (:146-148) — the facility's
> write side (SourceStore's write-face recording) is exactly this layer, and DISK mode is DEC-W008's
> no-cache contract (`parse` pure, :108/:207; SourceStore :38 "DEC-W008's pure `parse` contract is a
> layer this cache sits *over*, never in front of"). And the "new DEC" was recorded: **DEC-055** ("The
> joint source facility — one seam for listing, reading and writing…", Status Trial, implemented
> 2026-12-12) cross-references "[DEC-W008] (the no-cache `parse` contract whose P1/P1-P2 this builds
> on), [DEC-W006] (per-hash invalidation), [DEC-W009] (correlation storage)" (DEC-055.md :6) — so the
> facility landed as that decision's P1/P2 implementation, not a parallel mechanism.
>
> **T71 re-verified the verification-discipline bullet (2026-12-13).** This is the plan's Verification
> section (:1631-1632): "Each step lands with its own tests and the module gates; the full suite
> (`bun scripts/mvn-jdk25.js`) is on request only and is recorded as not run when it was not." Both
> halves hold on the tree. Each step does land with its own tests — `jcodebuddy-generator-core` carries
> 15 test files (`SourceStoreTest`, `SourceListerTest`, `SourceListerDaemonTest`, `SourceFactsTest`,
> `StalenessWatchTest`, `GeneratorRunnerTest`, `BatchProcessorTest`, `AutomationEngineTest`,
> `TransformationRegistryTest`, and the `watch/` and `metadata/` tests) — and the module gate is recorded
> green: "The module gate is green (`jcodebuddy-generator-core`: 105 tests, 0 failures)" (DEC-055.md
> :17-18). The full-suite rule is AGENTS.md's ("The full suite is on request only… A plan step's gate
> that names the full suite is not itself a request"). **Recorded honestly for this task:** the affected
> module's gate was not re-run fresh here — the iteration script (`mvn-fast.js`) cannot resolve a JDK in
> this sandbox, which blocks the script's piped-stdio spawn (the EPERM boundary; `java.exe` itself runs,
> JDK 25.0.3 confirmed via PowerShell, but the script's version read fails with or without
> `JCODEBUDDY_JDK25`) — so the recorded gate evidence stands in place of a fresh run; and the full
> suite was **not run — on demand**, per the maintainer's choice for this task and AGENTS.md's rule.
>
> **T72 re-verified the P1-evidence bullet (2026-12-13).** This is the plan's Verification section
> (:1649-1650): "P1's evidence is measured, not asserted: the `[parse-reuse]` counters and the read-path
> JMH benchmark before/after, with byte-identical generator output." All three pieces are on the tree.
> The `[parse-reuse]` counters are real and printed on every pass — "The parse-reuse counters of one
> pass (E10): the measurement the step's gate is stated in" (EntityMetadataGenerator.java :2103),
> emitted as "[parse-reuse] N file(s): X reused (Y decided by stat), Z missing entr(ies), P parse(s),
> F fallback(s)" (:3036-3039) — and they report rather than assert, "because a cache that silently
> stopped working looks exactly like one that works" (:2107-2108). The read-path JMH benchmark exists:
> `ReadPathJmhBenchmark` runs the two entry points a generator calls — `SourceReader#readText` and
> `JavaSyntaxCheck#inspect` — "against a small fragment, a real committed view, and the largest source
> file in the repository" (ReadPathJmhBenchmark.java :28-31). One honest caveat: that benchmark is
> "Absolute only… the shape to read out of these numbers is cost-per-KB and the guard's share of a
> read… compared against [the] next run" (:36-40), so the before/after cache signal is what the counters
> report — "a warm pass… reports parses == 0… a one-file edit reports exactly one parse" (:2105-2106) —
> not an in-run on/off comparison. And the byte-identical output is pinned by
> `SourceStoreTest.cachedModeWritesBytesIdenticalToADirectWrite` (SourceStoreTest.java :136), among the
> P1 "done means" DEC-055 records — "byte-identical output with the flag on" (DEC-055.md :14-16). The
> benchmark itself was not run here: it needs the `jmh` profile under JDK 25, which this sandbox's
> piped-stdio boundary blocks (as recorded for T71); the evidence is verified at source level.
>
> **T73 re-verified the P2-evidence bullet (2026-12-13).** This is the plan's Verification section
> (:1671-1673): "P2's evidence is a live-daemon test (the repo already has the pattern:
> `FsMetaClientDaemonTest`, `EntityBuildStateDaemonTest`, `WatchedRegenerationDaemonTest` run against
> `fsmeta daemon`) plus the no-daemon fallback test." The pattern is real and all three named tests
> exist. `FsMetaClientDaemonTest` is "The real integration: a Java client watches through the **Zig
> fs-meta daemon** over its Unix socket" (FsMetaClientDaemonTest.java :19) — it starts "`fsmeta daemon
> start --foreground`… edits a file and asserts the live batch" (:24; spawn at :55).
> `EntityBuildStateDaemonTest` (hipster-entity-tooling :46) and `WatchedRegenerationDaemonTest`
> (jcodebuddy-generator-core watch :39) share the shape — "Opt-in, exactly like `FsMetaClientDaemonTest`:
> point `FSMETA_BIN` at a built `fsmeta` binary" (WatchedRegenerationDaemonTest.java :29) — and the
> opt-in is deliberate so "the ordinary gate does not depend on a native toolchain"
> (EntityWatchDaemonTest.java :32-33). The no-daemon fallback is tested too: `EntityBuildStateTest`
> pins that "without a daemon there is no baseline and no event stream" the answer is a full pass, with
> fallbackReason "no fs-meta daemon" (:123, :643); `SourceListerTest` requires the no-daemon fallback to
> warn "once [per] episode" (:43, :304); `WatchedRegenerationFsMetaTest` asserts "there is no daemon in
> the empty runtime directory" (:77). The daemon tests were not run here — they are opt-in on
> `FSMETA_BIN` (a built Zig binary) and this sandbox's piped-stdio boundary blocks the daemon spawn (as
> for T71/T72); the evidence is verified at source level.
>
> **T74 landed the P1/P3 fallback evidence and P3's publication evidence (2026-12-13).** This is the
> plan's Verification section (:1693-1697): "P1/P3's fallback evidence is a forced-anomaly test: a
> corrupted cache entry or a mismatched identity must fall back to the disk path, complete the pass,
> and report the fallback — and a run with the option off must be bit-identical to today (the
> facility inert). P3's evidence is a two-builder single-runtime run (builder B consumes builder A's
> output from the facility without a disk read) plus a publication test against `fsmeta daemon` with
> the identity check proven."
>
> Two halves were already on the tree: the corrupted entry falls back and is reported
> (`SourceStoreTest.aCorruptDurableEntryFallsBackToDiskAndIsReported` :186), and the option-off run
> is inert and byte-identical (`diskModeIsInertAndReflectsTheFileOnDisk` :148,
> `cachedModeWritesBytesIdenticalToADirectWrite` :168). The mismatched-identity half was the gap:
> `serveIfValid` invalidated the entry `write()` had recorded, silently. `SourceStore` now marks
> those bytes a **handoff** entry — plan P3's consumption rule's verify-before-trust case
> (`SourceStore.java` :438, `serveIfValid` :267, `reportHandoffUnverified` :309): every serve
> re-checks the identity, and a handoff that can no longer be verified — its content moved past the
> recorded hash, or its stat or hash cannot be taken — falls back to the disk read and is reported
> through `problems()`; a read entry whose content legitimately moved on stays a silent invalidation,
> because a file changing is not a fault. Pinned by
> `aTamperedHandoffFileFallsBackToDiskAndIsReported` (:206 — the disk truth is served, exactly one
> fallback, the problem line names the handoff), and the read face's silence is pinned by
> `aFileChangedAfterCachingIsRereadNotServedStale` (:235) now asserting `problems()` empty.
>
> The two-builder run is `twoBuildersInOneRuntimeTheSecondConsumesTheFirstsOutputWithoutADiskRead`
> (:96, the builders at :287/:294): builder A writes through the facility, builder B consumes A's
> output from it (contentReads 0, sessionHits 1) and generates its own — the disk bytes correct, the
> problems empty. The generators' own migration onto the facility remains the open P1 step; this
> proves the coordination the migrated builders will use.
>
> The publication test is `StagePublicationDaemonTest` (:63, the statement at :89): a build step
> writes its artifacts through the facility, publishes them as an app batch with their identities —
> the raw-bytes WyHash, size and mtimeNs, the carrier `IncrementalBuildService.identityOf` uses —
> against a real `fsmeta daemon`, and the identity check is proven: the artifact is recorded with its
> true identity in `.fs-meta/stages/01/`, and a file published with a stale identity (tampered after
> the identity was computed) is recorded with its current bytes' hash, never the stale one's — the
> daemon's stat verification fails and it falls back to hashing the file itself (FORMAT.socket.md §
> APP_BATCHES), the daemon-side half of the same check the facility applies to its handoff bytes.
>
> Run: T74's statements are green on the module gate — `SourceStoreTest` 13/13;
> `StagePublicationDaemonTest` 1/1 and `WatchedRegenerationDaemonTest` 1/1 **against a real daemon**
> (`fsmeta` 0.3.17 on PATH, resolved through AGENTS.md's chain — the T73 note's "daemon spawn
> blocked" caveat is the Bun scripts' piped-stdio boundary, not a Maven/surefire spawn from
> PowerShell). The full module run: 108 tests, 1 failure, 1 skip — both pre-existing and unrelated
> to this diff. The failure is `SourceListerDaemonTest` (the P2 witness; never run on this machine
> before, `FSMETA_BIN` was unset): it expects `[src/A.java, src/B.java]`, but the daemon-served list
> is `[.gitignore, src/A.java, src/B.java]` — no lister rule excludes `.gitignore` itself
> (`FsMetaScanOptions.DEFAULT_IGNORED` is `.git`/`.fs-meta`; the fixture's rules are `node_modules/`
> and `*.log`), so the expectation is stale against the current rules; whether the listing carries
> `.gitignore` is a P2 product judgement that needs its own step — T74 did not touch `SourceLister`.
> The skip is `SourceListerTest`'s pre-existing assumption, identical before and after this diff.
> `WatcherBoundaryTest`'s cached green predates this diff and the cache cannot see the
> generator-core sources; its assertions were re-run directly over the six production roots — 99
> files, zero offenders. The full suite (`bun scripts/mvn-jdk25.js`): not run — on demand.
>
> **T75 verified the boundary bullet with fresh runs (2026-12-13).** This is the plan's Verification
> section (:1752-1753): "The boundary tests that must stay green throughout: `WatcherBoundaryTest`
> (no production writer, no `WatchService`), `EngineHasNoWatcherTest` (the engine takes no watcher),
> `DependencyBoundaryTest`." All three ran fresh against the current tree. Each host module was
> cache-restored — unchanged since the last gate, so a plain run would have skipped them — and each
> run first invalidated that module's entry with a temporary byte-level touch of one main source
> (restored byte-for-byte afterwards and verified; `-Dmaven.build.cache.skipSave=true` per the
> narrowed-run discipline; a comment-only POM edit does not invalidate — the extension normalises the
> POM — the source touch does):
>
> - `WatcherBoundaryTest` (jcodebuddy-watch) **3/3**: no production Java starts a `WatchService` and
>   no production Java publishes an `fs-meta` trio, across the six production source roots (99
>   files). T74's diff adds neither pattern — its assertions were also re-run directly over the
>   roots beforehand, zero offenders.
> - `EngineHasNoWatcherTest` (jcodebuddy-core) **2/2**: the engine's POM declares no watcher
>   dependency, and its sources name neither `hr.hrg.watch2` nor `WatchService` (DEC-038 — watching
>   is the host's job).
> - `DependencyBoundaryTest` (hipster-entity-tooling) **5/5**: no library module carries a JDBC or
>   validation dependency (the tooling's `jakarta.validation-api` stays `provided`, pinned 3.0.2), no
>   library source reaches `java.sql`, the DEC-021 feature table and `EnumConstantOrderChecker` name
>   the same features, and every ordinal-consuming emitter is driven by the ledger-ordered list
>   (F-35's structural guard).
>
> Run notes: Maven directly from PowerShell (the Bun scripts' piped-stdio boundary, as recorded for
> T71). generator-core's cache entry still predates T74 — its save was blocked by this sandbox's
> write boundary on `~/.m2/build-cache` — so `-am` runs rebuild it; a safe consequence, never a wrong
> answer. No production source was left modified: all three touches restored byte-for-byte, verified.
>
> **T71-T75 closure run — the missing tests, in one go (2026-12-13).** Requested by the user in this
> turn: the on-demand request the full suite needs. What ran, and what it proved:
>
> - **Daemon witnesses against the real `fsmeta` 0.3.17** (`FSMETA_BIN` set): `SourceListerDaemonTest`
>   **1/1** after fixing its stale expectation — both literals now include `.gitignore` (nothing in
>   `FsMetaScanOptions.DEFAULT_IGNORED` or the fixture's rules governs the `.gitignore` file itself,
>   and the walk face agrees, which is the test's own step-3 invariant); `FsMetaClientDaemonTest`
>   **1/1**. `EntityBuildStateDaemonTest` **fails 2/3, deterministically** (rerun-confirmed): after a
>   source write the client-side generation range stays empty (`baseline == head`), so `decide`
>   answers NOOP where INCREMENTAL is expected. First real run on this machine (T73 recorded it
>   not-run). Version skew is the standing suspect — the module compiles against the fs-meta
>   **0.3.16** jar while the binary is **0.3.17**, and the test's javadoc describes the daemon it was
>   written against. Not a gate blocker (the recorded gate runs without `FSMETA_BIN`, so the class
>   skips) and not one of the three boundary tests; aligning the fsmeta version and re-baselining
>   the test is its own step.
> - **The recorded gate ran and is green.** `bun scripts/mvn-jdk25.js` itself still cannot run here
>   (its JDK resolution uses piped stdio, which the sandbox refuses), so the gate was reproduced
>   directly: the exact `gate.js` value — `-o`, the 20 recorded modules, `-am`,
>   `maven.compiler.useIncrementalCompilation=false`, `clean package`, JDK 25 — plus the
>   `check-java-watch-consumers.js --strict` post-check. Run #1 failed at `hipster-ioc-tooling`: the
>   freshly shaded `hipster-entity-tooling` jar carried `META-INF/DUMMY.SF` + `DUMMY.DSA` from
>   janino/commons-compiler 3.1.12 (they entered the shade inputs recently — the previously installed
>   jar has no signature files) while still carrying lombok's processor services entry, so
>   ioc-tooling's javac `ServiceLoader` hit a broken signature digest. Fixed with the shade plugin's
>   documented hygiene for signed inputs — a `*:*` filter excluding `META-INF/*.SF|*.DSA|*.RSA`,
>   commented with the failure it prevents (a committed pom change). Run #2: **BUILD SUCCESS, all 22
>   reactor entries** — 885 tests, 0 failures, 4 skips across the nine modules that missed the cache
>   (the 4 skips: three daemon witnesses + one assumption — the recorded no-`FSMETA_BIN` posture);
>   the cache-hit modules were proven green by this session's fresh boundary runs. The entity-tooling
>   9-minute rebuild in both runs is the cache working as designed: generator-core's T74 diff
>   invalidates its whole downstream closure. Post-check: 0 consumers, 0 unexpected.
> - **Two exit-code/extension facts recorded, not chased.** Run #2's `mvn` exited non-zero despite
>   BUILD SUCCESS: the build-cache extension's `Cannot read local build` on `hipster-ioc-test` — its
>   entry directory does not exist (nothing to delete; the read path throws on a missing entry
>   directory and leaks the non-zero exit while catching it and continuing; a clean miss on an
>   existing entry directory exits 0). Local-state quirk; the clean fix is an extension upgrade or
>   creating the missing directory outside the sandbox. And the `-Pjmh` compile warned that
>   metadata-arena's local cache "might be inconsistent" after a failed cleanup — the same `~/.m2`
>   write boundary; arena is outside the gate set.
> - **The JMH benchmarks ran** (T72's recorded "not run"). `scripts/run-jmh.js` cannot run as
>   committed in this sandbox: its bootstrap `install` writes `~/.m2` (refused), `mvnd` is first on
>   PATH (registry outside the workspace), and its rootDir-joined module paths are stale — the
>   benchmark modules live under `hipster-entity/` and `jcodebuddy/`. Its steps were reproduced
>   manually with the real launcher and correct paths (bootstrap install skipped — the siblings are
>   already installed; javac needed an `@argfile` for the 161 generated runner sources): short
>   profile per the script's own smoke settings (1 fork, 2×1 s), **68 entries, exit 0, 4 m 56 s**,
>   results in `target/jmh/results-smoke.json` — the EEnumSet, EEnumSetTracking, MethodLookup and
>   parameterised ArenaIndex families all ran. Not decision-grade, by design; the recorded evidence
>   tables read back `results.json`.
>
> Net for the five tasks: T72-T75 stand as recorded and reinforced. T71's evidence is now complete —
> the recorded gate ran green (reproduced) and every "not run" item above is either run or explicitly
> classified. The full suite was run on request, never speculatively.
>
> **Full-access verification of the three recorded boundaries (2026-12-13, same day).** The session
> policy moved to full access, and each sandbox-bound item was re-verified with the real tool:
>
> - `bun scripts/mvn-jdk25.js` — the recorded gate script itself — ran end to end: **exit 0**, BUILD
>   SUCCESS on all 22 reactor entries, its own `check-java-watch-consumers.js --strict` post-check
>   included (158 ms). T71's verification path now passes through the real script, not only the
>   reproduction above.
> - Cache saves work: every gate module now holds fresh entries (the T74-era staleness and the
>   pre-shade-fix entity-tooling entry are replaced), so `-am` runs stop rebuilding the cascade.
> - The `hipster-ioc-test` exit-code anomaly is resolved by its own cause: the run saved the missing
>   entry directory, and the read path is clean on an existing entry — a follow-up `test`-goal run
>   missed legitimately (`test` and `clean package` checksum differently), built, saved, **exit 0**,
>   no extension error. The gate script's mvn exited 0.
> - `scripts/run-jmh.js` is broken as committed, sandbox-independent: its bare-name `-pl` list fails
>   to resolve ("Could not find the selected project in the reactor: hipster-entity-api") and its
>   rootDir-joined module paths predate the move under `hipster-entity/` and `jcodebuddy/`. Repairing
>   it is a repo-tooling step of its own; the benchmark substance ran manually (above).
>
> Sealed 2026-12-13 at the user's request: T71-T75 all complete.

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
