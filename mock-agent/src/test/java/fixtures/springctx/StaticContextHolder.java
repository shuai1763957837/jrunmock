package fixtures.springctx;

public class StaticContextHolder {
    public static FakeApplicationContext CONTEXT;

    public static void reset() {
        CONTEXT = null;
    }
}
