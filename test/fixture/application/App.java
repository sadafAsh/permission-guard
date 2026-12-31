package fixture.application;

import fixture.library.FakeFiles;
import fixture.library.FakeLibrary;
import fixture.library.FakeServer;
import org.slf4j.FakeLogger;
import permissionguard.AllowOnly;
import permissionguard.ApplicationAllows;
import permissionguard.Permission;
import permissionguard.PermissionViolationException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.logging.FileHandler;
import java.util.logging.Logger;

/** An application that may use a database and read files, and nothing else. Exits with 1 on failure. */
@ApplicationAllows({Permission.DATABASE, Permission.FILE_READ})
public final class App {

    private interface Action {
        void run() throws Exception;
    }

    private static int failures;

    public static void main(String[] args) throws Exception {
        permissionguard.PermissionGuard.requireInstalled();
        Path file = Path.of(args[0]);
        // The application itself may not even name a socket.
        try (FakeServer server = new FakeServer()) {
            int port = server.port();
            check("application: file read", false, () -> FakeFiles.read(file));
            check("application: file write", true, () -> FakeFiles.write(file));
            check("application: file delete", true, () -> FakeFiles.deleteOldStyle(file));
            check("application: network", true, () -> FakeServer.connect(port));
            check("application: LDAP", true, () -> FakeLibrary.ldap(port));
            check("application: file write on another thread", true, () -> {
                try {
                    CompletableFuture.runAsync(() -> run(() -> FakeFiles.write(file))).join();
                } catch (java.util.concurrent.CompletionException e) {
                    throw (RuntimeException) e.getCause();
                }
            });
            check("application: a logging library's file", false, () -> FakeLogger.log(file));
            check("application: Java's own logging", false, () -> {
                FileHandler handler = new FileHandler(file + ".log");
                Logger logger = Logger.getLogger("app");
                logger.setUseParentHandlers(false);
                logger.addHandler(handler);
                logger.info("logged");
                handler.close();
                if (!Files.readString(Path.of(file + ".log")).contains("logged")) {
                    throw new IllegalStateException("nothing logged");
                }
            });
            check("application: a logging library's connection", true, () -> FakeLogger.logToServer(port));
            check("narrowed to database: file read", true, () -> databaseOnly(() -> FakeFiles.read(file)));
            check("narrowed to database: a logging library's file", false,
                    () -> databaseOnly(() -> FakeLogger.log(file)));
            check("narrowed to file read: file read", false, () -> fileRead(() -> FakeFiles.read(file)));
        }
        System.out.println(failures == 0 ? "All checks passed" : failures + " check(s) FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    @AllowOnly(Permission.DATABASE)
    private static void databaseOnly(Action action) throws Exception {
        action.run();
    }

    @AllowOnly(Permission.FILE_READ)
    private static void fileRead(Action action) throws Exception {
        action.run();
    }

    private static void run(Action action) {
        try {
            action.run();
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void check(String name, boolean blocked, Action action) throws Exception {
        boolean ok;
        try {
            action.run();
            ok = !blocked;
        } catch (PermissionViolationException e) {
            ok = blocked;
            if (!ok) {
                e.printStackTrace();
            }
        }
        if (!ok) {
            failures++;
        }
        System.out.println((ok ? "ok    " : "FAIL  ") + (blocked ? "blocks " : "allows ") + name);
    }
}
