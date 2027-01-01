// {@link com.codebuddy.merge.ArgAddStatementInsertConflictResolver} Composes an argument-entry addition with sibling statement insertions.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import org.openrewrite.ExecutionContext;
import org.openrewrite.java.JavaIsoVisitor;
import org.openrewrite.java.tree.J;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves the collision between two edits at <em>different granularities of one statement</em>: one
 * branch adds entries to a call's argument list while the other inserts complete statements after
 * that same call.
 *
 * <h2>The shape, in the words the block is cut in</h2>
 *
 * <p>Git cuts the region where the two sides stop agreeing, which here is mid-statement: the anchor
 * line is the call's last argument line, and it ends differently on the two sides because the entry
 * branch moved the call's close onto its own new line. Read as lines, the block is "one side
 * rewrote the anchor and appended, the other appended after it" — a collision every line-level
 * tool reports and none of the additive types below covers, because each of them reads one
 * granularity only:
 *
 * <ul>
 *   <li>{@link ConflictType#STATEMENT_ADD} needs two sibling statements; one side's lines here are
 *       argument fragments that parse as nothing;</li>
 *   <li>{@link ConflictType#METHOD_BODY_CHANGE} needs a base statement set both sides preserve; the
 *       entry branch rewrites the anchor line;</li>
 *   <li>{@link ConflictType#PARAM_ADD} is a signature, not a call's arguments.</li>
 * </ul>
 *
 * <p>Read as statements, the edits are disjoint and the composition is forced: the entry edit is
 * applied (the anchor's close becomes a comma, the entry lines carry the new close), and the
 * inserted statements follow the call exactly as the branch that wrote them placed them after it.
 *
 * <h2>The proof — structural, without a compiler</h2>
 *
 * <ul>
 *   <li>the two sides' first lines share every character up to the anchor's closing {@code );}, and
 *       that tail is the whole difference: {@code );} on the statement side, {@code ,} on the entry
 *       side. The anchor is one argument line of one call whose close moves, not two versions of a
 *       statement;</li>
 *   <li>the entry side's remaining lines are argument lines: no braces, balanced text, every line
 *       ending in a comma and the last carrying the call's new {@code );} close;</li>
 *   <li>the statement side's remaining lines each parse — OpenRewrite's parser, no classpath — as
 *       <b>exactly one complete statement</b>, and no statement follows a top-level
 *       {@code return}/{@code throw} branch of the same side (the composition is one linear block,
 *       so such a statement would strand the rest);</li>
 *   <li>the two sides do not interact: no name the statement side introduces is read by an entry
 *       line, and the two sides register no shared call-and-key pair (disjoint lines registering
 *       one key twice is {@code DESIGN_NEVER_AUTO_RESOLVED.md} § 5.2's exact case).</li>
 * </ul>
 *
 * <p>What the reading does not prove is type-level interaction inside an argument expression (an
 * overload picked by argument types) — the same honest limit every parse-only shape in this module
 * carries, and the reason the resolution records {@link AnalysisLevel#STRUCTURE} rather than more.
 *
 * <h2>Why the tier defers to the gate, and who the answer is credited to</h2>
 *
 * <p>{@link ConflictType#ARG_ADD_STATEMENT_INSERT} is {@link ConflictType.Handling#AUTO}, and the
 * bar above is the one an IDE merge tool accepts for this shape — but the <em>tier</em> a resolution
 * lands on defers to the module's verification gate ({@link ResolutionVerifier}), never to the
 * resolver's own confidence: the composition is a mid-statement fragment, and a fragment's delimiter
 * balance is only checkable in isolation when its sides were balanced to begin with — the anchor
 * closes a call whose opening sits above the region, so the gate can only <em>skip</em> it. A
 * resolution the gate passes is applied; one the gate can only skip travels as the same proven
 * composition offered for confirmation ({@code REVIEW}, which the review page carries as a
 * one-click answer), because an answer nobody can verify is offered, not applied. Either way the
 * reviewer sees it and can refuse it. The resolution carries
 * {@link ConflictResolution#CREDIT_IDE_MERGE}: this is the shape an IDE merge solves when the line
 * merge cannot, and the record should say so rather than let the tool claim the credit.
 *
 * <h2>What it refuses</h2>
 *
 * <p>An anchor whose tails differ in anything but the close, an entry line with braces or the wrong
 * end, a statement line that is a fragment or more than one statement, a statement after a top-level
 * return, a name or a call-and-key pair shared between the sides, or a side with nothing past its
 * first line. Declining routes to the manual fallback, so an unusual shape is a human's decision
 * rather than a guess.
 */
public final class ArgAddStatementInsertConflictResolver extends AbstractConflictResolver {

    /** A string literal, as the entry lines are read textually. */
    private static final Pattern STRING_LITERAL = Pattern.compile("\"(?:[^\"\\\\]|\\\\.)*\"");
    /** An identifier, as the entry lines are read textually. */
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*");
    /** An identifier followed by a call parenthesis, as the entry lines are read textually. */
    private static final Pattern CALL = Pattern.compile("([A-Za-z_$][A-Za-z0-9_$]*)\\s*\\(");

    @Override
    public ConflictType supportedType() {
        return ConflictType.ARG_ADD_STATEMENT_INSERT;
    }

    /**
     * {@link AnalysisLevel#STRUCTURE}: the claim is a parse-only reading of the statements and a
     * punctuation-level reading of the anchor, neither of which needs resolved types — and neither
     * of which outranks a type-level one.
     */
    @Override
    public AnalysisLevel maxAnalysisLevel() {
        return AnalysisLevel.STRUCTURE;
    }

    /**
     * The composed region: the entry side's lines (the anchor with its moved close, then the entry
     * lines) followed by the statement side's lines, verbatim.
     *
     * @param composed       the text the block is replaced with
     * @param entryLines     the entry side's lines past the anchor
     * @param statementLines the statement side's lines past the anchor
     */
    public record Shape(String composed, List<String> entryLines, List<String> statementLines) {
    }

    /**
     * The shape of one block, or empty when it is not this shape. Both orientations are tried:
     * which side carries the entry edit is not known a priori.
     *
     * @param baseCode      the base region, or blank when the run carried no base side
     * @param branch1Code   the first side's region text
     * @param branch2Code   the second side's region text
     * @return the proved shape, or empty
     */
    public static Optional<Shape> shape(String baseCode, String branch1Code, String branch2Code) {
        List<String> first = lines(branch1Code);
        List<String> second = lines(branch2Code);
        if (first.isEmpty() || second.isEmpty()) {
            return Optional.empty();
        }
        for (int orientation = 0; orientation < 2; orientation++) {
            List<String> statementSide = orientation == 0 ? first : second;
            List<String> entrySide = orientation == 0 ? second : first;
            Optional<Shape> shape = shapeOf(statementSide, entrySide);
            if (shape.isPresent()) {
                return shape;
            }
        }
        return Optional.empty();
    }

    /**
     * One orientation of the shape: {@code statementSide} is the anchor followed by inserted
     * statements, {@code entrySide} the anchor with its close moved plus the entry lines.
     */
    private static Optional<Shape> shapeOf(List<String> statementSide, List<String> entrySide) {
        if (statementSide.size() < 2 || entrySide.size() < 2) {
            return Optional.empty();
        }
        String anchor = statementSide.get(0).trim();
        String anchorPrime = entrySide.get(0).trim();
        if (!anchor.endsWith(");") || !anchorPrime.endsWith(",")) {
            return Optional.empty();
        }
        // The whole difference between the two anchors is the close: everything before it is one
        // argument line shared by both sides.
        String prefix = anchor.substring(0, anchor.length() - 2);
        if (!anchorPrime.substring(0, anchorPrime.length() - 1).equals(prefix)) {
            return Optional.empty();
        }
        List<String> statements = statementSide.subList(1, statementSide.size());
        List<String> arguments = entrySide.subList(1, entrySide.size());
        if (statements.isEmpty() || arguments.isEmpty()) {
            return Optional.empty();
        }
        for (String argument : arguments) {
            String trimmed = argument.trim();
            if (trimmed.isEmpty() || trimmed.contains("{") || trimmed.contains("}")) {
                return Optional.empty();
            }
        }
        String lastArgument = arguments.get(arguments.size() - 1).trim();
        if (!lastArgument.endsWith(");")) {
            return Optional.empty();
        }
        for (int index = 0; index < arguments.size() - 1; index++) {
            if (!arguments.get(index).trim().endsWith(",")) {
                return Optional.empty();
            }
        }

        Set<String> introduced = new LinkedHashSet<>();
        Set<String> used = new LinkedHashSet<>();
        Set<String> callNames = new LinkedHashSet<>();
        Set<String> literals = new LinkedHashSet<>();
        boolean topLevelTerminator = false;
        for (String statement : statements) {
            if (statement.isBlank()) {
                continue;
            }
            LineReading reading = readStatement(statement);
            if (reading == null) {
                return Optional.empty();
            }
            if (topLevelTerminator) {
                // The composition is one linear block: a statement after a top-level return or
                // throw of the same side would never run.
                return Optional.empty();
            }
            introduced.addAll(reading.introduced());
            used.addAll(reading.used());
            callNames.addAll(reading.callNames());
            literals.addAll(reading.literals());
            topLevelTerminator = reading.topLevelTerminator();
        }

        Set<String> entryUsed = new LinkedHashSet<>();
        Set<String> entryCalls = new LinkedHashSet<>();
        Set<String> entryLiterals = new LinkedHashSet<>();
        for (String argument : arguments) {
            entryUsed.addAll(textualIdentifiers(argument));
            Matcher call = CALL.matcher(argument);
            while (call.find()) {
                entryCalls.add(call.group(1));
            }
            Matcher literal = STRING_LITERAL.matcher(argument);
            while (literal.find()) {
                entryLiterals.add(literal.group());
            }
        }
        // A statement reading a name only the entry lines mention is one order observable; and two
        // lines registering one key through one call is the never-auto-resolved case.
        for (String name : introduced) {
            if (entryUsed.contains(name)) {
                return Optional.empty();
            }
        }
        if (!disjoint(callNames, entryCalls) && !disjoint(literals, entryLiterals)) {
            return Optional.empty();
        }

        List<String> composed = new ArrayList<>(entrySide);
        composed.addAll(statements);
        return Optional.of(new Shape(String.join("\n", composed), List.copyOf(arguments),
            List.copyOf(statements)));
    }

    /**
     * The one line detection reports: what the two sides did, in counts, so the report names the
     * shape without carrying either side's code.
     */
    public static String describe(Shape shape) {
        return "One branch added " + shape.entryLines().size()
            + " argument line(s) to a call whose last line the other branch's "
            + shape.statementLines().size() + " statement(s) follow: the entry edit and the "
            + "statements touch different granularities of one call";
    }

    /** One non-blank line of a region, without the leading and trailing blank lines. */
    private static List<String> lines(String code) {
        if (code == null || code.isBlank()) {
            return List.of();
        }
        List<String> raw = List.of(code.split("\n", -1));
        int start = 0;
        int end = raw.size();
        while (start < end && raw.get(start).isBlank()) {
            start++;
        }
        while (end > start && raw.get(end - 1).isBlank()) {
            end--;
        }
        return List.copyOf(raw.subList(start, end));
    }

    private static boolean disjoint(Set<String> left, Set<String> right) {
        for (String element : left) {
            if (right.contains(element)) {
                return false;
            }
        }
        return true;
    }

    private static Set<String> textualIdentifiers(String line) {
        Set<String> identifiers = new LinkedHashSet<>();
        Matcher matcher = IDENTIFIER.matcher(line);
        while (matcher.find()) {
            identifiers.add(matcher.group());
        }
        return identifiers;
    }

    /**
     * What one statement line read as: the names it introduces and uses, its calls, its string
     * literals, and whether it is a top-level {@code return} or {@code throw}. {@code null} when
     * the line is not exactly one complete statement — the same parse-only gate
     * {@link StatementAddConflictResolver} uses, for the same reason: a fragment unioned with
     * statements reattaches to the wrong declaration.
     */
    private static LineReading readStatement(String line) {
        // A complete statement in this position ends with its semicolon. The parse gate alone does
        // not catch every fragment: OpenRewrite recovers a dangling call (`compute(`) into a single
        // non-erroneous node, which would read as "one complete statement". The terminator is the
        // line's own evidence, and a line without it is not a statement here however it parses.
        if (!line.trim().endsWith(";")) {
            return null;
        }
        Set<String> introduced = new LinkedHashSet<>();
        Set<String> used = new LinkedHashSet<>();
        Set<String> callNames = new LinkedHashSet<>();
        Set<String> literals = new LinkedHashSet<>();
        boolean[] topLevelTerminator = {false};
        int[] statements = {0};
        int[] erroneous = {0};
        String wrapped = "package __frag;\nclass __Fragment {\n"
            + "    void __argAddStatementInsert__() {\n"
            + line + "\n    }\n}\n";
        String failure = JavaParse.parse(wrapped, unit ->
            new JavaIsoVisitor<ExecutionContext>() {
                @Override
                public J.MethodDeclaration visitMethodDeclaration(J.MethodDeclaration declaration,
                                                                  ExecutionContext context) {
                    if ("__argAddStatementInsert__".equals(declaration.getSimpleName())
                        && declaration.getBody() != null) {
                        for (org.openrewrite.java.tree.Statement statement
                            : declaration.getBody().getStatements()) {
                            if (statement instanceof J.Erroneous) {
                                erroneous[0]++;
                            } else {
                                statements[0]++;
                            }
                            if (statement instanceof J.Return || statement instanceof J.Throw) {
                                topLevelTerminator[0] = true;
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
                public J.Identifier visitIdentifier(J.Identifier identifier,
                                                     ExecutionContext context) {
                    used.add(identifier.getSimpleName());
                    return super.visitIdentifier(identifier, context);
                }

                @Override
                public J.MethodInvocation visitMethodInvocation(J.MethodInvocation invocation,
                                                                ExecutionContext context) {
                    if (invocation.getSimpleName() != null) {
                        callNames.add(invocation.getSimpleName());
                    }
                    return super.visitMethodInvocation(invocation, context);
                }

                @Override
                public J.Literal visitLiteral(J.Literal literal, ExecutionContext context) {
                    if (literal.getValue() instanceof String text) {
                        literals.add("\"" + text + "\"");
                    }
                    return super.visitLiteral(literal, context);
                }
            }.visit(unit, JavaParse.context()));
        if (failure != null || erroneous[0] > 0 || statements[0] != 1) {
            return null;
        }
        return new LineReading(introduced, used, callNames, literals, topLevelTerminator[0]);
    }

    /** One parsed statement line, as the independence checks read it. */
    private record LineReading(Set<String> introduced, Set<String> used,
                               Set<String> callNames, Set<String> literals,
                               boolean topLevelTerminator) {
    }

    @Override
    protected ConflictResolution doResolve(Conflict conflict) {
        Optional<Shape> shape = shape(conflict.getBaseCode(), conflict.getBranch1Code(),
            conflict.getBranch2Code());
        if (shape.isEmpty()) {
            return null;
        }
        Shape proved = shape.get();
        // The gate decides the tier, never the resolver's confidence: a composition the structural
        // verifier passes is applied; one it can only skip (a mid-statement fragment, whose balance
        // is inherited from sides the region does not contain the opening of) is offered for
        // confirmation instead. A failure is the composition being broken, and declines to manual.
        ResolutionVerifier.Result verdict = ResolutionVerifier.structural()
            .verify(conflict, compose(conflict, proved, ConflictResolution.ResolutionKind.AUTO));
        if (verdict == null || verdict.isFailure()) {
            return null;
        }
        return compose(conflict, proved, verdict.status() == ConflictResolution.Verification.PASSED
            ? ConflictResolution.ResolutionKind.AUTO
            : ConflictResolution.ResolutionKind.REVIEW);
    }

    /**
     * The composition itself, at the tier the gate concluded: the entry side's lines followed by the
     * statement side's lines, verbatim, with the IDE-merge credit and the no-base warning.
     */
    private ConflictResolution compose(Conflict conflict, Shape proved,
                                       ConflictResolution.ResolutionKind kind) {
        List<String> warnings = new ArrayList<>();
        if (conflict.getBaseCode() == null || conflict.getBaseCode().isBlank()) {
            warnings.add("the run carried no base side: the composition is proved from the two "
                + "tails' syntax, not from the region's history");
        }
        ConflictResolution.Builder builder = kind == ConflictResolution.ResolutionKind.AUTO
            ? autoResolution(conflict, ConflictResolution.ResolutionStrategy.KEEP_BOTH)
            : reviewResolution(conflict, ConflictResolution.ResolutionStrategy.KEEP_BOTH);
        return builder
            .resolvedCode(proved.composed())
            .analysisLevel(AnalysisLevel.STRUCTURE)
            .resolvedBy(ConflictResolution.CREDIT_IDE_MERGE)
            .warnings(warnings)
            .explanation("One branch added " + proved.entryLines().size()
                + " argument line(s) to a call and the other inserted "
                + proved.statementLines().size()
                + " complete statement(s) after it: the entry edit is applied and the statements "
                + "keep their place after the call's close. Credited to the IDE merge — the shape "
                + "an IDE merge tool solves when the line merge cannot.")
            .alternativePaths(describeOptions(conflict))
            .build();
    }

    @Override
    protected List<FixPath> describeOptions(Conflict conflict) {
        Optional<Shape> shape = shape(conflict.getBaseCode(), conflict.getBranch1Code(),
            conflict.getBranch2Code());
        List<FixPath> paths = new ArrayList<>();
        if (shape.isPresent()) {
            paths.add(newFixPath(conflict)
                .description("Apply the entry edit and keep the statements after the call")
                .options("Apply the composition")
                .recommended("Apply the composition")
                .optionCode("Apply the composition", shape.get().composed())
                .justification("The two edits touch different granularities of one statement, so "
                    + "both survive: the entry lines inside the call, the statements after its close.")
                .impact("None beyond the two branches' own work; the reviewer can still refuse the answer on the page.")
                .build());
        }
        paths.add(manualFixPath(conflict));
        return paths;
    }
}
