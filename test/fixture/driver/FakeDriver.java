package fixture.driver;

import java.io.IOException;
import java.net.Socket;

/** Stands for a database driver: it is outside the application's packages and opens its own socket. */
public final class FakeDriver {

    private FakeDriver() {
    }

    public static Socket connect(int port) throws IOException {
        return new Socket("127.0.0.1", port);
    }

    public static void send(Socket socket) throws IOException {
        socket.getOutputStream().write(1);
    }
}
