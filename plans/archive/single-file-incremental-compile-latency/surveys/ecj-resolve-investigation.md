# ECJ resolve-phase investigation — where the ~374 ms of a single-file compile goes

Survey date: 2026-12-20. Read-only investigation (no code edited, no builds/tests run).
Repo: `D:\wrk\java\jcodebuddy`. Cross-checked against the user's build log at
`D:\wrk\_DEV\nexios-server\.jcodebuddy\cache\incremental-build\build.log` (exists; 4 lines;
profile line 2, breakdown line 3 — both match the measured facts handed to this survey).

ECJ source evidence below cites `D:\wrk\java\jcodebuddy\.tmp\ecj-work\src-3.46.100\...` — the
unpacked ECJ 3.46.100 sources the patch pipeline uses (`jcodebuddy/ecj-patches/README.md:12`).
Note that tree carries patches 0001/0002 (added `parseOnly`/`parse`/`CustomBuild`); every
phase-timing and lookup site cited is upstream code, untouched by the patches.

Measured facts under investigation (nexios-server, ~3000 classes, plugin 0.1.196):
`passMs≈445-470; ecj≈424-444 (parse≈7-8, resolve≈367-374, analyse≈13-14, gen≈22-37, write≈0.75);
1 ECJ compile, written=19 class files; types=101062, jarHot≈0.3 MiB, jdk≈0.8 MiB;
lookup profile: source 232/0, bin 232/0, directories 232/0, jar 232/49, jdk 183/89, loader 94/0,
probes=0 (bin=0, dirs=0), readerHits=0, parse=0ms, nested=1ms, nestedRescued=0`.

---

## 1. What the "resolve" timing wraps

The plugin's `resolve=` number is ECJ's own `CompilerStats.resolveTime`, copied verbatim:
`EcjIncrementalCompiler.PhaseTimings.of(stats)` reads `stats.resolveTime`
(`EcjIncrementalCompiler.java:230-236`), taken from the `Compiler` that ran the pass
(`EcjIncrementalCompiler.java:642, 678`), and summed into the pass line by
`PassBreakdown.recordCompile` (`PassBreakdown.java:78-86, 119-123`; fed at
`IncrementalBuildService.java:2996-2997`).

In ECJ 3.46.100 (`Compiler.java`), `resolveTime` accumulates exactly two windows:

1. **Per unit, inside `internalBeginToCompile`** (`Compiler.java:810-814`):
   `lookupEnvironment.buildTypeBindings(parsedUnit, null)` — initial type-binding creation.
2. **Per unit, inside `process()`** (`Compiler.java:850-865`):
   `unit.scope.faultInTypes()` (`:854-855`) + `unit.scope.verifyMethods(...)` (`:858-859`)
   + `unit.resolve()` (`:862`) — the bulk: faulting in referenced types, inherited-method
   verification, and resolution of every expression in the file.

The other phases for reference: `parseTime` = `parser.parse` per unit (`:803-811`) +
`parser.getMethodBodies(unit)` (`:846-851`); `analyzeTime` = `unit.analyseCode()` (`:864-871`);
`generateTime` = `unit.generateCode()` + `finalizeProblems` (`:870-882`) **plus the
`requestor.acceptResult` call** — class acceptance/write time is booked into `gen`
(`:520-522`).

**NameEnvironment time IS included inside `resolveTime`** — `findType` is called
synchronously from within `buildTypeBindings`/`faultInTypes`/`verifyMethods`/`unit.resolve()`
(via `LookupEnvironment.askForType` → `nameEnvironment.findType`,
`LookupEnvironment.java:318, 386`, and the package-collision probe `:1232`).

**One exception: `completeTypeBindings()` is unmeasured.** After the per-unit loop,
`internalBeginToCompile` calls `this.lookupEnvironment.completeTypeBindings()`
(`Compiler.java:838`) with no timer around it. That step connects type hierarchies
(superinterfaces — a `findType` caller) and builds field/method bindings
(`LookupEnvironment.java:601-620, 622-626`). It lands in the gap between the phase sum and
`overallTime`: observed `ecj` wall 444.12 ms vs phase sum 8+374+13+37 = 432 ms → ≤ ~12 ms
unattributed (includes source read, `SourceUnit` setup, `completeTypeBindings`, `reset()`).
So for this pass `completeTypeBindings` is small; the 374 ms sits inside the two measured
windows above. Which `findType` calls fall in which window cannot be attributed from code —
it needs instrumentation (see §8, lever 2).

Also note: `Compiler.compile()` in ECJ 3.46.100 **never calls `INameEnvironment.cleanup()`** —
the only caller in the whole compiler is the batch CLI (`batch/Main.java:4739`; grep for
`cleanup` in `Compiler.java` finds only a comment). The comment at
`EcjIncrementalCompiler.java:674-675` ("Compiler.compile() calls nameEnvironment.cleanup()
in a finally block") is **wrong for this ECJ version**. Per-compile state is in practice
cleared by `nameEnvironment.beginCompile()` at the start of each compile
(`EcjIncrementalCompiler.java:657` → `CachingNameEnvironment.java:714-718`).

The batch (single-file edit) path drives `compiler.compile(units)` on a plain
`org.eclipse.jdt.internal.compiler.Compiler` (`EcjIncrementalCompiler.java:646-675`), single
threaded by default (`:109`, set at `:673`). The plugin never sets a unit listener (grep
`setUnitListener` in the plugin: no matches), so the `captureRows`/`PhaseCompiler` branch
(`:616-644`) is not taken on this path.

---

## 2. CachingNameEnvironment — complete method inventory

ECJ 3.46.100's `INameEnvironment` has exactly **four** methods
(`INameEnvironment.java:35-87`): `findType(char[][])` (`:50`), `findType(char[], char[][])`
(`:65`), `isPackage(char[][], char[])` (`:76`), `cleanup()` (`:85`).
**There is no `findMembers`** — member resolution is entirely ECJ-internal, performed against
the `ClassFileReader` our answers carry. There is no `directoryExists`/`isPackageRoot`/
`cleanupClasspath` either. `package-info` is handled inside ECJ
(`LookupEnvironment.java:427`), not by a dedicated environment method.

`CachingNameEnvironment` implements all four (`CachingNameEnvironment.java:600-608` findType
×2 → `findByKey`, `:610-632` isPackage, `:767-777` cleanup). `CountingNameEnvironment` wraps
it and is always installed (`EcjIncrementalCompiler.java:852-858`, used at `:450, 622, 646, 807`).

### 2.1 `findByKey` — the six-step lookup path (`CachingNameEnvironment.java:795-901`)

| Step          | Lines                                                                         | Cache / key                                                                            | Persistence                                                                                         | Negative cached?                                                |
| ------------- | ----------------------------------------------------------------------------- | -------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------- | --------------------------------------------------------------- |
| 0 source      | `:797-802`                                                                    | `sourceUnits` map (this batch's units)                                                 | per compile (`setSourceUnits` `:586-596`)                                                           | n/a                                                             |
| 1 bin         | `:808-813` → `lookupInBinDir` `:1075-1082` → `lookupInDirectory` `:1182-1236` | `outputReaders` parsed-reader cache, cap `MAX_READERS=8000` (`:144-145, 157`); staleness via `WriteRegistry` seq (`:1090-1101, 1140-1143`) | **persists across compiles**; cleared only by `setOutputDirectories` (`:576-579`) and `markWritten` replaces written entries (`:511-538`) | absence decided by written/listed sets or a disk stat — see §4 |
| 2 directories | `:818-832`                                                                    | per-directory listings `directoryTypes` (one `Files.walk` per dir per compile, `:1215-1231`); `notInDirectories` negative set (`:113`) | listings **per compile** (cleared `:715-716, 771-772`); `notInDirectories` **per compile** (`:716`) | `notInDirectories` yes, per compile |
| 3 jar         | `:835-850`                                                                    | `jarTypes` index HashMap (`:105`, built once in `index()` `:341-361`); `jarBytes` LRU byte cache, cap `MAX_JAR_CACHE_BYTES=32 MiB` (`:103-104, 204, 243-260`); `openArchives` open `ZipFile` per jar (`:111, 1022-1056`); `readers` parsed-reader cache, cap 8000 (`:129, 1238-1252`) | **all persist across compiles** (SharedIndex lifetime; `close()` `:780-791` releases archives) | n/a (index hit/miss is the answer) |
| 3b nested     | `:854-861` → `lookupNested` `:991-1014`                                       | `jarTypes` `$`-spelling probes; timed into `nestedNanos`                               | —                                                                                                   | timed (`nested=1ms` observed)                                   |
| 4 jdk         | `:866-882`                                                                    | `jdkTypeCache` byte cache (`:206`); `packageModules` from `ModuleLayer.boot()` (`:209, 370-383`); `loadFromModule` = `Module.getResourceAsStream` (jrt read, `:1262-1275`) | **persist across compiles** | `notInJdk` **persists** (cleared only on index rebuild, `:349`) |
| 5 loader      | `:888-898`                                                                    | **off by default** (`LOADER_FALLBACK=false`, `:87-89`); step counter still incremented | —                                                                                                   | `notInClassLoader` persists (`:350`)                            |

### 2.2 `isPackage` (`:610-632`)

`packageSet` HashSet of every jar-package path and every JDK module package (built in
`index()`, `:341-383, 1308-1330`) — a hash hit, no I/O. Miss → `packageProbes` memo
(`:201`): per **distinct package key per compile**, `Files.isDirectory` against `binDir` plus
every classpath directory (`:621-631`). `packageProbes` is cleared per compile
(`beginCompile` `:717`, `cleanup` `:770`). **Not timed by `CountingNameEnvironment`** —
`isPackage` is a bare pass-through (`CountingNameEnvironment.java:52-55`), and these stats
are counted nowhere.

### 2.3 `cleanup` / `close`

`cleanup()` (`:767-777`) clears only per-compile state (`packageProbes`, `notInDirectories`,
`directoryTypes`) and the source-unit map; it is **never called by ECJ on this path** (§1).
`close()` (`:780-791`) releases open archives and resets `indexed`.

### 2.4 What is NOT cached anywhere

- **ECJ's binding graph.** A fresh `Compiler`/`LookupEnvironment` is created per compile
  (`EcjIncrementalCompiler.java:646`), so every `BinaryTypeBinding`, method/field binding,
  signature decode and inference result is rebuilt each pass. This is the known gap: the
  patch README calls a resolved-binding cache "the only multi-second lever left"
  (`jcodebuddy/ecj-patches/README.md:126-128`).
- `answeredTypes` (`:199`) accumulates every answered key and is **never cleared** — it is
  the prefetch list (`EcjIncrementalCompiler.resolvedTypes/preloadTypes`,
  `:821-831`; plugin hot-types files, `IncrementalBuildService.java:1942-1979`).

---

## 3. The jar and jdk answer paths

### Jar (49 answered)

`findByKey` step 3 (`:835-850`): `jarTypes` HashMap hit → `jarBytes` LRU hit, or
`readJarType` (`:1022-1056`: cached open `ZipFile`, `getEntry`, `readAllBytes`) →
`rememberJarType` (`:243-260`) → `toAnswer` (`:1238-1252`), which returns a cached
`ClassFileReader` from `shared.readers` or **parses one now** (first use of the type) and
caches it under `MAX_READERS`. So: **the answer at `findType` time already carries the parsed
reader; ECJ does member resolution later, inside its own resolve window, against that reader.**
No class bytes are re-parsed per call after first use — provided the same `SharedIndex` served
an earlier compile.

`jarHot=0.3 MiB` vs the 32 MiB cap: the LRU is **not** cleared or under-sized — it simply
holds the bytes of the ~49 distinct types actually read on this index (0.3 MiB / 49 ≈ 6 KB
average, plausible). It persists across compiles; eviction only happens past 32 MiB
(`:249-259`). `types=101062` is `jarTypes.size()` — the entry-location index
(`CompilerMemory.java:10-23`, fed `CachingNameEnvironment.java:224-241`).

### JDK (89 answered)

Step 4 (`:866-882`): `jdkTypeCache` hit → `toAnswer`; miss → `packageModules` (built from
`ModuleLayer.boot()` at index time, `:370-383`) → `loadFromModule` =
`Module.getResourceAsStream(typeKey + ".class")` — a **jrt-filesystem resource read**, no
class loader involved (`:1254-1275`) → cached in `jdkTypeCache` (unbounded, no eviction —
only the size is tracked, `:206-207, 216-222`). `jdk=0.8 MiB` ≈ 89 classes ≈ 9 KB average.
Persists across compiles. `notInJdk` makes repeated misses a set lookup (`:114-115, 872, 881`).

### Consequence for the 374 ms

On a **warm** SharedIndex, a jar/jdk answer is a handful of hash lookups plus (first use) one
ZipFile/jrt read and one `ClassFileReader` parse. The README's measured baseline agrees that
warm lookups are cheap: in-session rebuild `findMs` fell **3.3 s → 56 ms** for a whole
3,042-file module (`ecj-patches/README.md:131-132`), i.e. ~2 µs per warm lookup — 232 lookups
would be **well under 1 ms**. On a **cold** index the same 232 lookups pay ~49 jar reads +
~138 `ClassFileReader` parses + ~89 jrt reads — plausibly tens of ms, all inside `findType`,
all timed by `CountingNameEnvironment` but **not logged on the batch path** (§5).

---

## 4. The miss / negative path (94 unanswered lookups)

A lookup that reaches step 5 unanswered returns `null` (`:900`). Per-miss cost on a warm
index: source map miss + bin step + directories step + `jarTypes` miss + `lookupNested`
(`nested=1ms` total observed) + jdk cache miss + `notInJdk`/`packageModules` set misses +
loader skip — **all hash lookups, microseconds**. ECJ re-probing the same negative name
repeatedly is cheap after the first probe *within the negative sets' lifetime*: `notInJdk`/
`notInClassLoader` persist across compiles (`:349-350, 699-702`); `notInDirectories` is
per-compile (`:716`), so within one compile a repeated miss is a set hit.

**But two filesystem costs on the miss path are real and uncounted:**

1. **Per-lookup disk stat per declared-output directory.** `lookupInDirectory` for a declared
   output with no written-set entry and no listing falls through to
   `Files.isRegularFile(classFile)` (`CachingNameEnvironment.java:1206-1209`). During a
   compile `directoryTypes` is empty (cleared per compile, `:715`), and `writtenOutputs`
   only holds directories this SharedIndex's own compiler wrote. The batch classpath carries
   every reactor module output as a directory (`IncrementalBuildService.java:2129,
   2095-2097`) and `buildOutputs` declares all of them (`:2198-2211`), so **every
   `findType` call can stat every sibling output directory** — up to ~232 lookups × ~10
   directories ≈ 2.3k `Files.isRegularFile` calls per single-file compile on Windows.
   None of these stats increment `diskProbes`/`probesBin`/`probesDirs` (those only count
   `readClassFile` entries, `:1102-1107`) — `probes=0` in the log does **not** mean zero
   filesystem calls, only zero class-file *reads*.
2. **`isPackage` probes**: `Files.isDirectory(binDir)` + every classpath directory per
   distinct package per compile (`:621-631`) — small in count (distinct top-level packages
   of one file) but also uncounted and untimed.

Whether these dominate the 374 ms **cannot be determined from the code** — they are invisible
to every existing counter. That is exactly what the measurement in §8 would settle.

---

## 5. lookupProfile / counters — semantics and two defects

`lookupProfile()` (`CachingNameEnvironment.java:745-760`) + `appendCosts` (`:736-742`) print
the step reached/answered arrays, `probes`, `readerHits`, `written`, `parse`, `nested`,
`nestedRescued`.

**Defect 1 — the profiled compiler is not necessarily the one that ran.**
`logCompilerMemory` (`IncrementalBuildService.java:2769-2781`) logs
`compilers.values().stream().findFirst()` (`:2770`). `compilers` is built with
`Map.copyOf(created)` (`:2234`) — an **unordered** immutable map (iteration order is
hash-salted, not insertion order). So the "Lookup profile after batch compile" line can
describe any module's compiler, in any order, on any JVM run. The pass breakdown line, by
contrast, is read from the compiler that actually ran (`:2995-2997`) and is trustworthy.

**Defect 2 — the step counters are cumulative, never per-compile.**
`stepReached`/`stepAnswered` (`:189-191`), `diskProbes` (`:172`), `readerHits` (`:173`),
`writtenCalls` (`:174`), `parseNanos`/`nestedNanos` (`:169-170`), `nestedRescued` (`:193`),
`probesBin`/`probesDirs` (`:176-177`) are **never reset anywhere** (grep: no zero-assignment;
`beginCompile` `:714-718` and `cleanup` `:767-777` clear only the listing/negative/probe
caches). They accumulate over the SharedIndex's whole life. Only `CountingNameEnvironment`'s
own counters (`calls/hits/misses/nanos`) are reset per compile (`:83-88`, via
`countingEnvironment()` `EcjIncrementalCompiler.java:856`).

Consequence for the observed data: two consecutive passes printing **identical** profiles
(232/49/89/94, written=19) is *impossible* if the profiled compiler had run both passes on
one SharedIndex — the numbers would double. The code-supported readings are:
(a) the profiled compiler (arbitrary `findFirst` over an unordered map) did not run either
pass, and its counters are frozen from an earlier compile of its own; or
(b) the profiled index ran exactly one compile ever (`written=19` cumulative = this pass's
19 outputs) and the "identical" pair came from two different sessions/indices.
Which one holds **cannot be determined from the code or from the 4-line build.log** — the
log was rotated/truncated to a single pass. Both defects are fixable and are part of lever 1.

**What the profile does NOT count:** `isPackage` calls entirely (no counter, no timer);
the `Files.isRegularFile` stats at `:1206-1209`; `ClassFileReader` parses inside `toAnswer`
(`:1241-1245` — `parse=` only tracks `readClassFile`'s parse, `:1119-1121`); jar/jrt byte
reads; member-level work (there are no member-level environment calls to count — §2);
per-step time (only `nestedNanos` and `parseNanos` exist as timers).

---

## 6. ECJ dependency and compiler options

- Artifact: `org.eclipse.jdt:ecj`, version property `<ecj.version>3.46.100</ecj.version>`
  (root `pom.xml:26`), dependencyManagement `pom.xml:315-316`; consumed by
  `jcodebuddy/jcodebuddy-compile/pom.xml:53-56`. The plugin bundles the **upstream** release
  by default (`webview/webview-intellij-incremental/build.gradle.kts:33-34, 44`); the patched
  `3.46.100-jcb1` is opt-in (`-PcustomEcj`, root `pom.xml:688-690`) and per the patch README
  buys no measurable performance today (`ecj-patches/README.md:92-116`).
- The code drives `org.eclipse.jdt.internal.compiler.Compiler` **directly**
  (`EcjIncrementalCompiler.java:5` import; `new Compiler(...)` `:646`; `PhaseCompiler extends
  Compiler` `:520-534`).
- Options (`buildOptions`, `EcjIncrementalCompiler.java:928-981`): source/compliance/target
  from the module POM level (default 25, `:82, 931-935`), UTF-8, annotation processing
  disabled (`:939`), debug attributes kept (`:942-944`), every warning report IGNORE +
  `SuppressWarnings` enabled (`:947-978`), doc comments disabled (`:973-975`).
  Resolve-relevant notes: because our environment does not implement
  `IModuleAwareNameEnvironment`, ECJ's module-system lookup path is off regardless of
  compliance (`LookupEnvironment.java:257, 313-323`) — lookups take the plain `findType`
  path. `parseThreshold`/dietParse only engages for large batches (`Compiler.java:804-809`),
  irrelevant for one file. Nothing in the options set inflates resolve cost.

---

## 7. Existing tests — invariants any proposal must keep

- `CachingNameEnvironmentReaderCacheTest` (2 tests, `:63-92, 105-176`):
  an unchanged class's reader **hits across compiles** (probes flat, readerHits rises);
  a rewritten class is **never served stale** — `markWritten` replaces the entry from the
  written bytes, the new structure answers, and invalidation is **per written class, not
  wholesale**.
- `WriteRegistryStalenessTest` (3 tests, `:72-140, 149-203, 211-280`):
  a **sibling module's** rewrite invalidates via the shared registry seq (stale hit must not
  count as a cache hit); a module's **own** write never invalidates itself; an unchanged
  class stays cached while a sibling writes another class.
- `EcjIncrementalCompilerTest` (~20 tests, `:55-599`): rewrite replaces the cached reader;
  written listener sees class+bytes; `proceedOnError` keeps failed-unit structure for its
  users; byte-identical classes untouched unless forced; changed/unchanged reporting;
  resolution from classpath directories and from a JAR on demand; early-phase split;
  single-file fast path; second compile reuses the index; compile errors return false with a
  diagnostic and never poison the next compile; nested package dirs; case-insensitive source
  roots; multi-root batch; `ecjVersion` spelling; target level decides class-file version;
  source level gates language features.

Any lever that touches the reader caches, the negative sets, or the write path must keep
these green (they are the staleness contract of `WriteRegistry`, `WriteRegistry.java:23-35`).
Constraints from `AGENTS.md` also bind: WyHash-only content identity (a cache keyed by
size+mtime would violate §0.1), and the plugin never invokes Maven (§2).

---

## 8. Cost model and ranked levers

### Per-call cost model for one single-file compile (what the profile shows)

232 `findType` calls, all external (source answered 0, bin 0, directories 0): 49 jar +
89 jdk answered, 94 negatives. Uncounted alongside them: `isPackage` calls (distinct
packages of the file), the per-miss `Files.isRegularFile` stats of §4.1, and whatever
`CountingNameEnvironment.nanos` says — **not logged on this path**.

### Ranked levers

1. **Measure first — log the split that already exists.** `CountingNameEnvironment` already
   times every `findType` (`CountingNameEnvironment.java:42-50, 62-76`), resets per compile
   (`:83-88`), and is exposed via `EcjIncrementalCompiler.lastFindStats()`
   (`:848-850`). The full-compile path logs it (`IncrementalBuildService.java:2648-2657`,
   `finds=/miss=/findMs=`); **the batch path never does**. Add the same fields to the
   one-line batch breakdown (`:2995-2998` / `PassBreakdown`). Fix `logCompilerMemory` to take
   the compiler that ran (pass it from the root loop, `:2981-3016`) instead of
   `findFirst()` over an unordered map (`:2770, 2234`), and reset or delta the step counters
   per compile (§5 Defect 2). Add a timer to `CountingNameEnvironment.isPackage` (`:52-55`)
   and counters for the `:1206-1209` stats. **Impact: prerequisite — every estimate below
   is a guess until findMs is on the line. Risk: ~none (logging).**
2. **ECJ sub-phase timers (patch).** Split the resolve window: time `buildTypeBindings`
   (`Compiler.java:813`), `completeTypeBindings` (`:838`, currently unmeasured),
   `faultInTypes` / `verifyMethods` / `unit.resolve()` separately (`:854-865`). The patch
   pipeline exists and upstream stays the shipped default
   (`ecj-patches/README.md:60-79, 112-116`). **Impact: diagnostic — tells lever 3 whether
   to exist and in what shape. Risk: low.**
3. **Cross-compile resolved-binding cache (the structural lever).** ECJ rebuilds every
   binary binding per compile because a fresh `Compiler` is created per call
   (`EcjIncrementalCompiler.java:646`). If lever 1 shows findMs ≈ 1-5 ms (warm), the whole
   374 ms is this. The README already scoped it: "P1 resolved-binding cache — the only
   multi-second lever left (resolve 1.97 s, of which 0.16 s is the name environment)… three
   increments because a BinaryTypeBinding is environment-scoped"
   (`ecj-patches/README.md:126-128`). **Impact: potentially large for the single-file case
   (374 ms vs a 0.65 ms/file clean-build average suggests this file's binding graph is the
   cost), but unknown — needs measurement; the clean-build evidence does not transfer
   directly. Risk: high (ECJ internal state, correctness, the §7 invariants).**
4. **Kill the uncounted per-miss directory stats (§4.1).** Options: seed a per-compile
   negative set for declared-output directories (keys stat'd absent this compile), or make
   `beginCompile` re-list declared outputs once instead of clearing (staleness trade-off —
   the §7 tests and the `setOutputDirectories` comments `:484-489, 544-553` guard why
   listings of mutable outputs are distrusted). **Impact: unknown — up to ~2.3k Windows
   stats per pass could be 5-70 ms, could be ~0; measure after lever 1's counters land.
   Risk: medium (the staleness invariants).**
5. **Post-compile pre-warming on the batch path.** `preloadTypes`/`resolvedTypes`
   (`EcjIncrementalCompiler.java:821-831`) + hot-types files
   (`IncrementalBuildService.java:1942-1979`) exist but are wired only into the full-compile
   path (`:2630-2635, 2664`). Wiring the same preload into `applyBatchInternal` would make
   the next edit's jar/jdk lookups pure cache hits. **Impact: bounded by the cold-findMs
   share — ~0 if the index is already warm; helps the first edit after an index rebuild.
   Risk: low.**
6. **Negative caching — already done; not a lever.** `notInJdk`/`notInClassLoader` persist
   across compiles (`:349-350`); `notInDirectories` is per-compile but repeated misses inside
   one compile are set hits (`:819-831`). The 94 negatives cost microseconds each on a warm
   index. The real negative-path cost is lever 4 (stats) and `isPackage` probing, not the
   set lookups. **Impact: ~0 additional. Risk: n/a.**
7. **Jar/JDK cache sizing — not a lever.** The 32 MiB cap is never approached
   (jarHot=0.3 MiB, jdk=0.8 MiB); `jdkTypeCache` is unbounded but tiny. Persistence is
   already correct. **Impact: 0. Risk: n/a.**

### The single cheapest definitive measurement (deliverable D)

**Log `compiler.lastFindStats()` on the batch breakdown line.** No new timing code exists to
write — `CountingNameEnvironment` already wraps every `findType` with a `System.nanoTime()`
delta and resets per compile; the batch path just never prints it. One log statement at
`IncrementalBuildService.java:~2996` turns the 374 ms into:

- `findMs` = time synchronously inside our `NameEnvironment.findType` (includes jar/jrt reads
  and first-use `ClassFileReader` parses), and
- `374 − findMs` = everything else inside ECJ's resolve windows (binding construction,
  member resolution, inference, `verifyMethods`) plus the unmeasured `completeTypeBindings`
  and the uncounted `isPackage`/stat costs of §4-§5.

Expected outcome from the warm-cache math (~2 µs/lookup, README `:131-132`): findMs ≪ 374 ms
on a warm index → the 374 ms is ECJ-internal → lever 3 is the target, and levers 4/5 are
capped at the small remainder. If findMs turns out large, the index was cold (defect-2
history) and levers 5/4 come first. Pair it with the `logCompilerMemory` compiler fix so the
profile line describes the pass that ran.

---

## 9. Explicitly undeterminable from the code

- Which of the two measured resolve windows (`buildTypeBindings` vs
  `faultInTypes`/`verifyMethods`/`unit.resolve`) holds the 374 ms — needs lever 2.
- Whether the observed profile came from the compiler that ran the pass — the log holds one
  pass; the counter semantics (§5) constrain but do not decide it.
- The cost of the uncounted `Files.isRegularFile` stats and `isPackage` probes on this
  machine — no counter exists; needs lever 1.
- Why a single file costs 374 ms when the clean-build average is ~0.65 ms/file
  (1.97 s / 3,042, `ecj-patches/README.md:126`): the file's own size/generics/hierarchy
  profile is not visible in the code. Possible and unchecked: a heavy file, or
  `verifyMethods`/`faultInTypes` against large inherited binary hierarchies.
