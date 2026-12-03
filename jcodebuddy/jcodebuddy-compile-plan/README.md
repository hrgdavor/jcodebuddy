# jcodebuddy-compile-plan

The headless half of the parallel-compile planner: it indexes a project's modules into the engine's class
index, so a **dependency-aware** compile plan can be computed from resolved type references rather than from
imports or file counts.

It is P1.1 of [`plans/ecj-parallel-compile.md`](../../plans/ecj-parallel-compile.md), and the plan is the
contract: Â§ 4.1 fixes the command, Â§ 4.2 the tables, Â§ 4.3 the report the planner ultimately writes.

## Why it is a module of its own

`jcodebuddy-compile` is deliberately dependency-light â€” `ecj` and JUnit, nothing else â€” because it is bundled
into the IntelliJ plugin. Indexing a project needs the engine (OpenRewrite LSTs, the class index, the
type-reference resolver), and putting that into the compiler would drag the engine and Jackson into the plugin
for a dev-time measurement tool.

So the split is the plan's Â§ R2: the compiler stays ECJ-only, and this module carries the engine. It is **not**
part of the IntelliJ bundle, and no runtime module depends on it.

## What it writes

`IndexProjectMain --project <dir> [--module <dir>]... --out <dir>` writes, per module, into
`<out>/index/<module>/`:

| file              | what it is                                                                                      |
| ----------------- | ----------------------------------------------------------------------------------------------- |
| `classes.json`    | one row per type, keyed by FQN: declaring file, content identity, relations, members (DEC-029)  |
| `imports.json`    | each declaring file's import lines, so a name resolves without a second parse                   |
| `type-refs.json`  | every written type name resolved against the module's own index â€” declarations **and bodies** (a type named only in a method body is a compile-graph edge too) |
| `module.json`     | **every** compilation unit of the module with its size â€” including files that declare no type |

`module.json` exists because the class index is keyed by FQN, so a `package-info.java` or a `module-info.java`
has no row in it â€” correctly, because a file with no type has no key. The plan schedules **files**, though, and
those files compile into the module's output like any other; a plan built from `classes.json` alone would leave
their compilation unscheduled, and the byte-equality gate (P3) would discover that as a missing class.

The output is derived and ignorable. It goes where `--out` says (default
`<project>/.tmp/jcodebuddy-compile-plan/`) and **never** into the project's own `.jcodebuddy/index/`: a
measurement run must not replace the table a project's generator maintains. `.tmp` rather than `target/`
because `mvn clean` deletes `target/`, and re-indexing 3,000 files is expensive.

**The tool does not touch version control.** It reads sources and writes derived output; it creates no
`.gitignore`, runs no `git` command and makes no commit-time check. Whether the temp folder is ignored is the
project owner's decision.

**The pasteable artefacts name no project file and no type.** `plan.json` carries each group's unit paths (the
executor needs them) and stays in that temp folder; `plan.md`, `report.md`, `report.json` and the console say
counts, module names and **package names** only â€” enough to find the area in an IDE, nothing more. An
unreadable file is reported by its package there. The one exception is the **end of the console log**: the
files the index could not read are printed last, with their absolute paths and reasons, so a person can leave
that block out of a paste or open the file and fix it.

Beside the index, `<out>/cache/` holds the engine's per-file facts (`MetadataCache`, DEC-041: stat first, hash only when the stat moved) and `<out>/bodies/<module>.tsv` holds each file's body names keyed by the same checksum. Together they make a **re-index of an unchanged tree a lookup** instead of a parse — measured 2026-11-27 on this repository's `jcodebuddy-core`: 7,049 ms cold → 270 ms warm (26×, 57/57 hits), with `cacheHits` reported in `timings.json`. The body-names file exists because the engine's entry shape has no field for the set the compile graph needs; it is derived output, like the tables.

**The compile writes a per-file ledger, and a plan can be built from it.** Every `bench` run (and, next, every incremental compile) writes `<out>/compiled/<module>.json`: one entry per Java file with its module-relative path, **the engine's WyHash (`ContentHash`) of its LF-normalised text**, byte size, `status` (`compiled`/`failed`), the classes it produced and every type its class files name — read from the constant pool and descriptors, so a type used only in a body is included. That is metadata the compile *proved*, not a parser's guess, and it is per file because a project with one broken file still compiles the rest. `plan --from-compiled` (and `all --from-compiled`) rebuilds the plan from that ledger alone — no index pass, no parse — re-verifying every checksum first and refusing a stale ledger by count. Measured on this repository's `jcodebuddy-core`: **15 ms** for the plan, against 3.3 s for a warm index pass plus the plan. `--from-compiled` is the fast path after a compile; the index (with its warm per-file cache) remains the path when no compile has run. Beside the ledger the compile also writes `<module>-types.json`: one row per declared type with its kind, modifiers, **written supertypes**, annotations, `permits`, its **members** (fields, methods with written parameter and return types, constructors) and the **source span** (line/column) of each — read from ECJ's own AST in the same pass, the facts a class file cannot carry. Measured on `jcodebuddy-core`: 92 type rows (the index reports 92 types), 627 members, one sealed `permits` clause. Measured on `jcodebuddy-core`: 92 rows in the bootstrap compile, matching the index's 92 types; the planner does not need them, generators and reports do.

`module.json` has a second job beyond the unit list: `unreadablePackages` records which packages had a file
the parser could not read, so a plan built with `--allow-unreadable` says which areas it under-measures rather
than looking complete.

## Running it

Normally through the one entry point the plan defines:

```sh
bun scripts/compile-plan.js index  --project <dir> [--module <dir>]... [--out <dir>]
bun scripts/compile-plan.js plan   --project <dir> [--out <dir>] [--max-groups 200]
bun scripts/compile-plan.js bench  --project <dir> [--out <dir>] [--iterations 3] [--sweep 5,25,100,400]
bun scripts/compile-plan.js report --project <dir> [--out <dir>]
bun scripts/compile-plan.js all    --project <dir> [--module <dir>]...
```

`index` builds this module (Maven, offline) and runs `IndexProjectMain`; `plan` is a pure function of the
tables the index wrote, in `project-automation/cycles/src/model.mjs`; `bench` compiles the plan's groups
through `CompilePlanBenchMain` and compares them with one batch; `report` merges the two into the bounded,
two-section artefact, and **records a comparison row**: `--label baseline` (or any label) appends to
`<out>/measurements.md` and `.json` the volumes (source/index/class bytes), the index pass's
read/parse/write split, the compile's read/setup/compare/write split, the modes' wall times and whether the
bytes matched. A repeat of a label replaces its row, so the baseline and an optimisation sit side by side
under the columns each candidate is supposed to move; a row names no project and no file.

`bench` needs each module's dependency classpath and derives it from the POM. A project whose aggregator is
**not above its modules** â€” a core module at the project root while the aggregator lives in
`modules_parent/`, legal Maven through `<module>..</module>` â€” names that directory with
`--maven-root <dir>` (also accepted by `scripts/compile-bench.js`). The module is then selected by its
`<artifactId>`, and when a sibling is not installed (a reactor build installs nothing) the resolution runs
`mvn -o -q -pl :<artifactId> -am -DskipTests compile dependency:build-classpath`: it **compiles** the selected
module and its reactor dependencies so the sibling resolves as `target/classes`. It never installs into
`~/.m2`, and the only thing it writes in the project is what Maven's own `compile` writes.

Run directly, the Java entry points are:

```text
java -cp <this module + its reactor siblings + deps> \
  hr.hrg.jcodebuddy.compile.plan.IndexProjectMain \
  --project <dir> [--module <dir>]... --out <dir> [--allow-unreadable] [--quiet]

java -cp <same> \
  hr.hrg.jcodebuddy.compile.plan.CompilePlanBenchMain \
  --project <dir> --plan <plan.json> --out <dir> --classpaths <classpaths.json> \
  [--iterations 3] [--modes one-batch,sequential-groups] [--quiet]
```

`CompilePlanBenchMain` verifies what it measures: every mode's class files are hashed and compared with the
one-batch mode's, and diagnostics are compared as sorted sets, so a grouped run that emits different classes
is refused rather than reported as a speedup (R3). `parallel-*` modes belong to P3's executor and are
refused with that phase named.

Module discovery (no `--module`) is **the root pom's reactor**, not a directory walk: the root `pom.xml`'s
`<modules>`, each declared module followed recursively through its own `<modules>`. A directory elsewhere in
the tree that happens to hold a `pom.xml` and sources is **not** part of the build and is not a module of the
plan â€” Maven would not compile it from the aggregator either, so measuring it could only fail at the last
step. When the root pom declares no `<modules>`, the root is the project's only module. `--maven-root <dir>`
names the directory whose pom lists the modules when that is not the project root (a core module at the root
with the aggregator in `modules_parent/`). `--module <dir>` bypasses discovery and indexes exactly the directories given â€” except a
`<packaging>pom</packaging>` module, which is a route and expands to the modules it declares. A module's production source roots are its `src/<set>/java` directories with `<set>` not
starting with `test`, so a generated root (`src/generated/java`) is included and test sources are not. A
declared module with no production sources (a `pom` aggregator) is traversed but is not itself a module of the
plan. Two modules with the same directory name are named by their project-relative path, never merged.

**A file that cannot be read fails the run** (exit 3) unless `--allow-unreadable` is given: the index is what
the plan's groups are computed from, so a file missing from it would silently vanish from every group, and a
fast, wrong plan is worse than a failed one â€” the same rule P0's benchmark learned when a BOM'd classpath made
it report success over half a module.

A **first** parse failure is not final: the file is retried once on a fresh parser, because the shared javac
visitor accumulates state across thousands of parses (measured 2026-11-27: the same file is `OK` in a fresh
process and throws a `NullPointerException` in a long one). `timings.json` counts those retries as
`parserRetries`; only a file that fails **both** times is reported, and only a failing file pays the one
parser rebuild.

**When one file defeats the parser, probe it instead of re-indexing the module.** `ParseProbeMain` runs the
same `SourceReader` on the files you name, so an edit can be checked in a second rather than a module pass:

```sh
bun scripts/compile-plan.js probe --project <dir> --file <path>.java [--skip-build]
```

It prints `OK <file>` or `FAILED <file>: <first line of the parser's reason>` and exits 3 when one fails â€”
the same verdict and code `index` uses. That is the loop for bisecting a single suspect construct (an
OpenRewrite javac-visitor `NullPointerException` on a lambda parameter, typically); it prints no source text.

## Tests

`ProjectIndexerTest` covers discovery, multiple source roots, the four tables, determinism (two passes over an
unchanged tree rewrite the same bytes), the refusal of a project's own index, the unreadable-file report, and
the module-name collision rule:

```text
bun scripts/mvn-fast.js --off-cache -pl :jcodebuddy-compile-plan -am test
```

`CompilePlanBenchMain` has no unit test on purpose: what it produces is a measurement, and its correctness
gate is the verification it performs on every run â€” every mode's class files hashed and compared with the
one-batch mode's, diagnostics compared as sorted sets. A fixture that compiled ten files would assert the
harness, not the compiler; the real check is `bun scripts/compile-plan.js all --project <dir>` on a project,
where `report.md` shows `classBytesEqual=true` and `diagnosticsEqual=true`.
