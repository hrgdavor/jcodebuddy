package hr.hrg.jcodebuddy.generator;

import hr.hrg.jcodebuddy.engine.codegen.IoMode;
import hr.hrg.jcodebuddy.engine.index.ClassIndex;
import hr.hrg.jcodebuddy.engine.index.ContentHash;
import hr.hrg.jcodebuddy.engine.index.FileMetadata;
import hr.hrg.jcodebuddy.engine.index.MetadataCache;
import hr.hrg.jcodebuddy.engine.source.SourceReader;
import hr.hrg.jcodebuddy.engine.source.TreeQueries;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The joint source facility: the runner's one view of the tree for a runtime session — listing, reading and
 * writing through a single seam that every generator is composed against (plan {@code central-source-access}
 * P1, DEC-054).
 *
 * <h3>What it is, and what it deliberately is not</h3>
 * <p>Before this facility a generator opened the same file through however many of its own steps touched it:
 * discovery walked it, the marker check read its lines, the cooperative pass read its text again, the writer
 * re-read what it had just written. Those were not bugs — each read was correct in isolation — but the tree was
 * opened many times per pass, and nothing in the runtime could see that a step had <em>written</em> a file, so
 * the next step had to go back to disk for bytes the producer had already held. This class is the seam that
 * ends both: one {@code listSources()} enumeration policy, one {@code read(path)} that caches the session's
 * view, and one {@code write(path, text)} that records what was written so the rest of the runtime consumes
 * the producer's bytes instead of re-reading the file.</p>
 *
 * <p>It is <strong>not</strong> a watcher and not a second parser. It starts no {@code WatchService} and
 * publishes no fs-meta trio ({@code WatcherBoundaryTest} stays green — the store reads the tree, it does not
 * observe it); the parsing stays in {@link SourceReader}, the one place the generator reads existing source
 * (DEC-W008's pure {@code parse} contract is a layer this cache sits <em>over</em>, never in front of). A
 * machine-wide cross-process cache is explicitly not the goal: the in-memory layer lives for the runner's
 * session, and the durable cross-run layers stay {@link MetadataCache} (facts, on disk) and
 * {@link ClassIndex} (types).</p>
 *
 * <h3>The four faces</h3>
 * <ul>
 *   <li>{@link #listSources()} — the enumeration policy in one place, answered today by {@link SourceLister}
 *       (the filesystem walk; a daemon-backed lister is plan P2's addition, degrading to this one);</li>
 *   <li>{@link #access(Path)} — resolve a path against the root and apply the access policy;</li>
 *   <li>{@link #read(Path)} — path-keyed text plus a lazily-parsed {@link SourceReader.Read} and the
 *       {@link FileMetadata} facts, the DEC-041 ladder (stat → hash → re-parse) as the reuse decision and
 *       {@link MetadataCache} as the durable backing;</li>
 *   <li>{@link #write(Path, String)} — write through the one path, recording the written bytes (path, content,
 *       WyHash) in {@code CACHED} mode so a later read in the same session is served from them.</li>
 * </ul>
 *
 * <h3>The coordinated option</h3>
 * <p>{@link IoMode#DISK} is the default and is inert: every read and write goes to disk exactly as today,
 * bit-identical, and none of the caching code below runs. {@link IoMode#CACHED} is opt-in — reads are served
 * from the session snapshot and written output is recorded. The runner configures the mode from code and
 * configs; the engine's pass types carry it; each generator keeps one CLI flag ({@code --cache-io}) and one
 * request field for its standalone use, so the engine never guesses. With the flag off, a generator's
 * behaviour is unchanged by construction — this class adds an optimisation, never a semantic change.</p>
 *
 * <h3>The cache never fails a pass</h3>
 * <p>In {@code CACHED} mode any anomaly — a hash that no longer matches, a missing or corrupt durable entry,
 * a stat that cannot be taken — falls that operation back to the disk path and reports the fallback through
 * {@link #problems()}, the rule DEC-041 D7 already states for the fact cache: a cache is an optimisation and
 * a broken one must not fail a pass. Counters ({@link #contentReads()}, {@link #sessionHits()},
 * {@link #parseCount()}, {@link #fallbackCount()}) let a test <em>prove</em> a warm pass served from memory
 * rather than assert it.</p>
 *
 * <p><strong>Handoff bytes are verified before they are trusted.</strong> A {@link #write(Path, String)}
 * records the producer's bytes for the rest of the runtime (plan P3's consumption rule): every serve of a
 * recorded entry re-checks its identity, and a handoff entry that can no longer be verified — its content
 * moved past the recorded hash, or its stat cannot be taken — falls back to the disk read <em>and is
 * reported</em>, because bytes the facility itself wrote no longer matching the tree is an anomaly the pass
 * must see. A read entry whose content legitimately moved on is ordinary invalidation, silent: a file
 * changing is not a fault, and the disk read serves the current truth.</p>
 */
public final class SourceStore {

    private final Path root;
    private final IoMode mode;
    /** The durable fact cache under the module's derived output; {@code null} in {@link IoMode#DISK}. */
    private final MetadataCache cache;
    /** The session snapshot: one entry per file this facility has read or written, keyed by resolved path. */
    private final Map<Path, Contents> session = new HashMap<>();
    /** Anomaly reports — the fallback line DEC-041 D7 requires; never empty unless nothing went wrong. */
    private final List<String> problems = new ArrayList<>();

    private int contentReads;
    private int sessionHits;
    private int parseCount;
    private int writeCount;
    private int fallbacks;

    private SourceStore(Path root, IoMode mode, MetadataCache cache) {
        this.root = root;
        this.mode = mode;
        this.cache = cache;
    }

    /** An inert facility: every access is the disk path, bit-identical to today. */
    public static SourceStore disk(Path root) {
        return new SourceStore(absoluteNormalized(root), IoMode.DISK, null);
    }

    /**
     * A caching facility whose durable facts live beside the module's other derived output, at
     * {@code <derivedDir>/cache/} (DEC-026, DEC-041).
     */
    public static SourceStore cached(Path root, Path derivedDir) {
        return new SourceStore(absoluteNormalized(root), IoMode.CACHED, MetadataCache.beside(derivedDir));
    }

    /** A caching facility over a caller-supplied durable cache — the seam a test injects an anomaly through. */
    public static SourceStore cached(Path root, MetadataCache cache) {
        return new SourceStore(absoluteNormalized(root), IoMode.CACHED, cache);
    }

    private static Path absoluteNormalized(Path root) {
        return root.toAbsolutePath().normalize();
    }

    /** The source root this facility was configured with, absolute and normalised. */
    public Path root() {
        return root;
    }

    /** The coordinated option this facility runs under. */
    public IoMode mode() {
        return mode;
    }

    // ---------- face 1: listing ----------

    /**
     * The Java sources under the root, by the one enumeration policy ({@link SourceLister}: the
     * {@code target}/{@code .jcodebuddy}/{@code .git} exclusions, git wildmatch, deterministic order). Paths
     * keep the root's shape, which here is absolute.
     */
    public List<Path> listSources() {
        return SourceLister.javaFiles(root);
    }

    /** {@link #listSources()} narrowed by git wildmatch patterns (DEC-051). */
    public List<Path> listSources(String... patterns) {
        return SourceLister.javaFiles(root, patterns);
    }

    // ---------- face 2: resolve / policy ----------

    /**
     * Resolve {@code path} against the root and apply the access policy: the result must be inside the root.
     * An absolute path already under the root is returned normalised; a relative one is resolved against the
     * root. A path that escapes the root is refused rather than served — the facility's view of the tree stops
     * at its boundary.
     *
     * @throws IllegalArgumentException when the resolved path is not under the root
     */
    public Path access(Path path) {
        Path normalized = root.resolve(path).normalize();
        if (!normalized.startsWith(root)) {
            throw new IllegalArgumentException(path + " is not under the store's root " + root);
        }
        return normalized;
    }

    // ---------- face 3: reading ----------

    /**
     * The text of one file — a convenience over {@link #read(Path)} for a caller that wants only the bytes.
     *
     * @throws IOException when the file cannot be read; a missing file surfaces as the disk path's own
     *                     {@link java.nio.file.NoSuchFileException}, never masked by the cache
     */
    public String text(Path path) throws IOException {
        return read(path).text();
    }

    /**
     * One file as the session sees it: its text, a lazily-parsed {@link SourceReader.Read}, and its
     * {@link FileMetadata} facts.
     *
     * <p>In {@link IoMode#DISK} this is a straight disk read — no session entry, no durable lookup, bit-identical
     * to opening the file by hand. In {@link IoMode#CACHED} the session snapshot is consulted first and the
     * DEC-041 ladder decides reuse: a {@code stat} that has not moved serves the entry with no read of the
     * source and no hash; a moved {@code stat} whose content hash still matches is a touch, not a change, and
     * serves with the entry's stat refreshed; anything else re-reads. A miss falls to the disk, and the durable
     * {@link MetadataCache} supplies the facts when its entry is current, so a warm rebuild parses nothing.</p>
     *
     * @throws IOException when the file cannot be read from disk
     */
    public Contents read(Path path) throws IOException {
        Path file = access(path);
        if (mode == IoMode.CACHED) {
            Contents entry = session.get(file);
            if (entry != null) {
                Contents served = serveIfValid(entry, file);
                if (served != null) {
                    return served;
                }
            }
            return readFromDisk(file);
        }
        // DISK: inert. No session entry, no durable lookup, no counters beyond the read itself.
        String text = Files.readString(file, StandardCharsets.UTF_8);
        contentReads++;
        return diskContents(file, text);
    }

    /** The {@code CACHED} miss path: read the source once, then let the durable cache decide the facts. */
    private Contents readFromDisk(Path file) throws IOException {
        String text = Files.readString(file, StandardCharsets.UTF_8);
        contentReads++;
        long size = Files.size(file);
        long lastModified = Files.getLastModifiedTime(file).toMillis();
        String checksum = contentHash(text);
        String relative = moduleRelativePath(file);

        FileMetadata durable = null;
        if (cache != null) {
            int before = problems.size();
            durable = cache.entryFor(relative, file, problems);
            if (durable == null && problems.size() > before) {
                // The durable entry existed but could not be trusted (corrupt, unreadable, unstatable): the
                // disk read below is the fallback, and it is reported.
                fallbacks++;
            }
        }
        // A read entry, not a handoff: the bytes came from the tree, not from this session's write.
        Contents contents = new Contents(file, relative, text, checksum, size, lastModified,
                durable, cache != null && durable == null, false);
        session.put(file, contents);
        return contents;
    }

    /** A {@code DISK} read's result: facts are still derivable (the text is in hand), but nothing is cached. */
    private Contents diskContents(Path file, String text) {
        long size;
        long lastModified;
        try {
            size = Files.size(file);
            lastModified = Files.getLastModifiedTime(file).toMillis();
        } catch (IOException unreadable) {
            size = -1L;
            lastModified = -1L;
        }
        // DISK mode is inert: an entry here carries no handoff semantics.
        return new Contents(file, moduleRelativePath(file), text, contentHash(text), size, lastModified,
                null, false, false);
    }

    /**
     * The DEC-041 ladder against a session entry: tier 1 is a {@code stat} that has not moved (no read of the
     * source, no hash), tier 2 is a moved {@code stat} whose content hash still matches (a touch, not a
     * change), anything else invalidates the entry so the caller re-reads. A {@code stat} or hash that cannot
     * be taken is treated as a miss — the disk path then surfaces the real condition.
     *
     * <p>A handoff entry — bytes a {@link #write(Path, String)} recorded for the next builder — is the
     * verify-before-trust case (plan P3's consumption rule): its identity is re-checked on every serve, and a
     * handoff that can no longer be verified falls back to the disk read <em>and is reported</em>. A read
     * entry whose content legitimately moved on is ordinary invalidation: the entry is dropped and the disk
     * read serves, silently — a file changing is not a fault.</p>
     *
     * @return the entry when it may be reused, otherwise {@code null}
     */
    private Contents serveIfValid(Contents entry, Path file) {
        long size;
        long lastModified;
        try {
            size = Files.size(file);
            lastModified = Files.getLastModifiedTime(file).toMillis();
        } catch (IOException unreadable) {
            if (entry.handoff) {
                reportHandoffUnverified(entry, "its stat cannot be taken (" + unreadable.getMessage() + ")");
            }
            return null;
        }
        if (entry.size == size && entry.lastModified == lastModified) {
            sessionHits++;
            return entry;
        }
        String current;
        try {
            current = ContentHash.of(file);
        } catch (IOException unreadable) {
            if (entry.handoff) {
                reportHandoffUnverified(entry, "its content cannot be hashed (" + unreadable.getMessage() + ")");
            }
            return null;
        }
        if (current.equals(entry.checksum)) {
            entry.refreshStat(size, lastModified);
            sessionHits++;
            return entry;
        }
        if (entry.handoff) {
            // The content moved past the recorded identity: the handoff no longer describes the file. The
            // disk read that follows is the fallback, and the pass completes with the disk's truth.
            reportHandoffUnverified(entry, "the recorded identity no longer matches the file on disk (recorded "
                    + entry.checksum + ", disk " + current + ")");
        }
        // The content moved past the entry: invalidate it so the next read rebuilds from disk.
        session.remove(file);
        return null;
    }

    /** Report a handoff entry whose identity could not be verified: the disk read is the fallback, and it completes the pass. */
    private void reportHandoffUnverified(Contents entry, String reason) {
        fallbacks++;
        problems.add("the handoff bytes recorded for " + entry.moduleRelativePath + " could not be verified — "
                + reason + ", so the file will be read again from disk");
    }

    // ---------- face 4: writing ----------

    /**
     * Write one file through the facility's single write path. In {@link IoMode#CACHED} the written bytes —
     * path, content, WyHash — are recorded in the session snapshot at write time, so a later read in the same
     * session (a cooperative reconciliation, a location collection, the next builder) is served the producer's
     * exact bytes without waiting for, or racing, the disk write. The disk write still happens: generated
     * output stays committed, IDE-navigable source (AGENTS.md § 1, DEC-026) and the durable record; the
     * handoff is a layer over it, never a replacement.
     *
     * <p>The write face composes with the existing single write paths — {@code SourceSplicer}/{@code EntryPoint}
     * for splices, whole-file writes for emitters — so every output the runner coordinates is recorded once,
     * with its WyHash.</p>
     *
     * <p>The entry is a <em>handoff</em> entry: every later serve verifies its identity, and a handoff that
     * can no longer be verified falls back to the disk read and is reported — bytes the facility wrote no
     * longer matching the tree is an anomaly the pass must see (plan P3's consumption rule).</p>
     *
     * @throws IOException when the file cannot be written
     */
    public void write(Path path, String text) throws IOException {
        Path file = access(path);
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(file, text, StandardCharsets.UTF_8);
        writeCount++;
        if (mode == IoMode.CACHED) {
            long size = Files.size(file);
            long lastModified = Files.getLastModifiedTime(file).toMillis();
            // Recorded as a handoff entry: the producer's bytes, verified on every later serve.
            Contents recorded = new Contents(file, moduleRelativePath(file), text, contentHash(text),
                    size, lastModified, null, false, true);
            session.put(file, recorded);
        }
    }

    // ---------- evidence ----------

    /** The anomaly reports accumulated so far — the fallback line, empty when nothing went wrong. */
    public List<String> problems() {
        return List.copyOf(problems);
    }

    /** Source bytes read from disk (a {@code Files.readString}), across both modes. */
    public int contentReads() {
        return contentReads;
    }

    /** Reads served from the session snapshot without a disk read of the source (the DEC-041 ladder's hits). */
    public int sessionHits() {
        return sessionHits;
    }

    /** Parses performed through {@link SourceReader}, across the session. */
    public int parseCount() {
        return parseCount;
    }

    /** Files written through {@link #write(Path, String)}. */
    public int writeCount() {
        return writeCount;
    }

    /** Cache anomalies that fell an operation back to the disk path and were reported. */
    public int fallbackCount() {
        return fallbacks;
    }

    // ---------- helpers ----------

    /**
     * The repository's one content hash (AGENTS.md § 0.1): WyHash64 over the LF-normalised UTF-8 bytes, as 16
     * lowercase hex characters — the same value {@link ContentHash#of(Path)} computes for the file on disk.
     */
    private static String contentHash(String text) {
        return ContentHash.of(ContentHash.normalizeLineEndings(text.getBytes(StandardCharsets.UTF_8)));
    }

    /** The file's path relative to the root, with {@code /} separators — the {@link MetadataCache} entry name. */
    private String moduleRelativePath(Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }

    /**
     * Whether the text carries a DEC-021 generator header — the two-line {@code //} comment pair above the
     * {@code package} declaration, whose first line begins {@code // @generated file}. A fact about the file's
     * own text, which is all {@link FileMetadata} may hold.
     */
    private static boolean carriesGeneratorHeader(String text) {
        int newline = text.indexOf('\n');
        String first = (newline >= 0 ? text.substring(0, newline) : text).trim();
        return first.startsWith("// @generated file");
    }

    /**
     * One file as the session holds it: the text, its identity (content hash, stat), a lazily-parsed
     * {@link SourceReader.Read} and its lazily-assembled {@link FileMetadata} facts.
     *
     * <p>The parse and the facts are memoised per entry, so a session hit serves both without re-parsing, and
     * a file the durable cache could not supply facts for is parsed once and then stored for the next pass —
     * unless the parse is not readable, in which case the facts are deliberately not cached (DEC-041 D7): the
     * pass that owns the file has to report it, and a cached entry would make the next pass skip exactly the
     * file it must complain about.</p>
     *
     * <p>A {@link #write(Path, String)} entry is a <em>handoff</em> entry — the bytes the producer recorded
     * for the next builder — and its identity is verified on every serve; a handoff that fails verification
     * falls back to the disk read and the fallback is reported. A read entry is verified the same way, but a
     * legitimate change of a read file is ordinary invalidation, not an anomaly.</p>
     */
    public final class Contents {

        private final Path file;
        private final String moduleRelativePath;
        private final String text;
        private final String checksum;
        private long size;
        private long lastModified;
        private FileMetadata facts;
        private boolean factsResolved;
        private final boolean storeDurable;
        /** Whether this entry carries bytes a {@link #write(Path, String)} recorded (plan P3's handoff). */
        private final boolean handoff;
        private SourceReader.Read parsed;
        private boolean parseTried;

        private Contents(Path file, String moduleRelativePath, String text, String checksum,
                         long size, long lastModified, FileMetadata durableFacts, boolean storeDurable,
                         boolean handoff) {
            this.file = file;
            this.moduleRelativePath = moduleRelativePath;
            this.text = text;
            this.checksum = checksum;
            this.size = size;
            this.lastModified = lastModified;
            this.facts = durableFacts;
            this.factsResolved = durableFacts != null;
            this.storeDurable = storeDurable;
            this.handoff = handoff;
        }

        /** The file's text, as the session holds it. */
        public String text() {
            return text;
        }

        /** The file's content hash (WyHash over LF-normalised bytes) — the entry's validity token. */
        public String checksum() {
            return checksum;
        }

        /** The file's size in bytes, as last observed. */
        public long size() {
            return size;
        }

        /** The file's last-modified time in epoch milliseconds, as last observed. */
        public long lastModified() {
            return lastModified;
        }

        /** The resolved path this entry describes. */
        public Path file() {
            return file;
        }

        /** The file's module-relative path, with {@code /} separators. */
        public String moduleRelativePath() {
            return moduleRelativePath;
        }

        private void refreshStat(long size, long lastModified) {
            this.size = size;
            this.lastModified = lastModified;
        }

        /**
         * The parsed tree, parsed on first use and memoised. {@code SourceReader}'s contract is unchanged:
         * {@link SourceReader.Read#readable()} is the verdict, and an unparseable file is returned as such
         * rather than masked.
         */
        public SourceReader.Read parsed() {
            SourceReader.Read read = parsed;
            if (read == null && !parseTried) {
                parseTried = true;
                parseCount++;
                read = SourceReader.readText(text);
                parsed = read;
            }
            return read;
        }

        /**
         * The file's base metadata facts, assembled on first use. When the durable cache already supplied a
         * current entry, that entry is returned untouched; otherwise the facts come from this entry's parse and
         * are stored for the next pass when the parse was readable.
         *
         * @return the facts, or {@code null} when the file could not be parsed (never cached, per DEC-041 D7)
         */
        public FileMetadata facts() {
            FileMetadata known = facts;
            if (known == null && !factsResolved) {
                factsResolved = true;
                SourceReader.Read read = parsed();
                if (read != null && read.readable()) {
                    known = FileMetadata.of(moduleRelativePath, checksum, size, lastModified,
                            carriesGeneratorHeader(text), ClassIndex.factsOf(read.unit(), text),
                            TreeQueries.importLines(read.unit()));
                    facts = known;
                    if (storeDurable && cache != null) {
                        cache.store(known, problems);
                    }
                } else {
                    // Unreliable facts are not cached: report the parse failure and leave the facts null.
                    if (read != null) {
                        problems.addAll(SourceReader.problemsIn(text));
                    }
                }
            }
            return known;
        }
    }
}
