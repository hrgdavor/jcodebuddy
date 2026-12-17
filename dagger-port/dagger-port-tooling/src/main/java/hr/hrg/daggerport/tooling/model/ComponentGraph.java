package hr.hrg.daggerport.tooling.model;

import hr.hrg.daggerport.tooling.read.DaggerDiscovery.ComponentSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.InjectSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.ModuleSource;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One component's assembled graph: the bindings its wired modules and builder declare, the
 * {@code Set} multibindings aggregated into it, and the {@code @Inject} types its closure
 * reaches. Assembled by {@link GraphAssembler}; the emitter reads it and never reads sources.
 *
 * @param wiredModules     the modules named in {@code @Component(modules = ...)}, in written
 *                         order; every {@code @Provides} of every wired module gets a factory,
 *                         reachable or not (the oracle generates all of them)
 * @param bindings         regular bindings by key, in key order
 * @param multibindings    {@code Set} multibindings by key, in key order
 * @param constructorTypes the {@code @Inject} types this component's wiring instantiates via
 *                         constructor, in FQN order. This is not the factory list: the emitter
 *                         generates a {@code <Type>_Factory} for every discovered {@code @Inject}
 *                         type, reachable or not, because the oracle does
 * @param reachedBindings  the regular bindings the accessor closure actually requests, in
 *                         first-request order; only these get a provider field in the component
 *                         implementation (a registered binding nobody requests gets a factory but
 *                         no field)
 * @param reachedMultibindings the {@code Set} multibindings the closure requests, in
 *                         first-request order, with the same contributions as in
 *                         {@code multibindings}
 * @param reachedConstructorTypes the {@code @Inject} types the closure reaches, in
 *                         first-request order (the same set as {@code constructorTypes}, which
 *                         is FQN-sorted for stable reporting)
 * @param selfInjected     whether a class in the closure takes the component itself
 * @param divergences      model-level refusals: duplicate, missing or conflicting keys
 */
public record ComponentGraph(ComponentSource component, List<ModuleSource> wiredModules,
                             Map<BindingKey, Binding> bindings,
                             Map<BindingKey, Multibinding> multibindings,
                             List<InjectSource> constructorTypes,
                             Map<BindingKey, Binding> reachedBindings,
                             Map<BindingKey, Multibinding> reachedMultibindings,
                             List<InjectSource> reachedConstructorTypes,
                             boolean selfInjected,
                             List<String> divergences) {

    public ComponentGraph {
        wiredModules = List.copyOf(wiredModules);
        bindings = inKeyOrder(bindings);
        multibindings = inKeyOrder(multibindings);
        constructorTypes = List.copyOf(constructorTypes);
        reachedBindings = inRequestOrder(reachedBindings);
        reachedMultibindings = inRequestOrder(reachedMultibindings);
        reachedConstructorTypes = List.copyOf(reachedConstructorTypes);
        divergences = List.copyOf(divergences);
    }

    private static <K, V> Map<K, V> inRequestOrder(Map<K, V> source) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }

    private static <K extends Comparable<K>, V> Map<K, V> inKeyOrder(Map<K, V> source) {
        Map<K, V> ordered = new LinkedHashMap<>();
        source.keySet().stream().sorted().forEach(key -> ordered.put(key, source.get(key)));
        return Collections.unmodifiableMap(ordered);
    }
}