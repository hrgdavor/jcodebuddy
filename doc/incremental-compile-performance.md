# Incremental compile performance — improvement record

> Living record of the measured latency work on the IntelliJ incremental compiler
> (`webview/webview-intellij-incremental` + `jcodebuddy/jcodebuddy-compile`).
> Companion: [doc/incremental-compiler-intellij.md](incremental-compiler-intellij.md) — the plugin's user
> guide; its *Logs* section describes the profile line this document quotes.
> Numbers are measurements from `nexios-server` unless labelled *expected*; a figure that has not been
> measured says so.

## 1. What was measured (0.1.197)

The measurement patch made every compile pass report its own costs: `beginCompile()` snapshots a
`CounterBaseline`, `lookupProfile()` reports per-pass deltas (the accessors — `lookupProbes()`,
`readerHitCount()`, `writtenCount()` — stay cumulative, and a test pins that), and the profile line gained
`finds/miss/findMs/pkg`. New counters: `dirStats`, `dirListings`, `dirListNanos`.

Single-file edit on nexios-server, batches 3676/3677 (identical shapes), 2026-12-20:

- `passMs` = 463.63 (pass 1), 450.98 (pass 2)
- ECJ = 445.96 — parse = 2, **resolve = 367**, analyse = 9, gen = 35, write = 0.44
- lookup profile: finds = 1161, miss = 992, findMs = 400 (pass 2: 393)
- filesystem: **dirStats = 12067**, dirListings = 0, probes = 0
- steps answered: bin = 68, dirs = 3, jar = 41, jdk = 0; directories reached = 1093; readerHits = 71,
  written = 2

The reading: name-environment lookups were ≈ 90% of ECJ time, and 12,067 `Files.isRegularFile` stats at
~33 µs each ≈ 400 ms — the entire resolve cost. The mechanism: ~1090 misses × ~11 declared sibling output
directories, every miss stat-probing every directory. Declared outputs never got a listing, because the
declaration-time listing was dead code (it built a listing and cleared it one line later — §4).

Honest correction: the "ECJ floor" theory — that the resolve time is irreducible ECJ work — was wrong.
The investigation that killed it, with its three corrections, is
[plan/surveys/ecj-resolve-investigation.md](../plan/surveys/ecj-resolve-investigation.md).

## 2. What was rejected (0.1.198) — folder discovery in the compile path

A per-compile listing walk (one `Files.walk` per declared output) was arithmetically correct — one walk
replaces twelve thousand stats — but the direction was rejected: **the compile path does not enumerate
folders, full stop.** The watching primitive is fs-meta (AGENTS.md § 2: use the shared primitives rather
than inventing another tracker), and the build's own knowledge is the authority on the build's own
outputs. The 0.1.198 zip was built, never presented, and superseded by § 3.

## 3. What shipped (0.1.199) — knowledge-only directory answers

Presence in an output directory is answered from what the build knows, never from the disk:

- **WriteRegistry directory attribution** (`jcodebuddy-compile`): `recordWrite(directory, typeKey)` bumps
  the write sequence and records which directory the type lives in; `writtenTo(directory, typeKey)` is
  the lookup the directories step asks; `seed(directory, typeKey)` records knowledge without a sequence
  bump, so seeded types never invalidate cached readers. Directory keys normalize like
  `CachingNameEnvironment.dirKey` (absolute, normalized, lower-cased) so a classpath entry and the
  IDE model's output path match.
- **The writer feeds it**: `markWritten(directory, typeKey, bytes)` attributes every class file the build
  writes. One registry per project (`IncrementalBuildService`) is wired into every compiler, so a module's
  writes are visible to every other module's environment — the cross-module case the per-compiler written
  set could not describe.
- **The persisted store seeds it**: `ClassOutputStore.seedWriteRegistry` derives (output directory, type
  key) from each path in `class-hashes.tsv` — the identity of every class file this compiler wrote, fed
  by the writer, never by a walk — and seeds the registry at compiler creation. Cross-session knowledge
  with zero discovery. The inference chain is exactly the one the watching setup provides: fsmeta tracks
  sources → a source change recompiles → the writer records the class → every module resolves it from
  knowledge.
- **The directories step**: written-set → registry → read-through. Knowledge-absent answers NO with zero
  filesystem access (the 992 misses per pass cost one set lookup each). Knowledge-present reads the class
  file; a phantom entry (the file deleted behind the build's back) costs a bounded stat miss and falls
  through to the jar and JDK steps.
- **Dead code removed**: `setOutputDirectories` built a declaration-time listing of each output and then
  cleared `directoryTypes` one line later — the walk was pure waste, and its clearing is why every
  lookup fell to the stat probe. Gone.
- **Non-declared classpath directories** (library folders — zero in Maven projects) keep the per-compile
  listing; they are not the build's outputs, so the build holds no knowledge of them.

**Stated tradeoff**: classes written by a tool other than this plugin are invisible to the knowledge —
the store's own philosophy ("another tool's classes are deliberately absent"). Under a workflow where
the plugin is the builder and fs-meta catches every source change, that is complete. If an external build
(IDEA make, Maven) ever runs concurrently, the remedy is a cold-start fallback — not re-adding disk
probing to the lookup path.

## 4. Effect — measured on the next build (0.1.199, nexios-server 18:23)

The expectation was: `dirStats=0 dirListings=0`, `findMs` collapsing toward the read-only cost of the
answered types, warm passes served from the reader cache. The verification log (batches 3680/3681, two
passes, both `cache=warm`):

- `dirStats=0, dirListings=0(0ms), probes=0 (bin=0, dirs=0)` — the twelve thousand stats are gone;
  nothing in the lookup path touches the disk.
- `directories answered=144, bin answered=1, readerHits=145` — every answered lookup was served from
  the reader cache: zero file reads for presence or content. The two rewritten classes (`written=2`)
  were answered from the bytes the writer handed the cache.
- `findMs=46/35` for `finds=699` — ~50–66 µs per find, against ~344 µs per find in the 18:08 baseline
  (12,067 stats ≈ 10 per find × ~33 µs). The 410 misses cost set lookups and in-memory index steps
  only.
- `passMs=218.61/169.48`, `ecj=164.49/135.18 (resolve=129/102)` — against 463.63 / 445.96
  (resolve=367) at 18:08.

Honesty note on the comparison: the two logs are not the same workload — 699 finds vs 1161, and a
different module (types=153,493 vs 159,050) — so the headline is the mechanism counters (`dirStats`
12,067 → 0) and the per-find cost, not the absolute `passMs` delta. On identical workload the old code
would have stat-probed ~410 misses × ~11 declared dirs ≈ 4,500 stats ≈ 150 ms; the new code pays zero.

What remains, for the next round if wanted: `pkg=79/47ms` — the package step is now essentially the
whole `findMs` (~0.6 ms per package call), and the pass breakdown's `other` residual is ~47 ms / ~27 ms
outside ECJ. Both are an order of magnitude below what this change removed.

Tests pin the contract (32/32 green at 0.1.199):
`outputPresenceIsAnsweredFromKnowledgeNotFromDisk` — a knowledge-present type costs exactly one probe
(the read itself); a knowledge-absent type costs zero. `theProfileLineDescribesOnlyTheLastCompile` pins
that the profile line reports per-pass deltas while the accessors stay cumulative.

## 5. Change history — this session (uncommitted tree)

| Version           | Change                                                            |
| ----------------- | ----------------------------------------------------------------- |
| 0.1.195–0.1.196   | Reader-cache persistence, cross-module WriteRegistry, diagnostics |
| 0.1.197           | Measurement patch: per-pass profile deltas, `dirStats`/`dirListings`/`dirListNanos` counters, `originOf()` wired into all `readClassFile` call sites, `FindStats.packageCalls/packageNanos`, `logCompilerMemory(phase, compiler)` |
| 0.1.198           | Listing walk — rejected (§ 2), superseded                         |
| 0.1.199           | Knowledge-only directory answers (§ 3)                            |

Ground rules this work stays inside (AGENTS.md): one content hash, WyHash64 only (§ 0.1); fs-meta is the
watching primitive (§ 2); the plugin never invokes Maven (§ 2); `java-watch*` is frozen (§ 2).