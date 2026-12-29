package demo;

import static hr.hrg.hipster.sql.HipsterSqlUtil.annotation;

import hr.hrg.hipster.entity.ColumnMeta;
import hr.hrg.hipster.entity.EntityMeta;
import hr.hrg.hipster.entity.IUpdatable;
import hr.hrg.hipster.sql.HipsterSql;
import hr.hrg.hipster.sql.ImmutableList;
import java.lang.Class;
import java.lang.Long;
import java.lang.Object;
import java.lang.Override;
import java.lang.RuntimeException;
import java.lang.String;
import java.util.Arrays;

/**
 * Example meta from EntitySource:
 * <pre>
 * NamedMeta meta = (NamedMeta) hip.getEntitySource().getFor(Named.class);</pre>
 *
 * Example dao class with proper generic arguments:
 * <pre>
 * import hr.hrg.hipster.entity.*;
 * import hr.hrg.hipster.sql.*;
 * import demo.*;
 *
 * public class NamedDao extends EntityDao&lt;Named, Object, ColumnMeta, NamedMeta&gt;{
 *
 * 	public NamedDao(IHipsterConnection conn) {
 *
 * 		super(Named.class, conn);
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
 * public class NamedCache extends SimpleEntityCache&lt;Named, Object, NamedMeta&gt;{
 *
 * 	public NamedCache(HipsterSql hipster) {
 *
 * 		super(hipster.getEventHub(), (NamedMeta)hipster.getEntitySource().getFor(Named.class));
 * 	}
 * }
 * </pre>
 *
 * Example listener:
 * <pre>
 * hip.getEventHub().addListener(Named.class,(IEntityEventListener&lt;Named, Object, NamedMeta&gt;)
 * 		(type, id, old, updated, delta, meta, batchId) -> {
 * 	// your code here
 * }, EntityEventType.AFTER_CHANGE, EntityEventType.AFTER_ADD);// if no types are provided here, then it is subscription for all types 
 * </pre>
 *
 */
public class NamedMeta extends EntityMeta<Named, Object, ColumnMeta, Object> {
  public static final Class<Named> ENTITY_CLASS = Named.class;

  public static final String ENTITY_NAME = "Named";

  public static final int COLUMN_COUNT = 5;

  private static final String[] COLUMN_ARRAY_SORTED_STR = {"hidden","key","label","memo","notes"};

  private static final String[] FIELD_ARRAY_SORTED_STR = {"hidden","key","label","memo","notes"};

  /**
   * ordinal: 0
   */
  public final ColumnMeta<Long> key;

  /**
   * ordinal: 1
   */
  public final ColumnMeta<String> memo;

  /**
   * ordinal: 2
   */
  public final ColumnMeta<String> label;

  /**
   * ordinal: 3
   */
  public final ColumnMeta<String> notes;

  /**
   * ordinal: 4
   */
  public final ColumnMeta<String> hidden;

  private final int _ordinal;

  public NamedMeta(HipsterSql hipster, int _ordinal) {
    super(_ordinal, "Named", ENTITY_CLASS, hipster);
    this._ordinal = _ordinal;

    key = new ColumnMeta<Long>(0, "key","key","getKey",false,this,Long.class,null,"",null);
    memo = new ColumnMeta<String>(1, "memo","memo","getMemo",false,this,String.class,null,"",null);
    label = new ColumnMeta<String>(2, "label","label","getLabel",false,this,String.class,null,"",null);
    notes = new ColumnMeta<String>(3, "notes","notes","getNotes",false,this,String.class,null,"",null);
    hidden = new ColumnMeta<String>(4, "hidden","hidden","getHidden",false,this,String.class,null,"",null);

    _columnArray = new ColumnMeta[]{key,memo,label,notes,hidden};
    _columns =  ImmutableList.safe((ColumnMeta[])_columnArray);
    _columnArraySorted = new ColumnMeta[]{hidden,key,label,memo,notes};
    _columnArraySortedStr = COLUMN_ARRAY_SORTED_STR;
    this._columnCount = COLUMN_COUNT;
    _fieldArraySorted = new ColumnMeta[]{hidden,key,label,memo,notes};
    _fieldArraySortedStr = FIELD_ARRAY_SORTED_STR;
  }

  @Override
  public final NamedImmutable immutableCopy(Named v) {
    if(v instanceof NamedImmutable) return (NamedImmutable)v;
    NamedImmutable out = new NamedImmutable((Named)v);
    this.init(out);
    return out;
  }

  @Override
  public final boolean isImmutableVariant(Named v) {
    return v instanceof NamedImmutable;
  }

  @Override
  public final IUpdatable mutableCopy(Named v) {
    throw new RuntimeException("can not be implemented without updater");
  }

  @Override
  public final Class[] getImplClasses() {
    return new Class[]{
    NamedImmutable.class
    };
  }

  @Override
  public final Class getImmutableClass() {
    return NamedImmutable.class;
  }

  @Override
  public final String getEntityName() {
    return "Named";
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
  public final Object entityGetPrimary(Named instance) {
    return null;
  }
}
