package com.djzy.assistant.iface.doctor.repo;

import static com.djzy.assistant.common.persistence.mybatis.SqlMapper.params;

import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Optional;
import javax.sql.DataSource;

/** {@link MetricDictionary} 的 PG 实现（{@code metric_dictionary}，§6.1）。 */
public final class JdbcMetricDictionary implements MetricDictionary {

    private final SqlMapper sqlMapper;

    public JdbcMetricDictionary(DataSource dataSource) {
        this.sqlMapper = new SqlMapper(dataSource, JdbcMetricDictionary.class);
    }

    @Override
    public Optional<MetricInfo> find(String metricKey) {
        if (metricKey == null || metricKey.isBlank()) {
            return Optional.empty();
        }
        List<MetricInfo> rows = sqlMapper.rows("findActiveMetric", params("metricKey", metricKey), rs -> new MetricInfo(
                rs.getString("metric_key"),
                rs.getString("name"),
                rs.getString("unit"),
                rs.getInt("rounding"),
                rs.getString("basis"), rs.getString("definition"), rs.getString("time_basis")));
        return rows.stream().findFirst();
    }

    @Override
    public List<Map<String, Object>> options(String query, String cursor, int limit) {
        // 按字面匹配关键词，空关键词浏览全部。游标始终绑定参数。
        String term = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        String pattern = "%" + term.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
        return sqlMapper.list("metricOptions", params("pattern", pattern, "cursor", cursor, "limit", limit));
    }
}
