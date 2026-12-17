package hr.hrg.daggerport.tooling;

import hr.hrg.daggerport.tooling.DaggerPortGenerator.OutputFile;
import hr.hrg.daggerport.tooling.DaggerPortGenerator.RenderRequest;
import hr.hrg.daggerport.tooling.DaggerPortGenerator.RenderResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The step-5 compile-and-run step. A golden file only proves the emitter wrote what it meant to;
 * this proves what it wrote is Java the real Dagger 2.55 runtime accepts — and, for the
 * {@code runnable} fixture, that the component it builds actually injects. The fixture's own
 * sources and the emitter's output are compiled as one unit in-process with {@code javac} (the
 * {@code CompileHarness} pattern hipster-entity-tooling established) against the runtime jars
 * located on this module's own test classpath, with zero tolerated diagnostics. The
 * {@code runnable} component is then built through its {@code @Component.Builder}
 * in a classloader over the compiled classes, and a {@code Runner} compiled alongside the fixture
 * asserts the runtime contract: the {@code @BindsInstance} values reach their consumers, the
 * class-level {@code @Singleton} caches, {@code dagger.Lazy} resolves on demand, both multibinding
 * kinds aggregate, and the builder refuses to build without its required instances.
 */
class GeneratedCodeCompileRunTest {

    /** Every golden fixture: its hand-written sources plus the emitted code must compile as one unit. */
    private static final List<String> COMPILED_FIXTURES =
            List.of("graph", "defaultbuilder", "cyc", "cycmb", "runnable", "generics");

    /**
     * The runtime contract of the {@code runnable} fixture, as source: compiled together with the
     * fixture and its generated code, then executed. It is a fixture source rather than test code
     * because it must see the generated {@code DaggerRunnableComponent} and the demo types — both
     * of which exist only inside the compiled output.
     */
    private static final String RUNNER_SOURCE = """
            package demo;

            import java.util.Objects;
            import java.util.Set;

            public class Runner {

                public static void main(String[] args) {
                    RunnableComponent component = DaggerRunnableComponent.builder()
                            .orgId(42L)
                            .name("n")
                            .build();

                    assertEquals(42L, component.orgContext().orgId(),
                            "the @BindsInstance @Named value reaches the provides method");
                    assertSame(component.widget(), component.widget(),
                            "the class-level @Singleton Widget is cached");
                    assertSame(component.orgContext(), component.widget().orgContext(),
                            "the scoped OrgContext instance reaches Widget");
                    assertEquals("n", component.widget().namedThingName(),
                            "the dagger.Lazy constructor parameter resolves on demand");
                    assertEquals("n", component.namedThing().name(),
                            "the @Named constructor parameter receives the @BindsInstance value");
                    assertEquals(Set.of("y-42"), component.labels(),
                            "the @IntoSet instance contribution is aggregated");
                    assertEquals(Set.of(new Tag("a"), new Tag("b")), component.tags(),
                            "the @ElementsIntoSet collection contribution is aggregated");

                    try {
                        DaggerRunnableComponent.builder().build();
                        throw new AssertionError("the builder must require the orgId @BindsInstance");
                    } catch (IllegalStateException expected) {
                        assertEquals("java.lang.Long must be set", expected.getMessage(),
                                "the builder requirement names the missing type");
                    }
                    try {
                        DaggerRunnableComponent.builder().orgId(42L).build();
                        throw new AssertionError("the builder must require the name @BindsInstance");
                    } catch (IllegalStateException expected) {
                        assertEquals("java.lang.String must be set", expected.getMessage(),
                                "the builder requirement names the missing type");
                    }
                }

                private static void assertEquals(Object expected, Object actual, String what) {
                    if (!Objects.equals(expected, actual)) {
                        throw new AssertionError(what + ": expected <" + expected + "> but was <" + actual + ">");
                    }
                }

                private static void assertSame(Object expected, Object actual, String what) {
                    if (expected != actual) {
                        throw new AssertionError(what + ": expected and actual are different instances");
                    }
                }
            }
            """;

    @Test
    void everyFixturesGeneratedCodeCompilesAgainstTheDaggerRuntime(@TempDir Path tmp) throws Exception {
        List<String> failures = new ArrayList<>();
        for (String fixture : COMPILED_FIXTURES) {
            try {
                compileFixture(fixture, Map.of(), tmp);
            } catch (AssertionError failure) {
                // The assertion messages already name the fixture.
                failures.add(failure.getMessage());
            } catch (Exception failure) {
                failures.add(fixture + ": " + failure);
            }
        }
        assertTrue(failures.isEmpty(), "generated source must compile, per fixture:"
                + System.lineSeparator() + String.join(System.lineSeparator(), failures));
    }

    @Test
    void runnableComponentBuildsAndInjects(@TempDir Path tmp) throws Exception {
        Path classes = compileFixture("runnable", Map.of("Runner.java", RUNNER_SOURCE), tmp);
        try (URLClassLoader loader = new URLClassLoader(new URL[]{classes.toUri().toURL()},
                GeneratedCodeCompileRunTest.class.getClassLoader())) {
            Class<?> runner = loader.loadClass("demo.Runner");
            try {
                runner.getMethod("main", String[].class).invoke(null, (Object) new String[0]);
            } catch (InvocationTargetException wrapped) {
                Throwable cause = wrapped.getCause();
                if (cause instanceof Exception failure) {
                    throw failure;
                }
                throw new AssertionError(cause);
            }
        }
    }

    /**
     * Renders one fixture, writes its sources, the emitter's output and any {@code extra} sources
     * under a per-fixture directory of {@code tmpRoot}, compiles them all with {@code javac}
     * against the Dagger runtime jars, and asserts the compile produced zero diagnostics.
     *
     * @return the directory the classes were written to
     */
    private Path compileFixture(String fixture, Map<String, String> extra, Path tmpRoot) throws Exception {
        Path base = tmpRoot.resolve(fixture);
        Path fixtureRoot = Path.of("src/test/resources/fixtures/" + fixture);
        Path javaOut = base.resolve("java-out");
        RenderResult result = DaggerPortGenerator.render(new RenderRequest(
                fixtureRoot.resolve("src"), javaOut));
        assertFalse(result.refused(), () -> fixture + " must render cleanly: " + result.divergences());

        List<Path> sources = new ArrayList<>(javaSourcesUnder(fixtureRoot.resolve("src")));
        for (OutputFile file : result.files()) {
            Files.createDirectories(file.path().getParent());
            Files.writeString(file.path(), file.text(), StandardCharsets.UTF_8);
            sources.add(file.path());
        }
        Path extraRoot = base.resolve("extra-src");
        for (Map.Entry<String, String> source : extra.entrySet()) {
            Files.createDirectories(extraRoot);
            Path file = extraRoot.resolve(source.getKey());
            Files.writeString(file, source.getValue(), StandardCharsets.UTF_8);
            sources.add(file);
        }

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "the tests must run on a JDK that carries javac");
        Path outputDir = Files.createDirectories(base.resolve("classes"));
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        List<String> options = List.of("-d", outputDir.toString(),
                "-classpath", runtimeClasspath(), "-proc:none", "-encoding", "UTF-8");
        boolean compiled;
        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(null, null, null)) {
            Iterable<? extends JavaFileObject> units = fileManager.getJavaFileObjectsFromFiles(
                    sources.stream().map(Path::toFile).toList());
            compiled = compiler.getTask(null, fileManager, diagnostics, options, null, units).call();
        }
        List<String> printed = diagnostics.getDiagnostics().stream()
                .filter(diagnostic -> diagnostic.getKind() == Diagnostic.Kind.ERROR
                        || diagnostic.getKind() == Diagnostic.Kind.WARNING
                        || diagnostic.getKind() == Diagnostic.Kind.MANDATORY_WARNING)
                .map(diagnostic -> diagnostic.getKind() + " "
                        + (diagnostic.getSource() == null ? ""
                                : diagnostic.getSource().getName() + ":" + diagnostic.getLineNumber() + ": ")
                        + diagnostic.getMessage(null))
                .toList();
        assertTrue(compiled && printed.isEmpty(),
                () -> fixture + ": the sources plus the generated code must compile with zero "
                        + "diagnostics, got " + printed);
        return outputDir;
    }

    /**
     * The jars the generated code and the fixtures compile against, located through the anchors
     * this module's own test classpath must carry: the Dagger runtime and both JSR-330
     * namespaces — Dagger 2.55 declares {@code dagger.internal.Provider} as extending
     * {@code javax.inject.Provider} and {@code jakarta.inject.Provider} at once, so resolving
     * {@code Factory} needs both jars — plus the Guava {@code ImmutableSet} the component
     * implementations aggregate with and JSpecify (Dagger's own class files reference its
     * annotations).
     */
    private static String runtimeClasspath() {
        return String.join(java.io.File.pathSeparator, List.of(
                jarOf(dagger.internal.Factory.class),
                jarOf(javax.inject.Inject.class),
                jarOf(jakarta.inject.Provider.class),
                jarOf(com.google.common.collect.ImmutableSet.class),
                jarOf(org.jspecify.annotations.Nullable.class)));
    }

    private static String jarOf(Class<?> anchor) {
        try {
            return Path.of(anchor.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        } catch (Exception e) {
            throw new IllegalStateException("cannot locate the jar of " + anchor.getName(), e);
        }
    }

    private static List<Path> javaSourcesUnder(Path root) throws Exception {
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(path -> path.toString().endsWith(".java")).collect(Collectors.toList());
        }
    }
}