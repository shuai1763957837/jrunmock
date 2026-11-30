package com.vip.jmock.mock;

import com.vip.jmock.fixture.LifecycleTarget;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Independent test JVM entry: exposes {@link LifecycleTarget#echo()} over HTTP so the
 * parent test can observe weaving, disable/reset restore, and shutdown.
 */
public final class AgentLifecycleFixture {
    private AgentLifecycleFixture() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            throw new IllegalArgumentException("probe status file required");
        }
        Path statusFile = Paths.get(args[0]);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ping", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws java.io.IOException {
                byte[] body = new LifecycleTarget().echo().getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                OutputStream output = exchange.getResponseBody();
                output.write(body);
                output.close();
            }
        });
        server.start();
        int port = server.getAddress().getPort();
        Files.write(statusFile, ("{\"port\":" + port + "}").getBytes(StandardCharsets.UTF_8));
        Object lock = new Object();
        synchronized (lock) {
            lock.wait();
        }
    }
}
