package com.vip.jmock.mock;

import org.junit.jupiter.api.Test;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GenericTypeParserTest {

    private final ClassLoader cl = getClass().getClassLoader();

    @Test
    void plainClassName_returnsClass() {
        Type result = GenericTypeParser.parse("java.lang.String", cl);
        assertNotNull(result);
        assertEquals(String.class, result);
    }

    @Test
    void simpleGenericType_returnsParameterizedType() {
        Type result = GenericTypeParser.parse("java.util.List<java.lang.Long>", cl);
        assertNotNull(result);
        assertInstanceOf(ParameterizedType.class, result);
        ParameterizedType pt = (ParameterizedType) result;
        assertEquals(List.class, pt.getRawType());
        assertEquals(1, pt.getActualTypeArguments().length);
        assertEquals(Long.class, pt.getActualTypeArguments()[0]);
    }

    @Test
    void mapWithTwoTypeArgs_returnsParameterizedType() {
        Type result = GenericTypeParser.parse("java.util.Map<java.lang.Long, java.lang.String>", cl);
        assertNotNull(result);
        assertInstanceOf(ParameterizedType.class, result);
        ParameterizedType pt = (ParameterizedType) result;
        assertEquals(Map.class, pt.getRawType());
        assertEquals(2, pt.getActualTypeArguments().length);
        assertEquals(Long.class, pt.getActualTypeArguments()[0]);
        assertEquals(String.class, pt.getActualTypeArguments()[1]);
    }

    @Test
    void nestedGenericType_returnsNestedParameterizedType() {
        Type result = GenericTypeParser.parse("java.util.Map<java.lang.Long, java.util.List<java.lang.String>>", cl);
        assertNotNull(result);
        assertInstanceOf(ParameterizedType.class, result);
        ParameterizedType outer = (ParameterizedType) result;
        assertEquals(Map.class, outer.getRawType());
        assertEquals(Long.class, outer.getActualTypeArguments()[0]);
        assertInstanceOf(ParameterizedType.class, outer.getActualTypeArguments()[1]);
        ParameterizedType inner = (ParameterizedType) outer.getActualTypeArguments()[1];
        assertEquals(List.class, inner.getRawType());
        assertEquals(String.class, inner.getActualTypeArguments()[0]);
    }

    @Test
    void nonexistentClass_returnsNull() {
        assertNull(GenericTypeParser.parse("com.nonexistent.Foo", cl));
    }

    @Test
    void nonexistentGenericArg_returnsNull() {
        assertNull(GenericTypeParser.parse("java.util.List<com.nonexistent.Bar>", cl));
    }

    @Test
    void nullInput_returnsNull() {
        assertNull(GenericTypeParser.parse(null, cl));
    }

    @Test
    void emptyInput_returnsNull() {
        assertNull(GenericTypeParser.parse("", cl));
        assertNull(GenericTypeParser.parse("  ", cl));
    }

    @Test
    void isGeneric_trueForGenerics() {
        assertTrue(GenericTypeParser.isGeneric("java.util.Map<java.lang.Long, java.lang.String>"));
        assertTrue(GenericTypeParser.isGeneric("List<String>"));
    }

    @Test
    void isGeneric_falseForPlainClass() {
        assertFalse(GenericTypeParser.isGeneric("java.lang.String"));
        assertFalse(GenericTypeParser.isGeneric("Map"));
    }

    @Test
    void isGeneric_falseForNull() {
        assertFalse(GenericTypeParser.isGeneric(null));
    }

    @Test
    void splitTypeArguments_simple() {
        List<String> args = GenericTypeParser.splitTypeArguments("java.lang.Long, java.lang.String");
        assertEquals(2, args.size());
        assertEquals("java.lang.Long", args.get(0));
        assertEquals("java.lang.String", args.get(1));
    }

    @Test
    void splitTypeArguments_nested() {
        List<String> args = GenericTypeParser.splitTypeArguments("java.lang.Long, java.util.List<java.lang.String>");
        assertEquals(2, args.size());
        assertEquals("java.lang.Long", args.get(0));
        assertEquals("java.util.List<java.lang.String>", args.get(1));
    }

    @Test
    void splitTypeArguments_singleArg() {
        List<String> args = GenericTypeParser.splitTypeArguments("java.lang.Long");
        assertEquals(1, args.size());
        assertEquals("java.lang.Long", args.get(0));
    }

    @Test
    void typeName_roundTrip() {
        String sig = "java.util.Map<java.lang.Long, java.lang.String>";
        Type result = GenericTypeParser.parse(sig, cl);
        assertNotNull(result);
        assertEquals(sig, result.getTypeName());
    }

    @Test
    void customPojoAsGenericArg() {
        Type result = GenericTypeParser.parse(
                "java.util.Map<java.lang.Long, com.vip.jmock.mock.GenericTypeParserTest$SamplePojo>",
                cl);
        assertNotNull(result);
        assertInstanceOf(ParameterizedType.class, result);
        ParameterizedType pt = (ParameterizedType) result;
        assertEquals(Map.class, pt.getRawType());
        assertEquals(Long.class, pt.getActualTypeArguments()[0]);
        assertEquals(SamplePojo.class, pt.getActualTypeArguments()[1]);
    }

    public static class SamplePojo {
        public String name;
    }
}
