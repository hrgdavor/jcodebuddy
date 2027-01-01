// {@link com.codebuddy.merge.ArgAddStatementInsertConflictResolverTest} Tests the composition of an argument-entry addition with sibling statement insertions.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What this resolver may and may not compose.
 *
 * <p>The replication fixture is the shape measured on a real merge on 2027-01-01, rebuilt here
 * under <b>neutral names</b>: no project code appears in this file or in the resolver, because a
 * replication exists to prove the shape, not to carry anyone's identifiers. The shape itself: one
 * branch inserts two statements after a map-building call, the other adds one entry inside the same
 * call, so the anchor line's close moves onto the new entry line and the line merge cuts one hunk
 * mid-statement.
 */
class ArgAddStatementInsertConflictResolverTest extends AbstractResolverTest {

    private final ArgAddStatementInsertConflictResolver resolver = new ArgAddStatementInsertConflictResolver();

    /** The call's last argument line, as the base and the statement side carry it. */
    private static final String ANCHOR = "\t\t\"alpha\", data.alpha());";
    /** The statement side: the anchor, then two complete statements after the call. */
    private static final String STATEMENT_SIDE = ANCHOR
        + "\n\t\tif (flag) out.put(\"extra\", data.extra());"
        + "\n\t\treturn out;";
    /** The entry side: the anchor with its close moved, then the entry line carrying the new close. */
    private static final String ENTRY_SIDE = "\t\t\"alpha\", data.alpha(),"
        + "\n\t\t\"beta\", data.beta());";

    private static Conflict block(String base, String first, String second) {
        return new Conflict(ConflictType.ARG_ADD_STATEMENT_INSERT, "Widget.java", "granularity",
            base, first, second);
    }

    @Override
    protected ConflictResolver resolverUnderTest() {
        return resolver;
    }

    @Override
    protected Conflict conflictFor(ConflictType type) {
        // The owned type gets the shape's own fixture; a foreign type only needs a conflict the
        // resolver declines without throwing, and the sides are irrelevant there.
        return block("", STATEMENT_SIDE, ENTRY_SIDE);
    }

    @Override
    protected List<ConflictType> unsupportedTypes() {
        return List.of(ConflictType.IMPORT_ADD, ConflictType.STRUCTURAL_CHANGE);
    }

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

    //#region composes-either-orientation
    @Test
    @DisplayName("composes whichever side carries the entry edit")
    void composesEitherOrientation() {
        ConflictResolution resolution = resolver.resolve(block("", ENTRY_SIDE, STATEMENT_SIDE));
        assertEquals(ConflictResolution.ResolutionKind.REVIEW, resolution.getKind());
        assertTrue(resolution.getResolvedCode().contains("\"beta\", data.beta());"),
            resolution.getResolvedCode());
        assertTrue(resolution.getResolvedCode().endsWith("return out;"),
            resolution.getResolvedCode());
    }
    //#endregion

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

    //#region refuses-a-shared-call-and-key
    @Test
    @DisplayName("refuses a shared call-and-key pair between the sides")
    void refusesSharedCallAndKey() {
        // The statement side registers ("beta", beta()) where the entry line does: disjoint lines
        // registering one key twice is the never-auto-resolved case, however the lines are cut.
        ConflictResolution resolution = resolver.resolve(block("",
            ANCHOR + "\n\t\tout.put(\"beta\", data.beta());\n\t\treturn out;", ENTRY_SIDE));
        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            resolution.getExplanation());
    }
    //#endregion

    //#region refuses-a-stranded-statement
    @Test
    @DisplayName("refuses a statement stranded after a top-level return")
    void refusesStrandedStatement() {
        ConflictResolution resolution = resolver.resolve(block("",
            ANCHOR + "\n\t\treturn out;\n\t\tif (flag) out.put(\"extra\", data.extra());",
            ENTRY_SIDE));
        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            resolution.getExplanation());
    }
    //#endregion

    //#region refuses-a-fragment-line
    @Test
    @DisplayName("refuses a statement line that is a fragment")
    void refusesFragmentLine() {
        ConflictResolution resolution = resolver.resolve(block("",
            ANCHOR + "\n\t\tcompute(", ENTRY_SIDE));
        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            resolution.getExplanation());
    }
    //#endregion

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

    //#region the-registry-covers-the-type
    @Test
    @DisplayName("the registry covers the new type")
    void registryCoversTheType() {
        assertTrue(ConflictResolvers.unhandledTypes(ConflictResolvers.defaultResolvers()).isEmpty(),
            "every type except the unclassified one has an owner");
        assertTrue(ConflictResolvers.find(ConflictResolvers.defaultResolvers(),
            ConflictType.ARG_ADD_STATEMENT_INSERT).isPresent());
    }
    //#endregion
}
