# The conflict-file tool

`MergeFileTool` is the entry point for the situation the other entry points do not
cover: **one file on disk that already carries git conflict markers**. `MergeUtil`,
`MergeWorkflow` and `MergeBatch` all start from three versions of a file; a
developer (or an agent) mid-merge starts from a single `<<<<<<<`-scarred file and
a path.

## The single-file variants, and how they differ from the batch ones

The module has two families, and they are deliberately separate rather than two
spellings of one thing:

| Entry point                                 | Starts from                        | Writes                                                     | Classpath                                            |
| ------------------------------------------- | ---------------------------------- | ---------------------------------------------------------- | ---------------------------------------------------- |
| `MergeFileTool.forFile(path)`               | one marked-up file on disk         | the file, when asked; a fixture workspace for what remains | `classpath(...)` / `--classpath`, else the JVM's own |
| `MergeFileTool.reverify(caseDir, resolver)` | a prepared fixture case            | nothing (it reports)                                       | the case's own reconstruction                        |
| `MergeUtil.create(typeContext)`             | three strings in memory            | nothing                                                    | **required**: the caller passes one                  |
| `MergeWorkflow` / `MergeBatch`              | a repository, a branch, a path set | per its options                                            | built per run from the repository root               |

The **single-file** family is the one this page is about: it exists because a merge
in progress is one file at a time, and it is kept separate from the batch family
because its inputs (marker text, one path, no repository guarantee) and its outputs
(a fixture workspace) have nothing in common with a branch-wide run.

**Every one of them resolves with a classpath, and none of them uses the degraded
no-context mode.** That mode belongs to `TypeChangeConflictResolver` for a library
caller who has no classpath to give; a tool that can be told the classpath is never
in that position, so `--classpath` is the knob rather than a fallback. See
[The classpath, and what it changes](#the-classpath-and-what-it-changes).

The tool does two things with such a file:

1. **Fixes what the existing resolvers can fix.** Every conflict block is parsed
   out, classified by `ConflictDetectionService`, resolved through the ordinary
   `MergeConflictResolver` pipeline - history replay, verification gate and all -
   and written back **only** when the answer is provably safe. Dry run by default,
   like everything else in this module.
2. **Prepares the rest as a fixture for a new resolver.** Whatever cannot be
   resolved automatically is copied - together with a whole-file reconstruction,
   the diffs, and a set of agent instructions - into a **temporary, private
   workspace** outside the repository. That workspace is the raw material for the
   loop in [ADDING_A_RESOLVER.md](../ADDING_A_RESOLVER.md): anonymize the case,
   build and test a resolver on the anonymized fixture, then re-verify the
   finished resolver against the original case.

The privacy model is not a side effect, it is the reason the workspace exists:
**proprietary user code must never leak into this module's sources, tests or
fixtures.** The original conflict stays in the temporary workspace; only the
LLM-produced *anonymized* fixture may ever enter the repository.

## Running it

```java
MergeFileTool.Result result = MergeFileTool
    .forFile(Path.of("src/main/java/com/example/demo/OrderService.java"))
    .applyFixes(true)        // default: false - report only, write nothing
    .run();

System.out.println(result.describe());   // per-block report, console-ready
result.exitCode();                       // 0 fully resolved, 1 conflicts remain
result.fixtureRunDir();                  // the prepared workspace, or null
```

The same thing from a console:

```
java -cp … com.codebuddy.merge.MergeFileTool <file> [--apply] [--apply-recorded]
     [--no-fixtures] [--fixtures <dir>] [--branch <name>]
```

| Flag                      | Meaning                                                                                   |
| ------------------------- | ----------------------------------------------------------------------------------------- |
| `--apply`                 | write the safely resolved blocks back to the file (default is a dry run)                  |
| `--apply-recorded`        | also write blocks whose answer was replayed from this branch's recorded decisions         |
| `--report <path>`         | write the report the review page renders for this file, so a reviewer sees the three sides of every block instead of a count. Render it with `merge-syntax/java/review` — no host, no server. |
| `--decisions <file.json>` | the decisions a reviewer exported from that page: they are recorded into this branch's history and then applied, because a reviewer who picked an answer wants it used. Implies `--apply-recorded`. |
| `--no-fixtures`           | do not prepare the temporary fixture workspace                                            |
| `--fixtures <dir>`        | where workspaces are created (default: `${java.io.tmpdir}/merge-java-fixtures`)           |
| `--branch <name>`         | the branch whose decision history is consulted (default: the repository's current branch) |
| `--classpath <entries>`   | the project's compile classpath, so a conflict about its own types can be **decided instead of escalated**. Entries are separated by the platform's path separator and may repeat; each must exist. They are **added to** the JVM classpath, which is what carries the platform |

## Reviewing a whole folder

Naming every conflicted file on the command line is the loop a mid-merge reviewer actually goes
through — the conflicts live in several files at once (observed 2026-12-24 on a real merge: five) —
and the reports then have to be combined by hand before the page can show them. `MergeReviewTool`
is that loop once, in one JVM (2026-12-24):

```
java -cp … com.codebuddy.merge.MergeReviewTool [--repo <folder>]
     [--classpath-file <file>] [--report <out.json>]
```

| Flag                  | Meaning                                                                                   |
| --------------------- | ----------------------------------------------------------------------------------------- |
| `--repo <folder>`     | the repository to review. The conflicted set comes from the repository's **own index** — every path held at a conflict stage — read through JGit as a library, never a subprocess, the same rule `RepositoryProbe` and `MergeWorkflow` follow. The folder may be the repository root or any directory inside it; the search walks up, as everywhere else in this tool. **Optional**: when not given, the folder is the classpath file's own directory — a lock is written into the module it classifies, so the file alone names the folder (2026-12-24) |
| `--file <path>`       | analyze one conflicted file instead of the folder's whole conflicted set: the same per-file pipeline (the folder loop's own `analyzeOne` call) and the same classpath rule, with the analysis printed in the CLI — type, shape, region, state, the three sides verbatim, the recorded resolution and every offered fix path. The file must sit inside the repository folder; the exit status follows the same summary rule |
| `--classpath-file`    | the project's compile classpath as a file: one entry per line (or entries separated on one line by the platform's path separator — the same rule `--classpath` gives the command line), `#` comments and blank lines skipped. An entry is **a path** — absolute, or relative to the file's directory and then to the repository root — or **a Maven coordinate** `group:artifact:version` (or `group:artifact:classifier:version`), located in the local `~/.m2/repository` as `group/path/artifact/version/artifact-version[-classifier].jar`. A `classpath-lock.txt` written by the incremental compiler's lock can therefore be pointed at as-is: it is coordinates, plus **project-root-relative references** (`<module>/target/classes`) for every in-project dependency — a sibling module's build output, or a reactor module the IDE resolved to an installed jar, which is a name that only resolves where `mvn install` ran. A module overrides the reference shape from its own POM — `jcodebuddy.classpath-lock.siblings` set to `coordinate` in the module's or an inherited POM's `<properties>` — and in-project dependencies then leave the lock as coordinates like every other dependency; the reader accepts both shapes unchanged. An entry that does not exist on this machine is a **reported skip** naming it and the places that were looked in — never a silently weaker resolution, and never a refusal of the whole file, because a committed lock carries platform-native jars that cannot exist everywhere (observed 2026-12-24: netty's macos/epoll/kqueue natives in a lock read on Windows). This is what lets a conflict about the project's own types be decided instead of escalated, folder-wide. On top of the file the review adds each conflicted file's own module build output — `target/classes`, plus `target/test-classes` for test files — because the lock names a module's dependencies and leaves its own output to its runner, and this tool is that runner |
| `--report <out.json>` | the **one combined report** every file's analysis leaves as (default: `<repo>/.jcodebuddy/reports/merge-report.json`). Render it with `merge-syntax/java/review` |

Every conflicted path goes through the same per-file pipeline `MergeFileTool` runs — dry: no
fixtures, nothing written back, no decision recorded — and each file's report comes off the result
directly, so no per-file report file is ever written and read back. The exit code is the answer:
**0** fully resolved, **1** work remains (the review ran; a human is needed), **2** a usage or
input error (folder not a repository, classpath entry missing, report not placeable) — the console
names the reason.

The exit code also treats a skipped conflicted index path as unfinished review input. A path with
no working-tree file, or with a working-tree file that no longer has markers, is listed under
`skipped` and produces no report. If every remaining report is clean, that skip still makes the
outcome exit `1`; the auto-merge guard's `2` remains the more specific tooling-failure status.

The served review page starts this tool itself: its launcher panel takes the folder and the
classpath file, posts them to the server, and the page rebuilds with the fresh combined report
(`merge-syntax/java/review/README.md`). A `file://` page has no server, and the standalone page is
untouched — the launcher is the served enhancement, never what makes the tool work.

## The report's leftover blocks

A block detection could not classify leaves **no conflict entry** — and that absence used to
make the report say "no conflicts detected" for a file whose markers were still on disk, so the
review page called it clean (observed 2026-12-24 on a real mid-merge repository, sample-repo:
two `LEFT_UNCLASSIFIED` blocks, report and page saying the file was done). The report therefore
carries a second per-file list, `leftoverBlocks`: one row per block that still carries markers
and no conflict entry names, with the block's lines, the outcome that left it marked, the
explanation, and — since 2026-12-24 — the block's **three sides** under a `sides` key with the
same `{base, branch1, branch2}` shape a conflict carries (`base` null when the block has no diff3
section). A leftover is the one block a reviewer resolves by hand in the editor, and the question
they ask of it — what did each branch do to these lines — is answered by the sides, not by the
outcome name; the first page for these blocks said "left marked" and nothing else, which is no
useful information for the decision in front of the reviewer. The review page renders the sides
with the same viewer it uses for classified conflicts. `clean`, `summary.fullyResolved` and
`summary.leftoverBlocks` all consult the list, so no reader — console, report or page — can call
a marked-up file done from the conflicts list alone.

## Fix paths: option codes, and when a recommendation is honest

A fix path's options are the reviewer's own choices, and an option whose code is **derivable**
carries it in the report's per-option `optionCodes`: "Apply branch 1" is branch 1's text, "Keep the
union of members" is branch 1 verbatim plus branch 2's lines branch 1 does not already carry
(compared trimmed, so a shared entry is not emitted twice). The review page prefills the editor
with that code, so choosing is a decision rather than a transcription of a side out of a `<pre>`
block. An option whose answer the reviewer writes ("Merge member by member") carries no entry.

`recommended` is set **only when it is safe to say it**. The structural resolver recommends the
union only when the base is known and neither side removed base lines — then the deduplicated
union preserves everything both sides kept. Without a base (git's default merge style records
none) "union" is a guess about who added what, and the recommendation stays silent rather than
pretending (observed 2026-12-24: one side re-added an entry the other already had, and a raw
union would have duplicated it). The page says "no recommendation offered" on a path that carries
none, because silence where a recommendation would stand reads as agreement.

## The classpath, and what it changes

The single-file path always resolves types with a classpath — `--classpath`, or the JVM's
own. It never uses `TypeChangeConflictResolver`'s degraded, no-context mode: that exists
for a library caller who has no classpath to give, and it is not a state a tool that can
be told the classpath should be in.

`--classpath` is **additive**, and that is measured rather than assumed
([`ProjectClasspathResolutionTest`](../src/test/java/com/codebuddy/merge/ProjectClasspathResolutionTest.java)):
a parser given *only* the extra entries resolves neither the project's types nor
`java.util`, because the JVM classpath is what carries the platform. A replacing flag
would make "resolve my types" mean "stop resolving everything else".

Entries may be **jars or directories of compiled classes**; both forms are pinned by that
test, so `target/classes` works and so does the jar a build produces. An entry that does
not exist is a usage error (exit 2) rather than a silently ignored one: a misspelled entry
attributions nothing, and the resulting "could not be resolved" would look like a
limitation of the tool instead of a typo.

What it changes, concretely — the same conflict, with and without:

```
[TYPE_CHANGE/AUTO] 'com.example.Widget' is a widening of 'com.example.Gadget', …
[TYPE_CHANGE/REVIEW] Declared types differ ('com.example.Gadget' vs 'com.example.Widget')
                     without a widening relationship, …
```

Off the classpath both declarations resolve to `Unknown` and the resolver says so in a
**warning** on the resolution (`UNRESOLVED_WARNING`), which is the difference between "not
a widening" and "not checkable here".

Exit status is `0` when no conflict block remains, `1` while the file still
carries conflicts, and `2` on a usage or input error - CI-shaped on purpose.

## How a block is decided

`ConflictMarkerParser` reads the file into blocks. Both marker styles are
supported: the plain two-sided block and the `diff3` block with its
`|||||||` base section. Corrupt markers (unterminated block, nested start,
missing or duplicate separator) **throw** - a misread block would become a
false clean, which is the one failure this module refuses to have.

Each block is then detected and resolved **on its own**: the sides of a block
are exactly the texts `ConflictDetectionService` expects, and blocks are
disjoint by construction, so per-block resolution composes into a per-file
result without the resolvers knowing anything about markers.

The base is never fabricated (see [WHAT_IS_BASE.md](WHAT_IS_BASE.md)):

- the **block's** base comes only from a `diff3` `|||||||` section - without it
  the block is detected against an empty base, which is still enough for the
  additive types (imports, comments, constants, overloads);
- the **whole-file** base additionally comes from the git index stage-1 entry
  while a real merge is in progress (`RepositoryProbe`, through JGit as a
  library). It is used for the fixture's `whole/base/` reconstruction and diffs,
  never invented when absent.

One `STRUCTURAL_CHANGE` shape is provable and applies automatically: one side changes **only the
annotations** above the declaration that follows the block (added, removed or replaced — its
declaration set is untouched either way) while the other side keeps every base line and inserts
member declarations. The two changes touch different lines, so the union applies both — member
first, annotation last, directly above the declaration it annotates, because a branch-order union
would attach the annotation to the wrong member. Everything else about a structural change stays
manual; the documented case is
`merge-syntax/java/cases/override-vs-method-insert`.

A block's replacement is applied only when **all** of these hold:

- exactly one resolution covers the block, and it is `AUTO` - or it is a
  recorded decision (`DEFERRED`) and the caller opted in with
  `applyRecordedDecisions(true)` - or both sides are literally identical. A
  residual `STRUCTURAL_CHANGE` that is **subsumed** by another conflict on the
  same block is not counted here: it is still emitted and still reported, it
  just stops deciding (the rule is stated under the limitations below);
- the resolution passed the `ResolutionVerifier` gate (as everywhere in this
  module);
- the replacement contains no conflict markers;
- the resolved code **covers the block**: every non-blank line of both sides
  appears in it, except lines the resolver owns (an import union may drop an
  import the other side removed) and except an explicit `PREFER_BRANCH1/2`
  decision, where dropping the other side *is* the decision. A resolution that
  answers only part of a mixed block - the imports in a block that also carries
  a method edit - is refused rather than applied, because applying it would
  silently delete the rest.

Everything else keeps its markers and becomes a fixture case:

| Outcome                     | Meaning                                                                      |
| --------------------------- | ---------------------------------------------------------------------------- |
| `APPLIED_AUTO`              | one automatic resolution covered the block                                   |
| `APPLIED_IDENTICAL_SIDES`   | both sides were the same text; collapsed to one copy                         |
| `APPLIED_RECORDED_DECISION` | a replayed sticky decision was written (opt-in)                              |
| `LEFT_REVIEW`               | viable, but a human must confirm - fixtured                                  |
| `LEFT_MANUAL`               | no safe automatic answer - fixtured                                          |
| `LEFT_DEFERRED`             | history has an answer; re-run with `applyRecordedDecisions(true)` - no fixture, the shape is already understood |
| `LEFT_MULTIPLE_AUTOMATIC`   | several automatic answers for one block cannot be composed safely - fixtured |
| `LEFT_PARTIAL_RESOLUTION`   | the automatic answer rewrites only part of the block - fixtured              |
| `LEFT_UNCLASSIFIED`         | the sides differ but detection recognised no type - fixtured                 |

## The fixture workspace

When anything is left, the tool writes one timestamped workspace under the
fixture root (default `${java.io.tmpdir}/merge-java-fixtures`):

```
merge-java-20260214-101530-9f3c21ab8d41e6a7/
├── .gitignore                     contains `*` — deliberate, keep it
├── AGENTS.md                      the instructions every agent in here must follow
├── run.json                       what the run saw and did (counts, cases, privacy notes)
├── source/
│   ├── conflicted.java.txt        the original file, markers and all
│   ├── ours.java.txt              whole-file reconstruction, ours side
│   ├── theirs.java.txt            whole-file reconstruction, theirs side
│   ├── base.java.txt              only when a real base was known
│   └── ours.diff / theirs.diff    only when there is a base to diff against
└── cases/
    └── case-1-v2-structural_change-3f9a1c2b8d41e6a7/
        ├── conflict.json          type, handling, outcome, signature, resolutions, next step
        ├── block/                 the raw block and its sides, as `.txt`
        │   ├── conflicted.txt
        │   ├── ours.java.txt
        │   ├── theirs.java.txt
        │   └── base.java.txt      only for a diff3 block
        └── whole/                 the three-way fixture layout of
            ├── ours/<File>.java.txt     docs/THREE_WAY_FIXTURES.md,
            ├── theirs/<File>.java.txt   reconstructed for the whole file
            └── base/<File>.java.txt     (only when a base was known)
```

Sources are `.txt`, exactly like the checked-in fixtures: a fixture workspace is
never compilable, never importable, never mistaken for module code.

**Privacy guard rails, always on:**

- the workspace lives **outside the repository** by default;
- it carries a `.gitignore` with `*`, so even a workspace created inside a
  repository cannot be committed;
- `AGENTS.md` (copied from this module's bundled
  `src/main/resources/com/codebuddy/merge/FIXTURE_AGENTS.md` by
  `FixtureAgentInstructions`) binds any LLM agent that opens the folder:
  treat everything under `source/` and `cases/` as **proprietary user code**,
  never copy it into a repository, a commit, or an external service.

## The loop the workspace drives

`AGENTS.md` prescribes four steps, and the tool provides the machinery for the
last one:

1. **Anonymize** each case into `anonymized/<shape-name>/` inside the
   workspace: invent a neutral domain, replace every identifier, literal and
   comment, keep the structural shape identical, and self-check that no
   original identifier survives and that detection classifies the anonymized
   three-way exactly like the original.
2. **Build the resolver** from the anonymized fixture *only*, following
   [ADDING_A_RESOLVER.md](../ADDING_A_RESOLVER.md). A shape that is inherently
   human gets a `VERDICT.md` instead of a forced resolver.
3. **Re-verify on the ORIGINAL case**, programmatically:

   ```java
   MergeFileTool.Reverification check = MergeFileTool.reverify(
       caseDir,                      // cases/<case> of the original workspace
       new MyNewResolver());         // the resolver built on the anonymized fixture

   check.viable();       // true when it answers AUTO or REVIEW with real code
   check.kind();         // what the verification gate concluded
   check.explanation();  // why
   ```

   `reverify` rebuilds the `Conflict` from the case's whole-file sides, runs the
   candidate through the same `ResolutionVerifier.structural()` gate every other
   resolution passes, and reports the verdict. The original text goes into the
   verdict's provenance, never into the repository - and the gate is never
   weakened to make a candidate pass.
4. **Report and clean up**: the workspace's report table records which case led
   to which resolver and what re-verification concluded; afterwards the
   workspace is deleted, because the repository keeps the anonymized fixture and
   the resolver, and nothing else needs archiving.

## Documented conflict cases

`merge-syntax/java/cases/` is the corpus: one folder per conflict shape where pure-text resolution fails,
each holding a conflicted worktree file (`conflicted.java`), the facts that case must keep
(`expected.json`) and its documentation (`README.md`). `MergeCaseTool` runs every folder through
the same folder review the served page runs — a throwaway repository whose index carries the
conflicted path, the sides read from the markers — leaves the combined report in
`merge-syntax/java/review/build/cases/<slug>/report.json` (derived, ignored) and checks the report against
`expected.json`: summary counts, exit code, and per conflict type, shape, state, region, the three
sides verbatim, the resolution's kind/strategy/verification/analysis level, and every offered fix
path with its options and recommendation. `MergeCaseCorpusTest` asserts exactly that run, so the
test and the documentation read **one report produced by one run**, and a drifted verdict fails
the test with the drift named instead of surfacing as a surprise on the page. The first case is
`override-vs-method-insert` — a both-sides-inserted block at a member boundary, whose
README records the index stages, the reviewer's competing reading, and why the union stays offered
but unproven.

## Limitations, stated rather than discovered

- **Blocks are resolved independently.** A file whose blocks interact - an
  import in block 1 that block 3's code needs - is fixed per block; the tool
  does not compile the result. The verification gate is structural
  (markers, balance, non-emptiness), exactly as everywhere else in this module.
- **Fragment detection is text-shaped.** A block's sides are fragments, not
  whole files; detection works on them the same way it works on any text, which
  is conservative: when in doubt a block stays marked and becomes a fixture.
  An `unclassified` outcome is an invitation to teach the detectors a new
  shape, not a bug report.
- **The tool never stages or commits.** It writes the file when asked and
  nothing else; git operations remain the caller's (or the human's) decision.
- **A residual with nothing of its own to say no longer vetoes a decided block.**
  Detection emits the residual `STRUCTURAL_CHANGE` **alongside** the recognised conflict —
  by design, because a residual that replaced the recognised conflicts once lost a
  mechanical import addition — and a block is applied only when one resolution claims it.
  That combination used to leave a block whose only real change was a decided widening at
  `LEFT_MANUAL`, with the report carrying `[TYPE_CHANGE/AUTO] 'Widget' is a widening of
  'Gadget'` and a human still asked for a decision that already existed. A subsumed
  residual is now dropped from the block's **decision**, while staying in the report, so
  the resolutions that remain decide it. Which residual counts as subsumed is decided by
  the strongest evidence the run has:

  - **with a base side** (`diff3`/`zdiff3` — git writes one only when asked), the
    residual's region is the span of base lines that neither branch kept, and it is
    subsumed exactly when another conflict's region **covers** that span. A residual that
    reaches a line no other conflict places keeps its veto, which is the case the
    alongside-emission exists for;
  - **without one** (git's default `merge` style writes no base), the residual can place no
    line at all, because every claim it makes is relative to a base this run does not have.
    It is subsumed only by one **complete automatic** answer: a single other conflict that
    is `AUTO` and whose code accounts for the whole block. A review, a partial answer, or
    several automatic answers that cannot compose each leave the veto in place.

  Both halves are asserted in
  [`MergeFileToolTest`](../src/test/java/com/codebuddy/merge/MergeFileToolTest.java) — a
  subsumed residual lets the block apply and the applied code compiles, and a residual
  covering a line no recognised conflict explains still leaves the block marked.
- **History replay needs a branch.** Outside a repository and without
  `--branch`, the history is per-run and in-memory - replay then has nothing to
  replay, by design rather than by guesswork.

## Anonymizing a conflict from a commit

`MergeFileTool` starts from a working-tree file that already carries markers. For a
conflict in history, use
[`merge-syntax/java/scripts/anonymize-conflict/prepare.js`](../scripts/anonymize-conflict/prepare.js):

```sh
bun run merge-syntax/java/scripts/anonymize-conflict/prepare.js \
  --repo <private-repo> --commit <sha-or-ref> --file <repo-relative-path>
```

It prepares an outside-the-repository private workspace with the source snapshots,
`run.json` and a filled-in `PROMPT.md`. A commit containing marker text provides
`conflicted.txt`; a two-parent merge commit is reconstructed from first parent (ours),
second parent (theirs) and their merge-base (base). The prompt instructs a local coding
agent to recreate the conflict in a neutral domain, preserve its structural shape,
verify for leaks, and export only the new `base/`, `ours/`, `theirs/` example plus a
neutral README and `candidate.json`. Raw workspace data is never written into this
repository, and the export must be reviewed before it is copied into a fixture corpus.
See [`scripts/anonymize-conflict/README.md`](../scripts/anonymize-conflict/README.md)
for the full flow and privacy rules.
