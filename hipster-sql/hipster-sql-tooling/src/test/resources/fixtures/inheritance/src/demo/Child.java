package demo;

import static hr.hrg.hipster.sql.BooleanEnum.TRUE;

import hr.hrg.hipster.entity.HipsterEntity;

@HipsterEntity(genMeta = TRUE, defaultColumnsRequired = true)
public interface Child extends Base {

    int getAge();
}
