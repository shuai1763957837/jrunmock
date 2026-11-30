package fixtures.springctx;

import java.util.HashMap;
import java.util.Map;

public class FakeServletContext {
    private final Map<String, Object> attributes = new HashMap<String, Object>();

    public void setAttribute(String name, Object value) {
        attributes.put(name, value);
    }

    public Object getAttribute(String name) {
        return attributes.get(name);
    }
}
