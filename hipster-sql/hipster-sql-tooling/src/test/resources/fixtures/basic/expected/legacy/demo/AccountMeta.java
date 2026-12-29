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

/**
 * Example meta from EntitySource:
 * <pre>
 * AccountMeta meta = (AccountMeta) hip.getEntitySource().getFor(Account.class);</pre>
 *
 * Example dao class with proper generic arguments:
 * <pre>
 * import hr.hrg.hipster.entity.*;
 * import hr.hrg.hipster.sql.*;
 * import demo.*;
 *
 * public class AccountDao extends EntityDao&lt;Account, Object, ColumnMeta, AccountMeta&gt;{
 *
 * 	public AccountDao(IHipsterConnection conn) {
 *
 * 		super(Account.class, conn);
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
 * public class AccountCache extends SimpleEntityCache&lt;Account, Object, AccountMeta&gt;{
 *
 * 	public AccountCache(HipsterSql hipster) {
 *
 * 		super(hipster.getEventHub(), (AccountMeta)hipster.getEntitySource().getFor(Account.class));
 * 	}
 * }
 * </pre>
 *
 * Example listener:
 * <pre>
 * hip.getEventHub().addListener(Account.class,(IEntityEventListener&lt;Account, Object, AccountMeta&gt;)
 * 		(type, id, old, updated, delta, meta, batchId) -> {
 * 	// your code here
 * }, EntityEventType.AFTER_CHANGE, EntityEventType.AFTER_ADD);// if no types are provided here, then it is subscription for all types 
 * </pre>
 *
 */
public class AccountMeta extends EntityMeta<Account, Object, ColumnMeta, Object> {
  public static final Class<Account> ENTITY_CLASS = Account.class;

  public static final String ENTITY_NAME = "Account";

  public static final int COLUMN_COUNT = 1;

  private static final String[] COLUMN_ARRAY_SORTED_STR = {"email_col"};

  private static final String[] FIELD_ARRAY_SORTED_STR = {"email"};

  /**
   * ordinal: 0
   */
  public final ColumnMeta<String> email;

  private final int _ordinal;

  public AccountMeta(HipsterSql hipster, int _ordinal) {
    super(_ordinal, "Account", ENTITY_CLASS, hipster);
    this._ordinal = _ordinal;

    email = new ColumnMeta<String>(0, "email","email_col","getEmail",false,this,String.class,null,"",null);

    _columnArray = new ColumnMeta[]{email};
    _columns =  ImmutableList.safe((ColumnMeta[])_columnArray);
    _columnArraySorted = new ColumnMeta[]{email};
    _columnArraySortedStr = COLUMN_ARRAY_SORTED_STR;
    this._columnCount = COLUMN_COUNT;
    _fieldArraySorted = new ColumnMeta[]{email};
    _fieldArraySortedStr = FIELD_ARRAY_SORTED_STR;
  }

  @Override
  public final AccountImmutable immutableCopy(Account v) {
    if(v instanceof AccountImmutable) return (AccountImmutable)v;
    AccountImmutable out = new AccountImmutable((Account)v);
    this.init(out);
    return out;
  }

  @Override
  public final boolean isImmutableVariant(Account v) {
    return v instanceof AccountImmutable;
  }

  @Override
  public final IUpdatable mutableCopy(Account v) {
    throw new RuntimeException("can not be implemented without updater");
  }

  @Override
  public final Class[] getImplClasses() {
    return new Class[]{
    AccountImmutable.class
    };
  }

  @Override
  public final Class getImmutableClass() {
    return AccountImmutable.class;
  }

  @Override
  public final String getEntityName() {
    return "Account";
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
  public final Object entityGetPrimary(Account instance) {
    return null;
  }
}
