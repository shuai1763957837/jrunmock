package io.jrunmock;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentLifecycleIT {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path dir;

    @Test
    void disableResetAndShutdownRestoreOriginalMethod() throws Exception {
        String agentJar = System.getProperty("jrunmock.agent.jar", System.getProperty("jmock.agent.jar"));
        org.junit.jupiter.api.Assertions.assertNotNull(agentJar, "jrunmock.agent.jar is set by failsafe during mvn verify");
        org.junit.jupiter.api.Assertions.assertTrue(Files.isRegularFile(Paths.get(agentJar)), "missing agent jar: " + agentJar);
        Path scriptDir = dir.resolve("scripts");
        Files.createDirectories(scriptDir);
        Files.write(scriptDir.resolve("echo.mock.json"), (
                "{ \"id\": \"echo\","
                + " \"className\": \"io.jrunmock.fixture.LifecycleTarget\","
                + " \"method\": \"echo\","
                + " \"parameterTypes\": [],"
                + " \"returns\": \"mocked\" }"
        ).getBytes(StandardCharsets.UTF_8));
        Path agentStatus = dir.resolve("agent-status.json");
        Path probeStatus = dir.resolve("probe-status.json");
        Path logFile = dir.resolve("fixture.log");

        String javaBin = Paths.get(System.getProperty("java.home"), "bin",
                File.separatorChar == '/' ? "java" : "java.exe").toString();
        String agentArgs = "scriptDir=" + scriptDir.toAbsolutePath()
                + ",port=0,statusFile=" + agentStatus.toAbsolutePath();
        ProcessBuilder builder = new ProcessBuilder(
                javaBin,
                "-javaagent:" + agentJar + "=" + agentArgs,
                "-cp", System.getProperty("java.class.path"),
                "io.jrunmock.AgentLifecycleFixture",
                probeStatus.toAbsolutePath().toString());
        builder.redirectErrorStream(true);
        builder.redirectOutput(logFile.toFile());
        Process process = builder.start();
        try {
            int agentPort = waitForJsonPort(agentStatus, process, logFile);
            int probePort = waitForJsonPort(probeStatus, process, logFile);
            assertEquals("mocked", httpGet(probePort, "/ping"));

            assertEquals(200, httpPost(agentPort, "/disable", "{\"id\":\"echo\"}").status);
            assertEquals("original", httpGet(probePort, "/ping"));

            assertEquals(200, httpPost(agentPort, "/enable", "{\"id\":\"echo\"}").status);
            assertEquals("mocked", httpGet(probePort, "/ping"));

            assertEquals(200, httpPost(agentPort, "/reset", "").status);
            assertEquals("original", httpGet(probePort, "/ping"));

            assertEquals(200, httpPost(agentPort, "/reload", "").status);
            assertEquals("mocked", httpGet(probePort, "/ping"));

            assertEquals(200, httpPost(agentPort, "/shutdown", "").status);
            waitUntilUnreachable(agentPort, "/health", 8000);
            assertEquals("original", httpGet(probePort, "/ping"));
        } finally {
            process.destroy();
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly();
            }
        }
    }

    private static int waitForJsonPort(Path statusFile, Process process, Path logFile) throws Exception {
        long deadline = System.currentTimeMillis() + 20000L;
        while (System.currentTimeMillis() < deadline) {
            if (Files.isRegularFile(statusFile)) {
                try {
                    JsonNode node = MAPPER.readTree(statusFile.toFile());
                    if (node.has("port") && node.get("port").asInt() > 0) {
                        return node.get("port").asInt();
                    }
                } catch (Exception ignored) {
                    // status file may still be mid-write
                }
            }
            if (!process.isAlive()) {
                String log = Files.isRegularFile(logFile) ? new String(Files.readAllBytes(logFile), StandardCharsets.UTF_8) : "";
                throw new IllegalStateException("fixture exited early, code=" + process.exitValue() + " log=\n" + log);
            }
            Thread.sleep(50L);
        }
        String log = Files.isRegularFile(logFile) ? new String(Files.readAllBytes(logFile), StandardCharsets.UTF_8) : "";
        throw new IllegalStateException("timed out waiting for " + statusFile + " log=\n" + log);
    }

    private static void waitUntilUnreachable(int port, String path, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        Exception last = null;
        while (System.currentTimeMillis() < deadline) {
            try {
                httpGet(port, path);
                Thread.sleep(50L);
            } catch (Exception e) {
                last = e;
                return;
            }
        }
        throw new IllegalStateException("endpoint still reachable after shutdown: " + path, last);
    }

    private static String httpGet(int port, String path) throws Exception {
        HttpResult result = request(port, "GET", path, null);
        if (result.status != 200) {
            throw new IllegalStateException("GET " + path + " status=" + result.status + " body=" + result.body);
        }
        return result.body;
    }

    private static HttpResult httpPost(int port, String path, String body) throws Exception {
        return request(port, "POST", path, body);
    }

    private static HttpResult request(int port, String method, String path, String body) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection();
        connection.setConnectTimeout(3000);
        connection.setReadTimeout(5000);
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
        InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
        return new HttpResult(status, new String(readAll(stream), StandardCharsets.UTF_8));
    }

    private static byte[] readAll(InputStream input) throws Exception {
        if (input == null) {
            return new byte[0];
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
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
