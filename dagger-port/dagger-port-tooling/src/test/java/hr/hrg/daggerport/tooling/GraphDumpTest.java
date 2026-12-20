package hr.hrg.daggerport.tooling;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * GraphDump's contract over the existing feature fixtures: the JSON shape (every binding kind,
 * qualifier, scope, multibinding flavour, builder instance, and the eager/lazy dependency
 * split), the three cycle views — a lazy-only cycle reported as lazy breakers ({@code cyc}), an
 * eager cycle reported as such ({@code cycmb}), and no cycles at all ({@code graph}) — plus the
 * analysis-only contract that a diverging fixture still dumps with exit 0
 * ({@code graphconflicts}), and that the output is deterministic.
 *
 * <p>The hand-rolled writer is checked by parsing its output back with {@link MiniJson}: if the
 * dump is not valid JSON, every test in this class fails at parse time.</p>
 */
class GraphDumpTest {

    private static final String FIXTURES = "src/test/resources/fixtures/";

    @Test
    @SuppressWarnings("unchecked")
    void graphFixtureDumpsTheFullShape(@TempDir Path tmp) throws Exception {
        Map<String, Object> root = dump("graph", tmp);
        assertEquals(1L, root.get("componentCount"));
        assertEquals(List.of(), root.get("divergences"));
        Map<String, Object> totals = (Map<String, Object>) root.get("totals");
        assertEquals(7L, totals.get("bindings"));
        assertEquals(2L, totals.get("multibindings"));
        assertEquals(3L, totals.get("constructorTypes"));

        Map<String, Object> comp = component(root, "GraphComponent");
        assertEquals("demo.GraphComponent", comp.get("fqn"));
        assertEquals(true, comp.get("singleton"));
        assertEquals(true, comp.get("selfInjected"));
        assertEquals(7, ((List<Object>) comp.get("accessors")).size());
        List<Object> modules = (List<Object>) comp.get("modules");
        assertEquals(2, modules.size());
        List<String> moduleNames = modules.stream()
                .map(o -> (String) ((Map<String, Object>) o).get("name")).sorted().toList();
        assertEquals(List.of("GraphBindModule", "GraphModule"), moduleNames);

        Map<String, Object> builder = (Map<String, Object>) comp.get("builder");
        assertNotNull(builder, "the @Component.Builder must be dumped");
        assertEquals("demo.GraphComponent.Builder", builder.get("fqn"));
        List<Object> builderMethods = (List<Object>) builder.get("methods");
        assertEquals(3, builderMethods.size());
        Map<String, Object> orgIdMethod = builderMethod(builderMethods, "orgId");
        assertEquals(true, orgIdMethod.get("bindsInstance"));
        assertEquals("java.lang.Long", orgIdMethod.get("typeFqn"));

        // a @Provides binding with eager and lazy dependencies side by side
        Map<String, Object> widget = binding(comp, "demo.Widget");
        assertEquals("provides", widget.get("kind"));
        assertEquals("singleton", widget.get("scope"));
        assertEquals("demo.GraphModule", provider(widget).get("module"));
        assertEquals("provideWidget", provider(widget).get("method"));
        assertEquals(List.of("demo.Service", "java.lang.String"), widget.get("dependsOn"));
        assertEquals(List.of("demo.Tag"), widget.get("lazyDependsOn"));
        assertEquals(true, widget.get("reached"));

        // a @Binds binding delegates eagerly to its implementation
        Map<String, Object> marker = binding(comp, "demo.Marker");
        assertEquals("binds", marker.get("kind"));
        assertEquals("singleton", marker.get("scope"));
        assertEquals("demo.MarkerImpl", marker.get("delegate"));
        assertEquals(List.of("demo.MarkerImpl"), marker.get("dependsOn"));
        assertEquals(List.of(), marker.get("lazyDependsOn"));

        // builder instances are bindings too; the qualified one carries its qualifier
        assertEquals("instance", binding(comp, "demo.Note").get("kind"));
        Map<String, Object> orgId = binding(comp, "java.lang.Long");
        assertEquals("instance", orgId.get("kind"));
        Map<String, Object> qualifier = (Map<String, Object>) orgId.get("qualifier");
        assertEquals("javax.inject.Named", qualifier.get("annotation"));
        assertEquals("orgId", qualifier.get("value"));

        // both multibinding flavours: @IntoSet and @ElementsIntoSet
        List<Object> multibindings = (List<Object>) comp.get("multibindings");
        assertEquals(2, multibindings.size());
        Map<String, Object> labelContribution =
                contribution(multibinding(multibindings, "java.util.Set<java.lang.String>"), 0);
        assertEquals("label", labelContribution.get("method"));
        assertEquals(false, labelContribution.get("elementsIntoSet"));
        Map<String, Object> tagSetContribution =
                contribution(multibinding(multibindings, "java.util.Set<demo.Tag>"), 0);
        assertEquals("tagSet", tagSetContribution.get("method"));
        assertEquals(true, tagSetContribution.get("elementsIntoSet"));

        // Tag's @Inject constructor is shadowed by its @Provides binding, so only the
        // constructors the closure actually instantiates are listed
        Map<String, Object> counts = (Map<String, Object>) comp.get("counts");
        assertEquals(7L, counts.get("bindings"));
        assertEquals(2L, counts.get("multibindings"));
        assertEquals(3L, counts.get("constructorTypes"));
        assertEquals(7L, counts.get("reachedBindings"));
        assertEquals(2L, counts.get("reachedMultibindings"));
        Map<String, Object> service = constructorType(comp, "demo.Service");
        assertEquals(List.of("demo.Tag"), service.get("dependsOn"));
        assertEquals(List.of(), service.get("lazyDependsOn"));
        assertEquals(List.of("demo.GraphComponent"),
                constructorType(comp, "demo.ComponentAware").get("dependsOn"));

        Map<String, Object> cycles = cyclesFor(root, "GraphComponent");
        assertEquals(List.of(), cycles.get("eager"));
        assertEquals(List.of(), cycles.get("full"));
        assertEquals(List.of(), cycles.get("lazyEdgesOnCycles"));
    }

    @Test
    void cycFixtureSeparatesLazyEdgesFromEagerOnes(@TempDir Path tmp) throws Exception {
        Map<String, Object> root = dump("cyc", tmp);
        Map<String, Object> comp = component(root, "CycComponent");

        // AlphaImpl's only constructor dependency is lazy: Lazy<Beta>
        Map<String, Object> alphaImpl = constructorType(comp, "demo.AlphaImpl");
        assertEquals(List.of(), alphaImpl.get("dependsOn"));
        assertEquals(List.of("demo.Beta"), alphaImpl.get("lazyDependsOn"));

        // the provides bindings depend lazily on the impls they wrap
        assertEquals(List.of("demo.AlphaImpl"), binding(comp, "demo.Alpha").get("lazyDependsOn"));
        assertEquals(List.of("demo.BetaImpl"), binding(comp, "demo.Beta").get("lazyDependsOn"));

        Map<String, Object> cycles = cyclesFor(root, "CycComponent");
        // no eager cycle: the only eager edge is BetaImpl -> Alpha
        assertEquals(List.of(), cycles.get("eager"));
        // the full graph is one four-node cluster:
        // Alpha -> AlphaImpl -> Beta -> BetaImpl -> Alpha
        assertEquals(List.of(List.of("demo.Alpha", "demo.AlphaImpl", "demo.Beta", "demo.BetaImpl")),
                cycles.get("full"));
        // the three lazy edges on that cycle are the load-bearing laziness
        List<Object> breakers = (List<Object>) cycles.get("lazyEdgesOnCycles");
        assertEquals(3, breakers.size());
        assertBreaker(breakers.get(0), "demo.Alpha", "demo.AlphaImpl");
        assertBreaker(breakers.get(1), "demo.AlphaImpl", "demo.Beta");
        assertBreaker(breakers.get(2), "demo.Beta", "demo.BetaImpl");
    }

    @Test
    void cycmbFixtureReportsTheEagerCycle(@TempDir Path tmp) throws Exception {
        Map<String, Object> root = dump("cycmb", tmp);
        Map<String, Object> comp = component(root, "CycMbComponent");
        // Tag -> its handlers and the Set<String> multibinding, and back from each of them
        assertEquals(List.of("demo.HandlerA", "demo.HandlerB", "java.util.Set<java.lang.String>"),
                binding(comp, "demo.Tag").get("dependsOn"));
        Map<String, Object> cycles = cyclesFor(root, "CycMbComponent");
        List<Object> cluster = List.of("demo.HandlerA", "demo.HandlerB", "demo.Tag",
                "java.util.Set<java.lang.String>");
        assertEquals(List.of(cluster), cycles.get("eager"));
        assertEquals(List.of(cluster), cycles.get("full"));
        assertEquals(List.of(), cycles.get("lazyEdgesOnCycles"));
    }

    @Test
    void conflictFixtureReportsDivergencesWithoutRefusing(@TempDir Path tmp) throws Exception {
        Map<String, Object> root = dump("graphconflicts", tmp);
        List<Object> divergences = (List<Object>) root.get("divergences");
        assertEquals(4, divergences.size());
        for (String kind : List.of("duplicate_binding", "multibinding_conflict",
                "elements_into_set_shape", "missing_binding")) {
            assertTrue(divergences.stream().anyMatch(d -> d.toString().startsWith(kind)),
                    "expected a " + kind + " divergence in " + divergences);
        }
        // first registration wins for the duplicated binding
        Map<String, Object> comp = component(root, "ConflictedComponent");
        assertEquals("widget", provider(binding(comp, "demo.Widget")).get("method"));
    }

    @Test
    void outputIsDeterministic(@TempDir Path tmp) throws Exception {
        Path first = tmp.resolve("first.json");
        Path second = tmp.resolve("second.json");
        assertEquals(0, GraphDump.run(new String[]{"--source-root", FIXTURES + "graph/src",
                "--out", first.toString()}));
        assertEquals(0, GraphDump.run(new String[]{"--source-root", FIXTURES + "graph/src",
                "--out", second.toString()}));
        assertEquals(Files.readString(first), Files.readString(second));
    }

    @Test
    void missingRequiredArgumentsExitWithUsage() throws Exception {
        assertEquals(2, GraphDump.run(new String[]{"--source-root", FIXTURES + "graph/src"}));
        assertEquals(2, GraphDump.run(new String[]{"--out", "x.json"}));
    }

    // ---- helpers -------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private static Map<String, Object> dump(String fixture, Path tmp) throws Exception {
        Path out = tmp.resolve(fixture + ".json");
        int code = GraphDump.run(new String[]{
                "--source-root", FIXTURES + fixture + "/src", "--out", out.toString()});
        assertEquals(0, code);
        return (Map<String, Object>) MiniJson.parse(Files.readString(out));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> component(Map<String, Object> root, String name) {
        for (Object o : (List<Object>) root.get("components")) {
            Map<String, Object> c = (Map<String, Object>) o;
            if (name.equals(c.get("name"))) {
                return c;
            }
        }
        throw new AssertionError("component not found: " + name);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> binding(Map<String, Object> comp, String type) {
        for (Object o : (List<Object>) comp.get("bindings")) {
            Map<String, Object> b = (Map<String, Object>) o;
            if (type.equals(b.get("type"))) {
                return b;
            }
        }
        throw new AssertionError("binding not found: " + type);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> provider(Map<String, Object> binding) {
        return (Map<String, Object>) binding.get("provider");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> multibinding(List<Object> multibindings, String type) {
        for (Object o : multibindings) {
            Map<String, Object> mb = (Map<String, Object>) o;
            if (type.equals(mb.get("type"))) {
                return mb;
            }
        }
        throw new AssertionError("multibinding not found: " + type);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> contribution(Map<String, Object> multibinding, int index) {
        return (Map<String, Object>) ((List<Object>) multibinding.get("contributions")).get(index);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> builderMethod(List<Object> methods, String name) {
        for (Object o : methods) {
            Map<String, Object> m = (Map<String, Object>) o;
            if (name.equals(m.get("name"))) {
                return m;
            }
        }
        throw new AssertionError("builder method not found: " + name);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> constructorType(Map<String, Object> comp, String fqn) {
        for (Object o : (List<Object>) comp.get("constructorTypes")) {
            Map<String, Object> c = (Map<String, Object>) o;
            if (fqn.equals(c.get("fqn"))) {
                return c;
            }
        }
        throw new AssertionError("constructor type not found: " + fqn);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cyclesFor(Map<String, Object> root, String component) {
        Map<String, Object> cycles = (Map<String, Object>) root.get("cycles");
        Map<String, Object> info = (Map<String, Object>) cycles.get(component);
        assertNotNull(info, "cycles section missing for " + component);
        return info;
    }

    @SuppressWarnings("unchecked")
    private static void assertBreaker(Object breaker, String from, String to) {
        Map<String, Object> b = (Map<String, Object>) breaker;
        assertEquals(from, b.get("from"));
        assertEquals(to, b.get("to"));
        assertEquals("dagger.Lazy", b.get("wrapper"));
    }

    // ---- a minimal JSON parser, so the hand-rolled writer is proven by parsing

    /** Recursive-descent JSON parser: objects become {@code Map<String,Object>}, arrays
     *  {@code List<Object>}, numbers {@code Long}/{@code Double}, strings {@code String}. */
    static final class MiniJson {
        private final String text;
        private int i;

        private MiniJson(String text) {
            this.text = text;
        }

        static Object parse(String json) {
            MiniJson parser = new MiniJson(json);
            Object value = parser.value();
            parser.whitespace();
            if (parser.i != parser.text.length()) {
                throw new AssertionError("trailing content at " + parser.i);
            }
            return value;
        }

        private Object value() {
            whitespace();
            if (i >= text.length()) {
                throw new AssertionError("unexpected end of input");
            }
            return switch (text.charAt(i)) {
                case '{' -> object();
                case '[' -> array();
                case '"' -> string();
                case 't' -> literal("true", Boolean.TRUE);
                case 'f' -> literal("false", Boolean.FALSE);
                case 'n' -> literal("null", null);
                default -> number();
            };
        }

        private Map<String, Object> object() {
            Map<String, Object> map = new LinkedHashMap<>();
            i++;
            whitespace();
            if (text.charAt(i) == '}') {
                i++;
                return map;
            }
            while (true) {
                whitespace();
                String key = string();
                whitespace();
                if (text.charAt(i) != ':') {
                    throw new AssertionError("expected ':' at " + i);
                }
                i++;
                map.put(key, value());
                whitespace();
                char c = text.charAt(i++);
                if (c == '}') {
                    return map;
                }
                if (c != ',') {
                    throw new AssertionError("expected ',' or '}' at " + (i - 1));
                }
            }
        }

        private List<Object> array() {
            List<Object> list = new ArrayList<>();
            i++;
            whitespace();
            if (text.charAt(i) == ']') {
                i++;
                return list;
            }
            while (true) {
                list.add(value());
                whitespace();
                char c = text.charAt(i++);
                if (c == ']') {
                    return list;
                }
                if (c != ',') {
                    throw new AssertionError("expected ',' or ']' at " + (i - 1));
                }
            }
        }

        private String string() {
            if (text.charAt(i) != '"') {
                throw new AssertionError("expected a string at " + i);
            }
            i++;
            StringBuilder sb = new StringBuilder();
            while (true) {
                char c = text.charAt(i++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c != '\\') {
                    sb.append(c);
                    continue;
                }
                char escape = text.charAt(i++);
                switch (escape) {
                    case '"' -> sb.append('"');
                    case '\\' -> sb.append('\\');
                    case '/' -> sb.append('/');
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'u' -> {
                        sb.append((char) Integer.parseInt(text.substring(i, i + 4), 16));
                        i += 4;
                    }
                    default -> throw new AssertionError("bad escape at " + (i - 2));
                }
            }
        }

        private Object literal(String word, Object value) {
            if (!text.startsWith(word, i)) {
                throw new AssertionError("expected " + word + " at " + i);
            }
            i += word.length();
            return value;
        }

        private Object number() {
            int start = i;
            while (i < text.length() && "+-0123456789.eE".indexOf(text.charAt(i)) >= 0) {
                i++;
            }
            String token = text.substring(start, i);
            if (token.isEmpty()) {
                throw new AssertionError("expected a value at " + start);
            }
            if (token.indexOf('.') < 0 && token.indexOf('e') < 0 && token.indexOf('E') < 0) {
                return Long.parseLong(token);
            }
            return Double.parseDouble(token);
        }

        private void whitespace() {
            while (i < text.length() && Character.isWhitespace(text.charAt(i))) {
                i++;
            }
        }
    }
}