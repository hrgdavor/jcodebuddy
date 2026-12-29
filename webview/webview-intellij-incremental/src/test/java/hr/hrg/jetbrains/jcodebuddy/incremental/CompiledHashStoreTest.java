package hr.hrg.jetbrains.jcodebuddy.incremental;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

public class CompiledHashStoreTest {

    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void hashesChangeWithContentAndRoundTrip() throws Exception {
        Path project = temporary.getRoot().toPath();
        Path source = project.resolve("A.java");
        Files.writeString(source, "class A {}");
        String first = CompiledHashStore.hash(source);
        Files.writeString(source, "class A { int x; }");
        String second = CompiledHashStore.hash(source);
        assertNotEquals(first, second);

        CompiledHashStore store = new CompiledHashStore(project);
        store.save("signature", Map.of(source, second));
        CompiledHashStore.State loaded = store.load();
        assertEquals("signature", loaded.signature());
        assertEquals(second, loaded.hashes().get(source));
        assertTrue(Files.isRegularFile(store.file()));
    }

    @Test
    public void lineEndingsAreNormalisedSoCheckoutsHashAlike() throws Exception {
        // AGENTS.md § 0.1: a CRLF checkout and an LF checkout of the same code must produce the same
        // checksum, or the hash store becomes a property of the developer's git configuration.
        byte[] crlf = "package p;\r\n\r\nclass A {}\r\n".getBytes(StandardCharsets.UTF_8);
        byte[] lf = "package p;\n\nclass A {}\n".getBytes(StandardCharsets.UTF_8);
        assertEquals(CompiledHashStore.hash(lf), CompiledHashStore.hash(crlf));

        Path dir = temporary.newFolder("norm").toPath();
        Path crlfFile = dir.resolve("Crlf.java");
        Path lfFile = dir.resolve("Lf.java");
        Files.write(crlfFile, crlf);
        Files.write(lfFile, lf);
        assertEquals(CompiledHashStore.hash(lfFile), CompiledHashStore.hash(crlfFile));
    }

    @Test
    public void loneCarriageReturnsNormaliseLikeLineFeed() {
        assertEquals(CompiledHashStore.hash("a\nb".getBytes(StandardCharsets.UTF_8)),
                CompiledHashStore.hash("a\rb".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    public void hashIsSixteenLowercaseHexCharacters() {
        assertTrue(CompiledHashStore.hash("class A {}".getBytes(StandardCharsets.UTF_8))
                .matches("[0-9a-f]{16}"));
    }

    @Test
    public void corruptEntriesAreSkippedAndValidOnesSurvive() throws Exception {
        Path project = temporary.getRoot().toPath();
        CompiledHashStore store = new CompiledHashStore(project);
        Files.createDirectories(store.file().getParent());
        Path source = project.resolve("A.java");
        String signature = Base64.getEncoder().encodeToString("sig".getBytes(StandardCharsets.UTF_8));
        String encodedPath = Base64.getEncoder().encodeToString(source.toString().getBytes(StandardCharsets.UTF_8));
        Files.writeString(store.file(), String.join("\n",
                "# signature " + signature,
                "",
                "# a comment",
                "no-tab-line",
                "!!!not-base64!!!\tdeadbeef",
                encodedPath + "\tf00d",
                ""), StandardCharsets.UTF_8);

        CompiledHashStore.State state = store.load();
        assertEquals("sig", state.signature());
        assertEquals(Map.of(source, "f00d"), state.hashes());
    }

    @Test
    public void saveIsAtomicAndClearRemovesTheFile() throws Exception {
        Path project = temporary.getRoot().toPath();
        CompiledHashStore store = new CompiledHashStore(project);
        store.save("sig", Map.of(project.resolve("A.java"), "abc"));
        assertTrue(Files.isRegularFile(store.file()));
        assertFalse("the atomic move must leave no temporary beside the file",
                Files.exists(store.file().resolveSibling(store.file().getFileName() + ".tmp")));
        store.clear();
        assertFalse(Files.exists(store.file()));
        assertEquals("", store.load().signature());
        assertTrue(store.load().hashes().isEmpty());
    }
}
