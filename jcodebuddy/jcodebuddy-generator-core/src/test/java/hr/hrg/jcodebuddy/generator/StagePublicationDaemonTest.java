package hr.hrg.jcodebuddy.generator;

import hr.hrg.fsmeta.FsMetaEntry;
import hr.hrg.fsmeta.FsMetaLoad;
import hr.hrg.fsmeta.FsMetaPair;
import hr.hrg.jcodebuddy.engine.index.ContentHash;
import hr.hrg.jcodebuddy.watch.FsMetaClient;
import hr.hrg.jcodebuddy.watch.FsMetaDaemonDiscovery;
import hr.hrg.jcodebuddy.watch.FsMetaDaemonWatch;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P3's publication evidence, against the real Zig fs-meta daemon: a build step's written artifacts are offered
 * over fs-meta with their identities, and the identity check is proven — a stale identity never enters the
 * stage state, because the daemon verifies the stat against {@code size_bytes} and {@code mtime_ns} and falls
 * back to hashing the file itself when they differ (FORMAT.socket.md § APP_BATCHES; the same rule the
 * facility applies to its own handoff bytes in {@code SourceStoreTest}'s tampered-handoff statement — the
 * daemon side and the consumer side of one check).
 *
 * <p>Opt-in, exactly like this module's other daemon tests: point {@code FSMETA_BIN} at a built {@code fsmeta}
 * binary and the test starts {@code fsmeta daemon start --foreground} under private runtime and config
 * directories, refreshes (the explicit first publish), adds the root, and asserts. Without {@code FSMETA_BIN}
 * the test is skipped, so the ordinary test run does not depend on a native toolchain.</p>
 *
 * <p>The statements, in order:</p>
 * <ol>
 *   <li><strong>The publication goes out.</strong> A build step writes its artifacts through the facility
 *       ({@link SourceStore}, {@code CACHED}) — the write face records the bytes with their WyHash — and the
 *       stage declaration in {@code .fs-meta/build.json} (fs-meta's stage contract: each stage declares its
 *       output folders; a root without staged builds refuses the frames) lets
 *       {@link FsMetaDaemonWatch#publishStageFiles} carry them as an app batch with
 *       {@link FsMetaDaemonWatch.StageFile.Identity}(hash, size, mtimeNs) — the WyHash of the raw bytes, the
 *       size and the modification time, the carrier {@code IncrementalBuildService} uses for compiled
 *       classes. The frames go out on the open connection.</li>
 *   <li><strong>The artifact is in the bus's durable record.</strong> After {@code APP_BATCH_END ok} the
 *       daemon merges stage-owned names into {@code .fs-meta/stages/01/} and commits the stage state — the
 *       sorted, durable form of what the build step produced. The test reads it with the fs-meta library's
 *       own reader: the artifact is there, described by its true identity.</li>
 *   <li><strong>The identity check is proven.</strong> A second file is published with a <em>stale</em>
 *       identity — its bytes change after the identity was computed, so the published identity no longer
 *       describes the file. The daemon's stat verification fails, it falls back to hashing the file itself,
 *       and the stage state carries the file's current bytes' hash, never the stale one's: "a stale identity
 *       can never enter the stage state".</li>
 * </ol>
 */
class StagePublicationDaemonTest {

    private static final String GENERATED = "class Generated {}\n";
    /** The stale file's original bytes — the identity below is computed from them. */
    private static final String STALE_ORIGINAL = "class Stale {}\n";
    /** The tampered bytes: the file moves after its identity was computed, so the published identity is stale. */
    private static final String STALE_TAMPERED = "class Stale { int tampered = 1; }\n";

    /**
     * The stage declaration the publication needs: stage 1 — the level {@link FsMetaDaemonWatch} publishes at
     * ({@code STAGE_LEVEL + 1}) — declares its output folder, and {@code hash} is {@code none} because the
     * publication identity is the WyHash of the raw bytes; {@code none} keeps the daemon's own fallback hash
     * the same value, so the identity check is the only variable. (fs-meta's stage contract: the declared
     * folders are excluded from the root walk — generated output is not a source — and scanned only by the
     * stage's state.)
     */
    private static final String BUILD_JSON = """
            {
              "version": 1,
              "stages": [
                { "stage": 1, "folders": ["build/gen/"], "hash": "none" }
              ]
            }
            """;

    @Test
    void theBuildStepsOutputIsPublishedWithItsIdentityAndAStaleIdentityNeverEnters() throws Exception {
        String binary = System.getenv("FSMETA_BIN");
        Assumptions.assumeTrue(binary != null && Files.isRegularFile(Path.of(binary)),
                "set FSMETA_BIN to the fs-meta Zig binary to run the daemon publication integration");

        Path scratch = shortScratchDirectory();
        Path runtime = Files.createDirectories(scratch.resolve("run"));
        Path config = Files.createDirectories(scratch.resolve("cfg"));
        Path root = Files.createDirectories(scratch.resolve("root"));
        Path derived = Files.createDirectories(scratch.resolve("derived"));
        write(root.resolve("src/A.java"), "class A {}\n");
        write(root.resolve(".fs-meta").resolve("build.json"), BUILD_JSON);
        Map<String, String> env = Map.of(
                "FSMETA_RUNTIME_DIR", runtime.toString(),
                "FSMETA_CONFIG_HOME", config.toString());

        Process daemon = null;
        FsMetaDaemonWatch watch = null;
        try {
            // The daemon serves an existing trio; the first publish is an explicit refresh, exactly as the
            // watch module's daemon tests do it. The stage declaration is in place before the daemon starts.
            run(binary, root, env, "refresh", ".");
            daemon = startDaemon(binary, env);
            await(() -> Files.exists(runtime.resolve("daemon.sock")), 20_000, "the daemon control socket");
            run(binary, root, env, "root", "add", root.toString(), "--mode", "always", "--idle", "0");
            FsMetaDaemonDiscovery.Attach attach = awaitAttach(root, env);

            // The build step writes its artifacts through the facility: the write face records the bytes with
            // their WyHash — the handoff a later builder consumes without a disk read.
            SourceStore store = SourceStore.cached(root, derived);
            Path generated = root.resolve("build/gen/Generated.java");
            Path stale = root.resolve("build/gen/Stale.java");
            store.write(generated, GENERATED);
            store.write(stale, STALE_ORIGINAL);

            // The identities the build step publishes: the WyHash of the raw bytes, the size, the modification
            // time — the carrier IncrementalBuildService uses for compiled classes. The stale file's identity
            // is computed now, from the original bytes; the tamper below makes it stale.
            FsMetaDaemonWatch.StageFile.Identity generatedIdentity = identityOf(generated);
            FsMetaDaemonWatch.StageFile.Identity staleIdentity = identityOf(stale);
            // The facility's write record and the publication carrier are the same identity: for LF-only text
            // the raw bytes and the LF-normalised bytes are the same bytes, so the recorded checksum and the
            // published hash are one value in two representations.
            assertEquals(String.format("%016x", generatedIdentity.hash()), ContentHash.of(generated),
                    "the facility's write record and the publication identity must be one hash");

            // The tamper: the file moves behind the producer's back, so its published identity no longer
            // describes it — the size moves with the content, which is what the daemon's stat check sees.
            Files.writeString(stale, STALE_TAMPERED, StandardCharsets.UTF_8);

            // The build step offers its written artifacts over fs-meta, with their identities. The daemon is
            // the only trio writer; this is the app-batch publication — the cooperation bus's carrier for
            // "what this build step produced" — on the connection the watch already holds.
            watch = new FsMetaDaemonWatch(null, attach.location().socket(), FsMetaClient.LATEST, batch -> { });
            watch.start();
            boolean published = watch.publishStageFiles(List.of(
                    new FsMetaDaemonWatch.StageFile("build/gen/Generated.java", generatedIdentity),
                    new FsMetaDaemonWatch.StageFile("build/gen/Stale.java", staleIdentity)));
            assertTrue(published, "the publication frames must go out on the open connection");

            // The artifact is in the bus's durable record: after APP_BATCH_END ok the daemon merges the
            // stage-owned names into .fs-meta/stages/01/ and commits the stage state — the sorted, durable
            // form of what the build step produced, read here with the fs-meta library's own reader.
            FsMetaPair state = awaitStageState(root);
            FsMetaEntry generatedEntry = state.entryOrNull("build/gen/Generated.java");
            assertNotNull(generatedEntry, "the build step's artifact must be in the stage state");
            assertEquals(generatedIdentity.hash(), generatedEntry.contentHash(),
                    "the artifact must be recorded with its true identity");
            assertEquals(Files.size(generated), generatedEntry.sizeBytes());

            // The identity check, proven: the stale identity never enters the stage state. The daemon's stat
            // verification failed (the file's size moved), it fell back to hashing the file itself, and the
            // record carries the current bytes' hash — not the stale one's.
            FsMetaEntry staleEntry = state.entryOrNull("build/gen/Stale.java");
            assertNotNull(staleEntry, "the tampered file must still be recorded, with its true identity");
            assertEquals(rawHash(stale), staleEntry.contentHash(),
                    "a stale identity must never enter the stage state: the daemon falls back to hashing the file itself");
            assertNotEquals(staleIdentity.hash(), staleEntry.contentHash(),
                    "the tampered file must not be recorded with its stale hash");
        } finally {
            if (watch != null) {
                watch.stop();
            }
            if (daemon != null) {
                stopDaemon(binary, env);
                daemon.destroy();
                if (!daemon.waitFor(5, TimeUnit.SECONDS)) {
                    daemon.destroyForcibly();
                }
            }
            deleteRecursively(scratch);
        }
    }

    // ---------- harness (the module's daemon-test pattern) ----------

    /** Waits for the stage state's commit — {@code files.json} is written last — and reads it with the library's reader. */
    private static FsMetaPair awaitStageState(Path root) throws Exception {
        Path directory = root.resolve(".fs-meta").resolve("stages").resolve("01");
        await(() -> Files.isRegularFile(directory.resolve("files.json")), 20_000, "the stage state commit");
        FsMetaPair[] pair = new FsMetaPair[1];
        await(() -> {
            try {
                FsMetaLoad load = FsMetaPair.load(directory);
                if (load.ok()) {
                    pair[0] = load.pair();
                    return true;
                }
                return false;
            } catch (IOException notReadableYet) {
                return false;
            }
        }, 20_000, "the stage state to read and validate");
        return pair[0];
    }

    /**
     * The identity a produced file is published with: the WyHash of its raw bytes, its size, and its
     * modification time — the same computation {@code IncrementalBuildService.identityOf} uses.
     */
    private static FsMetaDaemonWatch.StageFile.Identity identityOf(Path file) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        long hash = hr.hrg.wyhash.Wyhash64.hash(0, bytes);
        java.time.Instant instant = Files.getLastModifiedTime(file).toInstant();
        long mtimeNs = instant.getEpochSecond() * 1_000_000_000L + instant.getNano();
        return new FsMetaDaemonWatch.StageFile.Identity(hash, bytes.length, mtimeNs);
    }

    /** The WyHash of the file's raw bytes — the repository's one content hash (AGENTS.md § 0.1), unnormalised. */
    private static long rawHash(Path file) throws IOException {
        return hr.hrg.wyhash.Wyhash64.hash(0, Files.readAllBytes(file));
    }

    private static void write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    /** Waits until discovery finds the daemon serving the root — the roots.json record is the authority. */
    private static FsMetaDaemonDiscovery.Attach awaitAttach(Path root, Map<String, String> env) throws Exception {
        FsMetaDaemonDiscovery.Attach[] found = new FsMetaDaemonDiscovery.Attach[1];
        await(() -> {
            FsMetaDaemonDiscovery.Attach attach = FsMetaDaemonDiscovery.discover(root, env, isWindows());
            if (attach.attached()) {
                found[0] = attach;
                return true;
            }
            return false;
        }, 20_000, "discovery to find the daemon serving the root");
        return found[0];
    }

    /** A short path under the module's target: AF_UNIX limits the socket path to about a hundred characters. */
    private static Path shortScratchDirectory() throws IOException {
        Path directory = Path.of("target").resolve("pub-" + Long.toString(System.nanoTime(), 36));
        Files.createDirectories(directory);
        return directory.toAbsolutePath();
    }

    private static Process startDaemon(String binary, Map<String, String> env) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(binary, "daemon", "start", "--foreground");
        builder.environment().putAll(env);
        builder.redirectErrorStream(true);
        Process daemon = builder.start();
        Thread drain = new Thread(() -> {
            try (var input = daemon.getInputStream()) {
                input.transferTo(OutputStream.nullOutputStream());
            } catch (IOException ignored) {
                // The process is being stopped; there is nothing to report here.
            }
        }, "fsmeta-daemon-output");
        drain.setDaemon(true);
        drain.start();
        return daemon;
    }

    private static void run(String binary, Path directory, Map<String, String> env, String... arguments)
            throws Exception {
        List<String> command = new ArrayList<>();
        command.add(binary);
        command.addAll(List.of(arguments));
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(directory.toFile());
        builder.environment().putAll(env);
        builder.redirectErrorStream(true);
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exit = process.waitFor();
        if (exit != 0) {
            throw new AssertionError("fsmeta " + String.join(" ", arguments) + " exited " + exit + ": " + output);
        }
    }

    private static void stopDaemon(String binary, Map<String, String> env) {
        try {
            ProcessBuilder builder = new ProcessBuilder(binary, "daemon", "stop");
            builder.environment().putAll(env);
            builder.redirectErrorStream(true);
            Process stop = builder.start();
            stop.getInputStream().readAllBytes();
            stop.waitFor(5, TimeUnit.SECONDS);
        } catch (Exception ignored) {
            // The daemon is destroyed below regardless; a failed stop must not mask the assertion.
        }
    }

    private static void await(java.util.function.BooleanSupplier condition, long timeoutMs, String what)
            throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("timed out after " + timeoutMs + " ms waiting for " + what);
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win");
    }

    private static void deleteRecursively(Path root) {
        if (!Files.exists(root)) {
            return;
        }
        try (var paths = Files.walk(root)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // Best effort; a leaked scratch directory must not mask the assertion.
                }
            });
        } catch (IOException ignored) {
            // Same.
        }
    }
}