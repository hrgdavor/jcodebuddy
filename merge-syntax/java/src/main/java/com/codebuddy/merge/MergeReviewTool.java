package com.codebuddy.merge;

import org.eclipse.jgit.dircache.DirCache;
import org.eclipse.jgit.dircache.DirCacheEntry;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectLoader;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.treewalk.TreeWalk;

import com.codebuddy.merge.jetbrains.text.ComparisonPolicy;
import com.codebuddy.merge.jetbrains.text.DiffRange;
import com.codebuddy.merge.jetbrains.text.DiffTooBigException;
import com.codebuddy.merge.jetbrains.text.MyersDiff;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Reviews a whole repository folder: the paths a merge left conflicted come from the repository's own
 * index, every one of them is analyzed by the same per-file pipeline {@link MergeFileTool} runs, and the
 * per-file reports leave as <b>one</b> combined report — the shape the review page renders.
 *
 * <p>Why a folder and not a file: a mid-merge repository carries its conflicts in several files at once
 * (observed 2026-12-24 on a real merge: five), and reviewing them meant naming each file on the command
 * line and combining the reports by hand afterwards. This tool is that loop, once, in one JVM: the scan
 * reads the index through JGit as a library — never a subprocess, like {@link RepositoryProbe} and
 * {@link MergeWorkflow} — so it works wherever JGit works, and the conflicted set is the repository's own
 * answer rather than a list somebody typed.
 *
 * <p>It is a <b>review</b>, never a repair: fixtures are off, nothing is written back to the repository,
 * and the combined report is the only artifact. The exit status says whether work remains
 * ({@link MergeBatch.Summary#exitCode()}), so a CI job or a caller can tell "reviewed and clean" from
 * "reviewed and a human is needed" without reading the report.
 *
 * <pre>
 * usage: MergeReviewTool [--repo &lt;folder&gt;] [--file &lt;path&gt;] [--classpath-file &lt;file&gt;] [--report &lt;out.json&gt;]
 *
 *   --repo &lt;folder&gt;          the repository folder to review; conflicted paths come from its index.
 *                            Defaults to the classpath file's own directory when not given: a lock is
 *                            written into the module it classifies, so the file alone names the folder.
 *   --file &lt;path&gt;            analyze one conflicted file instead of the folder's whole conflicted set:
 *                            the same per-file pipeline, the same classpath rule, and the analysis printed
 *                            in the CLI. The file must sit inside the repository folder.
 *   --classpath-file &lt;file&gt;  a file of classpath entries, one per line or separated on one line by the
 *                            platform's path separator; {@code #} starts a comment. An entry is a path —
 *                            absolute, or relative to the file's directory and then to the repository root —
 *                            or a Maven coordinate {@code group:artifact:version}, located in the local
 *                            {@code ~/.m2/repository}. Each entry must exist, like the single-file tool's
 *                            {@code --classpath}.
 *   --report &lt;out.json&gt;      the combined report to write
 *                            (default: &lt;repo&gt;/.jcodebuddy/reports/merge-report.json)
 *
 * exit status: 0 when nothing is left for a human, 1 when review or manual work remains,
 *              2 for a usage or input error (folder is not a repository, classpath entry missing, ...).
 * </pre>
 */
public final class MergeReviewTool {

    /**
     * What a classpath file yielded: the entries that exist, in file order, and one line per entry that does
     * not, naming it and the places that were looked in. A missing entry is a reported skip and never a
     * refusal of the whole file: a committed lock carries platform-native jars that cannot exist on this
     * machine (observed 2026-12-24: netty's macos/epoll/kqueue natives in a lock read on Windows), and
     * refusing the review for an entry that was never usable here throws away the review. The skip is
     * printed by name, so the weakening is never silent.
     */
    public record Classpath(List<Path> entries, List<String> skipped) {
        public Classpath {
            entries = List.copyOf(entries);
            skipped = List.copyOf(skipped);
        }
    }

    /**
     * What one review did, for a caller that wants the facts rather than the console.
     *
     * @param examined  the conflicted paths that were analyzed, in index order
     * @param skipped   conflicted paths with nothing to analyze, each with the reason
     * @param skippedClasspath  the classpath entries that do not exist on this machine, each with the reason
     * @param reportPath the combined report that was written
     * @param summary   the run's aggregate counts, in {@link MergeBatch.Summary#describe()}'s words
     */
    public record Outcome(int exitCode, List<String> examined, List<String> skipped,
                          List<String> skippedClasspath, Path reportPath, String summary) {

        public Outcome {
            examined = List.copyOf(examined);
            skipped = List.copyOf(skipped);
            skippedClasspath = List.copyOf(skippedClasspath);
        }
    }

    private MergeReviewTool() {
    }

    public static void main(String[] args) {
        Path repo = null;
        Path file = null;
        Path classpathFile = null;
        Path reportOut = null;
        List<String> generated = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--repo" -> {
                    if (++i >= args.length) {
                        usage(System.err);
                        System.exit(2);
                    }
                    repo = Path.of(args[i]);
                }
                case "--file" -> {
                    if (++i >= args.length) {
                        usage(System.err);
                        System.exit(2);
                    }
                    file = Path.of(args[i]);
                }
                case "--classpath-file" -> {
                    if (++i >= args.length) {
                        usage(System.err);
                        System.exit(2);
                    }
                    classpathFile = Path.of(args[i]);
                }
                case "--report" -> {
                    if (++i >= args.length) {
                        usage(System.err);
                        System.exit(2);
                    }
                    reportOut = Path.of(args[i]);
                }
                case "--generated" -> {
                    if (++i >= args.length) {
                        usage(System.err);
                        System.exit(2);
                    }
                    generated.add(args[i]);
                }
                default -> {
                    System.err.println("unknown argument: " + args[i]);
                    usage(System.err);
                    System.exit(2);
                }
            }
        }
        repo = defaultRepo(repo, classpathFile);
        if (repo == null) {
            usage(System.err);
            System.exit(2);
        }
        try {
            if (file != null) {
                SingleReview single = reviewOne(repo, file, classpathFile);
                printAnalysis(single, System.out);
                System.exit(single.report() == null ? 0
                    : MergeBatch.of(List.of(single.report()), true).summarize().exitCode());
                return;
            }
            Outcome outcome = review(repo, classpathFile,
                reportOut == null ? defaultReportFor(repo) : reportOut, generated);
            for (String examined : outcome.examined()) {
                System.out.println("examined  " + examined);
            }
            for (String skipped : outcome.skipped()) {
                System.out.println("skipped   " + skipped);
            }
            for (String skippedEntry : outcome.skippedClasspath()) {
                System.out.println("skipped classpath  " + skippedEntry);
            }
            System.out.println(outcome.summary());
            System.out.println("report written to " + outcome.reportPath()
                + " - render it with merge-syntax/java/review");
            System.exit(outcome.exitCode());
        } catch (IllegalArgumentException | IOException failure) {
            System.err.println(failure.getMessage());
            System.exit(2);
        }
    }

    /**
     * Review every git-conflicted path of {@code repo} into one combined report at {@code reportOut}.
     *
     * @throws IllegalArgumentException when the folder is not a repository, a classpath entry is missing,
     *                                  or the report cannot be placed
     */
    public static Outcome review(Path repo, Path classpathFile, Path reportOut) throws IOException {
        return review(repo, classpathFile, reportOut, List.of());
    }

    /**
     * Review every git-conflicted path of {@code repo} into one combined report at {@code reportOut},
     * marking which files are GENERATED and which are COMPARE-ONLY: the repository's own
     * {@code merge-config.json} declares folder sets and their handling ({@link MergeConfig}), and
     * {@code generatedPrefixes} — the ad-hoc {@code --generated} flags — join its rebuild prefixes.
     * A generated file carries {@code "generated": true} and is counted in the summary's
     * {@code generatedFiles}; a compare-only file carries {@code "compareOnly": true} and
     * {@code compareOnlyFiles}. Generated output is rebuilt after the merge rather than merged (the
     * ask of 2026-12-28); compare-only files stay visible for review and are never merged or applied.
     * The declarations change no fact of the run: conflicts, resolutions, the guard and the exit code
     * are exactly what they would be without them; only the marking and the tally differ, so a
     * renderer can keep those files out of the human-decision work.
     */
    public static Outcome review(Path repo, Path classpathFile, Path reportOut,
                                 List<String> generatedPrefixes) throws IOException {
        if (repo == null || !Files.isDirectory(repo)) {
            throw new IllegalArgumentException("the folder does not exist: " + repo);
        }
        Path root;
        List<String> conflicted;
        Map<String, ObjectId> headBlobs;
        String branchName;
        try (Repository repository = openRepository(repo)) {
            if (repository.getWorkTree() == null) {
                throw new IllegalArgumentException("the repository is bare: there is no working tree to review");
            }
            root = repository.getWorkTree().toPath().toAbsolutePath().normalize();
            conflicted = conflictedPaths(repository);
            headBlobs = headBlobIds(repository);
            branchName = branchName(repository);
        // The classpath is parsed once the repository root is known: a relative entry may name a submodule
        // dependency relative to the root — the shape the lock generator writes — not only relative to the
        // classpath file itself.
        Classpath classpath = classpathFile == null
            ? new Classpath(List.of(), List.of())
            : parseClasspathFile(classpathFile, root);
        // The repository's own config is read BEFORE the analysis loop: its structure scripts
        // (merge-config.json's "scripts" section) answer the conflicts of the files they declare
        // as proposals during the run — the marking below only reads the same config's folder sets.
        // A config that cannot be read refuses the review by name (usage error), never silently
        // degrades to "no sets, no scripts".
        MergeConfig config = MergeConfig.load(root);
        List<MergeConflictResolver.MergeReport> reports = new ArrayList<>();
        List<String> examined = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (String relative : conflicted) {
            Path worktreeFile = root.resolve(relative);
            if (!Files.isRegularFile(worktreeFile)) {
                skipped.add(relative + " (no working-tree file)");
                continue;
            }
            MergeFileTool.Result result = analyzeOne(worktreeFile, root, classpath,
                scriptProposerFor(root, relative, config));
            if (result.report() != null) {
                examined.add(relative);
                // A conflicted file's changes are HEAD against the ours-side reconstruction: what git
                // merged silently around the block, with no marker noise in it.
                MergeConflictResolver.MergeReport report = result.report();
                String ours = report.getWholeSources().ours();
                if (ours != null && !headBlobs.isEmpty()) {
                    String head = blobText(repository, headBlobs.get(report.getFilePath()));
                    report = report.withChanges(lineChanges(head == null ? "" : head, ours));
                }
                reports.add(report);
            } else {
                skipped.add(relative + " (no markers in the working tree)");
            }
        }

        // Every other file the merge touched: the index's clean entries against HEAD. Git resolved
        // these alone, and the reviewer still has to be able to see what it resolved — a review that
        // listed only the conflicted paths hid the merge's whole clean half (asked for 2026-12-24).
        // A repository without a commit has no baseline, so nothing is compared and nothing is listed.
        if (!headBlobs.isEmpty()) {
            Map<String, ObjectId> staged = stagedBlobIds(repository);
            Set<String> paths = new TreeSet<>();
            paths.addAll(headBlobs.keySet());
            paths.addAll(staged.keySet());
            Set<String> conflictedSet = new TreeSet<>(conflicted);
            for (String path : paths) {
                if (conflictedSet.contains(path)) {
                    continue;
                }
                ObjectId headId = headBlobs.get(path);
                ObjectId stagedId = staged.get(path);
                if (Objects.equals(headId, stagedId)) {
                    continue;
                }
                String headText = blobText(repository, headId);
                String resultText = blobText(repository, stagedId);
                if (headText == null) {
                    headText = "";
                }
                if (resultText == null) {
                    resultText = "";
                }
                if (headText.indexOf('\0') >= 0 || resultText.indexOf('\0') >= 0) {
                    continue; // binary: line ranges over bytes would be a lie
                }
                reports.add(new MergeConflictResolver.MergeReport(path, List.of(), List.of(),
                    branchName, List.of(), ComparisonPolicy.DEFAULT, List.of(),
                    // The clean half gets whole sources too: the review page shows ONE editor set per
                    // file stretching across the view, and it needs the full text of both sides to dim
                    // everything outside the selected change. Ours is HEAD's version, theirs the merge's.
                    new MergeConflictResolver.MergeReport.WholeSources(headText, resultText, null))
                    .withChanges(lineChanges(headText, resultText)));
            }
        }
        reports.sort(java.util.Comparator.comparing(MergeConflictResolver.MergeReport::getFilePath));
        enrichParamAddCallSites(root, reports);
        MergeBatch.Summary summary = MergeBatch.of(reports, true).summarize();
        // The config was loaded before the analysis loop (its structure scripts run during it);
        // the folder-set marking reads the same object here. The ad-hoc --generated prefixes JOIN
        // the config's rebuild prefixes — both mean "regenerate after the merge" — while the
        // config's compare-only prefixes mark on their own: there is no CLI flag for them, because
        // they are a declared choice, not an ad-hoc one.
        List<String> allGenerated = new ArrayList<>(config.prefixesFor(MergeConfig.HANDLING_REBUILD));
        allGenerated.addAll(generatedPrefixes);
        List<String> compareOnlyPrefixes = config.prefixesFor(MergeConfig.HANDLING_COMPARE_ONLY);
        // The marking is computed over every examined path — the conflicted set AND the merge's
        // clean half — because the lists are "which of the merge's files live under a declared
        // prefix", whatever their conflict state. A file matching both is generated: rebuild is
        // the more specific work, and MergeConfig forbids a prefix being claimed by two sets.
        java.util.Set<String> generatedPaths = new java.util.TreeSet<>();
        java.util.Set<String> compareOnlyPaths = new java.util.TreeSet<>();
        for (MergeConflictResolver.MergeReport report : reports) {
            if (isGenerated(report.getFilePath(), allGenerated)) {
                generatedPaths.add(report.getFilePath());
            } else if (isGenerated(report.getFilePath(), compareOnlyPrefixes)) {
                compareOnlyPaths.add(report.getFilePath());
            }
        }
        // The auto-merge guard's verdicts, file by file: when our tooling changed lines git merged
        // on its own, the reviewer hears it before the report is even written — the exit code says
        // "tooling failure", and this says WHICH file and WHICH lines.
        for (MergeConflictResolver.MergeReport report : reports) {
            AutoMergeGuard.Result guard = report.getAutoMergeGuard();
            if (guard.checked() && !guard.clean()) {
                System.err.println("auto-merge guard: " + report.getFilePath()
                    + " - " + guard.violationCount() + " violation(s):");
                for (AutoMergeGuard.Violation violation : guard.violations()) {
                    System.err.println("  " + violation);
                }
            }
        }
        if (reportOut.getParent() != null) {
            Files.createDirectories(reportOut.getParent());
        }
        // The moves view reads the preparation manifest THROUGH the report: best-effort, because
        // a repository where no preparation run happened is the honest absence (the key is left
        // out) rather than a failure of this analysis. An unreadable manifest is named, not fatal.
        MovePreparer.Manifest movePrep = null;
        try {
            MovePreparer.Manifest loaded = MovePreparer.loadManifest(root);
            if (loaded.preparations() != null && !loaded.preparations().isEmpty()) {
                movePrep = loaded;
            }
        } catch (IOException e) {
            System.err.println("merge-prep manifest unreadable, the report will carry no move data: "
                + e.getMessage());
        }
        MergeReportWriter.write(reportOut, reports, summary, generatedPaths, compareOnlyPaths, movePrep);
        int exitCode = summary.exitCode();
        if (exitCode == 0 && !skipped.isEmpty()) {
            // A guard violation (2) remains the more specific tooling failure. Otherwise a
            // conflicted index path that never reached a report is unfinished review work and
            // must not be hidden behind an otherwise clean aggregate.
            exitCode = 1;
        }
        String summaryText = summary.describe();
        if (!generatedPaths.isEmpty()) {
            summaryText += "\n  generated (rebuild instead of merge): "
                + generatedPaths.size() + " file(s)";
        }
        if (!compareOnlyPaths.isEmpty()) {
            summaryText += "\n  compare-only (review, never merged): "
                + compareOnlyPaths.size() + " file(s)";
        }
        return new Outcome(exitCode, examined, skipped, classpath.skipped(), reportOut,
            summaryText);
        }
    }

    /**
     * The line changes between two texts, as the report's {@code Change} list: the Myers diff over lines,
     * each range carrying the lines both sides have instead of one another. A comparison the cell budget
     * refuses (a whole-file rewrite) degrades to ONE replacement change naming both texts, because a
     * review that dropped the file's changes would be worse than one that described them coarsely.
     */
    static List<MergeConflictResolver.MergeReport.Change> lineChanges(String oursText, String resultText) {
        // Line endings are not content: a worktree written CRLF and a blob stored LF are the same file
        // here, and diffing their raw lines would report the whole file as changed (observed 2026-12-24:
        // JGit's merge wrote the conflicted file CRLF while HEAD's blob was LF). The same normalisation
        // the repository's content hash applies.
        List<String> ours = List.of(normaliseLineEndings(oursText).split("\n", -1));
        List<String> result = List.of(normaliseLineEndings(resultText).split("\n", -1));
        if (ours.equals(result)) {
            return List.of();
        }
        List<DiffRange> ranges;
        try {
            ranges = MyersDiff.diff(ours.size(), result.size(),
                (index1, index2) -> ours.get(index1).equals(result.get(index2)));
        } catch (DiffTooBigException tooBig) {
            return List.of(new MergeConflictResolver.MergeReport.Change(0, ours.size(), 0, result.size(),
                "REPLACEMENT", ours, result));
        }
        List<MergeConflictResolver.MergeReport.Change> changes = new ArrayList<>();
        for (DiffRange range : ranges) {
            changes.add(new MergeConflictResolver.MergeReport.Change(range.start1(), range.end1(),
                range.start2(), range.end2(),
                range.isInsertion() ? "INSERTION" : range.isDeletion() ? "DELETION" : "REPLACEMENT",
                ours.subList(range.start1(), range.end1()),
                result.subList(range.start2(), range.end2())));
        }
        return List.copyOf(changes);
    }

    /** CRLF and lone CR become LF, the normalisation the repository's content hash applies. */
    static String normaliseLineEndings(String text) {
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }

    /** The blob each path holds in HEAD's tree; empty when the repository carries no commit. */
    static Map<String, ObjectId> headBlobIds(Repository repository) throws IOException {
        ObjectId head = repository.resolve("HEAD");
        if (head == null) {
            return Map.of();
        }
        Map<String, ObjectId> blobs = new HashMap<>();
        try (RevWalk walk = new RevWalk(repository)) {
            RevCommit commit = walk.parseCommit(head);
            try (TreeWalk treeWalk = new TreeWalk(repository)) {
                treeWalk.addTree(commit.getTree());
                treeWalk.setRecursive(true);
                while (treeWalk.next()) {
                    if (treeWalk.getFileMode() == FileMode.REGULAR_FILE) {
                        blobs.put(treeWalk.getPathString(), treeWalk.getObjectId(0));
                    }
                }
            }
        }
        return blobs;
    }

    /** The blob each clean index entry holds (stage 0), the merge's own answer per path. */
    static Map<String, ObjectId> stagedBlobIds(Repository repository) throws IOException {
        DirCache cache = DirCache.read(repository);
        Map<String, ObjectId> blobs = new HashMap<>();
        for (int i = 0; i < cache.getEntryCount(); i++) {
            DirCacheEntry entry = cache.getEntry(i);
            if (entry.getStage() == DirCacheEntry.STAGE_0) {
                blobs.put(entry.getPathString(), entry.getObjectId());
            }
        }
        return blobs;
    }

    /** The text of a blob, or {@code null} when the id is absent (a file one side added or removed). */
    static String blobText(Repository repository, ObjectId id) throws IOException {
        if (id == null) {
            return null;
        }
        try {
            ObjectLoader loader = repository.open(id);
            return new String(loader.getBytes(), StandardCharsets.UTF_8);
        } catch (org.eclipse.jgit.errors.MissingObjectException missing) {
            return null;
        }
    }

    /** The branch the review names clean entries after: HEAD's, or {@code unknown} when detached. */
    static String branchName(Repository repository) {
        try {
            String branch = repository.getBranch();
            return branch == null ? "unknown" : branch;
        } catch (Exception notABranch) {
            return "unknown";
        }
    }

    /**
     * One conflicted file, analyzed the way the folder review analyzes it — the same {@link #analyzeOne}
     * call the folder loop runs — plus the classpath facts that went into the run, so the CLI's
     * single-file mode cannot drift from the page: one pipeline, one report, printed by
     * {@link #printAnalysis} from the report's own objects.
     *
     * @param root              the repository root the file sits in
     * @param relative          the file's repository-relative path
     * @param classpath         what the classpath file yielded
     * @param effectiveClasspath what this one file was actually analyzed against (entries plus its
     *                          module's own build output)
     * @param report            the per-file report, or {@code null} when the working-tree file carries
     *                          no markers — the folder loop's "skipped" case
     */
    record SingleReview(Path root, String relative, Classpath classpath, List<Path> effectiveClasspath,
                        MergeConflictResolver.MergeReport report) {

        SingleReview {
            effectiveClasspath = List.copyOf(effectiveClasspath);
        }
    }

    /**
     * Review one file inside {@code repo}, through the same pipeline and the same classpath rule the
     * folder review gives every conflicted path. The file must sit inside the repository folder: the
     * relative path, the module walk and the classpath's relative entries are all rooted there.
     */
    static SingleReview reviewOne(Path repo, Path file, Path classpathFile) throws IOException {
        if (repo == null || !Files.isDirectory(repo)) {
            throw new IllegalArgumentException("the folder does not exist: " + repo);
        }
        Path root;
        try (Repository repository = openRepository(repo)) {
            if (repository.getWorkTree() == null) {
                throw new IllegalArgumentException("the repository is bare: there is no working tree to review");
            }
            root = repository.getWorkTree().toPath().toAbsolutePath().normalize();
        }
        Path target = file.toAbsolutePath().normalize();
        if (!target.startsWith(root)) {
            throw new IllegalArgumentException(
                "the file is not inside the repository folder: " + file + " (root " + root + ")");
        }
        if (!Files.isRegularFile(target)) {
            throw new IllegalArgumentException("the file does not exist: " + file);
        }
        Classpath classpath = classpathFile == null
            ? new Classpath(List.of(), List.of())
            : parseClasspathFile(classpathFile, root);
        String relative = root.relativize(target).toString().replace('\\', '/');
        // The same pipeline the folder loop runs, config included: a declared structure script
        // answers this file's conflicts exactly as it would inside the folder review.
        MergeFileTool.Result result = analyzeOne(target, root, classpath,
            scriptProposerFor(root, relative, MergeConfig.load(root)));
        return new SingleReview(root, relative, classpath,
            classpathFor(target, root, classpath.entries()), result.report());
    }

    /**
     * The per-file pipeline the single-file tool runs, in dry form: no fixtures, nothing written back.
     * The report comes off the result, so no per-file report file is ever written. Both callers — the
     * folder loop and the {@code --file} mode — go through here, so the two can never diverge.
     */
    static MergeFileTool.Result analyzeOne(Path worktreeFile, Path root, Classpath classpath,
                                           ConflictProposer proposer)
            throws IOException {
        return MergeFileTool.forFile(worktreeFile)
            .prepareFixtures(false)
            .classpath(classpathFor(worktreeFile, root, classpath.entries()))
            .proposer(proposer)
            .run();
    }

    /**
     * The structure script the repository's config declares for one path, as a proposer — or
     * {@code null} when no script reads it (the common case: no config, or no script for the
     * file). The first matching declaration wins, in config order; the review asks one script
     * per file, so an overlap is the config's to fix, never the review's to compose.
     */
    static ConflictProposer scriptProposerFor(Path root, String relative, MergeConfig config) {
        MergeConfig.ScriptDecl script = config == null ? null : config.scriptFor(relative);
        return script == null ? null : new ScriptProposer(root, script);
    }

    /**
     * Print one reviewed file's analysis in the CLI: the classpath facts, then every conflict with its
     * type, shape, region and state, the three sides verbatim, the resolution that was recorded for it,
     * and the fix paths offered. Every fact comes off the report's own objects — the same ones the
     * combined report serializes and the review page renders — so the CLI cannot show a conclusion the
     * page would not.
     */
    static void printAnalysis(SingleReview single, java.io.PrintStream out) {
        out.println("file      " + single.relative());
        out.println("classpath " + single.classpath().entries().size() + " entries");
        for (String skipped : single.classpath().skipped()) {
            out.println("  skipped classpath  " + skipped);
        }
        for (Path added : addedModuleOutputs(single)) {
            out.println("  module output      " + added);
        }
        MergeConflictResolver.MergeReport report = single.report();
        if (report == null) {
            out.println("no conflict markers in the working tree - nothing to analyze");
            return;
        }
        out.println("branch    " + report.getBranchName());
        out.println("policy    " + report.getWhitespacePolicy());
        List<Conflict> conflicts = report.getConflicts();
        List<ConflictResolution> resolutions = report.getResolutions();
        List<ConflictState> states = report.getStates();
        out.println("conflicts " + conflicts.size());
        for (int index = 0; index < conflicts.size(); index++) {
            // Index-parallel, the pairing the report writer and the page rely on: resolutions[index]
            // answers conflicts[index], and a conflict another claim settled has no resolution of its own.
            printConflict(conflicts.get(index),
                index < resolutions.size() ? resolutions.get(index) : null,
                index < states.size() ? states.get(index) : null, out);
        }
        for (MergeConflictResolver.MergeReport.LeftoverBlock leftover : report.getLeftoverBlocks()) {
            out.println("leftover  lines " + leftover.startLine() + "-" + leftover.endLine()
                + "  " + leftover.outcome());
            out.println("  " + leftover.explanation());
            // The leftover is the one block a reviewer must resolve by hand in the editor, and the
            // question they ask of it — what did each branch do to these lines — is answered by the
            // sides, so they travel with it exactly as the report carries them.
            printSide("base", leftover.baseCode(), out);
            printSide("branch 1 (the <<<<<<< side, ours/HEAD)", leftover.branch1Code(), out);
            printSide("branch 2 (the >>>>>>> side, theirs)", leftover.branch2Code(), out);
        }
        out.println(MergeBatch.of(List.of(report), true).summarize().describe());
    }

    /** The classpath entries the module rule added on top of the file's own: its build output. */
    static List<Path> addedModuleOutputs(SingleReview single) {
        List<Path> added = new ArrayList<>();
        for (Path path : single.effectiveClasspath()) {
            if (!single.classpath().entries().contains(path)) {
                added.add(path);
            }
        }
        return List.copyOf(added);
    }

    private static void printConflict(Conflict conflict, ConflictResolution resolution,
                                      ConflictState state, java.io.PrintStream out) {
        out.println();
        out.println("conflict  " + conflict.getType() + "  shape=" + conflict.getShape()
            + "  region=" + conflict.getRegion()
            + (state == null ? "" : "  state=" + state));
        out.println("  " + conflict.getDescription());
        printSide("base", conflict.getBaseCode(), out);
        printSide("branch 1 (the <<<<<<< side, ours/HEAD)", conflict.getBranch1Code(), out);
        printSide("branch 2 (the >>>>>>> side, theirs)", conflict.getBranch2Code(), out);
        if (resolution == null) {
            out.println("  resolution: none recorded - another claim settled this block, or the pass did not reach it");
            return;
        }
        out.println("  resolution: " + resolution.getKind() + "  strategy=" + resolution.getResolutionStrategy());
        out.println("    verification: " + resolution.getVerification());
        out.println("    analysis level: " + resolution.getAnalysisLevel());
        if (resolution.getExplanation() != null && !resolution.getExplanation().isBlank()) {
            out.println("    explanation: " + resolution.getExplanation());
        }
        for (String warning : resolution.getWarnings()) {
            out.println("    warning: " + warning);
        }
        for (Suggestion suggestion : resolution.getSuggestions()) {
            out.println("    suggestion [" + suggestion.confidence() + "] " + suggestion.explanation()
                + (suggestion.hasFailedVerification()
                    ? "  verification FAILED: " + suggestion.verificationDetail() : ""));
        }
        for (FixPath path : resolution.getAlternativePaths()) {
            out.println("    fix path: " + path.getDescription());
            if (path.getJustification() != null && !path.getJustification().isBlank()) {
                out.println("      justification: " + path.getJustification());
            }
            if (path.getImpact() != null && !path.getImpact().isBlank()) {
                out.println("      impact: " + path.getImpact());
            }
            for (String option : path.getOptions()) {
                out.println("      - " + option
                    + (option.equals(path.getRecommended()) ? "  [recommended]" : ""));
            }
        }
    }

    private static void printSide(String label, String code, java.io.PrintStream out) {
        if (code == null || code.isEmpty()) {
            out.println("  " + label + ": (empty)");
            return;
        }
        String[] lines = code.split("\n", -1);
        out.println("  " + label + ":");
        for (int index = 0; index < lines.length; index++) {
            out.println("    " + (index + 1) + ": " + lines[index]);
        }
    }

    /**
     * The paths the index holds at a conflict stage, sorted and de-duplicated: a conflicted path appears
     * once per stage (base, ours, theirs), and the review wants the path, not the stages.
     */
    /**
     * The PARAM_ADD enrichment pass (the ask of 2026-12-28): for every parameter-addition conflict
     * in the reports, name the enclosing method — parsed from the ours-side source, because the
     * conflict fragment is the parameter list and carries no name — and find every call site of it
     * in the repository ({@link ParamAddCallSites}: by name, both sides' trees, no classpath),
     * merging each side's argument additions the way the signature is merged. Phase one is the
     * <b>list</b>: the facts ride on the conflict for the report and the page, and nothing is
     * patched — the combined patching UI is the next pass.
     *
     * <p>A repository that cannot be reopened leaves the reports exactly as detection wrote them:
     * the call-site list is review data on top of the merge's facts, never a condition of them.
     */
    static void enrichParamAddCallSites(Path root,
                                        List<MergeConflictResolver.MergeReport> reports) {
        boolean any = false;
        for (MergeConflictResolver.MergeReport report : reports) {
            for (Conflict conflict : report.getConflicts()) {
                if (conflict.getType() == ConflictType.PARAM_ADD) {
                    any = true;
                    break;
                }
            }
            if (any) {
                break;
            }
        }
        if (!any) {
            return;
        }
        try (Repository repository = openRepository(root)) {
            for (int index = 0; index < reports.size(); index++) {
                MergeConflictResolver.MergeReport report = reports.get(index);
                List<Conflict> conflicts = report.getConflicts();
                boolean hasParamAdd = conflicts.stream()
                    .anyMatch(conflict -> conflict.getType() == ConflictType.PARAM_ADD);
                if (!hasParamAdd) {
                    continue;
                }
                MergeConflictResolver.MergeReport.WholeSources sources = report.getWholeSources();
                String sourceText = sources.ours() != null && !sources.ours().isBlank()
                    ? sources.ours() : sources.theirs();
                List<Conflict> updated = new ArrayList<>(conflicts.size());
                boolean changed = false;
                for (Conflict conflict : conflicts) {
                    if (conflict.getType() != ConflictType.PARAM_ADD) {
                        updated.add(conflict);
                        continue;
                    }
                    java.util.Optional<ParamAddConflictResolver.ParamAdd> shape =
                        ParamAddConflictResolver.paramAdd(conflict.getBaseCode(),
                            conflict.getBranch1Code(), conflict.getBranch2Code(),
                            conflict.getBaseCode() != null && !conflict.getBaseCode().isBlank());
                    if (shape.isEmpty()) {
                        updated.add(conflict);
                        continue;
                    }
                    ParamAddConflictResolver.ParamAdd facts = shape.get();
                    // The names are matched per side, not as the union: the source being parsed is
                    // one side's, and the other side's parameters are not in it — a declaration is
                    // recognised by the names its own side carries (additions and base alike).
                    List<String> baseNames = facts.baseParams().stream()
                        .map(MergeReviewTool::parameterNameOf).toList();
                    List<String> oursAddedNames = facts.oursAdded().stream()
                        .map(MergeReviewTool::parameterNameOf).toList();
                    List<String> theirsAddedNames = facts.theirsAdded().stream()
                        .map(MergeReviewTool::parameterNameOf).toList();
                    List<String> oursNames = new ArrayList<>(oursAddedNames);
                    oursNames.addAll(baseNames);
                    List<String> theirsNames = new ArrayList<>(theirsAddedNames);
                    theirsNames.addAll(baseNames);
                    String method = ParamAddCallSites.methodName(sourceText, oursNames);
                    if (method == null) {
                        method = ParamAddCallSites.methodName(sourceText, theirsNames);
                    }
                    List<CallSite> callSites = List.of();
                    if (method != null) {
                        List<String> addedNames = new ArrayList<>(oursAddedNames);
                        addedNames.addAll(theirsAddedNames);
                        try {
                            callSites = ParamAddCallSites.find(repository, method, addedNames);
                        } catch (IOException e) {
                            callSites = List.of(new CallSite(conflict.getFilePath(), null, null, null,
                                null, "call sites could not be scanned: " + e.getMessage()));
                        }
                    }
                    updated.add(conflict.withCallSites(method,
                        new ParamAddInfo(facts.baseInferred(), facts.oursAdded(), facts.theirsAdded()),
                        callSites));
                    changed = true;
                }
                if (changed) {
                    reports.set(index, report.withConflicts(updated));
                }
            }
        } catch (IOException e) {
            System.err.println("param-add call-site scan skipped: " + e.getMessage());
        }
    }

    /** The parameter name of a declared-text line ({@code "PolicyA policyA,"}): its last identifier. */
    private static String parameterNameOf(String declared) {
        String line = declared.strip();
        int i = line.length();
        while (i > 0 && !isIdentifierPart(line.charAt(i - 1))) {
            i--; // trailing comma, whitespace
        }
        int end = i;
        while (i > 0 && isIdentifierPart(line.charAt(i - 1))) {
            i--;
        }
        return line.substring(i, end);
    }

    private static boolean isIdentifierPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    static List<String> conflictedPaths(Repository repository) throws IOException {
        DirCache cache = DirCache.read(repository);
        Set<String> paths = new TreeSet<>();
        for (int i = 0; i < cache.getEntryCount(); i++) {
            DirCacheEntry entry = cache.getEntry(i);
            if (entry.getStage() != DirCacheEntry.STAGE_0) {
                paths.add(entry.getPathString());
            }
        }
        return List.copyOf(paths);
    }

    /**
     * The classpath one conflicted file is analyzed against: the lock's entries, plus the build output of the
     * Maven module the file sits in, when that module has one. The lock names a module's dependencies and
     * deliberately leaves the module's own output out — "the runner adds itself" is the lock's contract — and
     * this tool is the runner. Without the module's own output, a fragment that references the module's own
     * types — the common case, the conflict being about them — resolves them against nothing and escalates
     * instead of deciding. A test file's module also gets its test output; a main file's never does, because
     * a production fragment must not see test types.
     */
    static List<Path> classpathFor(Path worktreeFile, Path root, List<Path> entries) {
        List<Path> classpath = new ArrayList<>(entries);
        Path module = moduleDirectory(worktreeFile, root);
        if (module == null) {
            return List.copyOf(classpath);
        }
        String relative = root.toAbsolutePath().normalize()
            .relativize(worktreeFile.toAbsolutePath().normalize()).toString().replace('\\', '/');
        for (Path output : List.of(module.resolve("target/classes"), module.resolve("target/test-classes"))) {
            boolean testOnly = output.getFileName().toString().equals("test-classes") && !relative.contains("/src/test/");
            if (!testOnly && Files.isDirectory(output) && !classpath.contains(output)) {
                classpath.add(output);
            }
        }
        return List.copyOf(classpath);
    }

    /**
     * The Maven module directory a file sits in: the nearest ancestor holding a {@code pom.xml}, within the
     * repository. Null when the file is not in a Maven module — a folder without one keeps the entries as
     * they came. The walk stops at the repository root: a POM above it belongs to a build that is not this
     * file's.
     */
    static Path moduleDirectory(Path worktreeFile, Path root) {
        Path base = root.toAbsolutePath().normalize();
        for (Path directory = worktreeFile.toAbsolutePath().getParent(); directory != null
                && directory.startsWith(base); directory = directory.getParent()) {
            if (Files.isRegularFile(directory.resolve("pom.xml"))) {
                return directory;
            }
        }
        return null;
    }

    /**
     * The classpath entries a classpath file names. One entry per line, or entries separated on one line by
     * the platform's path separator — the same rule the single-file tool's {@code --classpath} gives the
     * command line, so a {@code dependency:build-classpath} output or the file handed to the CLI today can
     * be pointed at instead of retyped. Blank lines and {@code #} comments are skipped.
     *
     * <p>Three shapes an entry may have (observed 2026-12-24: a reviewer pasted a {@code classpath-lock.txt}
     * of Maven coordinates into the review page and the path-only reader refused the whole file on the
     * first colon):</p>
     * <ul>
     *   <li><b>a path</b> — absolute, or relative to the classpath file's directory and then, when one is
     *       given, to the repository root, so a lock written per module can also be read from the root;</li>
     *   <li><b>a Maven coordinate</b> {@code group:artifact:version} (or {@code group:artifact:classifier:
     *       version}) — the shape {@code classpath-lock.txt} is written in — located as
     *       {@code <localRepository>/group/path/artifact/version/artifact-version[-classifier].jar}, the
     *       local repository being {@code ~/.m2/repository} unless the caller says otherwise;</li>
     *   <li>nothing else: a token that is neither is an error saying so, naming the token.</li>
     * </ul>
     *
     * <p>An entry that does not exist is a reported skip — {@link Classpath#skipped()} — naming it and the
     * places that were looked in: never a silently weaker resolution, and never a refusal of the whole file
     * for an entry this machine cannot use.</p>
     */
    static Classpath parseClasspathFile(Path file) throws IOException {
        return parseClasspathFile(file, null);
    }

    static Classpath parseClasspathFile(Path file, Path repoRoot) throws IOException {
        return parseClasspathFile(file, repoRoot, defaultMavenRepository());
    }

    static Classpath parseClasspathFile(Path file, Path repoRoot, Path mavenRepo) throws IOException {
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("the classpath file does not exist: " + file);
        }
        String text = Files.readString(file, StandardCharsets.UTF_8);
        Set<Path> entries = new LinkedHashSet<>();
        List<String> skipped = new ArrayList<>();
        Path base = file.toAbsolutePath().getParent();
        for (String line : text.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            for (String token : trimmed.split(Pattern.quote(File.pathSeparator))) {
                String value = token.trim();
                if (value.isEmpty()) {
                    continue;
                }
                if (COORDINATE.matcher(value).matches()) {
                    Path jar = coordinateJar(mavenRepo, value);
                    if (!Files.exists(jar)) {
                        skipped.add(value + " (not in the local repository at " + jar + ")");
                        continue;
                    }
                    entries.add(jar);
                    continue;
                }
                Path entry;
                try {
                    entry = Path.of(value);
                } catch (java.nio.file.InvalidPathException notAPath) {
                    throw new IllegalArgumentException("the classpath entry is neither a path nor a "
                        + "group:artifact:version coordinate: " + value);
                }
                if (entry.isAbsolute() || base == null) {
                    if (!Files.exists(entry)) {
                        skipped.add(value + " (does not exist)");
                        continue;
                    }
                    entries.add(entry);
                    continue;
                }
                Path fromFile = base.resolve(entry).normalize();
                Path resolved = Files.exists(fromFile) ? fromFile : null;
                if (resolved == null && repoRoot != null) {
                    Path fromRoot = repoRoot.resolve(entry).normalize();
                    if (Files.exists(fromRoot)) {
                        resolved = fromRoot;
                    }
                }
                if (resolved == null) {
                    skipped.add(value + " (does not exist, looked in " + fromFile
                        + (repoRoot == null ? "" : " and " + repoRoot.resolve(entry).normalize()) + ")");
                    continue;
                }
                entries.add(resolved);
            }
        }
        return new Classpath(List.copyOf(entries), skipped);
    }

    /** A Maven coordinate: {@code group:artifact:version}, or {@code group:artifact:classifier:version}. */
    private static final Pattern COORDINATE =
        Pattern.compile("[A-Za-z0-9_.-]+(:[A-Za-z0-9_.-]+){2,3}");

    /**
     * The jar a coordinate names inside a local Maven repository: the group with its dots as directories,
     * then the artifact, the version, and the artifact-version file Maven itself writes.
     */
    static Path coordinateJar(Path mavenRepo, String coordinate) {
        String[] parts = coordinate.split(":");
        String group = parts[0].replace('.', '/');
        String artifact = parts[1];
        String version = parts[parts.length - 1];
        String classifier = parts.length == 4 ? "-" + parts[2] : "";
        return mavenRepo.resolve(group).resolve(artifact).resolve(version)
            .resolve(artifact + "-" + version + classifier + ".jar");
    }

    /** Where Maven keeps its local repository on this machine, unless the machine says otherwise. */
    static Path defaultMavenRepository() {
        return Path.of(System.getProperty("user.home"), ".m2", "repository");
    }

    static Repository openRepository(Path repo) throws IOException {
        FileRepositoryBuilder builder = new FileRepositoryBuilder()
            .readEnvironment()
            .findGitDir(repo.toFile());
        if (builder.getGitDir() == null) {
            throw new IllegalArgumentException("not a git repository: " + repo);
        }
        return builder.setMustExist(true).build();
    }

    /**
     * The folder to review when the caller named none: the classpath file's own directory. A lock is written
     * into the module it classifies, so the file alone names the folder whose conflicts should be reviewed
     * (2026-12-24: given only {@code sample-repo/classpath-lock.txt}, the folder is {@code sample-repo}).
     * Null when neither was given — that is a usage error, not an empty review.
     */
    static Path defaultRepo(Path repo, Path classpathFile) {
        if (repo != null) {
            return repo;
        }
        return classpathFile == null ? null : classpathFile.toAbsolutePath().getParent();
    }

    private static Path defaultReportFor(Path repo) {
        return repo.toAbsolutePath().normalize()
            .resolve(".jcodebuddy").resolve("reports").resolve("merge-report.json");
    }

    /**
     * Whether a repository-relative path sits under one of the generated prefixes: generated output
     * (e.g. {@code src/generated/}) is REBUILT after the merge, not merged — a conflict marker there
     * is noise the generator overwrites. Matching is path-prefix, deliberately not a wildcard
     * dialect (AGENTS.md § 2: globs are abandoned), and there is NO default: a file is generated
     * only when the caller named its prefix, so the marking is always an explicit per-repo choice.
     * Backslashes normalise to forward slashes and a prefix may be written with or without its
     * trailing slash; {@code src/generated} matches {@code src/generated/java/...} but not
     * {@code src/generatedx/...}.
     */
    public static boolean isGenerated(String filePath, List<String> prefixes) {
        if (filePath == null || filePath.isEmpty() || prefixes == null) {
            return false;
        }
        String path = filePath.replace('\\', '/');
        for (String prefix : prefixes) {
            if (prefix == null) {
                continue;
            }
            String p = prefix.replace('\\', '/').trim();
            while (p.startsWith("./")) {
                p = p.substring(2);
            }
            if (p.isEmpty()) {
                continue;
            }
            if (!p.endsWith("/")) {
                p = p + "/";
            }
            if (path.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    private static void usage(java.io.PrintStream stream) {
        stream.println("usage: MergeReviewTool [--repo <folder>] [--file <path>] "
            + "[--classpath-file <file>] [--report <out.json>] [--generated <dir>]");
        stream.println("  --repo <folder>          the repository folder to review (conflicted paths come from its index);");
        stream.println("                           defaults to the classpath file's own directory when not given");
        stream.println("  --file <path>            analyze one conflicted file and print the analysis in the CLI;");
        stream.println("                           the file must sit inside the repository folder");
        stream.println("  --classpath-file <file>  classpath entries, one per line or platform-separated on one line:");
        stream.println("                           a path, or a Maven coordinate group:artifact:version");
        stream.println("  --report <out.json>      the combined report to write");
        stream.println("  --generated <dir>        repository-relative directory whose files are GENERATED:");
        stream.println("                           rebuild instead of merge (repeatable; joins the rebuild");
        stream.println("                           prefixes of <repo>/merge-config.json when one exists)");
        stream.println("");
        stream.println("  folder sets and their handling are declared in <repo>/merge-config.json:");
        stream.println("    {\"generated\": {\"handling\": \"rebuild\", \"prefixes\": [\"src/generated\"],");
        stream.println("                   \"regenerate\": \"<command>\"},");
        stream.println("     \"docs\": {\"handling\": \"compare-only\", \"prefixes\": [\"doc/\"]}}");
    }
}
