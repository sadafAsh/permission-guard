package permissionguard;

import java.util.Set;

/**
 * Runtime side of the guard. Applications call {@link #requireInstalled} and {@link #isActive};
 * the other methods are called by woven code.
 */
public final class PermissionGuard {

    private enum Kind { READ_ONLY, ALLOW_ONLY, GET_REQUEST, OTHER_REQUEST, ALLOW_WRITES }

    /**
     * One scope entered by a thread, with the mask of the permissions that it blocks. Immutable, so
     * that threads can share their scopes.
     */
    private record Scope(Kind kind, String name, int blocked, Scope outer) {
    }

    /** A task that runs in the scopes of the thread that submitted it. */
    private record Propagated(Runnable task, Scope scopes) implements Runnable {

        @Override
        public void run() {
            Scope previous = SCOPES.get();
            SCOPES.set(scopes);
            try {
                task.run();
            } finally {
                SCOPES.set(previous);
            }
        }
    }

    private static final Set<String> POOL_WORKER_CREATORS = Set.of(
            "java.util.concurrent.ThreadPoolExecutor.addWorker", "java.util.concurrent.ForkJoinPool.createWorker");

    /**
     * The innermost scope of each thread. A new thread starts in the scopes of the thread that
     * created it, except a pool's worker, which instead takes the scopes of each task it runs, and
     * the threads that a driver, a broker client or a logging library starts to serve everyone.
     */
    private static final InheritableThreadLocal<Scope> SCOPES = new InheritableThreadLocal<>() {
        @Override
        protected Scope childValue(Scope parent) {
            return parent == null || isPoolCreatingWorker() || JdkAccess.isClientCreatingThread() ? null : parent;
        }
    };

    /** The scopes in which tasks were created, for the tasks that were created in any. */
    private static final WeakIdentityMap<Scope> TASK_SCOPES = new WeakIdentityMap<>();

    static volatile boolean installed;

    /** What {@link ApplicationAllows} does not grant, on any thread, and the class it is on. */
    static volatile int blockedInApplication;
    static volatile String application;

    private PermissionGuard() {
    }

    /** Fails if the JVM was started without the agent, in which case nothing would be enforced. */
    public static void requireInstalled() {
        if (!installed) {
            throw new IllegalStateException(
                    "@ReadOnly is not enforced: start Java with -javaagent:permission-guard.jar=<base packages>");
        }
    }

    /**
     * Whether database writes are blocked on the current thread. Use it to enforce the same in the
     * database, with a user that can only read and a read-only transaction.
     */
    public static boolean isActive() {
        return writeBlocker() != null || blockerOf(Permission.DATABASE_WRITE.mask) != null;
    }

    public static void enter(String method, int blocked) {
        push(Kind.READ_ONLY, "@ReadOnly " + method, blocked);
    }

    public static void enterAllowOnly(String method, int blocked) {
        push(Kind.ALLOW_ONLY, "@AllowOnly " + method, blocked);
    }

    public static void enterRequest(String httpMethod, String handler) {
        boolean get = "GET".equals(httpMethod) || "HEAD".equals(httpMethod);
        push(get ? Kind.GET_REQUEST : Kind.OTHER_REQUEST,
                httpMethod + " request to " + handler + " (read-only unless marked @AllowWrites)", 0);
    }

    public static void enterAllowWrites(String method) {
        push(Kind.ALLOW_WRITES, method, 0);
    }

    public static void exit() {
        SCOPES.set(SCOPES.get().outer());
    }

    public static void checkSql(String sql) {
        if (sql != null && (writeBlocker() != null || limitsAccess())) {
            boolean write = Sql.isWrite(sql);
            checkAccess(write ? Permission.DATABASE_WRITE.mask : Permission.DATABASE_READ.mask,
                    "SQL: " + Sql.summary(sql));
        }
    }

    /** For a method marked @Writes, which does not say what it writes to. */
    public static void checkWrite(String operation) {
        String blocker = writeBlocker();
        if (blocker == null) {
            blocker = blockerOf(Permission.ANY_WRITE);
        }
        if (blocker != null) {
            throw violation("Write", blocker, operation);
        }
    }

    /** Checks a call that needs at least one of the permissions in the mask. */
    public static void checkAccess(int needed, String operation) {
        String blocker = (needed & ~Permission.READ_ONLY_BLOCKS) == 0 ? writeBlocker() : null;
        if (blocker != null) {
            throw violation("Write", blocker, operation);
        }
        checkGranted(needed, operation);
    }

    /** The same, without what {@link ReadOnly} adds: opening a connection is not yet a write. */
    static void checkGranted(int needed, String operation) {
        String blocker = blockerOf(needed);
        if (blocker != null) {
            String access = Permission.describe(needed);
            throw violation(Character.toUpperCase(access.charAt(0)) + access.substring(1), blocker, operation);
        }
    }

    /** Whether any kind of access is blocked on the current thread. */
    static boolean limitsAccess() {
        if (blockedInApplication != 0) {
            return true;
        }
        for (Scope scope = SCOPES.get(); scope != null; scope = scope.outer()) {
            if (scope.blocked() != 0) {
                return true;
            }
        }
        return false;
    }

    /** Remembers the scopes in which a task is created. */
    public static void capture(Object task) {
        Scope scopes = SCOPES.get();
        if (scopes != null) {
            TASK_SCOPES.put(task, scopes);
        }
    }

    /** Switches to the scopes a task was created in, if any. Returns what to pass to {@link #end}. */
    public static Object begin(Object task) {
        Scope previous = SCOPES.get();
        Scope captured = TASK_SCOPES.get(task);
        if (captured != null && captured != previous) {
            SCOPES.set(captured);
        }
        return previous;
    }

    public static void end(Object previous) {
        if (SCOPES.get() != previous) {
            SCOPES.set((Scope) previous);
        }
    }

    /** Makes a task run in the current scopes, whichever thread runs it. */
    public static Runnable propagate(Runnable task) {
        Scope scopes = SCOPES.get();
        return scopes == null || task == null ? task : new Propagated(task, scopes);
    }

    /** What blocks every permission in the mask: a scope's rule or the application's. Null if nothing does. */
    private static String blockerOf(int needed) {
        // Two rules that each block a part of the mask block all of it together.
        int blocked = blockedInApplication;
        if ((needed & ~blocked) == 0) {
            return "@ApplicationAllows of " + application;
        }
        for (Scope scope = SCOPES.get(); scope != null; scope = scope.outer()) {
            blocked |= scope.blocked();
            if ((needed & ~blocked) == 0) {
                return scope.name();
            }
        }
        return null;
    }

    /** The scope that blocks writes: any @ReadOnly, or a GET request with no @AllowWrites inside it. */
    private static String writeBlocker() {
        boolean writesAllowed = false;
        for (Scope scope = SCOPES.get(); scope != null; scope = scope.outer()) {
            switch (scope.kind()) {
                case READ_ONLY -> {
                    return scope.name();
                }
                case GET_REQUEST -> {
                    if (!writesAllowed) {
                        return scope.name();
                    }
                }
                case ALLOW_WRITES -> writesAllowed = true;
                case ALLOW_ONLY, OTHER_REQUEST -> { }
            }
        }
        return null;
    }

    private static void push(Kind kind, String name, int blocked) {
        SCOPES.set(new Scope(kind, name, blocked, SCOPES.get()));
    }

    private static boolean isPoolCreatingWorker() {
        return StackWalker.getInstance().walk(frames -> frames.anyMatch(
                frame -> POOL_WORKER_CREATORS.contains(frame.getClassName() + "." + frame.getMethodName())));
    }

    private static PermissionViolationException violation(String what, String blocker, String operation) {
        return new PermissionViolationException(what + " blocked inside " + blocker + ": " + operation);
    }
}
