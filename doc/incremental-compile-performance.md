# Incremental compile performance — improvement record

> Living record of the measured latency work on the IntelliJ incremental compiler
> (`webview/webview-intellij-incremental` + `jcodebuddy/jcodebuddy-compile`).
> Companion: [doc/incremental-compiler-intellij.md](incremental-compiler-intellij.md) — the plugin's user
> guide; its *Logs* section describes the profile line this document quotes.
> Numbers are measurements from a reference project unless labelled *expected*; a figure that has not been
> measured says so.

## 1. What was measured (0.1.197)

The measurement patch made every compile pass report its own costs: `beginCompile()` snapshots a
`CounterBaseline`, `lookupProfile()` reports per-pass deltas (the accessors — `lookupProbes()`,
`readerHitCount()`, `writtenCount()` — stay cumulative, and a test pins that), and the profile line gained
`finds/miss/findMs/pkg`. New counters: `dirStats`, `dirListings`, `dirListNanos`.

Single-file edit on reference project, batches 3676/3677 (identical shapes), 2026-12-20:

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
[plan/surveys/ecj-resolve-investigation.md](../plans/archive/single-file-incremental-compile-latency/surveys/ecj-resolve-investigation.md).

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

## 4. Effect — measured on the next build (0.1.199, reference project 18:23)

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

## 5. Round 2 — the residual, the TSV re-read, the per-step split (0.1.202)

Round 2 of the plan ([plans/archive/single-file-incremental-compile-latency/latency-investigation.md](../plans/archive/single-file-incremental-compile-latency/latency-investigation.md)) targeted what
round 1 left standing: `other` 8–14 ms high / 35–58 ms low, `changeSet` ~2/~5 ms, `findMs` 9–10 ms for
699 finds. Three of the four threads landed code here, and § 5.1 carries their first measurement —
which named the residual and led to one more fix landing the same round. The plan's protocol gates
every number: same power state, ≥3 passes, median and spread.

**A — the `other` residual got stage marks.** Three new `PassBreakdown` stages: `postCompile`
(`rememberHashes` + `clearProjectViewProblems`, the IDE bookkeeping inside the root loop),
`memoryReport` (the `logCompilerMemory` diagnostic) and `rememberPass` (the in-memory pass snapshot).
The batch header line now falls inside `changeSet` instead of standing before it unattributed. A new
`measure()` helper nets the `log()` self-charge out of a wrapped stage, so no nanos are counted twice.

Two corrections to the plan's suspect list, both from reading the code rather than the numbers:

- The plan's `rememberPass` suspect — "the batch-marker disk write" — is stale: `rememberPass` is
  in-memory only, and the marker write (`coordinator.saveMarker`) happens in the caller *after*
  `apply()` returns — outside the measured window entirely, past the Change-to-disk line. The
  Change-to-disk comment that still claimed the marker was corrected.
- A fourth suspect the plan did not name: `logCompilerMemory` → `memoryStats()` walks the whole JAR
  index map (plus the package set and the JDK type cache) on **every** pass — pure CPU that scales
  with the core, exactly the `other` profile. It is now the `memoryReport` stage; whether it
  dominates is the reference project's answer, not this document's.

**B — the per-pass TSV re-read is gone.** `applyBatchInternal` called `storedClassHashes()` — a
re-read and re-parse of ~3,000 lines of `class-hashes.tsv` — on every pass, solely to feed the drift
check. The check now compares against `ClassOutputStore.ownClassHashes`, the in-memory map: loaded at
startup, fed by the writer, pruned with the store. The map is strictly better than the file — the
file is a debounced mirror only this plugin writes, and an identity the writer recorded but the file
has not flushed yet is visible to the map, where the file-based check read "no expectation, not
drifted" and could miss a real overwrite inside the debounce window. `storedClassHashes()` stays for
the recovery and Diagnose paths; they are not hot passes. Expected: trims `changeSet` (~2 ms high /
~5 ms low); pending measurement.

**C — the finds got a per-step time split.** The profile line already split reached/answered per
step; it now carries each step's wall time too — `source reached=… answered=… (0.1ms), bin …` —
measured with one clock read per step transition in `findByKey` (at most six per find, a fraction of
a microsecond against the ~13 µs a find costs). The baseline-delta contract holds: the line
describes the last compile, nanos included. Which step dominates the 9–10 ms is the next
measurement; the suspects stay the plan's — `toKey` allocation, the jar-step index path, the
nested-type probe.

**D — untouched**, as the plan says: exploratory, and it needs the A/C data first.

### 5.1 First round-2 measurement — the residual named (reference project, 2026-12-20)

Three consecutive single-file passes (batches 3695–3697), one file / one class each, 165 finds per
pass, high power. The stage marks did their job:

| Pass                       | passMs | memoryReport | other | Change-to-disk |
| -------------------------- | ------ | ------------ | ----- | -------------- |
| 1 (first after IDE start)  | 28.92  | 19.56        | 0.95  | 29.16 ms       |
| 2                          | 15.63  | 7.77         | 0.09  | 15.61 ms       |
| 3                          | 14.65  | 7.80         | 0.08  | 14.63 ms       |

- **The `other` residual collapsed from the plan's 8–14 ms to 0.08–0.95 ms — and `memoryReport` is
  what ate it**: the per-pass `memoryStats()` walk over 153,493 indexed types measured 7.77/7.80 ms
  (≈52% of a warm pass) and 19.56 ms on the first. Warm-pass spread was 0.03 ms — clean signal.
  Thread B's win is visible beside it: `changeSet` = 0.17–0.33 ms.
- **The fix, landed the same round**: the index's byte counters (`jarIndexBytes`, `packageBytes`,
  `jdkIndexBytes`) are maintained incrementally now — the JAR index is recomputed only when
  `index()` (re)builds it, packages are charged at add, the JDK cache at `rememberJdkType` — so
  `memoryStats()` is O(1) with the same formula and constants. Pinned by
  `memoryStatsTrackTheCachesWithoutWalkingThemPerCall`; 35/35 jcodebuddy-compile tests, plugin suite
  green, `buildPlugin` exit 0. Expected: `memoryReport` → ~0.0x ms and the warm pass → ~7 ms
  (**predicted; pending re-measurement**).
- **Thread C's reading for this shape**: `findMs` = 2–3 ms, of which the directories step is
  2.4–2.6 ms (~85%); bin 0.2, jar 0.3, jdk 0.1 ms. The directories cost is the first-miss path —
  the per-directory `dirKey` string work in `isDeclaredOutput`/`writtenOf`/`originOf`, recomputed
  per lookup. That is the next optimization candidate, gated on its own measurement.
- **The remaining non-ECJ terms, for the ranking**: `saveHashes` = 0.49–0.77 ms — T4 debounced the
  file write, but the compile-thread `Map.copyOf` of the ~3.7k compiled-hash map rides every pass;
  `publish` 0.03–0.14, `postCompile` 0.12–0.15, `log` 0.11–0.41 ms.
- **The ECJ floor for this shape**: `ecj` = 5.6–6.9 ms (resolve 3, analyse 1, gen 1–2, write
  0.16–0.20) — after the memory fix this is the dominant term, which is thread E's territory.
- **The build under test**: 0.1.202 — the distribution zip's bundled `jcodebuddy-compile` jar is
  byte-size-verified against the one installed to `~/.m2` after the memory fix. The
  re-measurement that turns § 5.1's prediction into a measurement is pending.
- **What's next, ranked by the measured terms**: the directories step's dirKey churn (~2.6 ms —
  thread C's named candidate) → `saveHashes`' compile-thread copy (~0.5–0.8 ms) → the ECJ floor
  (5.6–6.9 ms — thread E's territory, a separate class of decision).

### 5.2 Re-measurement, directories named, dirKey fix (reference project, 2026-12-20)

0.1.202 re-measured on the 1161-find shape — the same shape § 1 baselined at 0.1.197 (batches
3706/3707, one file / two classes each, high power):

| Term                          | Pass 1             | Pass 2             | Reading                                                                       |
| ----------------------------- | ------------------ | ------------------ | ----------------------------------------------------------------------------- |
| `memoryReport`                | 0.15 ms            | 0.13 ms            | **the memory fix, confirmed by measurement** (was 19.56 / 7.77–7.80 in § 5.1) |
| directories step              | 21.4 ms            | 14.9 ms            | **the dominant step named** — ~85% of `findMs` (26/18)                        |
| `passMs` / Change-to-disk     | 40.95 / 40.93      | 31.10 / 31.09      | under the plan's 49–62 ms bar                                                 |
| `ecj`                         | 39.06 (resolve 29) | 29.26 (resolve 20) | the dominant term once the rest is gone                                       |

- Against the § 1 baseline for the same shape (0.1.197: `passMs` 463.63/450.98, `findMs` 400/393,
  12,067 directory stats): **`passMs` ~14×, `findMs` ~20×**, with zero filesystem discovery.
- The directories step was measured to the line: `isDeclaredOutput`/`writtenOf`/`listedOf`/
  `originOf` each rebuilt `dirKey` — toAbsolutePath + normalize + toString + toLowerCase, three or
  four allocations — per question, per directory, per lookup, for the same fixed directory set
  (~1090 first-miss loops per pass).
- **The fix (0.1.203)**: the dirKey cache per Path (the shape `WriteRegistry` already used — the
  precedent this pattern had), a `declaredOutputKeys` set built in `setOutputDirectories` (the
  declared-output question is now one `contains`), and `binKey` built once. Per-visit cost is one
  hash lookup plus one set contains; string work happens on the first visit per directory only.
  The semantics are pinned by the existing 35 tests — notably
  `outputPresenceIsAnsweredFromKnowledgeNotFromDisk`, which pins the declared-output path
  end to end. 35/35 green, `buildPlugin` exit 0.
- Predicted, pending re-measurement: directories → sub-ms per step; warm pass → ~17–19 ms. The
  ranked remainder: ECJ floor (resolve 20–29 ms — thread E), `saveHashes`' compile-thread copy
  (0.77–0.79 ms), the bin step's deliberate read-through stat (1.3–1.8 ms for 68 answers).
  (§ 5.3 measured it.)

### 5.3 The dirKey fix, confirmed by measurement (reference project, 2026-12-20)

0.1.203, the same 1161-find shape, three consecutive passes (batches 3714–3716), high power:

| Batch | passMs | ecj (resolve)      | findMs (directories) | memoryReport | Change-to-disk |
| ----- | ------ | ------------------ | -------------------- | ------------ | -------------- |
| 3714  | 16.18  | 15.19 (10)         | 4 (1.9)              | 0.07         | 16.17 ms       |
| 3715  | 23.77  | 22.16 (15)         | 5 (2.5)              | 0.15         | 23.75 ms       |
| 3716  | 14.00  | 12.80 (7)          | 3 (1.7)              | 0.11         | 13.98 ms       |

Median `passMs` **16.18 ms**, spread 14.00–23.77 — batch 3715's resolve=15 is the outlier, and
the spread is ECJ resolve carrying it, per the plan's thread-F variance protocol.

- **The directories step: 14.9/21.4 → 1.7–2.5 ms (6–12×)** — the dirKey cache, confirmed by
  measurement. § 5.2 predicted sub-ms; the measurement says 1.7–2.5, so the prediction was
  optimistic by that much — honest numbers only. The step now costs what its remaining hash
  lookups cost, not what the string builds cost.
- `findMs`: 26/18 → **3–5 ms** (~6×). The whole lookup path is now ~25% of the pass at median.
- **Change-to-disk median 16.17 ms — against the plan's 49–62 ms bar: ~3–4× under it.** Against
  § 1's baseline for this shape (0.1.197: `passMs` 463.63/450.98): **~28×**; `findMs` ~100×.
- **ECJ is now the dominant term: 12.80–22.16 ms (median 15.19) = 79–94% of the pass**, resolve
  7–15 (median 10). That is thread E's territory: below this line is unit batching, ECJ
  configuration, or a different compiler — each a separate decision with its own risks.
- The remaining non-ECJ terms, measured: `saveHashes` 0.38–0.41 (the compile-thread `Map.copyOf`),
  `changeSet` 0.17–0.33, `postCompile` 0.13–0.19, the bin step 0.5–0.8 (68 answers, the
  deliberate read-through stat), jar 1.2–1.7 (41 answers + map misses), jdk 0.2–0.4, nested 0–1.
- `memoryReport` holds at 0.07–0.15 — § 5.1's fix, still measured.

## 6. Change history — this session (uncommitted tree)

| Version           | Change                                                            |
| ----------------- | ----------------------------------------------------------------- |
| 0.1.194           | Round-1 latency worklog T1–T5 (commit e33692e): PassBreakdown, maintained output counts, debounced persistence, coalesced UI refresh |
| 0.1.195–0.1.196   | Reader-cache persistence, cross-module WriteRegistry, diagnostics |
| 0.1.197           | Measurement patch: per-pass profile deltas, `dirStats`/`dirListings`/`dirListNanos` counters, `originOf()` wired into all `readClassFile` call sites, `FindStats.packageCalls/packageNanos`, `logCompilerMemory(phase, compiler)` |
| 0.1.198           | Listing walk — rejected (§ 2), superseded                         |
| 0.1.199           | Knowledge-only directory answers (§ 3)                            |
| 0.1.201           | Round-1 knowledge-only answers + measurement patch (commit 7ba3ad7; §§ 3–4 narrative says 0.1.199 — the version the commit landed at is 0.1.201) |
| 0.1.202           | Round 2 (§ 5): `other` stage marks (`postCompile`/`memoryReport`/`rememberPass` + `measure()`), in-memory drift check (no per-pass TSV re-read), per-step find nanos; O(1) memory counters (§ 5.1, the measured 7.8 ms residual) |
| 0.1.203           | Round-2 follow-up (§ 5.2): dirKey cache per Path + `declaredOutputKeys` set + `binKey` — the measured 14.9 ms directories step, confirmed at 1.7–2.5 ms (§ 5.3) |
| 0.1.204           | Compiler-level reporting: the build log and Diagnose `[compiler levels]` state the decided Java version and class-file major per module and for the project, and Diagnose compares the decided version against the class files the output actually holds |
| 0.1.205           | `PomCompilerLevel` reads the compiler plugin's `<configuration>` (`release`/`source`/`target`, direct and managed, `${...}` resolved, profiles stripped) — reference project states its level there (`<source>${java.version}</source>`, 21), which the property-only reader missed, so the plugin emitted Java 25 bytecode for a Java 21 build |

Ground rules this work stays inside (AGENTS.md): one content hash, WyHash64 only (§ 0.1); fs-meta is the
watching primitive (§ 2); the plugin never invokes Maven (§ 2); `java-watch*` is frozen (§ 2).
