export const REMOTE_MOCK_HELPER_SOURCE = String.raw`
import com.vip.jmock.mock.MockScriptDecision;
import com.vip.jmock.mock.MockScriptEvaluator;
import com.vip.jmock.mock.MockScriptSpec;
import com.vip.jmock.mock.ThrowSpec;
import com.vip.jmock.mock.WhenMatcher;

import com.sun.jdi.AbsentInformationException;
import com.sun.jdi.ArrayReference;
import com.sun.jdi.Bootstrap;
import com.sun.jdi.ClassType;
import com.sun.jdi.Field;
import com.sun.jdi.InterfaceType;
import com.sun.jdi.LocalVariable;
import com.sun.jdi.Method;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.PrimitiveValue;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.StringReference;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.Value;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.connect.AttachingConnector;
import com.sun.jdi.connect.Connector;
import com.sun.jdi.connect.IllegalConnectorArgumentsException;
import com.sun.jdi.event.Event;
import com.sun.jdi.event.EventQueue;
import com.sun.jdi.event.EventSet;
import com.sun.jdi.event.ExceptionEvent;
import com.sun.jdi.event.MethodEntryEvent;
import com.sun.jdi.event.MethodExitEvent;
import com.sun.jdi.request.EventRequest;
import com.sun.jdi.request.EventRequestManager;
import com.sun.jdi.request.ExceptionRequest;
import com.sun.jdi.request.MethodEntryRequest;
import com.sun.jdi.request.MethodExitRequest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class JmRemoteMockHelper {
    private final Map<String, String> config = new LinkedHashMap<String, String>();
    private final List<Rule> rules = new ArrayList<Rule>();
    private final Map<String, MethodEntryRequest> requestsByClass = new HashMap<String, MethodEntryRequest>();
    private final Map<Long, PendingObservation> pendingObservations = new HashMap<Long, PendingObservation>();
    private final Map<Long, String> pendingExceptions = new HashMap<Long, String>();
    private VirtualMachine vm;
    private MethodExitRequest exitRequest;
    private ExceptionRequest exceptionRequest;

    public static void main(String[] args) {
        JmRemoteMockHelper helper = new JmRemoteMockHelper();
        try {
            helper.run(args);
        } catch (Throwable error) {
            System.err.println(error.getMessage() == null ? error.toString() : error.getMessage());
            helper.safeDispose();
            System.exit(2);
        }
    }

    private void run(String[] args) throws Exception {
        String configPath = parseConfigPath(args);
        loadConfig(configPath);
        attach();
        installRequests();
        emit("ready");
        eventLoop();
        cleanupRequests();
        vm.dispose();
        emit("done");
    }

    private String parseConfigPath(String[] args) {
        for (int i = 0; i < args.length - 1; i++) {
            if ("--config".equals(args[i])) {
                return args[i + 1];
            }
        }
        throw new IllegalArgumentException("Missing --config");
    }

    private void loadConfig(String configPath) throws IOException {
        List<String> lines = Files.readAllLines(Paths.get(configPath), StandardCharsets.UTF_8);
        for (String line : lines) {
            if (line.trim().isEmpty() || line.startsWith("#")) {
                continue;
            }
            if (line.startsWith("rule\t")) {
                rules.add(Rule.parse(line));
                continue;
            }
            int index = line.indexOf('=');
            if (index > 0) {
                config.put(line.substring(0, index), line.substring(index + 1));
            }
        }
        Collections.sort(rules, new Comparator<Rule>() {
            @Override
            public int compare(Rule left, Rule right) {
                int priority = Integer.compare(right.priority, left.priority);
                return priority != 0 ? priority : left.id.compareTo(right.id);
            }
        });
        if (rules.isEmpty()) {
            throw new IllegalArgumentException("At least one remote-mock rule is required.");
        }
    }

    private void attach() throws IOException, IllegalConnectorArgumentsException {
        String host = requireConfig("host");
        String port = requireConfig("port");
        AttachingConnector connector = null;
        for (AttachingConnector candidate : Bootstrap.virtualMachineManager().attachingConnectors()) {
            if ("com.sun.jdi.SocketAttach".equals(candidate.name())) {
                connector = candidate;
                break;
            }
        }
        if (connector == null) {
            throw new IllegalStateException("JDI SocketAttach connector not found.");
        }
        Map<String, Connector.Argument> arguments = connector.defaultArguments();
        arguments.get("hostname").setValue(host);
        arguments.get("port").setValue(port);
        vm = connector.attach(arguments);
    }

    private String requireConfig(String key) {
        String value = config.get(key);
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException("Missing config key: " + key);
        }
        return value;
    }

    private void installRequests() {
        EventRequestManager manager = vm.eventRequestManager();
        Set<String> classes = new HashSet<String>();
        boolean hasObserve = false;
        for (Rule rule : rules) {
            if (rule.enabled) {
                classes.add(rule.className);
                if (rule.observe) hasObserve = true;
            }
        }
        for (String className : classes) {
            MethodEntryRequest request = manager.createMethodEntryRequest();
            request.addClassFilter(className);
            request.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
            request.enable();
            requestsByClass.put(className, request);
        }
        if (hasObserve) {
            MethodExitRequest exitReq = manager.createMethodExitRequest();
            for (String className : classes) {
                exitReq.addClassFilter(className);
            }
            exitReq.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
            exitReq.enable();
            this.exitRequest = exitReq;

            ExceptionRequest excReq = manager.createExceptionRequest(null, true, true);
            for (String className : classes) {
                excReq.addClassFilter(className);
            }
            excReq.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
            excReq.enable();
            this.exceptionRequest = excReq;
        }
    }

    private void eventLoop() throws InterruptedException {
        long deadline = System.currentTimeMillis() + longConfig("ttlMs", 300000L);
        EventQueue queue = vm.eventQueue();
        while (System.currentTimeMillis() < deadline && hasActiveRules()) {
            long waitMs = Math.max(1L, deadline - System.currentTimeMillis());
            EventSet events = queue.remove(Math.min(waitMs, 5000L));
            if (events == null) {
                continue;
            }
            try {
                for (Event event : events) {
                    if (event instanceof MethodEntryEvent) {
                        handleMethodEntry((MethodEntryEvent) event);
                    } else if (event instanceof MethodExitEvent) {
                        handleMethodExit((MethodExitEvent) event);
                    } else if (event instanceof ExceptionEvent) {
                        handleException((ExceptionEvent) event);
                    }
                }
            } finally {
                events.resume();
            }
        }
    }

    private boolean hasActiveRules() {
        if (!pendingObservations.isEmpty()) {
            return true;
        }
        for (Rule rule : rules) {
            if (rule.enabled && rule.hits < rule.maxHits) {
                return true;
            }
        }
        return false;
    }

    private void handleMethodEntry(MethodEntryEvent event) {
        Method method = event.method();
        List<Value> values = argumentValues(event.thread());
        Object[] args = valueObjects(values);
        Rule rule = findRule(method.declaringType().name(), method, args);
        if (rule == null) {
            return;
        }
        rule.hits++;
        if (rule.observe) {
            long threadId = event.thread().uniqueID();
            pendingObservations.put(threadId, new PendingObservation(
                rule.id, rule.className, rule.method,
                rule.parameterTypes, args, valueTypes(values), values,
                System.currentTimeMillis(), rule.hits, rule.expandDepth));
            emit("observing\t" + b64(rule.id) + "\t" + rule.hits);
            return;
        }
        if (rule.hits >= rule.maxHits) {
            cleanupClassIfExhausted(rule.className);
        }
        try {
            Decision decision = rule.toDecision(args, valueTypes(values), method.returnTypeName());
            applyDecision(rule, event.thread(), decision);
        } catch (Throwable error) {
            emit("failed\t" + b64(rule.id) + "\t" + b64(error.getMessage() == null ? error.toString() : error.getMessage()));
        }
    }

    private void handleMethodExit(MethodExitEvent event) {
        long threadId = event.thread().uniqueID();
        PendingObservation pending = pendingObservations.get(threadId);
        if (pending == null) {
            return;
        }
        Method method = event.method();
        if (!pending.className.equals(method.declaringType().name()) || !pending.methodName.equals(method.name())) {
            return;
        }
        pendingObservations.remove(threadId);
        long costMs = System.currentTimeMillis() - pending.entryTimeMs;
        Value returnValue = event.returnValue();
        int expandDepth = pending.expandDepth;
        Set<Long> visited = new HashSet<Long>();
        Object returnObj;
        String returnType = method.returnTypeName();
        if (returnValue == null || "void".equals(returnType)) {
            returnObj = null;
        } else {
            returnObj = expandDepth > 0
                ? valueObjectExpanded(returnValue, expandDepth, visited)
                : valueObject(returnValue);
        }
        String exceptionInfo = pendingExceptions.remove(threadId);
        Map<String, Object> snapshot = new LinkedHashMap<String, Object>();
        snapshot.put("rule_id", pending.ruleId);
        snapshot.put("class_name", pending.className);
        snapshot.put("method", pending.methodName);
        snapshot.put("parameter_types", pending.parameterTypes);
        snapshot.put("args", argsToExpandedList(pending.rawValues, pending.argTypes, expandDepth, visited));
        snapshot.put("return_type", returnType);
        snapshot.put("cost_ms", costMs);
        snapshot.put("hit", pending.hitsAfterEntry);
        if (exceptionInfo != null) {
            snapshot.put("return_value", null);
            snapshot.put("exception", exceptionInfo);
        } else {
            snapshot.put("return_value", returnObj);
        }
        String json = Json.stringify(snapshot);
        emit("observed\t" + b64(pending.ruleId) + "\t" + b64(json));
        Rule rule = findRuleById(pending.ruleId);
        if (rule != null && rule.hits >= rule.maxHits) {
            cleanupClassIfExhausted(rule.className);
        }
    }

    private void handleException(ExceptionEvent event) {
        long threadId = event.thread().uniqueID();
        if (!pendingObservations.containsKey(threadId)) {
            return;
        }
        ObjectReference exception = event.exception();
        if (exception != null) {
            String info = exception.referenceType().name() + ": " + valueText(exception);
            pendingExceptions.put(threadId, info);
        }
    }

    private Rule findRule(String className, Method method, Object[] args) {
        for (Rule rule : rules) {
            if (!rule.enabled || rule.hits >= rule.maxHits) {
                continue;
            }
            if (!rule.className.equals(className) || !rule.method.equals(method.name())) {
                continue;
            }
            if (!rule.parameterTypes.equals(method.argumentTypeNames())) {
                continue;
            }
            if (!WhenMatcher.matches(rule.when, args)) {
                continue;
            }
            return rule;
        }
        return null;
    }

    private List<Value> argumentValues(ThreadReference thread) {
        try {
            return thread.frame(0).getArgumentValues();
        } catch (Throwable ignored) {
            return new ArrayList<Value>();
        }
    }

    private Object[] valueObjects(List<Value> values) {
        Object[] out = new Object[values.size()];
        for (int i = 0; i < values.size(); i++) {
            out[i] = valueObject(values.get(i));
        }
        return out;
    }

    private String[] valueTypes(List<Value> values) {
        String[] out = new String[values.size()];
        for (int i = 0; i < values.size(); i++) {
            out[i] = valueType(values.get(i));
        }
        return out;
    }

    private Object valueObject(Value value) {
        if (value == null) {
            return null;
        }
        String type = valueType(value);
        String text = valueText(value);
        try {
            if ("boolean".equals(type) || "java.lang.Boolean".equals(type)) {
                return Boolean.valueOf(text);
            }
            if ("byte".equals(type) || "java.lang.Byte".equals(type)) {
                return Byte.valueOf(text);
            }
            if ("short".equals(type) || "java.lang.Short".equals(type)) {
                return Short.valueOf(text);
            }
            if ("int".equals(type) || "java.lang.Integer".equals(type)) {
                return Integer.valueOf(text);
            }
            if ("long".equals(type) || "java.lang.Long".equals(type)) {
                return Long.valueOf(text);
            }
            if ("float".equals(type) || "java.lang.Float".equals(type)) {
                return Float.valueOf(text);
            }
            if ("double".equals(type) || "java.lang.Double".equals(type)) {
                return Double.valueOf(text);
            }
        } catch (NumberFormatException ignored) {
            return text;
        }
        return text;
    }

    private String valueType(Value value) {
        return value == null ? "null" : value.type().name();
    }

    private String valueText(Value value) {
        if (value == null) {
            return "";
        }
        if (value instanceof StringReference) {
            return ((StringReference) value).value();
        }
        if (value instanceof PrimitiveValue) {
            return String.valueOf(value);
        }
        if (value instanceof ObjectReference) {
            ObjectReference ref = (ObjectReference) value;
            return "@" + ref.referenceType().name() + "#" + ref.uniqueID();
        }
        return String.valueOf(value);
    }

    private static final Set<String> PRIMITIVE_WRAPPER_TYPES = new HashSet<String>();
    static {
        Collections.addAll(PRIMITIVE_WRAPPER_TYPES,
            "java.lang.Boolean", "java.lang.Byte", "java.lang.Character",
            "java.lang.Short", "java.lang.Integer", "java.lang.Long",
            "java.lang.Float", "java.lang.Double");
    }
    private static final Set<String> VALUE_TYPE_PREFIXES = new HashSet<String>();
    static {
        Collections.addAll(VALUE_TYPE_PREFIXES,
            "java.math.", "java.time.", "java.util.Date",
            "java.lang.Class", "java.lang.String");
    }
    private static final Set<String> COLLECTION_TYPES = new HashSet<String>();
    static {
        Collections.addAll(COLLECTION_TYPES,
            "java.util.ArrayList", "java.util.LinkedList",
            "java.util.HashMap", "java.util.LinkedHashMap", "java.util.TreeMap",
            "java.util.HashSet", "java.util.LinkedHashSet", "java.util.TreeSet",
            "java.util.Collections$UnmodifiableList",
            "java.util.Collections$UnmodifiableMap",
            "java.util.Collections$UnmodifiableSet",
            "java.util.Collections$SingletonList",
            "java.util.Arrays$ArrayList");
    }

    private Object valueObjectExpanded(Value value, int depth, Set<Long> visited) {
        if (value == null) {
            return null;
        }
        if (depth <= 0) {
            return valueText(value);
        }
        String type = valueType(value);

        // Primitive types
        if (value instanceof PrimitiveValue) {
            return valueObject(value);
        }
        // String
        if (value instanceof StringReference) {
            return ((StringReference) value).value();
        }
        // Primitive wrappers — use unwrapped value, don't expand fields
        if (PRIMITIVE_WRAPPER_TYPES.contains(type)) {
            return valueObject(value);
        }
        // Value types (BigInteger, Date, time API, Class) — toString is sufficient
        for (String prefix : VALUE_TYPE_PREFIXES) {
            if (type.equals(prefix) || (type.startsWith(prefix + "$") && prefix.equals("java.lang.Class"))) {
                return valueText(value);
            }
            if (type.startsWith("java.math.") || type.startsWith("java.time.") || "java.util.Date".equals(type)) {
                return valueText(value);
            }
        }
        if ("java.lang.Class".equals(type)) {
            try {
                ObjectReference ref = (ObjectReference) value;
                Value nameVal = ref.getValue(ref.referenceType().fieldByName("name"));
                if (nameVal instanceof StringReference) {
                    return ((StringReference) nameVal).value();
                }
            } catch (Throwable ignored) {}
            return valueText(value);
        }

        if (!(value instanceof ObjectReference)) {
            return valueText(value);
        }
        ObjectReference ref = (ObjectReference) value;

        // Circular reference check
        long uid = ref.uniqueID();
        if (visited.contains(uid)) {
            return "@" + type + "#" + uid + " (circular)";
        }
        visited.add(uid);

        try {
            // Array
            if (value instanceof ArrayReference) {
                ArrayReference arr = (ArrayReference) value;
                List<Object> list = new ArrayList<Object>();
                int limit = Math.min(arr.length(), 100);
                for (int i = 0; i < limit; i++) {
                    list.add(valueObjectExpanded(arr.getValue(i), depth - 1, visited));
                }
                if (arr.length() > limit) {
                    list.add("... (" + arr.length() + " total)");
                }
                return list;
            }

            // Collection/Map — summary only (avoid expanding internal arrays)
            if (COLLECTION_TYPES.contains(type)) {
                int size = collectionSize(ref);
                return "{size=" + size + ", type=" + type.substring(type.lastIndexOf('.') + 1) + "}";
            }
            // Also match any java.util.List / Map / Set subclass by interface
            try {
                if (ref.referenceType() instanceof ClassType) {
                    for (InterfaceType iface : ((ClassType) ref.referenceType()).allInterfaces()) {
                        String ifaceName = iface.name();
                        if ("java.util.List".equals(ifaceName) || "java.util.Set".equals(ifaceName) || "java.util.Map".equals(ifaceName)) {
                            int size = collectionSize(ref);
                            return "{size=" + size + ", type=" + type.substring(type.lastIndexOf('.') + 1) + "}";
                        }
                    }
                }
            } catch (Throwable ignored) {}

            // General object — expand fields
            Map<String, Object> fields = new LinkedHashMap<String, Object>();
            List<Field> allFields;
            try {
                allFields = ref.referenceType().fields();
            } catch (Throwable e) {
                return valueText(value);
            }
            Map<Field, Value> fieldValues;
            try {
                fieldValues = ref.getValues(allFields);
            } catch (Throwable e) {
                return valueText(value);
            }
            for (Map.Entry<Field, Value> entry : fieldValues.entrySet()) {
                Field field = entry.getKey();
                if (field.isStatic() || field.isSynthetic()) {
                    continue;
                }
                fields.put(field.name(), valueObjectExpanded(entry.getValue(), depth - 1, visited));
            }
            Map<String, Object> result = new LinkedHashMap<String, Object>();
            result.put("type", type);
            result.put("value", fields);
            return result;
        } finally {
            visited.remove(uid);
        }
    }

    private int collectionSize(ObjectReference ref) {
        // Read 'size' field directly (ArrayList, HashMap, etc.) — no invokeMethod to avoid deadlock
        try {
            for (Field f : ref.referenceType().fields()) {
                if ("size".equals(f.name()) && !f.isStatic()) {
                    Value sizeVal = ref.getValue(f);
                    if (sizeVal instanceof PrimitiveValue) {
                        return ((PrimitiveValue) sizeVal).intValue();
                    }
                }
            }
        } catch (Throwable ignored) {}
        return -1;
    }

    private void applyDecision(Rule rule, ThreadReference thread, Decision decision) {
        try {
            if ("throw".equals(decision.action)) {
                ObjectReference throwable = buildThrowable(decision.type, asString(decision.value), thread);
                thread.stop(throwable);
                emit("applied\t" + b64(rule.id) + "\tthrow\t" + rule.hits);
            } else if ("return".equals(decision.action)) {
                Value value = "void".equals(decision.type)
                        ? vm.mirrorOfVoid()
                        : toReturnValue(decision.type, decision.value, thread);
                thread.forceEarlyReturn(value);
                emit("applied\t" + b64(rule.id) + "\treturn\t" + rule.hits);
            } else {
                emit("applied\t" + b64(rule.id) + "\tcontinue\t" + rule.hits);
            }
        } catch (Throwable error) {
            emit("failed\t" + b64(rule.id) + "\t" + b64(error.getMessage() == null ? error.toString() : error.getMessage()));
        }
    }

    private Value toReturnValue(String type, Object value, ThreadReference thread) throws Exception {
        if (value == null) {
            return null;
        }
        if (value instanceof Map || value instanceof List) {
            return deserializeJson(type, Json.stringify(value), thread);
        }
        return toJdiValue(type, String.valueOf(value), thread);
    }

    private Value toJdiValue(String type, String value, ThreadReference thread) throws Exception {
        String normalized = type == null ? "" : type.trim();
        if ("null".equals(normalized)) {
            return null;
        }
        if ("boolean".equals(normalized) || "java.lang.Boolean".equals(normalized)) {
            return vm.mirrorOf(Boolean.parseBoolean(value));
        }
        if ("byte".equals(normalized) || "java.lang.Byte".equals(normalized)) {
            return vm.mirrorOf(Byte.parseByte(value));
        }
        if ("short".equals(normalized) || "java.lang.Short".equals(normalized)) {
            return vm.mirrorOf(Short.parseShort(value));
        }
        if ("int".equals(normalized) || "java.lang.Integer".equals(normalized)) {
            return vm.mirrorOf(Integer.parseInt(value));
        }
        if ("long".equals(normalized) || "java.lang.Long".equals(normalized)) {
            return vm.mirrorOf(Long.parseLong(value));
        }
        if ("float".equals(normalized) || "java.lang.Float".equals(normalized)) {
            return vm.mirrorOf(Float.parseFloat(value));
        }
        if ("double".equals(normalized) || "java.lang.Double".equals(normalized)) {
            return vm.mirrorOf(Double.parseDouble(value));
        }
        if ("char".equals(normalized) || "java.lang.Character".equals(normalized)) {
            if (value.length() != 1) {
                throw new IllegalArgumentException("char return value must contain exactly one character");
            }
            return vm.mirrorOf(value.charAt(0));
        }
        if ("java.lang.String".equals(normalized) || "String".equals(normalized)) {
            return vm.mirrorOf(value);
        }
        return enumValue(normalized, value, thread);
    }

    private Value enumValue(String type, String value, ThreadReference thread) throws Exception {
        List<ReferenceType> types = vm.classesByName(type);
        if (types.isEmpty() || !(types.get(0) instanceof ClassType)) {
            throw new IllegalArgumentException("Unsupported remote-mock return type: " + type);
        }
        ClassType enumType = (ClassType) types.get(0);
        Method valueOf = null;
        for (Method candidate : enumType.methodsByName("valueOf")) {
            if (candidate.argumentTypeNames().size() == 1 && "java.lang.String".equals(candidate.argumentTypeNames().get(0))) {
                valueOf = candidate;
                break;
            }
        }
        if (valueOf == null) {
            throw new IllegalArgumentException("Unsupported remote-mock return type: " + type);
        }
        List<Value> args = new ArrayList<Value>();
        args.add(vm.mirrorOf(value));
        return enumType.invokeMethod(thread, valueOf, args, ObjectReference.INVOKE_SINGLE_THREADED);
    }

    private ObjectReference buildThrowable(String type, String message, ThreadReference thread) throws Exception {
        List<ReferenceType> types = vm.classesByName(type);
        if (types.isEmpty() || !(types.get(0) instanceof ClassType)) {
            throw new IllegalArgumentException("Throwable type not loaded in remote JVM: " + type);
        }
        ClassType throwableType = (ClassType) types.get(0);
        Method stringCtor = null;
        Method noArgCtor = null;
        for (Method candidate : throwableType.methodsByName("<init>")) {
            List<String> argTypes = candidate.argumentTypeNames();
            if (argTypes.size() == 1 && "java.lang.String".equals(argTypes.get(0))) {
                stringCtor = candidate;
            } else if (argTypes.isEmpty()) {
                noArgCtor = candidate;
            }
        }
        if (stringCtor != null) {
            List<Value> args = new ArrayList<Value>();
            args.add(vm.mirrorOf(message == null ? "" : message));
            return throwableType.newInstance(thread, stringCtor, args, ObjectReference.INVOKE_SINGLE_THREADED);
        }
        if (noArgCtor != null) {
            return throwableType.newInstance(thread, noArgCtor, new ArrayList<Value>(), ObjectReference.INVOKE_SINGLE_THREADED);
        }
        throw new IllegalArgumentException("Throwable type has no (String) or no-arg constructor: " + type);
    }

    private Value deserializeJson(String type, String json, ThreadReference thread) throws Exception {
        List<ReferenceType> targetTypes = vm.classesByName(type);
        if (targetTypes.isEmpty()) {
            throw new IllegalArgumentException("Target type not loaded in remote JVM: " + type);
        }
        Value targetClass = targetTypes.get(0).classObject();
        List<Value> args = new ArrayList<Value>();
        args.add(vm.mirrorOf(json));
        args.add(targetClass);
        ClassType provider = firstLoadedClass(
            "com.alibaba.fastjson2.JSON",
            "com.alibaba.fastjson.JSON",
            "com.fasterxml.jackson.databind.ObjectMapper",
            "com.google.gson.Gson");
        if (provider == null) {
            throw new IllegalStateException("no json provider (fastjson2/fastjson/jackson/gson) found in remote JVM");
        }
        String providerName = provider.name();
        if ("com.alibaba.fastjson2.JSON".equals(providerName) || "com.alibaba.fastjson.JSON".equals(providerName)) {
            Method parse = findBinaryMethod(provider, "parseObject", "java.lang.String", "java.lang.Class");
            return provider.invokeMethod(thread, parse, args, ObjectReference.INVOKE_SINGLE_THREADED);
        }
        ObjectReference instance = newNoArgInstance(provider, thread);
        if ("com.fasterxml.jackson.databind.ObjectMapper".equals(providerName)) {
            Method read = findBinaryMethod(provider, "readValue", "java.lang.String", "java.lang.Class");
            return instance.invokeMethod(thread, read, args, ObjectReference.INVOKE_SINGLE_THREADED);
        }
        Method from = findBinaryMethod(provider, "fromJson", "java.lang.String", "java.lang.Class");
        return instance.invokeMethod(thread, from, args, ObjectReference.INVOKE_SINGLE_THREADED);
    }

    private ClassType firstLoadedClass(String... names) {
        for (String name : names) {
            for (ReferenceType candidate : vm.classesByName(name)) {
                if (candidate instanceof ClassType) {
                    return (ClassType) candidate;
                }
            }
        }
        return null;
    }

    private Method findBinaryMethod(ClassType type, String name, String argType0, String argType1) {
        for (Method candidate : type.methodsByName(name)) {
            List<String> argTypes = candidate.argumentTypeNames();
            if (argTypes.size() == 2 && argType0.equals(argTypes.get(0)) && argType1.equals(argTypes.get(1))) {
                return candidate;
            }
        }
        throw new IllegalStateException("Method not found: " + type.name() + "#" + name + "(" + argType0 + "," + argType1 + ")");
    }

    private ObjectReference newNoArgInstance(ClassType type, ThreadReference thread) throws Exception {
        for (Method candidate : type.methodsByName("<init>")) {
            if (candidate.argumentTypeNames().isEmpty()) {
                return type.newInstance(thread, candidate, new ArrayList<Value>(), ObjectReference.INVOKE_SINGLE_THREADED);
            }
        }
        throw new IllegalStateException("No no-arg constructor: " + type.name());
    }

    private void cleanupClassIfExhausted(String className) {
        for (Rule rule : rules) {
            if (rule.enabled && rule.className.equals(className) && rule.hits < rule.maxHits) {
                return;
            }
        }
        MethodEntryRequest request = requestsByClass.remove(className);
        if (request != null) {
            vm.eventRequestManager().deleteEventRequest(request);
        }
        if (requestsByClass.isEmpty()) {
            EventRequestManager manager = vm.eventRequestManager();
            if (exitRequest != null) {
                try { manager.deleteEventRequest(exitRequest); } catch (Throwable ignored) {}
                exitRequest = null;
            }
            if (exceptionRequest != null) {
                try { manager.deleteEventRequest(exceptionRequest); } catch (Throwable ignored) {}
                exceptionRequest = null;
            }
        }
    }

    private void cleanupRequests() {
        if (vm == null) {
            return;
        }
        EventRequestManager manager = vm.eventRequestManager();
        for (MethodEntryRequest request : new ArrayList<MethodEntryRequest>(requestsByClass.values())) {
            try { manager.deleteEventRequest(request); } catch (Throwable ignored) {}
        }
        requestsByClass.clear();
        if (exitRequest != null) {
            try { manager.deleteEventRequest(exitRequest); } catch (Throwable ignored) {}
            exitRequest = null;
        }
        if (exceptionRequest != null) {
            try { manager.deleteEventRequest(exceptionRequest); } catch (Throwable ignored) {}
            exceptionRequest = null;
        }
    }

    private void safeDispose() {
        try {
            cleanupRequests();
            if (vm != null) {
                vm.dispose();
            }
        } catch (Throwable ignored) {
        }
    }

    private long longConfig(String key, long fallback) {
        String value = config.get(key);
        if (value == null || value.trim().isEmpty()) {
            return fallback;
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private void emit(String line) {
        System.out.println(line);
        System.out.flush();
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String b64(String value) {
        return Base64.getEncoder().encodeToString((value == null ? "" : value).getBytes(StandardCharsets.UTF_8));
    }

    private Rule findRuleById(String id) {
        for (Rule rule : rules) {
            if (rule.id.equals(id)) {
                return rule;
            }
        }
        return null;
    }

    private List<Object> argsToList(Object[] args, String[] types) {
        List<Object> list = new ArrayList<Object>();
        for (int i = 0; i < args.length; i++) {
            Map<String, Object> entry = new LinkedHashMap<String, Object>();
            entry.put("type", i < types.length ? types[i] : "unknown");
            entry.put("value", args[i]);
            list.add(entry);
        }
        return list;
    }

    private List<Object> argsToExpandedList(List<Value> rawValues, String[] types, int expandDepth, Set<Long> visited) {
        List<Object> list = new ArrayList<Object>();
        for (int i = 0; i < rawValues.size(); i++) {
            Map<String, Object> entry = new LinkedHashMap<String, Object>();
            entry.put("type", i < types.length ? types[i] : "unknown");
            entry.put("value", expandDepth > 0
                ? valueObjectExpanded(rawValues.get(i), expandDepth, visited)
                : valueObject(rawValues.get(i)));
            list.add(entry);
        }
        return list;
    }

    private static final class PendingObservation {
        final String ruleId;
        final String className;
        final String methodName;
        final List<String> parameterTypes;
        final Object[] args;
        final String[] argTypes;
        final List<Value> rawValues;
        final long entryTimeMs;
        final int hitsAfterEntry;
        final int expandDepth;

        PendingObservation(String ruleId, String className, String methodName,
                           List<String> parameterTypes, Object[] args, String[] argTypes,
                           List<Value> rawValues,
                           long entryTimeMs, int hitsAfterEntry, int expandDepth) {
            this.ruleId = ruleId;
            this.className = className;
            this.methodName = methodName;
            this.parameterTypes = parameterTypes;
            this.args = args;
            this.argTypes = argTypes;
            this.rawValues = rawValues;
            this.entryTimeMs = entryTimeMs;
            this.hitsAfterEntry = hitsAfterEntry;
            this.expandDepth = expandDepth;
        }
    }

    private static final class Rule {
        final String id;
        final String className;
        final String method;
        final List<String> parameterTypes;
        final String when;
        final boolean enabled;
        final int priority;
        final int maxHits;
        final boolean observe;
        final int expandDepth;
        final Object returns;
        final boolean hasReturns;
        final String throwType;
        final String throwMessage;
        final String scriptMvel;
        int hits;

        @SuppressWarnings("unchecked")
        private Rule(Map<String, Object> obj) {
            this.id = str(obj.get("id"));
            this.className = str(obj.get("className"));
            this.method = str(obj.get("method"));
            this.parameterTypes = new ArrayList<String>();
            Object pts = obj.get("parameterTypes");
            if (pts instanceof List) {
                for (Object item : (List<Object>) pts) {
                    this.parameterTypes.add(str(item));
                }
            }
            this.when = str(obj.get("when"));
            this.enabled = bool(obj.get("enabled"), true);
            this.priority = (int) asLong(obj.get("priority"), 0L);
            this.maxHits = (int) asLong(obj.get("maxHits"), 1L);
            this.observe = bool(obj.get("observe"), false);
            this.expandDepth = (int) asLong(obj.get("expandDepth"), 3L);
            this.hasReturns = obj.containsKey("returns");
            this.returns = this.hasReturns ? Json.parse(str(obj.get("returns"))) : null;
            Map<String, Object> throwsSpec = map(obj.get("throws"));
            this.throwType = throwsSpec == null ? "" : str(throwsSpec.get("className"));
            this.throwMessage = throwsSpec == null ? "" : str(throwsSpec.get("message"));
            Map<String, Object> scriptSpec = map(obj.get("script"));
            this.scriptMvel = scriptSpec == null ? "" : str(scriptSpec.get("mvel"));
        }

        @SuppressWarnings("unchecked")
        static Rule parse(String line) {
            int tab = line.indexOf('\t');
            if (tab < 0) {
                throw new IllegalArgumentException("Invalid rule config line.");
            }
            Object parsed = Json.parse(line.substring(tab + 1));
            if (!(parsed instanceof Map)) {
                throw new IllegalArgumentException("Rule config line must be a JSON object.");
            }
            return new Rule((Map<String, Object>) parsed);
        }

        Decision toDecision(Object[] args, String[] argTypes, String returnType) {
            if (!scriptMvel.isEmpty()) {
                MockScriptDecision decision = MockScriptEvaluator.evaluate(
                    new MockScriptSpec(scriptMvel),
                    id,
                    className,
                    method,
                    argTypes,
                    args,
                    returnType,
                    hits);
                if (decision.isContinue()) {
                    return Decision.continueOriginal();
                }
                if (decision.isThrow()) {
                    ThrowSpec spec = decision.getThrowSpec();
                    return new Decision("throw", spec.getClassName(), spec.getMessage());
                }
                return new Decision("return", returnType, decision.getValue());
            }
            if (!throwType.isEmpty()) {
                return new Decision("throw", throwType, throwMessage);
            }
            if (hasReturns) {
                return new Decision("return", returnType, returns);
            }
            return Decision.continueOriginal();
        }

        @SuppressWarnings("unchecked")
        private static Map<String, Object> map(Object value) {
            return value instanceof Map ? (Map<String, Object>) value : null;
        }

        private static String str(Object value) {
            return value == null ? "" : String.valueOf(value);
        }

        private static boolean bool(Object value, boolean fallback) {
            return value == null ? fallback : Boolean.parseBoolean(String.valueOf(value));
        }

        private static long asLong(Object value, long fallback) {
            if (value instanceof Number) {
                return ((Number) value).longValue();
            }
            if (value == null) {
                return fallback;
            }
            try {
                return Long.parseLong(String.valueOf(value).trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
    }

    private static final class Decision {
        final String action;
        final String type;
        final Object value;

        private Decision(String action, String type, Object value) {
            this.action = action;
            this.type = type;
            this.value = value;
        }

        static Decision continueOriginal() {
            return new Decision("continue", "", null);
        }
    }

    private static final class Json {
        private final String text;
        private int pos;

        private Json(String text) {
            this.text = text;
        }

        static Object parse(String text) {
            Json parser = new Json(text);
            parser.skipWhitespace();
            Object value = parser.readValue();
            parser.skipWhitespace();
            if (parser.pos < parser.text.length()) {
                throw new IllegalArgumentException("Trailing content in JSON at " + parser.pos);
            }
            return value;
        }

        static String stringify(Object value) {
            StringBuilder out = new StringBuilder();
            write(value, out);
            return out.toString();
        }

        @SuppressWarnings("unchecked")
        private static void write(Object value, StringBuilder out) {
            if (value == null) {
                out.append("null");
            } else if (value instanceof String || value instanceof Character) {
                writeString(String.valueOf(value), out);
            } else if (value instanceof Number || value instanceof Boolean) {
                out.append(String.valueOf(value));
            } else if (value instanceof Map) {
                out.append('{');
                boolean first = true;
                for (Map.Entry<Object, Object> entry : ((Map<Object, Object>) value).entrySet()) {
                    if (!first) {
                        out.append(',');
                    }
                    writeString(String.valueOf(entry.getKey()), out);
                    out.append(':');
                    write(entry.getValue(), out);
                    first = false;
                }
                out.append('}');
            } else if (value instanceof List) {
                out.append('[');
                boolean first = true;
                for (Object item : (List<Object>) value) {
                    if (!first) {
                        out.append(',');
                    }
                    write(item, out);
                    first = false;
                }
                out.append(']');
            } else {
                writeString(String.valueOf(value), out);
            }
        }

        private static void writeString(String value, StringBuilder out) {
            out.append('"');
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (c == '"' || c == '\\') {
                    out.append('\\').append(c);
                } else if (c == '\n') {
                    out.append("\\n");
                } else if (c == '\r') {
                    out.append("\\r");
                } else if (c == '\t') {
                    out.append("\\t");
                } else {
                    out.append(c);
                }
            }
            out.append('"');
        }

        private Object readValue() {
            skipWhitespace();
            char c = text.charAt(pos);
            if (c == '{') {
                return readObject();
            }
            if (c == '[') {
                return readArray();
            }
            if (c == '"') {
                return readString();
            }
            if (c == 't' || c == 'f') {
                return readBoolean();
            }
            if (c == 'n') {
                expectLiteral("null");
                return null;
            }
            return readNumber();
        }

        private Map<String, Object> readObject() {
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            pos++;
            skipWhitespace();
            if (text.charAt(pos) == '}') {
                pos++;
                return map;
            }
            while (true) {
                skipWhitespace();
                String key = readString();
                skipWhitespace();
                if (text.charAt(pos++) != ':') {
                    throw new IllegalArgumentException("Expected ':' in JSON object");
                }
                map.put(key, readValue());
                skipWhitespace();
                char c = text.charAt(pos++);
                if (c == '}') {
                    break;
                }
                if (c != ',') {
                    throw new IllegalArgumentException("Expected ',' or '}' in JSON object");
                }
            }
            return map;
        }

        private List<Object> readArray() {
            List<Object> list = new ArrayList<Object>();
            pos++;
            skipWhitespace();
            if (text.charAt(pos) == ']') {
                pos++;
                return list;
            }
            while (true) {
                list.add(readValue());
                skipWhitespace();
                char c = text.charAt(pos++);
                if (c == ']') {
                    break;
                }
                if (c != ',') {
                    throw new IllegalArgumentException("Expected ',' or ']' in JSON array");
                }
            }
            return list;
        }

        private String readString() {
            skipWhitespace();
            if (text.charAt(pos++) != '"') {
                throw new IllegalArgumentException("Expected string in JSON at " + (pos - 1));
            }
            StringBuilder sb = new StringBuilder();
            while (true) {
                char c = text.charAt(pos++);
                if (c == '"') {
                    break;
                }
                if (c != '\\') {
                    sb.append(c);
                    continue;
                }
                char escaped = text.charAt(pos++);
                if (escaped == '"') {
                    sb.append('"');
                } else if (escaped == '\\') {
                    sb.append('\\');
                } else if (escaped == '/') {
                    sb.append('/');
                } else if (escaped == 'b') {
                    sb.append('\b');
                } else if (escaped == 'f') {
                    sb.append('\f');
                } else if (escaped == 'n') {
                    sb.append('\n');
                } else if (escaped == 'r') {
                    sb.append('\r');
                } else if (escaped == 't') {
                    sb.append('\t');
                } else if (escaped == 'u') {
                    sb.append((char) Integer.parseInt(text.substring(pos, pos + 4), 16));
                    pos += 4;
                } else {
                    throw new IllegalArgumentException("Invalid JSON escape");
                }
            }
            return sb.toString();
        }

        private Boolean readBoolean() {
            if (text.startsWith("true", pos)) {
                pos += 4;
                return Boolean.TRUE;
            }
            if (text.startsWith("false", pos)) {
                pos += 5;
                return Boolean.FALSE;
            }
            throw new IllegalArgumentException("Invalid JSON literal at " + pos);
        }

        private Object readNumber() {
            int start = pos;
            while (pos < text.length() && "+-0123456789.eE".indexOf(text.charAt(pos)) >= 0) {
                pos++;
            }
            String number = text.substring(start, pos);
            if (number.indexOf('.') >= 0 || number.indexOf('e') >= 0 || number.indexOf('E') >= 0) {
                return Double.valueOf(number);
            }
            return Long.valueOf(number);
        }

        private void expectLiteral(String token) {
            if (!text.startsWith(token, pos)) {
                throw new IllegalArgumentException("Expected '" + token + "' in JSON at " + pos);
            }
            pos += token.length();
        }

        private void skipWhitespace() {
            while (pos < text.length()) {
                char c = text.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                    pos++;
                } else {
                    break;
                }
            }
        }
    }
}
`;
