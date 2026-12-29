package com.codebuddy.merge;

import org.eclipse.jgit.dircache.DirCacheBuilder;
import org.eclipse.jgit.dircache.DirCacheEntry;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The regeneration step: guarded by the repository's own index (regenerate AFTER the other
 * conflicts are resolved), runs the config's declared command through an injected runner, and
 * reports what the run left behind by the repository's one content hash. The fake runner keeps
 * the tests free of any build tool: what is under test is the guard, the command's plumbing and
 * the diff — not the generator.
 */
class MergeRegenerateToolTest {

    @TempDir
    Path tempDir;

    private static final String CONFIG = """
            {
              "generated": {
                "handling": "rebuild",
                "prefixes": ["src/generated"],
                "regenerate": "echo regenerated"
              },
              "docs": {
                "handling": "compare-only",
                "prefixes": ["doc/"]
              }
            }
            """;

    /** A conflicted generated file on disk: the markers the precondition resolves away. */
    private static final String CONFLICTED_GENERATED = """
            package p;
            <<<<<<< HEAD
            ours side
            =======
            theirs side
            >>>>>>> theirs
            end;
            """;

    /** A runner that records what ran and does whatever the test told it to do. */
    private static final class FakeRunner implements MergeRegenerateTool.CommandRunner {
        final List<String> commands = new ArrayList<>();
        final List<Path> cwds = new ArrayList<>();
        int exitCode = 0;
        java.util.function.BiConsumer<String, Path> effect = (command, cwd) -> { };

        @Override
        public int run(String command, Path cwd) {
            commands.add(command);
            cwds.add(cwd);
            effect.accept(command, cwd);
            return exitCode;
        }
    }

    @Test
    @DisplayName("the guard refuses while hand-written conflicts are unresolved, and names them")
    void guardRefusesWhileHandWrittenConflictsRemain() throws Exception {
        Path repo = repositoryWithConflicts("src/main/Hand.java", "src/generated/Gen.java");
        Files.writeString(repo.resolve(MergeConfig.FILE_NAME), CONFIG);
        FakeRunner runner = new FakeRunner();

        MergeRegenerateTool.Result result = MergeRegenerateTool.regenerate(
            MergeConfig.load(repo), repo, null, runner);

        assertEquals(1, result.exitCode());
        assertEquals(List.of("src/main/Hand.java"), result.unresolved(),
            "the conflicted path outside every declared set is the refusal; the one inside is not");
        assertTrue(result.regenerations().isEmpty());
        assertTrue(runner.commands.isEmpty(), "a refused run starts no command");
    }

    @Test
    @DisplayName("conflicts inside the declared sets do not stop the run — they are what it overwrites")
    void guardPassesWhenOnlyDeclaredSetsAreConflicted() throws Exception {
        Path repo = repositoryWithConflicts("src/generated/Gen.java");
        Files.writeString(repo.resolve(MergeConfig.FILE_NAME), CONFIG);
        FakeRunner runner = new FakeRunner();

        MergeRegenerateTool.Result result = MergeRegenerateTool.regenerate(
            MergeConfig.load(repo), repo, null, runner);

        assertEquals(0, result.exitCode());
        assertEquals(List.of(), result.unresolved());
        assertEquals(List.of("echo regenerated"), runner.commands);
        assertEquals(repo.toAbsolutePath().normalize(), runner.cwds.get(0),
            "the command runs in the repository root");
    }

    @Test
    @DisplayName("conflicted generated files are resolved to theirs BEFORE the command runs")
    void conflictedGeneratedFilesAreResolvedToTheirsBeforeTheCommand() throws Exception {
        Path repo = repositoryWithConflicts();
        Files.writeString(repo.resolve(MergeConfig.FILE_NAME), CONFIG);
        Files.createDirectories(repo.resolve("src/generated"));
        Files.writeString(repo.resolve("src/generated/Gen.java"), CONFLICTED_GENERATED);
        FakeRunner runner = new FakeRunner();

        MergeRegenerateTool.Result result = MergeRegenerateTool.regenerate(
            MergeConfig.load(repo), repo, null, runner);

        assertEquals(0, result.exitCode());
        assertEquals(List.of("src/generated/Gen.java"),
            result.regenerations().get(0).conflictsResolved(),
            "the precondition names what it resolved");
        assertEquals("package p;\ntheirs side\nend;\n",
            Files.readString(repo.resolve("src/generated/Gen.java")),
            "the generator starts from marker-free sources, theirs standing");
        assertEquals(List.of(), result.regenerations().get(0).changed(),
            "the resolution happens before the snapshot, so the diff is the command's alone");
    }

    @Test
    @DisplayName("a config whose conflictedDefault is ours resolves the conflicts keeping mine")
    void keepMineDefaultResolvesConflictsToOurs() throws Exception {
        Path repo = repositoryWithConflicts();
        Files.writeString(repo.resolve(MergeConfig.FILE_NAME), """
                {
                  "generated": {"handling": "rebuild", "prefixes": ["src/generated"],
                    "regenerate": "echo regenerated", "conflictedDefault": "ours"}
                }
                """);
        Files.createDirectories(repo.resolve("src/generated"));
        Files.writeString(repo.resolve("src/generated/Gen.java"), CONFLICTED_GENERATED);
        FakeRunner runner = new FakeRunner();

        MergeRegenerateTool.Result result = MergeRegenerateTool.regenerate(
            MergeConfig.load(repo), repo, null, runner);

        assertEquals(0, result.exitCode());
        assertEquals("package p;\nours side\nend;\n",
            Files.readString(repo.resolve("src/generated/Gen.java")),
            "the setup the ask names: keep mine for conflicted generated");
    }

    @Test
    @DisplayName("an unterminated conflict block refuses the resolution by name")
    void unterminatedBlockRefuses() throws Exception {
        Path repo = repositoryWithConflicts();
        Files.createDirectories(repo.resolve("src/generated"));
        Files.writeString(repo.resolve("src/generated/Gen.java"),
            "package p;\n<<<<<<< HEAD\nours side\n=======\ntheirs side\n");
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
            () -> MergeRegenerateTool.resolveConflicted(repo, List.of("src/generated/"),
                MergeConfig.CONFLICT_SIDE_THEIRS));
        assertTrue(failure.getMessage().contains("Gen.java"), failure.getMessage());
        assertTrue(failure.getMessage().contains("unterminated"), failure.getMessage());
    }

    @Test
    @DisplayName("the run reports what the command left: changed, added, removed — by hash")
    void theRunReportsWhatChanged() throws Exception {
        Path repo = repositoryWithConflicts();
        Files.writeString(repo.resolve(MergeConfig.FILE_NAME), CONFIG);
        Path generated = repo.resolve("src/generated");
        Files.createDirectories(generated);
        Files.writeString(generated.resolve("Existing.java"), "a\nb\n");
        Files.writeString(generated.resolve("Gone.java"), "x\n");
        FakeRunner runner = new FakeRunner();
        runner.effect = (command, cwd) -> {
            try {
                Files.writeString(cwd.resolve("src/generated/Existing.java"), "a\nc\n");
                Files.delete(cwd.resolve("src/generated/Gone.java"));
                Files.writeString(cwd.resolve("src/generated/New.java"), "n\n");
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        };

        MergeRegenerateTool.Result result = MergeRegenerateTool.regenerate(
            MergeConfig.load(repo), repo, null, runner);

        assertEquals(0, result.exitCode());
        assertEquals(1, result.regenerations().size());
        MergeRegenerateTool.Regeneration regeneration = result.regenerations().get(0);
        assertEquals("generated", regeneration.setName());
        assertEquals("echo regenerated", regeneration.command());
        assertEquals(0, regeneration.commandExitCode());
        assertEquals(List.of("src/generated/Existing.java"), regeneration.changed());
        assertEquals(List.of("src/generated/New.java"), regeneration.added());
        assertEquals(List.of("src/generated/Gone.java"), regeneration.removed());
    }

    @Test
    @DisplayName("a failed command is reported as a failure WITH the diff it left")
    void aFailedCommandIsReportedWithItsDiff() throws Exception {
        Path repo = repositoryWithConflicts();
        Files.writeString(repo.resolve(MergeConfig.FILE_NAME), CONFIG);
        Path generated = repo.resolve("src/generated");
        Files.createDirectories(generated);
        Files.writeString(generated.resolve("Half.java"), "a\n");
        FakeRunner runner = new FakeRunner();
        runner.exitCode = 3;
        runner.effect = (command, cwd) -> {
            try {
                Files.writeString(cwd.resolve("src/generated/Half.java"), "a\nb\n");
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        };

        MergeRegenerateTool.Result result = MergeRegenerateTool.regenerate(
            MergeConfig.load(repo), repo, null, runner);

        assertEquals(1, result.exitCode());
        assertEquals(3, result.regenerations().get(0).commandExitCode());
        assertEquals(List.of("src/generated/Half.java"), result.regenerations().get(0).changed(),
            "a half-run generator's writes are exactly what the reviewer needs to see");
    }

    @Test
    @DisplayName("--set regenerates one named rebuild set; the others refuse by name")
    void setFilterNamesTheSet() throws Exception {
        Path repo = repositoryWithConflicts();
        Files.writeString(repo.resolve(MergeConfig.FILE_NAME), """
                {
                  "generated": {"handling": "rebuild", "prefixes": ["src/generated"], "regenerate": "echo one"},
                  "other": {"handling": "rebuild", "prefixes": ["other/gen"], "regenerate": "echo two"},
                  "docs": {"handling": "compare-only", "prefixes": ["doc/"]}
                }
                """);
        FakeRunner runner = new FakeRunner();

        MergeRegenerateTool.Result result = MergeRegenerateTool.regenerate(
            MergeConfig.load(repo), repo, "other", runner);
        assertEquals(List.of("echo two"), runner.commands);
        assertEquals("other", result.regenerations().get(0).setName());

        IllegalArgumentException compareOnly = assertThrows(IllegalArgumentException.class,
            () -> MergeRegenerateTool.regenerate(MergeConfig.load(repo), repo, "docs", runner));
        assertTrue(compareOnly.getMessage().contains("compare-only"), compareOnly.getMessage());
        IllegalArgumentException unknown = assertThrows(IllegalArgumentException.class,
            () -> MergeRegenerateTool.regenerate(MergeConfig.load(repo), repo, "nowhere", runner));
        assertTrue(unknown.getMessage().contains("generated"), "the refusal names the declared sets");
        assertTrue(unknown.getMessage().contains("other"), unknown.getMessage());
    }

    @Test
    @DisplayName("a rebuild set without a command, and a config without one, refuse by name")
    void missingSetOrCommandRefuses() throws Exception {
        Path repo = repositoryWithConflicts();
        Files.writeString(repo.resolve(MergeConfig.FILE_NAME),
            "{\"generated\": {\"handling\": \"rebuild\", \"prefixes\": [\"src/generated\"]}}");
        IllegalArgumentException missing = assertThrows(IllegalArgumentException.class,
            () -> MergeRegenerateTool.regenerate(MergeConfig.load(repo), repo, null, new FakeRunner()));
        assertTrue(missing.getMessage().contains("declares no 'regenerate' command"), missing.getMessage());

        Files.writeString(repo.resolve(MergeConfig.FILE_NAME),
            "{\"docs\": {\"handling\": \"compare-only\", \"prefixes\": [\"doc/\"]}}");
        IllegalArgumentException none = assertThrows(IllegalArgumentException.class,
            () -> MergeRegenerateTool.regenerate(MergeConfig.load(repo), repo, null, new FakeRunner()));
        assertTrue(none.getMessage().contains("no rebuild set"), none.getMessage());
    }

    @Test
    @DisplayName("the file hash is the repository's one: CRLF and LF of the same content are equal")
    void fileHashNormalisesEndings() throws Exception {
        Path file = tempDir.resolve("A.java");
        Files.writeString(file, "a\r\nb\r\n");
        String crlf = MergeRegenerateTool.fileHash(file);
        Files.writeString(file, "a\nb\n");
        assertEquals(crlf, MergeRegenerateTool.fileHash(file),
            "a regeneration that only renormalised endings is not a change (AGENTS.md § 0.1)");
        Files.writeString(file, "a\nc\n");
        assertTrue(!crlf.equals(MergeRegenerateTool.fileHash(file)), "real content changes the hash");
    }

    /** An initialized repository, with the given paths staged as conflict entries when named. */
    private Path repositoryWithConflicts(String... conflictedPaths) throws Exception {
        Path repo = Files.createDirectories(tempDir.resolve("repo-" + System.nanoTime()));
        try (Git git = Git.init().setDirectory(repo.toFile()).call()) {
            // No commit is needed: the stage-2/stage-3 index entries are the conflicted set.
        }
        if (conflictedPaths.length > 0) {
            try (Repository repository = new FileRepositoryBuilder()
                    .setGitDir(repo.resolve(".git").toFile()).setMustExist(true).build()) {
                DirCacheBuilder builder = repository.lockDirCache().builder();
                for (String path : conflictedPaths) {
                    builder.add(stagedEntry(repository, path, DirCacheEntry.STAGE_2));
                    builder.add(stagedEntry(repository, path, DirCacheEntry.STAGE_3));
                }
                builder.commit();
            }
        }
        return repo;
    }

    private static DirCacheEntry stagedEntry(Repository repository, String path, int stage) throws Exception {
        ObjectId blob;
        try (ObjectInserter inserter = repository.newObjectInserter()) {
            blob = inserter.insert(Constants.OBJ_BLOB,
                ("content of " + path + " at stage " + stage).getBytes(StandardCharsets.UTF_8));
            inserter.flush();
        }
        DirCacheEntry entry = new DirCacheEntry(path);
        entry.setFileMode(FileMode.REGULAR_FILE);
        entry.setStage(stage);
        entry.setObjectId(blob);
        return entry;
    }
}