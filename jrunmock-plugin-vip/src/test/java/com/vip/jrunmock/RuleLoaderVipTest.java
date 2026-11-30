package com.vip.jrunmock;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.jrunmock.MockRule;
import io.jrunmock.RuleLoadResult;
import io.jrunmock.RuleLoader;
import io.jrunmock.spi.PluginHost;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuleLoaderVipTest {
    @BeforeEach
    void loadPlugin() {
        PluginHost.loadForTest(new VipMiddlewarePlugin());
    }

    @AfterEach
    void reset() {
        PluginHost.reset();
    }

    @Test
    void domainForwardRuleLoadsWhenPluginIsPresent(@TempDir Path dir) throws Exception {
        Files.write(dir.resolve("fwd-domain.mock.json"), (
                "{\n"
                + "  \"id\": \"fwd-domain\",\n"
                + "  \"kind\": \"forward\",\n"
                + "  \"domain\": \"osp-order.vip.vip.com\",\n"
                + "  \"forward\": { \"host\": \"127.0.0.1\", \"port\": 9090, \"onError\": \"throw\" }\n"
                + "}\n"
        ).getBytes(StandardCharsets.UTF_8));
        RuleLoadResult result = new RuleLoader(new ObjectMapper()).load(dir);
        assertTrue(result.isValid(), result.getErrors().toString());
        MockRule rule = result.getRules().get(0);
        assertEquals("osp-order.vip.vip.com", rule.getDomain());
        assertEquals("osp", rule.getForward().getMode());
    }

    @Test
    void saturnDirectRuleLoadsWhenPluginIsPresent(@TempDir Path dir) throws Exception {
        Files.write(dir.resolve("fwd-saturn-direct.mock.json"), (
                "{\n"
                + "  \"id\": \"vms-saturn\",\n"
                + "  \"kind\": \"forward\",\n"
                + "  \"className\": \"com.example.Producer\",\n"
                + "  \"method\": \"publish\",\n"
                + "  \"parameterTypes\": [\"com.example.Message\"],\n"
                + "  \"forward\": {\n"
                + "    \"mode\": \"saturn-direct\",\n"
                + "    \"host\": \"127.0.0.1\",\n"
                + "    \"port\": 18900,\n"
                + "    \"jobClass\": \"com.example.Job\",\n"
                + "    \"jobName\": \"example-job\"\n"
                + "  }\n"
                + "}\n"
        ).getBytes(StandardCharsets.UTF_8));
        RuleLoadResult result = new RuleLoader(new ObjectMapper()).load(dir);
        assertTrue(result.isValid(), result.getErrors().toString());
        MockRule rule = result.getRules().get(0);
        assertEquals("saturn-direct", rule.getForward().getMode());
        assertEquals("com.example.Job", rule.getForward().getAttributeString("jobClass"));
    }
}
