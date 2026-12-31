package permissionguard;

import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.ArrayLoadInstruction;
import java.lang.classfile.instruction.ArrayStoreInstruction;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.ConvertInstruction;
import java.lang.classfile.instruction.ExceptionCatch;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LabelTarget;
import java.lang.classfile.instruction.LineNumber;
import java.lang.classfile.instruction.LoadInstruction;
import java.lang.classfile.instruction.LookupSwitchInstruction;
import java.lang.classfile.instruction.MonitorInstruction;
import java.lang.classfile.instruction.NewMultiArrayInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.NewPrimitiveArrayInstruction;
import java.lang.classfile.instruction.NewReferenceArrayInstruction;
import java.lang.classfile.instruction.OperatorInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.classfile.instruction.StackInstruction;
import java.lang.classfile.instruction.StoreInstruction;
import java.lang.classfile.instruction.TableSwitchInstruction;
import java.lang.classfile.instruction.ThrowInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.DynamicConstantDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Finds SQL that may contain text from outside the program, the cause of SQL injection. Every call
 * in the application that takes SQL is checked, whether or not it is in a @ReadOnly method.
 *
 * <p>Each method is executed symbolically: every value is the set of {@link Origin}s its text may
 * come from. Constants, numbers and other types that cannot hold SQL have none. What flows into an
 * origin is recorded, so the SQL of a call can then be followed back, through variables, fields,
 * parameters, return values, string builders and collections. SQL is reported if that leads to text
 * the program did not write itself.
 */
final class SqlOriginChecker {

    /** Something that text can come from. A method is named by its {@link ClassIndex.Method#key}. */
    private sealed interface Origin {
    }

    private record Param(String method, int index) implements Origin {
    }

    /** What a method adds to an object it is given, such as a StringBuilder. */
    private record Added(String method, int index) implements Origin {
    }

    private record Return(String method) implements Origin {
    }

    /** What a method returns, or adds to an argument, when it is called from one place. */
    private record Called(Origin effect, String method, Site from) implements Origin {
    }

    private record Field(String name) implements Origin {
    }

    /** An object or array, for what is put into it. */
    private record Created(String method, int at) implements Origin {
    }

    /** A lambda or method reference, which may be called. */
    private record Lambda(String method, int at) implements Origin {
    }

    /** What a lambda returns. */
    private record Result(Lambda lambda) implements Origin {
    }

    /** Text that the program did not write itself. */
    private record Outside(String what, String where, int line) implements Origin {
    }

    private record Place(String where, int line) {

        @Override
        public String toString() {
            return where + (line > 0 ? " (line " + line + ")" : "");
        }
    }

    /** An instruction, by its position in a method. */
    private record Site(String method, int at, Place place) {
    }

    /**
     * The call that led into a method, so that its parameters are followed back to that call only. Without
     * this, one unsafe use of a small helper would taint all its other uses.
     */
    private record Context(String method, Site from, Context outer, int depth) {
    }

    private record Value(Set<Origin> origins, boolean wide) {
    }

    private record Frame(Value[] locals, List<Value> stack) {
    }

    private record Statement(Place place, String call, Set<Origin> sql) {
    }

    record Findings(List<String> violations, int statements) {
    }

    private static final int MAX_DEPTH = 3;
    private static final Value CONSTANT = new Value(Set.of(), false);
    private static final Value WIDE_CONSTANT = new Value(Set.of(), true);

    /** Types that cannot carry SQL text of someone's choice. */
    private static final Set<String> HARMLESS_TYPES = Set.of("java/lang/Boolean", "java/lang/Byte", "java/lang/Short",
            "java/lang/Integer", "java/lang/Long", "java/lang/Float", "java/lang/Double", "java/lang/Class",
            "java/math/BigDecimal", "java/math/BigInteger", "java/util/UUID", "java/util/Date", "java/util/Locale",
            "java/sql/Date", "java/sql/Time", "java/sql/Timestamp", "java/time/Instant", "java/time/LocalDate",
            "java/time/LocalTime", "java/time/LocalDateTime", "java/time/OffsetDateTime", "java/time/ZonedDateTime",
            "java/time/Duration", "java/nio/charset/Charset", "java/util/Comparator");
    /** JDK classes whose results hold nothing but what they were given. */
    private static final Set<String> TEXT_CLASSES = Set.of("java/lang/String", "java/lang/CharSequence",
            "java/lang/StringBuilder", "java/lang/StringBuffer", "java/lang/Object", "java/lang/Character",
            "java/lang/Iterable", "java/lang/Math", "java/lang/Comparable", "java/text/Format", "java/text/DateFormat",
            "java/text/SimpleDateFormat", "java/text/NumberFormat", "java/text/DecimalFormat",
            "java/text/MessageFormat", "java/time/format/DateTimeFormatter");
    private static final Set<String> COLLECTIONS = Set.of("List", "ArrayList", "LinkedList", "AbstractList", "Set",
            "HashSet", "LinkedHashSet", "TreeSet", "SortedSet", "NavigableSet", "Map", "Map$Entry", "HashMap",
            "LinkedHashMap", "TreeMap", "SortedMap", "NavigableMap", "Collection", "SequencedCollection",
            "SequencedMap", "SequencedSet", "Collections", "Arrays", "Iterator", "ListIterator", "Optional",
            "StringJoiner", "Objects", "Deque", "Queue", "ArrayDeque", "EnumMap", "EnumSet", "Vector", "Stack",
            "Enumeration", "Hashtable", "AbstractMap$SimpleEntry", "AbstractMap$SimpleImmutableEntry",
            "concurrent/ConcurrentHashMap", "concurrent/ConcurrentMap", "concurrent/CopyOnWriteArrayList",
            "concurrent/atomic/AtomicReference");
    private static final List<String> ADDING_METHODS =
            List.of("add", "put", "push", "offer", "set", "append", "insert", "merge", "compute", "replace",
                    "getAnd", "compareAnd");
    private static final List<String> STORING_METHODS = List.of("<init>", "add", "put", "push", "offer", "set", "getAnd",
            "compareAnd");
    /** The methods of functional interfaces that call the function, rather than combine it with others. */
    private static final List<String> CALLING_METHODS = List.of("apply", "accept", "test", "get");
    private static final Set<String> MAPPING_METHODS = Set.of("map", "mapToObj", "flatMap");
    /** Methods whose arguments only select what is returned. */
    private static final Set<String> LOOKUPS = Set.of("get", "remove", "charAt", "substring", "subSequence", "split");
    private static final Set<String> BUILDERS =
            Set.of("java/lang/StringBuilder", "java/lang/StringBuffer", "java/lang/Appendable");

    private final ClassIndex index;
    private final Map<Origin, Set<Origin>> flows = new HashMap<>();
    /** Where each parameter gets its value: the calls of its method. */
    private final Map<Param, Map<Site, Set<Origin>>> calls = new HashMap<>();
    private final Map<Place, Map<String, Set<Origin>>> statements = new LinkedHashMap<>();
    private final Set<String> setFields = new HashSet<>();

    private SqlOriginChecker(ClassIndex index) {
        this.index = index;
    }

    static Findings check(ClassIndex index) {
        SqlOriginChecker checker = new SqlOriginChecker(index);
        for (ClassIndex.Method method : index.applicationMethods()) {
            if (method.model().code().isPresent()) {
                checker.new Execution(method).run();
            }
        }
        Set<String> violations = new LinkedHashSet<>();
        int count = 0;
        for (var place : checker.statements.entrySet()) {
            for (var call : place.getValue().entrySet()) {
                count++;
                checker.trace(new Statement(place.getKey(), call.getKey(), call.getValue()), violations);
            }
        }
        return new Findings(List.copyOf(violations), count);
    }

    /**
     * First follows the SQL up through the methods that merely pass it on, to the places that
     * build it, so that each of those gets a report of its own.
     */
    private void trace(Statement statement, Set<String> violations) {
        record Building(Set<Origin> origins, Building next, Place place) {
        }
        Deque<Building> queue = new ArrayDeque<>(List.of(new Building(statement.sql(), null, statement.place())));
        Set<Param> visited = new HashSet<>();
        while (!queue.isEmpty()) {
            Building building = queue.remove();
            Set<Origin> built = new LinkedHashSet<>();
            for (Origin origin : building.origins()) {
                if (origin instanceof Param param && calls.containsKey(param)) {
                    built.addAll(flows.getOrDefault(param, Set.of()));
                    if (visited.add(param)) {
                        calls.get(param).forEach(
                                (site, origins) -> queue.add(new Building(origins, building, site.place())));
                    }
                } else {
                    built.add(origin);
                }
            }
            Outside outside = findOutside(built);
            if (outside != null) {
                StringBuilder text = new StringBuilder("SQL built from text that is not constant\n      in ")
                        .append(building.place());
                for (Building next = building.next(); next != null; next = next.next()) {
                    text.append("\n      -> ").append(next.place());
                }
                text.append("\n         run by: ").append(statement.call()).append("\n         contains: ")
                        .append(outside.what());
                Place source = new Place(outside.where(), outside.line());
                if (!source.equals(building.place())) {
                    text.append(", from ").append(source);
                }
                violations.add(text.toString());
            }
        }
    }

    /** Follows origins back until text from outside is found, breadth first. */
    private Outside findOutside(Set<Origin> origins) {
        record Visit(Origin origin, Context context) {
        }
        Deque<Visit> queue = new ArrayDeque<>();
        Set<Visit> visited = new HashSet<>();
        origins.forEach(origin -> queue.add(new Visit(origin, null)));
        while (!queue.isEmpty()) {
            Visit visit = queue.remove();
            if (!visited.add(visit)) {
                continue;
            }
            Context context = visit.context();
            Set<Origin> next = flows.getOrDefault(visit.origin(), Set.of());
            switch (visit.origin()) {
                case Outside outside -> {
                    return outside;
                }
                case Param param -> {
                    Map<Site, Set<Origin>> sites = calls.get(param);
                    if (sites == null) {
                        return new Outside("parameter " + parameterNumber(param)
                                + " of a method that your code does not call directly", label(param.method()), 0);
                    }
                    if (context != null && context.method().equals(param.method()) && sites.containsKey(context.from())) {
                        sites.get(context.from()).forEach(origin -> queue.add(new Visit(origin, context.outer())));
                    } else {
                        sites.forEach((site, passed) -> passed.forEach(origin -> queue.add(new Visit(origin,
                                context != null && context.method().equals(site.method()) ? context : null))));
                    }
                }
                case Called called -> {
                    Context outer = context != null && context.depth() == MAX_DEPTH ? null : context;
                    queue.add(new Visit(called.effect(), new Context(called.method(), called.from(), outer,
                            outer == null ? 1 : outer.depth() + 1)));
                }
                case Return result -> {
                    ClassIndex.Method method = index.method(result.method());
                    if (next.isEmpty() && !index.isImplemented(method)) {
                        return new Outside("the result of a method without an implementation in your code",
                                method.label(), 0);
                    }
                }
                case Field field -> {
                    if (next.isEmpty() && !setFields.contains(field.name()) && !index.isConstantField(field.name())) {
                        return new Outside("a field that your code does not set", shortName(field.name()), 0);
                    }
                }
                default -> { }
            }
            boolean anywhere = visit.origin() instanceof Field;
            next.forEach(origin -> queue.add(new Visit(origin, anywhere ? null : context)));
        }
        return null;
    }

    private int parameterNumber(Param param) {
        return param.index() + (index.method(param.method()).model().flags().has(AccessFlag.STATIC) ? 1 : 0);
    }

    private String label(String method) {
        return index.method(method).label();
    }

    private static String shortName(String name) {
        return name.substring(name.lastIndexOf('/') + 1);
    }

    private void flow(Origin into, Collection<Origin> from) {
        if (!from.isEmpty()) {
            Set<Origin> origins = flows.computeIfAbsent(into, k -> new LinkedHashSet<>());
            origins.addAll(from);
            origins.remove(into);
        }
    }

    /** Records that something is put into objects: a builder, a collection, an array. */
    private void addTo(Set<Origin> objects, Collection<Origin> added) {
        for (Origin object : objects) {
            if (!(object instanceof Outside)) {
                flow(object, added);
            }
            if (object instanceof Param param) {
                flow(new Added(param.method(), param.index()), added);
            }
        }
    }

    private static boolean isHarmless(ClassDesc type) {
        return type.isPrimitive() ? !type.descriptorString().equals("C")
                : type.isClassOrInterface() && HARMLESS_TYPES.contains(internalName(type));
    }

    private static String internalName(ClassDesc type) {
        String descriptor = type.descriptorString();
        return type.isClassOrInterface() ? descriptor.substring(1, descriptor.length() - 1) : descriptor;
    }

    private static boolean isWide(ClassDesc type) {
        return TypeKind.from(type).slotSize() == 2;
    }

    private static boolean isCollection(String owner) {
        return owner.startsWith("java/util/stream/") || owner.startsWith("java/util/function/")
                || owner.startsWith("java/util/") && COLLECTIONS.contains(owner.substring("java/util/".length()));
    }

    /** The symbolic execution of one method. */
    private final class Execution {

        private final ClassIndex.Method method;
        private final String key;
        private final boolean trusted;
        private final List<CodeElement> code;
        private final List<ExceptionCatch> handlers;
        private final Map<Label, Integer> labels = new IdentityHashMap<>();
        private final Map<Integer, Frame> frames = new HashMap<>();
        private final Deque<Integer> queue = new ArrayDeque<>();
        private final Set<Integer> queued = new HashSet<>();
        private final int[] lines;
        private final int maxLocals;

        private Value[] locals;
        private List<Value> stack;
        private int at;

        Execution(ClassIndex.Method method) {
            this.method = method;
            key = method.key();
            trusted = ClassIndex.allowsDynamicSql(method.owner(), method.model());
            CodeModel model = method.model().code().orElseThrow();
            code = model.elementList();
            handlers = model.exceptionHandlers();
            lines = new int[code.size()];
            int line = 0;
            int slots = 0;
            for (int i = 0; i < code.size(); i++) {
                switch (code.get(i)) {
                    case LabelTarget target -> labels.put(target.label(), i);
                    case LineNumber number -> line = number.line();
                    case LoadInstruction load -> slots = Math.max(slots, load.slot() + 2);
                    case StoreInstruction store -> slots = Math.max(slots, store.slot() + 2);
                    default -> { }
                }
                lines[i] = line;
            }
            MethodTypeDesc type = method.model().methodTypeSymbol();
            int parameterSlots = 1 + type.parameterList().stream().mapToInt(p -> isWide(p) ? 2 : 1).sum();
            maxLocals = Math.max(slots, parameterSlots);
        }

        void run() {
            locals = new Value[maxLocals];
            Arrays.fill(locals, CONSTANT);
            stack = new ArrayList<>();
            boolean fromFramework = ClassIndex.isEntryPoint(method.model());
            int slot = 0;
            int number = 0;
            if (!isStatic(method.model())) {
                locals[slot++] = objectOf(method.owner().thisClass().asInternalName());
                number++;
            }
            for (ClassDesc type : method.model().methodTypeSymbol().parameterList()) {
                Param parameter = new Param(key, number);
                locals[slot] = valueOf(type, parameter);
                if (fromFramework && !isHarmless(type)) {
                    flow(parameter, outside("parameter " + parameterNumber(parameter) + " of a method that a framework"
                            + " calls").origins());
                }
                slot += isWide(type) ? 2 : 1;
                number++;
            }
            jump(0);
            while (!queue.isEmpty()) {
                int start = queue.remove();
                queued.remove(start);
                Frame frame = frames.get(start);
                locals = frame.locals().clone();
                stack = new ArrayList<>(frame.stack());
                for (at = start; at < code.size(); at++) {
                    if (at != start && code.get(at) instanceof LabelTarget) {
                        jump(at);
                        break;
                    }
                    enterHandlers();
                    if (!step(code.get(at))) {
                        break;
                    }
                }
            }
        }

        private void enterHandlers() {
            for (ExceptionCatch handler : handlers) {
                if (labels.get(handler.tryStart()) <= at && at < labels.getOrDefault(handler.tryEnd(), code.size())) {
                    List<Value> before = stack;
                    stack = new ArrayList<>(List.of(outside("the message of an exception")));
                    jump(labels.get(handler.handler()));
                    stack = before;
                }
            }
        }

        /** Continues at a target with the current state, merged with what reached it before. */
        private void jump(int target) {
            Frame old = frames.get(target);
            Frame merged;
            if (old == null) {
                merged = new Frame(locals.clone(), new ArrayList<>(stack));
            } else {
                boolean changed = false;
                Value[] mergedLocals = old.locals().clone();
                for (int i = 0; i < mergedLocals.length; i++) {
                    Value value = merge(mergedLocals[i], locals[i]);
                    changed |= value != mergedLocals[i];
                    mergedLocals[i] = value;
                }
                List<Value> mergedStack = new ArrayList<>(old.stack());
                for (int i = 0; i < mergedStack.size(); i++) {
                    Value value = merge(mergedStack.get(i), stack.get(i));
                    changed |= value != mergedStack.get(i);
                    mergedStack.set(i, value);
                }
                if (!changed) {
                    return;
                }
                merged = new Frame(mergedLocals, mergedStack);
            }
            frames.put(target, merged);
            if (queued.add(target)) {
                queue.add(target);
            }
        }

        private static Value merge(Value old, Value other) {
            return old.origins().containsAll(other.origins()) ? old
                    : new Value(union(old.origins(), other.origins()), old.wide());
        }

        private void jump(Label label) {
            jump(labels.get(label));
        }

        /** Executes an instruction. Returns whether the next one can follow. */
        private boolean step(CodeElement element) {
            switch (element) {
                case LoadInstruction load -> push(locals[load.slot()].wide() == wide(load.typeKind())
                        ? locals[load.slot()] : new Value(locals[load.slot()].origins(), wide(load.typeKind())));
                case StoreInstruction store -> locals[store.slot()] = pop();
                case ConstantInstruction constant -> push(constant.constantValue() instanceof DynamicConstantDesc<?>
                        ? outside("a constant computed at run time") : constant(constant.typeKind()));
                case ConvertInstruction convert -> {
                    Value value = pop();
                    push(convert.toType() == TypeKind.CHAR && value.origins().isEmpty() ? outside("a computed character")
                            : new Value(value.origins(), wide(convert.toType())));
                }
                case OperatorInstruction operator -> {
                    Opcode opcode = operator.opcode();
                    pop();
                    if (!opcode.name().endsWith("NEG") && opcode != Opcode.ARRAYLENGTH) {
                        pop();
                    }
                    push(opcode.name().contains("CMP") || opcode == Opcode.ARRAYLENGTH ? CONSTANT
                            : constant(operator.typeKind()));
                }
                case ArrayLoadInstruction load -> {
                    pop();
                    Value array = pop();
                    push(load.typeKind() == TypeKind.REFERENCE || load.typeKind() == TypeKind.CHAR
                            ? new Value(array.origins(), false) : constant(load.typeKind()));
                }
                case ArrayStoreInstruction store -> {
                    Value value = pop();
                    pop();
                    addTo(pop().origins(), trusted ? Set.of() : value.origins());
                }
                case FieldInstruction field -> field(field);
                case InvokeInstruction call -> invoke(call);
                case InvokeDynamicInstruction dynamic -> invokeDynamic(dynamic);
                case NewObjectInstruction object -> push(created());
                case NewPrimitiveArrayInstruction array -> {
                    pop();
                    push(created());
                }
                case NewReferenceArrayInstruction array -> {
                    pop();
                    push(created());
                }
                case NewMultiArrayInstruction array -> {
                    for (int i = 0; i < array.dimensions(); i++) {
                        pop();
                    }
                    push(created());
                }
                case TypeCheckInstruction check -> {
                    Value value = pop();
                    push(check.opcode() == Opcode.INSTANCEOF || isHarmless(check.type().asSymbol()) ? CONSTANT : value);
                }
                case StackInstruction operation -> stack(operation.opcode());
                case MonitorInstruction monitor -> pop();
                case BranchInstruction branch -> {
                    String name = branch.opcode().name();
                    if (name.startsWith("GOTO")) {
                        jump(branch.target());
                        return false;
                    }
                    pop();
                    if (name.startsWith("IF_")) {
                        pop();
                    }
                    jump(branch.target());
                }
                case LookupSwitchInstruction choice -> {
                    pop();
                    choice.cases().forEach(c -> jump(c.target()));
                    jump(choice.defaultTarget());
                    return false;
                }
                case TableSwitchInstruction choice -> {
                    pop();
                    choice.cases().forEach(c -> jump(c.target()));
                    jump(choice.defaultTarget());
                    return false;
                }
                case ReturnInstruction result -> {
                    if (result.typeKind() != TypeKind.VOID) {
                        Value value = pop();
                        if (!trusted) {
                            flow(new Return(key), value.origins());
                        }
                        escape(value);
                    }
                    return false;
                }
                case ThrowInstruction exception -> {
                    return false;
                }
                default -> { }
            }
            return true;
        }

        private void stack(Opcode opcode) {
            switch (opcode) {
                case POP -> pop();
                case POP2 -> popTwoSlots();
                case SWAP -> {
                    Value top = pop();
                    Value below = pop();
                    push(top);
                    push(below);
                }
                case DUP -> push(stack.getLast());
                case DUP_X1 -> duplicate(List.of(pop()), List.of(pop()));
                case DUP_X2 -> duplicate(List.of(pop()), popTwoSlots());
                case DUP2 -> duplicate(popTwoSlots(), List.of());
                case DUP2_X1 -> duplicate(popTwoSlots(), List.of(pop()));
                case DUP2_X2 -> duplicate(popTwoSlots(), popTwoSlots());
                default -> throw new IllegalStateException("unknown instruction " + opcode);
            }
        }

        private void duplicate(List<Value> top, List<Value> below) {
            stack.addAll(top);
            stack.addAll(below);
            stack.addAll(top);
        }

        private List<Value> popTwoSlots() {
            Value top = pop();
            return top.wide() ? List.of(top) : List.of(pop(), top);
        }

        private void field(FieldInstruction instruction) {
            ClassDesc type = instruction.typeSymbol();
            String owner = instruction.owner().asInternalName();
            String name = index.field(owner, instruction.name().stringValue());
            boolean isStatic = instruction.opcode() == Opcode.GETSTATIC || instruction.opcode() == Opcode.PUTSTATIC;
            if (instruction.opcode() == Opcode.PUTSTATIC || instruction.opcode() == Opcode.PUTFIELD) {
                Value value = pop();
                if (!isStatic) {
                    pop();
                }
                escape(value);
                if (name != null) {
                    setFields.add(name);
                    if (!isHarmless(type) && !trusted) {
                        flow(new Field(name), value.origins());
                    }
                }
                return;
            }
            if (!isStatic) {
                pop();
            }
            push(valueOf(type, name != null ? new Field(name)
                    : new Outside("the field " + owner.replace('/', '.') + "." + instruction.name().stringValue(),
                            method.label(), lines[at])));
        }

        private void invoke(InvokeInstruction call) {
            String owner = call.owner().asInternalName();
            String name = call.name().stringValue();
            MethodTypeDesc type = call.typeSymbol();
            boolean isStatic = call.opcode() == Opcode.INVOKESTATIC;
            List<Value> arguments = popArguments(type, isStatic);
            if (Jdbc.runsSql(owner, name, call.type().stringValue())) {
                statement(owner, name, arguments.get(isStatic ? 0 : 1));
            }
            boolean virtual = call.opcode() == Opcode.INVOKEVIRTUAL || call.opcode() == Opcode.INVOKEINTERFACE;
            Value result = call(owner, name, type, virtual, isStatic, arguments);
            if (!type.returnType().descriptorString().equals("V")) {
                push(result);
            }
        }

        private void statement(String owner, String name, Value sql) {
            Set<Origin> origins = trusted ? Set.of() : sql.origins();
            statements.computeIfAbsent(place(), k -> new LinkedHashMap<>())
                    .merge(Access.describe(owner, name), origins, SqlOriginChecker::union);
        }

        private List<Value> popArguments(MethodTypeDesc type, boolean isStatic) {
            List<Value> arguments = new ArrayList<>();
            for (int i = type.parameterCount() - 1; i >= 0; i--) {
                Value value = pop();
                arguments.add(isHarmless(type.parameterType(i)) ? constant(type.parameterType(i)) : value);
            }
            if (!isStatic) {
                arguments.add(pop());
            }
            Collections.reverse(arguments);
            return arguments;
        }

        /** The effects of a call, and its result. The arguments start with the object, if there is one. */
        private Value call(String owner, String name, MethodTypeDesc type, boolean virtual, boolean isStatic,
                List<Value> arguments) {
            List<ClassIndex.Method> targets = index.targets(owner, name + type.descriptorString(), virtual).stream()
                    .filter(index::isApplication).toList();
            if (!targets.isEmpty()) {
                arguments.forEach(this::escape);
                Set<Origin> result = new LinkedHashSet<>();
                for (ClassIndex.Method target : targets) {
                    pass(arguments, target);
                    result.add(new Called(new Return(target.key()), target.key(), site()));
                }
                return resultOf(type.returnType(), result);
            }
            if (owner.startsWith("[")) { // clone()
                return arguments.getFirst();
            }
            if (isHarmlessCall(owner, name)) {
                return constant(type.returnType());
            }
            boolean collection = isCollection(owner);
            if (collection || TEXT_CLASSES.contains(owner)) {
                return textCall(owner, name, type, isStatic, collection, arguments);
            }
            for (int i = 0; i < type.parameterCount(); i++) {
                Value argument = arguments.get(i + (isStatic ? 0 : 1));
                escape(argument);
                if (BUILDERS.contains(internalName(type.parameterType(i)))) {
                    addTo(argument.origins(),
                            outside("what " + Access.describe(owner, name) + " adds").origins());
                }
            }
            if (name.equals("<init>")) {
                // Not for the call of a superclass constructor, where the object was not created here.
                for (Origin object : arguments.getFirst().origins()) {
                    if (object instanceof Created) {
                        flow(object, outside("the text of a " + owner.replace('/', '.')).origins());
                    }
                }
                return CONSTANT;
            }
            return isHarmless(type.returnType()) ? constant(type.returnType())
                    : outside("the result of " + Access.describe(owner, name));
        }

        private boolean isHarmlessCall(String owner, String name) {
            return HARMLESS_TYPES.contains(owner) && !name.startsWith("getResource") && !name.equals("cast")
                    || index.isApplicationType(owner) && (name.equals("toString") || name.equals("hashCode"))
                    || owner.equals("java/lang/Enum") || owner.equals("java/lang/System") && name.equals("lineSeparator")
                    || index.isEnum(owner);
        }

        /** A call to a string, builder or collection: what comes out is what was put in. */
        private Value textCall(String owner, String name, MethodTypeDesc type, boolean isStatic, boolean collection,
                List<Value> arguments) {
            boolean function = owner.startsWith("java/util/function/");
            Set<Origin> given = new LinkedHashSet<>();
            for (int i = 0; i < arguments.size(); i++) {
                ClassDesc parameter = isStatic || i > 0 ? type.parameterType(i - (isStatic ? 0 : 1)) : null;
                given.addAll(parameter == null ? arguments.get(i).origins() : textOf(parameter, arguments.get(i)));
            }
            if (collection) {
                feedLambdas(arguments, given);
            }
            if (!collection || isStatic || STORING_METHODS.stream().anyMatch(name::startsWith)
                    || function && !CALLING_METHODS.stream().anyMatch(name::startsWith)) {
                arguments.forEach(this::escape);
            }
            Value first = arguments.isEmpty() ? CONSTANT : arguments.getFirst();
            boolean adds = name.equals("<init>")
                    || ADDING_METHODS.stream().anyMatch(name::startsWith) && !owner.equals("java/lang/String")
                    || isStatic && (name.equals("fill") || name.equals("addAll"));
            if (adds && !trusted) {
                Set<Origin> added = new LinkedHashSet<>();
                for (int i = 1; i < arguments.size(); i++) {
                    added.addAll(textOf(type.parameterType(i - (isStatic ? 0 : 1)), arguments.get(i)));
                }
                addTo(first.origins(), added);
            }
            if (!isStatic && LOOKUPS.contains(name) && !function) {
                return resultOf(type.returnType(), results(first.origins()));
            }
            // Mapping replaces the elements by what the lambda returns.
            if (!isStatic && MAPPING_METHODS.contains(name) && !arguments.get(1).origins().isEmpty()
                    && arguments.get(1).origins().stream().allMatch(Lambda.class::isInstance)) {
                return resultOf(type.returnType(), results(arguments.get(1).origins()));
            }
            if (!isStatic && name.equals("getOrDefault")) {
                return resultOf(type.returnType(), results(union(first.origins(), arguments.get(2).origins())));
            }
            return resultOf(type.returnType(), results(given));
        }

        /** What a call may return: of a lambda, its result rather than itself. */
        private static Set<Origin> results(Set<Origin> origins) {
            Set<Origin> results = new LinkedHashSet<>();
            origins.forEach(origin -> results.add(origin instanceof Lambda lambda ? new Result(lambda) : origin));
            return results;
        }

        /** The origins of a value turned into a string, which for application classes calls toString. */
        private Set<Origin> textOf(ClassDesc type, Value value) {
            if (isHarmless(type) || !type.isClassOrInterface()) {
                return type.descriptorString().equals("C") || type.isArray() ? value.origins() : Set.of();
            }
            String name = internalName(type);
            return index.isApplicationType(name) ? objectOf(name).origins() : value.origins();
        }

        /** Passes arguments to a method, and lets it add to the objects among them. */
        private void pass(List<Value> arguments, ClassIndex.Method target) {
            List<ClassDesc> types = target.model().methodTypeSymbol().parameterList();
            int offset = isStatic(target.model()) ? 0 : 1;
            for (int i = offset; i < arguments.size() && i - offset < types.size(); i++) {
                passOne(arguments.get(i).origins(), new Param(target.key(), i), types.get(i - offset));
            }
        }

        private void passOne(Set<Origin> origins, Param parameter, ClassDesc type) {
            if (isHarmless(type)) {
                return;
            }
            calls.computeIfAbsent(parameter, k -> new LinkedHashMap<>())
                    .merge(site(), trusted ? Set.of() : origins, SqlOriginChecker::union);
            if (!internalName(type).equals("java/lang/String")) {
                addTo(origins, Set.of(new Called(new Added(parameter.method(), parameter.index()), parameter.method(),
                        site())));
            }
        }

        private void invokeDynamic(InvokeDynamicInstruction dynamic) {
            MethodTypeDesc type = dynamic.typeSymbol();
            List<Value> arguments = popArguments(type, true);
            String factory = internalName(dynamic.bootstrapMethod().owner());
            if (factory.equals("java/lang/invoke/StringConcatFactory")) {
                Set<Origin> parts = new LinkedHashSet<>();
                for (int i = 0; i < arguments.size(); i++) {
                    parts.addAll(textOf(type.parameterType(i), arguments.get(i)));
                }
                push(new Value(parts, false));
            } else if (factory.equals("java/lang/invoke/LambdaMetafactory")) {
                push(lambda(dynamic, arguments));
            } else {
                push(isHarmless(type.returnType()) ? constant(type.returnType())
                        : outside("a value computed by " + factory.replace('/', '.')));
            }
        }

        /** The parameters of each lambda of this method that get their values when it is called. */
        private final Map<Lambda, List<Param>> lambdaParameters = new HashMap<>();
        /** What each reference to a library method was created with. */
        private final Map<Lambda, Set<Origin>> lambdaCaptures = new HashMap<>();

        private Value lambda(InvokeDynamicInstruction dynamic, List<Value> captured) {
            Lambda lambda = new Lambda(key, at);
            Result returned = new Result(lambda);
            flow(lambda, Set.of(returned));
            DirectMethodHandleDesc handle = (DirectMethodHandleDesc) dynamic.bootstrapArgs().get(1);
            MethodTypeDesc signature = (MethodTypeDesc) dynamic.bootstrapArgs().get(2);
            boolean constructor = handle.kind() == DirectMethodHandleDesc.Kind.CONSTRUCTOR;
            boolean isStatic = handle.kind() == DirectMethodHandleDesc.Kind.STATIC
                    || handle.kind() == DirectMethodHandleDesc.Kind.INTERFACE_STATIC;
            boolean virtual = handle.kind() == DirectMethodHandleDesc.Kind.VIRTUAL
                    || handle.kind() == DirectMethodHandleDesc.Kind.INTERFACE_VIRTUAL;
            String owner = internalName(handle.owner());
            String name = constructor ? "<init>" : handle.methodName();
            String descriptor = handle.lookupDescriptor();
            List<ClassIndex.Method> targets = index.targets(owner, name + descriptor, virtual).stream()
                    .filter(index::isApplication).toList();
            captured.forEach(this::escape);
            if (Jdbc.runsSql(owner, name, descriptor)) {
                statement(owner, name, outside("whatever is passed to this method reference"));
            }
            String interfaceName = internalName(dynamic.typeSymbol().returnType());
            String interfaceMethod = dynamic.name().stringValue()
                    + ((MethodTypeDesc) dynamic.bootstrapArgs().get(0)).descriptorString();
            ClassIndex.Method declared = index.targets(interfaceName, interfaceMethod, false).stream()
                    .filter(index::isApplication).findFirst().orElse(null);
            List<Param> open = new ArrayList<>();
            for (ClassIndex.Method target : targets) {
                List<ClassDesc> types = target.model().methodTypeSymbol().parameterList();
                int offset = isStatic(target.model()) ? 0 : 1;
                int first = constructor ? 1 : 0; // the new object is not among the arguments
                for (int i = 0; i < captured.size() + signature.parameterCount(); i++) {
                    int position = i + first;
                    if (position < offset || position - offset >= types.size()) {
                        continue;
                    }
                    Param parameter = new Param(target.key(), position);
                    ClassDesc parameterType = types.get(position - offset);
                    if (i < captured.size()) {
                        passOne(captured.get(i).origins(), parameter, parameterType);
                    } else if (declared != null) {
                        passOne(Set.of(new Param(declared.key(), i - captured.size() + 1)), parameter, parameterType);
                    } else if (!isHarmless(parameterType)) {
                        open.add(parameter);
                    }
                }
                if (!constructor) {
                    flow(returned, Set.of(new Return(target.key())));
                }
            }
            if (declared != null) {
                Set<Origin> results = new LinkedHashSet<>();
                targets.forEach(target -> results.add(new Return(target.key())));
                flow(new Return(declared.key()), results);
            }
            Set<Origin> held = new LinkedHashSet<>();
            if (targets.isEmpty()) {
                captured.forEach(value -> held.addAll(value.origins()));
                flow(returned, held);
                ClassDesc result = MethodTypeDesc.ofDescriptor(descriptor).returnType();
                boolean known = isCollection(owner) || TEXT_CLASSES.contains(owner) || isHarmlessCall(owner, name);
                if (!known && !isHarmless(result)) {
                    flow(returned, outside("the result of " + Access.describe(owner, name)).origins());
                }
                if (declared != null) {
                    flow(new Return(declared.key()), Set.of(returned));
                }
            }
            lambdaParameters.put(lambda, open);
            if (targets.isEmpty()) {
                lambdaCaptures.put(lambda, held);
            }
            return new Value(Set.of(lambda), false);
        }

        /** A collection or stream calls the lambdas it is given with its own elements. */
        private void feedLambdas(List<Value> arguments, Set<Origin> given) {
            for (Value argument : arguments) {
                for (Origin origin : argument.origins()) {
                    if (origin instanceof Lambda lambda && lambdaParameters.containsKey(lambda)) {
                        Set<Origin> elements = new LinkedHashSet<>(given);
                        elements.remove(lambda);
                        for (Param parameter : lambdaParameters.get(lambda)) {
                            passOne(elements, parameter, ConstantDescs.CD_Object);
                        }
                        if (!trusted && lambdaCaptures.containsKey(lambda)) {
                            flow(new Result(lambda), elements); // such as String::trim
                            addTo(lambdaCaptures.get(lambda), elements); // such as builder::append
                        }
                    }
                }
            }
        }

        /** A lambda that goes anywhere else may be called with anything. */
        private void escape(Value value) {
            for (Origin origin : value.origins()) {
                if (origin instanceof Lambda lambda && lambdaParameters.containsKey(lambda)) {
                    Set<Origin> anything = outside("a value passed to a lambda").origins();
                    lambdaParameters.get(lambda).forEach(parameter -> passOne(anything, parameter,
                            ConstantDescs.CD_Object));
                    if (lambdaCaptures.containsKey(lambda)) {
                        flow(new Result(lambda), anything);
                        addTo(lambdaCaptures.get(lambda), anything);
                    }
                }
            }
        }

        /** An object of an application class. As text it is whatever its toString returns. */
        private Value objectOf(String type) {
            Set<Origin> origins = new LinkedHashSet<>();
            index.targets(type, "toString()Ljava/lang/String;", true).stream().filter(index::isApplication)
                    .forEach(target -> origins.add(new Return(target.key())));
            // The JDK may call its other methods, if it is a Supplier, a List or the like.
            index.utilityMethods(type).forEach(target -> origins.add(new Return(target.key())));
            return new Value(origins, false);
        }

        /** A value of the given type that comes from somewhere. Of an application type, only its text matters. */
        private Value valueOf(ClassDesc type, Origin origin) {
            return isHarmless(type) ? constant(type)
                    : isPlainApplicationType(type) ? objectOf(internalName(type)) : new Value(Set.of(origin), false);
        }

        private boolean isPlainApplicationType(ClassDesc type) {
            return type.isClassOrInterface() && index.isApplicationType(internalName(type))
                    && !index.extendsUtility(internalName(type));
        }

        private Value created() {
            Created created = new Created(key, at);
            if (code.get(at) instanceof NewObjectInstruction object) {
                flow(created, objectOf(object.className().asInternalName()).origins());
            }
            return new Value(Set.of(created), false);
        }

        private Value outside(String what) {
            return new Value(Set.of(new Outside(what, method.label(), lines[at])), false);
        }

        private Site site() {
            return new Site(key, at, place());
        }

        private Place place() {
            return new Place(method.label(), lines[at]);
        }

        private Value resultOf(ClassDesc type, Set<Origin> origins) {
            return isHarmless(type) ? constant(type)
                    : isPlainApplicationType(type) ? objectOf(internalName(type)) : new Value(origins, false);
        }

        private static Value constant(ClassDesc type) {
            return isWide(type) ? WIDE_CONSTANT : CONSTANT;
        }

        private static Value constant(TypeKind kind) {
            return wide(kind) ? WIDE_CONSTANT : CONSTANT;
        }

        private static boolean wide(TypeKind kind) {
            return kind.slotSize() == 2;
        }

        private void push(Value value) {
            stack.add(value);
        }

        private Value pop() {
            return stack.removeLast();
        }
    }

    private static boolean isStatic(MethodModel method) {
        return method.flags().has(AccessFlag.STATIC);
    }

    private static Set<Origin> union(Set<Origin> first, Set<Origin> second) {
        if (first.containsAll(second)) {
            return first;
        }
        Set<Origin> result = new LinkedHashSet<>(first);
        result.addAll(second);
        return result;
    }
}
