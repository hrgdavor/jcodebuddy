package demo;

import hr.hrg.hipster.entity.IEnumGetter;
import hr.hrg.hipster.sql.Key;
import java.lang.Object;
import java.lang.Override;
import java.lang.String;
import javax.persistence.Column;

public final class AccountImmutable implements Account, IEnumGetter {
  private String email;

  public AccountImmutable() {
  }

  public AccountImmutable(String email) {
    this.email = email;
  }

  public AccountImmutable(Account v) {
    if(v == null) return;
    this.email = v.getEmail();
  }

  @Override
  @Column(
      name = "email_col"
  )
  public String getEmail() {
    return email;
  }

  @Override
  public final <T, E extends Key<T>> T getValue(E column) {
    return (T)this.getValue(column.ordinal());
  }

  @Override
  public final Object getValue(int _ordinal) {
    switch (_ordinal) {
    case 0: return this.email;
    default: throw new ArrayIndexOutOfBoundsException(_ordinal);
    }
  }
}
