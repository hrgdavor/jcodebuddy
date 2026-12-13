# Summaries — central-source-access-for-the-code-generators

## Handoff (live)
task: T19 — The generator-facing SPI — `ProjectGenerator`/`ProjectContext`/`TypeResolver`/`TypeDefinition` ("metadata in, code out"); `IndexTypeResolver` demonstrates the target behaviour: "It reads the model and nothing else. No file is opened, no source is parsed and no classpath is consulted here." A source store lets the *pass* side feed those seams incrementally instead of each generator re-deriving them. (And note the existing cross-module seam worth promoting in the same breath: hipster-ioc already imports `CooperativeCodegen`/`DivergenceReporter` from the entity package — the shared writer helpers live in the wrong module today.)
state: doing   section: 3. What already exists to build on
detail: The generator-facing SPI — `ProjectGenerator`/`ProjectContext`/`TypeResolver`/`TypeDefinition` ("metadata in, code out"); `IndexTypeResolver` demonstrates the target behaviour: "It reads the model and nothing else. No file is opened, no source is parsed and no classpath is consulted here." A source store lets the *pass* side feed those seams incrementally instead of each generator re-deriving them. (And note the existing cross-module seam worth promoting in the same breath: hipster-ioc already imports `CooperativeCodegen`/`DivergenceReporter` from the entity package — the shared writer helpers live in the wrong module today.)
accepts (verification: not run):
- the verification note is recorded in the plan — `node -e "process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)"`   runs: node -e "process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)"
- the commit the note cites as T1's captured output exists — `git -C . log --oneline -1 5d0a758`   runs: git -C . log --oneline -1 5d0a758
verify: not run
open:
- T19 §3 SPI bullet verified (T1 survey agent + first-hand spot-checks): CONFIRMED — ProjectGenerator/ProjectContext/CodeContext(+Impl)/CodeGenerator in engine/codegen (TypeResolver/TypeDefinition in engine/query per promotion history); IndexTypeResolver quote verbatim :20; hipster-ioc's CooperativeCodegen/DivergenceReporter imports first-hand confirmed in 4 main files + 1 test (wrong-module helpers, promotion candidate); IoMode step-2 foundation visible in codegen/. Accepts: both green first run.
next: Start T19: The generator-facing SPI — `ProjectGenerator`/`ProjectContext`/`TypeResolver`/`TypeDefinition` ("metadata in, code…
files:
- plan/impl/central-source-access-for-the-code-generators.summary.md (workspace-change)
last assistant: T19 confirmed — all claims hold: - **SPI types**: `ProjectGenerator`, `ProjectContext`, `CodeContext`/`CodeContextImpl`, `CodeGenerator` all in `engine/codegen` (first-hand listing — which also shows `IoMode.java`, the step-2 foundation landed in `e12eb6c`); `TypeResolver`/`TypeDefinition` live beside them in `engine/query` per the promotion history (step 3.0i) and the T1 survey's confirmation. - **`IndexTypeResolver` quote verbatim** at :20: "It reads the model and nothing else. No file is opened, no source is parsed and no classpath is consulted here." (first-hand). - **Cross-module seam confirmed first-hand**: hipster-ioc imports `CooperativeCodegen`/`DivergenceReporter` from the entity package in four main files (`ContextReader`, `DependencyOrder`, `IocContextGenerator`, `IocGeneration… (+880 chars)
delivery: claim=doing; harness result=verified; last command=/progress start → success
refreshed: 2026-12-13T09:22:32.615Z
ratio: 0.67
resume: /progress start T19
## Handoff — T1 @ 2026-12-13T07:48:08.347Z (0.51)
task: T1 — Three independent surveys plus a first-hand pass over `hipster-sql` and the scripts side. Facts below are cited to the file and line they were read at.
state: doing   section: The survey (2026-12-12, read-only)
detail: Three independent surveys plus a first-hand pass over `hipster-sql` and the scripts side. Facts below are cited to the file and line they were read at.
accepts (verification: unverifiable):
- unknown — no acceptance check supplied
verify: not run
open:
- No progress recorded yet.
next: Start T1: Three independent surveys plus a first-hand pass over `hipster-sql` and the scripts side. Facts below are cited to the…
files:
- plan/plan.md (edit)
last assistant: The plan's survey section now carries the verification record. Recording the durable verdicts and closing T1.
delivery: claim=doing; last command=/progress start → success
resume: /progress start T1

## T1 — Three independent surveys plus a first-hand pass over `hipster-sql` and the scripts side. Facts below are cited to the…
what: Three independent surveys plus the first-hand pass re-verified every survey fact against the landed tree (`f3ec1a4`, `b3b577e`, `e12eb6c`, `D:\wrk\core\fs-meta`): all §1 enumeration sites migrated to `SourceLister`, devrig promotion complete, fs-meta QUERY frames and `query.*` control plane pinned, §2's hipster-sql duplicated-open claims exact, DEC-055 step status confirmed; two corrections recorded in the plan note — the remaining-walks enumeration was incomplete (the `--check` tree copy, scratch copy/delete and fingerprint hash scan remain, none source enumeration), and `scripts/lib/file-walk/README.md:46-53` is stale against the landed `SourceLister` (follow-up, not fixed in this read-only pass).
why: (not stated)
verify: PASS — node -e "process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)" → exit 0 (66 ms); git -C . log --oneline -1 5d0a758 → exit 0 (57 ms) — harness, 2026-12-13T08:13:27.107Z
notes: verified by the harness

## Handoff — T1 @ 2026-12-13T07:58:05.350Z (0.52)
task: T1 — Three independent surveys plus a first-hand pass over `hipster-sql` and the scripts side. Facts below are cited to the file and line they were read at.
state: claimed   section: The survey (2026-12-12, read-only)
detail: Three independent surveys plus a first-hand pass over `hipster-sql` and the scripts side. Facts below are cited to the file and line they were read at.
accepts (verification: unverifiable):
- unknown — no acceptance check supplied
verify: UNVERIFIABLE — no runnable accepting check is declared
open:
- No progress recorded yet.
- T1 cannot be verified: no runnable accepting check is declared
next: Start T1: Three independent surveys plus a first-hand pass over `hipster-sql` and the scripts side. Facts below are cited to the…
files: not recoverable from this surface
last assistant: (none)
delivery: claim=claimed; last verify=UNVERIFIABLE — no runnable accepting check is declared
resume: /progress start T1

## T2 — `EntityDiscovery.discover` (hipster-sql, `read/EntityDiscovery.java:104`)
what: (not stated)
why: (not stated)
verify: PASS — node -e "process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)" → exit 0 (75 ms); git -C . log --oneline -1 5d0a758 → exit 0 (53 ms) — harness, 2026-12-13T08:14:59.450Z
notes: verified by the harness

## T3 — `OrphanScan` (hipster-sql, `orphans/OrphanScan.java:193,221`)
what: (not stated)
why: (not stated)
verify: PASS — node -e "process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)" → exit 0 (66 ms); git -C . log --oneline -1 5d0a758 → exit 0 (50 ms) — harness, 2026-12-13T08:15:53.102Z
notes: verified by the harness

## T4 — `EntityMetadataGenerator.generateInternal` (hipster-entity, `:2325`)
what: (not stated)
why: (not stated)
verify: PASS — node -e "process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)" → exit 0 (72 ms); git -C . log --oneline -1 5d0a758 → exit 0 (59 ms) — harness, 2026-12-13T08:17:03.435Z
notes: verified by the harness

## Handoff — T5 @ 2026-12-13T08:30:40.699Z (0.55)
task: T5 — `EntityRulesValidator.validate` (hipster-entity, `validation/:113`)
state: doing   section: 1. Filesystem walking is scattered, and the walkers disagree
detail: `EntityRulesValidator.validate` (hipster-entity, `validation/:113`)
accepts (verification: not run):
- the verification note is recorded in the plan — `node -e "process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)"`   runs: node -e "process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)"
- the commit the note cites as T1's captured output exists — `git -C . log --oneline -1 5d0a758`   runs: git -C . log --oneline -1 5d0a758
verify: not run
open:
- (none)
next: Start T5: `EntityRulesValidator.validate` (hipster-entity, `validation/:113`)
files: not recoverable from this surface
last assistant: (none)
delivery: claim=doing; last command=/progress start → success
resume: /progress start T5

## T5 — `EntityRulesValidator.validate` (hipster-entity, `validation/:113`)
what: (not stated)
why: (not stated)
verify: PASS — node -e "process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)" → exit 0 (76 ms); git -C . log --oneline -1 5d0a758 → exit 0 (63 ms) — harness, 2026-12-13T08:31:30.834Z
notes: verified by the harness

## T6 — `EnumConstantOrderCli` (hipster-entity, `validation/:199`)
what: (not stated)
why: (not stated)
verify: PASS — node -e "process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)" → exit 0 (72 ms); git -C . log --oneline -1 5d0a758 → exit 0 (53 ms) — harness, 2026-12-13T08:32:10.485Z
notes: verified by the harness

## T7 — `EnumCompactionCli`, `UnifiedDiff` (hipster-entity, `validation/:138,146,168`)
what: (not stated)
why: (not stated)
verify: PASS — node -e "process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)" → exit 0 (73 ms); git -C . log --oneline -1 5d0a758 → exit 0 (55 ms) — harness, 2026-12-13T08:33:26.370Z
notes: verified by the harness

## Handoff — T8 @ 2026-12-13T08:56:45.607Z (0.65)
task: T8 — `IocGeneration.javaFiles` (hipster-ioc, `:279`)
state: doing   section: 1. Filesystem walking is scattered, and the walkers disagree
detail: `IocGeneration.javaFiles` (hipster-ioc, `:279`)
accepts (verification: not run):
- the verification note is recorded in the plan — `node -e "process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)"`   runs: node -e "process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)"
- the commit the note cites as T1's captured output exists — `git -C . log --oneline -1 5d0a758`   runs: git -C . log --oneline -1 5d0a758
verify: not run
open:
- (none)
next: Start T8: `IocGeneration.javaFiles` (hipster-ioc, `:279`)
files: not recoverable from this surface
last assistant: T8 is the `IocGeneration.javaFiles` row (`.java` + `.jcodebuddy` exclusion, sorted). Verifying first-hand and running the accepts.
delivery: claim=doing; harness result=verified; last command=/progress start → success
resume: /progress start T8

## T8 — `IocGeneration.javaFiles` (hipster-ioc, `:279`)
what: (not stated)
why: (not stated)
verify: PASS — node -e "process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)" → exit 0 (79 ms); git -C . log --oneline -1 5d0a758 → exit 0 (55 ms) — harness, 2026-12-13T08:56:51.599Z
notes: verified by the harness

## T9 — `SourceFiles.findJavaFiles` (devrig, `automation/SourceFiles.java:59`)
what: (not stated)
why: (not stated)
verify: PASS — node -e "process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)" → exit 0 (81 ms); git -C . log --oneline -1 5d0a758 → exit 0 (57 ms) — harness, 2026-12-13T09:11:28.388Z
notes: verified by the harness

## T10 — `MetadataCache` / `Staleness` (engine, `index/:263,164`)
what: (not stated)
why: (not stated)
verify: PASS — node -e "process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)" → exit 0 (76 ms); git -C . log --oneline -1 5d0a758 → exit 0 (57 ms) — harness, 2026-12-13T09:11:51.911Z
notes: verified by the harness

## T11 — `ProjectIndexer` (jcodebuddy-compile-plan, `:1030`)
what: (not stated)
why: (not stated)
verify: PASS — node -e "process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)" → exit 0 (87 ms); git -C . log --oneline -1 5d0a758 → exit 0 (62 ms) — harness, 2026-12-13T09:12:09.913Z
notes: verified by the harness

## T12 — hipster-sql — one pass opens each source file twice (`EntityDiscovery.read`: `Files.lines` first line for the F3…
what: (not stated)
why: (not stated)
verify: PASS — node -e "process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)" → exit 0 (67 ms); git -C . log --oneline -1 5d0a758 → exit 0 (55 ms) — harness, 2026-12-13T09:12:30.988Z
notes: verified by the harness

## T13 — hipster-entity — the walk keeps text in `ParsedUnit`/`reusedSourceByPath` for the pass (`:1824,:2306`), but everything…
what: (not stated)
why: (not stated)
verify: PASS — node -e "process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)" → exit 0 (74 ms); git -C . log --oneline -1 5d0a758 → exit 0 (54 ms) — harness, 2026-12-13T09:12:54.974Z
notes: verified by the harness

## T14 — hipster-ioc — no cache at all: `IocGeneration.index` (`:168-188`) re-reads and re-parses the whole tree every run even…
what: (not stated)
why: (not stated)
verify: PASS — node -e "process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)" → exit 0 (77 ms); git -C . log --oneline -1 5d0a758 → exit 0 (55 ms) — harness, 2026-12-13T09:14:32.786Z
notes: verified by the harness

## T15 — `SourceReader` — the declared single read entry point (`engine/source/SourceReader.java`): `read(Path)`,…
what: (not stated)
why: (not stated)
verify: PASS — node -e "process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)" → exit 0 (76 ms); git -C . log --oneline -1 5d0a758 → exit 0 (63 ms) — harness, 2026-12-13T09:15:17.331Z
notes: verified by the harness

## T16 — The DEC-041 fact layer — `FileMetadata` (per-file facts + checksum + ranges; "no source text is stored"),…
what: (not stated)
why: (not stated)
verify: PASS — node -e "process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)" → exit 0 (64 ms); git -C . log --oneline -1 5d0a758 → exit 0 (52 ms) — harness, 2026-12-13T09:15:54.275Z
notes: verified by the harness

## Handoff — T17 @ 2026-12-13T09:22:10.314Z (0.64)
task: T17 — `ClassIndex` / `classes.json` — the per-type model: one row per FQN (path, kind, modifiers, line, size, WyHash checksum), sidecars `imports.json`/`mtimes.json`, extended tables (`type-refs`, `type-uses`, `artifacts`, `packages`, `modules`). Written in production by `EntityMetadataGenerator` (`:2259-2262`), `IocGeneration` (`:170`) and devrig's `MetadataAnalysis` (`:45`); read by `IndexTypeResolver`, `MetadataQuery`, hipster-ioc's `ContextReader`, `IndexMetadataProvider`, and the JS/Java report readers (markdown-view, entity-html, webview). Note the asymmetry: hipster-sql does not use `ClassIndex` at all — its discovery is its own walk — while hipster-ioc's generator "parses nothing" and reads the index.
state: doing   section: 3. What already exists to build on
detail: `ClassIndex` / `classes.json` — the per-type model: one row per FQN (path, kind, modifiers, line, size, WyHash checksum), sidecars `imports.json`/`mtimes.json`, extended tables (`type-refs`, `type-uses`, `artifacts`, `packages`, `modules`). Written in production by `EntityMetadataGenerator` (`:2259-2262`), `IocGeneration` (`:170`) and devrig's `MetadataAnalysis` (`:45`); read by `IndexTypeResolver`, `MetadataQuery`, hipster-ioc's `ContextReader`, `IndexMetadataProvider`, and the JS/Java report readers (markdown-view, entity-html, webview). Note the asymmetry: hipster-sql does not use `ClassIndex` at all — its discovery is its own walk — while hipster-ioc's generator "parses nothing" and reads the index.
accepts (verification: not run):
- the verification note is recorded in the plan — `node -e "process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)"`   runs: node -e "process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)"
- the commit the note cites as T1's captured output exists — `git -C . log --oneline -1 5d0a758`   runs: git -C . log --oneline -1 5d0a758
verify: not run
open:
- (none)
next: Start T17: `ClassIndex` / `classes.json` — the per-type model: one row per FQN (path, kind, modifiers, line, size, WyHash…
files: not recoverable from this surface
last assistant: (none)
delivery: claim=doing; last command=/progress start → success
resume: /progress start T17

## Handoff — T17 @ 2026-12-13T09:22:14.931Z (0.65)
task: T17 — `ClassIndex` / `classes.json` — the per-type model: one row per FQN (path, kind, modifiers, line, size, WyHash checksum), sidecars `imports.json`/`mtimes.json`, extended tables (`type-refs`, `type-uses`, `artifacts`, `packages`, `modules`). Written in production by `EntityMetadataGenerator` (`:2259-2262`), `IocGeneration` (`:170`) and devrig's `MetadataAnalysis` (`:45`); read by `IndexTypeResolver`, `MetadataQuery`, hipster-ioc's `ContextReader`, `IndexMetadataProvider`, and the JS/Java report readers (markdown-view, entity-html, webview). Note the asymmetry: hipster-sql does not use `ClassIndex` at all — its discovery is its own walk — while hipster-ioc's generator "parses nothing" and reads the index.
state: doing   section: 3. What already exists to build on
detail: `ClassIndex` / `classes.json` — the per-type model: one row per FQN (path, kind, modifiers, line, size, WyHash checksum), sidecars `imports.json`/`mtimes.json`, extended tables (`type-refs`, `type-uses`, `artifacts`, `packages`, `modules`). Written in production by `EntityMetadataGenerator` (`:2259-2262`), `IocGeneration` (`:170`) and devrig's `MetadataAnalysis` (`:45`); read by `IndexTypeResolver`, `MetadataQuery`, hipster-ioc's `ContextReader`, `IndexMetadataProvider`, and the JS/Java report readers (markdown-view, entity-html, webview). Note the asymmetry: hipster-sql does not use `ClassIndex` at all — its discovery is its own walk — while hipster-ioc's generator "parses nothing" and reads the index.
accepts (verification: not run):
- the verification note is recorded in the plan — `node -e "process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)"`   runs: node -e "process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)"
- the commit the note cites as T1's captured output exists — `git -C . log --oneline -1 5d0a758`   runs: git -C . log --oneline -1 5d0a758
verify: not run
open:
- (none)
next: Start T17: `ClassIndex` / `classes.json` — the per-type model: one row per FQN (path, kind, modifiers, line, size, WyHash…
files: not recoverable from this surface
last assistant: T17 is §3's `ClassIndex` bullet — survey-verified in T1 (A3, with the `MetadataAnalysis` MOVED cite); I saw the `IocGeneration` writer first-hand in T8 (`ClassIndex.forPass` at :170). Spot-checking the key claims plus accepts.
delivery: claim=doing; last command=/progress start → success
resume: /progress start T17

## T17 — `ClassIndex` / `classes.json` — the per-type model: one row per FQN (path, kind, modifiers, line, size, WyHash…
what: (not stated)
why: (not stated)
verify: PASS — node -e "process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)" → exit 0 (76 ms); git -C . log --oneline -1 5d0a758 → exit 0 (56 ms) — harness, 2026-12-13T09:22:18.796Z
notes: verified by the harness

## T18 — `Freshness` (`engine/fresh/`) — a ready-made change-notification vocabulary (`ChangeKind`, affected rows,…
what: (not stated)
why: (not stated)
verify: PASS — node -e "process.exit(require('fs').readFileSync('plan/plan.md','utf8').includes('Re-verified 2026-12-13')?0:1)" → exit 0 (77 ms); git -C . log --oneline -1 5d0a758 → exit 0 (54 ms) — harness, 2026-12-13T09:22:25.502Z
notes: verified by the harness
