package permissionguard;

import java.lang.classfile.CodeElement;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LineNumber;
import java.lang.constant.ConstantDesc;
import java.lang.constant.DirectMethodHandleDesc;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Follows every call from each @ReadOnly and @AllowOnly method, and from the whole application if it
 * has @ApplicationAllows, and reports what it can reach but may not do.
 * If the index holds libraries, the calls are followed into them. They are not followed into
 * drivers and client libraries, whose use is known, nor into logging and trusted libraries.
 */
final class CallGraphChecker {

    /** What is checked from a method: whether it may write, and the mask of the permissions it lacks. */
    private record Rule(String name, boolean readOnly, int blocked) {

        boolean blocks(int needed) {
            return (needed & ~blocked) == 0;
        }
    }

    /** A method reached from a checked method, and the step that led to it. */
    private record Step(ClassIndex.Method method, Step caller) {
    }

    /** A reported violation, and how many more were found behind the same call into a library. */
    private static final class Violation {

        private final String text;
        private final String libraryCall;
        private int more;

        Violation(String text, String libraryCall) {
            this.text = text;
            this.libraryCall = libraryCall;
        }
    }

    private final ClassIndex index;
    private final List<String> databasePrefixes;
    private final List<String> notFollowed;
    private final Map<String, Violation> violations = new LinkedHashMap<>();
    private Rule rule;

    private CallGraphChecker(ClassIndex index, Options options) {
        this.index = index;
        databasePrefixes = options.databasePrefixes(index.driverPackages());
        notFollowed = options.uncheckedPrefixes(index.driverPackages());
    }

    static List<String> check(ClassIndex index, Options options) {
        CallGraphChecker checker = new CallGraphChecker(index, options);
        for (ClassIndex.Method method : index.readOnlyMethods()) {
            checker.checkFrom(List.of(method),
                    new Rule("@ReadOnly", true, ClassIndex.blockedSources(method.owner(), method.model())));
        }
        for (ClassIndex.Method method : index.allowOnlyMethods()) {
            checker.checkFrom(List.of(method),
                    new Rule("@AllowOnly", false, ClassIndex.blockedByAllowOnly(method.owner(), method.model())));
        }
        ClassIndex.Application application = index.application();
        if (application != null && application.blocked() != 0) {
            checker.checkFrom(index.applicationMethods(),
                    new Rule("Beyond @ApplicationAllows:", false, application.blocked()));
        }
        return Stream.concat(misuses(index).stream(), checker.violations.values().stream()
                .map(violation -> violation.more == 0 ? violation.text : violation.text + "\n         (and "
                        + violation.more + " more behind " + violation.libraryCall + ")")).toList();
    }

    /** Annotations that cannot mean what they say. */
    private static List<String> misuses(ClassIndex index) {
        List<String> misuses = new ArrayList<>();
        List<ClassIndex.Application> applications = index.applications();
        if (applications.size() > 1) {
            misuses.add("@ApplicationAllows must be on one class only, but is on "
                    + String.join(", ", applications.stream().map(ClassIndex.Application::name).toList()));
        }
        int blockedInApplication = applications.isEmpty() ? 0 : applications.getFirst().blocked();
        for (String type : index.allowOnlyClasses().keySet().stream().sorted().toList()) {
            int excess = index.allowOnlyClasses().get(type) & blockedInApplication;
            if (excess != 0) {
                misuses.add("@AllowOnly on " + type + " asks for more than @ApplicationAllows grants: "
                        + Permission.names(excess));
            }
        }
        for (ClassIndex.Method method : index.applicationMethods()) {
            int blockedAbove = blockedInApplication | ClassIndex.blockedByClass(method.owner(), method.model());
            if (ClassIndex.hasAllowOnly(method.model())) {
                int excess = ClassIndex.granted(method.model()) & blockedAbove;
                if (method.model().code().isEmpty()) {
                    misuses.add("@AllowOnly on " + method.label()
                            + " has no effect, because the method has no body. Put it on the implementations");
                } else if (excess != 0) {
                    misuses.add("@AllowOnly on " + method.label() + " asks for more than "
                            + ((excess & blockedInApplication) != 0 ? "@ApplicationAllows" : "@AllowOnly on its class")
                            + " grants: " + Permission.names(excess));
                }
            }
            if (ClassIndex.isReadOnly(method.owner(), method.model())) {
                int blocked = blockedInApplication | ClassIndex.blockedByAllowOnly(method.owner(), method.model());
                for (String source : ClassIndex.sources(method.owner(), method.model())) {
                    if ((Permission.valueOf(source).mask & ~blocked) == 0) {
                        misuses.add("@ReadOnly on " + method.label() + " names the source " + source
                                + ", which @ApplicationAllows or @AllowOnly does not grant");
                    }
                }
            }
        }
        return misuses;
    }

    /** Runs this check and that of {@link SqlOriginChecker}. Returns what to print. */
    static Report report(ClassIndex index, Options options) {
        List<String> violations = check(index, options);
        SqlOriginChecker.Findings sql = SqlOriginChecker.check(index);
        List<String> sections = new ArrayList<>();
        if (!violations.isEmpty()) {
            sections.add("permission-guard: " + violations.size() + " violation(s) of @ReadOnly, @AllowOnly or @ApplicationAllows\n\n  "
                    + String.join("\n\n  ", violations) + "\n");
        }
        if (!sql.violations().isEmpty()) {
            sections.add("permission-guard: " + sql.violations().size() + " possible SQL injection(s). Pass values as"
                    + " parameters (?), or mark the method that builds the SQL @DynamicSql if it is safe\n\n  "
                    + String.join("\n\n  ", sql.violations()) + "\n");
        }
        ClassIndex.Application application = index.application();
        return new Report(sections, index.readOnlyMethods().size() + " @ReadOnly method(s), "
                + index.allowOnlyMethods().size() + " @AllowOnly method(s) and " + sql.statements()
                + " SQL call(s) verified; " + (application == null ? "no @ApplicationAllows, so no limit for the application"
                        : "the application may use " + Permission.names(Permission.ALL & ~application.blocked())));
    }

    /** What the application's own code calls, as a mask: DATABASE if a call does not tell reads from writes. */
    static int usedInOwnCode(ClassIndex index) {
        int used = 0;
        for (ClassIndex.Method method : index.applicationMethods()) {
            for (CodeElement element : method.model().code().map(code -> code.elementList()).orElse(List.of())) {
                if (element instanceof InvokeInstruction call) {
                    String owner = call.owner().asInternalName();
                    String name = call.name().stringValue();
                    String descriptor = call.type().stringValue();
                    used |= Access.of(owner, name, descriptor) | Access.alsoNeeds(owner, name, descriptor);
                }
            }
        }
        return used;
    }

    /** The problems found, empty if there are none, and what was checked. */
    record Report(List<String> problems, String summary) {
    }

    /** Breadth first, so that the path reported to a violation is a shortest one. */
    private void checkFrom(List<ClassIndex.Method> roots, Rule rule) {
        this.rule = rule;
        Set<String> visited = new HashSet<>();
        Deque<Step> queue = new ArrayDeque<>();
        for (ClassIndex.Method root : roots) {
            visited.add(root.key());
            queue.add(new Step(root, null));
        }
        while (!queue.isEmpty()) {
            Step step = queue.remove();
            for (ClassIndex.Method callee : inspect(step)) {
                if (visited.add(callee.key())) {
                    queue.add(new Step(callee, step));
                }
            }
        }
    }

    /** Reports the violations made directly by a method and returns the methods it may call. */
    private List<ClassIndex.Method> inspect(Step step) {
        List<ClassIndex.Method> callees = new ArrayList<>();
        if (ClassIndex.isWrite(step.method().model()) && (rule.readOnly() || rule.blocks(Permission.ANY_WRITE))) {
            report(step, 0, "writes: marked @Writes");
        }
        if (step.method().model().code().isEmpty()) {
            return callees;
        }
        int line = 0;
        for (CodeElement element : step.method().model().code().get()) {
            switch (element) {
                case LineNumber number -> line = number.line();
                case ConstantInstruction constant -> checkConstant(step, line, constant.constantValue());
                case InvokeInstruction call -> {
                    boolean virtual = call.opcode() == Opcode.INVOKEVIRTUAL
                            || call.opcode() == Opcode.INVOKEINTERFACE;
                    follow(step, line, call.owner().asInternalName(), call.name().stringValue(),
                            call.type().stringValue(), virtual, callees);
                }
                // Lambdas, method references and string concatenation.
                case InvokeDynamicInstruction dynamic -> {
                    for (ConstantDesc argument : dynamic.bootstrapArgs()) {
                        checkConstant(step, line, argument);
                        if (argument instanceof DirectMethodHandleDesc handle && isMethod(handle)) {
                            boolean virtual = handle.kind() == DirectMethodHandleDesc.Kind.VIRTUAL
                                    || handle.kind() == DirectMethodHandleDesc.Kind.INTERFACE_VIRTUAL;
                            String owner = handle.owner().descriptorString();
                            follow(step, line, owner.substring(1, owner.length() - 1), handle.methodName(),
                                    handle.lookupDescriptor(), virtual, callees);
                        }
                    }
                }
                default -> { }
            }
        }
        return callees;
    }

    private void follow(Step step, int line, String owner, String name, String descriptor, boolean virtual,
            List<ClassIndex.Method> callees) {
        int[] uses = isIn(owner.replace('/', '.'), databasePrefixes) && Clients.ofCall(owner, name) == 0 ? new int[] {Permission.DATABASE.mask}
                : new int[] {Access.of(owner, name, descriptor), Access.alsoNeeds(owner, name, descriptor)};
        boolean logWriter = ClassIndex.isLogWriter(step.method().owner());
        for (int needed : uses) {
            if (needed == 0 || logWriter && (needed & ~Permission.FILE.mask) == 0) {
                continue;
            }
            if (rule.blocks(needed)) {
                report(step, line, Permission.describe(needed) + ": " + Access.describe(owner, name));
            }
            if (rule.readOnly() && (needed & ~Permission.READ_ONLY_BLOCKS) == 0) {
                report(step, line, "writes: calls " + owner.substring(owner.lastIndexOf('/') + 1) + "." + name);
            }
        }
        for (ClassIndex.Method target : index.targets(owner, name + descriptor, virtual)) {
            if (index.isApplication(target) || !isIn(target.className(), notFollowed)) {
                callees.add(target);
            }
        }
    }

    private void checkConstant(Step step, int line, ConstantDesc constant) {
        if (constant instanceof String text && (rule.readOnly() || rule.blocks(Permission.DATABASE_WRITE.mask))
                && Sql.looksLikeWrite(text)) {
            report(step, line, "writes: SQL: " + Sql.summary(text));
        }
    }

    private void report(Step step, int line, String problem) {
        Step libraryCall = null; // the first step outside the application
        for (Step s = step; s != null; s = s.caller()) {
            if (!index.isApplication(s.method())) {
                libraryCall = s;
            }
        }
        String text = rule.name() + " " + path(step) + (line > 0 ? " (line " + line + ")" : "") + "\n         " + problem;
        if (libraryCall == null) {
            violations.put(text, new Violation(text, null));
            return;
        }
        // One report for each kind of violation behind each call into a library.
        String kind = problem.substring(0, problem.indexOf(':'));
        String key = rule.name() + " " + path(libraryCall) + " " + kind;
        Violation first = violations.putIfAbsent(key, new Violation(text, label(libraryCall.method())));
        if (first != null) {
            first.more++;
        }
    }

    private String path(Step step) {
        return step.caller() == null ? label(step.method())
                : path(step.caller()) + "\n      -> " + label(step.method());
    }

    private String label(ClassIndex.Method method) {
        String label = method.label();
        return index.isApplication(method) ? label
                : method.className() + label.substring(label.lastIndexOf('.'));
    }

    private static boolean isIn(String className, List<String> prefixes) {
        return prefixes.stream().anyMatch(className::startsWith);
    }

    private static boolean isMethod(DirectMethodHandleDesc handle) {
        return switch (handle.kind()) {
            case GETTER, SETTER, STATIC_GETTER, STATIC_SETTER -> false;
            default -> true;
        };
    }
}
