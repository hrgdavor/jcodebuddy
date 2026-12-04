package hr.hrg.hipster.sql.tooling;

import hr.hrg.hipster.sql.tooling.emit.MetaEmitter;
import hr.hrg.hipster.sql.tooling.model.EntityModel;
import hr.hrg.hipster.sql.tooling.model.PropertyModel;
import hr.hrg.hipster.sql.tooling.options.GenerationOptions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Mongo readers return int/double, so byte/short/float locals need an explicit cast. */
class MongoPrimitiveDecodeTest {

    @Test
    void narrowPrimitiveMongoValuesAreCast() {
        PropertyModel shortValue = property(0, "shortValue", "getShortValue", "short");
        PropertyModel floatValue = property(1, "floatValue", "getFloatValue", "float");
        EntityModel entity = new EntityModel("demo", "Thing", "Thing", "demo/Thing.java",
                List.of(), Map.of(), List.of(shortValue, floatValue), List.of());
        GenerationOptions options = new GenerationOptions(false, true, false, false, false, false,
                true, false, false, false, false, GenerationOptions.DEFAULT_COLUMN_META_CLASS);

        String meta = MetaEmitter.render(entity, options);
        assertTrue(meta.contains("v_shortValue = (short) reader.readInt32();"), meta);
        assertTrue(meta.contains("v_floatValue = (float) reader.readDouble();"), meta);
        assertTrue(meta.contains("public final Class<Thing> getEncoderClass()"), meta);
    }

    private static PropertyModel property(int ordinal, String name, String getter, String type) {
        return new PropertyModel(ordinal, name, getter, type, false, false, false, List.of(),
                "", name, "demo/Thing.java", false, "", "", "", false);
    }
}
