package permissionguard;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Weaves the advice into an application class: around @ReadOnly, @AllowOnly and
 * @AllowWrites methods and HTTP handlers, to enter and leave their scope, and before calls that write or use a
 * source, to block those the current scopes do not allow. In a library, only its calls to JDBC, mail and
 * message brokers are checked.
 */
final class Weaver {

    private static final ClassDesc GUARD = PermissionGuard.class.describeConstable().orElseThrow();
    private static final ClassDesc HTTP_EXCHANGE = ClassDesc.of("com.sun.net.httpserver.HttpExchange");
    /** The packages whose calls are checked in libraries. */
    private static final List<byte[]> CHECKED_PACKAGES = Stream.concat(Stream.of("java/sql/"),
            Clients.CALLED_PACKAGES.stream()).map(name -> name.getBytes(StandardCharsets.US_ASCII)).toList();
    private static final ClassDesc STRING = ConstantDescs.CD_String;
    private static final MethodTypeDesc NO_ARGS = MethodTypeDesc.of(ConstantDescs.CD_void);
    private static final MethodTypeDesc ONE_STRING = MethodTypeDesc.of(ConstantDescs.CD_void, STRING);
    private static final MethodTypeDesc INT_AND_STRING =
            MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_int, STRING);
    private static final MethodTypeDesc STRING_AND_INT =
            MethodTypeDesc.of(ConstantDescs.CD_void, STRING, ConstantDescs.CD_int);

    private Weaver() {
    }

    static byte[] weave(byte[] bytes, ClassLoader loader) {
        ClassFile classFile = classFile(loader);
        ClassModel owner = classFile.parse(bytes);
        Map<String, Boolean> wrapped = wrappedMethods(owner, loader);
        boolean logWriter = ClassIndex.isLogWriter(owner);
        return classFile.transformClass(owner, (builder, element) -> {
            if (element instanceof MethodModel method && method.code().isPresent()) {
                builder.transformMethod(method, MethodTransform.transformingCode(
                        CodeTransform.ofStateful(() -> new Advice(owner, method, logWriter,
                                wrapped.get(ClassIndex.nameAndType(method))))));
            } else {
                builder.with(element);
            }
        });
    }

    /**
     * Checks the JDBC, mail and broker calls that a library makes, so that writes through Hibernate, Spring
     * Data, MyBatis, KafkaTemplate and the like are seen. Returns null if the class makes none.
     */
    static byte[] weaveLibrary(byte[] bytes, ClassLoader loader) {
        if (CHECKED_PACKAGES.stream().noneMatch(name -> contains(bytes, name))) {
            return null;
        }
        ClassFile classFile = classFile(loader);
        ClassModel owner = classFile.parse(bytes);
        Set<MethodModel> calling = owner.methods().stream().filter(Weaver::hasCheckedCall).collect(Collectors.toSet());
        if (calling.isEmpty()) {
            return null;
        }
        return classFile.transformClass(owner, (builder, element) -> {
            if (element instanceof MethodModel method && calling.contains(method)) {
                builder.transformMethod(method, MethodTransform.transformingCode(Weaver::checkLibraryCall));
            } else {
                builder.with(element);
            }
        });
    }

    /** Checks the methods of a client library's own class on entry, before they send or queue anything. */
    static byte[] weaveClient(byte[] bytes, ClassLoader loader) {
        ClassFile classFile = classFile(loader);
        ClassModel owner = classFile.parse(bytes);
        String type = owner.thisClass().asInternalName();
        return classFile.transformClass(owner, (builder, element) -> {
            if (element instanceof MethodModel method && method.code().isPresent()
                    && Clients.ofCall(type, method.methodName().stringValue()) != 0) {
                String name = method.methodName().stringValue();
                builder.transformMethod(method, MethodTransform.transformingCode(new CodeTransform() {
                    @Override
                    public void atStart(CodeBuilder code) {
                        checkAccess(code, Clients.ofCall(type, name), Access.describe(type, name));
                        if (Clients.alsoNeeds(type, name) != 0) {
                            checkAccess(code, Clients.alsoNeeds(type, name), Access.describe(type, name));
                        }
                    }

                    @Override
                    public void accept(CodeBuilder code, CodeElement element) {
                        code.with(element);
                    }
                }));
            } else {
                builder.with(element);
            }
        });
    }

    private static boolean hasCheckedCall(MethodModel method) {
        return method.code().isPresent() && method.code().get().elementStream().anyMatch(
                element -> element instanceof InvokeInstruction call && (isCheckedJdbc(call) || libraryUse(call) != 0));
    }

    private static boolean isCheckedJdbc(InvokeInstruction call) {
        String owner = call.owner().asInternalName();
        String name = call.name().stringValue();
        return Jdbc.isJdbc(owner)
                && (Jdbc.alwaysWrites(owner, name) || Jdbc.takesSql(owner, name, call.type().stringValue()));
    }

    private static int libraryUse(InvokeInstruction call) {
        if (Jdbc.connects(call.name().stringValue(), call.type().stringValue())) {
            return Permission.DATABASE.mask;
        }
        String owner = call.owner().asInternalName();
        return Clients.CALLED_PACKAGES.stream().anyMatch(owner::startsWith)
                ? Clients.ofCall(owner, call.name().stringValue()) : 0;
    }

    /** Libraries also use executeUpdate for statements such as SET, so if there is SQL, that decides. */
    private static void checkLibraryCall(CodeBuilder code, CodeElement element) {
        if (element instanceof InvokeInstruction call && isCheckedJdbc(call)) {
            String owner = call.owner().asInternalName();
            String name = call.name().stringValue();
            if (Jdbc.takesSql(owner, name, call.type().stringValue())) {
                checkSqlArgument(code, call.typeSymbol().parameterList());
            } else {
                checkAccess(code, Permission.DATABASE_WRITE.mask, Access.describe(owner, name));
            }
        } else if (element instanceof InvokeInstruction call && libraryUse(call) != 0) {
            checkAccess(code, libraryUse(call),
                    Access.describe(call.owner().asInternalName(), call.name().stringValue()));
        }
        code.with(element);
    }

    private static void checkAccess(CodeBuilder code, int needed, String operation) {
        code.loadConstant(needed).loadConstant(operation).invokestatic(GUARD, "checkAccess", INT_AND_STRING);
    }

    private static boolean contains(byte[] bytes, byte[] text) {
        for (int i = 0; i <= bytes.length - text.length; i++) {
            if (bytes[i] == text[0] && Arrays.equals(bytes, i, i + text.length, text, 0, text.length)) {
                return true;
            }
        }
        return false;
    }

    private static ClassFile classFile(ClassLoader loader) {
        return ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(
                ClassHierarchyResolver.ofResourceParsing(loader).cached()));
    }

    /** The SQL is the first argument, so any others are set aside while it is checked. */
    private static void checkSqlArgument(CodeBuilder code, List<ClassDesc> parameters) {
        int[] slots = new int[parameters.size()];
        for (int i = parameters.size() - 1; i > 0; i--) {
            TypeKind kind = TypeKind.from(parameters.get(i));
            slots[i] = code.allocateLocal(kind);
            code.storeLocal(kind, slots[i]);
        }
        code.dup().invokestatic(GUARD, "checkSql", ONE_STRING);
        for (int i = 1; i < parameters.size(); i++) {
            code.loadLocal(TypeKind.from(parameters.get(i)), slots[i]);
        }
    }

    /**
     * The methods that may not write to the database, of the class that this one was generated to wrap, by
     * name and descriptor, and whether each is @ReadOnly. The wrapper commits after the method has
     * returned, and Hibernate may write only then.
     */
    private static Map<String, Boolean> wrappedMethods(ClassModel owner, ClassLoader loader) {
        String wrapped = ClassIndex.wrappedClass(owner);
        try (InputStream content = wrapped == null ? null : loader.getResourceAsStream(wrapped + ".class")) {
            if (content == null) {
                return Map.of();
            }
            ClassModel parent = ClassFile.of().parse(content.readAllBytes());
            return parent.methods().stream().filter(method -> ClassIndex.isReadOnly(parent, method)
                            || (ClassIndex.blockedByAllowOnly(parent, method) & Permission.DATABASE_WRITE.mask) != 0)
                    .collect(Collectors.toMap(ClassIndex::nameAndType, method -> ClassIndex.isReadOnly(parent, method)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static final class Advice implements CodeTransform {

        private final ClassModel owner;
        private final MethodModel method;
        private final String label;
        private final boolean logWriter;
        /** Whether the method that this one wraps is @ReadOnly, or null if that one may write. */
        private final Boolean wrapsReadOnly;
        private int scopes;
        private Label bodyStart;

        Advice(ClassModel owner, MethodModel method, boolean logWriter, Boolean wrapsReadOnly) {
            this.owner = owner;
            this.method = method;
            this.logWriter = logWriter;
            this.wrapsReadOnly = wrapsReadOnly;
            label = ClassIndex.label(owner, method);
        }

        @Override
        public void atStart(CodeBuilder code) {
            if (ClassIndex.isWrite(method)) {
                code.loadConstant(label).invokestatic(GUARD, "checkWrite", ONE_STRING);
            }
            if (ClassIndex.isRequestHandler(method)) {
                code.aload(1).invokevirtual(HTTP_EXCHANGE, "getRequestMethod", MethodTypeDesc.of(STRING))
                        .loadConstant(label)
                        .invokestatic(GUARD, "enterRequest", MethodTypeDesc.of(ConstantDescs.CD_void, STRING, STRING));
                scopes++;
            }
            if (ClassIndex.allowsWrites(method)) {
                code.loadConstant(label).invokestatic(GUARD, "enterAllowWrites", ONE_STRING);
                scopes++;
            }
            if (ClassIndex.isReadOnly(owner, method)) {
                code.loadConstant(label).loadConstant(ClassIndex.blockedSources(owner, method)).invokestatic(GUARD,
                        "enter", STRING_AND_INT);
                scopes++;
            }
            if (ClassIndex.isAllowOnly(owner, method)) {
                code.loadConstant(label).loadConstant(ClassIndex.blockedByAllowOnly(owner, method))
                        .invokestatic(GUARD, "enterAllowOnly", STRING_AND_INT);
                scopes++;
            }
            if (wrapsReadOnly != null && scopes == 0) {
                // Only writes are blocked here: the wrapper's own work may use other sources.
                code.loadConstant(label).loadConstant(wrapsReadOnly ? 0 : Permission.DATABASE_WRITE.mask)
                        .invokestatic(GUARD, wrapsReadOnly ? "enter" : "enterAllowOnly", STRING_AND_INT);
                scopes++;
            }
            if (scopes > 0) {
                bodyStart = code.newBoundLabel();
            }
        }

        @Override
        public void accept(CodeBuilder code, CodeElement element) {
            if (element instanceof InvokeInstruction call) {
                beforeCall(code, call);
            } else if (element instanceof ReturnInstruction) {
                exitScopes(code);
            }
            code.with(element);
        }

        /** Leaves the scopes when the method ends with an exception. */
        @Override
        public void atEnd(CodeBuilder code) {
            if (scopes > 0) {
                Label bodyEnd = code.newBoundLabel();
                code.exceptionCatchAll(bodyStart, bodyEnd, bodyEnd);
                exitScopes(code);
                code.athrow();
            }
        }

        private void exitScopes(CodeBuilder code) {
            for (int i = 0; i < scopes; i++) {
                code.invokestatic(GUARD, "exit", NO_ARGS);
            }
        }

        private void beforeCall(CodeBuilder code, InvokeInstruction call) {
            String owner = call.owner().asInternalName();
            String name = call.name().stringValue();
            String descriptor = call.type().stringValue();
            for (int needed : new int[] {Access.of(owner, name, descriptor), Access.alsoNeeds(owner, name, descriptor)}) {
                if (needed != 0 && !(logWriter && (needed & ~Permission.FILE.mask) == 0)) {
                    checkAccess(code, needed, Access.describe(owner, name));
                }
            }
            if (!Jdbc.alwaysWrites(owner, name) && Jdbc.takesSql(owner, name, descriptor)) {
                checkSqlArgument(code, call.typeSymbol().parameterList());
            }
        }
    }
}
