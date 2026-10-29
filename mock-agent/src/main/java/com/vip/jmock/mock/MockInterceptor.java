package com.vip.jmock.mock;

import net.bytebuddy.asm.Advice;
import net.bytebuddy.implementation.bytecode.assign.Assigner;

import java.util.ArrayList;
import java.util.List;

public final class MockInterceptor {
    private MockInterceptor() {
    }

    @Advice.OnMethodEnter(skipOn = Advice.OnNonDefaultValue.class)
    public static Object enter(
            @Advice.Origin("#t") String className,
            @Advice.Origin("#m") String methodName,
            @Advice.Origin("#d") String descriptor,
            @Advice.AllArguments Object[] args,
            @Advice.Origin Class<?> type,
            @Advice.This Object instance) {
        return JmMockAgent.runtime().decide(
                className,
                methodName,
                parameterTypes(descriptor),
                args,
                returnType(descriptor, type.getClassLoader()),
                type.getClassLoader(),
                instance);
    }

    @Advice.OnMethodExit
    public static void exit(
            @Advice.Enter Object enter,
            @Advice.Return(readOnly = false, typing = Assigner.Typing.DYNAMIC) Object returned) throws Throwable {
        if (enter == null) {
            return;
        }
        MockDecision decision = (MockDecision) enter;
        if (decision.getThrowable() != null) {
            throw decision.getThrowable();
        }
        returned = decision.getReturnValue();
    }

    public static String[] parameterTypes(String descriptor) {
        List<String> types = new ArrayList<String>();
        int index = 1;
        while (descriptor.charAt(index) != ')') {
            ParsedType parsed = parseType(descriptor, index);
            types.add(parsed.name);
            index = parsed.nextIndex;
        }
        return types.toArray(new String[types.size()]);
    }

    public static Class<?> returnType(String descriptor, ClassLoader classLoader) {
        ParsedType parsed = parseType(descriptor, descriptor.indexOf(')') + 1);
        return resolveType(parsed.name, classLoader);
    }

    private static ParsedType parseType(String descriptor, int start) {
        int arrayDepth = 0;
        int index = start;
        while (descriptor.charAt(index) == '[') {
            arrayDepth++;
            index++;
        }

        char type = descriptor.charAt(index);
        String name;
        int nextIndex = index + 1;
        if (type == 'L') {
            int end = descriptor.indexOf(';', index);
            name = descriptor.substring(index + 1, end).replace('/', '.');
            nextIndex = end + 1;
        } else {
            name = primitiveName(type);
        }

        if (arrayDepth > 0) {
            StringBuilder builder = new StringBuilder();
            for (int i = 0; i < arrayDepth; i++) {
                builder.append('[');
            }
            builder.append(arrayComponentDescriptor(name));
            name = builder.toString();
        }
        return new ParsedType(name, nextIndex);
    }

    private static String primitiveName(char descriptor) {
        switch (descriptor) {
            case 'Z':
                return "boolean";
            case 'B':
                return "byte";
            case 'C':
                return "char";
            case 'S':
                return "short";
            case 'I':
                return "int";
            case 'J':
                return "long";
            case 'F':
                return "float";
            case 'D':
                return "double";
            case 'V':
                return "void";
            default:
                throw new IllegalArgumentException("Unsupported JVM descriptor: " + descriptor);
        }
    }

    private static Class<?> resolveType(String name, ClassLoader classLoader) {
        if ("boolean".equals(name)) {
            return Boolean.TYPE;
        }
        if ("byte".equals(name)) {
            return Byte.TYPE;
        }
        if ("char".equals(name)) {
            return Character.TYPE;
        }
        if ("short".equals(name)) {
            return Short.TYPE;
        }
        if ("int".equals(name)) {
            return Integer.TYPE;
        }
        if ("long".equals(name)) {
            return Long.TYPE;
        }
        if ("float".equals(name)) {
            return Float.TYPE;
        }
        if ("double".equals(name)) {
            return Double.TYPE;
        }
        if ("void".equals(name)) {
            return Void.TYPE;
        }
        try {
            return Class.forName(name, false, classLoader == null ? ClassLoader.getSystemClassLoader() : classLoader);
        } catch (ClassNotFoundException e) {
            throw new IllegalArgumentException("Failed to resolve return type " + name, e);
        }
    }

    private static String arrayComponentDescriptor(String name) {
        if ("boolean".equals(name)) {
            return "Z";
        }
        if ("byte".equals(name)) {
            return "B";
        }
        if ("char".equals(name)) {
            return "C";
        }
        if ("short".equals(name)) {
            return "S";
        }
        if ("int".equals(name)) {
            return "I";
        }
        if ("long".equals(name)) {
            return "J";
        }
        if ("float".equals(name)) {
            return "F";
        }
        if ("double".equals(name)) {
            return "D";
        }
        return "L" + name + ";";
    }

    private static final class ParsedType {
        final String name;
        final int nextIndex;

        ParsedType(String name, int nextIndex) {
            this.name = name;
            this.nextIndex = nextIndex;
        }
    }
}
