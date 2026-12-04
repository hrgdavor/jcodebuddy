package demo;

import hr.hrg.hipster.entity.IEntityMeta;
import hr.hrg.hipster.sql.HipsterSqlUtil;
import java.lang.Class;

public class AllEntitiesInPackage {
  public static final Class<? extends IEntityMeta>[] ALL_META = HipsterSqlUtil.toArray(
    AccountMeta.class,
    UserMeta.class
  );

  public static final Class[] ALL_ENTITIES = HipsterSqlUtil.toArray(
    Account.class,
    User.class
  );
}
