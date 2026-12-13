package hr.hrg.jcodebuddy.engine.codegen;

/**
 * The coordinated file-access mode a generation pass runs under — the option the engine's pass types
 * ({@link ProjectContext} and {@link CodeContext}) carry, and the joint source facility
 * ({@code SourceStore} in {@code jcodebuddy-generator-core}) acts on.
 *
 * <p>{@link #DISK} is the default and the inert one: every read and write goes to disk exactly as it would
 * without the facility, bit-identical, and none of the caching code runs. {@link #CACHED} is the opt-in: reads
 * are served from the session snapshot and written output is recorded, so the rest of the runtime consumes the
 * producer's bytes instead of re-reading the file. The cache never fails a pass — an anomaly falls that operation
 * back to the disk path and is reported (DEC-041 D7, DEC-055).</p>
 *
 * <p>The enum lives in the engine because the pass types that carry it are published here, and the engine cannot
 * depend on the facility's module — the dependency runs one way only ({@code jcodebuddy-generator-core} depends on
 * {@code jcodebuddy-core}, never the reverse). The facility adopts this type rather than declaring its own, so
 * there is one mode, not two, and the runner's choice reaches the facility through the same enum the pass types
 * carry.</p>
 */
public enum IoMode {

    /** Inert: every read and write is the disk path, bit-identical to the pre-facility behaviour. The default. */
    DISK,

    /** Opt-in: session-scoped read cache plus write-side recording; the cache never fails a pass. */
    CACHED
}