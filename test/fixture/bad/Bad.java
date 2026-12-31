package fixture.bad;

import fixture.library.FakeLibrary;
import permissionguard.ReadOnly;
import permissionguard.Source;
import permissionguard.Writes;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;

/** Each @ReadOnly method reaches exactly one violation, in a different way. */
public class Bad {
    interface Service {
        void run() throws SQLException;
    }

    static class ServiceImpl implements Service {
        private Repository repository;

        public void run() throws SQLException {
            repository.insert();
        }
    }

    static class BaseRepository {
        Connection connection;

        void insert() throws SQLException {
            connection.prepareStatement("insert into t values (1)").executeQuery();
        }
    }

    static class Repository extends BaseRepository {
    }

    private Service service;
    private PreparedStatement statement;
    private String table;

    @ReadOnly
    void throughInterfaceAndSuperclass() throws SQLException {
        service.run();
    }

    @ReadOnly
    void throughLambda() {
        List.of(1).forEach(x -> save());
    }

    @ReadOnly
    void throughMethodReference() {
        List.of("x").forEach(this::saveOne);
    }

    @ReadOnly
    String concatenatedSql() {
        return "UPDATE " + table + " SET x = 1";
    }

    @ReadOnly
    void executeUpdate() throws SQLException {
        statement.executeUpdate();
    }

    @ReadOnly
    void springUpdate(org.springframework.jdbc.core.JdbcTemplate template, String sql) {
        template.update(sql);
    }

    @ReadOnly(sources = Source.DATABASE)
    String databaseOnlyReadsFile() throws IOException {
        return load();
    }

    @ReadOnly(sources = Source.FILE)
    void filesOnlyUsesDatabase() throws SQLException {
        statement.executeQuery();
    }

    /** Only found when calls are followed into libraries. */
    @ReadOnly(sources = Source.DATABASE)
    void throughLibrary() throws IOException {
        FakeLibrary.copy(Path.of("x"));
    }

    String load() throws IOException {
        return Files.readString(Path.of("x"));
    }

    @Writes
    void save() {
    }

    @Writes
    void saveOne(String value) {
    }

    @ReadOnly
    static class WholeClass {
        String anyMethod() {
            return "WITH d AS (DELETE FROM t RETURNING *) SELECT * FROM d";
        }
    }
}
