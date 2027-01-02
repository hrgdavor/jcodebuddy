// {@link com.codebuddy.merge.RefactoredConditionPreparationTest} The preparation pass on a real three-tree repository where our side refactored the moved condition and the other side added a term to it.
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The preparation pass end to end on the case a moved member makes nastier: our side moved the
 * member and refactored its wrapped retry condition into named variables, and the other side's
 * commit added a negated clause to the same condition as the base carried it. Line-wise the change
 * no longer locates in the moved copy; read as structure it is one added conjunct, and the
 * preparation folds it into the declaration the refactor named the atoms after - a prepared
 * destination and a patch the reviewer reads as one amended line, not as a conflict.
 */
class RefactoredConditionPreparationTest {

    @TempDir
    Path repoDir;

    private static final String SRC = "src/main/java/example/RetryGate.java";
    private static final String MOVED_TO = "modules/example/src/main/java/example/RetryGateImpl.java";

    /** The member as the merge base carries it: the retry condition wrapped over two lines. */
    private static final String BASE = """
        package example;

        public class RetryGate {

            public boolean retryDue(CallRecord record) {
                DateTime previousAttempt = record.getPreviousAttempt();
                DateTime callbackDue = record.getCallbackDue();
                State state = stateOf(record);
                if (state != State.OPEN) {
                    return false;
                } else if (isBlocked(record)) {
                    return false;
                } else if ((previousAttempt != null && previousAttempt.plusMinutes(retryDelay).isAfter(now))
                        || (callbackDue != null && callbackDue.isAfter(now))) {
                    return false;
                }
                return true;
            }
        }""";

    /** The other side: one negated clause added to the first disjunct, the wrap kept. */
    private static final String THEIRS = """
        package example;

        public class RetryGate {

            public boolean retryDue(CallRecord record) {
                DateTime previousAttempt = record.getPreviousAttempt();
                DateTime callbackDue = record.getCallbackDue();
                State state = stateOf(record);
                if (state != State.OPEN) {
                    return false;
                } else if (isBlocked(record)) {
                    return false;
                } else if ((!(state == State.BLOCKED && callbackDue != null)
                        && previousAttempt != null && previousAttempt.plusMinutes(retryDelay).isAfter(now))
                        || (callbackDue != null && callbackDue.isAfter(now))) {
                    return false;
                }
                return true;
            }
        }""";

    /** Our side at the destination: the member moved, its condition's atoms named. */
    private static final String OURS = """
        package example.module;

        public class RetryGateImpl {

            public boolean retryDue(CallRecord record) {
                DateTime previousAttempt = record.getPreviousAttempt();
                DateTime callbackDue = record.getCallbackDue();
                State state = stateOf(record);
                boolean blockedAndCallback = state == State.BLOCKED && callbackDue != null;
                boolean retryWindowPassed = previousAttempt != null
                        && previousAttempt.plusMinutes(retryDelay).isAfter(now);
                boolean callbackWindowPassed = callbackDue != null && callbackDue.isAfter(now);
                if (state != State.OPEN) {
                    return false;
                } else if (isBlocked(record)) {
                    return false;
                } else if (retryWindowPassed || callbackWindowPassed) {
                    return false;
                }
                return true;
            }
        }""";

    private static final MoveMap.Move MOVED =
        new MoveMap.Move("member", "retryDue", SRC, MOVED_TO);

    @BeforeEach
    void buildRepository() throws Exception {
        try (Git git = Git.init().setDirectory(repoDir.toFile()).call()) {
            git.getRepository().getConfig().setString("user", null, "name", "Test");
            git.getRepository().getConfig().setString("user", null, "email", "test@example.com");
            git.getRepository().getConfig().save();

            write(git, SRC, BASE);
            git.add().addFilepattern(".").call();
            RevCommit base = git.commit().setMessage("base").setSign(false).call();

            git.checkout().setCreateBranch(true).setName("theirs").setStartPoint(base).call();
            write(git, SRC, THEIRS);
            git.add().addFilepattern(".").call();
            git.commit().setMessage("theirs adds a clause to the retry condition")
                .setSign(false).call();

            git.checkout().setCreateBranch(true).setName("ours").setStartPoint(base).call();
            write(git, MOVED_TO, OURS);
            git.rm().setCached(true).addFilepattern(SRC).call();
            git.add().addFilepattern(".").call();
            git.commit().setMessage("ours moves the member and refactors its condition")
                .setSign(false).call();
        }
    }

    private void write(Git git, String path, String content) throws IOException {
        Path file = repoDir.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("the other side's added term is prepared into the refactored condition")
    void theAddedTermIsPreparedIntoTheRefactoredCondition() throws IOException {
        MovePreparer.Result result = MovePreparer.run(repoDir, "ours", "theirs",
            new MoveMap(List.of(MOVED)));
        MovePreparation preparation = result.preparations().get(0);

        assertEquals(MovePreparation.Status.PREPARED, preparation.status(),
            "the structural fold places what the line-wise window could not: " + preparation.reason());
        assertNull(preparation.reason(), "a prepared entry carries no refusal reason");
        assertEquals(1, preparation.theirChangeRanges(),
            "the other side made one change to the moved content");
        assertTrue(preparation.destDiffersFromBase(),
            "the moved copy is our refactored side, not the base verbatim");
        assertTrue(preparation.preparedDest().contains(
                "                && previousAttempt.plusMinutes(retryDelay).isAfter(now)"
                + " && !blockedAndCallback;"),
            "the prepared member folds the term into the refactored declaration: "
                + preparation.preparedDest());
        assertTrue(preparation.preparedDest().contains(
                "        } else if (retryWindowPassed || callbackWindowPassed) {"),
            "our side's if stays as our side wrote it: " + preparation.preparedDest());
        assertFalse(preparation.preparedDest().contains("!(state == State.BLOCKED"),
            "the fold reads as the named clause, not as the other side's raw wrapped text");
        assertTrue(preparation.patch().contains("!blockedAndCallback"),
            "the patch the reviewer reads carries the fold: " + preparation.patch());
    }
}