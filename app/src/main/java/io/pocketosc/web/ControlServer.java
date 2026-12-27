package io.pocketosc.web;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.BindException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;

/** Local controller on one Wi-Fi address and, when available, the phone's loopback address. */
final class ControlServer implements AutoCloseable {
    private final ServerSocket server = new ServerSocket();
    private ServerSocket loopback;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(0, 4, 5, TimeUnit.SECONDS,
            new SynchronousQueue<>(), r -> new Thread(r, "PocketOSC-request"));
    private final BiFunction<InetAddress, String, String> control;
    private final Map<String, byte[]> assets;
    final String host;
    final String localHost;
    // First same-origin controller in this session owns it until closed.
    private InetAddress peer;
    private volatile boolean closed;

    ControlServer(InetAddress local, int port, Map<String, byte[]> assets, BiFunction<InetAddress, String, String> control) throws IOException {
        this.assets = assets;
        this.control = control;
        try {
            if (!localAddress(local)) throw new IOException("需要局域网地址");
            server.setReuseAddress(true);
            bind(server, local, port);
            host = local.getHostAddress() + ":" + server.getLocalPort();
            if (!local.isLoopbackAddress()) openLoopback(server.getLocalPort());
            localHost = loopback == null ? null : "127.0.0.1:" + loopback.getLocalPort();
            new Thread(() -> listen(server), "PocketOSC-web").start();
            if (loopback != null) new Thread(() -> listen(loopback), "PocketOSC-local-web").start();
        } catch (IOException | RuntimeException error) {
            close();
            throw error;
        }
    }

    private static void bind(ServerSocket socket, InetAddress address, int port) throws IOException {
        try { socket.bind(new InetSocketAddress(address, port), 6); }
        catch (BindException busy) {
            if (port == 0) throw busy;
            socket.bind(new InetSocketAddress(address, 0), 6);
        }
    }

    private void openLoopback(int port) {
        try {
            loopback = new ServerSocket();
            loopback.setReuseAddress(true);
            bind(loopback, InetAddress.getByName("127.0.0.1"), port);
        } catch (IOException | SecurityException ignored) {
            if (loopback != null) try { loopback.close(); } catch (IOException closeError) { }
            loopback = null;
        }
    }

    static boolean localAddress(InetAddress ip) {
        return ip instanceof Inet4Address && (ip.isSiteLocalAddress() || ip.isLoopbackAddress());
    }

    private void listen(ServerSocket listener) {
        try {
            while (!closed) {
                Socket client = listener.accept();
                try {
                    if (!localAddress(client.getInetAddress())) client.close();
                    else workers.execute(() -> serve(client));
                } catch (java.util.concurrent.RejectedExecutionException busy) {
                    client.close();
                }
            }
        } catch (IOException stopped) {
            if (listener == server) close();
        }
    }

    private synchronized boolean claim(InetAddress address) {
        if (closed) return false;
        if (peer == null) peer = address;
        return peer.equals(address);
    }

    private void serve(Socket client) {
        try (client) {
            client.setSoTimeout(1800);
            InputStream in = new BufferedInputStream(client.getInputStream());
            long end = System.nanoTime() + 3_000_000_000L;
            String request = line(in, end);
            var headers = new HashMap<String, String>();
            for (int i = 0; i < 48; i++) {
                String value = line(in, end);
                if (value.isEmpty()) { dispatch(client, request, headers, in); return; }
                int colon = value.indexOf(':');
                if (colon <= 0) return;
                String key = value.substring(0, colon).toLowerCase(Locale.ROOT);
                if (headers.put(key, value.substring(colon+1).trim()) != null) return;
            }
        } catch (IOException | RuntimeException ignored) {
            // A browser can cancel a poll when its tab is suspended.
        }
    }

    private static String line(InputStream input, long end) throws IOException {
        var bytes = new ByteArrayOutputStream();
        while (bytes.size() < 4096 && System.nanoTime() - end < 0) {
            int b = input.read();
            if (b < 0) break;
            if (b == '\n') return bytes.toString("US-ASCII").trim();
            bytes.write(b);
        }
        throw new IOException("Incomplete HTTP header");
    }

    private void dispatch(Socket client, String request, HashMap<String, String> headers, InputStream in)
            throws IOException {
        String origin = headers.get("origin");
        String requestHost = headers.get("host");
        if (!allowedHost(client, requestHost) || (origin != null && !origin.equals("http://" + requestHost))
                || headers.containsKey("transfer-encoding")) {
            respond(client, 403, null); return;
        }
        String asset = switch (request) {
            case "GET / HTTP/1.1" -> "controller.html";
            case "GET /controller.css HTTP/1.1" -> "controller.css";
            case "GET /controller.js HTTP/1.1" -> "controller.js";
            case "GET /controller-i18n.js HTTP/1.1" -> "controller-i18n.js";
            default -> null;
        };
        if (asset != null) {
            String type = asset.endsWith(".js") ? "text/javascript" : asset.endsWith(".css") ? "text/css" : "text/html";
            respond(client, 200, assets.get(asset), type);
            return;
        }
        if (!request.equals("POST /api HTTP/1.1")) { respond(client, 404, null); return; }
        if (!("http://" + requestHost).equals(origin)) { respond(client, 403, null); return; }
        String length = headers.getOrDefault("content-length", "");
        if (!length.matches("[0-9]{1,4}") || Integer.parseInt(length) > 6144
                || !"application/json".equals(headers.get("content-type"))) {
            respond(client, 400, null); return;
        }
        byte[] data = new byte[Integer.parseInt(length)];
        new java.io.DataInputStream(in).readFully(data);
        if (closed) return;
        if (!claim(client.getInetAddress())) { respond(client, 409, null); return; }
        String response = control.apply(client.getInetAddress(), new String(data, StandardCharsets.UTF_8));
        if (response == null) respond(client, 503, null);
        else respond(client, 200, response.getBytes(StandardCharsets.UTF_8));
    }

    private boolean allowedHost(Socket client, String value) {
        var address = client.getLocalAddress();
        int port = client.getLocalPort();
        return (address.getHostAddress() + ":" + port).equals(value)
                || (address.isLoopbackAddress() && ("localhost:" + port).equals(value));
    }

    private void respond(Socket socket, int status, byte[] body) throws IOException {
        respond(socket, status, body, "application/json");
    }

    private void respond(Socket socket, int status, byte[] body, String type) throws IOException {
        var stream = socket.getOutputStream();
        String headers = "HTTP/1.1 " + status + (status == 200 ? " OK" : " Error")
                + "\r\nConnection: close\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer"
                + "\r\nContent-Security-Policy: default-src 'none'; script-src 'self'; style-src 'self';"
                + " connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'"
                + "\r\nX-Content-Type-Options: nosniff\r\nContent-Type: " + type + "; charset=utf-8"
                + "\r\nContent-Length: " + (body == null ? 0 : body.length) + "\r\n\r\n";
        stream.write(headers.getBytes(StandardCharsets.US_ASCII));
        if (body != null) stream.write(body);
    }

    @Override public void close() {
        closed = true;
        try { server.close(); } catch (IOException ignored) { }
        if (loopback != null) try { loopback.close(); } catch (IOException ignored) { }
        // The browser can close its own session. Let its last response finish.
        // Other requests are rejected by closed and RemotePanel's generation check.
        workers.shutdown();
    }
}
