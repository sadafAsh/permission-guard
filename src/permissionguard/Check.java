package permissionguard;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Runs the check at build time, on compiled classes:
 * {@code java -cp permission-guard.jar permissionguard.Check <class path> <options> [--libraries]
 * [--manifest <file> <service> <version>]}.
 * The options are the agent's. With --libraries, calls are also followed into the library jars
 * on the class path. With --manifest, writes what the service may access as JSON, also if the check
 * fails. Exits with 1 if there are violations, of the access rules or of the rule that SQL is built
 * from constants.
 */
public final class Check {

    private Check() {
    }

    public static void main(String[] args) throws Exception {
        boolean libraries = false;
        String[] manifest = null;
        boolean valid = args.length >= 2;
        for (int i = 2; valid && i < args.length; i++) {
            if (args[i].equals("--libraries")) {
                libraries = true;
            } else if (args[i].equals("--manifest") && i + 3 < args.length) {
                manifest = new String[] {args[i + 1], args[i + 2], args[i + 3]};
                i += 3;
            } else {
                valid = false;
            }
        }
        if (!valid) {
            System.err.println("usage: permissionguard.Check <class path> <packages>[;options] [--libraries]"
                    + " [--manifest <file> <service> <version>]");
            System.exit(2);
        }
        Options options;
        try {
            options = Options.parse(args[1]);
        } catch (IllegalArgumentException e) {
            System.err.println("permission-guard: " + e.getMessage());
            System.exit(2);
            return;
        }
        ClassIndex index = ClassIndex.scan(args[0], options.packages(), libraries);
        if (index.size() == 0) {
            System.err.println("permission-guard: no classes found on the class path in " + options.packages());
            System.exit(2);
        }
        CallGraphChecker.Report report = CallGraphChecker.report(index, options);
        boolean passed = report.problems().isEmpty();
        if (manifest != null) {
            Files.writeString(Path.of(manifest[0]), Manifest.write(manifest[1], manifest[2], index, passed));
        }
        if (!passed) {
            report.problems().forEach(System.err::println);
            System.exit(1);
        }
        System.out.println("permission-guard: " + report.summary()
                + (libraries ? ", libraries included" : ""));
    }
}
