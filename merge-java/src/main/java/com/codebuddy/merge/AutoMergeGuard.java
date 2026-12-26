package com.codebuddy.merge;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The guard against our tooling changing how the UNCONFLICTED parts merge: everything git's own
 * merge wrote outside a conflict block must reach every artifact we produce from it — the sides'
 * whole-file sources, the resolved text — verbatim, in line space, at the position git put it.
 *
 * <p>The oracle is the marked file itself: git's merge output carries the conflict regions as
 * marker spans, and every line OUTSIDE those spans is git's auto-merge, byte for byte (line
 * endings normalised to the file's dominant one, the parser's documented reading). Our tooling
 * touches those lines only by copying them: the sides splice the block's side text over the
 * marker span, the resolved text splices the applied resolution over it, and neither may move,
 * drop, reword or re-indent a single line around it. A parser that mis-spans a block, a splice
 * that lands one line off, a policy that rewrites a quiet line: every one of them shows up as a
 * segment of one of the artifacts disagreeing with git's.
 *
 * <p>Four checks, in the order the corruption could enter:
 * <ol>
 *   <li><b>the spans are verbatim</b> — the lines the report's block occupies are exactly the
 *   lines between the {@code <<<<<<<} and {@code >>>>>>>} markers git wrote, so a resolution
 *   splices where git conflicted and nowhere else;</li>
 *   <li><b>the ours source</b> — between the spliced sides it carries git's segments unchanged;</li>
 *   <li><b>the theirs source</b> — the same walk on the other side's text;</li>
 *   <li><b>the resolved text</b> — between the applied replacements it carries git's segments
 *   unchanged, which is the text {@code --applyFixes} would write.</li>
 * </ol>
 *
 * <p>Pure and text-only, so a test can hand it a corrupted artifact and pin the violation: the
 * guard never reads the file, never writes, and never decides anything — it says what git wrote
 * and what we produced, and whether they agree.
 */
public final class AutoMergeGuard {

    private AutoMergeGuard() {
    }

    /**
     * One disagreement: where git's text and ours do, in git's line space.
     *
     * @param check     which check fired: {@code span}, {@code ours}, {@code theirs}, {@code resolved}
     * @param segment   0-based index of the segment between two conflict blocks
     * @param gitLine   1-based line of the disagreement in git's text
     * @param gitText   git's line there, or {@code null} when git has no line (the segment is short)
     * @param ourText   our line there, or {@code null} when we have no line (the segment is long)
     */
    public record Violation(String check, int segment, int gitLine, String gitText, String ourText) {
        @Override
        public String toString() {
            return check + " segment " + segment + " at git line " + gitLine
                + ": git=" + (gitText == null ? "<none>" : gitText)
                + " ours=" + (ourText == null ? "<none>" : ourText);
        }
    }

    /**
     * The guard's verdict over one file.
     *
     * @param checked    false when there was nothing to compare (no raw text); a file with no
     *                   blocks still checks: git's whole text is one auto-merged segment
     * @param violations every disagreement, in check order then segment order
     */
    public record Result(boolean checked, List<Violation> violations) {

        public Result {
            violations = List.copyOf(violations);
        }

        public boolean clean() {
            return violations.isEmpty();
        }

        public int violationCount() {
            return violations.size();
        }
    }

    private static final String OPEN = "<<<<<<<";
    private static final String SEP = "|||||||";
    private static final String MID = "=======";
    private static final String CLOSE = ">>>>>>>";

    /**
     * Run the guard over one file's artifacts.
     *
     * @param rawText      the marked file as git left it (mixed endings tolerated)
     * @param blocks       the parsed blocks, in file order, with their side texts
     * @param oursSource   the whole-file ours source the report carries
     * @param theirsSource the whole-file theirs source the report carries
     * @param resolvedText the text the applied replacements produce, or {@code null} when no
     *                     replacement was applied (check 4 then has nothing to say)
     * @param replacements the applied replacement lines per block number, for check 4's walk
     */
    public static Result check(String rawText,
                               List<ConflictMarkerParser.Block> blocks,
                               String oursSource,
                               String theirsSource,
                               String resolvedText,
                               Map<Integer, List<String>> replacements) {
        if (rawText == null) return new Result(false, List.of());
        List<String> git = lines(rawText);
        List<List<String>> segments = segmentsOutsideSpans(git);
        List<int[]> spans = spans(git);
        List<Violation> violations = new ArrayList<>();
        checkSpans(git, blocks, spans, violations);
        if (blocks == null || blocks.size() != spans.size()) {
            // The spans and the blocks disagree — check 1 said so, and the walks below key
            // spliced positions off the blocks' side lengths, which no longer line up.
            return new Result(true, violations);
        }
        checkSource(git, segments, blocks, spans, oursSource, "ours", violations);
        checkSource(git, segments, blocks, spans, theirsSource, "theirs", violations);
        if (resolvedText != null) {
            checkResolved(git, segments, blocks, spans, resolvedText, replacements, violations);
        }
        return new Result(true, violations);
    }

    /** Lines in {@code "\n"} space: mixed endings normalise the way the parser's own reading does. */
    private static List<String> lines(String text) {
        String normalised = text.replace("\r\n", "\n").replace("\r", "\n");
        List<String> out = new ArrayList<>(List.of(normalised.split("\n", -1)));
        if (!out.isEmpty() && out.get(out.size() - 1).isEmpty()) out.remove(out.size() - 1);
        return out;
    }

    /** The marker spans git wrote: [first, last] 0-based inclusive line indices. */
    private static List<int[]> spans(List<String> git) {
        List<int[]> out = new ArrayList<>();
        int open = -1;
        for (int i = 0; i < git.size(); i++) {
            String line = git.get(i);
            if (open < 0 && startsAt(line, OPEN)) open = i;
            else if (open >= 0 && startsAt(line, CLOSE)) {
                out.add(new int[] { open, i });
                open = -1;
            }
        }
        return out;
    }

    private static boolean startsAt(String line, String marker) {
        return line.startsWith(marker);
    }

    /** git's lines between the spans: the auto-merged segments, in order. */
    private static List<List<String>> segmentsOutsideSpans(List<String> git) {
        List<List<String>> out = new ArrayList<>();
        List<int[]> spans = spans(git);
        int from = 0;
        for (int[] span : spans) {
            out.add(new ArrayList<>(git.subList(from, span[0])));
            from = span[1] + 1;
        }
        out.add(new ArrayList<>(git.subList(from, git.size())));
        return out;
    }

    /** Check 1: the block's lines are exactly the marker span's lines, verbatim. */
    private static void checkSpans(List<String> git, List<ConflictMarkerParser.Block> blocks,
                                   List<int[]> spans, List<Violation> violations) {
        if (blocks == null || blocks.size() != spans.size()) {
            violations.add(new Violation("span", 0, 1, "<" + spans.size() + " spans>",
                "<" + (blocks == null ? 0 : blocks.size()) + " blocks>"));
            return;
        }
        for (int k = 0; k < blocks.size(); k++) {
            ConflictMarkerParser.Block block = blocks.get(k);
            int[] span = spans.get(k);
            List<String> inSpan = git.subList(span[0], span[1] + 1);
            List<String> rawLines = lines(block.raw());
            if (!inSpan.equals(rawLines)) {
                violations.add(new Violation("span", k, span[0] + 1,
                    inSpan.isEmpty() ? null : inSpan.get(0),
                    rawLines.isEmpty() ? null : rawLines.get(0)));
            }
        }
    }

    /**
     * Checks 2 and 3: the source between the spliced sides carries git's segments. The splice
     * positions are walked from the spans and the side lengths (the block's own text), never read
     * off the source — a source that moved a segment, dropped a line or gained one disagrees here.
     */
    private static void checkSource(List<String> git, List<List<String>> segments,
                                    List<ConflictMarkerParser.Block> blocks, List<int[]> spans,
                                    String source, String check, List<Violation> violations) {
        if (source == null) return;
        List<String> oursLines = lines(source);
        List<int[]> sourceSpans = spliceSpans(spans, blocks, sideLengths(blocks, check));
        compareSegments(git, segments, oursLines, sourceSpans, check, violations);
    }

    /** Check 4: the resolved text between the replacements carries git's segments. */
    private static void checkResolved(List<String> git, List<List<String>> segments,
                                      List<ConflictMarkerParser.Block> blocks, List<int[]> spans,
                                      String resolvedText, Map<Integer, List<String>> replacements,
                                      List<Violation> violations) {
        List<String> resolvedLines = lines(resolvedText);
        List<Integer> lengths = new ArrayList<>();
        for (ConflictMarkerParser.Block block : blocks) {
            List<String> replacement = replacements == null ? null : replacements.get(block.number());
            lengths.add(replacement == null ? spanLength(spans, block) : replacement.size());
        }
        List<int[]> resolvedSpans = spliceSpans(spans, blocks, lengths);
        compareSegments(git, segments, resolvedLines, resolvedSpans, "resolved", violations);
    }

    private static int spanLength(List<int[]> spans, ConflictMarkerParser.Block block) {
        int index = block.number() - 1;
        if (index < 0 || index >= spans.size()) return 0;
        return spans.get(index)[1] - spans.get(index)[0] + 1;
    }

    /**
     * How many lines {@code ParsedFile.rebuild} splices in for a side: the parser's own
     * {@code splitSide} reading — the side's text split on newlines KEEPING a trailing empty
     * element (a side ending with a blank line contributes that blank line as a line of its
     * own), and a null or empty side contributing none. Counting the side the way the whole
     * file's text is counted (trailing empty line dropped) would under-count every side ending
     * blank by one, misplace every splice after it, and fail the segment comparison against a
     * source that is perfectly faithful — the real corpus case that caught it: the theirs side
     * of {@code callmanager-override-vs-wrapup-method} ends with a blank line.
     */
    private static List<Integer> sideLengths(List<ConflictMarkerParser.Block> blocks, String check) {
        List<Integer> out = new ArrayList<>();
        for (ConflictMarkerParser.Block block : blocks) {
            String side = "theirs".equals(check) ? block.theirs() : block.ours();
            out.add(splitSideCount(side));
        }
        return out;
    }

    private static int splitSideCount(String side) {
        if (side == null || side.isEmpty()) {
            return 0;
        }
        String normalised = side.replace("\r\n", "\n").replace("\r", "\n");
        return List.of(normalised.split("\n", -1)).size();
    }

    /**
     * Where each block's replacement sits in a spliced text: the span's start plus every earlier
     * replacement's (replacement length - span length).
     */
    private static List<int[]> spliceSpans(List<int[]> spans, List<ConflictMarkerParser.Block> blocks,
                                           List<Integer> replacementLengths) {
        List<int[]> out = new ArrayList<>();
        int delta = 0;
        for (int k = 0; k < spans.size() && k < replacementLengths.size(); k++) {
            int start = spans.get(k)[0] + delta;
            int length = replacementLengths.get(k);
            out.add(new int[] { start, start + length - 1 });
            delta += length - (spans.get(k)[1] - spans.get(k)[0] + 1);
        }
        return out;
    }

    /** The segments of a spliced text (between its spans) against git's, first difference wins. */
    private static void compareSegments(List<String> git, List<List<String>> gitSegments,
                                        List<String> spliced, List<int[]> splicedSpans,
                                        String check, List<Violation> violations) {
        List<List<String>> ourSegments = new ArrayList<>();
        int from = 0;
        for (int[] span : splicedSpans) {
            int to = Math.min(Math.max(span[0], from), spliced.size());
            ourSegments.add(new ArrayList<>(spliced.subList(from, to)));
            from = Math.min(span[1] + 1, spliced.size());
        }
        ourSegments.add(new ArrayList<>(spliced.subList(Math.min(from, spliced.size()), spliced.size())));
        int hi = Math.min(gitSegments.size(), ourSegments.size());
        if (gitSegments.size() != ourSegments.size()) {
            violations.add(new Violation(check, -1, 1,
                "<" + gitSegments.size() + " segments>", "<" + ourSegments.size() + " segments>"));
        }
        for (int s = 0; s < hi; s++) {
            List<String> a = gitSegments.get(s);
            List<String> b = ourSegments.get(s);
            int len = Math.min(a.size(), b.size());
            for (int i = 0; i < len; i++) {
                if (!a.get(i).equals(b.get(i))) {
                    int gitLine = segmentStartLine(git, gitSegments, s) + i;
                    violations.add(new Violation(check, s, gitLine, a.get(i), b.get(i)));
                    return;
                }
            }
            if (a.size() != b.size()) {
                int gitLine = segmentStartLine(git, gitSegments, s) + len;
                violations.add(new Violation(check, s, gitLine,
                    len < a.size() ? a.get(len) : null, len < b.size() ? b.get(len) : null));
                return;
            }
        }
    }

    /** 1-based git line where segment {@code s} starts: after every earlier span and segment. */
    private static int segmentStartLine(List<String> git, List<List<String>> segments, int s) {
        List<int[]> spans = spans(git);
        int line = 0;
        for (int k = 0; k < s && k < segments.size(); k++) {
            line += segments.get(k).size();
            if (k < spans.size()) line += spans.get(k)[1] - spans.get(k)[0] + 1;
        }
        return line + 1;
    }
}