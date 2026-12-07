package io.jrunmock;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class WhenMatcher {
    private static final Pattern EXPRESSION = Pattern.compile("^args\\[(\\d+)]\\s*==\\s*(.+)$");
    private static final Pattern INSTANCE_EXPRESSION = Pattern.compile("^instance\\.([\\w]+)\\s*==\\s*(.+)$");

    private WhenMatcher() {
    }

    public static boolean isSupported(String expression) {
        if (isDefaultTrue(expression)) {
            return true;
        }
        return parse(expression.trim()) != null;
    }

    public static boolean isSupported(String when, List<String> whenAll, List<String> whenAny) {
        if (!isSupported(when)) {
            return false;
        }
        if (whenAll != null) {
            for (String expr : whenAll) {
                if (!isSupported(expr)) {
                    return false;
                }
            }
        }
        if (whenAny != null) {
            for (String expr : whenAny) {
                if (!isSupported(expr)) {
                    return false;
                }
            }
        }
        return true;
    }

    public static boolean matches(String expression, Object[] args) {
        return matches(expression, args, null);
    }

    public static boolean matches(String expression, Object[] args, Object instance) {
        if (isDefaultTrue(expression)) {
            return true;
        }
        Node node = parse(expression.trim());
        if (node == null) {
            return false;
        }
        return node.eval(args, instance);
    }

    public static boolean matches(MockRule rule, Object[] args, Object instance) {
        if (rule == null) {
            return false;
        }
        if (!matches(rule.getWhen(), args, instance)) {
            return false;
        }
        List<String> whenAll = rule.getWhenAll();
        if (whenAll != null) {
            for (String expr : whenAll) {
                if (!matches(expr, args, instance)) {
                    return false;
                }
            }
        }
        List<String> whenAny = rule.getWhenAny();
        if (whenAny != null && !whenAny.isEmpty()) {
            boolean any = false;
            for (String expr : whenAny) {
                if (matches(expr, args, instance)) {
                    any = true;
                    break;
                }
            }
            if (!any) {
                return false;
            }
        }
        return true;
    }

    private static boolean isDefaultTrue(String expression) {
        return expression == null || expression.trim().isEmpty() || "true".equalsIgnoreCase(expression.trim());
    }

    private static boolean isAtomic(String expression) {
        if (isDefaultTrue(expression)) {
            return true;
        }
        Matcher instanceMatcher = INSTANCE_EXPRESSION.matcher(expression.trim());
        if (instanceMatcher.matches() && literal(instanceMatcher.group(2)).valid) {
            return true;
        }
        Matcher matcher = EXPRESSION.matcher(expression.trim());
        return matcher.matches() && literal(matcher.group(2)).valid;
    }

    private static boolean matchAtomic(String expression, Object[] args, Object instance) {
        if (isDefaultTrue(expression)) {
            return true;
        }

        Matcher instanceMatcher = INSTANCE_EXPRESSION.matcher(expression.trim());
        if (instanceMatcher.matches()) {
            if (instance == null) {
                return false;
            }
            String fieldName = instanceMatcher.group(1);
            Literal lit = literal(instanceMatcher.group(2));
            if (!lit.valid) {
                return false;
            }
            Object fieldValue = readField(instance, fieldName);
            return valuesEqual(lit, fieldValue);
        }

        Matcher matcher = EXPRESSION.matcher(expression.trim());
        if (!matcher.matches()) {
            return false;
        }
        int index = Integer.parseInt(matcher.group(1));
        if (args == null || index < 0 || index >= args.length) {
            return false;
        }
        Literal lit = literal(matcher.group(2));
        if (!lit.valid) {
            return false;
        }
        return valuesEqual(lit, args[index]);
    }

    private static boolean valuesEqual(Literal lit, Object actual) {
        if (lit.value == null) {
            return actual == null;
        }
        if (actual == null) {
            return false;
        }
        if (lit.value instanceof Number && actual instanceof Number) {
            return Double.compare(((Number) lit.value).doubleValue(), ((Number) actual).doubleValue()) == 0;
        }
        return String.valueOf(lit.value).equals(String.valueOf(actual));
    }

    private static final Object NO_ACCESSOR = new Object();

    private static Object readField(Object instance, String fieldName) {
        if (fieldName == null || fieldName.isEmpty()) {
            return null;
        }
        String suffix = Character.toUpperCase(fieldName.charAt(0)) + fieldName.substring(1);
        Object viaGetter = invokeNoArg(instance, "get" + suffix);
        if (viaGetter != NO_ACCESSOR) {
            return viaGetter;
        }
        viaGetter = invokeNoArg(instance, "is" + suffix);
        if (viaGetter != NO_ACCESSOR) {
            return viaGetter;
        }
        for (Class<?> type = instance.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(fieldName);
                field.setAccessible(true);
                return field.get(instance);
            } catch (NoSuchFieldException ignored) {
                // keep walking; the field may be declared on a superclass
            } catch (Exception e) {
                return null;
            }
        }
        return null;
    }

    private static Object invokeNoArg(Object instance, String name) {
        try {
            Method method = instance.getClass().getMethod(name);
            return method.invoke(instance);
        } catch (NoSuchMethodException ignored) {
            return NO_ACCESSOR;
        } catch (Exception e) {
            return null;
        }
    }

    private static Literal literal(String raw) {
        String value = raw.trim();
        if ("null".equals(value)) {
            return new Literal(true, null);
        }
        if ("true".equalsIgnoreCase(value)) {
            return new Literal(true, Boolean.TRUE);
        }
        if ("false".equalsIgnoreCase(value)) {
            return new Literal(true, Boolean.FALSE);
        }
        if ((value.startsWith("\"") && value.endsWith("\"")) || (value.startsWith("'") && value.endsWith("'"))) {
            return new Literal(true, value.substring(1, value.length() - 1));
        }
        try {
            if (value.indexOf('.') >= 0) {
                return new Literal(true, Double.valueOf(value));
            }
            return new Literal(true, Long.valueOf(value));
        } catch (NumberFormatException ignored) {
            return new Literal(false, null);
        }
    }

    private static Node parse(String expression) {
        try {
            Parser parser = new Parser(expression);
            Node node = parser.parseOr();
            parser.skipWs();
            if (!parser.done() || node == null) {
                return null;
            }
            return node;
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static final class Parser {
        private final String text;
        private int index;

        private Parser(String text) {
            this.text = text;
        }

        private Node parseOr() {
            Node left = parseAnd();
            if (left == null) {
                return null;
            }
            while (match("||")) {
                Node right = parseAnd();
                if (right == null) {
                    return null;
                }
                left = Node.or(left, right);
            }
            return left;
        }

        private Node parseAnd() {
            Node left = parsePrimary();
            if (left == null) {
                return null;
            }
            while (match("&&")) {
                Node right = parsePrimary();
                if (right == null) {
                    return null;
                }
                left = Node.and(left, right);
            }
            return left;
        }

        private Node parsePrimary() {
            skipWs();
            if (done()) {
                return null;
            }
            if (text.charAt(index) == '(') {
                index++;
                Node inner = parseOr();
                skipWs();
                if (done() || text.charAt(index) != ')') {
                    return null;
                }
                index++;
                return inner;
            }
            String atom = takeAtom();
            if (atom == null || !isAtomic(atom)) {
                return null;
            }
            return Node.atom(atom);
        }

        private String takeAtom() {
            skipWs();
            int start = index;
            boolean inSingle = false;
            boolean inDouble = false;
            while (index < text.length()) {
                char c = text.charAt(index);
                if (inSingle) {
                    if (c == '\'') {
                        inSingle = false;
                    }
                    index++;
                    continue;
                }
                if (inDouble) {
                    if (c == '"') {
                        inDouble = false;
                    }
                    index++;
                    continue;
                }
                if (c == '\'') {
                    inSingle = true;
                    index++;
                    continue;
                }
                if (c == '"') {
                    inDouble = true;
                    index++;
                    continue;
                }
                if (c == '(' || c == ')') {
                    break;
                }
                if (startsWithOperator("&&") || startsWithOperator("||")) {
                    break;
                }
                index++;
            }
            if (index == start) {
                return null;
            }
            return text.substring(start, index).trim();
        }

        private boolean match(String operator) {
            skipWs();
            if (startsWithOperator(operator)) {
                index += operator.length();
                return true;
            }
            return false;
        }

        private boolean startsWithOperator(String operator) {
            return text.startsWith(operator, index);
        }

        private void skipWs() {
            while (index < text.length() && Character.isWhitespace(text.charAt(index))) {
                index++;
            }
        }

        private boolean done() {
            return index >= text.length();
        }
    }

    private static final class Node {
        private enum Kind { ATOM, AND, OR }

        private final Kind kind;
        private final String atom;
        private final Node left;
        private final Node right;

        private Node(Kind kind, String atom, Node left, Node right) {
            this.kind = kind;
            this.atom = atom;
            this.left = left;
            this.right = right;
        }

        private static Node atom(String atom) {
            return new Node(Kind.ATOM, atom, null, null);
        }

        private static Node and(Node left, Node right) {
            return new Node(Kind.AND, null, left, right);
        }

        private static Node or(Node left, Node right) {
            return new Node(Kind.OR, null, left, right);
        }

        private boolean eval(Object[] args, Object instance) {
            if (kind == Kind.ATOM) {
                return matchAtomic(atom, args, instance);
            }
            if (kind == Kind.AND) {
                return left.eval(args, instance) && right.eval(args, instance);
            }
            return left.eval(args, instance) || right.eval(args, instance);
        }
    }

    private static final class Literal {
        final boolean valid;
        final Object value;

        Literal(boolean valid, Object value) {
            this.valid = valid;
            this.value = value;
        }
    }
}
