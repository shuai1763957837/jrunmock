package com.vip.jmock.mock;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.BindException;
import java.net.InetSocketAddress;

/**
 * Default mock-agent control port: {@code 18663 + pid % 1000}, skipping the web console
 * port {@code 18680}. If the chosen port is already bound, the agent walks forward until
 * a free port is found and persists the actual port in the status file.
 */
final class ControlPorts {
    static final int DEFAULT_BASE = 18663;
    static final int WEB_PORT = 18680;
    static final int SEARCH_LIMIT = 1000;

    private ControlPorts() {
    }

    static int suggested(int pid) {
        int port = DEFAULT_BASE + Math.floorMod(pid, 1000);
        return skipWebPort(port);
    }

    static int skipWebPort(int port) {
        return port == WEB_PORT ? WEB_PORT + 1 : port;
    }

    static int nextCandidate(int port) {
        int next = port + 1;
        if (next > 65535) {
            next = 1;
        }
        if (next == 0) {
            next = 1;
        }
        return skipWebPort(next);
    }

    static HttpServer bindLoopback(int requested) throws IOException {
        if (requested == 0) {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            if (server.getAddress().getPort() == WEB_PORT) {
                server.stop(0);
                return bindLoopback(WEB_PORT + 1);
            }
            return server;
        }
        int candidate = skipWebPort(requested);
        BindException last = null;
        for (int i = 0; i < SEARCH_LIMIT; i++) {
            try {
                return HttpServer.create(new InetSocketAddress("127.0.0.1", candidate), 0);
            } catch (BindException e) {
                last = e;
                candidate = nextCandidate(candidate);
            }
        }
        if (last != null) {
            throw last;
        }
        throw new IOException("unable to bind control port starting from " + requested);
    }
}
