package demo;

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
import java.util.List;

/**
 * Example meta from EntitySource:
 * <pre>
 * WildMeta meta = (WildMeta) hip.getEntitySource().getFor(Wild.class);</pre>
 *
 * Example dao class with proper generic arguments:
 * <pre>
 * import hr.hrg.hipster.entity.*;
 * import hr.hrg.hipster.sql.*;
 * import demo.*;
 *
 * public class WildDao extends EntityDao&lt;Wild, Object, ColumnMeta, WildMeta&gt;{
 *
 * 	public WildDao(IHipsterConnection conn) {
 *
 * 		super(Wild.class, conn);
 * 	}
 * }
 * </pre>
 *
 * Example cache class with proper generic arguments:
 * <pre>
 * import hr.hrg.hipster.entity.*;
 * import hr.hrg.hipster.sql.*;
 * import demo.*;
 *
 * public class WildCache extends SimpleEntityCache&lt;Wild, Object, WildMeta&gt;{
 *
 * 	public WildCache(HipsterSql hipster) {
 *
 * 		super(hipster.getEventHub(), (WildMeta)hipster.getEntitySource().getFor(Wild.class));
 * 	}
 * }
 * </pre>
 *
 * Example listener:
 * <pre>
 * hip.getEventHub().addListener(Wild.class,(IEntityEventListener&lt;Wild, Object, WildMeta&gt;)
 * 		(type, id, old, updated, delta, meta, batchId) -> {
 * 	// your code here
 * }, EntityEventType.AFTER_CHANGE, EntityEventType.AFTER_ADD);// if no types are provided here, then it is subscription for all types 
 * </pre>
 *
 */
public class WildMeta extends EntityMeta<Wild, Object, ColumnMeta, Object> {
  public static final Class<Wild> ENTITY_CLASS = Wild.class;

  public static final String ENTITY_NAME = "Wild";

  public static final int COLUMN_COUNT = 1;

  private static final String[] COLUMN_ARRAY_SORTED_STR = {"names"};

  private static final String[] FIELD_ARRAY_SORTED_STR = {"names"};

  /**
   * ordinal: 0
   */
  public final ColumnMeta<List> names;

  private final int _ordinal;

  public WildMeta(HipsterSql hipster, int _ordinal) {
    super(_ordinal, "Wild", ENTITY_CLASS, hipster);
    this._ordinal = _ordinal;

    names = new ColumnMeta<List>(0, "names","names","getNames",false,this,List.class,null,"",null,String.class).withAnnotations();

    _columnArray = new ColumnMeta[]{names};
    _columns =  ImmutableList.safe((ColumnMeta[])_columnArray);
    _columnArraySorted = new ColumnMeta[]{names};
    _columnArraySortedStr = COLUMN_ARRAY_SORTED_STR;
    this._columnCount = COLUMN_COUNT;
    _fieldArraySorted = new ColumnMeta[]{names};
    _fieldArraySortedStr = FIELD_ARRAY_SORTED_STR;
  }

  @Override
  public final WildImmutable immutableCopy(Wild v) {
    if(v instanceof WildImmutable) return (WildImmutable)v;
    WildImmutable out = new WildImmutable((Wild)v);
    this.init(out);
    return out;
  }

  @Override
  public final boolean isImmutableVariant(Wild v) {
    return v instanceof WildImmutable;
  }

  @Override
  public final IUpdatable mutableCopy(Wild v) {
    throw new RuntimeException("can not be implemented without updater");
  }

  @Override
  public final Class[] getImplClasses() {
    return new Class[]{
    WildImmutable.class
    };
  }

  @Override
  public final Class getImmutableClass() {
    return WildImmutable.class;
  }

  @Override
  public final String getEntityName() {
    return "Wild";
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
  public final Object entityGetPrimary(Wild instance) {
    return null;
  }
}
