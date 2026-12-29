package hr.hrg.jcodebuddy.watch;

import hr.hrg.fsmeta.FsMetaDaemonClient;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The fs-meta client, adapted to this module's API.
 *
 * <p>{@code hr.hrg:fs-meta} owns the protocol: framing, the subscribe forms, replay refusals, the stage and app-batch
 * frames and the change decoding. This class used to implement all of that a second time, which meant every protocol
 * addition had to be made twice and either copy could drift. Now it only translates:</p>
 *
 * <ul>
 *   <li>the pull-based {@link FsMetaDaemonClient#nextEvent()} into this module's {@link BatchObserver} callback form,
 *       because the watch streams change entries while it reads them;</li>
 *   <li>the artifact's {@link FsMetaDaemonClient.ProtocolException} into this module's {@link ProtocolException}, so a
 *       caller keeps branching on {@link #ERROR_BATCH_TOO_OLD} and {@link #ERROR_BATCH_GAP};</li>
 *   <li>and the replay/settle read this module needs on top.</li>
 * </ul>
 */
public final class FsMetaClient implements AutoCloseable {

    /** The protocol the artifact speaks; re-exported so callers do not reach into another package for it. */
    public static final int PROTOCOL = FsMetaDaemonClient.PROTOCOL;

    /** Subscribe after the daemon's current generation. */
    public static final long LATEST = FsMetaDaemonClient.LATEST;

    public static final int ERROR_PROTOCOL = FsMetaDaemonClient.ERROR_PROTOCOL;
    public static final int ERROR_BATCH_TOO_OLD = FsMetaDaemonClient.ERROR_BATCH_TOO_OLD;
    public static final int ERROR_BATCH_GAP = FsMetaDaemonClient.ERROR_BATCH_GAP;

    public static final int STATE_OFF = FsMetaDaemonClient.STATE_OFF;
    public static final int STATE_ASLEEP = FsMetaDaemonClient.STATE_ASLEEP;
    public static final int STATE_WAKING = FsMetaDaemonClient.STATE_WAKING;
    public static final int STATE_WATCHING = FsMetaDaemonClient.STATE_WATCHING;

    /** {@code CHANGE_ENTRY.flags}: the change bits of a format entry. */
    private static final int CHANGE_ADDED = 0x20;
    private static final int CHANGE_CHANGED = 0x40;
    private static final int CHANGE_DELETED = 0x80;

    private final FsMetaDaemonClient delegate;
    private final Path socket;
    private State lastState;
    private long head;

    private FsMetaClient(FsMetaDaemonClient delegate, Path socket) {
        this.delegate = delegate;
        this.socket = socket;
    }

    public static FsMetaClient connect(Path socket, long fromBatch) throws IOException {
        return new FsMetaClient(FsMetaDaemonClient.connect(socket, fromBatch), socket);
    }

    public static FsMetaClient connect(Path socket, long fromBatch, List<String> includes, List<String> excludes)
            throws IOException {
        return new FsMetaClient(FsMetaDaemonClient.connect(socket, fromBatch, 0L, 0, false,
                List.copyOf(includes), List.copyOf(excludes)), socket);
    }

    public static FsMetaClient connect(Path socket, long fromBatch, int stage, boolean builder, long fromStageBatch,
                                       List<String> includes, List<String> excludes) throws IOException {
        return new FsMetaClient(FsMetaDaemonClient.connect(socket, fromBatch, fromStageBatch, stage, builder,
                List.copyOf(includes), List.copyOf(excludes)), socket);
    }

    public long serverGeneration() {
        return delegate.serverGeneration();
    }

    /** The newest batch the daemon announced; {@code 0} before any {@code STATE}. */
    public long head() {
        return head;
    }

    public State lastState() {
        return lastState;
    }

    /** Whether this adapter can send a keepalive. The artifact's client answers {@code PING} but exposes no sender. */
    public boolean supportsPing() {
        return true;
    }

    public Batch nextBatch() throws IOException {
        return nextBatch(BatchObserver.NONE);
    }

    /**
     * Reads events until one batch ends, reporting its entries to {@code observer} as they arrive.
     *
     * <p>{@code STATE}, {@code GIT_EVENT} and the stage frames carry no change of their own; the state is kept for
     * {@link #lastState()} and the rest is ignored at this level.</p>
     */
    public Batch nextBatch(BatchObserver observer) throws IOException {
        Objects.requireNonNull(observer, "observer");
        List<Change> changes = new ArrayList<>();
        long generation = -1;
        long parent = -1;
        while (true) {
            FsMetaDaemonClient.Event event;
            try {
                event = delegate.nextEvent();
            } catch (FsMetaDaemonClient.ProtocolException refusal) {
                throw new ProtocolException(refusal.code(), refusal.getMessage());
            }
            if (event instanceof FsMetaDaemonClient.BatchStart start) {
                generation = start.generation();
                parent = start.parent();
                observer.startBatch(generation, parent);
            } else if (event instanceof FsMetaDaemonClient.ChangeEvent change) {
                Change converted = change(change);
                changes.add(converted);
                observer.change(converted);
            } else if (event instanceof FsMetaDaemonClient.BatchEnd end) {
                long number = end.generation();
                Batch batch = new Batch(number, generation < 0 ? number - 1 : parent, List.copyOf(changes));
                observer.endBatch(batch);
                return batch;
            } else if (event instanceof FsMetaDaemonClient.StateEvent state) {
                lastState = new State(state.state(), state.reason(), state.idleTimeoutMs(), state.headBatch());
                head = Math.max(head, state.headBatch());
            }
        }
    }

    /**
     * Reads until the daemon is settled and caught up with the generation it announced.
     *
     * <p>This is the subscribe-time replay: a waking root publishes a scan, then the batches that happened while it
     * slept, and the settle point is what tells a caller that no more is coming.</p>
     */
    public Replay replayUntilSettled(long fromBatch) throws IOException {
        List<Batch> batches = new ArrayList<>();
        List<Change> changes = new ArrayList<>();
        boolean settled = false;
        long reached = fromBatch;
        while (true) {
            FsMetaDaemonClient.Event event;
            try {
                event = delegate.nextEvent();
            } catch (FsMetaDaemonClient.ProtocolException refusal) {
                throw new ProtocolException(refusal.code(), refusal.getMessage());
            }
            if (event instanceof FsMetaDaemonClient.BatchStart start) {
                reached = start.generation();
            } else if (event instanceof FsMetaDaemonClient.ChangeEvent change) {
                changes.add(change(change));
            } else if (event instanceof FsMetaDaemonClient.BatchEnd end) {
                reached = Math.max(reached, end.generation());
                batches.add(new Batch(end.generation(), end.generation() - 1, List.copyOf(changes)));
                changes.clear();
            } else if (event instanceof FsMetaDaemonClient.StateEvent state) {
                lastState = new State(state.state(), state.reason(), state.idleTimeoutMs(), state.headBatch());
                head = Math.max(head, state.headBatch());
                if (state.settled()) {
                    settled = true;
                }
            }
            if (settled && reached >= head) {
                return new Replay(reached, List.copyOf(batches), List.of());
            }
        }
    }

    /** No-op while the artifact's client exposes no way to send {@code PING}; it does answer one. */
    /** Sends a keepalive ({@code PING}); the daemon answers {@code PONG}. */
    public void ping() throws IOException {
        delegate.ping();
    }

    public void buildStarted(long generation) throws IOException {
        delegate.sendBuildStarted(generation);
    }

    public void buildDone(long generation, int status) throws IOException {
        delegate.sendBuildDone(generation, status);
    }

    public void appBatchStart(long batchId, int stage) throws IOException {
        delegate.sendAppBatchStart(batchId, stage, 0L);
    }

    public void appBatchStart(long batchId, int stage, boolean withHashes) throws IOException {
        delegate.sendAppBatchStart(batchId, stage, 0L, withHashes ? FsMetaDaemonClient.APP_FLAG_HASHES : 0);
    }

    public void appBatchFile(long batchId, boolean delete, String relativeName) throws IOException {
        delegate.sendAppBatchFile(batchId, relativeName,
                delete ? FsMetaDaemonClient.APP_CHANGE_DELETE : FsMetaDaemonClient.APP_CHANGE_UPSERT);
    }

    public void appBatchFileWithIdentity(long batchId, String relativeName, long contentHash, long size,
                                         long mtimeNs) throws IOException {
        delegate.sendAppBatchFileWithIdentity(batchId, relativeName, FsMetaDaemonClient.APP_CHANGE_UPSERT,
                contentHash, size, mtimeNs);
    }

    public void appBatchEnd(long batchId, int status) throws IOException {
        delegate.sendAppBatchEnd(batchId, status);
    }

    @Override
    public void close() throws IOException {
        delegate.close();
    }

    /** The socket this connection is for. */
    public Path socket() {
        return socket;
    }

    private static Change change(FsMetaDaemonClient.ChangeEvent change) throws IOException {
        int changeBits = change.flags() & (CHANGE_ADDED | CHANGE_CHANGED | CHANGE_DELETED);
        if (Integer.bitCount(changeBits) != 1) {
            throw new IOException("fs-meta: CHANGE_ENTRY must carry exactly one change bit (flags 0x"
                    + Integer.toHexString(change.flags()) + ")");
        }
        Kind kind;
        if ((changeBits & CHANGE_ADDED) != 0) {
            kind = Kind.ADDED;
        } else if ((changeBits & CHANGE_CHANGED) != 0) {
            kind = Kind.CHANGED;
        } else {
            kind = Kind.DELETED;
        }
        return new Change(change.name(), kind);
    }

    /** Called as change entries arrive, before the batch is complete. */
    public interface BatchObserver {
        BatchObserver NONE = new BatchObserver() {
        };

        default void startBatch(long number, long parent) {
        }

        default void change(Change change) {
        }

        default void endBatch(Batch batch) {
        }
    }

    /** One committed batch. */
    public record Batch(long number, long parent, List<Change> changes) {
        public Batch {
            changes = List.copyOf(changes);
        }
    }

    /** The root's state as the daemon last announced it. */
    public record State(int code, int reason, long idleTimeoutMs, long headBatch) {
        public boolean waking() {
            return code == STATE_WAKING;
        }

        public boolean settled() {
            return code == STATE_WATCHING;
        }
    }

    /** A replay read up to the settle point. */
    public record Replay(long head, List<Batch> batches, List<Change> changes) {
        public Replay {
            batches = List.copyOf(batches);
            changes = List.copyOf(changes);
        }
    }

    /** One changed or deleted path. */
    public record Change(String name, Kind kind) {
    }

    public enum Kind {
        ADDED,
        CHANGED,
        DELETED
    }

    /** An {@code ERROR} frame, with the protocol's numeric code kept so callers branch on the number. */
    public static final class ProtocolException extends IOException {

        private final int code;

        public ProtocolException(int code, String message) {
            super(message);
            this.code = code;
        }

        public int code() {
            return code;
        }

        /**
         * The newest batch the refusal names, or {@code -1}.
         *
         * <p>A no-op pass can advance the generation without publishing a batch, so a resume at that generation is
         * refused with a message naming the newest batch; resuming there is the only valid retry.</p>
         */
        public long newestBatch() {
            java.util.regex.Matcher matcher = java.util.regex.Pattern
                    .compile("(?:newest batch|ends at)\\s+(\\d+)")
                    .matcher(String.valueOf(getMessage()));
            return matcher.find() ? Long.parseLong(matcher.group(1)) : -1;
        }

        /** Whether this refusal means the caller may have missed changes and must do a full read. */
        public boolean needsFullRead() {
            return code == ERROR_BATCH_TOO_OLD || code == ERROR_BATCH_GAP;
        }
    }
}
