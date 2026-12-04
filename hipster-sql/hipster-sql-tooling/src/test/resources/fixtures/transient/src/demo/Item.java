package demo;

import javax.persistence.Id;
import javax.persistence.Transient;

import hr.hrg.hipster.entity.HipsterEntity;

@HipsterEntity
public interface Item {

    @Id
    Long getId();

    @Transient
    String getCache();

    String getName();
}
