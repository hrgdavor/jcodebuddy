package demo;

import static hr.hrg.hipster.sql.HipsterSqlUtil.annotation;

import hr.hrg.hipster.entity.ColumnMeta;
import hr.hrg.hipster.entity.EntityMeta;
import hr.hrg.hipster.entity.IUpdatable;
import hr.hrg.hipster.sql.HipsterSql;
import hr.hrg.hipster.sql.ImmutableList;
import java.lang.Boolean;
import java.lang.Class;
import java.lang.Integer;
import java.lang.Long;
import java.lang.Object;
import java.lang.Override;
import java.lang.RuntimeException;
import java.lang.String;
import java.util.Arrays;
import java.util.List;

/**
 * Example meta from EntitySource:
 * <pre>
 * UserMeta meta = (UserMeta) hip.getEntitySource().getFor(User.class);</pre>
 *
 * Example dao class with proper generic arguments:
 * <pre>
 * import hr.hrg.hipster.entity.*;
 * import hr.hrg.hipster.sql.*;
 * import demo.*;
 *
 * public class UserDao extends EntityDao&lt;User, Long, ColumnMeta, UserMeta&gt;{
 *
 * 	public UserDao(IHipsterConnection conn) {
 *
 * 		super(User.class, conn);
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
 * public class UserCache extends SimpleEntityCache&lt;User, Long, UserMeta&gt;{
 *
 * 	public UserCache(HipsterSql hipster) {
 *
 * 		super(hipster.getEventHub(), (UserMeta)hipster.getEntitySource().getFor(User.class));
 * 	}
 * }
 * </pre>
 *
 * Example listener:
 * <pre>
 * hip.getEventHub().addListener(User.class,(IEntityEventListener&lt;User, Long, UserMeta&gt;)
 * 		(type, id, old, updated, delta, meta, batchId) -> {
 * 	// your code here
 * }, EntityEventType.AFTER_CHANGE, EntityEventType.AFTER_ADD);// if no types are provided here, then it is subscription for all types 
 * </pre>
 *
 */
public class UserMeta extends EntityMeta<User, Long, ColumnMeta, Object> {
  public static final Class<User> ENTITY_CLASS = User.class;

  public static final String ENTITY_NAME = "User";

  public static final int COLUMN_COUNT = 6;

  private static final String[] COLUMN_ARRAY_SORTED_STR = {"active","age","id","rest","something","user_name"};

  private static final String[] FIELD_ARRAY_SORTED_STR = {"active","age","id","name","rest","something"};

  /**
   * ordinal: 0
   */
  public final ColumnMeta<Long> id;

  /**
   * ordinal: 1
   */
  public final ColumnMeta<List> name;

  /**
   * ordinal: 2
   */
  public final ColumnMeta<Integer> age;

  /**
   * ordinal: 3
   */
  public final ColumnMeta<Boolean> something;

  /**
   * ordinal: 4
   */
  public final ColumnMeta<Boolean> active;

  /**
   * ordinal: 5
   */
  public final ColumnMeta<String> rest;

  private final int _ordinal;

  public UserMeta(HipsterSql hipster, int _ordinal) {
    super(_ordinal, "user_table", ENTITY_CLASS, hipster);
    this._ordinal = _ordinal;

    id = new ColumnMeta<Long>(0, "id","id","getId",false,this,Long.class,null,"",null);
    name = new ColumnMeta<List>(1, "name","user_name","getName",false,this,List.class,null,"",null,String.class);
    age = new ColumnMeta<Integer>(2, "age","age","getAge",true,this,Integer.class,int.class,"",null);
    something = new ColumnMeta<Boolean>(3, "something","something","hasSomething",false,this,Boolean.class,boolean.class,"",null).withAnnotations();
    active = new ColumnMeta<Boolean>(4, "active","active","isActive",false,this,Boolean.class,boolean.class,"",null).withAnnotations();
    rest = new ColumnMeta<String>(5, "rest","rest","getRest",false,this,String.class,null,"",null);

    _columnArray = new ColumnMeta[]{id,name,age,something,active,rest};
    _columns =  ImmutableList.safe((ColumnMeta[])_columnArray);
    _columnArraySorted = new ColumnMeta[]{active,age,id,rest,something,name};
    _columnArraySortedStr = COLUMN_ARRAY_SORTED_STR;
    this._columnCount = COLUMN_COUNT;
    _fieldArraySorted = new ColumnMeta[]{active,age,id,name,rest,something};
    _fieldArraySortedStr = FIELD_ARRAY_SORTED_STR;
    _keepRestColumn = rest;
  }

  @Override
  public final UserImmutable immutableCopy(User v) {
    if(v instanceof UserImmutable) return (UserImmutable)v;
    UserImmutable out = new UserImmutable((User)v);
    this.init(out);
    return out;
  }

  @Override
  public final boolean isImmutableVariant(User v) {
    return v instanceof UserImmutable;
  }

  @Override
  public final IUpdatable mutableCopy(User v) {
    throw new RuntimeException("can not be implemented without updater");
  }

  @Override
  public final Class[] getImplClasses() {
    return new Class[]{
    UserImmutable.class
    };
  }

  @Override
  public final Class getImmutableClass() {
    return UserImmutable.class;
  }

  @Override
  public final String getEntityName() {
    return "User";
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
  public final Long entityGetPrimary(User instance) {
    return instance.getId();
  }
}
