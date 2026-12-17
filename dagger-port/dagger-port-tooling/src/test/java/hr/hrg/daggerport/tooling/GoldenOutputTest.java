package hr.hrg.daggerport.tooling;

import hr.hrg.daggerport.tooling.DaggerPortGenerator.OutputFile;
import hr.hrg.daggerport.tooling.DaggerPortGenerator.RenderRequest;
import hr.hrg.daggerport.tooling.DaggerPortGenerator.RenderResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * The step-5 golden fixtures. Every feature fixture under {@code src/test/resources/fixtures}
 * carries an {@code expected/} tree of the emitter's complete output — the {@code Dagger<X>}
 * component implementation and every {@code <Type>_Factory} / {@code <Module>_<Method>Factory} —
 * laid out the way the CLI writes it ({@code expected/<package dirs>/<file>}). Each test renders
 * its fixture and compares file for file, by package-relative path, the file set included: a file
 * the emitter no longer produces, or one it produces that has no golden, fails the test.
 *
 * <p>Regenerating the goldens is a flagged run, not a hand-edit:
 * {@code -Ddaggerport.updateGoldens=true} rewrites {@code expected/} from the current emitter
 * output and deletes files the emitter no longer produces. The working-tree diff that run leaves
 * is the review artifact — the goldens are what the step-6 oracle diff and every later emitter
 * change stand on, so they are trusted only after the shapes are checked against the Dagger
 * oracle, never because a flag said so.</p>
 */
class GoldenOutputTest {

    private static final String FIXTURES = "src/test/resources/fixtures/";

    @Test
    void graphFixtureMatchesItsGoldenOutput(@TempDir Path tmp) throws Exception {
        assertGoldenOutput("graph", tmp);
    }

    @Test
    void defaultBuilderFixtureMatchesItsGoldenOutput(@TempDir Path tmp) throws Exception {
        assertGoldenOutput("defaultbuilder", tmp);
    }

    @Test
    void cycleFixtureMatchesItsGoldenOutput(@TempDir Path tmp) throws Exception {
        assertGoldenOutput("cyc", tmp);
    }

    @Test
    void cycleMultibindingFixtureMatchesItsGoldenOutput(@TempDir Path tmp) throws Exception {
        assertGoldenOutput("cycmb", tmp);
    }

    @Test
    void runnableFixtureMatchesItsGoldenOutput(@TempDir Path tmp) throws Exception {
        assertGoldenOutput("runnable", tmp);
    }

    @Test
    void genericsFixtureMatchesItsGoldenOutput(@TempDir Path tmp) throws Exception {
        assertGoldenOutput("generics", tmp);
    }

    private void assertGoldenOutput(String fixture, Path tmp) throws Exception {
        Path fixtureRoot = Path.of(FIXTURES + fixture);
        Path javaOut = tmp.resolve("out");
        RenderResult result = DaggerPortGenerator.render(new RenderRequest(
                fixtureRoot.resolve("src"), javaOut));
        assertFalse(result.refused(), () -> fixture + " must render cleanly: " + result.divergences());

        Map<String, String> emitted = new TreeMap<>();
        for (OutputFile file : result.files()) {
            emitted.put(relative(javaOut, file.path()), file.text());
        }

        Path expectedRoot = fixtureRoot.resolve("expected");
        if (Boolean.getBoolean("daggerport.updateGoldens")) {
            update(expectedRoot, emitted);
            System.out.println("[goldens] " + fixture + ": wrote " + emitted.size()
                    + " files to " + expectedRoot);
            return;
        }

        Map<String, String> expected = new TreeMap<>();
        try (var walk = Files.walk(expectedRoot)) {
            for (Path path : walk.filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".java")).toList()) {
                expected.put(relative(expectedRoot, path), Files.readString(path));
            }
        }
        assertEquals(expected.keySet(), emitted.keySet(),
                fixture + ": the emitted file set must match the goldens exactly");
        for (String path : expected.keySet()) {
            assertEquals(expected.get(path), emitted.get(path),
                    fixture + ": " + path + " must match its golden");
        }
    }

    /** The rewrite mode of the flag: {@code expected/} becomes exactly what the emitter produced. */
    private void update(Path expectedRoot, Map<String, String> emitted) throws Exception {
        if (Files.isDirectory(expectedRoot)) {
            try (var walk = Files.walk(expectedRoot)) {
                for (Path path : walk.filter(Files::isRegularFile).toList()) {
                    if (!emitted.containsKey(relative(expectedRoot, path))) {
                        Files.delete(path);
                    }
                }
            }
        }
        for (Map.Entry<String, String> file : emitted.entrySet()) {
            Path target = expectedRoot.resolve(file.getKey());
            Files.createDirectories(target.getParent());
            Files.writeString(target, file.getValue(), StandardCharsets.UTF_8);
        }
    }

    private static String relative(Path root, Path path) {
        return root.relativize(path).toString().replace(File.separatorChar, '/');
    }
}