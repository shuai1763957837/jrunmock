package com.vip.jmock.mock;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;

/**
 * Parses a generic type signature string (e.g. {@code java.util.Map<java.lang.Long,
 * com.example.SomePojo>}) into a {@link java.lang.reflect.Type}.
 *
 * <p>When the signature contains no generic parameters, the result is a plain {@link Class}.
 * When generics are present, the result is a {@link ParameterizedType} whose raw type and
 * actual type arguments are resolved via {@link Class#forName} (recursively for nested generics).
 */
public final class GenericTypeParser {

    private GenericTypeParser() {
    }

    /**
     * Returns {@code true} if the given type signature contains generic parameters
     * (i.e. contains {@code '<'}).
     */
    public static boolean isGeneric(String typeSignature) {
        return typeSignature != null && typeSignature.indexOf('<') >= 0;
    }

    /**
     * Parse a type signature string into a {@link Type}.
     *
     * @param typeSignature the fully-qualified type signature, e.g.
     *                      {@code "java.util.Map<java.lang.Long, com.example.Pojo>"}
     * @param classLoader   the class loader to use for loading classes
     * @return the resolved {@link Type}, or {@code null} if any class in the signature
     *         could not be found
     */
    public static Type parse(String typeSignature, ClassLoader classLoader) {
        if (typeSignature == null || typeSignature.trim().isEmpty()) {
            return null;
        }
        String trimmed = typeSignature.trim();
        if (!isGeneric(trimmed)) {
            return loadClass(trimmed, classLoader);
        }
        return parseParameterized(trimmed, classLoader);
    }

    // ── internal ────────────────────────────────────────────────────────

    private static Class<?> loadClass(String name, ClassLoader classLoader) {
        try {
            ClassLoader effective = classLoader != null ? classLoader : ClassLoader.getSystemClassLoader();
            return Class.forName(name, false, effective);
        } catch (ClassNotFoundException e) {
            return null;
        }
    }

    private static ParameterizedType parseParameterized(String signature, ClassLoader classLoader) {
        int lt = signature.indexOf('<');
        String rawTypeName = signature.substring(0, lt).trim();
        // Type arguments between outermost < and >
        String argsBlock = substringBetweenOuterAngleBrackets(signature, lt);
        List<String> argSignatures = splitTypeArguments(argsBlock);
        List<Type> argTypes = new ArrayList<Type>(argSignatures.size());
        for (String argSig : argSignatures) {
            Type arg = parse(argSig, classLoader);
            if (arg == null) {
                return null;
            }
            argTypes.add(arg);
        }
        Class<?> rawType = loadClass(rawTypeName, classLoader);
        if (rawType == null) {
            return null;
        }
        return createParameterizedType(rawType, argTypes.toArray(new Type[0]));
    }

    /**
     * Extract the text between the outermost {@code <} and {@code >}, handling nesting.
     */
    static String substringBetweenOuterAngleBrackets(String input, int ltIndex) {
        int depth = 1;
        int pos = ltIndex + 1;
        while (pos < input.length() && depth > 0) {
            char ch = input.charAt(pos);
            if (ch == '<') {
                depth++;
            } else if (ch == '>') {
                depth--;
            }
            if (depth > 0) {
                pos++;
            }
        }
        return input.substring(ltIndex + 1, pos).trim();
    }

    /**
     * Split comma-separated type arguments at depth 0 (not inside nested {@code <>}).
     */
    static List<String> splitTypeArguments(String argsBlock) {
        List<String> args = new ArrayList<String>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < argsBlock.length(); i++) {
            char ch = argsBlock.charAt(i);
            if (ch == '<') {
                depth++;
            } else if (ch == '>') {
                depth--;
            } else if (ch == ',' && depth == 0) {
                args.add(argsBlock.substring(start, i).trim());
                start = i + 1;
            }
        }
        String last = argsBlock.substring(start).trim();
        if (!last.isEmpty()) {
            args.add(last);
        }
        return args;
    }

    private static ParameterizedType createParameterizedType(Class<?> rawType, Type[] actualTypeArguments) {
        return new ParameterizedType() {
            @Override
            public Type[] getActualTypeArguments() {
                return actualTypeArguments;
            }

            @Override
            public Type getRawType() {
                return rawType;
            }

            @Override
            public Type getOwnerType() {
                return null;
            }

            @Override
            public String getTypeName() {
                StringBuilder sb = new StringBuilder(rawType.getName());
                sb.append('<');
                for (int i = 0; i < actualTypeArguments.length; i++) {
                    if (i > 0) {
                        sb.append(", ");
                    }
                    sb.append(actualTypeArguments[i].getTypeName());
                }
                sb.append('>');
                return sb.toString();
            }

            @Override
            public String toString() {
                return getTypeName();
            }
        };
    }
}
