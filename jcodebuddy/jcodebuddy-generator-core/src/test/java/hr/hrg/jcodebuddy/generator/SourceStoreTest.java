package hr.hrg.jcodebuddy.generator;

import hr.hrg.jcodebuddy.engine.index.ContentHash;
import hr.hrg.jcodebuddy.engine.index.FileMetadata;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The joint facility's statements, asserted where the plan's P1 "done means" asks for evidence rather than
 * assertion: the facility serving both faces (a written output recorded, a later read in the same session
 * served from it without a disk read of the source), the option's inertness with the flag off, byte-identical
 * output with the flag on, and a forced cache anomaly falling back to the disk path, completing the pass and
 * reporting the fallback.
 *
 * <p>The DEC-041 ladder and the durable backing get their own statements: a session hit serves without a
 * content read, a file that moved past its entry is re-read rather than served stale, and a durable entry
 * lets a fresh session answer facts without parsing. {@code SourceReader}'s parse contract is {@code
 * SourceReader}'s to test; this class tests the layer over it.</p>
 */
class SourceStoreTest {

    @TempDir
    Path root;

    @TempDir
    Path derived;

    private static final String A_CLASS = "class A {}\n";

    // ---------- face 1: listing ----------

    @Test
    void listsSourcesByTheOneEnumerationPolicy() throws IOException {
        source("a/First.java", "class First {}\n");
        source("z/Last.java", "class Last {}\n");
        source("notes.txt", "not java\n");
        source("target/Generated.java", "class Generated {}\n");

        SourceStore store = SourceStore.disk(root);

        assertEquals(List.of("a/First.java", "z/Last.java"), relativeNames(store.listSources()));
    }

    // ---------- face 2: resolve / policy ----------

    @Test
    void accessResolvesAgainstTheRootAndRefusesEscapes() throws IOException {
        SourceStore store = SourceStore.disk(root);

        assertEquals(root.resolve("src/A.java").normalize(), store.access(root.resolve("src/A.java")));
        assertEquals(root.resolve("src/A.java").normalize(), store.access(Path.of("src/A.java")));
        assertThrows(IllegalArgumentException.class, () -> store.access(Path.of("..", "outside.java")));
    }

    // ---------- the done means: both faces served ----------

    @Test
    void writtenOutputIsServedFromMemoryWithoutReadingTheDisk() throws IOException {
        SourceStore store = SourceStore.cached(root, derived);
        Path file = root.resolve("src/A.java");

        store.write(file, A_CLASS);
        SourceStore.Contents contents = store.read(file);

        assertEquals(A_CLASS, contents.text());
        // The read was served from the bytes the write recorded: no source was read from disk, and the parse
        // and the facts come from the in-memory text, not from reopening the file.
        assertEquals(0, store.contentReads());
        assertEquals(1, store.sessionHits());
        assertTrue(contents.parsed().readable());
        assertNotNull(contents.facts());
        assertEquals(0, store.contentReads());
    }

    /**
     * One runtime, two builders: builder A generates, builder B consumes builder A's output through the same
     * facility — plan P3's done means, literally ("a two-builder run in one runtime where builder B consumes
     * builder A's output from the facility without a disk read"). The generators' own migration onto the
     * facility is the open P1 step; this statement proves the coordination the migrated builders will use.
     */
    @Test
    void twoBuildersInOneRuntimeTheSecondConsumesTheFirstsOutputWithoutADiskRead() throws IOException {
        SourceStore store = SourceStore.cached(root, derived);

        // Builder A runs first, builder B second — one runtime, one facility between them.
        new FirstBuilder().run(store);
        new SecondBuilder().run(store);

        // B was served A's bytes from the handoff: the producer's write recorded them, and B's consume took
        // them without a disk read of the source.
        assertEquals(0, store.contentReads(), "builder B must not read builder A's output from disk");
        assertEquals(1, store.sessionHits(), "builder B's consume is the session hit");
        assertEquals(2, store.writeCount(), "both builders wrote through the facility");

        // The handoff is a layer over the disk write, never a replacement: B's output is correct on disk...
        Path bOutput = store.root().resolve("gen/B.java");
        assertEquals("// generated from A: " + A_CLASS, Files.readString(bOutput, StandardCharsets.UTF_8));
        // ...and reading it back through the facility is another handoff hit — still no disk read.
        assertEquals("// generated from A: " + A_CLASS, store.text(bOutput));
        assertEquals(0, store.contentReads());

        // The pass completed clean: nothing anomalous happened, so nothing was reported.
        assertEquals(List.of(), store.problems());
    }

    @Test
    void aFileTheSessionHasNotSeenIsReadFromDisk() throws IOException {
        SourceStore store = SourceStore.cached(root, derived);
        Path file = source("src/B.java", "class B {}\n");

        SourceStore.Contents contents = store.read(file);

        assertEquals("class B {}\n", contents.text());
        assertEquals(1, store.contentReads());
        assertEquals(0, store.sessionHits());
    }

    @Test
    void aSecondReadOfTheSameFileIsASessionHitNotADiskRead() throws IOException {
        SourceStore store = SourceStore.cached(root, derived);
        Path file = source("src/C.java", "class C {}\n");

        store.read(file);
        SourceStore.Contents second = store.read(file);

        assertEquals("class C {}\n", second.text());
        assertEquals(1, store.contentReads());
        assertEquals(1, store.sessionHits());
    }

    // ---------- the done means: inert when off, byte-identical when on ----------

    @Test
    void diskModeIsInertAndReflectsTheFileOnDisk() throws IOException {
        SourceStore store = SourceStore.disk(root);
        Path file = source("src/D.java", "class D {}\n");

        assertEquals("class D {}\n", store.read(file).text());
        assertEquals(1, store.contentReads());
        assertEquals(0, store.sessionHits());

        // Nothing is cached: a change on disk is seen by the next read, exactly as opening the file by hand.
        source("src/D.java", "class D2 { int x = 1; }\n");
        assertEquals("class D2 { int x = 1; }\n", store.read(file).text());
        assertEquals(2, store.contentReads());

        // A DISK write records nothing for a later session hit.
        store.write(file, "class Written {}\n");
        assertEquals("class Written {}\n", store.read(file).text());
        assertEquals(0, store.sessionHits());
    }

    @Test
    void cachedModeWritesBytesIdenticalToADirectWrite() throws IOException {
        SourceStore store = SourceStore.cached(root, derived);
        String text = "class E {}\n";
        Path viaStore = root.resolve("src/E.java");
        Path direct = root.resolve("src/F.java");

        store.write(viaStore, text);
        Files.writeString(direct, text, StandardCharsets.UTF_8);

        assertArrayEquals(Files.readAllBytes(direct), Files.readAllBytes(viaStore));
        // The recorded validity token is the repository's one content hash of the written bytes.
        SourceStore.Contents contents = store.read(viaStore);
        assertEquals(ContentHash.of(viaStore), contents.checksum());
    }

    // ---------- the done means: a forced cache anomaly falls back and is reported ----------

    @Test
    void aCorruptDurableEntryFallsBackToDiskAndIsReported() throws IOException {
        Path corrupt = derived.resolve("cache/src/A.java.json");
        Files.createDirectories(corrupt.getParent());
        Files.writeString(corrupt, "{{{ not a base entry", StandardCharsets.UTF_8);
        source("src/A.java", A_CLASS);

        SourceStore store = SourceStore.cached(root, derived);
        SourceStore.Contents contents = store.read(root.resolve("src/A.java"));

        // The pass completed on the disk path, and the anomaly was reported rather than swallowed.
        assertEquals(A_CLASS, contents.text());
        assertTrue(store.fallbackCount() >= 1);
        // The fallback is reported through the problem line: a corrupt base entry is an anomaly the pass must
        // see, not swallow. (FileMetadata.parse names the JSON defect; naming the file is a refinement left
        // to the generator migration, where the caller already knows which file it asked for.)
        assertTrue(store.problems().stream().anyMatch(p -> p.contains("base entry")),
                "the fallback should report the corrupt base entry: " + store.problems());
    }

    @Test
    void aTamperedHandoffFileFallsBackToDiskAndIsReported() throws IOException {
        SourceStore store = SourceStore.cached(root, derived);
        Path file = root.resolve("src/A.java");

        // Builder A writes its output through the facility: the bytes are recorded with their WyHash.
        store.write(file, A_CLASS);

        // The file is tampered with on disk behind the producer's back: the content moves, and the stat moves
        // with it (set explicitly, so the statement does not depend on write timing).
        String tampered = A_CLASS + "// tampered\n";
        Files.writeString(file, tampered, StandardCharsets.UTF_8);
        Files.setLastModifiedTime(file,
                FileTime.fromMillis(Files.getLastModifiedTime(file).toMillis() + 60_000));

        // Builder B consumes the handoff: the identity check fails — the recorded hash no longer matches the
        // file on disk — so the facility falls back to the disk read (the pass completes with the disk's
        // truth) and reports the fallback: plan P3's consumption rule, verify the identity before trusting
        // it, and when the hash does not match, fall back to the disk read and report it.
        SourceStore.Contents contents = store.read(file);

        assertEquals(tampered, contents.text(), "the fallback serves the disk's truth, not the recorded bytes");
        assertEquals(1, store.fallbackCount(), "the tampered handoff reports exactly its one fallback");
        assertTrue(store.problems().stream().anyMatch(line -> line.contains("handoff")),
                "the problem line should name the handoff identity mismatch: " + store.problems());
    }

    // ---------- the DEC-041 ladder ----------

    @Test
    void aFileChangedAfterCachingIsRereadNotServedStale() throws IOException {
        SourceStore store = SourceStore.cached(root, derived);
        Path file = source("src/G.java", "class G {}\n");

        assertEquals("class G {}\n", store.read(file).text());
        source("src/G.java", "class G { int x = 1; }\n");

        // The entry's stat and hash no longer describe the file, so it is re-read rather than served stale.
        assertEquals("class G { int x = 1; }\n", store.read(file).text());
        assertEquals(2, store.contentReads());
        // A read entry whose content legitimately moved on is ordinary invalidation, not an anomaly: the
        // re-read is silent. The handoff face reports its verification failures; this face does not.
        assertEquals(List.of(), store.problems());
    }

    // ---------- the durable backing ----------

    @Test
    void factsComeFromTheParseAndAreStoredDurable() throws IOException {
        SourceStore store = SourceStore.cached(root, derived);
        Path file = source("src/H.java", "package p;\nimport q.R;\nclass H {}\n");

        FileMetadata facts = store.read(file).facts();

        assertNotNull(facts);
        assertEquals("src/H.java", facts.path());
        assertEquals(ContentHash.of(file), facts.checksum());
        assertTrue(facts.imports().stream().anyMatch(line -> line.contains("q.R")));
        assertTrue(Files.exists(derived.resolve("cache/src/H.java.json")),
                "a parsed file's facts are stored for the next pass");
    }

    @Test
    void theDurableCacheServesFactsToAFreshSessionWithoutParsing() throws IOException {
        Path file = source("src/I.java", "class I {}\n");

        SourceStore first = SourceStore.cached(root, derived);
        assertNotNull(first.read(file).facts());

        // A fresh session (a new facility, the same durable cache) answers the facts from the stored entry:
        // the file is unchanged, so the DEC-041 ladder reuses the entry and no parse happens.
        SourceStore second = SourceStore.cached(root, derived);
        FileMetadata facts = second.read(file).facts();

        assertNotNull(facts);
        assertEquals(ContentHash.of(file), facts.checksum());
        assertEquals(0, second.parseCount());
    }

    // ---------- helpers ----------

    /** Builder A: generates one source file through the facility's single write path. */
    private static final class FirstBuilder {
        void run(SourceStore store) throws IOException {
            store.write(store.root().resolve("gen/A.java"), A_CLASS);
        }
    }

    /** Builder B: consumes builder A's output through the same facility, then generates its own. */
    private static final class SecondBuilder {
        void run(SourceStore store) throws IOException {
            String consumed = store.text(store.root().resolve("gen/A.java"));
            store.write(store.root().resolve("gen/B.java"), "// generated from A: " + consumed);
        }
    }

    private Path source(String relative, String content) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }

    private List<String> relativeNames(List<Path> files) {
        return files.stream().map(file -> root.relativize(file).toString().replace('\\', '/')).toList();
    }
}
