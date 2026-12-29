# Merge-java quality directions — plan

> **Status: planned, not started (2026-12-20) — decisions D1, D2, the kickoff order and the finding
> scheduling are recorded in [Decisions](#decisions); the first working session picks up Phase 1.**
> Source: the six direction ideas in [`merge-java/notes.md`](../../../merge-syntax/java/notes.md), quoted verbatim
> below. This plan continues in a fresh session. Module authorities: [`merge-java/ADDING_A_RESOLVER.md`](../../../merge-syntax/java/ADDING_A_RESOLVER.md)
> (the resolver recipe), [`merge-java/DESIGN_NEVER_AUTO_RESOLVED.md`](../../../merge-syntax/java/DESIGN_NEVER_AUTO_RESOLVED.md)
> (the boundary every phase below inherits), and the unified-plan records: Phases 1–12 of
> [`merge-java/IMPLEMENTATION_PLAN.md`](../../../merge-syntax/java/IMPLEMENTATION_PLAN.md) are done, and its Phase 13
> steps 1–2 **shipped 2026-10-03** as unified-plan 4.2/4.3 — the [`merge-java/review/`](../../../merge-syntax/java/review)
> jsx6 page and the decision write-back — with 4.20–4.22 shipping the report state, the position model
> and the splice. That file's `[todo]` banner on Phase 13 is stale against
> [`archive/plans/unified-plan-2026-10.md`](../../../archive/plans/unified-plan-2026-10.md), which is the
> record. Root [`AGENTS.md`](../../../AGENTS.md) binds as usual: WyHash64 only, Bun-JavaScript tooling,
> source-visible wiring.

## Goal

Turn the six notes into shipped, tested merge behaviour: indent-only changes stop reading as changes
at every entry point, a try-catch wrap is recognized and explained, a method rename gets the same
sticky machinery a variable rename has, condition-level structural changes are named precisely instead
of landing in the catch-all, and a reviewer gets a per-line local / final / incoming view on the
review page that already exists. Every phase stays inside the inherited never-auto-resolve boundary;
where a note asks for more than the boundary allows, the phase delivers recognition and explanation,
and the decision is recorded in [Decisions](#decisions).

## The notes, verbatim

- merge so adding indent does not cause the block to be seen as change and formatting defines final state of indent
- recognize when part of code is wrapped in try catch block
- add specialized viewer for current line that shows changes for that line for both sides in 3 rows (local, final, incomming)
- recognize when variable was renamed
- recognize when method was renamed
- recognize structural changes
  - when if condition has additions or removals or wrapped into ()

## What exists today

| Note                         | Today                                                                                         | The work                                                                                       |
| ---------------------------- | --------------------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------- |
| 1. indent                    | `ComparisonPolicy` (DEFAULT / TRIM / IGNORE) exists — step 4.10 wired it into detection and the residual, and `MergeFileTool` defaults to TRIM, so an indent-only difference already stops being a change under the tool; `MergeConflictResolver` (library) still defaults to DEFAULT | Implement the decided D2 (TRIM everywhere) and D1 (re-indenting side wins); prove the behaviour at every entry point |
| 2. try-catch wrap            | Falls to the `STRUCTURAL_CHANGE` catch-all — "anything else" — with no account of the wrap    | Wrap recognition: detect, then compose-or-explain per the boundary                             |
| 3. 3-row viewer              | Shipped 2026-10-03: the `merge-java/review` jsx6 page (both sides, fix paths, Accept, decisions export) + `DecisionRecorder` write-back + `review-file.js`; `BlockComposition` (4.21) tiles a block's lines in base/ours/theirs coordinates with `Kind` | Per-line local / final / incoming rows for the current line, extending the existing page |
| 4. variable rename           | **Shipped**: `VARIABLE_RENAME` (`Handling.STICKY`) + `RenameConflictResolver` + sticky-decision replay | Verify the shipped scope against the note; record findings; no new automation         |
| 5. method rename             | **Gap**: no `METHOD_RENAME`; a rename lands in `STRUCTURAL_CHANGE` — manual, no sticky memory | New type + resolver mirroring the variable one, per `ADDING_A_RESOLVER.md`                     |
| 6. structural / if-condition | `STRUCTURAL_CHANGE` is member-level (signature sets) and refuse-and-describes; no condition-level shape | Condition-level recognition; the `()` sub-case is formatting-level, grouped with note 1 |

## The inherited boundary

[`DESIGN_NEVER_AUTO_RESOLVED.md`](../../../merge-syntax/java/DESIGN_NEVER_AUTO_RESOLVED.md) excludes three cases from
automation — `STRUCTURAL_CHANGE`, `API_INCOMPATIBILITY`, overlapping `METHOD_BODY_CHANGE` — and states
that improving them means better *detection* and better *explanation*, never automation, unless its §9
evidence appears. Consequences for this plan:

- Notes 2 and 6 deliver recognition and precise description. Any automation they hint at needs a
  maintainer decision first, recorded in Decisions.
- Note 6's `()` sub-case is a semantically neutral formatting fact, not a member structural change. It
  is grouped with note 1's output rule as normalization — classified so it can never read as sneaking
  auto-resolution past the boundary.
- Note 4 is shipped behaviour; its phase verifies it and stops.

## Phase 1 — method-rename recognition (note 5; note 4 verified)

`ConflictType` has no `METHOD_RENAME`: a method renamed differently on each branch falls into the
`STRUCTURAL_CHANGE` catch-all, manual, with no memory — while the identical situation for a variable is
`VARIABLE_RENAME` (`Handling.STICKY`): names offered as fix paths, the reviewer's pick replayed on the
next base-branch update.

- Add `METHOD_RENAME(Handling.STICKY)` — a rename is a preference, not a fact, exactly as the variable
  case's javadoc argues.
- Detection rides the signature-change shape family `ConflictDetectionService` already recognises:
  `DeclarationScanner.memberSignatures` sees methods by name and parameter list, so a rename is
  recognisable as the same shape under two names against the base. Keep the pattern conservative the
  way `RenameConflictResolver`'s declaration pattern is; the overload-vs-rename line is
  `OVERLOAD_ADD`'s (same name, differing parameter lists).
- `MethodRenameConflictResolver` mirrors `RenameConflictResolver`: offer both names, never apply
  silently, record the pick as a sticky decision, apply it consistently through the merged result.
  The replay rides the machinery 4.3 shipped — `ConflictSignature` keys the decision and
  `DecisionRecorder` verifies and records it — so the new type must produce a signature the replay
  recognises.
- Per [`ADDING_A_RESOLVER.md`](../../../merge-syntax/java/ADDING_A_RESOLVER.md): one small class plus one registry
  line; `ResolverExtensionTest` executes the pattern and the every-type-is-covered test forces the
  wiring. New entry under [`merge-java/docs/resolvers/`](../../../merge-syntax/java/docs/resolvers) — the docs drift
  test holds the line.
- **Note 4 verification**: `RenameConflictResolver`'s `DECLARATION` pattern is deliberately
  conservative (a bare identifier is not treated as a rename). Confirm the shipped scope answers the
  note; if the note meant more (usages, not declarations), record the finding as a decision rather
  than expanding unasked.

**Gate.** Fixtures: method renamed differently on both sides → both names offered, nothing applied
silently; the pick replays on a second pass; the overload fixture still routes to `OVERLOAD_ADD`; the
declaration fixture for note 4 still behaves as shipped. Suite green (command below).

## Phase 2 — condition-level structure (note 6)

Detection is deliberately shape-based and anything unrecognised becomes one catch-all
`STRUCTURAL_CHANGE` conflict; no condition-level shape exists today.

- Recognise `if`-condition changes inside a method body: a term added, a term removed, the condition
  wrapped in extra parentheses.
- **Additions/removals are semantic**: recognition plus a precise description — which terms moved, on
  which side — stays under the boundary (review or manual, never an automatic answer).
- **The `()` wrap is formatting**: semantically neutral, so it is normalized, not adjudicated. It rides
  note 1's output rule; if Phase 4 lands after this phase, the interim rule is recorded in Decisions.
- The known adjacent defect below (the `METHOD_BODY_CHANGE` detection contradiction) lives in the same
  comparison code; whichever phase touches it first fixes it.

**Gate.** Fixtures per sub-case: a condition term added or removed on one side → precise description,
no automatic answer; a paren-wrap-only difference → no conflict; the contradiction fixture passes once
the defect fix lands.

## Phase 3 — try-catch wrap recognition (note 2)

One side wraps a block in try/catch while the other edits inside it: today that lands in the
catch-all with no account of the wrap, and the reviewer cannot see that the two sides' changes are
about the same block.

- Recognise the wrap shape: base block `B`; one side `try { B } catch …`; the other side `B'`.
- **Inner edit disjoint from the wrap**: offer the composed result — the wrap with the inner change
  applied — as a `REVIEW` resolution with an explanation. `REVIEW` is a human confirming, which is what
  the boundary permits; the composition is a function of its inputs, not a choice between intents.
- **Overlapping, or exception-semantics-sensitive**: manual with a precise description — what was
  wrapped, what the catch does, what changed inside. A catch that handles errors is a behaviour change
  and the description must name it, never bury it.
- The wrap-only side (other side unchanged) is ordinary one-sided merge, not this phase's work; record
  the handling of any remaining corner as a decision.

**Gate.** Fixtures: disjoint wrap + inner edit → `REVIEW` composed result with explanation; overlapping
→ manual with the precise description; a wrap that swallows an exception is described as a behaviour
change, not merged silently.

## Phase 4 — indent-tolerant merge: the default split and the output rule (note 1)

The detection half of note 1 is largely built, and this phase starts from it rather than from zero:
`ComparisonPolicy` (the jetbrains.text port) distinguishes `DEFAULT` (whitespace is content),
`TRIM_WHITESPACES` (leading and trailing ignored — indent is leading) and `IGNORE_WHITESPACES` (all
whitespace ignored), and step 4.10 wired the policy into detection and the residual: whitespace churn
stops looking like a rewrite. `MergeFileTool` already defaults to `TRIM_WHITESPACES` and exposes
`--whitespace`; `MergeConflictResolver.Builder` — the library entry — still defaults to `DEFAULT`;
`ConflictSignature` and `Region` already compare whitespace-insensitively.

The work is three things:

1. **The default split — decided (D2, 2026-12-20): TRIM everywhere.** `TRIM_WHITESPACES` becomes the
   module-wide default: `MergeConflictResolver.Builder`'s default moves from `DEFAULT` to
   `TRIM_WHITESPACES`, matching `MergeFileTool`, so note 1's first clause holds at the library entry
   point too — today a library caller still sees an indent-only difference as a conflict.
   `IGNORE_WHITESPACES` stays opt-in: the note asks about indent, and the policy's own javadoc warns
   that ignoring interior whitespace joins two different expressions.
2. **Proof across entry points**: fixtures showing an indent-only difference emits no conflict through
   the tool, the library resolver, detection and the residual — and that re-indent plus a genuine edit
   still conflicts, with the indent handled by rule 3.
3. **The output rule — decided (D1, 2026-12-20): the re-indenting side wins.** When the comparison
   ignores the indent, the merged text is still one side's text; the rule makes the side that
   re-indented the one whose text stands, so the formatting change is preserved — the most literal
   reading of "formatting defines final state of indent". Open sub-point: the tie-break when both
   sides re-indent differently; proposed default — branch-1 (ours)'s text stands — confirmed when the
   phase starts.

This phase also carries the `METHOD_BODY_CHANGE` detection contradiction fix if Phase 2 did not reach
it: `bothEdited` and `oneSideIsPureExtension` are mutually exclusive as written, and both feed the
comparison this phase's policy governs.

**Gate.** Fixtures: one side re-indents only → no conflict at every entry point, and the output keeps
that side's indent (D1); both sides re-indent differently → per D1's tie-break; re-indent plus a real
edit → conflict detected, indent per D1; the contradiction fixture passes.

## Phase 5 — the current-line viewer on the shipped review page (note 3)

The note asks for a specialized viewer for the current line showing both sides in 3 rows: local,
final, incoming. The host for it shipped 2026-10-03, and this phase extends it rather than building
one:

- [`merge-java/review/`](../../../merge-syntax/java/review) is the jsx6 review page (DEC-027's 2026-10-02 note: a
  built page may declare its dependency): per resolution it shows the file, the conflict type, the
  outcome, the recommendation and the branches' own code (`MergeReportWriter` emits
  `sides: {base, branch1, branch2}`), with the fix-path picker, Accept, and the `decisions.json`
  export that `DecisionRecorder` verifies against the conflict signature and replays.
  `bun run merge-java/scripts/merge-report/review-file.js <file>` is the one-command flow.
- `BlockComposition` (unified-plan 4.21) already places one block's lines in all three coordinates —
  base, ours, theirs — as ordered `Segment`s under the audit invariant, and classifies each stretch
  `UNCHANGED / LEFT_ONLY / RIGHT_ONLY / AGREED / CONTESTED`; 4.22's splice produces the composed text.
  The three rows the note asks for — local (ours), final (composed), incoming (theirs) — are exactly
  those coordinates.

The work:

1. **Payload**: `MergeReportWriter` carries the per-line composition (segments + `Kind`) for each
   resolved conflict, so the page renders a line's three states without recomputing them.
2. **Page**: the current line — cursor or selection — renders as three rows (local, final, incoming)
   with the changed stretch highlighted, navigating between the conflicts the page already lists.
3. **The base-less limit**: 4.21's finding — a merge-style block has no base, so it can be classified
   but not composed. Where there is no composition, the final row degrades to an explicit
   "not composable — no base" note instead of a fabricated answer.

**Gate.** `bun test` from `merge-java/review` (cwd matters — `bunfig.toml`; the build emits into
`merge-java/target/` because esbuild cannot write under `%TEMP%` here) plus the module suite; the page
stays one self-contained file with nothing fetched (the 4.2 contract); a fixture conflict renders the
three rows with the changed stretch visible, and a base-less block renders the degradation note.

## Sequencing

Phases 1–4 are independent of each other except where stated: note 6's `()` case rides note 1's output
rule (Phase 4), and the detection-contradiction fix lands with whichever phase reaches that code
first. Phase 5 extends the shipped review page and is independent of the others. The first working
session picks up Phase 1 (decided 2026-12-20); the fixture loop behind `MergeFileTool`
([`merge-java/docs/CONFLICT_FILE_TOOL.md`](../../../merge-syntax/java/docs/CONFLICT_FILE_TOOL.md)) is the standing
way real conflicted files become fixtures.

## Known adjacent findings (reported earlier; scheduled here)

1. **`METHOD_BODY_CHANGE` detection contradiction** — `bothEdited` and `oneSideIsPureExtension` are
   mutually exclusive as written in `ConflictDetectionService`. Target: Phase 2 or 4, whichever
   touches the comparison first.
2. **`CONSTANT_ADD` / `OVERLOAD_ADD` AUTO concatenation duplicates shared lines** — the additive
   resolvers' union path emits a line present on both sides twice. Small fix; lands with the first
   phase touching resolver reporting, or standalone.
3. **`IMPLEMENTATION_PLAN.md`'s stale Phase 13 banner** — the file calls Phase 13 the module's one
   open item; the unified-plan archive records steps 1–2 done 2026-10-03 and 4.20–4.22 done
   2026-10-07. Correct the banner as the plan's first act (a docs-only commit), since every phase
   below reads that file.

All three were reported and deliberately not acted on unasked; the maintainer confirmed all three
scheduled on 2026-12-20 (Decisions).

## Non-goals

- No automation of `STRUCTURAL_CHANGE`, `API_INCOMPATIBILITY`, or overlapping `METHOD_BODY_CHANGE` —
  the inherited boundary; revisiting it needs `DESIGN_NEVER_AUTO_RESOLVED.md` §9 evidence and a
  maintainer decision.
- No new suggestion producers — the suggestion channel shipped (unified-plan 4.14–4.17); this plan
  adds none, LLM or otherwise.
- No change to merge semantics beyond the six notes; no builder-, bytecode- or compiler-level work.
- `merge-java/notes.md` stays as the source of record; this plan links to it and does not delete it.

## Where the work lands

- [`merge-java/src/main/java/com/codebuddy/merge/`](../../../merge-syntax/java/src/main/java/com/codebuddy/merge/):
  `ConflictType.java` (new constant), `ConflictDetectionService.java` (shapes, the contradiction fix),
  the new `MethodRenameConflictResolver.java` beside `RenameConflictResolver.java`,
  `MergeConflictResolver.java` / `MergeFileTool.java` (the default split), `MergeReportWriter.java`
  (the per-line payload), wrap/condition recognition where detection keeps its shapes.
- [`merge-java/review/`](../../../merge-syntax/java/review): `src/index.jsx` (the page) and `src_build/` (the
  build and its tests) — Phase 5.
- [`merge-java/src/test/java/com/codebuddy/merge/`](../../../merge-syntax/java/src/test/java/com/codebuddy/merge):
  the fixtures above — 64 test classes today; `ResolverExtensionTest` executes the resolver pattern.
- [`merge-java/docs/resolvers/`](../../../merge-syntax/java/docs/resolvers): the new and updated resolver docs;
  the drift test holds the line.

## Verification

- **Phase gate**: `bun scripts/mvn-jdk25.js -f merge-java/pom.xml test` — the script pins JDK 25 for
  the build and the test fork and passes free-form Maven arguments through; the archive's gates for
  4.2/4.3/4.21 used the same `mvn -f merge-java/pom.xml test`. Note what this is *not*: `merge-java`
  is deliberately outside the recorded gate's module set
  ([`scripts/lib/gate.js`](../../../scripts/lib/gate.js) — the gate holds the engine's contract, and the
  webview, watch, merge-java and arena families stay out), so a root-gate run is **not** evidence for
  this module, and this module's suite is never recorded as "gate green".
- **Per phase, final**: the same command with `clean test` — F-47's lesson: without `clean`, a
  previous revision's class files can satisfy a run.
- **Phase 5 additionally**: `bun test` from `merge-java/review` — its own gate pattern, four-plus
  page-build and payload-contract tests — and the page checks per DEC-029: one self-contained file,
  nothing fetched.

## Deliverables

1. Notes 1, 2, 5 and 6 shipped as detection + resolver behaviour with their fixtures; note 4's
   verification recorded.
2. Note 3's per-line view landed on the shipped `merge-java/review` page, base-less blocks included
   as the degradation they are.
3. All three adjacent findings fixed, or explicitly deferred with a reason in Decisions.
4. Decisions recorded, dated, with reasoning: D1, D2, the kickoff order and the finding scheduling
   are in above (2026-12-20); what execution still records: D1's tie-break, the wrap-corner handling,
   and the defect placement.
5. Traceability: every one of the six notes maps to shipped behaviour or to a recorded decision.

## Decisions

Recorded 2026-12-20 — the maintainer's answers on the day the plan was written:

- **D1 — the final-indent rule: the re-indenting side wins.** When the sides differ only in
  indentation, no semantic conflict fires and the merged output keeps the side that re-indented: the
  formatting change is preserved, the most literal reading of note 1 ("formatting defines final
  state of indent"). Open sub-point: the tie-break when both sides re-indent differently — proposed
  default, branch-1 (ours)'s text stands; confirmed when Phase 4 starts.
- **D2 — whitespace default: TRIM everywhere.** `TRIM_WHITESPACES` becomes the module-wide default —
  `MergeConflictResolver.Builder`'s default moves from `DEFAULT` to `TRIM_WHITESPACES`, matching
  `MergeFileTool`. `IGNORE_WHITESPACES` stays opt-in: note 1 asks about indent (leading whitespace),
  and the policy's javadoc warns that ignoring interior whitespace joins two different expressions.
- **Kickoff order: Phase 1 first** — method-rename recognition, the most self-contained phase; the
  stale Phase 13 banner fix is the plan's docs-only first commit.
- **Adjacent findings: all three scheduled** — the detection contradiction, the additive
  concatenation duplication, and the banner correction.

What execution still records: D1's tie-break, the wrap-corner handling (Phase 3), and the defect
placement confirmation.