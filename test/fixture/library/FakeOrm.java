package fixture.library;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;

/** Stands for a library such as Hibernate or MyBatis, which makes the JDBC calls for the application. */
public final class FakeOrm {

    private FakeOrm() {
    }

    public static void prepare(Connection connection, String sql) throws SQLException {
        connection.prepareStatement(sql);
    }

    public static void prepareWithOptions(Connection connection, String sql) throws SQLException {
        connection.prepareStatement(sql, 1, 2, 3);
    }

    public static void executeUpdate(Statement statement, String sql) throws SQLException {
        statement.executeUpdate(sql);
    }

    public static void executePrepared(PreparedStatement statement) throws SQLException {
        statement.executeUpdate();
    }
}
