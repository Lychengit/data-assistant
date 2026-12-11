package com.djzy.assistant.common.persistence.mybatis;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import javax.sql.DataSource;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.LocalCacheScope;
import org.apache.ibatis.type.JdbcType;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.support.DataAccessUtils;

/** 按仓储加载同包的 Mapper XML。每次调用使用 Spring 管理的连接，参与调用方已有的事务。 */
public final class SqlMapper {
    private final SqlSessionTemplate session;
    private final String namespace;

    public SqlMapper(DataSource dataSource, Class<?> repository) {
        namespace = repository.getName();
        var configuration = new Configuration();
        // 权限和状态每次都读库。即使事务中最后两次查询参数相同，也不复用旧对象。
        configuration.setLocalCacheScope(LocalCacheScope.STATEMENT);
        configuration.setCallSettersOnNulls(true);
        configuration.setJdbcTypeForNull(JdbcType.NULL);
        var factory = new SqlSessionFactoryBean();
        factory.setDataSource(dataSource);
        factory.setConfiguration(configuration);
        var resource = new ClassPathResource(namespace.replace('.', '/') + "Mapper.xml", repository.getClassLoader());
        factory.setMapperLocations(resource);
        try {
            session = new SqlSessionTemplate(factory.getObject());
        } catch (Exception e) {
            throw new IllegalStateException("无法加载持久层映射 " + resource.getPath(), e);
        }
    }

    public <T> List<T> list(String statement, Map<String, Object> arguments) {
        return session.selectList(namespace + "." + statement, arguments);
    }

    public <T> T one(String statement, Map<String, Object> arguments) {
        // 保留原单行查询的契约：行数必须恰好为一，列值本身可以为空。
        return DataAccessUtils.nullableSingleResult(list(statement, arguments));
    }

    public <T> List<T> rows(String statement, Map<String, Object> arguments, Function<SqlRow, T> mapping) {
        return this.<SqlRow>list(statement, arguments).stream().map(mapping).toList();
    }

    public int write(String statement, Map<String, Object> arguments) {
        return session.update(namespace + "." + statement, arguments);
    }

    /** 显式传递字段名和参数。HashMap 保留空值，SQL 是否更新对应列由 XML 决定。 */
    public static Map<String, Object> params(Object... pairs) {
        Map<String, Object> result = new HashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            result.put((String) pairs[i], pairs[i + 1]);
        }
        return result;
    }
}
