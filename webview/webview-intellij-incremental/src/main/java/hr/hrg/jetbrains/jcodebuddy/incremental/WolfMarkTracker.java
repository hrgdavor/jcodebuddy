package hr.hrg.jetbrains.jcodebuddy.incremental;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The Project-view problem marks this plugin's publisher owns, maintained instead of scanned every pass
 * (latency plan, Phase 1 item 3 — the part T5 deferred).
 *
 * <p>Every pass used to walk every source root asking {@code WolfTheProblemSolver} which files it marks,
 * to find the marks this compiler no longer reports. The set below holds the same information from the
 * writer's side: a file enters it when a pass reports problems for it and leaves when a pass clears it.
 * The stale set — "what we marked that no longer has diagnostics" — is then a set difference, and a
 * repaired file is stale the very next pass. That last sentence is the bug the per-pass scan existed to
 * paper over: deriving the marked set from the diagnostics left every repaired file marked forever,
 * because a repaired file carries no diagnostic to be derived from.</p>
 *
 * <p>A mark another producer writes mid-session (an IDE build) is not in the set and a pass report
 * leaves it alone; the full-clear points ({@code clearProjectViewProblems(null)} — Refresh Errors,
 * Retry Failed) and the next IDE start still clear it.</p>
 *
 * <p>All methods synchronize: the tracker is read and written from the worker thread (a clear), the
 * uiRefresh thread (a report) and the thread that runs the once-per-session seed scan.</p>
 */
final class WolfMarkTracker {

    private final Set<Path> marked = new LinkedHashSet<>();
    private boolean seeded;

    /** Whether the once-per-session seed scan ran; see {@link DiagnosticsPublisher#reportProjectViewProblems()}. */
    synchronized boolean seeded() {
        return seeded;
    }

    /** Adds what the seed scan found already marked (another producer's marks) and flags the seed done. */
    synchronized void seed(Collection<Path> files) {
        marked.addAll(files);
        seeded = true;
    }

    /** The marked files that no longer carry diagnostics, in marking order. */
    synchronized List<Path> staleFor(Collection<Path> reported) {
        List<Path> stale = new ArrayList<>();
        for (Path path : marked) {
            if (!reported.contains(path)) {
                stale.add(path);
            }
        }
        return stale;
    }

    /**
     * Moves the set to what a pass reports: the files of that pass are (re-)marked and everything else
     * left the set — cleared by this pass's work or gone from the project.
     */
    synchronized void reported(Collection<Path> files) {
        marked.clear();
        marked.addAll(files);
    }

    /** Removes the files a clear took off the solver. */
    synchronized void cleared(Collection<Path> files) {
        marked.removeAll(files);
    }

    /** Empties the set: a full clear removed every mark, whoever wrote it. */
    synchronized void clearedAll() {
        marked.clear();
    }

    /** The marked files, in marking order; for tests and diagnostics. */
    synchronized List<Path> snapshot() {
        return List.copyOf(marked);
    }
}
