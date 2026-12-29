package hr.hrg.jetbrains.jcodebuddy.incremental;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The output stamps and the class count: what the external-change detector compares between passes, and
 * what Diagnose reports. Both are pure file-system queries — the store instance behind them needs no
 * service, and a null one is the honest minimum for that.
 *
 * <p>The maintained counts (latency plan, T3) are tested here too: the writer and the deletion paths keep
 * them, and {@code outputIncomplete} reads them instead of walking the tree on every changed pass.</p>
 */
public class ClassOutputStoreTest {

    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    private final ClassOutputStore store = new ClassOutputStore(null);

    @Test
    public void outputSignatureIsAbsentForAMissingDirectory() {
        assertEquals("absent", ClassOutputStore.outputSignature(
                temporary.getRoot().toPath().resolve("nowhere")));
    }

    @Test
    public void outputSignatureCountsClassFilesAndIgnoresTheRest() throws Exception {
        Path output = temporary.newFolder("out").toPath();
        assertEquals("an empty output directory is zero classes at time zero",
                "0|0", ClassOutputStore.outputSignature(output));

        Files.writeString(output.resolve("A.class"), "x");
        Files.writeString(output.resolve("notes.txt"), "x");
        Files.createDirectories(output.resolve("pkg"));
        Files.writeString(output.resolve("pkg").resolve("B.class"), "xx");

        String signature = ClassOutputStore.outputSignature(output);
        assertTrue("the count comes first: " + signature, signature.startsWith("2|"));
        assertEquals(2, store.classFileCount(output));
        assertEquals(0, store.classFileCount(output.resolve("nowhere")));
        assertEquals(0, store.classFileCount(null));
    }

    @Test
    public void maintainedCountsRideTheWriterAndTheDeletions() throws Exception {
        Path root = temporary.newFolder("src").toPath();
        Path output = temporary.newFolder("out").toPath();
        store.rememberSourceCount(root, 30);
        assertEquals("the hash pass's walk set the source count", 30, store.sourceCount(root));

        byte[] bytes = "x".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        store.recordOwnClass(output, output.resolve("pkg/A.class"), bytes);
        store.recordOwnClass(output, output.resolve("pkg/A$Inner.class"), bytes);
        // Re-recording the identity of a class already in the store is not a new class file.
        store.recordOwnClass(output, output.resolve("pkg/A.class"), bytes);
        assertEquals("only new class files add to the count", 2, store.classCount(output));

        // A deletion loses one source; the count never goes below zero.
        IncrementalBuildService.SourceRoot sourceRoot =
                new IncrementalBuildService.SourceRoot(null, root, output, false);
        store.forgetSourceCount(sourceRoot);
        store.forgetSourceCount(sourceRoot);
        assertEquals(28, store.sourceCount(root));
    }

    @Test
    public void outputIncompleteReadsTheMaintainedCountsNotTheTree() throws Exception {
        Path root = temporary.newFolder("src").toPath();
        for (int index = 0; index < 25; index++) {
            Files.writeString(root.resolve("T" + index + ".java"), "class T" + index + "{}");
        }
        Path output = temporary.newFolder("out").toPath();
        IncrementalBuildService.SourceRoot sourceRoot =
                new IncrementalBuildService.SourceRoot(null, root, output, false);

        // No count kept yet: the one walk a root ever costs seeds both counts — 25 sources, 0 classes —
        // and 0 * 2 < 25 is the incomplete verdict the whole-root fallback exists for.
        assertTrue("an output with no classes is incomplete", store.outputIncomplete(sourceRoot));

        // Thirteen classes recorded by the writer, then the output directory disappears from under the
        // check. The maintained count says 13 * 2 >= 25 — complete. A per-pass walk would have found
        // zero classes and said incomplete; the count is the answer, not the tree.
        byte[] bytes = "x".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        for (int index = 0; index < 13; index++) {
            store.recordOwnClass(output, output.resolve("T" + index + ".class"), bytes);
        }
        Files.delete(output);
        assertFalse("the maintained counts decide, not a re-walk", store.outputIncomplete(sourceRoot));

        // The shortcut is unchanged: a root with fewer than 20 sources is never "incomplete".
        Path small = temporary.newFolder("small").toPath();
        Files.writeString(small.resolve("Only.java"), "class Only{}");
        assertFalse(store.outputIncomplete(
                new IncrementalBuildService.SourceRoot(null, small, output, false)));
    }

    @Test
    public void theStampsWriteReStampsOnlyWhatAWriteTouched() throws Exception {
        Path written = temporary.newFolder("written").toPath();
        Path untouched = temporary.newFolder("untouched").toPath();
        Files.writeString(written.resolve("A.class"), "x");
        String writtenKey = written.toAbsolutePath().normalize().toString();
        String untouchedKey = untouched.toAbsolutePath().normalize().toString();
        Map<String, String> saved = new LinkedHashMap<>();
        saved.put(writtenKey, "stale|0");
        // The untouched output's saved stamp and its disk state disagree on purpose: only a walk would
        // overwrite the stamp, and the walk is exactly what a pass that wrote nothing here must not pay.
        saved.put(untouchedKey, "999|999");
        Files.writeString(untouched.resolve("B.class"), "x");

        store.recordOwnClass(written, written.resolve("A.class"),
                "x".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Map<String, String> stamps = store.stampWritten(saved);

        assertTrue("the written output is re-stamped from disk: " + stamps.get(writtenKey),
                stamps.get(writtenKey).startsWith("1|"));
        assertEquals("the untouched output keeps its saved stamp", "999|999", stamps.get(untouchedKey));
    }

    /**
     * The drift check's comparison table is the store's in-memory map, never the persisted
     * class-hashes.tsv re-read per pass (latency round 2, thread B): the file is a debounced mirror
     * only this plugin writes, so the map is complete — identities this session's writer recorded but
     * the file has not flushed yet are visible to the check — and fresher. The test proves the verdict
     * with the file never written at all.
     */
    @Test
    public void theDriftCheckReadsTheInMemoryStoreNotThePersistedFile() throws Exception {
        Path root = temporary.newFolder("src").toPath();
        Path output = temporary.newFolder("out").toPath();
        IncrementalBuildService.SourceRoot sourceRoot =
                new IncrementalBuildService.SourceRoot(null, root, output, false);
        Path source = root.resolve("demo").resolve("A.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source, "class A {}");
        Path classFile = output.resolve("demo").resolve("A.class");
        Files.createDirectories(classFile.getParent());
        byte[] written = "this compiler's bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        store.recordOwnClass(output, classFile, written);

        // No saveOwnClassHashes() call: class-hashes.tsv does not exist, and the verdict still comes
        // from the map the writer fed. Another tool replaced the class file — that is drift.
        Files.writeString(classFile, "another tool's bytes");
        assertTrue("an overwrite is drift, from the in-memory map alone",
                store.classOutputDrifted(sourceRoot, source, store.knownClassHashes()));

        // The recorded bytes are back on disk: the identity matches, no drift.
        Files.writeString(classFile, "this compiler's bytes");
        assertFalse("the recorded identity matches the disk again",
                store.classOutputDrifted(sourceRoot, source, store.knownClassHashes()));

        // A class the store has never seen: no expectation, and an expectation-less class is never
        // "drifted" — the check answers only about the bytes this compiler wrote.
        Path unknownSource = root.resolve("demo").resolve("B.java");
        Files.writeString(unknownSource, "class B {}");
        Path unknownClass = output.resolve("demo").resolve("B.class");
        Files.writeString(unknownClass, "x");
        assertFalse("no expectation, no drift verdict",
                store.classOutputDrifted(sourceRoot, unknownSource, store.knownClassHashes()));
    }
}
