// SPDX-License-Identifier: LicenseRef-GPL-3.0-with-Commons-Clause
// Copyright (c) 2026 Davor Hrg
package hr.hrg.jcodebuddy.compile;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The build-wide registry of class-file writes: ONE instance per project, shared by every module's
 * {@link CachingNameEnvironment}, so a class file one module writes is visible to the cached readers of
 * every other module that compiles against the same outputs.
 *
 * <h2>Why this exists</h2>
 * The plugin shares an {@link EcjIncrementalCompiler.SharedIndex} keyed by the resolved classpath, so each
 * module gets its own index — and its own {@code outputReaders} cache of parsed class files. A module's
 * classpath carries its siblings' output directories, so module Y caches readers for classes that live in
 * module X's output. When X rewrites one of those classes, X's {@code markWritten} fires in X's index only:
 * without a shared registry, Y would keep serving its stale reader for the rewritten class — told a method
 * is missing, or shown an old structure. The per-compile wholesale clear of the reader cache used to make
 * this impossible; the reader cache surviving across compiles (latency plan) opened the gap, and this
 * registry closes it.
 *
 * <h2>The invariant</h2>
 * <b>A cached reader must never be served for a class that some module has written since this index last
 * observed that class's on-disk state.</b> Each environment keeps a per-index observation map
 * ({@code SharedIndex.readerSeq}): for every type it has cached, the {@link #lastWrittenSeq} value as of
 * when it last observed the type's state — by reading its class file from disk or by writing it itself.
 * A lookup serves the cached reader only while the registry holds no higher sequence number for the type;
 * a higher number means the entry is stale and the class file is re-read.
 *
 * <h2>Sequence numbers</h2>
 * Every write takes the next number from a single {@link AtomicLong} and records it against the type key.
 * The numbers are ordered by the moment of the write, not by any file property; {@code 0} means "never
 * written since this registry was created". Two writes to the same type produce two numbers, and the
 * later one is always larger, so an observation stamped with the earlier number is recognisably old.
 *
 * <h2>Thread safety</h2>
 * Thread-safe by design: compiles of different modules may run in parallel, each with its own index's
 * observation map while sharing this registry. The sequence counter and the map are concurrent.
 *
 * <h2>Memory</h2>
 * {@code lastWrittenSeq} is bounded by the number of distinct type keys ever written by the project —
 * one entry per class file, no per-compile growth. An environment that is discarded with the project
 * takes its observation map with it; this registry is the only cross-environment state, and its size is
 * the project's own class count.
 */
public final class WriteRegistry {

    /** The write sequence: one number per recorded write, in the order the writes were recorded. */
    private final AtomicLong seq = new AtomicLong();

    /** The sequence number of the latest recorded write per type key; absent means never written. */
    private final ConcurrentHashMap<String, Long> lastWrittenSeq = new ConcurrentHashMap<>();

    /**
     * The directories each type key has been recorded in — the build's own knowledge of where its classes
     * live. Fed by {@link #recordWrite(java.nio.file.Path, String)} for every class the build writes and by
     * {@link #seed(java.nio.file.Path, String)} for the classes a persisted store says exist. The name
     * environment answers output-directory presence from this instead of probing the disk.
     */
    private final ConcurrentHashMap<String, java.util.Set<String>> writtenIn = new ConcurrentHashMap<>();

    /**
     * Every package any recorded class lives under — the prefixes of every recorded and seeded type key.
     * {@code isPackage} is answered from this, never from statting package directories.
     */
    private final java.util.Set<String> knownPackages = ConcurrentHashMap.newKeySet();

    /** The sequence number as of now: the value a fresh observation of any type would compare against. */
    public long currentSeq() {
        return seq.get();
    }

    /**
     * Records that a module has written the class file of {@code typeKey}, and returns the sequence number
     * the write took.
     *
     * <p>The writer's own environment stamps its {@code readerSeq} observation with the same number, so a
     * writer never invalidates its own fresh write; every other environment sharing this registry sees the
     * bump and re-reads the type instead of serving its cached reader.</p>
     */
    public long recordWrite(String typeKey) {
        long s = seq.incrementAndGet();
        lastWrittenSeq.put(typeKey, s);
        return s;
    }

    /**
     * The sequence number of the latest recorded write of {@code typeKey}, or {@code 0} when no module has
     * written it since this registry was created.
     */
    public long lastWrittenSeq(String typeKey) {
        return lastWrittenSeq.getOrDefault(typeKey, 0L);
    }

    /**
     * Records that a module has written the class file of {@code typeKey} into {@code directory}: the same
     * sequence bump as {@link #recordWrite(String)} — every other environment sharing this registry sees it
     * and re-reads instead of serving its cached reader — plus the directory attribution the directories
     * step of a lookup asks instead of probing the disk.
     */
    public long recordWrite(java.nio.file.Path directory, String typeKey) {
        long s = recordWrite(typeKey);
        writtenIn.computeIfAbsent(dirKey(directory), ignored -> ConcurrentHashMap.newKeySet()).add(typeKey);
        addPackagePrefixes(typeKey);
        return s;
    }

    /**
     * Whether the build has recorded {@code typeKey} as living in {@code directory} — written there by this
     * build's session, or seeded from the persisted class store for the sessions before.
     */
    public boolean writtenTo(java.nio.file.Path directory, String typeKey) {
        java.util.Set<String> types = writtenIn.get(dirKey(directory));
        return types != null && types.contains(typeKey);
    }

    /**
     * Records knowledge without a write: {@code typeKey} lives in {@code directory} — the persisted store
     * says this build wrote it in an earlier session. No sequence bump: a seeded type keeps
     * {@link #lastWrittenSeq} at 0, so knowledge alone never invalidates a cached reader.
     */
    public void seed(java.nio.file.Path directory, String typeKey) {
        writtenIn.computeIfAbsent(dirKey(directory), ignored -> ConcurrentHashMap.newKeySet()).add(typeKey);
        addPackagePrefixes(typeKey);
    }

    /**
     * Whether any class the build knows about — written this session or seeded from the persisted store —
     * lives under {@code packageKey}. The name environment answers {@code isPackage} from this instead of
     * statting package directories: the probe that used to stand there cost ~0.6 ms per package per compile
     * and was invisible to dirStats, because it never ran through lookupInDirectory.
     */
    public boolean isKnownPackage(String packageKey) {
        return knownPackages.contains(packageKey);
    }

    /** Every package prefix of {@code typeKey}: "demo/chat/Chat" contributes "demo" and "demo/chat". */
    private void addPackagePrefixes(String typeKey) {
        int slash = typeKey.indexOf('/');
        while (slash > 0) {
            knownPackages.add(typeKey.substring(0, slash));
            slash = typeKey.indexOf('/', slash + 1);
        }
    }

    /** The registry's directory key: absolute, normalized, lower-cased — the same spelling rule
     *  {@code CachingNameEnvironment.dirKey} uses, so a classpath entry and the IDE model's output path match.
     *  Cached per Path: every find of every compile asks the same directories, and the key is pure string
     *  work — normalize + toString + toLowerCase per call added up inside findMs. */
    private final ConcurrentHashMap<java.nio.file.Path, String> dirKeys = new ConcurrentHashMap<>();

    private String dirKey(java.nio.file.Path directory) {
        return dirKeys.computeIfAbsent(directory, key -> key.toAbsolutePath().normalize().toString()
                .toLowerCase(java.util.Locale.ROOT));
    }
}
