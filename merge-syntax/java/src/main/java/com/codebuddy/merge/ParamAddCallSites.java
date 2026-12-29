// {@link com.codebuddy.merge.ParamAddCallSites} Finds every caller of a method whose signature a PARAM_ADD conflict changed.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectLoader;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.openrewrite.java.JavaIsoVisitor;
import org.openrewrite.java.tree.J;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds every call site of a method whose signature a {@link ConflictType#PARAM_ADD} conflict
 * changed — <b>by name, without a classpath</b> (the ask of 2026-12-28: "this type of change only
 * needs knowing internal project structure and exact callers").
 *
 * <h2>How a call site is found</h2>
 *
 * <ol>
 *   <li><b>the name comes from the declaration</b>: the conflicted file's ours-side source is parsed
 *   and the enclosing method is the declaration whose parameter names include the fragment's — the
 *   names both sides' insertions and the shared entries carry;</li>
 *   <li><b>the candidates are the repository's own</b>: every {@code .java} path of the HEAD tree
 *   and, when a merge is in progress, of the {@code MERGE_HEAD} tree — the exact callers of the
 *   project, both sides of the merge, no build model and no index;</li>
 *   <li><b>the text prefilters, the tree confirms</b>: a file whose blob does not contain
 *   {@code name(} is skipped without being parsed; a file that does is parsed, and its textual call
 *   candidates are kept only as many as the tree's {@link J.MethodInvocation} count — a declaration
 *   or a string that looks like a call never becomes one, and a mismatch is reported rather than
 *   guessed.</li>
 * </ol>
 *
 * <h2>How the arguments are merged</h2>
 *
 * <p>Each side's call carries that side's parameter's value — both sides compiled, so each side's
 * own call-site edit is correct (the maintainer's rule of 2026-12-28: assume what each side added
 * to the call site was correct). The merge is the signature's merge applied to arguments: the common
 * arguments (the longest common subsequence of the two sides' argument texts) with each side's
 * additions at their own positions, ours first where both anchor at the same one. A call the two
 * sides changed in ways that are not two additions is never merged — it is listed with both sides'
 * text and a note, for a hand.
 *
 * <p>Phase one is a <b>list</b>: the sites are found and shown with their merged arguments
 * ({@link CallSite}), not patched. The combined patching UI is the next pass.
 */
final class ParamAddCallSites {

    /** Keywords that make the token before a method name a call, not a declaration head. */
    private static final Set<String> CALL_KEYWORDS = Set.of(
        "return", "throw", "case", "else", "intrinsic", "yield", "default");

    private ParamAddCallSites() {
    }

    /**
     * The name of the method whose parameter list the fragment's names belong to: parsed from
     * {@code sourceText} (the conflicted file's ours-side source, which carries no markers), the
     * declaration whose parameter names include every one of {@code markerNames}. When no
     * declaration holds them all — or the source cannot be parsed — the method cannot be named and
     * the call-site scan has nothing to search for: {@code null}.
     */
    static String methodName(String sourceText, List<String> markerNames) {
        if (sourceText == null || sourceText.isBlank() || markerNames == null || markerNames.isEmpty()) {
            return null;
        }
        Set<String> markers = new LinkedHashSet<>(markerNames);
        List<MethodShape> methods = new ArrayList<>();
        String failure = JavaParse.parse(sourceText, unit ->
            new JavaIsoVisitor<org.openrewrite.ExecutionContext>() {
                @Override
                public J.MethodDeclaration visitMethodDeclaration(J.MethodDeclaration declaration,
                                                                  org.openrewrite.ExecutionContext context) {
                    methods.add(methodShape(declaration));
                    return super.visitMethodDeclaration(declaration, context);
                }
            }.visit(unit, JavaParse.context()));
        if (failure != null) {
            return null;
        }
        for (MethodShape method : methods) {
            if (method.paramNames().containsAll(markers)) {
                return method.name();
            }
        }
        return null;
    }

    private record MethodShape(String name, Set<String> paramNames) {
    }

    private static MethodShape methodShape(J.MethodDeclaration declaration) {
        J.Identifier name = declaration.getName();
        Set<String> paramNames = new LinkedHashSet<>();
        for (org.openrewrite.java.tree.Statement parameter : declaration.getParameters()) {
            // A method's parameters are VariableDeclarations in OpenRewrite's tree, one named
            // variable each — the parameter's name is the variable's.
            if (parameter instanceof J.VariableDeclarations declarations
                && declarations.getVariables() != null && !declarations.getVariables().isEmpty()) {
                paramNames.add(declarations.getVariables().get(0).getSimpleName());
            }
        }
        return new MethodShape(name == null ? "" : name.getSimpleName(), paramNames);
    }

    /**
     * Every call site of {@code methodName} in the repository: the HEAD tree and the MERGE_HEAD
     * tree (when a merge is in progress) walked for {@code .java} paths, each side's blob read, and
     * the calls of the two sides merged argument by argument. {@code addedNames} names the
     * parameters the union signature adds — the note of a one-sided call site is about them.
     *
     * @throws IOException when the repository cannot be read
     */
    static List<CallSite> find(Repository repository, String methodName, List<String> addedNames)
            throws IOException {
        if (methodName == null || methodName.isBlank()) {
            return List.of();
        }
        Map<String, ObjectId> headBlobs = blobsOf(repository, Constants.HEAD);
        ObjectId mergeHead = repository.resolve(Constants.MERGE_HEAD);
        Map<String, ObjectId> theirsBlobs = mergeHead == null
            ? Map.of() : blobsOfCommit(repository, mergeHead);

        Set<String> paths = new TreeSet<>(headBlobs.keySet());
        paths.addAll(theirsBlobs.keySet());

        String needle = methodName + "(";
        List<CallSite> sites = new ArrayList<>();
        for (String path : paths) {
            if (!path.endsWith(".java")) {
                continue;
            }
            String oursText = text(repository, headBlobs.get(path));
            String theirsText = text(repository, theirsBlobs.get(path));
            boolean oursHit = oursText != null && oursText.contains(needle);
            boolean theirsHit = theirsText != null && theirsText.contains(needle);
            if (!oursHit && !theirsHit) {
                continue;
            }
            sites.addAll(sitesOf(path, methodName, addedNames, oursText, theirsText));
        }
        return sites;
    }

    /** The call sites of one candidate file, both sides merged; empty when the file carries none. */
    private static List<CallSite> sitesOf(String path, String methodName, List<String> addedNames,
                                          String oursText, String theirsText) {
        List<Occurrence> ours = oursText == null ? List.of() : occurrences(oursText, methodName);
        List<Occurrence> theirs = theirsText == null ? List.of() : occurrences(theirsText, methodName);
        if (ours.isEmpty() && theirs.isEmpty()) {
            // The text hit was a string or a comment, not a call.
            return List.of();
        }

        String oursUncertain = null;
        if (oursText != null && !ours.isEmpty()) {
            int parsed = invocationCount(oursText, methodName);
            if (parsed != ours.size()) {
                oursUncertain = "ours: " + ours.size() + " textual candidate(s) vs "
                    + parsed + " parsed invocation(s)";
            }
        }
        String theirsUncertain = null;
        if (theirsText != null && !theirs.isEmpty()) {
            int parsed = invocationCount(theirsText, methodName);
            if (parsed != theirs.size()) {
                theirsUncertain = "theirs: " + theirs.size() + " textual candidate(s) vs "
                    + parsed + " parsed invocation(s)";
            }
        }

        List<CallSite> sites = new ArrayList<>();
        if (!ours.isEmpty() && !theirs.isEmpty() && ours.size() == theirs.size()) {
            for (int i = 0; i < ours.size(); i++) {
                Occurrence left = ours.get(i);
                Occurrence right = theirs.get(i);
                ArgMerge merge = mergeArgs(left.args(), right.args(), addedNames);
                String note = prefix(uncertainNote(oursUncertain, theirsUncertain),
                    left.balanced() && right.balanced() ? merge.note() : "an argument list could not be read");
                sites.add(new CallSite(path, left.line(), join(left.args()), join(right.args()),
                    merge.union(), note));
            }
            return sites;
        }
        // One side carries the calls and the other does not (a file one side added, or calls one
        // side alone has): the existing arguments stand, and the note names what is missing.
        String missing = "the union signature adds " + addedNames
            + "; this side passes no value for them";
        if (!ours.isEmpty()) {
            for (Occurrence left : ours) {
                sites.add(new CallSite(path, left.line(), join(left.args()), null,
                    left.balanced() ? join(left.args()) : null,
                    prefix(uncertainNote(oursUncertain, null),
                        left.balanced() ? "no such call on the other side - " + missing
                            : "an argument list could not be read")));
            }
            return sites;
        }
        for (Occurrence right : theirs) {
            sites.add(new CallSite(path, right.line(), null, join(right.args()),
                right.balanced() ? join(right.args()) : null,
                prefix(uncertainNote(null, theirsUncertain),
                    right.balanced() ? "no such call on the other side - " + missing
                        : "an argument list could not be read")));
        }
        return sites;
    }

    private static String uncertainNote(String oursUncertain, String theirsUncertain) {
        List<String> parts = new ArrayList<>();
        if (oursUncertain != null) {
            parts.add(oursUncertain);
        }
        if (theirsUncertain != null) {
            parts.add(theirsUncertain);
        }
        if (parts.isEmpty()) {
            return null;
        }
        return "call-site alignment uncertain (" + String.join("; ", parts) + ") - review by hand";
    }

    private static String prefix(String prefix, String note) {
        if (prefix == null) {
            return note;
        }
        if (note == null) {
            return prefix;
        }
        return prefix + "; " + note;
    }

    /** One textual call candidate: its line, its argument texts, and whether the list was balanced. */
    private record Occurrence(int line, List<String> args, boolean balanced) {
    }

    /**
     * The textual call candidates of one side's text: every {@code name(} that is not a declaration
     * head, with its arguments read by balanced-paren scan. The declaration filter is textual on
     * purpose — the parse confirms the count ({@link #sitesOf}), it does not carry positions, and
     * the line and the argument text come from the source itself. Package-private for the tests'
     * declaration-filter cases.
     */
    static List<Occurrence> occurrences(String text, String methodName) {
        List<Occurrence> result = new ArrayList<>();
        Matcher matcher = Pattern.compile(Pattern.quote(methodName) + "\\s*\\(").matcher(text);
        while (matcher.find()) {
            if (!isCallSite(text, matcher.start())) {
                continue;
            }
            int open = matcher.end() - 1;
            ArgsRead read = readArgs(text, open);
            result.add(new Occurrence(1 + countNewlines(text, matcher.start()), read.args(), read.balanced()));
        }
        return result;
    }

    /**
     * Whether the {@code name} at {@code nameStart} is a call rather than a declaration head. The
     * reading is deliberately simple, and the parse confirms the count rather than this filter
     * being right about everything: a dot before the name makes it qualified; the line's start or
     * an expression character before it ({@code = ( , ; { } return ...}) makes it a call expression;
     * a generic or array close ({@code >}, {@code ]}) makes it the end of a type —
     * {@code Set<Pair<String, Foo>> name(}; and any identifier token before the name makes it a
     * declaration head — {@code void name(}, {@code Foo name(}, {@code static Foo name(} — unless
     * that token is a call keyword ({@code return name()}).
     */
    private static boolean isCallSite(String text, int nameStart) {
        int i = nameStart - 1;
        while (i >= 0 && Character.isWhitespace(text.charAt(i))) {
            i--;
        }
        if (i < 0) {
            return true; // the line's start: a statement call
        }
        char c = text.charAt(i);
        if (c == '.') {
            return true; // qualified: Foo.name(
        }
        if (!Character.isJavaIdentifierPart(c)) {
            if (c == '>' || c == ']') {
                return false; // the end of a generic or an array type: a declaration head
            }
            return true; // = ( , ; { } and the like: a call expression
        }
        int wordEnd = i + 1;
        while (i >= 0 && Character.isJavaIdentifierPart(text.charAt(i))) {
            i--;
        }
        String word = text.substring(i + 1, wordEnd);
        return CALL_KEYWORDS.contains(word); // return name( is a call; every other word is a type
    }

    /** The arguments of the call whose open paren is at {@code open}: top-level comma split, strings and comments skipped. */
    private record ArgsRead(List<String> args, boolean balanced) {
    }

    private static ArgsRead readArgs(String text, int open) {
        List<String> args = new ArrayList<>();
        int depth = 0;
        int start = open + 1;
        int i = open;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '"' || c == '\'') {
                char quote = c;
                i++;
                while (i < text.length() && text.charAt(i) != quote) {
                    if (text.charAt(i) == '\\') {
                        i++;
                    }
                    i++;
                }
            } else if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '/') {
                while (i < text.length() && text.charAt(i) != '\n') {
                    i++;
                }
            } else if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < text.length() && !(text.charAt(i) == '*' && text.charAt(i + 1) == '/')) {
                    i++;
                }
                i++;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    args.add(text.substring(start, i).strip());
                    return new ArgsRead(args, true);
                }
            } else if (c == ',' && depth == 1) {
                args.add(text.substring(start, i).strip());
                start = i + 1;
            }
            i++;
        }
        // Ran out of text: unbalanced. What was read is partial and says so.
        args.add(text.substring(start).strip());
        return new ArgsRead(args, false);
    }

    /** The merged arguments of one paired call site, and what the reviewer should know about it. */
    record ArgMerge(String union, String note) {
    }

    /**
     * The argument merge: the common arguments with each side's additions at their own positions,
     * ours first where both anchor at the same one — the signature's own rule, applied to arguments
     * so that signature and call sites stay aligned. Two sides' texts that are equal merge to
     * themselves; additions on one side only carry that side's; and a difference that is not two
     * additions (a rewrite, a reordering) is never merged — the union is {@code null} and the note
     * says review by hand.
     *
     * <p>What counts as an addition is decided by the new parameter names: an inserted argument
     * whose text contains none of them — whole or as part of a longer identifier, since generated
     * code names arguments after their parameter — is not an addition of this change but a rewrite
     * or an unrelated edit, and takes the whole difference to review by hand. Both sides adding —
     * the plain case — carries no note; a one-sided addition does, because the unchanged side's
     * call never passed the new parameter and now relies on the other side's addition.
     */
    static ArgMerge mergeArgs(List<String> ours, List<String> theirs, List<String> addedNames) {
        if (ours.isEmpty() && theirs.isEmpty()) {
            return new ArgMerge("", "the call passes no arguments; the union signature adds "
                + addedNames + " - values must be supplied or the file rebuilt");
        }
        List<String> keys1 = ours.stream().map(ParamAddCallSites::collapse).toList();
        List<String> keys2 = theirs.stream().map(ParamAddCallSites::collapse).toList();
        Common common = longestCommonSubsequence(keys1, keys2);
        Set<Integer> matched1 = new LinkedHashSet<>(common.leftIndices());
        Set<Integer> matched2 = new LinkedHashSet<>(common.rightIndices());

        List<Anchor> added1 = anchorsOf(keys1, matched1, ours);
        List<Anchor> added2 = anchorsOf(keys2, matched2, theirs);

        if (added1.isEmpty() && added2.isEmpty()) {
            if (keys1.equals(keys2)) {
                return new ArgMerge(join(ours), "neither side changed this call - the union signature "
                    + "adds " + addedNames + "; values must be supplied or the file rebuilt");
            }
            return new ArgMerge(null, "the sides changed this call in ways that are not two "
                + "additions - review by hand");
        }

        // An addition is an addition of the changed method's new parameters only when its text
        // names one of them: an argument that mentions none is a rewrite or an unrelated change
        // wearing an addition's clothes, and the union never guesses at those.
        if (!mentionsAny(added1, addedNames) || !mentionsAny(added2, addedNames)) {
            return new ArgMerge(null, "the sides changed this call in ways that are not two "
                + "additions - review by hand");
        }

        List<String> union = new ArrayList<>(common.leftIndices().size() + added1.size() + added2.size());
        for (int position = 0; position <= common.leftIndices().size(); position++) {
            for (Anchor anchor : added1) {
                if (anchor.position() == position) {
                    union.add(anchor.text());
                }
            }
            for (Anchor anchor : added2) {
                if (anchor.position() == position) {
                    union.add(anchor.text());
                }
            }
            if (position < common.leftIndices().size()) {
                union.add(ours.get(common.leftIndices().get(position)));
            }
        }
        // Both sides adding is the plain case — the merge the signature's own rule prescribes —
        // and carries no note; a one-sided addition is worth naming, because the unchanged
        // side's call never passed the new parameter and now relies on the other side's.
        String note;
        if (added1.isEmpty()) {
            note = "branch 1 unchanged; branch 2 added its argument(s)";
        } else if (added2.isEmpty()) {
            note = "branch 2 unchanged; branch 1 added its argument(s)";
        } else {
            note = null;
        }
        return new ArgMerge(join(union), note);
    }

    private record Anchor(int position, String text) {
    }

    /** Whether every addition's text names at least one of {@code names}; an empty list passes. */
    private static boolean mentionsAny(List<Anchor> anchors, List<String> names) {
        for (Anchor anchor : anchors) {
            boolean mentioned = false;
            for (String name : names) {
                if (mentions(anchor.text(), name)) {
                    mentioned = true;
                    break;
                }
            }
            if (!mentioned) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether {@code text} contains {@code name} — whole or as part of a longer identifier.
     * Containment, not word boundary: generated code names an argument after its parameter
     * ({@code policyAProvider} for a {@code policyA} parameter, a Dagger convention seen
     * in a real merge), and a word-boundary reading flagged exactly those additions as rewrites.
     * Containment is the permissive direction, and the cost of a false "added" here is a reviewer
     * reading the table, not a patch applied blind.
     */
    private static boolean mentions(String text, String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        return text.contains(name);
    }

    private static List<Anchor> anchorsOf(List<String> keys, Set<Integer> matched, List<String> raw) {
        List<Anchor> anchors = new ArrayList<>();
        int kept = 0;
        for (int i = 0; i < keys.size(); i++) {
            if (!matched.contains(i)) {
                anchors.add(new Anchor(kept, raw.get(i)));
            } else {
                kept++;
            }
        }
        return anchors;
    }

    /** The matched index pairs of a longest common subsequence, in order. */
    private record Common(List<Integer> leftIndices, List<Integer> rightIndices) {
    }

    private static Common longestCommonSubsequence(List<String> left, List<String> right) {
        int n = left.size();
        int m = right.size();
        int[][] lengths = new int[n + 1][m + 1];
        for (int i = n - 1; i >= 0; i--) {
            for (int j = m - 1; j >= 0; j--) {
                lengths[i][j] = left.get(i).equals(right.get(j))
                    ? lengths[i + 1][j + 1] + 1
                    : Math.max(lengths[i + 1][j], lengths[i][j + 1]);
            }
        }
        List<Integer> leftIndices = new ArrayList<>(lengths[0][0]);
        List<Integer> rightIndices = new ArrayList<>(lengths[0][0]);
        int i = 0;
        int j = 0;
        while (i < n && j < m) {
            if (left.get(i).equals(right.get(j))) {
                leftIndices.add(i);
                rightIndices.add(j);
                i++;
                j++;
            } else if (lengths[i + 1][j] >= lengths[i][j + 1]) {
                i++;
            } else {
                j++;
            }
        }
        return new Common(leftIndices, rightIndices);
    }

    private static String join(List<String> args) {
        return String.join(", ", args);
    }

    private static String collapse(String text) {
        return text.strip().replaceAll("\\s+", " ");
    }

    private static int countNewlines(String text, int until) {
        int count = 0;
        for (int i = 0; i < until && i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                count++;
            }
        }
        return count;
    }

    /** How many {@link J.MethodInvocation} of {@code methodName} the parsed text carries. */
    private static int invocationCount(String text, String methodName) {
        int[] count = {0};
        JavaParse.parse(text, unit ->
            new JavaIsoVisitor<org.openrewrite.ExecutionContext>() {
                @Override
                public J.MethodInvocation visitMethodInvocation(J.MethodInvocation invocation,
                                                                org.openrewrite.ExecutionContext context) {
                    if (invocation.getSimpleName() != null && invocation.getSimpleName().equals(methodName)) {
                        count[0]++;
                    }
                    return super.visitMethodInvocation(invocation, context);
                }
            }.visit(unit, JavaParse.context()));
        return count[0];
    }

    /** The {@code .java} blobs of one tree, by repository-relative path. */
    private static Map<String, ObjectId> blobsOf(Repository repository, String rev) throws IOException {
        ObjectId id = repository.resolve(rev);
        return id == null ? Map.of() : blobsOfCommit(repository, id);
    }

    private static Map<String, ObjectId> blobsOfCommit(Repository repository, ObjectId commitId)
            throws IOException {
        Map<String, ObjectId> blobs = new HashMap<>();
        try (RevWalk walk = new RevWalk(repository)) {
            RevCommit commit = walk.parseCommit(commitId);
            try (TreeWalk treeWalk = new TreeWalk(repository)) {
                treeWalk.addTree(commit.getTree());
                treeWalk.setRecursive(true);
                while (treeWalk.next()) {
                    if (treeWalk.getNameString().endsWith(".java")) {
                        blobs.put(treeWalk.getPathString(), treeWalk.getObjectId(0));
                    }
                }
            }
        }
        return blobs;
    }

    private static String text(Repository repository, ObjectId id) throws IOException {
        if (id == null) {
            return null;
        }
        // ObjectLoader is not closeable in this JGit version; the bytes are copied out and the
        // repository's own close releases the underlying window.
        ObjectLoader loader = repository.open(id);
        byte[] bytes = loader.getBytes();
        if (bytes.length > 0 && bytes[0] == 0) {
            return null; // binary: line numbers over bytes would be a lie
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }
}