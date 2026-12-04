package hr.hrg.hipster.sql.tooling.metadata;

import hr.hrg.hipster.sql.tooling.model.EntityModel;
import hr.hrg.hipster.sql.tooling.model.PropertyModel;
import hr.hrg.hipster.sql.tooling.options.GenerationOptions;
import hr.hrg.jcodebuddy.engine.MetadataJson;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * A portable JSON view of the resolved model, used by {@code --model-dump} and model-parity tests.
 *
 * <p>Unlike the per-entity metadata document, this contains no source paths, hashes, locations or
 * artifact paths: the same source tree produces the same dump on any machine. Entities are sorted by
 * FQN and properties by ordinal.</p>
 */
public final class ModelDump {

    private ModelDump() {
    }

    public static String render(List<EntityModel> entities,
                                Map<String, GenerationOptions> optionsByFqn) {
        List<EntityModel> ordered = new ArrayList<>(entities);
        ordered.sort(Comparator.comparing(EntityModel::fqn));
        StringBuilder out = new StringBuilder();
        out.append("{\n  \"format\": 1,\n  \"entities\": [");
        for (int i = 0; i < ordered.size(); i++) {
            EntityModel entity = ordered.get(i);
            GenerationOptions options = optionsByFqn.getOrDefault(entity.fqn(),
                    GenerationOptions.DEFAULTS);
            out.append(i == 0 ? "\n" : ",\n");
            appendEntity(out, entity, options);
        }
        out.append(ordered.isEmpty() ? "]\n}\n" : "\n  ]\n}\n");
        return out.toString();
    }

    private static void appendEntity(StringBuilder out, EntityModel entity,
                                     GenerationOptions options) {
        out.append("    {\n");
        out.append("      \"entity\": ").append(q(entity.fqn())).append(",\n");
        out.append("      \"sourcePackage\": ").append(q(entity.sourcePackage())).append(",\n");
        out.append("      \"generatedPackage\": ").append(q(entity.packageName())).append(",\n");
        out.append("      \"table\": ").append(q(entity.tableName())).append(",\n");
        PropertyModel primary = entity.primary();
        out.append("      \"primary\": ")
                .append(primary == null ? "null" : q(primary.name())).append(",\n");
        out.append("      \"jsonTypeInfo\": ").append(entity.jsonTypeInfo()).append(",\n");
        out.append("      \"options\": {");
        out.append(" \"genVisitor\": ").append(options.genVisitor());
        out.append(", \"genUpdate\": ").append(options.genUpdate());
        out.append(", \"genBuilder\": ").append(options.genBuilder());
        out.append(", \"genMeta\": ").append(options.genMeta());
        out.append(", \"genJson\": ").append(options.genJson());
        out.append(", \"genMongo\": ").append(options.genMongo());
        out.append(", \"genAnnotations\": ").append(options.genAnnotations());
        out.append(", \"genSql\": ").append(options.genSql());
        out.append(", \"inspectChange\": ").append(options.inspectChange());
        out.append(", \"mongoSkipNull\": ").append(options.mongoSkipNull());
        out.append(", \"mongoUseFieldName\": ").append(options.mongoUseFieldName());
        out.append(", \"columnMetaClass\": ").append(q(options.columnMetaClass()));
        out.append(" },\n");
        out.append("      \"supertypes\": ");
        appendArray(out, entity.supertypes());
        out.append(",\n      \"properties\": [");
        List<PropertyModel> properties = new ArrayList<>(entity.properties());
        properties.sort(Comparator.comparingInt(PropertyModel::ordinal));
        for (int i = 0; i < properties.size(); i++) {
            out.append(i == 0 ? "\n" : ",\n");
            appendProperty(out, properties.get(i));
        }
        out.append(properties.isEmpty() ? "]\n" : "\n      ]\n");
        out.append("    }");
    }

    private static void appendProperty(StringBuilder out, PropertyModel property) {
        out.append("        { \"name\": ").append(q(property.name()))
                .append(", \"ordinal\": ").append(property.ordinal())
                .append(", \"column\": ").append(q(property.columnName()))
                .append(", \"type\": ").append(q(property.typeText()))
                .append(", \"getter\": ").append(q(property.getterName()))
                .append(", \"transient\": ").append(property.transient_())
                .append(", \"keepRest\": ").append(property.keepRest())
                .append(", \"primary\": ").append(property.primary())
                .append(", \"required\": ").append(property.required())
                .append(", \"jsonIgnore\": ").append(property.jsonIgnore())
                .append(", \"sql\": ").append(q(property.sql()))
                .append(", \"customType\": ").append(q(property.customType()))
                .append(", \"customTypeKey\": ").append(q(property.customTypeKey()))
                .append(", \"initial\": ").append(q(property.initial()))
                .append(", \"annotations\": [");
        for (int i = 0; i < property.annotations().size(); i++) {
            if (i > 0) {
                out.append(", ");
            }
            out.append(q(property.annotations().get(i).name()));
        }
        out.append("] }");
    }

    private static void appendArray(StringBuilder out, List<String> values) {
        out.append("[");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                out.append(", ");
            }
            out.append(q(values.get(i)));
        }
        out.append("]");
    }

    private static String q(String value) {
        return "\"" + MetadataJson.escape(value == null ? "" : value) + "\"";
    }
}
