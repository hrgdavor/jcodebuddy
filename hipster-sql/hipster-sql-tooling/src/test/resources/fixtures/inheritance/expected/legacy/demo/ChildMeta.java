package demo;

import static hr.hrg.hipster.sql.HipsterSqlUtil.annotation;

import hr.hrg.hipster.entity.ColumnMeta;
import hr.hrg.hipster.entity.EntityMeta;
import hr.hrg.hipster.entity.IUpdatable;
import hr.hrg.hipster.sql.HipsterSql;
import hr.hrg.hipster.sql.ImmutableList;
import java.lang.Class;
import java.lang.Integer;
import java.lang.Long;
import java.lang.Object;
import java.lang.Override;
import java.lang.RuntimeException;
import java.lang.String;
import java.util.Arrays;

/**
 * Example meta from EntitySource:
 * <pre>
 * ChildMeta meta = (ChildMeta) hip.getEntitySource().getFor(Child.class);</pre>
 *
 * Example dao class with proper generic arguments:
 * <pre>
 * import hr.hrg.hipster.entity.*;
 * import hr.hrg.hipster.sql.*;
 * import demo.*;
 *
 * public class ChildDao extends EntityDao&lt;Child, Long, ColumnMeta, ChildMeta&gt;{
 *
 * 	public ChildDao(IHipsterConnection conn) {
 *
 * 		super(Child.class, conn);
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
 * public class ChildCache extends SimpleEntityCache&lt;Child, Long, ChildMeta&gt;{
 *
 * 	public ChildCache(HipsterSql hipster) {
 *
 * 		super(hipster.getEventHub(), (ChildMeta)hipster.getEntitySource().getFor(Child.class));
 * 	}
 * }
 * </pre>
 *
 * Example listener:
 * <pre>
 * hip.getEventHub().addListener(Child.class,(IEntityEventListener&lt;Child, Long, ChildMeta&gt;)
 * 		(type, id, old, updated, delta, meta, batchId) -> {
 * 	// your code here
 * }, EntityEventType.AFTER_CHANGE, EntityEventType.AFTER_ADD);// if no types are provided here, then it is subscription for all types 
 * </pre>
 *
 */
public class ChildMeta extends EntityMeta<Child, Long, ColumnMeta, Object> {
  public static final Class<Child> ENTITY_CLASS = Child.class;

  public static final String ENTITY_NAME = "Child";

  public static final int COLUMN_COUNT = 3;

  private static final String[] COLUMN_ARRAY_SORTED_STR = {"age","id","name"};

  private static final String[] FIELD_ARRAY_SORTED_STR = {"age","id","name"};

  /**
   * ordinal: 0
   */
  public final ColumnMeta<Long> id;

  /**
   * ordinal: 1
   */
  public final ColumnMeta<String> name;

  /**
   * ordinal: 2
   */
  public final ColumnMeta<Integer> age;

  private final int _ordinal;

  public ChildMeta(HipsterSql hipster, int _ordinal) {
    super(_ordinal, "Child", ENTITY_CLASS, hipster);
    this._ordinal = _ordinal;

    id = new ColumnMeta<Long>(0, "id","id","getId",false,this,Long.class,null,"",null);
    name = new ColumnMeta<String>(1, "name","name","getName",false,this,String.class,null,"",null).withAnnotations();
    age = new ColumnMeta<Integer>(2, "age","age","getAge",false,this,Integer.class,int.class,"",null).withAnnotations();

    _columnArray = new ColumnMeta[]{id,name,age};
    _columns =  ImmutableList.safe((ColumnMeta[])_columnArray);
    _columnArraySorted = new ColumnMeta[]{age,id,name};
    _columnArraySortedStr = COLUMN_ARRAY_SORTED_STR;
    this._columnCount = COLUMN_COUNT;
    _fieldArraySorted = new ColumnMeta[]{age,id,name};
    _fieldArraySortedStr = FIELD_ARRAY_SORTED_STR;
  }

  @Override
  public final ChildImmutable immutableCopy(Child v) {
    if(v instanceof ChildImmutable) return (ChildImmutable)v;
    ChildImmutable out = new ChildImmutable((Child)v);
    this.init(out);
    return out;
  }

  @Override
  public final boolean isImmutableVariant(Child v) {
    return v instanceof ChildImmutable;
  }

  @Override
  public final IUpdatable mutableCopy(Child v) {
    throw new RuntimeException("can not be implemented without updater");
  }

  @Override
  public final Class[] getImplClasses() {
    return new Class[]{
    ChildImmutable.class
    };
  }

  @Override
  public final Class getImmutableClass() {
    return ChildImmutable.class;
  }

  @Override
  public final String getEntityName() {
    return "Child";
  }

  public final boolean containsColumn(String columnName) {
    return Arrays.binarySearch(COLUMN_ARRAY_SORTED_STR, columnName) > -1;
  }

  public final boolean containsField(String columnName) {
    return Arrays.binarySearch(FIELD_ARRAY_SORTED_STR, columnName) > -1;
  }

  @Override
  public final ColumnMeta getPrimaryColumn() {
    return id;
  }

  @Override
  public final Long entityGetPrimary(Child instance) {
    return instance.getId();
  }
}
