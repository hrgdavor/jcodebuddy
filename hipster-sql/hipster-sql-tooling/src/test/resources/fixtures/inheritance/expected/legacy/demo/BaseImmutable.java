package demo;

import hr.hrg.hipster.entity.IEnumGetter;
import hr.hrg.hipster.sql.Key;
import java.lang.Long;
import java.lang.Object;
import java.lang.Override;
import java.lang.String;
import javax.persistence.Id;

public final class BaseImmutable implements Base, IEnumGetter {
  private Long id;

  private String name;

  public BaseImmutable() {
  }

  public BaseImmutable(Long id, String name) {
    this.id = id;
    this.name = name;
  }

  public BaseImmutable(Base v) {
    if(v == null) return;
    this.id = v.getId();
    this.name = v.getName();
  }

  @Override
  @Id
  public Long getId() {
    return id;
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
    case 0: return this.id;
    case 1: return this.name;
    default: throw new ArrayIndexOutOfBoundsException(_ordinal);
    }
  }

  @Override
  public boolean equals(Object o) {
    if(o == null || !(o instanceof Base)) return false;
    return id.equals(((Base)o).getId());
  }

  @Override
  public int hashCode() {
    return id.hashCode();
  }
}
