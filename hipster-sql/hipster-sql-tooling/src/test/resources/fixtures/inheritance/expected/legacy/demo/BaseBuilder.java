package demo;

import java.lang.Long;
import java.lang.String;

public class BaseBuilder extends BaseUpdate implements Base {
  public BaseBuilder() {
    super();
  }

  public BaseBuilder(Base v) {
    super(v);
  }

  public BaseBuilder(Long id, String name) {
    super(id,name);
  }

  public BaseImmutable build() {
    return new BaseImmutable(this);
  }

  public BaseBuilder id(Long v) {
    setId(v); return this;
  }

  public BaseBuilder name(String v) {
    setName(v); return this;
  }
}
