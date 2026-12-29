# Compile-bench fixtures

Three source fixtures for the Phase-0 latency breakdown of [`plans/archive/single-file-incremental-compile-latency/plan.md`](../../../../plans/archive/single-file-incremental-compile-latency/plan.md)
(archive copy when the plan lands in `plans/`), measured by `CompileBenchMain --fixtures <this dir>`
through `bun scripts/compile-bench.js --fixtures`:

| fixture     | what it is                                                           | classes |
| ----------- | -------------------------------------------------------------------- | ------: |
| `tiny`      | one small class, hand-written                                        | 1       |
| `class-300` | an ordinary ~300-line class (`Large300`, 302 lines as generated)     | 1       |
| `entity-69` | one source unit shaped like a generated entity unit: outer type plus | 69      |
|             | 68 nested static classes (`GeneratedWidget.Part001`…`Part068`)       |         |

All three are dependency-free (java.base only), so each compiles with an **empty classpath** — the
JDK's own types resolve through `ModuleLayer.boot()`, exactly as they do for any compile.

`class-300` and `entity-69` are machine-generated and deterministic (a seeded LCG); regenerate them
with the generator that produced them (kept in the session's `.tmp/` scratch, never committed — the
committed sources are the fixtures, per § 1's source-visible rule). The files carry no generator
marker on purpose: they are fixtures, not generated project code, and DEC-035's marker vocabulary
does not claim them.

Each fixture is `<name>/src/` — a source root in itself, so the bench points `EcjIncrementalCompiler`
at `<name>/src` and writes to its own output directory under the bench's `--out`.