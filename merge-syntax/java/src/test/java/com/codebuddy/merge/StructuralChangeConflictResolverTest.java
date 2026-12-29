// {@link com.codebuddy.merge.StructuralChangeConflictResolverTest} Tests for the structural change resolver.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies that structural change is never guessed at, and that the refusal is
 * still useful: it names what each side does that the other does not.
 */
class StructuralChangeConflictResolverTest extends AbstractResolverTest {

    private final StructuralChangeConflictResolver resolver = new StructuralChangeConflictResolver();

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
        return List.of(ConflictType.IMPORT_ADD, ConflictType.COMMENT_ADD,
            ConflictType.CONSTANT_ADD);
    }

    //#region always-requires-human-decision
    @Test
    @DisplayName("always hands structural change to a human")
    void alwaysRequiresHumanDecision() {
        ConflictResolution resolution =
            resolver.resolve(ConflictFixtures.sample(ConflictType.STRUCTURAL_CHANGE));

        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind());
        assertEquals(ConflictResolution.ResolutionStrategy.MANUAL,
            resolution.getResolutionStrategy());
        assertTrue(resolution.requiresHumanDecision());
        assertFalse(resolution.getAlternativePaths().isEmpty(),
            "a refusal must still tell the reviewer what the options are");
    }
    //#endregion

    //#region emits-manual-marker
    @Test
    @DisplayName("emits the manual marker as the resolved code")
    void emitsManualMarker() {
        ConflictResolution resolution =
            resolver.resolve(ConflictFixtures.sample(ConflictType.STRUCTURAL_CHANGE));

        assertEquals(ConflictResolution.MANUAL_MARKER, resolution.getResolvedCode(),
            "the caller must be able to detect that nothing was applied");
    }
    //#endregion

    //#region describes-both-sides
    @Test
    @DisplayName("describes what each branch does that the other does not")
    void describesBothSides() {
        ConflictResolution resolution =
            resolver.resolve(ConflictFixtures.sample(ConflictType.STRUCTURAL_CHANGE));

        FixPath primary = resolution.getAlternativePaths().get(0);
        assertTrue(primary.getOptions().contains("Apply branch 1"),
            "both sides must be offered: " + primary.getOptions());
        assertTrue(primary.getOptions().contains("Apply branch 2"),
            "both sides must be offered: " + primary.getOptions());
        assertTrue(primary.getImpact().contains("unique"),
            "the impact must quantify what would be discarded: " + primary.getImpact());
    }
    //#endregion

    //#region never-sticky
    @Test
    @DisplayName("never marks a structural resolution as replayable")
    void neverSticky() {
        ConflictResolution resolution =
            resolver.resolve(ConflictFixtures.sample(ConflictType.STRUCTURAL_CHANGE));

        assertFalse(resolution.isSticky(),
            "a one-off structural decision must not be replayed blindly");
        assertFalse(resolution.isReplayable());
    }
    //#endregion

    //#region offers-manual-escape-hatch
    @Test
    @DisplayName("always offers the manual escape hatch")
    void offersManualEscapeHatch() {
        List<FixPath> fixPaths =
            resolver.getFixPaths(ConflictFixtures.sample(ConflictType.STRUCTURAL_CHANGE));

        assertTrue(fixPaths.stream().anyMatch(path ->
                path.getDescription().contains("by hand")),
            "the reviewer must always be able to take it over: " + fixPaths);
    }
    //#endregion

    //#region option-codes-fill-the-editor
    @Test
    @DisplayName("every derivable option carries the code choosing it would apply")
    void derivableOptionsCarryTheirCode() {
        FixPath takeASide = resolver.getFixPaths(
            ConflictFixtures.sample(ConflictType.STRUCTURAL_CHANGE)).get(0);
        FixPath combine = resolver.getFixPaths(
            ConflictFixtures.sample(ConflictType.STRUCTURAL_CHANGE)).get(1);

        // "Apply branch N" is the side's own text: the editor prefills with it instead of asking the
        // reviewer to copy a side out of a <pre> block (A3, 2026-12-24).
        assertEquals(ConflictFixtures.STRUCTURAL_CHANGE_BRANCH1,
            takeASide.getOptionCode("Apply branch 1"));
        assertEquals(ConflictFixtures.STRUCTURAL_CHANGE_BRANCH2,
            takeASide.getOptionCode("Apply branch 2"));

        // The union is branch 1 verbatim plus branch 2's lines branch 1 does not already carry,
        // compared trimmed — a raw concatenation would duplicate the entry both sides have.
        assertEquals(ConflictFixtures.STRUCTURAL_CHANGE_BRANCH1 + "\n"
                + "void process() { audit(); refund(); }",
            combine.getOptionCode("Keep the union of members"),
            "the union deduplicates by trimmed content");
        // An option whose answer the reviewer writes carries no entry.
        assertNull(combine.getOptionCode("Merge member by member"),
            "member-by-member is the reviewer's work, not a derivable code");
    }
    //#endregion

    //#region recommendation-only-when-safe
    @Test
    @DisplayName("the union is recommended only when the base is known and both sides kept it")
    void unionRecommendedOnlyWhenSafe() {
        // The fixture: both sides REWROTE a base line, so a union recommendation would pretend the
        // overlap is harmless. No recommendation.
        assertNull(resolver.getFixPaths(ConflictFixtures.sample(ConflictType.STRUCTURAL_CHANGE))
                .get(1).getRecommended(),
            "a side that dropped a base line makes the union unsafe to recommend");

        // Both sides kept every base line and each added a distinct one: the deduplicated union
        // preserves everything both sides kept, and nothing is discarded — recommend it.
        Conflict kept = new Conflict(ConflictType.STRUCTURAL_CHANGE, ConflictFixtures.FILE,
            "additions", "void a() { }",
            "void a() { }\nvoid b() { }", "void a() { }\nvoid c() { }");
        assertEquals("Keep the union of members",
            resolver.getFixPaths(kept).get(1).getRecommended());
        assertEquals("void a() { }\nvoid b() { }\nvoid c() { }",
            resolver.getFixPaths(kept).get(1).getOptionCode("Keep the union of members"));
    }
    //#endregion

    @Test
    @DisplayName("handles identical branches without incident")
    void handlesIdenticalBranches() {
        Conflict conflict = new Conflict(ConflictType.STRUCTURAL_CHANGE, ConflictFixtures.FILE,
            "identical", "void a() { }", "void a() { }", "void a() { }");

        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolver.resolve(conflict).getKind());
    }

    //#region provable-annotation-and-insertion-union
    @Test
    @DisplayName("a blank base, an annotation-only side and a member-inserting side auto-apply as an ordered union")
    void annotationInsertionAndMemberInsertionCompose() {
        Conflict annotationFirst = new Conflict(ConflictType.STRUCTURAL_CHANGE, ConflictFixtures.FILE,
            "annotation and method", "", "\t@Override", "\tprivate void added() {\n\t}\n");
        ConflictResolution resolution = resolver.resolve(annotationFirst);

        assertEquals(ConflictResolution.ResolutionKind.AUTO, resolution.getKind(),
            resolution.getExplanation());
        assertEquals(ConflictResolution.ResolutionStrategy.KEEP_BOTH, resolution.getResolutionStrategy());
        // The verifier is the gate's job, not the resolver's: apply it here so the test pins that
        // the union it emits passes, instead of reading a status the bare resolver never sets.
        assertEquals(ConflictResolution.Verification.PASSED,
            ResolutionVerifier.structural().verify(annotationFirst, resolution).status(),
            "the union must pass the structural gate");
        assertEquals("\tprivate void added() {\n\t}\n\n\t@Override", resolution.getResolvedCode(),
            "the member first and the annotation last, so the annotation stays attached to the "
                + "declaration that follows the block");
        assertTrue(resolution.getExplanation().contains("disjoint"), resolution.getExplanation());
        assertTrue(resolution.getExplanation().contains("@Override"), resolution.getExplanation());
        assertTrue(resolution.getExplanation().contains("added()"), resolution.getExplanation());
        assertTrue(resolution.getExplanation().length() < 200,
            "the explanation must stay short enough to read: " + resolution.getExplanation());
        assertEquals("Keep the union of members",
            resolver.getFixPaths(annotationFirst).get(1).getRecommended(),
            "the provable union is the safe recommendation");
    }

    @Test
    @DisplayName("the ordering does not depend on which side carries the annotation")
    void annotationOrderIndependentOfBranch() {
        Conflict annotationSecond = new Conflict(ConflictType.STRUCTURAL_CHANGE, ConflictFixtures.FILE,
            "annotation and method", "", "\tprivate void added() {\n\t}\n", "\t@Override");
        ConflictResolution resolution = resolver.resolve(annotationSecond);

        assertEquals(ConflictResolution.ResolutionKind.AUTO, resolution.getKind(),
            resolution.getExplanation());
        assertEquals("\tprivate void added() {\n\t}\n\n\t@Override", resolution.getResolvedCode());
    }

    @Test
    @DisplayName("with a base, a removed annotation and an inserted member compose in place")
    void annotationRemovalAndMemberInsertionCompose() {
        Conflict conflict = new Conflict(ConflictType.STRUCTURAL_CHANGE, ConflictFixtures.FILE,
            "annotation removal", "\t@Override\nvoid d() { }", "void d() { }",
            "\t@Override\nvoid d() { }\nvoid e() { }");
        ConflictResolution resolution = resolver.resolve(conflict);

        assertEquals(ConflictResolution.ResolutionKind.AUTO, resolution.getKind(),
            resolution.getExplanation());
        assertEquals("void d() { }\nvoid e() { }", resolution.getResolvedCode());
    }

    @Test
    @DisplayName("with a base, a replaced annotation and an inserted member compose in place")
    void annotationReplacementAndMemberInsertionCompose() {
        Conflict conflict = new Conflict(ConflictType.STRUCTURAL_CHANGE, ConflictFixtures.FILE,
            "annotation replacement", "\t@Override\nvoid d() { }", "\t@Deprecated\nvoid d() { }",
            "\t@Override\nvoid d() { }\nvoid e() { }");
        ConflictResolution resolution = resolver.resolve(conflict);

        assertEquals(ConflictResolution.ResolutionKind.AUTO, resolution.getKind(),
            resolution.getExplanation());
        assertEquals("\t@Deprecated\nvoid d() { }\nvoid e() { }", resolution.getResolvedCode());
    }

    @Test
    @DisplayName("shapes that are not provable stay manual")
    void unprovableShapesStayManual() {
        // Both sides insert members: a union would need a reviewer's ordering decision, not this shape.
        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolver.resolve(new Conflict(
            ConflictType.STRUCTURAL_CHANGE, ConflictFixtures.FILE, "two members",
            "", "void a() { }", "void b() { }")).getKind());
        // The member side declares nothing: an annotation beside a statement is not this shape.
        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolver.resolve(new Conflict(
            ConflictType.STRUCTURAL_CHANGE, ConflictFixtures.FILE, "annotation and statement",
            "", "\t@Override", "x = 1;")).getKind());
        // Both sides annotation-only: nothing but annotations, and no insertion to compose with.
        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolver.resolve(new Conflict(
            ConflictType.STRUCTURAL_CHANGE, ConflictFixtures.FILE, "annotations",
            "", "\t@Override", "\t@Deprecated")).getKind());
        // The member side drops a base line: its change overlaps the annotation side's space.
        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolver.resolve(new Conflict(
            ConflictType.STRUCTURAL_CHANGE, ConflictFixtures.FILE, "dropped base line",
            "\t@Override\nvoid d() { }", "\t@Deprecated\nvoid d() { }", "void d() { }")).getKind());
    }
    //#endregion
}
