package fixture.layers.good;

import permissionguard.AllowOnly;
import permissionguard.ApplicationAllows;
import permissionguard.LogWriter;
import permissionguard.Permission;
import permissionguard.ReadOnly;
import permissionguard.Source;

import java.io.FileWriter;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;

/** Each level narrows the one above and stays within it. */
@ApplicationAllows({Permission.DATABASE, Permission.FILE, Permission.NETWORK})
public class Shop {

    private Connection connection;

    @AllowOnly(Permission.DATABASE)
    void order() throws SQLException, IOException {
        connection.prepareStatement("INSERT INTO orders VALUES (1)").executeUpdate();
        Log.log("ordered");
    }

    @AllowOnly(Permission.DATABASE_READ)
    void find() throws SQLException {
        connection.prepareStatement("SELECT * FROM orders").executeQuery();
    }

    @AllowOnly(Permission.FILE_READ)
    String template() throws IOException {
        return Files.readString(Path.of("template"));
    }

    @AllowOnly({Permission.FILE_WRITE, Permission.NETWORK})
    void download() throws IOException {
        try (var in = URI.create("http://localhost/").toURL().openStream()) {
            Files.copy(in, Path.of("copy"));
        }
    }

    @ReadOnly(sources = {Source.DATABASE, Source.FILE})
    @AllowOnly({Permission.DATABASE_READ, Permission.FILE_READ})
    void both() throws SQLException, IOException {
        find();
        template();
    }

    @AllowOnly({Permission.DATABASE, Permission.FILE_READ})
    static class Reports {
        @AllowOnly(Permission.FILE_READ)
        String template() throws IOException {
            return Files.readString(Path.of("report"));
        }
    }

    @LogWriter
    static class Log {
        static void log(String text) throws IOException {
            try (FileWriter writer = new FileWriter("log", true)) {
                writer.write(text);
            }
        }
    }
}
