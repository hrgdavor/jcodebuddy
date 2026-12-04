package hr.hrg.hipster.sql.tooling;

import hr.hrg.hipster.sql.tooling.emit.ImmutableEmitter;
import hr.hrg.hipster.sql.tooling.emit.UpdateEmitter;
import hr.hrg.hipster.sql.tooling.model.AnnotationModel;
import hr.hrg.hipster.sql.tooling.model.EntityModel;
import hr.hrg.hipster.sql.tooling.model.PropertyModel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Copied annotation arguments may use an imported enum; the generated file must import it. */
class AnnotationArgumentImportTest {

    @Test
    void copiedAnnotationArgumentImportsItsEnum() {
        PropertyModel rank = new PropertyModel(0, "rank", "getRank", "int", false, false, false,
                List.of(new AnnotationModel("HipsterColumn",
                        List.of("required = BooleanEnum.TRUE"))),
                "", "rank", "demo/Thing.java", true, "", "", "", false);
        EntityModel entity = new EntityModel("demo", "Thing", "Thing", "demo/Thing.java",
                List.of(), Map.of("HipsterColumn", "hr.hrg.hipster.entity.HipsterColumn",
                "BooleanEnum", "hr.hrg.hipster.sql.BooleanEnum"),
                List.of(rank), List.of());

        String immutable = ImmutableEmitter.render(entity);
        assertTrue(immutable.contains("import hr.hrg.hipster.sql.BooleanEnum;"), immutable);
        assertTrue(immutable.contains("@HipsterColumn(required = BooleanEnum.TRUE)"), immutable);

        String update = UpdateEmitter.render(entity);
        assertTrue(update.contains("import hr.hrg.hipster.sql.BooleanEnum;"), update);
    }
}
