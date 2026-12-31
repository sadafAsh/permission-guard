package permissionguard;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationElement;
import java.lang.classfile.AnnotationValue;
import java.lang.classfile.AttributedElement;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.constant.ClassDesc;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.reflect.AccessFlag;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarInputStream;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** The classes on a class path, parsed without loading them. */
final class ClassIndex {

    private static final ClassDesc READ_ONLY = ReadOnly.class.describeConstable().orElseThrow();
    private static final ClassDesc ALLOW_ONLY = AllowOnly.class.describeConstable().orElseThrow();
    private static final ClassDesc APPLICATION_ALLOWS = ApplicationAllows.class.describeConstable().orElseThrow();
    private static final ClassDesc LOG_WRITER = LogWriter.class.describeConstable().orElseThrow();
    private static final ClassDesc WRITES = Writes.class.describeConstable().orElseThrow();
    private static final ClassDesc ALLOW_WRITES = AllowWrites.class.describeConstable().orElseThrow();
    private static final ClassDesc DYNAMIC_SQL = DynamicSql.class.describeConstable().orElseThrow();
    private static final Set<String> HTTP_METHODS = Set.of("GET", "POST", "PUT", "DELETE", "PATCH");
    private static final String DRIVER_SERVICE = "META-INF/services/java.sql.Driver";

    record Method(ClassModel owner, MethodModel model) {

        String key() {
            return owner.thisClass().asInternalName() + "." + nameAndType(model);
        }

        /** Class and method name, for messages. */
        String label() {
            return ClassIndex.label(owner, model);
        }

        String className() {
            return owner.thisClass().asInternalName().replace('/', '.');
        }
    }

    /** The class marked @ApplicationAllows, and the mask of the permissions that it does not grant. */
    record Application(String name, int blocked) {
    }

    private final Map<String, ClassModel> classes = new TreeMap<>();
    private final Map<String, Map<String, MethodModel>> methods = new HashMap<>();
    private final Map<String, Set<String>> directSubtypes = new HashMap<>();
    private final Set<String> application = new HashSet<>();
    private static final Pattern NESTED_JAR = Pattern.compile("(BOOT-INF|WEB-INF)/lib(-provided)?/[^/]+\\.jar");
    private static final Pattern NESTED_CLASSES = Pattern.compile("^(BOOT-INF|WEB-INF)/classes/");

    private final List<String> driverPackages = new ArrayList<>();
    private final Set<Path> scannedJars = new HashSet<>();

    /**
     * Reads the application's classes: those in the given packages and their subpackages. With
     * libraries, reads all other classes on the class path too.
     */
    static ClassIndex scan(String classPath, List<String> packages, boolean libraries) throws IOException {
        ClassIndex index = new ClassIndex();
        for (String entry : classPath.split(File.pathSeparator)) {
            if (entry.endsWith("*")) { // all jars of a directory, as java itself reads it
                Path directory = Path.of(entry.substring(0, entry.length() - 1));
                if (Files.isDirectory(directory)) {
                    try (Stream<Path> files = Files.list(directory)) {
                        for (Path jar : files.filter(f -> f.toString().toLowerCase().endsWith(".jar")).sorted().toList()) {
                            index.scanJar(jar, packages, libraries);
                        }
                    }
                }
            } else if (Files.isDirectory(Path.of(entry))) {
                index.scanDirectory(Path.of(entry), packages, libraries);
            } else if (Files.isRegularFile(Path.of(entry))) {
                index.scanJar(Path.of(entry), packages, libraries);
            }
        }
        return index;
    }

    static boolean inPackages(String internalName, List<String> packages) {
        return packages.stream().anyMatch(p -> internalName.startsWith(p.replace('.', '/') + "/"));
    }

    static boolean isReadOnly(ClassModel owner, MethodModel method) {
        String name = method.methodName().stringValue();
        boolean generated = method.flags().has(AccessFlag.SYNTHETIC);
        return method.code().isPresent() && !name.startsWith("<")
                && (find(method, READ_ONLY).isPresent() || !generated && find(owner, READ_ONLY).isPresent());
    }

    /**
     * The name of the application class that a class was generated to wrap, as Spring and Quarkus do
     * for transactions, or null if it is not such a class.
     */
    static String wrappedClass(ClassModel owner) {
        String name = owner.thisClass().asInternalName();
        String parent = owner.superclass().map(ClassEntry::asInternalName).orElse("");
        return name.startsWith(parent + "$$") || name.startsWith(parent + "_") ? parent : null;
    }

    /** The sources that a @ReadOnly method names, or nothing if it may use any. */
    static List<String> sources(ClassModel owner, MethodModel method) {
        List<String> sources = names(find(method, READ_ONLY).or(() -> find(owner, READ_ONLY)).orElseThrow(), "sources");
        return sources.contains(Source.ANY.name()) ? List.of() : sources;
    }

    /** What the sources of a @ReadOnly method do not include, as a mask of {@link Permission}. */
    static int blockedSources(ClassModel owner, MethodModel method) {
        List<String> sources = sources(owner, method);
        return sources.isEmpty() ? 0 : Permission.ALL & ~mask(sources);
    }

    static boolean isAllowOnly(ClassModel owner, MethodModel method) {
        String name = method.methodName().stringValue();
        return method.code().isPresent() && !name.startsWith("<")
                && (hasAllowOnly(method) || appliesClassAllowOnly(owner, method));
    }

    static boolean hasAllowOnly(MethodModel method) {
        return find(method, ALLOW_ONLY).isPresent();
    }

    private static boolean appliesClassAllowOnly(ClassModel owner, MethodModel method) {
        return !method.flags().has(AccessFlag.SYNTHETIC) && find(owner, ALLOW_ONLY).isPresent();
    }

    /** What @AllowOnly on the class and on the method do not both grant, 0 if there is none. */
    static int blockedByAllowOnly(ClassModel owner, MethodModel method) {
        return blockedByClass(owner, method) | find(method, ALLOW_ONLY).map(ClassIndex::notGranted).orElse(0);
    }

    static int blockedByClass(ClassModel owner, MethodModel method) {
        return appliesClassAllowOnly(owner, method) ? notGranted(find(owner, ALLOW_ONLY).orElseThrow()) : 0;
    }

    /** What the method's own @AllowOnly grants. */
    static int granted(MethodModel method) {
        return Permission.ALL & ~notGranted(find(method, ALLOW_ONLY).orElseThrow());
    }

    static boolean isLogWriter(ClassModel owner) {
        return find(owner, LOG_WRITER).isPresent();
    }

    private static int notGranted(Annotation annotation) {
        return Permission.ALL & ~mask(names(annotation, "value"));
    }

    private static int mask(List<String> permissions) {
        return permissions.stream().mapToInt(name -> Permission.valueOf(name).mask).reduce(0, (a, b) -> a | b);
    }

    /** The names of the enum constants in an array of an annotation, none if it is left out. */
    private static List<String> names(Annotation annotation, String element) {
        for (AnnotationElement candidate : annotation.elements()) {
            if (candidate.name().equalsString(element) && candidate.value() instanceof AnnotationValue.OfArray array) {
                return array.values().stream()
                        .map(value -> ((AnnotationValue.OfEnum) value).constantName().stringValue()).toList();
            }
        }
        return List.of();
    }

    static boolean isWrite(MethodModel method) {
        return find(method, WRITES).isPresent();
    }

    static boolean allowsWrites(MethodModel method) {
        return find(method, ALLOW_WRITES).isPresent();
    }

    /** Whether an annotation such as @GetMapping, @POST or @KafkaListener says that a framework calls the method. */
    static boolean isEntryPoint(MethodModel method) {
        return method.findAttribute(Attributes.runtimeVisibleAnnotations()).stream()
                .flatMap(attribute -> attribute.annotations().stream())
                .map(annotation -> annotation.classSymbol().displayName())
                .anyMatch(name -> name.endsWith("Mapping") || name.endsWith("Listener") || HTTP_METHODS.contains(name));
    }

    /** Whether the method, or the one that a lambda is written in, is marked @DynamicSql. */
    static boolean allowsDynamicSql(ClassModel owner, MethodModel method) {
        String name = method.methodName().stringValue();
        if (name.startsWith("lambda$") && method.flags().has(AccessFlag.SYNTHETIC)) {
            String enclosing = name.substring("lambda$".length(), name.lastIndexOf('$'));
            return owner.methods().stream().anyMatch(candidate -> find(candidate, DYNAMIC_SQL).isPresent()
                    && candidate.methodName().stringValue().replaceAll("[<>]", "")
                            .replaceFirst("^init$", "new").equals(enclosing));
        }
        return find(method, DYNAMIC_SQL).isPresent();
    }

    /** Whether the method handles requests of the JDK's built-in HTTP server (HttpHandler.handle). */
    static boolean isRequestHandler(MethodModel method) {
        return method.code().isPresent() && !method.flags().has(AccessFlag.STATIC)
                && method.methodName().equalsString("handle")
                && method.methodType().equalsString("(Lcom/sun/net/httpserver/HttpExchange;)V");
    }

    static String label(ClassModel owner, MethodModel method) {
        String name = owner.thisClass().asInternalName();
        return name.substring(name.lastIndexOf('/') + 1) + "." + method.methodName().stringValue();
    }

    /** The number of application classes. */
    int size() {
        return application.size();
    }

    boolean isApplication(Method method) {
        return application.contains(method.owner().thisClass().asInternalName());
    }

    boolean isApplicationType(String name) {
        return application.contains(name);
    }

    boolean isEnum(String name) {
        return application.contains(name) && classes.get(name).flags().has(AccessFlag.ENUM);
    }

    /** The method with the given {@link Method#key}. */
    Method method(String key) {
        String owner = key.substring(0, key.indexOf('.'));
        return new Method(classes.get(owner), methods.get(owner).get(key.substring(owner.length() + 1)));
    }

    /** Whether the application has a body for the method, or for one that overrides it. */
    boolean isImplemented(Method method) {
        String key = method.key();
        String owner = key.substring(0, key.indexOf('.'));
        return method.model().code().isPresent() || targets(owner, key.substring(owner.length() + 1), true).stream()
                .anyMatch(target -> target.model().code().isPresent());
    }

    boolean extendsUtility(String type) {
        return application.contains(type)
                && supertypes(classes.get(type)).stream().anyMatch(supertype -> supertype.startsWith("java/util/"));
    }

    /** The methods of an application type that directly extends or implements something of java.util. */
    List<Method> utilityMethods(String type) {
        if (!extendsUtility(type)) {
            return List.of();
        }
        ClassModel owner = classes.get(type);
        return owner.methods().stream().filter(method -> method.code().isPresent())
                .map(method -> new Method(owner, method)).toList();
    }

    /** The full name of a field: that of the application type which declares it. Null if none does. */
    String field(String owner, String name) {
        if (!application.contains(owner)) {
            return null;
        }
        ClassModel model = classes.get(owner);
        if (model.fields().stream().anyMatch(field -> field.fieldName().equalsString(name))) {
            return owner + "." + name;
        }
        return supertypes(model).stream().map(supertype -> field(supertype, name)).filter(Objects::nonNull)
                .findFirst().orElse(null);
    }

    boolean isConstantField(String field) {
        String owner = field.substring(0, field.indexOf('.'));
        return classes.get(owner).fields().stream()
                .anyMatch(candidate -> candidate.fieldName().equalsString(field.substring(owner.length() + 1))
                        && candidate.findAttribute(Attributes.constantValue()).isPresent());
    }

    /** The packages of the JDBC drivers on the class path, from their service registration. */
    List<String> driverPackages() {
        return driverPackages;
    }

    List<Method> readOnlyMethods() {
        return applicationMethods().stream().filter(method -> isReadOnly(method.owner(), method.model())).toList();
    }

    List<Method> allowOnlyMethods() {
        return applicationMethods().stream().filter(method -> isAllowOnly(method.owner(), method.model())).toList();
    }

    /** The classes marked @AllowOnly, and what it grants each. */
    Map<String, Integer> allowOnlyClasses() {
        Map<String, Integer> result = new HashMap<>();
        for (String name : application) {
            find(classes.get(name), ALLOW_ONLY).ifPresent(annotation -> result.put(
                    name.substring(name.lastIndexOf('/') + 1), Permission.ALL & ~notGranted(annotation)));
        }
        return result;
    }

    /** The class marked @ApplicationAllows, or null if there is none. */
    Application application() {
        List<Application> found = applications();
        return found.isEmpty() ? null : found.getFirst();
    }

    /** More than one is a mistake. */
    List<Application> applications() {
        return application.stream().sorted().flatMap(name -> find(classes.get(name), APPLICATION_ALLOWS).stream()
                .map(annotation -> new Application(name.substring(name.lastIndexOf('/') + 1), notGranted(annotation))))
                .toList();
    }

    /** The names of the application's classes marked @LogWriter. */
    Set<String> logWriters() {
        return application.stream().filter(name -> isLogWriter(classes.get(name))).map(name -> name.replace('/', '.'))
                .collect(Collectors.toUnmodifiableSet());
    }

    List<Method> applicationMethods() {
        List<Method> result = new ArrayList<>();
        for (String name : application.stream().sorted().toList()) {
            ClassModel owner = classes.get(name);
            owner.methods().forEach(method -> result.add(new Method(owner, method)));
        }
        return result;
    }

    /** The methods a call may reach. A virtual call may reach an override in any subtype. */
    Collection<Method> targets(String owner, String nameAndType, boolean virtual) {
        Map<String, Method> found = new TreeMap<>();
        if (classes.containsKey(owner)) {
            Set<String> receivers = new LinkedHashSet<>();
            addWithSubtypes(owner, virtual, receivers);
            for (String receiver : receivers) {
                Method method = resolve(receiver, nameAndType, new HashSet<>());
                if (method != null) {
                    found.put(method.key(), method);
                }
            }
        }
        return found.values();
    }

    private void addWithSubtypes(String type, boolean includeSubtypes, Set<String> into) {
        if (into.add(type) && includeSubtypes) {
            directSubtypes.getOrDefault(type, Set.of()).forEach(sub -> addWithSubtypes(sub, true, into));
        }
    }

    /** Finds the method in the type or the nearest supertype, preferring a method with a body. */
    private Method resolve(String type, String nameAndType, Set<String> visited) {
        ClassModel model = classes.get(type);
        if (model == null || !visited.add(type)) {
            return null;
        }
        MethodModel declared = methods.get(type).get(nameAndType);
        if (declared != null) {
            return new Method(model, declared);
        }
        Method inherited = null;
        for (String supertype : supertypes(model)) {
            Method candidate = resolve(supertype, nameAndType, visited);
            if (candidate != null && (inherited == null || inherited.model().code().isEmpty())) {
                inherited = candidate;
            }
        }
        return inherited;
    }

    private static List<String> supertypes(ClassModel model) {
        List<String> result = new ArrayList<>();
        model.superclass().ifPresent(s -> result.add(s.asInternalName()));
        model.interfaces().forEach(i -> result.add(i.asInternalName()));
        return result;
    }

    /** Takes one file of the class path, by its name within its directory or jar. */
    private void add(String name, List<String> packages, boolean libraries, InputStream content) throws IOException {
        if (name.equals(DRIVER_SERVICE)) {
            for (String line : new String(content.readAllBytes(), StandardCharsets.UTF_8).lines().toList()) {
                String driver = line.replaceAll("#.*", "").strip();
                if (driver.contains(".")) {
                    driverPackages.add(driver.substring(0, driver.lastIndexOf('.')));
                }
            }
            return;
        }
        boolean inApplication = inPackages(name, packages);
        if (!name.endsWith(".class") || name.startsWith("META-INF/") || name.endsWith("module-info.class")
                || !inApplication && !libraries) {
            return;
        }
        ClassModel model = ClassFile.of().parse(content.readAllBytes());
        String type = model.thisClass().asInternalName();
        if (classes.putIfAbsent(type, model) != null) {
            return; // the first one on the class path wins, as it does for the JVM
        }
        if (inApplication) {
            application.add(type);
        }
        Map<String, MethodModel> declared = new HashMap<>();
        model.methods().forEach(m -> declared.put(nameAndType(m), m));
        methods.put(type, declared);
        supertypes(model).forEach(s -> directSubtypes.computeIfAbsent(s, k -> new LinkedHashSet<>()).add(type));
    }

    private void scanDirectory(Path root, List<String> packages, boolean libraries) throws IOException {
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                try (InputStream in = Files.newInputStream(file)) {
                    add(root.relativize(file).toString().replace(File.separatorChar, '/'), packages, libraries, in);
                }
            }
        }
    }

    /**
     * Reads a jar, the jars that its manifest adds to the class path, and what an executable jar of Spring
     * Boot (or a war) holds: its classes in BOOT-INF/classes and its libraries in BOOT-INF/lib.
     */
    private void scanJar(Path path, List<String> packages, boolean libraries) throws IOException {
        if (!scannedJars.add(path.toAbsolutePath().normalize())) {
            return;
        }
        try (JarFile jar = new JarFile(path.toFile())) {
            for (JarEntry entry : (Iterable<JarEntry>) jar.stream()::iterator) {
                try (InputStream in = jar.getInputStream(entry)) {
                    String name = entry.getName();
                    if (NESTED_JAR.matcher(name).matches()) {
                        scanNestedJar(in, packages, libraries);
                    } else {
                        add(NESTED_CLASSES.matcher(name).replaceFirst(""), packages, libraries, in);
                    }
                }
            }
            String more = jar.getManifest() == null ? null
                    : jar.getManifest().getMainAttributes().getValue("Class-Path");
            for (String relative : more == null ? new String[0] : more.strip().split("\\s+")) {
                Path other = relative.isEmpty() ? null : relativeTo(path, relative);
                if (other != null && Files.isDirectory(other)) {
                    scanDirectory(other, packages, libraries);
                } else if (other != null && Files.isRegularFile(other)) {
                    scanJar(other, packages, libraries);
                }
            }
        }
    }

    private void scanNestedJar(InputStream content, List<String> packages, boolean libraries) throws IOException {
        JarInputStream jar = new JarInputStream(content, false);
        for (JarEntry entry = jar.getNextJarEntry(); entry != null; entry = jar.getNextJarEntry()) {
            add(entry.getName(), packages, libraries, jar);
        }
    }

    /** A manifest's class path holds URLs relative to the jar. Null if this one is not a file. */
    private static Path relativeTo(Path jar, String url) {
        try {
            return Path.of(jar.toAbsolutePath().toUri().resolve(url));
        } catch (IllegalArgumentException | FileSystemNotFoundException e) {
            return null;
        }
    }

    static String nameAndType(MethodModel method) {
        return method.methodName().stringValue() + method.methodType().stringValue();
    }

    private static Optional<Annotation> find(AttributedElement element, ClassDesc annotation) {
        return element.findAttribute(Attributes.runtimeVisibleAnnotations())
                .flatMap(attribute -> attribute.annotations().stream()
                        .filter(candidate -> candidate.classSymbol().equals(annotation)).findFirst());
    }
}
