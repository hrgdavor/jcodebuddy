// {@link com.codebuddy.merge.IndentRuleTest} The indent rule at every entry point (quality plan Phase 4, notes 1, D1, D2).
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import com.codebuddy.merge.jetbrains.text.ComparisonPolicy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Note 1 of the quality plan, end to end: an indent-only change stops reading as a change at
 * every entry point, and where the merged text is still one side's text, the side that
 * re-indented is the side whose text stands.
 *
 * <h2>The two decisions this test pins</h2>
 *
 * <ul>
 *   <li><b>D2 — the default split.</b> {@code MergeConflictResolver.Builder} now defaults to
 *       {@code TRIM_WHITESPACES}, matching {@code MergeFileTool} and the detection service: a
 *       re-indent is not a change. A caller that wants whitespace to be content sets
 *       {@code DEFAULT} explicitly, and still sees it.</li>
 *   <li><b>D1 — the output rule.</b> When the comparison ignores indentation and no semantic
 *       conflict fires, the merged text is still one side's text: the side that re-indented.
 *       Both sides re-indented differently (or the base is unknown, so the re-indenting side
 *       cannot be told) is the tie-break: branch 1, the branch the merge is being resolved
 *       into. This is what closes the gap {@code WhitespacePolicyTest} recorded as open — the
 *       block no longer comes out unclassified, it comes out applied by the rule, and says so.</li>
 * </ul>
 *
 * <p>The fourth gate fixture is the safety half: a re-indent <em>plus</em> a real edit still
 * conflicts — the lenient comparison must not swallow the edit — and the indent rule does not
 * decide a block that has a semantic question in it.
 */
class IndentRuleTest {

    @TempDir
    Path tempDir;

    /** Base at column 0, the shape the marker vectors in this module use. */
    private static final String BASE = "int total = 0;";

    private Path write(String content) throws IOException {
        Path file = tempDir.resolve("Sample.java");
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }

    private List<MergeFileTool.BlockOutcome> runTool(Path file, ComparisonPolicy policy)
            throws IOException {
        return MergeFileTool.forFile(file)
            .fixtureRoot(tempDir.resolve("fixture-root-" + policy))
            .inMemoryOnly(true)
            .whitespacePolicy(policy)
            .applyFixes(true)
            .run().outcomes();
    }

    // ------------------------------------------------------------------ D2: the default split

    @Test
    @DisplayName("the library resolver defaults to TRIM: a re-indent is not a conflict")
    void libraryDefaultIsTrim() {
        MergeConflictResolver resolver = MergeConflictResolver.create(TestTypeContexts.jdk());

        MergeConflictResolver.MergeReport report = resolver.resolve("A.java",
            BASE, "    " + BASE, "        " + BASE);

        assertEquals(ComparisonPolicy.TRIM_WHITESPACES, report.getWhitespacePolicy(),
            "the report states the policy the run resolved under — D2 moved the default");
        assertTrue(report.isClean(),
            "a re-indent-only difference is no conflict under the module default: " + report);
    }

    @Test
    @DisplayName("a caller that sets DEFAULT still sees the indent difference")
    void strictCallerStillSeesIt() {
        // The opt-out is the point of D2's split: strictness stays available, it is just no
        // longer what a caller gets without asking — and the run says which comparison it used.
        MergeConflictResolver resolver = new MergeConflictResolver("test", null,
            ConflictResolvers.defaultResolvers(), new ConflictDetectionService(), true, null,
            TestTypeContexts.jdk(), null, ComparisonPolicy.DEFAULT);

        MergeConflictResolver.MergeReport report = resolver.resolve("A.java",
            BASE, "    " + BASE, "        " + BASE);

        assertEquals(ComparisonPolicy.DEFAULT, report.getWhitespacePolicy(),
            "a DEFAULT run says DEFAULT beside its decisions, never the lenient policy it "
                + "did not use");
        // The strict SIGHT itself — a DEFAULT run leaves an indent-only block for a human — is
        // WhitespacePolicyTest.applyingUnderDefaultLeavesTheMarkers, asserted where the block
        // is actually decided. Detection itself is line-based and silent on re-indents under
        // every policy; what D2 moved is what a caller gets without asking, and what the run
        // records.
    }

    // ------------------------------------------------------------------ detection: silent at every tier

    @Test
    @DisplayName("detection and the residual see nothing in an indent-only difference")
    void detectionIsSilentOnIndentOnly() {
        ConflictDetectionService detector = new ConflictDetectionService();

        assertTrue(detector.detect("A.java", BASE, "    " + BASE, "        " + BASE).isEmpty(),
            "no entry point may read a re-indent as a change");
        assertEquals(null, detector.detectStructuralConflict("A.java",
            BASE, "    " + BASE, "        " + BASE, List.of()),
            "and the residual must not claim it either");
    }

    // ------------------------------------------------------------------ D1: the output rule

    @Test
    @DisplayName("one side re-indenting: its text is the answer, under TRIM and the tool default")
    void oneSidedReindentAppliesThatSide() throws IOException {
        // Ours re-indents (8 spaces after the text block's incidental indent is stripped),
        // theirs keeps the base: the re-indenting side's text stands.
        String file = """
            class Sample {
                void run() {
            <<<<<<< ours
                    int total = 0;
            ||||||| base
            int total = 0;
            =======
            int total = 0;
            >>>>>>> theirs
                }
            }
            """;
        List<MergeFileTool.BlockOutcome> outcomes =
            runTool(write(file), ComparisonPolicy.TRIM_WHITESPACES);

        assertEquals(MergeFileTool.Outcome.APPLIED_REINDENTED_SIDE, outcomes.get(0).outcome(),
            "the indent rule applies the re-indenting side, and says so: " + outcomes);
        String applied = Files.readString(tempDir.resolve("Sample.java"), StandardCharsets.UTF_8);
        assertTrue(applied.contains("\n        int total = 0;"),
            "the re-indenting side's text is what gets written:\n" + applied);
        assertFalse(applied.contains("<<<<<<<"), "no markers remain:\n" + applied);
    }

    @Test
    @DisplayName("both sides re-indenting differently: branch 1's text stands (the tie-break)")
    void bothReindentingTakesBranch1() throws IOException {
        // The WhitespacePolicyTest vector: ours 8 spaces, theirs 12, base at column 0. Both
        // re-indented, differently — D1's tie-break is branch 1.
        String file = """
            class Sample {
                void run() {
            <<<<<<< ours
                    int total = 0;
            ||||||| base
            int total = 0;
            =======
                        int total = 0;
            >>>>>>> theirs
                }
            }
            """;
        List<MergeFileTool.BlockOutcome> outcomes =
            runTool(write(file), ComparisonPolicy.TRIM_WHITESPACES);

        assertEquals(MergeFileTool.Outcome.APPLIED_REINDENTED_SIDE, outcomes.get(0).outcome(),
            "the tie-break applies a side rather than leaving the block: " + outcomes);
        String applied = Files.readString(tempDir.resolve("Sample.java"), StandardCharsets.UTF_8);
        assertTrue(applied.contains("\n        int total = 0;"),
            "branch 1's re-indent is the one that stands:\n" + applied);
        assertFalse(applied.contains("\n            int total = 0;"),
            "branch 2's different re-indent does not:\n" + applied);
    }

    @Test
    @DisplayName("a re-indent plus a real edit still conflicts — the edit is not swallowed")
    void reindentPlusRealEditStillConflicts() throws IOException {
        // Ours re-indents AND adds a statement; theirs adds a different statement. The lenient
        // comparison must not read the re-indent away and miss the competing edits.
        String base = "int total = 0;";
        String ours = "    int total = 0;\n    total += 1;";
        String theirs = "int total = 0;\ntotal *= 2;";

        List<Conflict> conflicts = new ConflictDetectionService().detect("A.java",
            base, ours, theirs);
        assertTrue(conflicts.stream().anyMatch(conflict ->
                conflict.getType() == ConflictType.METHOD_BODY_CHANGE),
            "the competing edits must still be recognised: " + conflicts);

        String file = """
            class Sample {
                void run() {
            <<<<<<< ours
                    int total = 0;
                    total += 1;
            ||||||| base
            int total = 0;
            =======
            int total = 0;
            total *= 2;
            >>>>>>> theirs
                }
            }
            """;
        List<MergeFileTool.BlockOutcome> outcomes =
            runTool(write(file), ComparisonPolicy.TRIM_WHITESPACES);

        // Not the indent rule's outcome: the block carries a semantic question, and the
        // alongside-emitted structural residual keeps its veto over it (the shipped behaviour
        // for disjoint body edits — StructuralResidualTest pins the detection half). Whoever
        // decides it, the indent rule must not apply this block.
        assertFalse(outcomes.get(0).outcome() == MergeFileTool.Outcome.APPLIED_REINDENTED_SIDE,
            "a block with a real edit in it is not decided by the indent rule: " + outcomes);
        String applied = Files.readString(tempDir.resolve("Sample.java"), StandardCharsets.UTF_8);
        assertTrue(applied.contains("<<<<<<<"),
            "the block stays for a human:\n" + applied);
    }
}