package fixtures.springctx;

public class FakeContextLoader {
    private static Object current;

    public static void setCurrentWebApplicationContext(Object context) {
        current = context;
    }

    public static Object getCurrentWebApplicationContext() {
        return current;
    }
}
