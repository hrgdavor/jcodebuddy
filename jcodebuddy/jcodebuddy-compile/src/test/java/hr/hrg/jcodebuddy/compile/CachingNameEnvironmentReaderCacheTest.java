package hr.hrg.jcodebuddy.compile;

import org.eclipse.jdt.internal.compiler.env.IBinaryMethod;
import org.eclipse.jdt.internal.compiler.env.NameEnvironmentAnswer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The reader-cache contract of {@link CachingNameEnvironment}: the parsed readers of the output
 * directories survive across compiles, so an incremental single-file edit re-reads only the classes
 * it rewrote instead of every class the batch references.
 *
 * <p>The two halves of the contract, each on the counters the environment keeps
 * ({@link CachingNameEnvironment#lookupProbes()} for filesystem probes,
 * {@link CachingNameEnvironment#readerHitCount()} for served-from-cache lookups):</p>
 * <ul>
 *   <li>a class whose source did not change keeps its reader — the next compile's lookup of it is
 *       a cache hit, not a disk probe;</li>
 *   <li>a class a pass rewrote is never served stale — the write path hands the environment the
 *       bytes it just produced ({@link CachingNameEnvironment#markWritten}, the listener
 *       {@code ClassFileWriter} fires for every class it writes), which replaces the cached entry,
 *       so the next lookup answers with the new structure — from the written bytes, without a
 *       re-read.</li>
 * </ul>
 *
 * <p>Fixtures are compiled into a JUnit {@link TempDir} at test time, as in
 * {@link EcjIncrementalCompilerTest}; the classpath is deliberately empty and the fixtures use
 * only JDK types.</p>
 */
class CachingNameEnvironmentReaderCacheTest {

    @TempDir
    Path tempDir;

    private Path sourceRoot;
    private Path binDir;

    @BeforeEach
    void setUp() throws IOException {
        sourceRoot = Files.createDirectories(tempDir.resolve("src"));
        // Not created here on purpose: the writer must create the output tree.
        binDir = tempDir.resolve("bin");
    }

    /**
     * An unchanged class HITs the cache across two compiles: the first lookup reads the class file and
     * caches its reader; the second compile's lookup of the same type is served from {@code outputReaders}
     * — {@code readerHits} rises, {@code diskProbes} stays flat for it.
     */
    @Test
    void anUnchangedClassIsServedFromTheCacheAcrossCompiles() throws IOException {
        Path stable = write("demo/Stable.java", """
                package demo;

                public final class Stable {
                    public static int value() {
                        return 1;
                    }
                }
                """);
        // Pass one writes demo/Stable.class into binDir.
        assertCompiles(newCompiler(), stable);

        CachingNameEnvironment.SharedIndex shared = new CachingNameEnvironment.SharedIndex();
        CachingNameEnvironment environment = new CachingNameEnvironment("", binDir, shared);
        // The build's knowledge, wired as the plugin wires it: the registry knows the class lives in binDir
        // (the persisted store seeds it at startup; a test seeds it directly).
        WriteRegistry registry = new WriteRegistry();
        environment.setWriteRegistry(registry);
        registry.seed(binDir, "demo/Stable");

        // Compile one: the class is not cached yet, so the lookup reads it from disk.
        environment.beginCompile();
        assertNotNull(environment.findType(key("demo", "Stable")), "Stable must resolve from bin/");
        assertEquals(1L, environment.lookupProbes(), "the first lookup reads the class file");
        assertEquals(0L, environment.readerHitCount());

        // Compile two: nothing about Stable changed, so its reader from compile one must still answer.
        environment.beginCompile();
        assertNotNull(environment.findType(key("demo", "Stable")), "Stable must still resolve");
        assertEquals(1L, environment.lookupProbes(),
                "an unchanged class must not be re-read from disk in the next compile");
        assertEquals(1L, environment.readerHitCount(), "the lookup must be served from outputReaders");
    }

    /**
     * A class REWRITTEN between two compiles is never served stale.
     *
     * <p>The rewrite is modelled exactly as the write path performs it: the rewriting pass produces the
     * class, and the bytes it has in hand go to {@link CachingNameEnvironment#markWritten} — the same
     * {@code ClassFileWriter.WrittenListener} call the compiler makes for every class it writes. The
     * environment must then answer the rewritten type with its new structure (the {@code marker()}
     * method v2 gains), never with the reader cached for v1 — and because the new reader is cached
     * from the written bytes, the lookup needs no disk probe at all. The unchanged type in the same
     * directory keeps hitting its own cached reader: invalidation is per written class, not wholesale.</p>
     */
    @Test
    void aRewrittenClassIsNeverServedFromItsOldReader() throws IOException {
        Path rewrite = write("demo/Rewrite.java", """
                package demo;

                public final class Rewrite {
                    public static int value() {
                        return 1;
                    }
                }
                """);
        Path stable = write("demo/Stable.java", """
                package demo;

                public final class Stable {
                    public static int value() {
                        return 1;
                    }
                }
                """);
        // Pass one writes both classes into binDir.
        assertCompiles(newCompiler(), rewrite, stable);

        CachingNameEnvironment.SharedIndex shared = new CachingNameEnvironment.SharedIndex();
        CachingNameEnvironment environment = new CachingNameEnvironment("", binDir, shared);
        WriteRegistry registry = new WriteRegistry();
        environment.setWriteRegistry(registry);
        registry.seed(binDir, "demo/Rewrite");
        registry.seed(binDir, "demo/Stable");
        environment.beginCompile();
        NameEnvironmentAnswer before = environment.findType(key("demo", "Rewrite"));
        assertNotNull(before, "Rewrite must resolve from bin/");
        assertFalse(methodNames(before).contains("marker"), "v1 has no marker() method");
        environment.findType(key("demo", "Stable"));
        assertEquals(2L, environment.lookupProbes(), "both classes are read from disk once");

        // The pass rewrites Rewrite: v2 gains marker(). The rewriting compiler's writer hands its
        // listener — and therefore the environment — the bytes it just produced.
        write("demo/Rewrite.java", """
                package demo;

                public final class Rewrite {
                    public static int value() {
                        return 1;
                    }

                    public static int marker() {
                        return 2;
                    }
                }
                """);
        byte[][] writtenBytes = new byte[1][];
        String[] writtenKey = new String[1];
        EcjIncrementalCompiler rewriting = newCompiler();
        rewriting.addWrittenListener((directory, typeKey, bytes) -> {
            writtenKey[0] = typeKey;
            writtenBytes[0] = bytes;
        });
        assertCompiles(rewriting, rewrite);
        assertEquals("demo/Rewrite", writtenKey[0], "the writer must report the rewritten class");
        assertNotNull(writtenBytes[0], "the listener must receive the written bytes");
        environment.markWritten(binDir, writtenKey[0], writtenBytes[0]);

        // Compile two: Rewrite must answer with the new structure; Stable must keep its reader.
        environment.beginCompile();
        NameEnvironmentAnswer after = environment.findType(key("demo", "Rewrite"));
        assertNotNull(after, "Rewrite must still resolve after being rewritten");
        assertTrue(methodNames(after).contains("marker"),
                "the rewritten class must be served with its new structure, not the stale reader");
        environment.findType(key("demo", "Stable"));
        assertEquals(2L, environment.lookupProbes(),
                "neither lookup may re-read: the rewritten class is cached from the written bytes, "
                        + "the unchanged one from the previous compile");
        assertEquals(2L, environment.readerHitCount(),
                "both lookups are served from outputReaders");
    }

    /**
     * The profile line describes the compile that just ran, not the whole life of the index: the counters
     * themselves stay cumulative for callers that track cache behaviour across compiles
     * ({@link CachingNameEnvironment#lookupProbes()}, {@link CachingNameEnvironment#readerHitCount()}), but
     * {@link CachingNameEnvironment#lookupProfile()} reports the difference from the {@code beginCompile()}
     * snapshot — otherwise a single-file edit's line shows every previous compile's numbers as if this pass
     * caused them, which is how a profile line came to describe a compile that never ran.
     */
    @Test
    void theProfileLineDescribesOnlyTheLastCompile() throws IOException {
        Path stable = write("demo/Stable.java", """
                package demo;

                public final class Stable {
                    public static int value() {
                        return 1;
                    }
                }
                """);
        // Pass one writes demo/Stable.class into binDir.
        assertCompiles(newCompiler(), stable);

        CachingNameEnvironment.SharedIndex shared = new CachingNameEnvironment.SharedIndex();
        CachingNameEnvironment environment = new CachingNameEnvironment("", binDir, shared);
        WriteRegistry registry = new WriteRegistry();
        environment.setWriteRegistry(registry);
        registry.seed(binDir, "demo/Stable");

        // Compile one: the class is not cached yet, so the lookup probes bin/ once.
        environment.beginCompile();
        assertNotNull(environment.findType(key("demo", "Stable")), "Stable must resolve from bin/");
        String first = environment.lookupProfile();
        assertTrue(first.contains("bin reached=1 answered=1"), first);
        assertTrue(first.contains("probes=1 (bin=1, dirs=0)"), first);
        // Presence came from the build's knowledge, not from the disk: no listing walk, no stat probe.
        assertTrue(first.contains("dirListings=0"), first);
        assertTrue(first.contains("dirStats=0"), first);
        assertTrue(first.contains("cache=cold"), first);

        // Compile two: the cached reader answers, and the profile must show this pass only — not compile one's.
        environment.beginCompile();
        assertNotNull(environment.findType(key("demo", "Stable")), "Stable must still resolve");
        String second = environment.lookupProfile();
        assertTrue(second.contains("bin reached=1 answered=1"), second);
        assertTrue(second.contains("probes=0 (bin=0, dirs=0)"), second);
        // The warm hit is pure knowledge plus a cached reader: no walk, no stat, no read.
        assertTrue(second.contains("dirListings=0"), second);
        assertTrue(second.contains("dirStats=0"), second);
        assertTrue(second.contains("readerHits=1"), second);
        assertTrue(second.contains("cache=warm"), second);

        // The counters themselves stay cumulative — the contract the tests above assert.
        assertEquals(1L, environment.lookupProbes(), "cumulative: one disk read across both compiles");
        assertEquals(1L, environment.readerHitCount(), "cumulative: one served-from-cache lookup");
    }

    /**
     * The profile line carries a per-step millisecond split (latency round 2, thread C): every step of
     * the lookup path prints reached/answered as before, now with its wall time — the split the counts
     * never had, so the dominant step of a single-file pass's finds is found by measurement. The line
     * keeps the baseline-delta contract: read after pass N it describes pass N, the per-step nanos
     * included. Magnitudes are what a reference project measures; what is pinned here is the shape and the
     * delta, on both the cold (disk read) and the warm (reader-cache hit) compile.
     */
    @Test
    void theProfileLineSplitsFindTimePerStep() throws IOException {
        Path stable = write("demo/Stable.java", """
                package demo;

                public final class Stable {
                    public static int value() {
                        return 1;
                    }
                }
                """);
        // Pass one writes demo/Stable.class into binDir.
        assertCompiles(newCompiler(), stable);

        CachingNameEnvironment.SharedIndex shared = new CachingNameEnvironment.SharedIndex();
        CachingNameEnvironment environment = new CachingNameEnvironment("", binDir, shared);
        WriteRegistry registry = new WriteRegistry();
        environment.setWriteRegistry(registry);
        registry.seed(binDir, "demo/Stable");

        // Compile one: the bin step reads the class file — a step whose nanos must be attributable.
        environment.beginCompile();
        assertNotNull(environment.findType(key("demo", "Stable")), "Stable must resolve from bin/");
        String first = environment.lookupProfile();
        assertEveryStepCarriesMilliseconds(first);
        assertTrue(first.contains("bin reached=1 answered=1"), first);

        // Compile two: the reader cache answers. The line still splits every step — a step that costs
        // nothing prints a zero, which is a finding — and describes this compile only.
        environment.beginCompile();
        assertNotNull(environment.findType(key("demo", "Stable")), "Stable must still resolve");
        String second = environment.lookupProfile();
        assertEveryStepCarriesMilliseconds(second);
        assertTrue(second.contains("bin reached=1 answered=1"), second);
        assertEquals(1L, environment.lookupProbes(),
                "the warm pass re-read nothing: the per-step split cannot hide a second disk read");
    }

    /** Every step of the lookup path prints its reached/answered counts followed by its millisecond share. */
    private static void assertEveryStepCarriesMilliseconds(String profile) {
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("(source|bin|directories|jar|jdk|loader) reached=\\d+ answered=\\d+ \\(\\d+\\.\\dms\\)")
                .matcher(profile);
        int found = 0;
        while (matcher.find()) {
            found++;
        }
        assertEquals(6, found, "every step prints its millisecond split: " + profile);
    }

    /**
     * memoryStats() used to walk the whole JAR index, package set and JDK type cache on every call —
     * 153,493 indexed types measured 7.8 ms per pass inside the memoryReport stage (latency round 2,
     * thread A), half a warm single-file pass. The counters are maintained incrementally now, so the
     * test pins the arithmetic they replaced: the estimate stands while a pass fills no cache the
     * estimate describes, and grows exactly when the JDK cache fills — key overhead and bytes both.
     */
    @Test
    void memoryStatsTrackTheCachesWithoutWalkingThemPerCall() throws IOException {
        Path stable = write("demo/Stable.java", """
                package demo;

                public final class Stable {
                    public static int value() {
                        return 1;
                    }
                }
                """);
        // Pass one writes demo/Stable.class into binDir.
        assertCompiles(newCompiler(), stable);

        CachingNameEnvironment.SharedIndex shared = new CachingNameEnvironment.SharedIndex();
        CachingNameEnvironment environment = new CachingNameEnvironment("", binDir, shared);
        WriteRegistry registry = new WriteRegistry();
        environment.setWriteRegistry(registry);
        registry.seed(binDir, "demo/Stable");
        // The index registers the boot layer's packages; the classpath is empty, so the JAR index is not.
        environment.index();

        CompilerMemory indexed = environment.memoryStats();
        assertTrue(indexed.estimatedBytes() > 0,
                "the registered packages are charged: " + indexed.estimatedBytes());

        // A pass resolving the same bin type fills no cache the estimate describes: the numbers stand.
        environment.beginCompile();
        assertNotNull(environment.findType(key("demo", "Stable")), "Stable must resolve from bin/");
        CompilerMemory afterPass = environment.memoryStats();
        assertEquals(indexed.estimatedBytes(), afterPass.estimatedBytes(),
                "a bin lookup changes no index cache");
        assertEquals(indexed.cachedJarBytes(), afterPass.cachedJarBytes());
        assertEquals(indexed.cachedJdkBytes(), afterPass.cachedJdkBytes());

        // A JDK type's bytes land in the JDK cache: the estimate grows with them — key overhead and bytes.
        environment.beginCompile();
        char[][] jdkPackage = {"java".toCharArray(), "util".toCharArray()};
        assertNotNull(environment.findType("List".toCharArray(), jdkPackage),
                "java.util.List must resolve from the boot layer");
        CompilerMemory afterJdk = environment.memoryStats();
        assertTrue(afterJdk.estimatedBytes() > afterPass.estimatedBytes(),
                "the JDK cache fill is charged: " + afterPass.estimatedBytes()
                        + " -> " + afterJdk.estimatedBytes());
        assertTrue(afterJdk.cachedJdkBytes() > afterPass.cachedJdkBytes(),
                "the bytes are charged too: " + afterPass.cachedJdkBytes()
                        + " -> " + afterJdk.cachedJdkBytes());

        // The same lookup again is a cache hit: nothing grows — a repeated lookup is served, uncharged.
        environment.beginCompile();
        assertNotNull(environment.findType("List".toCharArray(), jdkPackage));
        CompilerMemory afterRepeat = environment.memoryStats();
        assertEquals(afterJdk.estimatedBytes(), afterRepeat.estimatedBytes(),
                "a repeated JDK lookup is served from the cache, uncharged");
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

    /** The compound name ECJ asks for with: the package segments and the simple name of the type. */
    private static char[][] key(String packageName, String typeName) {
        return new char[][] {packageName.toCharArray(), typeName.toCharArray()};
    }

    /** The method selectors a class reader exposes; the discriminator between two versions of a class. */
    private static Set<String> methodNames(NameEnvironmentAnswer answer) {
        Set<String> names = new HashSet<>();
        for (IBinaryMethod method : answer.getBinaryType().getMethods()) {
            names.add(new String(method.getSelector()));
        }
        return names;
    }
}
