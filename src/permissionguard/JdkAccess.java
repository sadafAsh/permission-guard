package permissionguard;

import java.lang.StackWalker.StackFrame;
import java.nio.file.StandardOpenOption;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/**
 * Checks made where the JDK itself opens files and sockets, so that access is seen whichever
 * library asks for it. Called by the woven JDK classes only.
 */
public final class JdkAccess {

    /** Who is behind an access: the permission it needs, and the caller, for messages. */
    private record Origin(int needed, String caller) {
    }

    /**
     * JDK classes whose file and socket use is the JDK's own business rather than the caller's:
     * loading classes and resources, time zone data, randomness, key stores, the socket pair
     * inside a selector, starting the application, flight recordings, its XML
     * settings and the container's limits. What a JDK class reads while it is initialized is too.
     */
    private static final List<String> JDK_OWN_WORK = List.of("jdk.internal.loader.", "java.lang.Class",
            "java.net.URLClassLoader", "java.util.ServiceLoader", "java.util.ResourceBundle",
            "sun.net.www.protocol.jar.", "java.time.", "sun.util.", "java.security.SecureRandom",
            "java.security.KeyStore", "sun.security.provider.", "sun.security.jca.",
            "sun.security.ssl.TrustStoreManager", "sun.nio.ch.PipeImpl", "sun.launcher.", "jdk.jfr.",
            "jdk.xml.internal.JdkXmlConfig", "jdk.internal.platform.");

    /** Spring Boot's reader of the jars inside an executable jar, which does what the JDK does for others. */
    private static final String NESTED_JARS = "org.springframework.boot.loader.";

    /** The JDK's logging, which may use files like the logging libraries. */
    private static final List<String> JDK_LOGGING = List.of("java.util.logging.", "jdk.internal.logger.");

    private static final String JDK_LDAP = "com.sun.jndi.ldap.";

    /** The methods of a class loader that find classes and resources. */
    private static final Set<String> LOADING = Set.of("loadClass", "findClass", "getResource", "getResources",
            "getResourceAsStream", "findResource", "findResources");

    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
    private static final ClassLoader PLATFORM_LOADER = ClassLoader.getPlatformClassLoader();

    /** The outgoing connections, with who opened them. Accepted connections are not in it. */
    private static final WeakIdentityMap<Origin> CONNECTIONS = new WeakIdentityMap<>();

    /** Package prefixes of the database drivers, whose access counts as database access. */
    static volatile List<String> databasePackages = List.of();

    /** Package prefixes of the libraries that may use anything. */
    static volatile List<String> trustedPackages = List.of();

    /** Package prefixes of the logging libraries, which may use files. */
    static volatile List<String> loggingPackages = List.of();

    /** The application's classes that may use files like a logging library. */
    static volatile Set<String> logWriters = Set.of();

    static volatile List<String> applicationPackages = List.of();

    private JdkAccess() {
    }

    public static void file(int needed, String operation) {
        if (PermissionGuard.limitsAccess()) {
            Origin origin = origin(needed);
            if (origin != null) {
                PermissionGuard.checkGranted(origin.needed(), operation + " by " + origin.caller());
            }
        }
    }

    /** For a channel, which is opened with a set of options. */
    public static void channel(Set<?> options, String operation) {
        boolean writes = options != null && (options.contains(StandardOpenOption.WRITE)
                || options.contains(StandardOpenOption.APPEND) || options.contains(StandardOpenOption.DELETE_ON_CLOSE));
        if (writes) {
            file(Permission.FILE_WRITE.mask, operation);
        }
        if (!writes || options.contains(StandardOpenOption.READ)) {
            file(Permission.FILE_READ.mask, operation);
        }
    }

    /** For a RandomAccessFile, which is opened with a mode such as "rw". */
    public static void randomAccess(String mode, String operation) {
        file(Permission.FILE_READ.mask, operation);
        if (mode != null && mode.startsWith("rw")) {
            file(Permission.FILE_WRITE.mask, operation);
        }
    }

    public static void copy(String operation) {
        file(Permission.FILE_READ.mask, operation);
        file(Permission.FILE_WRITE.mask, operation);
    }

    /** For an operation of the JDK's LDAP client, whichever library asks for it. */
    public static void directory(int needed, String operation) {
        PermissionGuard.checkAccess(needed, operation);
    }

    public static void connect(Object socket, String operation) {
        Origin origin = origin(Permission.NETWORK.mask);
        if (origin != null) {
            PermissionGuard.checkGranted(origin.needed(), operation + " by " + origin.caller());
            CONNECTIONS.put(socket, origin);
        }
    }

    /** Covers connections that were opened earlier, such as pooled ones. */
    public static void transfer(Object socket, String operation) {
        if (PermissionGuard.limitsAccess()) {
            Origin origin = CONNECTIONS.get(socket);
            if (origin != null) {
                PermissionGuard.checkGranted(origin.needed(),
                        operation + " on a connection opened by " + origin.caller());
            }
        }
    }

    /**
     * Whether a thread is being created by a library that serves the whole application with it, such
     * as a driver, a broker client or a logging library. It must not keep the limits of the method
     * that happened to come first.
     */
    static boolean isClientCreatingThread() {
        return WALKER.walk(frames -> {
            for (Iterator<StackFrame> iterator = frames.iterator(); iterator.hasNext();) {
                String name = iterator.next().getClassName();
                if (isIn(name, databasePackages) || isIn(name, trustedPackages) || isIn(name, loggingPackages)
                        || Clients.ofClass(name) != 0) {
                    return true;
                }
                if (isIn(name, applicationPackages)) {
                    return false;
                }
            }
            return false;
        });
    }

    /**
     * Decides from the call stack who is behind the use of a file or socket, and what it counts as.
     * That is the nearest caller outside the JDK. If it is only a helper of a driver, a client or a
     * logging library, those come before it, up to the application's own code.
     *
     * <p>Returns null if it is always allowed: a trusted library, a logger's file, the JDK's own
     * purposes, or the loading of a class or resource, as a server's own class loader does.
     */
    private static Origin origin(int needed) {
        boolean file = (needed & ~Permission.FILE.mask) == 0;
        return WALKER.walk(frames -> {
            Origin nearest = null;
            boolean decided = false;
            boolean ldap = false;
            for (Iterator<StackFrame> iterator = frames.iterator(); iterator.hasNext();) {
                StackFrame frame = iterator.next();
                String name = frame.getClassName();
                ClassLoader loader = frame.getDeclaringClass().getClassLoader();
                boolean jdk = loader == null || loader == PLATFORM_LOADER;
                if (jdk && nearest == null) {
                    if (isIn(name, JDK_OWN_WORK) || frame.getMethodName().equals("<clinit>")
                            || file && isIn(name, JDK_LOGGING)) {
                        return null;
                    }
                    ldap |= name.startsWith(JDK_LDAP);
                } else if (isLoading(frame)) {
                    return null;
                }
                if (jdk || decided) {
                    continue;
                }
                String caller = name + "." + frame.getMethodName();
                if (nearest == null) {
                    if (isIn(name, trustedPackages) || file && name.startsWith(NESTED_JARS)) {
                        return null;
                    }
                    int use = isIn(name, databasePackages) ? Permission.DATABASE.mask
                            : file ? Clients.ofFile(name, needed)
                            : ldap ? Permission.DIRECTORY.mask : needed;
                    nearest = new Origin(use, caller);
                    decided = use != needed;
                }
                if (file && !decided && (logWriters.contains(name) || isIn(name, loggingPackages))) {
                    return null;
                }
                if (!decided && isIn(name, applicationPackages)) {
                    decided = true;
                } else if (!decided) {
                    int use = isIn(name, databasePackages) ? Permission.DATABASE.mask
                            : file ? Clients.ofFile(name, needed) : Clients.ofClass(name);
                    if (use != 0 && use != needed) {
                        nearest = new Origin(use, caller);
                        decided = true;
                    }
                }
            }
            return nearest != null ? nearest : new Origin(ldap ? Permission.DIRECTORY.mask : needed, "the JDK");
        });
    }

    private static boolean isIn(String className, List<String> prefixes) {
        for (String prefix : prefixes) {
            if (className.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isLoading(StackFrame frame) {
        return LOADING.contains(frame.getMethodName())
                && ClassLoader.class.isAssignableFrom(frame.getDeclaringClass());
    }
}
