package hr.hrg.daggerport.tooling.emit;

import hr.hrg.daggerport.tooling.model.ComponentGraph;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.BindsSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.InjectSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.ModuleSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.ProvidesSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The factory set the pass writes: every {@code <Type>_Factory} and every
 * {@code <Module>_<Method>Factory}. The two lists are driven by different facts, both verified
 * against the Dagger 2.55 oracle:
 *
 * <ul>
 *   <li>a {@code <Type>_Factory} exists for <em>every</em> discovered {@code @Inject} type,
 *       reachable or not (the oracle's 458 constructor factories are an exact bijection with the
 *       discovered inject types), so this iterates {@link DaggerDiscovery.Result#injectTypes()}
 *       and NOT the component closure;</li>
 *   <li>a {@code <Module>_<Method>Factory} exists for <em>every</em> {@code @Provides} (and
 *       {@code @Binds}) of every <em>wired</em> module, reachable or not, so this iterates the
 *       wired modules of the assembled graphs. A module wired into no component produces nothing;
 *       a module wired into two components produces its factories once.</li>
 * </ul>
 *
 * <p>Output order is deterministic: type factories in inject-FQN order (discovery sorts them),
 * then method factories in wired-module FQN order, each module's methods in declaration order.</p>
 */
public final class FactorySetEmitter {

    private FactorySetEmitter() {
    }

    /** Renders every factory file the pass would write, in deterministic order. */
    public static List<EmittedFile> emitAll(DaggerDiscovery.Result discovery,
                                            List<ComponentGraph> graphs) {
        List<EmittedFile> files = new ArrayList<>();
        for (InjectSource inject : discovery.injectTypes()) {
            files.add(FactoryEmitter.typeFactory(inject));
        }
        for (ModuleSource module : wiredModules(graphs).values()) {
            for (ProvidesSource provides : module.provides()) {
                files.add(MethodFactoryEmitter.providesFactory(module, provides));
            }
            for (BindsSource binds : module.binds()) {
                files.add(MethodFactoryEmitter.bindsFactory(module, binds));
            }
        }
        return files;
    }

    /** The union of every graph's wired modules, keyed by FQN so a shared module emits once. */
    private static Map<String, ModuleSource> wiredModules(List<ComponentGraph> graphs) {
        Map<String, ModuleSource> wired = new TreeMap<>();
        for (ComponentGraph graph : graphs) {
            for (ModuleSource module : graph.wiredModules()) {
                wired.putIfAbsent(module.fqn(), module);
            }
        }
        return wired;
    }
}