package io.jrunmock.spi;

import com.fasterxml.jackson.databind.JsonNode;
import io.jrunmock.ForwardSpec;
import io.jrunmock.MockDecision;

import java.util.List;

/**
 * Handles a first-class forward rule whose {@link ForwardSpec#getMode() mode} the core
 * agent does not implement itself. Core only ships the generic {@code invoke} / {@code peer}
 * mode that posts to a peer agent's {@code /invoke} endpoint.
 */
public interface ForwardHandler {
    boolean supports(ForwardSpec spec);

    /**
     * Validate plugin-specific fields. Called while rules are loaded; add human-readable
     * messages to {@code errors} rather than throwing.
     */
    void validate(ForwardSpec spec, JsonNode forwardNode, List<String> errors);

    MockDecision decide(ForwardRequest request);
}
