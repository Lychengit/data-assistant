package com.djzy.assistant.management.repo;

import static com.djzy.assistant.common.persistence.mybatis.SqlMapper.params;

import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import com.djzy.assistant.common.persistence.mybatis.SqlRow;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.sql.DataSource;

/**
 * {@link MetricAdminRepository} 的 PG 实现。
 *
 * <p>{@code aliases} / {@code derived_of} 是 {@code jsonb}，PG 需要显式 cast；
 * 异构库（测试用 H2）把 {@code jsonbCast} 设为 {@code false} 即可复用同一套 SQL。
 */
public final class JdbcMetricAdminRepository implements MetricAdminRepository {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
    private static final TypeReference<List<String>> LIST_TYPE = new TypeReference<>() {};

    private final SqlMapper sqlMapper;
    private final boolean jsonbCast;

    public JdbcMetricAdminRepository(DataSource dataSource) {
        this(dataSource, true);
    }

    public JdbcMetricAdminRepository(DataSource dataSource, boolean jsonbCast) {
        this.sqlMapper = new SqlMapper(dataSource, JdbcMetricAdminRepository.class);
        this.jsonbCast = jsonbCast;
    }

    @Override
    public List<MetricDefinitionView> list() {
        return sqlMapper.rows("list", params(), rs -> toView(rs));
    }

    @Override
    public Optional<MetricDefinitionView> find(String metricKey) {
        if (metricKey == null || metricKey.isBlank()) {
            return Optional.empty();
        }
        return sqlMapper.rows("find", params("metricKey", metricKey), rs -> toView(rs)).stream().findFirst();
    }

    @Override
    public void upsert(MetricDefinitionView metric) {
        int updated = sqlMapper.write("update", params(
                "jsonbCast", jsonbCast,
                "domain", metric.domain(),
                "name", metric.name(),
                "aliases", json(metric.aliases()),
                "definition", metric.definition(),
                "formula", metric.formula(),
                "timeBasis", metric.timeBasis(),
                "unit", metric.unit(),
                "scale", metric.scale(),
                "rounding", metric.rounding(),
                "derivedOf", json(metric.derivedOf()),
                "timezone", metric.timezone(),
                "basis", metric.basis(),
                "enabled", metric.enabled(),
                "metricKey", metric.metricKey()));
        if (updated == 0) {
            sqlMapper.write("insert", params(
                    "jsonbCast", jsonbCast,
                    "metricKey", metric.metricKey(),
                    "domain", metric.domain(),
                    "name", metric.name(),
                    "aliases", json(metric.aliases()),
                    "definition", metric.definition(),
                    "formula", metric.formula(),
                    "timeBasis", metric.timeBasis(),
                    "unit", metric.unit(),
                    "scale", metric.scale(),
                    "rounding", metric.rounding(),
                    "derivedOf", json(metric.derivedOf()),
                    "timezone", metric.timezone(),
                    "basis", metric.basis(),
                    "enabled", metric.enabled()));
        }
    }

    @Override
    public boolean setEnabled(String metricKey, boolean enabled) {
        return sqlMapper.write("enable", params("enabled", enabled, "metricKey", metricKey)) > 0;
    }

    @Override
    public boolean delete(String metricKey) {
        return sqlMapper.write("delete", params("metricKey", metricKey)) > 0;
    }

    @Override
    public List<Map<String, Object>> listUnitConversions() {
        return sqlMapper.rows("listUnitConversions", params(), rs -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("fromUnit", rs.getString("from_unit"));
            row.put("toUnit", rs.getString("to_unit"));
            row.put("factor", rs.getBigDecimal("factor"));
            return row;
        });
    }

    @Override
    public void upsertUnitConversion(String fromUnit, String toUnit, BigDecimal factor) {
        // 先 UPDATE 再 INSERT：不依赖各库的 upsert 方言（PG 的 ON CONFLICT / H2 的 MERGE 写法不同）
        int updated = sqlMapper.write("updateUnitConversion", params("factor", factor, "fromUnit", fromUnit, "toUnit", toUnit));
        if (updated == 0) {
            sqlMapper.write("insertUnitConversion", params("fromUnit", fromUnit, "toUnit", toUnit, "factor", factor));
        }
    }

    private static MetricDefinitionView toView(SqlRow rs) {
        return new MetricDefinitionView(
                rs.getString("metric_key"),
                rs.getString("domain"),
                rs.getString("name"),
                readList(rs.getString("aliases")),
                rs.getString("definition"),
                rs.getString("formula"),
                rs.getString("time_basis"),
                rs.getString("unit"),
                rs.getBigDecimal("scale"),
                rs.getInt("rounding"),
                readMap(rs.getString("derived_of")),
                rs.getString("timezone"),
                rs.getString("basis"),
                rs.getBoolean("enabled"));
    }

    private static Map<String, Object> readMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return MAPPER.readValue(json, MAP_TYPE);
        } catch (Exception e) {
            return Map.of();
        }
    }

    private static List<String> readList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return MAPPER.readValue(json, LIST_TYPE);
        } catch (Exception e) {
            return List.of();
        }
    }

    private static String json(Object value) {
        try {
            return MAPPER.writeValueAsString(value == null ? null : value);
        } catch (Exception e) {
            throw new IllegalStateException("口径字典序列化失败", e);
        }
    }
}
