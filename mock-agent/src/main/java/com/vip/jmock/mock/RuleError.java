package com.vip.jmock.mock;

public final class RuleError {
    private final String file;
    private final String id;
    private final String message;

    RuleError(String file, String id, String message) {
        this.file = file;
        this.id = id;
        this.message = message;
    }

    public String getFile() {
        return file;
    }

    public String getId() {
        return id;
    }

    public String getMessage() {
        return message;
    }
}
