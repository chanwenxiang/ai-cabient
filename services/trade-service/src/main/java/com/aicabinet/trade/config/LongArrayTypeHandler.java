package com.aicabinet.trade.config;

import java.sql.Array;
import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.MappedTypes;

/** PostgreSQL BIGINT[] ↔ Long[]，用于券定义的线长范围。 */
@MappedTypes(Long[].class)
public class LongArrayTypeHandler extends BaseTypeHandler<Long[]> {

    private static final Long[] EMPTY = new Long[0];

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, Long[] parameter, JdbcType jdbcType)
            throws SQLException {
        Object[] values = new Object[parameter.length];
        System.arraycopy(parameter, 0, values, 0, parameter.length);
        Array array = ps.getConnection().createArrayOf("bigint", values);
        ps.setArray(i, array);
    }

    @Override
    public Long[] getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return fromObject(rs.getObject(columnName));
    }

    @Override
    public Long[] getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return fromObject(rs.getObject(columnIndex));
    }

    @Override
    public Long[] getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        return fromObject(cs.getObject(columnIndex));
    }

    private Long[] fromObject(Object value) throws SQLException {
        if (value == null) {
            return null;
        }
        if (value instanceof Array array) {
            Object raw = array.getArray();
            if (raw instanceof Long[] longs) {
                return longs;
            }
            if (raw instanceof Object[] objects) {
                Long[] out = new Long[objects.length];
                for (int i = 0; i < objects.length; i++) {
                    out[i] = objects[i] == null ? null : ((Number) objects[i]).longValue();
                }
                return out;
            }
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty() || "{}".equals(text)) {
            return EMPTY;
        }
        if (text.startsWith("{") && text.endsWith("}")) {
            text = text.substring(1, text.length() - 1);
        }
        if (text.isBlank()) {
            return EMPTY;
        }
        String[] parts = text.split(",");
        Long[] out = new Long[parts.length];
        for (int i = 0; i < parts.length; i++) {
            out[i] = Long.parseLong(parts[i].trim());
        }
        return out;
    }
}
