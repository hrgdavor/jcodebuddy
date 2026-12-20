package hr.hrg.jetbrains.jcodebuddy.incremental;

import org.junit.Test;

import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The POM drift check's trigger (latency plan, Phase 1 item 4): the full read-and-hash of the chain runs
 * when a pom.xml event says it may have changed, the session's first check, or a watch gap — not on every
 * pass. The watcher is content-hashed and project-wide, so an uneventful pass cannot miss a chain change.
 */
public class PomCheckGateTest {

    private static final Path POM = Path.of("modules/foo/pom.xml");
    private static final Path PARENT_POM = Path.of("pom.xml");

    @Test
    public void theFirstCheckOfTheSessionAlwaysRuns() {
        PomCheckGate gate = new PomCheckGate();
        assertTrue("no event has arrived yet, so the first pass owes the full check", gate.owesCheck());
        assertFalse("the due flag is consumed: a second uneventful pass pays one lookup", gate.owesCheck());
    }

    @Test
    public void aDeliveredPomEventMakesTheNextCheckRun() {
        PomCheckGate gate = new PomCheckGate();
        gate.owesCheck();
        gate.clear();
        assertFalse(gate.owesCheck());
        gate.note(POM);
        assertEquals(1, gate.pendingEvents());
        assertTrue("the event makes the next check run in full", gate.owesCheck());
        gate.clear();
        assertEquals("the check consumed the event", 0, gate.pendingEvents());
        assertFalse(gate.owesCheck());
    }

    @Test
    public void aDeletedPomAndAnUnrelatedEventBothOweTheCheck() {
        PomCheckGate gate = new PomCheckGate();
        gate.owesCheck();
        gate.clear();
        gate.note(PARENT_POM);
        gate.note(POM);
        assertTrue(gate.owesCheck());
        gate.clear();
        assertFalse(gate.owesCheck());
    }

    @Test
    public void aWatchGapOwesAFullCheck() {
        PomCheckGate gate = new PomCheckGate();
        gate.owesCheck();
        gate.clear();
        assertFalse(gate.owesCheck());
        gate.noteGap();
        assertTrue("an overflow batch may have missed POM changes", gate.owesCheck());
        assertFalse(gate.owesCheck());
    }

    @Test
    public void anEventArrivingBetweenUneventfulPassesIsNotLost() {
        PomCheckGate gate = new PomCheckGate();
        // Passes 2..3 are uneventful; the event lands between them and the next check must still see it.
        gate.owesCheck();
        gate.clear();
        assertFalse(gate.owesCheck());
        gate.owesCheck();
        gate.note(POM);
        assertTrue("an event that arrived between uneventful passes still owes the next check",
                gate.owesCheck());
        gate.clear();
        assertFalse(gate.owesCheck());
    }
}
