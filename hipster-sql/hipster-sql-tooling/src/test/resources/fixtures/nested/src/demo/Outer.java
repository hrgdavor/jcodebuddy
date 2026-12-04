package demo;

import hr.hrg.hipster.entity.HipsterEntity;

/** A nested entity: the generated classes live in the legacy {@code demo.Outer_} package. */
public interface Outer {

    @HipsterEntity
    interface Item {

        Long getId();

        String getName();
    }
}
