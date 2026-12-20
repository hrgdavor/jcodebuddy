// SPDX-License-Identifier: LicenseRef-GPL-3.0-with-Commons-Clause
// Copyright (c) 2026 Davor Hrg
package hr.hrg.jcodebuddy.compile;

import org.eclipse.jdt.internal.compiler.env.INameEnvironment;
import org.eclipse.jdt.internal.compiler.env.NameEnvironmentAnswer;

/**
 * Counts and times the name lookups ECJ performs while resolving a batch — the one place resolve spends time
 * that is not the compiler's own analysis.
 *
 * <p>Why this exists: resolve is measured at ~2 s for a 3,042-file module on the module's own classpath and
 * ~4 s on the union, and the difference is entirely how many classpath entries each lookup has to probe. The
 * counters say whether the cost is lookup <em>count</em> (cacheable by an index of our own) or per-lookup
 * probing (a name environment of our own, backed by a persisted package map). Without that split, any
 * optimisation is a guess.</p>
 *
 * <p>A pass-through in every other respect: ECJ sees exactly the answers the delegate gives.</p>
 */
public final class CountingNameEnvironment implements INameEnvironment {

    /** What one batch's lookups cost: {@code findType} calls counted and timed together; {@code isPackage}
     *  counted and timed separately — it answers from the package set, but it is still a synchronous per-import
     *  cost ECJ pays inside resolve, and leaving it uncounted made the residual unattributable. */
    public record FindStats(long calls, long hits, long misses, long nanos, long packageCalls, long packageNanos) {
        public static final FindStats NONE = new FindStats(0, 0, 0, 0, 0, 0);

        /** Average microseconds a single lookup took. */
        public long averageNanos() {
            return calls == 0 ? 0 : nanos / calls;
        }
    }

    private final INameEnvironment delegate;
    private long calls;
    private long hits;
    private long misses;
    private long nanos;
    private long packageCalls;
    private long packageNanos;

    public CountingNameEnvironment(INameEnvironment delegate) {
        this.delegate = delegate;
    }

    @Override
    public NameEnvironmentAnswer findType(char[][] compoundTypeName) {
        return record(() -> delegate.findType(compoundTypeName));
    }

    @Override
    public NameEnvironmentAnswer findType(char[] typeName, char[][] packageName) {
        return record(() -> delegate.findType(typeName, packageName));
    }

    @Override
    public boolean isPackage(char[][] parentPackageName, char[] packageName) {
        long startedAt = System.nanoTime();
        try {
            return delegate.isPackage(parentPackageName, packageName);
        } finally {
            packageCalls++;
            packageNanos += System.nanoTime() - startedAt;
        }
    }

    @Override
    public void cleanup() {
        delegate.cleanup();
    }

    private NameEnvironmentAnswer record(java.util.function.Supplier<NameEnvironmentAnswer> lookup) {
        long startedAt = System.nanoTime();
        try {
            NameEnvironmentAnswer answer = lookup.get();
            if (answer == null) {
                misses++;
            } else {
                hits++;
            }
            return answer;
        } finally {
            calls++;
            nanos += System.nanoTime() - startedAt;
        }
    }

    /** The counters for the lookups since the last {@link #reset()}. */
    public FindStats stats() {
        return new FindStats(calls, hits, misses, nanos, packageCalls, packageNanos);
    }

    public void reset() {
        calls = 0;
        hits = 0;
        misses = 0;
        nanos = 0;
        packageCalls = 0;
        packageNanos = 0;
    }
}
