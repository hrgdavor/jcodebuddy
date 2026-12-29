package com.codebuddy.merge;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The call-site scan: the argument merge (the signature's own rule, applied to arguments), the
 * declaration filter that keeps a declaration or a string from becoming a call, the method-name
 * recognition, and the repository walk — both sides' trees, blobs read, calls paired.
 */
class ParamAddCallSitesTest {

    @TempDir
    Path tempDir;

    //#region merges-arguments-the-signature-ways-merges
    @Test
    @DisplayName("both sides added arguments: the union takes both, ours first at a shared anchor")
    void bothSidesAddedArgumentsMergeInOrder() {
        ParamAddCallSites.ArgMerge merge = ParamAddCallSites.mergeArgs(
            List.of("\"a\"", "\"x\"", "\"b\""),   // ours: base a, b with x added before b
            List.of("\"a\"", "\"b\"", "\"y\""),   // theirs: base a, b with y added after b
            List.of("x", "y"));

        assertEquals("\"a\", \"x\", \"b\", \"y\"", merge.union(),
            "the common arguments with each side's addition at its own position");
        assertNull(merge.note(), "both sides adding is the plain case, and carries no note");
    }
    //#endregion

    @Test
    @DisplayName("generated code names arguments after the parameter: containment, not word boundary")
    void generatedCodeArgumentsMerge() {
        // The real shape from a mid-merge repository: a Dagger factory's call passes
        // `policyAProvider.get()` for a parameter named `policyA` — the name inside a
        // longer identifier. A word-boundary reading flagged exactly these additions as rewrites.
        ParamAddCallSites.ArgMerge merge = ParamAddCallSites.mergeArgs(
            List.of("\"a\"", "policyAProvider.get()", "policyBProvider.get()"),
            List.of("\"a\"", "policyBProvider.get()", "policyCProvider.get()"),
            List.of("policyA", "policyC"));

        assertEquals("\"a\", policyAProvider.get(), policyBProvider.get(), "
                + "policyCProvider.get()", merge.union(),
            "the additions ride at their own anchors, ours first where they anchor alike");
        assertNull(merge.note(), "both sides adding is the plain case");
    }

    @Test
    @DisplayName("one side unchanged: its arguments stand, the other side's addition rides along")
    void oneSideUnchangedCarriesTheAddition() {
        ParamAddCallSites.ArgMerge merge = ParamAddCallSites.mergeArgs(
            List.of("\"a\"", "\"x\"", "\"b\""),
            List.of("\"a\"", "\"b\""),
            List.of("x"));

        assertEquals("\"a\", \"x\", \"b\"", merge.union());
        assertTrue(merge.note().contains("branch 1 added"), merge.note());
    }

    @Test
    @DisplayName("neither side changed the call: the union says what is missing, never invents values")
    void unchangedCallSaysWhatIsMissing() {
        ParamAddCallSites.ArgMerge merge = ParamAddCallSites.mergeArgs(
            List.of("\"a\"", "\"b\""), List.of("\"a\"", "\"b\""), List.of("x", "y"));

        assertEquals("\"a\", \"b\"", merge.union());
        assertTrue(merge.note().contains("neither side changed"), merge.note());
        assertTrue(merge.note().contains("[x, y]"), merge.note());
    }

    @Test
    @DisplayName("a difference that is not two additions is never merged")
    void nonAdditiveDifferenceIsHandedOver() {
        ParamAddCallSites.ArgMerge merge = ParamAddCallSites.mergeArgs(
            List.of("\"a\"", "compute()"), List.of("\"a\"", "compute(2)"), List.of("x"));

        assertNull(merge.union(), "a rewrite is reviewed by hand, not guessed");
        assertTrue(merge.note().contains("review by hand"), merge.note());
    }

    //#region the-declaration-filter-keeps-declarations-out
    @Test
    @DisplayName("the declaration filter: calls are calls, declaration heads are not")
    void declarationFilter() {
        // Qualified call.
        assertTrue(isCall("svc.handle(\"a\");"), "qualified call");
        // Statement call.
        assertTrue(isCall("return handle(\"a\");"), "return call");
        assertTrue(isCall("handle(\"a\");"), "statement call");
        // Declaration heads.
        org.junit.jupiter.api.Assertions.assertFalse(isCall("public void handle(String a) {"),
            "void declaration");
        org.junit.jupiter.api.Assertions.assertFalse(isCall("Set<Pair<String, Foo>> handle(String a) {"),
            "generic declaration");
        org.junit.jupiter.api.Assertions.assertFalse(isCall("Foo handle(String a) {"),
            "type declaration");
    }
    //#endregion

    private static boolean isCall(String line) {
        return !ParamAddCallSites.occurrences(line, "handle").isEmpty();
    }

    @Test
    @DisplayName("the method is named by the declaration whose parameters carry the fragment's names")
    void methodNameComesFromTheDeclaration() {
        String source = """
                package com.example;
                public class Service {
                    public void other(String z) { }
                    public void handle(String a, int x, String b) { }
                }
                """;
        assertEquals("handle",
            ParamAddCallSites.methodName(source, List.of("x", "a", "b")),
            "the declaration holding the fragment's names");
        assertNull(ParamAddCallSites.methodName(source, List.of("nope")),
            "no declaration holds a name the fragment never carried");
        assertNull(ParamAddCallSites.methodName(null, List.of("a")), "no source, no name");
    }

    @Test
    @DisplayName("the repository walk finds the calls of both sides and merges them")
    void repositoryWalkFindsAndMerges() throws Exception {
        Path repoDir = tempDir.resolve("repo");
        ObjectId ours;
        ObjectId theirs;
        try (Git git = Git.init().setDirectory(repoDir.toFile()).call()) {
            Repository repository = git.getRepository();
            Files.createDirectories(repoDir.resolve("src"));
            Files.writeString(repoDir.resolve("src/Service.java"), """
                    package com.example;
                    public class Service {
                        public void handle(String a, String b) { }
                    }
                    """, StandardCharsets.UTF_8);
            Files.writeString(repoDir.resolve("src/Caller.java"), """
                    package com.example;
                    public class Caller {
                        void go(Service svc) {
                            svc.handle("a", "b");
                        }
                    }
                    """, StandardCharsets.UTF_8);
            git.add().addFilepattern(".").call();
            git.commit().setMessage("base").call();

            // Ours: the call carries x. Committed, then the branch stays here.
            Files.writeString(repoDir.resolve("src/Caller.java"), """
                    package com.example;
                    public class Caller {
                        void go(Service svc) {
                            svc.handle("a", "x", "b");
                        }
                    }
                    """, StandardCharsets.UTF_8);
            git.add().addFilepattern(".").call();
            ours = git.commit().setMessage("ours").call();

            // Theirs: a commit off the base whose call carries y, recorded as MERGE_HEAD without
            // moving HEAD — the merge's own shape.
            Files.writeString(repoDir.resolve("src/Caller.java"), """
                    package com.example;
                    public class Caller {
                        void go(Service svc) {
                            svc.handle("a", "b", "y");
                        }
                    }
                    """, StandardCharsets.UTF_8);
            git.add().addFilepattern(".").call();
            theirs = git.commit().setMessage("theirs").call();
            // The merge's own shape: HEAD back at ours, MERGE_HEAD at theirs.
            git.reset().setMode(org.eclipse.jgit.api.ResetCommand.ResetType.HARD)
                .setRef(ours.getName()).call();
            org.eclipse.jgit.lib.RefUpdate mergeHead =
                repository.getRefDatabase().newUpdate(Constants.MERGE_HEAD, true);
            mergeHead.setNewObjectId(theirs);
            mergeHead.setForceUpdate(true);
            mergeHead.forceUpdate();
        }

        try (Repository repository = new org.eclipse.jgit.storage.file.FileRepositoryBuilder()
                .setGitDir(repoDir.resolve(".git").toFile()).setMustExist(true).build()) {
            List<CallSite> sites = ParamAddCallSites.find(repository, "handle", List.of("x", "y"));

            assertEquals(1, sites.size(), "one call site, in Caller.java: " + sites);
            CallSite site = sites.get(0);
            assertEquals("src/Caller.java", site.filePath());
            assertEquals("\"a\", \"x\", \"b\"", site.oursArgs());
            assertEquals("\"a\", \"b\", \"y\"", site.theirsArgs());
            assertEquals("\"a\", \"x\", \"b\", \"y\"", site.unionArgs());
            assertNull(site.note(), "a plain two-sided merge carries no note: " + site.note());
            assertNotNull(site.line());
        }
    }

    @Test
    @DisplayName("a repository without a merge head lists the ours side and names what is missing")
    void repositoryWithoutMergeHeadIsHonest() throws Exception {
        Path repoDir = tempDir.resolve("repo2");
        try (Git git = Git.init().setDirectory(repoDir.toFile()).call()) {
            Files.createDirectories(repoDir.resolve("src"));
            Files.writeString(repoDir.resolve("src/Caller.java"), """
                    package com.example;
                    public class Caller {
                        void go() {
                            handle("a", "x", "b");
                        }
                    }
                    """, StandardCharsets.UTF_8);
            git.add().addFilepattern(".").call();
            git.commit().setMessage("only side").call();
        }
        try (Repository repository = new org.eclipse.jgit.storage.file.FileRepositoryBuilder()
                .setGitDir(repoDir.resolve(".git").toFile()).setMustExist(true).build()) {
            List<CallSite> sites = ParamAddCallSites.find(repository, "handle", List.of("x", "y"));

            assertEquals(1, sites.size(), "the ours-side call is listed: " + sites);
            CallSite site = sites.get(0);
            assertNull(site.theirsArgs(), "no merge head, no theirs side");
            assertTrue(site.note().contains("no such call on the other side"), site.note());
            assertTrue(site.note().contains("[x, y]"), site.note());
        }
    }
}