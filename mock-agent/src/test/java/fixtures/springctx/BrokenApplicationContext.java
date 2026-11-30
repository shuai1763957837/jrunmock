package fixtures.springctx;

/** Looks like a context by name but does not expose getBean, so it must be rejected. */
public class BrokenApplicationContext {
    public String getId() {
        return "broken";
    }
}
