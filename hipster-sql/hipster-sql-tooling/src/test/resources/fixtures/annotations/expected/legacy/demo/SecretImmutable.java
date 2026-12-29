package demo;

import com.fasterxml.jackson.annotation.JsonIgnore;
import hr.hrg.hipster.entity.HipsterColumn;
import hr.hrg.hipster.entity.IEnumGetter;
import hr.hrg.hipster.sql.Key;
import java.lang.Long;
import java.lang.Object;
import java.lang.Override;
import java.lang.String;
import javax.persistence.Column;

public final class SecretImmutable implements Secret, IEnumGetter {
  private Long id;

  private String hidden;

  private String name;

  private int score;

  public SecretImmutable() {
  }

  public SecretImmutable(Long id, String hidden, String name, int score) {
    this.id = id;
    this.hidden = hidden;
    this.name = name;
    this.score = score;
  }

  public SecretImmutable(Secret v) {
    if(v == null) return;
    this.id = v.getId();
    this.hidden = v.getHidden();
    this.name = v.getName();
    this.score = v.getScore();
  }

  @Override
  public Long getId() {
    return id;
  }

  @Override
  @JsonIgnore
  public String getHidden() {
    return hidden;
  }

  @Override
  @HipsterColumn(
      sql = "UPPER(secret_name)",
      customTypeKey = "upper"
  )
  public String getName() {
    return name;
  }

  @Override
  @Column(
      name = "score_col"
  )
  @HipsterColumn(
      sql = "score * 10",
      customType = DemoType.class
  )
  public int getScore() {
    return score;
  }

  @Override
  public final <T, E extends Key<T>> T getValue(E column) {
    return (T)this.getValue(column.ordinal());
  }

  @Override
  public final Object getValue(int _ordinal) {
    switch (_ordinal) {
    case 0: return this.id;
    case 1: return this.hidden;
    case 2: return this.name;
    case 3: return this.score;
    default: throw new ArrayIndexOutOfBoundsException(_ordinal);
    }
  }
}
