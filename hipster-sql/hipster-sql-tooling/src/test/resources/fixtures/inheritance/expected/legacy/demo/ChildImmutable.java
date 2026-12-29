package demo;

import hr.hrg.hipster.entity.IEnumGetter;
import hr.hrg.hipster.sql.Key;
import java.lang.Long;
import java.lang.Object;
import java.lang.Override;
import java.lang.String;
import javax.persistence.Id;

public final class ChildImmutable implements Child, IEnumGetter {
  private Long id;

  private String name;

  private int age;

  public ChildImmutable() {
  }

  public ChildImmutable(Long id, String name, int age) {
    this.id = id;
    this.name = name;
    this.age = age;
  }

  public ChildImmutable(Child v) {
    if(v == null) return;
    this.id = v.getId();
    this.name = v.getName();
    this.age = v.getAge();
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
  public int getAge() {
    return age;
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
    case 2: return this.age;
    default: throw new ArrayIndexOutOfBoundsException(_ordinal);
    }
  }

  @Override
  public boolean equals(Object o) {
    if(o == null || !(o instanceof Child)) return false;
    return id.equals(((Child)o).getId());
  }

  @Override
  public int hashCode() {
    return id.hashCode();
  }
}
