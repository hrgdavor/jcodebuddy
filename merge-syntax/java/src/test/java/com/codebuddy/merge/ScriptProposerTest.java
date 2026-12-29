package com.codebuddy.merge;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The structure-script proposer: the config declaration's matching, the stdin document's shape,
 * the three answers a script may give (a proposal, a skip, a failure), and the fact that a
 * script which does not read a file is never asked about it.
 *
 * <p>The process is behind {@link ScriptProposer.Runner}, so every assertion here runs without
 * Bun or any process at all — the real spawn is one {@code ProcessBuilder} call whose contract
 * these tests pin from the other side.</p>
 */
class ScriptProposerTest {

    @TempDir
    Path tempDir;

    private static final String ROLE_FILE = "src/main/java/com/example/sample/SampleService.java";
    private static final MergeConfig.ScriptDecl DECL =
        new MergeConfig.ScriptDecl("roles", ROLE_FILE, "tools/role-structure.js");

    /** A runner that records what it was asked and answers with a preset result. */
    private static final class FakeRunner implements ScriptProposer.Runner {
        final List<String> inputs = new ArrayList<>();
        final List<Path> scripts = new ArrayList<>();
        final List<Path> cwds = new ArrayList<>();
        ScriptProposer.ScriptResult result = new ScriptProposer.ScriptResult(0, "{}", "");
        RuntimeException failure;

        @Override
        public ScriptProposer.ScriptResult run(Path script, Path cwd, String input) {
            scripts.add(script);
            cwds.add(cwd);
            inputs.add(input);
            if (failure != null) {
                throw failure;
            }
            return result;
        }
    }

    private FakeRunner runner = new FakeRunner();

    private ScriptProposer proposer() {
        return new ScriptProposer(tempDir, DECL, runner);
    }

    private static Conflict conflict(String filePath) {
        return new Conflict(ConflictType.STRUCTURAL_CHANGE, filePath, "both sides rewrote the tail",
            "base-text", "ours-text", "theirs-text", Region.spanning(267, 318));
    }

    @Test
    @DisplayName("a script that does not read the file is never asked about it")
    void unmatchedFileIsNeverAsked() {
        Optional<ConflictProposer.Proposal> answer = proposer().propose(conflict("src/Other.java"));
        assertTrue(answer.isEmpty());
        assertTrue(runner.inputs.isEmpty(), "the script was not run at all");
    }

    @Test
    @DisplayName("a proposal carries the script's code and explanation, from the repo root")
    void proposalFromTheScript() {
        runner.result = new ScriptProposer.ScriptResult(0,
            "{\"resolvedCode\": \"COUNT = 77;\", \"explanation\": \"union assigns 0..76\"}", "");
        Optional<ConflictProposer.Proposal> answer = proposer().propose(conflict(ROLE_FILE));
        assertTrue(answer.isPresent());
        assertEquals("COUNT = 77;", answer.get().resolvedCode());
        assertEquals("union assigns 0..76", answer.get().explanation());
        assertEquals(1, runner.inputs.size());
        assertEquals(tempDir.resolve("tools/role-structure.js"), runner.scripts.get(0));
        assertEquals(tempDir, runner.cwds.get(0), "the script runs from the repository root");
    }

    @Test
    @DisplayName("the stdin document carries the conflict's facts and the whole working file")
    void inputDocumentShape() throws IOException {
        Files.createDirectories(tempDir.resolve("src/main/java/com/example/sample"));
        String workingText = "<<<<<<< HEAD\nCOUNT = 76;\n=======\nCOUNT = 69;\n>>>>>>> DEV\n";
        Files.writeString(tempDir.resolve(ROLE_FILE), workingText, StandardCharsets.UTF_8);
        proposer().propose(conflict(ROLE_FILE));
        JsonNode input = new ObjectMapper().readTree(runner.inputs.get(0));
        assertEquals(ROLE_FILE, input.path("filePath").asString());
        assertEquals("STRUCTURAL_CHANGE", input.path("conflictType").asString());
        assertEquals("both sides rewrote the tail", input.path("description").asString());
        assertEquals(267, input.path("region").path("startLine").asInt());
        assertEquals(318, input.path("region").path("endLine").asInt());
        assertEquals("base-text", input.path("base").asString());
        assertEquals("ours-text", input.path("ours").asString());
        assertEquals("theirs-text", input.path("theirs").asString());
        assertEquals(workingText, input.path("fileText").asString(),
            "the whole working file, markers included — the COUNT answer lives outside this block");
        assertEquals(tempDir.toString().replace('\\', '/'), input.path("repoRoot").asString());
    }

    @Test
    @DisplayName("an unknown region is null, and an unreadable file leaves fileText null")
    void unknownRegionAndMissingFile() {
        Conflict noRegion = new Conflict(ConflictType.STRUCTURAL_CHANGE, ROLE_FILE, "", "", "", "");
        proposer().propose(noRegion);
        // The temp dir has no SampleService.java: fileText is null, not a failure.
        JsonNode input = new ObjectMapper().readTree(runner.inputs.get(0));
        assertTrue(input.path("region").isNull());
        assertTrue(input.path("fileText").isNull());
    }

    @Test
    @DisplayName("skip, a blank code and a missing code are all 'nothing to say'")
    void skipIsSilence() {
        for (String answer : List.of(
            "{\"skip\": true}",
            "{\"resolvedCode\": \"   \"}",
            "{\"explanation\": \"no code\"}",
            "{}")) {
            runner = new FakeRunner();
            runner.result = new ScriptProposer.ScriptResult(0, answer, "");
            assertTrue(proposer().propose(conflict(ROLE_FILE)).isEmpty(),
                "the script said nothing about this conflict: " + answer);
        }
    }

    @Test
    @DisplayName("a non-zero exit is a failure naming the script and its stderr")
    void failedScriptIsAFailure() {
        runner.result = new ScriptProposer.ScriptResult(2, "", "boom: the pairs did not parse");
        RuntimeException failure = assertThrows(RuntimeException.class,
            () -> proposer().propose(conflict(ROLE_FILE)));
        assertTrue(failure.getMessage().contains("roles"), "the refusal names the script: " + failure.getMessage());
        assertTrue(failure.getMessage().contains("exit 2"), failure.getMessage());
        assertTrue(failure.getMessage().contains("boom"), "the script's stderr travels with it: " + failure.getMessage());
    }

    @Test
    @DisplayName("stdout that is not one JSON object is a failure, not a silent skip")
    void malformedAnswerIsAFailure() {
        runner.result = new ScriptProposer.ScriptResult(0, "the pairs are fine, I think", "");
        RuntimeException failure = assertThrows(RuntimeException.class,
            () -> proposer().propose(conflict(ROLE_FILE)));
        assertTrue(failure.getMessage().contains("not JSON"), failure.getMessage());
        runner.result = new ScriptProposer.ScriptResult(0, "[1, 2]", "");
        assertThrows(RuntimeException.class, () -> proposer().propose(conflict(ROLE_FILE)));
    }

    @Test
    @DisplayName("a runner that cannot start the program fails the proposal, never the decision")
    void runnerFailurePropagates() {
        runner.failure = new RuntimeException("is bun on the PATH?");
        RuntimeException failure = assertThrows(RuntimeException.class,
            () -> proposer().propose(conflict(ROLE_FILE)));
        assertEquals("is bun on the PATH?", failure.getMessage());
    }

    @Test
    @DisplayName("the declaration needs a root, a script and a runner")
    void constructorRefusesNulls() {
        assertThrows(IllegalArgumentException.class, () -> new ScriptProposer(null, DECL, runner));
        assertThrows(IllegalArgumentException.class, () -> new ScriptProposer(tempDir, null, runner));
        assertThrows(IllegalArgumentException.class, () -> new ScriptProposer(tempDir, DECL, null));
    }

    @Test
    @DisplayName("the default runner is a real spawn: a missing script fails with a message, not a crash")
    void defaultRunnerReportsSpawnFailures() {
        // bun exists on this machine, but the script does not: the run fails — with bun's own
        // message when the spawn happened, or with the spawn's own when it could not — and the
        // failure is a RuntimeException the resolver's catch turns into a fix path, never a crash.
        ScriptProposer real = new ScriptProposer(tempDir, DECL);
        assertThrows(RuntimeException.class, () -> real.propose(conflict(ROLE_FILE)));
    }
}
