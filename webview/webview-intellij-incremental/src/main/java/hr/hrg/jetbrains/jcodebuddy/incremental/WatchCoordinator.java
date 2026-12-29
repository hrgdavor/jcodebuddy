package hr.hrg.jetbrains.jcodebuddy.incremental;

import com.intellij.notification.NotificationType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.vfs.LocalFileSystem;
import hr.hrg.jcodebuddy.watch.FsMetaClient;
import hr.hrg.jcodebuddy.watch.FsMetaDaemonDiscovery;
import hr.hrg.jcodebuddy.watch.FsMetaDaemonWatch;
import hr.hrg.jcodebuddy.watch.PathFilter;
import hr.hrg.jcodebuddy.watch.WatchBatch;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Owns the fs-meta subscription lifecycle for one project: daemon discovery, subscribe, pause, retry,
 * health, the batch marker and the VFS-refresh bridge.
 *
 * <p>Extracted from {@link IncrementalBuildService}. The service keeps the compile loop; this class keeps
 * everything between the daemon's socket and the loop's worker thread. One stream per daemon root is shared
 * with the VFS watcher ({@link FsMetaVfsWatcher}), so batches reach every consumer and the daemon sees one
 * client, not two. The subscription can be paused independently of the compile loop — that is what lets an
 * external Maven run rewrite sources without this loop compiling them as they appear — and the marker names
 * the last applied generation, so <b>Start Watch</b> replays everything the daemon recorded during the pause.</p>
 *
 * <p>Threading: the lifecycle runs on the service's single worker thread under {@link #watchLock}; the health
 * and retry schedulers are daemon threads that hand work to the worker; batches are delivered on the reader
 * thread and re-submitted to the worker.</p>
 */
final class WatchCoordinator {

    private static final com.intellij.openapi.diagnostic.Logger LOG =
            com.intellij.openapi.diagnostic.Logger.getInstance(WatchCoordinator.class);
    /** The subscriptions that are running, by daemon root, so another component can join one instead of opening its own. */
    private static final Map<Path, WatchCoordinator> ACTIVE = new ConcurrentHashMap<>();

    private final IncrementalBuildService service;
    private volatile FsMetaDaemonWatch watch;
    /** Serialises the subscription lifecycle: creating, replacing and closing a watch cannot interleave. */
    private final Object watchLock = new Object();
    private volatile Path daemonRoot;
    private volatile Path daemonSocket;
    /** Set by <b>Stop Watch</b>: no subscription is opened and no new batch is read until <b>Start Watch</b>. */
    private final AtomicBoolean watchPaused = new AtomicBoolean();
    private final AtomicBoolean pausedSkipLogged = new AtomicBoolean();
    private final AtomicBoolean watchRetryPending = new AtomicBoolean();
    private final AtomicInteger watchRetrySeconds = new AtomicInteger(2);
    private final AtomicBoolean watchFailureNotified = new AtomicBoolean();
    private final AtomicBoolean fsMetaSetupNotified = new AtomicBoolean();
    /** Watches the subscription itself: a dead reader is restarted, and every reconnect is logged. */
    private final ScheduledExecutorService watchHealth = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "jcodebuddy-fsmeta-health");
        thread.setDaemon(true);
        return thread;
    });
    private long seenReconnects;
    private final ScheduledExecutorService watchRetry = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "jcodebuddy-fsmeta-retry");
        thread.setDaemon(true);
        return thread;
    });

    /**
     * Batches are delivered to these as they arrive, on the reader thread, so a consumer must be quick.
     *
     * <p>The VFS watcher is one: it used to open its own socket to the same daemon, which made one IDE look like two
     * clients. There is one stream per daemon root and every consumer reads it.</p>
     */
    private final List<Consumer<WatchBatch>> batchConsumers = new CopyOnWriteArrayList<>();
    private volatile long lastAppliedBatch = -1;
    private volatile BatchStateStore batchState;

    WatchCoordinator(IncrementalBuildService service) {
        this.service = service;
    }

    IncrementalBuildService service() {
        return service;
    }

    /** The running subscription for a daemon root, or {@code null} when this project is not subscribed. */
    static WatchCoordinator activeFor(Path daemonRoot) {
        WatchCoordinator coordinator = ACTIVE.get(daemonRoot);
        return coordinator != null && coordinator.isSubscribed() ? coordinator : null;
    }

    // ---------------------------------------------------------------- lifecycle hooks the service calls

    void scheduleHealth() {
        watchHealth.scheduleWithFixedDelay(this::checkWatchHealth, 20, 20, TimeUnit.SECONDS);
    }

    void initBatchState() {
        batchState = new BatchStateStore(service.projectRoot);
    }

    void clearBatchState() {
        batchState = null;
    }

    /** A pause is a property of the running loop: re-enabling the project setting must watch again. */
    void resetPauseState() {
        watchPaused.set(false);
        pausedSkipLogged.set(false);
    }

    void shutdown() {
        watchRetry.shutdownNow();
        watchHealth.shutdownNow();
        stopWatch();
    }

    // ---------------------------------------------------------------- state the service reads

    boolean isPaused() {
        return watchPaused.get();
    }

    /** {@code true} when this call is the first skip after a pause, so the log line is printed once. */
    boolean logPausedSkipOnce() {
        return pausedSkipLogged.compareAndSet(false, true);
    }

    boolean markPaused() {
        return watchPaused.compareAndSet(false, true);
    }

    boolean markResumed() {
        return watchPaused.compareAndSet(true, false);
    }

    void resetSkipLog() {
        pausedSkipLogged.set(false);
    }

    /** The last fs-meta batch a compile was applied for, or {@code -1} before the first one. */
    long appliedBatch() {
        return lastAppliedBatch;
    }

    FsMetaDaemonWatch currentWatch() {
        return watch;
    }

    /**
     * The fs-meta subscription state, as a consumer renders it: {@code stopped}, {@code paused},
     * {@code not-attached}, {@code disconnected} or {@code watching}.
     */
    String watchState() {
        if (!service.isStarted()) {
            return "stopped";
        }
        if (watchPaused.get()) {
            return "paused";
        }
        FsMetaDaemonWatch current = watch;
        if (current == null) {
            return "not-attached";
        }
        return current.isRunning() ? "watching" : "disconnected";
    }

    /** Whether a live subscription exists right now. */
    boolean isSubscribed() {
        FsMetaDaemonWatch current = watch;
        return current != null && current.isRunning();
    }

    /** The daemon root the last subscription used, or {@code null}. */
    Path daemonRoot() {
        return daemonRoot;
    }

    /** The fs-meta socket the last subscription used, or {@code null}. */
    Path daemonSocket() {
        return daemonSocket;
    }

    void setDaemon(Path root, Path socket) {
        daemonRoot = root;
        daemonSocket = socket;
    }

    void addBatchConsumer(Consumer<WatchBatch> consumer) {
        batchConsumers.add(consumer);
    }

    void removeBatchConsumer(Consumer<WatchBatch> consumer) {
        batchConsumers.remove(consumer);
    }

    // ---------------------------------------------------------------- the batch marker

    long headFromDaemon() {
        return daemonSocket == null ? -1 : queryHead(daemonSocket);
    }

    /** A marker is only trusted when the compiler outputs have not been cleaned away. */
    void saveMarker(long batch) {
        if (batch < 0 || batchState == null || daemonRoot == null) {
            return;
        }
        try {
            batchState.save(batch, daemonRoot.toString(), service.sourceSignature);
            lastAppliedBatch = batch;
            service.log("Saved fs-meta batch marker " + batch + " -> " + batchState.file());
        } catch (IOException failed) {
            LOG.warn("Cannot save fs-meta batch marker " + batchState.file(), failed);
            service.log("Cannot save fs-meta batch marker: " + failed);
        }
    }

    /** The marker a finished build leaves: the daemon head when it answers, the subscription's position otherwise. */
    void saveMarkerFromDaemon() {
        long head = headFromDaemon();
        FsMetaDaemonWatch currentWatch = watch;
        saveMarker(head >= 0 ? head
                : currentWatch == null ? -1 : currentWatch.lastAppliedBatch());
    }

    // ---------------------------------------------------------------- subscription lifecycle

    void startWatch() {
        synchronized (watchLock) {
            startWatchLocked();
        }
    }

    private void startWatchLocked() {
        FsMetaDaemonWatch existing = watch;
        if (existing != null && existing.isRunning()) {
            // A duplicate start would open a second socket that nothing closes; one subscription per project.
            service.log("fs-meta is already subscribed; ignoring a duplicate start");
            return;
        }
        if (watchPaused.get()) {
            service.log("Watch is paused; fs-meta is not subscribed. Press Start Watch to resume");
            return;
        }
        FsMetaDaemonDiscovery.Attach attach = discover();
        if (attach == null || !attach.attached()) {
            scheduleWatchRetry();
            return;
        }
        startWatch(attach, lastAppliedBatch >= 0 ? lastAppliedBatch : FsMetaClient.LATEST);
    }

    void startWatch(FsMetaDaemonDiscovery.Attach attach, long fromBatch) {
        synchronized (watchLock) {
            startWatchAttached(attach, fromBatch);
        }
    }

    /** Subscribes from the given generation, or from the daemon head when that generation is unknown. */
    void startWatchAtHead(FsMetaDaemonDiscovery.Attach attach, long head) {
        startWatch(attach, head >= 0 ? head : FsMetaClient.LATEST);
    }

    private void startWatchAttached(FsMetaDaemonDiscovery.Attach attach, long fromBatch) {
        stopWatch();
        if (watchPaused.get()) {
            // Stop Watch must also survive a subscription attempt that a startup, a roots refresh or an
            // automatic retry happens to make after the user paused.
            service.log("Watch is paused; fs-meta is not subscribed. Press Start Watch to resume");
            return;
        }
        if (!service.isStarted() || attach == null || !attach.attached()) {
            return;
        }
        daemonRoot = attach.location().root();
        daemonSocket = attach.location().socket();
        PathFilter filter = filterFor(daemonRoot);
        service.log("fs-meta daemon root: " + daemonRoot);
        service.log("fs-meta socket: " + attach.location().socket());
        service.log("fs-meta filter: " + filter);
        service.log("Subscribing to fs-meta from batch " + fromBatch);
        // The reader reports a batch on its own thread, and it keeps reading ahead while the worker compiles.
        // This holder lets the listener read the generation of the subscription it belongs to, even when the
        // service has already replaced the field with a newer one.
        FsMetaDaemonWatch[] reader = new FsMetaDaemonWatch[1];
        watch = new FsMetaDaemonWatch(filter, attach.location().socket(), fromBatch, batch -> {
            for (Consumer<WatchBatch> consumer : batchConsumers) {
                try {
                    consumer.accept(batch);
                } catch (RuntimeException failed) {
                    service.log("A batch consumer failed: " + failed);
                }
            }
            FsMetaDaemonWatch subscription = reader[0];
            long generation = subscription == null ? -1 : subscription.lastAppliedBatch();
            ExecutorService current = service.worker();
            if (current != null) {
                current.submit(() -> service.applyBatch(batch, generation));
            }
        });
        reader[0] = watch;
        try {
            watch.start();
            seenReconnects = 0;
            watchFailureNotified.set(false);
            fsMetaSetupNotified.set(false);
            watchRetrySeconds.set(2);
            long subscribedAt = watch.lastAppliedBatch();
            if (daemonRoot != null) {
                ACTIVE.put(daemonRoot, this);
                // The platform's file watcher starts before the project; it hands its own socket over so the daemon
                // sees one client, not two.
                FsMetaVfsWatcher.adoptSharedSubscription(daemonRoot);
            }
            lastAppliedBatch = subscribedAt;
            saveMarker(subscribedAt);
            service.log("Subscribed to fs-meta at generation " + subscribedAt);
        } catch (IOException failed) {
            LOG.warn("Cannot start the fs-meta subscription; will rediscover and retry", failed);
            service.log("fs-meta subscription failed: " + failed + "; retrying in "
                    + watchRetrySeconds.get() + "s");
            FsMetaDaemonWatch failedWatch = watch;
            watch = null;
            if (failedWatch != null) {
                failedWatch.stop();
            }
            if (watchFailureNotified.compareAndSet(false, true)) {
                service.notify("Cannot start the fs-meta subscription: " + failed
                        + ". The plugin will keep retrying; use Reconnect fs-meta to force a rediscovery.",
                        NotificationType.WARNING);
            }
            scheduleWatchRetry();
        }
    }

    void stopWatch() {
        synchronized (watchLock) {
            FsMetaDaemonWatch current = watch;
            watch = null;
            Path root = daemonRoot;
            if (root != null) {
                ACTIVE.remove(root, this);
            }
            if (current != null) {
                current.stop();
            }
        }
    }

    private void scheduleWatchRetry() {
        if (watchPaused.get() || !service.isStarted() || !watchRetryPending.compareAndSet(false, true)) {
            return;
        }
        int delay = watchRetrySeconds.get();
        watchRetry.schedule(() -> {
            watchRetryPending.set(false);
            ExecutorService current = service.worker();
            if (watchPaused.get() || !service.isStarted() || current == null) {
                return;
            }
            current.submit(() -> {
                if (watchPaused.get() || (watch != null && watch.isRunning())) {
                    return;
                }
                watchRetrySeconds.set(Math.min(30, Math.max(2, watchRetrySeconds.get() * 2)));
                startWatch();
            });
        }, delay, TimeUnit.SECONDS);
    }

    /**
     * Keeps the subscription alive: reports a reader that stopped, logs each reconnect, and restarts the watch.
     *
     * <p>The daemon can go away for reasons the caller did not choose — an upgrade, a restart, a root that sleeps and
     * wakes. The client's own reconnect covers a connection that drops while the process is up; this covers the reader
     * thread itself ending, which otherwise left the tool silently disconnected from the daemon's point of view.</p>
     */
    private void checkWatchHealth() {
        if (!service.isStarted() || watchPaused.get()) {
            return;
        }
        FsMetaDaemonWatch current = watch;
        if (current == null) {
            scheduleWatchRetry();
            return;
        }
        long reconnects = current.reconnects();
        if (reconnects != seenReconnects) {
            service.log("fs-meta subscription reconnected (" + reconnects + " time(s) since start)");
            seenReconnects = reconnects;
        }
        if (!current.isRunning()) {
            String reason = current.lastError().isEmpty() ? "no error reported" : current.lastError();
            service.log("fs-meta subscription stopped (" + reason + "); resubscribing");
            ExecutorService currentWorker = service.worker();
            if (currentWorker != null) {
                // On the worker, under the same lock every other lifecycle change takes.
                currentWorker.submit(() -> {
                    synchronized (watchLock) {
                        if (watch == current) {
                            stopWatch();
                        }
                        if (!watchPaused.get() && service.isStarted()) {
                            startWatchLocked();
                        }
                    }
                });
            }
            return;
        }
        // The reader can fall back to the head after a replay refusal; the marker must follow it, or the next restart
        // asks for a batch the daemon has already rotated away and the refusal repeats.
        long applied = current.lastAppliedBatch();
        if (applied > lastAppliedBatch) {
            lastAppliedBatch = applied;
            saveMarker(applied);
        }
    }

    FsMetaDaemonDiscovery.Attach discover() {
        try {
            FsMetaDaemonDiscovery.Attach attach = FsMetaDaemonDiscovery.discoverAncestor(service.projectRoot);
            if (attach == null || !attach.attached()) {
                logFsMetaSetup(attach);
            }
            return attach;
        } catch (RuntimeException failed) {
            LOG.error("Cannot find the fs-meta daemon", failed);
            logFsMetaSetup(null, "daemon discovery failed: " + failed);
            return null;
        }
    }

    /**
     * Prints the exact commands needed when no daemon serves this project. The discovery problem distinguishes a
     * missing daemon from a daemon that is running but has no record for this root.
     */
    private void logFsMetaSetup(FsMetaDaemonDiscovery.Attach attach) {
        logFsMetaSetup(attach, attach == null ? "" : attach.problem());
    }

    private void logFsMetaSetup(FsMetaDaemonDiscovery.Attach attach, String problem) {
        String detail = problem == null || problem.isBlank()
                ? "no daemon serves this project" : problem;
        if (!fsMetaSetupNotified.compareAndSet(false, true)) {
            service.log("fs-meta still not attached: " + detail);
            return;
        }
        service.log("fs-meta is not attached: " + detail);
        service.log("Command 1 (start the daemon): fsmeta daemon start");
        boolean rootMissing = attach == null
                || problem == null
                || problem.contains("no fsmeta root list")
                || problem.contains("has no record for");
        if (rootMissing) {
            service.log("Command 2 (add this project root if it is not tracked): fsmeta root add \""
                    + service.projectRoot + "\" --mode always --idle 0 --tick 25");
        } else {
            service.log("Command 2 (root is already registered; no root add needed): "
                    + "the daemon is not running, or its socket is stale");
        }
        service.log("Then click Reconnect fs-meta. The hash-based compile still runs without a watcher.");
        service.notify("fs-meta is not serving this project. Run `fsmeta daemon start`."
                + (rootMissing
                        ? " If the root is not tracked, run `fsmeta root add \"" + service.projectRoot
                                + "\" --mode always --idle 0 --tick 25`."
                        : " This root is already registered; the daemon/socket is not live.")
                + " Then click Reconnect fs-meta.", NotificationType.WARNING);
    }

    long queryHead(Path socket) {
        try (FsMetaClient client = FsMetaClient.connect(socket, FsMetaClient.LATEST)) {
            return client.serverGeneration();
        } catch (Exception failed) {
            service.log("Could not read fs-meta head: " + failed);
            return -1;
        }
    }

    private PathFilter filterFor(Path daemonRoot) {
        List<String> includes = new ArrayList<>();
        List<Path> uncovered = new ArrayList<>();
        for (IncrementalBuildService.SourceRoot sourceRoot : service.sourceRoots) {
            if (!sourceRoot.root().startsWith(daemonRoot)) {
                // The compiler attaches one root (the project root). A source root outside it is not a second
                // subscription, so say what the watch cannot see instead of silently dropping it. Per-root
                // subscriptions are the alternative; see doc/architecture/fs-meta-roots.md.
                uncovered.add(sourceRoot.root());
                continue;
            }
            String relative = daemonRoot.relativize(sourceRoot.root()).toString().replace('\\', '/');
            includes.add(relative.isEmpty() ? "**" : relative + "/**");
        }
        if (!uncovered.isEmpty()) {
            service.log("fs-meta root " + daemonRoot + " does not cover source root(s) " + uncovered
                    + "; the watch cannot deliver their changes. Register one root for the project, or a root"
                    + " that contains every source root (per-module roots need one subscription each).");
        }
        if (includes.isEmpty()) {
            includes.add("**");
        }
        // `target/` is NOT excluded: several source roots live under it (target/generated-sources/annotations), and a
        // blanket target exclusion meant Maven-regenerated sources were never delivered — they only appeared after a
        // manual Rebuild All. Non-source output is filtered where it belongs: apply() ignores every file that is not
        // under a source root.
        // One stream per daemon root is shared with the VFS watcher, so it must carry resource changes as well; the
        // compiler ignores every path that is not under a source root.
        return PathFilter.of(List.of(), List.of("**/out/**", "**/.jcodebuddy/**"));
    }

    // ---------------------------------------------------------------- the VFS-refresh bridge

    /**
     * Asks IntelliJ's own VFS to refresh the paths of a batch.
     *
     * <p>Granular by construction: the set is exactly this batch's changed and deleted paths, filtered to the
     * project, and the refresh is non-recursive — no source root, directory or project-wide refresh. One default
     * call refreshes each file in the set. With the native VFS watcher disabled
     * ({@code -Didea.filewatcher.disabled=true}) the plugin's {@link FsMetaVfsWatcher} is the only bridge, and it
     * reports through the file-watcher sink; this is the compiler-side safety net for the same batch, so a file
     * created by a generator or Maven, or a source root the VFS bridge did not register, appears in the editor
     * and the project view without a manual "Reload from Disk".</p>
     */
    void requestVfsRefresh(WatchBatch batch) {
        if (!Boolean.getBoolean("idea.filewatcher.disabled") || daemonRoot == null || service.projectRoot == null) {
            return;
        }
        Set<File> files = new LinkedHashSet<>();
        for (String name : batch.changed()) {
            addForRefresh(files, name, false);
        }
        for (String name : batch.deleted()) {
            addForRefresh(files, name, true);
        }
        if (files.isEmpty()) {
            return;
        }
        ApplicationManager.getApplication().invokeLater(() -> {
            LocalFileSystem fileSystem = LocalFileSystem.getInstance();
            Set<File> refresh = new LinkedHashSet<>(files);
            for (File file : files) {
                // A new file is not a VFS child yet; refreshing only the file can leave the parent's children
                // list stale. The parent refresh is non-recursive and stays inside the project. Deleted paths
                // already contributed their parent above.
                if (fileSystem.findFileByNioFile(file.toPath()) == null) {
                    addParent(refresh, file);
                }
            }
            fileSystem.refreshIoFiles(refresh, true, false, null);
        });
    }

    /** Adds one daemon-relative batch path, when it belongs to this project, to the refresh set. */
    private void addForRefresh(Set<File> files, String name, boolean deleted) {
        Path path = daemonRoot.resolve(name).toAbsolutePath().normalize();
        if (!path.startsWith(service.projectRoot)) {
            return;
        }
        File file = path.toFile();
        files.add(file);
        if (deleted) {
            addParent(files, file);
        }
    }

    /** The file's parent, when it is still inside the project; a new/deleted child needs its parent refreshed. */
    private void addParent(Set<File> files, File file) {
        File parent = file.getParentFile();
        if (parent != null && parent.toPath().startsWith(service.projectRoot)) {
            files.add(parent);
        }
    }
}