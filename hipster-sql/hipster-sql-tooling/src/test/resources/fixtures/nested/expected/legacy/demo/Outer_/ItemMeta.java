package demo.Outer_;

import static hr.hrg.hipster.sql.HipsterSqlUtil.annotation;

import demo.Outer;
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
 * ItemMeta meta = (ItemMeta) hip.getEntitySource().getFor(Outer.Item.class);</pre>
 *
 * Example dao class with proper generic arguments:
 * <pre>
 * import hr.hrg.hipster.entity.*;
 * import hr.hrg.hipster.sql.*;
 * import demo.Outer_.*;
 *
 * public class ItemDao extends EntityDao&lt;Outer.Item, Object, ColumnMeta, ItemMeta&gt;{
 *
 * 	public ItemDao(IHipsterConnection conn) {
 *
 * 		super(Outer.Item.class, conn);
 * 	}
 * }
 * </pre>
 *
 * Example cache class with proper generic arguments:
 * <pre>
 * import hr.hrg.hipster.entity.*;
 * import hr.hrg.hipster.sql.*;
 * import demo.Outer_.*;
 *
 * public class ItemCache extends SimpleEntityCache&lt;Outer.Item, Object, ItemMeta&gt;{
 *
 * 	public ItemCache(HipsterSql hipster) {
 *
 * 		super(hipster.getEventHub(), (ItemMeta)hipster.getEntitySource().getFor(Outer.Item.class));
 * 	}
 * }
 * </pre>
 *
 * Example listener:
 * <pre>
 * hip.getEventHub().addListener(Outer.Item.class,(IEntityEventListener&lt;Outer.Item, Object, ItemMeta&gt;)
 * 		(type, id, old, updated, delta, meta, batchId) -> {
 * 	// your code here
 * }, EntityEventType.AFTER_CHANGE, EntityEventType.AFTER_ADD);// if no types are provided here, then it is subscription for all types 
 * </pre>
 *
 */
public class ItemMeta extends EntityMeta<Outer.Item, Object, ColumnMeta, Object> {
  public static final Class<Outer.Item> ENTITY_CLASS = Outer.Item.class;

  public static final String ENTITY_NAME = "Item";

  public static final int COLUMN_COUNT = 2;

  private static final String[] COLUMN_ARRAY_SORTED_STR = {"id","name"};

  private static final String[] FIELD_ARRAY_SORTED_STR = {"id","name"};

  /**
   * ordinal: 0
   */
  public final ColumnMeta<Long> id;

  /**
   * ordinal: 1
   */
  public final ColumnMeta<String> name;

  private final int _ordinal;

  public ItemMeta(HipsterSql hipster, int _ordinal) {
    super(_ordinal, "Item", ENTITY_CLASS, hipster);
    this._ordinal = _ordinal;

    id = new ColumnMeta<Long>(0, "id","id","getId",false,this,Long.class,null,"",null).withAnnotations();
    name = new ColumnMeta<String>(1, "name","name","getName",false,this,String.class,null,"",null).withAnnotations();

    _columnArray = new ColumnMeta[]{id,name};
    _columns =  ImmutableList.safe((ColumnMeta[])_columnArray);
    _columnArraySorted = new ColumnMeta[]{id,name};
    _columnArraySortedStr = COLUMN_ARRAY_SORTED_STR;
    this._columnCount = COLUMN_COUNT;
    _fieldArraySorted = new ColumnMeta[]{id,name};
    _fieldArraySortedStr = FIELD_ARRAY_SORTED_STR;
  }

  @Override
  public final ItemImmutable immutableCopy(Outer.Item v) {
    if(v instanceof ItemImmutable) return (ItemImmutable)v;
    ItemImmutable out = new ItemImmutable((Outer.Item)v);
    this.init(out);
    return out;
  }

  @Override
  public final boolean isImmutableVariant(Outer.Item v) {
    return v instanceof ItemImmutable;
  }

  @Override
  public final IUpdatable mutableCopy(Outer.Item v) {
    throw new RuntimeException("can not be implemented without updater");
  }

  @Override
  public final Class[] getImplClasses() {
    return new Class[]{
    ItemImmutable.class
    };
  }

  @Override
  public final Class getImmutableClass() {
    return ItemImmutable.class;
  }

  @Override
  public final String getEntityName() {
    return "Item";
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
  public final Object entityGetPrimary(Outer.Item instance) {
    return null;
  }
}
