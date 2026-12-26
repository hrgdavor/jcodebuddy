package com.codebuddy.merge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The auto-merge guard's own contract: what git wrote outside the conflict blocks must reach
 * every artifact verbatim, and every corruption of that promise must show up as a violation —
 * with the check that caught it and the git line it fired on.
 */
class AutoMergeGuardTest {

    /**
     * A two-block merge git left behind: every line outside the spans is git's auto-merge.
     *
     * <pre>
     * 1: top        (git)
     * 2: context    (git)
     * 3-8:   block 1: HEAD {ours-a, ours-b} / ======= / {theirs-x} / branch
     * 9: middle     (git)
     * 10: tail     (git)
     * 11-15: block 2: HEAD {ours-c} / ======= / {theirs-y} / branch
     * 16: bottom   (git)
     * </pre>
     */
    private static final String RAW = String.join("\n",
        "top",
        "context",
        "<<<<<<< HEAD",
        "ours-a",
        "ours-b",
        "=======",
        "theirs-x",
        ">>>>>>> branch",
        "middle",
        "tail",
        "<<<<<<< HEAD",
        "ours-c",
        "=======",
        "theirs-y",
        ">>>>>>> branch",
        "bottom") + "\n";

    private static final String OURS_SOURCE = String.join("\n",
        "top", "context", "ours-a", "ours-b", "middle", "tail", "ours-c", "bottom") + "\n";
    private static final String THEIRS_SOURCE = String.join("\n",
        "top", "context", "theirs-x", "middle", "tail", "theirs-y", "bottom") + "\n";
    private static final String RESOLVED = String.join("\n",
        "top", "context", "RES1", "middle", "tail", "RES2a", "RES2b", "bottom") + "\n";

    private static Map<Integer, List<String>> replacements() {
        return Map.of(
            1, List.of("RES1"),
            2, List.of("RES2a", "RES2b"));
    }

    private static List<ConflictMarkerParser.Block> blocks() {
        return ConflictMarkerParser.parse(RAW).blocks();
    }

    @Test
    @DisplayName("a faithful run: the sides and the resolution keep every git segment")
    void aFaithfulRunIsClean() {
        AutoMergeGuard.Result result = AutoMergeGuard.check(
            RAW, blocks(), OURS_SOURCE, THEIRS_SOURCE, RESOLVED, replacements());
        assertTrue(result.checked(), "there was raw text to compare");
        assertTrue(result.clean(), "the guard must be silent: " + result.violations());
        assertEquals(0, result.violationCount());
    }

    @Test
    @DisplayName("a file git merged without conflicts: the whole text is one segment, checked")
    void aFileWithoutConflictsChecksWhole() {
        AutoMergeGuard.Result result = AutoMergeGuard.check(
            "only\nlines\nhere\n", List.of(), "only\nlines\nhere\n", "only\nlines\nhere\n",
            "only\nlines\nhere\n", Map.of());
        assertTrue(result.checked());
        assertTrue(result.clean(), "the guard must be silent: " + result.violations());
    }

    @Test
    @DisplayName("a source that dropped a git line fails the ours check on that segment")
    void aDroppedLineFailsTheOursCheck() {
        // 'top' is git's first auto-merged line; the source dropped it, so the first segment
        // starts one line early and every line after it disagrees.
        String dropped = "context\nours-a\nours-b\nmiddle\ntail\nours-c\nbottom\n";
        AutoMergeGuard.Result result = AutoMergeGuard.check(
            RAW, blocks(), dropped, THEIRS_SOURCE, null, Map.of());
        assertFalse(result.clean());
        AutoMergeGuard.Violation first = result.violations().get(0);
        assertEquals("ours", first.check());
        assertEquals(0, first.segment(), "the disagreement sits in the first segment");
        assertEquals(1, first.gitLine(), "git's line 1 is 'top', the one the source dropped");
        assertEquals("top", first.gitText());
        assertEquals("context", first.ourText(), "ours jumped to git's second line");
    }

    @Test
    @DisplayName("a source that reworded a git line fails with both texts named")
    void aRewordedLineFails() {
        String reworded = OURS_SOURCE.replace("middle", "MIDDLE");
        AutoMergeGuard.Result result = AutoMergeGuard.check(
            RAW, blocks(), reworded, THEIRS_SOURCE, null, Map.of());
        assertFalse(result.clean());
        AutoMergeGuard.Violation first = result.violations().get(0);
        assertEquals("ours", first.check());
        assertEquals(1, first.segment(), "'middle' sits between the two blocks");
        assertEquals(9, first.gitLine(), "git's line 9 is 'middle', 1-based");
        assertEquals("middle", first.gitText());
        assertEquals("MIDDLE", first.ourText());
    }

    @Test
    @DisplayName("a resolution spliced one line off fails the resolved check")
    void aMisplacedReplacementFailsTheResolvedCheck() {
        // RES1 landed above 'context' instead of inside block 1's span: segment 0 lost a line,
        // segment 1 gained one — git's segments and the resolved text disagree.
        String misplaced = String.join("\n",
            "top", "RES1", "context", "middle", "tail", "RES2a", "RES2b", "bottom") + "\n";
        AutoMergeGuard.Result result = AutoMergeGuard.check(
            RAW, blocks(), OURS_SOURCE, THEIRS_SOURCE, misplaced, replacements());
        assertFalse(result.clean());
        assertEquals("resolved", result.violations().get(0).check());
    }

    @Test
    @DisplayName("a block whose lines are not the marker span's verbatim fails the span check")
    void aMisSpannedBlockFailsTheSpanCheck() {
        // A hand-made block claiming lines 3-6 while its raw text covers a different span:
        // the span check compares the scan's span lines with the block's own raw lines.
        ConflictMarkerParser.Block wrong = new ConflictMarkerParser.Block(
            1, 3, 6, "HEAD", "branch", null, null, "ours-a\nours-b", "theirs-x",
            "<<<<<<< HEAD\nours-a\n=======\n");
        AutoMergeGuard.Result result = AutoMergeGuard.check(
            RAW, List.of(wrong), OURS_SOURCE, THEIRS_SOURCE, null, Map.of());
        assertFalse(result.clean());
        assertEquals("span", result.violations().get(0).check());
    }

    @Test
    @DisplayName("no raw text means nothing to check, not a failure")
    void noRawTextIsNotChecked() {
        AutoMergeGuard.Result result = AutoMergeGuard.check(null, List.of(), null, null, null, null);
        assertFalse(result.checked());
        assertTrue(result.clean());
    }

    @Test
    @DisplayName("a side ending with a blank line: the parser counts it, the guard must too")
    void aSideEndingWithABlankLineStaysClean() {
        // The real corpus case that caught the mis-count (callmanager-override-vs-wrapup-method):
        // the theirs side ends with a blank line, and ParsedFile.splitSide keeps that blank as a
        // line of the side. A guard counting the side the way whole-file text is counted (trailing
        // empty line dropped) under-counts by one, misplaces the splice after it, and fails a
        // source that is perfectly faithful.
        String raw = String.join("\n",
            "top",
            "<<<<<<< HEAD",
            "ours-a",
            "=======",
            "theirs-x",
            "",
            ">>>>>>> branch",
            "bottom") + "\n";
        List<ConflictMarkerParser.Block> blocks = ConflictMarkerParser.parse(raw).blocks();
        String oursSource = "top\nours-a\nbottom\n";
        String theirsSource = "top\ntheirs-x\n\nbottom\n";
        AutoMergeGuard.Result result = AutoMergeGuard.check(
            raw, blocks, oursSource, theirsSource, null, Map.of());
        assertTrue(result.clean(), "the blank line is the side's own: " + result.violations());
    }

    @Test
    @DisplayName("the guard reads CRLF files the way the parser does")
    void crlfIsNormalised() {
        String crlf = RAW.replace("\n", "\r\n");
        AutoMergeGuard.Result result = AutoMergeGuard.check(
            crlf, ConflictMarkerParser.parse(crlf).blocks(),
            OURS_SOURCE.replace("\n", "\r\n"), THEIRS_SOURCE.replace("\n", "\r\n"),
            RESOLVED.replace("\n", "\r\n"), replacements());
        assertTrue(result.clean(), "the guard must be silent: " + result.violations());
    }
}