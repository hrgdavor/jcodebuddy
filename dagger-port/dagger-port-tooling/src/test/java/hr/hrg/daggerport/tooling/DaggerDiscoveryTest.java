package hr.hrg.daggerport.tooling;

import hr.hrg.daggerport.tooling.read.DaggerDiscovery;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.BuilderMethodSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.ComponentSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.InjectSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.ModuleSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.ParameterSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.ProvidesSource;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The reader's slice: discovery over the {@code basic} fixture (the supported vocabulary, zero
 * divergences) and the {@code refusals} fixture (every out-of-scope feature reported, never
 * guessed). Fixtures are parsed, not compiled — the Dagger and javax.inject types they name need
 * not exist on the test classpath for the reader to see their shape.
 */
class DaggerDiscoveryTest {

    private static final Path BASIC = Path.of("src/test/resources/fixtures/basic/src");
    private static final Path REFUSALS = Path.of("src/test/resources/fixtures/refusals/src");
    private static final Path TYPE_ANNOTATIONS =
            Path.of("src/test/resources/fixtures/typeannotations/src");

    @Test
    void basicFixtureDiscoversEverythingWithNoDivergences() throws Exception {
        DaggerDiscovery.Result result = DaggerDiscovery.discover(BASIC);

        assertTrue(result.divergences().isEmpty(), result.divergences().toString());
        assertEquals(List.of("demo.AppComponent", "demo.OrgComponent"),
                result.components().stream().map(ComponentSource::fqn).toList());
        assertEquals(List.of("demo.AppModule", "demo.ExtraModule"),
                result.modules().stream().map(ModuleSource::fqn).toList());
        assertEquals(List.of("demo.Dep", "demo.OtherImpl", "demo.Widget"),
                result.injectTypes().stream().map(InjectSource::fqn).toList());
    }

    @Test
    void componentCarriesModulesAccessorsAndScope() throws Exception {
        ComponentSource component = component(BASIC, "demo.AppComponent");

        assertTrue(component.singleton());
        assertEquals(List.of("demo.AppModule", "demo.ExtraModule"), component.moduleFqns());
        assertEquals(List.of("names", "pairs", "widget", "widgetService", "marker"),
                component.accessors().stream().map(a -> a.name()).toList(),
                "the default method is not an accessor");
    }

    @Test
    void accessorTypesAreResolvedToBindingKeys() throws Exception {
        ComponentSource component = component(BASIC, "demo.AppComponent");

        assertEquals("java.util.Set<java.lang.String>", fqn(component, "names"));
        assertEquals("java.util.Set<demo.PairSet.Pair<java.lang.String,java.lang.String>>",
                fqn(component, "pairs"),
                "a qualified nested type resolves through its outer name; the engine's type text "
                        + "normalises the comma inside type arguments");
        assertEquals("demo.Widget", fqn(component, "widget"));
        assertEquals("demo.util.Marker", fqn(component, "marker"),
                "a wildcard-imported same-tree type resolves through the package index");
    }

    @Test
    void moduleProvidesRecordScopeStaticnessAndMultibindings() throws Exception {
        ModuleSource module = module(BASIC, "demo.AppModule");

        assertFalse(module.abstractModule());
        assertEquals(List.of("provideWidget", "provideDep", "provideWidgetService", "upcast",
                        "nameContrib", "appName"),
                module.provides().stream().map(ProvidesSource::name).toList());

        ProvidesSource scoped = provides(module, "provideWidget");
        assertTrue(scoped.singleton());
        assertFalse(scoped.isStatic());
        assertEquals("demo.Widget", scoped.returnTypeFqn());
        assertEquals(1, scoped.parameters().size());
        assertEquals("demo.Dep", scoped.parameters().get(0).typeFqn());

        ProvidesSource unscoped = provides(module, "provideDep");
        assertFalse(unscoped.singleton());
        assertTrue(unscoped.parameters().isEmpty());

        ProvidesSource elements = provides(module, "nameContrib");
        assertTrue(elements.isStatic());
        assertTrue(elements.elementsIntoSet());
        assertEquals("java.util.Set<java.lang.String>", elements.returnTypeFqn());

        ProvidesSource intoSet = provides(module, "appName");
        assertTrue(intoSet.isStatic());
        assertTrue(intoSet.intoSet());
        assertEquals("java.lang.String", intoSet.returnTypeFqn());
    }

    @Test
    void lazyParameterIsRecordedAsWrapperWithInnerType() throws Exception {
        ProvidesSource lazy = provides(module(BASIC, "demo.AppModule"), "provideWidgetService");

        assertEquals(1, lazy.parameters().size());
        ParameterSource parameter = lazy.parameters().get(0);
        assertEquals("dagger.Lazy", parameter.wrapper());
        assertEquals("demo.Widget", parameter.wrapperInnerTypeFqn());
        assertNull(parameter.qualifier());
    }

    @Test
    void upcastProvidesKeepsReturnAndParameterTypesApart() throws Exception {
        ProvidesSource upcast = provides(module(BASIC, "demo.AppModule"), "upcast");

        assertEquals("demo.Upcast", upcast.returnTypeFqn());
        assertEquals("demo.Dep", upcast.parameters().get(0).typeFqn());
    }

    @Test
    void bindsModuleIsAbstractWithOneBinds() throws Exception {
        ModuleSource module = module(BASIC, "demo.ExtraModule");

        assertTrue(module.abstractModule());
        assertTrue(module.provides().isEmpty());
        assertEquals(1, module.binds().size());
        assertEquals("demo.Other", module.binds().get(0).returnTypeFqn());
        assertEquals("demo.OtherImpl", module.binds().get(0).parameter().typeFqn());
        assertTrue(module.binds().get(0).singleton());
    }

    @Test
    void componentBuilderRecordsBindsInstancesAndQualifiers() throws Exception {
        ComponentSource component = component(BASIC, "demo.OrgComponent");

        assertNotNull(component.builder());
        List<BuilderMethodSource> methods = component.builder().methods();
        assertEquals(List.of("orgId", "mainApp", "build"),
                methods.stream().map(BuilderMethodSource::name).toList());

        BuilderMethodSource orgId = methods.get(0);
        assertTrue(orgId.bindsInstance());
        assertNotNull(orgId.instanceParameter());
        assertEquals("java.lang.Long", orgId.instanceParameter().typeFqn());
        assertEquals("javax.inject.Named", orgId.instanceParameter().qualifier().annotationFqn());
        assertEquals("orgId", orgId.instanceParameter().qualifier().value());

        BuilderMethodSource mainApp = methods.get(1);
        assertTrue(mainApp.bindsInstance());
        assertEquals("demo.AppComponent", mainApp.instanceParameter().typeFqn());
        assertNull(mainApp.instanceParameter().qualifier());

        BuilderMethodSource build = methods.get(2);
        assertFalse(build.bindsInstance());
        assertNull(build.instanceParameter());
    }

    @Test
    void injectTypesRecordConstructorParametersAndClassScope() throws Exception {
        DaggerDiscovery.Result result = DaggerDiscovery.discover(BASIC);

        InjectSource widget = result.injectTypes().stream()
                .filter(type -> type.fqn().equals("demo.Widget")).findFirst().orElseThrow();
        assertFalse(widget.singleton());
        assertEquals(1, widget.constructorParameters().size());
        assertEquals("demo.Dep", widget.constructorParameters().get(0).typeFqn());

        InjectSource dep = result.injectTypes().stream()
                .filter(type -> type.fqn().equals("demo.Dep")).findFirst().orElseThrow();
        assertTrue(dep.singleton());
        assertTrue(dep.constructorParameters().isEmpty());
    }

    @Test
    void generatedFilesAreNeverRead() throws Exception {
        DaggerDiscovery.Result result = DaggerDiscovery.discover(BASIC);

        assertTrue(result.injectTypes().stream().noneMatch(type -> type.fqn().equals("demo.Generated")),
                "a DEC-035-marked file is generated output, not a source to read");
    }

    @Test
    void refusalsFixtureReportsEveryOutOfScopeFeature() throws Exception {
        DaggerDiscovery.Result result = DaggerDiscovery.discover(REFUSALS);

        assertTrue(result.divergences().stream().anyMatch(line ->
                        line.startsWith("component_dependencies") && line.contains("demo.RefusedComponent")),
                result.divergences().toString());
        assertTrue(result.divergences().stream().anyMatch(line ->
                        line.startsWith("field_injection") && line.contains("demo.FieldInjected")),
                result.divergences().toString());
        assertTrue(result.divergences().stream().anyMatch(line ->
                        line.startsWith("method_injection") && line.contains("demo.MethodInjected")),
                result.divergences().toString());
        assertTrue(result.divergences().stream().anyMatch(line ->
                        line.startsWith("map_multibinding") && line.contains("mapContrib")),
                result.divergences().toString());
        assertTrue(result.divergences().stream().anyMatch(line ->
                        line.startsWith("unsupported_qualifier") && line.contains("MyQualifier")),
                result.divergences().toString());
    }

    @Test
    void refusedBindingsAreDroppedNotGuessed() throws Exception {
        DaggerDiscovery.Result result = DaggerDiscovery.discover(REFUSALS);

        ModuleSource mapBinding = module(REFUSALS, "demo.MapBinding");
        assertTrue(mapBinding.provides().isEmpty(), "the @IntoMap provides is dropped");

        ModuleSource custom = module(REFUSALS, "demo.CustomQualifierModule");
        assertEquals(1, custom.provides().size());
        ParameterSource parameter = custom.provides().get(0).parameters().get(0);
        assertNull(parameter.qualifier(), "the unknown qualifier leaves the parameter unqualified");

        assertEquals(List.of("demo.Widget"),
                result.injectTypes().stream().map(InjectSource::fqn).toList());
    }

    @Test
    void typePositionAnnotationsFollowDaggerScope() throws Exception {
        DaggerDiscovery.Result result = DaggerDiscovery.discover(TYPE_ANNOTATIONS);

        assertEquals(List.of("demo.DaggerMarked", "demo.ThirdPartyMarked"),
                result.injectTypes().stream().map(InjectSource::fqn).toList(),
                "both types are kept: an annotation never removes an @Inject constructor");
        assertTrue(result.divergences().stream().anyMatch(line ->
                        line.startsWith("unsupported_type_annotation") && line.contains("demo.DaggerMarked")),
                "a dagger.* annotation at the type position is an unsupported feature: "
                        + result.divergences());
        assertTrue(result.divergences().stream().noneMatch(line -> line.contains("ThirdPartyMarked")),
                "a third-party type annotation cannot alter the binding graph and is ignored "
                        + "exactly as Dagger ignores it: " + result.divergences());
    }

    private static ComponentSource component(Path root, String fqn) throws Exception {
        return DaggerDiscovery.discover(root).components().stream()
                .filter(component -> component.fqn().equals(fqn)).findFirst().orElseThrow();
    }

    private static ModuleSource module(Path root, String fqn) throws Exception {
        return DaggerDiscovery.discover(root).modules().stream()
                .filter(module -> module.fqn().equals(fqn)).findFirst().orElseThrow();
    }

    private static ProvidesSource provides(ModuleSource module, String name) {
        return module.provides().stream()
                .filter(provides -> provides.name().equals(name)).findFirst().orElseThrow();
    }

    private static String fqn(ComponentSource component, String accessorName) {
        return component.accessors().stream()
                .filter(accessor -> accessor.name().equals(accessorName))
                .map(accessor -> accessor.typeFqn()).findFirst().orElseThrow();
    }
}