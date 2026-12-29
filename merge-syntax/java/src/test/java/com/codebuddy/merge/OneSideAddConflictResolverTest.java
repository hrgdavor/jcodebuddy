// {@link com.codebuddy.merge.OneSideAddConflictResolverTest} Tests resolving the block where one branch inserted complete content and the other added nothing.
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
 * <p>The case worth the most attention is the one that made it necessary: the one-sided-insertion merge of
 * 2026-12-28, where the HEAD side of a block was EMPTY — that branch changed no structure — and DEV
 * inserted one complete method at the same point. Git's line merge has no notion of members, so the
 * insertion fused with whatever the other branch touched nearby and the region was marked; and the
 * module's own residual declined it outright ("both sides must have changed something"), landing it
 * unclassified: no answer, no explanation. The tests below pin the structural reading that resolves
 * it, and the base-evidence tiering that decides when it may be applied.
 */
class OneSideAddConflictResolverTest {

    private final OneSideAddConflictResolver resolver = new OneSideAddConflictResolver();

    private static final String BASE = "";
    private static final String BRANCH1 = "";
    private static final String BRANCH2 = "\t\tpublic boolean canPong() {\n\t\t\treturn roles.has(RIGHT_PONG_ORDINAL);\n\t\t}\n";

    //#region offers-the-inserting-side-verbatim
    @Test
    @DisplayName("offers the inserting side verbatim, as a REVIEW answer when no base evidence exists")
    void offersTheInsertingSideVerbatim() {
        Optional<OneSideAddConflictResolver.OneSideAdd> shape =
            OneSideAddConflictResolver.of(BASE, BRANCH1, BRANCH2);

        assertTrue(shape.isPresent(), "an empty side against one complete method is the shape");
        assertEquals(List.of("\t\tpublic boolean canPong() {",
            "\t\t\treturn roles.has(RIGHT_PONG_ORDINAL);", "\t\t}", ""), shape.get().inserted(),
            "the insertion is the block's whole content past the shared context (here: none)");
        assertEquals(BRANCH2, shape.get().union(),
            "the union is the inserting side verbatim: " + shape.get().union());

        ConflictResolution resolution = resolver.resolve(
            ConflictFixtures.sample(ConflictType.ONE_SIDE_ADD));

        assertEquals(ConflictResolution.ResolutionKind.REVIEW, resolution.getKind(),
            "with no base evidence the proven insertion is offered for confirmation, never applied "
                + "on its own — the proof is of the lines, not of their history: "
                + resolution.getExplanation());
        assertEquals(ConflictResolution.ResolutionStrategy.KEEP_BOTH,
            resolution.getResolutionStrategy());
        assertEquals(AnalysisLevel.STRUCTURE, resolution.getAnalysisLevel(),
            "the proof is a parse-only structural reading, so the answer rests on structure");
        assertEquals(BRANCH2, resolution.getResolvedCode(),
            "the inserting side travels verbatim: " + resolution.getResolvedCode());
        assertTrue(resolution.getExplanation().contains("canPong"),
            "the explanation names the insertion: " + resolution.getExplanation());
    }

    @Test
    @DisplayName("shares the context correctly: a method inserted before a shared one still inserts alone")
    void stripsTheSharedContextFromBothEnds() {
        // The insertion sits BETWEEN shared lines: prefix strips the shared head, suffix the
        // shared tail, and exactly one side's remainder survives.
        String shared = "\t\tpublic boolean canPing() {\n\t\t\treturn roles.has(RIGHT_PING_ORDINAL);\n\t\t}\n";
        Optional<OneSideAddConflictResolver.OneSideAdd> shape = OneSideAddConflictResolver.of(
            BASE, shared, "\t\tpublic boolean canPong() {\n\t\t\treturn roles.has(RIGHT_PONG_ORDINAL);\n\t\t}\n\n" + shared);
        assertTrue(shape.isPresent(),
            "the insertion between shared context is still one insertion");
        assertEquals(List.of("\t\tpublic boolean canPong() {",
            "\t\t\treturn roles.has(RIGHT_PONG_ORDINAL);", "\t\t}", ""), shape.get().inserted(),
            "only the inserted method survives the strip, not the shared tail");
        assertTrue(shape.get().union().startsWith("\t\tpublic boolean canPong()"),
            "the union carries the inserting side verbatim, context included: " + shape.get().union());
    }
    //#endregion

    //#region the-base-evidence-tier
    @Test
    @DisplayName("applies the insertion when the base evidence shows it did not exist before")
    void appliesTheInsertionWhenBaseEvidenceShowsItIsNew() {
        // The structural proof covers the lines; the base file — git's index stage-1 entry
        // mid-merge — covers their history. The inserted method is not in the base file, so the
        // empty side really is "changed nothing here" and the insertion adds rather than resurrects.
        Conflict conflict = ConflictFixtures.sample(ConflictType.ONE_SIDE_ADD)
            .withBaseEvidence(List.of(
                "package com.example.demo;",
                "",
                "public class SampleService {",
                "",
                "\t\tpublic boolean canPing() {",
                "\t\t\treturn roles.has(RIGHT_PING_ORDINAL);",
                "\t\t}",
                "}"));

        ConflictResolution resolution = resolver.resolve(conflict);

        assertEquals(ConflictResolution.ResolutionKind.AUTO, resolution.getKind(),
            "the base evidence rules out the resurrection reading, so the insertion is applied: "
                + resolution.getExplanation());
        assertEquals(AnalysisLevel.STRUCTURE, resolution.getAnalysisLevel());
        assertEquals(BRANCH2, resolution.getResolvedCode());
    }

    @Test
    @DisplayName("declines when the base file already carried the inserted line - the empty side removed it")
    void declinesWhenTheBaseFileAlreadyCarriedTheLine() {
        // The empty side reading as "the other branch removed content this side kept": the base
        // file carried the inserted method, so taking the inserting side verbatim would keep what a
        // branch chose to drop. Disjoint lines cannot see this; the base file can.
        Conflict conflict = ConflictFixtures.sample(ConflictType.ONE_SIDE_ADD)
            .withBaseEvidence(List.of(
                "package com.example.demo;",
                "public class SampleService {",
                "\t\tpublic boolean canPong() {",
                "\t\t\treturn roles.has(RIGHT_PONG_ORDINAL);",
                "\t\t}",
                "}"));

        ConflictResolution resolution = resolver.resolve(conflict);

        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            "the union would keep what a branch removed, so a human decides: "
                + resolution.getExplanation());
    }
    //#endregion

    //#region declines-fragments
    @Test
    @DisplayName("refuses fragments — a lone annotation is not complete inserted content")
    void refusesFragmentLines() {
        // The lesson override-vs-method-insert measured: a dangling @Override is a
        // declaration's part, not content; unioning it reattaches it to whatever follows.
        Optional<OneSideAddConflictResolver.OneSideAdd> shape =
            OneSideAddConflictResolver.of(BASE, "", "\t\t@Override\n");
        assertTrue(shape.isEmpty(),
            "an annotation is not complete content in a class body nor a statement in a method body");

        ConflictResolution resolution = resolver.resolve(new Conflict(ConflictType.ONE_SIDE_ADD,
            "SampleService.java", "fragment", "", "", "\t\t@Override\n"));
        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            "the shape declines rather than reattaching the annotation");
    }

    @Test
    @DisplayName("refuses two insertions — that is STATEMENT_ADD's or the residual's shape, not this one")
    void refusesTwoInsertions() {
        Optional<OneSideAddConflictResolver.OneSideAdd> shape =
            OneSideAddConflictResolver.of(BASE, "\t\tlog.info(\"one\");\n", "\t\tlog.info(\"two\");\n");
        assertTrue(shape.isEmpty(),
            "two non-empty remainders are not one insertion");
    }
    //#endregion

    //#region detection-names-the-shape
    @Test
    @DisplayName("detection names the one-sided insertion instead of leaving the block unclassified")
    void detectionNamesTheShape() {
        // The block the one-sided-insertion merge left behind: an empty side against one inserted method.
        // Before this type existed the residual's own gate declined it ("both sides must have
        // changed something") and it landed unclassified — no answer, no explanation.
        List<Conflict> conflicts = new ConflictDetectionService().detect(ConflictFixtures.FILE,
            BASE, BRANCH1, BRANCH2);

        assertEquals(1, conflicts.size(), "one conflict, and not the residual beside it: " + conflicts);
        assertEquals(ConflictType.ONE_SIDE_ADD, conflicts.get(0).getType(),
            "the shape is named, not left unclassified: " + conflicts);
        assertTrue(conflicts.get(0).getDescription().contains("canPong"),
            "the description names the insertion: " + conflicts.get(0).getDescription());
    }
    //#endregion

    @Test
    @DisplayName("the registry claims the type exactly once")
    void registryClaimsTheTypeOnce() {
        long claimants = ConflictResolvers.defaultResolvers().stream()
            .filter(resolver -> resolver.supports(ConflictType.ONE_SIDE_ADD))
            .count();
        assertEquals(1, claimants, "every conflict type has exactly one resolver");
        assertFalse(ConflictResolvers.unhandledTypes(ConflictResolvers.defaultResolvers())
            .contains(ConflictType.ONE_SIDE_ADD), "a new type must not be forgotten");
    }
}