package com.codebuddy.merge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.dircache.DirCacheBuilder;
import org.eclipse.jgit.dircache.DirCacheEntry;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * The documented-case pipeline: every case under a cases directory is a folder holding a conflicted
 * worktree file ({@code conflicted.java}), the facts that case must keep ({@code expected.json}) and
 * its documentation. Running the pipeline builds a throwaway repository from each fixture, runs the
 * folder review on it — the same {@link MergeReviewTool} loop the served page runs — leaves the
 * combined report in the output directory, and checks the report against the expected facts.
 *
 * <p>Why a pipeline and not one test per case: the report a case leaves is the artifact the review
 * page renders and the documentation will show, so the test and the documentation read <b>one report
 * produced by one run</b>. A case whose verdict drifts fails here with the drift named, and the
 * report beside the failure is the evidence of what the verdict became.
 *
 * <p>The fixture's index carries the conflicted path at stages 2 and 3 with the worktree text behind
 * them: the index's job in a case repository is to record the path as conflicted — the review takes
 * its conflicted set from there — while the two sides live in the worktree's markers, which is all
 * the pipeline reads. A real repository's stages hold the side versions; the review reads neither.
 *
 * <p>A case with {@code "skipped": true} in {@code expected.json} has no {@code conflicted.java}:
 * the stage entries are still present, but the worktree file is absent, so the case pins the review
 * tool's skipped-path accounting rather than a resolution.
 *
 * <pre>
 * usage: MergeCaseTool [--cases &lt;dir&gt;] [--out &lt;dir&gt;]
 *
 *   --cases &lt;dir&gt;   the case corpus (default: cases, relative to the working directory)
 *   --out &lt;dir&gt;     where each case's report.json lands (default: review/build/cases)
 * </pre>
 */
public final class MergeCaseTool {

    /**
     * What one case run did, for a caller that wants the facts rather than the console.
     *
     * @param slug       the case folder's name
     * @param caseDir    the case folder
     * @param reportPath where the case's combined report landed
     * @param exitCode   the review's exit status, the same rule the folder review answers with
     * @param violations what the report said that the case's expected facts did not allow, in words
     */
    public record CaseResult(String slug, Path caseDir, Path reportPath, int exitCode,
                             List<String> violations) {

        public CaseResult {
            violations = List.copyOf(violations);
        }
    }

    private MergeCaseTool() {
    }

    public static void main(String[] args) throws IOException {
        Path cases = Path.of("cases");
        Path out = Path.of("review", "build", "cases");
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--cases" -> {
                    if (++i >= args.length) {
                        System.err.println("--cases needs a directory");
                        System.exit(2);
                    }
                    cases = Path.of(args[i]);
                }
                case "--out" -> {
                    if (++i >= args.length) {
                        System.err.println("--out needs a directory");
                        System.exit(2);
                    }
                    out = Path.of(args[i]);
                }
                default -> {
                    System.err.println("unknown argument: " + args[i]);
                    System.exit(2);
                }
            }
        }
        List<CaseResult> results = run(cases, out);
        boolean drift = false;
        for (CaseResult result : results) {
            if (!result.violations().isEmpty()) {
                drift = true;
            }
            System.out.println((result.violations().isEmpty() ? "ok      " : "DRIFT   ") + result.slug()
                + "  exit " + result.exitCode() + "  report " + result.reportPath());
            for (String violation : result.violations()) {
                System.out.println("          " + violation);
            }
        }
        System.exit(drift ? 1 : 0);
    }

    /** Run every case folder under {@code casesDir}, each into {@code reportOutDir/<slug>/report.json}. */
    public static List<CaseResult> run(Path casesDir, Path reportOutDir) throws IOException {
        List<Path> caseDirs = new ArrayList<>();
        try (Stream<Path> stream = Files.list(casesDir)) {
            for (Path candidate : stream.sorted(Comparator.comparing(Path::getFileName)).toList()) {
                if (Files.isRegularFile(candidate.resolve("conflicted.java"))) {
                    caseDirs.add(candidate);
                }
            }
        }
        List<CaseResult> results = new ArrayList<>();
        for (Path caseDir : caseDirs) {
            results.add(runCase(caseDir, reportOutDir));
        }
        return results;
    }

    /** One case: throwaway repository, the folder review on it, the report checked against the case's facts. */
    public static CaseResult runCase(Path caseDir, Path reportOutDir) throws IOException {
        String slug = caseDir.getFileName().toString();
        Path report = reportOutDir.resolve(slug).resolve("report.json");
        Path repo = buildRepository(caseDir);
        try {
            MergeReviewTool.Outcome outcome = MergeReviewTool.review(repo, null, report);
            List<String> violations = checkExpected(caseDir, report, outcome.exitCode());
            return new CaseResult(slug, caseDir, report, outcome.exitCode(), violations);
        } finally {
            deleteRecursively(repo);
        }
    }

    /**
     * A throwaway repository whose index holds {@code conflicted.java} at stages 2 and 3 and whose
     * worktree carries the same text with its markers — the shape {@link MergeReviewTool} takes a
     * conflicted path from and analyzes sides from, respectively. A case may also carry
     * {@code base.java}: staged as the stage-1 entry, it is the merge base's version of the file —
     * the base evidence a real mid-merge repository's index carries, and what the additive types'
     * evidence tiers ({@link StatementAddConflictResolver}, {@link OneSideAddConflictResolver}) read
     * to tell an insertion from a resurrection. A case without it keeps base evidence unavailable,
     * exactly as a default-style merge without a stage-1 entry would.
     */
    static Path buildRepository(Path caseDir) throws IOException {
        Path repo = Files.createTempDirectory("merge-case-");
        // An empty repository: the index, staged below, is what makes the path conflicted.
        try {
            Git.init().setDirectory(repo.toFile()).call();
        } catch (org.eclipse.jgit.api.errors.GitAPIException failure) {
            throw new IOException("could not initialize the case repository at " + repo, failure);
        }
        Path conflicted = caseDir.resolve("conflicted.java");
        boolean worktreePresent = Files.isRegularFile(conflicted);
        if (!worktreePresent && !expectsSkipped(caseDir)) {
            throw new IOException("case " + caseDir.getFileName()
                + " has no conflicted.java; an index-only skipped-path case must say \"skipped\": true"
                + " in expected.json");
        }
        // An index-only case leaves the stage-2/stage-3 entry without a worktree file. The text
        // stored in the index is irrelevant to that review path; it needs a real blob only so
        // the staged entry can be committed.
        String text = worktreePresent
            ? Files.readString(conflicted, StandardCharsets.UTF_8)
            : "index-only conflicted path; deliberately absent from the worktree\n";
        if (worktreePresent) {
            Files.writeString(repo.resolve("conflicted.java"), text, StandardCharsets.UTF_8);
        }
        try (Repository repository = new FileRepositoryBuilder()
                .setGitDir(repo.resolve(".git").toFile()).setMustExist(true).build()) {
            DirCacheBuilder builder = repository.lockDirCache().builder();
            builder.add(stagedEntry(repository, "conflicted.java", text, DirCacheEntry.STAGE_2));
            builder.add(stagedEntry(repository, "conflicted.java", text, DirCacheEntry.STAGE_3));
            Path base = caseDir.resolve("base.java");
            if (Files.isRegularFile(base)) {
                builder.add(stagedEntry(repository, "conflicted.java",
                    Files.readString(base, StandardCharsets.UTF_8), DirCacheEntry.STAGE_1));
            }
            builder.commit();
        }
        return repo;
    }

    private static boolean expectsSkipped(Path caseDir) throws IOException {
        Path expectedFile = caseDir.resolve("expected.json");
        if (!Files.isRegularFile(expectedFile)) {
            return false;
        }
        return new ObjectMapper().readTree(Files.readString(expectedFile, StandardCharsets.UTF_8))
            .path("skipped").asBoolean(false);
    }

    /** A conflict-stage index entry with the fixture text behind it, so the cache can be committed. */
    private static DirCacheEntry stagedEntry(Repository repository, String path, String text, int stage)
            throws IOException {
        ObjectId blob;
        try (ObjectInserter inserter = repository.newObjectInserter()) {
            blob = inserter.insert(Constants.OBJ_BLOB, text.getBytes(StandardCharsets.UTF_8));
            inserter.flush();
        }
        DirCacheEntry entry = new DirCacheEntry(path);
        entry.setFileMode(FileMode.REGULAR_FILE);
        entry.setStage(stage);
        entry.setObjectId(blob);
        return entry;
    }

    /**
     * The drift check: every fact {@code expected.json} states, compared against the report the run
     * left. What is compared is the report's own serialized shape — the keys the review page reads —
     * so a case pins what a renderer sees, not what a Java object happens to hold.
     */
    static List<String> checkExpected(Path caseDir, Path reportPath, int exitCode) throws IOException {
        List<String> violations = new ArrayList<>();
        Path expectedFile = caseDir.resolve("expected.json");
        if (!Files.isRegularFile(expectedFile)) {
            violations.add("the case states no expected.json: a documented case records the facts it must keep");
            return violations;
        }
        ObjectMapper mapper = new ObjectMapper();
        JsonNode expected = mapper.readTree(Files.readString(expectedFile, StandardCharsets.UTF_8));
        JsonNode actual = mapper.readTree(Files.readString(reportPath, StandardCharsets.UTF_8));
        JsonNode file = actual.path("files").path(0);
        if (expected.path("skipped").asBoolean(false) && actual.path("files").size() != 0) {
            violations.add("skipped: expected no analyzed file but the report holds "
                + actual.path("files").size());
        }
        JsonNode summary = expected.path("summary");
        JsonNode actualSummary = actual.path("summary");
        for (String key : List.of("conflicts", "autoResolutions", "applicableResolutions",
                "manualResolutions", "leftoverBlocks")) {
            checkInt(violations, "summary." + key, summary.path(key).asInt(-1),
                actualSummary.path(key).asInt(-1));
        }
        checkInt(violations, "summary.exitCode", summary.path("exitCode").asInt(-1), exitCode);

        JsonNode expectedConflicts = expected.path("conflicts");
        JsonNode actualConflicts = file.path("conflicts");
        if (expectedConflicts.size() != actualConflicts.size()) {
            violations.add("conflicts: expected " + expectedConflicts.size() + " but the report holds "
                + actualConflicts.size());
            return violations;
        }
        for (int index = 0; index < expectedConflicts.size(); index++) {
            JsonNode expectedConflict = expectedConflicts.get(index);
            JsonNode actualConflict = actualConflicts.get(index);
            String where = "conflict " + index + " ";
            checkText(violations, where + "type", expectedConflict.path("type").asText(),
                actualConflict.path("type").asText());
            checkText(violations, where + "shape", expectedConflict.path("shape").asText(),
                actualConflict.path("shape").asText());
            checkText(violations, where + "state", expectedConflict.path("state").asText(),
                actualConflict.path("state").asText());
            JsonNode region = expectedConflict.path("region");
            if (region.isArray() && region.size() == 2) {
                checkInt(violations, where + "region start", region.get(0).asInt(),
                    actualConflict.path("region").path("startLine").asInt());
                checkInt(violations, where + "region end", region.get(1).asInt(),
                    actualConflict.path("region").path("endLine").asInt());
            }
            JsonNode sides = expectedConflict.path("sides");
            JsonNode actualSides = actualConflict.path("sides");
            for (String side : List.of("base", "branch1", "branch2")) {
                checkText(violations, where + "sides." + side, sides.path(side).asText(),
                    actualSides.path(side).asText());
            }
            JsonNode expectedResolution = expectedConflict.path("resolution");
            // A tiered settlement leaves conflicts without a resolution of their own, so the
            // report's resolution list is sparse. Read the explicit binding, never its position.
            JsonNode actualResolution = resolutionForConflict(file, index);
            if (expectedResolution.isMissingNode()) {
                if (!actualResolution.isMissingNode()) {
                    violations.add(where + "expected no resolution but the report holds one");
                }
                continue;
            }
            if (actualResolution.isMissingNode()) {
                violations.add(where + "the case states a resolution but the report holds none");
                continue;
            }
            for (String key : List.of("kind", "strategy", "verification", "analysisLevel")) {
                checkText(violations, where + "resolution." + key, expectedResolution.path(key).asText(),
                    actualResolution.path(key).asText());
            }
            // The applied code, when the case states one: the union text is the fact a reviewer
            // accepts or refuses on the page, so the case pins it verbatim.
            if (!expectedResolution.path("resolvedCode").isMissingNode()) {
                checkText(violations, where + "resolution.resolvedCode",
                    expectedResolution.path("resolvedCode").asText(null),
                    actualResolution.path("resolvedCode").asText(null));
            }
            JsonNode expectedFixPaths = expectedResolution.path("fixPaths");
            JsonNode actualFixPaths = actualResolution.path("fixPaths");
            if (expectedFixPaths.size() != actualFixPaths.size()) {
                violations.add(where + "fixPaths: expected " + expectedFixPaths.size()
                    + " but the report offers " + actualFixPaths.size());
                continue;
            }
            for (int pathIndex = 0; pathIndex < expectedFixPaths.size(); pathIndex++) {
                String fixWhere = where + "fix path " + pathIndex + " ";
                JsonNode expectedOptions = expectedFixPaths.get(pathIndex).path("options");
                List<String> expectedOptionList = new ArrayList<>();
                for (JsonNode option : expectedOptions) {
                    expectedOptionList.add(option.asText());
                }
                List<String> actualOptions = new ArrayList<>();
                for (JsonNode option : actualFixPaths.get(pathIndex).path("options")) {
                    actualOptions.add(option.asText());
                }
                if (!expectedOptionList.equals(actualOptions)) {
                    violations.add(fixWhere + "options: expected " + expectedOptionList + " but were "
                        + actualOptions);
                }
                String expectedRecommended = expectedFixPaths.get(pathIndex).path("recommended").asText(null);
                String actualRecommended = actualFixPaths.get(pathIndex).path("recommended").asText(null);
                if (!Objects.equals(expectedRecommended, actualRecommended)) {
                    violations.add(fixWhere + "recommended: expected " + expectedRecommended
                        + " but was " + actualRecommended);
                }
            }
        }
        return violations;
    }

    /** The resolution explicitly bound to one conflict, or a missing node when none answers it. */
    private static JsonNode resolutionForConflict(JsonNode file, int conflictIndex) {
        for (JsonNode resolution : file.path("resolutions")) {
            if (resolution.path("conflictIndex").asInt(-1) == conflictIndex) {
                return resolution;
            }
        }
        return com.fasterxml.jackson.databind.node.MissingNode.getInstance();
    }

    private static void checkText(List<String> violations, String what, String expected, String actual) {
        if (!Objects.equals(expected, actual)) {
            violations.add(what + ": expected " + describe(expected) + " but was " + describe(actual));
        }
    }

    private static void checkInt(List<String> violations, String what, int expected, int actual) {
        if (expected != actual) {
            violations.add(what + ": expected " + expected + " but was " + actual);
        }
    }

    private static String describe(String text) {
        return text == null ? "null" : "\"" + text.replace("\n", "\\n") + "\"";
    }

    private static void deleteRecursively(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                try {
                    Files.deleteIfExists(path);
                } catch (java.nio.file.AccessDeniedException denied) {
                    // Git writes its objects read-only, and on Windows that flag outlives the handle
                    // and refuses the delete, so the flag goes first and the delete is retried once.
                    try {
                        Files.setAttribute(path, "dos:readonly", false,
                            java.nio.file.LinkOption.NOFOLLOW_LINKS);
                        Files.deleteIfExists(path);
                    } catch (RuntimeException notADosFilesystem) {
                        // A filesystem without the dos view (everywhere but Windows): the delete
                        // really is refused, and the denial is the honest answer.
                        throw denied;
                    }
                }
            }
        }
    }
}
