# AGENTS.md — Rules for AI Coding Agents Working in This Repository

> This file is read by AI coding agents (Kilo, codebuddy, and similar
> tools) at the start of every session. § 1 and § 2 bind **everything**
> in this checkout — code, documentation, tests, examples, commit
> messages, and the driver projects under `proto/`.
>
> § 0 says which of the five `AGENTS.md` files applies to your work.
>
> **Until JCodeBuddy reaches a major release, it is expected that
> JCodeBuddy itself is changed — issues fixed, missing functionality
> added — so that the projects under `proto/` can be implemented
> properly.** A workaround in a driver project hides the gap, and the
> gap is the reason that project is being driven here.
> [`proto/AGENTS.md`](proto/AGENTS.md) says what that obliges a change
> to do.

## 0. Which file applies to your work

Five `AGENTS.md` files apply, and the **nearest one wins** for what it states:

| File                                                   | Applies to                                                                               |
| ------------------------------------------------------ | ---------------------------------------------------------------------------------------- |
| **this file** (repository root)                        | everything in this checkout                                                              |
| [`hipster-entity/AGENTS.md`](hipster-entity/AGENTS.md) | the hipster-entity modules and their fixtures                                            |
| [`hipster-ioc/AGENTS.md`](hipster-ioc/AGENTS.md)       | the hipster-ioc modules and their fixtures                                               |
| [`doc/AGENTS.md`](doc/AGENTS.md)                       | changing JCodeBuddy itself — a generator, a library module, the gate, the entity tooling |
| [`proto/AGENTS.md`](proto/AGENTS.md)                   | working in the `proto/` area, on a driver project                                        |
| `proto/<project>/AGENTS.md`                            | **one** driver project, in that project's own repository                                 |

The `doc/AGENTS.md` and `proto/AGENTS.md` files mark what is **JCodeBuddy-only** — written for this repository's tree, and not
binding a driver project. A driver project that copied this repository's Maven reactor layout, for
instance, would be wrong rather than extra-careful.

**Four rules no file may suspend**, and a nearer file that appears to conflict with one is a
documentation bug to report rather than a local override:

1. **§ 1 — source-visible, IDE-navigable wiring.** A developer with only the committed sources and a stock
   IDE must be able to follow the program flow from entry point to leaf. This is the rule the project
   exists for, and a driver project is where it is tested against a real IDE rather than relaxed.
2. **§ 1.1 — a `devrig` module is strictly private.** It is never installed, never deployed,
   never published anywhere, and no other project may depend on it. See § 1.1, which is a hard rule.
3. **§ 2's Bun-JavaScript rule.** A check that only runs in one shell on one operating system is invisible
   wiring for the workflow, in any project.
4. **A driver project stays a consumer.** It is never part of this reactor, and never depends on a
   `devrig` module.

When two files genuinely conflict, say so in your final message rather than resolving it silently.

## 0.1 One content hash: WyHash, never SHA-256 (mandatory, hard rule)

> **Applies to:** every cache, incremental state file, ledger, checksum, byte-comparison, test fixture, script
> and plugin in this repository. Read this before writing one line of hashing code.

**This repository has exactly one content hash: WyHash64 over the file's bytes, CRLF normalised to LF, as 16
lowercase hex characters.** It is the identity of a file's content everywhere — the engine's
`hr.hrg.jcodebuddy.engine.index.ContentHash`, the vendored `Wyhash64` beside it, the `hr.hrg:wyhash` library
(`hr.hrg.wyhash.Wyhash64`, dependency `wyhash:1.2.0`), and `Bun.hash.wyhash(bytes, 0n)` in JavaScript. All of
them produce the same value for the same content; that is the point.

**Never introduce a second content identity.** These are wrong in this repository, no matter how familiar:

- `MessageDigest.getInstance("SHA-256")` (or MD5, SHA-1, SHA-512) — Java's default reach, and the mistake this
  rule exists to stop. A file hashed with SHA-256 gets a checksum that matches no table, no cache and no other
  tool, so the cache silently never hits and a rebuild silently recompiles everything. **An agent wrote this
  here twice**, once inside `jcodebuddy-compile-plan` and once in the IntelliJ plugin's hash store, which is
  why this rule is now a numbered section rather than a sentence under § 2.
- `MessageDigest` at all, `java.util.zip.CRC32`, `Objects.hash`, `String.hashCode`, or any "good enough"
  integer folded from bytes.
- File identity taken from size + modification time **as if it were a content hash**. Stat data is a cheap
  first tier (DEC-041) and a staleness hint, never the checksum a table stores. When a tool needs to know
  whether content changed, it hashes the content with WyHash.
- Hashing a *string* with a home-made loop and calling it a content hash.

**The one permitted exception**, and it must be labelled where it happens: hashing on behalf of an **external
protocol** that names its algorithm — verifying a Maven artifact's published `.sha256`, for example. That is
not our content identity; record why in a comment next to the call and keep it out of every cache key and table.

**Normalisation is part of the hash.** A CRLF checkout and an LF checkout of the same code must produce the same
checksum, so `\r\n` and lone `\r` become `\n` before hashing (see `ContentHash.normalizeLineEndings`).
Hashing raw bytes is a second bug hiding behind a correct algorithm.

**When you change a stored hash algorithm or format, say so.** Old entries become stale, which is the correct,
safe outcome (a full pass, never a wrong hit), but the log and the change description must say "hashes
invalidated, one full rebuild expected" rather than leaving it to be discovered.

**Where to look first:** `ContentHash` (engine, the canonical API), `Wyhash64` (vendored, golden-vector
tested), `hr.hrg:wyhash` (library), `Bun.hash.wyhash` (scripts). If a file in a diff contains
`MessageDigest` or `SHA-256`, the diff is wrong until that call is replaced or explicitly justified.

## 1. Source-Visible, IDE-Navigable Wiring (mandatory)

> **Status:** accepted project-wide rule, codified in
> [`doc-hipster-entity/architecture/decisions/DEC-019.md`](doc-hipster-entity/architecture/decisions/DEC-019.md).
> **Applies to:** all JCodeBuddy codegen, all `devrig`
> modules, and every pattern documented under `doc/brainstorm/`.

JCodeBuddy does **not** behave like Spring, Quarkus, Dagger, Guice or
any other Java framework that hides program flow behind runtime
classpath scanning, reflection, or proxy magic. When you generate
code or documentation for this repository:

1. A developer may use **annotations or other declarative syntax** to
   describe a connection between two pieces of code.
2. **Every declared connection must be materialized as ordinary Java
   source code that is committed to git.** The committed source is
   the source of truth — not the annotation, not the XML file, not
   the scan result, not the runtime container.
3. **The committed source must be navigable with any basic IDE** —
   jump-to-definition, find-usages, type hierarchy, "go to
   implementation". A developer (or another AI agent) who only has
   the committed sources and a stock IDE must be able to follow the
   program flow from entry point to leaf without running the
   application, reading generated bytecode, or reading framework
   documentation.

### What this means concretely

- Generated wiring lives in `src/main/java/...` or in
  `target/generated-sources/...` that is checked in (or is at least
  byte-identical to a checked-in template). It is **real Java code**,
  not bytecode emitted at runtime by a container.
- A `@BusinessProcess` / `@CoreChange` / `@NotificationOnly` /
  `@CoreChangeOnChange` annotation is **only a marker**. The
  behavior it implies (scheduling, dispatch, loop guard) must exist
  as a concrete method body somewhere in the committed source.
- The `devrig` module is allowed to exist (it is how the
  materialization happens), but its output must be inspectable,
  regenerable, and reproducible from the hand-written inputs.
- **Do not generate** reflection-driven discovery, proxy classes
  that hide their targets behind interface lookups, or
  `META-INF/services` / `spring.factories`-style registries whose
  contents are the program's actual wiring.
- **REST and JSON-RPC dispatchers are not exempt.** Routing a
  request by string name to a Java handler must be a **direct
  method call the IDE can navigate to** — not a
  `Map<String, Method>` populated by scanning annotations and
  invoked with `Method.invoke`. The accepted shapes and the two
  acceptance tests are spelled out in DEC-019 § "Transport routing
  — REST and JSON-RPC dispatchers". See
  [`doc-hipster-entity/architecture/decisions/DEC-019.md`](doc-hipster-entity/architecture/decisions/DEC-019.md).
- **Cooperative codegen — preserve user-tweaked generated blocks.**
  When you generate code that lives next to hand-written code
  (entity builders, dispatcher cases, loop-guard scaffolding,
  etc.), the default is **implicit block detection**, not strict
  marker comments: the generator recognises its previous output by
  the same structural shape it used to emit it (a `case "...":` arm,
  a `withXxx(...)` builder method, a `@CoreChangeOnChange` scaffold
  method, etc.) and preserves the body verbatim including any user
  edits. The user opts back into regeneration by **deleting the
  block**; the generator emits a fresh one at the canonical
  location. A single optional hint comment (`// generated by ... —
  edit freely, delete to regen`) may be emitted as a UX aid but
  must not be relied on for recognition. The strict
  `// generator:begin` / `// generator:end` pair is allowed but
  **discouraged** as a default because it adds noise to every
  block; use it only when a block cannot be recognised by shape.
  The full decision, three-state model, reporting mode, and
  robustness patterns are in
  [`doc-hipster-entity/architecture/decisions/DEC-020.md`](doc-hipster-entity/architecture/decisions/DEC-020.md)
  with a practical reference in
  [`doc-hipster-entity/brainstorm/cooperative-codegen-preserve-user-tweaks.md`](doc-hipster-entity/brainstorm/cooperative-codegen-preserve-user-tweaks.md).
  This complements DEC-018 (whole-file freeze markers) and DEC-019
  (source-visible wiring) without contradicting them.
- **Generator class-file header — a file marker, JSON5 config,
  per-file options.** When you generate a whole class, emit a
  **two-line `//` comment pair above the `package` declaration**,
  not a class-body block:
  `// @generated file <generator-fqn> — <one-line description>.`
  on the first line, and a single-line JSON5 config blob
  (`// {enabled:true, blockMarker: "implicit"}`) on the second.
  The first line is DEC-035's **file marker**: it tells an external
  parser, an AI agent or a reviewer that everything in the file is
  generated, without their knowing anything about the generator.
  The JSON5 subset is **pinned** to the specific Jackson
  `JsonReadFeature`s listed in DEC-021 § 4 (single-quoted
  strings, unquoted field names, trailing commas, leading decimal
  point, leading plus sign, non-numeric numbers, backslash
  escaping of any character); anything else is rejected with a
  diagnostic. The header is generated source and follows the
  cooperative rules from DEC-020: the user may edit it, deleting
  it triggers regen. The mandatory `enabled` knob (default
  `true`) is the per-file equivalent of DEC-018's whole-file
  freeze — set it to `false` to take a file fully under manual
  control. The full decision, exact format, and patterns are in
  [`doc-hipster-entity/architecture/decisions/DEC-021.md`](doc-hipster-entity/architecture/decisions/DEC-021.md)
  with a practical reference in
  [`doc-hipster-entity/brainstorm/generator-class-body-header.md`](doc-hipster-entity/brainstorm/generator-class-body-header.md),
  and the marker vocabulary it belongs to is
  [`DEC-035`](doc-hipster-entity/architecture/decisions/DEC-035.md) — four scopes
  (`file`, `member`, `region`, `block`), each claiming a boundary a parser can find
  without knowing the generator, and the rule that a marker a parser does not
  implement is **reported, never treated as hand-written**. Read DEC-035 before
  emitting a marker of any kind: marking per `case` arm or per line is explicitly
  wrong, because the language already delimits what the generator wrote.
  This complements DEC-020 (cooperative blocks) and DEC-019
  (source-visible wiring): the generator reference on the
  first line is the generator-side fulfilment of the same
  navigability rule.
- **Refactor-sensitivity rules for generated code and divergence
  reporting.** When a generator derives a name from a source
  identifier (type name, method name, field name), that name is
  **refactor-sensitive**: the generator must wire the
  relationship through navigable Java (`{@link}`, `@see`,
  `@GeneratedFrom`) so a standard IDE rename refactor can reach
  it, and must publish a naming-contract table in its README.
  When a name is an explicit API label (JSON-RPC method name,
  workflow trigger name, audit event name), it is
  **refactor-insensitive**: the IDE rename refactor must NOT
  touch it, and the generator must not derive it from a Java
  identifier that the IDE might rename. After every regen pass
  the generator must report any divergence between what is in
  the file and what it would emit today, with a uniform
  diagnostic format (kind, location, cause, current, canonical,
  action). The full decision and examples are in
  [`doc-hipster-entity/architecture/decisions/DEC-022.md`](doc-hipster-entity/architecture/decisions/DEC-022.md).
  This complements DEC-020 (cooperative blocks), DEC-021
  (class-file header), and DEC-019 (source-visible wiring).
- **HTML reports are rendered by Bun from the generator's JSON
  metadata — never by a Java generator.** A generator owns the
  model and the committed source; a report renderer owns
  presentation. Reports (the entity reference page and anything
  like it) are JavaScript, run with `bun run`,
  reading the `<Marker>.metadata.json` a pass wrote: adding a
  fact to a report means adding it to that JSON, never teaching
  the Java generator to emit HTML. A **vanilla** renderer lives under
  `scripts/`, which stays **dependency-free** (no `node_modules` under it, no
  `"dependencies"` in any package under it; a `scripts/` tool that must read a marker or a section is the
  recorded exception — see § 2's `@hrg/inject-examples` rule), while a **`jsx6`** page is built and
  therefore gets a home of its own that may declare a dependency (DEC-027's
  2026-10-02 note). Every source file that metadata
  describes is named by the module's **class index**
  (`.jcodebuddy/index/classes.json`) — one row per type the module
  compiles, **keyed by the type's fully qualified name**, carrying
  the declaring file's path, its content checksum, the instant that
  checksum was calculated, its size, and the type's kind and
  modifiers, so any generator can answer "does this type exist, what
  is it, has it changed" without walking and parsing the tree. A
  document references a type by that FQN and never by a surrogate
  id, because an FQN is the one reference a stock IDE's rename
  refactor updates in a text file (DEC-029). A field carries all its
  locations, and neither the record nor the
  report ever contains a file's text. A report's **implementation depends on what the page is**
  (DEC-027 § 3 and its 2026-10-01 amendment): a page with **no UI or minimal UI** — a
  rendering plus show/hide of a few blocks, links and anchors — is **one self-contained file
  with framework-free vanilla JavaScript**, no React / Svelte / Solid / Vue / Preact / Lit, no
  bundler, no `node_modules`, no CDN, no `<script src>`, no network at view time, so it stays
  greppable, diffable and openable in the JetBrains JCEF webview; an **interactive or advanced
  page** — navigation across a project's structure, per-item review or accept workflows, state
  beyond a document, anything expected to be improved further as UI — is built with **`jsx6`** and
  **never** React / Svelte / Solid / Vue / Preact / Lit or another framework of that kind, and
  anything showing **relations or a diagram** with **`jsx6`/`nodditor`** (see § 2's jsx6 bullet).
  **This is an instruction to the agent, not a check the build enforces**: how complex a page is,
  is a judgement (DEC-027's amendment, and step 7.10 of [`plans/unified-plan.md`](plans/unified-plan.md)). The classifiable pages today: the entity reference page and the merge summary stay
  vanilla; the per-conflict review render (`plans/unified-plan.md` 4.2, and 4.3's action
  display) is a `jsx6` page; the entity browser (`devrig/entity-browser/`) is a `jsx6` page — record
  navigation, filtering and dependency drill-down are state beyond a document; the hipster-ioc
  dependency graph (3.8) is `jsx6` + `nodditor`.
  Link targets are paths relative to one
  link base (never absolute), resolved by the page from its own
  `location`, and **every link is verified** (the file exists and
  the line contains the member) before it is written; an
  unverifiable candidate is dropped, reported in DEC-022's
  format, and fails the run. Reports land in the module's
  `.jcodebuddy/metadata/` subtree (DEC-026) as derived,
  ignorable output. The full decisions are in
  [`doc-hipster-entity/architecture/decisions/DEC-029.md`](doc-hipster-entity/architecture/decisions/DEC-029.md)
  for the class index,
  [`doc-hipster-entity/architecture/decisions/DEC-027.md`](doc-hipster-entity/architecture/decisions/DEC-027.md)
  for the report half and
  [`doc-hipster-entity/architecture/decisions/DEC-028.md`](doc-hipster-entity/architecture/decisions/DEC-028.md)
  for the location half (its addressing half is superseded in part by
  DEC-029); the renderer's own contract is
  [`scripts/entity-html/README.md`](scripts/entity-html/README.md).

### What this does *not* mean

- DI as a concept is fine — it is the *invisible* part that is
  rejected. Explicit constructor / parameter injection is encouraged.
- Annotations as syntax are fine — what is rejected is annotations
  that *replace* the wiring instead of *labeling* it.
- Code generation is fine — what is required is that generation is
  **reified into committed, navigable source** rather than emitted
  at runtime.

### Where this comes from

- [`doc-hipster-entity/architecture/decisions/DEC-019.md`](doc-hipster-entity/architecture/decisions/DEC-019.md) —
  the canonical decision.
- [`hipster-ioc/doc/architecture-and-design.md`](hipster-ioc/doc/architecture-and-design.md) —
  the original "Spring / Dagger problem" rationale.
- [`doc-hipster-entity/brainstorm/annotation-processing-vs-generated-metadata.md`](doc-hipster-entity/brainstorm/annotation-processing-vs-generated-metadata.md) —
  why generated metadata and materialized code are preferred over
  reflection.
- [`doc-hipster-entity/brainstorm/dec-009-source-visible-generation-strategy.md`](doc-hipster-entity/brainstorm/dec-009-source-visible-generation-strategy.md) —
  the source-visible generation strategy.
- [`doc-hipster-entity/architecture/decisions/DEC-027.md`](doc-hipster-entity/architecture/decisions/DEC-027.md) —
  where the rule's HTML-report half comes from: the generator's JSON
  metadata is the model, Bun JavaScript renders the page, and every
  source link is verified.

## 1.1 A `devrig` Module Is Strictly Private (mandatory, hard rule)

> **Applies to:** every `devrig` module, in this repository and in every project that
> consumes JCodeBuddy, including the driver projects under `proto/`.

A `devrig` module is **one project's own dev-time assistant**. It is not a library, not a
shared tool, and not a framework. It is the thing that knows *this* project's generators, *this* project's
conventions and *this* project's file layout, and that knowledge is exactly why it can never be shared.

**The rule, in full — all four clauses are absolute:**

1. **It is never installed.** Not to `~/.m2`, not to a redirected local repository, not to any local
   repository. `mvn install` must leave it out.
2. **It is never deployed or published.** Not to a release repository, a snapshot repository, a package
   registry, a CI artifact store, or a tarball attached to a release. There is no configuration of this
   repository in which it is a deliverable.
3. **No other project may depend on it.** Not in this reactor, not in a sibling project, not from
   `proto/`, not by a transitive path. A dependency on another project's `devrig` is never a
   shortcut worth taking; it is a boundary violation, and it is the failure this rule exists for.
4. **Reusable parts are promoted to JCodeBuddy instead.** If a second place needs something that lives in
   a `devrig`, that is not a reason to share the module — it is the signal that the thing was
   never project-specific. Move it into a JCodeBuddy library and let both depend on that. See
   § "When you are tempted to depend on one" below.

**Why this is strict rather than tidy.** A `devrig` module carries a project's private
decisions: its generators, its naming conventions, its directory layout, its dev-time flags. Publishing it
makes those decisions a public interface that other projects can resolve and compile against, and a
dependency on it makes one project's private automation load-bearing for another. Neither is recoverable
cheaply: a published artifact cannot be unpublished from somebody's local repository, and a dependency is
a compile-time contract that has to be unwound across every consumer. The cost of getting this wrong is
therefore paid long after the mistake, by someone who did not make it.

**It is also not enough to say "it does not ship".** The claim that a `devrig` module is not
part of a packaged artifact is true and was already written down — and it did not prevent this repository
from installing one. "Not in the artifact" and "not in a repository" are different guarantees, and only
the second one keeps the module private. Both are required; neither implies the other.

### How it is enforced

The rule is enforced by the build, not by this paragraph:

- **Every `devrig` POM skips both publishing goals.** `maven-install-plugin` and
  `maven-deploy-plugin` are configured with `<skip>true</skip>`, so a bare `mvn install` or `mvn deploy`
  builds, tests and leaves the module out. `skip` is used rather than removing the goals because a
  goal-run with no configuration fails the build with "No goals have been specified", which would break
  the documented command instead of protecting it.
- **The plugin versions are pinned in the root POM's `<pluginManagement>`**, so a module can switch the
  goals off without tripping the `'build.plugins.plugin.version' is missing` warning.
- **`DevRigIsolationTest` asserts all of it**, so deleting a `<skip>` fails the gate rather
  than silently reopening the leak. That test is the reason this rule cannot rot: an unenforced promise in
  a document is how the last violation survived, and the fix for a rule that was only written down is a
  check that reads the POMs.
- **`mvn -o -pl <module> install -am`** is how you install a library you are iterating on; naming the
  modules is an optimisation, not a requirement, because a full install is already safe.

### When you are tempted to depend on one

The impulse is usually right about the *code* and wrong about the *boundary*. Two things are genuinely
being asked for, and they have different answers:

- **"I need this reusable type."** Then it was never project-specific. Promote it: move it into a
  JCodeBuddy library module, and have both the `devrig` and the new consumer
  depend on that. The precedent is the generator SPI — `CodeGenerator`, `CodeContext`, `CodeContextImpl`,
  `TypeResolver`, `TypeDefinition` — promoted out of `devrig` when `java-watch-agent` turned out
  to need it: five leaf types became a library of their own, and the dependency became legal. **Its next move
  is the second half of the precedent, and the more useful one:** when the engine arrived ([DEC-037](doc-hipster-entity/architecture/decisions/DEC-037.md)),
  the same five types moved again — into `jcodebuddy-core`, as `hr.hrg.jcodebuddy.engine.codegen` and
  `hr.hrg.jcodebuddy.engine.query` (step 3.0i, 2026-10-03) — because *where* a promoted type lives is still a
  question, and the honest answer is the module that can implement it: the SPI could not be implemented
  anywhere its own class index was not, and the watcher that forced the split no longer implements it at all.
  A promotion is the right first answer; it is not a promise that the type has found its home.
- **"I need this project's specific behaviour."** Then it is not reusable and must not be depended on. If
  a JCodeBuddy tool genuinely needs to know how *a* project generates code, the right shape is for the
  project to hand the tool an implementation of a published interface — an SPI boundary — rather than for
  the tool to reach into the project's assistant.

**Never resolve this by adding a dependency and moving on**, and never by installing the module so the
dependency can be satisfied. Those two moves conceal each other, which is precisely how the rule was
broken here: `java-watch-agent` depended on `devrig`, and the dependency was only
satisfiable because the artifact was being installed. Either one alone would have been caught.

### Where this comes from

- [`devrig/README.md`](devrig/README.md) — the module's own statement of what it
  is and is not.
- [`jcodebuddy/jcodebuddy-core/pom.xml`](jcodebuddy/jcodebuddy-core/pom.xml) — the engine, and since step
  3.0i the home of the five promoted types; the SPI's own POM was where the promotion's reasoning was written,
  and it is in `git log` with the module it belonged to.
- [`doc/architecture/decisions-watch/DEC-W003.md`](doc/architecture/decisions-watch/DEC-W003.md) —
  the decision record. It covers the *runtime dependency* half of the rule; this section adds the
  *publishing* half, which no decision record stated and which was therefore the half that failed.

## 2. Other rules you are expected to follow

- **The IntelliJ incremental compiler never invokes Maven, and never asks a build tool for a classpath.** Its
  classpath is the IDE's imported Maven module model (`CompilerModuleExtension` order entries, read per module),
  plus the reactor's own output directories. This is a hard rule for `webview/webview-intellij-incremental`: no
  `ProcessBuilder` starting `mvn`, no `dependency:build-classpath`, no "refresh the classpath by running Maven" — not
  at startup, not on refresh, not in `Diagnose`. Three measurements are why, recorded here so the idea is not
  revisited:
  - **It is slow exactly where it hurts.** One Maven invocation per module is seconds each, on every project open, to
    answer a question the IDE already answered in memory. The compiler's own goal is a clean rebuild in single-digit
    seconds and an incremental pass in tens of milliseconds; a classpath lookup that costs more than the compile
    defeats it.
  - **It can be *wrong* where the IDE is right.** On a project (2026-12-08), IntelliJ's imported module model
    resolved `jackson-databind:2.15.2`, the version the reactor build from `modules_parent` compiles against, while
    `mvn -f <module>/pom.xml dependency:build-classpath` resolved **2.22.4** — an installed sibling snapshot's pom
    won — and the compiler then reported `The method mappingException(String) is undefined for the type
    DeserializationContext`, which Maven never shows. The failure was in the lookup, not in the project.
  - **A cache does not fix either half.** The stale-answer variant is the same bug with a delay: a cached classpath
    outlives the pom it came from and silently compiles against a library generation the build no longer uses.
  When a classpath seems wrong, the fix is to correct the IDE import or the project's poms — never to shell out to
  Maven from the plugin. `Diagnose` may read pom files, but spawning Maven is forbidden there too.

- **The folder-watching facility is the separate `core` checkout at `D:/wrk/core`, and `java-watch*` is frozen;
  JCodeBuddy's own modules no longer depend on it (2026-10-31).** This checkout does not own that machinery: it
  depends on `D:/wrk/core`, whose
  `CORE.md` names the building blocks — [`gitignore`](https://github.com/hrgdavor/gitignore),
  [`WyHash`](https://github.com/hrgdavor/wyhash), [`fs-meta`](https://github.com/hrgdavor/fs-meta) and
  [`socutil`](https://github.com/hrgdavor/socutil). The measured inventory and standalone steps are in
  [`plans/java-watch-to-fs-meta.md`](plans/java-watch-to-fs-meta.md). Five consequences bind this repository:
  - **`java-watch*` is frozen for changes — a live step needing it is not an exception.** Do not add features to
    it, refactor it, or extend it to solve a JCodeBuddy need. **A step that appears to need a `java-watch*` change
    is the signal to move that need to `fs-meta`** (or to a JCodeBuddy adapter over `fs-meta`), and to record the
    move; it is not a reason to edit the frozen group. If the need cannot be moved, stop and record the conflict
    rather than changing `java-watch*`. The JCodeBuddy modules have moved off `java-watch*`; new watching work
    goes to `core`, not into the frozen group.
  - **The intended watcher is `fs-meta`'s Zig daemon, and tools talk to it over a Unix socket.** One long-lived
    `fsmeta daemon` serves each watched root on its own socket; multiple tools subscribe to the live change stream
    instead of each running a watcher. The Zig engine is the intended implementation because one native watch loop,
    scan, hash and batch stream shared by several active Java, Bun and editor processes is the lightest and fastest
    arrangement. The Java/Bun ports are readers/clients, not watchers. **W7b (2026-11-06) cut
    `WatchedRegeneration` over to the daemon socket, W7c moved `ProjectWatcher` onto the promoted
    `jcodebuddy-watch` client and retired `FileWatch`, and `webviewd`'s SSE stream now requires the daemon
    as well.** No JCodeBuddy production code starts a `WatchService`. **Design B (2026-11-07) moved
    `EntityBuildState` to a daemon-generation marker too:** the daemon root is the project root, a module's
    cache filters the subscription to its source-root subfolder, and
    `<module>/.jcodebuddy/cache/entity-build/run.json` records the last successful generation. No production
    JCodeBuddy code publishes an `fs-meta` trio; the Java `FsMetaWriter` remains a test/tool writer only.
  - **The direction is `gitignore`/`wildmatch`, not globs.** `core` records that `gitignore` covers what globs
    were used for; that is the same rule as DEC-051 and the `glob` bullet below. **Globs are to be purged**, and
    no new glob dialect, dependency or call site is accepted here.
  - **`WyHash` and `fs-meta` are the shared watching/incremental primitives.** `core` provides WyHash for content
    hashing and `fs-meta` for reliable change tracking (content hash, batching, and cooperation with git so a large
    git operation does not produce many batches). They exist so multiple tools can share **combinable file
    watching and optimized incremental builds** instead of each tool carrying its own change-tracking logic; use
    them rather than inventing another tracker.
  - **The existing standalone-package permission is how this repository consumes them.** `hr.hrg:fs-meta` and
    `hr.hrg:wyhash` are not packages in this checkout (see the `java-watch*` bullet below); the `wyhash` project
    and `fs-meta` are their checkouts. Consume the artifacts or the checkout — never a copy. **The `fs-meta`
    checkout is a sibling of this checkout (`../fs-meta`), not inside it:** a daemon root that serves this
    repository must not contain the watcher's own `zig-out/` and `.zig-cache/`, and tooling resolves the `fsmeta`
    binary as `FSMETA_BIN`, then `../fs-meta/zig-out/bin/fsmeta`, then `fsmeta` on `PATH` — never a
    machine-specific default. Where the checkout currently sits does not change daemon discovery: the compiler
    asks `roots.json` for a daemon serving the **project root**, not for a tool path.
  - **Local links are temporary; the end goal of that work is a properly published artifact.** A `link:` specifier
    (the root `package.json`'s `wyhash`) or a local `mvn install` from a checkout exists only while dependent
    modules are actively developed and tested against changes that are not yet published — it is never the state
    of record, and the end goal of each such work is to finalize with properly published artifacts: a consumer
    names the published version (`@hrg/wyhash` on npm, `hr.hrg:wyhash` and `hr.hrg:fs-meta` on Maven Central),
    and the link or the local install comes out. Machine-specific paths — where a checkout sits, which junction
    points where — stay out of committed files; a comment recording them goes stale the moment the checkout moves.

- **`glob` is abandoned and strictly not supported; `wildmatch` is the only wildcard syntax.** The ecosystem rule, as
  given: wildcard file matching uses git's `wildmatch` semantics as implemented by the `gitignore` project
  (DEC-051), in `jcodebuddy` as well as in `fs-meta` and `gitignore`. No glob dialect — braces, extglob, PCRE — is
  accepted anywhere; a pattern that looks like one is read by `wildmatch`'s rules. `java-watch*` predates the decision;
  because it is frozen, its remaining glob call sites are purged as the move to `core` retires them, not by new work
  there.

Most of these come from existing project files and are recorded here as a
reminder with pointers rather than as new policy; the `proto/` rule is the
canonical statement of a boundary that has no other home.

- **Modular multi-module Maven layout.** A `devrig`
  module orchestrates dev-time codegen; the runtime app modules
  depend on released JCodeBuddy libraries, never on
  `devrig`. See [`README.md`](README.md).
- **One folder per domain; each entity/aggregate gets its own subpackage.** JCodeBuddy and hipster-entity
  prefer a module root that groups **domain subpackages**, each holding one entity/aggregate and everything
  that belongs to it: the entity definition, `@View` interfaces, the generated `_` metadata and JDBC
  adapters/binders, repositories, services, controllers, mappers and whatever else belongs to that aggregate.
  The application-wide classes live in an **application subpackage** of the same domain. For example, the chat
  module uses `demo.chat.chatmessage` (ChatMessage and its view/adapters/repository/service),
  `demo.chat.chatroom` (ChatRoom and its view/adapters), and `demo.chat.chatapp` (ChatAppDb, ChatAppStore,
  ChatAppService, ChatAppModule, CtxChatApp, ChatAppServer). **A completely flat domain package is not
  acceptable, ever.** Do not split an aggregate into layer subpackages (`entity/`, `ioc/`, `store/`,
  `controller/`, `mapper/`): that is the shape the convention rejects. Subfolders inside an aggregate package
  may be allowed later by an explicit decision; they are not allowed now. Application-level bootstrap and
  cross-domain wiring may sit in the application subpackage. The existing
  `hipster-entity/hipster-entity-example` fixture predates the convention and is called out in
  [`hipster-entity/AGENTS.md`](hipster-entity/AGENTS.md); do not use it as the template for new domains.
- **IoC context names are `CtxSomething`.** Every `@HipsterContext` interface is named
  `Ctx<Something>` — `CtxMain`, `CtxChatApp` — and the generator writes
  `Ctx<Something>Impl` (`CtxChatAppImpl`). The module interface is
  `<Something>Module` (`ChatAppModule`), not a context. Do not name a context
  `AppContext`, `ChatContext` or `<Domain>Context`: the `Ctx` prefix is the marker
  that separates a context from a domain entity or an application class. The
  playground follows this (`CtxApp`, `CtxChatApp`); the older test fixtures in
  `hipster-ioc/hipster-ioc-tooling` are legacy and are migrated when touched — see
  [`hipster-ioc/AGENTS.md`](hipster-ioc/AGENTS.md).
- **The Maven build cache is on, and it is never turned off — in no circumstances.** `.mvn/extensions.xml` loads
  `maven-build-cache-extension` for every Maven invocation here, **including the recorded gate** (`scripts/lib/gate.js`
  keeps it on and says so; a comment in `extensions.xml` claimed the opposite and was wrong). It **checksums a module
  together with all of its dependencies**, and a change anywhere in that closure — one letter in any file the module
  reads — invalidates the entry for the whole module *and every module downstream of it*, so those are rebuilt and
  retested. It is **whole-module, never per-file or per-class**: a module's cached classes are never mixed with changed
  ones. Disabling it throws away what makes iteration fast (a fully cached run of the recorded module set: seconds
  against ~13 minutes) and it is **not a knob for a slow build**: a slow build is a checksum question, answered by the
  next bullet.
- **Anything a build depends on that Maven cannot see must be added to the cache's inputs — deliberately, and after
  inspection.** When a build step reads something outside a module — a Bun script under `scripts/`, a shared vector
  file, a document a test asserts against — Maven does not know it exists, so a change to it is **invisible** and the
  cache will answer with outputs that never saw it. That is not a reason to turn the cache off; it is a reason to
  **inspect the dependency carefully and integrate it**: add the path to `input/global/includes` in
  `.mvn/maven-build-cache-config.xml` when every module depends on it, or to that module's `input/project/includes` when
  only one does. The list there is deliberately broad today — `scripts/**` is a global include, so **any** change under
  `scripts/` invalidates **every** module (measured 2026-10-06: a change to a Markdown-only tool recompiled the
  smallest module in 18.2s, where a cache restore is about a second) — and narrowing it is a judgement to make
  **carefully**, because a path left out is a cache entry that silently answers for a change it never saw. The entries
  live in `~/.m2/build-cache`, per machine, and deleting them is always safe. Two measured caveats are in
  [`doc/AGENTS.md`](doc/AGENTS.md): a command-line `-Dtest=` filter is **not** part of the checksum, so a narrowed run
  must withhold the *save* (`-Dmaven.build.cache.skipSave=true`) rather than the cache; and a run that produces nothing
  (`validate`) must not populate it.
- **The `plan/` folder is reserved for the active plan — sometimes.** `plan/` (singular — e.g. `plan/plan.md`) holds
  the plan currently in flight, so a session picking the work up knows where to look; it is the working copy, not the
  archive. The archive is `plans/` (plural), which keeps every plan, finished and in flight alike, indexed by
  [`plans/README.md`](plans/README.md). A plan occupies `plan/` only while it is being actively worked on and moves
  back into `plans/` when it is done — so the reservation is "sometimes", an empty `plan/` is the normal state, and
  the two directories are not synonyms.
- **Test only what you changed; the full suite and the full gate are on request — in every scope, not just
  `hipster-entity/`.** This is the maintainer's rule of 2026-12-28, and it generalises the
  `### Testing hipster-entity` subsection below to the whole repository. After a change, run the tests that
  cover it — the affected classes narrowed with `-Dtest=<Class>` (with `-Dmaven.build.cache.skipSave=true` per
  the build-cache bullet above, since a `-Dtest` filter is not part of the checksum) — and iterate on those.
  **Do not re-run a module's full suite or the reactor gate as a verification habit, and do not run it "just to
  be sure" after a targeted run is green**: a change's blast radius is the set of tests you name, not the set
  of tests the machine can run. A full suite is run only when the user explicitly asks for it in the current
  turn ("run the gate", "run the full suite"); a plan step, a CHANGELOG entry, or a document that names the
  full suite is **not** a request. Report honestly which tests ran and that the full suite was not run; never
  say "gate green" unless the gate actually ran. The hipster-entity subsection keeps that scope's tooling
  (`test-affected.js`, the fast lane); this rule binds every scope, `merge-syntax/` and `webview/` included.

### Testing hipster-entity: affected tests by default, the full suite on request

While working on `hipster-entity/` (and supporting changes whose blast radius is confined to it), the default
test loop is **incremental and affected**, not the full gate. This is the maintainer's rule of 2026-11-05 and it
supersedes the "iterate fast, then verify with the gate" habit **for this scope**.

- **Default loop:** run `bun scripts/test-affected.js`. It landed in T4 of [the incremental-test plan](plans/incremental-test-selection.md) on 2026-11-06: it selects the unit tests the changed files reach and runs only those through `mvn-fast --fast`, and an unchanged tree is a **no-op** that starts no Maven. Use `--all-unit` for the whole unit lane and `--explain` to see the chain. When the selector cannot help — a non-unit test, a generator/compiler change, or a shared build file — run `bun scripts/mvn-fast.js --fast`, narrowed with `--tests <Class>` when a known class is touched. Use `bun scripts/test-cost.js --module hipster-entity-tooling` to choose what to run.
- **The full suite is on request only.** `bun scripts/mvn-jdk25.js` is not run speculatively. Run it only when the user explicitly asks for the full suite or "the gate" in the current turn. **A plan step's gate that names the full suite is not itself a request**: run the affected/targeted tests, record the full gate as **not run, on demand**, and say so in the result. When the user asks, run it and record the result.
- **A generator or compiler change still gets its own tests.** The affected-unit selector is not a substitute for a generator pass; run the relevant `@Tag("generator")` / `@Tag("compiler")` classes with `--tests` (or the fast lane if the change is broad). The point is to avoid the full 18-module suite, not to avoid test evidence.
- **Report honestly.** Name the tests that ran and state that the full suite was not run. Never say "gate green" unless `bun scripts/mvn-jdk25.js` actually ran.
- **No watcher.** `test-affected` is one-shot; do not start a watch loop. Watch mode remains postponed.
- **Scope.** This changes the default for hipster-entity work. A change to a shared build, gate or test-selection file still uses the affected/targeted suite by default; the full suite stays an on-demand action. A release or merge request that explicitly asks for the full suite is the normal moment to run it.

- **`proto/` holds driver projects, and it is not part of this
  repository.** It exists because JCodeBuddy is under heavy
  development and is driven through **real projects**. A driver
  project is a working codebase whose build, codegen and IDE
  experience are exercised while JCodeBuddy changes, and it is a
  **consumer** of JCodeBuddy. The whole directory is gitignored with no exceptions, so none of it is
  versioned here; [`proto/AGENTS.md`](proto/AGENTS.md) and [`proto/README.md`](proto/README.md) are the
  local guidance for the area. Its rules:
  - **Each project under `proto/` is its own git repository** — its own history, remote and
    `.gitignore`. **Never `git add -f` anything under `proto/`**: a forced add copies another
    repository's sources into this one's history, where they stay. Do not make `proto/` a submodule
    either.
  - **A driver project is never part of this reactor.** It declares
    its own coordinates, parent and version (never
    `jcodebuddy-parent`), and it is never added to the root POM's
    `<modules>`. It depends on JCodeBuddy the way any outside
    consumer would — a released artifact, or a local install — and
    no command in [`README.md`](README.md)'s table builds, tests or
    generates anything under `proto/`. A broken driver project must
    never block a JCodeBuddy change.
  - **Everything else in this file still binds the projects there.**
    A driver project's own sources are committed Java the IDE can
    navigate (§ 1), its derived output goes in **its own**
    `.jcodebuddy/`, and its generated `.java` stays under its
    `src/main/java` (DEC-026). Note the limits of the guard:
    `GeneratorGuardTest` walks this repository three levels deep, so
    it covers `proto/<project>/.jcodebuddy/` but **not** a project
    nested deeper, which must keep the rule on its own.
  - When you write documentation for a driver project, refer to this
    repository's decisions and modules **by name** (DEC-019,
    `devrig`, `hipster-entity`, …) rather than by
    relative link, because this checkout is not part of that project.
  - A project that is **not** meant to become its own repository does
    not belong under `proto/`: put it in the owning module's
    `src/test`, or in the repository's `.tmp/` scratch space (never
    `target/`, which `clean` deletes). The full rules —
    tracking policy, adding a project, verified checks — are in
    [`proto/README.md`](proto/README.md).
- **Cooperative codegen, not annotation processing.** Prefer
  generating committed source that coexists with hand-written
  code, rather than a processor that only runs at compile time.
  See [`doc-hipster-entity/brainstorm/dec-009-source-visible-generation-strategy.md`](doc-hipster-entity/brainstorm/dec-009-source-visible-generation-strategy.md).
- **OpenRewrite LST for Java source.** Read, write, and query Java
  source through OpenRewrite's Lossless Semantic Tree
  (`org.openrewrite.java.tree.J`), so generated code and queried
  code share one representation and no second parser is added to the
  build. Which operation lives where:
  - **reading** — `SourceReader.read(Path)` / `readText(String)`.
    The `Read` it returns carries **two** channels: `readable()` is
    the verdict, and `problemsIn(...)` is the parser's own detail.
    Trust the verdict — the detail is often empty even for a file
    javac rejects, because a file javac *recovers* from is **not** a
    readable file (F-34). "A parse produced a result" is never the
    test.
  - **positions** — from javac (`com.sun.source`), never from the
    tree, which has none at all. `JavaSyntaxCheck` owns the line
    map; the typed queries over it are `TreeQueries.lineOf`,
    `declarationLineOf`, `methodLineOf`, `annotationLineOf` and
    `memberLineOf`.
  - **traversal, kinds, annotations and type text** — `TreeQueries`.
    Read its javadoc before porting a query: one
    `J.ClassDeclaration` covers five kinds, an interface's `extends`
    clause is held in `getImplements()`, and an empty parameter list
    is a single `J.Empty`.
  - **writing** — generators **splice into text** (`SourceSplicer`,
    the single one, in `jcodebuddy-core`'s `engine.source`; step 3.0n collapsed the second copy)
    rather than reprinting a tree, because reprinting reformats the
    hand-written code around the change. The tree is read for its
    shape and then discarded.
  The guide is
  [`doc_knowledge/code.graph.md`](doc_knowledge/code.graph.md), and
  the decision behind it is
  [`DEC-030`](doc-hipster-entity/architecture/decisions/DEC-030-openrewrite-source-representation.md).
- **Memory and off-heap work go through `metadata-arena`.** Use
  `Arena` / `LongToLongsIndex` / mmap formats from that module
  rather than inventing your own. See
  [`jcodebuddy/metadata-arena/README.md`](jcodebuddy/metadata-arena/README.md).
- **Scripts and tests are Bun JavaScript — never PowerShell, never
  shell.** Anything an agent writes to *run* or *check* something is
  a `.js` file with a `#!/usr/bin/env bun` header, run as
  `bun run <path>` (or `bun <path>`), and it must work on Windows,
  macOS and Linux without a shell-specific wrapper. Concretely:
  - **Do not create `.ps1`, `.bat`, `.cmd`, `.sh` or `.fish`
    files** for tooling, fixtures, test harnesses, spikes,
    verification scripts or "just this once" helpers — a
    PowerShell script is not acceptable as the only way to run a
    check, because it pins the work to Windows and to an execution
    policy that blocks unsigned scripts by default.
  - **Tests use the runtime's own runner and APIs** — `bun test`,
    `node:test`, or a plain script that exits non-zero on failure —
    and compare with `node:assert`, not with shell string
    matching. A test that only "looks right" in a terminal is not a
    test; print explicit `ok`/`FAIL` lines and a final count, the
    way `webview/kit/examples/webview-client.test.mjs` and
    `webview/webview-vscode/src/test/BridgePolicy.test.js` do.
  - **Java build steps are still Maven and Gradle** (`mvnd`,
    `gradlew`); the rule is about the scripts *around* them. Where
    a JDK must be pinned, read `JAVA_HOME` in the script and fail
    with an actionable message rather than assuming a shell.
    Concretely: this repository's gate compiles at **release 25**,
    so every class file under `target/` is Java 25 bytecode (class
    file version 69.0), while `JAVA_HOME` or `PATH` on a given
    machine may hold an older JDK — a stock Windows box here has
    `JAVA_HOME` on JDK 21 and a JDK 8 `java` first on `PATH`. A
    script that compiles or runs repository Java must resolve its
    JDK from `JAVA_HOME`, **check that major version against the
    release the gate compiles at**, and stop with a message naming
    the fix rather than producing a wall of errors; see
    `checkJdkVersion` in `scripts/run-jmh.js` for the shape.
    Recognise the mismatch by its symptom instead of debugging it:
    `class file has wrong version 69.0, should be 65.0`, usually
    followed by hundreds of `cannot find symbol` errors in
    generated sources (for example JMH `_jmhTest` / `_jmhType`
    files). That is a toolchain-version problem, not a codegen bug,
    and the fix is never to edit the generated code.
  - **Check the environment before debugging a tool.** When a
    build, benchmark or script fails in a way that looks like a
    code problem, print the facts that decide it first —
    `JAVA_HOME`, `java`/`javac` on `PATH` and their versions, and
    the command's own output — before reading source. An agent that
    spends a long stretch investigating a failure whose cause was a
    stale environment variable has spent the user's time on the
    wrong artifact. One command that prints the versions is worth
    more than a dozen hypotheses.
  - **On Windows a redirect is not a byte pipe, and UTF-16 is where that shows.** `>`, `Out-File` and
    `Set-Content` **re-encode** what they write — under Windows PowerShell as UTF-16LE with a BOM — so
    `git show HEAD:file.js > file.js` produces a file with a NUL byte after every character. Everything
    downstream then misnames the cause: `node` reports `SyntaxError: Invalid or unexpected token` on line 1 of
    a file that is perfectly valid, a `git diff` shows the whole file rewritten, and `git commit -F -` fed from
    a here-string answers *"Aborting commit due to empty commit message"*. Those are three faces of the same
    encoding mistake — not a problem with the file, the diff or git. What to do instead:
    - **Read and write file bytes with .NET, not through a redirect**:
      `[System.IO.File]::WriteAllText($path, $text, [System.Text.UTF8Encoding]::new($false))` and
      `[System.IO.File]::ReadAllText($path)`. A redirect also rewrites line endings and appends a final
      newline, which is its own diff. Better still, do the work in a Bun script — what this rule asks for
      anyway — where `node:fs` is UTF-8 and neither trap exists.
    - **A console that prints mojibake is a display artifact, not a corrupt file.** A UTF-8 em dash shown as
      `â€”` means the console re-encoded the bytes in order to show them; the bytes on disk are fine. Confirm
      with a UTF-8 read *before* believing a file is mangled, and **never repair it by rewriting the bytes** —
      that is how a correct file becomes a broken one.
    - **When a command's *options* are missing, print the shell version.** `Get-Content -AsByteStream` exists
      only in PowerShell 6+; under Windows PowerShell it is `-Encoding Byte`, and
      `Get-Content : A parameter cannot be found` is the shell reporting its version rather than a statement
      about the file. `$PSVersionTable.PSVersion` settles it in one command.
  - **The wrappers that predated this rule have been converted.** `scripts/mvn-jdk25.cmd`,
    `scripts/mvn-jdk25.sh`, `scripts/gen.cmd`, `scripts/run-demo.cmd` and `scripts/entity-html.cmd`
    are now `scripts/mvn-jdk25.js`, `scripts/gen.js`, `scripts/run-demo.js` and the existing
    `scripts/entity-html/index.js`; `GateContractTest` fails the build if a `.cmd`, `.bat`, `.sh` or
    `.ps1` appears under `scripts/` again. `webview/webview-jetbrains/gradlew.bat` stays: it is
    generated by Gradle itself and is how Gradle's own wrapper is invoked.
  - The reason is the same as rule §1's: what an agent commits must
    be runnable and reviewable by whoever reads the repository next,
    on whatever machine they have. A script that only runs in one
    shell on one OS is invisible wiring for the *workflow*.
- **One recorded exception to `scripts/`'s dependency-free rule (2026-10-11): a `scripts/` tool may import
  `@hrg/inject-examples` when what it checks *is* a marker or a section.** That package is the **reference
  implementation of section searching**, so an internal implementation of the same grammar is a second
  spelling that drifts — and the reference wins every disagreement: a section-matching or marker-recognition
  behaviour that differs between an internal implementation and `@hrg/inject-examples` is a bug in the
  internal one. Two tools use it today: `scripts/webview-location` reads the reference parser
  (`lib/section.mjs`'s `parseSelectors`) for the grammar of a link's fragment — a path, its trailing scope segment, a
  line range with its columns — keeping only the classification this repository's contract adds and the `.json` key
  path that JSON's own lack of comments forces; and
  `scripts/check-resolver-docs.js` asks it what a marker is (`parseMarker`, `findMarkers`), where the fenced
  blocks are (`fenceRanges`) and what a region directive is (`regionDirective`) instead of carrying a regex
  that silently disagreed with it. The Java half of the same contract (`webview-core`'s `LocationFragment`)
  asks the same implementation's Java port (`hr.hrg.inject:inject-examples`) — `SectionReference.parse` reads the
  whole reference, an explicit `L42`/`L42-L58` position included, so neither language carries an `L<line>` regex of
  its own (2026-10-13) — so the two languages cannot spell a reference differently. **The exception is narrow and stays narrow**: no `package.json` of its own,
  no `node_modules` under `scripts/`, no bundler, no CDN and no network at view time — these tools use the
  repository's root dependency set, exactly as the root `package.json`'s own tooling does.
  **`scripts/webview-location` needs `@hrg/inject-examples` 1.1.0** — the version that first ships
  `lib/section.mjs`, where the registry still has 1.0.1 — so that subpath is satisfied from a local build of
  the package (`npm pack`, then `npm install --no-save --no-package-lock <tarball>`) until it is published,
  the same posture the Java matcher is consumed in from `~/.m2` until it reaches Maven Central.
  `scripts/check-resolver-docs.js` uses only the package root, which 1.0.1 already exports, so it has no such
  dependency. Delete the local install and move the range when the package is published.
- **A JavaScript utility that does a lot of work reports its duration as the last line it prints** — through
  [`scripts/lib/timing.js`](scripts/lib/timing.js), so no two tools invent a format: `links checked in 294ms
  (272 files)`, not a bare number and not silence. The reason is the file walker's reason
  ([DEC-044](doc-hipster-entity/architecture/decisions/DEC-044.md)): a tool whose cost is invisible cannot be
  noticed getting slower, and `time` is a shell builtin — precisely the platform-specific wiring this section
  rejects. It also makes a run cost a number a report can quote instead of an impression.
- **A utility that walks files uses [`scripts/lib/file-walk/`](scripts/lib/file-walk/README.md), never its own
  list of directories to skip.** `.gitignore` is the definition of what is not ours, read per directory, and an
  ignored directory is not entered — which is both git's rule and where the speed comes from. A hand-written
  skip list is a promise somebody has to remember to keep, and its failure is a silent slowdown rather than a
  wrong answer: `check-repo-links.mjs` read every Java source, resource and archive in a 25,293-file checkout to
  find 272 Markdown files, and now reads those in 294ms. DEC-044 records the decision, the measurements, and
  the deliberate choice not to port it to Java (the watcher) until something needs it.
- **Agent scratch goes in `.tmp/` at the repository root — the one
  temp folder a short cleanup does not take.** The recorded gate runs
  `mvn clean` on every invocation, so scratch written under a module's
  `target/` (or the root `target/`) is deleted by the very command that
  verifies the work it enabled — observed here: a script that would
  have ticked a progress row was gone before it could run, because an
  earlier gate invocation had already removed it. `.tmp/` survives
  `clean`, and being gitignored it also cannot be swallowed by a
  `git add -A` (the other half of the same hazard: untracked scratch
  was once committed that way). What belongs there: run-once scripts,
  probes, generated diffs, scratch output, a file you are about to
  move. What does not: anything a reader needs, which goes in the tree
  (a *script* under `scripts/`, as Bun JavaScript — never a shell
  wrapper), and anything that must be reviewed, which is committed.
  It is durable against `clean`, **not** against a clone: nothing in
  `.tmp/` is committed or required, so a build, test or check that
  needs a file there in order to pass is broken rather than convenient.
- **Markdown tables are normalised with `md-fix-tables` — run it where it is, and say so where it is not.**
  After writing or editing a Markdown document, run the tool once for each file that changed:

  `md-fix-tables path/to/document.md`

  It takes **exactly one argument** — the path to a `.md` file — and **edits that file in place**. There is no
  dry run and nothing on stdout to read, so a document you care about goes through `git diff` like any other
  edit. What it does is pad every cell to its column's width, so a table is readable **in the Markdown source**
  and not only when rendered — which is what a reviewer (human or agent) reading a diff actually sees.

  **A missing `md-fix-tables` is not a show-stopper.** This is one developer's tool on one developer's machine,
  so its absence is far more likely to be a non-issue than a problem to solve. **Do not stop the work, do not
  install anything unasked, and do not reach for another formatter**: write the document, **say in your output
  that the tables were left unaligned because the tool was missing**, and carry on. Two things remain true
  while it is absent: the document is still correct — a Markdown table is valid at any padding — and
  **hand-aligning is not the substitute**. This repository has the scar for that one: a row's escaped `\|` had
  padding inserted *inside* the escape, which silently added a column to the table.

  **For anything more than a file or two, use the sweep: `bun scripts/fix-markdown-tables.js`** (add `--check`
  to see what it would do, and to prove a run is idempotent). It invokes the tool **once per tracked Markdown
  file** and then **proves the run was table formatting and nothing else**: every changed line must be a table
  row, every row's cells must be unchanged, fenced lines must be untouched, and each line must come back with
  its own ending (133 tracked documents are checked out CRLF, 128 LF, two mixed). A file that fails the check is
  left untouched and named. Same rule, with the checking a sweep needs and a single document does not — and if
  the tool is missing it says so and **exits 0**: a note, not a failure, so a missing tool never fails a run.
  That puts the weight on its **output** rather than its exit code: a run whose output says the tool was missing
  checked nothing, and must not be read as "the tree is aligned".

  Five things it must not do, and the reason the sweep checks rather than trusts — **four were found by running
  it over this repository on 2026-10-03 and fixed in the tool's 1.1.0, the fifth in 1.2.0**:

  - **Rewrite a `|`-bearing line inside a fenced code block.** It did: a flow diagram's `|` shaft came back as
    `|  |`, a directory tree's pointer shafts were re-padded out of alignment under their `^` markers, and a Java
    `||` continuation line became `|     | resolution.getExplanation().contains("both"), |` — operator and
    indentation gone, the sample no longer Java. Fences are skipped whole now.
  - **Change a table row's line ending.** It wrote LF on every row it rewrote, so a CRLF document came back
    mixed *within itself*. Every line keeps its own ending now, row by row.
  - **Move an indented table to column 0.** It did, and that ends the list item a nested table belongs to: two
    documents here were pulled apart that way and repaired by
    [`scripts/restore-table-indent.js`](scripts/restore-table-indent.js). A row is re-emitted at its block's own
    indentation now.
  - **Widen a table to fit a row with too many cells.** One unescaped `|` inside a cell — a code span holding
    one, say — used to add a column to the whole table, which is not what a renderer does with the excess. The
    header and delimiter rows declare the columns now, as GFM does, and the excess cells stay in their row,
    unpadded and never dropped.
  - **Treat an indented code block as a table.** A run of lines four spaces or more past whatever list item
    contains them, beginning after a blank line, is CommonMark's indented code block, so a sample that *shows* a
    table is a code sample rather than a table. The measurement is what keeps a nested table a table: `- x` puts
    the item's content at column 2, so four spaces under it is the item's own indentation 2 and is still
    formatted, while six is a code block inside the item. A line indented four spaces with **no** blank line
    before it is a paragraph continuation rather than code, and is read as a table row like any other.

  So the rule is not "run it and trust it": after any run, **every changed line must be a table line**. The tool
  keeps that promise on its own now — but the check is what proved it did not, and it costs one command to keep.
- **JCodeBuddy output goes in the module's `.jcodebuddy/`.** A
  `.jcodebuddy/` directory means "this module applies
  `devrig`" — it is per-module, never a repository-wide
  default, and a module without one must not be given one. **Only `conf/`,
  `README.md` and `.gitignore` are tracked by default.** `conf/` is committed
  configuration; everything else is derived, machine-written or scratch and is
  ignored: `metadata/`, `index/`, `cache/`, `ipc/`, `agent-state/`, `webview/`,
  `app/`, `chat/`, `merge-history/`, `reports/`, `context/`, and whatever a tool
  adds next. **`cache/` and `ipc/` are never committed** — they are caches,
  sockets, queues and per-run state. `webview/` is equally host state (port,
  token, undo journal), and `chat/` is a local database. A project may opt a
  human-authored subtree (`context/`, reviewed `reports/`) in with a `!` rule,
  re-including the directory before its contents and keeping the rule narrow
  enough not to carry generated `.java` or binaries. The palette is deliberately
  open: a tool has to be listed to be *tracked*, not to be ignored. **Generated
  `.java` does not go there** — it stays under `src/main/java` per rule §1. See
  [`doc-hipster-entity/architecture/decisions/DEC-026.md`](doc-hipster-entity/architecture/decisions/DEC-026.md),
  [`doc-hipster-entity/user/jcodebuddy-directory.md`](doc-hipster-entity/user/jcodebuddy-directory.md)
  and [`hipster-entity/hipster-entity-example/.jcodebuddy/README.md`](hipster-entity/hipster-entity-example/.jcodebuddy/README.md).
- **Host state is not configuration — never file a port, a pid or a token as config.**
  A webview host's local state (the port this checkout is on, the pin, the
  token a caller must present, a page's undo journal) goes in the served
  project's `.jcodebuddy/webview/`, which is ignored and per checkout, and
  **never** in `.jcodebuddy/conf/` nor in a `config` file in either scope. The
  difference is not stylistic: configuration is a *choice* that means the same
  thing to every contributor and survives a clone, while this is a *fact about
  one checkout on one machine*. A port **default** ("a fresh checkout asks for
  18882") is configuration and belongs to the project's `conf/`; the **current
  port** does not. That record **outlives the host** that wrote it — nothing
  deletes it on shutdown, because it is what the next start asks for and where
  the `sticky` pin lives — so a stopped host's record is normal, and "is a host
  there?" is always answered by probing the port, never by the file.
  See
  [`doc-hipster-entity/architecture/decisions/DEC-032.md`](doc-hipster-entity/architecture/decisions/DEC-032.md)
  and [`DEC-033.md`](doc-hipster-entity/architecture/decisions/DEC-033.md).
- **`~/.jcodebuddy/` is the other scope, and it holds configuration only — and never a port.**
  The name means "JCodeBuddy's directory", so there are exactly two scopes: the
  project's (above) and the user's, at the JDK's `user.home`. The user-home one
  is the machine-wide scope for a person's **global defaults** — never project
  output, caches, reports, host state, generated or committed artifacts, or a
  project's secrets; a **build must neither read nor create** it, and a missing
  `~/.jcodebuddy/` is the normal state. **A port is not a user default**: it
  names a socket for one served directory, so the user-home scope must carry no
  port setting at all — neither a default nor a current port. A port's
  resolution is explicit flag/IDE setting → the port this checkout is currently
  on (`.jcodebuddy/webview/host.json`) → the project's committed default
  (`.jcodebuddy/conf/webview.json`, optional) → the host's fallback, and it
  never reaches the user home. Precedence for everything else is explicit
  CLI/IDE setting → the project's `.jcodebuddy/` → `~/.jcodebuddy/config.json` →
  the built-in default, so a user-scope read is always `user.home`-anchored and
  **never** a directory walk (which would find a project's directory and call it
  the user's).
  See
  [`doc-hipster-entity/architecture/decisions/DEC-032.md`](doc-hipster-entity/architecture/decisions/DEC-032.md).
- **One serving host per project, and it publishes the port it actually took.**
  A webview host writes the port it bound into the served project's
  `.jcodebuddy/webview/host.json` and answers `/health` with `ide` and `project`
  as well as the older keys. When the port it asked for is taken it **probes**
  that port's `/health`: a host already serving **this** project means it opens
  no endpoint at all, anything else means it takes the next free port. The one
  exception is a **pinned** port — `"sticky": true` in that same `host.json`,
  set by a person or by `webviewd --sticky` — which must never be moved: if
  something else holds it the host opens nothing and reports an error. Never
  invent a second copy of that rule — it is `HostPortClaim` (Java) and
  `BridgePolicy.decidePort` / `decidePinnedPort` + `HostRegistration.claimPort`
  (TypeScript), with the shared vectors in
  `webview/conformance/bridge-decisions.json`. A project's port **default** is
  configuration and goes in the tracked `.jcodebuddy/conf/webview.json`
  (optional); the port the checkout is **currently on**, and its pin, are local
  state in `webview/host.json`. See
  [`doc-hipster-entity/architecture/decisions/DEC-033.md`](doc-hipster-entity/architecture/decisions/DEC-033.md)
  and [`webview/doc/webview-host-api.md`](webview/doc/webview-host-api.md) § 4a.
- **Any UI built must use the `jsx6` library, from a local checkout whose `AGENTS.md` is the
  authority.** The instruction, kept as given:

  > Any ui built must use jsx6 library, and to do so project root needs to use temporary folder
  > checkout <https://github.com/hrgdavor/jsx6> into temporary folder so you have a local copy. use git
  > to checkout so you can update it on demand and use latest version. then inspect agents.md from jsx6
  > root and use jsx6 for UI.

  Concretely: `git clone https://github.com/hrgdavor/jsx6 <dir>`, `git -C <dir> pull --ff-only` whenever
  you want the latest, then **read `<dir>/AGENTS.md` and follow it** — this file does not restate jsx6's
  guidance, exactly as jsx6's own `AGENTS.md` does not restate its sub-documents. That file is a router:
  for *using* the stack it points at `docs/stack/README.md` (setup, signals, the JSX/DOM contract, and the
  rules that fail silently), and its gate is `bun run check` inside the checkout. Default location
  `<repo>/.jsx6/` — a temporary folder that is **not** `target/`, because the recorded gate runs
  `clean package` and would delete a checkout there on every run, which is the same reason `.tmp/`
  exists for scratch (§ 2); `JCODEBUDDY_JSX6_DIR` overrides it.
  **Nothing about JCodeBuddy's UI may be written against a
  remembered version of jsx6** — the checkout you actually read is what counts, and it is updated on
  demand rather than pinned. Scheduled as steps 7.9–7.10 in [`plans/unified-plan.md`](plans/unified-plan.md).
  **Where this rule meets DEC-027 — resolved 2026-10-01, and it is a split, not an override.** A report
  page with **no UI or minimal UI** (a rendering plus show/hide of a few blocks, links, anchors) keeps the
  vanilla-JS rule: one self-contained file, no bundler, no `node_modules`, no CDN, no network at view
  time. An **interactive or advanced page** — navigation across a project's structure, per-item review or
  accept workflows, state beyond a document, anything expected to be improved further as UI — **must** be
  built with `jsx6` and **never** React / Svelte / Solid / Vue / Preact / Lit or another framework of that
  kind, and anything showing **relations or a diagram** with **`jsx6`/`nodditor`**. This is an
  **instruction, not a build-failing check** — a page's complexity is a judgement. Which
  page is which, and why the no-dependency clause does not bind the `jsx6` ones, is DEC-027's
  2026-10-01 amendment; the pages classified so far are listed in § 1's report bullet.
  **When `jsx6` or `nodditor` cannot do something a page needs, report it — never work around it
  silently and never reach for another library on the spot.** A minor gap is an improvement to be made in
  `jsx6`/`nodditor`; a critical gap is a decision about an additional library for that specific output,
  taken with the evidence and recorded as its own decision.

- **A UI must be usable standalone, and the webview is never a requirement for a tool.** The maintainer's rule,
  as given on 2026-10-04:

  > This UI must be usable standalone even without webview, the webview is not a requirement for many tools

  Concretely: a page a person opens to do one task must work as a plain `file://` document — no host running, no
  port, no server to start, nothing to install — and a webview integration is an **enhancement** on top of that,
  never the thing that makes the tool work. This is why the merge review page exports its decisions as a file and
  a CLI applies them instead of posting them to an endpoint (plan step 4.3, and the "one serving host per project"
  rule above, which that design also respects). **Recorded exception (2026-11-16): the entity browser is a
  served page.** Its source is `devrig/entity-browser/` (dev-time, checked in, never installed or
  deployed) and its standalone path is `bun devrig/entity-browser/src_build/serve.js` (a local
  loopback server for the built directory); the build writes the runnable page into
  `<link-base>/.jcodebuddy/metadata/browser/` (DEC-026's derived, ignored metadata subtree). The JetBrains
  plugin serves the same directory when the HTML is opened from the Project view. The maintainer's instruction is that a local server is acceptable and that a
  page must not be overcomplicated into one inlined `file://` document to avoid one; the rule's intent — no
  webview is required for a tool — still holds.

- **`java-watch*` is standalone — no Jackson, no OpenRewrite, nothing else from this workspace.** The rule, as
  given by the maintainer on 2026-10-02:

  > java-watch* must not know about jackson or openrewrite or anything else from this workspace

  A `watch/*` module therefore declares no dependency on a workspace artifact (`hr.hrg.jcodebuddy:*`,
  `hr.hrg.hipster:*`, any `jcodebuddy-*` / `hipster-*` / `metadata-*` / `jwa-*` artifactId), on Jackson or on
  OpenRewrite, and its sources import none of them. The shared build parent is not a dependency and is not
  covered. **A port the watcher needs must be the watcher's own**; an adapter that bridges it
  to a JCodeBuddy SPI belongs in a module that legitimately depends on both.

  **Frozen 2026-10-31 — see the `core` bullet above; the direction for a watching need is `fs-meta`, not a
  `java-watch*` change.** `java-watch*` is **frozen for changes**: no new features, no refactors, and no
  extending it to solve a JCodeBuddy need. **A live step needing it does not lift the freeze**: move the need to
  `fs-meta` (or a JCodeBuddy adapter over it) and record the move; if it cannot be moved, stop and record the
  conflict. `fs-meta` is the target because it owns reliable change tracking (content hash, batching, git
  cooperation), and `../fs-meta` (a sibling of this checkout, not inside it) is its checkout; a `watch/*` module may depend on it under the
  standalone-package permission below, and an adapter that bridges it to a JCodeBuddy SPI belongs in a module that
  legitimately depends on both.

  **The boundary is the `watch/` group, and moving a module into the right group is a fix too.** A module that
  needs Jackson, `jcodebuddy-builder` or another workspace artifact to do JCodeBuddy's work does not belong in
  `watch/`: `java-watch-agent` was exactly that — JCodeBuddy's code-action server, with an HTTP command server
  and a codegen-session audit — and on 2026-10-03 it moved to the `jcodebuddy` group and was renamed
  **`jcodebuddy-agent`** (module directory, artifactId and `<name>`; the package stays `hr.hrg.watch2.agent`),
  still consuming `java-watch-core`, which is the library that stays clean. **The `java-watch*` rules no longer
  apply to it**: it is a JCodeBuddy module, and the maintainer said so when the rename was agreed.

  `bun scripts/check-watch-standalone.js` enforces the rule for `watch/`, and plan step 3.0s is what made it
  pass: the original 17 violations went three ways — the SPI deleted from the agent (nothing used it but its own
  test, which also unblocked 3.0i), the sample's Jackson demo rewritten (its point was hot-reload, not the
  library), and the agent moved to the group it belongs to. A leak *inside* `watch/` is what the check is for.
  See [`DEC-038`](doc-hipster-entity/architecture/decisions/DEC-038.md)'s amendment.

  **Amendment, 2026-10-16 (maintainer): STANDALONE PACKAGES IN THIS CHECKOUT ARE NOT "THIS WORKSPACE" — the
  watcher may depend on them.** The rule forbids the JCodeBuddy and hipster families and their abstractions; it
  was never a rule about which directory a library happens to live in. Two projects are standalone by
  construction — their own group id, artifact id, version and **no parent** — and carry no workspace dependency
  of their own:

  - **`hr.hrg:fs-meta`** ([github.com/hrgdavor/fs-meta](https://github.com/hrgdavor/fs-meta)) — the file-system state
    trio a watcher maintains and every other tool reads. **Since 2026-10-23 it is not a package in this checkout**:
    the project has its own repository, as `wyhash` does, and is consumed as an artifact; `../fs-meta` (a
    sibling of this checkout) is its checkout. The watcher is the *writer* of that trio, so this is the dependency the rule would otherwise
    forbid by accident.
  - **`hr.hrg:wyhash`** — one hash, one definition, ports aligned by shared vectors;
    `hr.hrg:wyhash:1.0.0` is already what `java-watch-core` hashes with. **Since 2026-10-16 it is not a
    package in this checkout**: the project has its own repository ([github.com/hrgdavor/wyhash](https://github.com/hrgdavor/wyhash))
    and is consumed as an artifact — a *stronger* version of the same permission rather than a narrower one.
    `D:/wrk/core/CORE.md` names it as one of the shared building blocks. See DEC-050.

  A `watch/*` module may therefore depend on those two, and on nothing else from this checkout. Neither is built
  here any more: what makes the dependency legal is that it names no `jcodebuddy`/`hipster` type and resolves no
  Jackson or OpenRewrite, and that is a property of the project rather than of where its sources sit.
  `hr.hrg:wyhash` reaches a consumer the ordinary way — a released artifact, or the local repository.
  `check-watch-standalone.js` reads the rule the same way — its regexes never matched these coordinates, and its
  header now says why that is a decision rather than luck.
## 2.1 Incremental by Default, Full Rebuild Only to Recover Consistency (mandatory)

> We must conform to maximize incremental usage and watching for all processing and report when incosistencies
> arise so they can be flushed out, and full rebuilds are only then done to get to consistent state.

Every processing path that can be incremental must be:

- driven by the `fs-meta` daemon and its **batch identifiers/generations**;
- checked against the **hashes** the previous successful pass recorded, not by a timestamp guess;
- a no-op when no relevant batch or hash changed;
- explicit about the difference between "nothing to do" and "the state cannot be trusted".

A full rebuild is a **recovery path**, not the default and not a cheap way to avoid an incremental design. When
an incremental decision, replay, hash check or validation fails, the tool must:

1. report the concrete inconsistency in its output;
2. say that it is rebuilding to a consistent state;
3. run the full rebuild;
4. record the new baseline only after the rebuild succeeds.

Do not silently fall back to a full rebuild on every run, and do not swallow a replay/state refusal as "nothing
changed". The same rule applies to metadata refreshes, generation passes, report inputs and test selection.

## 3. Notes for whoever reads next

- **`proto/` is a local workspace, not a checkout target.** The whole directory is gitignored with no
  exceptions, so driver projects, and the `README.md` and `AGENTS.md` that explain the area, exist only on
  the machine that made them. That is deliberate for this phase: they are not meant to be cloned from here
  by another developer. `proto/AGENTS.md` and `proto/README.md` are real files on disk, and an agent
  working there should read them — they are simply not versioned in this repository.
- **`doc/AGENTS.md` is tracked** and is the authoritative statement of its scope. This file is the entry
  point; § 1 and § 2 are the rules that bind everything.

## 4. How to use this file

- Read § 1 and § 2 before starting any non-trivial work here, then read your scope's file (§ 0 says which).
- If a task description conflicts with rule §1, follow rule §1 and flag the conflict in your final message.
- If a task conflicts with a rule in [`doc/AGENTS.md`](doc/AGENTS.md) or
  [`proto/AGENTS.md`](proto/AGENTS.md), say so in your final message rather than resolving it silently.
- If you are unsure whether a specific piece of generated code satisfies rule §1, ask: "Could a developer
  with a stock IDE follow the program flow from entry point to leaf using only the committed sources?" If
  the answer is no, the generated code is not acceptable as-is.
