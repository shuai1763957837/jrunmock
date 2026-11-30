package com.vip.jmock.mock;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ControlPortsTest {
    @Test
    void suggestedPortSkipsWebConsolePort() {
        assertEquals(18681, ControlPorts.suggested(17));
        assertEquals(18681, ControlPorts.suggested(1017));
        assertEquals(18880, ControlPorts.suggested(217));
        assertEquals(18664, ControlPorts.suggested(1));
        assertEquals(18663, ControlPorts.suggested(0));
        assertEquals(19662, ControlPorts.suggested(999));
    }

    @Test
    void nextCandidateSkipsWebConsoleAndWraps() {
        assertEquals(18681, ControlPorts.nextCandidate(18679));
        assertEquals(18681, ControlPorts.nextCandidate(18680));
        assertEquals(1, ControlPorts.nextCandidate(65535));
    }

    @Test
    void bindLoopbackSkipsOccupiedPort() throws Exception {
        HttpServer occupied = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        occupied.start();
        int busy = occupied.getAddress().getPort();
        try {
            HttpServer server = ControlPorts.bindLoopback(busy);
            try {
                int actual = server.getAddress().getPort();
                assertNotEquals(busy, actual);
                assertNotEquals(ControlPorts.WEB_PORT, actual);
                assertTrue(actual > 0);
            } finally {
                server.stop(0);
            }
        } finally {
            occupied.stop(0);
        }
    }

    @Test
    void bindLoopbackEphemeralNeverUsesWebPort() throws Exception {
        HttpServer server = ControlPorts.bindLoopback(0);
        try {
            assertNotEquals(ControlPorts.WEB_PORT, server.getAddress().getPort());
        } finally {
            server.stop(0);
        }
    }
}
