// {@link com.codebuddy.merge.StatementAddConflictResolverTest} Tests offering the union of two sibling statements both branches added.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What this resolver may and may not keep.
 *
 * <p>The case worth the most attention is the one that made it necessary: the default-style block of
 * 2026-12-28's {@code DispatchModule} merge — no base section, one statement line added on each side at
 * the same spot. The two sides share nothing, the union is the answer, and the tests count the
 * shared prefix exactly once rather than only checking that both additions survived: appending the
 * sides would repeat every shared line, which is the failure {@link SideUnion} exists to prevent.
 */
class StatementAddConflictResolverTest {

    private final StatementAddConflictResolver resolver = new StatementAddConflictResolver();

    private static final String BASE = "";
    private static final String BRANCH1 = "        conf.add(\"alpha\", policyA);";
    private static final String BRANCH2 = "        conf.add(\"beta\", policyC);";

    //#region offers-the-union-of-two-sibling-adds
    @Test
    @DisplayName("offers the union of the two additions, branch 1's first, as a REVIEW answer")
    void offersTheUnionOfTwoSiblingAdds() {
        Optional<StatementAddConflictResolver.StatementAdd> shape =
            StatementAddConflictResolver.of(BASE, BRANCH1, BRANCH2);

        assertTrue(shape.isPresent(), "two disjoint single-line additions are the shape");
        assertEquals(List.of(BRANCH1), shape.get().added1());
        assertEquals(List.of(BRANCH2), shape.get().added2());
        assertEquals(BRANCH1 + "\n" + BRANCH2, shape.get().union());

        ConflictResolution resolution = resolver.resolve(
            ConflictFixtures.sample(ConflictType.STATEMENT_ADD));

        assertEquals(ConflictResolution.ResolutionKind.REVIEW, resolution.getKind(),
            "with no base evidence the proven union is offered for confirmation, never applied on "
                + "its own — the proof is of the lines, not of their history: "
                + resolution.getExplanation());
        assertEquals(ConflictResolution.ResolutionStrategy.KEEP_BOTH,
            resolution.getResolutionStrategy());
        assertEquals(AnalysisLevel.STRUCTURE, resolution.getAnalysisLevel(),
            "the proof is a parse-only structural reading — one statement per line, independent "
                + "names, no shared call-and-key — so the answer rests on structure, not on text");
        assertEquals(BRANCH1 + "\n" + BRANCH2, resolution.getResolvedCode());
        assertTrue(SideUnion.keeps(resolution.getResolvedCode(), BRANCH1),
            "branch 1's addition survives: " + resolution.getResolvedCode());
        assertTrue(SideUnion.keeps(resolution.getResolvedCode(), BRANCH2),
            "branch 2's addition survives: " + resolution.getResolvedCode());
        assertTrue(resolution.getExplanation().contains("alpha")
                && resolution.getExplanation().contains("beta"),
            "the explanation names both additions: " + resolution.getExplanation());

        List<FixPath> options = resolution.getAlternativePaths();
        assertEquals(2, options.size(), "the union plus the manual escape hatch: " + options);
        assertEquals("Keep both", options.get(0).getRecommended(),
            "the union is the recommended path: " + options.get(0));
    }
    //#endregion

    //#region the-base-evidence-tiers
    @Test
    @DisplayName("applies the union when the base evidence shows neither addition existed before")
    void appliesTheUnionWhenBaseEvidenceShowsNoResurrection() {
        // The structural proof covers the lines; the base file — git's index stage-1 entry mid-merge,
        // or the merge style's base section — covers their history. Neither "added" line is in the
        // base file, so the union adds rather than resurrects, and the answer is applied.
        Conflict conflict = ConflictFixtures.sample(ConflictType.STATEMENT_ADD)
            .withBaseEvidence(List.of(
                "package com.example.demo;",
                "",
                "public class OrderService {",
                "    void register() {",
                "        conf.add(\"status\", statusManager);",
                "    }",
                "}"));

        ConflictResolution resolution = resolver.resolve(conflict);

        assertEquals(ConflictResolution.ResolutionKind.AUTO, resolution.getKind(),
            "the base evidence rules out resurrection, so the proven union is applied: "
                + resolution.getExplanation());
        assertEquals(AnalysisLevel.STRUCTURE, resolution.getAnalysisLevel(),
            "the proof is a parse-only structural reading: " + resolution.getExplanation());
        assertEquals(BRANCH1 + "\n" + BRANCH2, resolution.getResolvedCode());
    }

    @Test
    @DisplayName("declines when the base file already carried an 'added' line - a resurrection, not an addition")
    void declinesWhenTheBaseFileAlreadyCarriedTheLine() {
        // One branch removed the line and the other re-added it (or both removed different lines):
        // the union would re-add what a branch chose to drop. Disjoint lines cannot see this; the
        // base file can, without a compiler.
        Conflict conflict = ConflictFixtures.sample(ConflictType.STATEMENT_ADD)
            .withBaseEvidence(List.of(
                "package com.example.demo;",
                "public class OrderService {",
                "    void register() {",
                "        conf.add(\"alpha\", policyA);",
                "    }",
                "}"));

        ConflictResolution resolution = resolver.resolve(conflict);

        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            "the union would resurrect a removed line, so a human decides: "
                + resolution.getExplanation());
    }
    //#endregion

    @Test
    @DisplayName("declines when one side's statement reads a name the other introduces - the order would be observable")
    void declinesWhenTheAdditionsShareAName() {
        // Side 2 reads the name side 1 introduces: unioned in either order, the pair would behave
        // differently — which is exactly what "order is not important" rules out.
        Optional<StatementAddConflictResolver.StatementAdd> shape = StatementAddConflictResolver.of(
            BASE,
            "        int timeout = config.getInt(\"timeout\");",
            "        log.info(\"timeout=\" + timeout);");
        assertTrue(shape.isEmpty(),
            "side 2 reads the name side 1 introduces: the union's order would be observable");

        ConflictResolution resolution = resolver.resolve(new Conflict(ConflictType.STATEMENT_ADD,
            "C.java", "shared name", BASE,
            "        int timeout = config.getInt(\"timeout\");",
            "        log.info(\"timeout=\" + timeout);"));
        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            "the shape declines rather than guessing an order that matters: "
                + resolution.getExplanation());
    }

    @Test
    @DisplayName("declines when both additions register the same key - DESIGN § 5.2's conf.add(\"k\", a) against conf.add(\"k\", b)")
    void declinesWhenBothAdditionsRegisterTheSameKey() {
        // Disjoint lines, one key: the union would register "k" twice and the second registration
        // would silently win or be rejected at runtime. The shared call name AND shared literal is
        // the coarse, conservative detector for it.
        Optional<StatementAddConflictResolver.StatementAdd> shape = StatementAddConflictResolver.of(
            BASE,
            "        conf.add(\"k\", a);",
            "        conf.add(\"k\", b);");
        assertTrue(shape.isEmpty(),
            "one key registered twice is not two independent additions");

        ConflictResolution resolution = resolver.resolve(new Conflict(ConflictType.STATEMENT_ADD,
            "C.java", "same key", BASE,
            "        conf.add(\"k\", a);", "        conf.add(\"k\", b);"));
        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            "the shape declines rather than registering the key twice: "
                + resolution.getExplanation());
    }

    @Test
    @DisplayName("declines when branch 1 adds a return - the union would make branch 2's addition unreachable")
    void declinesWhenOneSideAddsAReturn() {
        // The generated MainAppComponent / Module_ContributeFactory shape of the
        // 2026-12-28 merge: two VERSIONS of one return statement, not two sibling returns.
        // The union is one linear block — a return branch 1 added strands every line after it,
        // which is a compile error, not a merge answer.
        Optional<StatementAddConflictResolver.StatementAdd> shape = StatementAddConflictResolver.of(
            BASE,
            "        return contribute(providers);",
            "        log.info(\"done\");");
        assertTrue(shape.isEmpty(),
            "branch 2's addition would follow branch 1's return: unreachable");

        ConflictResolution resolution = resolver.resolve(new Conflict(ConflictType.STATEMENT_ADD,
            "C.java", "return", BASE,
            "        return contribute(providers);", "        log.info(\"done\");"));
        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            "the shape declines rather than emitting unreachable code: "
                + resolution.getExplanation());
    }

    @Test
    @DisplayName("declines when both sides assign the same target - one assignment in two versions, not sibling writes")
    void declinesWhenBothSidesAssignTheSameTarget() {
        // The MainAppComponent initialize-block shape: this.contributeProvider assigned
        // with each branch's own arguments. The union would run the assignment twice and the
        // second's arguments would silently win.
        Optional<StatementAddConflictResolver.StatementAdd> shape = StatementAddConflictResolver.of(
            BASE,
            "        this.config = load(\"a\");",
            "        this.config = load(\"b\");");
        assertTrue(shape.isEmpty(),
            "the same target on both sides is one assignment in two versions");

        ConflictResolution resolution = resolver.resolve(new Conflict(ConflictType.STATEMENT_ADD,
            "C.java", "same target", BASE,
            "        this.config = load(\"a\");", "        this.config = load(\"b\");"));
        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            "the shape declines rather than running the assignment twice: "
                + resolution.getExplanation());
    }

    @Test
    @DisplayName("accepts the shape when the base is known and both sides keep every base line")
    void acceptsWhenBaseIsKnownAndBothSidesKeepIt() {
        Optional<StatementAddConflictResolver.StatementAdd> shape = StatementAddConflictResolver.of(
            "        conf.add(\"status\", statusManager);",
            "        conf.add(\"status\", statusManager);\n        conf.add(\"alpha\", policyA);",
            "        conf.add(\"status\", statusManager);\n        conf.add(\"beta\", policyC);");

        assertTrue(shape.isPresent(), "the shared base line is kept by both sides, so the remainders are the additions");
        assertEquals(1, shape.get().added1().size());
        assertEquals(1, shape.get().added2().size());
        // The shared line appears once: appending the sides would register it twice.
        assertEquals(1, occurrences(shape.get().union(), "conf.add(\"status\", statusManager);"),
            shape.get().union());
    }

    @Test
    @DisplayName("refuses the same line added on both sides - not two different additions")
    void refusesTheSameLineAddedOnBothSides() {
        Optional<StatementAddConflictResolver.StatementAdd> shape =
            StatementAddConflictResolver.of(BASE, "        conf.add(\"x\", x);", "        conf.add(\"x\", x);");
        assertTrue(shape.isEmpty(), "identical additions are one addition the two agree on");

        ConflictResolution resolution = resolver.resolve(new Conflict(ConflictType.STATEMENT_ADD,
            "C.java", "same line", BASE,
            "        conf.add(\"x\", x);", "        conf.add(\"x\", x);"));
        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            "the shape is refused rather than guessed: " + resolution.getExplanation());
    }

    @Test
    @DisplayName("declines when one side added nothing past the shared prefix")
    void declinesWhenOneSideAddedNothing() {
        Optional<StatementAddConflictResolver.StatementAdd> shape = StatementAddConflictResolver.of(
            BASE,
            "        conf.add(\"status\", statusManager);\n        conf.add(\"alpha\", policyA);",
            "        conf.add(\"status\", statusManager);");
        assertTrue(shape.isEmpty(), "branch 2 is the shared prefix alone");
    }

    @Test
    @DisplayName("refuses when one side removed a base line - a deletion, not an addition")
    void refusesWhenOneSideRemovedABaseLine() {
        Optional<StatementAddConflictResolver.StatementAdd> shape = StatementAddConflictResolver.of(
            "        conf.add(\"status\", statusManager);",
            "        conf.add(\"alpha\", policyA);",
            "        conf.add(\"status\", statusManager);\n        conf.add(\"beta\", policyC);");
        assertTrue(shape.isEmpty(), "branch 1 dropped the base line, so this is not two additions");

        ConflictResolution resolution = resolver.resolve(new Conflict(ConflictType.STATEMENT_ADD,
            "C.java", "removed base line",
            "        conf.add(\"status\", statusManager);",
            "        conf.add(\"alpha\", policyA);",
            "        conf.add(\"status\", statusManager);\n        conf.add(\"beta\", policyC);"));
        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            "a removal is the residual's question, not an additive union");
    }

    @Test
    @DisplayName("refuses when the two remainders share a line the prefix does not cover")
    void refusesWhenRemaindersShareALine() {
        // Both sides carry "shared();" past a divergent first line: the union would repeat it.
        Optional<StatementAddConflictResolver.StatementAdd> shape = StatementAddConflictResolver.of(
            BASE,
            "        conf.add(\"alpha\", policyA);\n        shared();",
            "        conf.add(\"beta\", policyC);\n        shared();");
        assertTrue(shape.isEmpty(), "the shared remainder line is what SideUnion refuses to repeat");
    }

    //#region refuses-fragments
    @Test
    @DisplayName("refuses fragments — a lone annotation is not a sibling statement (the corpus case)")
    void refusesFragmentLines() {
        // override-vs-method-insert verbatim: branch 1 inserted a dangling @Override,
        // branch 2 inserted a whole method at the same point. A line union would strand the
        // annotation in front of the method and annotate it; the member-aware composition keeps
        // the annotation with the member that follows, and that is the answer there — so the
        // shape declines and the structural path answers.
        Optional<StatementAddConflictResolver.StatementAdd> shape = StatementAddConflictResolver.of(
            "",
            "\t@Override",
            "\tprivate void refreshSettings(CallRecord call) {\n\t\tlog();\n\t}\n");
        assertTrue(shape.isEmpty(),
            "an annotation line and a method signature are fragments, not statements");

        ConflictResolution resolution = resolver.resolve(new Conflict(ConflictType.STATEMENT_ADD,
            "SampleManager.java", "fragment", "",
            "\t@Override",
            "\tprivate void refreshSettings(CallRecord call) {\n\t\tlog();\n\t}\n"));
        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            "the shape declines rather than reattaching the annotation");
    }
    //#endregion

    //#region detection-names-the-shape
    @Test
    @DisplayName("detection names the sibling-add shape instead of the structural residual (base unknown)")
    void detectionNamesTheShapeWithoutBase() {
        List<Conflict> conflicts = new ConflictDetectionService().detect(ConflictFixtures.FILE,
            BASE, BRANCH1, BRANCH2);

        assertEquals(1, conflicts.size(), "one conflict, and not the residual beside it: " + conflicts);
        assertEquals(ConflictType.STATEMENT_ADD, conflicts.get(0).getType(),
            "the residual would be MANUAL and veto the suggestion that answers this block");
        assertTrue(conflicts.get(0).getDescription().contains("conf.add"),
            "the description names the lines: " + conflicts.get(0).getDescription());
    }

    @Test
    @DisplayName("with a known base the method-body detector owns the shape - STATEMENT_ADD is the base-unknown answer")
    void detectionDefersToTheMethodBodyDetectorWhenBaseIsKnown() {
        // The division of labour, stated because it is easy to misread as a gap: METHOD_BODY_CHANGE's
        // gate requires a non-empty base statement set, so a default-style block (no base section —
        // the DispatchModule merge that made the ask) never reaches it, and STATEMENT_ADD is what names
        // the shape there. With a base, the method-body detector already owns disjoint body edits
        // and its resolver composes them for REVIEW — two additive answers for one region would
        // compete, so STATEMENT_ADD's hook asks only when nothing else recognised the block.
        List<Conflict> conflicts = new ConflictDetectionService().detect(ConflictFixtures.FILE,
            "        conf.add(\"status\", statusManager);",
            "        conf.add(\"status\", statusManager);\n        conf.add(\"alpha\", policyA);",
            "        conf.add(\"status\", statusManager);\n        conf.add(\"beta\", policyC);");

        assertTrue(conflicts.stream().anyMatch(c -> c.getType() == ConflictType.METHOD_BODY_CHANGE),
            "the method-body detector names the base-known shape: " + conflicts);
        assertFalse(conflicts.stream().anyMatch(c -> c.getType() == ConflictType.STATEMENT_ADD),
            "and STATEMENT_ADD defers to it rather than competing: " + conflicts);
    }
    //#endregion

    private static int occurrences(String text, String needle) {
        int count = 0;
        int at = text.indexOf(needle);
        while (at >= 0) {
            count++;
            at = text.indexOf(needle, at + needle.length());
        }
        return count;
    }

    @Test
    @DisplayName("the registry claims the type exactly once")
    void registryClaimsTheTypeOnce() {
        long claimants = ConflictResolvers.defaultResolvers().stream()
            .filter(resolver -> resolver.supports(ConflictType.STATEMENT_ADD))
            .count();
        assertEquals(1, claimants, "every conflict type has exactly one resolver");
        assertFalse(ConflictResolvers.unhandledTypes(ConflictResolvers.defaultResolvers())
            .contains(ConflictType.STATEMENT_ADD), "a new type must not be forgotten");
    }
}
