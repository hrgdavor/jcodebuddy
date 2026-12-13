package hr.hrg.jcodebuddy.generator;

import hr.hrg.jcodebuddy.watch.FsMetaDaemonDiscovery;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The daemon-side statements of the one lister, against the real Zig fs-meta daemon: the full tree list is
 * the daemon's published state replayed to the settle point, the daemon's events keep the view current, and
 * the list the walk answers is the same list.
 *
 * <p>Opt-in, exactly like the watch module's daemon tests: point {@code FSMETA_BIN} at a built {@code fsmeta}
 * binary and the test starts {@code fsmeta daemon start --foreground} under private runtime and config
 * directories, refreshes (the explicit first publish), adds the root, and asserts. Without {@code FSMETA_BIN}
 * the test is skipped, so the ordinary test run does not depend on a native toolchain.</p>
 *
 * <p>Three statements, in the order the directive gave them (maintainer, 2026-12-12):</p>
 * <ol>
 *   <li><strong>The daemon answers the full list.</strong> The view opened from the daemon's trio and replay
 *       lists {@code src/A.java} and {@code src/B.java} — {@code target/Generated.java} is out even though the
 *       fixture's own {@code .gitignore} does not mention it, because the built-in gitignore-format defaults
 *       are the lister's rules over the daemon's names, not the daemon's scan configuration; and
 *       {@code node_modules/} and {@code *.log} are out by the fixture's own rules.</li>
 *   <li><strong>The events maintain it.</strong> A file created after the publish reaches the view as an
 *       {@code ADDED} event and appears; a deleted file leaves as a {@code DELETED} event. No walk happens in
 *       between — the view is the daemon's state, kept current by its stream.</li>
 *   <li><strong>One answer.</strong> At every point the list served from the daemon's view equals the list
 *       the public face answers (the walk — the test daemon is invisible to default discovery), which is the
 *       agreement the ten disagreeing walkers never had: one rule applied over two name sources.</li>
 * </ol>
 */
class SourceListerDaemonTest {

    @Test
    void theDaemonSeedsTheListAndEventsMaintainIt() throws Exception {
        String binary = System.getenv("FSMETA_BIN");
        Assumptions.assumeTrue(binary != null && Files.isRegularFile(Path.of(binary)),
                "set FSMETA_BIN to the fs-meta Zig binary to run the daemon listing integration");

        Path scratch = shortScratchDirectory();
        Path runtime = Files.createDirectories(scratch.resolve("run"));
        Path config = Files.createDirectories(scratch.resolve("cfg"));
        Path root = Files.createDirectories(scratch.resolve("root"));
        write(root.resolve("src/A.java"), "class A {}\n");
        write(root.resolve("src/B.java"), "class B {}\n");
        // target/ is out by the lister's built-in defaults, not by the fixture's .gitignore — the daemon is
        // a name source, the rules stay the gitignore format's.
        write(root.resolve("target/Generated.java"), "class Generated {}\n");
        write(root.resolve("node_modules/pkg/x.java"), "class X {}\n");
        write(root.resolve("notes.log"), "noise\n");
        write(root.resolve(".gitignore"), "node_modules/\n*.log\n");
        Map<String, String> env = Map.of(
                "FSMETA_RUNTIME_DIR", runtime.toString(),
                "FSMETA_CONFIG_HOME", config.toString());

        Process daemon = null;
        SourceLister.DaemonBackedTree tree = null;
        try {
            // The daemon serves an existing trio; the first publish is an explicit refresh, exactly as the
            // watch module's daemon test does it.
            run(binary, root, env, "refresh", ".");
            daemon = startDaemon(binary, env);
            await(() -> Files.exists(runtime.resolve("daemon.sock")), 20_000, "the daemon control socket");
            run(binary, root, env, "root", "add", root.toString(), "--mode", "always", "--idle", "0");
            FsMetaDaemonDiscovery.Attach attach = awaitAttach(root, env);

            SourceLister.Opened opened = SourceLister.open(root, attach);
            tree = opened.tree();
            assertNotNull(tree, "the daemon should have seeded a view: " + opened.problem());
            assertTrue(tree.healthy(), "the subscription should be running");
            // The await lambdas capture this final copy — the outer variable stays nullable so the finally
            // block can close whatever was opened.
            final SourceLister.DaemonBackedTree view = tree;

            // 1. The daemon answers the full list — built-in defaults over the daemon's names. The fixture's
            // .gitignore governs node_modules/ and *.log; nothing governs the .gitignore file itself (it is not
            // in FsMetaScanOptions.DEFAULT_IGNORED, and git tracks it), so it is in the list — the walk face
            // agrees, which is the invariant step 3 asserts.
            assertEquals(List.of(".gitignore", "src/A.java", "src/B.java"), servedNames(root, view),
                    "the daemon-seeded list must apply the lister's rules over the daemon's names");
            // 3. One answer: the walk face agrees at every point.
            assertEquals(relativeNames(root, SourceLister.files(root)), servedNames(root, view),
                    "the daemon-seeded list and the walk must be the same list");

            // 2. The events maintain it: created after the publish, deleted after that.
            write(root.resolve("src/C.java"), "class C {}\n");
            await(() -> servedNames(root, view).contains("src/C.java"), 20_000,
                    "the daemon's ADDED event to reach the view");
            Files.delete(root.resolve("src/A.java"));
            await(() -> !servedNames(root, view).contains("src/A.java"), 20_000,
                    "the daemon's DELETED event to reach the view");
            assertEquals(List.of(".gitignore", "src/B.java", "src/C.java"), servedNames(root, view),
                    "the maintained view must reflect both events");
            assertEquals(relativeNames(root, SourceLister.files(root)), servedNames(root, view),
                    "the walk face must still agree after the events");
        } finally {
            if (tree != null) {
                tree.close();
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

    /** The list served from the view: the daemon's names through the lister's one rule application. */
    private static List<String> servedNames(Path root, SourceLister.DaemonBackedTree tree) {
        return relativeNames(root, SourceLister.finish(root, tree.currentNames(), null, false));
    }

    private static List<String> relativeNames(Path root, List<Path> files) {
        return files.stream().map(file -> root.relativize(file).toString().replace('\\', '/')).toList();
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
        Path directory = Path.of("target").resolve("p0l-" + Long.toString(System.nanoTime(), 36));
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