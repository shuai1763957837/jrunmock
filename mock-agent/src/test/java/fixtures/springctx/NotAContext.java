package fixtures.springctx;

/** Has getBean methods but is not an ApplicationContext type. */
public class NotAContext {
    public Object getBean(Class<?> type) {
        return null;
    }

    public Object getBean(String name) {
        return null;
    }
}
