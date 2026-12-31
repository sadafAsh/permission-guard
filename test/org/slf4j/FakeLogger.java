package org.slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Stands for a logging library, which is trusted to write its log file. */
public final class FakeLogger {

    private FakeLogger() {
    }

    /** A logging library compresses old files with the help of another library. */
    public static void rollOver(Path file) throws IOException {
        fixture.library.FakeFiles.write(file);
    }

    /** Logging must not be a way around the limits: this is what Log4Shell did. */
    public static void logToServer(int port) throws IOException {
        new java.net.Socket("127.0.0.1", port).close();
    }

    public static void log(Path file) throws IOException {
        Files.writeString(file, "logged");
    }
}
