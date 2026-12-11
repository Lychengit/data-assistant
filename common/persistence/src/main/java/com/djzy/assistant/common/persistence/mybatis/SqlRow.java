package com.djzy.assistant.common.persistence.mybatis;

import java.math.BigDecimal;
import java.sql.Clob;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Locale;

/** 用于多列投影和动态报表。统一列名大小写及 JDBC 驱动返回的值类型。 */
public final class SqlRow extends LinkedHashMap<String, Object> {
    @Override
    public Object put(String key, Object value) {
        // H2 的大文本以 CLOB 返回，需要趁 MyBatis 仍持有连接时读取。
        if (value instanceof Clob largeText) {
            try {
                value = largeText.getSubString(1, Math.toIntExact(largeText.length()));
            } catch (SQLException e) {
                throw new IllegalStateException("读取文本列失败 " + key, e);
            }
        }
        return super.put(key.toLowerCase(Locale.ROOT), value);
    }

    @Override
    public Object get(Object key) {
        return super.get(key instanceof String name ? name.toLowerCase(Locale.ROOT) : key);
    }

    public Object getObject(String column) {
        return get(column);
    }

    public <T> T getObject(String column, Class<T> type) {
        return type.cast(get(column));
    }

    public String getString(String column) {
        Object value = get(column);
        return value == null ? null : value.toString();
    }

    public long getLong(String column) {
        Object value = get(column);
        return value == null ? 0L : ((Number) value).longValue();
    }

    public int getInt(String column) {
        return Math.toIntExact(getLong(column));
    }

    public boolean getBoolean(String column) {
        return Boolean.TRUE.equals(get(column));
    }

    public BigDecimal getBigDecimal(String column) {
        Object value = get(column);
        return value == null ? null : new BigDecimal(value.toString());
    }

    public Timestamp getTimestamp(String column) {
        return switch (get(column)) {
            case null -> null;
            case Timestamp timestamp -> timestamp;
            case OffsetDateTime offset -> Timestamp.from(offset.toInstant());
            case Instant instant -> Timestamp.from(instant);
            case LocalDateTime time -> Timestamp.valueOf(time);
            default -> throw new IllegalStateException("列不是时间类型 " + column);
        };
    }
}
