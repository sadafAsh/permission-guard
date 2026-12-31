package permissionguard;

import java.io.IOException;
import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

/**
 * Java agent entry point: -javaagent:permission-guard.jar=com.example.app,com.example.shared
 * Optionally followed by ;database=com.example.driver to name database driver packages that are
 * not found automatically.
 */
public final class Agent {

    private Agent() {
    }

    public static void premain(String arguments, Instrumentation instrumentation) throws Exception {
        // The woven JDK classes can only call classes that the bootstrap class loader finds. The
        // manifest's Boot-Class-Path arranges that, unless the jar was renamed. In that case it is
        // done here, and this class must not use any other library class before.
        if (Agent.class.getClassLoader() != null) {
            Path jar = Path.of(Agent.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            instrumentation.appendToBootstrapClassLoaderSearch(libraryOnly(new JarFile(jar.toFile())));
        }
        Installer.install(arguments, instrumentation);
    }

    /**
     * If the application is packed with its libraries in one jar, this class is found there first.
     * That jar must not go to the bootstrap class loader, so the library's part of it is copied.
     */
    private static JarFile libraryOnly(JarFile jar) throws IOException {
        Manifest manifest = jar.getManifest();
        if (manifest != null && Agent.class.getName().equals(manifest.getMainAttributes().getValue("Premain-Class"))) {
            return jar;
        }
        Path copy = Files.createTempFile("permission-guard", ".jar");
        copy.toFile().deleteOnExit();
        try (jar; JarOutputStream out = new JarOutputStream(Files.newOutputStream(copy))) {
            for (JarEntry entry : Collections.list(jar.entries())) {
                if (entry.getName().startsWith("permissionguard/") && !entry.isDirectory()) {
                    out.putNextEntry(new JarEntry(entry.getName()));
                    jar.getInputStream(entry).transferTo(out);
                }
            }
        }
        return new JarFile(copy.toFile());
    }
}
