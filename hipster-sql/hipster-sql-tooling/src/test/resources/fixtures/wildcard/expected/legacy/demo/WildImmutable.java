package demo;

import hr.hrg.hipster.entity.IEnumGetter;
import hr.hrg.hipster.sql.Key;
import java.lang.Object;
import java.lang.Override;
import java.lang.String;
import java.util.List;

public final class WildImmutable implements Wild, IEnumGetter {
  private List<String> names;

  public WildImmutable() {
  }

  public WildImmutable(List<String> names) {
    this.names = names;
  }

  public WildImmutable(Wild v) {
    if(v == null) return;
    this.names = v.getNames();
  }

  @Override
  public List<String> getNames() {
    return names;
  }

  @Override
  public final <T, E extends Key<T>> T getValue(E column) {
    return (T)this.getValue(column.ordinal());
  }

  @Override
  public final Object getValue(int _ordinal) {
    switch (_ordinal) {
    case 0: return this.names;
    default: throw new ArrayIndexOutOfBoundsException(_ordinal);
    }
  }
}
