package fixture.library;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;

/** A server on this computer for code that may not use sockets to try and connect to. */
public final class FakeServer implements AutoCloseable {

    private final ServerSocket server;

    public FakeServer() throws IOException {
        server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
    }

    public int port() {
        return server.getLocalPort();
    }

    public static void connect(int port) throws IOException {
        new Socket("127.0.0.1", port).close();
    }

    @Override
    public void close() throws IOException {
        server.close();
    }
}
