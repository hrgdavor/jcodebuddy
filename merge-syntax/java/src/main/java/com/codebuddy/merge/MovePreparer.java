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
 *       not locate falls to {@link RefactoredConditionMerge} first - the one conflict structure
 *       can place: a condition our side refactored into named variables against a term the other
 *       side added to it - and only then is the entry reported unresolvable rather than guessed;</li>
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

    /** What one preparation run produced: the refs it read, one entry per map entry, and the two
     *  files the map touches per side (ours at each destination, theirs at each old home), once
     *  per path. */
    public record Result(String baseRef, String oursRef, String theirsRef,
                         List<MovePreparation> preparations,
                         Map<String, String> oursSources, Map<String, String> theirsSources) {

        /** The shape before the panes existed: no whole-file sources collected. */
        public Result(String baseRef, String oursRef, String theirsRef,
                      List<MovePreparation> preparations) {
            this(baseRef, oursRef, theirsRef, preparations, Map.of(), Map.of());
        }
    }

    /** The manifest a preparation run wrote, read back at kickoff. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Manifest(String baseRef, String oursRef, String theirsRef,
                           List<MovePreparation> preparations,
                           Map<String, String> oursSources, Map<String, String> theirsSources) {

        /** The shape before the panes existed: a manifest without sources reads back empty. */
        public Manifest(String baseRef, String oursRef, String theirsRef,
                        List<MovePreparation> preparations) {
            this(baseRef, oursRef, theirsRef, preparations, Map.of(), Map.of());
        }

        /** A manifest written before the sources existed reads back empty maps, not null. */
        public Manifest {
            oursSources = oursSources == null ? Map.of() : oursSources;
            theirsSources = theirsSources == null ? Map.of() : theirsSources;
        }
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
            // The two files the move touches, once per path PER SIDE: ours at each destination and
            // theirs at each old home. Two maps, not one: the same path can be the old home of one
            // entry and the destination of another, and the panes must never read the wrong side's
            // text out of it. The review page shows the selected member undimmed inside the whole
            // file and everything else around it dimmed, so the member is read in its context
            // instead of as an island.
            Map<String, String> oursSources = new LinkedHashMap<>();
            Map<String, String> theirsSources = new LinkedHashMap<>();
            for (MoveMap.Move move : map.moves()) {
                String oursText = blob(repository, oursRef, move.to());
                if (oursText != null) {
                    oursSources.putIfAbsent(move.to(), oursText);
                }
                String theirsText = blob(repository, theirsRef, move.from());
                if (theirsText != null) {
                    theirsSources.putIfAbsent(move.from(), theirsText);
                }
            }
            return new Result(baseRef, oursRef, theirsRef, List.copyOf(preparations),
                oursSources, theirsSources);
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
        if (kind == Kind.ABSENT) {
            return unresolvable(move, "the merge base does not declare " + move.name()
                + " in " + move.from());
        }
        // The name a Java class carries twice (an overload, or a field sharing a method's name) is
        // rare but real: the map's signature is the disambiguator, and without one the entry stays
        // ambiguous with its candidates named, so the map can be completed instead of guessed.
        String signature = move.signature();
        List<Candidate> candidates = candidatesOf(baseSource, move.name());
        if (signature != null && !signature.isBlank()) {
            List<Candidate> matched = matchedBy(candidates, signature);
            if (matched.size() == 1) {
                kind = Kind.METHOD;
            } else {
                return withHistory(ambiguous(move, "the entry's signature " + signature + " matches "
                    + (matched.isEmpty() ? "none of the declarations " : "more than one declaration ")
                    + displayOf(candidates) + " in " + move.from(),
                    candidatesWithTexts(candidates, baseSource, theirsSource, oursSource,
                        move.name())),
                    historyOf(repository, baseRef, theirsRef, move, kind, signature, candidates));
            }
        } else if (kind == Kind.AMBIGUOUS) {
            return withHistory(ambiguous(move, "the name matches more than one declaration in " + move.from()
                + ": " + displayOf(candidates) + " - declare the entry's signature (the parameter "
                + "list as written, whitespace ignored) to pick one",
                candidatesWithTexts(candidates, baseSource, theirsSource, oursSource,
                    move.name())),
                historyOf(repository, baseRef, theirsRef, move, kind, signature, candidates));
        }
        Span baseMember = span(baseSource, move.name(), kind, signature);
        Span destMember = span(oursSource, move.name(), kind, signature);
        if (baseMember == null || destMember == null) {
            return unresolvable(move, "the declaration cannot be read as one member: "
                + (baseMember == null ? move.from() : move.to()));
        }
        Span theirsMember = theirsSource == null
            ? null
            : span(theirsSource, move.name(), kind, signature);
        // A side that no longer carries the member changed it by removing it, and the removal is a
        // change like any other: the whole base member is its diff against the empty side.
        List<String> theirsLines = theirsMember == null
            ? List.of()
            : theirsMember.lines();
        return withHistory(finish(move, baseMember, theirsLines, destMember, theirsMember,
            lineEndingOf(oursSource)),
            historyOf(repository, baseRef, theirsRef, move, kind, signature, null));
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
        Span destSource_ = new Span(lines(oursSource), "file", 0);
        return withHistory(finish(move, baseSource_, theirsSource_.lines(), destSource_, theirsSource_,
            lineEndingOf(oursSource)),
            historyOf(repository, baseRef, theirsRef, move, Kind.METHOD, null, null));
    }

    // ---------------------------------------------------------------- the shared placement

    /**
     * The other side's change as line ranges, applied onto the moved copy: the diff base to other
     * side, located in the destination window by window with the drift the move refactor allows.
     */
    private static MovePreparation finish(MoveMap.Move move, Span base, List<String> theirs,
                                          Span dest, Span theirsSpan, String destEol) {
        List<String> destLines = dest.lines();
        List<DiffRange> ranges;
        try {
            ranges = MyersDiff.diff(base.lines().size(), theirs.size(),
                (i, j) -> base.lines().get(i).equals(theirs.get(j)));
        } catch (DiffTooBigException tooBig) {
            return unresolvable(move, "the change to the moved content is too large to place: "
                + tooBig.getMessage());
        }
        // The member's window in each file it is read in, for the page's panes to dim everything
        // outside it: the destination as our side carries it, and the old home as the other side
        // carries it (null when the other side does not carry it - it removed the member). Taken
        // BEFORE the placement attempt: a change that does not locate still sits in a member the
        // panes can point at, and an entry whose placement failed is exactly the one whose window
        // the reviewer needs to see.
        Integer destLine = dest.declarationLine();
        Integer destCount = dest.lines().size();
        Integer srcLine = theirsSpan == null || theirsSpan.lines().isEmpty()
            ? null : theirsSpan.declarationLine();
        Integer srcCount = theirsSpan == null || theirsSpan.lines().isEmpty()
            ? null : theirsSpan.lines().size();
        // The base's own copy of the member text rides with it: the page's diffs read the other
        // side's change against the base inside the member, so the change is shown as what happens
        // to the moved method and not as a whole file's noise.
        String baseMemberText = base.lines().isEmpty() ? null : String.join("\n", base.lines());
        List<String> prepared = applyEdits(destLines, base.lines(), theirs, ranges);
        if (prepared == null) {
            // The line-wise window did not locate: before the entry is called unresolvable, the one
            // conflict structure can place - our side refactored the condition into named variables
            // while the other side added a term to it - is read as what it is.
            prepared = RefactoredConditionMerge.place(destLines, base.lines(), theirs);
        }
        if (prepared == null) {
            // The count travels even when placement failed: the other side DID change the moved
            // content (these are the ranges that would not locate), and the card's trap - accept
            // loses it unless the reviewer applies it by hand - keys on that fact. The windows
            // travel with it for the same reason.
            return new MovePreparation(move.kind(), move.name(), move.from(), move.to(),
                MovePreparation.Status.UNRESOLVABLE,
                "the other side's change does not locate in the moved copy at " + move.to(),
                ranges.size(), false, null, null, destLine, destCount, srcLine, srcCount,
                baseMemberText, move.signature());
        }
        boolean destDiffers = !destLines.equals(base.lines());
        // The other side's lines carry their own file's endings; the prepared text is written into
        // OUR moved code, so every line it carries is re-expressed in the destination's endings.
        String preparedText = prepared.equals(destLines) ? null : joinEol(prepared, destEol);
        String patch = prepared.equals(destLines) ? null : unifiedDiff(destLines, prepared, destEol);
        return new MovePreparation(move.kind(), move.name(), move.from(), move.to(),
            MovePreparation.Status.PREPARED, null, ranges.size(), destDiffers, preparedText, patch,
            destLine, destCount, srcLine, srcCount, baseMemberText, move.signature());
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
    private static Span span(String source, String name, Kind kind, String signature) {
        List<String> lines = lines(source);
        Pattern pattern = kind == Kind.FIELD ? FIELD_DECLARATION : METHOD_DECLARATION;
        Pattern named = pattern == METHOD_DECLARATION
            ? compileWith(METHOD_DECLARATION, name)
            : compileWith(FIELD_DECLARATION, name);
        int depth = 0;
        for (int i = 0; i < lines.size(); i++) {
            String trimmed = lines.get(i).trim();
            if (depth == MEMBER_DEPTH && !trimmed.startsWith("//")
                && named.matcher(trimmed).find()) {
                // A declared signature picks one of the name's declarations: a candidate whose
                // parameter list is not the declared one is not the member, however much its
                // line looks like it.
                if (kind != Kind.FIELD && signature != null && !signature.isBlank()) {
                    String params = paramsTextFrom(lines, i);
                    if (params == null
                        || !paramsInner(params).replaceAll("\\s+", "")
                            .equals(signature.replaceAll("\\s+", ""))) {
                        depth += braceDelta(lines.get(i));
                        continue;
                    }
                }
                return spanFrom(lines, i, kind);
            }
            depth += braceDelta(lines.get(i));
        }
        return null;
    }

    /**
     * One member's text starting at its declaration line: for a field the lines its statement ends
     * on, for a method the body it closes (brace depth back to member depth). The body opens
     * whenever its first brace appears - on the declaration line, or on a later line when the
     * parameter list spans more than one.
     */
    private static Span spanFrom(List<String> lines, int start, Kind kind) {
        int depth = 0;
        boolean opened = false;
        for (int i = start; i < lines.size(); i++) {
            depth += braceDelta(lines.get(i));
            // The body opens whenever its first brace appears - on the declaration line, or on a
            // later line when the parameter list spans more than one. Depth is relative here: the
            // declaration line's own brace is the first one, so any depth above zero is the body.
            if (depth > 0) {
                opened = true;
            }
            if (kind == Kind.FIELD) {
                if (endsWithStatement(lines.get(i))) {
                    return new Span(lines.subList(start, i + 1), "field", start);
                }
            } else if (opened && depth == 0) {
                return new Span(lines.subList(start, i + 1), "method", start);
            }
        }
        return null;
    }

    /**
     * The ambiguous name's candidates carrying the text: for each declaration the name matched in
     * the base, the base's copy of it and the other side's copy of the SAME declaration (matched
     * by display form), so the incoming change is readable per candidate even when the entry
     * resolves to no single member.
     */
    private static List<MovePreparation.Candidate> candidatesWithTexts(
            List<Candidate> candidates, String baseSource, String theirsSource,
            String oursSource, String name) {
        List<String> baseLines = lines(baseSource);
        List<Candidate> theirsCandidates = theirsSource == null
            ? List.of()
            : candidatesOf(theirsSource, name);
        // Our side's copy at the destination, matched by the same display form: the move's product
        // per candidate, and the place a ported change would land.
        List<Candidate> destCandidates = oursSource == null
            ? List.of()
            : candidatesOf(oursSource, name);
        List<MovePreparation.Candidate> out = new ArrayList<>();
        for (Candidate candidate : candidates) {
            Kind kind = candidate.method() ? Kind.METHOD : Kind.FIELD;
            Span baseSpan = spanFrom(baseLines, candidate.line(), kind);
            String baseMember = baseSpan == null ? null : String.join("\n", baseSpan.lines());
            String theirsMember = null;
            Span theirsSpan = null;
            for (Candidate other : theirsCandidates) {
                if (other.display().equals(candidate.display())) {
                    theirsSpan = spanFrom(lines(theirsSource), other.line(), kind);
                    theirsMember = theirsSpan == null ? null : String.join("\n", theirsSpan.lines());
                    break;
                }
            }
            Span destSpan = spanOf(destCandidates, candidate.display(), kind, oursSource);
            String destMember = destSpan == null ? null : String.join("\n", destSpan.lines());
            out.add(new MovePreparation.Candidate(candidate.display(), baseMember, theirsMember,
                rangeCount(baseSpan, theirsSpan), destMember, rangeCount(baseSpan, destSpan),
                destSpan == null ? null : destSpan.declarationLine(),
                destSpan == null ? null : destSpan.lines().size()));
        }
        return out;
    }

    /** How many line ranges the other side changed inside one candidate: measured, never assumed. */
    private static int rangeCount(Span base, Span theirs) {
        List<String> left = base == null ? List.of() : base.lines();
        List<String> right = theirs == null ? List.of() : theirs.lines();
        try {
            return MyersDiff.diff(left.size(), right.size(),
                (i, j) -> left.get(i).equals(right.get(j))).size();
        } catch (DiffTooBigException tooBig) {
            // Too large to table: at least one change exists, the count stops being a count.
            return 1;
        }
    }

    // ---------------------------------------------------------------- their side's history

    /**
     * The commit cap for the history: a member rewritten a hundred times reads as noise, not as a
     * story. The newest forty commits that touched the path are walked; the ones that changed the
     * member are the history, newest first.
     */
    private static final int HISTORY_COMMIT_LIMIT = 40;

    /**
     * The entry's copy of a preparation: the same facts plus the history walk, which needs the
     * repository and the refs and so is taken by the caller and attached here.
     */
    private static MovePreparation withHistory(MovePreparation preparation,
                                               List<MovePreparation.TheirsCommit> history) {
        return new MovePreparation(preparation.kind(), preparation.name(), preparation.from(),
            preparation.to(), preparation.status(), preparation.reason(),
            preparation.theirChangeRanges(), preparation.destDiffersFromBase(),
            preparation.preparedDest(), preparation.patch(), preparation.destLine(),
            preparation.destLines(), preparation.srcLine(), preparation.srcLines(),
            preparation.baseMember(), preparation.signature(), preparation.candidates(), history);
    }

    /**
     * The commits on the other side, between the merge base and their branch, that changed this
     * member - newest first, capped. A commit qualifies when the member's window (or, for an
     * ambiguous name, any declaration the name matches) differs between the commit and its parent.
     * The walk is evidence, never a failure: a tree that will not walk yields an empty history and
     * the entry's own facts stand.
     */
    private static List<MovePreparation.TheirsCommit> historyOf(Repository repository,
            String baseRef, String theirsRef, MoveMap.Move move, Kind kind, String signature,
            List<Candidate> candidates) {
        List<MovePreparation.TheirsCommit> out = new ArrayList<>();
        try (RevWalk walk = new RevWalk(repository)) {
            RevCommit base = walk.parseCommit(repository.resolve(baseRef));
            RevCommit theirs = walk.parseCommit(repository.resolve(theirsRef));
            walk.markStart(theirs);
            walk.markUninteresting(base);
            int seen = 0;
            for (RevCommit commit : walk) {
                // Merge commits repeat what their ancestors already did: a change appears in the
                // commit that made it, so the history walks the steps and not the merges.
                if (commit.getParentCount() > 1) {
                    continue;
                }
                if (seen++ >= HISTORY_COMMIT_LIMIT) {
                    break;
                }
                String here = blob(repository, commit.getName(), move.from());
                RevCommit parent = commit.getParentCount() > 0
                    ? commit.getParent(0)
                    : null;
                String before = parent == null
                    ? null
                    : blob(repository, parent.getName(), move.from());
                List<MovePreparation.MemberChange> changes =
                    windowChanges(move, kind, signature, candidates, before, here);
                if (changes.isEmpty()) {
                    continue;
                }
                out.add(new MovePreparation.TheirsCommit(commit.getName(),
                    commit.getShortMessage(),
                    Instant.ofEpochSecond(commit.getCommitTime()).toString(), changes));
            }
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
        return out;
    }

    /** One commit's change inside each window the entry reads: the member, or each candidate. */
    private static List<MovePreparation.MemberChange> windowChanges(MoveMap.Move move, Kind kind,
            String signature, List<Candidate> candidates, String before, String here) {
        List<MovePreparation.MemberChange> out = new ArrayList<>();
        if ("file".equals(move.kind())) {
            MovePreparation.MemberChange change = changeOf(null, lines(before == null ? "" : before),
                lines(here == null ? "" : here));
            if (change.added() > 0 || change.removed() > 0) {
                out.add(change);
            }
            return out;
        }
        if (candidates != null) {
            List<Candidate> beforeCandidates = before == null
                ? List.of()
                : candidatesOf(before, move.name());
            List<Candidate> hereCandidates = here == null
                ? List.of()
                : candidatesOf(here, move.name());
            for (Candidate candidate : candidates) {
                Kind windowKind = candidate.method() ? Kind.METHOD : Kind.FIELD;
                Span beforeSpan = spanOf(beforeCandidates, candidate.display(), windowKind, before);
                Span hereSpan = spanOf(hereCandidates, candidate.display(), windowKind, here);
                MovePreparation.MemberChange change = changeOf(candidate.display(),
                    beforeSpan == null ? List.of() : beforeSpan.lines(),
                    hereSpan == null ? List.of() : hereSpan.lines());
                // A commit records only the windows it changed: a declaration left alone is not
                // part of this commit's story.
                if (change.added() > 0 || change.removed() > 0) {
                    out.add(change);
                }
            }
            return out;
        }
        Span beforeSpan = before == null ? null : span(before, move.name(), kind, signature);
        Span hereSpan = here == null ? null : span(here, move.name(), kind, signature);
        MovePreparation.MemberChange change = changeOf(move.name(),
            beforeSpan == null ? List.of() : beforeSpan.lines(),
            hereSpan == null ? List.of() : hereSpan.lines());
        if (change.added() > 0 || change.removed() > 0) {
            out.add(change);
        }
        return out;
    }

    /** One declaration's window in a source, by its display form. */
    private static Span spanOf(List<Candidate> candidates, String display, Kind kind, String source) {
        for (Candidate candidate : candidates) {
            if (candidate.display().equals(display)) {
                return spanFrom(lines(source), candidate.line(), kind);
            }
        }
        return null;
    }

    /** One window's change as counts plus line ops; {@code null} ops when too large to table. */
    private static MovePreparation.MemberChange changeOf(String display, List<String> before,
                                                         List<String> here) {
        List<MovePreparation.LineOp> ops = diffOps(before, here);
        int added = 0;
        int removed = 0;
        if (ops == null) {
            added = here.size();
            removed = before.size();
        } else {
            for (MovePreparation.LineOp op : ops) {
                if ("add".equals(op.t())) {
                    added++;
                } else if ("del".equals(op.t())) {
                    removed++;
                }
            }
        }
        return new MovePreparation.MemberChange(display, added, removed, ops);
    }

    /** The line ops between two window readings, the page's diff shape: same, del, add. */
    private static List<MovePreparation.LineOp> diffOps(List<String> a, List<String> b) {
        List<DiffRange> ranges;
        try {
            ranges = MyersDiff.diff(a.size(), b.size(),
                (i, j) -> a.get(i).equals(b.get(j)));
        } catch (DiffTooBigException tooBig) {
            return null;
        }
        List<MovePreparation.LineOp> ops = new ArrayList<>();
        int ai = 0;
        int bi = 0;
        for (DiffRange range : ranges) {
            while (ai < range.start1()) {
                ops.add(new MovePreparation.LineOp("same", ai, bi, a.get(ai)));
                ai++;
                bi++;
            }
            for (int i = range.start1(); i < range.end1(); i++) {
                ops.add(new MovePreparation.LineOp("del", i, null, a.get(i)));
            }
            for (int j = range.start2(); j < range.end2(); j++) {
                ops.add(new MovePreparation.LineOp("add", null, j, b.get(j)));
            }
            ai = range.end1();
            bi = range.end2();
        }
        while (ai < a.size()) {
            ops.add(new MovePreparation.LineOp("same", ai, bi, a.get(ai)));
            ai++;
            bi++;
        }
        return ops;
    }

    /**
     * Every declaration the name matches at class-body depth, as a human would read it: a method by
     * its signature - the parameter list as written, parentheses balanced across the lines the list
     * spans - a field by its name alone. The declared signature compares against this text with
     * whitespace ignored, because the map is authored by hand and the source is what it matches.
     */
    private static List<Candidate> candidatesOf(String source, String name) {
        List<String> lines = lines(source);
        Pattern namedMethod = compileWith(METHOD_DECLARATION, name);
        Pattern namedField = compileWith(FIELD_DECLARATION, name);
        List<Candidate> out = new ArrayList<>();
        int depth = 0;
        for (int i = 0; i < lines.size(); i++) {
            String trimmed = lines.get(i).trim();
            boolean atMemberDepth = depth == MEMBER_DEPTH && !trimmed.startsWith("//");
            if (atMemberDepth && namedMethod.matcher(trimmed).find()) {
                String params = paramsTextFrom(lines, i);
                out.add(new Candidate(name + params, params, true, i));
            } else if (atMemberDepth && namedField.matcher(trimmed).find()) {
                out.add(new Candidate(name, null, false, i));
            }
            depth += braceDelta(lines.get(i));
        }
        return out;
    }

    /** The candidates a declared signature picks: methods whose parameter list equals it. */
    private static List<Candidate> matchedBy(List<Candidate> candidates, String signature) {
        String want = signature.replaceAll("\\s+", "");
        return candidates.stream()
            .filter((candidate) -> candidate.method() && candidate.params() != null
                && paramsInner(candidate.params()).replaceAll("\\s+", "").equals(want))
            .toList();
    }

    /** The parameter list between its parentheses: the declared signature names the list, not the wrapper. */
    private static String paramsInner(String params) {
        return params.length() >= 2 && params.startsWith("(") && params.endsWith(")")
            ? params.substring(1, params.length() - 1)
            : params;
    }

    /** The candidates as one readable list, for an entry's reason. */
    private static String displayOf(List<Candidate> candidates) {
        return candidates.stream().map(Candidate::display).collect(java.util.stream.Collectors.joining(", "));
    }

    /**
     * The parameter list text of the declaration starting at {@code start}: from its opening
     * parenthesis to the matching close, across the lines the list spans, ignoring parentheses
     * inside string and character literals. {@code null} when the list never balances.
     */
    private static String paramsTextFrom(List<String> lines, int start) {
        int opening = lines.get(start).indexOf('(');
        if (opening < 0) {
            return null;
        }
        int depth = 0;
        boolean inString = false;
        boolean inChar = false;
        StringBuilder text = new StringBuilder();
        for (int i = start; i < lines.size(); i++) {
            String raw = lines.get(i);
            for (int c = i == start ? opening : 0; c < raw.length(); c++) {
                char ch = raw.charAt(c);
                if (inString || inChar) {
                    text.append(ch);
                    if (ch == '\\') {
                        c++;
                        if (c < raw.length()) {
                            text.append(raw.charAt(c));
                        }
                        continue;
                    }
                    if ((inString && ch == '"') || (inChar && ch == '\'')) {
                        inString = false;
                        inChar = false;
                    }
                    continue;
                }
                if (ch == '"') {
                    inString = true;
                } else if (ch == '\'') {
                    inChar = true;
                } else if (ch == '(') {
                    depth++;
                } else if (ch == ')') {
                    depth--;
                }
                text.append(ch);
                if (depth == 0) {
                    return text.toString();
                }
            }
        }
        return null;
    }

    /** One declaration a name matches at member depth: its display form, its parameter text, and
     *  the line its declaration starts on. */
    private record Candidate(String display, String params, boolean method, int line) {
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

    // ---------------------------------------------------------------- the apply pass

    /**
     * The apply pass's one write: the prepared destination content replaces the window the prep run
     * located in the destination file <em>as it stands in the working tree</em> - the member's
     * declaration re-parsed there (the tree may have moved since the preparation), or the whole
     * file for a file entry. The patch is for the human reviewer to read; the write splices the
     * prepared text, which is the same content the patch describes.
     *
     * <p>Returns {@code null} when the write happened, or the refusal's reason: a window that no
     * longer locates, a destination that left the tree, an entry that prepared nothing different.
     * Refusal is data, never a crash - {@link MoveApplyTool} lists it and applies the rest, the
     * posture the whole preparation pass already holds for a claim the trees contradict.</p>
     */
    public static String applyEntry(Path repoRoot, MovePreparation preparation) throws IOException {
        if (preparation == null) {
            return "the manifest carries no such entry";
        }
        if (preparation.preparedDest() == null) {
            return "the preparation placed nothing different at the destination";
        }
        Path file = repoRoot.resolve(preparation.to());
        if (!Files.isRegularFile(file)) {
            return "the destination " + preparation.to() + " is not in the working tree";
        }
        String source = Files.readString(file, StandardCharsets.UTF_8);
        // The working tree's own endings: the prepared text is spliced into THIS file, so the
        // write re-expresses every line - prepared or not - in what the file already uses.
        String fileEol = lineEndingOf(source);
        List<String> fileLines = lines(source);
        int start;
        int end;
        if ("file".equals(preparation.kind())) {
            start = 0;
            end = fileLines.size();
        } else {
            if (preparation.name() == null) {
                return "a member entry carries no name";
            }
            Kind kind = kindOf(source, preparation.name());
            String signature = preparation.signature();
            if (signature != null && !signature.isBlank()) {
                // The apply pass re-locates the member with the signature the preparation read it
                // with: the tree may carry another declaration of the name since, and the write
                // must land on the declaration that was prepared.
                if (matchedBy(candidatesOf(source, preparation.name()), signature).size() == 1) {
                    kind = Kind.METHOD;
                } else {
                    return "the entry's signature " + signature + " no longer reads as one "
                        + "declaration in " + preparation.to();
                }
            }
            if (kind != Kind.METHOD && kind != Kind.FIELD) {
                return "the name no longer reads as one member declaration in " + preparation.to();
            }
            Span window = span(source, preparation.name(), kind, signature);
            if (window == null) {
                return "the member does not locate in " + preparation.to()
                    + " as it stands in the working tree";
            }
            start = window.declarationLine();
            end = start + window.lines().size();
        }
        List<String> preparedLines = lines(preparation.preparedDest());
        List<String> merged = new ArrayList<>(fileLines.subList(0, start));
        merged.addAll(preparedLines);
        merged.addAll(fileLines.subList(end, fileLines.size()));
        // The split/join round trip carries the file's own trailing newline: lines() keeps the
        // empty final element of a newline-terminated source, so the join re-emits it exactly,
        // in the file's own endings.
        Files.writeString(file, joinEol(merged, fileEol), StandardCharsets.UTF_8);
        return null;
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
            // The member's window in each file it is read in: the page's panes dim everything
            // outside it, so the member is read in its file's context. Null when unknown.
            entry.put("destLine", preparation.destLine());
            entry.put("destLines", preparation.destLines());
            entry.put("srcLine", preparation.srcLine());
            entry.put("srcLines", preparation.srcLines());
            // The base's own copy of the member: the page's diffs read the other side's change
            // against it inside the member.
            entry.put("baseMember", preparation.baseMember());
            // The signature the map declared and the preparation matched on: the apply pass
            // re-locates the member with it. Null when the entry declared none.
            entry.put("signature", preparation.signature());
            // The candidates an ambiguous name matched, each carrying the two sides' copies of
            // that declaration: the incoming change is readable per candidate.
            entry.put("candidates", preparation.candidates());
            // The commits on their side that changed it, newest first: a change arrived in steps
            // reads as steps. Empty when no commit touched it - itself the answer.
            entry.put("theirsHistory", preparation.theirsHistory());
            entries.add(entry);
        }
        manifest.put("preparations", entries);
        // Per side, once per path: the panes read ours at a destination and theirs at an old
        // home, and the same path can be both for different entries.
        manifest.put("oursSources", result.oursSources());
        manifest.put("theirsSources", result.theirsSources());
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
        return unresolvable(move, reason, 0);
    }

    /**
     * An unplaced entry carrying the count of the other side's changes inside it: {@code 0} when
     * the failure happened before the diff was taken (nothing known), or the range count when the
     * diff was taken and placement is what failed - the card's trap needs that number.
     */
    private static MovePreparation unresolvable(MoveMap.Move move, String reason,
                                                int theirChangeRanges) {
        return new MovePreparation(move.kind(), move.name(), move.from(), move.to(),
            MovePreparation.Status.UNRESOLVABLE, reason, theirChangeRanges, false, null, null,
            null, null, null, null, null, move.signature());
    }

    private static MovePreparation ambiguous(MoveMap.Move move, String reason) {
        return new MovePreparation(move.kind(), move.name(), move.from(), move.to(),
            MovePreparation.Status.AMBIGUOUS, reason, 0, false, null, null,
            null, null, null, null, null, move.signature(), null, null);
    }

    /** An ambiguous entry carrying its candidates' text: the incoming change stays readable. */
    private static MovePreparation ambiguous(MoveMap.Move move, String reason,
                                             List<MovePreparation.Candidate> candidates) {
        // The entry's range count is the sum over its candidates: the other side changed SOMETHING
        // inside the name, and which declaration carried it is the map's question, not a guess.
        int ranges = candidates.stream()
            .mapToInt(MovePreparation.Candidate::theirChangeRanges)
            .sum();
        return new MovePreparation(move.kind(), move.name(), move.from(), move.to(),
            MovePreparation.Status.AMBIGUOUS, reason, ranges, false, null, null,
            null, null, null, null, null, move.signature(), candidates, null);
    }

    /**
     * The content's lines WITHOUT their terminators: the preparation compares and diffs lines,
     * and a line whose terminator is part of its text would make the same line differ between a
     * CRLF file and an LF one. The endings travel separately ({@link #lineEndingOf}) and are
     * re-applied where content is written back.
     */
    private static List<String> lines(String content) {
        if (content == null) {
            return List.of();
        }
        return List.of(content.split("\r?\n", -1));
    }

    /** The endings a text uses: the first CRLF in the text decides, an LF text is LF. */
    private static String lineEndingOf(String content) {
        return content != null && content.contains("\r\n") ? "\r\n" : "\n";
    }

    /** The lines joined in the given endings; a trailing empty line re-emits the final break. */
    private static String joinEol(List<String> lines, String eol) {
        return String.join(eol, lines);
    }

    /**
     * A unified diff from {@code oldLines} to {@code newLines}, three lines of context: the patch
     * a human reviews and applies at kickoff.
     */
    private static String unifiedDiff(List<String> oldLines, List<String> newLines, String eol) {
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
                .append(" @@").append(eol);
            for (int i = oldStart; i < hunk[0]; i++) {
                patch.append(' ').append(oldLines.get(i)).append(eol);
            }
            for (int i = hunk[0]; i < hunk[2]; i++) {
                patch.append('-').append(oldLines.get(i)).append(eol);
            }
            int addedLength = hunk[3] - hunk[1];
            for (int i = hunk[1]; i < hunk[1] + addedLength; i++) {
                patch.append('+').append(newLines.get(i)).append(eol);
            }
            for (int i = hunk[2]; i < Math.min(oldLines.size(), hunk[2] + context); i++) {
                patch.append(' ').append(oldLines.get(i)).append(eol);
            }
        }
        return patch.toString();
    }

    private MovePreparer() {
    }
}
