package demo;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import hr.hrg.hipster.entity.HipsterColumn;
import hr.hrg.hipster.entity.HipsterEntity;

@HipsterEntity
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME)
public interface Secret {

    Long getId();

    @JsonIgnore
    String getHidden();

    @HipsterColumn(sql = "UPPER(secret_name)", customTypeKey = "upper")
    String getName();

    @javax.persistence.Column(name = "score_col")
    @HipsterColumn(sql = "score * 10", customType = DemoType.class)
    int getScore();
}
