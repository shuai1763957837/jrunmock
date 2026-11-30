package com.vip.jrunmock;

import io.jrunmock.ForwardSpec;
import io.jrunmock.MockRule;
import org.junit.jupiter.api.Test;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OspTypeMatcherTest {
    @Test
    void nameFilterMatchesVipClientAndHelperAndCglibProxy() {
        MockRule rule = new MockRule("pkg-test", null, null,
                Collections.<String>emptyList(), "", null, null, null,
                "some-domain",
                new ForwardSpec("127.0.0.1", 9999, 5000, "fallback", "bean", "osp", null, null),
                true, 0, 0);
        OspTypeMatcher matcher = new OspTypeMatcher();
        assertTrue(matcher.applies(rule));
        assertFalse(matcher.shouldTransformByName("java.net.HttpClient", rule));
        assertFalse(matcher.shouldTransformByName("org.apache.HelperUtils", rule));
        assertTrue(matcher.shouldTransformByName("com.vip.osp.PtpClient", rule));
        assertTrue(matcher.shouldTransformByName("com.vip.osp.PtpHelper", rule));
        assertTrue(matcher.shouldTransformByName("com.vip.osp.PtpClient$$EnhancerBySpringCGLIB$$abc", rule));
        assertFalse(matcher.shouldTransformByName("com.vip.SomeClientUtils", rule));
        assertFalse(matcher.shouldTransformByName("com.alibaba.fastjson.parser.ParserConfig$1", rule));
        assertFalse(matcher.shouldTransformByName("com.vip.luna.client.handler.GroupLongPollingService$1", rule));
    }
}
