# ArgAddStatementInsertConflictResolver

Handles `ARG_ADD_STATEMENT_INSERT` conflicts — one branch added **entries to a call's argument
list** while the other inserted **complete sibling statements** after that same call. The two edits
live at different granularities of one statement, so the line merge cuts a single hunk
mid-statement and every line-level reading collides them; the composition is forced: the entry
edit applied, the statements after the call's close. The answer carries the same safety bar an IDE
merge accepts for this shape, and its tier follows the module's verification gate rather than the
resolver's confidence: **applied when the gate passes the composition, offered as a one-click
answer when the gate can only skip a mid-statement fragment** — the anchor closes a call whose
opening sits above the region, so a fragment's delimiter balance is inherited, not introduced.
Either way it carries the **IDE-merge credit** (`resolvedBy = ide-merge`) so the record says where
the shape came from instead of letting the tool claim work it did not do.

Registered in
[`ConflictResolvers.defaultResolvers()`](../../../src/main/java/com/codebuddy/merge/ConflictResolvers.java);
declared handling `AUTO`, and its declared maximum evidence is `STRUCTURE` (see the
[resolver reference](../README.md) for what that means and why it matters).

## The canonical sample

The shape measured on a real merge on 2027-01-01, rebuilt under **neutral names**: no project code
appears in this page, in the fixture or in the resolver, because a replication exists to prove the
shape, not to carry anyone's identifiers. The anchor line is a map-building call's last argument
line; one branch appends complete statements after the call's close, the other adds an entry inside
the call, moving the close onto its own new line:

[../../../src/test/java/com/codebuddy/merge/ConflictFixtures.java](../../../src/test/java/com/codebuddy/merge/ConflictFixtures.java#arg-add-statement-insert-sample)
```java
    //#region arg-add-statement-insert-sample
    // The granularity-collision shape, under neutral names: the anchor line is a map-building call's
    // last argument line, and the two sides diverge at different granularities of that one statement —
    // branch 1 appends complete statements after the call's close, branch 2 adds an entry inside the
    // call, moving the close onto its own new line. The line merge cuts one hunk mid-statement; the
    // composition is forced (entry lines inside, statements after).
    static final String ARG_ADD_STATEMENT_INSERT_BASE = "\t\t\"alpha\", data.alpha());";
    static final String ARG_ADD_STATEMENT_INSERT_BRANCH1 = ARG_ADD_STATEMENT_INSERT_BASE
        + "\n\t\tif (flag) out.put(\"extra\", data.extra());\n\t\treturn out;";
    static final String ARG_ADD_STATEMENT_INSERT_BRANCH2 = "\t\t\"alpha\", data.alpha(),\n\t\t\"beta\", data.beta());";
    //#endregion
```

## What it decides

**The gate is the anchor's tail proof.** The two sides are read as a longest common **prefix** —
shared context, taken once — plus each side's **remainder**. Exactly one remainder may be an
*entry edit*: its first line is the shared anchor with the close moved (`);` becomes `,`), its
remaining lines carry no braces, and its last line ends `);` — the call's new close. The other
remainder must be *statement insertions*: each line parses, wrapped as a method-body statement
(the module's parse-only reading, `JavaParse`, no classpath), as exactly one complete statement.
Either side may carry the entry edit; the resolver tries both orientations.

**Independence is proved before anything is applied.** The names the statements introduce must not
be read by the entry lines and vice versa; a shared call name AND a shared string literal across
the sides declines (`DESIGN_NEVER_AUTO_RESOLVED.md` § 5.2's case — disjoint lines registering one
key twice); and no statement may follow a top-level `return` or `throw` in the same region, which
would strand it.

**The composition is the entry side's lines followed by the statement side's lines, verbatim** —
the entry edit inside the call, the statements after its close. `KEEP_BOTH`,
`AnalysisLevel.STRUCTURE`, with the IDE-merge credit on the resolution; the tier follows the
verification gate — `AUTO` when the composition passes it, `REVIEW` (offered on the page as a
one-click answer) when the gate can only skip the fragment's inherited imbalance.

[../../../src/test/java/com/codebuddy/merge/ArgAddStatementInsertConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/ArgAddStatementInsertConflictResolverTest.java#composes-the-entry-edit-and-keeps-the-statements)
```java
    //#region composes-the-entry-edit-and-keeps-the-statements
    @Test
    @DisplayName("composes the entry edit and keeps the statements after the call's close")
    void composesEntryEditAndKeepsStatements() {
        ConflictResolution resolution = resolver.resolve(block("", STATEMENT_SIDE, ENTRY_SIDE));

        assertEquals(ConflictResolution.ResolutionKind.REVIEW, resolution.getKind(),
            "the gate can only skip a mid-statement fragment, so the proven composition is offered "
                + "for confirmation: " + resolution.getExplanation());
        assertEquals(ConflictResolution.ResolutionStrategy.KEEP_BOTH, resolution.getResolutionStrategy());
        assertEquals(AnalysisLevel.STRUCTURE, resolution.getAnalysisLevel());
        assertEquals(String.join("\n", List.of(
            "\t\t\"alpha\", data.alpha(),",
            "\t\t\"beta\", data.beta());",
            "\t\tif (flag) out.put(\"extra\", data.extra());",
            "\t\treturn out;")), resolution.getResolvedCode());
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

[../../../src/test/java/com/codebuddy/merge/ArgAddStatementInsertConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/ArgAddStatementInsertConflictResolverTest.java#credits-the-ide-merge)
```java
    //#region credits-the-ide-merge
    @Test
    @DisplayName("credits the IDE merge, and says so when the run carried no base")
    void creditsIdeMergeAndWarnsWithoutBase() {
        ConflictResolution withoutBase = resolver.resolve(block("", STATEMENT_SIDE, ENTRY_SIDE));
        assertEquals(ConflictResolution.CREDIT_IDE_MERGE, withoutBase.getResolvedBy(),
            "the shape is the one an IDE merge solves when the line merge cannot");
        assertTrue(withoutBase.getExplanation().contains("IDE merge"), withoutBase.getExplanation());
        assertFalse(withoutBase.getWarnings().isEmpty(),
            "with no base side the proof is the two tails' syntax, not history, and says so");

        ConflictResolution withBase = resolver.resolve(block(ANCHOR, STATEMENT_SIDE, ENTRY_SIDE));
        assertEquals(ConflictResolution.CREDIT_IDE_MERGE, withBase.getResolvedBy());
        assertTrue(withBase.getWarnings().isEmpty(),
            "with the base side present the composition rests on history too: "
                + withBase.getWarnings());
        assertEquals(withBase.getResolvedCode(), withoutBase.getResolvedCode());
    }
    //#endregion
```

## What it refuses

It declines whenever the shape is not the granularity collision itself: an anchor whose tails
differ in anything but the moved close (two closings are not an entry edit), an entry remainder
with braces or a line that is not one complete statement (a fragment), a shared call-and-key pair
between the sides, a statement stranded after a top-level `return`, names that cross between the
sides, or neither side carrying the entry-edit tail. Declining routes to the manual fallback, so
an unusual shape is a human's decision rather than a guess.

[../../../src/test/java/com/codebuddy/merge/ArgAddStatementInsertConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/ArgAddStatementInsertConflictResolverTest.java#refuses-anchors-whose-tails-differ)
```java
    //#region refuses-anchors-whose-tails-differ
    @Test
    @DisplayName("refuses anchors whose tails differ in anything but the close")
    void refusesOtherAnchorDifferences() {
        ConflictResolution resolution = resolver.resolve(block("", STATEMENT_SIDE,
            "\t\t\"alpha\", data.alpha());\n\t\t\"beta\", data.beta());"));
        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            "two closings are not an entry edit: " + resolution.getExplanation());
    }
    //#endregion
```

## Detection: the residual vetoes itself

Detection asks the resolver's own gate only when nothing else recognised the block — the same
posture `STATEMENT_ADD` and `ONE_SIDE_ADD` follow — and once this type is recognised the structural
residual suppresses itself for the region: the gate proved the two sides are one shared anchor plus
an entry edit and a sibling insertion, so there is no removed or rewritten content a residual could
still own. A residual restating the shape would be `MANUAL` and a veto on the answer that composes
it.

[../../../src/test/java/com/codebuddy/merge/ArgAddStatementInsertConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/ArgAddStatementInsertConflictResolverTest.java#detection-names-the-shape)
```java
    //#region detection-names-the-shape
    @Test
    @DisplayName("detection names the shape instead of leaving it structural")
    void detectionNamesTheShape() {
        List<Conflict> conflicts = new ConflictDetectionService()
            .detect("Widget.java", "", STATEMENT_SIDE, ENTRY_SIDE);
        assertEquals(1, conflicts.size(), "one conflict, and it is this shape: " + conflicts);
        assertEquals(ConflictType.ARG_ADD_STATEMENT_INSERT, conflicts.get(0).getType());

        List<Conflict> withBase = new ConflictDetectionService()
            .detect("Widget.java", ANCHOR, STATEMENT_SIDE, ENTRY_SIDE);
        assertEquals(1, withBase.size(), withBase.toString());
        assertEquals(ConflictType.ARG_ADD_STATEMENT_INSERT, withBase.get(0).getType());
    }
    //#endregion
```

## Where it stops

- **The proof is syntactic, not type-level.** An entry line that changes which overload the call
  binds to, or a statement whose behaviour depends on the new entry's value, is not seen: the
  reading is OpenRewrite's parser without a classpath, and the independence checks are name-level.
  The honest claim is the granularity separation plus the independence proofs, which is the same
  bar an IDE merge accepts for this shape.
- **The base side is optional, and its absence is reported.** With no base section the composition
  is proved from the two tails' syntax alone; the resolution carries a warning saying exactly that,
  because the proof then covers the lines, not their history.
- **Changes inside a method body are many categories, not one.** This type exists because the
  collision is a granularity collision; a body edit that rewrites a statement, reorders statements
  or touches two granularities at once is not this shape, and the structural residual keeps it.
- **The reviewer can still refuse.** The answer is applied, but it is offered on the page with its
  credit and its fix paths, and a refusal is recorded like any other decision. Where the gate can
  only skip the fragment's inherited balance, the same proven composition travels as the offered
  answer instead of the applied one — an answer nobody can verify is offered, not applied.
