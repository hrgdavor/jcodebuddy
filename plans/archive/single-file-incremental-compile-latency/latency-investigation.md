# Single-file latency — investigation plan, round 2

> Status: done and archived (2026-12-20) — threads A, B and C landed and are confirmed by re-measurement;
> D was exploratory; E is the declared boundary: below the ECJ floor is a separate decision, not pursued.
> Siblings: [plan.md](plan.md) (the original latency plan),
> [surveys/ecj-resolve-investigation.md](surveys/ecj-resolve-investigation.md) (what the measurements killed),
> [doc/incremental-compile-performance.md](../../../doc/incremental-compile-performance.md) (the measured record).
> Every number below is measured on reference project 2026-12-20 (0.1.201); predicted figures say so.

## The bar

A single-file edit, save → class files on disk (`Change-to-disk` line). Current measured state:

|                             | high power            | low power  |
| --------------------------- | --------------------- | ---------- |
| known → saved               | **49–62 ms**          | 159–199 ms |
| ecj (resolve / gen / parse) | 38–45 (25–33 / 7 / 3) | 94–156     |
| other (unattributed)        | 8–14                  | 35–58      |
| findMs (699 finds)          | 9–10                  | 31–70      |
| changeSet / saveHashes      | ~2 / ~0.7             | ~5 / ~1.5  |

The low-power numbers scale ~3–4× with the CPU on identical lookup shapes: pure CPU work, zero I/O.
Investigation targets the high-power numbers; low power is the same code on a slower core.

> **Round-2 measured state (2026-12-20, 0.1.203, 1161-find shape, three passes — doc § 5.3):**
> known → saved median **16.17 ms** (13.98–23.77), `ecj` median 15.19 ms = **79–94% of the pass**
> (resolve 7–15), `findMs` 3–5 ms, `other` ≤ 0.11 ms, `changeSet` 0.17–0.33 ms. The table above is
> the 0.1.201 record on a 699-find shape and stays as the record.

Already dead, measured, do not re-litigate: per-lookup stat probes (12,067/pass), folder listings,
package-dir stats (`isPackage`), hashing answered types, discovery of any kind in the lookup path.
The compile path touches no disk for presence — knowledge (registry + persisted store + fs-meta events)
is the authority. That boundary stands; nothing below may re-add a probe.

## Threads, in working order

### A. Name the `other` residual — 8–14 ms high, 35–58 ms low

> **Status 2026-12-20 (0.1.202): measured, suspect named, fix landed — awaiting re-measurement.**
> Three warm single-file passes on reference project (batches 3695–3697): `other` collapsed from this
> section's 8–14 ms to **0.08–0.95 ms**, and `memoryReport` — the fourth suspect below, the unnamed
> one — measured **7.77/7.80 ms (≈52% of a warm pass) and 19.56 ms on the first pass**: the
> `memoryStats()` walk over 153,493 indexed types, exactly the CPU-scales-with-the-core profile.
> The fix is in: the index's byte counters are maintained incrementally (JAR index recomputed only
> at `index()`, packages at add, JDK cache at `rememberJdkType`), so `memoryStats()` is O(1) with
> the same formula. Predicted next: `memoryReport` → ~0.0x ms, warm pass → ~7 ms — **pending
> re-measurement**, numbers in doc/incremental-compile-performance.md § 5.1. The stage marks also
> cleared the listed suspects: `postCompile` 0.12–0.15 ms, `rememberPass` 0.00–0.01 ms. Two
> corrections to this section, from reading the code: the `rememberPass` suspect is stale —
> `rememberPass` is in-memory only, and the marker write (`coordinator.saveMarker`) happens in the
> caller after `apply()` returns, outside the measured window entirely (the Change-to-disk comment
> that claimed the marker was fixed). And the fourth suspect this section did not name —
> `logCompilerMemory` → `memoryStats()` walking the whole JAR index map per pass — is the one that
> was measured, found and fixed.
>
> **Re-measurement (0.1.202, batches 3706/3707, 1161-find shape): the fix is confirmed by
> measurement** — `memoryReport` = 0.13–0.15 ms (was 19.56 first / 7.77–7.80 warm). Prediction met.

Unattributed wall time in the pass. Suspects, named to the line in `IncrementalBuildService`:

- `:3026-3028` — `rememberHashes(changed)` + `clearProjectViewProblems(changed)`: IDE view work after a
  successful compile, no stage mark. `clearProjectViewProblems` touches the IDE problem view; view APIs
  can cost milliseconds and are the first suspect for a residual that scales with CPU.
- `:3052` — `rememberPass`: the batch-marker disk write (`Saved fs-meta batch marker …`), no stage mark.
- pass head (`:2889`) — the `Batch: changed=…` log line, before `changeSetStart`.

Method: add `PassBreakdown` stages (e.g. `postCompile`, `rememberPass`), measure, and only then decide
what to move off the critical path (e.g. marker write after the summary line, view refresh on a later
tick — each a judgement with a UX cost, recorded before doing it). Expected: `other` → under ~3 ms if
the suspects are what they look like. Risk: low; pure measurement first.

### B. The per-pass TSV re-read — `:2898`

> **Status 2026-12-20 (0.1.202): landed.** The drift check now compares against
> `ClassOutputStore.ownClassHashes` — the in-memory map (loaded at startup, fed by the writer,
> pruned with the store) — and the per-pass `storedClassHashes()` re-read is gone from
> `applyBatchInternal`. The map is strictly better than the file: the TSV is a debounced mirror
> only this plugin writes, and an identity the writer recorded but the file has not flushed yet is
> visible to the map, where the file-based check read "no expectation, not drifted" and could miss
> a real overwrite inside the debounce window. `storedClassHashes()` stays for the recovery and
> Diagnose paths. Pinned by `ClassOutputStoreTest.theDriftCheckReadsTheInMemoryStoreNotThePersistedFile`.
> The `changeSet` delta is the next measurement's job.

`storedClassHashes()` re-reads and re-parses `class-hashes.tsv` (~3,000 lines) on **every** pass, while
`ClassOutputStore.ownClassHashes` already holds the same map in memory (loaded at startup, fed by the
writer). Verify the drift check (`classOutputDrifted`) can use the in-memory map — if the file re-read
exists for a reason (external edits to the TSV?), keep it and say why in a comment; if not, drop it.
Expected: trims `changeSet` (part of the ~2 ms high / ~5 ms low). Risk: low; one method swap behind a
drift test.

### C. The remaining `findMs` — 9–10 ms for 699 in-memory finds (~13 µs each)

> **Status 2026-12-20 (0.1.202): instrumented, first reading in — the directories step dominates
> this shape's finds.** Three passes (165 finds each): `findMs` = 2–3 ms, of which **directories =
> 2.4–2.6 ms (~85%)**; bin 0.2, jar 0.3, jdk 0.1, source/loader 0.0. The directories cost is the
> first-miss path: `isDeclaredOutput`/`writtenOf`/`originOf` recompute the `dirKey` string
> (absolute → normalize → toString → toLowerCase) per directory per lookup — ~30 string builds per
> distinct miss key. That is the next optimization candidate (cache the dirKey per declared
> directory, or key `writtenOutputs`/`directoryTypes` by it), gated on one more measurement per the
> method below. The profile line carries each step's wall time — `source reached=… answered=…
> (0.1ms), bin …` — measured with one clock read per step transition in `findByKey` (at most six per
> find, a fraction of a microsecond against the ~13 µs a find costs); the baseline-delta contract
> holds, so the line still describes the last compile. Pinned by
> `CachingNameEnvironmentReaderCacheTest.theProfileLineSplitsFindTimePerStep`.
>
> **Status 2026-12-20 (0.1.203): fixed, awaiting re-measurement.** The second measurement (same
> shape family, 1161 finds, batches 3706/3707) named the same step at scale: **directories =
> 21.4/14.9 ms of `findMs` 26/18 (~85% again, ~1090 first-miss loops)**. Landed: the dirKey cache
> per Path (WriteRegistry's shape), the `declaredOutputKeys` set built at `setOutputDirectories`,
> `binKey` built once — the per-visit cost is one hash lookup plus one `contains`, string work on
> the first visit per directory only. Semantics pinned by the existing 35 tests, notably
> `outputPresenceIsAnsweredFromKnowledgeNotFromDisk`. Predicted: directories → sub-ms; warm pass
> → ~17–19 ms. Numbers in doc/incremental-compile-performance.md § 5.2.
>
> **Confirmed by measurement (0.1.203, batches 3714–3716, doc § 5.3): directories = 1.7–2.5 ms
> (from 14.9/21.4, 6–12×), `findMs` = 3–5, warm pass median 16.18 (spread 14.00–23.77 — the
> outlier is ECJ resolve, thread F's protocol talking). The sub-ms prediction was optimistic by
> that much; the measurement is the record.** The step's remaining cost is its hash lookups, not
> string builds — a further win here would mean restructuring the maps themselves, and the pass
> no longer needs it: ECJ is 79–94% now.

What is left per find: `toKey` building a String from `char[][]` on every call, the step-chain map
lookups, registry hits (dirKey now cached), reader-cache hit path. Method, measure-first: add
per-step nanos to `FindStats` (the profile already splits reached/answered per step; the nanos are not
split), find the dominant step, then optimize only what dominates — likely `toKey` allocation (cache or
intern keys) or the jar-step index path (48 answered). Expected: 9–10 → ~4–6 ms if allocation dominates.
Risk: low; counters first, no guessing.

### D. Why 699 finds for one file — the depth question

> **Status 2026-12-20 (0.1.202): waiting on A/C data.** No code change; this thread is exploratory
> and reads better with the per-step nanos in hand.

699 type references resolved for a 1–2 unit batch. If that is intrinsic to the edited file's imports,
the lever is C (cheaper finds). If ECJ re-resolves more than the edit requires (dependents pulled in,
hierarchy re-walked because an answer lacked structure), the lever is richer name-environment answers —
still no ECJ change: e.g. answers that carry member structure so ECJ skips a re-walk. Method: log the
compiled unit set per batch (already partially visible: `Compiling [module] N changed file(s)`), diff
finds against the file's import surface. Expected: unknown — this thread is exploratory; it either finds
work to remove or it confirms 699 is the floor. Risk: none (measurement).

### E. The ECJ boundary — resolve ~25–33 ms internal, gen ~7 ms

> **Status 2026-12-20 (0.1.203, doc § 5.3): the floor moved with the measurements.** A+B+C landed:
> `ecj` = 12.80–22.16 ms (median 15.19, resolve 7–15) on the 1161-find shape — resolve-internal
> is no longer dominated by the name environment (`findMs` = 3–5 of it). Going below ~13 ms is
> what this section always said it would be: unit batching, ECJ configuration, or a different
> compiler — each a separate decision with its own risks, not a place to smuggle in probes.

Stated boundary: ECJ's own work is not touched. Recorded honestly so the next reader does not mistake
patience for blindness: at high power, A+B+C done well leaves roughly `ecj ≈ 38–45` as the floor —
resolve-internal + gen are ECJ doing its job on 699 references. Going below that is a different class of
change (unit batching, ECJ configuration, a different compiler), each a separate decision with its own
risks. If A–D land and the bar still is not met, this section is where the conversation goes — not a
place to smuggle in probes.

### F. Low-power variance — measurement discipline, not optimization

Low-power passes vary 25–40% against each other on identical shapes (throttle noise). Protocol for every
verification below: same power state, ≥3 passes, report the median and the spread; a single-pass delta
under ~15 ms high / ~40 ms low is not signal. If low-power latency ever becomes the product question
(battery users), the first measurement is whether the 3–4× scaling is clock speed or JIT/GC state —
that is a profiling question, recorded here so it is not forgotten.

## Standing rules for every thread

1. Measure before optimizing: a counter or a stage mark first, the fix second, the re-measure always.
2. No disk discovery in the compile path. Knowledge is the authority; a probe re-added is a regression,
   however cheap it looks.
3. Honest numbers only: measured vs predicted always labelled; variance reported; nothing rounded up.
4. The `Change-to-disk` line and the full breakdown/profile lines stay — they are the diagnostics this
   plan runs on.
5. Each thread ends with its numbers in [doc/incremental-compile-performance.md](../../../doc/incremental-compile-performance.md),
   measured section, dated.
