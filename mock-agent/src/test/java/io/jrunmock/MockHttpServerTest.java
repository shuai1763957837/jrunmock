package io.jrunmock;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;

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
        TypeMatchCache cache = JrunmockAgent.typeMatchCache();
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

    @Test
    void failedScriptDirReloadDoesNotReplaceTheActiveDirectory() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RuleRegistry registry = new RuleRegistry();
        Path good = dir.resolve("good");
        Path bad = dir.resolve("bad");
        Path other = dir.resolve("other");
        Files.createDirectories(good);
        Files.createDirectories(bad);
        Files.createDirectories(other);
        Files.write(good.resolve("a.mock.json"),
                "{ \"id\": \"from-a\", \"className\": \"A\", \"method\": \"m\", \"returns\": 1 }".getBytes(StandardCharsets.UTF_8));
        Files.write(bad.resolve("b.mock.json"),
                "{ \"id\": \"broken\", \"className\": \"A\", \"method\": \"m\" }".getBytes(StandardCharsets.UTF_8));
        Files.write(other.resolve("c.mock.json"),
                "{ \"id\": \"from-c\", \"className\": \"C\", \"method\": \"m\", \"returns\": 3 }".getBytes(StandardCharsets.UTF_8));

        MockHttpServer server = new MockHttpServer(mapper, new RuleLoader(mapper), registry, new MockMetrics(), good, 0,
                new StatusWriter(mapper, dir.resolve("status.json")));
        server.start();
        int port = server.address().getPort();
        try {
            assertEquals(200, request(port, "POST", "/reload", "").status);
            assertEquals("from-a", registry.list().get(0).getId());

            String badBody = "{\"scriptDir\":\"" + bad.toString().replace("\\", "\\\\") + "\"}";
            HttpResult rejected = request(port, "POST", "/reload", badBody);
            assertEquals(400, rejected.status);
            assertEquals("from-a", registry.list().get(0).getId());

            assertEquals(200, request(port, "POST", "/reload", "").status);
            assertEquals(1, registry.list().size());
            assertEquals("from-a", registry.list().get(0).getId());

            String otherBody = "{\"scriptDir\":\"" + other.toString().replace("\\", "\\\\") + "\"}";
            assertEquals(200, request(port, "POST", "/reload", otherBody).status);
            assertEquals("from-c", registry.list().get(0).getId());

            assertEquals(400, request(port, "POST", "/reload", badBody).status);
            assertEquals(200, request(port, "POST", "/reload", "").status);
            assertEquals("from-c", registry.list().get(0).getId());
        } finally {
            server.stop();
        }
    }

    @Test
    void malformedReloadBodyIsRejected() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RuleRegistry registry = new RuleRegistry();
        Files.write(dir.resolve("ok.mock.json"),
                "{ \"id\": \"r1\", \"className\": \"A\", \"method\": \"m\", \"returns\": 1 }".getBytes(StandardCharsets.UTF_8));
        MockHttpServer server = new MockHttpServer(mapper, new RuleLoader(mapper), registry, new MockMetrics(), dir, 0,
                new StatusWriter(mapper, dir.resolve("status.json")));
        server.start();
        int port = server.address().getPort();
        try {
            HttpResult reload = request(port, "POST", "/reload", "{");
            assertEquals(400, reload.status);
            assertEquals(0, registry.list().size());
            assertTrue(mapper.readTree(reload.body).get("code").asText().length() > 0);
        } finally {
            server.stop();
        }
    }

    @Test
    void controlPlaneRejectsForeignOriginHostAndContentType() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RuleRegistry registry = new RuleRegistry();
        registry.replace(Arrays.asList(new MockRule("active", "A", "m", Arrays.<String>asList(), "",
                mapper.readTree("\"ok\""), null, true, 0)));
        MockHttpServer server = new MockHttpServer(mapper, new RuleLoader(mapper), registry, new MockMetrics(), dir, 0,
                new StatusWriter(mapper, dir.resolve("status.json")));
        server.start();
        int port = server.address().getPort();
        try {
            // HttpURLConnection drops the restricted Origin header, so send it on a raw socket.
            String origin = rawHttp(port, "POST /reset HTTP/1.1\r\nHost: 127.0.0.1:" + port
                    + "\r\nOrigin: http://evil.example\r\nContent-Type: application/json\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}");
            assertTrue(origin.startsWith("HTTP/1.1 403") || origin.startsWith("HTTP/1.0 403"), origin);
            assertEquals(1, registry.list().size());

            String media = rawHttp(port, "POST /reset HTTP/1.1\r\nHost: 127.0.0.1:" + port
                    + "\r\nContent-Type: text/plain\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}");
            assertTrue(media.startsWith("HTTP/1.1 415") || media.startsWith("HTTP/1.0 415"), media);
            assertEquals(1, registry.list().size());

            String foreignHost = rawHttp(port, "GET /health HTTP/1.1\r\nHost: evil.example\r\nConnection: close\r\n\r\n");
            assertTrue(foreignHost.startsWith("HTTP/1.1 403") || foreignHost.startsWith("HTTP/1.0 403"), foreignHost);

            String reset = rawHttp(port, "POST /reset HTTP/1.1\r\nHost: 127.0.0.1:" + port
                    + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
            assertTrue(reset.startsWith("HTTP/1.1 200") || reset.startsWith("HTTP/1.0 200"), reset);
            assertEquals(0, registry.list().size());
        } finally {
            server.stop();
        }
    }

    private static HttpResult request(int port, String method, String path, String body) throws Exception {
        return request(port, method, path, body, null);
    }

    private static HttpResult request(int port, String method, String path, String body, Map<String, String> headers) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection();
        connection.setRequestMethod(method);
        if (headers != null) {
            for (Map.Entry<String, String> header : headers.entrySet()) {
                connection.setRequestProperty(header.getKey(), header.getValue());
            }
        }
        if (body != null) {
            connection.setDoOutput(true);
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            if (headers == null || !headers.containsKey("Content-Type")) {
                connection.setRequestProperty("Content-Type", "application/json");
            }
            connection.setRequestProperty("Content-Length", String.valueOf(bytes.length));
            OutputStream output = connection.getOutputStream();
            output.write(bytes);
            output.close();
        }
        int status = connection.getResponseCode();
        byte[] bytes = status >= 400 ? readAll(connection.getErrorStream()) : readAll(connection.getInputStream());
        return new HttpResult(status, new String(bytes, StandardCharsets.UTF_8));
    }

    private static String rawHttp(int port, String requestText) throws Exception {
        Socket socket = new Socket();
        socket.connect(new InetSocketAddress("127.0.0.1", port), 3000);
        socket.setSoTimeout(3000);
        try {
            OutputStream output = socket.getOutputStream();
            output.write(requestText.getBytes(StandardCharsets.US_ASCII));
            output.flush();
            InputStream input = socket.getInputStream();
            java.io.ByteArrayOutputStream received = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            while (true) {
                int read = input.read(buffer);
                if (read < 0) {
                    break;
                }
                received.write(buffer, 0, read);
                String text = received.toString("ISO-8859-1");
                int headerEnd = text.indexOf("\r\n\r\n");
                if (headerEnd < 0) {
                    continue;
                }
                int length = 0;
                for (String line : text.substring(0, headerEnd).split("\r\n")) {
                    if (line.toLowerCase(java.util.Locale.ROOT).startsWith("content-length:")) {
                        length = Integer.parseInt(line.substring("content-length:".length()).trim());
                    }
                }
                if (text.length() >= headerEnd + 4 + length) {
                    return text;
                }
            }
            return received.toString("ISO-8859-1");
        } finally {
            socket.close();
        }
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
