package hr.hrg.jetbrains.jcodebuddy.incremental;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The batched build-log file write (latency plan, Phase 1 item 5): the pane, the listeners and the
 * in-memory list see every line at once, while {@code build.log} gets one write per batch — full, aged,
 * flushed, disposed or cleared — instead of one synchronized append per line.
 */
public class IncrementalLogServiceTest {

    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    private IncrementalLogService logService(int appendBatch, long appendStaleNanos) throws Exception {
        Path file = temporary.getRoot().toPath().resolve("build.log");
        return new IncrementalLogService(file, appendBatch, appendStaleNanos);
    }

    @Test
    public void thePaneSeesEveryLineAtOnceWhileTheFileWaitsForTheBatch() throws Exception {
        IncrementalLogService logs = logService(4, TimeUnit.HOURS.toNanos(1));
        List<String> received = new ArrayList<>();
        logs.addListener(received::add);
        for (int index = 0; index < 3; index++) {
            logs.add("line " + index);
        }
        assertEquals("the in-memory list carries every line", 3, logs.size());
        assertEquals("the listener saw every line the moment it was logged", 3, received.size());
        assertFalse("the file write waits for the batch to fill", Files.exists(logs.file()));
        logs.add("line 3");
        assertTrue("the batch-filling line writes the file", Files.isRegularFile(logs.file()));
        List<String> written = Files.readAllLines(logs.file());
        assertEquals(4, written.size());
        assertEquals("line 0", written.get(0).substring(written.get(0).indexOf("  ") + 2));
        assertEquals("line 3", written.get(3).substring(written.get(3).indexOf("  ") + 2));
    }

    @Test
    public void anAgedBufferFlushesOnTheNextLine() throws Exception {
        IncrementalLogService logs = logService(1000, TimeUnit.MILLISECONDS.toNanos(30));
        logs.add("first");
        logs.add("second");
        TimeUnit.MILLISECONDS.sleep(80);
        logs.add("third");
        List<String> written = Files.readAllLines(logs.file());
        assertEquals("the aged buffer landed before the new line was buffered", 2, written.size());
        assertTrue(written.get(0).endsWith("first"));
        assertTrue(written.get(1).endsWith("second"));
        assertEquals("the new line is held, not lost", 3, logs.size());
        logs.flushAppends();
        assertEquals("the held line lands on the explicit flush", 3, Files.readAllLines(logs.file()).size());
    }

    @Test
    public void clearDropsThePendingTailAndTheSequenceCarriesOn() throws Exception {
        IncrementalLogService logs = logService(1000, TimeUnit.HOURS.toNanos(1));
        logs.add("before");
        logs.add("cleared");
        long before = logs.lastSequence();
        logs.clear();
        assertEquals(0, logs.size());
        assertEquals("the cleared file holds nothing", "", Files.readString(logs.file()));
        logs.add("after");
        logs.flushAppends();
        List<String> written = Files.readAllLines(logs.file());
        assertEquals("the cleared lines do not come back through the flush", 1, written.size());
        assertTrue(written.get(0).endsWith("after"));
        assertEquals("the sequence only increases, across clear", before + 1, logs.lastSequence());
    }

    @Test
    public void disposeWritesTheBufferedTail() throws Exception {
        IncrementalLogService logs = logService(1000, TimeUnit.HOURS.toNanos(1));
        logs.add("tail one");
        logs.add("tail two");
        logs.dispose();
        List<String> written = Files.readAllLines(logs.file());
        assertEquals(2, written.size());
        assertTrue(written.get(0).endsWith("tail one"));
        assertTrue(written.get(1).endsWith("tail two"));
    }

    @Test
    public void batchesKeepTheSequenceOrder() throws Exception {
        IncrementalLogService logs = logService(2, TimeUnit.HOURS.toNanos(1));
        logs.add("a");
        logs.add("b");
        logs.add("c");
        logs.flushAppends();
        List<String> written = Files.readAllLines(logs.file());
        assertEquals(3, written.size());
        assertTrue(written.get(0).endsWith("a"));
        assertTrue(written.get(1).endsWith("b"));
        assertTrue(written.get(2).endsWith("c"));
    }
}
