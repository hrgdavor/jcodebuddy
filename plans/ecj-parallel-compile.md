# Parallel ECJ compilation — plan

> **Status: P0 and P1 implemented 2026-11-27; P2's tooling (`bench`, `report`, the group-size sweep)
> landed the same day; P2.1/P2.3 and P3–P5 are planned.** The measurement tool of P0 exists and
> runs (`bun scripts/compile-bench.js`, `CompileBenchMain` in `jcodebuddy-compile`); its first
> numbers are on a 7-file fixture, not yet on the user's 3,000-file module. P1's indexer and planner
> exist (`jcodebuddy/jcodebuddy-compile-plan`, `bun scripts/compile-plan.js`, and the extracted
> `project-automation/cycles/src/model.mjs`), and were run end to end on modules of this
> repository — the private project's run is the user's step and is **not** recorded here yet. The
> plan is deliberately not yet scheduled in [`unified-plan.md`](unified-plan.md): the private
> project's P0 phase split and P1 cycle numbers are what decide whether P2's strategies and P4's
> ECJ work are worth their cost, and a schedule entry before them would be a plan without them.
> § 1 is the handoff for a fresh session.

The goal is one number: **the 3,041-file core module compiles in well under 11 s**, on the
same machine, with byte-identical class files and identical diagnostics. Everything below is
either a measurement that makes that number trustworthy, a grouping decision that makes
parallelism possible, or an ECJ lever that makes the parallel part actually faster.

## 1. Handoff — read this first, in this order

| #   | File                                                                                              | Why                                                                                        |
| -   | ----                                                                                              | ---                                                                                        |
| 1   | this document                                                                                     | the whole plan, the tool contracts and the gates                                           |
| 2   | [`jcodebuddy/jcodebuddy-compile/README.md`](../jcodebuddy/jcodebuddy-compile/README.md)           | the compiler being parallelized                                                            |
| 3   | [`.../compile/EcjIncrementalCompiler.java`](../jcodebuddy/jcodebuddy-compile/src/main/java/hr/hrg/jcodebuddy/compile/EcjIncrementalCompiler.java) | `compile()`, the `PhaseCompiler` subclass, the classpath helper |
| 4   | [`.../compile/CachingNameEnvironment.java`](../jcodebuddy/jcodebuddy-compile/src/main/java/hr/hrg/jcodebuddy/compile/CachingNameEnvironment.java) | the shared index — its javadoc says **"not thread-safe by design"**, which P3 changes |
| 5   | [`.../compile/ClassFileWriter.java`](../jcodebuddy/jcodebuddy-compile/src/main/java/hr/hrg/jcodebuddy/compile/ClassFileWriter.java) | the `ICompilerRequestor`; identical-byte suppression and batching |
| 6   | [`webview/webview-intellij-incremental/README.md`](../webview/webview-intellij-incremental/README.md) § "What it does" | the measured baseline and the failed chunking experiment              |
| 7   | [`project-automation/cycles/README.md`](../project-automation/cycles/README.md)                   | the SCC/condensation/layer model that already exists, in the browser                       |
| 8   | [`.../engine/index/ClassIndex.java`](../jcodebuddy/jcodebuddy-core/src/main/java/hr/hrg/jcodebuddy/engine/index/ClassIndex.java) | `classes.json`, `imports.json`, and the `TypeReferencesIndex` (`type-refs.json`) beside it |
| 9   | ECJ 3.46.100 sources                                                                              | already on this machine: `~/.m2/repository/org/eclipse/jdt/ecj/3.46.100/ecj-3.46.100-sources.jar` — `Compiler`, `ProcessTaskManager`, `ReadManager`, `LookupEnvironment`, `ClassFile`, `ClassFilePool` |
| 10  | [`jcodebuddy/jcodebuddy-compile-plan/README.md`](../jcodebuddy/jcodebuddy-compile-plan/README.md) | P1's indexer and P2's bench: the four tables they write, module discovery, why `module.json` exists, and what the bench verifies |
| 11  | [`project-automation/cycles/src/model.mjs`](../project-automation/cycles/src/model.mjs)           | the shared model: `buildModel` (the page) and `plan` (P1.3/P1.4), the estimate constants, and what `plan` refuses |
| 12  | [`scripts/compile-plan.js`](../scripts/compile-plan.js)                                           | the one command: `index`/`plan` (P1), `bench`/`report` (P2), and `all`                     |

The two files P0 added are the ones to open first when changing the measurement:
[`scripts/compile-bench.js`](../scripts/compile-bench.js) (the runner: JDK/Maven resolution, the
build, the project classpath) and
[`.../compile/bench/CompileBenchMain.java`](../jcodebuddy/jcodebuddy-compile/src/main/java/hr/hrg/jcodebuddy/compile/bench/CompileBenchMain.java)
(warm-up, N runs, median, phase split, byte-equality).

## 2. Context and constraints

### 2.1 The user's project

- **Private.** It is not this checkout, must not be copied here, and must never be committed.
- **Multi-module Maven.** Most modules are small; **one core module has ~3,000 classes and
  takes ~11 s** to compile as one ECJ batch.
- Therefore: every tool in this plan runs **in the user's session**, on the user's machine,
  and writes a **bounded, pasteable report** that the agent can read in a later chat. No
  source file, no class-name list and no per-file table crosses that boundary by default.

### 2.2 The baseline already measured here

`webview/webview-intellij-incremental/README.md` records the 3,041-file module (JDK 25, ECJ 3.46.100):

| strategy       | files | index | compile | peak delta |
| -------------- | ----: | ----: | ------: | ---------: |
| one batch      | 3,041 | 88ms  | 11.2s   | 689MB      |
| 256-file batch | 3,041 | 91ms  | 13.4s   | 626MB      |
| 64-file batch  | 3,041 | 88ms  | 16.3s   | 159MB      |
| 32-file batch  | 3,041 | 91ms  | 19.2s   | 393MB      |

The chunked runs also reported thousands of false *missing-type* diagnostics before later
batches supplied the types. That is the fact this plan is built on: **splitting by count is
wrong; splitting by dependency is the only split that does not lie to the compiler.**

### 2.3 Rules that bind this work

- **R1 — no new Java parser.** Java source is read through `SourceReader` / `TreeQueries`
  (OpenRewrite LST) per `AGENTS.md` § 2. The graph comes from the engine's own index, not
  from a second parser.
- **R2 — `jcodebuddy-compile` stays dependency-light.** Its POM says: ECJ and JUnit, nothing
  else, and it is bundled into the IntelliJ plugin. The parallel executor goes **inside** it
  (ECJ only); anything needing `jcodebuddy-core` or Jackson goes into a **separate** module
  (`jcodebuddy-compile-plan`, § 4.2).
- **R3 — correctness is byte-equality.** A parallel run is accepted only when every produced
  `.class` equals the sequential run's byte for byte and the diagnostics compare equal as
  sets. An optimisation that cannot meet that gate is rejected **with the measurement
  recorded**, and the plan continues with the next lever.
- **R4 — the report contains exactly two sections: grouping and compiler timings.** No heap
  profile, no GC log, no per-file timing list, no diagnostics text dump. § 4.3 fixes the
  schema; anything that does not fit those two keys is not emitted.
- **R5 — owned code is Java 25, scripts are Bun JavaScript.** Helpers are `.js` under
  `scripts/`, run as `bun run …`, resolving the JDK from `JAVA_HOME` with the version check
  used by [`scripts/run-jmh.js`](../scripts/run-jmh.js).
- **R6 — EPL 2.0 is respected if ECJ is forked.** A patched ECJ lives in its own module with
  its own EPL headers and `NOTICE`; it is a dependency, never a relicensed copy (§ 8.4).
- **R7 — the pasteable artefacts name no project file and no type.** Counts, module names and
  package names only, in `plan.md`, `report.md`, `report.json` and the console. The executor's
  `plan.json` may carry unit paths, and lives in the project's own temp folder (§ 4.1). The one
  exception is the **last block of a run's console log**: the failing files, with absolute paths and
  reasons, printed after the duration so they can be omitted from a paste or fixed directly.

## 3. What is already there (and must not be rebuilt)

| Asset                        | Where                                                                                       | What it gives us                                                                          |
| ---------------------------- | ------------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------------- |
| ECJ phase timers             | `org.eclipse.jdt.internal.compiler.impl.CompilerStats`                                      | `parseTime`, `resolveTime`, `analyzeTime`, `generateTime` are filled by ECJ itself (`Compiler` sets `this.stats = new CompilerStats()`; `process()` accumulates all four) |
| ECJ worker path              | `Compiler.useSingleThread` + `ProcessTaskManager`                                           | ECJ's batch compiler runs `process(unit)` on a **worker thread** by default (`-Djdt.compiler.useSingleThread` absent); our `EcjIncrementalCompiler` constructs `new Compiler(...)` and leaves `useSingleThread = true` |
| ECJ read-ahead               | `ReadManager`, `parseThreshold`                                                             | parallel source reading and diet-parse are already in ECJ when `useSingleThread` is false |
| Class file pool              | `ClassFilePool`                                                                             | `acquire`/`release`/`acquireForModule` are `synchronized`                                 |
| Type index                   | `ClassIndex` → `.jcodebuddy/index/classes.json` (+ `imports.json`)                          | one row per type: path, kind, line, checksum, relations, members                          |
| **Resolved reference index** | `TypeReferencesIndex` → `.jcodebuddy/index/type-refs.json`                                  | `owner` → `reference.resolvedFqn` with `via`/`status` — **the compile-graph edge source**; no import heuristic needed |
| SCC + layers                 | `project-automation/cycles/src/model.mjs` (`buildModel`, `buildLayers`, `stronglyConnectedComponents`, `findSimpleCycles`) | the algorithm, extracted from the page in P1.2 so the planner runs it headless; `plan()` adds units, layers and groups |
| Compile plan                 | `project-automation/cycles/src/model.mjs` (`plan`), `scripts/compile-plan.js`               | units/SCCs/layers/groups + `plan.json`/`plan.md`; the P1 work, measured on this repository's own modules (0 cycles there, 11 groups) |
| Compile harness              | `benchmarks/fsmeta-auto-build` (`CompileBatchRunner`)                                       | a one-batch fs-meta → ECJ measurement pattern to imitate                                  |

**Prior art in the frozen module.** [`watch/java-watch-run/README.md`](../watch/java-watch-run/README.md)
already lists *"**Parallel ECJ invocations for independent modules**"* as a TODO (its line 228), with the
shape this plan specifies — `(srcDir, binDir)` pairs compiled concurrently through a fixed thread pool — and
[`DEVELOPER.md`](../watch/java-watch-run/DEVELOPER.md) records the measured reason the index is shared at
all: classpath scanning is *"the single biggest bottleneck in ECJ batch mode"*, and the in-memory
`CachingNameEnvironment` is *"4x faster"* than ECJ's own `FileSystem`. `java-watch*` is **frozen**
(`AGENTS.md` § 2), so the executor lands in `jcodebuddy-compile`; the old TODO is evidence the direction is
right, not a file to edit.

## 4. Toolchain, files and report contract

### 4.1 One command, four subcommands

`scripts/compile-plan.js` (new, Bun) is the only entry point the user runs:

```text
bun scripts/compile-plan.js index  --project <dir> [--module <dir>]... [--out <dir>]
bun scripts/compile-plan.js plan   --project <dir> [--out <dir>] [--max-groups 200] [grouping options]
bun scripts/compile-plan.js bench  --project <dir> [--out <dir>] [--iterations 3] [--sweep 5,25,100,400]  (P2)
bun scripts/compile-plan.js report --project <dir> [--out <dir>]                                        (P2)
bun scripts/compile-plan.js all    --project <dir> [--module <dir>]... [--out <dir>] [grouping options]
```

P1 implements `index`, `plan` and `all`; **P2's tooling landed 2026-11-27**: `bench` and `report` are
implemented too, single-threaded (`parallel-*` arrives with P3's executor). "Grouping options" are the `plan`
flags: `--max-groups`, `--min-group-files`, `--max-group-files`, `--max-scc`, and the three estimate
constants (`--overhead-ms`, `--files-per-ms`, `--bytes-per-ms`); `--help` lists them with their defaults.
`bench` adds `--iterations`, `--modes` and `--sweep` (the `--min-group-files` values P2.2 curves); `report`
reads only what `plan` and `bench` wrote.

`--out` defaults to `<project>/.tmp/jcodebuddy-compile-plan/` — a temp folder **inside the project**, and the
tool **writes nothing under version control and runs no git command**: whether `.tmp/` is ignored is the
project owner's decision, not the tool's. It is `.tmp` rather than `target/` because `mvn clean` deletes
`target/`, and a 3,000-file index is expensive to rebuild. Without `--module`, the module set is **the root
pom's reactor**: the root `pom.xml`'s `<modules>` followed recursively through each declared module's own
`<modules>`, and nothing else — a directory elsewhere in the tree holding a `pom.xml` and sources is not part
of the build and is not indexed. When the root pom declares no `<modules>` the root is the only module.
`--maven-root <dir>` names the directory whose pom lists the modules when that is not the project root (a core
module at the root with the aggregator in `modules_parent/`); `--module` overrides discovery with exactly the
directories given.

**A report names no project file and no type (R7).** `plan.json` is the executor's input and carries each
group's unit paths; it stays in that temp folder. Everything a person reads or pastes — `plan.md`,
`report.md`, `report.json`, the console — carries **counts, module names and package names only**. A group row
says how many files and which packages it spans; an SCC says its size and the packages it covers; an
unreadable file is reported as its package. The one exception is the **end of the console log**: the files the
index could not read (absolute path and reason) are printed as the last block, after the duration line, so they
are easy to leave out of a paste — or to open and fix.

### 4.2 What each subcommand runs

```text
index  → java  hr.hrg.jcodebuddy.compile.plan.IndexProjectMain
         SourceReader + ClassIndex.forPassAt(...) once per module (all its production roots)
         writes <out>/index/<module>/{classes,imports,type-refs,module}.json
plan   → bun   scripts/compile-plan.js                     (imports model.mjs; renders)
         project-automation/cycles/src/model.mjs           (the pure model, from index.jsx)
         Tarjan SCC → condensation → layers → LPT grouping
         writes <out>/plan.json, <out>/plan.md
bench  → java  hr.hrg.jcodebuddy.compile.plan.CompilePlanBenchMain   (P2, landed 2026-11-27)
         reads plan.json + a per-module classpath derived from each POM
         compiles one-batch and sequential-groups, verifies bytes and diagnostics
         writes <out>/bench-<mode>.json and <out>/bench.md per plan variant;
         <out>/bench/curve.json when `--sweep` measures several --min-group-files values
report → bun   scripts/compile-plan.js                                     (P2, landed 2026-11-27)
         merges plan + bench into <out>/report.md and <out>/report.json (two sections, bounded)
```

`report.md` / `report.json` are the **only** files the agent needs; both are bounded (§ 4.3).

### 4.3 Report contract (the pasteable artefact)

`report.json` has exactly two top-level keys. `report.md` has exactly two `##` sections.

```json
{
  "grouping": {
    "modules": [{"name": "core", "files": 3000, "types": 3120, "externalRefs": 2210, "unresolved": 37}],
    "graph": {"units": 3000, "edges": 18400, "selfEdges": 41},
    "scc": {"count": 210, "cyclicCount": 12, "sizes": {"1": 198, "2": 6, "5": 2, "34": 1},
            "largest": [{"size": 34, "internalEdges": 210, "entryEdges": 19,
                         "members": ["a.B", "c.D", "e.F"]}]},
    "layers": {"count": 27, "maxParallelWidth": 9,
               "table": [{"layer": 0, "groups": 4, "files": 410, "maxGroupFiles": 160}]},
    "groups": [{"id": "core-L3-g2", "module": "core", "layer": 3, "kind": "scc",
                "files": 122, "bytes": 410233, "dependsOn": ["core-L2-g1"], "estimatedMs": 440}],
    "planning": {"maxGroups": 200, "truncatedGroups": 0, "estimatedWallMs": 3200,
                 "criticalPathGroups": 27, "maxParallelWidth": 9, "needsStubs": ["core-L4-g1"]}
  },
  "timings": {
    "host": {"jdk": "25", "ecj": "3.46.100", "cpus": 16, "iterations": 5, "statistic": "median"},
    "modes": [{"mode": "one-batch", "threads": 1, "wallMs": 11200, "cpuMs": 11050,
               "speedup": 1.0, "efficiency": 1.0,
               "phasesMs": {"index": 88, "parse": 1400, "resolve": 4100,
                            "analyze": 3900, "generate": 1500},
               "layers": [{"layer": 0, "wallMs": 0}]}],
    "groups": [{"id": "core-L3-g2", "mode": "groups", "threads": 8, "thread": 5,
                "wallMs": 440, "diagnostics": 0, "classes": 300}],
    "verification": {"diagnosticsEqual": true, "classBytesEqual": true,
                     "classesCompared": 3120, "missingClasses": 0, "extraClasses": 0}
  }
}
```

Bounds: at most **20** `timings.groups` rows (slowest first), at most **20** rows in
`grouping.groups` (the slowest by the plan's estimate — the full group list is `plan.json`), at most
**10** SCCs in `grouping.scc.largest`, packages collapsed to module totals. `report.json` must stay
under **~40 KB**: the `report` step fails if it exceeds that and names the flag that shrinks it
(`--max-groups`, or `--max-group-files` for fewer, larger groups). **`plan.json` is not bounded**: it is
the executor's input and carries every group's unit paths, which a 3,000-file module needs and nobody
pastes.

`report.md` renders the same data as two table sets:

```text
## Grouping
modules · graph totals · SCC histogram · top SCCs · layers · groups (slowest 20) · stubs
## Timings
one-batch | sequential-groups | parallel-t2 | t4 | t8  → wall, cpu, speedup, efficiency
phase split (parse/resolve/analyze/generate) · per-layer wall · slowest 10 groups · verification
```

## 5. Phases

Each phase ends with a **gate**: a command, a number, and an artefact the next session reads.
No phase starts before the previous gate's artefact exists.

### P0 — Make the baseline measurable (1 step, ~half a session)

**Why first.** Two of the four ECJ levers are configuration, not engineering: phase stats and
the worker path. Measuring them costs almost nothing and tells P3/P4 where the 11 s actually goes.

**P0.1 — expose ECJ's phase timers.** In `EcjIncrementalCompiler.compile()` set
`compiler.stats = new CompilerStats()` (the constructor already does) and read it after
`compiler.compile(units)`; add `public PhaseStats lastPhaseNanos()` returning
`parse/resolve/analyze/generate`. The `CompilerStats` fields are millisecond
`System.currentTimeMillis()` deltas — keep them as `long` milliseconds and document that. This
is the *only* instrumentation added to the compiler; it is cheap and carries no report concerns.

**P0.2 — expose the worker path.** Add `setUseSingleThread(boolean)` (default `true`, so
behaviour does not change until the bench asks). The bench runs both settings on the same
input. **Hypothesis to test:** ECJ's `ProcessTaskManager` overlaps analysis/codegen with result
acceptance and source reading, worth 5–20 % on a 3,000-file batch. If it is worth less than
3 %, record it and keep `true`; the number is the point, not the switch.

**P0.3 — `CompileBenchMain`.** A plain `main` in
`jcodebuddy-compile/src/main/java/hr/hrg/jcodebuddy/compile/bench/CompileBenchMain.java`:

```text
CompileBenchMain --source-root <dir> [--source-root <dir>]... --out <dir>
                 --classpath <file|string> [--threads 1] [--iterations 5]
                 [--use-single-thread true|false] [--report <file.md>] [--json <file.json>]
```

It compiles the whole source tree `iterations` times into a scratch output (deleted between
runs), discards the first run (JIT warm-up), reports **median** wall time and the phase split,
and writes `bench.json` + `bench.md` in the § 4.3 shape with `grouping` reduced to
`{"mode":"one-batch", ...counts}`.

**P0.4 — launcher.** `scripts/compile-bench.js` (Bun, temporary until `compile-plan.js` lands):
resolves JDK 25 with the same check as `scripts/run-jmh.js`, builds the module once
(`mvn -o -q -pl :jcodebuddy-compile package -DskipTests`), asks Maven for the classpath
(`dependency:build-classpath -Dmdep.outputFile=…`), then runs `CompileBenchMain`. The user's
project only supplies `--source-root` and `--classpath` (from
`mvn -o -q -pl <module> dependency:build-classpath -Dmdep.outputFile=…`).

**P0.5 — done (2026-11-27).** `EcjIncrementalCompiler` has `setUseSingleThread`,
`isUseSingleThread`, `lastPhaseTimings()` and the `PhaseTimings` record; `CompileBenchMain` and
`scripts/compile-bench.js` exist. A first run on this repository's own 7-file
`jcodebuddy-compile` source root (32 cpus, 3 runs) measured:

```text
one-batch (serial)   92 ms   cpu 765 ms   parse 8  resolve 50  analyze 7  generate 21  index 6
one-batch-worker     53 ms   cpu 140 ms   parse 5  resolve 29  analyze 4  generate  9  index 1
verification: classBytesEqual=true, diagnosticsEqual=true
```

The worker path is already ~1.7× faster on a tiny batch, and `resolve` dominates the serial
split — both are hypotheses the real module's report will confirm or refute. Two guards were
added because the fixture caught them: a classpath file written by PowerShell carries a UTF-8
BOM that makes its first entry a path that does not exist, and the run then produced **6 of 16
class files and still reported success** (the BOM is stripped, and every entry is now checked to
exist, so a broken classpath fails the run instead of producing a fast, wrong measurement).

**Gate P0.** The user runs it on the core module and pastes `<out>/bench.md`. The agent
records: median wall, phase split, `useSingleThread` delta, CPU count. **Expected shape:** on
the 3,041-file module, `resolve` + `analyze` dominate; `index` is ~1 %. If the phase split says
otherwise, P3/P4 priorities change and the plan says so in the same commit.

### P1 — Graph, cycles and layers (the cycles analysis)

**P1.1 — a headless indexer for any project.** New module
`jcodebuddy/jcodebuddy-compile-plan` (artifact `jcodebuddy-compile-plan`, depends on
`jcodebuddy-core` + `jcodebuddy-compile`; **not** added to the IntelliJ bundle). Its
`IndexProjectMain` walks `--module` dirs and, for each source root under them, calls
`ClassIndex.forPass(reportDir, moduleRoot, sourceRoot)`, `addTypes(path, unit, source, false)`
for every parsed file (`SourceReader.read`), then `write()`; `type-refs.json` is written by the
extended pass (`TypeReferencesIndex`) — if that writer is only reachable from
`ExtendedMetadataIndex`, wire it here explicitly. **Resolved 2026-11-27:** the marker rule was
the problem, not the flag — `ClassIndex` gained `forPassAt(indexDir, …)` / `readAt(…)`
(an explicit index directory, so the tool's table is read back where it was written and a
project's own `.jcodebuddy/index/` is never touched). No `--index-dir` flag was needed. One
table is written per **module**, not per source root, because a module's types are one type
set; the header records the roots joined with `,` (a diagnostic — nothing parses it). The pass
also writes the tool's own `module.json`: the complete compilation-unit list with sizes, which
is what makes a `package-info.java` a unit (the class index cannot hold one — it is keyed by
FQN). `ProjectIndexerTest` covers this and the determinism the gate needs. Verify one source
root end to end before writing the loop — done; the loop grew from it.

**P1.2 — `project-automation/cycles/src/model.mjs`.** Move `normalizeType`, the graph build,
Tarjan, `buildLayers` and `findSimpleCycles` out of `index.jsx` into a pure ES module (no DOM,
no `window`), export `buildModel(indexes)` and `plan(model, options)`, and have `index.jsx`
import it. The page must render identically afterwards — that is the extraction test.
**Done 2026-11-27:** the extraction moved those functions unchanged and added
`stronglyConnectedComponents` (Tarjan extracted so both views share one implementation).
The extraction test was run as a one-off equivalence check against the committed page: the model
it produced was byte-identical in all three grouping modes (`classes`, `packages`, `module`), and
`buildModel` also returns the raw type `graph` the planner needs. The planner's signature is
`plan(models, options)` — the same indexed-models array, because a compile edge has to come from
`type-refs.json`, which the page's view does not carry. `model.mjs` stays pure: the page bundle,
`scripts/compile-plan.js` and `bun test` all import it, and the file writing and Markdown
rendering live in the script (a model owns the facts, a renderer owns presentation).

**P1.3 — `plan()`.** Adds what the page does not need:

- **units, not types.** A unit is a compilation unit (`classes.json` `path`); several types in
  one file are one node. Edge `A → B` means *A's file depends on B's file*, taken from
  `type-refs.json` (`owner` FQN → `resolvedFqn`, `status == RESOLVED`, target in the same
  index). Self-edges (same file) are dropped and counted.
- **layers.** `layer(u) = 0` when `u` has no dependency; otherwise `1 + max(layer(dep))`. A
  dependency cycle therefore collapses into one SCC and one layer index, which is exactly
  right: its members cannot be separated by scheduling.
- **cycle statistics.** SCC histogram, the ten largest SCCs with `internalEdges`, `entryEdges`
  (dependencies from outside into the SCC) and up to three member names each, plus the thin
  edges inside the largest SCCs (the cut candidates the page already computes).
- **groups.** Inside one layer, SCCs are bin-packed (LPT, by source bytes) into groups of at
  least `--min-group-files` (default 25, re-tuned from P0's overhead) and at most
  `--max-group-files` (default 400). An SCC is **never** split; an SCC above `--max-scc`
  (default 200) is marked `needsStubs` and left as one group.

**Done 2026-11-27**, and four decisions it made that the bullets above leave open:

- **files that declare no type are units.** `classes.json` cannot carry them (keyed by FQN), so
  the indexer's `module.json` supplies the complete unit list and those files join their
  module's **last** layer as one group of `kind: "files"`. Nothing depends on them (they declare
  nothing), and by the last layer every type a `package-info.java` annotation names is compiled.
  Without this, P3's byte-equality gate would find the omission as a missing class.
- **compile-sourced per-file metadata (P1.6, measured 2026-11-27).** The compile now emits what it proved, per Java file: `<out>/compiled/<module>.json` with `path`, `checksum` (the engine's WyHash, `ContentHash`, over the LF-normalised text), `bytes`, `status`, the classes the file produced and every type its class files name (constant pool + descriptors — body-only references included). `plan --from-compiled` rebuilds the plan from that ledger alone, re-verifying every checksum first: **15 ms** for 57 files here, against 3.3 s for a warm index pass plus the plan; `all --from-compiled` skips the index pass. The ledger is per file on purpose — one broken file must not block facts about the others — and a failed compile writes `status: "failed"` with its error count. Next: the incremental compiler writes it on every compile (the bench hook proves the format), and the index consumes its references instead of the body-names TSV, so one per-file fact serves every tool.<br>
  - **cross-module edges are counted, not ordered.** `graph.crossModuleEdges` is the number P2.1
  needs; P1 plans each module's layers independently, and the report says so.
- **MEASURED GAP (2026-11-27) — the shared parser carries state across files.** The same file parses in a
  fresh process (`probe` → `OK`) and fails after ~3,000 parses in one JVM: `NullPointerException … "node.sym"
  is null`, the javac-visitor NPE of upstream #8707's family. `reset()` clears parsed sources, not the
  visitor's accumulated state, so a first failure is **not** final: the index retries that file once on a
  fresh parser (`SourceReader.resetParser()`) and counts it in `timings.json` as `parserRetries`. A file that
  fails both times is genuinely unreadable. Only a failing file pays the rebuild (one classpath scan).
- **MEASURED GAP (2026-11-27) — the edge source is declaration-level only, so grouped compiles can be
  ordered wrongly.** `type-refs.json` is built from `ClassRecord.relations` and `.members`: a type used
  **only inside a method body** contributes no edge. The measured failure: a generated
  `AllEntitiesInPackage` whose whole body is `HipsterSqlUtil.toArray(X.class, Y.class, …)` has no edges at
  all, lands in layer 0, and its group compiles before the `X`/`Y` sources exist — 564 ECJ diagnostics, the
  first of which reads "Inference for this invocation of method toArray(T…) refers to the missing type …".
  The ECJ errors are a **consequence**, not an ECJ/javac difference. Until body-level references are indexed,
  `one-batch` is the trustworthy number and a grouped run may fail on a correct project. **P1.5 (new):**
  while indexing, walk each parsed file's LST (every identifier, field access, `X.class`, cast, `new`, type
  argument) and resolve those names through the same `IndexTypeResolver`; keep only names that resolve to a
  type this module declares. Over-approximation is safe for ordering — an extra edge can only merge or
  delay a group, never break it — and the site's `role` is `body`, so a report can tell declaration sites
  from body sites. **Done 2026-11-27:** `TypeReferenceExtractor.bodyOf` + `ProjectIndexer.usedNames`;
  measured on this repository's `jcodebuddy-core`, 57 units: edges **51 → 155**, cycles 0 → 8 (mutual body
  references, which now merge into SCCs and are never split), layers 6 → 11, grouped compile still
  byte-identical to one-batch (`classBytesEqual=true`, 194 classes compared). The extra edges cost parallel
  width, never correctness — which is the trade this graph is supposed to make.
- **a primitive is not "unresolved".** The extractor records a primitive as `RESOLVED` with no
  FQN; counting that as unresolved overstated what the index could not resolve by ~4× on this
  repository's own modules, so it contributes neither an edge nor an external reference.
- **`--max-groups` fails rather than truncates.** Merging groups is only legal inside one layer,
  and LPT already fills every group it can, so a cap that cannot be met is met by *failing* with a
  message naming `--max-groups` and `--max-group-files` — never by dropping a unit or splitting an
  SCC. `planning.truncatedGroups` is therefore always 0; it stays in the § 4.3 shape because it is
  a true answer.

**P1.4 — the estimate.** `estimatedMs(group) = overheadMs + filesPerMs·files + bytesPerMs·bytes`,
with the three constants fitted from P0 (defaults: `overheadMs` = measured per-group setup,
`filesPerMs` from the one-batch run). `estimatedWallMs = Σ_layer max(estimatedMs)`. It is a
planning hint, clearly labelled, and the bench replaces it with measured numbers.
**Defaults 2026-11-27** (`ESTIMATE_DEFAULTS` in `model.mjs`, and flags on the script):
`overheadMs` 10 (P0's 7-file run: 47 ms in ECJ's phases against 53 ms wall, so ~6 ms fixed cost,
rounded up), `filesPerMs` 3.7 (the 3,041-file baseline's 11.2 s ÷ 3,041), `bytesPerMs` 0 — a
per-byte cost is not separable from one measurement point, so it is 0 rather than an invented fit,
and the shape is kept so P2's curve can fit all three.

**Gate P1.** `plan.json` is produced for the private project; a second run is byte-identical;
every unit appears in exactly one group; **no group has an internal dependency outside the
group or a later layer** (the tool asserts this and fails the run); `maxParallelWidth ≥ 2` and
`criticalPathGroups` are reported. If the core module turns out to be one giant SCC, that is a
result too: `needsStubs = ["core-L0-g1"]` and the plan proceeds to P2.3 and P4 with the
measured SCC size, instead of discovering it late.

**Gate P1 status (2026-11-27).** The gate's *mechanism* is in place and was exercised end to end
on this repository's own `jcodebuddy-core` + `jcodebuddy-compile` + `jcodebuddy-compile-plan`
(66 compilation units, 114 types, 59 typed edges, 0 cycles, 11 groups, 6 layers, max parallel
width 3, critical path 6). The two runs produced **byte-identical `plan.json` and `plan.md`**; the
two invariants are asserted inside `plan()` (they throw, so a violation cannot be written); and the
extraction test of P1.2 was byte-equivalence against the committed page. **The private project's
run has not happened**: the 3,041-file module is the user's session, and its result — in particular
whether that module is one giant SCC — is what decides P2.3 and P4.5, so this gate is **open until
that report exists**.

### P2 — Dividing the codebase (strategies, in the order they pay off)

Each strategy is a `plan()` option; the bench runs every enabled strategy and the report shows
them side by side. Nothing is removed before its successor measures better.

| #   | strategy                     | split unit     | when it wins                           | option              |
| -   | --------                     | ----------     | ------------                           | ------              |
| S1  | module islands               | module         | many small modules (the user's layout) | always on           |
| S2  | SCC layers                   | layer          | a module with an acyclic core          | always on           |
| S3  | LPT balancing inside a layer | group          | wide layers with uneven SCC sizes      | `--balance lpt`     |
| S4  | merge tiny groups            | group          | setup cost dominates (P0 measures it)  | `--min-group-files` |
| S5  | stubs for a big SCC          | SCC            | one SCC > `--max-scc`                  | `--stubs`, P2.3     |
| S6  | incremental fan-out          | changed groups | edits, not full builds                 | later, § 9          |

**Tooling landed 2026-11-27**: `bun scripts/compile-plan.js bench` (Java
`CompilePlanBenchMain`) measures **one-batch** and **sequential-groups** for a plan, verifies
class bytes and diagnostics (R3), and with `--sweep 5,25,100,400` produces P2.2's curve by planning
and measuring each value; `report` merges plan + bench into the two-section, bounded artefact. The
classpath each module needs is derived from its POM (`scripts/lib/maven-classpath.js`), so a run
asks for none.
A first local run on this repository's own `jcodebuddy-core` (57 files, 97 classes, 6 groups over
6 layers, 1 iteration, 32 cpus) measured **one-batch 289 ms vs sequential-groups 304 ms (0.95×)**,
`classBytesEqual=true`, `diagnosticsEqual=true`; the curve was min 5 → 0.99× and min 25 → 0.95×,
i.e. on a small module the per-group setup is the whole difference. That is the shape the
3,041-file module has to be measured for — and the reason P3's parallel width, not the grouping
alone, is what has to pay.
Still open in P2: **P2.1** module scheduling (`moduleDependsOn` is not in `plan.json` yet, and the
bench's modules run one after another), **P2.3** stubs, and the private project's curve.

**P2.1 — scheduling across modules.** A module is compiled after the modules it depends on
(read from the POMs in `IndexProjectMain`, written into `plan.json` as `moduleDependsOn`).
Small modules form their own layer-0 groups and compile in parallel with the core module's
layer 0. This alone is worth measuring before any intra-module work.

**P2.2 — group size and overhead measured.** For `--min-group-files` in {5, 25, 100, 400} run
the bench; choose the smallest value whose measured wall time is within 2 % of the best. Record
the curve in this plan's follow-up section. This is where "splitting is slower" (the 32/64-file
chunking result) becomes a number instead of folklore: the earlier chunking was slower because
it ignored dependencies, and the bench now separates the two effects.

**P2.3 — stubs for a big SCC (experiment with a hard gate).** If `needsStubs` is non-empty:

1. Generate signature stubs from `classes.json` (members, parameter types, modifiers) for the
   SCC's public and protected surface into a staging root, compiled once.
2. Compile the SCC's downstream groups against the stubs **in parallel** with the SCC's real
   compile, then discard the staging classes.
3. Verify: all class bytes equal the sequential build (R3). If they do, keep it. If they do
   not, the report names the differing classes and the SCC stays one batch — the measurement
   is recorded and S5 is marked rejected for this project, not for the technique.

The known risk is `static final` constant inlining in dependents; step 3 is what decides it,
and a follow-up option (`--recompile-constant-users`) recompiles only the dependents whose
`type-refs` sites are `static-final` reads.

**Gate P2.** For the private project: `plan.md` shows the chosen strategies and the group-size
curve; the bench reports speedup for sequential groups vs one batch; **any strategy slower than
one batch is visible in the table**, not silently dropped.

### P3 — The parallel executor (inside `jcodebuddy-compile`)

New package `hr.hrg.jcodebuddy.compile.plan`:

```java
public record CompileGroup(String id, String module, int layer,
                           List<Path> sourceRoots, List<Path> files, Path output) {}
public interface CompilePlan { List<List<CompileGroup>> layers(); }   // P1's plan, in Java
public final class ParallelEcjCompiler {
    public ParallelEcjCompiler(Path projectRoot, CompilePlan plan);
    public Result compile(int threads);   // per-group + per-thread timings, diagnostics
}
public record Result(Map<String, GroupTiming> groups, Totals totals, List<Diagnostic> diagnostics) {}
```

**P3.1 — thread-safe shared state.** The work is small and mechanical:

- `SharedIndex`: `jarTypes`/`packageSet`/`packageModules` are read-mostly after `index()` —
  make them `ConcurrentHashMap`; `jarBytes`/`jdkTypeCache` are bounded LRU — guard each with
  one lock (they are hot; measure contention from the phase split and split the locks if it
  shows).
- `CachingNameEnvironment`: one instance per worker, sharing the `SharedIndex`; the per-compile
  `sourceUnits` map stays private to the worker (it already is).
- `ClassFileWriter`: one per worker; the identical-byte check reads the existing file and
  writes only on difference. Two workers never write the same class **because groups are
  disjoint by construction** (an SCC is never split, and a file belongs to exactly one group).
- `Compiler`: one per group, fresh, as today.

**P3.2 — ordering and the module output.** A group compiles into the module's real output
(`target/classes`). Groups in the same layer are disjoint and run concurrently; a group that
depends on an earlier layer starts only after that layer's barrier, so it sees those class
files. The executor asserts this: a worker may not start before every group it `dependsOn` has
finished. There is therefore no shared-file race by construction, not by luck.

**P3.3 — determinism and equality.** Diagnostics are compared as a sorted set
(file, line, message); class files are compared byte by byte against the sequential run's
output (compiled into a scratch directory first). The bench fails loudly on any difference.

**Gate P3.** `report.md` shows `classBytesEqual: true`, `diagnosticsEqual: true`, and a speedup
curve for 2/4/8/16 threads. Target: **≥ 2.5× at 8 threads** on the core module (3,041 files,
11.2 s baseline), with the per-layer table showing where the time went. If the curve flattens,
P4 is the next lever and the flat point is recorded in the report.

### P4 — ECJ internals: reuse first, subclass second, patch third

This phase exists because a monolithic SCC (or a flat profile) puts a ceiling on P3. The order
is deliberate: each step is cheaper and less invasive than the next, and each is measured.

**P4.1 — read (one sitting).** From `ecj-3.46.100-sources.jar` read, in this order:
`Compiler.java` (`beginToCompile`, `process`, `processCompiledUnits`, `parseThreshold`),
`ProcessTaskManager.java`, `ReadManager.java`, `LookupEnvironment.java` (`buildTypeBindings`,
`completeTypeBindings`, `typeCache`, `classFilePool`), `ClassFile.java`, `ClassFilePool.java`,
`FileSystem.java`/`ClasspathDirectory.java` (the name-environment half we replace).

**P4.2 — reuse what is already there (no patch).**

- `useSingleThread = false` — measured in P0.2; keep it in the executor if it wins.
- `CompilerStats` — already used for the report.
- `parseThreshold` — currently `-1` in our compiler. Setting a positive threshold makes ECJ
  diet-parse the first units and full-parse on demand; measure with the bench before adopting
  (it changes `beginToCompile`'s shape and interacts with `remainingIterations`).
- `ClassFilePool` — already `synchronized`; one pool per `LookupEnvironment`, so per-worker
  pools need no change.

**P4.3 — subclass before forking.** `EcjIncrementalCompiler` already subclasses `Compiler`
(`PhaseCompiler`). The same seam carries the first real patches:

- **P4.3a — N-way `process`.** `processCompiledUnits` is `protected`, and ECJ's own code
  already runs `process(unit)` on a worker thread (`ProcessTaskManager`). Subclass it to run
  `process(unit, i)` on an N-thread pool and accept results on the calling thread (class-file
  writing stays serialized, as ECJ already does). Needs: per-unit `stats` accumulation made
  thread-safe (per-thread `CompilerStats` summed after the pool drains is the cheap version),
  and a check that `LookupEnvironment` is only read for the units in hand. Gate: byte-equality
  and ≥ 15 % on the one-batch run, else record and drop.
- **P4.3b — parallel parsing.** `Parser` is per-unit stateful; `beginToCompile` parses units
  one by one on the calling thread. Subclass `beginToCompile` to parse on a pool with one
  `Parser` (and `ProblemReporter`) per thread, producing the same
  `CompilationUnitDeclaration[]` in the same order before bindings are built. This is the
  largest single lever if `parse` is a large share in P0's split. Gate: byte-equality; no
  change to `remainingIterations` handling.
- **P4.3c — parallel reads.** Already in ECJ (`ReadManager`) once `useSingleThread = false`;
  verify it is actually engaged by our `ICompilationUnit` implementation (`SourceUnit`) —
  `cacheSource()`/`getContents()` must support it.

**P4.4 — fork only if a private member blocks an override.** Create
`jcodebuddy/jcodebuddy-ecj-patch` (artifact `jcodebuddy-ecj-patch`, **EPL-2.0 headers on every
file**, `META-INF/NOTICE` naming the upstream version and each patch), built from the sources
jar, and exclude `org.eclipse.jdt:ecj` from `jcodebuddy-compile`'s dependencies so the patched
classes win. Rules: minimal diffs, one section per patch with the upstream bug number (or "no
upstream id" plus our measurement), a `README.md` table
`patch → file → why → measured win → risk`, and a `-D` switch that falls back to stock ECJ so
a regression is one property away. The fork is a **dependency**, never a relicense of ECJ (R6).

**P4.5 — upstream.** If a patch is general (N-way `process`), post it to Eclipse as a proposal
with the measurement. Not a prerequisite; a second-order benefit.

**Gate P4.** The timings table gains a row per adopted patch with the delta against the
previous row. Every rejected idea is in this plan's follow-up with its number, so nobody
re-tries it without new evidence.

### P5 — Integration and scheduling

- **IntelliJ plugin** (`webview/webview-intellij-incremental`): read
  `<project>/.jcodebuddy/cache/compile-plan/plan.json` when present and hand the groups to
  `ParallelEcjCompiler` on **Rebuild**; fall back to today's one-batch-per-module when the plan
  is absent or stale (a plan whose layout signature — module outputs + source roots — no
  longer matches is ignored, with one log line). Version bump + README section.
- **Benchmarks**: `benchmarks/fsmeta-auto-build` gains a `--plan` mode so the same measurement
  runs from the repository's own benchmark harness.
- **Docs**: `jcodebuddy-compile/README.md` gains "Parallel compilation" (the executor contract
  and the report), `project-automation/cycles/README.md` gains the `plan` subcommand, and this
  plan gains a "Follow-up measurements" section per gate.
- **Schedule**: add the steps to `plans/unified-plan.md` once P0's numbers exist (the schedule
  wants effort-sized, gated steps; P0–P2 are three such steps).

## 6. Hurdles and the step that answers each

| Hurdle                                                  | Step that answers it                                                              |
| ------------------------------------------------------- | --------------------------------------------------------------------------------- |
| The 3,000-file module is one giant SCC                  | P1.3 marks it `needsStubs`; P2.3 tries stubs; P4.3a/P4.3b parallelize inside the SCC, which no grouping can split |
| Chunking was already tried and was slower               | P2.2 measures the group-size curve with dependency-aware groups; the earlier failure (missing-type diagnostics) is exactly what SCC grouping removes |
| `SharedIndex` is not thread-safe                        | P3.1: `ConcurrentHashMap` for the read-mostly maps, a per-map lock for the bounded caches, one name environment per worker |
| Class writers race on the same file                     | P3.2: an SCC is never split, so no two groups own the same file, and the executor asserts dependency order |
| `CompilerStats` fields race with N workers              | P4.3a: per-thread stats summed after the pool drains (the first version may simply synchronize the four `long`s and measure the cost) |
| ECJ internals are private and block the override        | P4.4: the fork module with EPL headers and one property to fall back to stock ECJ |
| The private project cannot be copied into this checkout | The tools write a bounded report; only `report.md`/`report.json` (and a small `plan.md`) cross the boundary |
| A module has no `target/classes` yet                    | P0/P3 create the output directory before the first compile (the plugin already learned this lesson, commit `d49ee81`) |
| Maven classpath for the private project                 | The launcher runs `mvn -o -q -pl <module> dependency:build-classpath -Dmdep.outputFile=…` per module; the file's path goes into `plan.json` |

## 7. What this plan deliberately does not do

- No heap or GC profiling in the report (R4). If an OOM appears, the mode is recorded as
  failed and the user raises `-Xmx`, exactly as the plugin's README says today.
- No per-file timing lists, no diagnostics text dumps, no class-name lists beyond the ten SCC
  samples (R4, and the report stays pasteable).
- No change to the public `EcjIncrementalCompiler` behaviour unless a gate passes; the new API
  is additive and defaulted (`setUseSingleThread`, `lastPhaseNanos`, the `plan` package).
- No scheduling churn in `plans/unified-plan.md` before P0 has numbers.

## 8. Definition of done

1. `bun scripts/compile-plan.js all --project <dir>` produces `report.md`/`report.json` with two
   sections, under the size bounds, on the private project.
2. The report shows **one-batch → parallel-8** improvement on the core module, with
   `classBytesEqual: true` and `diagnosticsEqual: true`, and the per-layer table explaining the
   remaining serial time.
3. Any adopted ECJ patch is isolated behind a property, reproducible from
   `jcodebuddy-ecj-patch`, and documented with its measured win.
4. The IntelliJ plugin's **Rebuild** uses the plan when present, falls back cleanly when not,
   and its README says which report to read when a number looks wrong.
5. `plans/unified-plan.md` carries the finished steps, and this plan carries a follow-up section
   with every measurement — including the rejected ideas.

## 9. After this plan (recorded so it is not re-invented)

- **S6 — incremental fan-out.** `type-refs.json` gives the reverse graph: a changed file's group
  plus every group whose files reference the changed types (transitively, through signatures)
  is the recompile set. That turns the plugin's current "changed files + failed files" into
  "changed groups", which is where a 440 ms group replaces an 11 s rebuild.
- **Cross-module jars.** Today modules compile into `target/classes` and read each other's
  directories. A "module jar per layer" mode would let the driver skip whole-module recompiles
  when only an implementation (not a signature) changed; it needs the per-row signature hash,
  which the class index already carries (`checksum`).
- **A plan cache in `.jcodebuddy/`.** `plan.json` is cheap to rebuild but the *graph* is not;
  store it under `.jcodebuddy/cache/compile-plan/` with the layout signature, exactly like the
  incremental build's `compiled-hashes.tsv`.

## 10. Optimisation inventory — measured, for the user to accept or skip

Every candidate found so far, with the number that decides it. **Nothing here is implemented as an
optimisation**: the tooling only *measures* (sizes, per-phase and per-step timings), because which path is
worth its complexity is the project owner's call (their instruction, 2026-11-27). Each accepted item becomes a
step whose gate is its measured improvement **and** byte-equality/diagnostics-equality (R3).

Baseline, 2026-11-27, this repository's `jcodebuddy-core` (57 files, 502,747 source bytes, 97 class files),
one iteration — a small module, so extrapolate to 3,000 files (~×53):

| volume       | bytes   | note                                                                               |
| ------------ | ------: | ---------------------------------------------------------------------------------- |
| source text  | 502,747 | what a source-bytes cache would hold                                               |
| index tables | 708,814 | classes 293,019 · type-refs 388,657 · imports 14,717 · mtimes 6,629 · module 5,792 |
| class output | 456,791 | 97 classes (0.91 × source)                                                         |

| step                      | wall     | breakdown                                                                                     |
| ------------------------- | -------: | --------------------------------------------------------------------------------------------- |
| index                     | 8,359 ms | read 10 · javac syntax check 1,806 · OpenRewrite parse 5,604 · write tables 32 · type-refs 11 |
| plan                      | 9 ms     | reads the 709 KB of JSON above                                                                |
| bench (one-batch)         | ~300 ms  | read source 5 · setup 20 · compare classes 34 · write classes 27 · ECJ phases ~230            |
| bench (sequential groups) | ~300 ms  | same, split over the groups (width 1 for this module)                                         |
| classpath (per module)    | ~2–4 s   | one Maven `dependency:build-classpath` run per module                                         |

The parse split is a one-off probe (`JavaSyntaxCheck` vs `SourceReader.readText`), not per-run instrumentation.

| #   | where    | candidate                                                                        | measured today                                                                       | expected                                                                                      | complexity                           | risk                                                                                | accept/skip |
| --- | -------- | -------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------ | --------------------------------------------------------------------------------------------- | ------------------------------------ | ----------------------------------------------------------------------------------- | ----------- |
| I1  | index    | per-file cache: `MetadataCache` (DEC-041) for the facts + a body-names TSV keyed by the same checksum | parse 6,694 ms cold                                             | **done 2026-11-27: re-index 7,049 → 270 ms (26×, 57/57 hits)**; `cacheHits` in `timings.json` | medium                               | low                                                                                 | **done**    |
| I2  | index    | parallel parse: one parser per worker, deterministic merge                       | OpenRewrite 5,604 + javac 1,806 ms                                                   | ~1/6 at 8 threads (~1.2 s) minus merge                                                        | high (parser is shared static today) | medium (thread-safety, determinism)                                                 |             |
| I3  | index    | skip the javac syntax check                                                      | 1,806 ms of 8,359 (22%)                                                              | −22%                                                                                          | low                                  | **high** (F-34: OpenRewrite recovers from broken source, javac is the only witness) |             |
| I4  | index    | hash from the bytes already read, not re-read in `stampFileFacts`                | write tables 32 ms (read+hash inside)                                                | < 32 ms                                                                                       | low                                  | low                                                                                 |             |
| I5  | index    | skip the parse for `package-info`/`module-info` (no types to index)              | part of the 7,410 ms                                                                 | tiny (a few files)                                                                            | low                                  | low                                                                                 |             |
| I6  | index    | binary/mmap tables (metadata-arena) instead of JSON                              | 709 KB tables; plan reads them in 9 ms                                               | write 32 ms + load 9 ms + the JS heap a parsed copy costs                                     | high                                 | medium (a second format, DEC-030's reader purity)                                   |             |
| I7  | index    | dedupe `type-refs.json` sites by (owner, resolved target)                        | 3,042 files: 140,941 sites for 18,373 edges; 44.8 MB of the 68.2 MB index            | **done 2026-11-27: type-refs 389 → 146 KB on core (−62 %), tables 709 → 467 KB**              | low                                  | low (the graph uses one edge per pair either way)                                   | **done**    |
| C1  | compile  | skip the identical-class compare when counts are not needed                      | compare 34 ms of ~300 (11%)                                                          | −34 ms per 57 files                                                                           | low                                  | low (loses changed/unchanged counts)                                                |             |
| C2  | compile  | size check before reading an existing class file                                 | inside C1's 34 ms                                                                    | small                                                                                         | low                                  | low                                                                                 |             |
| C3  | compile  | cache output directories (a dir is created once per compile)                     | write 27 ms (9%)                                                                     | **done 2026-11-27: write 27 → 13 ms**                                                         | low                                  | low                                                                                 | **done**    |
| C4  | compile  | cache source roots' real paths (`toRealPath` per unit)                           | setup 20 ms (7%)                                                                     | **done 2026-11-27: setup 20 → 11 ms**                                                         | low                                  | low                                                                                 | **done**    |
| C5  | compile  | parallel groups (P3's executor)                                                  | sequential ≈ 1.0 × one batch on this module                                          | the real lever; this module's width is 1                                                      | high                                 | medium                                                                              |             |
| C6  | compile  | ECJ worker path, `parseThreshold`, P4 subclasses                                 | P0: 1.7 × on a 7-file batch                                                          | unknown at 3k                                                                                 | medium                               | medium                                                                              |             |
| O1  | pipeline | skip the tool build by timestamp instead of always `package`                     | ~5–10 s on the first run of a session                                                | −5–10 s per run                                                                               | low                                  | low                                                                                 |             |
| O2  | pipeline | cache per-module classpath by POM hash                                           | one Maven run per module per bench (4.9 s on the 3,042-file module)                  | −4.9 s per run                                                                                | medium                               | **skip**: the resolve also refreshes sibling `target/classes`; caching it would measure a stale tree |  |
| O3  | bench    | reuse source bytes across iterations                                             | read 5 ms per iteration                                                              | negligible (ECJ parse dominates)                                                              | low                                  | low                                                                                 |             |
| M1  | memory   | index in RAM vs mmap vs disk                                                     | 709 KB per 57 files ⇒ ~37 MB tables per 3k files; a parsed JS copy is several × that | your machine's budget decides                                                                 | high                                 | medium                                                                              |             |

**Not measured yet** (and why): per-file timing lists (R4: the report is pasteable and a project's file names
are its own), GC/JVM heap logs (R4; a single `usedHeap` number after a bench could be added if M1 needs it),
and memory-mapped *source* reads (dominated by parse, see I2 — worth measuring only if I2 lands first).

**Every run records itself.** `report --label <text>` appends a compact row to `<out>/measurements.md` and
`.json` — volumes, the index read/parse/write split, the compile read/setup/compare/write split, the modes'
wall times, bytes-equal — numbers only, no project or file name. That is how this table grows on another
project: run the baseline with one label, an accepted optimisation with another, and compare the columns the
candidate is supposed to move. A repeat of a label replaces its row.