package hr.hrg.jetbrains.jcodebuddy.incremental;

import hr.hrg.jcodebuddy.compile.EcjIncrementalCompiler;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Per-stage wall time of one changed-only compile pass, for the single breakdown line a one-file edit logs.
 *
 * <p>The line answers the question the latency plan is built on: where does the time between "fs-meta delivered
 * the change" and "class written" actually live? Every stage the plan names is accumulated here — {@code
 * changeSet}, {@code outputIncomplete}, {@code compilerLookup}, {@code postCompile}, the ECJ phases, {@code
 * publish}, {@code saveHashes}, {@code memoryReport}, {@code refreshHighlighting}, {@code rememberPass} and
 * {@code log} — and whatever wall time no stage claims is reported as {@code other}, so the stages always tile
 * {@code passMs} instead of quietly dropping the remainder.</p>
 *
 * <p>The last three stages came from round 2 of the latency plan (plan/latency-investigation.md, thread A),
 * which named the unattributed {@code other} residual's suspects down to the line: {@code postCompile} is the
 * post-compile bookkeeping inside the root loop ({@code rememberHashes} + {@code clearProjectViewProblems}),
 * {@code memoryReport} is the {@code logCompilerMemory} diagnostic whose {@code memoryStats()} walks the whole
 * JAR index, and {@code rememberPass} is the in-memory pass snapshot. Note the plan's fourth suspect — the
 * batch-marker write — turned out to stand OUTSIDE the measured window: the marker is saved by the caller
 * after {@code apply()} returns, past the Change-to-disk line.</p>
 *
 * <p>The ECJ split is the compiler's own: {@link EcjIncrementalCompiler.PhaseTimings} carries ECJ's
 * parse/resolve/analyse/generate milliseconds and {@link EcjIncrementalCompiler.IoStats#writeClassNanos()} the
 * class-write time, both read from the compiler after each {@code compileRoot} call. The {@code ecj} stage itself
 * is the pass's measured wall time around the compile calls, so a phase split that does not add up to it is
 * visible, not hidden.</p>
 *
 * <p>All numbers are {@code System.nanoTime()} deltas on the worker thread that ran the pass, printed in
 * milliseconds with two decimals; ECJ's own phase values are its whole-millisecond deltas and print as-is.
 * Extraction: plan/plan.md Phase 0 (T1).</p>
 */
final class PassBreakdown {

    static final String CHANGE_SET = "changeSet";
    static final String OUTPUT_INCOMPLETE = "outputIncomplete";
    static final String COMPILER_LOOKUP = "compilerLookup";
    static final String POST_COMPILE = "postCompile";
    static final String PUBLISH = "publish";
    static final String SAVE_HASHES = "saveHashes";
    static final String REMEMBER_STAMPS = "rememberStamps";
    static final String REPORT_PROBLEMS = "reportProblems";
    static final String MEMORY_REPORT = "memoryReport";
    static final String REFRESH_HIGHLIGHTING = "refreshHighlighting";
    static final String REMEMBER_PASS = "rememberPass";
    static final String LOG = "log";

    /** The stage order the breakdown line prints, ECJ excluded (it prints its own split inline). */
    private static final String[] STAGE_ORDER = {
            CHANGE_SET, OUTPUT_INCOMPLETE, COMPILER_LOOKUP, POST_COMPILE,
    };
    private static final String[] TAIL_STAGES = {
            PUBLISH, SAVE_HASHES, REMEMBER_STAMPS, REPORT_PROBLEMS, MEMORY_REPORT,
            REFRESH_HIGHLIGHTING, REMEMBER_PASS, LOG,
    };

    private final String label;
    private final long startNanos = System.nanoTime();
    private final Map<String, Long> stages = new LinkedHashMap<>();
    private long ecjNanos;
    private long parseMs;
    private long resolveMs;
    private long analyzeMs;
    private long generateMs;
    private long writeNanos;
    private int compiles;

    private PassBreakdown(String label) {
        this.label = label;
    }

    /** Starts one pass's breakdown; {@code label} names the entry path on the line (e.g. {@code "hash-driven startup"}). */
    static PassBreakdown start(String label) {
        return new PassBreakdown(label);
    }

    /** Adds wall time to a stage; several calls to the same stage (one per root, one per log line) accumulate. */
    void add(String stage, long nanos) {
        stages.merge(stage, nanos, Long::sum);
    }

    /**
     * Runs {@code work} and adds its wall time to {@code stage}, net of any {@link #LOG} time the work itself
     * charged: {@code log()} self-charges through the {@code passTiming} ThreadLocal, so a stage wrapping a
     * logging call would otherwise count the same nanos twice — once in the stage, once in {@code LOG} — and
     * the tiling of {@code other} would drift. The net is never negative.
     */
    void measure(String stage, Runnable work) {
        long logBefore = stages.getOrDefault(LOG, 0L);
        long startedAt = System.nanoTime();
        try {
            work.run();
        } finally {
            long wall = System.nanoTime() - startedAt;
            long logInside = stages.getOrDefault(LOG, 0L) - logBefore;
            stages.merge(stage, Math.max(0L, wall - logInside), Long::sum);
        }
    }

    /**
     * Records one ECJ compile of the pass: the pass's own wall time around the compile call, plus the
     * compiler's phase split and class-write time from its last call.
     */
    void recordCompile(long wallNanos, EcjIncrementalCompiler.PhaseTimings phases, EcjIncrementalCompiler.IoStats io) {
        ecjNanos += wallNanos;
        parseMs += phases.parseMs();
        resolveMs += phases.resolveMs();
        analyzeMs += phases.analyzeMs();
        generateMs += phases.generateMs();
        writeNanos += io.writeClassNanos();
        compiles++;
    }

    /** Wall time from {@link #start} to now; the value {@code passMs} on the line prints. */
    long elapsedNanos() {
        return System.nanoTime() - startNanos;
    }

    /** The number of ECJ compiles this pass recorded. */
    int compiles() {
        return compiles;
    }

    /** Sum of every attributed stage, ECJ included; {@code passMs} minus this is the {@code other} remainder. */
    long attributedNanos() {
        long attributed = ecjNanos;
        for (Long nanos : stages.values()) {
            attributed += nanos;
        }
        return attributed;
    }

    /**
     * The one breakdown line: {@code passMs} followed by every stage the plan names, ECJ's phase split inline,
     * and the unattributed remainder. Stages that never ran print as zero — a zero is a finding (the per-pass
     * tree walk did not run), not an omission.
     */
    String line(long passNanos) {
        StringBuilder text = new StringBuilder();
        text.append("Pass breakdown (").append(label).append(", ").append(compiles)
                .append(" ECJ compile(s)): passMs=").append(ms(passNanos));
        for (String stage : STAGE_ORDER) {
            appendStage(text, stage);
        }
        text.append(" + ecj=").append(ms(ecjNanos)).append("(parse=").append(parseMs)
                .append(",resolve=").append(resolveMs)
                .append(",analyse=").append(analyzeMs)
                .append(",gen=").append(generateMs)
                .append(",write=").append(ms(writeNanos)).append(")");
        for (String stage : TAIL_STAGES) {
            appendStage(text, stage);
        }
        long other = Math.max(0L, passNanos - attributedNanos());
        text.append(" + other=").append(ms(other));
        return text.toString();
    }

    private void appendStage(StringBuilder text, String stage) {
        text.append(" + ").append(stage).append("=").append(ms(stages.getOrDefault(stage, 0L)));
    }

    /** Milliseconds with two decimals, locale-independent so a dot stays a dot on every machine. */
    private static String ms(long nanos) {
        return String.format(Locale.ROOT, "%.2f", nanos / 1_000_000.0);
    }
}
