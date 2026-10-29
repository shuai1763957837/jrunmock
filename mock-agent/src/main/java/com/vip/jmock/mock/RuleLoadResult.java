package com.vip.jmock.mock;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class RuleLoadResult {
    private final List<MockRule> rules;
    private final List<RuleError> errors;

    RuleLoadResult(List<MockRule> rules, List<RuleError> errors) {
        this.rules = Collections.unmodifiableList(new ArrayList<MockRule>(rules));
        this.errors = Collections.unmodifiableList(new ArrayList<RuleError>(errors));
    }

    public List<MockRule> getRules() {
        return rules;
    }

    public List<RuleError> getErrors() {
        return errors;
    }

    public boolean isValid() {
        return errors.isEmpty();
    }
}
