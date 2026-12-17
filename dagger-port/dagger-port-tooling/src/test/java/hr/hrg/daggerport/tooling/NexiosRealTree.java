package hr.hrg.daggerport.tooling;

import hr.hrg.daggerport.tooling.DaggerPortGenerator.OutputFile;
import hr.hrg.daggerport.tooling.DaggerPortGenerator.RenderRequest;
import hr.hrg.daggerport.tooling.DaggerPortGenerator.RenderResult;
import hr.hrg.daggerport.tooling.read.TypeOracle;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The real nexios tree as a shared test fixture: one cached render of the whole production source
 * tree, plus the committed Dagger 2.55 output every real-tree test measures against. Discovery
 * over ~4600 sources takes minutes, so the render happens once per JVM and every test consumes
 * the same {@link RenderResult} — which also keeps the smoke stats and the oracle diff looking at
 * byte-identical output.
 *
 * <p>The oracle is {@code nexios-server/src/generated/java}, the Dagger output committed to git:
 * its Dagger surface is the {@code Dagger<X>} implementations plus every {@code <Type>_Factory} /
 * {@code <Module>_<Method>Factory} (458 + 133 + 2 on today's tree); the entity processors' files
 * ({@code *Meta}, {@code *Immutable}, ...) come from other processors and are out of scope.</p>
 */
final class NexiosRealTree {

    static final Path NEXIOS_SRC = Path.of("D:/wrk/sync/git/nexios-server/src/main/java");
    static final Path NEXIOS_CLASSPATH = Path.of(
            "D:/wrk/sync/git/nexios-server/.jcodebuddy/cache/incremental-build/compile-classpath.txt");
    static final Path ORACLE = Path.of("D:/wrk/sync/git/nexios-server/src/generated/java");

    /** Where the cached render's files are addressed — and dumped by the oracle diff for offline re-diffs. */
    static final Path JAVA_OUT = Path.of("target/oracle-diff/output");

    private static RenderResult cached;

    private NexiosRealTree() {
    }

    /** Whether both the source tree and the oracle are on this machine. */
    static boolean present() {
        return Files.isDirectory(NEXIOS_SRC) && Files.isDirectory(ORACLE);
    }

    /** The one render of the real tree, shared by every test in the JVM. */
    static synchronized RenderResult render() throws Exception {
        if (cached == null) {
            cached = DaggerPortGenerator.render(new RenderRequest(NEXIOS_SRC, JAVA_OUT, oracle()));
        }
        return cached;
    }

    private static TypeOracle oracle() throws Exception {
        List<Path> entries = new ArrayList<>();
        if (Files.isRegularFile(NEXIOS_CLASSPATH)) {
            for (String line : Files.readAllLines(NEXIOS_CLASSPATH)) {
                String entry = line.trim();
                if (!entry.isEmpty()) {
                    entries.add(Path.of(entry));
                }
            }
        }
        return TypeOracle.ofClasspathAndJdk(entries);
    }

    /** The oracle's Dagger surface, keyed by package-relative path. */
    static Map<String, String> oracleFiles() throws Exception {
        Map<String, String> files = new TreeMap<>();
        try (var walk = Files.walk(ORACLE)) {
            for (Path path : walk.filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> isDaggerSurface(path.getFileName().toString()))
                    .toList()) {
                files.put(relative(ORACLE, path), Files.readString(path, StandardCharsets.UTF_8));
            }
        }
        return files;
    }

    /** The render keyed by package-relative path, addressed the way the CLI writes it. */
    static Map<String, String> renderedFiles(RenderResult result) {
        Map<String, String> files = new TreeMap<>();
        for (OutputFile file : result.files()) {
            files.put(relative(JAVA_OUT, file.path()), file.text());
        }
        return files;
    }

    private static boolean isDaggerSurface(String fileName) {
        return fileName.startsWith("Dagger") || fileName.endsWith("Factory.java");
    }

    static String relative(Path root, Path path) {
        return root.relativize(path).toString().replace(File.separatorChar, '/');
    }
}