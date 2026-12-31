package permissionguard;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

/**
 * The agent's options: {@code <packages>[;database=<packages>][;allow=<packages>]}, each a
 * comma-separated list. The first is the application's base packages; "database" names driver
 * packages that are not found automatically; "allow" names library packages to trust.
 */
record Options(List<String> packages, List<String> database, List<String> allow) {

    /** Logging libraries may use files anywhere: a log file is not what a limit is about. */
    private static final List<String> LOGGING = List.of("org.slf4j", "org.apache.commons.logging",
            "org.apache.logging", "org.apache.log4j", "ch.qos.logback", "org.jboss.logging", "org.jboss.logmanager",
            "org.tinylog");

    static Options parse(String arguments) {
        String[] parts = arguments == null ? new String[] {""} : arguments.split(";");
        List<String> database = new ArrayList<>();
        List<String> allow = new ArrayList<>();
        for (int i = 1; i < parts.length; i++) {
            String option = parts[i].strip();
            if (option.startsWith("database=")) {
                database.addAll(list(option.substring("database=".length())));
            } else if (option.startsWith("allow=")) {
                allow.addAll(list(option.substring("allow=".length())));
            } else {
                throw new IllegalArgumentException(
                        "unknown option '" + option + "'; the options are database=<packages> and allow=<packages>");
            }
        }
        List<String> packages = list(parts[0]);
        if (packages.isEmpty()) {
            throw new IllegalArgumentException("give the application's base packages, such as com.example.app");
        }
        return new Options(packages, database, allow);
    }

    /** Name prefixes of the classes whose access counts as database access. */
    List<String> databasePrefixes(List<String> detectedDrivers) {
        return Stream.concat(detectedDrivers.stream(), database.stream()).distinct().map(p -> p + ".").toList();
    }

    /** Name prefixes of the library classes that may use anything. */
    List<String> trustedPrefixes() {
        return allow.stream().map(p -> p + ".").toList();
    }

    /** Name prefixes of the logging libraries' classes, which may use files. */
    static List<String> loggingPrefixes() {
        return LOGGING.stream().map(p -> p + ".").toList();
    }

    /** Name prefixes of the libraries that no check looks into: they are known for what they are. */
    List<String> uncheckedPrefixes(List<String> detectedDrivers) {
        return Stream.of(databasePrefixes(detectedDrivers), trustedPrefixes(), loggingPrefixes(), Clients.prefixes())
                .flatMap(List::stream).toList();
    }

    /** Name prefixes of the application's own classes. */
    List<String> applicationPrefixes() {
        return packages.stream().map(p -> p + ".").toList();
    }

    private static List<String> list(String commaSeparated) {
        return Arrays.stream(commaSeparated.split(",")).map(String::strip).filter(item -> !item.isEmpty()).toList();
    }
}
