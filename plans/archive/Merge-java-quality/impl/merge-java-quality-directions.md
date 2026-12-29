# Progress — merge-java-quality-directions
schema: 1
updated: 2026-12-20T19:50:36Z   revision: 1   sha256:

## Tasks
- [>] T1 Fix the stale Phase 13 banner in IMPLEMENTATION_PLAN.md (docs-only first commit) — doing
- [ ] T2 Add METHOD_RENAME(Handling.STICKY) to ConflictType
- [ ] T3 Detect method renames in ConflictDetectionService via the signature-change shapes
- [ ] T4 Add MethodRenameConflictResolver with its registry line and resolver docs
- [ ] T5 Verify the shipped variable-rename scope (note 4) against the note
- [ ] T6 Fix CONSTANT_ADD/OVERLOAD_ADD AUTO concatenation duplicating shared lines
- [ ] T7 Recognise if-condition changes: terms added, terms removed, or wrapped in parentheses
- [ ] T8 Fix the METHOD_BODY_CHANGE detection contradiction (bothEdited vs oneSideIsPureExtension)
- [ ] T9 Recognise try-catch wrapping; compose disjoint inner edits as REVIEW, describe the rest
- [ ] T10 Move the library default whitespace policy to TRIM_WHITESPACES (D2)
- [ ] T11 Implement the D1 output rule: the re-indenting side's text wins
- [ ] T12 Prove indent-only differences emit no conflict at every entry point
- [ ] T13 Carry the per-line composition (segments + Kind) in the merge report payload
- [ ] T14 Render the current line as three rows (local, final, incoming) on the review page
- [ ] T15 Degrade the final row explicitly for base-less blocks (no composition possible)
- [ ] T16 Full verification: module suite clean test and review page tests, once

## T1 — current task
goal: Correct IMPLEMENTATION_PLAN.md's stale Phase 13 status banner as the plan's docs-only first commit.
accepts:
- unknown — no acceptance check supplied
done:
open:
- Open merge-java/IMPLEMENTATION_PLAN.md and replace the stale Phase 13 status block — the "[todo]" claim and the "one item genuinely open" list — with the archived record: steps 1–2 done 2026-10-03 (unified-plan 4.2/4.3), 4.20–4.22 done 2026-10-07.
decisions:
evidence:
next: Rewrite the Phase 13 status banner in merge-java/IMPLEMENTATION_PLAN.md

## Task details
### T1 — Fix the stale Phase 13 banner in IMPLEMENTATION_PLAN.md (docs-only first commit)
detail: Plan finding 3 (confirmed scheduled 2026-12-20, D4): IMPLEMENTATION_PLAN.md calls Phase 13 the module's one open item; the unified-plan archive records steps 1–2 done 2026-10-03 (4.2 review render, 4.3 action display) and 4.20–4.22 done 2026-10-07 (report state, position model, splice). Correct the banner as the plan's docs-only first commit, since every phase reads that file.
### T2 — Add METHOD_RENAME(Handling.STICKY) to ConflictType
detail: Plan Phase 1: add METHOD_RENAME(Handling.STICKY) — a rename is a preference, not a fact, exactly as VARIABLE_RENAME's javadoc argues. Note: the suite's STRATEGY→KIND and every-type-is-covered contract stays red between this task and T4 (the type has no resolver yet), so this task's acceptance is the compile probe alone; do not run the suite here.
### T3 — Detect method renames in ConflictDetectionService via the signature-change shapes
detail: Plan Phase 1: detection rides the signature-change shape family ConflictDetectionService already recognises — DeclarationScanner.memberSignatures sees methods by name and parameter list, so a rename is recognisable as the same shape under two names against the base. Keep the pattern conservative the way RenameConflictResolver's declaration pattern is; the overload-vs-rename line is OVERLOAD_ADD's (same name, differing parameter lists). The phase gate's overload-routing fixture case lands here.
### T4 — Add MethodRenameConflictResolver with its registry line and resolver docs
detail: Plan Phase 1: MethodRenameConflictResolver mirrors RenameConflictResolver — offer both names, never apply silently, record the pick as a sticky decision, apply it consistently through the merged result; the replay rides the machinery 4.3 shipped (ConflictSignature keys the decision, DecisionRecorder verifies and records it). Per ADDING_A_RESOLVER.md: one small class plus one registry line; ResolverExtensionTest executes the pattern; new entry under merge-java/docs/resolvers, the docs drift test holds the line. The phase gate's fixture cases (both names offered, nothing applied silently; the pick replays on a second pass; note 4's declaration fixture still behaves as shipped) land here.
### T5 — Verify the shipped variable-rename scope (note 4) against the note
detail: Plan Phase 1: RenameConflictResolver's DECLARATION pattern is deliberately conservative (a bare identifier is not treated as a rename). Confirm the shipped scope answers the note; if the note meant more (usages, not declarations), record the finding as a decision rather than expanding unasked.
### T6 — Fix CONSTANT_ADD/OVERLOAD_ADD AUTO concatenation duplicating shared lines
detail: Plan finding 2 (confirmed scheduled 2026-12-20, D4): the additive resolvers' union path emits a line present on both sides twice. Small fix; the plan lands it with the first phase touching resolver reporting — Phase 1 — or standalone.
### T7 — Recognise if-condition changes: terms added, terms removed, or wrapped in parentheses
detail: Plan Phase 2: recognise if-condition changes inside a method body — a term added, a term removed, the condition wrapped in extra parentheses. Additions/removals are semantic: recognition plus a precise description (which terms moved, on which side) stays under the boundary — review or manual, never an automatic answer. The () wrap is formatting: semantically neutral, normalized not adjudicated; it rides D1's output rule, and if the interim is needed before Phase 4 lands, the interim rule is recorded in Decisions. The phase gate's fixtures (term added/removed → precise description, no automatic answer; paren-wrap-only → no conflict) land here.
### T8 — Fix the METHOD_BODY_CHANGE detection contradiction (bothEdited vs oneSideIsPureExtension)
detail: Plan finding 1 (confirmed scheduled 2026-12-20, D4): bothEdited and oneSideIsPureExtension are mutually exclusive as written in ConflictDetectionService. Plan target: Phase 2 or 4, whichever touches the comparison first — Phase 2 takes it; Phase 4 carries the fix if Phase 2 did not reach the code.
### T9 — Recognise try-catch wrapping; compose disjoint inner edits as REVIEW, describe the rest
detail: Plan Phase 3: recognise the wrap shape — base block B; one side try { B } catch …; the other side B'. Inner edit disjoint from the wrap: offer the composed result (the wrap with the inner change applied) as a REVIEW resolution with an explanation — REVIEW is a human confirming, which is what the boundary permits. Overlapping, or exception-semantics-sensitive: manual with a precise description — what was wrapped, what the catch does, what changed inside; a catch that handles errors is a behaviour change and the description must name it. The wrap-only side is ordinary one-sided merge; any remaining corner is recorded as a decision at execution. The phase gate's fixtures land here.
### T10 — Move the library default whitespace policy to TRIM_WHITESPACES (D2)
detail: Plan Phase 4 item 1, decided (D2, 2026-12-20): TRIM_WHITESPACES becomes the module-wide default — MergeConflictResolver.Builder's default moves from DEFAULT to TRIM_WHITESPACES, matching MergeFileTool, so note 1's first clause holds at the library entry point too. IGNORE_WHITESPACES stays opt-in: the note asks about indent, and the policy's javadoc warns that ignoring interior whitespace joins two different expressions.
### T11 — Implement the D1 output rule: the re-indenting side's text wins
detail: Plan Phase 4 item 3, decided (D1, 2026-12-20): the re-indenting side wins — when the comparison ignores the indent, the merged text is still one side's text; the rule makes the side that re-indented the one whose text stands, preserving the formatting change (the most literal reading of "formatting defines final state of indent"). Open sub-point: the tie-break when both sides re-indent differently — proposed default, branch-1 (ours)'s text stands — confirmed when this task starts.
### T12 — Prove indent-only differences emit no conflict at every entry point
detail: Plan Phase 4 item 2: fixtures showing an indent-only difference emits no conflict through the tool, the library resolver, detection and the residual — and that re-indent plus a genuine edit still conflicts, with the indent handled by D1; both sides re-indent differently → per D1's tie-break. The phase gate's fixtures land here; the narrowed commands run the three named entry points' existing tests as regression scope while the proof fixtures are written.
### T13 — Carry the per-line composition (segments + Kind) in the merge report payload
detail: Plan Phase 5 work 1: MergeReportWriter carries the per-line composition (BlockComposition segments + Kind) for each resolved conflict, so the review page renders a line's three states without recomputing them. The report already emits sides {base, branch1, branch2}; this adds the tiling.
### T14 — Render the current line as three rows (local, final, incoming) on the review page
detail: Plan Phase 5 work 2: the current line — cursor or selection — renders as three rows (local = ours, final = composed, incoming = theirs) with the changed stretch highlighted, navigating between the conflicts the page already lists. The page is merge-java/review (jsx6, DEC-027's 2026-10-02 note); run its tests from that directory — bun test reads bunfig.toml from the process cwd — and the page stays one self-contained file with nothing fetched (the 4.2 contract). Accepts commands assume the repository root as cwd.
### T15 — Degrade the final row explicitly for base-less blocks (no composition possible)
detail: Plan Phase 5 work 3: 4.21's finding — a merge-style block has no base, so it can be classified but not composed. Where there is no composition, the final row degrades to an explicit "not composable — no base" note instead of a fabricated answer.
### T16 — Full verification: module suite clean test and review page tests, once
detail: Plan Verification: the whole change is verified once here — the module suite with clean (F-47: without clean, a previous revision's class files can satisfy a run) plus the review page tests from merge-java/review, and the DEC-029 page checks: one self-contained file, nothing fetched. merge-java is deliberately outside the recorded gate's module set — this suite is never recorded as "gate green".

## Open questions
- [ ] Q1 What mechanical check should the docs-only banner correction (T1) carry? The plan gives none — a prose fix has no runnable acceptance in the plan. — needs human
- [ ] Q2 How should note-4 verification (T5) be evidenced? It is reading and judgment ("confirm the shipped scope answers the note"); the plan supplies no command check. — needs human

## Decisions
- D1 the final-indent rule: the re-indenting side wins — because that is note 1's most literal reading ("formatting defines final state of indent") — 2026-12-20
- D2 whitespace default: TRIM everywhere, library default moves to TRIM_WHITESPACES, IGNORE stays opt-in — because note 1 asks about indent and the policy's javadoc warns that ignoring interior whitespace joins two different expressions — 2026-12-20
- D3 kickoff order: Phase 1 first; the banner fix is the docs-only first commit — because Phase 1 is the most self-contained phase and every phase reads IMPLEMENTATION_PLAN.md — 2026-12-20
- D4 all three adjacent findings scheduled (contradiction, duplication, banner) — because the maintainer confirmed — 2026-12-20
