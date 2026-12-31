package permissionguard;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.FileSystems;
import java.nio.file.spi.FileSystemProvider;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ForkJoinTask;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Weaves JDK classes, for two purposes.
 *
 * <p>Threads: work handed to another thread runs in the scopes of the thread that handed it over.
 * ForkJoinTask covers parallel streams and CompletableFuture; FutureTask covers submitted and
 * scheduled tasks; ThreadPoolExecutor.execute covers the rest.
 *
 * <p>Access: files and sockets are checked where the JDK opens them, and directory operations in its
 * LDAP client, see {@link JdkAccess}.
 */
final class JdkHooks {

    private static final ClassDesc GUARD = PermissionGuard.class.describeConstable().orElseThrow();
    private static final ClassDesc ACCESS = JdkAccess.class.describeConstable().orElseThrow();
    private static final ClassDesc RUNNABLE = Runnable.class.describeConstable().orElseThrow();
    private static final MethodTypeDesc TAKES_OBJECT = MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_Object);

    /** The methods of the platform's file system provider that java.nio.file.Files ends up in. */
    private static final Map<String, Supplier<CodeTransform>> PROVIDER_METHODS = Map.of(
            "newByteChannel", withArgument("channel", 2, Set.class, "file open"),
            "newFileChannel", withArgument("channel", 2, Set.class, "file open"),
            "newAsynchronousFileChannel", withArgument("channel", 2, Set.class, "file open"),
            "newDirectoryStream", file(Permission.FILE_READ, "directory listing"),
            "createDirectory", file(Permission.FILE_WRITE, "directory creation"),
            "createSymbolicLink", file(Permission.FILE_WRITE, "link creation"),
            "createLink", file(Permission.FILE_WRITE, "link creation"),
            "implDelete", file(Permission.FILE_WRITE, "file delete"),
            "copy", atStart(code -> code.loadConstant("file copy")
                    .invokestatic(ACCESS, "copy", MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_String))),
            "move", file(Permission.FILE_WRITE, "file move"));

    private static final String LDAP_CONTEXT = "com.sun.jndi.ldap.LdapCtx";

    /** For each class, the methods to weave and how. A method is named with or without its descriptor. */
    private static final Map<String, Map<String, Supplier<CodeTransform>>> HOOKS = new HashMap<>();
    private static final List<Class<?>> CLASSES = new ArrayList<>();

    private JdkHooks() {
    }

    /** The JDK modules with woven classes. A cut-down JDK may lack java.naming. */
    static List<Module> modules() {
        return Stream.of("java.base", "java.naming").flatMap(name -> ModuleLayer.boot().findModule(name).stream())
                .toList();
    }

    /** Chooses what to weave in this JDK, and returns the classes concerned. */
    static List<Class<?>> prepare() throws ClassNotFoundException {
        add(ForkJoinTask.class, Map.of("<init>", () -> JdkHooks::capture, "doExec", Run::new));
        add(FutureTask.class, Map.of("<init>", () -> JdkHooks::capture, "run", Run::new, "runAndReset", Run::new));
        add(ThreadPoolExecutor.class, Map.of("execute", atStart(code -> code.aload(1)
                .invokestatic(GUARD, "propagate", MethodTypeDesc.of(RUNNABLE, RUNNABLE)).astore(1))));

        add(FileInputStream.class, Map.of("<init>(Ljava/io/File;)V", file(Permission.FILE_READ, "file read")));
        add(FileOutputStream.class, Map.of("<init>(Ljava/io/File;Z)V", file(Permission.FILE_WRITE, "file write")));
        add(RandomAccessFile.class, Map.of("<init>(Ljava/io/File;Ljava/lang/String;Z)V",
                withArgument("randomAccess", 2, String.class, "file open")));
        Map<String, Supplier<CodeTransform>> file = new HashMap<>();
        file.put("normalizedList", file(Permission.FILE_READ, "directory listing"));
        for (String change : List.of("createNewFile", "delete", "deleteOnExit", "mkdir", "renameTo",
                "setLastModified", "setReadOnly", "setWritable(ZZ)Z", "setReadable(ZZ)Z", "setExecutable(ZZ)Z",
                "createTempFile(Ljava/lang/String;Ljava/lang/String;Ljava/io/File;)Ljava/io/File;")) {
            file.put(change, file(Permission.FILE_WRITE, "File." + change.replaceAll("\\(.*", "")));
        }
        add(File.class, file);
        Class<?> provider = FileSystems.getDefault().provider().getClass();
        for (; provider != FileSystemProvider.class && provider != Object.class; provider = provider.getSuperclass()) {
            Map<String, Supplier<CodeTransform>> hooks = new HashMap<>();
            for (Method method : provider.getDeclaredMethods()) {
                int modifiers = method.getModifiers();
                if (PROVIDER_METHODS.containsKey(method.getName()) && !Modifier.isAbstract(modifiers)
                        && !Modifier.isNative(modifiers)) {
                    hooks.put(method.getName(), PROVIDER_METHODS.get(method.getName()));
                }
            }
            if (!hooks.isEmpty()) {
                add(provider, hooks);
            }
        }
        if (!HOOKS.values().stream().anyMatch(hooks -> hooks.containsKey("newByteChannel"))) {
            throw new IllegalStateException("this JDK's file system provider is not recognised");
        }

        add(Class.forName("sun.nio.ch.NioSocketImpl"), Map.of("connect", socket("connect", "socket connect"),
                "read", socket("transfer", "socket read"), "write", socket("transfer", "socket write")));
        add(Class.forName("sun.nio.ch.SocketChannelImpl"), Map.of(
                "connect", socket("connect", "socket connect"),
                "blockingConnect", socket("connect", "socket connect"),
                "read", socket("transfer", "socket read"), "blockingRead", socket("transfer", "socket read"),
                "write", socket("transfer", "socket write"),
                "blockingWriteFully", socket("transfer", "socket write")));

        if (modules().size() > 1) {
            Map<String, Supplier<CodeTransform>> ldap = new HashMap<>();
            for (String name : List.of("bind", "rebind", "unbind", "rename", "createSubcontext", "destroySubcontext",
                    "modifyAttributes")) {
                ldap.put("c_" + name, directory(Permission.DIRECTORY_WRITE, "LDAP " + name));
            }
            for (String name : List.of("lookup", "search", "getAttributes", "list", "listBindings")) {
                ldap.put("c_" + name, directory(Permission.DIRECTORY_READ, "LDAP " + name));
            }
            add(Class.forName(LDAP_CONTEXT, false, ClassLoader.getPlatformClassLoader()), ldap);
        }
        return CLASSES;
    }

    /** Returns the woven class, or null if nothing is to be woven in the class. */
    static byte[] weave(String className, byte[] bytes) {
        Map<String, Supplier<CodeTransform>> hooks = HOOKS.get(className);
        if (hooks == null) {
            return null;
        }
        Set<String> woven = new HashSet<>();
        ClassFile classFile = ClassFile.of();
        byte[] result = classFile.transformClass(classFile.parse(bytes), (builder, element) -> {
            String key = element instanceof MethodModel method && method.code().isPresent() ? key(hooks, method) : null;
            if (key != null) {
                woven.add(key);
                builder.transformMethod((MethodModel) element,
                        MethodTransform.transformingCode(CodeTransform.ofStateful(hooks.get(key))));
            } else {
                builder.with(element);
            }
        });
        if (!woven.equals(hooks.keySet())) {
            throw new IllegalStateException("this JDK's " + className + " lacks one of " + hooks.keySet());
        }
        return result;
    }

    private static String key(Map<String, ?> hooks, MethodModel method) {
        String name = method.methodName().stringValue();
        String withDescriptor = name + method.methodType().stringValue();
        return hooks.containsKey(withDescriptor) ? withDescriptor : hooks.containsKey(name) ? name : null;
    }

    private static void add(Class<?> type, Map<String, Supplier<CodeTransform>> hooks) {
        HOOKS.put(type.getName().replace('.', '/'), hooks);
        CLASSES.add(type);
    }

    private static Supplier<CodeTransform> file(Permission needed, String operation) {
        return check("file", needed, operation);
    }

    private static Supplier<CodeTransform> directory(Permission needed, String operation) {
        return check("directory", needed, operation);
    }

    private static Supplier<CodeTransform> check(String check, Permission needed, String operation) {
        return atStart(code -> code.loadConstant(needed.mask).loadConstant(operation).invokestatic(ACCESS, check,
                MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_int, ConstantDescs.CD_String)));
    }

    /** A check that looks at an argument of the method, which tells whether it reads or writes. */
    private static Supplier<CodeTransform> withArgument(String check, int slot, Class<?> type, String operation) {
        ClassDesc argument = type.describeConstable().orElseThrow();
        return atStart(code -> code.aload(slot).loadConstant(operation).invokestatic(ACCESS, check,
                MethodTypeDesc.of(ConstantDescs.CD_void, argument, ConstantDescs.CD_String)));
    }

    private static Supplier<CodeTransform> socket(String check, String operation) {
        return atStart(code -> code.aload(0).loadConstant(operation).invokestatic(ACCESS, check,
                MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_Object, ConstantDescs.CD_String)));
    }

    /** Adds code at the start of a method. */
    private static Supplier<CodeTransform> atStart(Consumer<CodeBuilder> advice) {
        return () -> new CodeTransform() {
            @Override
            public void atStart(CodeBuilder code) {
                advice.accept(code);
            }

            @Override
            public void accept(CodeBuilder code, CodeElement element) {
                code.with(element);
            }
        };
    }

    /** In a constructor: remember the scopes the task is created in. */
    private static void capture(CodeBuilder code, CodeElement element) {
        if (element instanceof ReturnInstruction) {
            code.aload(0).invokestatic(GUARD, "capture", TAKES_OBJECT);
        }
        code.with(element);
    }

    /** Around the method that runs a task: switch to the task's scopes, and back afterwards. */
    private static final class Run implements CodeTransform {

        private int previous;
        private Label bodyStart;

        @Override
        public void atStart(CodeBuilder code) {
            previous = code.allocateLocal(TypeKind.REFERENCE);
            code.aload(0)
                    .invokestatic(GUARD, "begin", MethodTypeDesc.of(ConstantDescs.CD_Object, ConstantDescs.CD_Object))
                    .astore(previous);
            bodyStart = code.newBoundLabel();
        }

        @Override
        public void accept(CodeBuilder code, CodeElement element) {
            if (element instanceof ReturnInstruction) {
                end(code);
            }
            code.with(element);
        }

        @Override
        public void atEnd(CodeBuilder code) {
            Label bodyEnd = code.newBoundLabel();
            code.exceptionCatchAll(bodyStart, bodyEnd, bodyEnd);
            end(code);
            code.athrow();
        }

        private void end(CodeBuilder code) {
            code.aload(previous).invokestatic(GUARD, "end", TAKES_OBJECT);
        }
    }
}
