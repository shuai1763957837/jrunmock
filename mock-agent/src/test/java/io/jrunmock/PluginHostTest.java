package io.jrunmock;

import io.jrunmock.spi.PluginHost;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginHostTest {
    @BeforeEach
    @AfterEach
    void resetPlugins() {
        PluginHost.reset();
    }

    @Test
    void coreInvokeModeIsSupportedWithoutPlugins() {
        ForwardSpec spec = new ForwardSpec("127.0.0.1", 18900, 10000, "throw", "bean", "com.example.Api");
        assertTrue(PluginHost.isForwardModeSupported(spec));
        assertTrue(spec.isCoreInvokeMode());
    }

    @Test
    void unknownForwardModeIsRejectedUntilAPluginRegistersIt() {
        ForwardSpec spec = new ForwardSpec("127.0.0.1", 18900, 10000, "throw", "bean", "osp", null, null);
        assertFalse(PluginHost.isForwardModeSupported(spec));
        assertTrue(PluginHost.unsupportedModeMessage("osp").contains("jrunmock-plugin-vip"));
    }

    @Test
    void domainForwardRuleFailsToLoadWithoutATypeMatcherPlugin(@TempDir Path dir) throws Exception {
        PluginHost.loadForTest();
        Files.write(dir.resolve("domain-osp.mock.json"), ("{\n"
                + "  \"id\": \"fwd-domain\",\n"
                + "  \"kind\": \"forward\",\n"
                + "  \"domain\": \"example.service\",\n"
                + "  \"forward\": { \"host\": \"127.0.0.1\", \"port\": 18900, \"onError\": \"throw\" }\n"
                + "}\n").getBytes("UTF-8"));
        RuleLoadResult result = new RuleLoader(new com.fasterxml.jackson.databind.ObjectMapper()).load(dir);
        assertFalse(result.isValid());
        assertTrue(result.getErrors().get(0).getMessage().contains("jrunmock-plugin-vip"));
    }

    @Test
    void saturnDirectRuleFailsToLoadWithoutAForwardPlugin(@TempDir Path dir) throws Exception {
        PluginHost.loadForTest();
        Files.write(dir.resolve("fwd-saturn-direct.mock.json"), ("{\n"
                + "  \"id\": \"vms-saturn\",\n"
                + "  \"kind\": \"forward\",\n"
                + "  \"className\": \"com.example.Producer\",\n"
                + "  \"method\": \"publish\",\n"
                + "  \"parameterTypes\": [\"com.example.Message\"],\n"
                + "  \"forward\": {\n"
                + "    \"host\": \"127.0.0.1\",\n"
                + "    \"port\": 18900,\n"
                + "    \"mode\": \"saturn-direct\",\n"
                + "    \"jobClass\": \"com.example.Job\"\n"
                + "  }\n"
                + "}\n").getBytes("UTF-8"));
        RuleLoadResult result = new RuleLoader(new com.fasterxml.jackson.databind.ObjectMapper()).load(dir);
        assertFalse(result.isValid());
        String message = result.getErrors().get(0).getMessage();
        assertTrue(message.contains("saturn-direct") || message.contains("jrunmock-plugin-vip"), message);
    }

    @Test
    void invokeForwardRuleLoadsWithoutPlugins(@TempDir Path dir) throws Exception {
        PluginHost.loadForTest();
        Files.write(dir.resolve("fwd-invoke.mock.json"), ("{\n"
                + "  \"id\": \"fwd-invoke\",\n"
                + "  \"kind\": \"forward\",\n"
                + "  \"className\": \"com.example.Producer\",\n"
                + "  \"method\": \"publish\",\n"
                + "  \"parameterTypes\": [\"com.example.Message\"],\n"
                + "  \"forward\": { \"host\": \"127.0.0.1\", \"port\": 18900, \"mode\": \"invoke\", \"onError\": \"throw\" }\n"
                + "}\n").getBytes("UTF-8"));
        RuleLoadResult result = new RuleLoader(new com.fasterxml.jackson.databind.ObjectMapper()).load(dir);
        assertTrue(result.isValid(), result.getErrors().toString());
        List<MockRule> rules = result.getRules();
        assertTrue(rules.get(0).getForward().isCoreInvokeMode());
    }
}
