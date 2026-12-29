package demo;

import hr.hrg.hipster.entity.IUpdatable;
import hr.hrg.hipster.sql.Key;
import java.lang.Long;
import java.lang.Object;
import java.lang.Override;
import java.lang.String;
import javax.persistence.Id;

public class BaseUpdate implements Base, IUpdatable {
  protected long _changeSet0;

  protected Long id;

  protected String name;

  public BaseUpdate() {
  }

  public BaseUpdate(Long id, String name) {
    this.id = id;
    this.name = name;
  }

  public BaseUpdate(Base v) {
    if(v == null) return;
    this.id = v.getId();
    this.name = v.getName();
  }

  @Id
  public Long getId() {
    return id;
  }

  public BaseUpdate setId(Long id) {
    this._changeSet0 |= 1L;
    this.id = id;
    return this;
  }

  public String getName() {
    return name;
  }

  public BaseUpdate setName(String name) {
    this._changeSet0 |= 2L;
    this.name = name;
    return this;
  }

  @Override
  public <T> void setValue(Key<T> column, T value) {
    this.setValue(column.ordinal(), value);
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

  @Override
  public void setValue(int _ordinal, Object value) {
    switch (_ordinal) {
    case 0: this.id = (Long) value;break;
    case 1: this.name = (String) value;break;
    default: throw new ArrayIndexOutOfBoundsException(_ordinal);
    }
    this._changeSet0 |= (1L<<_ordinal);
  }

  @Override
  public boolean isEmpty() {
    return _changeSet0 == 0;
  }

  @Override
  public <T> boolean isChanged(Key<T> column) {
    return isChanged(column.ordinal());
  }

  @Override
  public boolean isChanged(int _ordinal) {
    return (_changeSet0 & (1L << _ordinal)) != 0;
  }

  @Override
  public <T> void setChanged(Key<T> column, boolean changed) {
    setChanged(column.ordinal(), changed);
  }

  @Override
  public void setChanged(int _ordinal, boolean changed) {
    if(changed) {
    this._changeSet0 |= (1L<<_ordinal);
    }else{
    this._changeSet0 &= ~(1L<<_ordinal);
    }
  }

  @Override
  public void setChanged(boolean changed) {
    if(changed){
    	_changeSet0 = 3L;
    }else{
    	_changeSet0 = 0;
    }
  }
}
