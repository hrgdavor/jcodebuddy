package hr.hrg.hipster.sql.tooling;

import hr.hrg.hipster.sql.tooling.model.EntityModel;
import hr.hrg.hipster.sql.tooling.model.PropertyModel;
import hr.hrg.hipster.sql.tooling.options.GenOptions;
import hr.hrg.hipster.sql.tooling.options.GenerationOptions;
import hr.hrg.hipster.sql.tooling.read.EntityDiscovery;
import hr.hrg.jcodebuddy.engine.MetadataJson;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The inheritance and option-precedence half of the port.
 *
 * <p>The fixture is deliberately small and hostile in the places the legacy processor was weak: an
 * unannotated super-interface (must not contribute), an annotated one (must contribute), a package
 * default, and a type override that disagrees with it. A second fixture is an inheritance cycle.</p>
 */
class InheritanceAndOptionsTest {

    private static final Path INHERITANCE = Path.of("src/test/resources/fixtures/inheritance/src");
    private static final Path CYCLE = Path.of("src/test/resources/fixtures/cycle/src");

    @Test
    void inheritsAccessorsFromAnnotatedSuperInterfacesOnly() throws Exception {
        EntityDiscovery.Result result = EntityDiscovery.discover(INHERITANCE);

        EntityModel child = entity(result, "demo.Child");
        assertEquals(List.of("id", "name", "age"),
                child.properties().stream().map(PropertyModel::name).toList(),
                "the annotated super-interface contributes before the entity's own accessors");
        assertEquals(List.of("Base"), child.supertypes());
        assertEquals("id", child.primary().name());
        assertTrue(child.properties().stream().allMatch(PropertyModel::required),
                "defaultColumnsRequired=true applies to every property, inherited ones included");

        EntityModel base = entity(result, "demo.Base");
        assertEquals(List.of("id", "name"),
                base.properties().stream().map(PropertyModel::name).toList(),
                "the unannotated UnannotatedBase contributes nothing");
        assertFalse(base.properties().stream().anyMatch(PropertyModel::required),
                "the child's default does not change Base's own columns");
        assertFalse(result.divergences().stream().anyMatch(line -> line.contains("UnannotatedBase")),
                result.divergences().toString());
    }

    @Test
    void typeAndPackageOptionsResolveWithLegacyPrecedence() throws Exception {
        EntityDiscovery.Result result = EntityDiscovery.discover(INHERITANCE);
        GenOptions packageOptions = result.packageOptions().get("demo");
        assertNotNull(packageOptions, "package-info.java @HipsterEntity is read");
        assertEquals(Boolean.TRUE, packageOptions.genBuilder());

        GenerationOptions child = GenerationOptions.resolve(GenOptions.NONE, packageOptions,
                entity(result, "demo.Child").options());
        assertTrue(child.genMeta(), "the type annotation turns Meta on");
        assertTrue(child.genBuilder(), "the package annotation supplies the builder");
        assertFalse(child.genVisitor(), "a super-interface's type options do not leak into the subtype");
        assertFalse(child.genUpdate(), "the package asks for a builder, not for Update alone");
        assertTrue(child.emitsUpdate(), "a builder needs Update");

        GenerationOptions base = GenerationOptions.resolve(GenOptions.NONE, packageOptions,
                entity(result, "demo.Base").options());
        assertTrue(base.genVisitor(), "the type annotation turns Visitor on");
        assertFalse(base.genMeta(), "the type annotation turns Meta off, overriding the built-in default");
        assertTrue(base.genBuilder(), "the package annotation still applies");
    }

    @Test
    void anInheritanceCycleIsADivergenceNotAStackOverflow() throws Exception {
        EntityDiscovery.Result result = EntityDiscovery.discover(CYCLE);
        assertTrue(result.entities().isEmpty(), "a cyclic entity is not generated");
        assertTrue(result.divergences().stream().anyMatch(line -> line.startsWith("inheritance_cycle,")),
                result.divergences().toString());
    }

    @Test
    void cliWritesEachEntitysOwnArtifactSet(@TempDir Path out, @TempDir Path metadata) throws Exception {
        int rc = HipsterSqlGenerator.run(new String[]{
                "--source-root", INHERITANCE.toString(),
                "--java-out", out.toString(),
                "--metadata-out", metadata.toString()});
        assertEquals(0, rc);

        assertTrue(Files.isRegularFile(out.resolve("demo/BaseVisitor.java")));
        assertTrue(Files.isRegularFile(out.resolve("demo/BaseImmutable.java")));
        assertTrue(Files.isRegularFile(out.resolve("demo/BaseUpdate.java")));
        assertTrue(Files.isRegularFile(out.resolve("demo/BaseBuilder.java")));
        assertFalse(Files.isRegularFile(out.resolve("demo/BaseMeta.java")),
                "genMeta=false on Base must be honoured");

        assertTrue(Files.isRegularFile(out.resolve("demo/ChildImmutable.java")));
        assertTrue(Files.isRegularFile(out.resolve("demo/ChildUpdate.java")));
        assertTrue(Files.isRegularFile(out.resolve("demo/ChildBuilder.java")));
        assertTrue(Files.isRegularFile(out.resolve("demo/ChildMeta.java")));
        assertFalse(Files.isRegularFile(out.resolve("demo/ChildVisitor.java")),
                "no package or type option enables Visitor for Child");

        String childImmutable = Files.readString(out.resolve("demo/ChildImmutable.java"));
        assertTrue(childImmutable.contains("public Long getId()"));
        assertTrue(childImmutable.contains("public String getName()"));
        assertTrue(childImmutable.contains("public int getAge()"));

        String registry = Files.readString(out.resolve("demo/AllEntitiesInPackage.java"));
        assertTrue(registry.contains("ChildMeta.class"));
        assertFalse(registry.contains("BaseMeta.class"));

        JsonNode child = MetadataJson.mapper().readTree(
                Files.readString(metadata.resolve("demo/Child.metadata.json")));
        assertTrue(child.path("options").path("genMeta").asBoolean());
        assertTrue(child.path("options").path("genBuilder").asBoolean());
        assertFalse(child.path("options").path("genVisitor").asBoolean());
        assertTrue(child.path("artifacts").toString().contains("ChildBuilder"));
        assertEquals("demo/Base.java", child.path("properties").get(0).path("declaredIn").asText(),
                "the inherited @Id links to the super-interface declaration");
        assertTrue(child.path("properties").get(0).path("location").path("line").asInt() > 0);
        assertEquals("demo/Child.java", child.path("properties").get(2).path("declaredIn").asText());
    }

    private static EntityModel entity(EntityDiscovery.Result result, String fqn) {
        return result.entities().stream()
                .filter(entity -> entity.fqn().equals(fqn))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no entity " + fqn + " in " + result.entities()));
    }
}
