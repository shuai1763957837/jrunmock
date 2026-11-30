package io.jrunmock;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Serialization bridge for cross-JVM invoke. Tries fastjson 1.x (common on app classpath),
 * falls back to Jackson (bundled with the agent).
 */
public final class JsonBridge {
    private static final String FASTJSON_CLASS = "com.alibaba.fastjson.JSON";
    private static final String FASTJSON_PARSE = "parseObject";
    private static final String FASTJSON_TOJSON = "toJSONString";

    private static final ObjectMapper JACKSON = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private static volatile Boolean fastjsonAvailable;
    private static volatile Class<?> fastjsonClass;
    private static volatile Method toJSONStringMethod;
    private static volatile Method parseObjectMethod;
    private static volatile Method parseObjectWithTypeMethod;

    private JsonBridge() {
    }

    public static Object toJson(Object value, ClassLoader classLoader) {
        if (value == null) {
            return null;
        }
        // Scalar values are already JSON-safe — skip the round-trip through Map.
        if (value instanceof Boolean || value instanceof Number || value instanceof String) {
            return value;
        }
        String json = toJSONString(value);
        return parseJson(json, Map.class, classLoader);
    }

    @SuppressWarnings("unchecked")
    public static <T> T fromJson(Object raw, String typeName, ClassLoader classLoader) {
        if (raw == null) {
            return null;
        }
        // If raw is already an instance of the target type, return as-is.
        // This avoids double-parsing: when the caller (e.g. /invoke deserializeArgs)
        // passes a deserialized JSON value that is already the correct Java type.
        try {
            Class<?> targetClass = Class.forName(typeName, false, classLoader != null ? classLoader : ClassLoader.getSystemClassLoader());
            if (targetClass.isInstance(raw)) {
                return (T) raw;
            }
        } catch (ClassNotFoundException ignored) {
        }
        if (raw instanceof String) {
            return (T) parseJson((String) raw, typeName, classLoader);
        }
        String json = toJSONString(raw);
        return (T) parseJson(json, typeName, classLoader);
    }

    /**
     * Type-aware deserialization preserving generic type information (e.g. {@code List<Long>},
     * {@code Map<Long, SomePojo>}). Falls back to erased-type deserialization on failure.
     */
    @SuppressWarnings("unchecked")
    public static <T> T fromJson(Object raw, Type type, ClassLoader classLoader) {
        if (raw == null) {
            return null;
        }
        // Fast-path: if raw is already an instance of the erased type, return as-is
        Class<?> erased = erasedClass(type, classLoader);
        if (erased != null && erased.isInstance(raw)) {
            return (T) raw;
        }
        String json = raw instanceof String ? (String) raw : toJSONString(raw);
        return (T) parseJsonWithType(json, type, classLoader);
    }

    public static byte[] toBytes(Object value) {
        return toJSONString(value).getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Serialize a value to a JSON string using the same serializer as {@link #toBytes}
     * (fastjson when available, else Jackson). Used by saturn-direct mode to turn an
     * intercepted business object into the JSON payload a Saturn msg job consumes.
     */
    public static String toJsonString(Object value) {
        return toJSONString(value);
    }

    @SuppressWarnings("unchecked")
    public static <T> T parseJson(String json, Class<T> type, ClassLoader classLoader) {
        if (tryFastjson()) {
            try {
                Class<?> targetClass = Class.forName(type.getName(), false, classLoader != null ? classLoader : ClassLoader.getSystemClassLoader());
                Object result = parseObjectMethod.invoke(fastjsonClass, json, targetClass);
                return (T) result;
            } catch (Exception ignored) {
            }
        }
        return jacksonParse(json, type, classLoader);
    }

    private static Object parseJson(String json, String typeName, ClassLoader classLoader) {
        if (tryFastjson()) {
            try {
                Class<?> targetClass = Class.forName(typeName, false, classLoader != null ? classLoader : ClassLoader.getSystemClassLoader());
                return parseObjectMethod.invoke(fastjsonClass, json, targetClass);
            } catch (Exception ignored) {
            }
        }
        return jacksonParse(json, typeName, classLoader);
    }

    private static String toJSONString(Object value) {
        if (tryFastjson()) {
            try {
                return (String) toJSONStringMethod.invoke(fastjsonClass, value);
            } catch (Exception ignored) {
            }
        }
        return jacksonSerialize(value);
    }

    @SuppressWarnings("unchecked")
    private static <T> T jacksonParse(String json, Class<T> type, ClassLoader classLoader) {
        try {
            Class<?> targetClass = Class.forName(type.getName(), false, classLoader != null ? classLoader : ClassLoader.getSystemClassLoader());
            JavaType javaType = JACKSON.getTypeFactory().constructType(targetClass);
            return (T) JACKSON.readValue(json, javaType);
        } catch (Exception e) {
            throw new IllegalStateException("Jackson parse failed for " + type.getName() + ": " + e.getMessage(), e);
        }
    }

    private static Object jacksonParse(String json, String typeName, ClassLoader classLoader) {
        try {
            Class<?> targetClass = Class.forName(typeName, false, classLoader != null ? classLoader : ClassLoader.getSystemClassLoader());
            JavaType javaType = JACKSON.getTypeFactory().constructType(targetClass);
            return JACKSON.readValue(json, javaType);
        } catch (Exception e) {
            throw new IllegalStateException("Jackson parse failed for " + typeName + ": " + e.getMessage(), e);
        }
    }

    private static String jacksonSerialize(Object value) {
        try {
            return JACKSON.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("Jackson serialize failed: " + e.getMessage(), e);
        }
    }

    // ── Generic-type-aware deserialization ─────────────────────────────

    private static Object parseJsonWithType(String json, Type type, ClassLoader classLoader) {
        // Try fastjson with Type (parseObject(String, Type))
        if (tryFastjson() && parseObjectWithTypeMethod != null) {
            try {
                return parseObjectWithTypeMethod.invoke(fastjsonClass, json, type);
            } catch (Exception ignored) {
            }
        }
        // Jackson with full generic type
        try {
            JavaType javaType = JACKSON.getTypeFactory().constructType(type);
            return JACKSON.readValue(json, javaType);
        } catch (Exception e) {
            // Fallback: try erased type
            Class<?> erased = erasedClass(type, classLoader);
            if (erased != null) {
                try {
                    JavaType erasedJavaType = JACKSON.getTypeFactory().constructType(erased);
                    Object result = JACKSON.readValue(json, erasedJavaType);
                    JrunmockAgent.debug("generic-type deserialization failed for " + type.getTypeName()
                            + ", fell back to erased type " + erased.getName() + ": " + e.getMessage());
                    return result;
                } catch (Exception e2) {
                    throw new IllegalStateException("Jackson parse failed for " + type.getTypeName()
                            + " (erased fallback also failed): " + e2.getMessage(), e2);
                }
            }
            throw new IllegalStateException("Jackson parse failed for " + type.getTypeName() + ": " + e.getMessage(), e);
        }
    }

    private static Class<?> erasedClass(Type type, ClassLoader classLoader) {
        if (type instanceof Class) {
            return (Class<?>) type;
        }
        if (type instanceof ParameterizedType) {
            Type rawType = ((ParameterizedType) type).getRawType();
            if (rawType instanceof Class) {
                return (Class<?>) rawType;
            }
        }
        // Fallback: try to parse the type name
        String typeName = type.getTypeName();
        // Strip generic parameters: "java.util.List<java.lang.Long>" → "java.util.List"
        int lt = typeName.indexOf('<');
        String erasedName = lt > 0 ? typeName.substring(0, lt) : typeName;
        try {
            return Class.forName(erasedName, false, classLoader != null ? classLoader : ClassLoader.getSystemClassLoader());
        } catch (ClassNotFoundException e) {
            return null;
        }
    }

    private static boolean tryFastjson() {
        if (fastjsonAvailable != null) {
            return fastjsonAvailable;
        }
        // Try multiple ClassLoaders to find fastjson — it's typically on the
        // application's classpath, not the agent's.
        ClassLoader[] classLoaders = new ClassLoader[]{
                Thread.currentThread().getContextClassLoader(),
                JsonBridge.class.getClassLoader(),
                ClassLoader.getSystemClassLoader()
        };
        for (ClassLoader cl : classLoaders) {
            if (cl == null) continue;
            try {
                Class<?> cls = Class.forName(FASTJSON_CLASS, false, cl);
                Method toStr = cls.getMethod(FASTJSON_TOJSON, Object.class);
                Method parse = cls.getMethod(FASTJSON_PARSE, String.class, Class.class);
                fastjsonClass = cls;
                toJSONStringMethod = toStr;
                parseObjectMethod = parse;
                // Discover parseObject(String, java.lang.reflect.Type) for generic deserialization
                try {
                    parseObjectWithTypeMethod = cls.getMethod(FASTJSON_PARSE, String.class, Type.class);
                } catch (NoSuchMethodException ignored) {
                    parseObjectWithTypeMethod = null;
                }
                fastjsonAvailable = true;
                return true;
            } catch (Exception ignored) {
            }
        }
        fastjsonAvailable = false;
        return false;
    }

}
