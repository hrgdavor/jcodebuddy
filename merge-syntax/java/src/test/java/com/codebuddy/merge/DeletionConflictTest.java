// {@link com.codebuddy.merge.DeletionConflictTest} Section 11.4 at the level this module has (plan 4.13).
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * § 11.4 at the level <b>this</b> module has it: one branch removed the content, the other kept or changed it
 * (unified plan step 4.13, {@code JETBRAINS_PORT.md} § 11.4).
 *
 * <h2>Why this fixture and not upstream's</h2>
 *
 * <p>Upstream's two rows are their <b>file</b>-level conflict type — {@code DELETED_MODIFIED} /
 * {@code MODIFIED_DELETED}, "one branch deleted the file and the other modified it" — and this module has no
 * file-level conflict type at all. What it has is conflict <b>blocks</b>, so the rule has to be stated where a block
 * can express it: a block in which one side's content is <b>gone</b>. Three files cannot express a file that is not
 * there; a marker block can express content that is.
 *
 * <h2>The control is the whole point, again</h2>
 *
 * <p>A refusal is only evidence if the same shape of asymmetry <em>without</em> the deletion is applied.
 * {@link #theControlTheSameAsymmetryWithoutADeletionIsApplied()} is that half: ours unchanged, theirs changed — the
 * same one-sided asymmetry — and it must be applied, or the first assertion proves nothing about the deletion and
 * everything about the fixture.
 *
 * <h2>The claim being tested</h2>
 *
 * <p>{@code DESIGN_NEVER_AUTO_RESOLVED.md} § 2 splits additive from <b>substitutive</b> changes, and a deletion is
 * the substitutive case: applying it means <em>removing code a person may not have meant to remove</em>, which is
 * the invisible regression the whole design exists to prevent. So a block whose content one side deleted must not be
 * applied silently. The assertion is about the outcome, not about which class refused it.
 */
class DeletionConflictTest {

    @TempDir
    Path tempDir;

    /** A block whose OURS side removed the member the base had, while theirs kept it. */
    private static final String OURS_DELETED = """
        package com.example.demo;

        public class OrderService {

            public void run() {
        <<<<<<< ours
        ||||||| base
                total = computeTotal();
        =======
                total = computeTotal();
        >>>>>>> theirs
            }
        }
        """;

    /** The control: the same asymmetry with no deletion — ours unchanged, theirs adding a statement. */
    private static final String OURS_UNCHANGED = """
        package com.example.demo;

        public class OrderService {

            public void run() {
        <<<<<<< ours
                total = computeTotal();
        ||||||| base
                total = computeTotal();
        =======
                total = computeTotal();
                audit(total);
        >>>>>>> theirs
            }
        }
        """;

    private Path write(String name, String content) throws IOException {
        Path file = tempDir.resolve(name);
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }

    private MergeFileTool.Builder toolFor(Path file) {
        return MergeFileTool.forFile(file)
            .fixtureRoot(tempDir.resolve("fixture-root"))
            .inMemoryOnly(true);
    }

    @Test
    @DisplayName("a block one side deleted is not applied silently, and says why")
    void aDeletionIsNotAppliedSilently() throws IOException {
        Path file = write("OursDeleted.java", OURS_DELETED);

        MergeFileTool.Result result = toolFor(file).applyFixes(true).run();

        assertFalse(result.outcomes().isEmpty(), "the block must be reported at all");
        MergeFileTool.BlockOutcome outcome = result.outcomes().get(0);
        assertTrue(read(file).contains("<<<<<<<"),
            "a substitutive change must survive the run for a person to see: " + read(file));
        assertTrue(outcome.outcome() != MergeFileTool.Outcome.APPLIED_AUTO
                && outcome.outcome() != MergeFileTool.Outcome.APPLIED_PARTIAL,
            "and it must not be reported as applied: " + outcome.outcome() + " - " + outcome.explanation());
        assertEquals(1, result.exitCode(),
            "the run reports that something is unresolved rather than exiting cleanly");
    }

    @Test
    @DisplayName("the control: the same asymmetry without a deletion is classified and applied")
    void theControlTheSameAsymmetryWithoutADeletionIsApplied() throws IOException {
        // The control the class javadoc asks for: the same one-sided asymmetry WITHOUT the deletion.
        // History, because this test's old comment promised it: the test used to pin a MEASURED GAP -
        // LEFT_UNCLASSIFIED, "nothing types an additive one-sided change inside a method" - because
        // step 4.12's decision was open, and "writing it as must be applied would have been
        // asserting a decision into existence, which is how a test suite starts lying about what
        // the tool does". The decision was taken on 2026-12-28 (ONE_SIDE_ADD): a one-sided
        // insertion with a known base region and no resurrected line is the inserting side verbatim,
        // applied. The assertion below is the change the old comment promised. The deletion control
        // above still refuses - the resurrection check declines it - and that refusal is the
        // evidence this control exists for.
        Path file = write("OursUnchanged.java", OURS_UNCHANGED);

        MergeFileTool.Result result = toolFor(file).applyFixes(true).run();

        assertFalse(result.outcomes().isEmpty());
        MergeFileTool.BlockOutcome outcome = result.outcomes().get(0);
        assertFalse(read(file).contains("<<<<<<<"),
            "the control is applied: ours unchanged, theirs added a statement, the base known and "
                + "no line resurrected: " + read(file));
        assertEquals(MergeFileTool.Outcome.APPLIED_AUTO, outcome.outcome(),
            "ONE_SIDE_ADD names the one-sided insertion and the base evidence settles it: "
                + outcome.outcome() + " / type " + outcome.type());
        assertEquals(ConflictType.ONE_SIDE_ADD, outcome.type(),
            "the shape is typed - the gap steps 4.5/4.6 measured is closed: " + outcome.type());

        // The evidence, from the same input: the change is one-sided, which is what makes the
        // divergence an insertion rather than a mystery. Both sides are read from the file's block,
        // so the shape is computed on exactly what the tool saw.
        ConflictShape shape = ConflictShape.of(baseOf(OURS_UNCHANGED), oursOf(OURS_UNCHANGED),
            theirsOf(OURS_UNCHANGED), com.codebuddy.merge.jetbrains.text.ComparisonPolicy.DEFAULT, true);
        assertEquals(ConflictShape.INSERTED, shape,
            "ours is unchanged and theirs added a line: an insertion, now claimed by ONE_SIDE_ADD");

        System.out.println("CONTROL: the block is a one-sided " + shape
            + ", and the tool reports " + outcome.outcome() + " with type " + outcome.type()
            + " (steps 4.5/4.6 measured the gap; 2026-12-28's ONE_SIDE_ADD closed it - the deletion"
            + " control above still refuses, which is the evidence this test exists for)");
    }

    /** The marker sections of a fixture, so the shape is computed from the same text the tool read. */
    private static String section(String markerFile, String start, String end) {
        int from = markerFile.indexOf(start);
        int to = markerFile.indexOf(end, from + start.length());
        return markerFile.substring(from + start.length(), to).stripIndent().strip() + "\n";
    }

    private static String oursOf(String markerFile) {
        return section(markerFile, "<<<<<<< ours\n", "||||||| base");
    }

    private static String baseOf(String markerFile) {
        return section(markerFile, "||||||| base\n", "=======");
    }

    private static String theirsOf(String markerFile) {
        return section(markerFile, "=======\n", ">>>>>>> theirs");
    }

    private static String read(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8);
    }
}
