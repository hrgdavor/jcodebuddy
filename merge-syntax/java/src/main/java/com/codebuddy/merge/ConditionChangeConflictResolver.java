// {@link com.codebuddy.merge.ConditionChangeConflictResolver} Describes if-condition changes no automatic answer may make.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Handles {@link ConflictType#CONDITION_CHANGE} conflicts: the same {@code if} condition changed
 * <b>differently</b> on each branch — a term added on one side and a different term added on the
 * other, or a term removed where the other side kept or changed it.
 *
 * <h2>Why this always refuses</h2>
 *
 * <p>A condition decides <em>when</em> code runs. Two branches that refined the same condition in
 * different directions do not leave a composed answer in their inputs the way two additive
 * imports do: the conjunction of two refinements is a semantic judgement about intent — the
 * inherited boundary ({@code DESIGN_NEVER_AUTO_RESOLVED.md}) excludes exactly this kind of
 * substitutive change from automation, and note 6 of the quality plan asks for recognition and a
 * precise description, never an automatic answer. So this resolver declines every resolution and
 * spends its effort on the description: {@link #changedConditions} names which terms moved, on
 * which side, and the fix paths carry that description to the reviewer.
 *
 * <h2>The {@code ()} sub-case is not here</h2>
 *
 * <p>Note 6 also asks about a condition <em>wrapped in extra parentheses</em>. That is formatting,
 * semantically neutral, and it never becomes a conflict: {@link #normalizeCondition} strips
 * redundant outer parentheses before comparing, so a paren-wrap-only difference compares equal and
 * no conflict fires — normalized, not adjudicated. The output rule for the merged text rides
 * note 1's decision (Phase 4); until it lands, the interim rule is that the ordinary line merge
 * produces the text, because this detector chooses no side's text when there is no conflict.
 *
 * <h2>The shape question is shared, not duplicated</h2>
 *
 * <p>{@link #changedConditions} is the one question detection and resolution ask — what counts as
 * a condition change — so the two cannot disagree about what was recognised, exactly as
 * {@link MethodRenameConflictResolver#renamedMethod} is shared between its detector and resolver.
 */
public final class ConditionChangeConflictResolver extends AbstractConflictResolver {

    /**
     * One {@code if} condition both branches changed in different ways, with the term-level
     * description of each side's change: which terms it added to, and removed from, the base
     * condition. Both lists empty on one side means that side restructured the condition without
     * changing its terms — a reorder or an operator change — which is described rather than
     * invented away.
     */
    public record ConditionChange(String baseCondition,
                                  String branch1Condition,
                                  String branch2Condition,
                                  List<String> addedByBranch1,
                                  List<String> removedByBranch1,
                                  List<String> addedByBranch2,
                                  List<String> removedByBranch2) {

        public ConditionChange {
            addedByBranch1 = List.copyOf(addedByBranch1);
            removedByBranch1 = List.copyOf(removedByBranch1);
            addedByBranch2 = List.copyOf(addedByBranch2);
            removedByBranch2 = List.copyOf(removedByBranch2);
        }
    }

    @Override
    public ConflictType supportedType() {
        return ConflictType.CONDITION_CHANGE;
    }

    /**
     * {@link AnalysisLevel#TEXT_LOCAL}: this resolver never decides anything, so the level describes
     * what it <em>objects from</em> — and that is a text-level reading of the block's own code: the
     * {@code if} keyword scan, the parenthesis match and the term split never read outside the
     * block, never model a declaration and never resolve a type. Like
     * {@link ApiIncompatibilityConflictResolver}'s objection, it may therefore be outranked by a
     * stronger answer that already accounts for what it protects; raising this claim would require
     * teaching the scanner to read real structure.
     */
    @Override
    public AnalysisLevel maxAnalysisLevel() {
        return AnalysisLevel.TEXT_LOCAL;
    }

    @Override
    protected ConflictResolution doResolve(Conflict conflict) {
        // Never decides. A condition change is substitutive by nature — the merged condition is a
        // choice between intents — so every resolution routes to the manual fallback, which is
        // enriched below with the term-level description of what each side changed.
        return null;
    }

    @Override
    protected List<FixPath> describeOptions(Conflict conflict) {
        List<ConditionChange> changes = changedConditions(conflict.getBaseCode(),
            conflict.getBranch1Code(), conflict.getBranch2Code());
        String whatMoved = changes.isEmpty()
            ? "The two branches' conditions differ; the detector recognised no term-level shape"
            : describe(changes);

        return List.of(
            newFixPath(conflict)
                .description("Keep one branch's condition")
                .options("Apply branch 1's condition", "Apply branch 2's condition")
                .justification(whatMoved + " A condition decides when code runs, so taking one side "
                    + "is a semantic choice about which guard applies.")
                .impact("Discards the other branch's change to the condition: the terms it added or "
                    + "removed are lost from the merged code.")
                .build(),
            newFixPath(conflict)
                .description("Hand-merge the two conditions")
                .options("Merge the conditions by hand")
                .justification("The branches changed the same condition in different ways. A merged "
                    + "condition — for example the conjunction of both additions — is a judgement "
                    + "about intent, not a function of the two inputs, so the tool does not propose "
                    + "one.")
                .impact("Requires reviewer time; nothing is applied automatically.")
                .build(),
            manualFixPath(conflict)
        );
    }

    // ---------------------------------------------------------------- the shared shape question

    /**
     * The {@code if}-conditions both branches changed in different ways, each described at term
     * level — the one question detection and resolution ask.
     *
     * <p>Deliberately conservative, and every clause is a way the shape could be something other
     * than "the same condition, changed twice":
     *
     * <ul>
     *   <li><b>the same count of {@code if} conditions on all three sides.</b> A condition added
     *       or removed is a structural change to the body, not a condition change, and pairing by
     *       position would then describe the wrong conditions;</li>
     *   <li><b>each side's condition shares at least one term with the base's.</b> The pairing is
     *       by position, and position is a weak claim: a side sharing no term with the base is
     *       describing a <em>different</em> condition (the branches edited different {@code if}s),
     *       and that pair is skipped rather than described wrongly. Two different conditions that
     *       happen to share a term can still slip through; the honest fix is resolved symbols,
     *       which this module does not have, and the residual plus the MANUAL handling are what
     *       cover the gap;</li>
     *   <li><b>the two sides differ.</b> Both sides making the same change — including the
     *       {@code ()} wrap, which normalization erases — is agreement, not a conflict;</li>
     *   <li><b>neither side kept the base condition.</b> A one-sided change is an ordinary merge —
     *       the changed side simply applies — as every other detector treats a one-sided change.</li>
     * </ul>
     *
     * <p>Conditions may span lines; the scanner skips comments, string and character literals and
     * text blocks so an {@code if} spelled inside a literal is not mistaken for code. A ternary
     * inside a condition is split at its top-level {@code &&}/{@code ||} operators without
     * modelling the ternary itself — the description may read oddly for that rare shape, and the
     * MANUAL handling is what covers it.
     *
     * @return one entry per changed condition, in base order; empty when no shape was recognised
     */
    public static List<ConditionChange> changedConditions(String baseCode, String branch1Code,
                                                          String branch2Code) {
        List<String> baseConditions = conditionsIn(baseCode);
        List<String> conditions1 = conditionsIn(branch1Code);
        List<String> conditions2 = conditionsIn(branch2Code);

        if (baseConditions.isEmpty()
            || conditions1.size() != baseConditions.size()
            || conditions2.size() != baseConditions.size()) {
            return List.of();
        }

        List<ConditionChange> changes = new ArrayList<>();
        for (int index = 0; index < baseConditions.size(); index++) {
            String base = normalizeCondition(baseConditions.get(index));
            String first = normalizeCondition(conditions1.get(index));
            String second = normalizeCondition(conditions2.get(index));

            if (!sharesTerm(base, first) || !sharesTerm(base, second)) {
                continue;
            }
            // Same condition on both sides after normalization: agreement, or a formatting-only
            // difference — the note 6 `()` wrap — that normalization erases. No conflict.
            if (first.equals(second)) {
                continue;
            }
            // One side kept the base condition: an ordinary merge, the changed side applies.
            if (first.equals(base) || second.equals(base)) {
                continue;
            }

            List<String> baseTerms = termsIn(base);
            changes.add(new ConditionChange(base, first, second,
                termsAdded(baseTerms, first), termsRemoved(baseTerms, first),
                termsAdded(baseTerms, second), termsRemoved(baseTerms, second)));
        }
        return List.copyOf(changes);
    }

    /**
     * The precise description the conflict carries and the fix paths quote: which terms moved, on
     * which side, against which base condition.
     */
    public static String describe(List<ConditionChange> changes) {
        StringBuilder text = new StringBuilder(changes.size() == 1
            ? "if condition changed differently on both branches"
            : changes.size() + " if-conditions changed differently on both branches");
        for (int index = 0; index < changes.size(); index++) {
            ConditionChange change = changes.get(index);
            text.append(changes.size() == 1 ? ": " : "; condition " + (index + 1) + ": ")
                .append("base '").append(change.baseCondition()).append("'");
            appendSide(text, change, 1);
            appendSide(text, change, 2);
        }
        return text.toString();
    }

    private static void appendSide(StringBuilder text, ConditionChange change, int branch) {
        List<String> added = branch == 1 ? change.addedByBranch1() : change.addedByBranch2();
        List<String> removed = branch == 1 ? change.removedByBranch1() : change.removedByBranch2();
        text.append(" — branch ").append(branch);
        if (added.isEmpty() && removed.isEmpty()) {
            text.append(" restructured the condition (terms unchanged)");
            return;
        }
        if (!added.isEmpty()) {
            text.append(" added term(s) ").append(added);
        }
        if (!removed.isEmpty()) {
            if (!added.isEmpty()) {
                text.append(" and");
            }
            text.append(" removed term(s) ").append(removed);
        }
    }

    // ------------------------------------------------------------------- the condition scanner

    /**
     * The text of every {@code if} condition in the code, in order: from the {@code if} keyword,
     * over the whitespace to its {@code (}, to the matching {@code )}. Comments, string and
     * character literals and text blocks are skipped whole, so an {@code if} spelled inside a
     * literal is not code; a text block whose closing delimiter is spelled with more than three
     * quotes is skipped to the first three-quote run, which can only under-read — a missed
     * condition is the conservative direction, and the residual is what catches it.
     */
    static List<String> conditionsIn(String code) {
        List<String> conditions = new ArrayList<>();
        if (code == null) {
            return conditions;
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
                if ("if".equals(code.substring(index, end))) {
                    int open = skipWhitespace(code, end);
                    if (open < length && code.charAt(open) == '(') {
                        int close = matchingParen(code, open);
                        if (close > open) {
                            conditions.add(code.substring(open + 1, close));
                        }
                    }
                }
                index = end;
                continue;
            }
            index++;
        }
        return conditions;
    }

    /**
     * The condition compared as text: whitespace runs collapsed to one space, edges trimmed, and
     * <b>redundant outer parentheses stripped</b> — the note 6 {@code ()} normalization. A
     * parenthesis that groups rather than wraps (its match is not the condition's last character)
     * is kept, because it is part of the expression's shape.
     */
    static String normalizeCondition(String condition) {
        if (condition == null) {
            return "";
        }
        String text = condition.replaceAll("\\s+", " ").trim();
        while (text.startsWith("(")) {
            int match = matchingParen(text, 0);
            if (match != text.length() - 1) {
                break;
            }
            text = text.substring(1, text.length() - 1).trim();
        }
        return text;
    }

    /**
     * The condition split into its terms: the maximal stretches between top-level {@code &&} and
     * {@code ||} operators, in order. Parentheses deeper than level zero hold their operators, so
     * {@code (a || b) && c} splits into {@code (a || b)} and {@code c} — the term is the unit a
     * reviewer adds or removes a guard by.
     */
    static List<String> termsIn(String normalizedCondition) {
        List<String> terms = new ArrayList<>();
        if (normalizedCondition == null || normalizedCondition.isBlank()) {
            return terms;
        }
        int depth = 0;
        int start = 0;
        int index = 0;
        int length = normalizedCondition.length();
        while (index < length) {
            char c = normalizedCondition.charAt(index);
            if (c == '"') {
                index = skipStringLiteral(normalizedCondition, index);
                continue;
            }
            if (c == '\'') {
                index = skipCharLiteral(normalizedCondition, index);
                continue;
            }
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            } else if (depth == 0 && (c == '&' || c == '|')
                && index + 1 < length && normalizedCondition.charAt(index + 1) == c) {
                addTerm(terms, normalizedCondition.substring(start, index));
                index += 2;
                start = index;
                continue;
            }
            index++;
        }
        addTerm(terms, normalizedCondition.substring(start));
        return terms;
    }

    private static void addTerm(List<String> terms, String term) {
        String trimmed = term.trim();
        if (!trimmed.isEmpty()) {
            terms.add(trimmed);
        }
    }

    private static boolean sharesTerm(String baseCondition, String sideCondition) {
        Set<String> baseTerms = new LinkedHashSet<>(termsIn(baseCondition));
        for (String term : termsIn(sideCondition)) {
            if (baseTerms.contains(term)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> termsAdded(List<String> baseTerms, String sideCondition) {
        Set<String> base = new LinkedHashSet<>(baseTerms);
        List<String> added = new ArrayList<>();
        for (String term : termsIn(sideCondition)) {
            if (!base.contains(term) && !added.contains(term)) {
                added.add(term);
            }
        }
        return added;
    }

    private static List<String> termsRemoved(List<String> baseTerms, String sideCondition) {
        Set<String> side = new LinkedHashSet<>(termsIn(sideCondition));
        List<String> removed = new ArrayList<>();
        for (String term : baseTerms) {
            if (!side.contains(term) && !removed.contains(term)) {
                removed.add(term);
            }
        }
        return removed;
    }

    // --------------------------------------------------------------------- scanner primitives

    /** The index of the {@code )} matching the {@code (} at {@code open}, or -1 when unmatched. */
    private static int matchingParen(String code, int open) {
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
                // An unterminated string on this line ends at the line break; reading further
                // would swallow real code into a literal that javac would have rejected.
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