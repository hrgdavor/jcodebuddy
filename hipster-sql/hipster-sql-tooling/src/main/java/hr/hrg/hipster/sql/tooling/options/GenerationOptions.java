package hr.hrg.hipster.sql.tooling.options;

/**
 * The effective options for one entity, after the legacy precedence has been applied.
 *
 * <p>Order, highest first: the entity's {@code @HipsterEntity} annotation, the package's
 * {@code package-info.java} annotation, the CLI/JSON5 config defaults, then the built-in values below.
 * The built-in values are the legacy processor's: {@code genMeta} is <strong>on</strong> and everything
 * else is off, so a bare pass still produces the metadata that makes an entity usable.</p>
 */
public record GenerationOptions(
        boolean genJson,
        boolean genMeta,
        boolean genUpdate,
        boolean genBuilder,
        boolean genVisitor,
        boolean genSql,
        boolean genMongo,
        boolean genAnnotations,
        boolean inspectChange,
        boolean mongoSkipNull,
        boolean mongoUseFieldName,
        String columnMetaClass) {

    /** The runtime base class the generated column metadata extends. */
    public static final String DEFAULT_COLUMN_META_CLASS = "hr.hrg.hipster.entity.ColumnMeta";

    /** The legacy defaults: Meta on, every other optional artifact off. */
    public static final GenerationOptions DEFAULTS = new GenerationOptions(
            false, true, false, false, false, false, false, false, false, false, false,
            DEFAULT_COLUMN_META_CLASS);

    public GenerationOptions {
        if (columnMetaClass == null || columnMetaClass.isBlank()) {
            columnMetaClass = DEFAULT_COLUMN_META_CLASS;
        }
    }

    /** Resolve the three written levels against the built-in defaults. */
    public static GenerationOptions resolve(GenOptions cli, GenOptions packageOptions,
                                            GenOptions typeOptions) {
        GenOptions merged = GenOptions.merge(cli, packageOptions, typeOptions);
        return new GenerationOptions(
                value(merged.genJson(), DEFAULTS.genJson),
                value(merged.genMeta(), DEFAULTS.genMeta),
                value(merged.genUpdate(), DEFAULTS.genUpdate),
                value(merged.genBuilder(), DEFAULTS.genBuilder),
                value(merged.genVisitor(), DEFAULTS.genVisitor),
                value(merged.genSql(), DEFAULTS.genSql),
                value(merged.genMongo(), DEFAULTS.genMongo),
                value(merged.genAnnotations(), DEFAULTS.genAnnotations),
                value(merged.inspectChange(), DEFAULTS.inspectChange),
                value(merged.mongoSkipNull(), DEFAULTS.mongoSkipNull),
                value(merged.mongoUseFieldName(), DEFAULTS.mongoUseFieldName),
                merged.columnMetaClass() == null
                        ? DEFAULTS.columnMetaClass : merged.columnMetaClass());
    }

    /** The simple name of the configured column metadata base class, for generated Java text. */
    public String columnMetaSimpleName() {
        int dot = columnMetaClass.lastIndexOf('.');
        return dot < 0 ? columnMetaClass : columnMetaClass.substring(dot + 1);
    }

    /** Whether the Update artifact is emitted; a Builder needs it even when Update is not asked for. */
    public boolean emitsUpdate() {
        return genUpdate || genBuilder;
    }

    private static boolean value(Boolean written, boolean fallback) {
        return written == null ? fallback : written;
    }
}
