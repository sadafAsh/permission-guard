package fixture.library;

import java.io.FileInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Hashtable;
import javax.naming.Context;
import javax.naming.NamingException;
import javax.naming.directory.InitialDirContext;

/** Stands for a third-party library: it is outside the application's packages and does its own I/O. */
public final class FakeLibrary {

    private FakeLibrary() {
    }

    public static String readFile(Path file) throws IOException {
        return Files.readString(file);
    }

    public static void readStream(Path file) throws IOException {
        new FileInputStream(file.toFile()).close();
    }

    /** Three file accesses behind one call. */
    public static void copy(Path file) throws IOException {
        readFile(file);
        readStream(file);
    }

    public static Socket connect(int port) throws IOException {
        return new Socket("127.0.0.1", port);
    }

    public static void connectChannel(int port) throws IOException {
        SocketChannel.open(new InetSocketAddress("127.0.0.1", port)).close();
    }

    public static void send(Socket socket) throws IOException {
        socket.getOutputStream().write(1);
    }

    /** Uses the JDK's LDAP client, which wraps what goes wrong while connecting. */
    public static void ldap(int port) throws NamingException {
        Hashtable<String, String> environment = new Hashtable<>();
        environment.put(Context.INITIAL_CONTEXT_FACTORY, "com.sun.jndi.ldap.LdapCtxFactory");
        environment.put(Context.PROVIDER_URL, "ldap://127.0.0.1:" + port);
        try {
            new InitialDirContext(environment).close();
        } catch (NamingException e) {
            if (e.getRootCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw e;
        }
    }
}
