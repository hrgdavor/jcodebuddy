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
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The folder-level review: the conflicted set comes from the index, the per-file reports leave as one
 * combined report, and the classpath file is read the way the command line reads {@code --classpath}.
 */
class MergeReviewToolTest {

    @TempDir
    Path tempDir;

    /** Two sides that differ in a shape no detector recognises: the leftover path, end to end. */
    private static final String UNCLASSIFIED = """
            package com.example.demo;

            public class OrderService {
                public void run() {
            <<<<<<< ours
                    total = computeTotal();
            =======
                    total = computeTotal();
                    surplus = computeSurplus();
            >>>>>>> theirs
                }
            }
            """;

    @Test
    @DisplayName("every git-conflicted path is analyzed into one combined report")
    void reviewsEveryGitConflictedPathIntoOneReport() throws Exception {
        Path repoDir = tempDir.resolve("repo");
        try (Git git = Git.init().setDirectory(repoDir.toFile()).call()) {
            // An empty index and no commit: the worktree file is the only place the markers live.
        }
        try (Repository repository = openRepository(repoDir)) {
            DirCacheBuilder builder = repository.lockDirCache().builder();
            builder.add(stagedEntry(repository, "src/A.java", DirCacheEntry.STAGE_2));
            builder.add(stagedEntry(repository, "src/A.java", DirCacheEntry.STAGE_3));
            builder.add(stagedEntry(repository, "src/B.java", DirCacheEntry.STAGE_2));
            builder.add(stagedEntry(repository, "src/B.java", DirCacheEntry.STAGE_3));
            // A clean index entry is not a conflict, and must not be examined.
            builder.add(stagedEntry(repository, "src/Clean.java", DirCacheEntry.STAGE_0));
            builder.commit();
        }
        Files.createDirectories(repoDir.resolve("src"));
        Files.writeString(repoDir.resolve("src/A.java"), UNCLASSIFIED);
        Files.writeString(repoDir.resolve("src/B.java"), UNCLASSIFIED);

        Path report = tempDir.resolve("out/merge-report.json");
        MergeReviewTool.Outcome outcome = MergeReviewTool.review(repoDir, null, report);

        assertEquals(List.of("src/A.java", "src/B.java"), outcome.examined(),
            "the index's conflicted paths, sorted, and nothing else");
        assertEquals(1, outcome.exitCode(), "blocks left for a human are work that remains");
        JsonNode json = new ObjectMapper().readTree(Files.readString(report));
        JsonNode files = json.path("files");
        assertEquals(2, files.size(), "one report entry per examined file: " + json);
        assertEquals(2, json.path("summary").path("leftoverBlocks").asInt(),
            "each file's leftover block is counted in the combined summary: " + json);
        assertEquals("src/A.java", files.get(0).path("filePath").asText());
    }

    @Test
    @DisplayName("the merge's clean half travels with its changes, and conflicted files with theirs")
    void changedFilesTravelWithTheirChanges() throws Exception {
        Path repoDir = tempDir.resolve("merge-repo");
        String main;
        try (Git git = Git.init().setDirectory(repoDir.toFile()).call()) {
            git.getRepository().getConfig().setString("user", null, "name", "merge-test");
            git.getRepository().getConfig().setString("user", null, "email", "merge-test@example.com");
            Files.createDirectories(repoDir.resolve("src"));
            Files.writeString(repoDir.resolve("src/Keep.java"), "a\nb\n");
            Files.writeString(repoDir.resolve("src/A.java"), "a\nb\n");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("base").call();
            main = git.getRepository().getBranch();

            git.checkout().setCreateBranch(true).setName("theirs").call();
            Files.writeString(repoDir.resolve("src/Keep.java"), "a\nb\nc\n");
            Files.writeString(repoDir.resolve("src/A.java"), "a\nX\n");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("theirs").call();

            git.checkout().setName(main).call();
            Files.writeString(repoDir.resolve("src/A.java"), "a\nY\n");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("ours").call();

            ObjectId theirs = git.getRepository().resolve("theirs");
            git.merge().include(theirs).call();
        }

        Path report = tempDir.resolve("out/merge-report.json");
        MergeReviewTool.review(repoDir, null, report);

        JsonNode files = new ObjectMapper().readTree(Files.readString(report)).path("files");
        assertEquals(2, files.size(), "the conflicted file and the clean half git merged alone: " + files);
        JsonNode conflicted = files.get(0);
        assertEquals("src/A.java", conflicted.path("filePath").asText());
        assertEquals(0, conflicted.path("changes").size(),
            "HEAD and the ours side agree around the block, so nothing merged silently there: "
                + conflicted);

        JsonNode clean = files.get(1);
        assertEquals("src/Keep.java", clean.path("filePath").asText());
        JsonNode changes = clean.path("changes");
        assertEquals(1, changes.size(), "git merged one line in alone: " + clean);
        assertEquals("INSERTION", changes.get(0).path("kind").asText());
        assertEquals("c", changes.get(0).path("theirsLines").get(0).asText(), changes.toString());
        assertEquals(0, changes.get(0).path("oursLines").size(), changes.toString());
        // The clean half carries whole sources: the page's single editor set needs the full text of
        // both sides to dim everything outside the selected change.
        assertEquals("a\nb\n", clean.path("sources").path("ours").asText(), clean.toString());
        assertEquals("a\nb\nc\n", clean.path("sources").path("theirs").asText(), clean.toString());
    }

    @Test
    @DisplayName("a repository with nothing conflicted reviews clean and writes an empty file list")
    void cleanRepositoryReviewsClean() throws Exception {
        Path repoDir = tempDir.resolve("clean-repo");
        try (Git git = Git.init().setDirectory(repoDir.toFile()).call()) {
            // Nothing committed, nothing conflicted: an empty review.
        }

        Path report = tempDir.resolve("out/merge-report.json");
        MergeReviewTool.Outcome outcome = MergeReviewTool.review(repoDir, null, report);

        assertEquals(0, outcome.exitCode());
        assertEquals(List.of(), outcome.examined());
        JsonNode json = new ObjectMapper().readTree(Files.readString(report));
        assertEquals(0, json.path("files").size(), "an empty review is still a report: " + json);
    }

    @Test
    @DisplayName("the classpath file is read one entry per line, or platform-separated on one line")
    void classpathFileEntries() throws Exception {
        Path classes = Files.createDirectories(tempDir.resolve("classes"));
        Path file = tempDir.resolve("cp.txt");

        Files.writeString(file, "# the entries, one per line\n" + classes + "\n");
        assertEquals(List.of(classes), MergeReviewTool.parseClasspathFile(file).entries());

        // A missing entry is a reported skip, not a refusal of the whole file: a committed lock carries
        // platform-native jars that cannot exist on this machine (observed 2026-12-24: netty's macos/epoll/
        // kqueue natives in a lock read on Windows). The skip names the entry, so nothing is silent.
        Files.writeString(file, classes + File.pathSeparator + tempDir.resolve("missing-dir"));
        MergeReviewTool.Classpath parsed = MergeReviewTool.parseClasspathFile(file);
        assertEquals(List.of(classes), parsed.entries());
        assertEquals(1, parsed.skipped().size());
        assertTrue(parsed.skipped().get(0).contains("missing-dir"),
            "a missing entry is named, never silently weaker: " + parsed.skipped());

        assertThrows(IllegalArgumentException.class, () -> MergeReviewTool.parseClasspathFile(
            tempDir.resolve("nowhere.txt")), "a missing file is an error, not an empty classpath");
    }

    @Test
    @DisplayName("a Maven coordinate is located in the local repository, and a relative entry against the repo root")
    void coordinateAndRelativeEntries() throws Exception {
        // The shape classpath-lock.txt is written in, and the shape its relative submodule references take:
        // observed 2026-12-24 when a reviewer pasted a lock of coordinates into the review page and the
        // path-only reader refused the whole file on the first colon.
        Path mavenRepo = Files.createDirectories(tempDir.resolve("m2"));
        Path jar = Files.createDirectories(
            mavenRepo.resolve("ch/qos/logback/logback-classic/1.4.5")).resolve("logback-classic-1.4.5.jar");
        Files.writeString(jar, "");
        Path repo = Files.createDirectories(tempDir.resolve("repo"));
        Path classes = Files.createDirectories(repo.resolve("modules/x/target/classes"));
        Path file = tempDir.resolve("cp.txt");

        Files.writeString(file, "ch.qos.logback:logback-classic:1.4.5\nmodules/x/target/classes\n");
        assertEquals(List.of(jar, classes), MergeReviewTool.parseClasspathFile(file, repo, mavenRepo).entries(),
            "the coordinate locates in the local repository; the relative entry against the repository root");

        // A coordinate the repository does not hold is a reported skip naming the place that was looked in,
        // never a refusal of the file: the review still runs on the entries this machine can consult.
        Files.writeString(file, "ch.qos.logback:logback-classic:1.4.5\ncom.example:gone:1.0\n");
        MergeReviewTool.Classpath skipped = MergeReviewTool.parseClasspathFile(file, repo, mavenRepo);
        assertEquals(List.of(jar), skipped.entries());
        assertEquals(1, skipped.skipped().size());
        assertTrue(skipped.skipped().get(0).contains("com.example:gone:1.0"), skipped.skipped().get(0));
        assertTrue(skipped.skipped().get(0).contains("local repository"), skipped.skipped().get(0));
    }

    @Test
    @DisplayName("the conflicted file's own module build output joins the lock entries, test output only for test files")
    void moduleOwnBuildOutputJoinsTheClasspath() throws Exception {
        Path repo = Files.createDirectories(tempDir.resolve("repo"));
        Path module = Files.createDirectories(repo.resolve("modules").resolve("api"));
        Path main = Files.createDirectories(module.resolve("target").resolve("classes"));
        Path test = Files.createDirectories(module.resolve("target").resolve("test-classes"));
        Files.writeString(module.resolve("pom.xml"), "<project/>");
        Path thirdParty = Files.createDirectories(tempDir.resolve("third-party"));
        List<Path> entries = List.of(thirdParty);

        Path mainFile = repo.resolve("modules/api/src/main/java/A.java");
        assertEquals(List.of(thirdParty, main),
            MergeReviewTool.classpathFor(mainFile, repo, entries),
            "a main file sees its module's main output and nothing of the test output");
        Path testFile = repo.resolve("modules/api/src/test/java/B.java");
        assertEquals(List.of(thirdParty, main, test),
            MergeReviewTool.classpathFor(testFile, repo, entries),
            "a test file sees both outputs: tests reference main types, and their own");

        // A file outside any Maven module keeps the entries as they came, and the walk never leaves the
        // repository: a POM above the root belongs to a build that is not this file's.
        assertEquals(entries, MergeReviewTool.classpathFor(
            tempDir.resolve("elsewhere").resolve("src/main/java/C.java"), repo, entries));
    }

    @Test
    @DisplayName("a classpath file alone names the folder to review: the file's own directory")
    void theClasspathFileAloneNamesTheFolder() throws Exception {
        Path lock = tempDir.resolve("modules").resolve("api").resolve("classpath-lock.txt");
        assertEquals(lock.toAbsolutePath().getParent(), MergeReviewTool.defaultRepo(null, lock),
            "the folder is the lock's directory: a lock is written into the module it classifies");
        assertEquals(Path.of("repo"), MergeReviewTool.defaultRepo(Path.of("repo"), lock),
            "a given folder always wins");
        assertNull(MergeReviewTool.defaultRepo(null, null),
            "neither given is a usage error, not an empty review");
    }

    @Test
    @DisplayName("the single-file review runs the folder's pipeline and prints the report's own facts")
    void singleFileReviewRunsTheSamePipelineAndPrintsTheFacts() throws Exception {
        Path repoDir = tempDir.resolve("single-repo");
        try (Git git = Git.init().setDirectory(repoDir.toFile()).call()) {
            // No commit needed: the working-tree file is where the markers live.
        }
        Files.createDirectories(repoDir.resolve("src"));
        Path target = repoDir.resolve("src/A.java");
        Files.writeString(target, UNCLASSIFIED);

        MergeReviewTool.SingleReview single = MergeReviewTool.reviewOne(repoDir, target, null);
        assertEquals("src/A.java", single.relative());
        assertEquals(List.of(), MergeReviewTool.addedModuleOutputs(single),
            "a module-less folder adds nothing to the classpath");

        String printed = print(single);
        assertTrue(printed.contains("file      src/A.java"), printed);
        assertTrue(printed.contains("total = computeTotal();"),
            "the sides travel verbatim, so the CLI shows what each branch did: " + printed);
        assertTrue(printed.contains("leftover"),
            "a block no detector recognises is reported, never a false clean: " + printed);

        // The same entry point on a file without markers says so, instead of analyzing nothing silently.
        Path clean = repoDir.resolve("src/Clean.java");
        Files.writeString(clean, "package demo;\n");
        String cleanPrinted = print(MergeReviewTool.reviewOne(repoDir, clean, null));
        assertTrue(cleanPrinted.contains("no conflict markers"), cleanPrinted);
    }

    @Test
    @DisplayName("the single-file review refuses a file outside the repository folder")
    void singleFileOutsideTheRepositoryIsRefused() throws Exception {
        Path repoDir = tempDir.resolve("single-repo-2");
        try (Git git = Git.init().setDirectory(repoDir.toFile()).call()) {
            // An empty repository: every path the review could take is inside it.
        }
        Path outside = tempDir.resolve("elsewhere").resolve("A.java");
        Files.createDirectories(outside.getParent());
        Files.writeString(outside, UNCLASSIFIED);
        assertThrows(IllegalArgumentException.class, () -> MergeReviewTool.reviewOne(repoDir, outside, null),
            "the relative path, the module walk and the classpath's relative entries are all rooted there");
    }

    @Test
    @DisplayName("the CLI analysis prints the report's own verdict and fix paths, not a second reading")
    void cliAnalysisPrintsTheReportsOwnVerdict() {
        Conflict conflict = new Conflict(ConflictType.STRUCTURAL_CHANGE, "A.java",
            "The set of declared members differs between the branches",
            "", "\t@Override", "\tprivate void added() {\n\t}\n", new Region(890, 905));
        FixPath fixPath = FixPath.builder()
            .conflictType(ConflictType.STRUCTURAL_CHANGE)
            .description("Resolve by hand")
            .options(List.of("Keep the union of members", "Keep only ours"))
            .recommended("Keep the union of members")
            .justification("Both sides inserted at the same point")
            .impact("Requires reviewer time")
            .build();
        ConflictResolution resolution = ConflictResolution.manual(conflict)
            .explanation("The shape is not one any automatic strategy can prove")
            .alternativePaths(List.of(fixPath))
            .build();
        MergeConflictResolver.MergeReport report = new MergeConflictResolver.MergeReport(
            "A.java", List.of(conflict), List.of(resolution), "branch-x");
        MergeReviewTool.SingleReview single = new MergeReviewTool.SingleReview(
            Path.of("."), "A.java", new MergeReviewTool.Classpath(List.of(), List.of()), List.of(), report);

        String printed = print(single);
        assertTrue(printed.contains("STRUCTURAL_CHANGE"), printed);
        assertTrue(printed.contains("shape=UNKNOWN"), printed);
        assertTrue(printed.contains("region=lines 890-905"), printed);
        assertTrue(printed.contains("1: \t@Override"), "the annotation side travels verbatim: " + printed);
        assertTrue(printed.contains("MANUAL"), printed);
        assertTrue(printed.contains("[recommended]"), printed);
    }

    private static String print(MergeReviewTool.SingleReview single) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        MergeReviewTool.printAnalysis(single, new PrintStream(bytes, true, StandardCharsets.UTF_8));
        return bytes.toString(StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("a folder that is not a repository is refused by name")
    void folderThatIsNotARepository() throws Exception {
        IllegalArgumentException missing = assertThrows(IllegalArgumentException.class,
            () -> MergeReviewTool.review(tempDir.resolve("nowhere"), null, tempDir.resolve("r.json")));
        assertTrue(missing.getMessage().contains("does not exist"), missing.getMessage());

        Path plain = Files.createDirectories(tempDir.resolve("plain"));
        IllegalArgumentException notRepo = assertThrows(IllegalArgumentException.class,
            () -> MergeReviewTool.review(plain, null, tempDir.resolve("r.json")));
        assertTrue(notRepo.getMessage().contains("not a git repository"), notRepo.getMessage());
    }

    /** The repository of a folder initialized by {@code Git.init()}, as {@link MergeWorkflowTest} opens it. */
    private static Repository openRepository(Path repoDir) throws java.io.IOException {
        return new FileRepositoryBuilder()
            .setGitDir(repoDir.resolve(".git").toFile())
            .setMustExist(true)
            .build();
    }

    /** A conflict-stage index entry with a real blob behind it, so the cache can be committed. */
    private static DirCacheEntry stagedEntry(Repository repository, String path, int stage) throws Exception {
        ObjectId blob;
        try (ObjectInserter inserter = repository.newObjectInserter()) {
            blob = inserter.insert(Constants.OBJ_BLOB,
                ("content of " + path + " at stage " + stage).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            inserter.flush();
        }
        DirCacheEntry entry = new DirCacheEntry(path);
        entry.setFileMode(FileMode.REGULAR_FILE);
        entry.setStage(stage);
        entry.setObjectId(blob);
        return entry;
    }
}
