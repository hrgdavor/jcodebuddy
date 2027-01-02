// {@link com.codebuddy.merge.RefactoredConditionMerge} The other side's added condition term, folded into a condition our side refactored into named variables.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The one conflict a line-wise placement cannot place and structure can: our side refactored an
 * if-condition into named variables (the atoms moved out into {@code boolean} declarations, the
 * condition now reads as those names), and the other side - reading the same condition the way the
 * base carried it - added one boolean term to one of its disjuncts, wrapped over lines as a writer
 * wraps a long condition. Line-wise the two sides no longer share a single line, so the placement
 * window does not locate and the entry would come back unresolvable; read as structure the conflict
 * is small: the other side's added term belongs next to the atoms it qualifies, and our refactor
 * gave those atoms a name.
 *
 * <p>What this pass accepts, and nothing wider: the other side's change to the member is confined
 * to one if-site's condition lines; the other side's condition and the base's have the same
 * disjuncts, exactly one disjunct differs, and the difference is exactly one added conjunct; and
 * in our destination exactly one {@code boolean} declaration carries the base's conjuncts of that
 * disjunct (the variable the refactor named it after). The added term is then folded into that
 * declaration's expression, as {@code && !name} when the term negates a declaration our side made
 * (the refactor usually named the negated clause too), and as the term's own text when no
 * declaration matches it. The destination's if lines are not touched: the fold lands where our
 * side's refactor put the atoms.
 *
 * <p>Anything else - a term added to two disjuncts, a change outside the condition, a slot the
 * refactor left inline or split across several declarations, a removed term - returns
 * {@code null} and the entry keeps today's line-wise verdict. The pass never guesses: a null is
 * the honest answer that the conflict is wider than this shape.
 */
public final class RefactoredConditionMerge {

    private RefactoredConditionMerge() {
    }

    /** One {@code boolean} declaration the destination carries: its name, its expression's conjuncts, and the line its semicolon ends on. */
    private record Decl(String name, List<String> conjuncts, int endLine) {
    }

    /** One if-site: the condition's lines in one side's member, and the line the block's brace opens on. */
    private record IfSite(int startLine, int braceLine, String condition) {
    }

    /** A single-line {@code boolean} declaration, or the first line of one whose expression runs on. */
    private static final Pattern DECLARATION = Pattern.compile(
        "^\\s*(?:final\\s+)?boolean\\s+(\\w+)\\s*=\\s*(.*)$");

    /**
     * The folded destination, or {@code null} when the three sides are not this shape.
     *
     * @param destLines  our destination member: the refactored side, untouched by this pass but for the fold
     * @param baseLines  the member as the merge base carries it
     * @param theirsLines the member as the other side carries it: base plus the added term
     * @returns the destination lines with the other side's term folded in, or null
     */
    public static List<String> place(List<String> destLines, List<String> baseLines,
                                     List<String> theirsLines) {
        List<IfSite> baseSites = ifSites(baseLines);
        List<IfSite> theirsSites = ifSites(theirsLines);
        if (baseSites.isEmpty() || baseSites.size() != theirsSites.size()) {
            return null;
        }
        int changedSite = -1;
        int changedSlot = -1;
        String addedTerm = null;
        for (int i = 0; i < baseSites.size(); i++) {
            List<List<String>> baseSlots = slots(baseSites.get(i).condition());
            List<List<String>> theirsSlots = slots(theirsSites.get(i).condition());
            if (baseSlots.size() != theirsSlots.size()) {
                return null;
            }
            for (int k = 0; k < baseSlots.size(); k++) {
                if (baseSlots.get(k).equals(theirsSlots.get(k))) {
                    continue;
                }
                if (changedSite != -1) {
                    return null; // two sites or two disjuncts changed: wider than this shape
                }
                int at = removedIndex(baseSlots.get(k), theirsSlots.get(k));
                if (at < 0) {
                    return null; // not one added conjunct: a removed or restructured one
                }
                changedSite = i;
                changedSlot = k;
                addedTerm = theirsSlots.get(k).get(at);
            }
        }
        if (changedSite == -1) {
            return null;
        }
        IfSite site = baseSites.get(changedSite);
        if (!confinedTo(site, baseLines, theirsLines)) {
            return null; // the other side changed lines outside the condition too
        }
        Decl owner = null;
        List<String> slotConjuncts = slots(site.condition()).get(changedSlot);
        for (Decl decl : declarations(destLines)) {
            if (decl.conjuncts().equals(slotConjuncts)) {
                if (owner != null) {
                    return null; // two declarations carry the slot: no one fold home
                }
                owner = decl;
            }
        }
        if (owner == null) {
            return null; // the refactor left the slot inline or split it
        }
        String reference = referenceFor(addedTerm, declarations(destLines));
        List<String> folded = new ArrayList<>(destLines);
        String line = folded.get(owner.endLine());
        folded.set(owner.endLine(),
            line.replaceFirst(";\\s*$", Matcher.quoteReplacement(" && " + reference + ";")));
        return folded;
    }

    /**
     * How the added term reads next to the declaration: negated when the term is a negation of an
     * expression a declaration carries (the refactor named that clause too), the declaration's own
     * name when the term is exactly what a declaration carries, and the term's own text otherwise.
     */
    private static String referenceFor(String term, List<Decl> decls) {
        String inner = negatedInner(term);
        if (inner != null) {
            List<String> innerConjuncts = conjuncts(inner);
            for (Decl decl : decls) {
                if (decl.conjuncts().equals(innerConjuncts)) {
                    return "!" + decl.name();
                }
            }
        } else {
            for (Decl decl : decls) {
                if (decl.conjuncts().equals(List.of(term))) {
                    return decl.name();
                }
            }
        }
        return term;
    }

    /** The text inside a term's negation ({@code !(a && b)} reads as {@code a && b}), or null. */
    private static String negatedInner(String term) {
        String text = normalize(term);
        if (!text.startsWith("!(")) {
            return null;
        }
        int close = matchingParen(text, 1);
        return close == text.length() - 1 ? text.substring(2, close) : null;
    }

    /**
     * The index whose removal turns the other side's conjunct list into the base's, or -1 when the
     * difference is not exactly one added conjunct. The added term may sit anywhere in the
     * conjunction: {@code &&} is commutative, and the fold lands next to the atoms it qualifies.
     */
    private static int removedIndex(List<String> baseConjuncts, List<String> theirsConjuncts) {
        if (theirsConjuncts.size() != baseConjuncts.size() + 1) {
            return -1;
        }
        for (int at = 0; at < theirsConjuncts.size(); at++) {
            List<String> without = new ArrayList<>(theirsConjuncts);
            without.remove(at);
            if (without.equals(baseConjuncts)) {
                return at;
            }
        }
        return -1;
    }

    /** Whether the other side's change to the member sits wholly inside the site's condition lines. */
    private static boolean confinedTo(IfSite site, List<String> baseLines, List<String> theirsLines) {
        for (int i = 0; i < site.startLine(); i++) {
            if (!baseLines.get(i).equals(theirsLines.get(i))) {
                return false;
            }
        }
        int tail = baseLines.size() - site.braceLine() - 1;
        if (theirsLines.size() < site.braceLine() + 1 + tail) {
            return false;
        }
        for (int i = 0; i < tail; i++) {
            int baseIndex = baseLines.size() - tail + i;
            int theirsIndex = theirsLines.size() - tail + i;
            if (!baseLines.get(baseIndex).equals(theirsLines.get(theirsIndex))) {
                return false;
            }
        }
        return true;
    }

    /** The member's if-sites in order: each condition read between its parentheses, brace-verified. */
    private static List<IfSite> ifSites(List<String> lines) {
        List<IfSite> out = new ArrayList<>();
        String all = String.join("\n", lines);
        int[] lineStart = new int[lines.size() + 1];
        for (int i = 0; i < lines.size(); i++) {
            lineStart[i] = i == 0 ? 0 : lineStart[i - 1] + lines.get(i - 1).length() + 1;
        }
        lineStart[lines.size()] = all.length();
        int line = 0;
        boolean inBlockComment = false;
        for (int at = 0; at < all.length(); at++) {
            char c = all.charAt(at);
            if (inBlockComment) {
                if (c == '*' && at + 1 < all.length() && all.charAt(at + 1) == '/') {
                    inBlockComment = false;
                    at++;
                }
                continue;
            }
            if (c == '/' && at + 1 < all.length() && all.charAt(at + 1) == '/') {
                while (at < all.length() && all.charAt(at) != '\n') {
                    at++;
                }
                continue;
            }
            if (c == '/' && at + 1 < all.length() && all.charAt(at + 1) == '*') {
                inBlockComment = true;
                at++;
                continue;
            }
            if (c == '"' || c == '\'') {
                char quote = c;
                at++;
                while (at < all.length() && all.charAt(at) != quote) {
                    if (all.charAt(at) == '\\') {
                        at++;
                    }
                    at++;
                }
                continue;
            }
            if (c != 'i' || at + 1 >= all.length() || all.charAt(at + 1) != 'f'
                    || (at > 0 && isWord(all.charAt(at - 1)))) {
                continue;
            }
            int open = at + 2;
            while (open < all.length() && Character.isWhitespace(all.charAt(open))) {
                open++;
            }
            if (open >= all.length() || all.charAt(open) != '(') {
                continue;
            }
            int close = matchingParen(all, open);
            if (close < 0) {
                continue;
            }
            int brace = braceAfter(all, close + 1);
            if (brace < 0) {
                continue;
            }
            out.add(new IfSite(lineOf(lineStart, open), lineOf(lineStart, brace),
                all.substring(open + 1, close)));
            at = brace;
        }
        return out;
    }

    /** The position of the parenthesis matching the one at {@code open}, or -1 when none closes. */
    private static int matchingParen(String text, int open) {
        int depth = 0;
        boolean inBlockComment = false;
        for (int at = open; at < text.length(); at++) {
            char c = text.charAt(at);
            if (inBlockComment) {
                if (c == '*' && at + 1 < text.length() && text.charAt(at + 1) == '/') {
                    inBlockComment = false;
                    at++;
                }
                continue;
            }
            if (c == '/' && at + 1 < text.length() && text.charAt(at + 1) == '*') {
                inBlockComment = true;
                at++;
                continue;
            }
            if (c == '/' && at + 1 < text.length() && text.charAt(at + 1) == '/') {
                while (at < text.length() && text.charAt(at) != '\n') {
                    at++;
                }
                continue;
            }
            if (c == '"' || c == '\'') {
                char quote = c;
                at++;
                while (at < text.length() && text.charAt(at) != quote) {
                    if (text.charAt(at) == '\\') {
                        at++;
                    }
                    at++;
                }
                continue;
            }
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return at;
                }
            }
        }
        return -1;
    }

    /** The line the block's brace opens on after {@code from}, skipping whitespace and comments, or -1. */
    private static int braceAfter(String text, int from) {
        boolean inBlockComment = false;
        for (int at = from; at < text.length(); at++) {
            char c = text.charAt(at);
            if (inBlockComment) {
                if (c == '*' && at + 1 < text.length() && text.charAt(at + 1) == '/') {
                    inBlockComment = false;
                    at++;
                }
                continue;
            }
            if (c == '/' && at + 1 < text.length() && text.charAt(at + 1) == '*') {
                inBlockComment = true;
                at++;
                continue;
            }
            if (c == '/' && at + 1 < text.length() && text.charAt(at + 1) == '/') {
                while (at < text.length() && text.charAt(at) != '\n') {
                    at++;
                }
                continue;
            }
            if (Character.isWhitespace(c)) {
                continue;
            }
            return c == '{' ? at : -1;
        }
        return -1;
    }

    private static int lineOf(int[] lineStart, int offset) {
        int line = 0;
        while (line + 1 < lineStart.length - 1 && lineStart[line + 1] <= offset) {
            line++;
        }
        return line;
    }

    private static boolean isWord(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    /** The condition's disjuncts, each read as the conjuncts it joins with {@code &&}. */
    private static List<List<String>> slots(String condition) {
        List<List<String>> out = new ArrayList<>();
        for (String disjunct : splitTop(condition, "||")) {
            out.add(conjuncts(disjunct));
        }
        return out;
    }

    /** One disjunct's conjuncts: its wrapping parentheses unwrapped first, then split on top-level {@code &&}. */
    private static List<String> conjuncts(String disjunct) {
        List<String> out = new ArrayList<>();
        for (String conjunct : splitTop(unwrap(disjunct), "&&")) {
            out.add(normalize(unwrap(conjunct)));
        }
        return out;
    }

    /**
     * The pieces {@code op} separates at nesting depth zero, literals and comments skipped: an
     * operator inside parentheses joins one piece, not two.
     */
    private static List<String> splitTop(String text, String op) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        boolean inBlockComment = false;
        int start = 0;
        for (int at = 0; at < text.length(); at++) {
            char c = text.charAt(at);
            if (inBlockComment) {
                if (c == '*' && at + 1 < text.length() && text.charAt(at + 1) == '/') {
                    inBlockComment = false;
                    at++;
                }
                continue;
            }
            if (c == '/' && at + 1 < text.length() && text.charAt(at + 1) == '*') {
                inBlockComment = true;
                at++;
                continue;
            }
            if (c == '/' && at + 1 < text.length() && text.charAt(at + 1) == '/') {
                while (at < text.length() && text.charAt(at) != '\n') {
                    at++;
                }
                continue;
            }
            if (c == '"' || c == '\'') {
                char quote = c;
                at++;
                while (at < text.length() && text.charAt(at) != quote) {
                    if (text.charAt(at) == '\\') {
                        at++;
                    }
                    at++;
                }
                continue;
            }
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            } else if (depth == 0 && text.startsWith(op, at)) {
                out.add(text.substring(start, at));
                at += op.length() - 1;
                start = at + 1;
            }
        }
        out.add(text.substring(start));
        return out;
    }

    /** The text inside one layer of parentheses when the whole string is wrapped in them, repeated. */
    private static String unwrap(String text) {
        String current = normalize(text);
        while (current.startsWith("(") && matchingParen(current, 0) == current.length() - 1) {
            current = normalize(current.substring(1, current.length() - 1));
        }
        return current;
    }

    /** The destination's {@code boolean} declarations: name, expression conjuncts, semicolon line. */
    private static List<Decl> declarations(List<String> lines) {
        List<Decl> out = new ArrayList<>();
        for (int at = 0; at < lines.size(); at++) {
            Matcher start = DECLARATION.matcher(lines.get(at));
            if (!start.matches()) {
                continue;
            }
            String name = start.group(1);
            String expression = start.group(2);
            int endLine = at;
            while (!expression.trim().endsWith(";") && endLine + 1 < lines.size()) {
                endLine++;
                expression = expression + " " + lines.get(endLine).trim();
            }
            if (!expression.trim().endsWith(";")) {
                continue; // an expression that never ends: not a declaration this pass can fold
            }
            expression = expression.trim();
            expression = expression.substring(0, expression.length() - 1);
            out.add(new Decl(name, conjuncts(expression), endLine));
        }
        return out;
    }

    /** Whitespace collapsed to single spaces and trimmed: two readings of one expression, one text. */
    private static String normalize(String text) {
        return text.replaceAll("\\s+", " ").trim();
    }
}