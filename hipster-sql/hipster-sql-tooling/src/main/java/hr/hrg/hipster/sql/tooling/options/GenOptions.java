package hr.hrg.hipster.sql.tooling.options;

import hr.hrg.hipster.sql.tooling.model.AnnotationModel;

import java.util.List;

/**
 * The written generation options, before precedence is applied.
 *
 * <p>A {@code null} field means <em>not written here</em> and therefore inherits from the next lower
 * level. That is the legacy {@code BooleanEnum.DEFAULT} contract: entity annotation, then
 * {@code package-info}, then the CLI/config defaults, then the built-in default. Keeping the three
 * levels separate is what makes the precedence testable instead of an accident of mutation order (the
 * old processor assigned the package level into a static field, and one entity's options leaked into
 * the next).</p>
 *
 * <p>{@code columnMetaClass} is not part of {@code @HipsterEntity}; it is a config/CLI setting and is
 * carried here so one value type describes every level.</p>
 */
public record GenOptions(
        Boolean genJson,
        Boolean genMeta,
        Boolean genUpdate,
        Boolean genBuilder,
        Boolean genVisitor,
        Boolean genSql,
        Boolean genMongo,
        Boolean genAnnotations,
        Boolean inspectChange,
        Boolean mongoSkipNull,
        Boolean mongoUseFieldName,
        String columnMetaClass) {

    /** No value written at this level. */
    public static final GenOptions NONE = new GenOptions(
            null, null, null, null, null, null, null, null, null, null, null, null);

    public GenOptions {
        columnMetaClass = columnMetaClass == null || columnMetaClass.isBlank()
                ? null : columnMetaClass.trim();
    }

    /** The options written on a {@code @HipsterEntity} annotation, or {@link #NONE}. */
    public static GenOptions fromAnnotation(AnnotationModel annotation) {
        if (annotation == null) {
            return NONE;
        }
        return new GenOptions(
                enumArg(annotation, "genJson"),
                enumArg(annotation, "genMeta"),
                enumArg(annotation, "genUpdate"),
                enumArg(annotation, "genBuilder"),
                enumArg(annotation, "genVisitor"),
                enumArg(annotation, "genSql"),
                enumArg(annotation, "genMongo"),
                enumArg(annotation, "genAnnotations"),
                enumArg(annotation, "inspectChange"),
                enumArg(annotation, "mongoSkipNull"),
                enumArg(annotation, "mongoUseFieldName"),
                null);
    }

    /**
     * This level with {@code higher} applied on top: a value written in {@code higher} wins, a
     * {@code null} there keeps this level's value. The result is the merged view of two adjacent
     * precedence levels.
     */
    public GenOptions overlay(GenOptions higher) {
        if (higher == null) {
            return this;
        }
        return new GenOptions(
                first(higher.genJson, genJson),
                first(higher.genMeta, genMeta),
                first(higher.genUpdate, genUpdate),
                first(higher.genBuilder, genBuilder),
                first(higher.genVisitor, genVisitor),
                first(higher.genSql, genSql),
                first(higher.genMongo, genMongo),
                first(higher.genAnnotations, genAnnotations),
                first(higher.inspectChange, inspectChange),
                first(higher.mongoSkipNull, mongoSkipNull),
                first(higher.mongoUseFieldName, mongoUseFieldName),
                higher.columnMetaClass == null ? columnMetaClass : higher.columnMetaClass);
    }

    /** The three precedence levels merged into one view; later arguments win. */
    public static GenOptions merge(GenOptions cli, GenOptions packageOptions, GenOptions typeOptions) {
        return NONE.overlay(cli).overlay(packageOptions).overlay(typeOptions);
    }

    /** True when this level writes nothing at all. */
    public boolean isEmpty() {
        return equals(NONE);
    }

    /**
     * A {@code BooleanEnum} argument ({@code TRUE}, {@code FALSE} or {@code BooleanEnum.TRUE}), or
     * {@code null} when absent or {@code DEFAULT}.
     */
    public static Boolean enumArg(AnnotationModel annotation, String element) {
        return enumValue(annotation.writtenArg(element));
    }

    /** The value of a written {@code BooleanEnum} expression, or {@code null} for DEFAULT/absent. */
    public static Boolean enumValue(String text) {
        if (text == null) {
            return null;
        }
        String value = text.trim();
        int dot = value.lastIndexOf('.');
        if (dot >= 0) {
            value = value.substring(dot + 1).trim();
        }
        return switch (value) {
            case "TRUE", "true" -> Boolean.TRUE;
            case "FALSE", "false" -> Boolean.FALSE;
            default -> null;
        };
    }

    /** The options of the annotation with this simple name in a list, or {@link #NONE}. */
    public static GenOptions fromAnnotations(List<AnnotationModel> annotations, String simpleName) {
        AnnotationModel annotation = AnnotationModel.find(annotations, simpleName);
        return annotation == null ? NONE : fromAnnotation(annotation);
    }

    private static <T> T first(T higher, T lower) {
        return higher == null ? lower : higher;
    }
}
