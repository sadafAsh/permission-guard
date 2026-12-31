package org.slf4j;

import java.sql.Connection;
import java.sql.SQLException;

/** Stands for a logging library that logs to the database, which is trusted to write. */
public final class FakeAppender {

    private FakeAppender() {
    }

    public static void log(Connection connection) throws SQLException {
        connection.prepareStatement("INSERT INTO log VALUES (1)");
    }
}
