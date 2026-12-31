package fixture.runtime;

import permissionguard.LogWriter;

import java.io.FileWriter;
import java.io.IOException;
import java.net.Socket;
import java.nio.file.Path;

/** The application's own logger. Its files are allowed everywhere, but nothing else is. */
@LogWriter
public class AppLogger {

    public static void log(Path file) throws IOException {
        try (FileWriter writer = new FileWriter(file.toFile(), true)) {
            writer.write("logged");
        }
    }

    public static void logToServer(int port) throws IOException {
        new Socket("127.0.0.1", port).close();
    }
}
