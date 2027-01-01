// {@link com.codebuddy.merge.MovePreparer} Prepares move-caused resolutions before a merge is kicked off: the other side's change, placed in the moved content.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import com.codebuddy.merge.jetbrains.text.DiffRange;
import com.codebuddy.merge.jetbrains.text.DiffTooBigException;
import com.codebuddy.merge.jetbrains.text.MyersDiff;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.openrewrite.ExecutionContext;
import org.openrewrite.java.JavaIsoVisitor;
import org.openrewrite.java.tree.J;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The preparation pass behind the move map: run before a merge is kicked off, it reads the three
 * trees git will merge (the common base, our side, the other side) and, for every entry of
 * {@link MoveMap}, places the other side's change to the moved content into the moved content's
 * new home.
 *
 * <h2>What it computes, per entry</h2>
 *
 * <ul>
 *   <li><b>The member or file on each tree.</b> The base's copy at {@code from}, the other side's
 *       copy at {@code from} (the change the merge would lose), and our copy at {@code to} (the
 *       moved content, which may already differ from the base because the move refactor touched
 *       it). A member's span is read at class-body depth: a declaration line plus the body it
 *       closes, or the declaration line a field ends with; the parse gates the name's uniqueness,
 *       because a move entry matching two members would prepare the wrong one;</li>
 *   <li><b>The other side's change</b> as line ranges between the base copy and the other side's
 *       copy ({@link MyersDiff}), then <b>those ranges applied onto the moved copy</b>, locating
 *       each changed window by exact match with drift from the move refactor. A window that does
 *       not locate is reported unresolvable rather than guessed;</li>
 *   <li><b>The prepared destination and its patch.</b> The moved content with the change applied,
 *       plus a unified diff from the destination as it stands, for a human to review and apply at
 *       kickoff. Nothing is written to any working tree: preparation produces data.</li>
 * </ul>
 *
 * <h2>Where it runs and where its data lands</h2>
 *
 * <p>{@link #run} takes the repository root and the two refs the merge will use, and writes
 * {@code .jcodebuddy/merge-prep.json} beside the move map; the command-line entry point is
 * {@link MovePrepTool}. {@link #loadManifest} reads it back at kickoff, where {@link MergeFileTool}
 * stamps the matching entry onto the conflict the move caused and
 * {@link DeleteVsKeepConflictResolver} offers the prepared resolution for a human to accept.
 * Git access is JGit as a library, never a subprocess - the posture {@link RepositoryProbe}
 * sets.
 *
 * <h2>The merge base</h2>
 *
 * <p>Preparation runs before any merge exists, so the base is computed the way git computes it:
 * the commits reachable from our side, walked against the other side's history newest first, and
 * the first one our side also carries. In a criss-cross history that is one of several common
 * ancestors; the manifest names the commit it used, so a reader can check.
 */
public final class MovePreparer {

    /** The manifest's path, relative to the target repository's root. */
    public static final String MANIFEST_RELATIVE_PATH = ".jcodebuddy/merge-prep.json";

    /** What one preparation run produced: the refs it read and one entry per map entry. */
    public record Result(String baseRef, String oursRef, String theirsRef,
                         List<MovePreparation> preparations) {
    }

    /** The manifest a preparation run wrote, read back at kickoff. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Manifest(String baseRef, String oursRef, String theirsRef,
                           List<MovePreparation> preparations) {
    }

    /**
     * Prepare every entry of {@code map}: the refs are the two sides the merge will use. Never
     * throws for a repository problem it can name: a missing path or a mislocated change becomes
     * an {@link MovePreparation.Status#UNRESOLVABLE} entry carrying the reason, because the map
     * is a human's claim and a claim the trees contradict is data, not a crash.
     */
    public static Result run(Path repoRoot, String oursRef, String theirsRef, MoveMap map)
            throws IOException {
        try (Repository repository = new FileRepositoryBuilder()
                .readEnvironment()
                .findGitDir(repoRoot.toFile())
                .setMustExist(true)
                .build()) {
            ObjectId oursId = repository.resolve(oursRef);
            ObjectId theirsId = repository.resolve(theirsRef);
            if (oursId == null || theirsId == null) {
                throw new IllegalArgumentException("unknown ref: "
                    + (oursId == null ? oursRef : theirsRef));
            }
            ObjectId baseId = mergeBase(repository, oursId, theirsId);
            String baseRef = baseId == null ? null : baseId.getName();
            List<MovePreparation> preparations = new ArrayList<>(map.moves().size());
            for (MoveMap.Move move : map.moves()) {
                preparations.add(prepare(repository, baseRef, oursRef, theirsRef, move));
            }
            return new Result(baseRef, oursRef, theirsRef, List.copyOf(preparations));
        }
    }

    /** Prepare one entry: the moved content on the three trees, and the other side's change in it. */
    private static MovePreparation prepare(Repository repository, String baseRef, String oursRef,
                                           String theirsRef, MoveMap.Move move) throws IOException {
        if (baseRef == null) {
            return unresolvable(move, "the two sides share no common ancestor, so there is no base "
                + "to read the moved content against");
        }
        if (move.isFile()) {
            return prepareFile(repository, baseRef, oursRef, theirsRef, move);
        }
        return prepareMember(repository, baseRef, oursRef, theirsRef, move);
    }

    // ---------------------------------------------------------------- member entries

    private static MovePreparation prepareMember(Repository repository, String baseRef, String oursRef,
                                                 String theirsRef, MoveMap.Move move) throws IOException {
        String baseSource = blob(repository, baseRef, move.from());
        String theirsSource = blob(repository, theirsRef, move.from());
        String oursSource = blob(repository, oursRef, move.to());
        if (baseSource == null) {
            return unresolvable(move, "the merge base does not carry " + move.from());
        }
        if (oursSource == null) {
            return unresolvable(move, "our side does not carry the destination " + move.to());
        }
        Kind kind = kindOf(baseSource, move.name());
        if (kind == Kind.AMBIGUOUS) {
            return ambiguous(move, "the name matches more than one declaration in " + move.from());
        }
        if (kind == Kind.ABSENT) {
            return unresolvable(move, "the merge base does not declare " + move.name()
                + " in " + move.from());
        }
        Span baseMember = span(baseSource, move.name(), kind);
        Span destMember = span(oursSource, move.name(), kind);
        if (baseMember == null || destMember == null) {
            return unresolvable(move, "the declaration cannot be read as one member: "
                + (baseMember == null ? move.from() : move.to()));
        }
        Span theirsMember = theirsSource == null ? null : span(theirsSource, move.name(), kind);
        // A side that no longer carries the member changed it by removing it, and the removal is a
        // change like any other: the whole base member is its diff against the empty side.
        List<String> theirsLines = theirsMember == null
            ? List.of()
            : theirsMember.lines();
        return finish(move, baseMember, theirsLines, destMember);
    }

    // ---------------------------------------------------------------- file entries

    private static MovePreparation prepareFile(Repository repository, String baseRef, String oursRef,
                                               String theirsRef, MoveMap.Move move) throws IOException {
        String baseSource = blob(repository, baseRef, move.from());
        String theirsSource = blob(repository, theirsRef, move.from());
        String oursSource = blob(repository, oursRef, move.to());
        if (baseSource == null) {
            return unresolvable(move, "the merge base does not carry " + move.from());
        }
        if (oursSource == null) {
            return unresolvable(move, "our side does not carry the destination " + move.to());
        }
        Span baseSource_ = new Span(lines(baseSource), "file", 0);
        Span theirsSource_ = theirsSource == null
            ? new Span(List.of(), "file", 0)
            : new Span(lines(theirsSource), "file", 0);
        return finish(move, baseSource_, theirsSource_.lines(), new Span(lines(oursSource), "file", 0));
    }

    // ---------------------------------------------------------------- the shared placement

    /**
     * The other side's change as line ranges, applied onto the moved copy: the diff base to other
     * side, located in the destination window by window with the drift the move refactor allows.
     */
    private static MovePreparation finish(MoveMap.Move move, Span base, List<String> theirs,
                                          Span dest) {
        List<String> destLines = dest.lines();
        List<DiffRange> ranges;
        try {
            ranges = MyersDiff.diff(base.lines().size(), theirs.size(),
                (i, j) -> base.lines().get(i).equals(theirs.get(j)));
        } catch (DiffTooBigException tooBig) {
            return unresolvable(move, "the change to the moved content is too large to place: "
                + tooBig.getMessage());
        }
        List<String> prepared = applyEdits(destLines, base.lines(), theirs, ranges);
        if (prepared == null) {
            return unresolvable(move, "the other side's change does not locate in the moved copy at "
                + move.to());
        }
        boolean destDiffers = !destLines.equals(base.lines());
        String preparedText = prepared.equals(destLines) ? null : String.join("\n", prepared);
        String patch = prepared.equals(destLines) ? null : unifiedDiff(destLines, prepared);
        return new MovePreparation(move.kind(), move.name(), move.from(), move.to(),
            MovePreparation.Status.PREPARED, null, ranges.size(), destDiffers, preparedText, patch);
    }

    /**
     * The other side's ranges applied onto the destination: each changed window located by exact
     * match at or after the previous edit's end, so a move refactor that shifted the lines around
     * the change still places it. {@code null} when a window does not locate.
     */
    private static List<String> applyEdits(List<String> destLines, List<String> baseLines,
                                           List<String> theirsLines, List<DiffRange> ranges) {
        List<String> target = new ArrayList<>(destLines);
        int cursor = 0;
        for (DiffRange range : ranges) {
            int position = locate(target, baseLines, range.start1(), range.end1(), cursor);
            if (position < 0) {
                return null;
            }
            List<String> replacement = theirsLines.subList(range.start2(), range.end2());
            target.subList(position, position + (range.end1() - range.start1())).clear();
            target.addAll(position, replacement);
            cursor = position + replacement.size();
        }
        return target;
    }

    /** The first position at or after {@code from} where the destination matches the base window exactly. */
    private static int locate(List<String> target, List<String> base, int start, int end, int from) {
        int length = end - start;
        for (int position = Math.max(0, from); position + length <= target.size(); position++) {
            boolean matches = true;
            for (int k = 0; k < length; k++) {
                if (!target.get(position + k).equals(base.get(start + k))) {
                    matches = false;
                    break;
                }
            }
            if (matches) {
                return position;
            }
        }
        return -1;
    }

    // ---------------------------------------------------------------- reading the trees

    /** The content of {@code path} at {@code revSpec}, or {@code null} when the tree does not carry it. */
    private static String blob(Repository repository, String revSpec, String path) throws IOException {
        ObjectId id = repository.resolve(revSpec + ":" + path);
        if (id == null) {
            return null;
        }
        return new String(repository.open(id).getBytes(), StandardCharsets.UTF_8);
    }

    /** The merge base the way git computes it: the first commit of the other side our side carries. */
    private static ObjectId mergeBase(Repository repository, ObjectId oursId, ObjectId theirsId)
            throws IOException {
        Set<ObjectId> oursAncestors = new HashSet<>();
        try (RevWalk walk = new RevWalk(repository)) {
            walk.markStart(walk.parseCommit(oursId));
            RevCommit commit;
            while ((commit = walk.next()) != null) {
                oursAncestors.add(commit.getId());
            }
        }
        try (RevWalk walk = new RevWalk(repository)) {
            walk.markStart(walk.parseCommit(theirsId));
            RevCommit commit;
            while ((commit = walk.next()) != null) {
                if (oursAncestors.contains(commit.getId())) {
                    return commit.getId();
                }
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- member reading

    /** What a declaration name is in a source: one method, one field, several declarations, or none. */
    private enum Kind { METHOD, FIELD, AMBIGUOUS, ABSENT }

    /** One member's text: its declaration line through its closing brace or semicolon. */
    private record Span(List<String> lines, String kind, int declarationLine) {
    }

    private static final Pattern METHOD_DECLARATION = Pattern.compile(
        "^(?:(?:public|protected|private|static|final|synchronized|abstract|default|native)\\s+)*"
            + "[A-Za-z_$][\\w$<>,\\[\\].?\\s]*?\\sNAME\\s*\\(");
    private static final Pattern FIELD_DECLARATION = Pattern.compile(
        "^(?:(?:public|protected|private|static|final|transient|volatile)\\s+)*"
            + "[A-Za-z_$][\\w$<>,\\[\\].?\\s]*?\\sNAME\\s*[=;]");

    /**
     * The name's declarations in a source, counted by parse: OpenRewrite's tree, no classpath, and
     * class-body level only, because a local variable sharing the name is not a member.
     */
    private static Kind kindOf(String source, String name) {
        int[] counts = new int[2];
        try {
            JavaParse.parse(source, unit -> new JavaIsoVisitor<ExecutionContext>() {
                @Override
                public J.ClassDeclaration visitClassDeclaration(J.ClassDeclaration declaration,
                                                                ExecutionContext context) {
                    if (declaration.getBody() != null) {
                        for (org.openrewrite.java.tree.Statement statement
                            : declaration.getBody().getStatements()) {
                            if (statement instanceof J.MethodDeclaration method
                                && name.equals(method.getSimpleName())) {
                                counts[0]++;
                            }
                            if (statement instanceof J.VariableDeclarations variables) {
                                for (J.VariableDeclarations.NamedVariable variable
                                    : variables.getVariables()) {
                                    if (name.equals(variable.getSimpleName())) {
                                        counts[1]++;
                                    }
                                }
                            }
                        }
                    }
                    return super.visitClassDeclaration(declaration, context);
                }
            }.visit(unit, JavaParse.context()));
        } catch (RuntimeException parseFailure) {
            return Kind.ABSENT;
        }
        if (counts[0] > 1 || counts[1] > 1 || (counts[0] == 1 && counts[1] == 1)) {
            return Kind.AMBIGUOUS;
        }
        if (counts[0] == 1) {
            return Kind.METHOD;
        }
        if (counts[1] == 1) {
            return Kind.FIELD;
        }
        return Kind.ABSENT;
    }

    /**
     * The member's text at class-body depth: the first candidate line at member depth, then for a
     * method the body it closes (brace depth back to member depth) or for a field the line its
     * declaration ends on. Depth is counted literal-aware, so a brace inside a string does not
     * read as structure, and member depth is one: the top-level class body opens it.
     */
    private static Span span(String source, String name, Kind kind) {
        List<String> lines = lines(source);
        Pattern pattern = kind == Kind.FIELD ? FIELD_DECLARATION : METHOD_DECLARATION;
        Pattern named = pattern == METHOD_DECLARATION
            ? compileWith(METHOD_DECLARATION, name)
            : compileWith(FIELD_DECLARATION, name);
        int depth = 0;
        int start = -1;
        boolean opened = false;
        for (int i = 0; i < lines.size(); i++) {
            String trimmed = lines.get(i).trim();
            if (start < 0) {
                if (depth == MEMBER_DEPTH && !trimmed.startsWith("//")
                    && named.matcher(trimmed).find()) {
                    start = i;
                } else {
                    depth += braceDelta(lines.get(i));
                    continue;
                }
            }
            depth += braceDelta(lines.get(i));
            if (kind == Kind.FIELD) {
                if (endsWithStatement(lines.get(i))) {
                    return new Span(lines.subList(start, i + 1), "field", start);
                }
            } else {
                if (start == i) {
                    opened = depth > MEMBER_DEPTH;
                }
                if (opened && depth == MEMBER_DEPTH) {
                    return new Span(lines.subList(start, i + 1), "method", start);
                }
            }
        }
        return null;
    }

    /** The brace depth of a class body's members: the top-level class body opens it. */
    private static final int MEMBER_DEPTH = 1;

    private static Pattern compileWith(Pattern pattern, String name) {
        return Pattern.compile(pattern.pattern().replace("NAME", Pattern.quote(name)));
    }

    /** Whether the line ends the statement a field declaration ends on. */
    private static boolean endsWithStatement(String line) {
        String trimmed = line.trim();
        return trimmed.endsWith(";") || trimmed.endsWith("{");
    }

    /**
     * The brace delta of one line, ignoring braces inside strings and comments. Comments are read
     * per line: a block comment spanning lines is rare in a declaration span and its braces are
     * not code, so each line is judged on its own with the comment start it carries.
     */
    private static int braceDelta(String line) {
        int delta = 0;
        boolean inString = false;
        char delimiter = 0;
        boolean inComment = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (inComment) {
                continue;
            }
            if (inString) {
                if (c == '\\') {
                    i++;
                } else if (c == delimiter) {
                    inString = false;
                }
                continue;
            }
            if (c == '/' && i + 1 < line.length()
                && (line.charAt(i + 1) == '/' || line.charAt(i + 1) == '*')) {
                inComment = true;
                i++;
                continue;
            }
            if (c == '"' || c == '\'') {
                inString = true;
                delimiter = c;
                continue;
            }
            if (c == '{') {
                delta++;
            } else if (c == '}') {
                delta--;
            }
        }
        return delta;
    }

    // ---------------------------------------------------------------- writing and reading the manifest

    /** Write the manifest beside the move map, so kickoff and the review page read one file. */
    public static void writeManifest(Path repoRoot, Result result) throws IOException {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("generatedAt", Instant.now().toString());
        manifest.put("baseRef", result.baseRef());
        manifest.put("oursRef", result.oursRef());
        manifest.put("theirsRef", result.theirsRef());
        List<Map<String, Object>> entries = new ArrayList<>(result.preparations().size());
        for (MovePreparation preparation : result.preparations()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("kind", preparation.kind());
            entry.put("name", preparation.name());
            entry.put("from", preparation.from());
            entry.put("to", preparation.to());
            entry.put("status", preparation.status().name());
            entry.put("reason", preparation.reason());
            entry.put("theirChangeRanges", preparation.theirChangeRanges());
            entry.put("destDiffersFromBase", preparation.destDiffersFromBase());
            entry.put("preparedDest", preparation.preparedDest());
            entry.put("patch", preparation.patch());
            entries.add(entry);
        }
        manifest.put("preparations", entries);
        ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
        Path file = repoRoot.resolve(MANIFEST_RELATIVE_PATH);
        Files.createDirectories(file.getParent());
        mapper.writeValue(file.toFile(), manifest);
    }

    /** The manifest at {@code repoRoot}, or empty when no preparation was run for this repository. */
    public static Manifest loadManifest(Path repoRoot) throws IOException {
        Path file = repoRoot.resolve(MANIFEST_RELATIVE_PATH);
        if (!Files.isRegularFile(file)) {
            return new Manifest(null, null, null, List.of());
        }
        ObjectMapper mapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        return mapper.readValue(Files.readString(file, StandardCharsets.UTF_8), Manifest.class);
    }

    // ---------------------------------------------------------------- small helpers

    private static MovePreparation unresolvable(MoveMap.Move move, String reason) {
        return new MovePreparation(move.kind(), move.name(), move.from(), move.to(),
            MovePreparation.Status.UNRESOLVABLE, reason, 0, false, null, null);
    }

    private static MovePreparation ambiguous(MoveMap.Move move, String reason) {
        return new MovePreparation(move.kind(), move.name(), move.from(), move.to(),
            MovePreparation.Status.AMBIGUOUS, reason, 0, false, null, null);
    }

    private static List<String> lines(String content) {
        if (content == null) {
            return List.of();
        }
        return List.of(content.split("\n", -1));
    }

    /**
     * A unified diff from {@code oldLines} to {@code newLines}, three lines of context: the patch
     * a human reviews and applies at kickoff.
     */
    private static String unifiedDiff(List<String> oldLines, List<String> newLines) {
        List<DiffRange> ranges = MyersDiff.diff(oldLines.size(), newLines.size(),
            (i, j) -> oldLines.get(i).equals(newLines.get(j)));
        StringBuilder patch = new StringBuilder();
        int context = 3;
        // Ranges whose context windows touch belong to one hunk, or the patch's counts would
        // describe overlapping regions twice.
        List<int[]> hunks = new ArrayList<>();
        int hunkOldStart = -1;
        int hunkNewStart = -1;
        int hunkOldEnd = -1;
        int hunkNewEnd = -1;
        for (DiffRange range : ranges) {
            if (hunkOldStart >= 0 && range.start1() - hunkOldEnd <= 2 * context) {
                hunkOldEnd = Math.max(hunkOldEnd, range.end1());
                hunkNewEnd = Math.max(hunkNewEnd, range.end2());
                continue;
            }
            if (hunkOldStart >= 0) {
                hunks.add(new int[] {hunkOldStart, hunkNewStart, hunkOldEnd, hunkNewEnd});
            }
            hunkOldStart = range.start1();
            hunkNewStart = range.start2();
            hunkOldEnd = range.end1();
            hunkNewEnd = range.end2();
        }
        if (hunkOldStart >= 0) {
            hunks.add(new int[] {hunkOldStart, hunkNewStart, hunkOldEnd, hunkNewEnd});
        }
        for (int[] hunk : hunks) {
            int oldStart = Math.max(0, hunk[0] - context);
            int newStart = Math.max(0, hunk[1] - context);
            // The counts describe the lines the hunk actually carries: a whole-member deletion at
            // the file's edge has no trailing context to promise, and a header that over-counts
            // would not apply.
            int oldLength = Math.min(oldLines.size(), hunk[2] + context) - oldStart;
            int newLength = Math.min(newLines.size(), hunk[3] + context) - newStart;
            patch.append("@@ -").append(oldStart + 1).append(',').append(oldLength)
                .append(" +").append(newStart + 1).append(',').append(newLength)
                .append(" @@\n");
            for (int i = oldStart; i < hunk[0]; i++) {
                patch.append(' ').append(oldLines.get(i)).append('\n');
            }
            for (int i = hunk[0]; i < hunk[2]; i++) {
                patch.append('-').append(oldLines.get(i)).append('\n');
            }
            int addedLength = hunk[3] - hunk[1];
            for (int i = hunk[1]; i < hunk[1] + addedLength; i++) {
                patch.append('+').append(newLines.get(i)).append('\n');
            }
            for (int i = hunk[2]; i < Math.min(oldLines.size(), hunk[2] + context); i++) {
                patch.append(' ').append(oldLines.get(i)).append('\n');
            }
        }
        return patch.toString();
    }

    private MovePreparer() {
    }
}