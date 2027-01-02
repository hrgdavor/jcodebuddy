// {@link com.codebuddy.merge.RefactoredConditionMergeTest} The structural fold: the other side's added condition term lands in a condition our side refactored into named variables.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The case a line-wise placement cannot place: our side refactored the wrapped retry condition into
 * named variables, and the other side - reading the base's condition - added a negated clause to
 * its first disjunct, wrapped over lines. Read as structure the conflict is one added conjunct,
 * and the fold lands next to the atoms it qualifies: the declaration the refactor named them after.
 *
 * <p>The fall-throughs are pinned as well: a conflict wider than the shape - a term added to two
 * disjuncts, a change outside the condition, a slot the refactor left inline - is null, which is
 * today's line-wise verdict, not a guess.
 */
class RefactoredConditionMergeTest {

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

    /** Our side at the destination: the condition's atoms named, the if reading as those names. */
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

    @Test
    @DisplayName("the added term folds into the declaration the refactor named the atoms after")
    void theAddedTermFoldsIntoTheRefactoredDeclaration() {
        List<String> folded = RefactoredConditionMerge.place(
            OURS.lines().toList(), BASE.lines().toList(), THEIRS.lines().toList());
        assertTrue(folded != null, "the shape is the fold's: " + folded);
        assertEquals(OURS.lines().count(), folded.size(),
            "the fold amends one line, it does not restructure the member");
        assertTrue(folded.contains(
                "                && previousAttempt.plusMinutes(retryDelay).isAfter(now)"
                + " && !blockedAndCallback;"),
            "the term reads as the negated declaration, next to the atoms it qualifies: " + folded);
        assertTrue(folded.contains("        } else if (retryWindowPassed || callbackWindowPassed) {"),
            "our side's if stays as our side wrote it: " + folded);
    }

    @Test
    @DisplayName("with no declaration for the negated clause, the term folds as its own text")
    void theTermFoldsAsItsOwnTextWhenNoDeclarationNamesIt() {
        List<String> ours = OURS.lines().filter(line -> !line.contains("blockedAndCallback ="))
            .toList();
        List<String> folded = RefactoredConditionMerge.place(
            ours, BASE.lines().toList(), THEIRS.lines().toList());
        assertTrue(folded != null, "the slot still has a fold home: " + folded);
        assertTrue(folded.contains(
                "                && previousAttempt.plusMinutes(retryDelay).isAfter(now)"
                + " && !(state == State.BLOCKED && callbackDue != null);"),
            "the raw term is what the other side wrote: " + folded);
    }

    @Test
    @DisplayName("a destination that kept the condition inline has no fold home and stays line-wise")
    void anInlineConditionIsNotThisCase() {
        assertNull(RefactoredConditionMerge.place(
            BASE.lines().toList(), BASE.lines().toList(), THEIRS.lines().toList()),
            "no declaration carries the slot: the line-wise placement is the whole story");
    }

    @Test
    @DisplayName("a term added to a second disjunct is wider than the fold")
    void aTermAddedToTwoDisjunctsIsNotTheFold() {
        List<String> theirs = THEIRS.lines()
            .map(line -> line.equals("                || (callbackDue != null && callbackDue.isAfter(now))) {")
                ? "                || (callbackDue != null && callbackDue.isAfter(now) && record != null)) {"
                : line)
            .toList();
        assertNull(RefactoredConditionMerge.place(
            OURS.lines().toList(), BASE.lines().toList(), theirs),
            "two changed disjuncts are two changes, not one added conjunct");
    }

    @Test
    @DisplayName("a change outside the condition is wider than the fold")
    void aChangeOutsideTheConditionIsNotTheFold() {
        List<String> theirs = new java.util.ArrayList<>(THEIRS.lines().toList());
        theirs.add(theirs.size() - 1, "        log(\"retryDue\");");
        assertNull(RefactoredConditionMerge.place(
            OURS.lines().toList(), BASE.lines().toList(), theirs),
            "the other side changed more than the condition: the line-wise verdict stands");
    }
}