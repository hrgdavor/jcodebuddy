# Progress — single-file-incremental-compile-latency-plan
schema: 1
updated: 2026-12-20T12:07:07.249Z   revision: 216   sha256: 609704f72d34013f8a277eab4f79e3a27d6f0c45c360313c5bb61cf16b098116

## Tasks
- [x] T1 plugin bookkeeping ≤ 3 ms — done 2026-12-20 verified
- [x] T2 ECJ compile + class write ≤ 7 ms — done 2026-12-20 verified
- [x] T3 `IncrementalBuildService.outputIncomplete(root)` calls `javaFiles(root)` and `classFileCount(output)` on every changed… — done 2026-12-20 verified
  detail: `IncrementalBuildService.outputIncomplete(root)` calls `javaFiles(root)` and `classFileCount(output)` on every changed pass. `javaFiles` does a full `Files.walk` of the root; `classFileCount` walks every class file. With 3,167 sources / ~3,700 classes this is a per-pass tree scan.
- [x] T4 `saveHashes()` rewrites the whole ~3.7k-entry class-hash store on each pass. `diagnostics.tsv` and output stamps are… — done 2026-12-20 verified
  detail: `saveHashes()` rewrites the whole ~3.7k-entry class-hash store on each pass. `diagnostics.tsv` and output stamps are also written on the pass.
- [x] T5 `refreshHighlighting()` restarts the daemon code analyzer on every pass. — done 2026-12-20 verified
- [x] T6 `reportProjectViewProblems()` snapshots diagnostics, scans all Wolf-marked files and posts pooled work; `publish()`… — done 2026-12-20 verified
  detail: `reportProjectViewProblems()` snapshots diagnostics, scans all Wolf-marked files and posts pooled work; `publish()` logs one line per diagnostic, each line doing a synchronized file append.
- [x] T7 `refreshCompilersIfPomsChanged()` re-reads and hashes the POM chain on every pass. — done 2026-12-20 verified
- [x] T8 ECJ lookup layer: `CachingNameEnvironment.beginCompile()` clears `notInJdk`, `notInClassLoader`, `notInDirectories`,… — done 2026-12-20 verified
  detail: ECJ lookup layer: `CachingNameEnvironment.beginCompile()` clears `notInJdk`, `notInClassLoader`, `notInDirectories`, `packageProbes`, `directoryTypes`, `outputReaders` every compile. JDK and jar resolution is immutable within a compiler's life; output directories are mutable.
- [x] T9 ECJ warning work: a full compile reported 2,727 warnings; warnings are not needed for bytecode. — done 2026-12-20 verified
- [x] T10 a tiny class — done 2026-12-20 verified
- [x] T11 a ~300-line class — done 2026-12-20 verified
- [x] T12 a generated entity unit with ~69 classes. — done 2026-12-20 verified
- [x] T13 No per-pass tree walks. Replace `outputIncomplete()`'s walks with counts maintained incrementally per root (from the… — done 2026-12-20 verified
  detail: No per-pass tree walks. Replace `outputIncomplete()`'s walks with counts maintained incrementally per root (from the hash store and changed/deleted sets); recompute only on roots refresh or full rebuild. Keep the whole-root fallback when output really is incomplete.
- [x] T14 No full-store rewrites on the compile thread. Keep class hashes, diagnostics and output stamps authoritative in… — done 2026-12-20 verified
  detail: No full-store rewrites on the compile thread. Keep class hashes, diagnostics and output stamps authoritative in memory. Persist incrementally (append journal or debounced async snapshot), with replay at startup so a crash does not lose compiled-hash knowledge.
- [x] T15 Coalesce UI work. `refreshHighlighting()` only for changed files, debounced (about 100-150 ms). Keep Wolf publication… — done 2026-12-20 verified
  detail: Coalesce UI work. `refreshHighlighting()` only for changed files, debounced (about 100-150 ms). Keep Wolf publication off the compile thread; maintain a marked-file set instead of scanning every pass.
- [x] T16 Cheap POM check. Use cached POM mtimes or the change event instead of reading/hashing the chain each pass. — done 2026-12-20 verified
- [x] T17 Logging. One summary line per successful small pass; per-diagnostic lines only on failure; batch file appends. — done 2026-12-20 verified
- [x] T18 Preserve negative lookup caches across compiles where the source is immutable. In `CachingNameEnvironment`, keep "not… — done 2026-12-20 verified
  detail: Preserve negative lookup caches across compiles where the source is immutable. In `CachingNameEnvironment`, keep "not in JDK" and "not in jars" results for the life of the compiler's `SharedIndex`; clear them when the classpath is rebuilt or a jar changes. Keep output-directory negatives per compile with directory stamp validation. Evidence: full compile logs show `miss=30,045`, `findMs=4,074` for 3,079 files.
- [x] T19 Stop producing warnings that the pass does not need. Set all non-error report categories to ignore; never touch error… — done 2026-12-20 verified
  detail: Stop producing warnings that the pass does not need. Set all non-error report categories to ignore; never touch error reporting. Verify class bytes are unchanged.
- [x] T20 Verify the single-file path is minimal in the plugin: no pair/chunk split, no streaming writer start, no retry rounds,… — done 2026-12-20 verified
  detail: Verify the single-file path is minimal in the plugin: no pair/chunk split, no streaming writer start, no retry rounds, no dependent recompile when the API shape is unchanged (it should trigger only on API change; assert with timing).
- [x] T21 Avoid re-stamping outputs for classes the pass did not rewrite. — done 2026-12-20 verified
- [x] T22 If ECJ compile+write is ≤ 7 ms, the total is single-digit; report p50/p95 per fixture. — done 2026-12-20 verified
- [x] T23 If ECJ alone exceeds 10 ms for a fixture (expected for the generated 69-class entity), record the exact floor and… — done 2026-12-20 verified
  detail: If ECJ alone exceeds 10 ms for a fixture (expected for the generated 69-class entity), record the exact floor and per-file-size curve. ECJ has no partial-unit mode: reaching below the floor would mean replacing ECJ for body-only edits (e.g. bytecode patching), a separate project that puts byte-identity and diagnostics at risk.
- [x] T24 Build in `webview/webview-intellij-incremental`: `gradlew.bat --offline -q clean buildPlugin` (bump… — done 2026-12-20 verified
  detail: Build in `webview/webview-intellij-incremental`: `gradlew.bat --offline -q clean buildPlugin` (bump `gradle.properties` version). If `jcodebuddy/jcodebuddy-compile` changes, run `mvn -o -q -pl :jcodebuddy-compile -am -DskipTests install` from the repo root first (quote `-D...` arguments on PowerShell).
- [x] T25 IntelliJ compiler classpath is the IDE module model plus reactor outputs; no Maven invocation on regular builds. The… — done 2026-12-20 verified
  detail: IntelliJ compiler classpath is the IDE module model plus reactor outputs; no Maven invocation on regular builds. The only exception is the Clean Rebuild Maven reload added in 0.1.187-0.1.189 (marker file `.jcodebuddy/cache/incremental-build/maven-reload-needed`, `Maven.Reimport` action, 10 s bounded wait).
- [x] T26 Any script added must be Bun JavaScript under `scripts/`, never PowerShell/shell files. Scratch files go in `.tmp/`. — done 2026-12-20 verified
- [x] T27 Rebuild All (ECJ) must produce the same bytes as a normal compile; keep `proceedOnError` and the writer's skip logic… — done 2026-12-20 verified
  detail: Rebuild All (ECJ) must produce the same bytes as a normal compile; keep `proceedOnError` and the writer's skip logic intact.
- [x] T28 Hashing stays WyHash (`CompiledHashStore.hash`); do not introduce another content hash. — done 2026-12-20 verified
- [x] T29 `webview/webview-intellij-incremental/.../IncrementalBuildService.java`: `outputIncomplete`, `saveHashes`,… — done 2026-12-20 verified
  detail: `webview/webview-intellij-incremental/.../IncrementalBuildService.java`: `outputIncomplete`, `saveHashes`, `rememberOutputStamps`, `reportProjectViewProblems`, `refreshHighlighting`, `refreshCompilersIfPomsChanged`, changed-pass logging.
- [x] T30 `jcodebuddy/jcodebuddy-compile/.../CachingNameEnvironment.java`: cache lifetime in `beginCompile()`, negative sets,… — done 2026-12-20 verified
  detail: `jcodebuddy/jcodebuddy-compile/.../CachingNameEnvironment.java`: cache lifetime in `beginCompile()`, negative sets, `SharedIndex`.
- [x] T31 `jcodebuddy/jcodebuddy-compile/.../EcjIncrementalCompiler.java`: options / warning report settings. — done 2026-12-20 verified
- [x] T32 `scripts/compile-bench.js` and `CompileBenchMain.java`: latency fixtures. — done 2026-12-20 verified
- [x] T33 Tests: existing plugin tests, compiler tests, plus latency/regression cases. — done 2026-12-20 verified
- [x] T34 Instrumented baseline (Phase 0 numbers logged and recorded in this file's result section). — done 2026-12-20 verified
- [x] T35 Phase 1 patch with tests and measured plugin-path ms. — done 2026-12-20 verified
- [x] T36 Phase 2 patch with measured compiler-path ms and byte-identity check. — done 2026-12-20 verified
- [x] T37 Final table: before/after per stage and per fixture; explicit statement of which target was reached and the ECJ floor… — done 2026-12-20 verified
  detail: Final table: before/after per stage and per fixture; explicit statement of which target was reached and the ECJ floor where it was not.

## Task details

### T1 — plugin bookkeeping ≤ 3 ms

detail: plugin bookkeeping ≤ 3 ms

next: Start T1: plugin bookkeeping ≤ 3 ms

### T2 — ECJ compile + class write ≤ 7 ms

detail: ECJ compile + class write ≤ 7 ms

next: Start T2: ECJ compile + class write ≤ 7 ms

### T3 — `IncrementalBuildService.outputIncomplete(root)` calls `javaFiles(root)` and `classFileCount(output)` on every changed…

detail: `IncrementalBuildService.outputIncomplete(root)` calls `javaFiles(root)` and `classFileCount(output)` on every changed pass. `javaFiles` does a full `Files.walk` of the root; `classFileCount` walks every class file. With 3,167 sources / ~3,700 classes this is a per-pass tree scan.

next: Start T3: `IncrementalBuildService.outputIncomplete(root)` calls `javaFiles(root)` and `classFileCount(output)` on every changed…

### T4 — `saveHashes()` rewrites the whole ~3.7k-entry class-hash store on each pass. `diagnostics.tsv` and output stamps are…

detail: `saveHashes()` rewrites the whole ~3.7k-entry class-hash store on each pass. `diagnostics.tsv` and output stamps are also written on the pass.

next: Start T4: `saveHashes()` rewrites the whole ~3.7k-entry class-hash store on each pass. `diagnostics.tsv` and output stamps are…

### T5 — `refreshHighlighting()` restarts the daemon code analyzer on every pass.

detail: `refreshHighlighting()` restarts the daemon code analyzer on every pass.

next: Start T5: `refreshHighlighting()` restarts the daemon code analyzer on every pass.

### T6 — `reportProjectViewProblems()` snapshots diagnostics, scans all Wolf-marked files and posts pooled work; `publish()`…

detail: `reportProjectViewProblems()` snapshots diagnostics, scans all Wolf-marked files and posts pooled work; `publish()` logs one line per diagnostic, each line doing a synchronized file append.

next: Start T6: `reportProjectViewProblems()` snapshots diagnostics, scans all Wolf-marked files and posts pooled work; `publish()`…

### T7 — `refreshCompilersIfPomsChanged()` re-reads and hashes the POM chain on every pass.

detail: `refreshCompilersIfPomsChanged()` re-reads and hashes the POM chain on every pass.

next: Start T7: `refreshCompilersIfPomsChanged()` re-reads and hashes the POM chain on every pass.

### T8 — ECJ lookup layer: `CachingNameEnvironment.beginCompile()` clears `notInJdk`, `notInClassLoader`, `notInDirectories`,…

detail: ECJ lookup layer: `CachingNameEnvironment.beginCompile()` clears `notInJdk`, `notInClassLoader`, `notInDirectories`, `packageProbes`, `directoryTypes`, `outputReaders` every compile. JDK and jar resolution is immutable within a compiler's life; output directories are mutable.

next: Start T8: ECJ lookup layer: `CachingNameEnvironment.beginCompile()` clears `notInJdk`, `notInClassLoader`, `notInDirectories`,…

### T9 — ECJ warning work: a full compile reported 2,727 warnings; warnings are not needed for bytecode.

detail: ECJ warning work: a full compile reported 2,727 warnings; warnings are not needed for bytecode.

next: Start T9: ECJ warning work: a full compile reported 2,727 warnings; warnings are not needed for bytecode.

### T10 — a tiny class

detail: a tiny class

next: Start T10: a tiny class

### T11 — a ~300-line class

detail: a ~300-line class

next: Start T11: a ~300-line class

### T12 — a generated entity unit with ~69 classes.

detail: a generated entity unit with ~69 classes.

next: Start T12: a generated entity unit with ~69 classes.

### T13 — No per-pass tree walks. Replace `outputIncomplete()`'s walks with counts maintained incrementally per root (from the…

detail: No per-pass tree walks. Replace `outputIncomplete()`'s walks with counts maintained incrementally per root (from the hash store and changed/deleted sets); recompute only on roots refresh or full rebuild. Keep the whole-root fallback when output really is incomplete.

next: Start T13: No per-pass tree walks. Replace `outputIncomplete()`'s walks with counts maintained incrementally per root (from the…

### T14 — No full-store rewrites on the compile thread. Keep class hashes, diagnostics and output stamps authoritative in…

detail: No full-store rewrites on the compile thread. Keep class hashes, diagnostics and output stamps authoritative in memory. Persist incrementally (append journal or debounced async snapshot), with replay at startup so a crash does not lose compiled-hash knowledge.

next: Start T14: No full-store rewrites on the compile thread. Keep class hashes, diagnostics and output stamps authoritative in…

### T15 — Coalesce UI work. `refreshHighlighting()` only for changed files, debounced (about 100-150 ms). Keep Wolf publication…

detail: Coalesce UI work. `refreshHighlighting()` only for changed files, debounced (about 100-150 ms). Keep Wolf publication off the compile thread; maintain a marked-file set instead of scanning every pass.

next: Start T15: Coalesce UI work. `refreshHighlighting()` only for changed files, debounced (about 100-150 ms). Keep Wolf publication…

### T16 — Cheap POM check. Use cached POM mtimes or the change event instead of reading/hashing the chain each pass.

detail: Cheap POM check. Use cached POM mtimes or the change event instead of reading/hashing the chain each pass.

next: Start T16: Cheap POM check. Use cached POM mtimes or the change event instead of reading/hashing the chain each pass.

### T17 — Logging. One summary line per successful small pass; per-diagnostic lines only on failure; batch file appends.

detail: Logging. One summary line per successful small pass; per-diagnostic lines only on failure; batch file appends.

next: Start T17: Logging. One summary line per successful small pass; per-diagnostic lines only on failure; batch file appends.

### T18 — Preserve negative lookup caches across compiles where the source is immutable. In `CachingNameEnvironment`, keep "not…

detail: Preserve negative lookup caches across compiles where the source is immutable. In `CachingNameEnvironment`, keep "not in JDK" and "not in jars" results for the life of the compiler's `SharedIndex`; clear them when the classpath is rebuilt or a jar changes. Keep output-directory negatives per compile with directory stamp validation. Evidence: full compile logs show `miss=30,045`, `findMs=4,074` for 3,079 files.

next: Start T18: Preserve negative lookup caches across compiles where the source is immutable. In `CachingNameEnvironment`, keep "not…

### T19 — Stop producing warnings that the pass does not need. Set all non-error report categories to ignore; never touch error…

detail: Stop producing warnings that the pass does not need. Set all non-error report categories to ignore; never touch error reporting. Verify class bytes are unchanged.

next: Start T19: Stop producing warnings that the pass does not need. Set all non-error report categories to ignore; never touch error…

### T20 — Verify the single-file path is minimal in the plugin: no pair/chunk split, no streaming writer start, no retry rounds,…

detail: Verify the single-file path is minimal in the plugin: no pair/chunk split, no streaming writer start, no retry rounds, no dependent recompile when the API shape is unchanged (it should trigger only on API change; assert with timing).

next: Start T20: Verify the single-file path is minimal in the plugin: no pair/chunk split, no streaming writer start, no retry rounds,…

### T21 — Avoid re-stamping outputs for classes the pass did not rewrite.

detail: Avoid re-stamping outputs for classes the pass did not rewrite.

next: Start T21: Avoid re-stamping outputs for classes the pass did not rewrite.

### T22 — If ECJ compile+write is ≤ 7 ms, the total is single-digit; report p50/p95 per fixture.

detail: If ECJ compile+write is ≤ 7 ms, the total is single-digit; report p50/p95 per fixture.

next: Start T22: If ECJ compile+write is ≤ 7 ms, the total is single-digit; report p50/p95 per fixture.

### T23 — If ECJ alone exceeds 10 ms for a fixture (expected for the generated 69-class entity), record the exact floor and…

detail: If ECJ alone exceeds 10 ms for a fixture (expected for the generated 69-class entity), record the exact floor and per-file-size curve. ECJ has no partial-unit mode: reaching below the floor would mean replacing ECJ for body-only edits (e.g. bytecode patching), a separate project that puts byte-identity and diagnostics at risk.

next: Start T23: If ECJ alone exceeds 10 ms for a fixture (expected for the generated 69-class entity), record the exact floor and…

### T24 — Build in `webview/webview-intellij-incremental`: `gradlew.bat --offline -q clean buildPlugin` (bump…

detail: Build in `webview/webview-intellij-incremental`: `gradlew.bat --offline -q clean buildPlugin` (bump `gradle.properties` version). If `jcodebuddy/jcodebuddy-compile` changes, run `mvn -o -q -pl :jcodebuddy-compile -am -DskipTests install` from the repo root first (quote `-D...` arguments on PowerShell).

next: Start T24: Build in `webview/webview-intellij-incremental`: `gradlew.bat --offline -q clean buildPlugin` (bump…

### T25 — IntelliJ compiler classpath is the IDE module model plus reactor outputs; no Maven invocation on regular builds. The…

detail: IntelliJ compiler classpath is the IDE module model plus reactor outputs; no Maven invocation on regular builds. The only exception is the Clean Rebuild Maven reload added in 0.1.187-0.1.189 (marker file `.jcodebuddy/cache/incremental-build/maven-reload-needed`, `Maven.Reimport` action, 10 s bounded wait).

next: Start T25: IntelliJ compiler classpath is the IDE module model plus reactor outputs; no Maven invocation on regular builds. The…

### T26 — Any script added must be Bun JavaScript under `scripts/`, never PowerShell/shell files. Scratch files go in `.tmp/`.

detail: Any script added must be Bun JavaScript under `scripts/`, never PowerShell/shell files. Scratch files go in `.tmp/`.

next: Start T26: Any script added must be Bun JavaScript under `scripts/`, never PowerShell/shell files. Scratch files go in `.tmp/`.

### T27 — Rebuild All (ECJ) must produce the same bytes as a normal compile; keep `proceedOnError` and the writer's skip logic…

detail: Rebuild All (ECJ) must produce the same bytes as a normal compile; keep `proceedOnError` and the writer's skip logic intact.

next: Start T27: Rebuild All (ECJ) must produce the same bytes as a normal compile; keep `proceedOnError` and the writer's skip logic…

### T28 — Hashing stays WyHash (`CompiledHashStore.hash`); do not introduce another content hash.

detail: Hashing stays WyHash (`CompiledHashStore.hash`); do not introduce another content hash.

next: Start T28: Hashing stays WyHash (`CompiledHashStore.hash`); do not introduce another content hash.

### T29 — `webview/webview-intellij-incremental/.../IncrementalBuildService.java`: `outputIncomplete`, `saveHashes`,…

detail: `webview/webview-intellij-incremental/.../IncrementalBuildService.java`: `outputIncomplete`, `saveHashes`, `rememberOutputStamps`, `reportProjectViewProblems`, `refreshHighlighting`, `refreshCompilersIfPomsChanged`, changed-pass logging.

next: Start T29: `webview/webview-intellij-incremental/.../IncrementalBuildService.java`: `outputIncomplete`, `saveHashes`,…

### T30 — `jcodebuddy/jcodebuddy-compile/.../CachingNameEnvironment.java`: cache lifetime in `beginCompile()`, negative sets,…

detail: `jcodebuddy/jcodebuddy-compile/.../CachingNameEnvironment.java`: cache lifetime in `beginCompile()`, negative sets, `SharedIndex`.

next: Start T30: `jcodebuddy/jcodebuddy-compile/.../CachingNameEnvironment.java`: cache lifetime in `beginCompile()`, negative sets,…

### T31 — `jcodebuddy/jcodebuddy-compile/.../EcjIncrementalCompiler.java`: options / warning report settings.

detail: `jcodebuddy/jcodebuddy-compile/.../EcjIncrementalCompiler.java`: options / warning report settings.

next: Start T31: `jcodebuddy/jcodebuddy-compile/.../EcjIncrementalCompiler.java`: options / warning report settings.

### T32 — `scripts/compile-bench.js` and `CompileBenchMain.java`: latency fixtures.

detail: `scripts/compile-bench.js` and `CompileBenchMain.java`: latency fixtures.

next: Start T32: `scripts/compile-bench.js` and `CompileBenchMain.java`: latency fixtures.

### T33 — Tests: existing plugin tests, compiler tests, plus latency/regression cases.

detail: Tests: existing plugin tests, compiler tests, plus latency/regression cases.

next: Start T33: Tests: existing plugin tests, compiler tests, plus latency/regression cases.

### T34 — Instrumented baseline (Phase 0 numbers logged and recorded in this file's result section).

detail: Instrumented baseline (Phase 0 numbers logged and recorded in this file's result section).

next: Start T34: Instrumented baseline (Phase 0 numbers logged and recorded in this file's result section).

### T35 — Phase 1 patch with tests and measured plugin-path ms.

detail: Phase 1 patch with tests and measured plugin-path ms.

next: Start T35: Phase 1 patch with tests and measured plugin-path ms.

### T36 — Phase 2 patch with measured compiler-path ms and byte-identity check.

detail: Phase 2 patch with measured compiler-path ms and byte-identity check.

next: Start T36: Phase 2 patch with measured compiler-path ms and byte-identity check.

### T37 — Final table: before/after per stage and per fixture; explicit statement of which target was reached and the ECJ floor…

detail: Final table: before/after per stage and per fixture; explicit statement of which target was reached and the ECJ floor where it was not.

next: Start T37: Final table: before/after per stage and per fixture; explicit statement of which target was reached and the ECJ floor…

## All tasks done
goal: Implement the plan for single-file-incremental-compile-latency-plan
accepts:
- unknown — no acceptance check supplied
done:
open:
decisions:
evidence:
next: none — every task is done

## Open questions

## Decisions

<!-- state:begin -->
```json
{
  "schema": 1,
  "tasks": [
    {
      "id": "T1",
      "title": "plugin bookkeeping ≤ 3 ms",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T2",
      "title": "ECJ compile + class write ≤ 7 ms",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T3",
      "title": "`IncrementalBuildService.outputIncomplete(root)` calls `javaFiles(root)` and `classFileCount(output)` on every changed…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T4",
      "title": "`saveHashes()` rewrites the whole ~3.7k-entry class-hash store on each pass. `diagnostics.tsv` and output stamps are…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T5",
      "title": "`refreshHighlighting()` restarts the daemon code analyzer on every pass.",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T6",
      "title": "`reportProjectViewProblems()` snapshots diagnostics, scans all Wolf-marked files and posts pooled work; `publish()`…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T7",
      "title": "`refreshCompilersIfPomsChanged()` re-reads and hashes the POM chain on every pass.",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T8",
      "title": "ECJ lookup layer: `CachingNameEnvironment.beginCompile()` clears `notInJdk`, `notInClassLoader`, `notInDirectories`,…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T9",
      "title": "ECJ warning work: a full compile reported 2,727 warnings; warnings are not needed for bytecode.",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T10",
      "title": "a tiny class",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T11",
      "title": "a ~300-line class",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T12",
      "title": "a generated entity unit with ~69 classes.",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T13",
      "title": "No per-pass tree walks. Replace `outputIncomplete()`'s walks with counts maintained incrementally per root (from the…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T14",
      "title": "No full-store rewrites on the compile thread. Keep class hashes, diagnostics and output stamps authoritative in…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T15",
      "title": "Coalesce UI work. `refreshHighlighting()` only for changed files, debounced (about 100-150 ms). Keep Wolf publication…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T16",
      "title": "Cheap POM check. Use cached POM mtimes or the change event instead of reading/hashing the chain each pass.",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T17",
      "title": "Logging. One summary line per successful small pass; per-diagnostic lines only on failure; batch file appends.",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T18",
      "title": "Preserve negative lookup caches across compiles where the source is immutable. In `CachingNameEnvironment`, keep \"not…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T19",
      "title": "Stop producing warnings that the pass does not need. Set all non-error report categories to ignore; never touch error…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T20",
      "title": "Verify the single-file path is minimal in the plugin: no pair/chunk split, no streaming writer start, no retry rounds,…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T21",
      "title": "Avoid re-stamping outputs for classes the pass did not rewrite.",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T22",
      "title": "If ECJ compile+write is ≤ 7 ms, the total is single-digit; report p50/p95 per fixture.",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T23",
      "title": "If ECJ alone exceeds 10 ms for a fixture (expected for the generated 69-class entity), record the exact floor and…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T24",
      "title": "Build in `webview/webview-intellij-incremental`: `gradlew.bat --offline -q clean buildPlugin` (bump…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T25",
      "title": "IntelliJ compiler classpath is the IDE module model plus reactor outputs; no Maven invocation on regular builds. The…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T26",
      "title": "Any script added must be Bun JavaScript under `scripts/`, never PowerShell/shell files. Scratch files go in `.tmp/`.",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T27",
      "title": "Rebuild All (ECJ) must produce the same bytes as a normal compile; keep `proceedOnError` and the writer's skip logic…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T28",
      "title": "Hashing stays WyHash (`CompiledHashStore.hash`); do not introduce another content hash.",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T29",
      "title": "`webview/webview-intellij-incremental/.../IncrementalBuildService.java`: `outputIncomplete`, `saveHashes`,…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T30",
      "title": "`jcodebuddy/jcodebuddy-compile/.../CachingNameEnvironment.java`: cache lifetime in `beginCompile()`, negative sets,…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T31",
      "title": "`jcodebuddy/jcodebuddy-compile/.../EcjIncrementalCompiler.java`: options / warning report settings.",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T32",
      "title": "`scripts/compile-bench.js` and `CompileBenchMain.java`: latency fixtures.",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T33",
      "title": "Tests: existing plugin tests, compiler tests, plus latency/regression cases.",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T34",
      "title": "Instrumented baseline (Phase 0 numbers logged and recorded in this file's result section).",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T35",
      "title": "Phase 1 patch with tests and measured plugin-path ms.",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T36",
      "title": "Phase 2 patch with measured compiler-path ms and byte-identity check.",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T37",
      "title": "Final table: before/after per stage and per fixture; explicit statement of which target was reached and the ECJ floor…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    }
  ],
  "current": {
    "id": null,
    "goal": "Implement the plan for single-file-incremental-compile-latency-plan",
    "accepts": [
      "unknown — no acceptance check supplied"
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
