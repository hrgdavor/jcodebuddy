// {@link com.codebuddy.merge.ConditionChangeConflictResolverTest} Tests for the condition-change conflict resolver.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies the condition-change policy: a condition both branches changed in
 * different ways is never answered automatically — the resolver declines every
 * resolution and spends its effort on the description, which names the terms
 * each side moved. The shape question is tested through the same static entry
 * point detection asks, so the description and the detection cannot drift.
 */
class ConditionChangeConflictResolverTest extends AbstractResolverTest {

    private static final String BASE = "if (amount > 0 && amount < LIMIT) { charge(); }";
    private static final String BRANCH1 = "if (amount > 0 && amount < LIMIT && !expired) { charge(); }";
    private static final String BRANCH2 = "if (amount > 0 && amount < LIMIT && !refunded) { charge(); }";

    private final ConditionChangeConflictResolver resolver = new ConditionChangeConflictResolver();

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
        return List.of(ConflictType.IMPORT_ADD, ConflictType.STRUCTURAL_CHANGE);
    }

    //#region describes-what-each-side-changed
    @Test
    @DisplayName("declines every resolution but names the terms each side moved")
    void describesWhatEachSideChanged() {
        Conflict conflict = ConflictFixtures.sample(ConflictType.CONDITION_CHANGE);
        ConflictResolution resolution = resolver.resolve(conflict);

        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            "a condition change is substitutive, so no automatic answer exists");

        String offered = resolution.getAlternativePaths().stream()
            .map(path -> path.getJustification())
            .reduce("", (left, right) -> left + " " + right);
        assertTrue(offered.contains("!expired"),
            "branch 1's added term must be named: " + offered);
        assertTrue(offered.contains("!refunded"),
            "branch 2's added term must be named: " + offered);
        assertTrue(offered.contains("amount > 0 && amount < LIMIT"),
            "the base condition must be named: " + offered);
    }
    //#endregion

    //#region one-sided-condition-change-is-ordinary-merge
    @Test
    @DisplayName("a one-sided condition change is an ordinary merge, not a shape")
    void oneSidedConditionChangeIsOrdinaryMerge() {
        List<ConditionChangeConflictResolver.ConditionChange> changes =
            ConditionChangeConflictResolver.changedConditions(BASE, BRANCH1, BASE);

        assertTrue(changes.isEmpty(),
            "only one side changed the condition, so the changed side simply applies: " + changes);
    }
    //#endregion

    //#region paren-wrap-is-normalized-away
    @Test
    @DisplayName("a condition wrapped in extra parentheses is formatting, not a change")
    void parenWrapIsNormalizedAway() {
        // Note 6's () sub-case: both sides wrapped the base condition, nested differently.
        // The normalization strips redundant outer parentheses before comparing, so the
        // two sides read as the same condition and no conflict shape exists.
        String wrappedOnce = "if ((amount > 0 && amount < LIMIT)) { charge(); }";
        String wrappedTwice = "if (((amount > 0 && amount < LIMIT))) { charge(); }";

        List<ConditionChangeConflictResolver.ConditionChange> changes =
            ConditionChangeConflictResolver.changedConditions(BASE, wrappedOnce, wrappedTwice);

        assertTrue(changes.isEmpty(),
            "a paren wrap is semantically neutral and never fires: " + changes);
    }
    //#endregion

    //#region term-removal-is-described
    @Test
    @DisplayName("a removed term is described with the addition it met on the other side")
    void termRemovalIsDescribed() {
        String base = "if (retries > 0 && verbose) { log(); }";
        String branch1 = "if (retries > 0) { log(); }";
        String branch2 = "if (retries > 0 && verbose && urgent) { log(); }";

        List<ConditionChangeConflictResolver.ConditionChange> changes =
            ConditionChangeConflictResolver.changedConditions(base, branch1, branch2);

        assertEquals(1, changes.size(), "the condition was changed differently on both sides: " + changes);
        ConditionChangeConflictResolver.ConditionChange change = changes.get(0);
        assertEquals(List.of("verbose"), change.removedByBranch1(),
            "branch 1 removed the term, and the description must say so");
        assertEquals(List.of(), change.addedByBranch1());
        assertEquals(List.of("urgent"), change.addedByBranch2());
    }
    //#endregion

    @Test
    @DisplayName("a side sharing no term with the base describes a different condition, and is skipped")
    void differentIfsEditedOnEachSideAreNotDescribedAsOneCondition() {
        // The pairing is by position, and position is a weak claim: branch 2 reordered the two
        // ifs and edited one of them, so at index 0 the three sides describe three different
        // conditions. The guard is term overlap — a side sharing no term with the base's
        // condition at that index is not the same condition — and the pair is skipped rather
        // than described wrongly.
        String base = "if (x > 0) { a(); }\nif (y < 0) { b(); }";
        String branch1 = "if (x > 0 && z) { a(); }\nif (y < 0) { b(); }";
        String branch2 = "if (y < 0 && w) { b(); }\nif (x > 0) { a(); }";

        List<ConditionChangeConflictResolver.ConditionChange> changes =
            ConditionChangeConflictResolver.changedConditions(base, branch1, branch2);

        assertTrue(changes.isEmpty(),
            "unpaired conditions are not one change: " + changes);
    }

    @Test
    @DisplayName("an if spelled inside a string literal is not a condition")
    void scannerSkipsIfInsideStringLiteral() {
        String code = "String s = \"if (x > 0)\";\nif (y < 0) { b(); }";

        List<String> conditions = ConditionChangeConflictResolver.conditionsIn(code);

        assertEquals(List.of("y < 0"), conditions,
            "only the real if condition is code: " + conditions);
    }
}