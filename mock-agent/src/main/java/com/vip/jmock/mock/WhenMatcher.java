package com.vip.jmock.mock;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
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
        Matcher instanceMatcher = INSTANCE_EXPRESSION.matcher(expression.trim());
        if (instanceMatcher.matches() && literal(instanceMatcher.group(2)).valid) {
            return true;
        }
        Matcher matcher = EXPRESSION.matcher(expression.trim());
        return matcher.matches() && literal(matcher.group(2)).valid;
    }

    public static boolean matches(String expression, Object[] args) {
        return matches(expression, args, null);
    }

    public static boolean matches(String expression, Object[] args, Object instance) {
        if (isDefaultTrue(expression)) {
            return true;
        }

        // Try instance.field == value pattern
        Matcher instanceMatcher = INSTANCE_EXPRESSION.matcher(expression.trim());
        if (instanceMatcher.matches()) {
            if (instance == null) return false;
            String fieldName = instanceMatcher.group(1);
            Literal literal = literal(instanceMatcher.group(2));
            if (!literal.valid) return false;
            Object fieldValue = readField(instance, fieldName);
            if (literal.value == null) return fieldValue == null;
            if (fieldValue == null) return false;
            if (literal.value instanceof Number && fieldValue instanceof Number) {
                return Double.compare(((Number) literal.value).doubleValue(), ((Number) fieldValue).doubleValue()) == 0;
            }
            return String.valueOf(literal.value).equals(String.valueOf(fieldValue));
        }

        // Original args[N] == value pattern
        Matcher matcher = EXPRESSION.matcher(expression.trim());
        if (!matcher.matches()) {
            return false;
        }
        int index = Integer.parseInt(matcher.group(1));
        if (index < 0 || index >= args.length) {
            return false;
        }
        Literal literal = literal(matcher.group(2));
        if (!literal.valid) {
            return false;
        }
        Object actual = args[index];
        if (literal.value == null) {
            return actual == null;
        }
        if (actual == null) {
            return false;
        }
        if (literal.value instanceof Number && actual instanceof Number) {
            return Double.compare(((Number) literal.value).doubleValue(), ((Number) actual).doubleValue()) == 0;
        }
        return String.valueOf(literal.value).equals(String.valueOf(actual));
    }

    private static boolean isDefaultTrue(String expression) {
        return expression == null || expression.trim().isEmpty() || "true".equalsIgnoreCase(expression.trim());
    }

    private static Object readField(Object instance, String fieldName) {
        try {
            // Try getter first
            String getter = "get" + Character.toUpperCase(fieldName.charAt(0)) + fieldName.substring(1);
            Method getterMethod = instance.getClass().getMethod(getter);
            return getterMethod.invoke(instance);
        } catch (NoSuchMethodException ignored) {
            // Fall through to field access
        } catch (Exception e) {
            return null;
        }
        try {
            Field field = instance.getClass().getDeclaredField(fieldName);
            field.setAccessible(true);
            return field.get(instance);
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

    private static final class Literal {
        final boolean valid;
        final Object value;

        Literal(boolean valid, Object value) {
            this.valid = valid;
            this.value = value;
        }
    }
}
