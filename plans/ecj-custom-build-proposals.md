# ECJ patch proposals — a custom compiler build for caching, reuse and parallelism

> **Status:** proposal. Nothing here is implemented; the current plugin-side work is the baseline this builds on.
> **Owner:** the maintainer.
> **Why this document exists:** the plugin has been optimised as far as ECJ's public surface allows, and the
> remaining numbers are inside ECJ itself. This records the changes worth making to a **pinned, custom ECJ build**
> bundled with `jcodebuddy-compile`, each with the measurement that motivates it, the API shape, and the risk.

## Where the time goes today (measured on a 3,042-file module, 21 MiB of class files)

| stage           | single batch, warm | note                                                                                                |
| --------------- | -----------------: | --------------------------------------------------------------------------------------------------- |
| parse           | 353–391 ms         |                                                                                                     |
| **resolve**     | **4.0–4.5 s**      | `findMs` ~2.7–3.2 s of it: 31,256 lookups, 1,463 answered (each parses a class file), 29,789 misses |
| analyze         | 85–169 ms          |                                                                                                     |
| generate        | 627–1,560 ms       |                                                                                                     |
| read + setup    | 115–140 ms         | after the `SourceUnit` fix                                                                          |
| write           | 606–676 ms         | inline NIO, one writer                                                                              |
| classpath index | 213–237 ms         | cold only, by design                                                                                |

Parallelism already available **within the current plugin**: up to 16 pair compilers over the provably-unchanged
files (measured 2.8× on warm builds: 9,185 ms at one pair, 3,250 ms at sixteen). What it cannot do is parallel
*resolve* inside one batch, reuse resolved bindings across builds, or avoid re-parsing unchanged sources — those are
ECJ-level.

## P1 — Resolved-type cache (the largest single win)

**Problem.** Every compile builds a fresh `LookupEnvironment`; resolving the ~1,463 classpath types the sources
reference re-reads and re-parses their class files (`ClassFileReader`), and constructs their
`BinaryTypeBinding`s, supertypes included. That is the ~1.5–2 s of `findMs` that survives every plugin-side fix.

**Change.** Add an optional, serialisable cache of **completed binary bindings for classpath types only**:

- key: the type's internal name (`a/b/C`), under a classpath signature (the plugin already computes one);
- value: the type's resolved shape — modifiers, superclass name + its binding reference, interfaces, field and
  method signatures, annotation defaults, enclosing/nested relation; class-file bytes not needed once resolved;
- lifecycle: `LookupEnvironment` consults the cache when it needs a classpath type, materialises a
  `BinaryTypeBinding` from the record instead of reading and parsing the class file, and writes records for the
  types it resolved.
- invalidation: the classpath signature (jar path + size + mtime, or a WyHash of the jar index) and ECJ's own
  version. A mismatch means "resolve as today", never a wrong answer.

**Where.** `LookupEnvironment.askForType(...)`, `BinaryTypeBinding` construction, `ClassFileReader`.

**Expected.** `findMs` 2.7 s → ~0.5 s on a warm build; a cold build unchanged (empty cache). This is the only
proposal that removes work rather than rearranging it.

**Risk.** A binding record that omits something ECJ later mutates is a wrong-compile risk, so the record must be
complete by construction and the cache must be validated per type on load (name, superclass chain depth, member
counts). Start with *supertypes only* (no members) if that is what the measurement says the cost is.

## P2 — Parse once, compile in layers (removes the double read a layered clean build would need)

**Problem.** A layered build needs a dependency graph before it has class files. From the plugin the only
cache-free source is re-reading the sources (rejected: slower). ECJ already parses them, and then throws the ASTs
away after code generation.

**Change.** Expose a two-phase API:

```java
interface BatchPlan {
    void begin(ICompilationUnit[] units);            // parse only, ASTs retained
    CompilationUnitDeclaration[] parsed();
    void compile(int[] unitIndexes);                 // resolve + analyze + generate for a subset
}
```

so a driver can `begin` once, derive the file graph from the retained ASTs (a `TypeReference`/`NameReference`
visitor), order the units into layers, and `compile` layer by layer, each layer in parallel where the graph allows.

**Where.** `Compiler.beginToCompile`, `unitsToProcess`, `processCompiledUnits`, `CompilationUnitDeclaration`.

**Expected.** A clean build gets the layered parallel path with **no second read** of any source; parse is paid
once. From the measured graph (13 layers, 47 % SCC) the compile phase projects to ~1.67× at four partitions.

**Risk.** ASTs retained across the phases are larger live memory (3,042 units) and the API must state who owns
them. This is also the prerequisite for P4.

## P3 — Parallel code generation through a sink

**Problem.** `generate` is 0.6–1.6 s per batch and is single-threaded per unit, because the class files are written
inside the compiler's unit loop.

**Change.** After resolve/analyze, generation for a unit is read-only over its bindings, so give the compiler an
optional `ClassFileSink` and let a driver generate units on a pool:

```java
interface ClassFileSink { void accept(CompilationUnitDeclaration unit, ClassFile[] classFiles); }
```

The compiler calls the sink per unit instead of writing files; a driver runs the units through an executor and
writes its own classes (which is what the plugin's pair arrangement already does per partition).

**Where.** `Compiler.processCompiledUnits`, `ClassFileWriter` as the requestor.

**Expected.** `gen` 0.6–1.6 s → ~0.2–0.4 s on 16 threads; with P2 it composes into the layered build.

**Risk.** Class-file emission is where ECJ has historically had order-sensitive state (`stackMap`, `codeStream`
reuse). Gate it behind a flag and verify byte-identical output against the sequential path (the plugin already has
that check: 3,720 identical classes on a clean rebuild).

## P4 — Skip unchanged units inside a batch

**Problem.** A "Rebuild All" recompiles everything; the plugin already avoids that with its own hash store, but ECJ
has no notion of "this unit's classes are current".

**Change.** `ICompilationUnit` gains an optional `ContentHash`/`ClassFileHash` pair, and `Compiler` skips
parse→resolve→generate for a unit whose class files on disk already carry the hash it would produce. Needs P2's
parse-once API to be useful for a batch.

**Expected.** Turns the current "changed files only" plugin path into a compiler-level guarantee; makes a
"rebuild" cheap even when the plugin is not driving it.

**Risk.** Skipping a unit whose class file is missing but whose hash matches is wrong; the check must be
"hash matches **and** every expected class file exists".

## P5 — A name environment with a prefetch and a negative cache ECJ consults

**Problem.** 29,789 of 31,256 lookups miss, and each miss still walks the environment's steps. The plugin removed
the class-loader probe and the empty-output stat, but ECJ does not know a name is known-absent, so it asks again
for every occurrence.

**Change.** Extend `INameEnvironment` with:

```java
NameEnvironmentAnswer[] findTypes(char[][][] compoundNames);   // bulk, for prefetch
boolean isKnownAbsent(char[][] compoundName);                  // ECJ caches the answer for the unit scope
```

and let `LookupEnvironment` consult `isKnownAbsent` before `findType`. The bulk call lets a driver hand the
environment the previous build's resolved names (measured prefetch: 5–9 ms for 1,462 types) so the first
resolution of each is a cache hit.

**Expected.** The miss path stops being re-walked; with P1 it becomes irrelevant for classpath types.

**Risk.** `isKnownAbsent` must never be true for a type that could appear later in the same batch (a source type
or an annotation-processor output); restrict it to classpath names, which are static for the batch.

## P6 — Deterministic class-file bytes

**Problem.** One clean rebuild produced **5 class files differing** from the previous output while 3,715 were
identical; the next run produced 0. Identical sources and compiler should give identical bytes, otherwise any
downstream hash (uploads, incremental caches, the plugin's own comparison) is unreliable.

**Change.** Identify the source of the difference (attribute ordering, lambda/inner-class numbering, annotation
default emission) and make the emitter order-stable; add a test that compiles a fixture twice in one JVM and
compares bytes.

**Expected.** Reproducible builds; the plugin's clean-rebuild report becomes a trustworthy equality check.

**Risk.** None to correctness; it is a stabilisation.

## What we measured after writing this, and what it changed

The plugin side was pushed to its limit first, and the results move this document's priorities.

**Clean build is no longer the problem it was.** Measured on the reference project (3,042 files, 3,720 classes, 21 MiB):

| stage             | before this work | now    |
| ----------------- | ---------------: | -----: |
| clean rebuild     | 12.6 s           | 4.86 s |
| main module       | ~9.0 s           | 3.78 s |
| resolve           | 5.5–7 s          | 1.97 s |
| `findMs`          | 3.4 s            | 159 ms |
| filesystem probes | ~226,000         | 0      |

The wins came from the plugin, not from ECJ: parsed class files cached with the name environment (a repeated build
in one session drops `findMs` from 3.3 s to 56 ms), one shared union index, and — the largest single one — declaring
every build output so an empty-output lookup is answered without a filesystem probe.

**The dependency-graph path (P2) was measured and removed.** Layering compiles correctly from an empty output, but
in the IDE a 14-layer build took **14.7 s against 8.0 s** for one batch: sequential layers split into partitions make
every partition resolve the whole classpath again while layers cannot overlap. Do not re-attempt layering without a
resolved-binding cache to make each partition's resolve cheap.

**P1 is deprioritised.** Cold resolve is now 1.97 s, of which 0.16 s is the name environment; the rest is ECJ
building bindings. Reusing those bindings needs a serialised binding graph — three increments rather than one patch —
and the incremental path (sub-second) is where the user's real editing latency lives. Keep P1 for the day a clean
build must go below ~3 s, or when a layered build makes each partition's resolve the bottleneck.

**Still worth having, cheap:** P6 determinism (a clean rebuild now reports `identical` exactly, so any regression is
visible) and P3 parallel generation (`gen` is 0.6 s of a 3.8 s compile).

## Original order of work (kept for the record)

| order | proposal                            | measured basis                              | expected win                          |
| ----- | ----------------------------------- | ------------------------------------------- | ------------------------------------- |
| 1     | **P1 resolved-type cache**          | `findMs` 2.7 s of 4.0–4.5 s resolve         | resolve 4.3 s → ~1.5 s on warm builds |
| 2     | **P2 parse-once + layered compile** | graph: 13 layers, 47 % SCC, 1.67× projected | clean compile phase 7.1 s → ~4.3 s    |
| 3     | **P3 parallel generation**          | `gen` 0.6–1.6 s                             | gen → ~0.3 s                          |
| 4     | **P6 determinism**                  | 5/3,720 differing once                      | trustworthy incremental equality      |
| 5     | **P4 skip unchanged**               | plugin already does it                      | compiler-level guarantee              |
| 6     | **P5 bulk + absent cache**          | 29,789 misses                               | smaller once P1 lands                 |

## How a custom build is produced and consumed

- **Pin the upstream version** (`3.46.100` today) and keep the patch set in `jcodebuddy/ecj-patches/` as `git`
  patches against that tag, one patch file per proposal, so a rebase is explicit.
- **Build** with the repository's Maven (JDK 25, no publishing under `project-automation`'s rules): the patched
  ECJ is a library artifact, `hr.hrg.jcodebuddy:ecj:<version>-jcb<n>`, installed locally for development.
- **Consume** from `jcodebuddy-compile` by version bump only; the plugin bundles whatever `jcodebuddy-compile`
  depends on, so no plugin-side change is needed per patch.
- **Gate**: the compiler module's tests (19 today) plus two new ones — byte-identical output against the
  unpatched compiler for a fixture, and a resolve-time assertion proving P1 is actually consulted.

## What this document does not claim

None of these make a from-scratch build of 3,042 files take ~1 s: parse + resolve + analyze + generate for that
input is bounded by ECJ's own work, and the SCC (47 %) bounds any intra-module parallelism. The realistic target
after P1–P3 is a **warm rebuild of ~1.5–2 s** and a **clean build of ~3.5–4.5 s**, with the ~1 s figure reachable
only when most files are not recompiled at all — which is the incremental path, not the clean one.
