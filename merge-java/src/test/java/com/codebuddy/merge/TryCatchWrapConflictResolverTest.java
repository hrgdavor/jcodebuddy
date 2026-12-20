// {@link com.codebuddy.merge.TryCatchWrapConflictResolverTest} Tests for the try/catch wrap conflict resolver.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies the wrap policy: a try/catch wrap whose inner edit is disjoint and whose catch only
 * rethrows is composed for {@code REVIEW}; overlapping edits, or a catch that handles the
 * exception, are described precisely and never composed. The shape question is tested through
 * the same static entry point detection asks, so the description and the detection cannot drift.
 */
class TryCatchWrapConflictResolverTest extends AbstractResolverTest {

    private static final String BASE = ConflictFixtures.TRY_CATCH_WRAP_BASE;
    private static final String WRAP_RETHROW = ConflictFixtures.TRY_CATCH_WRAP_BRANCH1;
    private static final String INNER_EDIT = ConflictFixtures.TRY_CATCH_WRAP_BRANCH2;

    private final TryCatchWrapConflictResolver resolver = new TryCatchWrapConflictResolver();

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

    //#region composes-disjoint-wrap-with-inner-edit
    @Test
    @DisplayName("a disjoint inner edit under a rethrowing catch is composed for review")
    void composesDisjointWrapWithInnerEdit() {
        ConflictResolution resolution =
            resolver.resolve(ConflictFixtures.sample(ConflictType.TRY_CATCH_WRAP));

        assertEquals(ConflictResolution.ResolutionKind.REVIEW, resolution.getKind(),
            "the composition is offered for confirmation, never applied on its own");
        String merged = resolution.getResolvedCode();
        assertTrue(merged.contains("try {"), "the wrap must survive: " + merged);
        assertTrue(merged.contains("catch (RuntimeException e)"), "the clause must survive: " + merged);
        assertTrue(merged.contains("throw e;"), "the rethrow must survive: " + merged);
        assertTrue(merged.contains("total += 1;"),
            "the inner edit must be applied inside the wrap: " + merged);
        assertTrue(resolution.getExplanation().contains("wrapped"),
            "the explanation must say what happened: " + resolution.getExplanation());
    }
    //#endregion

    //#region overlapping-inner-edits-are-described-not-composed
    @Test
    @DisplayName("a side that edited inside the block is described, never composed")
    void overlappingInnerEditsAreDescribedNotComposed() {
        // Branch 1 wrapped the block AND edited inside it; branch 2 edited the same statement
        // differently. The edits cannot be shown disjoint, so the answer describes them.
        String wrappedAndEdited = "try {\n    int total = 0;\n    return total + 1;\n"
            + "} catch (RuntimeException e) {\n    throw e;\n}";
        String otherEdited = "int total = 0;\nreturn total * 2;";
        Conflict conflict = new Conflict(ConflictType.TRY_CATCH_WRAP, ConflictFixtures.FILE,
            "both sides edited inside", BASE, wrappedAndEdited, otherEdited);

        ConflictResolution resolution = resolver.resolve(conflict);

        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            "overlapping edits are a human's decision");
        String offered = offeredText(resolution);
        assertTrue(offered.contains("return total + 1;"),
            "the wrapping side's inner edit must be named: " + offered);
        assertTrue(offered.contains("return total * 2;"),
            "the other side's inner edit must be named: " + offered);
    }
    //#endregion

    //#region handling-catch-is-a-behaviour-change
    @Test
    @DisplayName("a catch that handles the exception is described as a behaviour change")
    void handlingCatchIsABehaviourChange() {
        String wrapHandling = "try {\n    int total = 0;\n    return total;\n"
            + "} catch (RuntimeException e) {\n    total = -1;\n}";
        Conflict conflict = new Conflict(ConflictType.TRY_CATCH_WRAP, ConflictFixtures.FILE,
            "wrap with a handling catch", BASE, wrapHandling, INNER_EDIT);

        ConflictResolution resolution = resolver.resolve(conflict);

        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            "a handling catch changes which exceptions propagate; it is never merged silently");
        String offered = offeredText(resolution);
        assertTrue(offered.contains("total = -1;"),
            "the catch body must be named: " + offered);
        assertTrue(offered.contains("behaviour change"),
            "the behaviour change must be said out loud: " + offered);
    }
    //#endregion

    //#region one-sided-wrap-is-an-ordinary-merge
    @Test
    @DisplayName("a wrap on one side alone is an ordinary merge, not a conflict")
    void oneSidedWrapIsAnOrdinaryMerge() {
        assertTrue(TryCatchWrapConflictResolver.tryCatchWrap(BASE, WRAP_RETHROW, BASE).isEmpty(),
            "branch 1 wrapped and branch 2 changed nothing: the wrapped side simply applies");
        assertTrue(TryCatchWrapConflictResolver.tryCatchWrap(BASE, BASE, WRAP_RETHROW).isEmpty(),
            "the mirror case: branch 2 wrapped, branch 1 changed nothing");
    }
    //#endregion

    //#region two-wrapped-sides-and-finally-are-not-this-shape
    @Test
    @DisplayName("two wrapped sides, and a try/finally with no catch, are not this shape")
    void twoWrappedSidesAndFinallyAreNotThisShape() {
        assertTrue(TryCatchWrapConflictResolver.tryCatchWrap(BASE, WRAP_RETHROW, WRAP_RETHROW)
                .isEmpty(),
            "both sides wrapped identically: agreement, not a conflict");
        String tryFinally = "try {\n    int total = 0;\n    return total;\n"
            + "} finally {\n    cleanup();\n}";
        assertTrue(TryCatchWrapConflictResolver.tryCatchWrap(BASE, tryFinally, INNER_EDIT)
                .isEmpty(),
            "a finally without a catch preserves exception semantics; it is not a wrap");
    }
    //#endregion

    @Test
    @DisplayName("the shared shape question recognises the sample conflict")
    void sharedShapeQuestionRecognisesTheSample() {
        Optional<TryCatchWrapConflictResolver.TryCatchWrap> wrap =
            TryCatchWrapConflictResolver.tryCatchWrap(BASE, WRAP_RETHROW, INNER_EDIT);

        assertTrue(wrap.isPresent(), "detection and the resolver ask this same question");
        assertEquals(1, wrap.get().wrapBranch());
        assertTrue(wrap.get().wrapIsPure(), "the wrapping side changed nothing inside");
        assertTrue(wrap.get().catchesOnlyRethrow());
    }

    /** The text a reviewer reads: the explanation plus every fix path's justification. */
    private static String offeredText(ConflictResolution resolution) {
        StringBuilder text = new StringBuilder(resolution.getExplanation());
        resolution.getAlternativePaths()
            .forEach(path -> text.append(' ').append(path.getJustification()));
        return text.toString();
    }
}