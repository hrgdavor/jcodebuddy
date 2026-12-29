package demo;

import hr.hrg.hipster.entity.HipsterEntity;

/** Every annotation here has a deliberately colliding simple name; none is the library type. */
@HipsterEntity
public interface Named {

    @Id
    Long getKey();

    @Transient
    String getMemo();

    @Column(name = "label_col")
    String getLabel();

    @HipsterColumn(skip = true)
    String getNotes();

    @JsonIgnore
    String getHidden();
}
