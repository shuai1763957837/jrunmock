package com.vip.jrunmock;

import com.fasterxml.jackson.databind.JsonNode;
import io.jrunmock.ForwardSpec;
import io.jrunmock.MockDecision;
import io.jrunmock.PeerForward;
import io.jrunmock.spi.ForwardHandler;
import io.jrunmock.spi.ForwardRequest;

import java.util.List;

/**
 * OSP forward mode: domain-matched client calls are posted to a peer agent's {@code /invoke}.
 * The actual HTTP transport is the core {@link PeerForward} path; this handler only claims the
 * {@code osp} mode so rules keep working when the vip plugin is installed.
 */
public final class OspForwardHandler implements ForwardHandler {
    @Override
    public boolean supports(ForwardSpec spec) {
        return "osp".equals(spec.getMode());
    }

    @Override
    public void validate(ForwardSpec spec, JsonNode forwardNode, List<String> errors) {
        // host/port/onError are already validated by the core RuleLoader.
    }

    @Override
    public MockDecision decide(ForwardRequest request) {
        return PeerForward.decide(
                request.getRule(),
                request.getClassName(),
                request.getMethod(),
                request.getParameterTypes(),
                request.getArgs(),
                request.getReturnType(),
                request.getClassLoader(),
                request.getTypeMatchCache(),
                request.getMetrics());
    }
}
