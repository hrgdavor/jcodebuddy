# DeleteVsKeepConflictResolver

Handles `DELETE_VS_KEEP` conflicts — the merge base already carried this content and one branch
**removed it here** while the other kept it: a removal-vs-keep collision. The block's own sides read
as `ONE_SIDE_ADD`'s posture (one empty side, one full side), and detection — which never sees the
base file — names it that way; the base file is what proves the removal, and only the run that
probes the repository holds it, so `MergeFileTool` retypes such blocks once the base evidence is
stamped. The answer is **never composed**: either reading loses something a branch wrote, and a
branch that removes content often **moves** it to another file, in which case keeping the kept side
duplicates the logic in two places. The resolution states the evidence, offers both readings as fix
paths with **no recommended one-click**, and the ported tier never offers a suggestion for this type.
The one exception is a block the **move map** prepared: when a human declared the move and the
preparation pass placed the other side's change at the destination, the prepared removal becomes the
offered `REVIEW` answer for a reviewer to accept (see *When the move map prepared the block*).

Registered in
[`ConflictResolvers.defaultResolvers()`](../../../src/main/java/com/codebuddy/merge/ConflictResolvers.java);
declared handling `MANUAL`, and its declared maximum evidence is `STRUCTURE` (see the
[resolver reference](../README.md) for what that means and why it matters).

## The canonical sample

The shape measured on a real merge on 2027-01-01, rebuilt under **neutral names**: no project code
appears in this page, in the fixture or in the resolver, because a replication exists to prove the
shape, not to carry anyone's identifiers. The measured block was a group of methods one branch
relocated to another class while the other kept them in place; the line merge cut the group as an
"insertion" the removing branch had never seen.

[../../../src/test/java/com/codebuddy/merge/ConflictFixtures.java](../../../src/test/java/com/codebuddy/merge/ConflictFixtures.java#delete-vs-keep-sample)
```java
    //#region delete-vs-keep-sample
    // The removal-vs-keep shape, under neutral names: the merge base carried this member, one branch
    // removed it here (possibly moving it to another class) and the other kept it verbatim. The
    // block's sides read as ONE_SIDE_ADD's posture - one empty side, one full side - and detection,
    // which never sees the base file, names it that way; the base file is what proves the removal,
    // and only the run that probes the repository holds it, so the run retypes the block.
    static final String DELETE_VS_KEEP_BASE = "";
    static final String DELETE_VS_KEEP_BRANCH1 = "";
    static final String DELETE_VS_KEEP_BRANCH2 = "\t\tpublic boolean canPong() {\n\t\t\treturn roles.has(RIGHT_PONG_ORDINAL);\n\t\t}";
    //#endregion
```

## How a block becomes this type

Detection names the block-local posture: one empty side, one full side of complete content —
`ONE_SIDE_ADD`'s reading. That is honest about the block and blind about the history, because
detection never holds the base file by design. The run that probes the repository stamps the base
file's lines onto every detected conflict, and **then** one reclassification pass reads exactly
that evidence: a one-sided block whose inserted content's **identity** — its first significant
line, a member's declaration or a statement's head — the base file already carried is a removal the
empty side performed, not an insertion it performed. The block is retyped here, before resolution,
so the report stops telling an addition story about a removal.

The identity rule is deliberately narrower than the one-sided resolver's any-line guard: a new
member's body routinely mirrors an existing member's, and reading those mirrors as removals would
rename honest insertions. A carried declaration line is the removed content's own declaration,
present where the empty side no longer has it.

## What it decides

**Nothing is composed, and nothing is recommended.** The explanation states the evidence — how many
of the kept side's significant lines the base file carries, and the first line — then the move
caution, then the choice. The fix path offers `Keep the removal`, `Keep the kept side` and `Decide
by hand`, recommending the last: taking the kept side resurrects what the removing branch dropped
(or duplicates it, if the removal was a move), taking the removal discards the kept side's copy, and
no composition proves which the branches intended.

The ported tiers decline to answer for this type as well: with an empty side the word-level merge
composes to the kept side verbatim and would stamp it `PASSED`, presenting a resurrection as a
composed merge. A suggestion channel is for answers worth accepting; this block has none.

[../../../src/test/java/com/codebuddy/merge/DeleteVsKeepConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/DeleteVsKeepConflictResolverTest.java#states-the-removal-with-the-base-evidence)
```java
    //#region states-the-removal-with-the-base-evidence
    @Test
    @DisplayName("states the removal with the base evidence and applies nothing")
    void statesTheRemovalWithTheBaseEvidence() {
        ConflictResolution resolution = resolver.resolve(conflictFor(ConflictType.DELETE_VS_KEEP)
            .withBaseEvidence(BASE_FILE));

        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            "either reading loses a branch's work, so nothing is applied: " + resolution.getExplanation());
        assertTrue(resolution.getExplanation().contains("the merge base already carried this content"),
            "the explanation states the evidence: " + resolution.getExplanation());
        assertTrue(resolution.getExplanation().contains("moves it to another file"),
            "the explanation carries the move caution: " + resolution.getExplanation());
        assertNull(resolution.getSuggestion(),
            "no tier offers an answer for this type");
    }
    //#endregion
```

[../../../src/test/java/com/codebuddy/merge/DeleteVsKeepConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/DeleteVsKeepConflictResolverTest.java#offers-both-readings-without-recommending-one)
```java
    //#region offers-both-readings-without-recommending-one
    @Test
    @DisplayName("offers both readings without recommending one")
    void offersBothReadingsWithoutRecommendingOne() {
        ConflictResolution resolution = resolver.resolve(conflictFor(ConflictType.DELETE_VS_KEEP)
            .withBaseEvidence(BASE_FILE));

        FixPath path = resolution.getAlternativePaths().get(0);
        assertEquals("Choose between the removal and the kept side", path.getDescription());
        assertEquals(List.of("Keep the removal", "Keep the kept side", "Decide by hand"),
            path.getOptions());
        assertEquals("Decide by hand", path.getRecommended(),
            "neither reading is recommended: " + path.getRecommended());
    }
    //#endregion
```

[../../../src/test/java/com/codebuddy/merge/DeleteVsKeepConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/DeleteVsKeepConflictResolverTest.java#the-identity-rule)
```java
    //#region the-identity-rule
    @Test
    @DisplayName("the identity rule reads the declaration, not the body")
    void identityRuleReadsTheDeclarationNotTheBody() {
        assertTrue(DeleteVsKeepConflictResolver.identityCarried(BASE_FILE, List.of(KEPT, TAIL)),
            "the base file carries the member's declaration");
        assertFalse(DeleteVsKeepConflictResolver.identityCarried(MIRROR_FILE, List.of(KEPT, TAIL)),
            "a base file without the declaration is not a removal, however its body reads");
        assertFalse(DeleteVsKeepConflictResolver.identityCarried(BASE_FILE,
            List.of("\t\tservice.audit(task);", TAIL)),
            "an identity the base file never carried is not this shape");
        assertEquals(1, DeleteVsKeepConflictResolver.carriedSignificantCount(BASE_FILE, List.of(KEPT, TAIL)),
            "the tail is punctuation-only and carries no identity");
    }
    //#endregion
```

## The reclassification, and its limits

[../../../src/test/java/com/codebuddy/merge/DeleteVsKeepConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/DeleteVsKeepConflictResolverTest.java#the-run-reclassifies-what-the-base-proves)
```java
    //#region the-run-reclassifies-what-the-base-proves
    @Test
    @DisplayName("the run retypes what the base evidence proves and leaves the rest alone")
    void theRunRetypesWhatTheBaseEvidenceProves() {
        Conflict reclassified = MergeFileTool.reclassifyRemoval(
            removal("", "", KEPT_SIDE).withBaseEvidence(BASE_FILE));
        assertEquals(ConflictType.DELETE_VS_KEEP, reclassified.getType());
        assertTrue(reclassified.getDescription().contains("the merge base carried this content"),
            "the reclassified block carries the evidence in its description: "
                + reclassified.getDescription());

        assertEquals(ConflictType.ONE_SIDE_ADD,
            MergeFileTool.reclassifyRemoval(removal("", "", KEPT_SIDE).withBaseEvidence(MIRROR_FILE)).getType(),
            "a mirrored body without the declaration stays an insertion");
        assertEquals(ConflictType.ONE_SIDE_ADD,
            MergeFileTool.reclassifyRemoval(removal("", "", KEPT_SIDE)).getType(),
            "with no base evidence there is nothing to prove a removal");
        assertEquals(ConflictType.STRUCTURAL_CHANGE,
            MergeFileTool.reclassifyRemoval(new Conflict(ConflictType.STRUCTURAL_CHANGE,
                "Widget.java", "posture", "", "", KEPT_SIDE).withBaseEvidence(BASE_FILE)).getType(),
            "only the one-sided posture is reclassified");
    }
    //#endregion
```

The pass reads the one-sided posture and the base evidence and nothing else. A block whose identity
the base file never carried stays an insertion even when its body mirrors existing code, and a block
with no base evidence at all stays as detected: the retype is a claim about history, and it needs
the history to back it.

## When the move map prepared the block

A human can declare the move up front: `.jcodebuddy/merge-moves.json` at the target repository's
root records what moved from where to where - a member by its unique name, or a whole file - and
[`MovePreparer`](../../../src/main/java/com/codebuddy/merge/MovePreparer.java) reads the three trees
git will merge (the merge base computed the way git computes it, through JGit as a library, never a
subprocess) and places the other side's change in the moved content: a member-level 3-way with the
drift a move refactor allows, or for a file entry the old path's diff applied to the new path. The
pass writes the manifest (`.jcodebuddy/merge-prep.json`), and at kickoff `MergeFileTool` stamps
prepared entries onto the blocks they explain. This resolver reads them off the conflict: the
prepared removal - the empty side verbatim - becomes a `REVIEW` answer carrying the destination
patch and the move-map provenance, for a reviewer to accept. Nothing is applied silently, and an
entry preparation could not place (an ambiguous name, a missing path) leaves the block `MANUAL`
naming the reason.

[../../../src/test/java/com/codebuddy/merge/DeleteVsKeepConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/DeleteVsKeepConflictResolverTest.java#the-prepared-move-becomes-the-offered-answer)
```java
    //#region the-prepared-move-becomes-the-offered-answer
    @Test
    @DisplayName("a prepared move turns the block into a reviewable prepared removal")
    void aPreparedMoveTurnsTheBlockIntoAReviewablePreparedRemoval() {
        MovePreparation preparation = new MovePreparation("member", "canPong", "Widget.java",
            "modules/example/PingManagerImpl.java", MovePreparation.Status.PREPARED, null,
            1, false, "the prepared member text",
            "@@ -1,2 +1,3 @@\n a\n-b\n+B\n c\n");
        Conflict prepared = conflictFor(ConflictType.DELETE_VS_KEEP)
            .withBaseEvidence(BASE_FILE)
            .withMovePreparation(preparation);

        ConflictResolution resolution = resolver.resolve(prepared);

        assertEquals(ConflictResolution.ResolutionKind.REVIEW, resolution.getKind(),
            "the prepared answer is offered for a nod, never applied silently");
        assertEquals("", resolution.getResolvedCode(),
            "the prepared answer keeps the removal: the empty side verbatim");
        assertEquals(ConflictResolution.ResolutionStrategy.PREFER_BRANCH1,
            resolution.getResolutionStrategy(),
            "branch 1 is the empty side here, so the removal is branch 1's version");
        assertTrue(resolution.getExplanation().contains("move map"),
            "the explanation names the provenance: " + resolution.getExplanation());
        assertTrue(resolution.getExplanation().contains("modules/example/PingManagerImpl.java"),
            "the explanation names the destination: " + resolution.getExplanation());
        assertTrue(resolution.getExplanation().startsWith("Accept the prepared removal:"),
            "the card's first sentence is the action, not a narration: " + resolution.getExplanation());
        assertTrue(resolution.getWarnings().isEmpty(),
            "nothing was left behind in this fixture, so no warning: " + resolution.getWarnings());

        FixPath path = resolution.getAlternativePaths().get(0);
        assertEquals("Accept the prepared removal", path.getDescription());
        assertEquals(List.of("Accept the prepared removal", "Keep the kept side", "Decide by hand"),
            path.getOptions());
        assertEquals("Accept the prepared removal", path.getRecommended(),
            "the prepared answer is the recommendation when the move map proves it");
    }

    @Test
    @DisplayName("a change preparation left behind is a warning on the card, not prose in a wall")
    void aLeftBehindChangeIsAWarningOnTheCard() {
        MovePreparation preparedEntry = new MovePreparation("member", "canPong", "Widget.java",
            "modules/example/PingManagerImpl.java", MovePreparation.Status.PREPARED, null,
            0, false, null, null);
        MovePreparation unplaced = new MovePreparation("member", "getNext", "Widget.java",
            "modules/example/PingManagerImpl.java", MovePreparation.Status.UNRESOLVABLE,
            "the other side's change does not locate in the moved copy", 1, false, null, null);
        MovePreparer.Manifest manifest = new MovePreparer.Manifest("base", "ours", "theirs",
            List.of(preparedEntry, unplaced));
        Conflict removal = new Conflict(ConflictType.DELETE_VS_KEEP, "Widget.java", "posture",
            "", "", KEPT_SIDE);
        Conflict stamped = MergeFileTool.withMovePreparation(List.of(removal), manifest).get(0);

        ConflictResolution resolution = resolver.resolve(stamped);

        assertEquals(ConflictResolution.ResolutionKind.REVIEW, resolution.getKind(),
            "a prepared entry still offers the prepared answer beside the trap");
        assertTrue(resolution.getExplanation().contains("getNext"),
            "the card names the member the other side changed: " + resolution.getExplanation());
        assertTrue(resolution.getExplanation().contains("by hand after accepting, or refuse"),
            "the card says the one thing to do about it: " + resolution.getExplanation());
        assertTrue(resolution.getWarnings().stream()
                .anyMatch((warning) -> warning.startsWith("getNext:")),
            "the warning names the entry and the destination: " + resolution.getWarnings());
    }
    //#endregion
```

[../../../src/test/java/com/codebuddy/merge/DeleteVsKeepConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/DeleteVsKeepConflictResolverTest.java#the-kickoff-stamps-the-manifest)
```java
    //#region the-kickoff-stamps-the-manifest
    @Test
    @DisplayName("the kickoff stamps prepared entries onto the blocks they explain")
    void theKickoffStampsPreparedEntriesOntoTheBlocksTheyExplain() {
        MovePreparation member = new MovePreparation("member", "canPong", "Widget.java",
            "modules/example/PingManagerImpl.java", MovePreparation.Status.PREPARED, null,
            1, false, null, null);
        MovePreparation file = new MovePreparation("file", null, "Old.java", "New.java",
            MovePreparation.Status.PREPARED, null, 2, false, null, null);
        MovePreparation leftBehind = new MovePreparation("member", "getNext", "Widget.java",
            "modules/example/PingManagerImpl.java", MovePreparation.Status.UNRESOLVABLE,
            "the other side's change does not locate in the moved copy", 1, false, null, null);
        MovePreparer.Manifest manifest = new MovePreparer.Manifest("base", "ours", "theirs",
            List.of(member, file, leftBehind));

        Conflict removal = new Conflict(ConflictType.DELETE_VS_KEEP, "Widget.java", "posture",
            "", "", KEPT_SIDE);
        List<Conflict> stamped = MergeFileTool.withMovePreparation(List.of(removal), manifest);
        assertEquals(1, stamped.size());
        assertEquals("canPong", stamped.get(0).getMovePreparation().name(),
            "the retyped block carries the entry the move map prepared");
        MoveBlockSummary summary = stamped.get(0).getMoveBlockSummary();
        assertTrue(summary != null, "the retyped block carries the block-level tally too");
        assertEquals(2, summary.declared(), "both entries naming Widget.java are counted: " + summary);
        assertEquals(1, summary.prepared());
        assertEquals(1, summary.unprepared().size());
        assertEquals("getNext", summary.unprepared().get(0).name());
        assertTrue(summary.leavesChangesBehind(),
            "the other side's change inside the unplaced entry is the trap the card must show");

        Conflict elsewhere = new Conflict(ConflictType.DELETE_VS_KEEP, "Elsewhere.java", "posture",
            "", "", KEPT_SIDE);
        assertSame(elsewhere, MergeFileTool.withMovePreparation(List.of(elsewhere), manifest).get(0),
            "a block of another file is never stamped by this map");

        Conflict condition = new Conflict(ConflictType.CONDITION_CHANGE, "Widget.java", "posture",
            "", "", "\t\tif (canPong()) {");
        assertEquals("canPong",
            MergeFileTool.withMovePreparation(List.of(condition), manifest).get(0)
                .getMovePreparation().name(),
            "a block whose side carries the member name is stamped too");

        assertSame(removal, MergeFileTool.withMovePreparation(List.of(removal),
            new MovePreparer.Manifest(null, null, null, List.of())).get(0),
            "an empty manifest leaves the conflicts untouched");
    }
    //#endregion
```

## Boundaries

- **Not this type when the removal is proved differently.** A block the residual already owns, or
  one with two non-empty remainders, is not one-sided and never reaches this reclassification.
- **Not this type without the base file.** Detection-time evidence cannot tell an insertion from a
  removal of base content; the retype happens only where the run holds the base file.
- **Open improvement, recorded 2027-01-01 and deliberately not implemented: following the move
  across files automatically.** Removed members are likely only moved, and usually unique enough to
  find, but following them would be a longer script: check the file the member moved to for changes
  there, and try to apply changes per method, without any old state before the move to compare
  against. Nothing walks the trees to find where a removed member went on its own. The measured case
  (identifiers left out) also showed why the region alone cannot carry it: a field declaration moved
  next to the other fields was auto-resolved by git (removal versus an unchanged side), so neither
  the region nor the sides see an overlap at that line even though it belongs to the same refactor.
- **The human-declared alternative landed the same day.** The move map
  (`.jcodebuddy/merge-moves.json`) and the preparation pass place the other side's change in the
  moved content, and the kickoff offers the prepared removal for acceptance - see *When the move map
  prepared the block* above. What stays open is only the automatic half: the declaration is the
  human's, and an entry the trees contradict is data with a reason, never a guess.

## The ported tier stays out

[../../../src/test/java/com/codebuddy/merge/DeleteVsKeepConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/DeleteVsKeepConflictResolverTest.java#the-ported-tier-offers-nothing-for-this-type)
```java
    //#region the-ported-tier-offers-nothing-for-this-type
    @Test
    @DisplayName("the ported tier offers no suggestion for this type")
    void thePortedTierOffersNoSuggestion(@TempDir Path tempDir) {
        MergeConflictResolver orchestrator = new MergeConflictResolver.Builder()
            .setBranchName("feature-test")
            .setHistoryPath(tempDir.resolve("feature-test"))
            .setTypeContext(TestTypeContexts.jdk())
            .build();

        ConflictResolution resolution = orchestrator.resolve(conflictFor(ConflictType.DELETE_VS_KEEP)
            .withBaseEvidence(BASE_FILE));

        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind());
        assertNull(resolution.getSuggestion(),
            "the kept side would compose to a resurrection stamped PASSED; no answer is offered");
    }
    //#endregion
```