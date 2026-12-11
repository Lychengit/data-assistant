package com.djzy.assistant.iface.doctor.repo;

import static com.djzy.assistant.common.persistence.mybatis.SqlMapper.params;

import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;

/** 医生业务查询。接口层只传值，查询字段、过滤条件和排序都由 XML 声明。 */
public final class JdbcDoctorQueryExecutor implements DoctorQueryExecutor {
    private final SqlMapper sqlMapper;

    public JdbcDoctorQueryExecutor(DataSource dataSource) {
        this.sqlMapper = new SqlMapper(dataSource, JdbcDoctorQueryExecutor.class);
    }

    @Override
    public List<Map<String, Object>> listDoctors(String deptCode, int limit) {
        return sqlMapper.list("listDoctors", params("deptCode", deptCode, "limit", limit));
    }

    @Override
    public List<Map<String, Object>> performance(String month, String metricKey, String doctorId,
            String deptCode, int limit) {
        return sqlMapper.list("performance", params("month", month, "metricKey", metricKey,
                "doctorId", doctorId, "deptCode", deptCode, "limit", limit));
    }
}
