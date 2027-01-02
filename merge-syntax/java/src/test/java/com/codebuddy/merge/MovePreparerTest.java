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

    /** The other side changed inside the second overload: the incoming change is per candidate. */
    private static final String DUPLICATES_THEIRS = """
        package example;

        public class Duplicates {

            public boolean ping(Long orgId) {
                return true;
            }

            public boolean ping(Long orgId, Long serviceId) {
                return serviceId > 0;
            }
        }""";

    /** A second commit on their side: the other overload changes too, so the story is two steps. */
    private static final String DUPLICATES_THEIRS_2 = """
        package example;

        public class Duplicates {

            public boolean ping(Long orgId) {
                return orgId > 0;
            }

            public boolean ping(Long orgId, Long serviceId) {
                return serviceId > 0;
            }
        }""";

    /** The same collision with the second overload's parameter list spanning two lines. */
    private static final String OVERLOADS = "src/main/java/example/Overloads.java";
    private static final String OVERLOADS_CONTENT = """
        package example;

        public class Overloads {

            public boolean ping(Long orgId) {
                return true;
            }

            public boolean ping(Long orgId,
                Long serviceId) {
                return false;
            }
        }""";

    /** A field sharing its method's name: the rarest collision Java allows in one class body. */
    private static final String FIELD_AND_METHOD = "src/main/java/example/FieldAndMethod.java";
    private static final String FIELD_AND_METHOD_CONTENT = """
        package example;

        public class FieldAndMethod {

            private boolean ping;

            public boolean ping(Long orgId) {
                return ping;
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
            write(git, OVERLOADS, OVERLOADS_CONTENT);
            write(git, FIELD_AND_METHOD, FIELD_AND_METHOD_CONTENT);
            git.add().addFilepattern(".").call();
            RevCommit base = git.commit().setMessage("base").setSign(false).call();

            git.checkout().setCreateBranch(true).setName("theirs").setStartPoint(base).call();
            write(git, SERVICE, SERVICE_THEIRS);
            write(git, LEGACY_OLD, LEGACY_THEIRS);
            git.add().addFilepattern(".").call();
            git.commit().setMessage("theirs changes the member and deletes another")
                .setSign(false).call();

            write(git, DUPLICATES, DUPLICATES_THEIRS);
            git.add().addFilepattern(".").call();
            git.commit().setMessage("theirs changes the second overload")
                .setSign(false).call();

            write(git, DUPLICATES, DUPLICATES_THEIRS_2);
            git.add().addFilepattern(".").call();
            git.commit().setMessage("theirs changes the first overload")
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
        assertTrue(preparation.reason().contains("ping(Long orgId)")
            && preparation.reason().contains("ping(Long orgId, Long serviceId)"),
            "the reason names both candidates so the map can be completed: "
                + preparation.reason());
        assertNull(preparation.preparedDest());
        // The incoming change stays visible per candidate: each declaration carries the base's
        // copy and the other side's copy of THAT declaration, so the reviewer sees what the
        // other side did even though the name could not be resolved to one member.
        assertNotNull(preparation.candidates(), "the candidates ride the entry");
        assertEquals(2, preparation.candidates().size());
        assertEquals("ping(Long orgId)", preparation.candidates().get(0).display());
        assertEquals("ping(Long orgId, Long serviceId)",
            preparation.candidates().get(1).display());
        assertTrue(preparation.candidates().get(0).baseMember().contains("return true;"),
            "the first candidate carries the base's copy");
        assertTrue(preparation.candidates().get(0).theirsMember().contains("return orgId > 0;"),
            "and the other side's copy, which changed it in their last commit");
        assertTrue(preparation.candidates().get(1).baseMember().contains("return false;"),
            "the second candidate's base copy");
        assertTrue(preparation.candidates().get(1).theirsMember().contains("return serviceId > 0;"),
            "the second candidate's incoming change is readable: "
                + preparation.candidates().get(1).theirsMember());
        // The destination facts per candidate: our side never touched this file, so it carries
        // both declarations verbatim - the record says so instead of showing identical rows.
        assertEquals(0, preparation.candidates().get(0).destChangeRanges(),
            "our side carried the first declaration verbatim");
        assertEquals(preparation.candidates().get(0).baseMember(),
            preparation.candidates().get(0).destMember(),
            "the destination copy is the base's copy");
        assertNotNull(preparation.candidates().get(0).destLine(),
            "the destination window rides the candidate: the place a ported change lands");
        // The counts are measured per candidate and summed, never assumed: each overload changed
        // in one commit of their own.
        assertEquals(1, preparation.candidates().get(0).theirChangeRanges());
        assertEquals(1, preparation.candidates().get(1).theirChangeRanges());
        assertEquals(2, preparation.theirChangeRanges(),
            "the entry's count is the sum over its candidates");
        // And the history: two commits on their side, newest first, each changing one declaration.
        assertNotNull(preparation.theirsHistory());
        assertEquals(2, preparation.theirsHistory().size());
        assertEquals("theirs changes the first overload",
            preparation.theirsHistory().get(0).subject());
        assertEquals(1, preparation.theirsHistory().get(0).changes().size());
        assertEquals("ping(Long orgId)",
            preparation.theirsHistory().get(0).changes().get(0).display());
        assertEquals(1, preparation.theirsHistory().get(0).changes().get(0).added());
        assertEquals(1, preparation.theirsHistory().get(0).changes().get(0).removed());
        assertEquals("theirs changes the second overload",
            preparation.theirsHistory().get(1).subject());
        assertEquals("ping(Long orgId, Long serviceId)",
            preparation.theirsHistory().get(1).changes().get(0).display());
    }

    @Test
    @DisplayName("the declared signature picks one of the name's declarations")
    void theDeclaredSignaturePicksOneOfTheNamesDeclarations() throws IOException {
        MovePreparer.Result both = MovePreparer.run(repoDir, "ours", "theirs", mapOf(
            new MoveMap.Move("member", "ping", DUPLICATES, DUPLICATES, "Long orgId, Long serviceId"),
            new MoveMap.Move("member", "ping", DUPLICATES, DUPLICATES, "Long orgId")));
        assertEquals(MovePreparation.Status.PREPARED, both.preparations().get(0).status(),
            "the signature resolves the collision: " + both.preparations().get(0).reason());
        assertEquals(Integer.valueOf(8), both.preparations().get(0).destLine(),
            "the window is the second declaration's");
        assertEquals(Integer.valueOf(4), both.preparations().get(1).destLine(),
            "the other signature takes the first declaration's window");
        assertEquals("Long orgId, Long serviceId", both.preparations().get(0).signature(),
            "the signature rides the entry: the apply pass re-locates with it");
    }

    @Test
    @DisplayName("a signature compares with whitespace ignored across the lines a list spans")
    void aSignatureComparesWithWhitespaceIgnoredAcrossTheLinesAListSpans() throws IOException {
        MovePreparer.Result result = MovePreparer.run(repoDir, "ours", "theirs", mapOf(
            new MoveMap.Move("member", "ping", OVERLOADS, OVERLOADS, "Long orgId,Long serviceId")));
        MovePreparation preparation = result.preparations().get(0);
        assertEquals(MovePreparation.Status.PREPARED, preparation.status(),
            "the two-line parameter list is one signature: " + preparation.reason());
        assertEquals(Integer.valueOf(8), preparation.destLine(),
            "the window is the declaration whose list spans lines 8 and 9");
    }

    @Test
    @DisplayName("a signature that matches none stays ambiguous and names the candidates")
    void aSignatureThatMatchesNoneStaysAmbiguousAndNamesTheCandidates() throws IOException {
        MovePreparer.Result result = MovePreparer.run(repoDir, "ours", "theirs", mapOf(
            new MoveMap.Move("member", "ping", DUPLICATES, DUPLICATES, "int")));
        MovePreparation preparation = result.preparations().get(0);
        assertEquals(MovePreparation.Status.AMBIGUOUS, preparation.status());
        assertTrue(preparation.reason().contains("matches none"),
            "the reason says the signature matched nothing: " + preparation.reason());
        assertTrue(preparation.reason().contains("ping(Long orgId, Long serviceId)"),
            "the candidates are still named: " + preparation.reason());
    }

    @Test
    @DisplayName("a field sharing its method's name is disambiguated by the signature too")
    void aFieldSharingItsMethodsNameIsDisambiguatedByTheSignatureToo() throws IOException {
        MovePreparer.Result without = MovePreparer.run(repoDir, "ours", "theirs", mapOf(
            new MoveMap.Move("member", "ping", FIELD_AND_METHOD, FIELD_AND_METHOD)));
        assertEquals(MovePreparation.Status.AMBIGUOUS, without.preparations().get(0).status(),
            "field and method under one name is a collision like any other");
        assertTrue(without.preparations().get(0).reason().contains("ping(Long orgId)"),
            "the method candidate is named: " + without.preparations().get(0).reason());
        MovePreparer.Result with = MovePreparer.run(repoDir, "ours", "theirs", mapOf(
            new MoveMap.Move("member", "ping", FIELD_AND_METHOD, FIELD_AND_METHOD, "Long orgId")));
        assertEquals(MovePreparation.Status.PREPARED, with.preparations().get(0).status(),
            "the signature picks the method: " + with.preparations().get(0).reason());
        assertEquals(Integer.valueOf(6), with.preparations().get(0).destLine(),
            "the window is the method's, not the field's");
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
        // The panes' windows survive the round trip: ping is the fifth line of the destination
        // (the moved copy) and the seventh of the other side's old home (its field sits above
        // it there); three lines long in each.
        assertEquals(4, first.destLine());
        assertEquals(3, first.destLines());
        assertEquals(6, first.srcLine());
        assertEquals(3, first.srcLines());
        // The base's own copy of the member rides the round trip too: the page's diffs read the
        // other side's change against it inside the member.
        assertEquals("    public boolean ping(Long orgId) {\n"
            + "        return pingMeta != null;\n"
            + "    }", first.baseMember());
        // And the whole-file sources ride once per path PER SIDE: ours at the destination, theirs
        // at the old home - the panes dim everything outside the member inside them. The same
        // path can be both (SERVICE is the old home here and the destination of the field move),
        // and the two maps must never cross.
        assertEquals(MOVED_CONTENT, manifest.oursSources().get(MOVED_TO));
        assertEquals(SERVICE_THEIRS, manifest.theirsSources().get(SERVICE));
        assertEquals(SERVICE_OURS, manifest.oursSources().get(SERVICE),
            "ours at SERVICE is the destination of the field move, not theirs' old home");
    }

    @Test
    @DisplayName("the apply pass splices the prepared text over the window it locates in the working tree")
    void applyEntrySplicesThePreparedTextOverTheLocatedWindow() throws IOException {
        Path repo = repoDir.resolve("apply");
        Files.createDirectories(repo);
        String dest = """
            package example.module;

            public class PingManagerImpl {

                public boolean ping(Long orgId) {
                    return pingMeta != null;
                }
            }""";
        Files.writeString(repo.resolve("B.java"), dest, StandardCharsets.UTF_8);
        MovePreparation preparation = new MovePreparation("member", "ping", SERVICE, "B.java",
            MovePreparation.Status.PREPARED, null, 1, false,
            """
                public boolean ping(Long orgId) {
                    return pingMeta != null && orgId > 0;
                }""", null);

        assertNull(MovePreparer.applyEntry(repo, preparation), "the write happened");

        String written = Files.readString(repo.resolve("B.java"), StandardCharsets.UTF_8);
        assertTrue(written.contains("orgId > 0"), "the other side's change landed: " + written);
        assertTrue(written.contains("public class PingManagerImpl"), "the class stands: " + written);
        assertFalse(written.contains("return pingMeta != null;"), "the old window is gone: " + written);
    }

    @Test
    @DisplayName("the apply pass refuses with a reason: no prepared text, no file, no member, and a whole file splices")
    void applyEntryRefusesWithReasons() throws IOException {
        Path repo = repoDir.resolve("refusals");
        Files.createDirectories(repo);
        Files.writeString(repo.resolve("B.java"),
            "package example.module;\n\npublic class PingManagerImpl {\n\n"
                + "    public boolean ping(Long orgId) {\n        return true;\n    }\n}\n",
            StandardCharsets.UTF_8);

        MovePreparation noText = new MovePreparation("member", "ping", SERVICE, "B.java",
            MovePreparation.Status.PREPARED, null, 0, false, null, null);
        assertEquals("the preparation placed nothing different at the destination",
            MovePreparer.applyEntry(repo, noText));

        MovePreparation noFile = new MovePreparation("member", "ping", SERVICE, "Gone.java",
            MovePreparation.Status.PREPARED, null, 0, false, "x\n", null);
        assertEquals("the destination Gone.java is not in the working tree",
            MovePreparer.applyEntry(repo, noFile));

        MovePreparation notAMember = new MovePreparation("member", "ghost", SERVICE, "B.java",
            MovePreparation.Status.PREPARED, null, 0, false, "x\n", null);
        assertTrue(MovePreparer.applyEntry(repo, notAMember)
                .contains("no longer reads as one member declaration"),
            "the refusal names the reason");

        MovePreparation whole = new MovePreparation("file", null, "W.java", "B.java",
            MovePreparation.Status.PREPARED, null, 0, false, "new whole\n", null);
        assertNull(MovePreparer.applyEntry(repo, whole), "a file entry splices the whole file");
        assertEquals("new whole\n", Files.readString(repo.resolve("B.java"), StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("an entry whose change does not locate still carries its windows for the panes")
    void anEntryWhoseChangeDoesNotLocateStillCarriesItsWindows() throws Exception {
        // A second, smaller repository: the other side changes a member's body, our side moves
        // the member but rewrites that body, so the base window does not locate in the moved
        // copy. The entry is unresolvable - and exactly the entry whose window the review
        // page's panes need to dim everything outside the member.
        Path repo = repoDir.resolve("unlocated");
        Files.createDirectories(repo);
        String base = """
            package example;

            public class SampleService {

                public boolean ping(Long orgId) {
                    return pingMeta != null;
                }
            }""";
        String theirs = base.replace("return pingMeta != null;",
            "return pingMeta != null && orgId > 0;");
        String moved = """
            package example.module;

            public class PingManagerImpl {

                public boolean ping(Long orgId) {
                    return pingMeta != null && orgId > 100;
                }
            }""";
        try (Git git = Git.init().setDirectory(repo.toFile()).call()) {
            git.getRepository().getConfig().setString("user", null, "name", "Test");
            git.getRepository().getConfig().setString("user", null, "email", "test@example.com");
            git.getRepository().getConfig().save();

            write(git, "unlocated/S.java", base);
            git.add().addFilepattern(".").call();
            RevCommit baseCommit = git.commit().setMessage("base").setSign(false).call();

            git.checkout().setCreateBranch(true).setName("theirs").setStartPoint(baseCommit).call();
            write(git, "unlocated/S.java", theirs);
            git.add().addFilepattern(".").call();
            git.commit().setMessage("theirs changes the body").setSign(false).call();

            git.checkout().setCreateBranch(true).setName("ours").setStartPoint(baseCommit).call();
            git.rm().setCached(true).addFilepattern("S.java").call();
            write(git, "unlocated/M.java", moved);
            git.add().addFilepattern(".").call();
            git.commit().setMessage("ours moves the member and rewrites its body")
                .setSign(false).call();
        }

        MovePreparer.Result result = MovePreparer.run(repo, "ours", "theirs",
            mapOf(new MoveMap.Move("member", "ping", "S.java", "M.java")));

        MovePreparation preparation = result.preparations().get(0);
        assertEquals(MovePreparation.Status.UNRESOLVABLE, preparation.status());
        assertTrue(preparation.reason().contains("does not locate"), preparation.reason());
        // The windows ride the failure: ping sits at line 5 of both files here (0-based 4),
        // three lines long in each.
        assertEquals(4, preparation.destLine());
        assertEquals(3, preparation.destLines());
        assertEquals(4, preparation.srcLine());
        assertEquals(3, preparation.srcLines());
        assertEquals("    public boolean ping(Long orgId) {\n"
            + "        return pingMeta != null;\n"
            + "    }", preparation.baseMember(),
            "the base copy rides the failure: the change is read against it inside the member");
    }

    @Test
    @DisplayName("the prepared text is re-expressed in the destination's line endings")
    void thePreparedTextCarriesTheDestinationLineEndings() throws Exception {
        // The other side's file is LF, our moved copy is CRLF: the change placed into our moved
        // code must carry OUR endings, not the other side's, and the write back to the tree must
        // keep them throughout.
        Path repo = repoDir.resolve("eol");
        Files.createDirectories(repo);
        String base = "package example;\n\npublic class S {\n\n"
            + "    public boolean ping() {\n        return ok;\n    }\n}\n";
        String theirs = base.replace("return ok;", "return ok && alive;");
        String moved = "package example.module;\r\n\r\npublic class M {\r\n\r\n"
            + "    public boolean ping() {\r\n        return ok;\r\n    }\r\n}\r\n";
        try (Git git = Git.init().setDirectory(repo.toFile()).call()) {
            git.getRepository().getConfig().setString("user", null, "name", "Test");
            git.getRepository().getConfig().setString("user", null, "email", "test@example.com");
            // The machine's global autocrlf would normalize the CRLF commit to LF and the test
            // would assert against a blob it never committed: this repository's endings are the
            // ones this test writes.
            git.getRepository().getConfig().setString("core", null, "autocrlf", "false");
            git.getRepository().getConfig().save();

            write(git, "eol/S.java", base);
            git.add().addFilepattern(".").call();
            RevCommit baseCommit = git.commit().setMessage("base").setSign(false).call();

            git.checkout().setCreateBranch(true).setName("theirs").setStartPoint(baseCommit).call();
            write(git, "eol/S.java", theirs);
            git.add().addFilepattern(".").call();
            git.commit().setMessage("theirs changes the body").setSign(false).call();

            git.checkout().setCreateBranch(true).setName("ours").setStartPoint(baseCommit).call();
            git.rm().setCached(true).addFilepattern("S.java").call();
            Files.writeString(repo.resolve("M.java"), moved, StandardCharsets.UTF_8);
            git.add().addFilepattern(".").call();
            git.commit().setMessage("ours moves the member into a CRLF file")
                .setSign(false).call();
        }

        MovePreparer.Result result = MovePreparer.run(repo, "ours", "theirs",
            mapOf(new MoveMap.Move("member", "ping", "S.java", "M.java")));

        MovePreparation preparation = result.preparations().get(0);
        assertEquals(MovePreparation.Status.PREPARED, preparation.status(), preparation.reason());
        assertEquals("    public boolean ping() {\r\n"
            + "        return ok && alive;\r\n"
            + "    }", preparation.preparedDest(),
            "the other side's lines arrive in our endings, not theirs");
        assertTrue(preparation.patch().replace("\r\n", "").indexOf('\n') < 0,
            "the patch carries the destination's endings too: " + preparation.patch());

        Path working = repo.resolve("M.java");
        assertEquals(moved, Files.readString(working, StandardCharsets.UTF_8));
        assertNull(MovePreparer.applyEntry(repo, preparation));
        assertEquals("package example.module;\r\n\r\npublic class M {\r\n\r\n"
            + "    public boolean ping() {\r\n        return ok && alive;\r\n    }\r\n}\r\n",
            Files.readString(working, StandardCharsets.UTF_8),
            "the write keeps the working tree's own endings throughout");
    }
}
