package skip;

import hr.hrg.hipster.entity.IEnumGetter;
import hr.hrg.hipster.sql.Key;
import java.lang.Object;
import java.lang.Override;
import java.lang.String;

public final class SkipEntityImmutable implements SkipEntity, IEnumGetter {
  private String name;

  public SkipEntityImmutable() {
  }

  public SkipEntityImmutable(String name) {
    this.name = name;
  }

  public SkipEntityImmutable(SkipEntity v) {
    if(v == null) return;
    this.name = v.getName();
  }

  @Override
  public String getName() {
    return name;
  }

  @Override
  public final <T, E extends Key<T>> T getValue(E column) {
    return (T)this.getValue(column.ordinal());
  }

  @Override
  public final Object getValue(int _ordinal) {
    switch (_ordinal) {
    case 0: return this.name;
    default: throw new ArrayIndexOutOfBoundsException(_ordinal);
    }
  }
}
