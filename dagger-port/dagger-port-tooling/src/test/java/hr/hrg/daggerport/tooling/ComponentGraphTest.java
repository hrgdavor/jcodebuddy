package hr.hrg.daggerport.tooling;

import hr.hrg.daggerport.tooling.model.Binding;
import hr.hrg.daggerport.tooling.model.BindingKey;
import hr.hrg.daggerport.tooling.model.ComponentGraph;
import hr.hrg.daggerport.tooling.model.GraphAssembler;
import hr.hrg.daggerport.tooling.model.Multibinding;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.InjectSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.ModuleSource;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The graph slice: the {@code graph} fixture assembles into a clean component graph — provides,
 * binds, binds-instance, multibindings, a Lazy wrapper, a qualified parameter, a registered
 * binding shadowing an {@code @Inject} constructor and component self-injection all resolve —
 * and the {@code graphconflicts} fixture reports every graph-level refusal without guessing.
 */
class ComponentGraphTest {

    private static final Path GRAPH = Path.of("src/test/resources/fixtures/graph/src");
    private static final Path CONFLICTS = Path.of("src/test/resources/fixtures/graphconflicts/src");

    @Test
    void cleanGraphAssemblesWithNoDivergences() throws Exception {
        ComponentGraph graph = graph(GRAPH, "demo.GraphComponent");

        assertTrue(graph.divergences().isEmpty(), graph.divergences().toString());
        assertEquals(List.of("demo.GraphModule", "demo.GraphBindModule"),
                graph.wiredModules().stream().map(ModuleSource::fqn).toList(),
                "modules in the order @Component names them");

        assertEquals(List.of("demo.Marker", "demo.Note", "demo.OrgContext", "demo.Tag",
                        "demo.Widget", "java.lang.Long", "java.lang.String"),
                graph.bindings().keySet().stream().map(BindingKey::typeFqn).toList());

        Binding.Provides widget = assertInstanceOf(Binding.Provides.class,
                graph.bindings().get(BindingKey.of("demo.Widget")));
        assertEquals("demo.GraphModule", widget.module().fqn());
        assertEquals("provideWidget", widget.provides().name());
        assertTrue(widget.provides().singleton());

        Binding.Provides tag = assertInstanceOf(Binding.Provides.class,
                graph.bindings().get(BindingKey.of("demo.Tag")));
        assertEquals("provideTag", tag.provides().name(),
                "the registered binding shadows the @Inject constructor of Tag, silently");

        Binding.Binds marker = assertInstanceOf(Binding.Binds.class,
                graph.bindings().get(BindingKey.of("demo.Marker")));
        assertEquals(BindingKey.of("demo.MarkerImpl"), marker.delegateKey());

        BindingKey namedLong = new BindingKey("java.lang.Long", "javax.inject.Named", "orgId");
        Binding.Instance orgId = assertInstanceOf(Binding.Instance.class,
                graph.bindings().get(namedLong));
        assertEquals("orgId", orgId.parameter().name());

        Multibinding labels = graph.multibindings().get(
                BindingKey.of("java.util.Set<java.lang.String>"));
        assertEquals(List.of("label"),
                labels.contributions().stream()
                        .map(contribution -> contribution.provides().name()).toList());
        assertEquals("demo.GraphModule", labels.contributions().get(0).module().fqn());

        Multibinding tags = graph.multibindings().get(BindingKey.of("java.util.Set<demo.Tag>"));
        assertEquals("tagSet", tags.contributions().get(0).provides().name());
        assertTrue(tags.contributions().get(0).elementsIntoSet());

        assertEquals(List.of("demo.ComponentAware", "demo.MarkerImpl", "demo.Service"),
                graph.constructorTypes().stream().map(InjectSource::fqn).toList(),
                "the closure reaches the constructor types through provides, binds, Lazy and "
                        + "a qualified parameter; the shadowed Tag constructor and the "
                        + "self-injected ComponentAware's component are not constructor types");
    }

    @Test
    void conflictFixtureReportsEveryGraphLevelRefusal() throws Exception {
        ComponentGraph graph = graph(CONFLICTS, "demo.ConflictedComponent");

        List<String> divergences = graph.divergences();
        assertEquals(4, divergences.size(), divergences.toString());
        assertTrue(divergences.stream().anyMatch(line -> line.startsWith("duplicate_binding")
                        && line.contains("demo.Widget") && line.contains("otherWidget")),
                divergences.toString());
        assertTrue(divergences.stream().anyMatch(line -> line.startsWith("multibinding_conflict")
                        && line.contains("java.util.Set<java.lang.String>")),
                divergences.toString());
        assertTrue(divergences.stream().anyMatch(line -> line.startsWith("elements_into_set_shape")
                        && line.contains("badElements")),
                divergences.toString());
        assertTrue(divergences.stream().anyMatch(line -> line.startsWith("missing_binding")
                        && line.contains("java.lang.String")),
                divergences.toString());

        Binding.Provides widget = assertInstanceOf(Binding.Provides.class,
                graph.bindings().get(BindingKey.of("demo.Widget")));
        assertEquals("widget", widget.provides().name(), "the first binding for a key wins");
        assertTrue(graph.multibindings().isEmpty(), "the conflicting contribution was dropped");
    }

    private static ComponentGraph graph(Path root, String componentFqn) throws Exception {
        DaggerDiscovery.Result discovery = DaggerDiscovery.discover(root);
        return GraphAssembler.assembleAll(discovery).stream()
                .filter(graph -> graph.component().fqn().equals(componentFqn))
                .findFirst().orElseThrow();
    }
}