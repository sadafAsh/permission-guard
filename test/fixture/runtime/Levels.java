package fixture.runtime;

import permissionguard.AllowOnly;
import permissionguard.AllowWrites;
import permissionguard.Permission;
import permissionguard.ReadOnly;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/** Runs actions under different @AllowOnly rules. The startup check cannot see what they do. */
public class Levels {

    @AllowOnly(Permission.DATABASE)
    public void database(Sources.Action action) throws Exception {
        action.run();
    }

    @AllowOnly(Permission.DATABASE_READ)
    public void databaseRead(Sources.Action action) throws Exception {
        action.run();
    }

    @AllowOnly(Permission.FILE)
    public void file(Sources.Action action) throws Exception {
        action.run();
    }

    @AllowOnly(Permission.FILE_READ)
    public void fileRead(Sources.Action action) throws Exception {
        action.run();
    }

    @AllowOnly(Permission.FILE_WRITE)
    public void fileWrite(Sources.Action action) throws Exception {
        action.run();
    }

    @AllowOnly(Permission.NETWORK)
    public void network(Sources.Action action) throws Exception {
        action.run();
    }

    @AllowOnly(Permission.EMAIL_SEND)
    public void emailSend(Sources.Action action) throws Exception {
        action.run();
    }

    @AllowOnly(Permission.EMAIL_READ)
    public void emailRead(Sources.Action action) throws Exception {
        action.run();
    }

    @AllowOnly({Permission.DATABASE, Permission.MESSAGING_PUBLISH})
    public void databaseAndPublish(Sources.Action action) throws Exception {
        action.run();
    }

    @AllowOnly(Permission.MESSAGING_CONSUME)
    public void consume(Sources.Action action) throws Exception {
        action.run();
    }

    @AllowOnly(Permission.MESSAGING)
    public void messaging(Sources.Action action) throws Exception {
        action.run();
    }

    @AllowOnly(Permission.DIRECTORY_READ)
    public void directoryRead(Sources.Action action) throws Exception {
        action.run();
    }

    @AllowOnly(Permission.DIRECTORY)
    public void directory(Sources.Action action) throws Exception {
        action.run();
    }

    @AllowOnly({})
    public void nothing(Sources.Action action) throws Exception {
        action.run();
    }

    @AllowOnly({Permission.DATABASE, Permission.FILE})
    public void databaseAndFiles(Sources.Action action) throws Exception {
        action.run();
    }

    /** The inner method allows what this one does not, which must not help. */
    @AllowOnly(Permission.DATABASE)
    public void databaseThenFile(Sources.Action action) throws Exception {
        file(action);
    }

    @AllowOnly({Permission.DATABASE, Permission.FILE})
    public void narrowedThenBack(Sources.Action action) throws Exception {
        databaseRead(() -> { });
        action.run();
    }

    @ReadOnly
    @AllowOnly(Permission.DATABASE)
    public void readOnlyDatabase(Sources.Action action) throws Exception {
        action.run();
    }

    /** @AllowWrites is for GET requests, and does not lift @AllowOnly. */
    @AllowOnly(Permission.DATABASE_READ)
    public void allowWritesInside(Sources.Action action) throws Exception {
        allowWrites(action);
    }

    @AllowWrites
    private void allowWrites(Sources.Action action) throws Exception {
        action.run();
    }

    @AllowOnly(Permission.DATABASE)
    public void databaseOnOtherThread(Sources.Action action) throws Exception {
        try {
            CompletableFuture.runAsync(() -> {
                try {
                    action.run();
                } catch (RuntimeException e) {
                    throw e;
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }).join();
        } catch (CompletionException e) {
            throw (RuntimeException) e.getCause();
        }
    }

    @AllowOnly(Permission.DATABASE_READ)
    public boolean writeIsBlocked() {
        return permissionguard.PermissionGuard.isActive();
    }

    @AllowOnly(Permission.DATABASE)
    public boolean databaseWriteIsBlocked() {
        return permissionguard.PermissionGuard.isActive();
    }

    @AllowOnly(Permission.DATABASE)
    public <T> T create(java.util.function.Supplier<T> supplier) {
        return supplier.get();
    }

    @AllowOnly(Permission.FILE_READ)
    static class WholeClass {
        void run(Sources.Action action) throws Exception {
            action.run();
        }
    }

    public void wholeClass(Sources.Action action) throws Exception {
        new WholeClass().run(action);
    }
}
