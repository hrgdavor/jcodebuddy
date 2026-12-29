# Merge-java review follow-ups — make reported outcomes trustworthy

> **Moved 2026-12-28.** This plan was written for the root-level `merge-java`
> project and moved here with it: the module is now `merge-syntax/java`
> (artifact `merge-syntax-java`), the merge-syntax toolbox's compiler-backed
> add-on. Paths below are updated to the new location; the verification record
> describes the run as it happened.
>
> **Status: implemented (2026-12-26).** Source: the review of `merge-java` at `e92b1c32`.
> The four findings were reproduced with focused probes first, then fixed through WP0-WP5.
> See [Implementation record](#implementation-record) for the verification evidence.
>
> The existing `merge-java` guarantees still hold: it does not silently resolve the
> three never-auto categories, its source-visible wiring stays ordinary Java, and no
> new tooling may be PowerShell or shell. Root [`AGENTS.md`](../../AGENTS.md), especially
> the single-WyHash rule, applies throughout.

## Goal

Restore three trust properties the recent report and resolution layers have broken:

1. Every reported resolution identifies the conflict it answers by an explicit,
   checkable relationship — not by its position in an array that can become sparse.
2. Exit status and the words "fully resolved" mean that no unresolved conflict was
   omitted because its result kind was not counted.
3. Every conflict in the index is accounted for before a review reports success, and
   stored content identities use the repository's one hash algorithm.

The work should add no new automatic resolution behaviour. In particular, a
`SUGGESTION` remains an offer that a person must accept; correcting the accounting
must not promote it to `AUTO`.

## Findings in scope

| ID  | Priority | Finding | Primary evidence                                           |
| --- | -------- | ------- | ---------------------------------------------------------- |
| F1  | P1       | Tiered resolution makes `resolutions` sparse, while the report writer and review page pair it with `conflicts` by array position. The page can attach the right resolution to the wrong conflict and export a decision the recorder refuses. | `MergeFileTool.java:609-631`, `MergeReportWriter.java:141-150`, `review/src/blocks.js:32-39`, `review/src/decisions.js:221-229` |
| F2  | P1       | Suggestion-only reports, and other resolutions that were not actually applied, are reported as fully resolved. The aggregate predicates count only `REVIEW`, `MANUAL` and leftovers. | `MergeBatch.java:309-311`, `MergeBatch.java:347-358`, `MergeConflictResolver.java:1136-1138`, `MergeWorkflow.java:256-258` |
| F3  | P2       | A conflicted index path that has no worktree file, or no longer has markers, is skipped but does not change `MergeReviewTool`'s success exit. | `MergeReviewTool.java:219-239`, `MergeReviewTool.java:300` |
| F4  | P2       | Conflict signatures and a fixture-run identifier use SHA-256, against the repository rule that WyHash64 is the only content identity. | `ConflictSignature.java:93-100`, `ConflictFixtureWriter.java:571-576`, `.jcodebuddy/metadata/schema.json:37` |

### The reproductions to preserve

These are the acceptance cases the plan must keep, not hypotheticals.

- **F1:** the empty-base insertion fixture produces two conflicts,
  `API_INCOMPATIBILITY` and `MEMBER_ADD`, but only one resolution,
  `MEMBER_ADD/AUTO`. On the current page that resolution is paired with the
  `API_INCOMPATIBILITY` conflict. The two signatures differ, so the exported JSON
  cannot pass `DecisionRecorder`'s consistency check.
- **F2:** a natural try-catch wrap conflict produces two `SUGGESTION` resolutions.
  Neither has code that can be applied by the tool; both need a person. The current
  aggregate says `hasUnresolvedConflicts=false`, `fullyResolved=true` and exit code
  `0`.
- **F3:** if the only non-clean item is a skipped conflicted path, the review summary
  has no conflicts to count. Its exit code is consequently `0`, although that path
  never reached a report.
- **F4:** the two `MessageDigest` sites use SHA-256, and the metadata schema describes
  the result as SHA-256. Those values are persisted or used as identifiers, not
  computed for an external protocol.

## Design decisions and alternatives

These are the recommended directions. They are recorded here so an implementation
does not have to rediscover why the smaller alternatives are insufficient.

### D1 — Bind resolutions explicitly; do not repair array parallelism

The immediate cause of F1 is a filtered list. The underlying problem is larger: a
report produced by a detector outside this path can already have fewer resolutions
than conflicts, and any consumer that indexes both lists inherits the same bug.

Add an explicit binding at the point tiered claims become a report. A report
resolution should carry both:

- `conflictIndex`: the zero-based position in this report's `conflicts` array;
- `conflictSignature`: the signature of that conflict, copied from the conflict
  rather than from the resolution.

The signature is a check against drift; the index is the join key. Hashing alone
must not be the key because a report may contain more than one conflict of the same
type and shape, and a replayed resolution legitimately carries the signature of the
decision it came from rather than the incoming conflict's signature.

Do not insert `null` placeholders into `resolutions` and call the arrays aligned
again. That preserves the fragile contract, changes the page's iteration, and makes
every future filtering step an opportunity to repeat the mistake. Do not remove
conflicts that were settled by another claim from the report either: they are the
evidence that the lower tier was not asked, and the `state` list is already designed
to retain them.

Use a report-level wrapper/record for `(conflictIndex, resolution)` rather than
adding a report position to the domain `ConflictResolution`; the resolver result
does not know where a file report will place it.

### D2 — Separate what a resolver offered from what was actually done

`ResolutionKind` says what the resolver produced. It is not an application receipt.
`MergeFileTool` already computes the answer in its `BlockOutcome` list, while
`MergeBatch.Summary` reconstructs completion from resolution kinds. Those two views
have already diverged.

`MergeFileTool` must copy its actual outcome into the report, or the report must
retain the same per-block outcome objects. A report made by a pure resolver call may
say "applicable" or "needs acceptance", but it must not claim that a file was
written. Prefer reusing the vocabulary in `MergeFileTool.Outcome` over adding a
second, subtly different status enum.

The aggregation rules should then follow one small table (recorded in code with an
exhaustive switch over `ResolutionKind`):

- `AUTO` counts as resolved only when it is actually applied or, for a dry run,
  independently applicable. An AUTO resolution whose region is unknown, or which is
  blocked by another conflict, needs attention.
- `REVIEW` and `MANUAL` need a person.
- `SUGGESTION` needs a person to accept, edit or refuse it. It is never complete.
- `DEFERRED` is an already-approved answer, but is not complete until an application
  path has applied it. An unapplied replay must not share the success path with an
  applied one.
- Leftover blocks remain unresolved.

Add suggestion and unapplied-decision counts to `MergeBatch.Summary`; its description
and JSON both currently omit the channel entirely. Then make
`MergeBatch.isFullyResolved`, `MergeBatch.filesNeedingAttention`,
`MergeConflictResolver.hasUnresolvedConflicts`, `MergeWorkflow`'s attention list and
exit code, and `MergeReviewTool`'s exit code consult the same classification. A
suggestion remains a suggestion; changing the count never changes its kind.

### D3 — A skipped conflicted path is unfinished review work

`skipped` is documented and printed, so it must also be part of the outcome. The
review tool should exit non-zero when at least one conflicted index path was
skipped, except that an auto-merge-guard violation keeps its distinct status `2`.
An empty or already-resolved working-tree file is not proof that the index's conflict
was reviewed.

The existing `examined` list also adds a no-marker path before `analyzeOne` decides
that it has no report. The plan should make `examined` mean "had a report analyzed"
or change its documentation and name. Prefer the former so `examined` and `skipped`
partition the conflicted paths.

### D4 — Migrate to WyHash; do not run two hash identities side by side

`ConflictSignature` is persistent decision identity. `ConflictFixtureWriter`'s
`runDirName` uses a digest to make a run directory unique and also names the one
algorithm this repository allows. Replace both with WyHash64 from the shared
`hr.hrg:wyhash` dependency, using 16 lowercase hex characters over canonical UTF-8
bytes. Keep the existing normalisation of the branch texts (and add explicit CR/LF
normalisation if the canonical byte boundary is changed).

Changing stored keys invalidates old decision files. That is the safe outcome: do
not add a silent SHA-256 fallback, because that retains two content identities and
can make an old decision reappear under a different naming scheme. Version the new
signature filename (a distinct prefix or encoded version) so an old SHA-derived name
can never alias a new WyHash-derived one. The loader should retain its diagnostics
and say that a legacy entry is stale and needs re-decision. State this explicitly in
the changelog as "hashes invalidated; existing decisions must be re-decided".

`LastSyncMarker`'s acceptance of 40- and 64-hex object ids is not part of this
change: those are Git object ids supplied by an external protocol, not a content
hash.

## Work plan

The order keeps each change independently testable. F1's report-shape change should
land before the completion model is wired through both Java and the review page.
F3 and F4 are independent and can follow in either order.

### WP0 — Freeze the existing failures as tests

**Purpose:** prove the new tests fail for the current reasons before production
code changes, so a later test cannot pass merely because the fixture stopped
exercising the path.

- Extend `MergeFileToolTest` around the existing empty-base insertion case to assert
  the number of conflicts and resolutions and the explicit binding introduced in
  WP1. Before WP1, the assertion should show the mismatched pairing.
- Add a completion test using the real try-catch/wrap pipeline, not a synthetic
  `SUGGESTION` resolution: a file that produces only suggestions must not be
  `fullyResolved`, and its aggregate exit must be non-zero. Put the table-driven
  cases in a new `MergeCompletionTest` (or an appropriately named existing test)
  rather than burying them in `MergeReportWriterTest`.
- Add a `MergeReviewToolTest` case: create stage-2 and stage-3 index entries, then
  omit the worktree file. Assert the path is skipped and the outcome is not a clean
  exit. A second case for a present file with no markers should assert that it is
  not also called "examined" once the list's meaning is fixed.
- Add a signature golden-vector test and a fixture-run-name assertion before
  replacing the hash implementation. The test must use a known WyHash vector and
  assert 16 lowercase hex characters.

**Acceptance:** the new tests fail on the unmodified implementation for F1, F2, F3
and F4 respectively; the rest of the existing suite still passes once the test
fixtures are corrected.

### WP1 — Give every reported resolution an explicit conflict binding

**Purpose:** fix F1 at the data boundary, not only in one renderer.

1. At the place tiered claims become the file report, retain each original claim
   index alongside its non-null resolution. The current filter at
   `MergeFileTool.java:609-614` makes that index impossible to recover afterwards.
   Keep the full `conflicts` and `states` arrays; do not drop a removed conflict.
2. Add a small report entry/binding (for example, a record holding
   `conflictIndex`, the conflict signature and the resolution) and use it anywhere
   the report currently carries a loose resolution list. Keep the existing public
   getter as a derived view if source compatibility is useful.
3. Emit report `schemaVersion: 2`. Add `conflictIndex` and `conflictSignature` to
   every resolution object. A resolution with no conflict must be explicitly
   unpaired rather than guessed from order.
4. In `review/src/blocks.js`, create one resolver-binding helper and use it in
   `blocksOf`; pair only when the index is valid and the signature matches. In
   `review/src/decisions.js`, build a decision from that resolved conflict, never
   from `conflicts[index]` as an unchecked lookup. Disable/flag acceptance for an
   unresolved binding instead of exporting an invalid decision.
5. Update `review/src/index.jsx` only where it consumes the pairing. Do not spread
   a second copy of the validity rule through the component.
6. Handle old reports deliberately. A v1 report has no binding field and cannot
   prove the relationship. It may remain viewable, but the page must not export a
   new sticky decision from an unverified positional pair; regenerate the report to
   accept decisions. Add a visible explanation rather than silently leaving the
   button working as before.
7. Update `review/sample-report.json`, the report writer tests, the page's
   `blocks`/`decisions` tests, and the build snapshot (`review/index.html`) after
   running the review build.

**Acceptance:**

- The empty-base insertion report contains two conflicts and one resolution; that
  resolution has `conflictIndex: 1` and the signature of the `MEMBER_ADD` conflict.
- The page pairs it with `MEMBER_ADD`, not `API_INCOMPATIBILITY`.
- Accepting it produces a decision that `DecisionRecorder.record` accepts; changing
  the resolution's `conflictIndex` or `conflictSignature` makes the page refuse the
  acceptance.
- A report with a missing or out-of-range binding is never silently converted into a
  decision.

### WP2 — Make completion depend on what can actually happen

**Purpose:** fix F2 and the same mistake wherever a summary or exit code is derived
from resolution kinds alone.

1. Copy the actual `MergeFileTool` block outcome into the report (or attach the
   outcome objects directly). Do not rederive whether a block was applied from its
   resolution kind. Preserve the distinction between:
   - `APPLIED_AUTO`, `APPLIED_SUGGESTION` and `APPLIED_RECORDED_DECISION`;
   - `LEFT_REVIEW`, `LEFT_MANUAL`, `LEFT_SUGGESTION`, `LEFT_DEFERRED`,
     `APPLIED_PARTIAL` and `LEFT_UNCLASSIFIED`.
2. Add one report-level completion/attention classification. It must consider
   review, manual, suggestion, unapplied deferred, leftover and non-applicable AUTO
   resolutions. Use an exhaustive switch or a total table so a new `ResolutionKind`
   cannot fall through to "resolved".
3. Add `suggestionResolutions` and `unappliedReplays` (or equivalently explicit
   pending-decision fields) to `MergeBatch.Summary`, to `describe`, and to the
   report JSON's summary. Count them independently: a suggestion is not a manual
   conflict and must not be relabelled as one.
4. Replace the separate predicates in `MergeBatch`, `MergeConflictResolver` and
   `MergeWorkflow` with that classification. In particular, the workflow's attention
   test must not be only `hasUnresolvedConflicts || review nonempty`.
5. Define what the workflow does with a recorded `DEFERRED` answer. Recommended:
   apply an accepted recorded decision on a non-dry run through the same guarded
   write path as an AUTO resolution, recording that it was applied. If that is not
   implemented, it must appear in attention and exit non-zero. The one unacceptable
   outcome is "not written, not reported, exit zero".
6. Decide whether `DEFERRED` application belongs behind an explicit workflow builder
   option. If it does, document the default and make both the dry-run and non-dry-run
   expectations visible to callers; do not make a silently different default for
   `MergeWorkflow` and `MergeFileTool`.
7. Update the completion docs and exit-code comments. A dry run may still report
   zero when the only remaining work is an applicable automatic result; that is
   "no human needed", not "text was written".

**Acceptance:**

- Suggestion-only reports carry a suggestion count, are not fully resolved and
  return a non-zero exit.
- `MergeWorkflow` and `MergeReviewTool` cannot complete a file whose only outcomes
  are suggestions without surfacing attention.
- An applied recorded decision is not counted as pending despite its
  `DEFERRED`/replay provenance. An unapplied one is.
- An AUTO resolution that is not independently applicable is not called fully
  resolved.
- Each `ResolutionKind` has a table-driven expectation, including the rule that
  suggestions stay non-automatic.

### WP3 — Make skipped conflicted paths part of the result

**Purpose:** fix F3 and make the review outcome's own nouns accurate.

1. Keep the reason for each skipped path (already strings today; retain enough
   structure to distinguish "no worktree file" from "no markers").
2. Have `MergeReviewTool.Outcome.exitCode()` (or the caller that computes it)
   consider both the aggregate summary and skipped conflicted paths. Preserve guard
   status `2` as the most severe distinct outcome. The exact choice between `1` and
   another non-zero status should be documented in the class javadoc and CLI usage.
3. Change `examined` to mean the paths that produced a report, or rename it. Do not
   leave the current state where a no-marker file appears in both `examined` and
   `skipped`.
4. Add tests for no worktree file, no markers, and a genuinely clean repository.
   Only the last should have a clean exit.

**Acceptance:** removing the only conflicted worktree file produces a written report,
a named skip reason, and a non-zero `Outcome.exitCode`; a clean repository remains
exit `0`.

### WP4 — Replace the two SHA-256 identities with WyHash64

**Purpose:** fix F4 while making the stored-format consequence explicit.

1. Use the parent-managed `hr.hrg:wyhash` dependency in `merge-syntax/java/pom.xml`; do not
   copy a hash implementation into the module. Use its `Wyhash64` API and format the
   result as exactly 16 lowercase hex characters.
2. Change `ConflictSignature`'s canonical payload to the same normalised UTF-8
   branch data; pin the result with a golden vector. Update
   `ConflictSignatureTest` and any metadata schema description that still says
   SHA-256.
3. Version stored decision identities. Persist a signature-format marker and use a
   distinct filename prefix for the new format, so an old SHA-derived filename cannot
   collide with a new WyHash-derived one. Old files should load as legacy and appear
   in `loadDiagnostics` as stale/re-decision-needed; they must not silently match a
   new conflict.
4. Change `ConflictFixtureWriter.runDirName` to use WyHash or remove hashing from
   the uniqueness mechanism if a timestamp plus collision-checked suffix is
   sufficient. Either way, no `MessageDigest` remains in module code. Update its
   tests and the fixture README if the directory spelling changes.
5. Leave Git object id handling alone: 40- and 64-hex commit ids are an external
   format, not the repository's content hash.
6. Add the required changelog note: the hash format changed, old decision identities
   are stale, and one full re-decision is expected rather than a silent replay.
7. Add a guard/search test or documentation check that `MessageDigest`, `SHA-256`,
   `MD5` and similar content-hash calls do not return to merge-java's main sources.
   Do not mechanically ban the external Git-id allowance.

**Acceptance:** `ConflictSignature` yields a 16-lowercase-hex WyHash value matching
the shared golden vector; no decision lookup can cross-match an old SHA entry; the
loader names legacy entries as stale; fixture run names use the one hash identity
and tests pin the spelling.

### WP5 — Add the cross-boundary contract tests and finish the evidence

**Purpose:** stop the next refactor from reintroducing the same split between
producers and consumers.

- Add one small, checked-in report fixture for the sparse-tier case, with a Java
  test that proves `MergeReportWriter` produces its shape and a Bun test under
  `merge-syntax/java/review/src_build/` that proves `blocksOf`, `decisionFor` and
  `DecisionRecorder`'s expected contract agree on it. Keep the fixture small enough
  for a reviewer to read; regenerate it from the real pipeline, never hand-edit it.
- Extend the sample report and page snapshot so the schema's explicit binding is
  visible in the shipped example.
- Add a table-driven regression for all resolution kinds and the various
  applied/unapplied outcomes. New kinds must fail the test until classified.
- Expand the on-disk corpus by at least the three shapes that exposed these bugs: a
  sparse tier settlement, a suggestion-only try/catch conflict, and a skipped
  conflicted path. The existing corpus has one directory; that is not enough to be
  the claimed end-to-end false-positive gate.
- Update `README.md`, `merge-syntax/java/review/README.md`, the CLI usage/exit-code text,
  `.jcodebuddy/metadata/schema.json`, `CHANGELOG.md`, and the report schema's
  documented fields. State the v1-to-v2 transition and the re-decision consequence
  plainly.
- After changing the page sources, run the review build so the committed
  self-contained `review/index.html` matches its sources.

**Acceptance:** all new tests fail against the pre-fix code and pass after the
corresponding work package; no existing user-facing promise is left claiming a
behaviour the new code does not provide.

## Verification

Use a JDK 25 `JAVA_HOME`; this module requires it. Iterate with targeted tests, then
run the module suite once at the end. Do not invoke the repository-wide recorded
gate for this plan; `merge-java` is not in its recorded module set.

From the repository root, after each work package:

```text
mvn -f merge-syntax/java/pom.xml -Dtest=MergeFileToolTest,MergeReportWriterTest,MergeCompletionTest,MergeWorkflowTest,MergeReviewToolTest,ConflictSignatureTest,ConflictFixtureWriterTest test
```

At the final gate:

```text
mvn -f merge-syntax/java/pom.xml test
```

From `merge-syntax/java/review`, after page-source changes and at the final gate:

```text
bun test
bun run build
```

Also run a source audit for `MessageDigest`, `SHA-256`, `SHA-1`, `MD5` and
`java.util.zip.CRC32` under `merge-syntax/java/src/main/java`, allowing only an explicitly
justified external-protocol use. The plan does not add any such exception.

## Definition of done

- A generated report never derives a conflict from a resolution by unchecked array
  position.
- No report with an offered suggestion, a manual/review conflict, an unapplied
  recorded decision, an inapplicable automatic resolution or a leftover block can
  report a clean exit or "fully resolved".
- The review tool does not return success when a conflicted path was skipped.
- Main-source content identities use WyHash64 only, and the old-decision migration
  is visible in diagnostics and the changelog.
- Focused tests, the merge-java module suite and the review page tests pass; the
  full repository gate was not run and is not claimed as green.

## Implementation record

Landed on 2026-12-26:

- Report schema v2 emits `conflictIndex` and `conflictSignature` from
  `MergeReport.ResolutionBinding`; `MergeFileTool` preserves the original conflict
  index when tiered claims are sparse. The review page validates the binding before
  pairing, accepts without a v1 positional fallback, and exports only a verified
  conflict's facts. `MergeCaseTool` uses the same explicit binding.
- `MergeReport.needsAttention()` is the shared completion predicate and consumes the
  actual `BlockOutcome` list when present. Suggestions, unapplied replays, pending
  review/manual work, leftovers and inapplicable automatic claims keep a report
  incomplete. `MergeBatch.Summary` and its JSON count suggestions, unapplied replays
  and attention files; workflow and review-tool exits use the predicate.
- `MergeReviewTool` makes skipped conflicted paths force exit `1`, keeps guard
  violations at `2`, and no longer reports a no-marker path as both examined and
  skipped.
- `ConflictSignature` and fixture identifiers now use the shared
  `hr.hrg:wyhash` dependency. Decision records carry `signatureVersion`; legacy
  SHA-keyed entries are diagnosed as stale and are never loaded for replay.

The schema-v2 page contract has a generated sparse-tier report fixture
(`review/src_build/fixtures/sparse-tier-report.json`) and tests in Java and Bun.
The corpus now includes `sparse-tier-settlement`, `suggestion-only-try-catch` and
the index-only `skipped-conflicted-path` case.

Verification on 2026-12-26:

- `mvn -f merge-syntax/java/pom.xml test` — **1,135 tests passed**, 0 failures.
- `bun test` from `merge-syntax/java/review` — **238 tests passed**, 0 failures.
- `bun run build` from `merge-syntax/java/review` — completed and wrote the self-contained
  review page under `review/build/`.
- Source audit — no `MessageDigest`, `SHA-256`, `SHA-1`, `MD5` or `CRC32` content
  hash implementation remains under `merge-syntax/java/src/main/java`; only the
  `LastSyncMarker` explanation of Git's external 40/64-hex ids remains.

The repository-wide recorded gate was not run, as planned; the full `merge-java`
suite was.
