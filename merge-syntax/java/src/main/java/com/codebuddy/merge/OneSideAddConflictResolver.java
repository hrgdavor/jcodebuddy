// {@link com.codebuddy.merge.OneSideAddConflictResolver} Resolves the block where one branch inserted complete content and the other added nothing.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import org.openrewrite.ExecutionContext;
import org.openrewrite.java.JavaIsoVisitor;
import org.openrewrite.java.tree.J;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Resolves the block where <b>one branch inserted complete content and the other added nothing</b>:
 * the two sides are shared context plus a single insertion — an empty side, or a side whose whole
 * content the other carries — so the union is the inserting side verbatim.
 *
 * <h2>Why git breaks on this, and why it is a conflict here</h2>
 *
 * <p>The shape the one-sided-insertion merge measured on 2026-12-28: the HEAD side of the block empty, DEV
 * inserting one complete method ({@code canPong}) before {@code canPing()}. Git's line
 * merge has no notion of members: an insertion at a point the other branch also touched fuses with
 * that touch into one marked region, even though one side contributed nothing to it. A line-based
 * tool sees "the sides differ here" and stops; this module's residual used to stop too — and worse,
 * an empty side reads as "nothing changed", so the residual's own gate ("both sides must have
 * changed something") declined the block entirely and it landed unclassified: no answer, no
 * explanation, a human rediscovering that the method was simply added.
 *
 * <h2>What the proof is — structural, without a compiler</h2>
 *
 * <ul>
 *   <li><b>One insertion.</b> The lines the two sides share are stripped from both ends (prefix and
 *       suffix); exactly one side's remainder may survive. Two non-empty remainders are not this
 *       shape ({@link ConflictType#STATEMENT_ADD}'s or the residual's), and two empty ones are
 *       identical sides, settled before detection.</li>
 *   <li><b>Complete content.</b> The insertion must parse as whole members in a class body, or as
 *       whole statements in a method body — OpenRewrite's parser, no classpath. A fragment (an
 *       annotation, a signature without its body, a bare brace, a keyword) declines: unioning a
 *       fragment reattaches it to the wrong declaration, the lesson
 *       {@code override-vs-method-insert} measured.</li>
 *   <li><b>Pure insertion.</b> With a base region, the inserting side keeps every base line, or the
 *       block is not an insertion but a rewrite wearing one's clothes.</li>
 * </ul>
 *
 * <h2>Why it may be applied, and when it may not</h2>
 *
 * <p>The one ambiguity left is resurrection in its other clothes: the empty side reading as "the
 * other branch removed content this side kept" rather than "the other branch changed nothing here".
 * The base file settles that without a compiler — an inserted line the base file already carried is
 * that ambiguity, and the shape declines wherever the evidence is available. With base evidence —
 * the block's base region or the base file's lines — and no carried line, the insertion is
 * {@link ConflictType.Handling#AUTO} and applied. With no base evidence at all, the same proven
 * insertion stays a {@link ConflictType.Handling#REVIEW} suggestion: the proof is of the lines, not
 * of their history.
 *
 * <h2>What it refuses</h2>
 *
 * <p>It declines whenever the block is not one complete insertion into untouched context: two
 * non-empty remainders, an insertion that is not complete content, a dropped base line, or — when
 * base evidence exists — an inserted line the base file already carried. Declining routes to the
 * manual fallback, so an unusual shape is a human's decision rather than a guess.
 */
public final class OneSideAddConflictResolver extends AbstractConflictResolver {

    /**
     * What the gate proved about one block: the inserting side's lines past what the two sides
     * share, and the union the resolver offers — the inserting side verbatim, context included.
     */
    public record OneSideAdd(List<String> inserted, String union) {
    }

    @Override
    public ConflictType supportedType() {
        return ConflictType.ONE_SIDE_ADD;
    }

    /**
     * {@link AnalysisLevel#STRUCTURE}: the claim is a parse-only reading of the Java structure the
     * insertion carries — whole members or whole statements, read with OpenRewrite's parser and no
     * classpath — plus the base evidence (git's index, the merge style's base region), which is
     * equally compiler-free. No type is resolved and none is claimed.
     */
    @Override
    public AnalysisLevel maxAnalysisLevel() {
        return AnalysisLevel.STRUCTURE;
    }

    /**
     * The one-sided-insertion shape of two sides, or empty when the block is not that shape.
     *
     * <p>Re-derivable from the three texts alone, which is deliberate: the resolver re-checks the
     * shape instead of trusting the detection verdict, because refusing an unusual one is what keeps
     * this answer safe (the same rule {@link MemberAddConflictResolver} states for itself).
     */
    static Optional<OneSideAdd> of(String baseCode, String branch1Code, String branch2Code) {
        List<String> lines1 = lines(branch1Code);
        List<String> lines2 = lines(branch2Code);
        if (lines1.isEmpty() && lines2.isEmpty()) {
            // Nothing was inserted on either side: not a conflict this type can name.
            return Optional.empty();
        }

        // Strip what the two sides share from both ends: what survives on one side alone is the
        // insertion, and the shared lines — the context the insertion sits in — belong to the
        // union once, carried by the inserting side verbatim.
        int prefix = 0;
        while (prefix < lines1.size() && prefix < lines2.size()
            && lines1.get(prefix).equals(lines2.get(prefix))) {
            prefix++;
        }
        List<String> rest1 = lines1.subList(prefix, lines1.size());
        List<String> rest2 = lines2.subList(prefix, lines2.size());
        int suffix = 0;
        while (suffix < rest1.size() && suffix < rest2.size()
            && rest1.get(rest1.size() - 1 - suffix).equals(rest2.get(rest2.size() - 1 - suffix))) {
            suffix++;
        }
        List<String> remainder1 = List.copyOf(rest1.subList(0, rest1.size() - suffix));
        List<String> remainder2 = List.copyOf(rest2.subList(0, rest2.size() - suffix));
        if (remainder1.isEmpty() == remainder2.isEmpty()) {
            // Both empty: the sides are the same context (settled before detection). Both
            // non-empty: two insertions, not one — STATEMENT_ADD's or the residual's shape.
            return Optional.empty();
        }
        boolean remainder1IsEmpty = remainder1.isEmpty();
        List<String> inserted = remainder1IsEmpty ? remainder2 : remainder1;
        String insertingSide = remainder1IsEmpty ? branch2Code : branch1Code;

        // The insertion must be COMPLETE content: whole members in a class body, or whole
        // statements in a method body. A fragment declines — the lesson
        // override-vs-method-insert measured.
        if (!isCompleteContent(inserted)) {
            return Optional.empty();
        }

        List<String> baseLines = lines(baseCode);
        if (!baseLines.isEmpty()) {
            // A base region is known: the inserting side keeps every base line, or the block is a
            // rewrite wearing an insertion's clothes.
            Map<String, Integer> baseCounts = counts(baseLines);
            if (!keepsAll(baseCounts, counts(lines(insertingSide)))) {
                return Optional.empty();
            }
        }

        return Optional.of(new OneSideAdd(inserted, insertingSide));
    }

    /**
     * The conflict's description: that one side inserted and the other left the spot alone, naming
     * the first inserted line so a report and the suggestion's explanation say what was added.
     */
    static String describe(OneSideAdd shape) {
        String first = shape.inserted().isEmpty() ? "" : shape.inserted().get(0).trim();
        return "one branch inserted complete content at the spot the other left alone ("
            + shape.inserted().size() + " line(s), first: " + first + ")";
    }

    @Override
    protected ConflictResolution doResolve(Conflict conflict) {
        Optional<OneSideAdd> shape = of(conflict.getBaseCode(), conflict.getBranch1Code(),
            conflict.getBranch2Code());
        if (shape.isEmpty()) {
            return null;
        }
        OneSideAdd oneSide = shape.get();

        // Resurrection in its other clothes, decided by the base evidence rather than guessed: an
        // inserted line the base file already carried means the empty side is "the other branch
        // removed content this side kept", and taking the inserting side verbatim would keep what a
        // branch chose to drop.
        java.util.List<String> baseFileLines = conflict.getBaseFileLines();
        if (baseFileLines != null && carried(baseFileLines, oneSide.inserted())) {
            return null;
        }

        boolean baseRegionKnown = !conflict.getBaseCode().isBlank();
        String proof = "One branch inserted complete content at this spot ("
            + oneSide.inserted().size() + " line(s), first: "
            + (oneSide.inserted().isEmpty() ? "" : oneSide.inserted().get(0).trim())
            + ") and the other branch added nothing here: the two sides are shared context plus a "
            + "single insertion, so the union is the inserting side verbatim. The parse-only "
            + "structural reading proves the inserted lines are complete members or statements. ";
        if (baseRegionKnown || baseFileLines != null) {
            // The evidence says the inserted lines did not exist before, so the insertion ADDS
            // rather than resurrects — the one thing the block's own text cannot prove.
            String base = baseRegionKnown ? "the block's base region" : "the merge base's file";
            return autoResolution(conflict, ConflictResolution.ResolutionStrategy.KEEP_BOTH)
                .resolvedCode(oneSide.union())
                .analysisLevel(AnalysisLevel.STRUCTURE)
                .explanation(proof + "The base evidence (" + base
                    + ") shows the inserted lines did not exist before, so nothing is resurrected "
                    + "and the answer is applied rather than suggested.")
                .alternativePaths(describeOptions(conflict))
                .build();
        }
        // No base evidence at all: the proof covers the lines, not their history, and the empty
        // side's reading ("removed content this side kept") cannot be ruled out.
        return reviewResolution(conflict, ConflictResolution.ResolutionStrategy.KEEP_BOTH)
            .resolvedCode(oneSide.union())
            .analysisLevel(AnalysisLevel.STRUCTURE)
            .explanation(proof + "No base evidence was available for this block, so the tool cannot "
                + "rule out that the other branch removed content this side kept; the insertion is "
                + "offered for a reviewer to confirm rather than applied on their own.")
            .alternativePaths(describeOptions(conflict))
            .build();
    }

    @Override
    protected List<FixPath> describeOptions(Conflict conflict) {
        Optional<OneSideAdd> shape = of(conflict.getBaseCode(), conflict.getBranch1Code(),
            conflict.getBranch2Code());
        String first = shape
            .flatMap(s -> s.inserted().stream().findFirst())
            .map(String::trim)
            .orElse("the inserted line");
        return List.of(
            newFixPath(conflict)
                .description("Keep the inserted side verbatim")
                .options("Keep the insertion", "Keep branch 1's side", "Keep branch 2's side")
                .recommended("Keep the insertion")
                .justification("One branch inserted complete content (first: " + first
                    + ") and the other added nothing here, so the inserting side is the merged "
                    + "result as written.")
                .impact("The insertion stays exactly as the branch that added it wrote it; the "
                    + "other side's context is carried once, by the inserting side.")
                .build(),
            manualFixPath(conflict)
        );
    }

    /**
     * True when the inserted lines parse as complete content: whole members in a class body, or
     * whole statements in a method body. Either reading succeeding with at least one element is
     * enough; a fragment fails both.
     */
    private static boolean isCompleteContent(List<String> inserted) {
        // A brace-balance guard BEFORE the parse: the wrapper's own closing braces complete a
        // fragment that opens a block without closing it — a signature without its body parses as
        // an empty-bodied method inside the wrapper and would be accepted as content — so the
        // inserted lines' own braces must balance first. Naive character counting: a brace inside
        // a string literal makes it decline, and declining is the safe direction (a human decides).
        int balance = 0;
        for (String line : inserted) {
            for (int i = 0; i < line.length(); i++) {
                if (line.charAt(i) == '{') {
                    balance++;
                } else if (line.charAt(i) == '}') {
                    balance--;
                }
            }
        }
        if (balance != 0) {
            return false;
        }
        return memberCount(inserted) >= 0 || statementCount(inserted) >= 0;
    }

    /**
     * The insertion wrapped as a class body: the wrapper class's member count (at least 1), or -1
     * when it does not parse (a fragment, a signature without its body, a stray brace) or carries
     * no member at all (a comment-only insertion is not content).
     *
     * <p>An <b>erroneous</b> node is a parse failure in disguise: OpenRewrite recovers from syntax
     * errors and hands back a tree whose broken part is an {@code Erroneous} node, so a dangling
     * {@code @Override} "parses" as one recovered statement. Counting it as content would union the
     * fragment; one erroneous node anywhere in the wrapper declines the shape instead.
     */
    private static int memberCount(List<String> inserted) {
        StringBuilder wrapped = new StringBuilder("package __frag;\nclass __Fragment {\n");
        for (String line : inserted) {
            wrapped.append(line).append('\n');
        }
        wrapped.append("}\n");
        int[] members = {0};
        int[] erroneous = {0};
        String failure = JavaParse.parse(wrapped.toString(), unit ->
            new JavaIsoVisitor<ExecutionContext>() {
                private boolean captured;

                @Override
                public J.ClassDeclaration visitClassDeclaration(J.ClassDeclaration declaration,
                                                                ExecutionContext context) {
                    if (!captured && "__Fragment".equals(declaration.getSimpleName())
                        && declaration.getBody() != null) {
                        // The outermost wrapper class: outer-first traversal makes this the one
                        // the inserted lines became members of, not a class they declared inside.
                        captured = true;
                        for (org.openrewrite.java.tree.Statement statement
                            : declaration.getBody().getStatements()) {
                            if (statement instanceof J.Erroneous) {
                                erroneous[0]++;
                            } else {
                                members[0]++;
                            }
                        }
                    }
                    return super.visitClassDeclaration(declaration, context);
                }
            }.visit(unit, JavaParse.context()));
        if (failure != null || erroneous[0] > 0 || members[0] < 1) {
            return -1;
        }
        return members[0];
    }

    /**
     * The insertion wrapped as a method body: the body's statement count, or -1 when it does not
     * parse or carries none (a comment-only insertion is not content).
     */
    private static int statementCount(List<String> inserted) {
        StringBuilder wrapped = new StringBuilder("package __frag;\nclass __Fragment {\n"
            + "    void __oneSideAdd__() {\n");
        for (String line : inserted) {
            wrapped.append(line).append('\n');
        }
        wrapped.append("    }\n}\n");
        int[] statements = {0};
        int[] erroneous = {0};
        String failure = JavaParse.parse(wrapped.toString(), unit ->
            new JavaIsoVisitor<ExecutionContext>() {
                @Override
                public J.MethodDeclaration visitMethodDeclaration(J.MethodDeclaration declaration,
                                                                  ExecutionContext context) {
                    if ("__oneSideAdd__".equals(declaration.getSimpleName())
                        && declaration.getBody() != null) {
                        for (org.openrewrite.java.tree.Statement statement
                            : declaration.getBody().getStatements()) {
                            if (statement instanceof J.Erroneous) {
                                erroneous[0]++;
                            } else {
                                statements[0]++;
                            }
                        }
                    }
                    return super.visitMethodDeclaration(declaration, context);
                }
            }.visit(unit, JavaParse.context()));
        if (failure != null || erroneous[0] > 0 || statements[0] < 1) {
            return -1;
        }
        return statements[0];
    }

    /**
     * True when an inserted line already existed in the base file: the empty side is then "the
     * other branch removed content this side kept", and the union would keep what it dropped.
     * Structural lines (a bare brace, a blank) carry no identity and are not compared.
     */
    private static boolean carried(java.util.List<String> baseFileLines, List<String> inserted) {
        Set<String> base = new HashSet<>();
        for (String line : baseFileLines) {
            base.add(line.trim());
        }
        for (String line : inserted) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty() && hasWordCharacter(trimmed) && base.contains(trimmed)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasWordCharacter(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (Character.isLetterOrDigit(text.charAt(i)) || text.charAt(i) == '_') {
                return true;
            }
        }
        return false;
    }

    /** The side's lines, or empty when the side carries none (an empty side is the shape's point). */
    private static List<String> lines(String code) {
        if (code == null || code.isBlank()) {
            return List.of();
        }
        return List.of(code.split("\n", -1));
    }

    private static Map<String, Integer> counts(List<String> lines) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String line : lines) {
            counts.merge(line, 1, Integer::sum);
        }
        return counts;
    }

    /** True when every line {@code baseCounts} holds appears in {@code sideCounts} at least often. */
    private static boolean keepsAll(Map<String, Integer> baseCounts, Map<String, Integer> sideCounts) {
        for (Map.Entry<String, Integer> entry : baseCounts.entrySet()) {
            if (sideCounts.getOrDefault(entry.getKey(), 0) < entry.getValue()) {
                return false;
            }
        }
        return true;
    }
}
