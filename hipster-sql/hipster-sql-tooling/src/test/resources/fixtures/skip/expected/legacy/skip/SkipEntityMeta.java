package skip;

import static hr.hrg.hipster.sql.HipsterSqlUtil.annotation;

import hr.hrg.hipster.entity.ColumnMeta;
import hr.hrg.hipster.entity.EntityMeta;
import hr.hrg.hipster.entity.IUpdatable;
import hr.hrg.hipster.sql.HipsterSql;
import hr.hrg.hipster.sql.ImmutableList;
import java.lang.Class;
import java.lang.Object;
import java.lang.Override;
import java.lang.RuntimeException;
import java.lang.String;
import java.util.Arrays;

/**
 * Example meta from EntitySource:
 * <pre>
 * SkipEntityMeta meta = (SkipEntityMeta) hip.getEntitySource().getFor(SkipEntity.class);</pre>
 *
 * Example dao class with proper generic arguments:
 * <pre>
 * import hr.hrg.hipster.entity.*;
 * import hr.hrg.hipster.sql.*;
 * import skip.*;
 *
 * public class SkipEntityDao extends EntityDao&lt;SkipEntity, Object, ColumnMeta, SkipEntityMeta&gt;{
 *
 * 	public SkipEntityDao(IHipsterConnection conn) {
 *
 * 		super(SkipEntity.class, conn);
 * 	}
 * }
 * </pre>
 *
 * Example cache class with proper generic arguments:
 * <pre>
 * import hr.hrg.hipster.entity.*;
 * import hr.hrg.hipster.sql.*;
 * import skip.*;
 *
 * public class SkipEntityCache extends SimpleEntityCache&lt;SkipEntity, Object, SkipEntityMeta&gt;{
 *
 * 	public SkipEntityCache(HipsterSql hipster) {
 *
 * 		super(hipster.getEventHub(), (SkipEntityMeta)hipster.getEntitySource().getFor(SkipEntity.class));
 * 	}
 * }
 * </pre>
 *
 * Example listener:
 * <pre>
 * hip.getEventHub().addListener(SkipEntity.class,(IEntityEventListener&lt;SkipEntity, Object, SkipEntityMeta&gt;)
 * 		(type, id, old, updated, delta, meta, batchId) -> {
 * 	// your code here
 * }, EntityEventType.AFTER_CHANGE, EntityEventType.AFTER_ADD);// if no types are provided here, then it is subscription for all types 
 * </pre>
 *
 */
public class SkipEntityMeta extends EntityMeta<SkipEntity, Object, ColumnMeta, Object> {
  public static final Class<SkipEntity> ENTITY_CLASS = SkipEntity.class;

  public static final String ENTITY_NAME = "SkipEntity";

  public static final int COLUMN_COUNT = 1;

  private static final String[] COLUMN_ARRAY_SORTED_STR = {"name"};

  private static final String[] FIELD_ARRAY_SORTED_STR = {"name"};

  /**
   * ordinal: 0
   */
  public final ColumnMeta<String> name;

  private final int _ordinal;

  public SkipEntityMeta(HipsterSql hipster, int _ordinal) {
    super(_ordinal, "SkipEntity", ENTITY_CLASS, hipster);
    this._ordinal = _ordinal;

    name = new ColumnMeta<String>(0, "name","name","getName",false,this,String.class,null,"",null).withAnnotations();

    _columnArray = new ColumnMeta[]{name};
    _columns =  ImmutableList.safe((ColumnMeta[])_columnArray);
    _columnArraySorted = new ColumnMeta[]{name};
    _columnArraySortedStr = COLUMN_ARRAY_SORTED_STR;
    this._columnCount = COLUMN_COUNT;
    _fieldArraySorted = new ColumnMeta[]{name};
    _fieldArraySortedStr = FIELD_ARRAY_SORTED_STR;
  }

  @Override
  public final SkipEntityImmutable immutableCopy(SkipEntity v) {
    if(v instanceof SkipEntityImmutable) return (SkipEntityImmutable)v;
    SkipEntityImmutable out = new SkipEntityImmutable((SkipEntity)v);
    this.init(out);
    return out;
  }

  @Override
  public final boolean isImmutableVariant(SkipEntity v) {
    return v instanceof SkipEntityImmutable;
  }

  @Override
  public final IUpdatable mutableCopy(SkipEntity v) {
    throw new RuntimeException("can not be implemented without updater");
  }

  @Override
  public final Class[] getImplClasses() {
    return new Class[]{
    SkipEntityImmutable.class
    };
  }

  @Override
  public final Class getImmutableClass() {
    return SkipEntityImmutable.class;
  }

  @Override
  public final String getEntityName() {
    return "SkipEntity";
  }

  public final boolean containsColumn(String columnName) {
    return Arrays.binarySearch(COLUMN_ARRAY_SORTED_STR, columnName) > -1;
  }

  public final boolean containsField(String columnName) {
    return Arrays.binarySearch(FIELD_ARRAY_SORTED_STR, columnName) > -1;
  }

  @Override
  public final ColumnMeta getPrimaryColumn() {
    return null;
  }

  @Override
  public final Object entityGetPrimary(SkipEntity instance) {
    return null;
  }
}
