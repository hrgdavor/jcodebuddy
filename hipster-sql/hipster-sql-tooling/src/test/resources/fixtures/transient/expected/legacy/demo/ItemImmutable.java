package demo;

import hr.hrg.hipster.entity.IEnumGetter;
import hr.hrg.hipster.sql.Key;
import java.lang.Long;
import java.lang.Object;
import java.lang.Override;
import java.lang.String;
import javax.persistence.Id;
import javax.persistence.Transient;

public final class ItemImmutable implements Item, IEnumGetter {
  private Long id;

  private String cache;

  private String name;

  public ItemImmutable() {
  }

  public ItemImmutable(Long id, String name) {
    this.id = id;
    this.name = name;
  }

  public ItemImmutable(Item v) {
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
  @Transient
  public String getCache() {
    return cache;
  }

  public void setCache(String cache) {
    this.cache = cache;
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
    case 2: return this.name;
    default: throw new ArrayIndexOutOfBoundsException(_ordinal);
    }
  }

  @Override
  public boolean equals(Object o) {
    if(o == null || !(o instanceof Item)) return false;
    return id.equals(((Item)o).getId());
  }

  @Override
  public int hashCode() {
    return id.hashCode();
  }
}
