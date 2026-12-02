package poc;

import io.agentscope.core.session.JournalSessionLog;
import io.agentscope.extensions.jdbc.JdbcDistributedStore;
import io.agentscope.harness.agent.session.StoreSessionStorage;
import java.util.List;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

final class SharedStore {
    private static final HikariDataSource DATA_SOURCE = create();

    private static HikariDataSource create() {
        var config = new HikariConfig();
        config.setJdbcUrl(System.getenv("AGENTSCOPE_POC_JDBC_URL"));
        config.setUsername(System.getenv("AGENTSCOPE_POC_DB_USER"));
        config.setPassword(System.getenv("AGENTSCOPE_POC_DB_PASSWORD"));
        config.setMaximumPoolSize(8);
        return new HikariDataSource(config);
    }

    static JournalSessionLog open(String namespace) {
        var backend = JdbcDistributedStore.create(DATA_SOURCE).baseStore();
        return new JournalSessionLog(new StoreSessionStorage(backend, List.of("poc", namespace)), "session");
    }
}
