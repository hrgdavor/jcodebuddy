package demo;

import static hr.hrg.hipster.sql.BooleanEnum.TRUE;

import hr.hrg.hipster.entity.HipsterEntity;
import javax.persistence.Id;

@HipsterEntity(genVisitor = TRUE, genMeta = hr.hrg.hipster.sql.BooleanEnum.FALSE)
public interface Base extends UnannotatedBase {

    @Id
    Long getId();

    String getName();
}
