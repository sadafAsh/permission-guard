package permissionguard;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Runs the startup check and installs the weaving. Called by {@link Agent} only. */
public final class Installer {

    private Installer() {
    }

    public static void install(String arguments, Instrumentation instrumentation) throws Exception {
        Options options;
        try {
            options = Options.parse(arguments);
        } catch (IllegalArgumentException e) {
            stop(e.getMessage());
            return;
        }
        List<String> packages = options.packages();
        ClassIndex index = ClassIndex.scan(System.getProperty("java.class.path"), packages, false);
        if (index.size() == 0) {
            stop("no classes found on the class path in " + packages);
        }
        CallGraphChecker.Report report = CallGraphChecker.report(index, options);
        if (!report.problems().isEmpty()) {
            report.problems().forEach(System.err::println);
            System.exit(1);
        }
        List<String> databasePrefixes = options.databasePrefixes(index.driverPackages());
        // Lets the woven JDK classes call the guard.
        for (Module module : JdkHooks.modules()) {
            instrumentation.redefineModule(module, Set.of(Installer.class.getModule()), Map.of(), Map.of(), Set.of(),
                    Map.of());
        }
        JdkAccess.databasePackages = databasePrefixes;
        JdkAccess.trustedPackages = options.trustedPrefixes();
        JdkAccess.loggingPackages = Options.loggingPrefixes();
        JdkAccess.applicationPackages = options.applicationPrefixes();
        JdkAccess.logWriters = index.logWriters();
        List<String> trusted = JdkAccess.trustedPackages.stream().map(prefix -> prefix.replace('.', '/')).toList();
        List<String> unchecked = options.uncheckedPrefixes(index.driverPackages()).stream()
                .map(prefix -> prefix.replace('.', '/')).toList();
        Class<?>[] jdkClasses = JdkHooks.prepare().toArray(Class<?>[]::new);
        instrumentation.addTransformer(new Transformer(packages, unchecked, trusted), true);
        instrumentation.retransformClasses(jdkClasses);
        ClassIndex.Application application = index.application();
        if (application != null) {
            PermissionGuard.application = application.name();
            PermissionGuard.blockedInApplication = application.blocked();
        }
        PermissionGuard.installed = true;
        System.out.println("permission-guard: " + report.summary() + "; database driver packages: "
                + databasePrefixes.stream().map(prefix -> prefix.substring(0, prefix.length() - 1)).toList());
    }

    private static void stop(String message) {
        System.err.println("permission-guard: " + message);
        System.exit(1);
    }

    /**
     * Weaves the JDK, the application, and the libraries except the drivers, clients and trusted ones. Of the
     * drivers and clients, it weaves the few classes that {@link Clients} names.
     */
    private record Transformer(List<String> packages, List<String> unchecked, List<String> trusted)
            implements ClassFileTransformer {

        @Override
        public byte[] transform(ClassLoader loader, String name, Class<?> redefined, ProtectionDomain domain,
                byte[] bytes) {
            try {
                if (name == null) {
                    return null;
                }
                if (loader == null) {
                    // This is also called for the library's own classes, while they are loaded.
                    return name.startsWith("permissionguard/") ? null : JdkHooks.weave(name, bytes);
                }
                if (ClassIndex.inPackages(name, packages)) {
                    return Weaver.weave(bytes, loader);
                }
                if (Clients.isCheckedOnEntry(name) && trusted.stream().noneMatch(name::startsWith)) {
                    return Weaver.weaveClient(bytes, loader);
                }
                return loader == ClassLoader.getPlatformClassLoader() || unchecked.stream().anyMatch(name::startsWith)
                        ? null : Weaver.weaveLibrary(bytes, loader);
            } catch (Throwable e) {
                // The JVM ignores exceptions thrown here and would run the class unguarded.
                System.err.println("permission-guard: cannot weave " + name);
                e.printStackTrace();
                Runtime.getRuntime().halt(1);
                return null;
            }
        }
    }
}
