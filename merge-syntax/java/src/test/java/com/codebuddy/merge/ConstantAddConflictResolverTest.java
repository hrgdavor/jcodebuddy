// {@link com.codebuddy.merge.ConstantAddConflictResolverTest} Tests for the constant conflict resolver.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies that independently added constants coexist, while two definitions of
 * the same name with different values are escalated.
 */
class ConstantAddConflictResolverTest extends AbstractResolverTest {

    private final ConstantAddConflictResolver resolver = new ConstantAddConflictResolver();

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
        return List.of(ConflictType.IMPORT_ADD, ConflictType.VARIABLE_RENAME);
    }

    //#region keeps-independent-constants
    @Test
    @DisplayName("keeps constants that were added independently on each branch")
    void keepsIndependentConstants() {
        ConflictResolution resolution =
            resolver.resolve(ConflictFixtures.sample(ConflictType.CONSTANT_ADD));

        assertEquals(ConflictResolution.ResolutionKind.AUTO, resolution.getKind());
        assertTrue(resolution.getResolvedCode().contains("TIMEOUT_MS"));
        assertTrue(resolution.getResolvedCode().contains("RETRY_DELAY_MS"));
    }
    //#endregion

    //#region escalates-on-differing-values
    @Test
    @DisplayName("escalates when both branches define the same constant differently")
    void escalatesOnDifferingValues() {
        Conflict conflict = new Conflict(ConflictType.CONSTANT_ADD, ConflictFixtures.FILE,
            "same constant, different value",
            "static final int MAX_RETRIES = 3;",
            "static final int MAX_RETRIES = 3;\nstatic final int LIMIT = 10;",
            "static final int MAX_RETRIES = 3;\nstatic final int LIMIT = 99;");

        ConflictResolution resolution = resolver.resolve(conflict);

        assertEquals(ConflictResolution.ResolutionKind.REVIEW, resolution.getKind(),
            "a differing value is a real disagreement, not an additive change");
        assertTrue(resolution.getExplanation().contains("LIMIT"),
            "the explanation must name the offending constant: " + resolution.getExplanation());
    }
    //#endregion

    //#region merges-numbered-role-sequence
    @Test
    @DisplayName("merges a numbered role sequence, keeping every role and renumbering contiguously")
    void mergesNumberedRoleSequence() {
        // The one-sided-insertion shape: branch 1 and branch 2 both declare a `staticRole(N, name)` enum
        // with its `NAME_ORDINAL = N` pair. RIGHT_BETA is renumbered differently on each branch (a
        // collision), RIGHT_GAMMA is branch 1's, RIGHT_DELTA is branch 2's. Picking one side
        // wholesale - what ordinary constants do - would drop RIGHT_DELTA; the sequence merge keeps
        // it and renumbers the union contiguously from branch 1's lowest ordinal.
        Conflict conflict = new Conflict(ConflictType.CONSTANT_ADD, ConflictFixtures.FILE,
            "role sequence renumbered on both branches",
            "",
            String.join("\n\n", role("RIGHT_ALPHA", 64), role("RIGHT_BETA", 65), role("RIGHT_GAMMA", 66)),
            String.join("\n\n", role("RIGHT_ALPHA", 64), role("RIGHT_BETA", 70), role("RIGHT_DELTA", 71)))
            // What the enrichment pass stamps when it locates the coupled count sibling: branch 1's
            // declaration line and the sibling block's region.
            .withCountConstant(new CountConstant("COUNT", Region.spanning(53, 57),
                "\tprivate static final int COUNT = 66;"));

        ConflictResolution resolution = resolver.resolve(conflict);

        assertEquals(ConflictResolution.ResolutionKind.REVIEW, resolution.getKind(),
            "renumbering persisted ordinals is a choice, so it is offered, never applied blind");
        String merged = resolution.getResolvedCode();
        assertTrue(merged.contains("RIGHT_DELTA"),
            "branch 2's unique role must survive the merge, not be dropped: " + merged);
        assertTrue(merged.contains("staticRole( 67, \"RIGHT_DELTA\")"),
            "the appended role takes the next free ordinal: " + merged);
        assertTrue(merged.contains("RIGHT_DELTA_ORDINAL = 67"),
            "the pair keeps staticRole index == _ORDINAL value: " + merged);
        assertTrue(merged.contains("RIGHT_BETA_ORDINAL = 65"),
            "branch 1's ordinal wins for the colliding name: " + merged);
        assertTrue(!merged.contains("RIGHT_BETA_ORDINAL = 70"),
            "branch 2's divergent ordinal must not survive: " + merged);
        assertEquals(1, merged.lines().filter(line -> line.contains("RIGHT_ALPHA =")).count(),
            "the shared role is declared once: " + merged);
        assertTrue(resolution.getExplanation().contains("68"),
            "the explanation states the role count the merge implies: " + resolution.getExplanation());

        // The answer's reach past its own block, written for review: the moved ordinal described,
        // and the count sibling targeted with the code the merge implies.
        assertEquals(2, resolution.getEffects().size(),
            "one renumbering effect and one count effect: " + resolution.getEffects());
        ResolutionEffect renumber = resolution.getEffects().get(0);
        assertEquals("RIGHT_DELTA", renumber.target());
        assertEquals("RIGHT_DELTA ordinal 71 -> 67", renumber.description());
        assertTrue(!renumber.carriesCode() && !renumber.isTargeted(),
            "the moved ordinal is described, not applied to a block of its own: " + renumber);
        ResolutionEffect count = resolution.getEffects().get(1);
        assertEquals("COUNT", count.target());
        assertEquals("COUNT 66 -> 68", count.description());
        assertEquals("\tprivate static final int COUNT = 68;", count.newCode(),
            "the sibling's declaration keeps its own style and takes the implied value");
        assertTrue(count.isTargeted(),
            "the stamped region makes the count effect applicable, not merely readable");
    }

    @Test
    @DisplayName("states the implied count without targeting a block when no count sibling was stamped")
    void unstampedRoleMergeStillStatesTheCount() {
        // Enrichment could not locate the count sibling (no such conflict, or an ambiguous one):
        // the review still learns the count from the explanation, and nothing is applied to a
        // block the resolver never saw.
        Conflict conflict = new Conflict(ConflictType.CONSTANT_ADD, ConflictFixtures.FILE,
            "role sequence with no stamped count sibling",
            "",
            String.join("\n\n", role("RIGHT_ALPHA", 64), role("RIGHT_BETA", 65)),
            String.join("\n\n", role("RIGHT_ALPHA", 64), role("RIGHT_BETA", 70), role("RIGHT_DELTA", 71)));

        ConflictResolution resolution = resolver.resolve(conflict);

        assertTrue(resolution.getExplanation().contains("67"),
            "the explanation still states the implied count: " + resolution.getExplanation());
        assertTrue(resolution.getEffects().stream().noneMatch(e -> "COUNT".equals(e.target())),
            "no effect targets a block the resolver could not locate: " + resolution.getEffects());
        assertEquals(1, resolution.getEffects().size(),
            "only the moved ordinal is described: " + resolution.getEffects());
    }

    @Test
    @DisplayName("leaves an ordinary constant collision on the one-definition-wins path")
    void ordinaryCollisionDoesNotUseTheSequenceMerge() {
        // No staticRole/_ORDINAL pair, so the sequence merge declines and the established
        // "one definition must win" answer stands.
        Conflict conflict = new Conflict(ConflictType.CONSTANT_ADD, ConflictFixtures.FILE,
            "ordinary constants",
            "",
            "static final int MAX_RETRIES = 3;",
            "static final int MAX_RETRIES = 99;");

        ConflictResolution resolution = resolver.resolve(conflict);

        assertEquals(ConflictResolution.ResolutionKind.REVIEW, resolution.getKind());
        assertTrue(resolution.getResolvedCode().contains("MAX_RETRIES = 3"),
            "branch 1's definition wins for an ordinary collision: " + resolution.getResolvedCode());
        assertTrue(resolution.getEffects().isEmpty(),
            "an ordinary collision has no cross-block reach: " + resolution.getEffects());
    }

    /** One numbered role: the enum declaration and its {@code _ORDINAL} pair, as SampleService writes them. */
    private static String role(String name, int ordinal) {
        return "\tpublic static final RoleEnum " + name + " = staticRole( " + ordinal + ", \"" + name + "\");\n"
            + "\tpublic static final int " + name + "_ORDINAL = " + ordinal + ";";
    }
    //#endregion

    //#region treats-identical-definition-as-duplicate
    @Test
    @DisplayName("treats an identically-defined constant as a duplicate")
    void treatsIdenticalDefinitionAsDuplicate() {
        Conflict conflict = new Conflict(ConflictType.CONSTANT_ADD, ConflictFixtures.FILE,
            "same constant, same value",
            "static final int MAX = 1;",
            "static final int MAX = 1;\nstatic final int LIMIT = 10;",
            "static final int MAX = 1;\nstatic final int LIMIT = 10;");

        assertEquals(ConflictResolution.ResolutionKind.AUTO, resolver.resolve(conflict).getKind(),
            "identical additions need no human decision");
    }
    //#endregion

    //#region declines-when-no-constants-present
    @Test
    @DisplayName("declines when neither side adds a constant")
    void declinesWhenNoConstantsPresent() {
        Conflict conflict = new Conflict(ConflictType.CONSTANT_ADD, ConflictFixtures.FILE,
            "no constants", "int total = 0;", "int total = 1;", "int total = 2;");

        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolver.resolve(conflict).getKind());
    }
    //#endregion

    @Test
    @DisplayName("the union emits each shared line once — the concatenation repeated them")
    void unionDoesNotRepeatSharedLines() {
        // Adjacent finding 2 of the quality plan: the union path concatenated the two sides, and
        // both carry the base constant every side already declares, so the shared line was
        // emitted twice — code the compiler rejects. SideUnion takes the common prefix once.
        ConflictResolution resolution =
            resolver.resolve(ConflictFixtures.sample(ConflictType.CONSTANT_ADD));

        String merged = resolution.getResolvedCode();
        assertEquals(1, merged.lines().filter(line -> line.contains("MAX_RETRIES")).count(),
            "the shared base constant must appear exactly once: " + merged);
        assertEquals(1, merged.lines().filter(line -> line.contains("TIMEOUT_MS")).count(),
            "branch 1's addition appears once: " + merged);
        assertEquals(1, merged.lines().filter(line -> line.contains("RETRY_DELAY_MS")).count(),
            "branch 2's addition appears once: " + merged);
    }

    @Test
    @DisplayName("extracts constant names and their declarations")
    void extractsConstants() {
        Map<String, String> constants = ConstantAddConflictResolver.constantsIn(
            "static final int MAX_RETRIES = 3;\npublic static final String NAME = \"x\";\nint local = 1;");

        assertTrue(constants.containsKey("MAX_RETRIES"), "was " + constants.keySet());
        assertTrue(constants.containsKey("NAME"), "was " + constants.keySet());
    }

    //#region extracts-enum-members
    @Test
    @DisplayName("extracts enum members")
    void extractsEnumMembers() {
        Map<String, String> constants = ConstantAddConflictResolver.constantsIn(
            "PENDING,\nACTIVE,\nCLOSED;");

        assertTrue(constants.containsKey("PENDING"), "was " + constants.keySet());
        assertTrue(constants.containsKey("ACTIVE"), "was " + constants.keySet());
    }
    //#endregion

    //#region recommends-keeping-both
    @Test
    @DisplayName("recommends keeping both when nothing collides")
    void recommendsKeepingBoth() {
        FixPath primary =
            resolver.getFixPaths(ConflictFixtures.sample(ConflictType.CONSTANT_ADD)).get(0);
        assertEquals("Keep both", primary.getRecommended());
    }
    //#endregion
}
