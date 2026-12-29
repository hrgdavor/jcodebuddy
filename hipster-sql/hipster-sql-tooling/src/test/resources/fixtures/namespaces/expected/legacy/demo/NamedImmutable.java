package demo;

import hr.hrg.hipster.entity.IEnumGetter;
import hr.hrg.hipster.sql.Key;
import java.lang.Long;
import java.lang.Object;
import java.lang.Override;
import java.lang.String;

public final class NamedImmutable implements Named, IEnumGetter {
  private Long key;

  private String memo;

  private String label;

  private String notes;

  private String hidden;

  public NamedImmutable() {
  }

  public NamedImmutable(Long key, String memo, String label, String notes, String hidden) {
    this.key = key;
    this.memo = memo;
    this.label = label;
    this.notes = notes;
    this.hidden = hidden;
  }

  public NamedImmutable(Named v) {
    if(v == null) return;
    this.key = v.getKey();
    this.memo = v.getMemo();
    this.label = v.getLabel();
    this.notes = v.getNotes();
    this.hidden = v.getHidden();
  }

  @Override
  @Id
  public Long getKey() {
    return key;
  }

  @Override
  @Transient
  public String getMemo() {
    return memo;
  }

  @Override
  @Column(
      name = "label_col"
  )
  public String getLabel() {
    return label;
  }

  @Override
  @HipsterColumn(
      skip = true
  )
  public String getNotes() {
    return notes;
  }

  @Override
  @JsonIgnore
  public String getHidden() {
    return hidden;
  }

  @Override
  public final <T, E extends Key<T>> T getValue(E column) {
    return (T)this.getValue(column.ordinal());
  }

  @Override
  public final Object getValue(int _ordinal) {
    switch (_ordinal) {
    case 0: return this.key;
    case 1: return this.memo;
    case 2: return this.label;
    case 3: return this.notes;
    case 4: return this.hidden;
    default: throw new ArrayIndexOutOfBoundsException(_ordinal);
    }
  }
}
