// {@link com.codebuddy.merge.TryCatchWrapConflictResolver} Recognises and explains try/catch wrap conflicts.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import com.codebuddy.merge.jetbrains.merge.MergeResolve;
import com.codebuddy.merge.jetbrains.text.ComparisonPolicy;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Handles {@link ConflictType#TRY_CATCH_WRAP} conflicts: one branch wrapped a block in
 * {@code try}/{@code catch} while the other branch edited inside the same block (note 2 of the
 * quality plan).
 *
 * <h2>What the boundary permits, and what this resolver does with it</h2>
 *
 * <p>The wrap changes what happens to an exception thrown inside the block, so the merge is never
 * mechanical. Two outcomes, and the split is the plan's:
 *
 * <ul>
 *   <li><b>disjoint and semantics-preserving</b> — the wrapping side changed nothing inside the
 *       block (it only wrapped), the catch only rethrows what it catches, and the ported resolve
 *       pass composes the two sides: the composed result — the wrap with the inner change applied
 *       — is offered as a {@code REVIEW} resolution with an explanation. {@code REVIEW} is a human
 *       confirming, which is what the inherited boundary permits; the composition is a function of
 *       its inputs, not a choice between intents.</li>
 *   <li><b>overlapping, or exception-semantics-sensitive</b> — a side edited inside the block
 *       beyond wrapping, or the catch handles the exception instead of rethrowing it: a manual
 *       resolution carrying the precise description — what was wrapped, what the catch does, what
 *       changed inside. A catch that handles errors is a behaviour change — exceptions that
 *       previously propagated now stop at the handler — and the description names it, never
 *       buries it.</li>
 * </ul>
 *
 * <p>The wrap-only side (the other side unchanged) is an ordinary one-sided merge and never
 * becomes a conflict; two wrapped sides, or a {@code try}/{@code finally} with no catch, are not
 * this shape either and stay with the structural residual. Those corners are recorded as the
 * plan's Phase 3 decision.
 *
 * <h2>The shape question is shared, not duplicated</h2>
 *
 * <p>{@link #tryCatchWrap} is the one question detection and resolution ask — what counts as a
 * wrap conflict — so the two cannot disagree about what was recognised, exactly as
 * {@link MethodRenameConflictResolver#renamedMethod} and
 * {@link ConditionChangeConflictResolver#changedConditions} do for their shapes.
 */
public final class TryCatchWrapConflictResolver extends AbstractConflictResolver {

    /**
     * One recognised wrap conflict, with everything the description and the composition decision
     * need.
     *
     * @param wrapBranch        which branch wrapped the block: 1 or 2
     * @param baseStatements    the base block's statements, trimmed and in order
     * @param wrappedStatements the wrapping side's statements inside its {@code try} block
     * @param otherStatements   the unwrapped side's statements for the same block
     * @param catchHeaders      the catch clauses, as written, e.g. {@code catch (RuntimeException e)}
     * @param catchBodies       each catch body's statements, trimmed and in order
     */
    public record TryCatchWrap(int wrapBranch,
                               List<String> baseStatements,
                               List<String> wrappedStatements,
                               List<String> otherStatements,
                               List<String> catchHeaders,
                               List<String> catchBodies) {

        public TryCatchWrap {
            baseStatements = List.copyOf(baseStatements);
            wrappedStatements = List.copyOf(wrappedStatements);
            otherStatements = List.copyOf(otherStatements);
            catchHeaders = List.copyOf(catchHeaders);
            catchBodies = List.copyOf(catchBodies);
        }

        /** The other branch: the one that did not wrap. */
        public int otherBranch() {
            return wrapBranch == 1 ? 2 : 1;
        }

        /**
         * True when the wrapping side changed nothing inside the block: it only wrapped. A side
         * that also edited inside can overlap with the other side's edit, and the tool cannot
         * prove disjointness without resolved symbols, so such a shape is described, never
         * composed.
         */
        public boolean wrapIsPure() {
            return wrappedStatements.equals(baseStatements);
        }

        /**
         * True when no catch body does more than rethrow what it caught. A catch that handles the
         * exception — logs it, returns a default, swallows it — changes what happens to errors
         * that previously propagated, and that is a behaviour change the description must name.
         */
        public boolean catchesOnlyRethrow() {
            for (List<String> body : bodies()) {
                if (!rethrowsEvery(body)) {
                    return false;
                }
            }
            return true;
        }

        private List<List<String>> bodies() {
            List<List<String>> bodies = new ArrayList<>();
            for (String body : catchBodies) {
                bodies.add(body.isEmpty() ? List.of() : List.of(body.split("\n")));
            }
            return bodies;
        }

        private static boolean rethrowsEvery(List<String> statements) {
            if (statements.isEmpty()) {
                // An empty catch body swallows the exception: the least rethrowing body there is.
                return false;
            }
            for (String statement : statements) {
                if (!statement.startsWith("throw ")) {
                    return false;
                }
            }
            return true;
        }

        /** The statements the unwrapped side added inside the block, against the base. */
        public List<String> addedByOther() {
            return without(baseStatements, otherStatements);
        }

        /** The statements the unwrapped side removed from the block, against the base. */
        public List<String> removedByOther() {
            return without(otherStatements, baseStatements);
        }

        /** The statements the wrapping side added inside the block, against the base. */
        public List<String> addedByWrap() {
            return without(baseStatements, wrappedStatements);
        }

        /** The statements the wrapping side removed from the block, against the base. */
        public List<String> removedByWrap() {
            return without(wrappedStatements, baseStatements);
        }

        private static List<String> without(List<String> from, List<String> exclude) {
            Set<String> gone = new LinkedHashSet<>(exclude);
            List<String> remaining = new ArrayList<>();
            for (String statement : from) {
                if (!gone.contains(statement)) {
                    remaining.add(statement);
                }
            }
            return remaining;
        }
    }

    @Override
    public ConflictType supportedType() {
        return ConflictType.TRY_CATCH_WRAP;
    }

    /**
     * {@link AnalysisLevel#TEXT_LOCAL}: the block's own lines — the {@code try}/{@code catch} scan
     * and the statement sets compared as text. Nothing outside the block is read and no type is
     * resolved; the composition it offers is the ported pass's, which is equally text-bound.
     */
    @Override
    public AnalysisLevel maxAnalysisLevel() {
        return AnalysisLevel.TEXT_LOCAL;
    }

    @Override
    protected ConflictResolution doResolve(Conflict conflict) {
        Optional<TryCatchWrap> shape = tryCatchWrap(conflict.getBaseCode(),
            conflict.getBranch1Code(), conflict.getBranch2Code());
        if (shape.isEmpty()) {
            return null;
        }
        TryCatchWrap wrap = shape.get();

        if (!wrap.wrapIsPure() || !wrap.catchesOnlyRethrow()) {
            // Overlapping edits, or a catch that handles the exception: a behaviour change. The
            // plan's boundary is explicit — described precisely, never merged.
            return declined(conflict, wrap,
                !wrap.wrapIsPure()
                    ? "a side edited inside the wrapped block, so the edits cannot be shown disjoint"
                    : "the catch handles the exception instead of rethrowing it");
        }

        // Disjoint and semantics-preserving: compose with the ported pass, under the policy the
        // module's detection uses by default, so the wrapping side's re-indent is not mistaken
        // for a competing edit.
        MergeResolve.Result composed = MergeResolve.resolve(conflict.getBranch1Code(),
            conflict.getBaseCode(), conflict.getBranch2Code(), ComparisonPolicy.TRIM_WHITESPACES);
        if (composed.refused()) {
            return declined(conflict, wrap,
                "the ported resolve pass could not compose the wrap with the inner edit");
        }

        return reviewResolution(conflict, ConflictResolution.ResolutionStrategy.MERGE_SAFE)
            .resolvedCode(composed.mergedText())
            .explanation("Branch " + wrap.wrapBranch() + " wrapped the block in try/catch ("
                + String.join(", ", wrap.catchHeaders()) + ") and branch " + wrap.otherBranch()
                + " changed inside it; the composition keeps the wrap with the inner change "
                + "applied. Confirm the merged behaviour — including which exceptions the catch "
                + "lets through — is what was intended.")
            .alternativePaths(describeOptions(conflict))
            .build();
    }

    /**
     * The manual resolution for a shape the boundary will not compose: it carries the precise
     * description — what was wrapped, what the catch does, what changed inside — so the reviewer
     * reads the shape instead of a generic refusal.
     */
    private ConflictResolution declined(Conflict conflict, TryCatchWrap wrap, String reason) {
        return reviewResolution(conflict, ConflictResolution.ResolutionStrategy.MANUAL)
            .kind(ConflictResolution.ResolutionKind.MANUAL)
            .resolvedCode(ConflictResolution.MANUAL_MARKER)
            .explanation(describe(wrap) + " The shape is not composed: " + reason + ".")
            .alternativePaths(describeOptions(conflict))
            .build();
    }

    @Override
    protected List<FixPath> describeOptions(Conflict conflict) {
        Optional<TryCatchWrap> shape = tryCatchWrap(conflict.getBaseCode(),
            conflict.getBranch1Code(), conflict.getBranch2Code());
        if (shape.isEmpty()) {
            // Not this shape: the base class appends the manual escape hatch, which is the honest
            // answer for a conflict whose shape is unknown.
            return List.of();
        }
        TryCatchWrap wrap = shape.get();
        boolean composable = wrap.wrapIsPure() && wrap.catchesOnlyRethrow();

        List<FixPath> paths = new ArrayList<>();
        if (composable) {
            paths.add(newFixPath(conflict)
                .description("Keep the wrap with the inner change applied")
                .options("Keep the composed wrap", "Keep branch " + wrap.wrapBranch() + "'s block",
                    "Keep branch " + wrap.otherBranch() + "'s block")
                .recommended("Keep the composed wrap")
                .justification(describe(wrap) + " The inner edit is disjoint from the wrap and "
                    + "the catch only rethrows, so the composition is a function of the two "
                    + "inputs rather than a choice between intents.")
                .impact("The composed result is offered for confirmation; the catch lets through "
                    + "exactly the exceptions it catches.")
                .build());
        }
        paths.add(newFixPath(conflict)
            .description(composable
                ? "Keep one side wholesale"
                : "Decide what the wrap and the inner edit become")
            .options("Keep branch " + wrap.wrapBranch() + "'s block (the wrap)",
                "Keep branch " + wrap.otherBranch() + "'s block (the inner edit)")
            .recommended(null)
            .justification(describe(wrap))
            .impact(composable
                ? "One branch's change is discarded: either the inner edit or the wrap."
                : "A catch that handles the exception changes which exceptions propagate — a "
                    + "behaviour change, and taking one side wholesale discards the other's "
                    + "intent.")
            .build());
        paths.add(manualFixPath(conflict));
        return List.copyOf(paths);
    }

    /**
     * The precise description the conflict, the fix paths and the refusal all quote: what was
     * wrapped, what the catch does, what changed inside.
     */
    public static String describe(TryCatchWrap wrap) {
        StringBuilder text = new StringBuilder();
        text.append("branch ").append(wrap.wrapBranch())
            .append(" wrapped the base block (").append(String.join(" ", wrap.baseStatements()))
            .append(") in try/catch: ").append(String.join(", ", wrap.catchHeaders()));
        for (int index = 0; index < wrap.catchBodies().size(); index++) {
            String body = wrap.catchBodies().get(index);
            text.append(" — the body ").append(body.isEmpty() ? "swallows the exception"
                : rethrows(body) ? "rethrows what it catches" : "handles the exception: " + body);
        }
        if (!wrap.wrapIsPure()) {
            // The wrapping side edited inside too: its edits are part of "what changed inside",
            // and the refusal has to name them or the description would describe only one side
            // of a two-sided edit.
            appendInnerChanges(text, wrap.wrapBranch(), wrap.addedByWrap(), wrap.removedByWrap());
        }
        appendInnerChanges(text, wrap.otherBranch(), wrap.addedByOther(), wrap.removedByOther());
        if (!wrap.catchesOnlyRethrow()) {
            text.append(". The catch handles the exception — errors that previously propagated "
                + "now stop at the handler: a behaviour change, never merged silently");
        }
        return text.toString();
    }

    private static void appendInnerChanges(StringBuilder text, int branch,
                                           List<String> added, List<String> removed) {
        text.append(". Branch ").append(branch)
            .append(added.isEmpty() && removed.isEmpty()
                ? " changed inside the block (no statement-level change recognised)"
                : " changed inside the block");
        if (!added.isEmpty()) {
            text.append(": added ").append(added);
        }
        if (!removed.isEmpty()) {
            text.append(added.isEmpty() ? ": removed " : " and removed ").append(removed);
        }
    }

    private static boolean rethrows(String body) {
        for (String statement : body.split("\n")) {
            if (!statement.isBlank() && !statement.trim().startsWith("throw ")) {
                return false;
            }
        }
        return true;
    }

    // ---------------------------------------------------------------- the shared shape question

    /**
     * The wrap conflict shared by detection and resolution, if any: exactly one side wrapped a
     * block in {@code try}/{@code catch} while the other side changed inside the same block.
     *
     * <p>Deliberately conservative, and every clause is a way the shape could be something else:
     *
     * <ul>
     *   <li><b>exactly one side wrapped.</b> Two wrapped sides is a different story (and stays
     *       with the structural residual); a {@code try}/{@code finally} with no catch preserves
     *       exception semantics and is not a wrap in this sense;</li>
     *   <li><b>the other side changed inside.</b> A one-sided wrap is an ordinary merge — the
     *       wrapped side simply applies — as every other detector treats a one-sided change;</li>
     *   <li><b>the base block is recognised.</b> Statements are compared trimmed, so the wrapping
     *       side's re-indent does not defeat the comparison; a side whose statements cannot be
     *       paired with the base's is not described as a wrap.</li>
     * </ul>
     *
     * @return the recognised shape, or empty when none was
     */
    public static Optional<TryCatchWrap> tryCatchWrap(String baseCode, String branch1Code,
                                                      String branch2Code) {
        List<String> baseStatements = MethodBodyChangeConflictResolver.statementsIn(baseCode);
        if (baseStatements.isEmpty()) {
            return Optional.empty();
        }

        Wrapped first = findTryCatch(branch1Code);
        Wrapped second = findTryCatch(branch2Code);
        if (first == null && second == null) {
            return Optional.empty();
        }
        if ((first == null) == (second == null)) {
            // Either neither side wrapped, or both did: two wrapped sides is a different story
            // (the structural residual), and neither is not this shape at all.
            return Optional.empty();
        }

        Wrapped wrap = first != null ? first : second;
        String otherCode = first != null ? branch2Code : branch1Code;
        List<String> otherStatements = MethodBodyChangeConflictResolver.statementsIn(otherCode);
        if (otherStatements.equals(baseStatements)) {
            // The other side did not change inside: a one-sided wrap is an ordinary merge.
            return Optional.empty();
        }

        return Optional.of(new TryCatchWrap(
            first != null ? 1 : 2,
            baseStatements,
            wrap.statements(),
            otherStatements,
            wrap.headers(),
            wrap.bodies()));
    }

    /**
     * One side's {@code try}/{@code catch} region, if the side has one: the statements inside the
     * {@code try} block, the catch clause headers and the catch bodies, all trimmed. {@code null}
     * when the side carries no try/catch, a try with an unbalanced brace, or a try whose next
     * keyword is not a catch.
     */
    private record Wrapped(List<String> statements, List<String> headers, List<String> bodies) {
    }

    private static Wrapped findTryCatch(String code) {
        if (code == null) {
            return null;
        }
        int index = 0;
        int length = code.length();
        while (index < length) {
            char c = code.charAt(index);
            if (c == '/' && index + 1 < length && code.charAt(index + 1) == '/') {
                index = skipLineComment(code, index);
                continue;
            }
            if (c == '/' && index + 1 < length && code.charAt(index + 1) == '*') {
                index = skipBlockComment(code, index);
                continue;
            }
            if (c == '"' && index + 2 < length && code.charAt(index + 1) == '"'
                && code.charAt(index + 2) == '"') {
                index = skipTextBlock(code, index);
                continue;
            }
            if (c == '"') {
                index = skipStringLiteral(code, index);
                continue;
            }
            if (c == '\'') {
                index = skipCharLiteral(code, index);
                continue;
            }
            if (Character.isJavaIdentifierStart(c)) {
                int end = index;
                while (end < length && Character.isJavaIdentifierPart(code.charAt(end))) {
                    end++;
                }
                if ("try".equals(code.substring(index, end))) {
                    Wrapped found = tryRegionAt(code, end);
                    if (found != null) {
                        return found;
                    }
                }
                index = end;
                continue;
            }
            index++;
        }
        return null;
    }

    /**
     * The try/catch region starting at the {@code try} keyword ending at {@code tryEnd}: the
     * matching {@code }} of the try block, then at least one {@code catch} clause. A try whose
     * next keyword is not a catch (a bare {@code finally}, say) is not this shape.
     */
    private static Wrapped tryRegionAt(String code, int tryEnd) {
        int open = skipWhitespace(code, tryEnd);
        if (open >= code.length() || code.charAt(open) != '{') {
            return null;
        }
        int close = matchingBrace(code, open);
        if (close < 0) {
            return null;
        }
        String wrappedText = code.substring(open + 1, close);

        List<String> headers = new ArrayList<>();
        List<String> bodies = new ArrayList<>();
        int cursor = skipWhitespace(code, close + 1);
        while (cursor < code.length()) {
            if (!startsKeyword(code, cursor, "catch")) {
                return null;
            }
            int paren = skipWhitespace(code, cursor + "catch".length());
            if (paren >= code.length() || code.charAt(paren) != '(') {
                return null;
            }
            int parenClose = matchingParen(code, paren);
            if (parenClose < 0) {
                return null;
            }
            headers.add(code.substring(cursor, parenClose + 1).trim());

            int brace = skipWhitespace(code, parenClose + 1);
            if (brace >= code.length() || code.charAt(brace) != '{') {
                return null;
            }
            int braceClose = matchingBrace(code, brace);
            if (braceClose < 0) {
                return null;
            }
            bodies.add(String.join("\n", MethodBodyChangeConflictResolver.statementsIn(
                code.substring(brace + 1, braceClose))));
            cursor = skipWhitespace(code, braceClose + 1);
        }
        if (headers.isEmpty()) {
            return null;
        }
        return new Wrapped(MethodBodyChangeConflictResolver.statementsIn(wrappedText),
            headers, bodies);
    }

    private static boolean startsKeyword(String code, int from, String keyword) {
        if (!code.startsWith(keyword, from)) {
            return false;
        }
        int after = from + keyword.length();
        return after >= code.length() || !Character.isJavaIdentifierPart(code.charAt(after));
    }

    private static int matchingBrace(String code, int open) {
        int depth = 0;
        int index = open;
        int length = code.length();
        while (index < length) {
            char c = code.charAt(index);
            if (c == '/' && index + 1 < length && code.charAt(index + 1) == '/') {
                index = skipLineComment(code, index);
                continue;
            }
            if (c == '/' && index + 1 < length && code.charAt(index + 1) == '*') {
                index = skipBlockComment(code, index);
                continue;
            }
            if (c == '"' && index + 2 < length && code.charAt(index + 1) == '"'
                && code.charAt(index + 2) == '"') {
                index = skipTextBlock(code, index);
                continue;
            }
            if (c == '"') {
                index = skipStringLiteral(code, index);
                continue;
            }
            if (c == '\'') {
                index = skipCharLiteral(code, index);
                continue;
            }
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return index;
                }
            }
            index++;
        }
        return -1;
    }

    private static int matchingParen(String code, int open) {
        int depth = 0;
        int index = open;
        int length = code.length();
        while (index < length) {
            char c = code.charAt(index);
            if (c == '"' && index + 2 < length && code.charAt(index + 1) == '"'
                && code.charAt(index + 2) == '"') {
                index = skipTextBlock(code, index);
                continue;
            }
            if (c == '"') {
                index = skipStringLiteral(code, index);
                continue;
            }
            if (c == '\'') {
                index = skipCharLiteral(code, index);
                continue;
            }
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return index;
                }
            }
            index++;
        }
        return -1;
    }

    private static int skipWhitespace(String code, int from) {
        int index = from;
        while (index < code.length() && Character.isWhitespace(code.charAt(index))) {
            index++;
        }
        return index;
    }

    private static int skipLineComment(String code, int from) {
        int index = from + 2;
        while (index < code.length() && code.charAt(index) != '\n') {
            index++;
        }
        return index;
    }

    private static int skipBlockComment(String code, int from) {
        int index = code.indexOf("*/", from + 2);
        return index < 0 ? code.length() : index + 2;
    }

    private static int skipTextBlock(String code, int from) {
        int closing = code.indexOf("\"\"\"", from + 3);
        return closing < 0 ? code.length() : closing + 3;
    }

    private static int skipStringLiteral(String code, int from) {
        int index = from + 1;
        while (index < code.length()) {
            char c = code.charAt(index);
            if (c == '\\') {
                index += 2;
                continue;
            }
            if (c == '"') {
                return index + 1;
            }
            if (c == '\n') {
                return index;
            }
            index++;
        }
        return code.length();
    }

    private static int skipCharLiteral(String code, int from) {
        int index = from + 1;
        while (index < code.length()) {
            char c = code.charAt(index);
            if (c == '\\') {
                index += 2;
                continue;
            }
            if (c == '\'') {
                return index + 1;
            }
            if (c == '\n') {
                return index;
            }
            index++;
        }
        return code.length();
    }
}
