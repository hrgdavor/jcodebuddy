package hr.hrg.daggerport.tooling.model;

import hr.hrg.daggerport.tooling.read.DaggerDiscovery.ModuleSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.ProvidesSource;

import java.util.List;

/**
 * A {@code Set<T>} multibinding: the set Dagger aggregates from every contribution. The key is
 * the set type as written and normalised. An {@code @IntoSet} method contributes its return
 * type as one element (its key is the set wrapping that type); an {@code @ElementsIntoSet}
 * method contributes the elements of the set it returns.
 */
public record Multibinding(BindingKey key, List<Contribution> contributions) {

    public Multibinding {
        contributions = List.copyOf(contributions);
    }

    /** One contributing {@code @Provides} method of a wired module, with its module. */
    public record Contribution(ModuleSource module, ProvidesSource provides) {

        /** {@code true} when the method returns {@code Set<E>} and each element is contributed. */
        public boolean elementsIntoSet() {
            return provides.elementsIntoSet();
        }

        /** The contribution as it reads in a divergence line. */
        public String display() {
            return module.fqn() + "." + provides.name() + "()";
        }
    }
}