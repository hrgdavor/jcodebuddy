package hr.hrg.jetbrains.jcodebuddy.incremental;

import java.util.ArrayList;
import java.util.List;

/**
 * The boilerplate-log gate of one small pass (latency plan, Phase 1 item 5): a successful single-file
 * edit logs one summary line — its breakdown — and not the six lines a warm pass used to print.
 *
 * <p>The pass arms the gate while it runs and holds its boilerplate lines (the batch header, the
 * per-root "Compiling" and "Outputs" lines, the publish summary, the tally). The pass end decides what
 * the held lines were for: a successful pass {@link #discard()} drops them and the summary stands
 * alone; a failed pass {@link #release()} prints them first, so the failure detail — the compile
 * FAILED line and the per-diagnostic lines, which are never held — prints with its context.</p>
 *
 * <p>One gate lives per pass, on the worker thread that runs the pass; {@code IncrementalBuildService}
 * keeps it in a ThreadLocal and removes it when the pass ends, whatever the pass did.</p>
 */
final class PassQuiet {

    private boolean active = true;
    private final List<String> held = new ArrayList<>();

    /** Whether the gate still holds lines; a released or discarded gate prints everything it sees. */
    boolean active() {
        return active;
    }

    /** Holds one boilerplate line while the gate is active; a released gate keeps nothing. */
    void hold(String line) {
        if (active) {
            held.add(line);
        }
    }

    /** The lines held so far, in logging order. */
    List<String> held() {
        return List.copyOf(held);
    }

    /**
     * Ends the gate as a failure: the held lines come back in logging order so the caller prints them,
     * and everything logged afterwards goes straight through.
     */
    List<String> release() {
        active = false;
        List<String> out = List.copyOf(held);
        held.clear();
        return out;
    }

    /** Ends the gate as a success: the held boilerplate is dropped; the pass's summary line stands alone. */
    void discard() {
        active = false;
        held.clear();
    }
}
