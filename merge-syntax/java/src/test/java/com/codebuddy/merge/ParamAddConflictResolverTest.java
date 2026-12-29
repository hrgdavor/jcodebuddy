package com.codebuddy.merge;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The parameter-addition shape: the two sides' pure insertions, the union's order, and every way
 * the shape declines. The cases are the ones the ask of 2026-12-28 carried — the real
 * {@code DispatchModule.contribute} block, base unknown and all — plus the refusals that keep a guess
 * from becoming a merge.
 */
class ParamAddConflictResolverTest {

    /** The real block's shape: a shared parameter, one insertion before it, one after, no base section. */
    private static final String REAL_OURS = """
            PolicyA policyA,
            PolicyB policyB){
            """;
    private static final String REAL_THEIRS = """
            PolicyB policyB,
            PolicyC policyC){
            """;

    //#region unions-each-insertion-at-its-own-position
    @Test
    @DisplayName("the DispatchModule shape: both insertions kept, each at its own position, base inferred")
    void theRealShapeUnionsWithEachInsertionAtItsOwnPosition() {
        Optional<ParamAddConflictResolver.ParamAdd> shape =
            ParamAddConflictResolver.paramAdd("", REAL_OURS, REAL_THEIRS, false);

        assertTrue(shape.isPresent(), "the block is the shape: " + shape);
        ParamAddConflictResolver.ParamAdd facts = shape.get();
        assertTrue(facts.baseInferred(), "a default-style block carries no base section");
        assertEquals(List.of("PolicyB policyB"), facts.baseParams(),
            "the lines both sides kept are the base");
        assertEquals(List.of("PolicyA policyA"), facts.oursAdded());
        assertEquals(List.of("PolicyC policyC"), facts.theirsAdded());
        assertEquals(List.of("policyA", "policyB", "policyC"),
            facts.markerNames(), "the union of both sides' names");

        // The union is the sides' own lines with the commas rebuilt: the shared entry gains the
        // comma theirs wrote, the closer goes back on the last line, the indent is the sides' own.
        assertEquals("""
                PolicyA policyA,
                PolicyB policyB,
                PolicyC policyC){
                """, facts.unionCode());
    }
    //#endregion

    @Test
    @DisplayName("a known base is compared three-way, not inferred")
    void aKnownBaseIsComparedThreeWay() {
        String base = """
                Foo foo,
                Bar bar){
                """;
        String ours = """
                Foo foo,
                Baz baz,
                Bar bar){
                """;
        String theirs = """
                Foo foo,
                Bar bar,
                Quux quux){
                """;
        Optional<ParamAddConflictResolver.ParamAdd> shape =
            ParamAddConflictResolver.paramAdd(base, ours, theirs, true);

        assertTrue(shape.isPresent(), "the block is the shape: " + shape);
        assertFalse(shape.get().baseInferred());
        assertEquals(List.of("Foo foo", "Bar bar"), shape.get().baseParams());
        assertEquals(List.of("Baz baz"), shape.get().oursAdded());
        assertEquals(List.of("Quux quux"), shape.get().theirsAdded());
        assertEquals("""
                Foo foo,
                Baz baz,
                Bar bar,
                Quux quux){
                """, shape.get().unionCode());
    }

    @Test
    @DisplayName("both sides inserting at the same position is deterministic: ours first")
    void samePositionInsertionsAreOursFirst() {
        String base = """
                Bar bar){
                """;
        String ours = """
                Baz baz,
                Bar bar){
                """;
        String theirs = """
                Quux quux,
                Bar bar){
                """;
        Optional<ParamAddConflictResolver.ParamAdd> shape =
            ParamAddConflictResolver.paramAdd(base, ours, theirs, true);

        assertTrue(shape.isPresent(), "the block is the shape: " + shape);
        assertEquals("""
                Baz baz,
                Quux quux,
                Bar bar){
                """, shape.get().unionCode(),
            "the same anchor is not an ambiguity to refuse: the order is ours-then-theirs, "
                + "and the call-site merge uses the same rule");
    }

    //#region refuses-name-collisions
    @Test
    @DisplayName("a parameter name added by both sides, or already in the base, refuses")
    void collidingNamesRefuse() {
        // Both sides add a parameter named "baz".
        assertTrue(ParamAddConflictResolver.paramAdd(
            "Bar bar){", "Baz baz,\nBar bar){", "Baz baz,\nBar bar){", true).isEmpty(),
            "the same name on both sides does not compile in the union");
        // Ours adds a parameter the base already declares.
        assertTrue(ParamAddConflictResolver.paramAdd(
            "Bar bar){", "Bar bar,\nBar bar){", "Quux quux,\nBar bar){", true).isEmpty(),
            "a name the base declares is not a fresh insertion");
    }
    //#endregion

    @Test
    @DisplayName("a removal or a rewrite on either side is not an addition: refuses")
    void removalsAndRewritesRefuse() {
        // Ours removes the shared parameter instead of adding one.
        assertTrue(ParamAddConflictResolver.paramAdd(
            "Foo foo,\nBar bar){", "Foo foo){", "Foo foo,\nQuux quux){", true).isEmpty(),
            "a removal is structural, not an addition");
        // Ours rewrites the shared parameter's type.
        assertTrue(ParamAddConflictResolver.paramAdd(
            "Foo foo,\nBar bar){", "Foo renamed,\nBar bar){", "Foo foo,\nQuux quux){", true).isEmpty(),
            "a rewrite is not an insertion");
    }

    @Test
    @DisplayName("one side adding nothing is not this shape")
    void oneSidedAdditionRefuses() {
        assertTrue(ParamAddConflictResolver.paramAdd(
            "", "Baz baz,\nBar bar){", "Bar bar){", false).isEmpty(),
            "theirs changed nothing: this is an ordinary merge, not two additions");
    }

    @Test
    @DisplayName("a block that is not a parameter list refuses")
    void nonParameterBlocksRefuse() {
        assertTrue(ParamAddConflictResolver.paramAdd("", "int x = 1;", "int y = 2;", false).isEmpty(),
            "a statement is not a parameter");
        assertTrue(ParamAddConflictResolver.paramAdd("", "void m() {", "void n() {", false).isEmpty(),
            "a declaration is not a parameter list");
        // Two parameters on one line: the entry-per-line reading would be a guess.
        assertTrue(ParamAddConflictResolver.paramAdd(
            "", "Baz baz, Quux quux){", "Bar bar){", false).isEmpty(),
            "a line carrying two parameters is declined, not split by eye");
    }

    @Test
    @DisplayName("an empty-base block (diff3) unions at the shared anchor")
    void emptyBaseUnionsOursFirst() {
        // A diff3 hunk whose base section is present but empty: the base had no parameters here.
        Optional<ParamAddConflictResolver.ParamAdd> shape =
            ParamAddConflictResolver.paramAdd("", "Baz baz){", "Quux quux){", true);

        assertTrue(shape.isPresent(), "the block is the shape: " + shape);
        assertTrue(shape.get().baseInferred(),
            "a blank base is an inferred one: the common lines stand in for it");
        assertEquals("Baz baz,\nQuux quux){", shape.get().unionCode());
    }

    @Test
    @DisplayName("the description names both additions and says whether the base was inferred")
    void describeNamesTheAdditions() {
        ParamAddConflictResolver.ParamAdd facts = ParamAddConflictResolver
            .paramAdd("", REAL_OURS, REAL_THEIRS, false).orElseThrow();
        String description = ParamAddConflictResolver.describe(facts);
        assertTrue(description.contains("PolicyA policyA"), description);
        assertTrue(description.contains("PolicyC policyC"), description);
        assertTrue(description.contains("inferred"), description);
    }

    @Test
    @DisplayName("the resolver offers the union as a REVIEW resolution carrying the union code")
    void resolverOffersTheUnionAsReview() {
        Conflict conflict = new Conflict(ConflictType.PARAM_ADD, "src/DispatchModule.java",
            ParamAddConflictResolver.describe(ParamAddConflictResolver
                .paramAdd("", REAL_OURS, REAL_THEIRS, false).orElseThrow()),
            "", REAL_OURS, REAL_THEIRS);

        ConflictResolution resolution = new ParamAddConflictResolver().resolve(conflict);

        assertEquals(ConflictResolution.ResolutionKind.REVIEW, resolution.getKind(),
            "the pipeline turns a REVIEW answer with code into a suggestion — the resolver itself "
                + "never applies");
        assertEquals("""
                PolicyA policyA,
                PolicyB policyB,
                PolicyC policyC){
                """, resolution.getResolvedCode(), "the union is the answer the suggestion carries");
        assertEquals(AnalysisLevel.STRUCTURE, resolution.getAnalysisLevel(),
            "the shape is read from names and text, never from resolved types");
        assertFalse(resolution.isSticky(), "a REVIEW answer is re-decided, not replayed");
        assertTrue(resolution.getWarnings().stream().anyMatch(warning -> warning.contains("inferred")),
            "the inferred base is a visible degradation, not silence: " + resolution.getWarnings());
        FixPath unionPath = resolution.getAlternativePaths().stream()
            .filter(path -> path.getDescription().contains("Accept the union"))
            .findFirst().orElseThrow();
        assertEquals("Accept union", unionPath.getRecommended());
    }

    @Test
    @DisplayName("a block the resolver cannot read declines to the manual fallback")
    void unreadableBlockDeclines() {
        Conflict conflict = new Conflict(ConflictType.PARAM_ADD, "src/X.java", "shaped",
            "", "int x = 1;", "int y = 2;");
        ConflictResolution resolution = new ParamAddConflictResolver().resolve(conflict);
        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            "a declined shape is a human's, never a guess");
    }
}