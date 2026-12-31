package permissionguard;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

/** Checks the SQL classification and the startup check. Run without the agent. Exits with 1 on failure. */
public final class StaticTest {

    private static int failures;

    public static void main(String[] args) throws Exception {
        sql();
        startupCheck();
        packaging();
        layers();
        manifests();
        sqlOrigin();
        System.out.println(failures == 0 ? "All checks passed" : failures + " check(s) FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void sql() {
        for (String read : List.of("select 1", " (SELECT 1)", "-- DELETE\nSELECT 1", "/* x */ select 'insert into t'",
                "SELECT * FROM t FOR UPDATE", "RESET ROLE", "USE shop", "WITH a AS (SELECT 1) SELECT * FROM a", "SELECT updated, deleted FROM t",
                "SELECT \"update\" FROM t", "", "SELECT $$; DELETE FROM t$$", "SELECT $a$ $$; DROP TABLE t $a$",
                "SELECT E'\\'; DELETE FROM t --'", "SELECT * FROM t WHERE a = 'it''s; DELETE FROM t'",
                "SELECT * FROM t WHERE path = 'C:\\dir' AND id = $1", "SELECT 'image/*'", "SELECT a$b$c FROM t",
                "SELECT a$$'$$; DELETE FROM t; --'")) {
            check("read: " + Sql.summary(read), !Sql.isWrite(read));
        }
        for (String write : List.of("insert into t values (1)", "UPDATE t SET a = 1", "/* SELECT */ DELETE FROM t",
                "SELECT 1; DROP TABLE t", "WITH d AS (DELETE FROM t RETURNING *) SELECT * FROM d",
                "EXPLAIN ANALYZE UPDATE t SET a = 1", "SELECT * INTO copy FROM t", "{call do_it()}",
                "TRUNCATE t", "VACUUM",
                // Quoting that must not hide a write.
                "SELECT E'\\''; DELETE FROM t; --'", "SELECT $$'$$; DELETE FROM t; --'",
                "SELECT $a$'$a$; DELETE FROM t; --'", "SELECT E'a'\n'\\''; DELETE FROM t; --'",
                "SELECT '\\'; DELETE FROM t; --'", "SELECT '\\''; DELETE FROM t; --'",
                "SELECT /* /* */ ' */ 1; DELETE FROM t; --'", "SELECT 1 /*! ; DELETE FROM t */",
                "SELECT 1 --\r; DELETE FROM t")) {
            check("write: " + write, Sql.isWrite(write));
        }
        check("ordinary text is not SQL", !Sql.looksLikeWrite("Update your profile to continue"));
    }

    private static void startupCheck() throws Exception {
        String classPath = System.getProperty("java.class.path");
        check("clean class has no violations", violations(classPath, "fixture.good", false).isEmpty());
        check("clean class has none with libraries either: driver and logger are skipped",
                violations(classPath, "fixture.good;database=fixture.driver", true).isEmpty());
        check("without the driver named, its socket is a violation",
                violations(classPath, "fixture.good", true).size() == 1);

        List<String> violations = violations(classPath, "fixture.bad", false);
        for (String expected : List.of("throughInterfaceAndSuperclass writes", "throughLambda writes",
                "throughMethodReference writes", "concatenatedSql writes", "executeUpdate writes", "springUpdate writes",
                "WholeClass.anyMethod writes", "databaseOnlyReadsFile file read",
                "filesOnlyUsesDatabase database access")) {
            String method = expected.substring(0, expected.indexOf(' '));
            String problem = expected.substring(expected.indexOf(' ') + 1);
            check("startup check finds " + expected, violations.stream().filter(v -> v.lines().findFirst()
                    .orElse("").contains(method) && v.contains("\n         " + problem + ": ")).count() == 1);
        }
        check("nothing else is reported", violations.size() == 9);

        List<String> withLibraries = violations(classPath, "fixture.bad", true);
        check("with libraries: one more violation, for the call into the library", withLibraries.size() == 10);
        check("with libraries: path and count are reported", withLibraries.stream().anyMatch(v -> v.contains(
                "@ReadOnly Bad.throughLibrary\n      -> fixture.library.FakeLibrary.copy\n      -> ")
                && v.contains("file read: ") && v.endsWith("(and 2 more behind fixture.library.FakeLibrary.copy)")));
    }

    /** The class path of an application that is started with java -jar. */
    private static void packaging() throws Exception {
        List<Path> classes;
        Path compiled = Path.of(StaticTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        try (Stream<Path> files = Files.list(compiled.resolve("fixture/bad"))) {
            classes = files.toList();
        }
        byte[] library = driverJar();
        Path directory = Files.createTempDirectory("packaging app"); // a space, as in "Program Files"
        Path executable = directory.resolve("executable.jar");
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(executable))) {
            for (Path file : classes) {
                put(jar, "BOOT-INF/classes/fixture/bad/" + file.getFileName(), Files.readAllBytes(file));
            }
            put(jar, "BOOT-INF/lib/driver-1.0.jar", library);
        }
        Files.createDirectory(directory.resolve("lib"));
        Files.write(directory.resolve("lib/driver 1.0.jar"), library);
        java.util.jar.Manifest manifest = new java.util.jar.Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.CLASS_PATH, "lib/driver%201.0.jar lib/missing.jar thin.jar");
        Path thin = directory.resolve("thin.jar");
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(thin), manifest)) {
            for (Path file : classes) {
                put(jar, "fixture/bad/" + file.getFileName(), Files.readAllBytes(file));
            }
        }
        int expected = violations(System.getProperty("java.class.path"), "fixture.bad", false).size();
        for (Path jar : List.of(executable, thin)) {
            ClassIndex index = ClassIndex.scan(jar.toString(), List.of("fixture.bad"), false);
            check(jar.getFileName() + ": the driver is found", index.driverPackages().equals(List.of("org.vendor")));
            check(jar.getFileName() + ": violations are found",
                    violations(jar.toString(), "fixture.bad", false).size() == expected);
        }
        try (Stream<Path> files = Files.walk(directory)) {
            files.sorted(java.util.Comparator.reverseOrder()).forEach(file -> file.toFile().delete());
        }
    }

    private static byte[] driverJar() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (JarOutputStream jar = new JarOutputStream(bytes)) {
            put(jar, "META-INF/services/java.sql.Driver", "org.vendor.Driver".getBytes());
        }
        return bytes.toByteArray();
    }

    private static void put(JarOutputStream jar, String name, byte[] content) throws Exception {
        jar.putNextEntry(new JarEntry(name));
        jar.write(content);
        jar.closeEntry();
    }

    private static void layers() throws Exception {
        String classPath = System.getProperty("java.class.path");
        for (boolean libraries : List.of(false, true)) {
            List<String> good = violations(classPath, "fixture.layers.good", libraries);
            good.forEach(System.out::println);
            check("levels that only narrow are accepted" + (libraries ? ", with libraries" : ""), good.isEmpty());
        }
        List<String> bad = violations(classPath, "fixture.layers.bad", false);
        for (String expected : List.of(
                "@AllowOnly BadLayers.databaseOnlyReadsFile|file read: java.nio.file.Files.readString",
                "@AllowOnly BadLayers.databaseReadInserts|writes: SQL: INSERT",
                "@AllowOnly BadLayers.fileReadDeletes|file write: java.io.File.delete",
                "@AllowOnly BadLayers.fileWriteCopies|file read: java.nio.file.Files.copy",
                "@AllowOnly BadLayers.databaseOnlyPublishes|messaging publish: ",
                "@AllowOnly BadLayers.publishOnlyDeletesTopic|messaging consume: ",
                "@AllowOnly BadLayers.databaseReadCopiesIn|database write: ",
                "@AllowOnly BadLayers.directoryReadModifiesLater|directory write: ",
                "@AllowOnly BadLayers.databaseOnlySendsMail|email send: ",
                "@AllowOnly BadLayers.directoryReadRemoves|directory write: ",
                "@AllowOnly BadLayers.readsButCallsWrites|writes: marked @Writes",
                "@ReadOnly BadLayers.readOnlyPublishes|writes: calls KafkaProducer.send",
                "@ReadOnly BadLayers.readOnlySendsMail|writes: calls Transport.send",
                "@ReadOnly BadLayers.readOnlyRemovesEntry|writes: calls DirContext.unbind",
                "Beyond @ApplicationAllows: BadLayers.applicationUsesNetwork|network access: ",
                "@AllowOnly on BadLayers.asksMoreThanApplication asks for more than @ApplicationAllows grants: NETWORK|",
                "@ReadOnly on BadLayers.sourceBeyondApplication names the source NETWORK|",
                "@AllowOnly on BadLayers$DatabaseClass.asksMoreThanClass asks for more than @AllowOnly on its class|",
                "@AllowOnly on BadLayers$Service.onAbstractMethod has no effect|")) {
            String[] parts = expected.split("\\|", 2);
            check("startup check finds " + parts[0], bad.stream()
                    .filter(v -> v.startsWith(parts[0]) && v.contains(parts[1])).count() == 1);
        }
        check("nothing else is reported for the levels", bad.size() == 19);
        if (bad.size() != 19) {
            bad.forEach(System.out::println);
        }
        List<String> two = violations(classPath, "fixture.layers.beyond", false);
        check("two @ApplicationAllows are refused", two.size() == 1 && two.getFirst().contains("one class only"));
    }

    private static void manifests() throws Exception {
        String classPath = System.getProperty("java.class.path");
        Path directory = Files.createTempDirectory("manifests");
        try {
            for (String fixture : List.of("fixture.layers.good", "fixture.application", "fixture.good")) {
                ClassIndex index = ClassIndex.scan(classPath, List.of(fixture), false);
                Files.writeString(directory.resolve(fixture + ".json"), Manifest.write(fixture, "1.0", index, true));
            }
            // As another language might write it.
            Files.writeString(directory.resolve("mailer.json"), """
                    {"format":"service-permissions/1", "service":"mailer","version":"2","language":"python",
                     "status":"limited","checkPassed":false,"permissions":["EMAIL_SEND"],"extra":[1.5,null,"\\u0041\\n"]}
                    """);
            Map<?, ?> shop = (Map<?, ?>) Json.parse(Files.readString(directory.resolve("fixture.layers.good.json")));
            check("manifest: application level", shop.get("permissions").equals(List.of("DATABASE_READ",
                    "DATABASE_WRITE", "FILE_READ", "FILE_WRITE", "NETWORK")) && shop.get("status").equals("limited"));
            check("manifest: method levels", ((List<?>) shop.get("methods")).stream().map(method -> (Map<?, ?>) method)
                    .anyMatch(method -> method.get("method").equals("fixture.layers.good.Shop.find")
                            && method.get("permissions").equals(List.of("DATABASE_READ"))));
            check("manifest: use in the application's own code", shop.get("usedInOwnCode").equals(List.of(
                    "DATABASE_READ", "DATABASE_WRITE", "FILE_READ", "FILE_WRITE", "NETWORK")));

            String all = PermissionReport.report(directory, null, List.of("mailer", "legacy", ""));
            check("report: who has a permission", all.lines().anyMatch(line -> line.matches(
                    "EMAIL_SEND +2: fixture.good, mailer")) && all.lines().anyMatch(line -> line.matches(
                    "NETWORK +2: fixture.good, fixture.layers.good")));
            check("report: services without limits", all.contains("having everything: fixture.good\n"));
            check("report: services that fail the check", all.contains("the check failed: mailer\n"));
            check("report: services without a manifest", all.contains("no manifest: legacy\n"));
            String files = PermissionReport.report(directory, "FILE", List.of());
            check("report: services and methods with a permission", files.startsWith("3 of 4 services have FILE\n")
                    && files.contains("    fixture.layers.good.Shop.template\n") && !files.contains("Shop.find\n"));
        } finally {
            try (Stream<Path> created = Files.list(directory)) {
                for (Path file : created.toList()) {
                    Files.delete(file);
                }
            }
            Files.delete(directory);
        }
        for (String broken : List.of("", "{", "{\"a\"}", "[1,]", "[1] x", "\"\\u12\"", "\"\\q\"", "nope")) {
            boolean refused = false;
            try {
                Json.parse(broken);
            } catch (IllegalArgumentException e) {
                refused = true;
            }
            check("report: refuses broken JSON " + broken, refused);
        }
    }

    private static void sqlOrigin() throws Exception {
        String classPath = System.getProperty("java.class.path");
        for (boolean libraries : List.of(false, true)) {
            SqlOriginChecker.Findings safe = SqlOriginChecker.check(
                    ClassIndex.scan(classPath, List.of("fixture.sql.safe"), libraries));
            safe.violations().forEach(System.out::println);
            check("constant SQL is accepted" + (libraries ? ", with libraries" : ""), safe.violations().isEmpty());
            check("its SQL calls are found", safe.statements() == SqlOriginChecker.check(
                    ClassIndex.scan(classPath, List.of("fixture.sql.safe"), false)).statements() && safe.statements() > 15);
        }
        List<String> unsafe = SqlOriginChecker.check(
                ClassIndex.scan(classPath, List.of("fixture.sql.unsafe"), false)).violations();
        for (var method : Class.forName("fixture.sql.unsafe.Unsafe").getDeclaredMethods()) {
            if (method.getName().startsWith("bad")) {
                check("unsafe SQL is reported: " + method.getName(), unsafe.stream().anyMatch(v -> v.lines()
                        .anyMatch(line -> line.matches(" +(in|->) Unsafe\\.(lambda\\$)?" + method.getName() + "[ $].*"))));
            }
        }
        check("each place that builds unsafe SQL is reported", unsafe.stream().filter(v -> v.contains("run by: ")
                && v.contains("-> Unsafe.shared (")).count() == 2);
    }

    private static List<String> violations(String classPath, String options, boolean libraries) throws Exception {
        Options parsed = Options.parse(options);
        return CallGraphChecker.check(ClassIndex.scan(classPath, parsed.packages(), libraries), parsed);
    }

    private static void check(String name, boolean ok) {
        if (!ok) {
            failures++;
        }
        System.out.println((ok ? "ok    " : "FAIL  ") + name);
    }
}
