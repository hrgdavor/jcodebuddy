# Progress — Single-file incremental compile latency
schema: 1
updated: 2026-12-20T12:06:52+01:00   revision: 1   sha256:

## Tasks
- [>] T1 Instrument the changed-only pass with a per-stage latency breakdown — doing
- [ ] T2 Extend the compile microbenchmark with three latency fixtures
- [ ] T3 Replace outputIncomplete()'s per-pass tree walks with incrementally maintained counts
- [ ] T4 Keep class hashes, diagnostics and output stamps in memory; persist incrementally off the compile thread
- [ ] T5 Coalesce UI work: debounce highlighting to changed files, move Wolf publication off the compile thread
- [ ] T6 Make the POM check cheap using cached mtimes or the change event
- [ ] T7 Batch logging: one summary line per successful small pass, per-diagnostic lines only on failure
- [ ] T8 Preserve ECJ negative lookup caches across compiles while the source is immutable
- [ ] T9 Stop emitting ECJ warnings the pass does not need
- [ ] T10 Verify the single-file plugin path is minimal
- [ ] T11 Avoid re-stamping outputs the pass did not rewrite
- [ ] T12 Compare measured ECJ-only time with the 10 ms target and record the ECJ floor

## T1 — current task
goal: Instrument the changed-only pass so a single-file edit logs one per-stage breakdown line, establishing where latency lives before any optimisation.
accepts: unknown — no acceptance check supplied
done:
open:
- Add per-stage timing to the changed-only pass in IncrementalBuildService and emit one breakdown line (passMs = changeSet + outputIncomplete + compilerLookup + ecj(parse/resolve/analyse/gen/write) + publish + saveHashes + rememberStamps + reportProblems + refreshHighlighting + log) when changed.size() == 1.
decisions:
evidence:
next: Instrument the changed-only pass in IncrementalBuildService.java with per-stage breakdown logging.

## Task details
### T1 — Instrument the changed-only pass with a per-stage latency breakdown
detail: Instrument the changed-only pass and log one breakdown line when changed.size() == 1: passMs = changeSet + outputIncomplete + compilerLookup + ecj(parse/resolve/analyse/gen/write) + publish + saveHashes + rememberStamps + reportProblems + refreshHighlighting + log. The Phase-0 gate is a table of ms per stage for all three fixtures; it decides how much is plugin overhead (must shrink) and what ECJ alone costs (the floor).
accepts: unknown — no acceptance check supplied

### T2 — Extend the compile microbenchmark with three latency fixtures
detail: Extend the compiler microbenchmark (scripts/compile-bench.js, CompileBenchMain in jcodebuddy/jcodebuddy-compile) with three fixtures, warm median of 20 runs: a tiny class, a ~300-line class, and a generated entity unit with ~69 classes.
accepts: unknown — no acceptance check supplied

### T3 — Replace outputIncomplete()'s per-pass tree walks with incrementally maintained counts
detail: No per-pass tree walks. Replace outputIncomplete()'s walks with counts maintained incrementally per root (from the hash store and changed/deleted sets); recompute only on roots refresh or full rebuild. Keep the whole-root fallback when output really is incomplete.
accepts: unknown — no acceptance check supplied

### T4 — Keep class hashes, diagnostics and output stamps in memory; persist incrementally off the compile thread
detail: No full-store rewrites on the compile thread. Keep class hashes, diagnostics and output stamps authoritative in memory. Persist incrementally (append journal or debounced async snapshot), with replay at startup so a crash does not lose compiled-hash knowledge.
accepts: unknown — no acceptance check supplied

### T5 — Coalesce UI work: debounce highlighting to changed files, move Wolf publication off the compile thread
detail: Coalesce UI work. refreshHighlighting() only for changed files, debounced (about 100-150 ms). Keep Wolf publication off the compile thread; maintain a marked-file set instead of scanning every pass.
accepts: unknown — no acceptance check supplied

### T6 — Make the POM check cheap using cached mtimes or the change event
detail: Cheap POM check. Use cached POM mtimes or the change event instead of reading/hashing the chain each pass.
accepts: unknown — no acceptance check supplied

### T7 — Batch logging: one summary line per successful small pass, per-diagnostic lines only on failure
detail: Logging. One summary line per successful small pass; per-diagnostic lines only on failure; batch file appends.
accepts: unknown — no acceptance check supplied

### T8 — Preserve ECJ negative lookup caches across compiles while the source is immutable
detail: Preserve negative lookup caches across compiles where the source is immutable. In CachingNameEnvironment, keep "not in JDK" and "not in jars" results for the life of the compiler's SharedIndex; clear them when the classpath is rebuilt or a jar changes. Keep output-directory negatives per compile with directory stamp validation. Evidence: full compile logs show miss=30,045, findMs=4,074 for 3,079 files.
accepts:
- bun scripts/mvn-fast.js --fast

### T9 — Stop emitting ECJ warnings the pass does not need
detail: Stop producing warnings that the pass does not need. Set all non-error report categories to ignore; never touch error reporting. Verify class bytes are unchanged.
accepts:
- bun scripts/mvn-fast.js --fast

### T10 — Verify the single-file plugin path is minimal
detail: Verify the single-file path is minimal in the plugin: no pair/chunk split, no streaming writer start, no retry rounds, no dependent recompile when the API shape is unchanged (it should trigger only on API change; assert with timing).
accepts: unknown — no acceptance check supplied

### T11 — Avoid re-stamping outputs the pass did not rewrite
detail: Avoid re-stamping outputs for classes the pass did not rewrite.
accepts: unknown — no acceptance check supplied

### T12 — Compare measured ECJ-only time with the 10 ms target and record the ECJ floor
detail: After Phase 2 compare measured ECJ-only time with 10 ms. If ECJ compile+write is ≤ 7 ms, the total is single-digit; report p50/p95 per fixture. If ECJ alone exceeds 10 ms for a fixture (expected for the generated 69-class entity), record the exact floor and per-file-size curve. ECJ has no partial-unit mode: reaching below the floor would mean replacing ECJ for body-only edits (e.g. bytecode patching), a separate project that puts byte-identity and diagnostics at risk.
accepts:
- bun scripts/mvn-jdk25.js

## Open questions
- [ ] Q1 Gradle-plugin tasks (T1, T3, T4, T5, T6, T7, T10, T11) have no allowed-family acceptance command — the plan builds webview/webview-intellij-incremental with gradlew.bat, which is outside the harness command families and has no bun wrapper (unlike Maven's bun scripts/mvn-fast.js). Supply an allowed-family check for plugin tasks (e.g. a bun wrapper around gradlew test), or approve gradlew as an acceptance command. — needs human
- [ ] Q2 T2's benchmark and T12's floor table need scripts/compile-bench.js, which requires --source-root and --out; the plan does not say how the three fixtures (tiny class, ~300-line class, generated entity unit with ~69 classes) are provided or located. Supply the fixture source roots (or checked-in fixture paths plus an invocation) so a runnable command can be written. — needs human
- [ ] Q3 The final gate bun scripts/mvn-jdk25.js covers the Maven reactor (including jcodebuddy-compile) but not the Gradle plugin; what command verifies the plugin's byte-identity / Rebuild-All (ECJ) guarantee and the ≤ 3 ms / ≤ 7 ms latency targets end-to-end? — needs human

## Decisions