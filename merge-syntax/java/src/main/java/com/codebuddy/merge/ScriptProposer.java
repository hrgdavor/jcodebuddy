// {@link com.codebuddy.merge.ScriptProposer} The repository's structure scripts, as proposals.
package com.codebuddy.merge;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * A {@link ConflictProposer} backed by a project-declared <b>structure script</b>: a Bun
 * JavaScript program the repository's {@code merge-config.json} names ({@link MergeConfig#SCRIPTS_KEY}),
 * which reads one file's structure by its own parsing and answers the conflicts inside it — the
 * ask of 2026-12-28: {@code SampleService.java}'s role pairs are structure, so a conflict in its
 * role list is answerable from structure (both sides' pairs, COUNT = largest ordinal + 1) rather
 * than from text.
 *
 * <h3>The protocol</h3>
 * <p>The script runs from the repository root with ONE JSON object on stdin and writes ONE JSON
 * object on stdout:</p>
 * <pre>
 * {
 *   "filePath":     "src/main/java/.../SampleService.java",
 *   "conflictType": "STRUCTURAL_CHANGE",
 *   "description":  "the conflict's own description",
 *   "region":       {"startLine": 267, "endLine": 318},   // 1-based inclusive, or null
 *   "base":   "...",   // the block's base side (default-style merges carry none: "")
 *   "ours":   "...",   // branch 1's side of the block
 *   "theirs": "...",   // branch 2's side of the block
 *   "fileText": "...", // the WHOLE working-tree file, markers included (null when unreadable)
 *   "repoRoot": "D:/wrk/sync/git/sample-repo"
 * }
 * </pre>
 * <p>The answer:</p>
 * <pre>
 * {"resolvedCode": "...", "explanation": "..."}   // a proposal — one more fix path
 * {"skip": true}                                  // nothing to say about THIS conflict
 * </pre>
 * <p>A blank {@code resolvedCode} is {@code skip} as well: a script that cannot read the block it
 * was asked about says so instead of proposing text it does not understand. stdout is the answer
 * and nothing else — logs belong on stderr, where the failure text picks them up.</p>
 *
 * <h3>What a proposal is, and is not</h3>
 * <p>Exactly what every {@link ConflictProposer} answer is: a fix path on an ESCALATED conflict
 * and a suggestion on the channel, verified as if automatic and labelled with the verdict, never
 * an automatic resolution. A script cannot make this module decide anything; it can only put a
 * structure-reading answer in front of the reviewer beside the tool's own. A script that fails —
 * Bun missing, a timeout, a non-zero exit, stdout that is not JSON — is reported as a failure
 * beside the escalation (the resolver's own handling), never as silence and never as a decision.</p>
 *
 * <h3>Testability</h3>
 * <p>The process is behind {@link Runner}, injected for tests; the default spawns {@code bun} from
 * the PATH. The matching, the input shape and the answer parsing are exercised without a process
 * at all.</p>
 */
public final class ScriptProposer implements ConflictProposer {

    /** How long one script run may take before it is destroyed and reported as a failure. */
    static final long TIMEOUT_MS = 30_000;

    private final Path repoRoot;
    private final MergeConfig.ScriptDecl decl;
    private final Runner runner;

    /** One script run's outcome: the process verdict and both streams, verbatim. */
    public record ScriptResult(int exitCode, String stdout, String stderr) {
    }

    /**
     * The process boundary: run one script with one stdin document, from one working directory.
     * Implementations throw {@link RuntimeException} when the PROGRAM itself fails to run
     * (Bun missing, a timeout) — a script that ran and failed is a {@link ScriptResult} with its
     * non-zero exit, not an exception here.
     */
    public interface Runner {
        ScriptResult run(Path script, Path cwd, String input);
    }

    /** The default runner: {@code bun <script>} from the repository root, stdin written, both streams read. */
    static final Runner BUN = (script, cwd, input) -> {
        Process process;
        try {
            process = new ProcessBuilder("bun", script.toString())
                .directory(cwd.toFile())
                .redirectErrorStream(false)
                .start();
        } catch (IOException failure) {
            throw new RuntimeException("the structure script could not be started (is bun on the PATH?): "
                + script + " — " + failure.getMessage(), failure);
        }
        // stderr is drained beside stdout: a script that fills the stderr pipe while nobody reads
        // it blocks, and its stdout answer would never arrive.
        StringBuilder stderr = new StringBuilder();
        Thread drain = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    stderr.append(line).append('\n');
                }
            } catch (IOException ignored) {
                // A dead process closes the pipe; the exit code below is the verdict.
            }
        }, "script-stderr");
        drain.setDaemon(true);
        drain.start();
        String stdout;
        try (OutputStream stdin = process.getOutputStream()) {
            stdin.write(input.getBytes(StandardCharsets.UTF_8));
        } catch (IOException failure) {
            process.destroyForcibly();
            throw new RuntimeException("the structure script's stdin could not be written: " + failure.getMessage(),
                failure);
        }
        try (BufferedReader reader = new BufferedReader(
            new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            stdout = reader.lines().reduce(new StringBuilder(),
                (text, line) -> text.append(line).append('\n'), StringBuilder::append).toString();
        } catch (IOException failure) {
            process.destroyForcibly();
            throw new RuntimeException("the structure script's stdout could not be read: " + failure.getMessage(),
                failure);
        }
        try {
            if (!process.waitFor(TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                throw new RuntimeException("the structure script timed out after " + TIMEOUT_MS + " ms: " + script);
            }
        } catch (InterruptedException interrupted) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new RuntimeException("the structure script's wait was interrupted: " + script, interrupted);
        }
        try {
            drain.join(TimeUnit.SECONDS.toMillis(5));
        } catch (InterruptedException interrupted) {
            // The stderr drain's last words are not worth blocking the answer for; the exit code is.
            Thread.currentThread().interrupt();
        }
        return new ScriptResult(process.exitValue(), stdout, stderr.toString());
    };

    public ScriptProposer(Path repoRoot, MergeConfig.ScriptDecl decl) {
        this(repoRoot, decl, BUN);
    }

    public ScriptProposer(Path repoRoot, MergeConfig.ScriptDecl decl, Runner runner) {
        if (repoRoot == null || decl == null || runner == null) {
            throw new IllegalArgumentException("a script proposer needs the repository root, the declaration and a runner");
        }
        this.repoRoot = repoRoot.toAbsolutePath().normalize();
        this.decl = decl;
        this.runner = runner;
    }

    /** The declaration this proposer answers from — the review reports which script spoke. */
    public MergeConfig.ScriptDecl declaration() {
        return decl;
    }

    @Override
    public Optional<Proposal> propose(Conflict conflict) {
        if (conflict == null || !decl.matches(conflict.getFilePath())) {
            return Optional.empty();
        }
        ScriptResult result = runner.run(repoRoot.resolve(decl.run()), repoRoot, buildInput(conflict));
        if (result.exitCode() != 0) {
            throw new RuntimeException("the structure script '" + decl.name() + "' (" + decl.run()
                + ") failed with exit " + result.exitCode() + ": " + tail(result.stderr()));
        }
        JsonNode answer = parse(result.stdout());
        JsonNode skip = answer.get("skip");
        if (skip != null && skip.asBoolean(false)) {
            return Optional.empty();
        }
        String code = answer.path("resolvedCode").isString() ? answer.path("resolvedCode").asString() : "";
        if (code.isBlank()) {
            // Nothing to say about THIS block: the escalation stands, and silence is the honest answer.
            return Optional.empty();
        }
        String explanation = answer.path("explanation").isString() ? answer.path("explanation").asString() : "";
        return Optional.of(new Proposal(code, explanation));
    }

    /**
     * The stdin document: the conflict's own facts plus the whole working file, so a script whose
     * answer spans blocks (the sample service’s COUNT sits outside the role-list block) reads the file's
     * structure once and answers every conflict inside it from the same view.
     */
    private String buildInput(Conflict conflict) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("filePath", conflict.getFilePath());
        input.put("conflictType", conflict.getType() == null ? "" : conflict.getType().name());
        input.put("description", conflict.getDescription());
        Region region = conflict.getRegion();
        input.put("region", region != null && region.isKnown()
            ? Map.of("startLine", region.startLine(), "endLine", region.endLine())
            : null);
        input.put("base", nullToEmpty(conflict.getBaseCode()));
        input.put("ours", nullToEmpty(conflict.getBranch1Code()));
        input.put("theirs", nullToEmpty(conflict.getBranch2Code()));
        input.put("fileText", readWorkingFile(conflict.getFilePath()));
        input.put("repoRoot", repoRoot.toString().replace('\\', '/'));
        try {
            return new ObjectMapper().writeValueAsString(input);
        } catch (RuntimeException failure) {
            throw new RuntimeException("the structure script's input could not be serialised: " + failure.getMessage(),
                failure);
        }
    }

    /** The working tree's text of the conflicted file, markers included; null when it cannot be read. */
    private String readWorkingFile(String filePath) {
        try {
            Path file = repoRoot.resolve(filePath);
            return Files.isRegularFile(file) ? Files.readString(file, StandardCharsets.UTF_8) : null;
        } catch (IOException | RuntimeException failure) {
            return null;
        }
    }

    private static String nullToEmpty(String text) {
        return text == null ? "" : text;
    }

    private JsonNode parse(String stdout) {
        JsonNode answer;
        try {
            answer = new ObjectMapper().readTree(stdout == null ? "" : stdout);
        } catch (RuntimeException failure) {
            throw new RuntimeException("the structure script '" + decl.name() + "' wrote something that is not JSON "
                + "on stdout: " + tail(stdout) + " (logs belong on stderr)", failure);
        }
        if (answer == null || !answer.isObject()) {
            throw new RuntimeException("the structure script '" + decl.name() + "' must answer with one JSON object "
                + "on stdout, got: " + tail(stdout));
        }
        return answer;
    }

    /** The last lines of a stream, for a failure text that fits on a report line. */
    private static String tail(String text) {
        if (text == null || text.isBlank()) {
            return "(nothing was written)";
        }
        String[] lines = text.strip().split("\n");
        int from = Math.max(0, lines.length - 3);
        return String.join(" · ", java.util.Arrays.copyOfRange(lines, from, lines.length));
    }
}
