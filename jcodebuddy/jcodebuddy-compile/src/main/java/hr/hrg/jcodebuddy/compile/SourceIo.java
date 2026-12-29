// SPDX-License-Identifier: LicenseRef-GPL-3.0-with-Commons-Clause
// Copyright (c) 2026 Davor Hrg
package hr.hrg.jcodebuddy.compile;

/**
 * The mutable counters one compile fills while it reads its sources — the source half of
 * {@link EcjIncrementalCompiler.IoStats}, which is immutable and per call.
 *
 * <p>Plain fields, no synchronisation: one instance belongs to one {@link EcjIncrementalCompiler} and a
 * compiler is not shared between threads (the class says so at the top). A parallel executor gives each worker
 * its own compiler, so its counters are additive too.</p>
 */
final class SourceIo {

    /** Bytes of source text read: the files' on-disk sizes. */
    long sourceBytes;

    /** Time spent reading and decoding those files. */
    long readNanos;

    /** Time spent resolving a unit's real path, package and type name — syscalls included, so not free. */
    long setupNanos;

    void reset() {
        sourceBytes = 0;
        readNanos = 0;
        setupNanos = 0;
    }

    EcjIncrementalCompiler.IoStats toStats() {
        return new EcjIncrementalCompiler.IoStats(sourceBytes, readNanos, setupNanos, 0L, 0L, 0L);
    }
}
