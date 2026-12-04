package demo;

import hr.hrg.hipster.entity.HipsterColumn;
import hr.hrg.hipster.entity.IEnumGetter;
import hr.hrg.hipster.sql.BooleanEnum;
import hr.hrg.hipster.sql.Key;
import java.lang.Deprecated;
import java.lang.Long;
import java.lang.Object;
import java.lang.Override;
import java.lang.String;
import java.util.List;
import javax.persistence.Column;
import javax.persistence.Id;

public final class UserImmutable implements User, IEnumGetter {
  private Long id;

  private List<String> name;

  private int age = 5;

  private boolean something;

  private boolean active;

  private String rest;

  public UserImmutable() {
  }

  public UserImmutable(Long id, List<String> name, int age, boolean something, boolean active,
      String rest) {
    this.id = id;
    this.name = name;
    this.age = age;
    this.something = something;
    this.active = active;
    this.rest = rest;
  }

  public UserImmutable(User v) {
    if(v == null) return;
    this.id = v.getId();
    this.name = v.getName();
    this.age = v.getAge();
    this.something = v.hasSomething();
    this.active = v.isActive();
    this.rest = v.getRest();
  }

  @Override
  @Id
  public Long getId() {
    return id;
  }

  @Override
  @Deprecated
  @Column(
      name = "user_name"
  )
  public List<String> getName() {
    return name;
  }

  @Override
  @HipsterColumn(
      initial = "5",
      required = BooleanEnum.TRUE
  )
  public int getAge() {
    return age;
  }

  @Override
  public boolean hasSomething() {
    return something;
  }

  @Override
  public boolean isActive() {
    return active;
  }

  @Override
  @HipsterColumn(
      keepRest = true
  )
  public String getRest() {
    return rest;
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
    case 3: return this.something;
    case 4: return this.active;
    case 5: return this.rest;
    default: throw new ArrayIndexOutOfBoundsException(_ordinal);
    }
  }

  @Override
  public boolean equals(Object o) {
    if(o == null || !(o instanceof User)) return false;
    return id.equals(((User)o).getId());
  }

  @Override
  public int hashCode() {
    return id.hashCode();
  }
}
