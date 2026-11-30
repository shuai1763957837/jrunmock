package com.vip.jmock.mock;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MockHttpServerTest {
    @TempDir
    Path dir;

    @Test
    void doesNotReplaceRegistryOnInvalidReload() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RuleRegistry registry = new RuleRegistry();
        MockMetrics metrics = new MockMetrics();
        registry.replace(Arrays.asList(new MockRule("active", "A", "m", Arrays.<String>asList(), "",
                mapper.readTree("\"ok\""), null, true, 0)));
        MockHttpServer server = new MockHttpServer(mapper, new RuleLoader(mapper), registry, metrics, dir, 0,
                new StatusWriter(mapper, dir.resolve("status.json")));
        server.start();
        int port = server.address().getPort();
        try {
            HttpResult health = request(port, "GET", "/health", null);
            assertEquals(200, health.status);
            assertTrue(mapper.readTree(health.body).get("ok").asBoolean());

            Files.write(dir.resolve("bad.mock.json"), "{ \"id\": \"broken\", \"className\": \"A\", \"method\": \"m\" }".getBytes(StandardCharsets.UTF_8));
            HttpResult reload = request(port, "POST", "/reload", "");
            assertEquals(400, reload.status);
            JsonNode reloadJson = mapper.readTree(reload.body);
            assertFalse(reloadJson.get("ok").asBoolean());
            assertEquals(1, registry.list().size());
            assertEquals("active", registry.list().get(0).getId());
        } finally {
            server.stop();
        }
    }

    @Test
    void enablesDisablesResetsAndReloadsRules() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RuleRegistry registry = new RuleRegistry();
        MockMetrics metrics = new MockMetrics();
        Files.write(dir.resolve("ok.mock.json"), ("{ \"id\": \"r1\", \"className\": \"A\", \"method\": \"m\", \"returns\": 1 }")
                .getBytes(StandardCharsets.UTF_8));
        MockHttpServer server = new MockHttpServer(mapper, new RuleLoader(mapper), registry, metrics, dir, 0,
                new StatusWriter(mapper, dir.resolve("status.json")));
        server.start();
        int port = server.address().getPort();
        try {
            assertEquals(200, request(port, "POST", "/reload", "").status);
            assertEquals(1, registry.list().size());
            assertEquals(200, request(port, "POST", "/disable", "{\"id\":\"r1\"}").status);
            assertFalse(registry.list().get(0).isEnabled());
            assertEquals(200, request(port, "POST", "/enable", "{\"id\":\"r1\"}").status);
            assertTrue(registry.list().get(0).isEnabled());
            assertEquals(200, request(port, "POST", "/reset", "").status);
            assertEquals(0, registry.list().size());
        } finally {
            server.stop();
        }
    }

    @Test
    void disableAndDeleteSurviveReload() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RuleRegistry registry = new RuleRegistry();
        MockMetrics metrics = new MockMetrics();
        Files.write(dir.resolve("ok.mock.json"), ("["
                + "{ \"id\": \"r1\", \"className\": \"A\", \"method\": \"m\", \"returns\": 1 },"
                + "{ \"id\": \"r2\", \"className\": \"A\", \"method\": \"n\", \"returns\": 2 }"
                + "]").getBytes(StandardCharsets.UTF_8));
        MockHttpServer server = new MockHttpServer(mapper, new RuleLoader(mapper), registry, metrics, dir, 0,
                new StatusWriter(mapper, dir.resolve("status.json")));
        server.start();
        int port = server.address().getPort();
        try {
            assertEquals(200, request(port, "POST", "/reload", "").status);
            assertEquals(2, registry.list().size());
            assertEquals(200, request(port, "POST", "/disable", "{\"id\":\"r1\"}").status);
            assertFalse(registry.list().get(0).getId().equals("r1") ? registry.list().get(0).isEnabled() : registry.list().get(1).isEnabled());
            assertEquals(200, request(port, "POST", "/delete", "{\"id\":\"r2\"}").status);
            assertEquals(1, registry.list().size());
            assertEquals("r1", registry.list().get(0).getId());
            assertEquals(200, request(port, "POST", "/reload", "").status);
            assertEquals(1, registry.list().size());
            assertEquals("r1", registry.list().get(0).getId());
            assertFalse(registry.list().get(0).isEnabled());
            assertTrue(Files.isRegularFile(dir.resolve("ok.mock.json")));
            String disk = new String(Files.readAllBytes(dir.resolve("ok.mock.json")), StandardCharsets.UTF_8);
            assertTrue(disk.contains("\"r2\""));
        } finally {
            server.stop();
        }
    }

    @Test
    void exposesMetricsAndClearsThemOnReset() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RuleRegistry registry = new RuleRegistry();
        MockMetrics metrics = new MockMetrics();
        registry.replace(Arrays.asList(new MockRule("r1", "A", "m", Arrays.<String>asList(), "",
                mapper.readTree("\"ok\""), null, true, 0)));
        metrics.record("r1", new Object[]{"vip"}, "return");
        MockHttpServer server = new MockHttpServer(mapper, new RuleLoader(mapper), registry, metrics, dir, 0,
                new StatusWriter(mapper, dir.resolve("status.json")));
        server.start();
        int port = server.address().getPort();
        try {
            HttpResult rules = request(port, "GET", "/rules", null);
            JsonNode rule = mapper.readTree(rules.body).get("rules").get(0);
            assertEquals(1L, rule.get("hitCount").asLong());

            HttpResult metricsResponse = request(port, "GET", "/metrics", null);
            assertEquals(1, mapper.readTree(metricsResponse.body).get("count").asInt());

            assertEquals(200, request(port, "POST", "/reset", "").status);
            assertEquals(0, mapper.readTree(request(port, "GET", "/metrics", null).body).get("count").asInt());
        } finally {
            server.stop();
        }
    }

    @Test
    void ruleLifecycleClearsTypeMatchCache() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RuleRegistry registry = new RuleRegistry();
        MockMetrics metrics = new MockMetrics();
        Files.write(dir.resolve("ok.mock.json"), ("{ \"id\": \"r1\", \"className\": \"A\", \"method\": \"m\", \"returns\": 1 }")
                .getBytes(StandardCharsets.UTF_8));
        TypeMatchCache cache = JmMockAgent.typeMatchCache();
        cache.clear();
        MockHttpServer server = new MockHttpServer(mapper, new RuleLoader(mapper), registry, metrics, dir, 0,
                new StatusWriter(mapper, dir.resolve("status.json")));
        server.start();
        int port = server.address().getPort();
        try {
            assertEquals(200, request(port, "POST", "/reload", "").status);
            cache.put("A", "r1", "iface", "domain");
            assertEquals(200, request(port, "POST", "/disable", "{\"id\":\"r1\"}").status);
            assertEquals(null, cache.find("A", "r1"));
            cache.put("A", "r1", "iface", "domain");
            assertEquals(200, request(port, "POST", "/enable", "{\"id\":\"r1\"}").status);
            assertEquals(null, cache.find("A", "r1"));
            cache.put("A", "r1", "iface", "domain");
            assertEquals(200, request(port, "POST", "/reset", "").status);
            assertEquals(null, cache.find("A", "r1"));
        } finally {
            cache.clear();
            server.stop();
        }
    }

    private static HttpResult request(int port, String method, String path, String body) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection();
        connection.setRequestMethod(method);
        if (body != null) {
            connection.setDoOutput(true);
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Content-Length", String.valueOf(bytes.length));
            OutputStream output = connection.getOutputStream();
            output.write(bytes);
            output.close();
        }
        int status = connection.getResponseCode();
        byte[] bytes = status >= 400 ? readAll(connection.getErrorStream()) : readAll(connection.getInputStream());
        return new HttpResult(status, new String(bytes, StandardCharsets.UTF_8));
    }

    private static byte[] readAll(java.io.InputStream input) throws Exception {
        if (input == null) {
            return new byte[0];
        }
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[1024];
        int read;
        while ((read = input.read(buffer)) >= 0) {
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }

    private static final class HttpResult {
        final int status;
        final String body;

        HttpResult(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }
}
