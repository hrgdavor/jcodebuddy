# Progress — merge-java-quality-directions-plan
schema: 1
updated: 2026-12-20T22:24:11.750Z   revision: 143   sha256: b38adf6b8e23861fec25ef838a03429a3e6c79f9ec13774e093365ed490910a7

## Tasks
- [x] T1 Turn the six notes into shipped, tested merge behaviour: indent-only changes stop reading as changes at every entry… — done 2026-12-20 verified
  detail: Turn the six notes into shipped, tested merge behaviour: indent-only changes stop reading as changes at every entry point, a try-catch wrap is recognized and explained, a method rename gets the same sticky machinery a variable rename has, condition-level structural changes are named precisely instead of landing in the catch-all, and a reviewer gets a per-line local / final / incoming view on the review page that already exists. Every phase stays inside the inherited never-auto-resolve boundary; where a note asks for more than the boundary allows, the phase delivers recognition and explanation, and the decision is recorded in [Decisions](#decisions).
- [x] T2 merge so adding indent does not cause the block to be seen as change and formatting defines final state of indent — done 2026-12-20 verified
- [x] T3 recognize when part of code is wrapped in try catch block — done 2026-12-20 verified
- [x] T4 add specialized viewer for current line that shows changes for that line for both sides in 3 rows (local, final,… — done 2026-12-20 verified
  detail: add specialized viewer for current line that shows changes for that line for both sides in 3 rows (local, final, incomming)
- [x] T5 recognize when variable was renamed — done 2026-12-20 verified
- [x] T6 recognize when method was renamed — done 2026-12-20 verified
- [x] T7 recognize structural changes — when if condition has additions or removals or wrapped into () — done 2026-12-20 verified
- [x] T8 1. indent — done 2026-12-20 verified
  detail: `ComparisonPolicy` (DEFAULT / TRIM / IGNORE) exists — step 4.10 wired it into detection and the residual, and `MergeFileTool` defaults to TRIM, so an indent-only difference already stops being a change under the tool; `MergeConflictResolver` (library) still defaults to DEFAULT — Implement the decided D2 (TRIM everywhere) and D1 (re-indenting side wins); prove the behaviour at every entry point
- [x] T9 2. try-catch wrap — done 2026-12-20 verified
  detail: Falls to the `STRUCTURAL_CHANGE` catch-all — "anything else" — with no account of the wrap — Wrap recognition: detect, then compose-or-explain per the boundary
- [x] T10 3. 3-row viewer — done 2026-12-20 verified
  detail: Shipped 2026-10-03: the `merge-java/review` jsx6 page (both sides, fix paths, Accept, decisions export) + `DecisionRecorder` write-back + `review-file.js`; `BlockComposition` (4.21) tiles a block's lines in base/ours/theirs coordinates with `Kind` — Per-line local / final / incoming rows for the current line, extending the existing page
- [x] T11 4. variable rename — done 2026-12-20 verified
  detail: Shipped: `VARIABLE_RENAME` (`Handling.STICKY`) + `RenameConflictResolver` + sticky-decision replay — Verify the shipped scope against the note; record findings; no new automation
- [x] T12 5. method rename — done 2026-12-20 verified
  detail: Gap: no `METHOD_RENAME`; a rename lands in `STRUCTURAL_CHANGE` — manual, no sticky memory — New type + resolver mirroring the variable one, per `ADDING_A_RESOLVER.md`
- [x] T13 6. structural / if-condition — done 2026-12-20 verified
  detail: `STRUCTURAL_CHANGE` is member-level (signature sets) and refuse-and-describes; no condition-level shape — Condition-level recognition; the `()` sub-case is formatting-level, grouped with note 1
- [x] T14 Notes 2 and 6 deliver recognition and precise description. Any automation they hint at needs a maintainer decision… — done 2026-12-20 verified
  detail: Notes 2 and 6 deliver recognition and precise description. Any automation they hint at needs a maintainer decision first, recorded in Decisions.
- [x] T15 Note 6's `()` sub-case is a semantically neutral formatting fact, not a member structural change. It is grouped with… — done 2026-12-20 verified
  detail: Note 6's `()` sub-case is a semantically neutral formatting fact, not a member structural change. It is grouped with note 1's output rule as normalization — classified so it can never read as sneaking auto-resolution past the boundary.
- [x] T16 Note 4 is shipped behaviour; its phase verifies it and stops. — done 2026-12-20 verified
- [x] T17 Add `METHOD_RENAME(Handling.STICKY)` — a rename is a preference, not a fact, exactly as the variable case's javadoc… — done 2026-12-20 verified
  detail: Add `METHOD_RENAME(Handling.STICKY)` — a rename is a preference, not a fact, exactly as the variable case's javadoc argues.
- [x] T18 Detection rides the signature-change shape family `ConflictDetectionService` already recognises:… — done 2026-12-20 verified
  detail: Detection rides the signature-change shape family `ConflictDetectionService` already recognises: `DeclarationScanner.memberSignatures` sees methods by name and parameter list, so a rename is recognisable as the same shape under two names against the base. Keep the pattern conservative the way `RenameConflictResolver`'s declaration pattern is; the overload-vs-rename line is `OVERLOAD_ADD`'s (same name, differing parameter lists).
- [x] T19 `MethodRenameConflictResolver` mirrors `RenameConflictResolver`: offer both names, never apply silently, record the… — done 2026-12-20 verified
  detail: `MethodRenameConflictResolver` mirrors `RenameConflictResolver`: offer both names, never apply silently, record the pick as a sticky decision, apply it consistently through the merged result. The replay rides the machinery 4.3 shipped — `ConflictSignature` keys the decision and `DecisionRecorder` verifies and records it — so the new type must produce a signature the replay recognises.
- [x] T20 Per [`ADDING_A_RESOLVER.md`](../../../../merge-syntax/java/ADDING_A_RESOLVER.md): one small class plus one registry line;… — done 2026-12-20 verified
  detail: Per [`ADDING_A_RESOLVER.md`](../../../../merge-syntax/java/ADDING_A_RESOLVER.md): one small class plus one registry line; `ResolverExtensionTest` executes the pattern and the every-type-is-covered test forces the wiring. New entry under [`merge-java/docs/resolvers/`](../../../../merge-syntax/java/docs/resolvers) — the docs drift test holds the line.
- [x] T21 Note 4 verification: `RenameConflictResolver`'s `DECLARATION` pattern is deliberately conservative (a bare identifier… — done 2026-12-20 verified
  detail: Note 4 verification: `RenameConflictResolver`'s `DECLARATION` pattern is deliberately conservative (a bare identifier is not treated as a rename). Confirm the shipped scope answers the note; if the note meant more (usages, not declarations), record the finding as a decision rather than expanding unasked.
- [x] T22 Recognise `if`-condition changes inside a method body: a term added, a term removed, the condition wrapped in extra… — done 2026-12-20 verified
  detail: Recognise `if`-condition changes inside a method body: a term added, a term removed, the condition wrapped in extra parentheses.
- [x] T23 Additions/removals are semantic: recognition plus a precise description — which terms moved, on which side — stays… — done 2026-12-20 verified
  detail: Additions/removals are semantic: recognition plus a precise description — which terms moved, on which side — stays under the boundary (review or manual, never an automatic answer).
- [x] T24 The `()` wrap is formatting: semantically neutral, so it is normalized, not adjudicated. It rides note 1's output… — done 2026-12-20 verified
  detail: The `()` wrap is formatting: semantically neutral, so it is normalized, not adjudicated. It rides note 1's output rule; if Phase 4 lands after this phase, the interim rule is recorded in Decisions.
- [x] T25 The known adjacent defect below (the `METHOD_BODY_CHANGE` detection contradiction) lives in the same comparison code;… — done 2026-12-20 verified
  detail: The known adjacent defect below (the `METHOD_BODY_CHANGE` detection contradiction) lives in the same comparison code; whichever phase touches it first fixes it.
- [x] T26 Recognise the wrap shape: base block `B`; one side `try { B } catch …`; the other side `B'`. — done 2026-12-20 verified
- [x] T27 Inner edit disjoint from the wrap: offer the composed result — the wrap with the inner change applied — as a `REVIEW`… — done 2026-12-20 verified
  detail: Inner edit disjoint from the wrap: offer the composed result — the wrap with the inner change applied — as a `REVIEW` resolution with an explanation. `REVIEW` is a human confirming, which is what the boundary permits; the composition is a function of its inputs, not a choice between intents.
- [x] T28 Overlapping, or exception-semantics-sensitive: manual with a precise description — what was wrapped, what the catch… — done 2026-12-20 verified
  detail: Overlapping, or exception-semantics-sensitive: manual with a precise description — what was wrapped, what the catch does, what changed inside. A catch that handles errors is a behaviour change and the description must name it, never bury it.
- [x] T29 The wrap-only side (other side unchanged) is ordinary one-sided merge, not this phase's work; record the handling of… — done 2026-12-20 verified
  detail: The wrap-only side (other side unchanged) is ordinary one-sided merge, not this phase's work; record the handling of any remaining corner as a decision.
- [x] T30 The default split — decided (D2, 2026-12-20): TRIM everywhere. `TRIM_WHITESPACES` becomes the module-wide default:… — done 2026-12-20 verified
  detail: The default split — decided (D2, 2026-12-20): TRIM everywhere. `TRIM_WHITESPACES` becomes the module-wide default: `MergeConflictResolver.Builder`'s default moves from `DEFAULT` to `TRIM_WHITESPACES`, matching `MergeFileTool`, so note 1's first clause holds at the library entry point too — today a library caller still sees an indent-only difference as a conflict. `IGNORE_WHITESPACES` stays opt-in: the note asks about indent, and the policy's own javadoc warns that ignoring interior whitespace joins two different expressions.
- [x] T31 Proof across entry points: fixtures showing an indent-only difference emits no conflict through the tool, the library… — done 2026-12-20 verified
  detail: Proof across entry points: fixtures showing an indent-only difference emits no conflict through the tool, the library resolver, detection and the residual — and that re-indent plus a genuine edit still conflicts, with the indent handled by rule 3.
- [x] T32 The output rule — decided (D1, 2026-12-20): the re-indenting side wins. When the comparison ignores the indent, the… — done 2026-12-20 verified
  detail: The output rule — decided (D1, 2026-12-20): the re-indenting side wins. When the comparison ignores the indent, the merged text is still one side's text; the rule makes the side that re-indented the one whose text stands, so the formatting change is preserved — the most literal reading of "formatting defines final state of indent". Open sub-point: the tie-break when both sides re-indent differently; proposed default — branch-1 (ours)'s text stands — confirmed when the phase starts.
- [x] T33 Payload: `MergeReportWriter` carries the per-line composition (segments + `Kind`) for each resolved conflict, so the… — done 2026-12-20 verified
  detail: Payload: `MergeReportWriter` carries the per-line composition (segments + `Kind`) for each resolved conflict, so the page renders a line's three states without recomputing them.
- [x] T34 Page: the current line — cursor or selection — renders as three rows (local, final, incoming) with the changed stretch… — done 2026-12-20 verified
  detail: Page: the current line — cursor or selection — renders as three rows (local, final, incoming) with the changed stretch highlighted, navigating between the conflicts the page already lists.
- [x] T35 The base-less limit: 4.21's finding — a merge-style block has no base, so it can be classified but not composed. Where… — done 2026-12-20 verified
  detail: The base-less limit: 4.21's finding — a merge-style block has no base, so it can be classified but not composed. Where there is no composition, the final row degrades to an explicit "not composable — no base" note instead of a fabricated answer.
- [x] T36 Phases 1–4 are independent of each other except where stated: note 6's `()` case rides note 1's output rule (Phase 4),… — done 2026-12-20 verified
  detail: Phases 1–4 are independent of each other except where stated: note 6's `()` case rides note 1's output rule (Phase 4), and the detection-contradiction fix lands with whichever phase reaches that code first. Phase 5 extends the shipped review page and is independent of the others. The first working session picks up Phase 1 (decided 2026-12-20); the fixture loop behind `MergeFileTool` ([`merge-java/docs/CONFLICT_FILE_TOOL.md`](../../../../merge-syntax/java/docs/CONFLICT_FILE_TOOL.md)) is the standing way real conflicted files become fixtures.
- [x] T37 `METHOD_BODY_CHANGE` detection contradiction — `bothEdited` and `oneSideIsPureExtension` are mutually exclusive as… — done 2026-12-20 verified
  detail: `METHOD_BODY_CHANGE` detection contradiction — `bothEdited` and `oneSideIsPureExtension` are mutually exclusive as written in `ConflictDetectionService`. Target: Phase 2 or 4, whichever touches the comparison first.
- [x] T38 `CONSTANT_ADD` / `OVERLOAD_ADD` AUTO concatenation duplicates shared lines — the additive resolvers' union path emits… — done 2026-12-20 verified
  detail: `CONSTANT_ADD` / `OVERLOAD_ADD` AUTO concatenation duplicates shared lines — the additive resolvers' union path emits a line present on both sides twice. Small fix; lands with the first phase touching resolver reporting, or standalone.
- [x] T39 `IMPLEMENTATION_PLAN.md`'s stale Phase 13 banner — the file calls Phase 13 the module's one open item; the… — done 2026-12-20 verified
  detail: `IMPLEMENTATION_PLAN.md`'s stale Phase 13 banner — the file calls Phase 13 the module's one open item; the unified-plan archive records steps 1–2 done 2026-10-03 and 4.20–4.22 done 2026-10-07. Correct the banner as the plan's first act (a docs-only commit), since every phase below reads that file.
- [x] T40 No automation of `STRUCTURAL_CHANGE`, `API_INCOMPATIBILITY`, or overlapping `METHOD_BODY_CHANGE` — the inherited… — done 2026-12-20 verified
  detail: No automation of `STRUCTURAL_CHANGE`, `API_INCOMPATIBILITY`, or overlapping `METHOD_BODY_CHANGE` — the inherited boundary; revisiting it needs `DESIGN_NEVER_AUTO_RESOLVED.md` §9 evidence and a maintainer decision.
- [x] T41 No new suggestion producers — the suggestion channel shipped (unified-plan 4.14–4.17); this plan adds none, LLM or… — done 2026-12-20 verified
  detail: No new suggestion producers — the suggestion channel shipped (unified-plan 4.14–4.17); this plan adds none, LLM or otherwise.
- [x] T42 No change to merge semantics beyond the six notes; no builder-, bytecode- or compiler-level work. — done 2026-12-20 verified
- [x] T43 `merge-java/notes.md` stays as the source of record; this plan links to it and does not delete it. — done 2026-12-20 verified
- [x] T44 [`merge-java/src/main/java/com/codebuddy/merge/`](../../../../merge-syntax/java/src/main/java/com/codebuddy/merge/):… — done 2026-12-20 verified
  detail: [`merge-java/src/main/java/com/codebuddy/merge/`](../../../../merge-syntax/java/src/main/java/com/codebuddy/merge/): `ConflictType.java` (new constant), `ConflictDetectionService.java` (shapes, the contradiction fix), the new `MethodRenameConflictResolver.java` beside `RenameConflictResolver.java`, `MergeConflictResolver.java` / `MergeFileTool.java` (the default split), `MergeReportWriter.java` (the per-line payload), wrap/condition recognition where detection keeps its shapes.
- [x] T45 [`merge-java/review/`](../../../../merge-syntax/java/review): `src/index.jsx` (the page) and `src_build/` (the build and its tests) —… — done 2026-12-20 verified
  detail: [`merge-java/review/`](../../../../merge-syntax/java/review): `src/index.jsx` (the page) and `src_build/` (the build and its tests) — Phase 5.
- [x] T46 [`merge-java/src/test/java/com/codebuddy/merge/`](../../../../merge-syntax/java/src/test/java/com/codebuddy/merge): the fixtures above… — done 2026-12-20 verified
  detail: [`merge-java/src/test/java/com/codebuddy/merge/`](../../../../merge-syntax/java/src/test/java/com/codebuddy/merge): the fixtures above — 64 test classes today; `ResolverExtensionTest` executes the resolver pattern.
- [x] T47 [`merge-java/docs/resolvers/`](../../../../merge-syntax/java/docs/resolvers): the new and updated resolver docs; the drift test holds… — done 2026-12-20 verified
  detail: [`merge-java/docs/resolvers/`](../../../../merge-syntax/java/docs/resolvers): the new and updated resolver docs; the drift test holds the line.
- [x] T48 Phase gate: `bun scripts/mvn-jdk25.js -f merge-java/pom.xml test` — the script pins JDK 25 for the build and the test… — done 2026-12-20 verified
  detail: Phase gate: `bun scripts/mvn-jdk25.js -f merge-java/pom.xml test` — the script pins JDK 25 for the build and the test fork and passes free-form Maven arguments through; the archive's gates for 4.2/4.3/4.21 used the same `mvn -f merge-java/pom.xml test`. Note what this is *not*: `merge-java` is deliberately outside the recorded gate's module set ([`scripts/lib/gate.js`](../../../../scripts/lib/gate.js) — the gate holds the engine's contract, and the webview, watch, merge-java and arena families stay out), so a root-gate run is not evidence for this module, and this module's suite is never recorded as "gate green".
- [x] T49 Per phase, final: the same command with `clean test` — F-47's lesson: without `clean`, a previous revision's class… — done 2026-12-20 verified
  detail: Per phase, final: the same command with `clean test` — F-47's lesson: without `clean`, a previous revision's class files can satisfy a run.
- [x] T50 Phase 5 additionally: `bun test` from `merge-java/review` — its own gate pattern, four-plus page-build and… — done 2026-12-20 verified
  detail: Phase 5 additionally: `bun test` from `merge-java/review` — its own gate pattern, four-plus page-build and payload-contract tests — and the page checks per DEC-029: one self-contained file, nothing fetched.
- [x] T51 Notes 1, 2, 5 and 6 shipped as detection + resolver behaviour with their fixtures; note 4's verification recorded. — done 2026-12-20 verified
- [x] T52 Note 3's per-line view landed on the shipped `merge-java/review` page, base-less blocks included as the degradation… — done 2026-12-20 verified
  detail: Note 3's per-line view landed on the shipped `merge-java/review` page, base-less blocks included as the degradation they are.
- [x] T53 All three adjacent findings fixed, or explicitly deferred with a reason in Decisions. — done 2026-12-20 verified
- [x] T54 Decisions recorded, dated, with reasoning: D1, D2, the kickoff order and the finding scheduling are in above… — done 2026-12-20 verified
  detail: Decisions recorded, dated, with reasoning: D1, D2, the kickoff order and the finding scheduling are in above (2026-12-20); what execution still records: D1's tie-break, the wrap-corner handling, and the defect placement.
- [x] T55 Traceability: every one of the six notes maps to shipped behaviour or to a recorded decision. — done 2026-12-20 verified
- [x] T56 D1 — the final-indent rule: the re-indenting side wins. When the sides differ only in indentation, no semantic… — done 2026-12-20 verified
  detail: D1 — the final-indent rule: the re-indenting side wins. When the sides differ only in indentation, no semantic conflict fires and the merged output keeps the side that re-indented: the formatting change is preserved, the most literal reading of note 1 ("formatting defines final state of indent"). Open sub-point: the tie-break when both sides re-indent differently — proposed default, branch-1 (ours)'s text stands; confirmed when Phase 4 starts.
- [x] T57 D2 — whitespace default: TRIM everywhere. `TRIM_WHITESPACES` becomes the module-wide default —… — done 2026-12-20 verified
  detail: D2 — whitespace default: TRIM everywhere. `TRIM_WHITESPACES` becomes the module-wide default — `MergeConflictResolver.Builder`'s default moves from `DEFAULT` to `TRIM_WHITESPACES`, matching `MergeFileTool`. `IGNORE_WHITESPACES` stays opt-in: note 1 asks about indent (leading whitespace), and the policy's javadoc warns that ignoring interior whitespace joins two different expressions.
- [x] T58 Kickoff order: Phase 1 first — method-rename recognition, the most self-contained phase; the stale Phase 13 banner fix… — done 2026-12-20 verified
  detail: Kickoff order: Phase 1 first — method-rename recognition, the most self-contained phase; the stale Phase 13 banner fix is the plan's docs-only first commit.
- [x] T59 Adjacent findings: all three scheduled — the detection contradiction, the additive concatenation duplication, and the… — done 2026-12-20 verified
  detail: Adjacent findings: all three scheduled — the detection contradiction, the additive concatenation duplication, and the banner correction.

## Task details

### T1 — Turn the six notes into shipped, tested merge behaviour: indent-only changes stop reading as changes at every entry…

detail: Turn the six notes into shipped, tested merge behaviour: indent-only changes stop reading as changes at every entry point, a try-catch wrap is recognized and explained, a method rename gets the same sticky machinery a variable rename has, condition-level structural changes are named precisely instead of landing in the catch-all, and a reviewer gets a per-line local / final / incoming view on the review page that already exists. Every phase stays inside the inherited never-auto-resolve boundary; where a note asks for more than the boundary allows, the phase delivers recognition and explanation, and the decision is recorded in [Decisions](#decisions).

next: Start T1: Turn the six notes into shipped, tested merge behaviour: indent-only changes stop reading as changes at every entry…

### T2 — merge so adding indent does not cause the block to be seen as change and formatting defines final state of indent

detail: merge so adding indent does not cause the block to be seen as change and formatting defines final state of indent

next: Start T2: merge so adding indent does not cause the block to be seen as change and formatting defines final state of indent

### T3 — recognize when part of code is wrapped in try catch block

detail: recognize when part of code is wrapped in try catch block

next: Start T3: recognize when part of code is wrapped in try catch block

### T4 — add specialized viewer for current line that shows changes for that line for both sides in 3 rows (local, final,…

detail: add specialized viewer for current line that shows changes for that line for both sides in 3 rows (local, final, incomming)

next: Start T4: add specialized viewer for current line that shows changes for that line for both sides in 3 rows (local, final,…

### T5 — recognize when variable was renamed

detail: recognize when variable was renamed

next: Start T5: recognize when variable was renamed

### T6 — recognize when method was renamed

detail: recognize when method was renamed

next: Start T6: recognize when method was renamed

### T7 — recognize structural changes — when if condition has additions or removals or wrapped into ()

detail: recognize structural changes — when if condition has additions or removals or wrapped into ()

next: Start T7: recognize structural changes — when if condition has additions or removals or wrapped into ()

### T8 — 1. indent

detail: 1. indent

next: Start T8: 1. indent

### T9 — 2. try-catch wrap

detail: 2. try-catch wrap

next: Start T9: 2. try-catch wrap

### T10 — 3. 3-row viewer

detail: 3. 3-row viewer

next: Start T10: 3. 3-row viewer

### T11 — 4. variable rename

detail: 4. variable rename

next: Start T11: 4. variable rename

### T12 — 5. method rename

detail: 5. method rename

next: Start T12: 5. method rename

### T13 — 6. structural / if-condition

detail: 6. structural / if-condition

next: Start T13: 6. structural / if-condition

### T14 — Notes 2 and 6 deliver recognition and precise description. Any automation they hint at needs a maintainer decision…

detail: Notes 2 and 6 deliver recognition and precise description. Any automation they hint at needs a maintainer decision first, recorded in Decisions.

next: Start T14: Notes 2 and 6 deliver recognition and precise description. Any automation they hint at needs a maintainer decision…

### T15 — Note 6's `()` sub-case is a semantically neutral formatting fact, not a member structural change. It is grouped with…

detail: Note 6's `()` sub-case is a semantically neutral formatting fact, not a member structural change. It is grouped with note 1's output rule as normalization — classified so it can never read as sneaking auto-resolution past the boundary.

next: Start T15: Note 6's `()` sub-case is a semantically neutral formatting fact, not a member structural change. It is grouped with…

### T16 — Note 4 is shipped behaviour; its phase verifies it and stops.

detail: Note 4 is shipped behaviour; its phase verifies it and stops.

next: Start T16: Note 4 is shipped behaviour; its phase verifies it and stops.

### T17 — Add `METHOD_RENAME(Handling.STICKY)` — a rename is a preference, not a fact, exactly as the variable case's javadoc…

detail: Add `METHOD_RENAME(Handling.STICKY)` — a rename is a preference, not a fact, exactly as the variable case's javadoc argues.

next: Start T17: Add `METHOD_RENAME(Handling.STICKY)` — a rename is a preference, not a fact, exactly as the variable case's javadoc…

### T18 — Detection rides the signature-change shape family `ConflictDetectionService` already recognises:…

detail: Detection rides the signature-change shape family `ConflictDetectionService` already recognises: `DeclarationScanner.memberSignatures` sees methods by name and parameter list, so a rename is recognisable as the same shape under two names against the base. Keep the pattern conservative the way `RenameConflictResolver`'s declaration pattern is; the overload-vs-rename line is `OVERLOAD_ADD`'s (same name, differing parameter lists).

next: Start T18: Detection rides the signature-change shape family `ConflictDetectionService` already recognises:…

### T19 — `MethodRenameConflictResolver` mirrors `RenameConflictResolver`: offer both names, never apply silently, record the…

detail: `MethodRenameConflictResolver` mirrors `RenameConflictResolver`: offer both names, never apply silently, record the pick as a sticky decision, apply it consistently through the merged result. The replay rides the machinery 4.3 shipped — `ConflictSignature` keys the decision and `DecisionRecorder` verifies and records it — so the new type must produce a signature the replay recognises.

next: Start T19: `MethodRenameConflictResolver` mirrors `RenameConflictResolver`: offer both names, never apply silently, record the…

### T20 — Per [`ADDING_A_RESOLVER.md`](../../../../merge-syntax/java/ADDING_A_RESOLVER.md): one small class plus one registry line;…

detail: Per [`ADDING_A_RESOLVER.md`](../../../../merge-syntax/java/ADDING_A_RESOLVER.md): one small class plus one registry line; `ResolverExtensionTest` executes the pattern and the every-type-is-covered test forces the wiring. New entry under [`merge-java/docs/resolvers/`](../../../../merge-syntax/java/docs/resolvers) — the docs drift test holds the line.

next: Start T20: Per [`ADDING_A_RESOLVER.md`](../../../../merge-syntax/java/ADDING_A_RESOLVER.md): one small class plus one registry line;…

### T21 — Note 4 verification: `RenameConflictResolver`'s `DECLARATION` pattern is deliberately conservative (a bare identifier…

detail: Note 4 verification: `RenameConflictResolver`'s `DECLARATION` pattern is deliberately conservative (a bare identifier is not treated as a rename). Confirm the shipped scope answers the note; if the note meant more (usages, not declarations), record the finding as a decision rather than expanding unasked.

next: Start T21: Note 4 verification: `RenameConflictResolver`'s `DECLARATION` pattern is deliberately conservative (a bare identifier…

### T22 — Recognise `if`-condition changes inside a method body: a term added, a term removed, the condition wrapped in extra…

detail: Recognise `if`-condition changes inside a method body: a term added, a term removed, the condition wrapped in extra parentheses.

next: Start T22: Recognise `if`-condition changes inside a method body: a term added, a term removed, the condition wrapped in extra…

### T23 — Additions/removals are semantic: recognition plus a precise description — which terms moved, on which side — stays…

detail: Additions/removals are semantic: recognition plus a precise description — which terms moved, on which side — stays under the boundary (review or manual, never an automatic answer).

next: Start T23: Additions/removals are semantic: recognition plus a precise description — which terms moved, on which side — stays…

### T24 — The `()` wrap is formatting: semantically neutral, so it is normalized, not adjudicated. It rides note 1's output…

detail: The `()` wrap is formatting: semantically neutral, so it is normalized, not adjudicated. It rides note 1's output rule; if Phase 4 lands after this phase, the interim rule is recorded in Decisions.

next: Start T24: The `()` wrap is formatting: semantically neutral, so it is normalized, not adjudicated. It rides note 1's output…

### T25 — The known adjacent defect below (the `METHOD_BODY_CHANGE` detection contradiction) lives in the same comparison code;…

detail: The known adjacent defect below (the `METHOD_BODY_CHANGE` detection contradiction) lives in the same comparison code; whichever phase touches it first fixes it.

next: Start T25: The known adjacent defect below (the `METHOD_BODY_CHANGE` detection contradiction) lives in the same comparison code;…

### T26 — Recognise the wrap shape: base block `B`; one side `try { B } catch …`; the other side `B'`.

detail: Recognise the wrap shape: base block `B`; one side `try { B } catch …`; the other side `B'`.

next: Start T26: Recognise the wrap shape: base block `B`; one side `try { B } catch …`; the other side `B'`.

### T27 — Inner edit disjoint from the wrap: offer the composed result — the wrap with the inner change applied — as a `REVIEW`…

detail: Inner edit disjoint from the wrap: offer the composed result — the wrap with the inner change applied — as a `REVIEW` resolution with an explanation. `REVIEW` is a human confirming, which is what the boundary permits; the composition is a function of its inputs, not a choice between intents.

next: Start T27: Inner edit disjoint from the wrap: offer the composed result — the wrap with the inner change applied — as a `REVIEW`…

### T28 — Overlapping, or exception-semantics-sensitive: manual with a precise description — what was wrapped, what the catch…

detail: Overlapping, or exception-semantics-sensitive: manual with a precise description — what was wrapped, what the catch does, what changed inside. A catch that handles errors is a behaviour change and the description must name it, never bury it.

next: Start T28: Overlapping, or exception-semantics-sensitive: manual with a precise description — what was wrapped, what the catch…

### T29 — The wrap-only side (other side unchanged) is ordinary one-sided merge, not this phase's work; record the handling of…

detail: The wrap-only side (other side unchanged) is ordinary one-sided merge, not this phase's work; record the handling of any remaining corner as a decision.

next: Start T29: The wrap-only side (other side unchanged) is ordinary one-sided merge, not this phase's work; record the handling of…

### T30 — The default split — decided (D2, 2026-12-20): TRIM everywhere. `TRIM_WHITESPACES` becomes the module-wide default:…

detail: The default split — decided (D2, 2026-12-20): TRIM everywhere. `TRIM_WHITESPACES` becomes the module-wide default: `MergeConflictResolver.Builder`'s default moves from `DEFAULT` to `TRIM_WHITESPACES`, matching `MergeFileTool`, so note 1's first clause holds at the library entry point too — today a library caller still sees an indent-only difference as a conflict. `IGNORE_WHITESPACES` stays opt-in: the note asks about indent, and the policy's own javadoc warns that ignoring interior whitespace joins two different expressions.

next: Start T30: The default split — decided (D2, 2026-12-20): TRIM everywhere. `TRIM_WHITESPACES` becomes the module-wide default:…

### T31 — Proof across entry points: fixtures showing an indent-only difference emits no conflict through the tool, the library…

detail: Proof across entry points: fixtures showing an indent-only difference emits no conflict through the tool, the library resolver, detection and the residual — and that re-indent plus a genuine edit still conflicts, with the indent handled by rule 3.

next: Start T31: Proof across entry points: fixtures showing an indent-only difference emits no conflict through the tool, the library…

### T32 — The output rule — decided (D1, 2026-12-20): the re-indenting side wins. When the comparison ignores the indent, the…

detail: The output rule — decided (D1, 2026-12-20): the re-indenting side wins. When the comparison ignores the indent, the merged text is still one side's text; the rule makes the side that re-indented the one whose text stands, so the formatting change is preserved — the most literal reading of "formatting defines final state of indent". Open sub-point: the tie-break when both sides re-indent differently; proposed default — branch-1 (ours)'s text stands — confirmed when the phase starts.

next: Start T32: The output rule — decided (D1, 2026-12-20): the re-indenting side wins. When the comparison ignores the indent, the…

### T33 — Payload: `MergeReportWriter` carries the per-line composition (segments + `Kind`) for each resolved conflict, so the…

detail: Payload: `MergeReportWriter` carries the per-line composition (segments + `Kind`) for each resolved conflict, so the page renders a line's three states without recomputing them.

next: Start T33: Payload: `MergeReportWriter` carries the per-line composition (segments + `Kind`) for each resolved conflict, so the…

### T34 — Page: the current line — cursor or selection — renders as three rows (local, final, incoming) with the changed stretch…

detail: Page: the current line — cursor or selection — renders as three rows (local, final, incoming) with the changed stretch highlighted, navigating between the conflicts the page already lists.

next: Start T34: Page: the current line — cursor or selection — renders as three rows (local, final, incoming) with the changed stretch…

### T35 — The base-less limit: 4.21's finding — a merge-style block has no base, so it can be classified but not composed. Where…

detail: The base-less limit: 4.21's finding — a merge-style block has no base, so it can be classified but not composed. Where there is no composition, the final row degrades to an explicit "not composable — no base" note instead of a fabricated answer.

next: Start T35: The base-less limit: 4.21's finding — a merge-style block has no base, so it can be classified but not composed. Where…

### T36 — Phases 1–4 are independent of each other except where stated: note 6's `()` case rides note 1's output rule (Phase 4),…

detail: Phases 1–4 are independent of each other except where stated: note 6's `()` case rides note 1's output rule (Phase 4), and the detection-contradiction fix lands with whichever phase reaches that code first. Phase 5 extends the shipped review page and is independent of the others. The first working session picks up Phase 1 (decided 2026-12-20); the fixture loop behind `MergeFileTool` ([`merge-java/docs/CONFLICT_FILE_TOOL.md`](../../../../merge-syntax/java/docs/CONFLICT_FILE_TOOL.md)) is the standing way real conflicted files become fixtures.

next: Start T36: Phases 1–4 are independent of each other except where stated: note 6's `()` case rides note 1's output rule (Phase 4),…

### T37 — `METHOD_BODY_CHANGE` detection contradiction — `bothEdited` and `oneSideIsPureExtension` are mutually exclusive as…

detail: `METHOD_BODY_CHANGE` detection contradiction — `bothEdited` and `oneSideIsPureExtension` are mutually exclusive as written in `ConflictDetectionService`. Target: Phase 2 or 4, whichever touches the comparison first.

next: Start T37: `METHOD_BODY_CHANGE` detection contradiction — `bothEdited` and `oneSideIsPureExtension` are mutually exclusive as…

### T38 — `CONSTANT_ADD` / `OVERLOAD_ADD` AUTO concatenation duplicates shared lines — the additive resolvers' union path emits…

detail: `CONSTANT_ADD` / `OVERLOAD_ADD` AUTO concatenation duplicates shared lines — the additive resolvers' union path emits a line present on both sides twice. Small fix; lands with the first phase touching resolver reporting, or standalone.

next: Start T38: `CONSTANT_ADD` / `OVERLOAD_ADD` AUTO concatenation duplicates shared lines — the additive resolvers' union path emits…

### T39 — `IMPLEMENTATION_PLAN.md`'s stale Phase 13 banner — the file calls Phase 13 the module's one open item; the…

detail: `IMPLEMENTATION_PLAN.md`'s stale Phase 13 banner — the file calls Phase 13 the module's one open item; the unified-plan archive records steps 1–2 done 2026-10-03 and 4.20–4.22 done 2026-10-07. Correct the banner as the plan's first act (a docs-only commit), since every phase below reads that file.

next: Start T39: `IMPLEMENTATION_PLAN.md`'s stale Phase 13 banner — the file calls Phase 13 the module's one open item; the…

### T40 — No automation of `STRUCTURAL_CHANGE`, `API_INCOMPATIBILITY`, or overlapping `METHOD_BODY_CHANGE` — the inherited…

detail: No automation of `STRUCTURAL_CHANGE`, `API_INCOMPATIBILITY`, or overlapping `METHOD_BODY_CHANGE` — the inherited boundary; revisiting it needs `DESIGN_NEVER_AUTO_RESOLVED.md` §9 evidence and a maintainer decision.

next: Start T40: No automation of `STRUCTURAL_CHANGE`, `API_INCOMPATIBILITY`, or overlapping `METHOD_BODY_CHANGE` — the inherited…

### T41 — No new suggestion producers — the suggestion channel shipped (unified-plan 4.14–4.17); this plan adds none, LLM or…

detail: No new suggestion producers — the suggestion channel shipped (unified-plan 4.14–4.17); this plan adds none, LLM or otherwise.

next: Start T41: No new suggestion producers — the suggestion channel shipped (unified-plan 4.14–4.17); this plan adds none, LLM or…

### T42 — No change to merge semantics beyond the six notes; no builder-, bytecode- or compiler-level work.

detail: No change to merge semantics beyond the six notes; no builder-, bytecode- or compiler-level work.

next: Start T42: No change to merge semantics beyond the six notes; no builder-, bytecode- or compiler-level work.

### T43 — `merge-java/notes.md` stays as the source of record; this plan links to it and does not delete it.

detail: `merge-java/notes.md` stays as the source of record; this plan links to it and does not delete it.

next: Start T43: `merge-java/notes.md` stays as the source of record; this plan links to it and does not delete it.

### T44 — [`merge-java/src/main/java/com/codebuddy/merge/`](../../../../merge-syntax/java/src/main/java/com/codebuddy/merge/):…

detail: [`merge-java/src/main/java/com/codebuddy/merge/`](../../../../merge-syntax/java/src/main/java/com/codebuddy/merge/): `ConflictType.java` (new constant), `ConflictDetectionService.java` (shapes, the contradiction fix), the new `MethodRenameConflictResolver.java` beside `RenameConflictResolver.java`, `MergeConflictResolver.java` / `MergeFileTool.java` (the default split), `MergeReportWriter.java` (the per-line payload), wrap/condition recognition where detection keeps its shapes.

next: Start T44: [`merge-java/src/main/java/com/codebuddy/merge/`](../../../../merge-syntax/java/src/main/java/com/codebuddy/merge/):…

### T45 — [`merge-java/review/`](../../../../merge-syntax/java/review): `src/index.jsx` (the page) and `src_build/` (the build and its tests) —…

detail: [`merge-java/review/`](../../../../merge-syntax/java/review): `src/index.jsx` (the page) and `src_build/` (the build and its tests) — Phase 5.

next: Start T45: [`merge-java/review/`](../../../../merge-syntax/java/review): `src/index.jsx` (the page) and `src_build/` (the build and its tests) —…

### T46 — [`merge-java/src/test/java/com/codebuddy/merge/`](../../../../merge-syntax/java/src/test/java/com/codebuddy/merge): the fixtures above…

detail: [`merge-java/src/test/java/com/codebuddy/merge/`](../../../../merge-syntax/java/src/test/java/com/codebuddy/merge): the fixtures above — 64 test classes today; `ResolverExtensionTest` executes the resolver pattern.

next: Start T46: [`merge-java/src/test/java/com/codebuddy/merge/`](../../../../merge-syntax/java/src/test/java/com/codebuddy/merge): the fixtures above…

### T47 — [`merge-java/docs/resolvers/`](../../../../merge-syntax/java/docs/resolvers): the new and updated resolver docs; the drift test holds…

detail: [`merge-java/docs/resolvers/`](../../../../merge-syntax/java/docs/resolvers): the new and updated resolver docs; the drift test holds the line.

next: Start T47: [`merge-java/docs/resolvers/`](../../../../merge-syntax/java/docs/resolvers): the new and updated resolver docs; the drift test holds…

### T48 — Phase gate: `bun scripts/mvn-jdk25.js -f merge-java/pom.xml test` — the script pins JDK 25 for the build and the test…

detail: Phase gate: `bun scripts/mvn-jdk25.js -f merge-java/pom.xml test` — the script pins JDK 25 for the build and the test fork and passes free-form Maven arguments through; the archive's gates for 4.2/4.3/4.21 used the same `mvn -f merge-java/pom.xml test`. Note what this is *not*: `merge-java` is deliberately outside the recorded gate's module set ([`scripts/lib/gate.js`](../../../../scripts/lib/gate.js) — the gate holds the engine's contract, and the webview, watch, merge-java and arena families stay out), so a root-gate run is not evidence for this module, and this module's suite is never recorded as "gate green".
accepts:
- Phase gate: `bun scripts/mvn-jdk25.js -f merge-java/pom.xml test` — the script pins JDK 25 for

next: Start T48: Phase gate: `bun scripts/mvn-jdk25.js -f merge-java/pom.xml test` — the script pins JDK 25 for the build and the test…

### T49 — Per phase, final: the same command with `clean test` — F-47's lesson: without `clean`, a previous revision's class…

detail: Per phase, final: the same command with `clean test` — F-47's lesson: without `clean`, a previous revision's class files can satisfy a run.

next: Start T49: Per phase, final: the same command with `clean test` — F-47's lesson: without `clean`, a previous revision's class…

### T50 — Phase 5 additionally: `bun test` from `merge-java/review` — its own gate pattern, four-plus page-build and…

detail: Phase 5 additionally: `bun test` from `merge-java/review` — its own gate pattern, four-plus page-build and payload-contract tests — and the page checks per DEC-029: one self-contained file, nothing fetched.
accepts:
- Phase 5 additionally: `bun test` from `merge-java/review` — its own gate pattern, four-plus

next: Start T50: Phase 5 additionally: `bun test` from `merge-java/review` — its own gate pattern, four-plus page-build and…

### T51 — Notes 1, 2, 5 and 6 shipped as detection + resolver behaviour with their fixtures; note 4's verification recorded.

detail: Notes 1, 2, 5 and 6 shipped as detection + resolver behaviour with their fixtures; note 4's verification recorded.

next: Start T51: Notes 1, 2, 5 and 6 shipped as detection + resolver behaviour with their fixtures; note 4's verification recorded.

### T52 — Note 3's per-line view landed on the shipped `merge-java/review` page, base-less blocks included as the degradation…

detail: Note 3's per-line view landed on the shipped `merge-java/review` page, base-less blocks included as the degradation they are.

next: Start T52: Note 3's per-line view landed on the shipped `merge-java/review` page, base-less blocks included as the degradation…

### T53 — All three adjacent findings fixed, or explicitly deferred with a reason in Decisions.

detail: All three adjacent findings fixed, or explicitly deferred with a reason in Decisions.

next: Start T53: All three adjacent findings fixed, or explicitly deferred with a reason in Decisions.

### T54 — Decisions recorded, dated, with reasoning: D1, D2, the kickoff order and the finding scheduling are in above…

detail: Decisions recorded, dated, with reasoning: D1, D2, the kickoff order and the finding scheduling are in above (2026-12-20); what execution still records: D1's tie-break, the wrap-corner handling, and the defect placement.

next: Start T54: Decisions recorded, dated, with reasoning: D1, D2, the kickoff order and the finding scheduling are in above…

### T55 — Traceability: every one of the six notes maps to shipped behaviour or to a recorded decision.

detail: Traceability: every one of the six notes maps to shipped behaviour or to a recorded decision.

next: Start T55: Traceability: every one of the six notes maps to shipped behaviour or to a recorded decision.

### T56 — D1 — the final-indent rule: the re-indenting side wins. When the sides differ only in indentation, no semantic…

detail: D1 — the final-indent rule: the re-indenting side wins. When the sides differ only in indentation, no semantic conflict fires and the merged output keeps the side that re-indented: the formatting change is preserved, the most literal reading of note 1 ("formatting defines final state of indent"). Open sub-point: the tie-break when both sides re-indent differently — proposed default, branch-1 (ours)'s text stands; confirmed when Phase 4 starts.

next: Start T56: D1 — the final-indent rule: the re-indenting side wins. When the sides differ only in indentation, no semantic…

### T57 — D2 — whitespace default: TRIM everywhere. `TRIM_WHITESPACES` becomes the module-wide default —…

detail: D2 — whitespace default: TRIM everywhere. `TRIM_WHITESPACES` becomes the module-wide default — `MergeConflictResolver.Builder`'s default moves from `DEFAULT` to `TRIM_WHITESPACES`, matching `MergeFileTool`. `IGNORE_WHITESPACES` stays opt-in: note 1 asks about indent (leading whitespace), and the policy's javadoc warns that ignoring interior whitespace joins two different expressions.

next: Start T57: D2 — whitespace default: TRIM everywhere. `TRIM_WHITESPACES` becomes the module-wide default —…

### T58 — Kickoff order: Phase 1 first — method-rename recognition, the most self-contained phase; the stale Phase 13 banner fix…

detail: Kickoff order: Phase 1 first — method-rename recognition, the most self-contained phase; the stale Phase 13 banner fix is the plan's docs-only first commit.

next: Start T58: Kickoff order: Phase 1 first — method-rename recognition, the most self-contained phase; the stale Phase 13 banner fix…

### T59 — Adjacent findings: all three scheduled — the detection contradiction, the additive concatenation duplication, and the…

detail: Adjacent findings: all three scheduled — the detection contradiction, the additive concatenation duplication, and the banner correction.

next: Start T59: Adjacent findings: all three scheduled — the detection contradiction, the additive concatenation duplication, and the…

## All tasks done
goal: Implement the plan for merge-java-quality-directions-plan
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
      "title": "Turn the six notes into shipped, tested merge behaviour: indent-only changes stop reading as changes at every entry…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T2",
      "title": "merge so adding indent does not cause the block to be seen as change and formatting defines final state of indent",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T3",
      "title": "recognize when part of code is wrapped in try catch block",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T4",
      "title": "add specialized viewer for current line that shows changes for that line for both sides in 3 rows (local, final,…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T5",
      "title": "recognize when variable was renamed",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T6",
      "title": "recognize when method was renamed",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T7",
      "title": "recognize structural changes — when if condition has additions or removals or wrapped into ()",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T8",
      "title": "1. indent",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T9",
      "title": "2. try-catch wrap",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T10",
      "title": "3. 3-row viewer",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T11",
      "title": "4. variable rename",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T12",
      "title": "5. method rename",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T13",
      "title": "6. structural / if-condition",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T14",
      "title": "Notes 2 and 6 deliver recognition and precise description. Any automation they hint at needs a maintainer decision…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T15",
      "title": "Note 6's `()` sub-case is a semantically neutral formatting fact, not a member structural change. It is grouped with…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T16",
      "title": "Note 4 is shipped behaviour; its phase verifies it and stops.",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T17",
      "title": "Add `METHOD_RENAME(Handling.STICKY)` — a rename is a preference, not a fact, exactly as the variable case's javadoc…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T18",
      "title": "Detection rides the signature-change shape family `ConflictDetectionService` already recognises:…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T19",
      "title": "`MethodRenameConflictResolver` mirrors `RenameConflictResolver`: offer both names, never apply silently, record the…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T20",
      "title": "Per [`ADDING_A_RESOLVER.md`](../../../../merge-syntax/java/ADDING_A_RESOLVER.md): one small class plus one registry line;…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T21",
      "title": "Note 4 verification: `RenameConflictResolver`'s `DECLARATION` pattern is deliberately conservative (a bare identifier…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T22",
      "title": "Recognise `if`-condition changes inside a method body: a term added, a term removed, the condition wrapped in extra…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T23",
      "title": "Additions/removals are semantic: recognition plus a precise description — which terms moved, on which side — stays…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T24",
      "title": "The `()` wrap is formatting: semantically neutral, so it is normalized, not adjudicated. It rides note 1's output…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T25",
      "title": "The known adjacent defect below (the `METHOD_BODY_CHANGE` detection contradiction) lives in the same comparison code;…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T26",
      "title": "Recognise the wrap shape: base block `B`; one side `try { B } catch …`; the other side `B'`.",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T27",
      "title": "Inner edit disjoint from the wrap: offer the composed result — the wrap with the inner change applied — as a `REVIEW`…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T28",
      "title": "Overlapping, or exception-semantics-sensitive: manual with a precise description — what was wrapped, what the catch…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T29",
      "title": "The wrap-only side (other side unchanged) is ordinary one-sided merge, not this phase's work; record the handling of…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T30",
      "title": "The default split — decided (D2, 2026-12-20): TRIM everywhere. `TRIM_WHITESPACES` becomes the module-wide default:…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T31",
      "title": "Proof across entry points: fixtures showing an indent-only difference emits no conflict through the tool, the library…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T32",
      "title": "The output rule — decided (D1, 2026-12-20): the re-indenting side wins. When the comparison ignores the indent, the…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T33",
      "title": "Payload: `MergeReportWriter` carries the per-line composition (segments + `Kind`) for each resolved conflict, so the…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T34",
      "title": "Page: the current line — cursor or selection — renders as three rows (local, final, incoming) with the changed stretch…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T35",
      "title": "The base-less limit: 4.21's finding — a merge-style block has no base, so it can be classified but not composed. Where…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T36",
      "title": "Phases 1–4 are independent of each other except where stated: note 6's `()` case rides note 1's output rule (Phase 4),…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T37",
      "title": "`METHOD_BODY_CHANGE` detection contradiction — `bothEdited` and `oneSideIsPureExtension` are mutually exclusive as…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T38",
      "title": "`CONSTANT_ADD` / `OVERLOAD_ADD` AUTO concatenation duplicates shared lines — the additive resolvers' union path emits…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T39",
      "title": "`IMPLEMENTATION_PLAN.md`'s stale Phase 13 banner — the file calls Phase 13 the module's one open item; the…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T40",
      "title": "No automation of `STRUCTURAL_CHANGE`, `API_INCOMPATIBILITY`, or overlapping `METHOD_BODY_CHANGE` — the inherited…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T41",
      "title": "No new suggestion producers — the suggestion channel shipped (unified-plan 4.14–4.17); this plan adds none, LLM or…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T42",
      "title": "No change to merge semantics beyond the six notes; no builder-, bytecode- or compiler-level work.",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T43",
      "title": "`merge-java/notes.md` stays as the source of record; this plan links to it and does not delete it.",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T44",
      "title": "[`merge-java/src/main/java/com/codebuddy/merge/`](../../../../merge-syntax/java/src/main/java/com/codebuddy/merge/):…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T45",
      "title": "[`merge-java/review/`](../../../../merge-syntax/java/review): `src/index.jsx` (the page) and `src_build/` (the build and its tests) —…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T46",
      "title": "[`merge-java/src/test/java/com/codebuddy/merge/`](../../../../merge-syntax/java/src/test/java/com/codebuddy/merge): the fixtures above…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T47",
      "title": "[`merge-java/docs/resolvers/`](../../../../merge-syntax/java/docs/resolvers): the new and updated resolver docs; the drift test holds…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T48",
      "title": "Phase gate: `bun scripts/mvn-jdk25.js -f merge-java/pom.xml test` — the script pins JDK 25 for the build and the test…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T49",
      "title": "Per phase, final: the same command with `clean test` — F-47's lesson: without `clean`, a previous revision's class…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T50",
      "title": "Phase 5 additionally: `bun test` from `merge-java/review` — its own gate pattern, four-plus page-build and…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T51",
      "title": "Notes 1, 2, 5 and 6 shipped as detection + resolver behaviour with their fixtures; note 4's verification recorded.",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T52",
      "title": "Note 3's per-line view landed on the shipped `merge-java/review` page, base-less blocks included as the degradation…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T53",
      "title": "All three adjacent findings fixed, or explicitly deferred with a reason in Decisions.",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T54",
      "title": "Decisions recorded, dated, with reasoning: D1, D2, the kickoff order and the finding scheduling are in above…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T55",
      "title": "Traceability: every one of the six notes maps to shipped behaviour or to a recorded decision.",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T56",
      "title": "D1 — the final-indent rule: the re-indenting side wins. When the sides differ only in indentation, no semantic…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T57",
      "title": "D2 — whitespace default: TRIM everywhere. `TRIM_WHITESPACES` becomes the module-wide default —…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T58",
      "title": "Kickoff order: Phase 1 first — method-rename recognition, the most self-contained phase; the stale Phase 13 banner fix…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    },
    {
      "id": "T59",
      "title": "Adjacent findings: all three scheduled — the detection contradiction, the additive concatenation duplication, and the…",
      "state": "done",
      "verified": true,
      "at": "2026-12-20"
    }
  ],
  "current": {
    "id": null,
    "goal": "Implement the plan for merge-java-quality-directions-plan",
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
