// {@link com.codebuddy.merge.StatementAddConflictResolver} Offers the union of two sibling statements both branches added.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import org.openrewrite.ExecutionContext;
import org.openrewrite.java.JavaIsoVisitor;
import org.openrewrite.java.tree.Expression;
import org.openrewrite.java.tree.J;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Resolves the case where both branches added a <em>different statement</em> at the same spot: two
 * sibling lines, each branch's own, inserted at one place.
 *
 * <h2>Why this is a conflict at all</h2>
 *
 * <p>Two branches appending a different line at the same point produce adjacent insertions, which is
 * a conflict to every line-based merge tool, including this one: no detector named the shape, so the
 * residual reported it as {@link ConflictType#STRUCTURAL_CHANGE} and handed it to a human. The ask
 * of 2026-12-28 ({@code DispatchModule.handlerTable}: {@code conf.add("alpha", ...)} against
 * {@code conf.add("beta", ...)}) said what such a block usually is — "99.9%
 * resolvable by choosing order, and most of the time order is not important" — and the residual
 * asked a person to rediscover that on every occurrence.
 *
 * <h2>What the proof is — structural, without a compiler</h2>
 *
 * <p>The two sides are first read as line arithmetic: the longest common <b>prefix</b> is shared
 * context (the adjacent-insertion case {@link SideUnion} was written for, and taken once), each
 * side's <em>remainder</em> past it is that side's addition, and the two remainders must be
 * non-empty and disjoint — a line both sides added is not "two different additions". When the base
 * is known, every base line must survive on BOTH sides (as a multiset), or one branch removed or
 * rewrote it and the block is a deletion conflict wearing an addition's clothes.
 *
 * <p>On top of that arithmetic, a <b>parse-only</b> reading — OpenRewrite's parser, no classpath,
 * no compiler — proves the two additions cannot interact through names:
 *
 * <ul>
 *   <li>every added line must parse, wrapped as a method-body statement, as <b>exactly one complete
 *       statement</b>. A fragment — an annotation, a signature, a brace, a keyword, a comment — is
 *       not a sibling statement, and unioning fragments reattaches them to the wrong declaration;
 *       the corpus case {@code override-vs-method-insert} measured exactly that, and
 *       the shape declines there so the member-aware composition can answer.</li>
 *   <li>the two sides' <b>names</b> must be independent: neither side introduces a name the other
 *       introduces, and neither side's statement <em>reads</em> a name the other <em>introduces</em>
 *       — which is what would make the order of the union observable. (Receiver order — the same
 *       call on the same receiver in both — is the shape's accepted assumption: the ask's own
 *       "most of the time order is not important".)</li>
 *   <li>the two sides must not register the same <b>key</b>: a shared call name AND a shared string
 *       literal across the two sides declines, because {@code conf.add("k", a)} against
 *       {@code conf.add("k", b)} is {@code DESIGN_NEVER_AUTO_RESOLVED.md} § 5.2's exact case —
 *       disjoint lines registering one key twice.</li>
 *   <li>the union must not emit <b>unreachable code</b>: the union is one linear block, so a
 *       top-level return branch 1 adds makes branch 2's remainder unreachable — declined. (The
 *       measured case: the generated Dagger blocks of 2026-12-28 were two <em>versions</em> of one
 *       return statement, not two sibling returns.)</li>
 *   <li>the two sides must not assign the <b>same target</b>: the same identifier chain on both
 *       sides is one assignment in two versions — the union would run it twice and the second's
 *       arguments would silently win — so declined.</li>
 * </ul>
 *
 * <h2>Why it may be applied, and when it may not</h2>
 *
 * <p>The one thing disjoint lines cannot prove is <b>resurrection</b>: when both branches removed
 * different lines, the union would re-add both. The base file settles that without a compiler —
 * git's index (the stage-1 entry mid-merge) and the merge style's own base section both answer
 * "did this line already exist". So the answer is tiered on the evidence the run carried:
 *
 * <ul>
 *   <li>an "added" line the base file already carried is a deletion's clothes, not an addition —
 *       the shape declines wherever the base evidence is available and one is found;</li>
 *   <li>with base evidence — the block's own base section, or the base file's lines — the union is
 *       an {@link ConflictType.Handling#AUTO} answer and is applied;</li>
 *   <li>with <b>no</b> base evidence at all, the tool cannot rule out resurrection, and the same
 *       proven union stays a {@link ConflictType.Handling#REVIEW} suggestion for a reviewer to
 *       confirm — the proof is of the lines, not of their history.</li>
 * </ul>
 *
 * <p>What the parse-only reading does NOT prove is type-level interaction: two statements can
 * touch one resolved type without sharing a simple name (an overload picked by argument types, a
 * receiver whose method behaves differently per argument). That would need a compiler, and this
 * shape is decided without one — the honest claim is structural independence, and the base
 * evidence covers the history the lines cannot show.
 *
 * <h2>Division with the other additive types</h2>
 *
 * <p>With a base, {@link ConflictType#METHOD_BODY_CHANGE} usually names this shape first — its gate
 * requires a non-empty base statement set — and its resolver composes disjoint body edits for REVIEW
 * too. This resolver's detection asks only when nothing else recognised the block, because two
 * additive answers for one region would compete; the base-unknown block, the one the ask came from,
 * is the gap this fills.
 *
 * <h2>What it refuses</h2>
 *
 * <p>It declines whenever the shape is not two disjoint, independent additions: an empty side, one
 * side adding nothing past the shared prefix, a line both sides added, a removed base line, a union
 * {@link SideUnion} refuses, a union that does not keep every line of both sides, a line that is
 * not one complete statement, names that cross between the sides, a shared call-and-key pair, a
 * top-level return on branch 1 (the union would strand branch 2's remainder), a shared assignment
 * target (one assignment in two versions), or — when base evidence exists — an "addition" the base
 * file already carried. Declining routes to the manual fallback, so an unusual shape is a human's
 * decision rather than a guess.
 */
public final class StatementAddConflictResolver extends AbstractConflictResolver {

    /**
     * What the gate proved about one block: what each side added past the lines the two share, and
     * the union the resolver offers.
     */
    public record StatementAdd(List<String> added1, List<String> added2, String union) {
    }

    /**
     * One side's additions as the parser read them: the names the side introduces, the names it
     * uses, and the call names and string literals its statements carry. Every set is built from
     * lines that each parsed as exactly one complete statement.
     */
    private record SideReading(Set<String> introduced, Set<String> used,
                               Set<String> callNames, Set<String> literals,
                               boolean topLevelReturn, Set<String> assignmentTargets) {
    }

    @Override
    public ConflictType supportedType() {
        return ConflictType.STATEMENT_ADD;
    }

    /**
     * {@link AnalysisLevel#STRUCTURE}: the claim is a parse-only reading of the Java structure the
     * additions carry — each line as exactly one statement, the names each side introduces and
     * uses, the calls and keys each side registers — read with OpenRewrite's parser and no
     * classpath. No type is resolved and none is claimed; the independence rests on names and
     * literals, which is exactly a structural fact, and the base evidence (git's index, the merge
     * style's base section) is equally compiler-free.
     */
    @Override
    public AnalysisLevel maxAnalysisLevel() {
        return AnalysisLevel.STRUCTURE;
    }

    /**
     * The sibling-add shape of two sides, or empty when the block is not that shape.
     *
     * <p>Re-derivable from the three texts alone, which is deliberate: the resolver re-checks the
     * shape instead of trusting the detection verdict, because refusing an unusual one is what keeps
     * this answer safe (the same rule {@link MemberAddConflictResolver} states for itself).
     */
    static Optional<StatementAdd> of(String baseCode, String branch1Code, String branch2Code) {
        List<String> lines1 = lines(branch1Code);
        List<String> lines2 = lines(branch2Code);
        if (lines1.isEmpty() || lines2.isEmpty()) {
            return Optional.empty();
        }

        // The lines the two sides share at the front are shared context, and SideUnion takes the
        // prefix once; what each side has past it is that side's addition.
        int shared = 0;
        while (shared < lines1.size() && shared < lines2.size()
            && lines1.get(shared).equals(lines2.get(shared))) {
            shared++;
        }
        List<String> added1 = List.copyOf(lines1.subList(shared, lines1.size()));
        List<String> added2 = List.copyOf(lines2.subList(shared, lines2.size()));
        if (added1.isEmpty() || added2.isEmpty()) {
            // One side added nothing past what they share: not two additions.
            return Optional.empty();
        }

        // Every added line must be one COMPLETE statement, proven by parsing rather than by
        // spelling, and the two sides' statements must not interact through names. A fragment — an
        // annotation, a signature, a brace, a keyword, a comment — is not a sibling statement, and
        // unioning fragments can reattach them to the wrong declaration; the corpus case
        // override-vs-method-insert measured exactly that. A name one side introduces
        // and the other reads would make the union's order observable. A shared call name AND a
        // shared string literal is one key registered twice (DESIGN_NEVER_AUTO_RESOLVED.md § 5.2's
        // conf.add("k", a) against conf.add("k", b)). All three decline the shape.
        Optional<SideReading> reading1 = readSide(added1);
        Optional<SideReading> reading2 = readSide(added2);
        if (reading1.isEmpty() || reading2.isEmpty()) {
            return Optional.empty();
        }
        SideReading first = reading1.get();
        SideReading second = reading2.get();
        if (intersects(first.introduced(), second.introduced())
            || intersects(second.used(), first.introduced())
            || intersects(first.used(), second.introduced())) {
            return Optional.empty();
        }
        if (intersects(first.callNames(), second.callNames())
            && intersects(first.literals(), second.literals())) {
            return Optional.empty();
        }
        // The union is one linear block: branch 2's remainder follows branch 1's. A return branch 1
        // added therefore makes every line after it — all of branch 2's remainder — unreachable,
        // which is a compile error, not a merge answer. Measured on the 2026-12-28 merge:
        // the generated MainAppComponent and Module_ContributeFactory blocks are two
        // VERSIONS of one return statement, not two sibling returns, and the union would strand
        // the second one.
        if (first.topLevelReturn()) {
            return Optional.empty();
        }
        // Two sides assigning the same target are one assignment in two versions — the same
        // statement modified on both branches — not two sibling writes; the union would run the
        // assignment twice and the second's arguments would silently win. The targets are compared
        // as identifier chains (a.b.c), which is what the parser can read without a compiler;
        // whether two DIFFERENT chains name the same storage (foo vs this.foo) is a type-level
        // question this shape deliberately does not answer.
        if (intersects(first.assignmentTargets(), second.assignmentTargets())) {
            return Optional.empty();
        }

        // A line BOTH sides added past the prefix is not "two different additions" — it is one
        // addition the two agree on, or two identical registrations, and the block is not the shape
        // this type names.
        Set<String> firsts = new LinkedHashSet<>(added1);
        for (String line : added2) {
            if (firsts.contains(line)) {
                return Optional.empty();
            }
        }

        List<String> baseLines = lines(baseCode);
        if (!baseLines.isEmpty()) {
            // The base is known: every base line must survive on BOTH sides, counted, or one branch
            // removed or rewrote it.
            Map<String, Integer> baseCounts = counts(baseLines);
            if (!keepsAll(baseCounts, counts(lines1)) || !keepsAll(baseCounts, counts(lines2))) {
                return Optional.empty();
            }
        }

        String union = SideUnion.of(branch1Code, branch2Code);
        if (union == null
            || !SideUnion.keeps(union, branch1Code) || !SideUnion.keeps(union, branch2Code)) {
            // The two sides are not "what they share, then one addition each", or the union would
            // not carry every line both sides wrote. A human decides rather than a guess.
            return Optional.empty();
        }
        return Optional.of(new StatementAdd(added1, added2, union));
    }

    /**
     * The conflict's description: what each side added, so a report and the suggestion's explanation
     * name the lines a person is confirming.
     */
    static String describe(StatementAdd shape) {
        return "both branches added a different statement at the same spot: "
            + shape.added1() + " against " + shape.added2();
    }

    @Override
    protected ConflictResolution doResolve(Conflict conflict) {
        Optional<StatementAdd> shape = of(conflict.getBaseCode(), conflict.getBranch1Code(),
            conflict.getBranch2Code());
        if (shape.isEmpty()) {
            return null;
        }
        StatementAdd sibling = shape.get();

        // Resurrection, decided by the base evidence rather than guessed: an "added" line the base
        // file already carried is a deletion wearing an addition's clothes (or one branch removed it
        // and the other re-added it), and the union would re-add what a branch chose to drop.
        java.util.List<String> baseFileLines = conflict.getBaseFileLines();
        if (baseFileLines != null && resurrected(baseFileLines, sibling)) {
            return null;
        }

        boolean baseRegionKnown = !conflict.getBaseCode().isBlank();
        String additions = " (" + sibling.added1() + " against " + sibling.added2() + ")";
        String proof = "Both branches added a different statement at the same spot" + additions
            + ", and the parse-only structural reading proves the two statements do not interact: "
            + "they introduce no shared name, neither statement reads a name the other introduces, "
            + "and they register no common call-and-key pair. ";
        if (baseRegionKnown || baseFileLines != null) {
            // The evidence says neither addition already existed, so the union ADDS rather than
            // resurrects — the one thing disjoint lines alone cannot prove. Applied, not suggested.
            String base = baseRegionKnown
                ? "the block's base section"
                : "the merge base's file";
            return autoResolution(conflict, ConflictResolution.ResolutionStrategy.KEEP_BOTH)
                .resolvedCode(sibling.union())
                .analysisLevel(AnalysisLevel.STRUCTURE)
                .explanation(proof + "The base evidence (" + base
                    + ") shows neither line existed before, so the union keeps both - branch 1's "
                    + "first - and is applied rather than suggested.")
                .alternativePaths(describeOptions(conflict))
                .build();
        }
        // No base evidence at all: the proof covers the lines, not their history, and resurrection
        // cannot be ruled out. The same proven union stays a suggestion.
        return reviewResolution(conflict, ConflictResolution.ResolutionStrategy.KEEP_BOTH)
            .resolvedCode(sibling.union())
            .analysisLevel(AnalysisLevel.STRUCTURE)
            .explanation(proof + "No base evidence was available for this block, so the tool cannot "
                + "rule out that one branch removed a line the other re-added; the pair and its "
                + "order are offered for a reviewer to confirm rather than applied on their own.")
            .alternativePaths(describeOptions(conflict))
            .build();
    }

    @Override
    protected List<FixPath> describeOptions(Conflict conflict) {
        Optional<StatementAdd> shape = of(conflict.getBaseCode(), conflict.getBranch1Code(),
            conflict.getBranch2Code());
        String additions = shape
            .map(sibling -> sibling.added1() + " and " + sibling.added2())
            .orElse("the two sides' additions");
        return List.of(
            newFixPath(conflict)
                .description("Keep both added statements")
                .options("Keep both", "Keep branch 1's addition", "Keep branch 2's addition")
                .recommended("Keep both")
                .justification("The additions are " + additions + ", which do not overlap and read "
                    + "as structurally independent: each statement stays exactly as the branch that "
                    + "added it wrote it.")
                .impact("Both statements remain, branch 1's first; the order is observable only "
                    + "where the two statements interact, and the structural reading found no "
                    + "interaction between them.")
                .build(),
            manualFixPath(conflict)
        );
    }

    /**
     * One side's added lines as the parser read them, or empty when any line is not one complete
     * statement — or when the side's addition carries no statement at all (blank lines alone).
     */
    private static Optional<SideReading> readSide(List<String> added) {
        Set<String> introduced = new LinkedHashSet<>();
        Set<String> used = new LinkedHashSet<>();
        Set<String> callNames = new LinkedHashSet<>();
        Set<String> literals = new LinkedHashSet<>();
        Set<String> assignmentTargets = new LinkedHashSet<>();
        boolean topLevelReturn = false;
        int statements = 0;
        for (String line : added) {
            if (line.isBlank()) {
                continue;
            }
            Optional<LineReading> reading = readStatement(line);
            if (reading.isEmpty()) {
                return Optional.empty();
            }
            statements++;
            introduced.addAll(reading.get().introduced());
            used.addAll(reading.get().used());
            callNames.addAll(reading.get().callNames());
            literals.addAll(reading.get().literals());
            assignmentTargets.addAll(reading.get().assignmentTargets());
            topLevelReturn |= reading.get().topLevelReturn();
        }
        if (statements == 0) {
            return Optional.empty();
        }
        return Optional.of(new SideReading(introduced, used, callNames, literals,
            topLevelReturn, assignmentTargets));
    }

    /**
     * What one added line read as: the names it introduces and uses, its calls, its string
     * literals, whether it is a top-level return, and the identifier chains its assignments target.
     */
    private record LineReading(Set<String> introduced, Set<String> used,
                               Set<String> callNames, Set<String> literals,
                               boolean topLevelReturn, Set<String> assignmentTargets) {
    }

    /**
     * Parse one line, wrapped as the body of a throwaway method, and read it: the line must parse
     * as exactly one statement, and the reading collects what it introduces (declared or assigned
     * simple names), what it uses (every identifier), the call names and the string literals it
     * carries. A line that does not parse — a fragment — or that is not exactly one statement — a
     * comment, an empty statement — reads as empty.
     *
     * <p>The wrapping is {@link ParamAddConflictResolver}'s precedent: the module's one parse-only
     * access ({@link JavaParse}), a throwaway class, no classpath.
     */
    private static Optional<LineReading> readStatement(String line) {
        Set<String> introduced = new LinkedHashSet<>();
        Set<String> used = new LinkedHashSet<>();
        Set<String> callNames = new LinkedHashSet<>();
        Set<String> literals = new LinkedHashSet<>();
        Set<String> assignmentTargets = new LinkedHashSet<>();
        boolean[] topLevelReturn = {false};
        int[] statements = {0};
        // An erroneous node is a parse failure in disguise: OpenRewrite recovers from syntax errors
        // and hands back a tree whose broken part is an Erroneous node, so a fragment "parses". One
        // erroneous node anywhere makes the line not a complete statement.
        int[] erroneous = {0};
        String wrapped = "package __frag;\nclass __Fragment {\n"
            + "    void __statementAdd__() {\n"
            + line + "\n    }\n}\n";
        String failure = JavaParse.parse(wrapped, unit ->
            new JavaIsoVisitor<ExecutionContext>() {
                @Override
                public J.MethodDeclaration visitMethodDeclaration(J.MethodDeclaration declaration,
                                                                  ExecutionContext context) {
                    if ("__statementAdd__".equals(declaration.getSimpleName())
                        && declaration.getBody() != null) {
                        for (org.openrewrite.java.tree.Statement statement
                            : declaration.getBody().getStatements()) {
                            if (statement instanceof J.Erroneous) {
                                erroneous[0]++;
                            } else {
                                statements[0]++;
                            }
                            if (statement instanceof J.Return) {
                                topLevelReturn[0] = true;
                            }
                        }
                    }
                    return super.visitMethodDeclaration(declaration, context);
                }

                @Override
                public J.VariableDeclarations visitVariableDeclarations(
                    J.VariableDeclarations variableDeclarations, ExecutionContext context) {
                    if (variableDeclarations.getVariables() != null) {
                        for (J.VariableDeclarations.NamedVariable variable
                            : variableDeclarations.getVariables()) {
                            introduced.add(variable.getSimpleName());
                        }
                    }
                    return super.visitVariableDeclarations(variableDeclarations, context);
                }

                @Override
                public J.Assignment visitAssignment(J.Assignment assignment,
                                                    ExecutionContext context) {
                    if (assignment.getVariable() instanceof J.Identifier target) {
                        introduced.add(target.getSimpleName());
                    }
                    String chain = targetChain(assignment.getVariable());
                    if (chain != null) {
                        assignmentTargets.add(chain);
                    }
                    return super.visitAssignment(assignment, context);
                }

                @Override
                public J.MethodInvocation visitMethodInvocation(J.MethodInvocation invocation,
                                                                ExecutionContext context) {
                    callNames.add(invocation.getSimpleName());
                    return super.visitMethodInvocation(invocation, context);
                }

                @Override
                public J.Identifier visitIdentifier(J.Identifier identifier,
                                                    ExecutionContext context) {
                    used.add(identifier.getSimpleName());
                    return super.visitIdentifier(identifier, context);
                }

                @Override
                public J.Literal visitLiteral(J.Literal literal, ExecutionContext context) {
                    if (literal.getValue() instanceof String text) {
                        literals.add(text);
                    }
                    return super.visitLiteral(literal, context);
                }
            }.visit(unit, JavaParse.context()));
        if (failure != null || erroneous[0] > 0 || statements[0] != 1) {
            return Optional.empty();
        }
        return Optional.of(new LineReading(introduced, used, callNames, literals,
            topLevelReturn[0], assignmentTargets));
    }

    /**
     * The assignment target as an identifier chain — {@code a.b.c} as {@code "a.b.c"} — or null
     * when the target is not a name chain (an array element, a method result): those are not
     * comparisons the parser can make without resolved types.
     */
    private static String targetChain(Expression target) {
        List<String> names = new ArrayList<>();
        Expression current = target;
        while (true) {
            if (current instanceof J.Identifier identifier) {
                names.add(0, identifier.getSimpleName());
                return String.join(".", names);
            }
            if (current instanceof J.FieldAccess field && field.getName() != null) {
                names.add(0, field.getName().getSimpleName());
                current = field.getTarget();
            } else {
                return null;
            }
        }
    }

    /**
     * True when an "added" line already existed in the base file: the union would resurrect what a
     * branch removed, which is the one failure disjoint lines cannot see.
     */
    private static boolean resurrected(java.util.List<String> baseFileLines, StatementAdd sibling) {
        Set<String> base = new HashSet<>();
        for (String line : baseFileLines) {
            base.add(line.trim());
        }
        return carriesResurrectedLine(base, sibling.added1())
            || carriesResurrectedLine(base, sibling.added2());
    }

    private static boolean carriesResurrectedLine(Set<String> base, List<String> added) {
        for (String line : added) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty() && base.contains(trimmed)) {
                return true;
            }
        }
        return false;
    }

    private static boolean intersects(Set<String> left, Set<String> right) {
        for (String value : left) {
            if (right.contains(value)) {
                return true;
            }
        }
        return false;
    }

    /** The side's lines, or empty when the side carries none (a blank side is no side). */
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
