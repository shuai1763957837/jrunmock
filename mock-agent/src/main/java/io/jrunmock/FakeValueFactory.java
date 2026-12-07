package io.jrunmock;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * mockReply 纯 JSON 返回模式的替身工厂：按目标类型把 JSON 值造成真实对象，且成员不执行原逻辑。
 * <ul>
 *   <li>普通类：{@code Unsafe.allocateInstance} 分配后逐字段填充，不走无参构造、不触发 {@code @PostConstruct}；</li>
 *   <li>接口 / 抽象类：JDK 动态代理，方法返回按返回类型二次造值（void 直接忽略）；</li>
 *   <li>String / 包装类型 / 枚举 / 日期：按文本转换。</li>
 * </ul>
 */
final class FakeValueFactory {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Map<Class<?>, Map<String, Object>> BEAN_CACHE =
            new ConcurrentHashMap<Class<?>, Map<String, Object>>();
    private static final Map<String, Object> PROXIES = new ConcurrentHashMap<String, Object>();

    private FakeValueFactory() {
    }

    /** 每次 invoke 开始时清空，保证同一轮里 JSON 固定、线程安全。 */
    static void reset() {
        BEAN_CACHE.clear();
        PROXIES.clear();
    }

    /**
     * 按目标类型造值；JSON 为 {@code null} 时返回类型默认值。
     *
     * @param type        目标类型（含泛型）
     * @param json        mockReply 给出的 JSON 文本
     * @param classLoader 应用 ClassLoader
     */
    static Object convert(Type type, String json, ClassLoader classLoader) throws Exception {
        Class<?> raw = rawClass(type);
        if (json == null) {
            return primitiveDefault(raw);
        }
        String text = json.trim();
        if (text.startsWith("{")) {
            return bean(raw, MAPPER.readValue(text, Map.class), classLoader);
        }
        if (text.startsWith("[")) {
            return collection(type, raw, MAPPER.readValue(text, List.class), classLoader);
        }
        return scalar(raw, unwrapString(text));
    }

    /** 按类名造值（规则里写的是 className 字符串时用）。 */
    static Object convert(String className, String json, String method, ClassLoader classLoader) throws Exception {
        Class<?> raw = Class.forName(className, false, classLoader);
        return convert(raw, json, classLoader);
    }

    private static Object bean(Class<?> raw, Object tree, ClassLoader classLoader) throws Exception {
        if (raw == null || Object.class.equals(raw) || Map.class.equals(raw)) {
            return tree;
        }
        if (Map.class.isAssignableFrom(raw)) {
            Map<Object, Object> map = new LinkedHashMap<Object, Object>();
            if (tree instanceof Map) {
                map.putAll((Map<?, ?>) tree);
            }
            return map;
        }
        if (!(tree instanceof Map)) {
            return scalar(raw, String.valueOf(tree));
        }
        Map<?, ?> fields = (Map<?, ?>) tree;
        String key = MAPPER.writeValueAsString(fields);
        Map<String, Object> cached = BEAN_CACHE.get(raw);
        if (cached != null) {
            Object hit = cached.get(key);
            if (hit != null) {
                return hit;
            }
        }
        Object instance;
        if (raw.isInterface() || Modifier.isAbstract(raw.getModifiers())) {
            instance = proxy(raw, fields);
        } else {
            instance = allocate(raw);
            for (Field field : allFields(raw)) {
                if (!fields.containsKey(field.getName())) {
                    continue;
                }
                field.setAccessible(true);
                field.set(instance, convert(field.getGenericType(), MAPPER.writeValueAsString(fields.get(field.getName())),
                        classLoader));
            }
        }
        return remember(raw, key, instance);
    }

    private static Object remember(Class<?> raw, String key, Object instance) {
        Map<String, Object> cached = BEAN_CACHE.get(raw);
        if (cached == null) {
            Map<String, Object> created = new ConcurrentHashMap<String, Object>();
            created.put(key, instance);
            Map<String, Object> raced = BEAN_CACHE.putIfAbsent(raw, created);
            if (raced == null) {
                return instance;
            }
            cached = raced;
        }
        Object previous = cached.putIfAbsent(key, instance);
        return previous == null ? instance : previous;
    }

    private static Object collection(Type type, Class<?> raw, Object tree, ClassLoader classLoader) throws Exception {
        List<Object> list = new ArrayList<Object>();
        Type elementType = raw != null && raw.isArray() ? raw.getComponentType() : typeArgument(type);
        if (tree instanceof List) {
            for (Object element : (List<?>) tree) {
                list.add(convert(elementType, MAPPER.writeValueAsString(element), classLoader));
            }
        }
        if (raw != null && raw.isArray()) {
            Object array = Array.newInstance(raw.getComponentType(), list.size());
            for (int index = 0; index < list.size(); index++) {
                Array.set(array, index, list.get(index));
            }
            return array;
        }
        return list;
    }

    @SuppressWarnings("unchecked")
    private static Object proxy(final Class<?> raw, final Map<?, ?> attributes) {
        String key = raw.getName() + MAPPER.valueToTree(attributes);
        Object existing = PROXIES.get(key);
        if (existing != null) {
            return existing;
        }
        Class<?>[] interfaces = raw.isInterface() ? new Class<?>[] {raw} : raw.getInterfaces();
        Object proxy = java.lang.reflect.Proxy.newProxyInstance(raw.getClassLoader(), interfaces,
                new java.lang.reflect.InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, java.lang.reflect.Method method, Object[] args) {
                        String name = method.getName();
                        if ("toString".equals(name) && (args == null || args.length == 0)) {
                            return "mock(" + raw.getName() + ")";
                        }
                        if ("hashCode".equals(name) && (args == null || args.length == 0)) {
                            return System.identityHashCode(proxy);
                        }
                        if ("equals".equals(name) && args != null && args.length == 1) {
                            return proxy == args[0];
                        }
                        if (attributes.containsKey(name)) {
                            return attributes.get(name);
                        }
                        String property = name.startsWith("get") ? decapitalize(name.substring(3))
                                : name.startsWith("is") ? decapitalize(name.substring(2)) : null;
                        if (property != null && attributes.containsKey(property)) {
                            return attributes.get(property);
                        }
                        return primitiveDefault(method.getReturnType());
                    }
                });
        PROXIES.put(key, proxy);
        return proxy;
    }

    private static Object scalar(Class<?> raw, String text) {
        if (raw == null || Object.class.equals(raw)) {
            return text;
        }
        if (String.class.equals(raw) || CharSequence.class.equals(raw)) {
            return text;
        }
        if (Boolean.TYPE.equals(raw) || Boolean.class.equals(raw)) {
            return Boolean.valueOf(text);
        }
        if (Integer.TYPE.equals(raw) || Integer.class.equals(raw)) {
            return Integer.valueOf(text);
        }
        if (Long.TYPE.equals(raw) || Long.class.equals(raw)) {
            return Long.valueOf(text);
        }
        if (Short.TYPE.equals(raw) || Short.class.equals(raw)) {
            return Short.valueOf(text);
        }
        if (Byte.TYPE.equals(raw) || Byte.class.equals(raw)) {
            return Byte.valueOf(text);
        }
        if (Double.TYPE.equals(raw) || Double.class.equals(raw)) {
            return Double.valueOf(text);
        }
        if (Float.TYPE.equals(raw) || Float.class.equals(raw)) {
            return Float.valueOf(text);
        }
        if (Character.TYPE.equals(raw) || Character.class.equals(raw)) {
            return text.isEmpty() ? null : Character.valueOf(text.charAt(0));
        }
        if (raw.isEnum()) {
            return enumValue(raw, text);
        }
        if (Date.class.equals(raw)) {
            return new Date(Long.parseLong(text));
        }
        return text;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object enumValue(Class<?> raw, String name) {
        return Enum.valueOf((Class<? extends Enum>) raw, name.trim());
    }

    private static String unwrapString(String text) {
        if (text.length() >= 2 && text.startsWith("\"") && text.endsWith("\"")) {
            return text.substring(1, text.length() - 1);
        }
        return text;
    }

    private static Object allocate(Class<?> raw) throws Exception {
        try {
            Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
            Field theUnsafe = unsafeClass.getDeclaredField("theUnsafe");
            theUnsafe.setAccessible(true);
            return unsafeClass.getMethod("allocateInstance", Class.class).invoke(theUnsafe.get(null), raw);
        } catch (Exception unsafeMissing) {
            java.lang.reflect.Constructor<?> constructor = raw.getDeclaredConstructor();
            constructor.setAccessible(true);
            return constructor.newInstance();
        }
    }

    private static List<Field> allFields(Class<?> raw) {
        List<Field> fields = new ArrayList<Field>();
        for (Class<?> current = raw; current != null && !Object.class.equals(current); current = current.getSuperclass()) {
            for (Field field : current.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) && !Modifier.isFinal(field.getModifiers())) {
                    fields.add(field);
                }
            }
        }
        return fields;
    }

    private static Type typeArgument(Type type) {
        if (type instanceof ParameterizedType) {
            Type[] arguments = ((ParameterizedType) type).getActualTypeArguments();
            if (arguments.length > 0) {
                return normalize(arguments[0]);
            }
        }
        return Object.class;
    }

    private static Type normalize(Type type) {
        if (type instanceof WildcardType) {
            Type[] upper = ((WildcardType) type).getUpperBounds();
            return upper.length == 0 ? Object.class : normalize(upper[0]);
        }
        if (type instanceof TypeVariable) {
            Type[] bounds = ((TypeVariable<?>) type).getBounds();
            return bounds.length == 0 ? Object.class : normalize(bounds[0]);
        }
        if (type instanceof GenericArrayType) {
            return ((GenericArrayType) type).getGenericComponentType();
        }
        return type;
    }

    private static Class<?> rawClass(Type type) {
        Type normalized = normalize(type);
        if (normalized instanceof Class) {
            return (Class<?>) normalized;
        }
        if (normalized instanceof ParameterizedType) {
            Type raw = ((ParameterizedType) normalized).getRawType();
            return raw instanceof Class ? (Class<?>) raw : Object.class;
        }
        return Object.class;
    }

    private static Object primitiveDefault(Class<?> type) {
        if (type == null || !type.isPrimitive() || Void.TYPE.equals(type)) {
            return null;
        }
        return Array.get(Array.newInstance(type, 1), 0);
    }

    private static String decapitalize(String name) {
        return name.isEmpty() ? name : Character.toLowerCase(name.charAt(0)) + name.substring(1);
    }
}
