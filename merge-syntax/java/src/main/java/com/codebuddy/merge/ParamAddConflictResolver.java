// {@link com.codebuddy.merge.ParamAddConflictResolver} Keeps the distinct parameters both branches added to one signature.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import org.openrewrite.ExecutionContext;
import org.openrewrite.InMemoryExecutionContext;
import org.openrewrite.SourceFile;
import org.openrewrite.java.JavaIsoVisitor;
import org.openrewrite.java.tree.J;
import org.openrewrite.java.tree.Statement;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Resolves the case where both branches added a <em>distinct parameter</em> to the same method
 * signature (the ask of 2026-12-28, the {@code DispatchModule.contribute} merge: ours added
 * {@code PolicyA policyA} before a shared parameter, theirs added
 * {@code PolicyC policyC} after it, and the union of the two is the
 * answer).
 *
 * <h2>Why the shape question is stricter than {@link MemberAddConflictResolver}'s</h2>
 *
 * <p>Two member additions do not interact: each call site binds to the member it names. Parameter
 * additions <em>do</em> interact — parameter order is part of the signature, and every call site
 * passes arguments positionally. So this resolver requires more than "both sides added something":
 *
 * <ul>
 *   <li>each side must be the base parameter list plus its own insertion — a pure insertion, with
 *       nothing removed or rewritten;</li>
 *   <li>the inserted parameter names must not collide with each other or with the base's, since a
 *       repeated name does not compile;</li>
 *   <li>the region must be a parameter list at all: the fragment is wrapped in a synthetic method
 *       and parsed with OpenRewrite (the module's one Java representation, DEC-030), and a fragment
 *       that is not one parameter per line is declined rather than guessed at.</li>
 * </ul>
 *
 * <h2>The base may be inferred, and that is the common case</h2>
 *
 * <p>A default-style merge carries no base section — the very merge this shape was asked for is one.
 * The lines both sides kept <em>are</em> the base's parameter list, and each side's remainder is its
 * insertion: the inference is sound for exactly the pure-insertion shape required above. What it
 * cannot tell — "theirs added it" from "ours deleted it" — is why the answer is a
 * {@link ConflictResolution.ResolutionKind#REVIEW} resolution that {@link MergeConflictResolver}
 * offers as a suggestion with each side's addition shown, never applied on its own, and why the
 * resolution carries a {@link ConflictResolution.Builder#warning warning} when the base was
 * inferred.
 *
 * <h2>Ordering</h2>
 *
 * <p>The union keeps each side's insertion at the position its own text carries. When both sides
 * insert at the same position the order is ours-then-theirs, deterministically;
 * {@link ParamAddCallSites} merges call-site arguments under the same rule, so the signature and
 * its call sites stay aligned.
 */
public final class ParamAddConflictResolver extends AbstractConflictResolver {

    /**
     * One parameter entry of a fragment: its name, its declared type text (whitespace-collapsed),
     * and the source line it came from (closer and trailing comma already stripped) — the line the
     * union renders back.
     */
    record Entry(String name, String typeText, String line) {

        /** The comparison key: the name plus the collapsed type text, which is what two sides' entries are matched by. */
        String key() {
            return name + ":" + typeText;
        }
    }

    /**
     * The recognised shape: what each side added to the parameter list, the union the resolver
     * renders, and whether the base was inferred from the lines both sides kept.
     *
     * @param baseInferred true when the block carried no base section and the base parameter list
     *                     was the longest common subsequence of the two sides
     * @param baseParams   the base entries' declared text — the base's own when it was known, the
     *                     inferred common entries otherwise
     * @param oursAdded    branch 1's inserted entries' declared text, in source order
     * @param theirsAdded  branch 2's inserted entries' declared text, in source order
     * @param unionCode    the rendered union fragment: the base entries with each side's insertion
     *                     at its own position, commas and closer rebuilt
     * @param markerNames  the names of the union's entries in union order — additions and base
     *                     alike; a fact about the shape, for the description and the record. The
     *                     call-site scan matches the enclosing method per side instead, because
     *                     the source it parses carries one side's names, not the union's
     */
    public record ParamAdd(boolean baseInferred, List<String> baseParams,
                           List<String> oursAdded, List<String> theirsAdded,
                           String unionCode, List<String> markerNames) {

        public ParamAdd {
            baseParams = List.copyOf(baseParams);
            oursAdded = List.copyOf(oursAdded);
            theirsAdded = List.copyOf(theirsAdded);
            markerNames = List.copyOf(markerNames);
        }
    }

    /**
     * The shared shape question: whether {@code baseCode}/{@code branch1Code}/{@code branch2Code}
     * are one parameter list with a distinct insertion on each side, and if so what the union is.
     * Detection and resolution ask it through this one method, so they cannot disagree about what
     * was recognised — the same sharing
     * {@link ConditionChangeConflictResolver#changedConditions} and
     * {@link TryCatchWrapConflictResolver#tryCatchWrap} give their shapes.
     *
     * @param baseKnown whether the base side is known at all: {@code true} with a blank base means
     *                  the base had no parameters here (a diff3 hunk's empty section), while
     *                  {@code false} means the block carries no base and the common lines stand in
     *                  for it
     * @return the shape, or empty when the region is not this case — not a parameter list, not a
     *         pure insertion on both sides, or the names collide
     */
    public static Optional<ParamAdd> paramAdd(String baseCode, String branch1Code,
                                              String branch2Code, boolean baseKnown) {
        if (branch1Code == null || branch2Code == null) {
            return Optional.empty();
        }
        Optional<List<Entry>> oursOpt = parseEntries(branch1Code);
        Optional<List<Entry>> theirsOpt = parseEntries(branch2Code);
        if (oursOpt.isEmpty() || theirsOpt.isEmpty()) {
            return Optional.empty();
        }
        List<Entry> ours = oursOpt.get();
        List<Entry> theirs = theirsOpt.get();
        if (ours.isEmpty() || theirs.isEmpty()) {
            // A side with nothing in the region added nothing: this is not two additions.
            return Optional.empty();
        }

        List<Entry> base;
        boolean baseInferred;
        if (baseKnown && baseCode != null && !baseCode.isBlank()) {
            Optional<List<Entry>> baseOpt = parseEntries(baseCode);
            if (baseOpt.isEmpty()) {
                return Optional.empty();
            }
            base = baseOpt.get();
            baseInferred = false;
            // A pure insertion keeps every base entry in order: the base must be a subsequence of
            // each side, which is what the longest-common-subsequence sizes say.
            if (longestCommonSubsequence(base, ours).size() != base.size()
                || longestCommonSubsequence(base, theirs).size() != base.size()) {
                return Optional.empty();
            }
        } else {
            // No base section (the default-style merge's common case): the lines both sides kept
            // are the base, and each side's remainder is its insertion.
            base = longestCommonSubsequence(ours, theirs);
            baseInferred = true;
        }

        SideAdditions added1 = additionsOf(base, ours);
        SideAdditions added2 = additionsOf(base, theirs);
        if (added1.entries.isEmpty() || added2.entries.isEmpty()) {
            return Optional.empty();
        }

        // Names, not signatures: a repeated parameter name does not compile, whatever its type, so
        // a collision between the two additions or with the base's is a refusal, not a merge.
        Set<String> names1 = new LinkedHashSet<>();
        added1.entries.forEach(entry -> names1.add(entry.name()));
        Set<String> names2 = new LinkedHashSet<>();
        added2.entries.forEach(entry -> names2.add(entry.name()));
        Set<String> baseNames = new LinkedHashSet<>();
        base.forEach(entry -> baseNames.add(entry.name()));
        Set<String> shared12 = new LinkedHashSet<>(names1);
        shared12.retainAll(names2);
        Set<String> shared1b = new LinkedHashSet<>(names1);
        shared1b.retainAll(baseNames);
        Set<String> shared2b = new LinkedHashSet<>(names2);
        shared2b.retainAll(baseNames);
        if (!shared12.isEmpty() || !shared1b.isEmpty() || !shared2b.isEmpty()) {
            return Optional.empty();
        }

        String closer = closerOf(branch1Code);
        if (closer.isEmpty()) {
            closer = closerOf(branch2Code);
        }
        String indent = indentOf(branch1Code);
        if (indent == null) {
            indent = indentOf(branch2Code);
        }

        List<Entry> unionEntries = unionOrder(base, added1, added2);
        String union = render(unionEntries, closer, indent);
        // The sides' fragments end with what follows the block in the file — a newline, and
        // sometimes the next line's indent — and the union that replaces the block keeps it, or
        // the applied fragment would run into whatever comes after the markers.
        String tail = trailingOf(branch1Code);
        if (tail.isEmpty()) {
            tail = trailingOf(branch2Code);
        }
        union = union + tail;

        // The names in the order the union presents them: the fact the description and the record
        // quote, additions and base alike.
        List<String> markerNames = unionEntries.stream().map(Entry::name).toList();

        return Optional.of(new ParamAdd(baseInferred,
            base.stream().map(Entry::line).toList(),
            added1.entries.stream().map(Entry::line).toList(),
            added2.entries.stream().map(Entry::line).toList(),
            union, markerNames));
    }

    /**
     * What a conflict's description says about this shape, in the detector's own words: which
     * parameters each side added, and whether the base was known or inferred.
     */
    public static String describe(ParamAdd shape) {
        StringBuilder text = new StringBuilder("Both branches added parameters to the same method "
            + "signature: branch 1 added ").append(shape.oursAdded())
            .append(" and branch 2 added ").append(shape.theirsAdded());
        if (shape.baseInferred()) {
            text.append(" (the base was inferred from the lines both sides kept: ")
                .append(shape.baseParams()).append(')');
        } else {
            text.append(" (the base had ").append(shape.baseParams()).append(')');
        }
        return text.toString();
    }

    /** One side's inserted entries, each with the number of base entries before its position. */
    private record SideAdditions(List<Entry> entries, List<Integer> anchors) {
    }

    /**
     * The entries of {@code side} that the base does not have, in source order, each with its
     * anchor — the number of base entries kept before it. The anchor is what lets the union put
     * each side's insertion back at its own position.
     */
    private static SideAdditions additionsOf(List<Entry> base, List<Entry> side) {
        // Matched by KEY, not by record: a side that kept a base entry may have reflowed its line,
        // and the same parameter on two lines is one parameter, not an addition plus a base entry.
        Set<String> keptKeys = new LinkedHashSet<>();
        longestCommonSubsequence(base, side).forEach(entry -> keptKeys.add(entry.key()));
        List<Entry> entries = new ArrayList<>();
        List<Integer> anchors = new ArrayList<>();
        int kept = 0;
        for (Entry entry : side) {
            if (!keptKeys.contains(entry.key())) {
                entries.add(entry);
                anchors.add(kept);
            } else {
                kept++;
            }
        }
        return new SideAdditions(entries, anchors);
    }

    /**
     * The union's entry order: for every position between the base's entries, the additions
     * anchored there — ours first, then theirs — followed by the base entry itself.
     */
    private static List<Entry> unionOrder(List<Entry> base, SideAdditions added1, SideAdditions added2) {
        List<Entry> union = new ArrayList<>(base.size() + added1.entries().size()
            + added2.entries().size());
        for (int position = 0; position <= base.size(); position++) {
            for (int i = 0; i < added1.entries().size(); i++) {
                if (added1.anchors().get(i) == position) {
                    union.add(added1.entries().get(i));
                }
            }
            for (int i = 0; i < added2.entries().size(); i++) {
                if (added2.anchors().get(i) == position) {
                    union.add(added2.entries().get(i));
                }
            }
            if (position < base.size()) {
                union.add(base.get(position));
            }
        }
        return union;
    }

    /**
     * The union rendered back as a fragment: each entry's own source line, commas rebuilt between
     * entries, the closer re-appended when the sides carried one. The lines are the sides' own
     * text — a union that reformatted the parameter list would be a rewrite, not a merge.
     */
    private static String render(List<Entry> union, String closer, String indent) {
        String prefix = indent == null ? "" : indent;
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < union.size(); i++) {
            if (i > 0) {
                text.append('\n');
            }
            String line = union.get(i).line().strip();
            if (line.endsWith(",")) {
                line = line.substring(0, line.length() - 1).stripTrailing();
            }
            text.append(prefix).append(line);
            if (i < union.size() - 1) {
                text.append(',');
            } else if (!closer.isEmpty()) {
                // The closer belonged to the last entry's line: "){" and friends go back where they were.
                text.append(closer);
            }
        }
        return text.toString();
    }

    /** The closer text the fragment's last parameter line carried ({@code "){)"} and friends), or empty. */
    private static String closerOf(String fragment) {
        String[] lines = fragment.split("\n", -1);
        for (int i = lines.length - 1; i >= 0; i--) {
            String line = lines[i].stripTrailing();
            if (line.isBlank()) {
                continue;
            }
            int paren = line.lastIndexOf(')');
            if (paren < 0) {
                return "";
            }
            String after = line.substring(paren).strip();
            return after.matches("[)\\{]*") ? after : "";
        }
        return "";
    }

    /**
     * The fragment's tail after its last non-blank character: the newline (and the next line's
     * indent, when the fragment carried one) that the union keeps, so the block that replaces the
     * conflict does not run into whatever follows the markers. Empty when the fragment ended on
     * its last parameter line.
     */
    private static String trailingOf(String fragment) {
        if (fragment == null) {
            return "";
        }
        int end = fragment.length();
        while (end > 0 && Character.isWhitespace(fragment.charAt(end - 1))) {
            end--;
        }
        return fragment.substring(end);
    }

    /** The leading whitespace of the fragment's first non-blank line — the union's own indent. */
    private static String indentOf(String fragment) {
        for (String line : fragment.split("\n", -1)) {
            if (!line.isBlank()) {
                int first = 0;
                while (first < line.length() && Character.isWhitespace(line.charAt(first))) {
                    first++;
                }
                return line.substring(0, first);
            }
        }
        return null;
    }

    /**
     * The longest common subsequence of the two sides' entries, in source order — the base when it
     * is inferred, and the purity test when it is known (a pure insertion's side has the whole base
     * as its subsequence). Entries are compared by name plus collapsed type text, so two spellings
     * of one parameter are one entry.
     */
    private static List<Entry> longestCommonSubsequence(List<Entry> left, List<Entry> right) {
        int n = left.size();
        int m = right.size();
        int[][] lengths = new int[n + 1][m + 1];
        for (int i = n - 1; i >= 0; i--) {
            for (int j = m - 1; j >= 0; j--) {
                lengths[i][j] = left.get(i).key().equals(right.get(j).key())
                    ? lengths[i + 1][j + 1] + 1
                    : Math.max(lengths[i + 1][j], lengths[i][j + 1]);
            }
        }
        List<Entry> common = new ArrayList<>(lengths[0][0]);
        int i = 0;
        int j = 0;
        while (i < n && j < m) {
            if (left.get(i).key().equals(right.get(j).key())) {
                common.add(left.get(i));
                i++;
                j++;
            } else if (lengths[i + 1][j] >= lengths[i][j + 1]) {
                i++;
            } else {
                j++;
            }
        }
        return common;
    }

    /**
     * The fragment's parameter entries, or empty when it is not a parameter list: the closer is
     * stripped from the last line, every remaining line must be one entry, and the whole thing must
     * parse as a method's parameter list with exactly one parameter per line. Parsing is OpenRewrite
     * — the module's one Java representation (DEC-030) — wrapped in a synthetic method, because a
     * bare fragment is not a compilation unit; {@code requirePrintEqualsInput} is off for the same
     * reason {@link ResolvedTypeReader} turns it off: nothing is written back, and a fragment never
     * prints back to itself.
     */
    static Optional<List<Entry>> parseEntries(String fragment) {
        if (fragment == null || fragment.isBlank()) {
            return Optional.of(List.of());
        }
        String closer = closerOf(fragment);
        List<String> lines = new ArrayList<>();
        for (String raw : fragment.split("\n", -1)) {
            String line = raw.stripTrailing();
            if (!closer.isEmpty()) {
                int paren = line.lastIndexOf(')');
                if (paren >= 0 && line.substring(paren).strip().equals(closer)) {
                    line = line.substring(0, paren);
                }
            }
            if (!line.isBlank()) {
                lines.add(line.strip());
            }
        }
        if (lines.isEmpty()) {
            return Optional.of(List.of());
        }
        for (String line : lines) {
            if (line.contains(";")) {
                // A statement, not a parameter: the block is something else's shape.
                return Optional.empty();
            }
        }

        StringBuilder wrapped = new StringBuilder("package __frag;\nclass __Fragment {\n"
            + "    void __paramAdd__(\n");
        for (String line : lines) {
            wrapped.append(line).append('\n');
        }
        wrapped.append("    ) {}\n}\n");

        List<J.MethodDeclaration> declarations = new ArrayList<>();
        String failure = JavaParse.parse(wrapped.toString(), unit -> collectDeclarations(unit, declarations));
        if (failure != null || declarations.size() != 1) {
            return Optional.empty();
        }

        List<Statement> parameters = declarations.get(0).getParameters();
        if (parameters.size() != lines.size()) {
            // More than one parameter on a line, or an annotation spread over lines: the entry-per-line
            // reading the union renders would be a guess, so the shape is declined.
            return Optional.empty();
        }
        List<Entry> entries = new ArrayList<>(lines.size());
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            String name = parameterName(parameters.get(i));
            if (name == null) {
                return Optional.empty();
            }
            String body = line;
            if (body.endsWith(",")) {
                body = body.substring(0, body.length() - 1).stripTrailing();
            }
            int nameAt = body.lastIndexOf(name);
            String typeText = nameAt > 0 ? collapse(body.substring(0, nameAt)) : "";
            // The recorded line is the clean declared text: the comma is a list separator the
            // union rebuilds, not part of the entry, and the closer was stripped above.
            entries.add(new Entry(name, typeText, body));
        }
        return Optional.of(entries);
    }

    /**
     * The name of one declared parameter: a method's parameters are {@link J.VariableDeclarations}
     * in OpenRewrite's tree (one named variable each — a parameter declaring two names is not a
     * parameter list this shape reads), so the name is the variable's.
     */
    private static String parameterName(Statement parameter) {
        if (parameter instanceof J.VariableDeclarations declarations
            && declarations.getVariables() != null && !declarations.getVariables().isEmpty()) {
            return declarations.getVariables().get(0).getSimpleName();
        }
        return null;
    }

    private static void collectDeclarations(SourceFile sourceFile, List<J.MethodDeclaration> into) {
        new JavaIsoVisitor<ExecutionContext>() {
            @Override
            public J.MethodDeclaration visitMethodDeclaration(J.MethodDeclaration declaration,
                                                              ExecutionContext context) {
                into.add(declaration);
                return super.visitMethodDeclaration(declaration, context);
            }
        }.visit(sourceFile, new InMemoryExecutionContext());
    }

    private static String collapse(String text) {
        return text.strip().replaceAll("\\s+", " ");
    }

    @Override
    public ConflictType supportedType() {
        return ConflictType.PARAM_ADD;
    }

    @Override
    public AnalysisLevel maxAnalysisLevel() {
        return AnalysisLevel.STRUCTURE;
    }

    /**
     * The answer <em>is</em> the region's content: the union is the parameter list re-rendered, with
     * the commas rebuilt where an insertion moved one. The line-keeping check cannot be used for
     * this — a shared entry's line legitimately gains a comma the side never wrote — so the region
     * is declared as explained, the declaration {@link MemberAddConflictResolver} makes for the same
     * reason.
     */
    @Override
    protected Region explainedSpanFor(Conflict conflict) {
        return conflict.getRegion();
    }

    @Override
    protected ConflictResolution doResolve(Conflict conflict) {
        Optional<ParamAdd> shape = paramAdd(conflict.getBaseCode(), conflict.getBranch1Code(),
            conflict.getBranch2Code(), conflict.getBaseCode() != null && !conflict.getBaseCode().isBlank());
        if (shape.isEmpty()) {
            // The detector emitted this type only for the shape above; a block that no longer reads
            // as one is declined rather than answered from less.
            return null;
        }
        ParamAdd union = shape.get();
        ConflictResolution.Builder builder = reviewResolution(conflict,
                ConflictResolution.ResolutionStrategy.KEEP_BOTH)
            .resolvedCode(union.unionCode())
            .analysisLevel(AnalysisLevel.STRUCTURE)
            .explanation("Both branches added distinct parameters (" + union.oursAdded() + " and "
                + union.theirsAdded() + "), which do not collide, so both are kept. Each insertion "
                + "stays at the position its own side carries"
                + (union.baseInferred()
                    ? "; the base parameter list was inferred from the lines both sides kept"
                    : "")
                + ". Call sites of the method are listed with their merged arguments "
                + "(ParamAddCallSites).")
            .alternativePaths(describeOptions(conflict));
        if (union.baseInferred()) {
            builder.warning("the base parameter list was inferred from the lines both sides kept - "
                + "a default-style merge carries no base section, and an inferred base cannot tell "
                + "an addition from the other side's deletion");
        }
        return builder.build();
    }

    @Override
    protected List<FixPath> describeOptions(Conflict conflict) {
        return List.of(
            newFixPath(conflict)
                .description("Accept the union: both parameters kept, each insertion at its own position")
                .options("Accept union", "Apply branch 1", "Apply branch 2", "Rewrite")
                .recommended("Accept union")
                .justification("The additions are distinct parameter names, so neither collides with "
                    + "the other or with the base's, and each side's call sites carry a value for it.")
                .impact("None - both parameters remain reachable; the call sites are listed for the "
                    + "same merge so their arguments can be checked together.")
                .build(),
            manualFixPath(conflict)
        );
    }
}