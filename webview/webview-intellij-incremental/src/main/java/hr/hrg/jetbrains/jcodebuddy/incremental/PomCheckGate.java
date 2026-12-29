package hr.hrg.jetbrains.jcodebuddy.incremental;

import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Whether a pass owes the full POM-chain check (latency plan, Phase 1 item 4).
 *
 * <p>The check used to read and WyHash every module's POM chain on every pass. The fs-meta stream is
 * content-hashed and project-wide — it delivers every {@code pom.xml} change under the root — so the
 * check now runs when an event says the chain may have changed, not on a timer:</p>
 *
 * <ul>
 *   <li>a delivered {@code pom.xml} change or deletion {@link #note} an event, and the next check runs
 *   in full;</li>
 *   <li>the first check of a session is {@link #noteGap gap-due} — no event has arrived yet, and a POM
 *   edited while the IDE was closed is covered by the replay only after the subscription resumes;</li>
 *   <li>an overflow batch — whose delivered set "may be incomplete" — also sets the due flag.</li>
 * </ul>
 *
 * <p>Without an event and without the due flag the chain cannot have changed without the watcher
 * saying so, and the per-pass cost is one lookup instead of a read and a hash per POM. The gate is
 * content-event driven on purpose: an mtime shortcut would miss a same-size edit that preserved the
 * timestamp (DEC-041's false hit), and the watcher's events are content hashes, which have neither
 * failure.</p>
 */
final class PomCheckGate {

    /** The pom.xml paths delivered since the last full check. */
    private final Set<Path> events = ConcurrentHashMap.newKeySet();
    /** True until a check consumes it: the session starts due, and a watch gap makes a pass due. */
    private final AtomicBoolean due = new AtomicBoolean(true);

    /**
     * Whether the next check runs in full, consuming the due flag. The event set is the caller's to
     * {@link #clear()} after the check runs — the gate only decides.
     */
    boolean owesCheck() {
        return due.getAndSet(false) || !events.isEmpty();
    }

    /** Empties the event set after a full check consumed it. */
    void clear() {
        events.clear();
    }

    /** Records one delivered pom.xml change or deletion. */
    void note(Path pom) {
        events.add(pom);
    }

    /** The delivered set may be incomplete (an overflow batch), or no replay has run yet: owe a full check. */
    void noteGap() {
        due.set(true);
    }

    /** The events held since the last full check; for diagnostics and tests. */
    int pendingEvents() {
        return events.size();
    }
}
