package hr.hrg.jcodebuddy.generator;

import hr.hrg.fsmeta.FsMetaEntry;
import hr.hrg.fsmeta.FsMetaFile;
import hr.hrg.fsmeta.FsMetaLoad;
import hr.hrg.fsmeta.FsMetaPair;
import hr.hrg.fsmeta.FsMetaScanOptions;
import hr.hrg.fsmeta.FsMetaScanner;
import hr.hrg.gitignore.GitIgnoreFile;
import hr.hrg.gitignore.GitIgnoreRules;
import hr.hrg.jcodebuddy.generator.watch.WatchedRegeneration;
import hr.hrg.jcodebuddy.watch.FsMetaClient;
import hr.hrg.jcodebuddy.watch.FsMetaDaemonDiscovery;
import hr.hrg.jcodebuddy.watch.FsMetaDaemonWatch;
import hr.hrg.jcodebuddy.watch.WatchBatch;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Which files a pass covers — the one lister, so the walkers cannot disagree again.
 *
 * <h3>Why this class exists</h3>
 * <p>Before P0 of the central-source-access plan, every generator owned its own {@code Files.walk} and no two
 * agreed on what "the sources of this module" means: {@code EntityDiscovery} took every {@code .java} with no
 * exclusions and no order; {@code IocGeneration.javaFiles} skipped {@code .jcodebuddy} with a substring test on
 * the whole absolute path; {@code EntityMetadataGenerator} walked unsorted, so a report's lines could reorder
 * between runs; {@code EnumConstantOrderCli} hand-kept a skip list ({@code .kilo/worktrees/}, {@code /target/},
 * {@code .jcodebuddy/}) that said nothing about a directory somebody added later — the failure mode
 * {@code scripts/lib/file-walk} was built for, on the JavaScript side. Ten walkers, ten answers. This class is
 * the one answer, promoted out of devrig's {@code SourceFiles} (DEC-054) and generalized to the three shapes
 * the generators actually walk: source roots, metadata directories, and generated-output directories.</p>
 *
 * <h3>Where the names come from: the daemon first, the walk only when it cannot answer</h3>
 * <p>The maintainer's rule of 2026-12-12, in two halves. <strong>The full tree list comes from the fs-meta
 * daemon</strong>: the first call for a root opens a maintained view — seeded from the daemon's published state
 * (the trio at {@code <root>/.fs-meta}, read through the {@code hr.hrg:fs-meta} artifact and never written
 * here), replayed up to the settle point, and then <em>kept current by the daemon's events</em> through
 * {@link FsMetaDaemonWatch}: every {@code ADDED}/{@code CHANGED}/{@code DELETED} the daemon publishes is applied
 * to the view's name set, so a later call is served from state the event stream maintains, not from a walk.
 * Internal queries are fine — the view stats what the events name (a change to a path that is no longer a
 * regular file is dropped, never kept), and the rules below read {@code .gitignore} files as needed — but the
 * tree itself is not enumerated locally while a daemon can answer.</p>
 * <p><strong>The own walk code is the documented no-daemon fallback, and taking it warns.</strong> When
 * discovery finds no daemon for the root, or the daemon cannot seed a listing (no usable trio and no replayable
 * history, or the socket fails), the fs-meta library's scan walks the tree — {@code FsMetaScanner.scan}, the
 * same walk the daemon's own scan is, with {@link FsMetaScanOptions} carrying the rules — and the class prints
 * one warning per fallback episode: the {@code WatchedRegeneration.attachProblem} precedent of explaining what
 * to start rather than pretending. The warning repeats per episode, not once per JVM forever: a view that opens
 * clears the mark, so a daemon that comes and goes warns again. A daemon that starts <em>later</em> is picked up
 * on the next call, because the fallback re-checks discovery every time (only successful views are cached).</p>
 *
 * <h3>The rules it carries — applied over either name source</h3>
 * <p>Whatever produces the names — the daemon's state and events, or the fallback scan — the same rules decide
 * what a pass covers, which is why the two answers cannot disagree: they are one rule applied over two name
 * sources.</p>
 * <ul>
 *   <li><strong>The fixed exclusions are the library's, not this class's.</strong> The fs-meta Java library
 *       provides the filtering (maintainer, 2026-12-12): {@code FsMetaScanner} walks with
 *       {@code FsMetaScanOptions}, whose two default names — {@code .git} is git's own directory,
 *       {@code .fs-meta} is the trio, which must never index itself — are skipped whatever else is
 *       configured. The three more this listing adds ({@code target/} build output, {@code .jcodebuddy/}
 *       DEC-026 tool output, {@code .kilo/} agent tool state whose {@code worktrees/} holds a full nested
 *       checkout of this tree, so a listing that entered one would report the same sources twice) go in
 *       through the library's own {@code ignoring} builder. The lister carries no matcher, no walk and no
 *       name list of its own: a tree's {@code .gitignore} files are read by the same {@code hr.hrg:gitignore}
 *       artifact the library uses, with git's precedence (deepest wins), and the fixed exclusions hold in a
 *       tree that carries no {@code .gitignore} at all — an exported tarball is a listing this class must
 *       answer correctly. The daemon is a name source; the rules stay the library's, whatever the daemon's
 *       scan configuration was.</li>
 *   <li><strong>Git's ignore semantics, per directory.</strong> {@code .gitignore} is the definition of "not
 *       ours" (DEC-051), consulted through the published {@code hr.hrg:gitignore} artifact — the matcher and
 *       the directory stack are that artifact's, no second matcher — so a nested file overrides its parent and
 *       a later line overrides an earlier one. The fallback scan prunes an ignored directory instead of
 *       entering it (git's rule, and where the speed comes from) — the library's walk does it; the daemon path
 *       reads only the {@code .gitignore} files along each name's chain, which is an internal query, not a
 *       walk.</li>
 *   <li><strong>Optional wildmatch patterns.</strong> The {@code patterns} faces keep only the files a pattern
 *       set selects, matched with git's {@code wildmatch} against the path relative to the root, forward
 *       slashes: a pattern with no separator ({@code *Controller.java}) is that basename at any depth, a
 *       leading {@code /} anchors it to the root, a {@code *} never crosses a {@code /}, and a leading
 *       {@code **}&#47; covers zero or more directories. Patterns are read with git's precedence — the last
 *       matching pattern wins, so a {@code !} pattern re-includes what an earlier one excluded.</li>
 *   <li><strong>Deterministic order.</strong> {@code Files.walk} promises no order, and a batch report whose
 *       lines reorder between runs cannot be diffed — this repository has already paid for an unstable
 *       iteration order once (a {@code HashMap} over markers made two runs emit byte-different output). Files
 *       are returned <strong>sorted by path string</strong>, so a report is reproducible.</li>
 * </ul>
 *
 * <h3>What the listing deliberately does not do</h3>
 * <p>The listing is the library's answer to "what is ours", symlinks included: the fs-meta scan skips a
 * symbolic link rather than following or recording it ({@code FORMAT.md} § 15 — a v1 entry has no field for
 * a link), and the daemon path reaches the same answer because the daemon's scan skips links too. An
 * unreadable path fails the fallback scan rather than being left out silently ("a scan that cannot see part
 * of the tree must say so") — the listing wraps that as an {@code UncheckedIOException} rather than answering
 * with a tree it could not fully see; the daemon path reads no file contents, so an unreadable
 * {@code .gitignore} there governs nothing instead of failing. And this class is not a watcher: it holds one
 * subscription per root for the JVM's life and reads the tree as it is, once per call — no production code
 * starts a {@code WatchService} because of it ({@code WatcherBoundaryTest} holds that line; the daemon is the
 * watcher, and this class is its client).</p>
 *
 * <p>The statements the rule is pinned by are {@code scripts/lib/file-walk}'s tests, ported to
 * {@code SourceListerTest} (DEC-044 named them as exactly that shared statement), together with the vectors
 * {@code SourceFiles} carried when it was devrig's walker; {@code SourceListerDaemonTest} is the opt-in
 * witness that the daemon-seeded list and the walk agree, and that events maintain it.</p>
 */
public final class SourceLister {

    /**
     * The scan options the listing walks by — the fs-meta Java library's own mechanism, not a list this
     * class carries. {@link FsMetaScanOptions#DEFAULT_IGNORED} is what the daemon's scan never enters
     * whatever else is configured ({@code .git} is git's own directory, {@code .fs-meta} is the trio, which
     * must never index itself); the three additions are this repository's build output, DEC-026 tool output
     * and agent tool state — the {@code worktrees/} under the last of them holds a full nested checkout of
     * this tree, so a listing that entered one would report the same sources twice. They go in through the
     * library's {@code ignoring} builder, the option it documents for exactly this, and the tree's own
     * {@code .gitignore} files layer over them with git's precedence (deepest wins).
     */
    private static final FsMetaScanOptions LISTING_SCAN_OPTIONS = FsMetaScanOptions.defaults()
            .ignoring("target")
            .ignoring(".jcodebuddy")
            .ignoring(".kilo");

    /** The Java face as a gitignore pattern: {@code *.java}, git's case-sensitive wildmatch. */
    private static final GitIgnoreFile JAVA_SOURCE_PATTERN = GitIgnoreFile.parse("", "*.java");

    /**
     * The maintained views, one per root, for the JVM's life. Only a successfully opened view is cached; a
     * fallback re-checks discovery on every call, so a daemon that starts later is picked up without a restart.
     */
    private static final ConcurrentHashMap<Path, DaemonBackedTree> TREES = new ConcurrentHashMap<>();

    /** Roots whose current fallback episode already warned. Cleared when a view opens, so episodes warn again. */
    private static final Set<String> WARNED_ROOTS = ConcurrentHashMap.newKeySet();

    private SourceLister() {
    }

    /**
     * Every file under {@code root} that git would call ours: the daemon's maintained list when one is serving
     * the root, the scan options and every directory's {@code .gitignore} applied, sorted by path.
     *
     * @throws IllegalArgumentException when {@code root} is null, or is not a directory — a caller that passes
     *                                  a file has made a mistake, and returning an empty list would hide it
     *                                  behind "nothing to do"
     * @throws UncheckedIOException when the fallback scan cannot read part of the tree — the scan fails
     *                              rather than answering with a tree it could not fully see
     */
    public static List<Path> files(Path root) {
        return list(root, null, false);
    }

    /**
     * The files under {@code root} that git would call ours <em>and</em> the pattern set selects.
     *
     * <p>Patterns are git's {@code wildmatch} (DEC-051), matched against the path relative to {@code root}
     * with forward slashes, with git's precedence inside the set: the last matching pattern wins, so a
     * {@code !} pattern re-includes what an earlier one excluded. See the class javadoc for the forms.</p>
     *
     * @throws IllegalArgumentException when {@code root} is not usable, or a pattern is null or empty
     */
    public static List<Path> files(Path root, String... patterns) {
        return list(root, patternMatcher(patterns), false);
    }

    /**
     * {@link #files(Path)} restricted to Java source files: the {@code *.java} pattern of the same gitignore
     * format as every other decision here — git's case-sensitive wildmatch, not a Java-side suffix check.
     */
    public static List<Path> javaFiles(Path root) {
        return list(root, null, true);
    }

    /**
     * {@link #javaFiles(Path)} restricted further by the pattern set — the shape the batch runner uses to
     * pick "the controllers at any depth" out of a source root.
     *
     * @throws IllegalArgumentException when {@code root} is not usable, or a pattern is null or empty
     */
    public static List<Path> javaFiles(Path root, String... patterns) {
        return list(root, patternMatcher(patterns), true);
    }

    private static List<Path> list(Path root, GitIgnoreFile patterns, boolean javaOnly) {
        Path normalized = requireDirectory(root);
        DaemonBackedTree tree = treeFor(normalized);
        List<String> names;
        if (tree != null) {
            names = tree.currentNames();
        } else {
            try {
                names = scanNames(normalized);
            } catch (IOException unreadable) {
                // The library's scan fails on an unreadable path rather than omitting it silently — the
                // listing says so too, loudly, instead of answering with a tree it could not fully see.
                throw new UncheckedIOException("cannot list " + normalized + ": " + unreadable.getMessage(),
                        unreadable);
            }
        }
        return finish(root, names, patterns, javaOnly);
    }

    /**
     * The maintained view for {@code root}, opening one when the cache is empty or the cached view is no longer
     * healthy. Synchronized: opening does socket work, and it must not race with itself into two subscriptions.
     * A failed open warns (once per episode) and yields {@code null} — the walk is the answer for this call.
     */
    private static DaemonBackedTree treeFor(Path root) {
        synchronized (TREES) {
            DaemonBackedTree cached = TREES.get(root);
            if (cached != null) {
                if (cached.healthy()) {
                    return cached;
                }
                // Overflow (a replay refusal said the events may have missed something), a dead reader, or a
                // subscription the watch gave up on: drop it rather than serve a list that may be quietly wrong.
                TREES.remove(root, cached);
                cached.close();
            }
            // discoverAncestor, not discover: the daemon's root is the project root (FORMAT.daemon.md), and
            // a module's pass lists its own source root under it — the same shape EntityBuildState uses when
            // it filters a project-root subscription to its subfolder.
            Opened opened = open(root, FsMetaDaemonDiscovery.discoverAncestor(root));
            if (opened.tree() != null) {
                TREES.put(root, opened.tree());
                WARNED_ROOTS.remove(root.toString());
                return opened.tree();
            }
            warnFallback(root, opened.problem());
            return null;
        }
    }

    /** What an open attempt produced: a maintained view, or the reason there is none. */
    record Opened(DaemonBackedTree tree, String problem) {
    }

    /**
     * Opens the maintained view for {@code root} against {@code attach}: seed from the daemon's published state,
     * replay to the settle point, then let the daemon's events keep the view current. Package-private so a test
     * can inject an {@link FsMetaDaemonDiscovery.Attach} — the fallback without a daemon binary, and the daemon
     * under a test's own runtime and config directories.
     *
     * <p>The daemon serves the project root, and {@code root} may be a folder under it: the daemon's names are
     * then project-root-relative, and the view keeps them root-relative by prefixing. A root the daemon's own
     * scan does not cover — a directory from its root down to {@code root} that the scan never enters or a
     * {@code .gitignore} on the way excludes, as {@code .jcodebuddy} metadata directories and {@code target/}
     * output are — has no names in the published state at all, and gets the fallback scan instead: the daemon
     * is unavailable for that root, which is exactly the fallback's meaning.</p>
     */
    static Opened open(Path root, FsMetaDaemonDiscovery.Attach attach) {
        if (attach == null) {
            return new Opened(null, "discovery did not run");
        }
        if (!attach.attached()) {
            return new Opened(null, attach.problem());
        }
        Path daemonRoot = attach.location().root().toAbsolutePath().normalize();
        if (!root.startsWith(daemonRoot)) {
            return new Opened(null, "the fsmeta daemon serves " + daemonRoot
                    + ", which is not an ancestor of " + root);
        }
        String prefix = daemonRoot.equals(root) ? "" : relativeName(daemonRoot, root);
        if (!prefix.isEmpty() && !coveredByDaemonScan(daemonRoot, prefix)) {
            return new Opened(null, "the fsmeta daemon serving " + daemonRoot + " does not scan " + root
                    + ": a directory above it is ignored, so the published state has no names for this root");
        }
        try {
            return new Opened(seed(root, attach.location().socket(), prefix), null);
        } catch (FsMetaClient.ProtocolException refused) {
            // The daemon cannot start where we asked (its history was replaced or pruned): no trustworthy seed.
            return new Opened(null, "the fsmeta daemon refused to replay from the published state: "
                    + refused.getMessage());
        } catch (IOException unreachable) {
            return new Opened(null, "cannot reach the fsmeta daemon at " + attach.location().socket() + ": "
                    + unreachable.getMessage());
        } catch (RuntimeException failed) {
            return new Opened(null, "cannot open a daemon-backed listing for " + root + ": " + failed);
        }
    }

    /** The path of {@code path} relative to {@code base}, with forward slashes — the wire name of a folder. */
    private static String relativeName(Path base, Path path) {
        return base.relativize(path).toString().replace('\\', '/');
    }

    /**
     * Whether the daemon's own scan would have covered {@code root}: no directory from the daemon's root down
     * to it may be one the scan never enters or one a {@code .gitignore} on the way excludes — the two checks
     * {@code FsMetaScanner} makes per directory, mirrored here with the library's own
     * {@link FsMetaScanOptions#DEFAULT_IGNORED} and its {@code GitIgnoreRules} stack. The daemon's scan
     * options are not published in the trio, so the defaults are what this judges by; a daemon configured
     * otherwise would answer for fewer roots, never more.
     */
    private static boolean coveredByDaemonScan(Path daemonRoot, String prefix) {
        GitIgnoreRules rules = new GitIgnoreRules();
        Map<String, GitIgnoreFile> cache = new HashMap<>();
        String relative = "";
        for (String segment : prefix.split("/")) {
            relative = relative.isEmpty() ? segment : relative + "/" + segment;
            if (FsMetaScanOptions.DEFAULT_IGNORED.contains(segment)) {
                return false;
            }
            if (rules.isIgnored(relative, true)) {
                return false;
            }
            rules.push(cachedGitignore(daemonRoot, cache, relative));
        }
        return true;
    }

    /**
     * The seed: the trio's entries (regular files only, verified by stat — a published name that is no longer a
     * regular file is not a source), then every batch up to the settle point applied the same way the live
     * subscription applies them. With no usable trio the replay starts from zero, which is the daemon's own scan
     * history — still the daemon's answer, never a local scan.
     *
     * <p>The daemon's names are its root's wire names; when {@code root} is a folder under the daemon's root,
     * {@code prefix} is that folder's path within it, and every name is filtered to the prefix and stripped
     * before it enters the view — the same shape a module's cache gives a project-root subscription.</p>
     */
    private static DaemonBackedTree seed(Path root, Path socket, String prefix) throws IOException {
        Set<String> names = ConcurrentHashMap.newKeySet();
        Path stateDirectory = root.resolve(WatchedRegeneration.DAEMON_STATE_DIRECTORY);
        FsMetaPair trio = null;
        try {
            FsMetaLoad load = FsMetaPair.loadIfPresent(stateDirectory);
            if (load != null && load.ok()) {
                trio = load.pair();
            }
        } catch (IOException unreadable) {
            trio = null;
        }
        long fromBatch = trio != null ? trio.config().generation() : 0L;
        if (trio != null) {
            for (int index = 0; index < trio.size(); index++) {
                FsMetaEntry entry = trio.entry(index);
                if (entry.directory()) {
                    continue;
                }
                applyName(names, root, prefix, trio.name(index), false);
            }
        }
        FsMetaClient.Replay replay;
        try (FsMetaClient client = FsMetaClient.connect(socket, fromBatch)) {
            replay = client.replayUntilSettled(fromBatch);
        }
        for (FsMetaClient.Batch batch : replay.batches()) {
            for (FsMetaClient.Change change : batch.changes()) {
                applyName(names, root, prefix, change.name(), change.kind() == FsMetaClient.Kind.DELETED);
            }
        }
        DaemonBackedTree tree = new DaemonBackedTree(root, names, prefix);
        // The state the view describes now ends at the settle point; the subscription starts there, so nothing
        // between the replay and the subscribe is missed and nothing already applied is delivered twice.
        tree.watch = new FsMetaDaemonWatch(null, socket, replay.head(), tree::apply);
        tree.watch.start();
        return tree;
    }

    /**
     * One daemon name applied to a name set, in the one way: a name outside the prefix is not this view's
     * business; a deleted or no-longer-regular-file name is out; anything else, stat-verified inside the
     * root, is in.
     */
    private static void applyName(Set<String> names, Path root, String prefix, String name, boolean deleted) {
        if (!inPrefix(name, prefix)) {
            return;
        }
        String relative = stripPrefix(name, prefix);
        if (deleted) {
            names.remove(relative);
            return;
        }
        // Stat-verified inside the root: the daemon's name is evidence, the disk is the verdict. The
        // tree's root is the normalized one, so the escape check here reads a shape startsWith cannot lie about.
        Path candidate = root.resolve(relative).normalize();
        if (candidate.startsWith(root) && Files.isRegularFile(candidate)) {
            names.add(relative);
        } else {
            names.remove(relative);
        }
    }

    /** Whether a daemon wire name falls under the view's prefix (an empty prefix is the whole root). */
    private static boolean inPrefix(String name, String prefix) {
        return prefix.isEmpty() || name.startsWith(prefix + "/");
    }

    /** A daemon wire name as a view-relative name: the prefix and its slash stripped, or the name as it is. */
    private static String stripPrefix(String name, String prefix) {
        return prefix.isEmpty() ? name : name.substring(prefix.length() + 1);
    }

    /** One warning per fallback episode: the reason, the root, and what to start instead of walking. */
    private static void warnFallback(Path root, String problem) {
        if (WARNED_ROOTS.add(root.toString())) {
            System.err.println("[SourceLister] " + root + ": " + problem
                    + " — falling back to walking the tree. Start the fsmeta daemon for this root"
                    + " (fsmeta daemon start, then fsmeta root add) to have listings served from its"
                    + " published state and kept current by its events.");
        }
    }

    /**
     * The maintained view: a daemon-sourced name set, kept current by the daemon's event stream.
     * Package-private so {@code SourceListerDaemonTest} can hold the view it opened and serve it directly.
     */
    static final class DaemonBackedTree {

        private final Path root;
        private final Set<String> names;
        /** The view's prefix within the daemon's root — empty when the daemon serves this root exactly. */
        private final String prefix;
        /** Assigned once before the view escapes {@code seed}; volatile for the reader thread's safe publication. */
        private volatile FsMetaDaemonWatch watch;
        /** False once an overflow batch said the event stream may have missed something. */
        private volatile boolean trustworthy = true;

        private DaemonBackedTree(Path root, Set<String> names, String prefix) {
            this.root = root;
            this.names = names;
            this.prefix = prefix;
        }

        /** The daemon's reader thread applies every delivered batch here. */
        void apply(WatchBatch batch) {
            if (batch.overflow()) {
                // A replay refusal: the change set may be incomplete, so this view is no longer a full answer.
                // The next call drops the view and re-seeds; serving a quietly wrong list is the one outcome
                // the format forbids.
                trustworthy = false;
                return;
            }
            for (String name : batch.deleted()) {
                applyName(names, root, prefix, name, true);
            }
            for (String name : batch.changed()) {
                applyName(names, root, prefix, name, false);
            }
        }

        List<String> currentNames() {
            return List.copyOf(names);
        }

        boolean healthy() {
            FsMetaDaemonWatch current = watch;
            return trustworthy && current != null && current.isRunning();
        }

        void close() {
            FsMetaDaemonWatch current = watch;
            if (current != null) {
                current.stop();
            }
        }
    }

    // ── the rules, applied over either name source ───────────────────────────────────────────────────────────

    /**
     * The one rule application: for every name — daemon-sourced or scanned — one the scan would never enter,
     * not git-ignored, selected by the pattern set, then sorted by path string. Both answers run through
     * here, which is why they are the same answer.
     */
    static List<Path> finish(Path root, List<String> names, GitIgnoreFile patterns, boolean javaOnly) {
        // The escape check reads the normalized shape — a resolve over an un-normalized root would make
        // startsWith lie — while a returned path keeps the caller's root shape: that is what Files.walk
        // returned, and every caller relativizes the listing against the root it passed in.
        Path normalizedRoot = root.toAbsolutePath().normalize();
        Map<String, GitIgnoreFile> gitignoreByDirectory = new HashMap<>();
        List<Path> kept = new ArrayList<>(names.size());
        for (String name : names) {
            if (!insideRoot(normalizedRoot, name)) {
                continue;
            }
            if (neverEntered(name)) {
                continue;
            }
            if (gitIgnored(root, gitignoreByDirectory, name)) {
                continue;
            }
            if (patterns != null && !patterns.decide(name, false).orElse(false)) {
                continue;
            }
            if (javaOnly && !JAVA_SOURCE_PATTERN.decide(name, false).orElse(false)) {
                continue;
            }
            kept.add(root.resolve(name));
        }
        kept.sort(Comparator.comparing(Path::toString));
        return List.copyOf(kept);
    }

    /**
     * Git's ignore verdict for one name, read through the artifact's rules — the same {@code GitIgnoreRules}
     * stack {@code FsMetaScanner} walks by: the {@code .gitignore} files from the root down to the name's
     * parent directory are pushed in order — cached per directory, so a tree of a hundred names reads a
     * handful of files — and the stack decides with git's precedence.
     */
    private static boolean gitIgnored(Path root, Map<String, GitIgnoreFile> cache, String name) {
        GitIgnoreRules rules = new GitIgnoreRules();
        rules.push(cachedGitignore(root, cache, ""));
        String directory = parentDirectory(name);
        String prefix = "";
        for (String segment : directory.isEmpty() ? new String[0] : directory.split("/")) {
            prefix = prefix.isEmpty() ? segment : prefix + "/" + segment;
            rules.push(cachedGitignore(root, cache, prefix));
        }
        return rules.isIgnored(name, false);
    }

    /**
     * The library's directory-name check over one full wire name: the scan never enters a directory whose
     * name is in {@code ignoredDirectoryNames}, wherever it sits. Checked per directory segment of the name
     * — all but the last, which is the file — because daemon-sourced names arrive already collected, and
     * the daemon's own exclusions may be fewer than this listing's.
     */
    private static boolean neverEntered(String name) {
        String directory = parentDirectory(name);
        for (String segment : directory.isEmpty() ? new String[0] : directory.split("/")) {
            if (LISTING_SCAN_OPTIONS.ignoredDirectoryNames().contains(segment)) {
                return true;
            }
        }
        return false;
    }

    private static GitIgnoreFile cachedGitignore(Path root, Map<String, GitIgnoreFile> cache,
                                                 String relativeDirectory) {
        return cache.computeIfAbsent(relativeDirectory, directory -> {
            try {
                return GitIgnoreFile.readOrEmpty(directory.isEmpty() ? root : root.resolve(directory), directory);
            } catch (IOException unreadable) {
                // A .gitignore that cannot be read governs nothing — a listing is a scan, not a proof.
                return GitIgnoreFile.parse(directory, "");
            }
        });
    }

    private static String parentDirectory(String name) {
        int slash = name.lastIndexOf('/');
        return slash < 0 ? "" : name.substring(0, slash);
    }

    /** True when a wire name stays under the root — the escape check over the normalized shape. */
    private static boolean insideRoot(Path normalizedRoot, String relative) {
        if (relative == null || relative.isEmpty()) {
            return false;
        }
        return normalizedRoot.resolve(relative).normalize().startsWith(normalizedRoot);
    }

    // ── the fallback scan: only when no daemon can answer, and always warned about ─────────────────────────

    /**
     * The no-daemon fallback: the fs-meta library's own scan — {@code FsMetaScanner.scan} with the options
     * above — the same walk the daemon's scan is, rules and all, so the two name sources cannot drift in
     * what they collect. The scan reads and hashes every file it lists (the format's one expensive
     * operation, and why the daemon comes first); that cost belongs to the warned, rare path, and the
     * daemon path never pays it.
     */
    private static List<String> scanNames(Path root) throws IOException {
        return FsMetaScanner.scan(root, LISTING_SCAN_OPTIONS).stream().map(FsMetaFile::name).toList();
    }

    /**
     * The pattern set as one matcher, read with git's precedence: every pattern is a rule line of one file, so
     * the last matching pattern wins and a {@code !} pattern re-includes. An empty set selects nothing to
     * filter — {@code files(root)} is the face for that.
     */
    private static GitIgnoreFile patternMatcher(String... patterns) {
        if (patterns == null) {
            throw new IllegalArgumentException("patterns cannot be null; call files(root) for no patterns");
        }
        if (patterns.length == 0) {
            return null;
        }
        for (String pattern : patterns) {
            if (pattern == null || pattern.isEmpty()) {
                throw new IllegalArgumentException("pattern cannot be null or empty");
            }
        }
        return GitIgnoreFile.parse("", String.join("\n", patterns));
    }

    private static Path requireDirectory(Path root) {
        if (root == null) {
            throw new IllegalArgumentException("root cannot be null");
        }
        if (!Files.isDirectory(root)) {
            throw new IllegalArgumentException("root is not a directory: " + root);
        }
        return root.toAbsolutePath().normalize();
    }
}
