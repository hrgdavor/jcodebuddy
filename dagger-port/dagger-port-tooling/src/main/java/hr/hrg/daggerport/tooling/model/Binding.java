package hr.hrg.daggerport.tooling.model;

import hr.hrg.daggerport.tooling.read.DaggerDiscovery.BindsSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.BuilderMethodSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.ModuleSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.ParameterSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.ProvidesSource;

/**
 * What satisfies a binding key, in the three shapes this port covers. An {@code @Inject}
 * constructor is not a variant: constructor bindings are resolved on demand during the closure
 * walk (a key that is not registered and names an {@code @Inject} type is that type's
 * constructor), and the types the closure reaches are collected on the graph.
 *
 * <p>Each variant keeps the discovery record the emitter needs; the graph adds the resolved key
 * and, for {@code @Binds}, the delegated key.</p>
 */
public sealed interface Binding {

    BindingKey key();

    /** A {@code @Provides} method of a wired module. */
    record Provides(BindingKey key, ModuleSource module, ProvidesSource provides)
            implements Binding {
    }

    /** A {@code @Binds} method of a wired abstract module: the key delegates to another key. */
    record Binds(BindingKey key, ModuleSource module, BindsSource binds, BindingKey delegateKey)
            implements Binding {
    }

    /** A {@code @BindsInstance} builder parameter: the value the component builder supplies. */
    record Instance(BindingKey key, BuilderMethodSource method, ParameterSource parameter)
            implements Binding {
    }
}