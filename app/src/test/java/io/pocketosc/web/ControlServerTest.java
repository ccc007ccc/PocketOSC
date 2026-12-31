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
                     (peer, data, secure, photo) -> data)) {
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
                    (peer, data, secure, photo) -> { assertTrue(secure); calls.incrementAndGet(); return data; })) {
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

    private String photoRequest(ControlServer server, String path, String type, String ticket,
                                int length, byte[] body) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", Integer.parseInt(server.host.split(":")[1]))) {
            socket.setSoTimeout(2000);
            String message = "POST " + path + " HTTP/1.1\r\nHost: " + server.host + "\r\nOrigin: http://" + server.host
                    + "\r\nContent-Type: " + type + "\r\nContent-Length: " + length
                    + (ticket == null ? "" : "\r\nX-PocketOSC-Benchmark: " + ticket) + "\r\n\r\n";
            socket.getOutputStream().write(message.getBytes(StandardCharsets.US_ASCII));
            if (body != null) socket.getOutputStream().write(body);
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test public void photoUploadHasSeparateFramingAndClearsRequestBuffer() throws Exception {
        var image = new byte[8192];
        java.util.Arrays.fill(image, (byte) 7);
        var ticket = java.util.UUID.randomUUID().toString();
        var seen = new java.util.concurrent.atomic.AtomicReference<byte[]>();
        String path = "/benchmark-photo", jpeg = "image/jpeg";
        try (var server = new ControlServer(InetAddress.getByName("127.0.0.1"), 0, java.util.Map.of(),
                (peer, data, secure, photo) -> {
                    assertTrue(secure);
                    assertEquals(ticket, data);
                    assertArrayEquals(image, photo);
                    assertTrue(seen.compareAndSet(null, photo));
                    return "{}";
                })) {
            for (String invalid : new String[] {null, "", "invalid"}) {
                assertTrue(photoRequest(server, path, jpeg, invalid, 2, null).startsWith("HTTP/1.1 403"));
            }
            for (String type : new String[] {"application/json", "application/octet-stream", "image/png"}) {
                assertTrue(photoRequest(server, path, type, ticket, 2, null).startsWith("HTTP/1.1 400"));
            }
            for (int size : new int[] {0, 1_572_865}) {
                assertTrue(photoRequest(server, path, jpeg, ticket, size, null).startsWith("HTTP/1.1 400"));
            }
            assertTrue(photoRequest(server, "/api", jpeg, ticket, 2, null).startsWith("HTTP/1.1 400"));
            assertTrue(photoRequest(server, "/microphone", jpeg, ticket, 2, null).startsWith("HTTP/1.1 403"));
            assertNull(seen.get());
            assertTrue(photoRequest(server, path, jpeg, ticket, image.length, image).endsWith("{}"));
            assertArrayEquals(new byte[image.length], seen.get());
        }
    }

    @Test public void binaryMicUsesSeparateAuthenticatedEndpointAndReusesConnection() throws Exception {
        var first = InetAddress.getByName("127.0.0.1");
        var calls = new AtomicInteger();
        var stream = "decafbad".repeat(4);
        try (var server = new ControlServer(first, 0, java.util.Map.of(), (peer, text, secure, photo) -> text, null,
                (peer, id, sequence, window, audio, command) -> {
                    assertEquals(stream, id);
                    assertEquals(calls.getAndIncrement(), sequence);
                    assertEquals(sequence == 0 ? -1L : 42L, window);
                    assertArrayEquals(new byte[640], audio);
                    assertNull(command);
                    return "{}";
                })) {
            assertTrue(request(server, "POST /microphone", null, "127.0.0.1").startsWith("HTTP/1.1 403"));
            assertTrue(request(server, "POST /microphone", "unrelated", "127.0.0.1").startsWith("HTTP/1.1 403"));
            try (Socket socket = new Socket(first, Integer.parseInt(server.host.split(":")[1]))) {
                socket.setSoTimeout(3000);
                var out = socket.getOutputStream();
                var reader = new java.io.BufferedReader(new java.io.InputStreamReader(socket.getInputStream(),
                        StandardCharsets.US_ASCII));
                for (int i = 0; i < 3; i++) {
                    int length = i == 2 ? 639 : 640;
                    String headers = "POST /microphone HTTP/1.1\r\nHost: " + server.host + "\r\nOrigin: http://" + server.host
                            + "\r\nContent-Type: application/octet-stream\r\nContent-Length: " + length
                            + "\r\nX-PocketOSC-Stream: " + stream + "\r\nX-PocketOSC-Sequence: " + i
                            + (i == 1 ? "\r\nX-PocketOSC-Window: 42" : "") + "\r\n\r\n";
                    out.write(headers.getBytes(StandardCharsets.US_ASCII));
                    if (i < 2) out.write(new byte[length]);
                    String status = reader.readLine();
                    if (i == 2) {
                        assertTrue(status.startsWith("HTTP/1.1 400"));
                    } else {
                        assertTrue(status.startsWith("HTTP/1.1 200"));
                        while (!reader.readLine().isEmpty()) { }
                        assertEquals('{', reader.read());
                        assertEquals('}', reader.read());
                    }
                }
            }
            assertEquals(2, calls.get());
        }
    }
}
