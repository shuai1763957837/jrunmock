package io.jrunmock;

public final class ThrowSpec {
    private final String className;
    private final String message;

    public ThrowSpec(String className, String message) {
        this.className = className;
        this.message = message;
    }

    public String getClassName() {
        return className;
    }

    public String getMessage() {
        return message;
    }
}
