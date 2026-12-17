package hr.hrg.daggerport.tooling.model;

import hr.hrg.daggerport.tooling.read.DaggerDiscovery;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.AccessorSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.BindsSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.BuilderMethodSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.ComponentSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.InjectSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.ModuleSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.ParameterSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.ProvidesSource;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Assembles one {@link ComponentGraph} per {@code @Component}: registers the bindings the wired
 * modules and the component builder declare, then walks the closure from the component's
 * accessors, resolving every parameter key through a registered binding, a multibinding, an
 * {@code @Inject} constructor or the component itself. A key with two registered bindings, or
 * one nothing can satisfy, or a Set key that is both directly provided and multibound is a
 * model-level divergence, never a guess.
 *
 * <p>Two Dagger facts shape the walk: a registered binding shadows an {@code @Inject}
 * constructor for the same key (the constructor loses silently and is not walked), and a class
 * in the graph may take the component itself (self-injection resolves as a leaf). Each
 * divergence fires once per key — the first requester reports it.</p>
 *
 * <p>Registration order is deterministic: modules in the order {@code @Component(modules = ...)}
 * names them, methods in declaration order. The first binding for a key wins and every later
 * claim is reported.</p>
 */
public final class GraphAssembler {

    private GraphAssembler() {
    }

    /** One graph per component, in component FQN order (discovery sorts them). */
    public static List<ComponentGraph> assembleAll(DaggerDiscovery.Result discovery) {
        Map<String, ModuleSource> modulesByFqn = new LinkedHashMap<>();
        for (ModuleSource module : discovery.modules()) {
            modulesByFqn.put(module.fqn(), module);
        }
        Map<String, InjectSource> injectByFqn = new LinkedHashMap<>();
        for (InjectSource inject : discovery.injectTypes()) {
            injectByFqn.put(inject.fqn(), inject);
        }
        List<ComponentGraph> graphs = new ArrayList<>();
        for (ComponentSource component : discovery.components()) {
            graphs.add(assemble(component, modulesByFqn, injectByFqn));
        }
        return graphs;
    }

    public static ComponentGraph assemble(ComponentSource component,
                                          Map<String, ModuleSource> modulesByFqn,
                                          Map<String, InjectSource> injectByFqn) {
        Assembly assembly = new Assembly(component, injectByFqn);
        for (String moduleFqn : component.moduleFqns()) {
            ModuleSource module = modulesByFqn.get(moduleFqn);
            if (module == null) {
                assembly.divergence("module_not_found", component.sourcePath(),
                        "module=" + moduleFqn, "module skipped");
                continue;
            }
            assembly.wiredModules.add(module);
        }
        assembly.registerBuilderInstances();
        for (ModuleSource module : assembly.wiredModules) {
            for (ProvidesSource provides : module.provides()) {
                assembly.registerProvides(module, provides);
            }
            for (BindsSource binds : module.binds()) {
                assembly.registerBinds(module, binds);
            }
        }
        assembly.walkClosure();
        return assembly.graph();
    }

    private static final class Assembly {
        private final ComponentSource component;
        private final Map<String, InjectSource> injectByFqn;
        private final List<ModuleSource> wiredModules = new ArrayList<>();
        private final Map<BindingKey, Binding> bindings = new TreeMap<>();
        private final Map<BindingKey, List<Multibinding.Contribution>> contributions =
                new TreeMap<>();
        private final Map<BindingKey, Binding> reachedBindings = new LinkedHashMap<>();
        private final Map<BindingKey, Multibinding> reachedMultibindings = new LinkedHashMap<>();
        private final Map<String, InjectSource> reachedConstructors = new LinkedHashMap<>();
        private boolean selfInjected;
        private final List<String> divergences = new ArrayList<>();

        private Assembly(ComponentSource component, Map<String, InjectSource> injectByFqn) {
            this.component = component;
            this.injectByFqn = injectByFqn;
        }

        private void registerBuilderInstances() {
            if (component.builder() == null) {
                return;
            }
            for (BuilderMethodSource method : component.builder().methods()) {
                if (!method.bindsInstance() || method.instanceParameter() == null) {
                    continue;
                }
                ParameterSource parameter = method.instanceParameter();
                register(new Binding.Instance(
                                BindingKey.of(parameter.typeFqn(), parameter.qualifier()),
                                method, parameter),
                        method.sourcePath());
            }
        }

        private void registerProvides(ModuleSource module, ProvidesSource provides) {
            if (provides.intoSet() || provides.elementsIntoSet()) {
                registerContribution(module, provides);
                return;
            }
            register(new Binding.Provides(BindingKey.of(provides.returnTypeFqn()), module, provides),
                    provides.sourcePath());
        }

        private void registerBinds(ModuleSource module, BindsSource binds) {
            register(new Binding.Binds(BindingKey.of(binds.returnTypeFqn()), module, binds,
                            BindingKey.of(binds.parameter().typeFqn(),
                                    binds.parameter().qualifier())),
                    binds.sourcePath());
        }

        private void register(Binding binding, String location) {
            BindingKey key = binding.key();
            Binding existing = bindings.get(key);
            if (existing != null) {
                divergence("duplicate_binding", location,
                        "key=" + key.display() + " is bound by " + describe(existing)
                                + " and by " + describe(binding),
                        "the first binding in registration order is kept");
                return;
            }
            if (contributions.containsKey(key)) {
                divergence("multibinding_conflict", location,
                        "key=" + key.display() + " is multibound and also directly bound by "
                                + describe(binding),
                        "the direct binding is kept, the contributions are dropped");
                contributions.remove(key);
            }
            bindings.put(key, binding);
        }

        private void registerContribution(ModuleSource module, ProvidesSource provides) {
            if (provides.elementsIntoSet()
                    && !provides.returnTypeFqn().startsWith("java.util.Set<")) {
                divergence("elements_into_set_shape", provides.sourcePath(),
                        "provides=" + module.fqn() + "." + provides.name() + "()",
                        "@ElementsIntoSet must return a Set; contribution dropped");
                return;
            }
            BindingKey key = BindingKey.of(provides.elementsIntoSet()
                    ? provides.returnTypeFqn()
                    : "java.util.Set<" + provides.returnTypeFqn() + ">");
            if (bindings.containsKey(key)) {
                divergence("multibinding_conflict", provides.sourcePath(),
                        "key=" + key.display() + " is multibound by "
                                + module.fqn() + "." + provides.name() + "() and also directly bound",
                        "the direct binding is kept, the contribution is dropped");
                return;
            }
            contributions.computeIfAbsent(key, ignored -> new ArrayList<>())
                    .add(new Multibinding.Contribution(module, provides));
        }

        private void walkClosure() {
            Set<BindingKey> visited = new HashSet<>();
            Deque<Request> queue = new ArrayDeque<>();
            for (AccessorSource accessor : component.accessors()) {
                queue.add(new Request(BindingKey.of(accessor.typeFqn()),
                        "accessor " + accessor.name() + " of " + component.fqn(),
                        accessor.sourcePath()));
            }
            while (!queue.isEmpty()) {
                Request request = queue.poll();
                if (!visited.add(request.key())) {
                    continue;
                }
                resolve(request, queue);
            }
        }

        private void resolve(Request request, Deque<Request> queue) {
            BindingKey key = request.key();
            Binding binding = bindings.get(key);
            if (binding != null) {
                // A registered binding shadows an @Inject constructor for the same key: Dagger
                // wires the module binding and the constructor simply loses — nexios-server has
                // 45 such keys and Dagger built them all without complaint. The losing
                // constructor is not part of this component's wiring, so its parameters are not
                // walked; its factory is still generated (the emitter covers every discovered
                // @Inject type, reachable or not).
                switch (binding) {
                    case Binding.Provides provides -> {
                        reachedBindings.putIfAbsent(key, binding);
                        for (ParameterSource parameter : provides.provides().parameters()) {
                            queue.add(parameterRequest(parameter, describe(binding),
                                    provides.provides().sourcePath()));
                        }
                    }
                    case Binding.Binds binds -> {
                        reachedBindings.putIfAbsent(key, binding);
                        queue.add(new Request(binds.delegateKey(),
                                describe(binding), binds.binds().sourcePath()));
                    }
                    case Binding.Instance ignored -> {
                        // A builder value: nothing to follow.
                        reachedBindings.putIfAbsent(key, binding);
                    }
                }
                return;
            }
            List<Multibinding.Contribution> found = contributions.get(key);
            if (found != null) {
                reachedMultibindings.putIfAbsent(key, new Multibinding(key, found));
                for (Multibinding.Contribution contribution : found) {
                    for (ParameterSource parameter : contribution.provides().parameters()) {
                        queue.add(parameterRequest(parameter,
                                "multibinding contribution " + contribution.display(),
                                contribution.provides().sourcePath()));
                    }
                }
                return;
            }
            if (!key.qualified()) {
                InjectSource type = injectByFqn.get(key.typeFqn());
                if (type != null) {
                    reachedConstructors.put(type.fqn(), type);
                    for (ParameterSource parameter : type.constructorParameters()) {
                        queue.add(parameterRequest(parameter,
                                "the constructor of " + type.fqn(), type.sourcePath()));
                    }
                    return;
                }
                if (key.typeFqn().equals(component.fqn())) {
                    // Component self-injection: a class in this component's graph may take the
                    // component itself. Dagger wires it as InstanceFactory.create on the
                    // component implementation; there is nothing left to follow.
                    selfInjected = true;
                    return;
                }
            }
            divergence("missing_binding", request.sourcePath(),
                    "key=" + key.display() + ", requested by " + request.requestedBy(),
                    "nothing binds this key; the requesting binding is left unsatisfiable");
        }

        private ComponentGraph graph() {
            Map<BindingKey, Multibinding> multibindings = new TreeMap<>();
            contributions.forEach((key, list) -> multibindings.put(key, new Multibinding(key, list)));
            List<InjectSource> constructorTypes = reachedConstructors.values().stream()
                    .sorted(Comparator.comparing(InjectSource::fqn))
                    .toList();
            return new ComponentGraph(component, wiredModules, bindings, multibindings,
                    constructorTypes, reachedBindings, reachedMultibindings,
                    List.copyOf(reachedConstructors.values()), selfInjected, divergences);
        }

        private static Request parameterRequest(ParameterSource parameter, String requestedBy,
                                                String location) {
            String typeFqn = parameter.wrapperInnerTypeFqn() != null
                    ? parameter.wrapperInnerTypeFqn()
                    : parameter.typeFqn();
            return new Request(BindingKey.of(typeFqn, parameter.qualifier()), requestedBy,
                    location);
        }

        private static String describe(Binding binding) {
            return switch (binding) {
                case Binding.Provides provides -> "the @Provides method "
                        + provides.module().fqn() + "." + provides.provides().name() + "()";
                case Binding.Binds binds -> "the @Binds method "
                        + binds.module().fqn() + "." + binds.binds().name() + "()";
                case Binding.Instance instance -> "the @BindsInstance method "
                        + instance.method().name() + " of " + instance.method().sourcePath();
            };
        }

        private void divergence(String kind, String location, String detail, String action) {
            divergences.add(kind + ", location=" + location + ", " + detail
                    + ", action=" + action);
        }
    }

    private record Request(BindingKey key, String requestedBy, String sourcePath) {
    }
}