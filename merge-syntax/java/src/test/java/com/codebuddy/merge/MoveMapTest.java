// {@link com.codebuddy.merge.MoveMapTest} The human-authored move map: read, validated, and empty when the repository declares no moves.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The map is evidence a human supplies, so its contract is tested at the boundary: a readable
 * map yields its entries, a repository without the map declares nothing, and an entry the module
 * cannot honour fails with the entry named - a half-read move map at kickoff would resolve a
 * move-caused conflict with the wrong knowledge, which is worse than none.
 */
class MoveMapTest {

    @TempDir
    Path tempDir;

    private void writeMap(String json) throws IOException {
        Path file = tempDir.resolve(MoveMap.RELATIVE_PATH);
        Files.createDirectories(file.getParent());
        Files.writeString(file, json, StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("reads a map with member and file entries")
    void readsAMapWithMemberAndFileEntries() throws IOException {
        writeMap("""
            {"moves": [
              {"kind": "member", "name": "ping", "from": "a/Sample.java", "to": "b/Ping.java"},
              {"kind": "file", "from": "old/Legacy.java", "to": "new/Legacy.java"},
              {"kind": "member", "name": "meta", "from": "a/Sample.java", "to": "a/Sample.java",
               "futureKey": true}
            ]}""");

        MoveMap map = MoveMap.load(tempDir);

        assertEquals(3, map.moves().size());
        assertTrue(map.moves().get(0).isMember());
        assertEquals("ping", map.moves().get(0).name());
        assertTrue(map.moves().get(1).isFile());
        assertNull(map.moves().get(1).name(), "a file entry carries no name");
        assertEquals("meta", map.moves().get(2).name(),
            "unknown fields are ignored, so the file can grow beside the module's own keys");
    }

    @Test
    @DisplayName("a repository without the map declares no moves")
    void aRepositoryWithoutTheMapDeclaresNoMoves() throws IOException {
        MoveMap map = MoveMap.load(tempDir);
        assertTrue(map.moves().isEmpty());
    }

    @Test
    @DisplayName("an unknown kind fails with the entry named")
    void anUnknownKindFailsWithTheEntryNamed() throws IOException {
        writeMap("""
            {"moves": [{"kind": "directory", "name": "x", "from": "a/One.java", "to": "b/Two.java"}]}""");
        IllegalStateException failure = assertThrows(IllegalStateException.class,
            () -> MoveMap.load(tempDir));
        assertTrue(failure.getMessage().contains("unknown kind"), failure.getMessage());
        assertTrue(failure.getMessage().contains("a/One.java"),
            "the entry is named so the author can find it: " + failure.getMessage());
    }

    @Test
    @DisplayName("a member entry without a name fails")
    void aMemberEntryWithoutANameFails() throws IOException {
        writeMap("""
            {"moves": [{"kind": "member", "from": "a/Sample.java", "to": "b/Ping.java"}]}""");
        assertThrows(IllegalStateException.class, () -> MoveMap.load(tempDir));
    }

    @Test
    @DisplayName("a file entry carrying a name it does not use fails")
    void aFileEntryCarryingANameFails() throws IOException {
        writeMap("""
            {"moves": [{"kind": "file", "name": "Legacy", "from": "old/Legacy.java", "to": "new/Legacy.java"}]}""");
        assertThrows(IllegalStateException.class, () -> MoveMap.load(tempDir));
    }

    @Test
    @DisplayName("a missing path fails")
    void aMissingPathFails() throws IOException {
        writeMap("""
            {"moves": [{"kind": "file", "from": "", "to": "new/Legacy.java"}]}""");
        assertThrows(IllegalStateException.class, () -> MoveMap.load(tempDir));
    }

    @Test
    @DisplayName("a map that cannot be read fails loudly, not silently empty")
    void aMapThatCannotBeReadFailsLoudly() throws IOException {
        writeMap("{\"moves\": [");
        assertThrows(IOException.class, () -> MoveMap.load(tempDir));
    }
}