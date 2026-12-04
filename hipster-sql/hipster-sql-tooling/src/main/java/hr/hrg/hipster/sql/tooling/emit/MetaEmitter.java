package hr.hrg.hipster.sql.tooling.emit;

import hr.hrg.hipster.sql.tooling.model.AnnotationModel;
import hr.hrg.hipster.sql.tooling.model.EntityModel;
import hr.hrg.hipster.sql.tooling.model.PropertyModel;
import hr.hrg.hipster.sql.tooling.options.GenerationOptions;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Emits the minimal {@code <Entity>Meta} and the package registry, enough to compile against the
 * untouched runtime and expose columns, implementations and copy methods.
 *
 * <p><strong>Scope of this slice:</strong> SQL's {@code fromResultSet}/{@code visitResult} and the
 * Jackson/Mongo sections are not emitted yet. The class inherits the runtime's
 * {@code UnsupportedOperationException} stubs for those; the next phase fills them. The column
 * objects, ordinal order and implementation-class list are real, so a consumer can compile and
 * inspect the metadata even before row decoding lands.</p>
 */
public final class MetaEmitter {

    public static final String GENERATOR = "hr.hrg.hipster.sql.tooling.HipsterSqlGenerator";

    private MetaEmitter() {
    }

    public static String render(EntityModel entity) {
        return render(entity, false, false, false);
    }

    /**
     * The legacy flag overload: it keeps the first slice's behaviour (SQL and the visitor hook
     * always on) so a caller that has not resolved options yet gets the old shape.
     */
    public static String render(EntityModel entity, boolean genJson, boolean genMongo) {
        return render(entity, genJson, genMongo, false);
    }

    /** The legacy flag overload; see {@link #render(EntityModel, boolean, boolean)}. */
    public static String render(EntityModel entity, boolean genJson, boolean genMongo,
                                boolean genAnnotations) {
        GenerationOptions options = new GenerationOptions(genJson, true, true, false, true, true,
                genMongo, genAnnotations, false, false, false,
                GenerationOptions.DEFAULT_COLUMN_META_CLASS);
        return render(entity, options);
    }

    public static String render(EntityModel entity, GenerationOptions options) {
        boolean genJson = options.genJson();
        boolean genMongo = options.genMongo();
        boolean genAnnotations = options.genAnnotations();
        boolean genSql = options.genSql();
        boolean genVisitor = options.genVisitor();
        // Legacy GenMeta keys these sections off genUpdate, not genBuilder: a builder-only
        // configuration still generates Update/Builder but Meta keeps the IUpdatable fallback.
        boolean genUpdate = options.genUpdate();
        boolean mongoSkipNull = options.mongoSkipNull();
        String columnMeta = options.columnMetaSimpleName();
        String meta = entity.simpleName() + "Meta";
        PropertyModel primary = entity.primary();
        if (primary != null && primary.transient_()) {
            primary = null;
        }
        List<PropertyModel> columns = entity.properties().stream()
                .filter(property -> !property.transient_()).toList();
        String idType = primary == null ? "Object" : TypeTexts.boxed(primary.typeText());
        JavaSourceWriter out = JavaSourceWriter.defaultWriter();
        out.line("// @generated file " + GENERATOR + " \u2014 Meta implementation for the "
                + entity.simpleName() + " entity.");
        out.line("// {enabled:true, blockMarker: \"implicit\"}");
        if (!entity.packageName().isEmpty()) {
            out.line("package " + entity.packageName() + ";");
            out.blank();
        }

        ImportCollector imports = new ImportCollector(entity.packageName());
        for (PropertyModel property : columns) {
            imports.collect(property.typeText(), entity.imports());
        }
        imports.add(entity.entityImportFqn());
        if (genAnnotations) {
            collectAnnotationImports(imports, entity);
        }
        imports.add(options.columnMetaClass());
        imports.add("hr.hrg.hipster.entity.EntityMeta");
        for (PropertyModel property : columns) {
            if (!property.customType().isEmpty()) {
                imports.add(property.customType());
            }
        }
        if (!genUpdate) {
            imports.add("hr.hrg.hipster.entity.IUpdatable");
        }
        imports.add("hr.hrg.hipster.sql.HipsterSql");
        imports.add("hr.hrg.hipster.sql.ImmutableList");
        if (genSql) {
            imports.add("hr.hrg.hipster.type.ICustomType");
            imports.add("hr.hrg.hipster.type.TypeSource");
            imports.add("java.sql.ResultSet");
            imports.add("java.sql.SQLException");
        }
        if (genAnnotations) {
            imports.add("hr.hrg.hipster.sql.HipsterSqlUtil");
        }
        if (genJson) {
            imports.add("com.fasterxml.jackson.databind.ObjectMapper");
            imports.add("hr.hrg.hipster.jackson.WithMapper");
        }
        if (genMongo) {
            imports.add("hr.hrg.hipster.entity.MongoEntityMeta");
            imports.add("org.bson.BsonReader");
            imports.add("org.bson.BsonType");
            imports.add("org.bson.BsonWriter");
            imports.add("org.bson.codecs.Codec");
            imports.add("org.bson.codecs.DecoderContext");
            imports.add("org.bson.codecs.EncoderContext");
            imports.add("org.bson.codecs.configuration.CodecRegistry");
        }
        for (String wildcard : entity.wildcardImports()) {
            imports.addWildcard(wildcard);
        }
        for (String imported : imports.imports()) {
            out.line("import " + imported + ";");
        }
        for (String wildcard : imports.wildcards()) {
            out.line("import " + wildcard + ".*;");
        }
        if (!imports.imports().isEmpty() || !imports.wildcards().isEmpty()) {
            out.blank();
        }

        emitJavadoc(out, entity, columns, idType, columnMeta, genVisitor);
        out.line("public class " + meta + " extends "
                + (genMongo ? "MongoEntityMeta" : "EntityMeta") + "<" + entity.entityType()
                + ", " + idType + ", " + columnMeta + ", "
                + (genVisitor ? entity.visitorName() : "Object") + ">"
                + (genJson ? " implements WithMapper" : "") + " {");
        out.indent();

        out.line("public static final Class<" + entity.entityType() + "> ENTITY_CLASS = "
                + entity.entityType() + ".class;");
        out.line("public static final String ENTITY_NAME = \"" + entity.simpleName() + "\";");
        out.line("public static final int COLUMN_COUNT = " + columns.size() + ";");
        out.blank();

        if (genJson) {
            out.line("private ObjectMapper mapper;");
            out.blank();
        }

        for (PropertyModel property : columns) {
            out.line("public final " + columnMeta + "<" + columnType(property.typeText()) + "> "
                    + property.name() + ";");
        }
        out.blank();

        out.line("private final int _ordinal;");
        out.blank();

        out.line("public " + meta + "(HipsterSql hipster, int _ordinal) {");
        out.indent();
        out.line("super(_ordinal, \"" + entity.tableName() + "\", ENTITY_CLASS, hipster);");
        out.line("this._ordinal = _ordinal;");
        out.blank();
        if (genSql) {
            out.line("_typeHandler = new ICustomType<?>[COLUMN_COUNT];");
            out.line("if (hipster != null) {");
            out.indent();
            out.line("TypeSource _typeSource = hipster.getTypeSource();");
            for (int i = 0; i < columns.size(); i++) {
                PropertyModel property = columns.get(i);
                if (property.keepRest()) {
                    continue;
                }
                String cast = "(ICustomType<" + columnType(property.typeText()) + ">) ";
                if (!property.customTypeKey().isEmpty()) {
                    out.line("_typeHandler[" + i + "] = " + cast
                            + "_typeSource.getNamedRequired(" + quote(property.customTypeKey()) + ");");
                } else if (!property.customType().isEmpty()) {
                    out.line("_typeHandler[" + i + "] = " + cast
                            + "_typeSource.getInstanceRequired("
                            + simpleType(property.customType()) + ".class);");
                } else {
                    out.line("_typeHandler[" + i + "] = " + cast
                            + "_typeSource.getForRequired(" + columnType(property.typeText()) + ".class"
                            + typeParameters(property.typeText()) + ");");
                }
            }
            out.unindent();
            out.line("}");
        }
        for (int i = 0; i < columns.size(); i++) {
            PropertyModel property = columns.get(i);
            out.line(property.name() + " = new " + columnMeta + "<" + columnType(property.typeText())
                    + ">(" + i + ", \"" + property.name() + "\", \""
                    + property.columnName() + "\", \"" + property.getterName() + "\", "
                    + property.required() + ", this, "
                    + TypeTexts.classLiteral(property.typeText()) + ", "
                    + (TypeTexts.isPrimitive(property.typeText())
                        ? TypeTexts.classLiteral(property.typeText()) : "null")
                    + ", " + quote(property.sql()) + ", "
                    + (genSql ? "_typeHandler[" + i + "]" : "null")
                    + typeParameters(property.typeText()) + ")"
                    + annotationsSuffix(entity, property, genAnnotations) + ";");
        }
        out.blank();
        out.line("_columnArray = new " + columnMeta + "[]{" + names(columns) + "};");
        out.line("_columns = ImmutableList.safe(_columnArray);");
        out.line("_columnCount = COLUMN_COUNT;");
        if (genMongo) {
            out.line("_codecs = new Codec<?>[COLUMN_COUNT];");
        }

        List<PropertyModel> sorted = new ArrayList<>(columns);
        sorted.sort(Comparator.comparing(PropertyModel::name));
        out.line("_columnArraySorted = new " + columnMeta + "[]{" + names(sorted) + "};");
        out.line("_columnArraySortedStr = new String[]{" + quotedNames(sorted) + "};");
        out.line("_fieldArraySorted = new " + columnMeta + "[]{" + names(sorted) + "};");
        out.line("_fieldArraySortedStr = new String[]{" + quotedNames(sorted) + "};");
        PropertyModel keepRest = columns.stream()
                .filter(PropertyModel::keepRest).findFirst().orElse(null);
        if (keepRest != null) {
            out.line("_keepRestColumn = " + keepRest.name() + ";");
        }
        out.unindent();
        out.line("}");
        out.blank();

        if (genJson) {
            out.line("@Override");
            out.line("public final ObjectMapper getMapper() {");
            out.indent();
            out.line("return mapper;");
            out.unindent();
            out.line("}");
            out.blank();

            out.line("@Override");
            out.line("public final void setMapper(ObjectMapper v) {");
            out.indent();
            out.line("this.mapper = v;");
            out.unindent();
            out.line("}");
            out.blank();
        }

        if (genMongo) {
            out.line("@Override");
            out.line("public final void setCodecRegistry(CodecRegistry registry) {");
            out.indent();
            out.line("super.setCodecRegistry(registry);");
            for (int i = 0; i < columns.size(); i++) {
                PropertyModel property = columns.get(i);
                if (TypeTexts.isPrimitive(property.typeText())) {
                    continue;
                }
                out.line("_codecs[" + i + "] = registry.get("
                        + columnType(property.typeText()) + ".class);");
            }
            out.unindent();
            out.line("}");
            out.blank();

            out.line("@Override");
            out.line("public final Class<" + entity.entityType() + "> getEncoderClass() {");
            out.indent();
            out.line("return " + entity.entityType() + ".class;");
            out.unindent();
            out.line("}");
            out.blank();

            emitMongoDecode(out, entity, options);
            emitMongoEncode(out, entity, options);
        }

        if (genSql) {
            out.line("@Override");
            out.line("public final " + entity.entityType() + " fromResultSet(ResultSet rs) throws SQLException {");
            out.indent();
            out.line("String __col = \"\";");
            for (int i = 0; i < columns.size(); i++) {
                PropertyModel property = columns.get(i);
                String getter = resultSetGetter(property.typeText());
                if (getter != null) {
                    out.line("__col = \"" + property.name() + "\"; " + property.typeText() + " "
                            + property.name() + " = rs." + getter + "(" + (i + 1) + ");");
                } else {
                    out.line("__col = \"" + property.name() + "\"; " + property.typeText() + " "
                            + property.name() + " = (" + property.typeText() + ") _typeHandler["
                            + i + "].get(rs, " + (i + 1) + ");");
                }
            }
            out.line(entity.simpleName() + "Immutable out = new " + entity.simpleName() + "Immutable("
                    + names(columns) + ");");
            out.line("this.init(out);");
            out.line("return out;");
            out.unindent();
            out.line("}");
            out.blank();
        }

        if (genSql && genVisitor) {
            out.line("@Override");
            out.line("public final void visitResult(ResultSet rs, " + entity.visitorName()
                    + " visitor) throws SQLException {");
            out.indent();
            out.line("String __col = \"\";");
            List<PropertyModel> visited = new ArrayList<>();
            int visitIndex = 0;
            for (PropertyModel property : columns) {
                if (property.keepRest()) {
                    continue;
                }
                visited.add(property);
                String getter = resultSetGetter(property.typeText());
                if (getter != null) {
                    out.line("__col = \"" + property.name() + "\"; " + property.typeText() + " "
                            + property.name() + " = rs." + getter + "(" + (visitIndex + 1) + ");");
                } else {
                    out.line("__col = \"" + property.name() + "\"; " + property.typeText() + " "
                            + property.name() + " = (" + property.typeText() + ") _typeHandler["
                            + visitIndex + "].get(rs, " + (visitIndex + 1) + ");");
                }
                visitIndex++;
            }
            out.line("visitor.visit(" + names(visited) + ");");
            out.unindent();
            out.line("}");
            out.blank();
        }

        out.line("@Override");
        out.line("public final Class[] getImplClasses() {");
        out.indent();
        out.line(genUpdate
                ? "return new Class[]{" + entity.simpleName() + "Update.class, "
                        + entity.simpleName() + "Immutable.class};"
                : "return new Class[]{" + entity.simpleName() + "Immutable.class};");
        out.unindent();
        out.line("}");
        out.blank();

        out.line("@Override");
        out.line("public final Class getImmutableClass() {");
        out.indent();
        out.line("return " + entity.simpleName() + "Immutable.class;");
        out.unindent();
        out.line("}");
        out.blank();

        if (genUpdate) {
            out.line("@Override");
            out.line("public final Class getUpdateClass() {");
            out.indent();
            out.line("return " + entity.simpleName() + "Update.class;");
            out.unindent();
            out.line("}");
            out.blank();
        }

        out.line("@Override");
        out.line("public final String getEntityName() {");
        out.indent();
        out.line("return ENTITY_NAME;");
        out.unindent();
        out.line("}");
        out.blank();

        out.line("@Override");
        out.line("public final " + columnMeta + " getPrimaryColumn() {");
        out.indent();
        out.line(primary == null ? "return null;" : "return " + primary.name() + ";");
        out.unindent();
        out.line("}");
        out.blank();

        out.line("@Override");
        out.line("public final " + idType + " entityGetPrimary(" + entity.entityType() + " instance) {");
        out.indent();
        out.line(primary == null ? "return null;"
                : "return instance." + primary.getterName() + "();");
        out.unindent();
        out.line("}");
        out.blank();

        out.line("@Override");
        out.line("public final boolean containsColumn(String columnName) {");
        out.indent();
        out.line("return getColumn(columnName) != null;");
        out.unindent();
        out.line("}");
        out.blank();

        out.line("@Override");
        out.line("public final boolean containsField(String fieldName) {");
        out.indent();
        out.line("return getField(fieldName) != null;");
        out.unindent();
        out.line("}");
        out.blank();

        if (genUpdate) {
            out.line("@Override");
            out.line("public final " + entity.simpleName() + "Update mutableCopy(" + entity.entityType()
                    + " v) {");
            out.indent();
            out.line("return new " + entity.simpleName() + "Update(v);");
            out.unindent();
            out.line("}");
            out.blank();
        } else {
            out.line("@Override");
            out.line("public final IUpdatable mutableCopy(" + entity.entityType() + " v) {");
            out.indent();
            out.line("throw new UnsupportedOperationException("
                    + "\"can not be implemented without updater\");");
            out.unindent();
            out.line("}");
            out.blank();
        }

        out.line("@Override");
        out.line("public final " + entity.simpleName() + "Immutable immutableCopy("
                + entity.entityType() + " v) {");
        out.indent();
        out.line("return new " + entity.simpleName() + "Immutable(v);");
        out.unindent();
        out.line("}");
        out.blank();

        out.line("@Override");
        out.line("public final boolean isImmutableVariant(" + entity.entityType() + " v) {");
        out.indent();
        out.line("return v instanceof " + entity.simpleName() + "Immutable;");
        out.unindent();
        out.line("}");

        out.unindent();
        out.line("}");
        return out.finish();
    }

    /** The legacy Meta Javadoc: copy-paste examples for EntitySource, Dao, Cache and Listener. */
    private static void emitJavadoc(JavaSourceWriter out, EntityModel entity,
                                    List<PropertyModel> columns, String idType,
                                    String columnMeta, boolean genVisitor) {
        String type = entity.entityType();
        String meta = entity.simpleName() + "Meta";
        String dao = entity.simpleName() + "Dao";
        String cache = entity.simpleName() + "Cache";
        String pkg = entity.sourcePackage();

        out.line("/**");
        out.line(" * Example meta from EntitySource:");
        out.line(" * <pre>");
        out.line(" * " + meta + " meta = (" + meta + ") hip.getEntitySource().getFor("
                + type + ".class);</pre>");
        out.line(" *");
        out.line(" * Example dao class with proper generic arguments:");
        out.line(" * <pre>");
        out.line(" * import hr.hrg.hipster.entity.*;");
        out.line(" * import hr.hrg.hipster.sql.*;");
        if (!pkg.isEmpty()) {
            out.line(" * import " + pkg + ".*;");
        }
        out.line(" *");
        out.line(" * public class " + dao + " extends EntityDao&lt;" + type + ", " + idType
                + ", " + columnMeta + ", " + meta + "&gt;{");
        out.line(" *");
        out.line(" *     public " + dao + "(IHipsterConnection conn) {");
        out.line(" *");
        out.line(" *         super(" + type + ".class, conn);");
        out.line(" *     }");
        out.line(" * }");
        out.line(" * </pre>");
        out.line(" *");
        out.line(" * Example cache class with proper generic arguments:");
        out.line(" * <pre>");
        out.line(" * import hr.hrg.hipster.entity.*;");
        out.line(" * import hr.hrg.hipster.sql.*;");
        if (!pkg.isEmpty()) {
            out.line(" * import " + pkg + ".*;");
        }
        out.line(" *");
        out.line(" * public class " + cache + " extends SimpleEntityCache&lt;" + type + ", "
                + idType + ", " + meta + "&gt;{");
        out.line(" *");
        out.line(" *     public " + cache + "(HipsterSql hipster) {");
        out.line(" *");
        out.line(" *         super(hipster.getEventHub(), (" + meta
                + ")hipster.getEntitySource().getFor(" + type + ".class));");
        out.line(" *     }");
        out.line(" * }");
        out.line(" * </pre>");
        out.line(" *");
        out.line(" * Example listener:");
        out.line(" * <pre>");
        out.line(" * hip.getEventHub().addListener(" + type
                + ".class,(IEntityEventListener&lt;" + type + ", " + idType + ", " + meta + "&gt;)");
        out.line(" *         (type, id, old, updated, delta, meta, batchId) -> {");
        out.line(" *     // your code here");
        out.line(" * }, EntityEventType.AFTER_CHANGE, EntityEventType.AFTER_ADD);"
                + "// if no types are provided here, then it is subscription for all types");
        out.line(" * </pre>");
        out.line(" *");

        if (genVisitor) {
            String parameters = columns.stream()
                    .filter(property -> !property.keepRest())
                    .map(PropertyModel::name)
                    .collect(java.util.stream.Collectors.joining(", "));
            out.line(" * Example visitor lambda:");
            out.line(" * <pre>");
            out.line(" * meta.visitResults(hc, query, (" + parameters + ") -> {");
            out.line(" *     // your code here");
            out.line(" * });");
            out.line(" * </pre>");
            out.line(" *");
        }
        out.line(" */");
    }

    /** The {@code ResultSet} getter for a scalar JDBC type, or {@code null} for a handler type. */
    private static String resultSetGetter(String type) {
        return switch (type) {
            case "int", "Integer", "java.lang.Integer" -> "getInt";
            case "long", "Long", "java.lang.Long" -> "getLong";
            case "short", "Short", "java.lang.Short" -> "getShort";
            case "byte", "Byte", "java.lang.Byte" -> "getByte";
            case "float", "Float", "java.lang.Float" -> "getFloat";
            case "double", "Double", "java.lang.Double" -> "getDouble";
            case "boolean", "Boolean", "java.lang.Boolean" -> "getBoolean";
            case "String", "java.lang.String" -> "getString";
            default -> null;
        };
    }

    private static void emitMongoDecode(JavaSourceWriter out, EntityModel entity,
                                        GenerationOptions options) {
        List<PropertyModel> columns = entity.properties().stream()
                .filter(property -> !property.transient_()).toList();
        out.line("@Override");
        out.line("public final " + entity.entityType() + " decode(BsonReader reader, DecoderContext decoderContext) {");
        out.indent();
        out.line("reader.readStartDocument();");
        out.line("String __field = \"\";");
        for (PropertyModel property : columns) {
            out.line(localDeclaration(property));
        }
        out.line("while (reader.readBsonType() != BsonType.END_OF_DOCUMENT) {");
        out.indent();
        out.line("__field = reader.readName();");
        out.line("switch (__field) {");
        out.indent();
        for (int i = 0; i < columns.size(); i++) {
            PropertyModel property = columns.get(i);
            String local = localName(property);
            out.line("case \"" + mongoFieldName(property, options) + "\":");
            out.indent();
            boolean primitive = TypeTexts.isPrimitive(property.typeText());
            if (!primitive) {
                out.line("if (reader.getCurrentBsonType() == BsonType.NULL) {");
                out.indent();
                out.line("reader.readNull();");
                out.line(local + " = null;");
                out.unindent();
                out.line("} else {");
                out.indent();
            }
            String readerMethod = mongoReader(property.typeText());
            if (readerMethod != null) {
                String cast = switch (property.typeText()) {
                    case "byte", "Byte" -> "(byte) ";
                    case "short", "Short" -> "(short) ";
                    case "float", "Float" -> "(float) ";
                    default -> "";
                };
                out.line(local + " = " + cast + "reader." + readerMethod + "();");
            } else {
                out.line(local + " = (" + property.typeText() + ") _codecs["
                        + i + "].decode(reader, decoderContext);");
            }
            if (!primitive) {
                out.unindent();
                out.line("}");
            }
            out.line("break;");
            out.unindent();
        }
        out.line("default: reader.skipValue(); break;");
        out.unindent();
        out.line("}");
        out.unindent();
        out.line("}");
        out.line("reader.readEndDocument();");
        out.line(entity.simpleName() + "Immutable out = new " + entity.simpleName() + "Immutable("
                + localNames(columns) + ");");
        out.line("this.init(out);");
        out.line("return out;");
        out.unindent();
        out.line("}");
        out.blank();
    }

    private static void emitMongoEncode(JavaSourceWriter out, EntityModel entity,
                                        GenerationOptions options) {
        List<PropertyModel> columns = entity.properties().stream()
                .filter(property -> !property.transient_()).toList();
        out.line("@Override");
        out.line("public void encode(BsonWriter writer, " + entity.entityType()
                + " value, EncoderContext encoderContext) {");
        out.indent();
        out.line("writer.writeStartDocument();");
        if (entity.jsonTypeInfo()) {
            out.line("writer.writeString(\"_t\", \"" + entity.simpleName() + "\");");
        }
        for (int i = 0; i < columns.size(); i++) {
            PropertyModel property = columns.get(i);
            if (property.jsonIgnore()) {
                continue;
            }
            boolean primitive = TypeTexts.isPrimitive(property.typeText());
            boolean skipNull = options.mongoSkipNull() && !primitive;
            if (skipNull) {
                out.line("if (value." + property.getterName() + "() != null) {");
                out.indent();
            }
            out.line("writer.writeName(\"" + mongoFieldName(property, options) + "\");");
            String writerMethod = mongoWriter(property.typeText());
            if (!primitive && !skipNull) {
                out.line("if (value." + property.getterName() + "() == null) {");
                out.indent();
                out.line("writer.writeNull();");
                out.unindent();
                out.line("} else {");
                out.indent();
            }
            if (writerMethod != null) {
                out.line("writer." + writerMethod + "(value." + property.getterName() + "());");
            } else {
                out.line("((Codec) _codecs[" + i + "]).encode(writer, value."
                        + property.getterName() + "(), encoderContext);");
            }
            if (!primitive && !skipNull) {
                out.unindent();
                out.line("}");
            }
            if (skipNull) {
                out.unindent();
                out.line("}");
            }
        }
        out.line("writer.writeEndDocument();");
        out.unindent();
        out.line("}");
        out.blank();
    }

    /** The Mongo field name: the property name when configured, otherwise the SQL column name. */
    private static String mongoFieldName(PropertyModel property, GenerationOptions options) {
        return options.mongoUseFieldName() ? property.name() : property.columnName();
    }

    private static String localName(PropertyModel property) {
        return "v_" + property.name();
    }

    private static String localDeclaration(PropertyModel property) {
        String defaultValue = switch (property.typeText()) {
            case "int", "short", "byte" -> "0";
            case "long" -> "0L";
            case "float" -> "0f";
            case "double" -> "0d";
            case "boolean" -> "false";
            case "char" -> "'\\0'";
            default -> "null";
        };
        String suffix = TypeTexts.initialValue(property.typeText(), property.initial());
        if (suffix.isEmpty()) {
            suffix = " = " + defaultValue;
        }
        return property.typeText() + " " + localName(property) + suffix + ";";
    }

    private static String localNames(List<PropertyModel> properties) {
        return properties.stream().map(MetaEmitter::localName)
                .collect(java.util.stream.Collectors.joining(","));
    }

    private static String mongoReader(String type) {
        return switch (type) {
            case "int", "Integer", "short", "Short", "byte", "Byte" -> "readInt32";
            case "long", "Long" -> "readInt64";
            case "float", "Float", "double", "Double" -> "readDouble";
            case "boolean", "Boolean" -> "readBoolean";
            case "String", "java.lang.String" -> "readString";
            default -> null;
        };
    }

    private static String mongoWriter(String type) {
        return switch (type) {
            case "int", "Integer", "short", "Short", "byte", "Byte" -> "writeInt32";
            case "long", "Long" -> "writeInt64";
            case "float", "Float", "double", "Double" -> "writeDouble";
            case "boolean", "Boolean" -> "writeBoolean";
            case "String", "java.lang.String" -> "writeString";
            default -> null;
        };
    }

    /** The raw Java type used for {@code ColumnMeta<T>}; generics are erased to their raw type. */
    private static String columnType(String type) {
        return TypeTexts.rawType(TypeTexts.boxed(type));
    }

    private static void collectAnnotationImports(ImportCollector imports, EntityModel entity) {
        for (PropertyModel property : entity.properties()) {
            if (property.transient_()) {
                continue;
            }
            for (AnnotationModel annotation : property.annotations()) {
                if (annotation.name().contains(".")) {
                    continue;
                }
                String fqn = entity.imports().get(annotation.name());
                if (fqn != null) {
                    imports.add(fqn);
                }
                for (String argument : annotation.arguments()) {
                    imports.collect(argument, entity.imports());
                }
            }
        }
    }

    /** The {@code .withAnnotations(...)} suffix for a column, when annotations were requested. */
    private static String annotationsSuffix(EntityModel entity, PropertyModel property,
                                            boolean genAnnotations) {
        if (!genAnnotations || property.annotations().isEmpty()) {
            return "";
        }
        List<String> expressions = new ArrayList<>();
        for (AnnotationModel annotation : property.annotations()) {
            List<String> values = new ArrayList<>();
            boolean supported = true;
            for (String argument : annotation.arguments()) {
                int equals = argument.indexOf('=');
                if (equals < 0 || argument.substring(equals + 1).trim().startsWith("{")) {
                    supported = false;
                    break;
                }
                String name = argument.substring(0, equals).trim();
                String value = argument.substring(equals + 1).trim();
                values.add("\"" + name + "\"");
                values.add(value);
            }
            if (!supported) {
                continue;
            }
            StringBuilder expression = new StringBuilder("HipsterSqlUtil.annotation(")
                    .append(annotationClass(entity, annotation.name()));
            for (String value : values) {
                expression.append(", ").append(value);
            }
            expressions.add(expression.append(")").toString());
        }
        if (expressions.isEmpty()) {
            return "";
        }
        return ".withAnnotations(" + String.join(", ", expressions) + ")";
    }

    private static String annotationClass(EntityModel entity, String name) {
        if (name.contains(".")) {
            return name + ".class";
        }
        String imported = entity.imports().get(name);
        return (imported == null ? name : imported) + ".class";
    }

    private static String typeParameters(String type) {
        List<String> arguments = TypeTexts.typeArguments(type);
        if (arguments.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        for (String argument : arguments) {
            out.append(", ").append(TypeTexts.classLiteral(argument));
        }
        return out.toString();
    }

    private static String names(List<PropertyModel> properties) {
        return properties.stream().map(PropertyModel::name)
                .collect(java.util.stream.Collectors.joining(","));
    }

    private static String quotedNames(List<PropertyModel> properties) {
        return properties.stream().map(property -> "\"" + property.name() + "\"")
                .collect(java.util.stream.Collectors.joining(","));
    }

    /** The simple name of a fully qualified type, for generated text with a collected import. */
    private static String simpleType(String type) {
        int dot = type.lastIndexOf('.');
        return dot < 0 ? type : type.substring(dot + 1);
    }

    /** A Java string literal, with the two characters SQL and keys actually contain escaped. */
    private static String quote(String text) {
        return "\"" + (text == null ? "" : text)
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r") + "\"";
    }
}
