package fixture.runtime;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import permissionguard.DynamicSql;
import permissionguard.ReadOnly;

import java.util.Map;

/** Runs SQL through Spring. The writes are not annotated, so only the run-time check can see them. */
public class SpringDao {
    private static final JdbcClient.StatementSpec CLIENT_STATEMENT = () -> 1;

    private final JdbcTemplate template;
    private final JdbcClient client;
    private final SimpleJdbcInsert insert;

    public SpringDao(JdbcTemplate template, JdbcClient client, SimpleJdbcInsert insert) {
        this.template = template;
        this.client = client;
        this.insert = insert;
    }

    /** Hides the call from the startup check, as reflection or a library's callback would. */
    @ReadOnly
    public void readOnly(String method, String sql) throws Exception {
        SpringDao.class.getMethod(method, String.class).invoke(this, sql);
    }

    @DynamicSql("test")
    public void execute(String sql) {
        template.execute(sql);
    }

    @DynamicSql("test")
    public void query(String sql) {
        if (!template.queryForList(sql, 1, "a").isEmpty()) {
            throw new IllegalStateException("arguments changed");
        }
    }

    @DynamicSql("test")
    public void update(String sql) {
        template.update(sql, 1);
    }

    @DynamicSql("test")
    public void batchUpdate(String sql) {
        template.batchUpdate(sql, sql);
    }

    @DynamicSql("test")
    public void client(String sql) {
        client.sql(sql);
    }

    public void clientStatement(String sql) {
        CLIENT_STATEMENT.update();
    }

    public void insert(String value) {
        insert.execute(Map.of("name", value));
    }
}
