package demo;

import java.lang.Long;
import java.lang.String;

public class ChildBuilder extends ChildUpdate implements Child {
  public ChildBuilder() {
    super();
  }

  public ChildBuilder(Child v) {
    super(v);
  }

  public ChildBuilder(Long id, String name, int age) {
    super(id,name,age);
  }

  public ChildImmutable build() {
    return new ChildImmutable(this);
  }

  public ChildBuilder id(Long v) {
    setId(v); return this;
  }

  public ChildBuilder name(String v) {
    setName(v); return this;
  }

  public ChildBuilder age(int v) {
    setAge(v); return this;
  }
}
