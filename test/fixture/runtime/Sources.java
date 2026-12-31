package fixture.runtime;

import fixture.driver.FakeDriver;
import fixture.library.FakeLibrary;
import permissionguard.ReadOnly;
import permissionguard.Source;

import java.io.FileInputStream;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.naming.directory.InitialDirContext;

/** Runs actions under different source restrictions. */
public class Sources {

    public interface Action {
        void run() throws Exception;
    }

    @ReadOnly(sources = Source.DATABASE)
    public void databaseOnly(Action action) throws Exception {
        action.run();
    }

    @ReadOnly(sources = {Source.DATABASE, Source.FILE})
    public void databaseAndFiles(Action action) throws Exception {
        action.run();
    }

    @ReadOnly(sources = Source.FILE)
    public void filesOnly(Action action) throws Exception {
        action.run();
    }

    @ReadOnly
    public void anySource(Action action) throws Exception {
        action.run();
    }

    // The actions are created outside the @ReadOnly methods, so the startup check cannot see what
    // they do and only the run-time check applies.

    public static Action readFile(Path file) {
        return () -> Files.readString(file);
    }

    public static Action openFileStream(Path file) {
        return () -> new FileInputStream(file.toFile()).close();
    }

    public static Action openSocket(int port) {
        return () -> new Socket("127.0.0.1", port).close();
    }

    public static Action httpClient() {
        return () -> HttpClient.newHttpClient().close();
    }

    public static Action urlConnection(int port) {
        return () -> URI.create("http://127.0.0.1:" + port + "/").toURL().openConnection();
    }

    public static Action ldap() {
        return () -> new InitialDirContext().close();
    }

    public static Action query(Dao dao) {
        return () -> dao.run("SELECT 1");
    }

    public static Action driverSocket(int port) {
        return () -> FakeDriver.send(FakeDriver.connect(port));
    }

    public static Action driverSend(Socket open) {
        return () -> FakeDriver.send(open);
    }

    // Access through a library is only seen where the JDK opens the file or socket.

    public static Action libraryFile(Path file) {
        return () -> FakeLibrary.readFile(file);
    }

    public static Action libraryFileStream(Path file) {
        return () -> FakeLibrary.readStream(file);
    }

    public static Action librarySocket(int port) {
        return () -> FakeLibrary.connect(port).close();
    }

    public static Action libraryChannel(int port) {
        return () -> FakeLibrary.connectChannel(port);
    }

    public static Action librarySend(Socket open) {
        return () -> FakeLibrary.send(open);
    }

    public static Action libraryLdap(int port) {
        return () -> FakeLibrary.ldap(port);
    }

    public static Action libraryLog(Path file) {
        return () -> org.slf4j.FakeLogger.log(file);
    }

    public static Action loadClass() {
        return () -> new LoadedLater();
    }
}
