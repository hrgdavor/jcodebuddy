# StatementEditSiblingInsertConflictResolver

Handles `STATEMENT_EDIT_SIBLING_INSERT` conflicts — one branch **rewrote one statement line in
place** (the same target call with the same argument text, a different receiver path in front of it)
while the other branch **kept that line and inserted complete sibling statements after it**, before
a shared tail line. The two edits touch the same statement at different positions, so the line
merge cuts one hunk over both and every line-level reading collides them; the composition is
forced: the edited line, the inserted statements, the shared tail taken once. The answer carries the
same safety bar an IDE merge accepts for this shape, and its tier follows the module's verification
gate rather than the resolver's confidence: **applied when the gate passes the composition, offered
as a one-click answer when the gate can only skip a mid-statement fragment** — the shared tail
closes a block whose opening sits above the region, so a fragment's delimiter balance is inherited,
not introduced. Either way it carries the **IDE-merge credit** (`resolvedBy = ide-merge`) so the
record says where the shape came from instead of letting the tool claim work it did not do.

Registered in
[`ConflictResolvers.defaultResolvers()`](../../../src/main/java/com/codebuddy/merge/ConflictResolvers.java);
declared handling `AUTO`, and its declared maximum evidence is `STRUCTURE` (see the
[resolver reference](../README.md) for what that means and why it matters).

## The canonical sample

The shape measured on a real merge on 2027-01-01, rebuilt under **neutral names**: no project code
appears in this page, in the fixture or in the resolver, because a replication exists to prove the
shape, not to carry anyone's identifiers. The anchor line is one call statement; one branch
re-points its receiver chain in place, the other keeps the line and inserts one statement after it:

[../../../src/test/java/com/codebuddy/merge/ConflictFixtures.java](../../../src/test/java/com/codebuddy/merge/ConflictFixtures.java#statement-edit-sibling-insert-sample)
```java
    //#region statement-edit-sibling-insert-sample
    // The position-collision shape, under neutral names: the anchor line is one call statement, and
    // the two sides diverge at different positions of it — branch 1 rewrites the receiver chain in
    // place (same call, same argument text), branch 2 keeps the line and inserts one complete
    // statement after it, before the shared tail. The line merge cuts one hunk over both; the
    // composition is forced (edited line, insertions, tail once).
    static final String STATEMENT_EDIT_SIBLING_INSERT_BASE = "\t\tservice.update(task);\n\t}";
    static final String STATEMENT_EDIT_SIBLING_INSERT_BRANCH1 = "\t\tservice.audit().update(task);\n\t}";
    static final String STATEMENT_EDIT_SIBLING_INSERT_BRANCH2 = "\t\tservice.update(task);\n\t\twriteAudit(task);\n\t}";
    //#endregion
```

## What it decides

**The gate is the shared tail plus the target-call proof.** The two sides must end with at least
one identical (comparison-policy) line — the block's closing brace or whatever follows the region —
and the composition keeps that tail exactly once, from the side that kept the call's line. The edit
side's head must be exactly one line; the statement side's head is that same statement plus at
least one inserted line. Both versions of the statement must end in a semicolon, and their **target
call must be the same**: the last top-level call before the semicolon — name and full argument
text, brackets matched backwards from the close so nested argument calls land inside — is
textually identical on both sides. The whole difference is the receiver expression in front of it,
and the two receivers must actually differ (one of them is not an edit at all).

**Every line parses, and the sides do not interact.** The kept line, the rewritten line and each
inserted line are read wrapped as a method-body statement (OpenRewrite's parser, no classpath) as
exactly one complete statement, semicolon terminator included. No name the insertions introduce is
read by the edited line; the insertions and the edited line share no call name AND string literal
(`DESIGN_NEVER_AUTO_RESOLVED.md` § 5.2's case — disjoint lines registering one key twice); and no
inserted statement follows a top-level `return` or `throw` of the same side, which would strand it.

**The composition is the edited line, then the inserted statements, then the shared tail** —
verbatim from the sides that wrote them. `KEEP_BOTH`, `AnalysisLevel.STRUCTURE`, with the IDE-merge
credit on the resolution; the tier follows the verification gate — `AUTO` when the composition
passes it, `REVIEW` (offered on the page as a one-click answer) when the gate can only skip the
fragment's inherited imbalance.

[../../../src/test/java/com/codebuddy/merge/StatementEditSiblingInsertConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/StatementEditSiblingInsertConflictResolverTest.java#composes-the-edited-call-and-the-inserted-statements)
```java
    //#region composes-the-edited-call-and-the-inserted-statements
    @Test
    @DisplayName("composes the edited call and keeps the statements inserted after it")
    void composesEditedCallAndInsertedStatements() {
        ConflictResolution resolution = resolver.resolve(block("", EDIT_SIDE, STATEMENT_SIDE));

        assertEquals(ConflictResolution.ResolutionKind.REVIEW, resolution.getKind(),
            "the gate can only skip a mid-statement fragment, so the proven composition is offered "
                + "for confirmation: " + resolution.getExplanation());
        assertEquals(ConflictResolution.ResolutionStrategy.KEEP_BOTH, resolution.getResolutionStrategy());
        assertEquals(AnalysisLevel.STRUCTURE, resolution.getAnalysisLevel());
        assertEquals(String.join("\n", List.of(EDITED, INSERTED, TAIL)), resolution.getResolvedCode());
    }
    //#endregion
```

## The credit: whose answer this is

The resolution records `resolvedBy = ide-merge`
([`ConflictResolution.CREDIT_IDE_MERGE`](../../../src/main/java/com/codebuddy/merge/ConflictResolution.java)):
this is the shape an IDE merge tool solves when the line merge cannot, and the credit travels with
the answer — the report prints it, the history store records it, the review page shows it — so an
IDE-composed answer is never recorded as the tool's own work. When the run carried no base side,
the resolution also carries a warning: the proof is then the two tails' syntax, not the region's
history, and says so.

[../../../src/test/java/com/codebuddy/merge/StatementEditSiblingInsertConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/StatementEditSiblingInsertConflictResolverTest.java#credits-the-ide-merge)
```java
    //#region credits-the-ide-merge
    @Test
    @DisplayName("credits the IDE merge, and says so when the run carried no base")
    void creditsIdeMergeAndWarnsWithoutBase() {
        ConflictResolution withoutBase = resolver.resolve(block("", EDIT_SIDE, STATEMENT_SIDE));
        assertEquals(ConflictResolution.CREDIT_IDE_MERGE, withoutBase.getResolvedBy(),
            "the shape is the one an IDE merge solves when the line merge cannot");
        assertTrue(withoutBase.getExplanation().contains("IDE merge"), withoutBase.getExplanation());
        assertFalse(withoutBase.getWarnings().isEmpty(),
            "with no base side the proof is the two tails' syntax, not history, and says so");

        ConflictResolution withBase = resolver.resolve(block(KEPT + "\n" + TAIL, EDIT_SIDE, STATEMENT_SIDE));
        assertEquals(ConflictResolution.CREDIT_IDE_MERGE, withBase.getResolvedBy());
        assertTrue(withBase.getWarnings().isEmpty(),
            "with the base side present the composition rests on history too: "
                + withBase.getWarnings());
        assertEquals(withBase.getResolvedCode(), withoutBase.getResolvedCode());
    }
    //#endregion
```

## What it refuses

It declines whenever the shape is not the position collision itself: no shared tail line, an edit
side with more than one head line, two versions of the line whose target call differs (name or
argument text — a different call is not a receiver edit), equal or empty receivers, a line that is
a fragment or more than one statement, insertions sharing a call-and-key pair with the edited line,
a name the insertions introduce that the edited line reads, or a statement stranded after a
top-level return. Declining routes to the manual fallback, so an unusual shape is a human's
decision rather than a guess.

[../../../src/test/java/com/codebuddy/merge/StatementEditSiblingInsertConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/StatementEditSiblingInsertConflictResolverTest.java#refuses-a-different-target-call)
```java
    //#region refuses-a-different-target-call
    @Test
    @DisplayName("refuses when the two versions of the line are not the same call")
    void refusesDifferentTargetCall() {
        ConflictResolution resolution = resolver.resolve(block("",
            "\t\tservice.audit().refresh(task);\n\t}", STATEMENT_SIDE));
        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            "a different target call is not a receiver edit: " + resolution.getExplanation());
    }
    //#endregion
```

## Detection: the residual vetoes itself

Detection asks the resolver's own gate only when nothing else recognised the block — the same
posture `STATEMENT_ADD`, `ONE_SIDE_ADD` and `ARG_ADD_STATEMENT_INSERT` follow — and once this type
is recognised the structural residual suppresses itself for the region: the gate proved the two
sides are one shared tail plus an edited call line and sibling insertions, so there is no removed
or rewritten content a residual could still own. A residual restating the shape would be `MANUAL`
and a veto on the answer that composes it.

[../../../src/test/java/com/codebuddy/merge/StatementEditSiblingInsertConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/StatementEditSiblingInsertConflictResolverTest.java#detection-names-the-shape)
```java
    //#region detection-names-the-shape
    @Test
    @DisplayName("detection names the shape instead of leaving it structural")
    void detectionNamesTheShape() {
        List<Conflict> conflicts = new ConflictDetectionService()
            .detect("Widget.java", "", EDIT_SIDE, STATEMENT_SIDE);
        assertEquals(1, conflicts.size(), "one conflict, and it is this shape: " + conflicts);
        assertEquals(ConflictType.STATEMENT_EDIT_SIBLING_INSERT, conflicts.get(0).getType());

        List<Conflict> withBase = new ConflictDetectionService()
            .detect("Widget.java", KEPT + "\n" + TAIL, EDIT_SIDE, STATEMENT_SIDE);
        assertEquals(1, withBase.size(), withBase.toString());
        assertEquals(ConflictType.STATEMENT_EDIT_SIBLING_INSERT, withBase.get(0).getType());
    }
    //#endregion
```

## Where it stops

- **The target-call proof is textual.** The last top-level call is matched backwards from the
  semicolon with depth counting; a string literal containing brackets could misread the scan, and
  the conservative direction is a miss (the shape declines), never a wrong composition. The parse
  gate still reads every line as a whole statement.
- **The proof is not type-level.** An overload picked by argument types, or a receiver whose method
  behaves differently per argument, is not seen: the reading is OpenRewrite's parser without a
  classpath, and the independence checks are name-level. The honest claim is the position
  separation plus the independence proofs, which is the same bar an IDE merge accepts for this
  shape.
- **The base side is optional, and its absence is reported.** With no base section the composition
  is proved from the two tails' syntax alone; the resolution carries a warning saying exactly that,
  because the proof then covers the lines, not their history.
- **The shared tail is taken from the statement side verbatim.** The two sides' tail lines are
  equal under the run's comparison policy; the composition keeps the statement side's raw text,
  the side that kept the call's surrounding lines.
- **The reviewer can still refuse.** The answer is offered on the page with its credit and its fix
  paths, and a refusal is recorded like any other decision. Where the gate can only skip the
  fragment's inherited balance, the same proven composition travels as the offered answer instead
  of the applied one — an answer nobody can verify is offered, not applied.