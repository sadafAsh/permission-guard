package permissionguard;

import java.util.List;
import java.util.Set;

/** Recognises the calls that use a database, files, the network or a {@link Clients client library}. */
final class Access {

    private static final Set<String> DATABASE = Set.of("java/sql/DriverManager", "java/sql/Connection",
            "java/sql/Statement", "java/sql/PreparedStatement", "java/sql/CallableStatement",
            "java/sql/ResultSet", "javax/sql/DataSource");
    private static final Set<String> READS_FILE = Set.of("java/io/FileInputStream", "java/io/FileReader");
    private static final Set<String> WRITES_FILE = Set.of("java/io/FileOutputStream", "java/io/FileWriter");
    /** Classes that both read and write, by which names a call can be told to do one. */
    private static final Set<String> CHANNELS = Set.of("java/io/RandomAccessFile", "java/nio/channels/FileChannel",
            "java/nio/channels/AsynchronousFileChannel");
    private static final List<String> CHANNEL_WRITES = List.of("write", "setLength", "truncate", "force", "transferFrom");
    private static final List<String> CHANNEL_READS = List.of("read", "transferTo");
    /** What methods of java.nio.file.Files that change files start with. Copying is separate. */
    private static final List<String> FILES_WRITES = List.of("write", "newOutputStream", "newBufferedWriter",
            "create", "delete", "move", "set");
    private static final Set<String> FILE_WRITES = Set.of("createNewFile", "createTempFile", "delete",
            "deleteOnExit", "mkdir", "mkdirs", "renameTo", "setLastModified", "setReadOnly", "setWritable",
            "setReadable", "setExecutable");
    /** Methods of java.io.File that only handle the path. */
    private static final Set<String> FILE_PATH_ONLY = Set.of("<init>", "getName", "getPath", "getParent",
            "getParentFile", "getAbsolutePath", "getAbsoluteFile", "isAbsolute", "toPath", "toURI", "toString",
            "equals", "hashCode", "compareTo");
    /** Classes whose constructors taking a file, or a string that names one, write it. */
    private static final Set<String> CREATES_FILE =
            Set.of("java/io/PrintWriter", "java/io/PrintStream", "java/util/Formatter");
    private static final Set<String> NETWORK = Set.of("java/net/Socket", "java/net/ServerSocket",
            "java/net/DatagramSocket", "java/net/MulticastSocket", "java/net/URLConnection",
            "java/net/HttpURLConnection", "javax/net/ssl/HttpsURLConnection", "javax/net/SocketFactory",
            "javax/net/ServerSocketFactory", "javax/net/ssl/SSLSocketFactory", "javax/net/ssl/SSLServerSocketFactory",
            "javax/net/ssl/SSLSocket", "java/nio/channels/SocketChannel", "java/nio/channels/ServerSocketChannel",
            "java/nio/channels/DatagramChannel", "java/nio/channels/AsynchronousSocketChannel",
            "java/nio/channels/AsynchronousServerSocketChannel", "java/net/http/HttpClient",
            "java/net/http/WebSocket");
    private static final Set<String> URL_CONNECT = Set.of("openConnection", "openStream", "getContent");

    private static final int FILE_ACCESS = Permission.FILE.mask;
    private static final int FILE_READ = Permission.FILE_READ.mask;
    private static final int FILE_WRITE = Permission.FILE_WRITE.mask;

    private Access() {
    }

    /**
     * What a call uses. It is allowed if at least one of the permissions in the mask is, because the
     * name of a call does not always tell which one it needs. 0 if it uses nothing.
     */
    static int of(String owner, String name, String descriptor) {
        if (Jdbc.alwaysWrites(owner, name)) {
            return Permission.DATABASE_WRITE.mask;
        }
        if (DATABASE.contains(owner) || Jdbc.connects(name, descriptor) || Jdbc.runsSql(owner, name, descriptor)) {
            return Permission.DATABASE.mask;
        }
        if (NETWORK.contains(owner) || owner.equals("java/net/URL") && URL_CONNECT.contains(name)) {
            return Permission.NETWORK.mask;
        }
        int file = fileUse(owner, name, descriptor);
        return file != 0 ? file : Clients.ofCall(owner, name);
    }

    /** What a call needs besides {@link #of}: a file copy reads one file and writes another, for example. */
    static int alsoNeeds(String owner, String name, String descriptor) {
        return owner.equals("java/nio/file/Files") && name.equals("copy")
                && descriptor.startsWith("(Ljava/nio/file/Path;Ljava/nio/file/Path;") ? FILE_READ
                : Clients.alsoNeeds(owner, name);
    }

    private static int fileUse(String owner, String name, String descriptor) {
        if (READS_FILE.contains(owner)) {
            return FILE_READ;
        }
        if (WRITES_FILE.contains(owner)) {
            return FILE_WRITE;
        }
        if (CHANNELS.contains(owner)) {
            return CHANNEL_WRITES.stream().anyMatch(name::startsWith) ? FILE_WRITE
                    : CHANNEL_READS.stream().anyMatch(name::startsWith) ? FILE_READ : FILE_ACCESS;
        }
        if (owner.equals("java/io/File")) {
            return FILE_PATH_ONLY.contains(name) ? 0 : FILE_WRITES.contains(name) ? FILE_WRITE : FILE_READ;
        }
        if (owner.equals("java/nio/file/Files")) {
            if (name.equals("copy")) {
                return descriptor.contains("Ljava/io/OutputStream;") ? FILE_READ : FILE_WRITE;
            }
            return name.equals("newByteChannel") ? FILE_ACCESS
                    : FILES_WRITES.stream().anyMatch(name::startsWith) ? FILE_WRITE : FILE_READ;
        }
        // Scanner(File), PrintWriter(File), PrintStream(String) and the like.
        if (name.equals("<init>") && owner.startsWith("java/")) {
            boolean takesFile = descriptor.startsWith("(Ljava/io/File;") || descriptor.startsWith("(Ljava/nio/file/Path;");
            if (CREATES_FILE.contains(owner)) {
                return takesFile || descriptor.startsWith("(Ljava/lang/String;") ? FILE_WRITE : 0;
            }
            return takesFile ? FILE_READ : 0;
        }
        return 0;
    }

    static String describe(String owner, String name) {
        String type = owner.replace('/', '.');
        return name.equals("<init>") ? "new " + type : type + "." + name;
    }
}
