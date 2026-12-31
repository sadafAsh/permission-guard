package permissionguard;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Combines the manifests that {@link Check} writes for each service:
 * {@code java -cp permission-guard.jar permissionguard.PermissionReport <directory> [--has <permission>]
 * [--services <file>]}. The directory is searched for .json files. --has names a permission and
 * lists the services and methods that hold it. --services names a file with one service on each
 * line, to report those without a manifest.
 */
public final class PermissionReport {

    private record Service(String name, String version, String language, String status, boolean checkPassed,
            List<String> permissions, List<Map<?, ?>> methods) {

        String label() {
            return name + " " + version;
        }

        boolean holds(String permission) {
            return PermissionReport.holds(permissions, permission);
        }
    }

    private PermissionReport() {
    }

    public static void main(String[] args) throws IOException {
        String has = null;
        Path expected = null;
        boolean valid = args.length % 2 == 1;
        for (int i = 1; valid && i < args.length; i += 2) {
            switch (args[i]) {
                case "--has" -> has = args[i + 1];
                case "--services" -> expected = Path.of(args[i + 1]);
                default -> valid = false;
            }
        }
        if (!valid) {
            System.err.println("usage: permissionguard.PermissionReport <directory> [--has <permission>] [--services <file>]");
            System.exit(2);
        }
        try {
            List<String> services = expected == null ? List.of() : Files.readAllLines(expected);
            System.out.print(report(read(Path.of(args[0])), has, services));
        } catch (IllegalArgumentException e) {
            System.err.println("permission-guard: " + e.getMessage());
            System.exit(2);
        }
    }

    static String report(Path directory, String has, List<String> expected) throws IOException {
        return report(read(directory), has, expected);
    }

    private static String report(List<Service> services, String has, List<String> expected) {
        StringBuilder out = new StringBuilder();
        if (has != null) {
            String permission = Permission.valueOf(has).name();
            List<Service> holders = services.stream().filter(service -> service.holds(permission)).toList();
            out.append(holders.size()).append(" of ").append(services.size()).append(" services have ")
                    .append(permission).append("\n");
            for (Service service : holders) {
                out.append("  ").append(service.label())
                        .append(service.status().equals(Manifest.LIMITED) ? "" : " (" + service.status() + ")")
                        .append("\n");
                for (Map<?, ?> method : service.methods()) {
                    if (holds(strings(method.get("permissions")), permission)) {
                        out.append("    ").append(method.get("method")).append("\n");
                    }
                }
            }
        } else {
            out.append("Permission           Services\n");
            for (Permission permission : Permission.values()) {
                if (Integer.bitCount(permission.mask) == 1) {
                    List<String> holders = services.stream().filter(service -> service.holds(permission.name()))
                            .map(Service::name).toList();
                    out.append(String.format("%-20s %d%s%n", permission.name(), holders.size(),
                            holders.isEmpty() ? "" : ": " + String.join(", ", holders)));
                }
            }
        }
        list(out, "Not really limited, so counted as having everything", services.stream()
                .filter(service -> !service.status().equals(Manifest.LIMITED)).map(Service::name).toList());
        list(out, "Breaking their own rules, because the check failed", services.stream()
                .filter(service -> !service.checkPassed()).map(Service::name).toList());
        List<String> known = services.stream().map(Service::name).toList();
        list(out, "Not guarded, because there is no manifest", expected.stream().map(String::strip)
                .filter(name -> !name.isEmpty() && !known.contains(name)).toList());
        return out.toString();
    }

    private static void list(StringBuilder out, String title, List<String> services) {
        if (!services.isEmpty()) {
            out.append("\n").append(title).append(": ").append(String.join(", ", services)).append("\n");
        }
    }

    /** DATABASE is held with either of its parts, DATABASE_READ only with that one. */
    private static boolean holds(List<String> held, String permission) {
        return held.stream().anyMatch(name -> name.equals(permission) || name.startsWith(permission + "_"));
    }

    private static List<Service> read(Path directory) throws IOException {
        List<Path> files;
        try (Stream<Path> found = Files.walk(directory)) {
            files = found.filter(file -> file.toString().endsWith(".json")).sorted().toList();
        }
        Map<String, Service> services = new TreeMap<>();
        for (Path file : files) {
            Service service;
            try {
                service = service(Json.parse(Files.readString(file)));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(file + ": " + e.getMessage());
            }
            if (services.putIfAbsent(service.name(), service) != null) {
                throw new IllegalArgumentException(file + ": there is another manifest for " + service.name());
            }
        }
        return List.copyOf(services.values());
    }

    private static Service service(Object json) {
        if (!(json instanceof Map<?, ?> manifest) || !Manifest.FORMAT.equals(manifest.get("format"))) {
            throw new IllegalArgumentException("not a manifest in the format " + Manifest.FORMAT);
        }
        List<Map<?, ?>> methods = new ArrayList<>();
        if (manifest.get("methods") instanceof List<?> list) {
            for (Object method : list) {
                if (method instanceof Map<?, ?> map) {
                    methods.add(map);
                }
            }
        }
        for (String field : List.of("service", "version", "language", "status")) {
            if (!(manifest.get(field) instanceof String)) {
                throw new IllegalArgumentException("no \"" + field + "\"");
            }
        }
        if (!(manifest.get("permissions") instanceof List<?>)) {
            throw new IllegalArgumentException("no \"permissions\"");
        }
        return new Service((String) manifest.get("service"), (String) manifest.get("version"),
                (String) manifest.get("language"), (String) manifest.get("status"),
                Boolean.TRUE.equals(manifest.get("checkPassed")), strings(manifest.get("permissions")), methods);
    }

    private static List<String> strings(Object list) {
        return list instanceof List<?> items ? items.stream().map(String::valueOf).toList() : List.of();
    }
}
