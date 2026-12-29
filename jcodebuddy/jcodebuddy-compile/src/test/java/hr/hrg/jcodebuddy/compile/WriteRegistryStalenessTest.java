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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The cross-module staleness contract of {@link WriteRegistry}: a module's classpath carries its siblings'
 * output directories, and each module compiles through its own {@link CachingNameEnvironment} — its own
 * reader cache. When module X rewrites a class that module Y has cached a reader for, Y must never serve the
 * stale reader: the shared registry records the write, and Y's lookup refuses the cached entry and re-reads
 * the class file.
 *
 * <p>The gap this closes: {@code markWritten} fires in the WRITING module's index only, so a per-index cache
 * survives a sibling's rewrite untouched. On the pre-registry code the first test below serves module Y the
 * v1 reader after module X has written v2 — the method v2 gains is missing from the answer.</p>
 *
 * <p>The three halves of the contract, on the counters the environments keep
 * ({@link CachingNameEnvironment#lookupProbes()} for filesystem probes,
 * {@link CachingNameEnvironment#readerHitCount()} for served-from-cache lookups):</p>
 * <ul>
 *   <li>a sibling's rewrite forces a re-read in the reading module (the cross-module test);</li>
 *   <li>a module's own write never invalidates its own fresh reader (own-write test);</li>
 *   <li>a class nobody wrote keeps being served from cache, even when a sibling writes another class
 *       (unchanged-class test): invalidation is per written class, not wholesale.</li>
 * </ul>
 *
 * <p>Fixtures are compiled into a JUnit {@link TempDir} at test time, as in {@link EcjIncrementalCompilerTest};
 * the classpath is deliberately empty and the fixtures use only JDK types. "Module X" is a compiler writing
 * into {@code binDirX}; its rewrite reaches the shared registry exactly as the production wiring does — the
 * {@code ClassFileWriter.WrittenListener} call that lands in {@link CachingNameEnvironment#markWritten}.</p>
 */
class WriteRegistryStalenessTest {

    @TempDir
    Path tempDir;

    private Path sourceRoot;
    private Path binDirX;
    private Path binDirY;

    @BeforeEach
    void setUp() throws IOException {
        sourceRoot = Files.createDirectories(tempDir.resolve("src"));
        binDirX = tempDir.resolve("bin-x");
        binDirY = tempDir.resolve("bin-y");
    }

    /**
     * The core test: module Y caches a reader for a class that lives in module X's output; module X rewrites
     * the class; module Y's next lookup must answer with the NEW structure, not the cached v1 reader.
     *
     * <p>On the pre-registry code this fails: X's {@code markWritten} fires in X's own index, Y's
     * {@code outputReaders} keeps the v1 reader, and the {@code marker()} method v2 gains is missing from the
     * answer. With the shared registry, Y's lookup sees the recorded write, drops the stale entry and re-reads
     * the class file — the probe count says so.</p>
     */
    @Test
    void aSiblingModulesRewriteIsNeverServedFromTheStaleReader() throws IOException {
        Path shared = write("demo/Shared.java", """
                package demo;

                public final class Shared {
                    public static int value() {
                        return 1;
                    }
                }
                """);
        // Module X compiles the class into its own output directory.
        assertCompiles(newCompiler(binDirX), shared);

        WriteRegistry registry = new WriteRegistry();
        // Module X's own environment and module Y's: Y's classpath carries X's output directory.
        CachingNameEnvironment envX = new CachingNameEnvironment("", binDirX, new CachingNameEnvironment.SharedIndex());
        envX.setWriteRegistry(registry);
        CachingNameEnvironment envY = new CachingNameEnvironment(binDirX.toString(), binDirY,
                new CachingNameEnvironment.SharedIndex());
        envY.setWriteRegistry(registry);

        // Y's first lookup: the class file is in X's output, read from disk and cached with no write observed.
        envY.beginCompile();
        NameEnvironmentAnswer before = envY.findType(key("demo", "Shared"));
        assertNotNull(before, "Shared must resolve from the classpath directory");
        Set<String> v1Methods = methodNames(before);
        assertFalse(v1Methods.contains("marker"), "v1 has no marker() method");
        assertEquals(1L, envY.lookupProbes(), "the first lookup reads the class file from X's output");

        // Module X rewrites the class: v2 gains marker(). The rewriting pass hands its writer's listener — and
        // therefore the registry — the bytes it just produced, exactly as ClassFileWriter does in production.
        write("demo/Shared.java", """
                package demo;

                public final class Shared {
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
        EcjIncrementalCompiler rewriting = newCompiler(binDirX);
        rewriting.addWrittenListener((directory, typeKey, bytes) -> {
            writtenKey[0] = typeKey;
            writtenBytes[0] = bytes;
        });
        assertCompiles(rewriting, sourceRoot.resolve("demo/Shared.java"));
        assertEquals("demo/Shared", writtenKey[0], "the writer must report the rewritten class");
        assertNotNull(writtenBytes[0], "the listener must receive the written bytes");
        envX.markWritten(binDirX, writtenKey[0], writtenBytes[0]);

        // Y's next lookup: the cached v1 reader is stale — the registry holds X's write for the type — so the
        // answer must carry the new structure, and the probe count must show the re-read happened.
        envY.beginCompile();
        NameEnvironmentAnswer after = envY.findType(key("demo", "Shared"));
        assertNotNull(after, "Shared must still resolve after being rewritten");
        Set<String> v2Methods = methodNames(after);
        assertTrue(v2Methods.contains("marker"),
                "the sibling's rewritten class must be served with its new structure, not the stale reader");
        assertEquals(2L, envY.lookupProbes(),
                "the stale entry must be dropped and the class file re-read, not served from the cache");
        assertEquals(0L, envY.readerHitCount(), "the stale hit must not count as a cache hit");
        assertFalse(v2Methods.equals(v1Methods), "the served structure must differ from the stale one");
    }

    /**
     * A module's OWN write must not self-invalidate: after X writes the class, X's next lookup is served from
     * its own cache — the fresh reader markWritten cached from the written bytes — with no extra disk probe.
     * The writer's registry bump and its observation stamp are the same sequence number, so the staleness
     * check passes for the writer and only fires for siblings.
     */
    @Test
    void anOwnWriteIsNeverInvalidatedByTheWriterItself() throws IOException {
        Path own = write("demo/Own.java", """
                package demo;

                public final class Own {
                    public static int value() {
                        return 1;
                    }
                }
                """);
        assertCompiles(newCompiler(binDirX), own);

        WriteRegistry registry = new WriteRegistry();
        CachingNameEnvironment envX = new CachingNameEnvironment("", binDirX, new CachingNameEnvironment.SharedIndex());
        envX.setWriteRegistry(registry);
        // The build's knowledge: binDirX holds demo/Own — the persisted store seeds the registry at startup,
        // exactly as the plugin does; a test seeds it directly.
        registry.seed(binDirX, "demo/Own");

        // X's first lookup: read from disk, cached with no write observed.
        envX.beginCompile();
        assertNotNull(envX.findType(key("demo", "Own")), "Own must resolve from bin/");
        assertEquals(1L, envX.lookupProbes(), "the first lookup reads the class file");

        // X rewrites its own class and records the write.
        write("demo/Own.java", """
                package demo;

                public final class Own {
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
        EcjIncrementalCompiler rewriting = newCompiler(binDirX);
        rewriting.addWrittenListener((directory, typeKey, bytes) -> {
            writtenKey[0] = typeKey;
            writtenBytes[0] = bytes;
        });
        assertCompiles(rewriting, sourceRoot.resolve("demo/Own.java"));
        envX.markWritten(binDirX, writtenKey[0], writtenBytes[0]);

        // X's own next lookup: served from the cache — the fresh reader — with the probe count flat.
        envX.beginCompile();
        NameEnvironmentAnswer after = envX.findType(key("demo", "Own"));
        assertNotNull(after, "Own must still resolve after being rewritten");
        assertTrue(methodNames(after).contains("marker"),
                "the writer must be served the reader it cached from its own written bytes");
        assertEquals(1L, envX.lookupProbes(),
                "the writer's own write must not force a re-read: no extra disk probe");
        assertEquals(1L, envX.readerHitCount(), "the lookup must be served from outputReaders");
    }

    /**
     * A class nobody wrote keeps being served from cache across compiles — and across a sibling's write of a
     * DIFFERENT class: the registry records writes per type key, so an unchanged type's reader is never
     * invalidated by a sibling rewriting another type.
     */
    @Test
    void anUnchangedClassStaysCachedEvenWhenASiblingWritesAnotherClass() throws IOException {
        Path stable = write("demo/Stable.java", """
                package demo;

                public final class Stable {
                    public static int value() {
                        return 1;
                    }
                }
                """);
        Path other = write("demo/Other.java", """
                package demo;

                public final class Other {
                    public static int value() {
                        return 1;
                    }
                }
                """);
        assertCompiles(newCompiler(binDirX), stable, other);

        WriteRegistry registry = new WriteRegistry();
        CachingNameEnvironment envX = new CachingNameEnvironment("", binDirX, new CachingNameEnvironment.SharedIndex());
        envX.setWriteRegistry(registry);
        CachingNameEnvironment envY = new CachingNameEnvironment(binDirX.toString(), binDirY,
                new CachingNameEnvironment.SharedIndex());
        envY.setWriteRegistry(registry);

        // Y caches readers for both classes: one disk read each, no write observed.
        envY.beginCompile();
        assertNotNull(envY.findType(key("demo", "Stable")), "Stable must resolve");
        assertNotNull(envY.findType(key("demo", "Other")), "Other must resolve");
        assertEquals(2L, envY.lookupProbes(), "both classes are read from disk once");

        // X rewrites Other only.
        write("demo/Other.java", """
                package demo;

                public final class Other {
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
        EcjIncrementalCompiler rewriting = newCompiler(binDirX);
        rewriting.addWrittenListener((directory, typeKey, bytes) -> {
            writtenKey[0] = typeKey;
            writtenBytes[0] = bytes;
        });
        assertCompiles(rewriting, sourceRoot.resolve("demo/Other.java"));
        envX.markWritten(binDirX, writtenKey[0], writtenBytes[0]);

        // Y's next compile: Stable — never written — must keep hitting its cached reader; Other must re-read.
        envY.beginCompile();
        assertNotNull(envY.findType(key("demo", "Stable")), "Stable must still resolve");
        assertEquals(2L, envY.lookupProbes(),
                "a sibling's write of another class must not invalidate an unchanged class's reader");
        assertEquals(1L, envY.readerHitCount(), "Stable must be served from outputReaders");
        NameEnvironmentAnswer otherAfter = envY.findType(key("demo", "Other"));
        assertNotNull(otherAfter, "Other must still resolve after being rewritten");
        assertTrue(methodNames(otherAfter).contains("marker"),
                "the rewritten class must answer with its new structure");
        assertEquals(3L, envY.lookupProbes(), "only the rewritten class is re-read");
    }

    /**
     * Presence in an output directory is answered from the build's knowledge, never from the disk: a type the
     * registry says lives in a directory is read through (the read itself is the one probe), and a type it
     * says is absent costs no filesystem access at all — the lookup falls through to the jar and JDK steps.
     * This is what replaced the per-lookup stat probe that cost real project 12,067 filesystem stats per
     * pass (~400 ms of a 464 ms single-file compile).
     */
    @Test
    void outputPresenceIsAnsweredFromKnowledgeNotFromDisk() throws IOException {
        Path sharedSource = write("demo/Shared.java", """
                package demo;

                public final class Shared {
                    public static int value() {
                        return 1;
                    }
                }
                """);
        assertCompiles(newCompiler(binDirX), sharedSource);

        WriteRegistry registry = new WriteRegistry();
        CachingNameEnvironment envX = new CachingNameEnvironment("", binDirX,
                new CachingNameEnvironment.SharedIndex());
        envX.setWriteRegistry(registry);
        // X's write is recorded with its directory — the shared registry is what makes it visible to Y.
        envX.markWritten(binDirX, "demo/Shared",
                Files.readAllBytes(binDirX.resolve("demo/Shared.class")));

        // Y declares X's output as a build output, as the plugin declares every module output.
        CachingNameEnvironment envY = new CachingNameEnvironment(binDirX.toString(), binDirY,
                new CachingNameEnvironment.SharedIndex());
        envY.setWriteRegistry(registry);
        envY.setOutputDirectories(java.util.List.of(binDirX));

        envY.beginCompile();
        assertNotNull(envY.findType(key("demo", "Shared")), "Shared must resolve from the declared output");
        assertEquals(1L, envY.lookupProbes(), "the answer is the class file read itself — one probe");

        // A type nobody wrote: the knowledge says absent from every declared output, and the lookup must not
        // touch the filesystem to conclude that.
        assertNull(envY.findType(key("demo", "Ghost")), "Ghost exists nowhere");
        assertEquals(1L, envY.lookupProbes(), "a knowledge-absent lookup must not probe the disk");
    }

    /**
     * isPackage is answered from the build's knowledge, never from the disk: a package a seeded class lives
     * under answers true through an environment whose bin directory does not even exist, and an unknown
     * package answers false without a stat. The stat probe this replaced was invisible to dirStats and cost
     * ~47 ms per pass on a reference project.
     */
    @Test
    void isPackageIsAnsweredFromKnowledgeNotFromDisk() {
        WriteRegistry registry = new WriteRegistry();
        registry.seed(binDirX, "demo/chat/ChatMessage");
        assertTrue(registry.isKnownPackage("demo"), "a seeded type contributes its package prefixes");
        assertTrue(registry.isKnownPackage("demo/chat"), "a seeded type contributes its package prefixes");
        assertFalse(registry.isKnownPackage("demo/ghost"), "an unknown package stays unknown");

        CachingNameEnvironment env = new CachingNameEnvironment("", binDirY,
                new CachingNameEnvironment.SharedIndex());
        env.setWriteRegistry(registry);
        assertTrue(env.isPackage(new char[][]{ "demo".toCharArray() }, "chat".toCharArray()),
                "package from seeded knowledge — binDirY need not exist");
        assertFalse(env.isPackage(new char[][]{ "demo".toCharArray() }, "ghost".toCharArray()),
                "unknown package, answered without touching the disk");
    }

    private Path write(String relativePath, String source) throws IOException {
        Path file = sourceRoot.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source, StandardCharsets.UTF_8);
        return file;
    }

    private EcjIncrementalCompiler newCompiler(Path binDir) {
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
