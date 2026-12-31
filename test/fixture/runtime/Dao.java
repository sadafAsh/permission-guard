package fixture.runtime;

import permissionguard.DynamicSql;
import permissionguard.ReadOnly;
import permissionguard.Writes;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/** Passes the startup check, because the SQL is only known at run time. */
public class Dao {
    private final Connection connection;

    public Dao(Connection connection) {
        this.connection = connection;
    }

    @ReadOnly
    public long readOnly(String sql) throws SQLException {
        try {
            run(sql);
            return 42L;
        } finally {
            sql.length();
        }
    }

    @DynamicSql("test")
    @ReadOnly
    public void readOnlyWithKeys(String sql) throws SQLException {
        connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
    }

    @DynamicSql("test")
    @ReadOnly
    public void readOnlyWithOptions(String sql) throws SQLException {
        connection.prepareStatement(sql, 1, 2, 3);
    }

    @ReadOnly
    public void nested(String sql) throws SQLException {
        readOnly("SELECT 1");
        run(sql);
    }

    @ReadOnly
    public void reflective() throws Exception {
        Dao.class.getMethod("save").invoke(this);
    }

    @ReadOnly
    public void fails() {
        throw new IllegalArgumentException("expected");
    }

    @Writes
    public void save() {
    }

    @DynamicSql("test")
    public void run(String sql) throws SQLException {
        connection.prepareStatement(sql);
    }
}
