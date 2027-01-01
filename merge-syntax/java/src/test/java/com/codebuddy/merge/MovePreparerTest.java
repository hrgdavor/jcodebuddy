// {@link com.codebuddy.merge.MovePreparerTest} The preparation pass on a real three-tree repository: the other side's change, placed in the moved content.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.revwalk.RevCommit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The pass against real git trees, under neutral names: a base commit carries a member, a field
 * and a file; our side moves them (a method to another class, a field within its own file, a whole
 * file to a new path); the other side changes the method's body and deletes a second member. The
 * preparation reads the three trees the way git will merge them and places the other side's change
 * in the moved content - a member-level 3-way, not a replay of the commits.
 *
 * <p>A map entry the trees contradict is data, not a crash: an ambiguous name and a missing path
 * come back as entries carrying the reason, because the map is a human's claim.
 */
class MovePreparerTest {

    @TempDir
    Path repoDir;

    private static final String SERVICE = "src/main/java/example/SampleService.java";
    private static final String MOVED_TO = "modules/example/src/main/java/example/PingManagerImpl.java";
    private static final String LEGACY_OLD = "src/main/java/example/old/Legacy.java";
    private static final String LEGACY_NEW = "src/main/java/example/newpkg/Legacy.java";
    private static final String DUPLICATES = "src/main/java/example/Duplicates.java";

    private static final String SERVICE_BASE = """
        package example;

        public class SampleService {

            private PingMeta pingMeta;

            public boolean ping(Long orgId) {
                return pingMeta != null;
            }

            public void other() {
                log("other");
            }
        }""";

    /** The other side: the method's body changed, the second member was deleted. */
    private static final String SERVICE_THEIRS = """
        package example;

        public class SampleService {

            private PingMeta pingMeta;

            public boolean ping(Long orgId) {
                return pingMeta != null && orgId > 0;
            }
        }""";

    /** Our side: the method moved out, the field changed position within the file. */
    private static final String SERVICE_OURS = """
        package example;

        public class SampleService {

            public void other() {
                log("other");
            }

            private PingMeta pingMeta;
        }""";

    private static final String MOVED_CONTENT = """
        package example.module;

        public class PingManagerImpl {

            public boolean ping(Long orgId) {
                return pingMeta != null;
            }
        }""";

    private static final String LEGACY_BASE = """
        package example.old;

        public class Legacy {

            public void run() {
                System.out.println("legacy");
            }
        }""";

    private static final String LEGACY_THEIRS = """
        package example.old;

        public class Legacy {

            public void run() {
                System.out.println("legacy v2");
            }
        }""";

    /** Two members sharing one name: the map entry for this file can only be ambiguous. */
    private static final String DUPLICATES_CONTENT = """
        package example;

        public class Duplicates {

            public boolean ping(Long orgId) {
                return true;
            }

            public boolean ping(Long orgId, Long serviceId) {
                return false;
            }
        }""";

    private static final MoveMap.Move PING_MOVED =
        new MoveMap.Move("member", "ping", SERVICE, MOVED_TO);
    private static final MoveMap.Move FIELD_MOVED =
        new MoveMap.Move("member", "pingMeta", SERVICE, SERVICE);
    private static final MoveMap.Move MEMBER_DELETED =
        new MoveMap.Move("member", "other", SERVICE, SERVICE);
    private static final MoveMap.Move FILE_MOVED =
        new MoveMap.Move("file", null, LEGACY_OLD, LEGACY_NEW);
    private static final MoveMap.Move AMBIGUOUS_NAME =
        new MoveMap.Move("member", "ping", DUPLICATES, DUPLICATES);
    private static final MoveMap.Move MISSING_PATH =
        new MoveMap.Move("member", "ghost", "src/main/java/example/Gone.java", "nowhere/Gone.java");

    @BeforeEach
    void buildRepository() throws Exception {
        try (Git git = Git.init().setDirectory(repoDir.toFile()).call()) {
            git.getRepository().getConfig().setString("user", null, "name", "Test");
            git.getRepository().getConfig().setString("user", null, "email", "test@example.com");
            git.getRepository().getConfig().save();

            write(git, SERVICE, SERVICE_BASE);
            write(git, LEGACY_OLD, LEGACY_BASE);
            write(git, DUPLICATES, DUPLICATES_CONTENT);
            git.add().addFilepattern(".").call();
            RevCommit base = git.commit().setMessage("base").setSign(false).call();

            git.checkout().setCreateBranch(true).setName("theirs").setStartPoint(base).call();
            write(git, SERVICE, SERVICE_THEIRS);
            write(git, LEGACY_OLD, LEGACY_THEIRS);
            git.add().addFilepattern(".").call();
            git.commit().setMessage("theirs changes the member and deletes another")
                .setSign(false).call();

            git.checkout().setCreateBranch(true).setName("ours").setStartPoint(base).call();
            write(git, SERVICE, SERVICE_OURS);
            write(git, MOVED_TO, MOVED_CONTENT);
            write(git, LEGACY_NEW, LEGACY_BASE);
            git.rm().setCached(true).addFilepattern(LEGACY_OLD).call();
            git.add().addFilepattern(".").call();
            git.commit().setMessage("ours moves the member, the field and the file")
                .setSign(false).call();
        }
    }

    private void write(Git git, String path, String content) throws IOException {
        Path file = repoDir.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private static MoveMap mapOf(MoveMap.Move... moves) {
        return new MoveMap(List.of(moves));
    }

    @Test
    @DisplayName("a moved member receives the other side's change at its destination")
    void aMovedMemberReceivesTheOtherSideChangeAtItsDestination() throws IOException {
        MovePreparer.Result result = MovePreparer.run(repoDir, "ours", "theirs", mapOf(PING_MOVED));
        MovePreparation preparation = result.preparations().get(0);

        assertEquals(MovePreparation.Status.PREPARED, preparation.status(),
            "the entry is prepared or it says why: " + preparation.reason());
        assertEquals(1, preparation.theirChangeRanges());
        assertFalse(preparation.destDiffersFromBase(),
            "the moved copy is the base member verbatim here");
        assertNotNull(preparation.preparedDest());
        assertTrue(preparation.preparedDest().contains("orgId > 0"),
            "the other side's change is in the prepared member: " + preparation.preparedDest());
        assertTrue(preparation.hasDestinationEdit());
        assertTrue(preparation.patch().startsWith("@"),
            "the destination edit travels as a patch: " + preparation.patch());
    }

    @Test
    @DisplayName("a member the other side left alone prepares with nothing to apply")
    void aMemberTheOtherSideLeftAlonePreparesWithNothingToApply() throws IOException {
        MovePreparer.Result result = MovePreparer.run(repoDir, "ours", "theirs", mapOf(FIELD_MOVED));
        MovePreparation preparation = result.preparations().get(0);

        assertEquals(MovePreparation.Status.PREPARED, preparation.status());
        assertEquals(0, preparation.theirChangeRanges());
        assertNull(preparation.preparedDest(),
            "nothing changed, so there is no prepared text to offer");
        assertNull(preparation.patch(), "and no destination edit to apply");
        assertFalse(preparation.hasDestinationEdit());
    }

    @Test
    @DisplayName("a member the other side deleted prepares its removal")
    void aMemberTheOtherSideDeletedPreparesItsRemoval() throws IOException {
        MovePreparer.Result result = MovePreparer.run(repoDir, "ours", "theirs", mapOf(MEMBER_DELETED));
        MovePreparation preparation = result.preparations().get(0);

        assertEquals(MovePreparation.Status.PREPARED, preparation.status(),
            "a side that no longer carries the member changed it by removing it: "
                + preparation.reason());
        assertEquals(1, preparation.theirChangeRanges());
        assertNotNull(preparation.patch());
        assertTrue(preparation.patch().contains("public void other()"),
            "the removal is the patch: " + preparation.patch());
        assertFalse(preparation.preparedDest().contains("public void other()"),
            "the prepared member carries the removal: " + preparation.preparedDest());
    }

    @Test
    @DisplayName("a whole-file move prepares the old path's change at the new path")
    void aWholeFileMovePreparesTheOldPathsChangeAtTheNewPath() throws IOException {
        MovePreparer.Result result = MovePreparer.run(repoDir, "ours", "theirs", mapOf(FILE_MOVED));
        MovePreparation preparation = result.preparations().get(0);

        assertEquals(MovePreparation.Status.PREPARED, preparation.status());
        assertEquals(1, preparation.theirChangeRanges());
        assertTrue(preparation.preparedDest().contains("legacy v2"),
            "the other side's change is in the new path's prepared content: "
                + preparation.preparedDest());
        assertTrue(preparation.patch().contains("legacy v2"));
    }

    @Test
    @DisplayName("an ambiguous name is data: the entry says why, it does not guess")
    void anAmbiguousNameIsDataTheEntrySaysWhyItDoesNotGuess() throws IOException {
        MovePreparer.Result result = MovePreparer.run(repoDir, "ours", "theirs", mapOf(AMBIGUOUS_NAME));
        MovePreparation preparation = result.preparations().get(0);

        assertEquals(MovePreparation.Status.AMBIGUOUS, preparation.status());
        assertTrue(preparation.reason().contains("more than one declaration"),
            "the reason names the collision: " + preparation.reason());
        assertNull(preparation.preparedDest());
    }

    @Test
    @DisplayName("a missing path is data: the entry says why, the run does not crash")
    void aMissingPathIsDataTheEntrySaysWhyTheRunDoesNotCrash() throws IOException {
        MovePreparer.Result result = MovePreparer.run(repoDir, "ours", "theirs", mapOf(MISSING_PATH));
        MovePreparation preparation = result.preparations().get(0);

        assertEquals(MovePreparation.Status.UNRESOLVABLE, preparation.status());
        assertTrue(preparation.reason().contains("merge base does not carry"),
            "the reason names the missing content: " + preparation.reason());
    }

    @Test
    @DisplayName("an unknown ref fails loudly")
    void anUnknownRefFailsLoudly() {
        assertThrows(IllegalArgumentException.class,
            () -> MovePreparer.run(repoDir, "ours", "no-such-ref", mapOf(PING_MOVED)));
    }

    @Test
    @DisplayName("the manifest round-trips every entry")
    void theManifestRoundTripsEveryEntry() throws IOException {
        MovePreparer.Result result = MovePreparer.run(repoDir, "ours", "theirs",
            mapOf(PING_MOVED, FIELD_MOVED, MEMBER_DELETED, FILE_MOVED, AMBIGUOUS_NAME, MISSING_PATH));
        MovePreparer.writeManifest(repoDir, result);

        MovePreparer.Manifest manifest = MovePreparer.loadManifest(repoDir);

        assertEquals(result.baseRef(), manifest.baseRef());
        assertEquals("ours", manifest.oursRef());
        assertEquals("theirs", manifest.theirsRef());
        assertEquals(6, manifest.preparations().size());
        List<MovePreparation.Status> statuses = manifest.preparations().stream()
            .map(MovePreparation::status).toList();
        assertEquals(List.of(MovePreparation.Status.PREPARED, MovePreparation.Status.PREPARED,
            MovePreparation.Status.PREPARED, MovePreparation.Status.PREPARED,
            MovePreparation.Status.AMBIGUOUS, MovePreparation.Status.UNRESOLVABLE), statuses);
        MovePreparation first = manifest.preparations().get(0);
        assertEquals("member", first.kind());
        assertEquals("ping", first.name());
        assertEquals(SERVICE, first.from());
        assertEquals(MOVED_TO, first.to());
        assertTrue(first.hasDestinationEdit(), "the patch survives the round trip");
    }
}