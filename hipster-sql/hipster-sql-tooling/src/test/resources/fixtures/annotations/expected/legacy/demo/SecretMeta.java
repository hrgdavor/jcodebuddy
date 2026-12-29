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
 * SecretMeta meta = (SecretMeta) hip.getEntitySource().getFor(Secret.class);</pre>
 *
 * Example dao class with proper generic arguments:
 * <pre>
 * import hr.hrg.hipster.entity.*;
 * import hr.hrg.hipster.sql.*;
 * import demo.*;
 *
 * public class SecretDao extends EntityDao&lt;Secret, Object, ColumnMeta, SecretMeta&gt;{
 *
 * 	public SecretDao(IHipsterConnection conn) {
 *
 * 		super(Secret.class, conn);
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
 * public class SecretCache extends SimpleEntityCache&lt;Secret, Object, SecretMeta&gt;{
 *
 * 	public SecretCache(HipsterSql hipster) {
 *
 * 		super(hipster.getEventHub(), (SecretMeta)hipster.getEntitySource().getFor(Secret.class));
 * 	}
 * }
 * </pre>
 *
 * Example listener:
 * <pre>
 * hip.getEventHub().addListener(Secret.class,(IEntityEventListener&lt;Secret, Object, SecretMeta&gt;)
 * 		(type, id, old, updated, delta, meta, batchId) -> {
 * 	// your code here
 * }, EntityEventType.AFTER_CHANGE, EntityEventType.AFTER_ADD);// if no types are provided here, then it is subscription for all types 
 * </pre>
 *
 */
public class SecretMeta extends EntityMeta<Secret, Object, ColumnMeta, Object> {
  public static final Class<Secret> ENTITY_CLASS = Secret.class;

  public static final String ENTITY_NAME = "Secret";

  public static final int COLUMN_COUNT = 4;

  private static final String[] COLUMN_ARRAY_SORTED_STR = {"hidden","id","name","score_col"};

  private static final String[] FIELD_ARRAY_SORTED_STR = {"hidden","id","name","score"};

  /**
   * ordinal: 0
   */
  public final ColumnMeta<Long> id;

  /**
   * ordinal: 1
   */
  public final ColumnMeta<String> hidden;

  /**
   * ordinal: 2
   */
  public final ColumnMeta<String> name;

  /**
   * ordinal: 3
   */
  public final ColumnMeta<Integer> score;

  private final int _ordinal;

  public SecretMeta(HipsterSql hipster, int _ordinal) {
    super(_ordinal, "Secret", ENTITY_CLASS, hipster);
    this._ordinal = _ordinal;

    id = new ColumnMeta<Long>(0, "id","id","getId",false,this,Long.class,null,"",null).withAnnotations();
    hidden = new ColumnMeta<String>(1, "hidden","hidden","getHidden",false,this,String.class,null,"",null);
    name = new ColumnMeta<String>(2, "name","name","getName",false,this,String.class,null,"UPPER(secret_name)",null);
    score = new ColumnMeta<Integer>(3, "score","score_col","getScore",false,this,Integer.class,int.class,"score * 10",null);

    _columnArray = new ColumnMeta[]{id,hidden,name,score};
    _columns =  ImmutableList.safe((ColumnMeta[])_columnArray);
    _columnArraySorted = new ColumnMeta[]{hidden,id,name,score};
    _columnArraySortedStr = COLUMN_ARRAY_SORTED_STR;
    this._columnCount = COLUMN_COUNT;
    _fieldArraySorted = new ColumnMeta[]{hidden,id,name,score};
    _fieldArraySortedStr = FIELD_ARRAY_SORTED_STR;
  }

  @Override
  public final SecretImmutable immutableCopy(Secret v) {
    if(v instanceof SecretImmutable) return (SecretImmutable)v;
    SecretImmutable out = new SecretImmutable((Secret)v);
    this.init(out);
    return out;
  }

  @Override
  public final boolean isImmutableVariant(Secret v) {
    return v instanceof SecretImmutable;
  }

  @Override
  public final IUpdatable mutableCopy(Secret v) {
    throw new RuntimeException("can not be implemented without updater");
  }

  @Override
  public final Class[] getImplClasses() {
    return new Class[]{
    SecretImmutable.class
    };
  }

  @Override
  public final Class getImmutableClass() {
    return SecretImmutable.class;
  }

  @Override
  public final String getEntityName() {
    return "Secret";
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
  public final Object entityGetPrimary(Secret instance) {
    return null;
  }
}
