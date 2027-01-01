// {@link com.codebuddy.merge.StatementEditSiblingInsertConflictResolverTest} Tests the composition of an in-place statement edit with sibling statement insertions.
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
 * branch rewrites a call's receiver chain in place (same call, same argument text), the other
 * branch keeps that call and inserts one complete statement after it, before the shared tail.
 */
class StatementEditSiblingInsertConflictResolverTest extends AbstractResolverTest {

    private final StatementEditSiblingInsertConflictResolver resolver = new StatementEditSiblingInsertConflictResolver();

    /** The call statement as the statement side keeps it. */
    private static final String KEPT = "\t\tservice.update(task);";
    /** The same call with a different receiver chain — the edit. */
    private static final String EDITED = "\t\tservice.audit().update(task);";
    /** The statement the statement side inserts after the call. */
    private static final String INSERTED = "\t\twriteAudit(task);";
    /** The shared tail line both sides end with. */
    private static final String TAIL = "\t}";
    /** The statement side: the kept call, the inserted statement, the tail. */
    private static final String STATEMENT_SIDE = KEPT + "\n" + INSERTED + "\n" + TAIL;
    /** The edit side: the rewritten call, the tail. */
    private static final String EDIT_SIDE = EDITED + "\n" + TAIL;

    private static Conflict block(String base, String first, String second) {
        return new Conflict(ConflictType.STATEMENT_EDIT_SIBLING_INSERT, "Widget.java", "position",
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
        return block("", EDIT_SIDE, STATEMENT_SIDE);
    }

    @Override
    protected List<ConflictType> unsupportedTypes() {
        return List.of(ConflictType.IMPORT_ADD, ConflictType.STRUCTURAL_CHANGE);
    }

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

    //#region composes-either-orientation
    @Test
    @DisplayName("composes whichever side carries the edit")
    void composesEitherOrientation() {
        ConflictResolution resolution = resolver.resolve(block("", STATEMENT_SIDE, EDIT_SIDE));
        assertEquals(ConflictResolution.ResolutionKind.REVIEW, resolution.getKind());
        assertTrue(resolution.getResolvedCode().contains(INSERTED),
            resolution.getResolvedCode());
        assertTrue(resolution.getResolvedCode().startsWith(EDITED),
            resolution.getResolvedCode());
    }
    //#endregion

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

    //#region refuses-a-shared-call-and-key
    @Test
    @DisplayName("refuses a shared call-and-key pair between the sides")
    void refusesSharedCallAndKey() {
        // The insertion registers ("alpha", ...) through the same call the edited line registers:
        // disjoint lines registering one key twice is the never-auto-resolved case, however the
        // lines are cut.
        ConflictResolution resolution = resolver.resolve(block("",
            "\t\tservice.audit().put(\"alpha\", one);\n\t}",
            "\t\tregistry.put(\"alpha\", one);\n\t\tregistry.put(\"alpha\", two);\n\t}"));
        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            resolution.getExplanation());
    }
    //#endregion

    //#region refuses-a-stranded-statement
    @Test
    @DisplayName("refuses a statement stranded after a top-level return")
    void refusesStrandedStatement() {
        ConflictResolution resolution = resolver.resolve(block("",
            EDIT_SIDE,
            KEPT + "\n\t\treturn out;\n" + INSERTED + "\n" + TAIL));
        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            resolution.getExplanation());
    }
    //#endregion

    //#region refuses-a-fragment-line
    @Test
    @DisplayName("refuses an inserted line that is a fragment")
    void refusesFragmentLine() {
        ConflictResolution resolution = resolver.resolve(block("",
            EDIT_SIDE,
            KEPT + "\n\t\tcompute(\n" + TAIL));
        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            resolution.getExplanation());
    }
    //#endregion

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

    //#region the-registry-covers-the-type
    @Test
    @DisplayName("the registry covers the new type")
    void registryCoversTheType() {
        assertTrue(ConflictResolvers.unhandledTypes(ConflictResolvers.defaultResolvers()).isEmpty(),
            "every type except the unclassified one has an owner");
        assertTrue(ConflictResolvers.find(ConflictResolvers.defaultResolvers(),
            ConflictType.STATEMENT_EDIT_SIBLING_INSERT).isPresent());
    }
    //#endregion
}