// {@link com.codebuddy.merge.DeleteVsKeepConflictResolverTest} Tests the removal-vs-keep declaration: evidence stated, both readings offered, nothing applied or suggested.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What this resolver may and may not do.
 *
 * <p>The replication fixture is the shape measured on a real merge on 2027-01-01, rebuilt here
 * under <b>neutral names</b>: one branch relocated a group of members to another class, the other
 * kept them in place, and the block read as a one-sided insertion until the base file proved it was
 * a removal. No project code appears in this file or in the resolver, because a replication exists
 * to prove the shape, not to carry anyone's identifiers.
 */
class DeleteVsKeepConflictResolverTest extends AbstractResolverTest {

    private final DeleteVsKeepConflictResolver resolver = new DeleteVsKeepConflictResolver();

    /** The member's declaration line: the identity the base evidence is read by. */
    private static final String KEPT = "\t\tpublic boolean canPong() {";
    /** The member's body line. */
    private static final String BODY = "\t\t\treturn roles.has(RIGHT_PONG_ORDINAL);";
    /** The member's closing brace. */
    private static final String TAIL = "\t\t}";
    /** The keeping side: the complete member the removing side dropped. */
    private static final String KEPT_SIDE = KEPT + "\n" + BODY + "\n" + TAIL;
    /** The base file as the run's evidence: it carried the member. */
    private static final List<String> BASE_FILE = List.of(
        "package com.example.demo;",
        "public class SampleService {",
        KEPT,
        BODY,
        TAIL,
        "}");
    /** A base file that never carried the member: only a sibling member's body. */
    private static final List<String> MIRROR_FILE = List.of(
        "package com.example.demo;",
        "public class SampleService {",
        "\t\tpublic boolean canPing() {",
        "\t\t\treturn roles.has(RIGHT_PING_ORDINAL);",
        "\t\t}",
        "}");

    private static Conflict removal(String base, String first, String second) {
        return new Conflict(ConflictType.ONE_SIDE_ADD, "Widget.java", "posture", base, first, second);
    }

    @Override
    protected ConflictResolver resolverUnderTest() {
        return resolver;
    }

    @Override
    protected Conflict conflictFor(ConflictType type) {
        // The owned type gets the shape's own fixture; a foreign type only needs a conflict the
        // resolver declines without throwing, and the sides are irrelevant there.
        return new Conflict(ConflictType.DELETE_VS_KEEP, "Widget.java", "posture", "", "", KEPT_SIDE);
    }

    @Override
    protected List<ConflictType> unsupportedTypes() {
        return List.of(ConflictType.IMPORT_ADD, ConflictType.STRUCTURAL_CHANGE);
    }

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

    //#region the-registry-covers-the-type
    @Test
    @DisplayName("the registry covers the new type")
    void registryCoversTheType() {
        assertTrue(ConflictResolvers.unhandledTypes(ConflictResolvers.defaultResolvers()).isEmpty(),
            "every type except the unclassified one has an owner");
        assertTrue(ConflictResolvers.find(ConflictResolvers.defaultResolvers(),
            ConflictType.DELETE_VS_KEEP).isPresent());
    }
    //#endregion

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

    //#region an-unprepared-entry-leaves-the-block-with-a-human
    @Test
    @DisplayName("an entry preparation could not place leaves the block manual, naming the reason")
    void anUnpreparedEntryLeavesTheBlockManualNamingTheReason() {
        MovePreparation preparation = new MovePreparation("member", "canPong", "Widget.java",
            "modules/example/PingManagerImpl.java", MovePreparation.Status.AMBIGUOUS,
            "the name matches more than one declaration", 0, false, null, null);
        Conflict conflict = conflictFor(ConflictType.DELETE_VS_KEEP)
            .withBaseEvidence(BASE_FILE)
            .withMovePreparation(preparation);

        ConflictResolution resolution = resolver.resolve(conflict);

        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            "an unplaced change is no answer at all");
        assertTrue(resolution.getExplanation().contains("AMBIGUOUS"),
            "the reason travels with the block: " + resolution.getExplanation());
        assertTrue(resolution.getExplanation().contains("more than one declaration"),
            "the preparer's reason is restated: " + resolution.getExplanation());
    }
    //#endregion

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
}
