// {@link com.codebuddy.merge.MethodRenameConflictResolverTest} Tests for the method rename conflict resolver.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies the method-rename policy, which is the variable-rename policy at the
 * method level: a rename is never applied silently, the competing names are
 * offered, the pick is recorded and replayed on the next update, and every
 * ambiguous shape is declined rather than guessed at.
 */
class MethodRenameConflictResolverTest extends AbstractResolverTest {

    private static final String BRANCH = "feature";

    @TempDir
    Path tempDir;

    private final MethodRenameConflictResolver resolver = new MethodRenameConflictResolver();

    @Override
    protected ConflictResolver resolverUnderTest() {
        return resolver;
    }

    @Override
    protected Conflict conflictFor(ConflictType type) {
        return ConflictFixtures.sample(type);
    }

    @Override
    protected List<ConflictType> unsupportedTypes() {
        return List.of(ConflictType.IMPORT_ADD, ConflictType.COMMENT_ADD);
    }

    //#region offers-competing-names
    @Test
    @DisplayName("never renames silently, but offers the competing method names")
    void offersCompetingNames() {
        Conflict conflict = ConflictFixtures.sample(ConflictType.METHOD_RENAME);
        ConflictResolution resolution = resolver.resolve(conflict);

        assertEquals(ConflictResolution.ResolutionKind.REVIEW, resolution.getKind(),
            "a rename is a preference, so a reviewer confirms it");
        assertTrue(resolution.isSticky(),
            "a rename decision must be replayable on the next update");
        assertTrue(resolution.isReplayable());
        assertTrue(resolution.getExplanation().contains("chargeTotal"),
            "branch 1's name must be named: " + resolution.getExplanation());
        assertTrue(resolution.getExplanation().contains("invoiceTotal"),
            "branch 2's name must be named: " + resolution.getExplanation());
        assertTrue(resolution.getExplanation().contains("computeTotal"),
            "the base name must be named: " + resolution.getExplanation());
    }
    //#endregion

    //#region replays-recorded-pick
    @Test
    @DisplayName("the reviewer's pick replays on the next base-branch update")
    void replaysRecordedPick() {
        Conflict conflict = ConflictFixtures.sample(ConflictType.METHOD_RENAME);

        // A human picks branch 1's name and agrees to remember it.
        ConflictResolution decision = ConflictResolution.builder()
            .filePath(conflict.getFilePath())
            .type(conflict.getType())
            .baseCode(conflict.getBaseCode())
            .branch1Code(conflict.getBranch1Code())
            .branch2Code(conflict.getBranch2Code())
            .resolvedCode(conflict.getBranch1Code())
            .resolutionStrategy(ConflictResolution.ResolutionStrategy.STICKY_REPLAY)
            .kind(ConflictResolution.ResolutionKind.DEFERRED)
            .explanation("Reviewer chose branch 1's name")
            .sticky(true)
            .branchName(BRANCH)
            .build();

        MergeConflictResolver withHistory = new MergeConflictResolver.Builder()
            .setBranchName(BRANCH)
            .setHistoryPath(tempDir.resolve(BRANCH))
            .setTypeContext(TestTypeContexts.jdk())
            .build();
        withHistory.recordDecision(conflict, decision);

        // A later update of the same branch sees the same conflict.
        ConflictResolution replayed = new MergeConflictResolver.Builder()
            .setBranchName(BRANCH)
            .setHistoryPath(tempDir.resolve(BRANCH))
            .setTypeContext(TestTypeContexts.jdk())
            .build()
            .resolve(conflict);

        assertEquals(ConflictResolution.ResolutionKind.DEFERRED, replayed.getKind(),
            "a recorded decision must be replayed, not re-litigated");
        assertEquals(ConflictResolution.ResolutionStrategy.STICKY_REPLAY,
            replayed.getResolutionStrategy());
        assertEquals(conflict.getFilePath(), replayed.getFilePath(),
            "the replayed decision must be re-anchored to the incoming file");
    }
    //#endregion

    //#region declines-when-names-agree
    @Test
    @DisplayName("declines when both branches rename to the same name")
    void declinesWhenNamesAgree() {
        Conflict conflict = new Conflict(ConflictType.METHOD_RENAME, ConflictFixtures.FILE,
            "same rename",
            "void computeTotal() { }", "void chargeTotal() { }", "void chargeTotal() { }");

        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolver.resolve(conflict).getKind(),
            "an agreed rename is not a conflict");
    }
    //#endregion

    //#region declines-ambiguous-shape
    @Test
    @DisplayName("declines when one side holds two candidates for the rename")
    void declinesAmbiguousShape() {
        Conflict conflict = new Conflict(ConflictType.METHOD_RENAME, ConflictFixtures.FILE,
            "two candidates on one side",
            "void computeTotal() { }",
            "void chargeTotal() { }\nvoid invoiceTotal() { }",
            "void invoiceTotal() { }");

        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolver.resolve(conflict).getKind(),
            "an ambiguity is a human's decision, not a guess");
    }
    //#endregion

    //#region declines-one-sided-rename
    @Test
    @DisplayName("declines when one side kept the base name")
    void declinesOneSidedRename() {
        Conflict conflict = new Conflict(ConflictType.METHOD_RENAME, ConflictFixtures.FILE,
            "one side kept the base name",
            "void computeTotal() { }", "void computeTotal() { }", "void invoiceTotal() { }");

        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolver.resolve(conflict).getKind(),
            "a one-sided rename is an ordinary merge, not a conflict to arbitrate");
    }
    //#endregion

    //#region offers-to-remember-decision
    @Test
    @DisplayName("offers to remember the decision")
    void offersToRememberDecision() {
        List<FixPath> fixPaths = resolver.getFixPaths(ConflictFixtures.sample(ConflictType.METHOD_RENAME));

        assertTrue(fixPaths.stream().anyMatch(path -> path.getDescription().toLowerCase().contains("sticky")),
            "the reviewer must be able to make the choice permanent: " + fixPaths);
    }
    //#endregion
}