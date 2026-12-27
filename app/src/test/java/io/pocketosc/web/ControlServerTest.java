package io.pocketosc.web;

import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class ControlServerTest {
    @Test public void acceptsPrivateWifiAndLoopbackAddressesOnly() throws Exception {
        for (String ip : new String[]{"192.168.1.4", "10.0.0.5", "172.31.254.2", "127.0.0.1"}) {
            assertTrue(ip, ControlServer.localAddress(InetAddress.getByName(ip)));
        }
        for (String ip : new String[]{"0.0.0.0", "172.32.0.1", "203.0.113.4", "::1"}) {
            assertFalse(ip, ControlServer.localAddress(InetAddress.getByName(ip)));
        }
    }

    private String request(ControlServer server, String method, String origin, String ip) throws Exception {
        try (Socket socket = new Socket()) {
            socket.bind(new java.net.InetSocketAddress(InetAddress.getByName(ip), 0));
            socket.connect(new java.net.InetSocketAddress("127.0.0.1", Integer.parseInt(server.host.split(":")[1])), 2000);
            socket.setSoTimeout(2000);
            String message = method + " HTTP/1.1\r\nHost: " + server.host + "\r\n"
                    + (origin == null ? (method.startsWith("GET") ? "" : "Origin: http://" + server.host + "\r\n") : "Origin: http://" + origin + "\r\n")
                    + "Content-Type: application/json\r\nContent-Length: 2\r\n\r\n{}";
            socket.getOutputStream().write(message.getBytes(StandardCharsets.UTF_8));
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test public void busyPortFallsBackToAReachableLoopbackServer() throws Exception {
        var loopback = InetAddress.getByName("127.0.0.1");
        try (var occupied = new java.net.ServerSocket(0, 1, loopback);
             var server = new ControlServer(loopback, occupied.getLocalPort(),
                     java.util.Map.of("controller.html", "PocketOSC".getBytes(StandardCharsets.UTF_8)),
                     (peer, data) -> data)) {
            assertNotEquals("127.0.0.1:" + occupied.getLocalPort(), server.host);
            assertTrue(request(server, "GET /", null, "127.0.0.1").endsWith("PocketOSC"));
        }
    }

    @Test public void reconnectWithoutPromptAndRejectOtherDevicesUntilReopened() throws Exception {
        var calls = new AtomicInteger();
        String first = "127.0.0.1", second = "127.0.0.2";
        for (int i = 0; i < 2; i++) {
            var assets = java.util.Map.of("controller.html", "page".getBytes(), "controller.js", "script".getBytes(),
                    "controller.css", "style".getBytes(), "controller-i18n.js", "locale".getBytes());
            try (var server = new ControlServer(InetAddress.getByName(first), 0, assets,
                    (peer, data) -> { calls.incrementAndGet(); return data; })) {
                assertTrue(request(server, "GET /", null, second).endsWith("page"));
                assertTrue(request(server, "GET /controller.js", null, second).contains("Content-Type: text/javascript"));
                assertTrue(request(server, "GET /controller-i18n.js", null, second).endsWith("locale"));
                assertTrue(request(server, "GET /controller.css", null, second).contains("Content-Type: text/css"));
                assertTrue(request(server, "GET /other", null, second).startsWith("HTTP/1.1 404"));
                assertTrue(request(server, "POST /api", "elsewhere", second).startsWith("HTTP/1.1 403"));
                for (int reload = 0; reload < 3; reload++) {
                    assertTrue(request(server, "POST /api", server.host, first).endsWith("{}"));
                }
                assertTrue(request(server, "POST /api", server.host, second).startsWith("HTTP/1.1 409"));
            }
        }
        assertEquals(6, calls.get());
    }
}
