package permissionguard;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Describes what a service may access, as JSON, so that the services of a company can be compared:
 * see {@link PermissionReport}. Nothing in the format is specific to Java.
 */
final class Manifest {

    static final String FORMAT = "service-permissions/1";

    /** The service has an application level that leaves something out. */
    static final String LIMITED = "limited";
    static final String ALLOWS_EVERYTHING = "allows-everything";
    /** The service has no application level, so only its marked methods are limited. */
    static final String NO_LIMIT = "no-application-limit";

    private Manifest() {
    }

    static String write(String service, String version, ClassIndex index, boolean passed) {
        ClassIndex.Application application = index.application();
        int blocked = application == null ? 0 : application.blocked();
        String status = application == null ? NO_LIMIT : blocked == 0 ? ALLOWS_EVERYTHING : LIMITED;

        Map<String, String> methods = new TreeMap<>();
        for (ClassIndex.Method method : index.applicationMethods()) {
            boolean readOnly = ClassIndex.isReadOnly(method.owner(), method.model());
            if (!readOnly && !ClassIndex.isAllowOnly(method.owner(), method.model())) {
                continue;
            }
            int blockedInMethod = blocked | ClassIndex.blockedByAllowOnly(method.owner(), method.model());
            if (readOnly) {
                blockedInMethod |= Permission.READ_ONLY_BLOCKS
                        | ClassIndex.blockedSources(method.owner(), method.model());
            }
            String name = method.className() + "." + method.model().methodName().stringValue();
            methods.put(method.key(), "    {\"method\": " + quote(name) + ", \"readOnly\": " + readOnly
                    + ", \"permissions\": " + permissions(Permission.ALL & ~blockedInMethod) + "}");
        }
        List<String> fields = new ArrayList<>();
        fields.add("\"format\": " + quote(FORMAT));
        fields.add("\"service\": " + quote(service));
        fields.add("\"version\": " + quote(version));
        fields.add("\"language\": \"java\"");
        fields.add("\"status\": " + quote(status));
        fields.add("\"checkPassed\": " + passed);
        fields.add("\"permissions\": " + permissions(Permission.ALL & ~blocked));
        fields.add("\"usedInOwnCode\": " + permissions(CallGraphChecker.usedInOwnCode(index)));
        fields.add("\"methods\": [" + (methods.isEmpty() ? "" : "\n" + String.join(",\n", methods.values()) + "\n  ")
                + "]");
        return "{\n  " + String.join(",\n  ", fields) + "\n}\n";
    }

    private static String permissions(int mask) {
        return "[" + String.join(", ", Permission.parts(mask).stream().map(Manifest::quote).toList()) + "]";
    }

    private static String quote(String text) {
        StringBuilder quoted = new StringBuilder("\"");
        for (char c : text.toCharArray()) {
            if (c == '"' || c == '\\') {
                quoted.append('\\').append(c);
            } else if (c < ' ') {
                quoted.append(String.format("\\u%04x", (int) c));
            } else {
                quoted.append(c);
            }
        }
        return quoted.append('"').toString();
    }
}
