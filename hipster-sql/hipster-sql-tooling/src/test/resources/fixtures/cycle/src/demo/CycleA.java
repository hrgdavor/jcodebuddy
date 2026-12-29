package demo;

import hr.hrg.hipster.entity.HipsterEntity;

@HipsterEntity
public interface CycleA extends CycleB {

    String getA();
}
