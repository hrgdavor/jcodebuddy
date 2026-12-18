package hr.hrg.daggerport.tooling;

import hr.hrg.daggerport.tooling.model.Binding;
import hr.hrg.daggerport.tooling.model.BindingKey;
import hr.hrg.daggerport.tooling.model.ComponentGraph;
import hr.hrg.daggerport.tooling.model.GraphAssembler;
import hr.hrg.daggerport.tooling.model.Multibinding;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.AccessorSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.BuilderMethodSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.BuilderSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.ComponentSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.InjectSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.ModuleSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.ParameterSource;
import hr.hrg.daggerport.tooling.read.TypeOracle;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Exports the resolved Dagger component graph as machine-readable JSON — the migration input for
 * hipster-ioc (plan step 9). It reuses the same discovery and assembly the code generator uses
 * ({@link DaggerDiscovery} + {@link GraphAssembler}), then serialises each {@link ComponentGraph}
 * instead of emitting Java: components and their wired modules, every binding (kind, scope,
 * qualifier, provider, delegate, and the types it depends on), {@code Set} multibindings with their
 * contributions, the {@code @Inject} constructor types with their constructor dependencies, which
 * bindings the accessor closure actually reaches, and the dependency cycles (strongly connected
 * components) the closure contains.
 *
 * <p>The dump is analysis-only: unlike {@link DaggerPortGenerator} it never refuses on a divergence
 * — divergences are reported inside the JSON so the graph stays useful even when a feature is only
 * partially modelled. The output is deterministic (no timestamps) so it can be diffed.</p>
 *
 * <p>Usage: {@code GraphDump --source-root <dir> --out <file.json> [--classpath <path>] [--compact]}</p>
 */
public final class GraphDump {

    private GraphDump() {
    }

    public static void main(String[] args) {
        int exit;
        try {
            exit = run(args);
        } catch (Exception e) {
            System.err.println("[graph-dump] " + e.getMessage());
            exit = 2;
        }
        System.exit(exit);
    }

    /** The CLI as a function, so tests can run it without exiting the JVM. */
    public static int run(String[] args) throws IOException {
        Path sourceRoot = null;
        Path out = null;
        String classpath = null;
        boolean compact = false;

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--source-root" -> {
                    if (++i >= args.length) return usage("--source-root needs a value");
                    sourceRoot = Path.of(args[i]);
                }
                case "--out" -> {
                    if (++i >= args.length) return usage("--out needs a value");
                    out = Path.of(args[i]);
                }
                case "--classpath" -> {
                    if (++i >= args.length) return usage("--classpath needs a value");
                    classpath = args[i];
                }
                case "--compact" -> compact = true;
                case "--version" -> {
                    System.out.println("dagger-port-tooling " + DaggerPortGenerator.VERSION);
                    return 0;
                }
                case "--help", "-h" -> {
                    printUsage();
                    return 0;
                }
                default -> {
                    return usage("unknown argument: " + args[i]);
                }
            }
        }

        if (sourceRoot == null || out == null) {
            return usage("both --source-root and --out are required");
        }
        if (!Files.isDirectory(sourceRoot)) {
            return usage("not a source directory: " + sourceRoot);
        }

        TypeOracle oracle = oracleOf(classpath);
        DaggerDiscovery.Result discovery = DaggerDiscovery.discover(sourceRoot, oracle);
        List<ComponentGraph> graphs = GraphAssembler.assembleAll(discovery);

        Map<String, Object> schema = buildSchema(sourceRoot, discovery, graphs);
        String json = toJson(schema, compact);
        if (out.getParent() != null) {
            Files.createDirectories(out.getParent());
        }
        Files.writeString(out, json, StandardCharsets.UTF_8);

        int bindings = 0;
        int multibindings = 0;
        int constructorTypes = 0;
        int cycles = 0;
        for (ComponentGraph graph : graphs) {
            bindings += graph.bindings().size();
            multibindings += graph.multibindings().size();
            constructorTypes += graph.constructorTypes().size();
            cycles += findCycles(dependencyGraph(graph)).size();
        }
        System.out.println("[graph-dump] components=" + graphs.size()
                + " bindings=" + bindings
                + " multibindings=" + multibindings
                + " constructorTypes=" + constructorTypes
                + " cycles=" + cycles
                + " divergences=" + (discovery.divergences().size() + graphs.stream()
                        .mapToInt(g -> g.divergences().size()).sum())
                + " out=" + out);
        return 0;
    }

    // ---- schema ------------------------------------------------------------

    static Map<String, Object> buildSchema(Path sourceRoot, DaggerDiscovery.Result discovery,
                                           List<ComponentGraph> graphs) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("generator", "dagger-port-tooling " + DaggerPortGenerator.VERSION);
        root.put("sourceRoot", sourceRoot.toString());
        root.put("componentCount", graphs.size());

        List<Object> components = new ArrayList<>();
        int bindings = 0;
        int multibindings = 0;
        int constructorTypes = 0;
        for (ComponentGraph graph : graphs) {
            components.add(componentSchema(graph));
            bindings += graph.bindings().size();
            multibindings += graph.multibindings().size();
            constructorTypes += graph.constructorTypes().size();
        }
        root.put("components", components);

        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("bindings", bindings);
        totals.put("multibindings", multibindings);
        totals.put("constructorTypes", constructorTypes);
        root.put("totals", totals);

        List<Object> divergences = new ArrayList<>(discovery.divergences());
        for (ComponentGraph graph : graphs) {
            divergences.addAll(graph.divergences());
        }
        root.put("divergences", divergences);

        Map<String, Object> cycles = new LinkedHashMap<>();
        for (ComponentGraph graph : graphs) {
            List<Object> componentCycles = new ArrayList<>();
            for (List<String> scc : findCycles(dependencyGraph(graph))) {
                componentCycles.add(scc);
            }
            if (!componentCycles.isEmpty()) {
                cycles.put(graph.component().simpleName(), componentCycles);
            }
        }
        root.put("cycles", cycles);
        return root;
    }

    static Map<String, Object> componentSchema(ComponentGraph graph) {
        ComponentSource component = graph.component();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", component.simpleName());
        m.put("fqn", component.fqn());
        m.put("package", component.packageName());
        m.put("singleton", component.singleton());
        m.put("selfInjected", graph.selfInjected());
        m.put("sourcePath", component.sourcePath());

        List<Object> accessors = new ArrayList<>();
        for (AccessorSource accessor : component.accessors()) {
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("name", accessor.name());
            a.put("type", accessor.typeText());
            a.put("typeFqn", accessor.typeFqn());
            accessors.add(a);
        }
        m.put("accessors", accessors);
        m.put("builder", builderSchema(component.builder()));

        List<Object> modules = new ArrayList<>();
        for (ModuleSource module : graph.wiredModules()) {
            Map<String, Object> mod = new LinkedHashMap<>();
            mod.put("name", module.simpleName());
            mod.put("fqn", module.fqn());
            mod.put("package", module.packageName());
            mod.put("abstract", module.abstractModule());
            mod.put("sourcePath", module.sourcePath());
            modules.add(mod);
        }
        m.put("modules", modules);

        Set<BindingKey> reachedBindings = graph.reachedBindings().keySet();
        List<Object> bindings = new ArrayList<>();
        // bindings() is already in key order; iterate it directly for deterministic output.
        for (Map.Entry<BindingKey, Binding> entry : graph.bindings().entrySet()) {
            bindings.add(bindingSchema(entry.getKey(), entry.getValue(),
                    reachedBindings.contains(entry.getKey()), component.fqn()));
        }
        m.put("bindings", bindings);

        Set<BindingKey> reachedMultibindings = graph.reachedMultibindings().keySet();
        List<Object> multis = new ArrayList<>();
        for (Map.Entry<BindingKey, Multibinding> entry : graph.multibindings().entrySet()) {
            multis.add(multibindingSchema(entry.getValue(), reachedMultibindings.contains(entry.getKey())));
        }
        m.put("multibindings", multis);

        List<Object> constructors = new ArrayList<>();
        for (InjectSource inject : graph.constructorTypes()) {
            constructors.add(constructorSchema(inject));
        }
        m.put("constructorTypes", constructors);

        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("bindings", graph.bindings().size());
        counts.put("multibindings", graph.multibindings().size());
        counts.put("constructorTypes", graph.constructorTypes().size());
        counts.put("reachedBindings", graph.reachedBindings().size());
        counts.put("reachedMultibindings", graph.reachedMultibindings().size());
        m.put("counts", counts);
        return m;
    }

    static Map<String, Object> bindingSchema(BindingKey key, Binding binding, boolean reached,
                                             String componentFqn) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", key.typeFqn());
        m.put("qualifier", qualifierSchema(key));
        m.put("reached", reached);
        List<Object> dependsOn = new ArrayList<>();
        switch (binding) {
            case Binding.Provides provides -> {
                m.put("kind", "provides");
                m.put("scope", provides.provides().singleton() ? "singleton" : "none");
                Map<String, Object> provider = new LinkedHashMap<>();
                provider.put("module", provides.module().fqn());
                provider.put("method", provides.provides().name());
                m.put("provider", provider);
                m.put("delegate", null);
                for (ParameterSource parameter : provides.provides().parameters()) {
                    dependsOn.add(resolvedType(parameter));
                }
            }
            case Binding.Binds binds -> {
                m.put("kind", "binds");
                m.put("scope", binds.binds().singleton() ? "singleton" : "none");
                Map<String, Object> provider = new LinkedHashMap<>();
                provider.put("module", binds.module().fqn());
                provider.put("method", binds.binds().name());
                m.put("provider", provider);
                m.put("delegate", binds.delegateKey().typeFqn());
                dependsOn.add(binds.delegateKey().typeFqn());
            }
            case Binding.Instance instance -> {
                m.put("kind", "instance");
                m.put("scope", "none");
                Map<String, Object> provider = new LinkedHashMap<>();
                provider.put("component", componentFqn);
                provider.put("method", instance.method().name());
                m.put("provider", provider);
                m.put("delegate", null);
            }
        }
        m.put("dependsOn", dependsOn);
        return m;
    }

    static Map<String, Object> multibindingSchema(Multibinding multibinding, boolean reached) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", multibinding.key().typeFqn());
        m.put("elementType", setElementType(multibinding.key().typeFqn()));
        m.put("qualifier", qualifierSchema(multibinding.key()));
        m.put("reached", reached);
        List<Object> contributions = new ArrayList<>();
        for (Multibinding.Contribution contribution : multibinding.contributions()) {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("module", contribution.module().fqn());
            c.put("method", contribution.provides().name());
            c.put("elementsIntoSet", contribution.elementsIntoSet());
            List<Object> dependsOn = new ArrayList<>();
            for (ParameterSource parameter : contribution.provides().parameters()) {
                dependsOn.add(resolvedType(parameter));
            }
            c.put("dependsOn", dependsOn);
            contributions.add(c);
        }
        m.put("contributions", contributions);
        return m;
    }

    static Map<String, Object> constructorSchema(InjectSource inject) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("fqn", inject.fqn());
        m.put("name", inject.simpleName());
        m.put("package", inject.packageName());
        m.put("singleton", inject.singleton());
        m.put("sourcePath", inject.sourcePath());
        List<Object> dependsOn = new ArrayList<>();
        for (ParameterSource parameter : inject.constructorParameters()) {
            dependsOn.add(resolvedType(parameter));
        }
        m.put("dependsOn", dependsOn);
        return m;
    }

    static Map<String, Object> builderSchema(BuilderSource builder) {
        if (builder == null) {
            return null;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("fqn", builder.fqn());
        List<Object> methods = new ArrayList<>();
        for (BuilderMethodSource method : builder.methods()) {
            Map<String, Object> mm = new LinkedHashMap<>();
            mm.put("name", method.name());
            mm.put("bindsInstance", method.bindsInstance());
            if (method.instanceParameter() != null) {
                mm.put("type", method.instanceParameter().typeText());
                mm.put("typeFqn", method.instanceParameter().typeFqn());
            }
            methods.add(mm);
        }
        m.put("methods", methods);
        return m;
    }

    static Map<String, Object> qualifierSchema(BindingKey key) {
        if (!key.qualified()) {
            return null;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("annotation", key.qualifierFqn());
        m.put("value", key.qualifierValue());
        return m;
    }

    /** The type a parameter actually depends on, unwrapping Provider/Lazy-style wrappers the same
     *  way the closure walk does. */
    static String resolvedType(ParameterSource parameter) {
        return parameter.wrapperInnerTypeFqn() != null
                ? parameter.wrapperInnerTypeFqn()
                : parameter.typeFqn();
    }

    static String setElementType(String setType) {
        String prefix = "java.util.Set<";
        if (setType.startsWith(prefix) && setType.endsWith(">")) {
            return setType.substring(prefix.length(), setType.length() - 1);
        }
        return null;
    }

    // ---- cycles (Tarjan strongly connected components) ---------------------

    /** Type-level dependency edges of one component: provider/constructor type -> the types it needs. */
    static Map<String, Set<String>> dependencyGraph(ComponentGraph graph) {
        Map<String, Set<String>> edges = new TreeMap<>();
        for (Map.Entry<BindingKey, Binding> entry : graph.bindings().entrySet()) {
            String from = entry.getKey().typeFqn();
            edges.putIfAbsent(from, new LinkedHashSet<>());
            switch (entry.getValue()) {
                case Binding.Provides provides -> {
                    for (ParameterSource parameter : provides.provides().parameters()) {
                        addEdge(edges, from, resolvedType(parameter));
                    }
                }
                case Binding.Binds binds -> addEdge(edges, from, binds.delegateKey().typeFqn());
                case Binding.Instance ignored -> {
                }
            }
        }
        for (InjectSource inject : graph.constructorTypes()) {
            edges.putIfAbsent(inject.fqn(), new LinkedHashSet<>());
            for (ParameterSource parameter : inject.constructorParameters()) {
                addEdge(edges, inject.fqn(), resolvedType(parameter));
            }
        }
        for (Multibinding multibinding : graph.multibindings().values()) {
            for (Multibinding.Contribution contribution : multibinding.contributions()) {
                String element = contribution.provides().returnTypeFqn();
                edges.putIfAbsent(element, new LinkedHashSet<>());
                for (ParameterSource parameter : contribution.provides().parameters()) {
                    addEdge(edges, element, resolvedType(parameter));
                }
            }
        }
        return edges;
    }

    private static void addEdge(Map<String, Set<String>> edges, String from, String to) {
        edges.computeIfAbsent(from, k -> new LinkedHashSet<>()).add(to);
        edges.putIfAbsent(to, new LinkedHashSet<>());
    }

    /** Strongly connected components with more than one node (real cycles), plus self-loops. */
    static List<List<String>> findCycles(Map<String, Set<String>> graph) {
        Map<String, Integer> index = new HashMap<>();
        Map<String, Integer> low = new HashMap<>();
        Deque<String> stack = new ArrayDeque<>();
        Set<String> onStack = new HashSet<>();
        List<List<String>> sccs = new ArrayList<>();
        int[] next = {0};
        for (String node : graph.keySet()) {
            if (!index.containsKey(node)) {
                tarjan(node, graph, index, low, stack, onStack, sccs, next);
            }
        }
        List<List<String>> cycles = new ArrayList<>();
        for (List<String> scc : sccs) {
            if (scc.size() > 1) {
                List<String> sorted = new ArrayList<>(scc);
                sorted.sort(Comparator.naturalOrder());
                cycles.add(sorted);
            } else {
                String node = scc.get(0);
                if (graph.getOrDefault(node, Set.of()).contains(node)) {
                    cycles.add(List.of(node));
                }
            }
        }
        cycles.sort(Comparator.comparingInt((List<String> c) -> c.size()).reversed()
                .thenComparing(c -> c.get(0)));
        return cycles;
    }

    private static void tarjan(String v, Map<String, Set<String>> graph, Map<String, Integer> index,
                               Map<String, Integer> low, Deque<String> stack, Set<String> onStack,
                               List<List<String>> sccs, int[] next) {
        index.put(v, next[0]);
        low.put(v, next[0]);
        next[0]++;
        stack.push(v);
        onStack.add(v);
        for (String w : graph.getOrDefault(v, Set.of())) {
            if (!index.containsKey(w)) {
                tarjan(w, graph, index, low, stack, onStack, sccs, next);
                low.put(v, Math.min(low.get(v), low.get(w)));
            } else if (onStack.contains(w)) {
                low.put(v, Math.min(low.get(v), index.get(w)));
            }
        }
        if (low.get(v).equals(index.get(v))) {
            List<String> scc = new ArrayList<>();
            String w;
            do {
                w = stack.pop();
                onStack.remove(w);
                scc.add(w);
            } while (!w.equals(v));
            sccs.add(scc);
        }
    }

    // ---- JSON --------------------------------------------------------------

    static String toJson(Map<String, Object> schema, boolean compact) {
        StringBuilder sb = new StringBuilder();
        writeValue(sb, schema, 0, !compact);
        sb.append('\n');
        return sb.toString();
    }

    private static void writeValue(StringBuilder sb, Object value, int indent, boolean pretty) {
        String newline = pretty ? "\n" : "";
        String pad = pretty ? "  ".repeat(indent + 1) : "";
        String padClose = pretty ? "  ".repeat(indent) : "";
        String colon = pretty ? ": " : ":";
        if (value == null) {
            sb.append("null");
        } else if (value instanceof String s) {
            writeString(sb, s);
        } else if (value instanceof Boolean b) {
            sb.append(b.toString());
        } else if (value instanceof Number n) {
            sb.append(n.toString());
        } else if (value instanceof Map<?, ?> map) {
            if (map.isEmpty()) {
                sb.append("{}");
                return;
            }
            sb.append('{').append(newline);
            boolean first = true;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!first) {
                    sb.append(',').append(newline);
                }
                first = false;
                sb.append(pad);
                writeString(sb, String.valueOf(entry.getKey()));
                sb.append(colon);
                writeValue(sb, entry.getValue(), indent + 1, pretty);
            }
            sb.append(newline).append(padClose).append('}');
        } else if (value instanceof List<?> list) {
            if (list.isEmpty()) {
                sb.append("[]");
                return;
            }
            sb.append('[').append(newline);
            boolean first = true;
            for (Object item : list) {
                if (!first) {
                    sb.append(',').append(newline);
                }
                first = false;
                sb.append(pad);
                writeValue(sb, item, indent + 1, pretty);
            }
            sb.append(newline).append(padClose).append(']');
        } else {
            writeString(sb, value.toString());
        }
    }

    private static void writeString(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
 case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    // ---- CLI plumbing ------------------------------------------------------

    private static TypeOracle oracleOf(String classpath) throws IOException {
        if (classpath == null || classpath.isBlank()) {
            return TypeOracle.empty();
        }
        List<Path> entries = new ArrayList<>();
        for (String entry : classpath.split(java.util.regex.Pattern.quote(java.io.File.pathSeparator))) {
            if (!entry.isBlank()) {
                entries.add(Path.of(entry));
            }
        }
        return TypeOracle.ofClasspathAndJdk(entries);
    }

    private static int usage(String problem) {
        System.err.println("[graph-dump] " + problem);
        printUsage();
        return 2;
    }

    private static void printUsage() {
        System.err.println("""
                usage: GraphDump --source-root <dir> --out <file.json> [--classpath <path>] [--compact] [--version]

                  --source-root   the source tree to read
                  --out           where the JSON graph is written
                  --classpath     jars/dirs the simple-name oracle resolves against (plus the JVM's own modules)
                  --compact       minify the JSON (default is pretty-printed)
                  --version       print the generator identity
                """);
    }
}