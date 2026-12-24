package hr.hrg.jcodebuddy.compile;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The contract of {@link EcjIncrementalCompiler}: one changed file compiles, a second
 * compile reuses the same index, a compile error is a {@code false} with a diagnostic,
 * and the source path is interpreted relative to the source root (including its
 * on-disk case).
 *
 * <p>The fixtures are written into a JUnit {@link TempDir} at test time instead of
 * living under {@code src/test/java}, because they are compiler input, not test code:
 * Maven must not compile them. The classpath is deliberately empty — the fixtures use
 * only JDK types, which exercises the name environment's JDK resolution without
 * depending on the test classpath layout surefire happens to use.
 */
class EcjIncrementalCompilerTest {

    @TempDir
    Path tempDir;

    private Path sourceRoot;
    private Path binDir;

    @BeforeEach
    void setUp() throws IOException {
        sourceRoot = Files.createDirectories(tempDir.resolve("src"));
        // Not created here on purpose: ClassFileWriter must create the output tree.
        binDir = tempDir.resolve("bin");
    }

    /**
     * A class that is recompiled must replace its cached reader.
     *
     * <p>Reproduces the reported sequence: B calls a method A does not have yet (error), A gains the method and is
     * compiled, then B is compiled again — against the same compiler, as the IDE does — and must see the new A. The
     * reader cache served the old A before this, so B was told the method was missing even after a rebuild.</p>
     */
    @Test
    void aRewriteOfAClassReplacesItsCachedReader() throws IOException {
        Path a = write("demo/A.java", """
                package demo;
                public class A {
                }
                """);
        Path b = write("demo/B.java", """
                package demo;
                public class B {
                    String call(A a) { return a.name(); }
                }
                """);
        EcjIncrementalCompiler compiler = newCompiler();
        assertTrue(!compiler.compile(Set.of(a, b)),
                "B must not compile while A has no name() method");
        assertEquals(1, compiler.lastErrors().stream().filter(error -> error.contains("name()")).count(),
                () -> "expected one missing-method error, got:\n"
                        + String.join("\n", compiler.lastErrors()));

        write("demo/A.java", """
                package demo;
                public class A {
                    public String name() { return "a"; }
                }
                """);
        assertCompiles(compiler, a);
        boolean bOk = compiler.compile(Set.of(b));
        assertTrue(bOk, () -> "expected a clean compile, got:\\n" + String.join("\\n", compiler.lastErrors()));
    }

    /**
     * A listener added by a caller must not replace the name environment's own.
     *
     * <p>The compiler caches the identity of every class it writes, and the plugin records the same bytes as the class
     * file's identity. Composing the two is what lets the second compile below resolve B, which only exists as a class
     * file written by the first compile.</p>
     */
    @Test
    void aWrittenListenerSeesTheClassAndKeepsTheNameEnvironment() throws IOException {
        Path a = write("demo/A.java", """
                package demo;
                public class A {
                    public String name() { return "a"; }
                }
                """);
        EcjIncrementalCompiler compiler = newCompiler();
        java.util.Map<String, Integer> seen = new java.util.HashMap<>();
        compiler.addWrittenListener((binDir, typeKey, bytes) ->
                seen.merge(typeKey, bytes.length, Integer::sum));
        assertCompiles(compiler, a);
        assertEquals(1, seen.size(), () -> "expected one written class, got " + seen.keySet());
        assertEquals("demo/A", seen.keySet().iterator().next());
        assertTrue(seen.values().iterator().next() > 0, "the listener must receive the class bytes");

        // The name environment still knows the class it wrote: B resolves A from the output, not from source.
        Path b = write("demo/B.java", """
                package demo;
                public class B {
                    String call(A a) { return a.name(); }
                }
                """);
        assertCompiles(compiler, b);
        assertEquals(2, seen.size(), () -> "expected both classes reported, got " + seen.keySet());
    }

    private Path write(String relativePath, String source) throws IOException {
        Path file = sourceRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source, StandardCharsets.UTF_8);
        return file;
    }

    private EcjIncrementalCompiler newCompiler() {
        return new EcjIncrementalCompiler(sourceRoot, binDir, "");
    }

    private static void assertCompiles(EcjIncrementalCompiler compiler, Path... files) {
        assertTrue(compiler.compile(Set.of(files)),
                () -> "expected a clean compile, got:\n" + String.join("\n", compiler.lastErrors()));
    }

    /**
     * ECJ generates code for a unit that has errors; the writer's default discards it, and {@code proceedOnError}
     * keeps it. The class file of the failed unit is the structure its users compile against, which is what stops one
     * missing type from making every user of the class unbuildable.
     */
    @Test
    void proceedOnErrorKeepsTheStructureOfAFailedUnitForItsUsers() throws IOException {
        Path broken = write("demo/Broken.java", """
                package demo;
                public class Broken {
                    public void ok() { }
                    public Missing value() { return null; }
                }
                """);
        Path user = write("demo/Use.java", """
                package demo;
                public class Use {
                    void call(Broken broken) { broken.ok(); }
                }
                """);
        Path brokenClass = binDir.resolve("demo").resolve("Broken.class");

        // One registry for the whole project, as the plugin wires it (setWriteRegistry on every compiler):
        // the consumer answers Broken's presence from the shared build knowledge, not from a disk probe —
        // the knowledge-only directories step is what replaced the per-lookup stat probe.
        WriteRegistry registry = new WriteRegistry();
        EcjIncrementalCompiler strict = newCompiler();
        strict.setWriteRegistry(registry);
        assertFalse(strict.compile(Set.of(broken)), "the unit has an unresolved type");
        assertFalse(Files.exists(brokenClass), "by default a failed unit leaves no class file");

        EcjIncrementalCompiler lenient = newCompiler();
        lenient.setWriteRegistry(registry);
        lenient.setProceedOnError(true);
        assertFalse(lenient.compile(Set.of(broken)), "the compile is still reported as failed");
        assertTrue(Files.isRegularFile(brokenClass), "proceedOnError writes the structure ECJ parsed");

        EcjIncrementalCompiler consumer = newCompiler();
        consumer.setWriteRegistry(registry);
        assertTrue(consumer.compile(Set.of(user)),
                () -> "a user of the failed class must compile against the kept structure, got:\n"
                        + String.join("\n", consumer.lastErrors()));
    }

    private static int classFileMagic(Path classFile) throws IOException {
        byte[] bytes = Files.readAllBytes(classFile);
        return ((bytes[0] & 0xff) << 24) | ((bytes[1] & 0xff) << 16)
                | ((bytes[2] & 0xff) << 8) | (bytes[3] & 0xff);
    }

    /** The class file's major version: bytes 6-7, the number that says which Java release emitted it. */
    private static int classFileMajor(Path classFile) throws IOException {
        byte[] bytes = Files.readAllBytes(classFile);
        return ((bytes[6] & 0xff) << 8) | (bytes[7] & 0xff);
    }

    @Test
    void doesNotTouchAByteIdenticalClassUnlessForced() throws IOException {
        Path source = write("demo/Stable.java", """
                package demo;

                public final class Stable {
                    public static int value() {
                        return 1;
                    }
                }
                """);
        EcjIncrementalCompiler compiler = newCompiler();
        compiler.index();
        assertTrue(compiler.compile(Set.of(source), false));

        Path classFile = binDir.resolve("demo").resolve("Stable.class");
        FileTime marker = FileTime.fromMillis(1_000_000_000_000L);
        Files.setLastModifiedTime(classFile, marker);

        assertTrue(compiler.compile(Set.of(source), false));
        assertEquals(marker, Files.getLastModifiedTime(classFile),
                "an identical class must not be rewritten in incremental mode");

        assertTrue(compiler.compile(Set.of(source), true));
        assertNotEquals(marker, Files.getLastModifiedTime(classFile),
                "a forced rebuild must rewrite the class");
    }

    /**
     * The output accounting a build log reports: how many class files were produced, how many of them
     * changed on disk, and how many were byte-identical. A rebuild rewrites the identical ones and must
     * still report them as unchanged; an incremental compile leaves them alone.
     */
    @Test
    void reportsChangedAndUnchangedOutputsForIncrementalAndRebuild() throws IOException {
        Path source = write("demo/Counted.java", """
                package demo;

                public final class Counted {
                    public static int value() {
                        return 1;
                    }
                }
                """);
        EcjIncrementalCompiler compiler = newCompiler();
        compiler.index();

        assertCompiles(compiler, source);
        EcjIncrementalCompiler.WriteStats first = compiler.lastWriteStats();
        assertEquals(1, first.classes(), "one class file for one source");
        assertEquals(1, first.changed(), "a new class file is a changed output");
        assertEquals(0, first.unchanged());
        assertEquals(1, first.written());
        assertEquals(List.of("demo/Counted.class"), first.changedFiles(),
                "the dump must be able to name what the count covers");
        assertEquals(List.of(), first.unchangedFiles());

        assertTrue(compiler.compile(Set.of(source), false));
        EcjIncrementalCompiler.WriteStats incremental = compiler.lastWriteStats();
        assertEquals(1, incremental.classes());
        assertEquals(0, incremental.changed(), "identical bytes are not a changed output");
        assertEquals(1, incremental.unchanged());
        assertEquals(0, incremental.written(), "incremental mode does not rewrite identical classes");
        assertEquals(List.of(), incremental.changedFiles());
        assertEquals(List.of("demo/Counted.class"), incremental.unchangedFiles());

        assertTrue(compiler.compile(Set.of(source), true));
        EcjIncrementalCompiler.WriteStats rebuild = compiler.lastWriteStats();
        assertEquals(1, rebuild.classes());
        assertEquals(0, rebuild.changed(), "a rebuild of unchanged source changes no output");
        assertEquals(1, rebuild.unchanged());
        assertEquals(1, rebuild.written(), "a rebuild rewrites every produced class file");
        assertEquals(List.of("demo/Counted.class"), rebuild.unchangedFiles());

        Files.writeString(source, """
                package demo;

                public final class Counted {
                    public static int value() {
                        return 2;
                    }
                }
                """, StandardCharsets.UTF_8);
        assertTrue(compiler.compile(Set.of(source), false));
        assertEquals(1, compiler.lastWriteStats().changed(),
                "a changed method body still produces a changed class file");
    }

    @Test
    void resolvesATypeFromAClasspathDirectory() throws IOException {
        Path dependencySources = Files.createDirectories(tempDir.resolve("dependency-src"));
        Path dependencyClasses = tempDir.resolve("dependency-classes");
        Path dependencyFile = dependencySources.resolve("dep/External.java");
        Files.createDirectories(dependencyFile.getParent());
        Files.writeString(dependencyFile, """
                package dep;

                public final class External {
                    public static int value() {
                        return 7;
                    }
                }
                """, StandardCharsets.UTF_8);
        // One registry for the whole project, as the plugin wires it: the dependency's write is recorded with
        // its directory and its package prefixes, so the consumer answers dep/External's presence — and dep's
        // package existence — from knowledge. The classpath directory is a build output there, exactly as in
        // production; neither answer needs a disk probe.
        WriteRegistry registry = new WriteRegistry();
        EcjIncrementalCompiler dependencyCompiler = new EcjIncrementalCompiler(
                dependencySources, dependencyClasses, "");
        dependencyCompiler.setWriteRegistry(registry);
        dependencyCompiler.index();
        assertCompiles(dependencyCompiler, dependencyFile);

        Path usesExternal = write("demo/UsesExternal.java", """
                package demo;

                public final class UsesExternal {
                    int value = dep.External.value();
                }
                """);
        EcjIncrementalCompiler compiler = new EcjIncrementalCompiler(
                sourceRoot, binDir, dependencyClasses.toString());
        compiler.setWriteRegistry(registry);
        compiler.index();

        assertCompiles(compiler, usesExternal);
    }

    @Test
    void resolvesATypeFromAJarOnDemand() throws Exception {
        Path ecjJar = Path.of(Class.forName("org.eclipse.jdt.internal.compiler.Compiler")
                .getProtectionDomain().getCodeSource().getLocation().toURI());
        Path usesEcj = write("demo/UsesEcj.java", """
                package demo;

                import org.eclipse.jdt.internal.compiler.Compiler;

                public final class UsesEcj {
                    Compiler compiler;
                }
                """);

        EcjIncrementalCompiler compiler = new EcjIncrementalCompiler(sourceRoot, binDir, ecjJar.toString());
        compiler.index();

        assertCompiles(compiler, usesEcj);
        assertTrue(Files.isRegularFile(binDir.resolve("demo").resolve("UsesEcj.class")));
        CompilerMemory memory = compiler.memoryStats();
        assertTrue(memory.indexedTypes() > 0, "the JAR index should have types");
        assertTrue(memory.estimatedBytes() >= memory.cachedJarBytes(),
                "the estimate includes the hot cache: " + memory.summary());
    }

    @Test
    void earlyPhaseStartsBeforeCompletionAndWritesTheClassOnCompletion() throws IOException {
        Path hello = write("demo/Early.java", """
                package demo;

                public final class Early {
                    public static int answer() {
                        return 42;
                    }
                }
                """);

        EcjIncrementalCompiler compiler = newCompiler();
        compiler.index();

        EcjIncrementalCompiler.EarlyCompilation early = compiler.beginEarly(hello);
        assertTrue(early != null, () -> "early phase should start: " + compiler.lastErrors());
        assertFalse(Files.exists(binDir.resolve("demo").resolve("Early.class")),
                "beginEarly parses/binds; it must not write the class file yet");
        assertTrue(compiler.completeEarly(early), "completing the early phase should succeed");
        assertTrue(Files.isRegularFile(binDir.resolve("demo").resolve("Early.class")),
                "the class file is written by the completion phase");
    }

    @Test
    void compilesOneFileForTheStartBatchFastPath() throws IOException {
        Path hello = write("demo/One.java", """
                package demo;

                public final class One {
                    public static int answer() {
                        return 42;
                    }
                }
                """);

        EcjIncrementalCompiler compiler = newCompiler();
        compiler.index();

        assertTrue(compiler.compileOne(hello), "one-file compile should succeed: " + compiler.lastErrors());
        assertTrue(Files.isRegularFile(binDir.resolve("demo").resolve("One.class")),
                "compileOne writes the class file immediately");
        assertEquals(List.of(), compiler.lastErrors());
    }

    @Test
    void compilesOneChangedSourceAndWritesItsClassFile() throws IOException {
        Path hello = write("demo/Hello.java", """
                package demo;

                import java.util.List;

                public final class Hello {
                    public static String greeting() {
                        return List.of("hi").get(0);
                    }
                }
                """);

        EcjIncrementalCompiler compiler = newCompiler();
        compiler.index();

        assertCompiles(compiler, hello);

        Path classFile = binDir.resolve("demo").resolve("Hello.class");
        assertTrue(Files.isRegularFile(classFile), "the class file must be written to bin/");
        assertEquals(0xCAFEBABE, classFileMagic(classFile), "the output must be a class file");
        assertEquals(List.of(), compiler.lastErrors(), "a clean compile has no diagnostics");
        assertTrue(compiler.lastCompileNanos() > 0, "the compile duration must be measured");
    }

    @Test
    void aSecondCompileReusesTheIndexAndResolvesClassesFromEarlierCompiles() throws IOException {
        Path first = write("demo/First.java", """
                package demo;

                public final class First {
                    public static int value() {
                        return 41;
                    }
                }
                """);
        Path second = write("demo/Second.java", """
                package demo;

                public final class Second {
                    public static int value() {
                        return First.value() + 1;
                    }
                }
                """);

        EcjIncrementalCompiler compiler = newCompiler();
        compiler.index(); // once, before both compiles

        assertCompiles(compiler, first);
        assertTrue(Files.isRegularFile(binDir.resolve("demo").resolve("First.class")));

        // No index() call between the two: the second compile resolves `First` from the
        // bin directory through the same name environment.
        assertCompiles(compiler, second);
        assertTrue(Files.isRegularFile(binDir.resolve("demo").resolve("Second.class")),
                "the dependent file must compile against the class from the previous compile");
    }

    @Test
    void aCompileErrorReturnsFalseWithADiagnosticAndNoException() throws IOException {
        Path broken = write("demo/Broken.java", """
                package demo;

                public final class Broken {
                    void fail() {
                        return 1;
                    }
                }
                """);

        EcjIncrementalCompiler compiler = newCompiler();
        compiler.index();

        assertFalse(compiler.compile(Set.of(broken)), "a compile error must not report success");

        String diagnostics = String.join("\n", compiler.lastErrors());
        assertFalse(diagnostics.isBlank(), "a failure must carry a diagnostic");
        assertTrue(diagnostics.contains("Broken.java"), diagnostics);
        assertFalse(Files.exists(binDir.resolve("demo").resolve("Broken.class")),
                "a failed unit must not leave a class file behind");
    }

    @Test
    void aFailedCompileDoesNotPoisonTheNextOne() throws IOException {
        Path source = write("demo/Recover.java", """
                package demo;

                public final class Recover {
                    void fail() {
                        return 1;
                    }
                }
                """);

        EcjIncrementalCompiler compiler = newCompiler();
        compiler.index();
        assertFalse(compiler.compile(Set.of(source)));

        Files.writeString(source, """
                package demo;

                public final class Recover {
                    public static int value() {
                        return 7;
                    }
                }
                """, StandardCharsets.UTF_8);

        assertCompiles(compiler, source);
        assertTrue(Files.isRegularFile(binDir.resolve("demo").resolve("Recover.class")));
        assertEquals(List.of(), compiler.lastErrors(), "the previous round's diagnostic must be cleared");
    }

    @Test
    void nestedPackagesLandInTheirPackageDirectory() throws IOException {
        Path deep = write("a/b/c/Deep.java", "package a.b.c; public final class Deep {}");

        EcjIncrementalCompiler compiler = newCompiler();
        compiler.index();

        assertCompiles(compiler, deep);
        assertTrue(Files.isRegularFile(binDir.resolve("a").resolve("b").resolve("c").resolve("Deep.class")),
                "the package path must become the output directory path");
    }

    @Test
    void aDifferentlyCasedSourceDirectoryStillDerivesTheRealPackage() throws IOException {
        Path hello = write("demo/Hello.java", "package demo; public final class Hello {}");
        Path differentlyCased = sourceRoot.resolve("DEMO").resolve("Hello.java");
        Assumptions.assumeTrue(Files.exists(differentlyCased),
                "needs a case-insensitive filesystem (Windows) to resolve DEMO/ as demo/");

        EcjIncrementalCompiler compiler = newCompiler();
        compiler.index();

        assertCompiles(compiler, differentlyCased);
        assertTrue(Files.isRegularFile(binDir.resolve("demo").resolve("Hello.class")),
                "the on-disk spelling of the package must win over the caller's spelling");
    }

    @Test
    void aSourceOutsideTheRootIsReportedNotThrown() throws IOException {
        Path outside = tempDir.resolve("elsewhere").resolve("Stray.java");
        Files.createDirectories(outside.getParent());
        Files.writeString(outside, "package stray; public final class Stray {}", StandardCharsets.UTF_8);

        EcjIncrementalCompiler compiler = newCompiler();
        compiler.index();

        assertFalse(compiler.compile(Set.of(outside)));
        String diagnostics = String.join("\n", compiler.lastErrors());
        assertTrue(diagnostics.contains("not under the source root"), diagnostics);
    }

    @Test
    void anUnreadableSourceIsReportedNotThrown() {
        EcjIncrementalCompiler compiler = newCompiler();
        compiler.index();

        assertFalse(compiler.compile(Set.of(sourceRoot.resolve("demo").resolve("Missing.java"))));
        assertFalse(compiler.lastErrors().isEmpty(), "a missing file must be reported");
    }

    @Test
    void compilesMutuallyDependentSourceRootsInOneBatch() throws IOException {
        Path mainRoot = Files.createDirectories(tempDir.resolve("main"));
        Path generatedRoot = Files.createDirectories(tempDir.resolve("generated"));
        Path main = mainRoot.resolve("p/MainType.java");
        Path generated = generatedRoot.resolve("p/GeneratedType.java");
        Files.createDirectories(main.getParent());
        Files.createDirectories(generated.getParent());
        Files.writeString(main, "package p; public class MainType { GeneratedType value; }\n");
        Files.writeString(generated, "package p; public class GeneratedType { MainType value; }\n");

        EcjIncrementalCompiler compiler = new EcjIncrementalCompiler(
                List.of(mainRoot, generatedRoot), binDir, "");
        assertCompiles(compiler, main, generated);
        assertTrue(Files.isRegularFile(binDir.resolve("p/MainType.class")));
        assertTrue(Files.isRegularFile(binDir.resolve("p/GeneratedType.class")));
    }

    @Test
    void ecjVersionSpellsJava8AndBelowWithTheOnePrefix() {
        assertEquals("1.8", EcjIncrementalCompiler.ecjVersion(8));
        assertEquals("1.7", EcjIncrementalCompiler.ecjVersion(7));
        assertEquals("9", EcjIncrementalCompiler.ecjVersion(9));
        assertEquals("17", EcjIncrementalCompiler.ecjVersion(17));
        assertEquals("25", EcjIncrementalCompiler.ecjVersion(25));
    }

    /**
     * The level a module's build declares must reach the bytecode: a Java 17 target emits class file version 61, a
     * Java 25 target version 69. Before this the compiler emitted 69 whatever the module was, so a module Maven
     * compiles at 17 got Java 25 class files no Java 17 JVM could load.
     */
    @Test
    void theTargetLevelDecidesTheClassFileVersion() throws IOException {
        Path source = write("demo/Levelled.java", """
                package demo;
                public final class Levelled {
                }
                """);
        Path bin17 = tempDir.resolve("bin17");
        EcjIncrementalCompiler java17 = new EcjIncrementalCompiler(List.of(sourceRoot), bin17, "",
                new EcjIncrementalCompiler.SharedIndex(), 17, 17);
        assertCompiles(java17, source);
        assertEquals(61, classFileMajor(bin17.resolve("demo").resolve("Levelled.class")),
                "a Java 17 target emits class file version 61");

        Path bin25 = tempDir.resolve("bin25");
        EcjIncrementalCompiler java25 = new EcjIncrementalCompiler(List.of(sourceRoot), bin25, "",
                new EcjIncrementalCompiler.SharedIndex(), 25, 25);
        assertCompiles(java25, source);
        assertEquals(69, classFileMajor(bin25.resolve("demo").resolve("Levelled.class")),
                "a Java 25 target emits class file version 69");
    }

    /** The source/compliance level gates which language features are admitted, independently of the bytecode. */
    @Test
    void theSourceLevelGatesTheLanguageFeatures() throws IOException {
        Path record = write("demo/Point.java", """
                package demo;
                public record Point(int x, int y) {
                }
                """);
        EcjIncrementalCompiler java17 = new EcjIncrementalCompiler(List.of(sourceRoot), tempDir.resolve("bin-src17"), "",
                new EcjIncrementalCompiler.SharedIndex(), 17, 17);
        assertCompiles(java17, record);

        EcjIncrementalCompiler java11 = new EcjIncrementalCompiler(List.of(sourceRoot), tempDir.resolve("bin-src11"), "",
                new EcjIncrementalCompiler.SharedIndex(), 11, 11);
        assertFalse(java11.compile(Set.of(record)), "a record is not Java 11 syntax");
        assertFalse(java11.lastErrors().isEmpty(), "the rejection must carry a diagnostic");
    }

    /** The report side of the level contract: the major version a feature number emits, the same mapping
     *  {@link #theTargetLevelDecidesTheClassFileVersion} proves against real bytecode. */
    @Test
    void theClassFileMajorVersionMapsTheFeatureNumber() {
        assertEquals(52, EcjIncrementalCompiler.classFileMajorVersion(8));
        assertEquals(61, EcjIncrementalCompiler.classFileMajorVersion(17));
        assertEquals(65, EcjIncrementalCompiler.classFileMajorVersion(21));
        assertEquals(69, EcjIncrementalCompiler.classFileMajorVersion(25));
    }
}
