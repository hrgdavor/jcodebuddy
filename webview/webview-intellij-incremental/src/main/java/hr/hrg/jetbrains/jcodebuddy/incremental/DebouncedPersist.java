package hr.hrg.jetbrains.jcodebuddy.incremental;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntConsumer;

/**
 * Debounced off-thread persistence of the authoritative in-memory stores (latency plan, T4).
 *
 * <p>The compile thread keeps the stores — compiled source hashes, diagnostics, output stamps and the
 * class-hash identities — authoritative in memory, and a request only flags which store changed and wakes
 * this thread. A burst of passes coalesces into one write per quiet window instead of one full-store
 * rewrite per pass; {@link #flushPending()} writes everything pending on the calling thread now, which is
 * what the pass-entry guard needs (it compares disk signatures to the stamps the previous pass saved, and
 * must not read a stamp that write has not landed yet). {@link #shutdown()} flushes best-effort and stops
 * the thread.</p>
 *
 * <p>The thread is a daemon and every write runs under {@code writeLock}, so a flush on the worker thread
 * and the loop's own drain can never write the same file at the same time. A crash inside the debounce
 * window loses the last passes' writes; each store's caller documents what that heals into (for the hash
 * store: the next session's fresh hashes disagree with the stale file, so those files recompile — a full
 * pass, never a wrong hit).</p>
 */
final class DebouncedPersist {

    private final IntConsumer writer;
    private final long debounceMillis;
    private final AtomicInteger flags = new AtomicInteger();
    /** Capacity one: a burst of requests queues one wake, which is all the coalescing drain needs. */
    private final LinkedBlockingQueue<Boolean> wakes = new LinkedBlockingQueue<>(1);
    private final Object writeLock = new Object();
    private volatile ExecutorService executor;
    private volatile boolean shutdown;

    DebouncedPersist(IntConsumer writer, long debounceMillis) {
        this.writer = writer;
        this.debounceMillis = debounceMillis;
    }

    /** Flags one store as changed and wakes the persist thread; safe from any thread, cheap from any thread. */
    void request(int flag) {
        flags.accumulateAndGet(flag, (current, added) -> current | added);
        ensureExecutor();
        wakes.offer(Boolean.TRUE);
    }

    private void ensureExecutor() {
        if (executor == null) {
            synchronized (this) {
                if (executor == null && !shutdown) {
                    executor = Executors.newSingleThreadExecutor(runnable -> {
                        Thread thread = new Thread(runnable, "jcodebuddy-persist");
                        thread.setDaemon(true);
                        return thread;
                    });
                    executor.submit(this::loop);
                }
            }
        }
    }

    private void loop() {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                wakes.take();
                TimeUnit.MILLISECONDS.sleep(debounceMillis);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return;
            }
            drain();
        }
    }

    /** Writes every flagged store now, on the calling thread; the loop's own drain finds nothing after. */
    void flushPending() {
        drain();
    }

    private void drain() {
        int pending;
        while ((pending = flags.getAndSet(0)) != 0) {
            synchronized (writeLock) {
                writer.accept(pending);
            }
        }
    }

    /** Flushes what is pending, then stops the thread; best-effort, called from dispose. */
    void shutdown() {
        shutdown = true;
        drain();
        ExecutorService current = executor;
        if (current != null) {
            current.shutdownNow();
        }
    }
}