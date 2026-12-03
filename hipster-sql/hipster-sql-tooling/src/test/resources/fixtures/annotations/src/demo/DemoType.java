package demo;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import hr.hrg.hipster.type.ICustomType;

/** A fixture custom type: the generated Meta must name it, not reflect it. */
public class DemoType implements ICustomType<Integer> {

    @Override
    public Integer get(ResultSet rs, int index) throws SQLException {
        return rs.getInt(index);
    }

    @Override
    public void set(PreparedStatement ps, int index, Integer value) throws SQLException {
        ps.setInt(index, value);
    }
}
