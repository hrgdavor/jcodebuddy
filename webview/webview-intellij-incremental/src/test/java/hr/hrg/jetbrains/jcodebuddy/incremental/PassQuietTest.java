package hr.hrg.jetbrains.jcodebuddy.incremental;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The small-pass logging gate (latency plan, Phase 1 item 5): boilerplate lines are held while the gate
 * is active; a successful pass drops them, a failed pass releases them in logging order, and a released
 * gate keeps nothing.
 */
public class PassQuietTest {

    @Test
    public void holdAccumulatesInLoggingOrderWhileActive() {
        PassQuiet quiet = new PassQuiet();
        assertTrue(quiet.active());
        quiet.hold("Batch: changed=1 deleted=0");
        quiet.hold("Compile OK [module] root");
        assertEquals(List.of("Batch: changed=1 deleted=0", "Compile OK [module] root"), quiet.held());
    }

    @Test
    public void releaseReturnsTheHeldLinesAndEndsTheGate() {
        PassQuiet quiet = new PassQuiet();
        quiet.hold("first");
        quiet.hold("second");
        List<String> released = quiet.release();
        assertEquals(List.of("first", "second"), released);
        assertFalse("a released gate holds nothing", quiet.active());
        quiet.hold("third");
        assertTrue("a released gate keeps nothing further", quiet.held().isEmpty());
        assertEquals("releasing twice does not double-report", List.of(), quiet.release());
    }

    @Test
    public void discardDropsTheHeldBoilerplate() {
        PassQuiet quiet = new PassQuiet();
        quiet.hold("first");
        quiet.hold("second");
        quiet.discard();
        assertFalse(quiet.active());
        assertTrue("the successful pass's boilerplate is dropped, not printed", quiet.held().isEmpty());
        quiet.hold("third");
        assertTrue(quiet.held().isEmpty());
    }
}
