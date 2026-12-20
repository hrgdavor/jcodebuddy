package hr.hrg.jetbrains.jcodebuddy.incremental;

import org.junit.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The maintained set of Project-view marks (latency plan, Phase 1 item 3 — the part T5 deferred): a
 * repaired file is stale the very next pass — the bug the per-pass solver scan existed to paper over —
 * and a full clear empties the set.
 */
public class WolfMarkTrackerTest {

    private static final Path A = Path.of("A.java");
    private static final Path B = Path.of("B.java");
    private static final Path C = Path.of("C.java");

    @Test
    public void theSeedRunsOnceAndPicksUpForeignMarks() {
        WolfMarkTracker tracker = new WolfMarkTracker();
        assertFalse(tracker.seeded());
        tracker.seed(List.of(A, B));
        assertTrue(tracker.seeded());
        assertEquals(List.of(A, B), tracker.snapshot());
    }

    @Test
    public void aRepairedFileIsStaleTheVeryNextPass() {
        WolfMarkTracker tracker = new WolfMarkTracker();
        tracker.seed(List.of());
        tracker.reported(List.of(A, B));
        // Pass two: A is still broken, B was repaired — B carries no diagnostic, yet the maintained set
        // remembers it was marked, so B is exactly what the stale clear must take off the solver.
        assertEquals(List.of(B), tracker.staleFor(List.of(A)));
        assertEquals("the still-broken file is not stale", List.of(), tracker.staleFor(List.of(A, B)));
    }

    @Test
    public void reportedMovesTheSetToWhatThePassReports() {
        WolfMarkTracker tracker = new WolfMarkTracker();
        tracker.reported(List.of(A, B));
        tracker.reported(List.of(B, C));
        assertEquals(List.of(B, C), tracker.snapshot());
        assertEquals("A left the set with the pass that stopped reporting it", List.of(), tracker.staleFor(List.of(B, C)));
    }

    @Test
    public void clearedTakesOffWhatAClearRemoved() {
        WolfMarkTracker tracker = new WolfMarkTracker();
        tracker.reported(List.of(A, B));
        tracker.cleared(List.of(A));
        assertEquals(List.of(B), tracker.snapshot());
        tracker.clearedAll();
        assertTrue("a full clear empties the set, whoever wrote the marks", tracker.snapshot().isEmpty());
        assertEquals(List.of(), tracker.staleFor(List.of()));
    }
}
