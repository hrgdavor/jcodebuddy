// {@link com.codebuddy.merge.StatementEditSiblingInsertConflictResolver} Composes an in-place statement edit with sibling statement insertions.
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

/**
 * Resolves the collision between two edits at <em>different positions of one statement</em>: one
 * branch rewrites a statement line in place — the same target call with the same argument text, a
 * different receiver path in front of it — while the other branch keeps that line and inserts
 * complete statements after it, before a shared tail line.
 *
 * <h2>The shape, in the words the block is cut in</h2>
 *
 * <p>Git cuts the region where the two sides stop agreeing, which here covers one statement and
 * whatever follows it up to the shared tail: the edit side rewrote the statement's receiver
 * expression, the insert side kept the statement and appended siblings. Read as lines, the block is
 * "one side replaced this region, the other replaced it with itself plus more" — a collision every
 * line-level tool reports, and none of the additive types covers, because each reads one posture
 * only: {@link ConflictType#STATEMENT_ADD} needs both sides to be pure additions (one side rewrote
 * here), {@link ConflictType#ARG_ADD_STATEMENT_INSERT} needs the edit to move a call's close into
 * new argument lines (the edited line here keeps its close), and
 * {@link ConflictType#METHOD_BODY_CHANGE}'s gate rules rewrites out by contract.
 *
 * <h2>The proof — structural, without a compiler</h2>
 *
 * <ul>
 *   <li><b>the shared tail is taken once.</b> The two sides end with at least one identical
 *       (comparison-policy) line — the block's closing brace or whatever follows the region — and
 *       the composition keeps it exactly once, from the side that kept the call's line;</li>
 *   <li><b>the edit side's head is exactly one line</b>, and the insert side's head is that same
 *       statement plus at least one inserted line. Both versions of the statement end in a
 *       semicolon, and their <b>target call is the same</b>: the last top-level call before the
 *       semicolon — name and full argument text, brackets balanced backwards from the close — is
 *       textually identical on both sides. The whole difference is the receiver expression in
 *       front of it, and the two receivers differ (one of them is not an edit at all);</li>
 *   <li><b>every line parses.</b> The statement side's kept line, the edit side's rewritten line
 *       and each inserted line are read wrapped as a method-body statement (OpenRewrite's parser,
 *       no classpath) and must be <b>exactly one complete statement</b> — a fragment is not a
 *       statement, and the module's parse-only gate ({@link #readStatement}) is the one
 *       {@link StatementAddConflictResolver} and {@link ArgAddStatementInsertConflictResolver}
 *       use, semicolon terminator included;</li>
 *   <li><b>the sides do not interact.</b> No name the insertions introduce is read by the edited
 *       line; the insertions and the edited line share no call name AND string literal
 *       ({@code DESIGN_NEVER_AUTO_RESOLVED.md} § 5.2's case — disjoint lines registering one key
 *       twice); and no inserted statement follows a top-level {@code return}/{@code throw} of the
 *       same side (the composition is one linear block, so such a statement would strand the
 *       rest).</li>
 * </ul>
 *
 * <p>What the reading does not prove is type-level interaction (an overload picked by argument
 * types, a receiver whose method behaves differently per argument) — the same honest limit every
 * parse-only shape in this module carries, and the reason the resolution records
 * {@link AnalysisLevel#STRUCTURE} rather than more.
 *
 * <h2>Why the tier defers to the gate, and who the answer is credited to</h2>
 *
 * <p>{@link ConflictType#STATEMENT_EDIT_SIBLING_INSERT} is {@link ConflictType.Handling#AUTO}, and
 * the bar above is the one an IDE merge tool accepts for this shape — but the <em>tier</em> a
 * resolution lands on defers to the module's verification gate ({@link ResolutionVerifier}), never
 * to the resolver's own confidence: the composition is a mid-statement fragment, and a fragment's
 * delimiter balance is only checkable in isolation when its sides were balanced to begin with —
 * the shared tail closes a block whose opening sits above the region, so the gate can only
 * <em>skip</em> it. A resolution the gate passes is applied; one the gate can only skip travels as
 * the same proven composition offered for confirmation ({@code REVIEW}, which the review page
 * carries as a one-click answer), because an answer nobody can verify is offered, not applied.
 * Either way the reviewer sees it and can refuse it. The resolution carries
 * {@link ConflictResolution#CREDIT_IDE_MERGE}: this is the shape an IDE merge solves when the line
 * merge cannot, and the record should say so rather than let the tool claim the credit.
 *
 * <h2>What it refuses</h2>
 *
 * <p>No shared tail line, an edit side with more than one head line, a kept line whose target call
 * differs from the rewritten line's (name or argument text), receivers that are equal or empty, a
 * line that is a fragment or more than one statement, insertions sharing a call-and-key pair with
 * the edited line, a name the insertions introduce that the edited line reads, or a statement
 * stranded after a top-level return. Declining routes to the manual fallback, so an unusual shape
 * is a human's decision rather than a guess.
 */
public final class StatementEditSiblingInsertConflictResolver extends AbstractConflictResolver {

    @Override
    public ConflictType supportedType() {
        return ConflictType.STATEMENT_EDIT_SIBLING_INSERT;
    }

    /**
     * {@link AnalysisLevel#STRUCTURE}: the claim is a parse-only reading of the statements and a
     * backwards bracket scan of the target call, neither of which needs resolved types — and
     * neither of which outranks a type-level one.
     */
    @Override
    public AnalysisLevel maxAnalysisLevel() {
        return AnalysisLevel.STRUCTURE;
    }

    /**
     * The shape of one block, or empty when it is not this shape. Both orientations are tried:
     * which side carries the edit is not known a priori.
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
            List<String> editSide = orientation == 0 ? second : first;
            Optional<Shape> shape = shapeOf(statementSide, editSide);
            if (shape.isPresent()) {
                return shape;
            }
        }
        return Optional.empty();
    }

    /**
     * One orientation of the shape: {@code statementSide} is the kept statement plus the inserted
     * statements plus the shared tail, {@code editSide} the rewritten statement plus the same tail.
     */
    private static Optional<Shape> shapeOf(List<String> statementSide, List<String> editSide) {
        if (statementSide.size() < 3 || editSide.size() < 2) {
            return Optional.empty();
        }
        // The shared tail: the longest run of identical (comparison-policy) lines at the ends.
        int maximum = Math.min(statementSide.size(), editSide.size());
        int shared = 0;
        while (shared < maximum
            && statementSide.get(statementSide.size() - 1 - shared).trim()
                .equals(editSide.get(editSide.size() - 1 - shared).trim())) {
            shared++;
        }
        if (shared < 1) {
            return Optional.empty();
        }
        List<String> tail = statementSide.subList(statementSide.size() - shared, statementSide.size());
        List<String> statementHead = statementSide.subList(0, statementSide.size() - shared);
        List<String> editHead = editSide.subList(0, editSide.size() - shared);
        if (editHead.size() != 1 || statementHead.size() < 2) {
            return Optional.empty();
        }
        String kept = statementHead.get(0).trim();
        String edited = editHead.get(0).trim();
        if (!kept.endsWith(";") || !edited.endsWith(";")) {
            return Optional.empty();
        }
        // The target call is the same on both sides — name and full argument text — and the whole
        // difference is the receiver expression in front of it, which must actually differ.
        Optional<CallTail> keptTail = callTail(kept);
        Optional<CallTail> editedTail = callTail(edited);
        if (keptTail.isEmpty() || editedTail.isEmpty()) {
            return Optional.empty();
        }
        if (!keptTail.get().call().equals(editedTail.get().call())) {
            return Optional.empty();
        }
        if (keptTail.get().receiver().isEmpty() || editedTail.get().receiver().isEmpty()) {
            return Optional.empty();
        }
        if (keptTail.get().receiver().equals(editedTail.get().receiver())) {
            return Optional.empty();
        }
        List<String> inserted = statementHead.subList(1, statementHead.size());

        // The parse gate: every line involved is exactly one complete statement.
        LineReading keptReading = readStatement(kept);
        LineReading editedReading = readStatement(edited);
        if (keptReading == null || editedReading == null) {
            return Optional.empty();
        }
        Set<String> introduced = new LinkedHashSet<>();
        Set<String> callNames = new LinkedHashSet<>();
        Set<String> literals = new LinkedHashSet<>();
        boolean stranded = false;
        for (String statement : inserted) {
            if (statement.isBlank()) {
                continue;
            }
            LineReading reading = readStatement(statement);
            if (reading == null) {
                return Optional.empty();
            }
            if (stranded) {
                // The composition is one linear block: a statement after a top-level return or
                // throw of the same side would never run.
                return Optional.empty();
            }
            introduced.addAll(reading.introduced());
            callNames.addAll(reading.callNames());
            literals.addAll(reading.literals());
            stranded = reading.topLevelTerminator();
        }

        // Independence: no introduced name is read by the edited line, and the insertions register
        // no call-and-key pair the edited line registers.
        for (String name : introduced) {
            if (editedReading.used().contains(name)) {
                return Optional.empty();
            }
        }
        Set<String> editedCalls = editedReading.callNames();
        Set<String> editedLiterals = editedReading.literals();
        if (!disjoint(callNames, editedCalls) && !disjoint(literals, editedLiterals)) {
            return Optional.empty();
        }

        List<String> composed = new ArrayList<>();
        composed.add(editHead.get(0));
        composed.addAll(inserted);
        composed.addAll(tail);
        return Optional.of(new Shape(String.join("\n", composed), editHead.get(0),
            List.copyOf(inserted), List.copyOf(tail)));
    }

    /**
     * The one line detection reports: what the two sides did, in counts, so the report names the
     * shape without carrying either side's code.
     */
    public static String describe(Shape shape) {
        return "One branch rewrote a call's receiver chain in place (same call and arguments) while "
            + "the other kept that call and inserted " + shape.insertedLines().size()
            + " statement(s) after it: the edit and the insertions touch the same statement at "
            + "different positions";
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

    /** The target call of one statement line: its receiver expression and its last top-level call. */
    private record CallTail(String receiver, String call) {
    }

    /** The composed region: the edited line, the inserted statements, then the shared tail. */
    public record Shape(String composed, String editedLine, List<String> insertedLines,
                        List<String> tailLines) {
    }

    /**
     * The last top-level call of one statement line, read backwards from its semicolon: the
     * closing bracket before the semicolon is matched backwards to its opening (depth counting, so
     * nested argument calls land inside), the identifier in front of the opening is the call's
     * name, and everything before the name is the receiver expression. Empty when the line does
     * not end in a balanced call before its semicolon — a conservative miss, never a wrong read:
     * the parse gate still reads the line as a whole statement.
     */
    private static Optional<CallTail> callTail(String line) {
        String trimmed = line.trim();
        if (!trimmed.endsWith(";")) {
            return Optional.empty();
        }
        int close = trimmed.length() - 2;
        if (close < 0 || trimmed.charAt(close) != ')') {
            return Optional.empty();
        }
        int depth = 0;
        int open = -1;
        for (int index = close; index >= 0; index--) {
            char c = trimmed.charAt(index);
            if (c == ')') {
                depth++;
            } else if (c == '(') {
                depth--;
                if (depth == 0) {
                    open = index;
                    break;
                }
            }
        }
        if (open < 0) {
            return Optional.empty();
        }
        int nameStart = open - 1;
        while (nameStart >= 0 && Character.isJavaIdentifierPart(trimmed.charAt(nameStart))) {
            nameStart--;
        }
        String name = trimmed.substring(nameStart + 1, open);
        if (name.isEmpty()) {
            return Optional.empty();
        }
        String receiver = trimmed.substring(0, nameStart + 1).trim();
        return Optional.of(new CallTail(receiver, name + trimmed.substring(open, close + 1)));
    }

    private static boolean disjoint(Set<String> left, Set<String> right) {
        for (String element : left) {
            if (right.contains(element)) {
                return false;
            }
        }
        return true;
    }

    /**
     * What one statement line read as: the names it introduces and uses, its calls, its string
     * literals, and whether it is a top-level {@code return} or {@code throw}. {@code null} when
     * the line is not exactly one complete statement — the same parse-only gate
     * {@link StatementAddConflictResolver} and {@link ArgAddStatementInsertConflictResolver} use,
     * for the same reason: a fragment composed with statements reattaches to the wrong declaration.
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
            + "    void __statementEditSiblingInsert__() {\n"
            + line + "\n    }\n}\n";
        String failure = JavaParse.parse(wrapped, unit ->
            new JavaIsoVisitor<ExecutionContext>() {
                @Override
                public J.MethodDeclaration visitMethodDeclaration(J.MethodDeclaration declaration,
                                                                  ExecutionContext context) {
                    if ("__statementEditSiblingInsert__".equals(declaration.getSimpleName())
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
        // is inherited from lines the region does not contain the opening of) is offered for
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
     * The composition itself, at the tier the gate concluded: the edited line, the inserted
     * statements, then the shared tail, verbatim from the sides that wrote them, with the
     * IDE-merge credit and the no-base warning.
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
            .explanation("One branch rewrote a call's receiver chain in place and the other inserted "
                + proved.insertedLines().size()
                + " complete statement(s) after the same call: the edited line is applied and the "
                + "statements keep their place after it, before the shared tail. Credited to the IDE "
                + "merge — the shape an IDE merge tool solves when the line merge cannot.")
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
                .description("Apply the edited call and keep the statements inserted after it")
                .options("Apply the composition")
                .recommended("Apply the composition")
                .optionCode("Apply the composition", shape.get().composed())
                .justification("The two edits touch the same statement at different positions, so "
                    + "both survive: the edited receiver chain in place, the inserted statements "
                    + "after it, the shared tail once.")
                .impact("None beyond the two branches' own work; the reviewer can still refuse the answer on the page.")
                .build());
        }
        paths.add(manualFixPath(conflict));
        return paths;
    }
}
