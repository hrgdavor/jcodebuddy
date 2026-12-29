package hr.hrg.jetbrains.jcodebuddy.incremental;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;

/**
 * The debounced persistence of the in-memory stores (latency plan, T4): a request flags and wakes, a
 * burst coalesces into one write, {@code flushPending} writes on the calling thread now, and shutdown
 * flushes best-effort. The writer here only records flags; the real writer is the service's.
 */
public class DebouncedPersistTest {

    private static final long DEBOUNCE = 20;

    private static final class Recorder {
        final List<Integer> writes = new ArrayList<>();

        synchronized void record(int flags) {
            writes.add(flags);
        }

        synchronized int count() {
            return writes.size();
        }

        synchronized int last() {
            return writes.get(writes.size() - 1);
        }
    }

    @Test
    public void flushWritesPendingFlagsOnTheCallingThread() {
        Recorder recorder = new Recorder();
        DebouncedPersist persist = new DebouncedPersist(recorder::record, DEBOUNCE);
        persist.request(1);
        persist.request(4);
        // No sleep at all: the flush must have written before it returns.
        persist.flushPending();
        assertEquals(1, recorder.count());
        assertEquals("both stores flagged before the flush are in one write", 5, recorder.last());
        persist.shutdown();
    }

    @Test
    public void aBurstCoalescesIntoOneWritePerQuietWindow() throws Exception {
        Recorder recorder = new Recorder();
        DebouncedPersist persist = new DebouncedPersist(recorder::record, DEBOUNCE);
        persist.request(1);
        persist.request(2);
        persist.request(4);
        // The window passes without any flush: the loop's own drain writes the coalesced flags once.
        TimeUnit.MILLISECONDS.sleep(DEBOUNCE * 5);
        assertEquals("one write for the burst", 1, recorder.count());
        assertEquals(7, recorder.last());
        persist.shutdown();
    }

    @Test
    public void aFlushBeforeTheWindowElapsesIsNotWrittenTwice() throws Exception {
        Recorder recorder = new Recorder();
        DebouncedPersist persist = new DebouncedPersist(recorder::record, DEBOUNCE);
        persist.request(2);
        persist.flushPending();
        // The queued wake still fires after the window; its drain finds nothing left to write.
        TimeUnit.MILLISECONDS.sleep(DEBOUNCE * 5);
        assertEquals("the flush wrote it, the loop found nothing", 1, recorder.count());
        assertEquals(2, recorder.last());
        persist.shutdown();
    }

    @Test
    public void shutdownFlushesWhatIsPending() {
        Recorder recorder = new Recorder();
        DebouncedPersist persist = new DebouncedPersist(recorder::record, DEBOUNCE);
        persist.request(1);
        persist.request(2);
        persist.shutdown();
        assertEquals("shutdown is a best-effort flush, not a drop", 1, recorder.count());
        assertEquals(3, recorder.last());
    }
}