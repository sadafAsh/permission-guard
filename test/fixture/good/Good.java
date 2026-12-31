package fixture.good;

import fixture.driver.FakeDriver;
import org.slf4j.FakeLogger;
import permissionguard.ReadOnly;
import permissionguard.Source;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;

public class Good {
    private Connection connection;

    @ReadOnly
    void read() throws SQLException {
        connection.prepareStatement("SELECT * FROM t WHERE note = 'DELETE FROM t' FOR UPDATE").executeQuery();
        System.out.println("Updated the settings page");
    }

    @ReadOnly
    String anySourceReadsFile() throws IOException {
        return Files.readString(Path.of("x"));
    }

    @ReadOnly(sources = Source.DATABASE)
    void databaseOnly() throws SQLException {
        connection.prepareStatement("SELECT 1").executeQuery();
    }

    @ReadOnly(sources = Source.DATABASE)
    void throughDriverAndLogger() throws IOException {
        FakeDriver.connect(1);
        FakeLogger.log(Path.of("x"));
    }

    void write() throws SQLException {
        connection.prepareStatement("DELETE FROM t").executeUpdate();
    }
}
