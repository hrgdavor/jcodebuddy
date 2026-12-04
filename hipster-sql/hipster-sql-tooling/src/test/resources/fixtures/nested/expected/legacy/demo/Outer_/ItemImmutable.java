package demo.Outer_;

import demo.Outer;
import hr.hrg.hipster.entity.IEnumGetter;
import hr.hrg.hipster.sql.Key;
import java.lang.Long;
import java.lang.Object;
import java.lang.Override;
import java.lang.String;

public final class ItemImmutable implements Outer.Item, IEnumGetter {
  private Long id;

  private String name;

  public ItemImmutable() {
  }

  public ItemImmutable(Long id, String name) {
    this.id = id;
    this.name = name;
  }

  public ItemImmutable(Outer.Item v) {
    if(v == null) return;
    this.id = v.getId();
    this.name = v.getName();
  }

  @Override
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
}
