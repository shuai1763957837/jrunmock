package com.vip.jmock.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuleLoaderTest {
    @TempDir
    Path dir;

    @Test
    void loadsValidRuleFromNestedJson() throws Exception {
        Path nested = Files.createDirectories(dir.resolve("nested"));
        Files.write(nested.resolve("sample.mock.json"), ("{\n" +
                "  \"id\": \"greet\",\n" +
                "  \"className\": \"com.acme.Service\",\n" +
                "  \"method\": \"hello\",\n" +
                "  \"parameterTypes\": [\"java.lang.String\"],\n" +
                "  \"when\": \"args[0] == 'vip'\",\n" +
                "  \"returns\": \"mocked\",\n" +
                "  \"enabled\": true,\n" +
                "  \"priority\": 10\n" +
                "}").getBytes(StandardCharsets.UTF_8));

        RuleLoadResult result = new RuleLoader(new ObjectMapper()).load(dir);

        assertTrue(result.isValid(), result.getErrors().isEmpty() ? "" : result.getErrors().get(0).getMessage());
        assertEquals(1, result.getRules().size());
        MockRule rule = result.getRules().get(0);
        assertEquals("greet", rule.getId());
        assertEquals("com.acme.Service", rule.getClassName());
        assertEquals("hello", rule.getMethod());
        assertEquals("java.lang.String", rule.getParameterTypes().get(0));
        assertEquals(10, rule.getPriority());
    }

    @Test
    void loadsMvelScriptRule() throws Exception {
        Files.write(dir.resolve("script.mock.json"), ("{\n" +
                "  \"id\": \"dynamic-greet\",\n" +
                "  \"className\": \"com.acme.Service\",\n" +
                "  \"method\": \"hello\",\n" +
                "  \"parameterTypes\": [\"java.lang.String\"],\n" +
                "  \"maxHits\": 2,\n" +
                "  \"script\": { \"mvel\": \"['action':'return', 'value':'mock-' + args[0]]\" }\n" +
                "}").getBytes(StandardCharsets.UTF_8));

        RuleLoadResult result = new RuleLoader(new ObjectMapper()).load(dir);

        assertTrue(result.isValid(), result.getErrors().isEmpty() ? "" : result.getErrors().get(0).getMessage());
        MockRule rule = result.getRules().get(0);
        assertEquals("dynamic-greet", rule.getId());
        assertEquals(2, rule.getMaxHits());
        assertEquals("['action':'return', 'value':'mock-' + args[0]]", rule.getScript().getMvel());
    }

    @Test
    void loadsExplicitNullReturnRule() throws Exception {
        Files.write(dir.resolve("null.mock.json"), ("{\n" +
                "  \"id\": \"nullable\",\n" +
                "  \"className\": \"com.acme.Service\",\n" +
                "  \"method\": \"find\",\n" +
                "  \"returns\": null\n" +
                "}").getBytes(StandardCharsets.UTF_8));

        RuleLoadResult result = new RuleLoader(new ObjectMapper()).load(dir);

        assertTrue(result.isValid(), result.getErrors().isEmpty() ? "" : result.getErrors().get(0).getMessage());
        assertTrue(result.getRules().get(0).getReturns().isNull());
    }

    @Test
    void reportsValidationErrors() throws Exception {
        Files.write(dir.resolve("bad.mock.json"), ("[\n" +
                "  { \"id\": \"same\", \"className\": \"A\", \"method\": \"m\", \"returns\": 1 },\n" +
                "  { \"id\": \"same\", \"className\": \"A\", \"method\": \"m\", \"returns\": 1, \"throws\": { \"className\": \"java.lang.RuntimeException\" } },\n" +
                "  { \"id\": \"badWhen\", \"className\": \"A\", \"method\": \"m\", \"when\": \"args[0] != 1\", \"returns\": 1 },\n" +
                "  { \"id\": \"badScript\", \"className\": \"A\", \"method\": \"m\", \"returns\": 1, \"script\": { \"mvel\": \"['action':'continue']\" } },\n" +
                "  { \"id\": \"badMaxHits\", \"className\": \"A\", \"method\": \"m\", \"maxHits\": -1, \"returns\": 1 },\n" +
                "  { \"id\": \"badMaxHitsFloat\", \"className\": \"A\", \"method\": \"m\", \"maxHits\": 1.5, \"returns\": 1 }\n" +
                "]").getBytes(StandardCharsets.UTF_8));

        RuleLoadResult result = new RuleLoader(new ObjectMapper()).load(dir);

        assertFalse(result.isValid());
        assertEquals(5, result.getErrors().size());
    }

    @Test
    void forwardRuleWithBeanChannel() throws Exception {
        Files.write(dir.resolve("fwd-bean.mock.json"), ("{\n" +
                "  \"id\": \"fwd-bean\",\n" +
                "  \"kind\": \"forward\",\n" +
                "  \"domain\": \"test-domain\",\n" +
                "  \"forward\": {\n" +
                "    \"host\": \"127.0.0.1\",\n" +
                "    \"port\": 8080,\n" +
                "    \"channel\": \"bean\"\n" +
                "  }\n" +
                "}").getBytes(StandardCharsets.UTF_8));

        RuleLoadResult result = new RuleLoader(new ObjectMapper()).load(dir);

        assertTrue(result.isValid(), result.getErrors().isEmpty() ? "" : result.getErrors().get(0).getMessage());
        assertEquals(1, result.getRules().size());
        assertEquals("bean", result.getRules().get(0).getForward().getChannel());
    }

    @Test
    void forwardRuleWithInvalidChannel() throws Exception {
        Files.write(dir.resolve("fwd-bad.mock.json"), ("{\n" +
                "  \"id\": \"fwd-bad\",\n" +
                "  \"kind\": \"forward\",\n" +
                "  \"domain\": \"test-domain\",\n" +
                "  \"forward\": {\n" +
                "    \"host\": \"127.0.0.1\",\n" +
                "    \"port\": 8080,\n" +
                "    \"channel\": \"http\"\n" +
                "  }\n" +
                "}").getBytes(StandardCharsets.UTF_8));

        RuleLoadResult result = new RuleLoader(new ObjectMapper()).load(dir);

        assertFalse(result.isValid());
        assertTrue(result.getErrors().get(0).getMessage().contains("forward.channel must be 'bean' or 'local'"));
    }

    @Test
    void forwardRuleDefaultChannelIsBean() throws Exception {
        Files.write(dir.resolve("fwd-default.mock.json"), ("{\n" +
                "  \"id\": \"fwd-default\",\n" +
                "  \"kind\": \"forward\",\n" +
                "  \"domain\": \"test-domain\",\n" +
                "  \"forward\": {\n" +
                "    \"host\": \"127.0.0.1\",\n" +
                "    \"port\": 8080\n" +
                "  }\n" +
                "}").getBytes(StandardCharsets.UTF_8));

        RuleLoadResult result = new RuleLoader(new ObjectMapper()).load(dir);

        assertTrue(result.isValid(), result.getErrors().isEmpty() ? "" : result.getErrors().get(0).getMessage());
        assertEquals(1, result.getRules().size());
        assertEquals("bean", result.getRules().get(0).getForward().getChannel());
    }
}
