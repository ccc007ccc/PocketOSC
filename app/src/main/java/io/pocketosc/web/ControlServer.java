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
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLServerSocketFactory;
import javax.net.ssl.SSLSocket;

/** Local controller on one Wi-Fi address and, when available, the phone's loopback address. */
final class ControlServer implements AutoCloseable {
    interface Control {
        String request(InetAddress peer, String data, boolean secure, byte[] photo);
    }

    interface Microphone {
        String request(InetAddress peer, String stream, int sequence, long window, byte[] audio, String command);
    }

    private final ServerSocket server = new ServerSocket();
    private ServerSocket loopback;
    private ServerSocket secure;
    private final Microphone microphone;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(0, 8, 5, TimeUnit.SECONDS,
            new SynchronousQueue<>(), r -> new Thread(r, "PocketOSC-request"));
    private final Control control;
    private final Map<String, byte[]> assets;
    final String host;
    final String localHost;
    // First same-origin controller in this session owns it until closed.
    private InetAddress peer;
    private volatile boolean closed;

    ControlServer(InetAddress local, int port, Map<String, byte[]> assets, Control control) throws IOException {
        this(local, port, assets, control, null, null);
    }

    ControlServer(InetAddress local, int port, Map<String, byte[]> assets,
                  Control control, SSLServerSocketFactory tls,
                  Microphone microphone) throws IOException {
        this.assets = assets;
        this.microphone = microphone;
        this.control = control;
        try {
            if (!localAddress(local)) throw new IOException("需要局域网地址");
            server.setReuseAddress(true);
            bind(server, local, port);
            host = local.getHostAddress() + ":" + server.getLocalPort();
            if (!local.isLoopbackAddress()) openLoopback(server.getLocalPort());
            localHost = loopback == null ? null : "127.0.0.1:" + loopback.getLocalPort();
            if (tls != null) openSecure(local, port == 0 ? 0 : 8766, tls);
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

    private void openSecure(InetAddress local, int port, SSLServerSocketFactory factory) {
        try {
            secure = factory.createServerSocket();
            secure.setReuseAddress(true);
            bind(secure, local, port);
            new Thread(() -> listen(secure), "PocketOSC-https").start();
        } catch (IOException | RuntimeException error) {
            if (secure != null) try { secure.close(); } catch (IOException ignored) { }
            secure = null;
        }
    }

    int securePort() { return secure == null ? 0 : secure.getLocalPort(); }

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
            client.setTcpNoDelay(true);
            for (int remaining = 512; remaining > 0 && !closed; remaining--) {
                long end = System.nanoTime() + 3_000_000_000L;
                String request = line(in, end);
                var headers = new HashMap<String, String>();
                for (int i = 0; ; i++) {
                    if (i >= 48) return;
                    String value = line(in, end);
                    if (value.isEmpty()) break;
                    int colon = value.indexOf(':');
                    if (colon <= 0) return;
                    String key = value.substring(0, colon).toLowerCase(Locale.ROOT);
                    if (headers.put(key, value.substring(colon+1).trim()) != null) return;
                }
                if (!dispatch(client, request, headers, in, remaining > 1)) return;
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

    private boolean dispatch(Socket client, String request, Map<String, String> headers, InputStream in,
                             boolean reusable) throws IOException {
        String origin = headers.get("origin");
        String requestHost = headers.get("host");
        boolean tls = client instanceof SSLSocket;
        String expected = (tls ? "https://" : "http://") + requestHost;
        if (!allowedHost(client, requestHost) || (origin != null && !expected.equals(origin))
                || headers.containsKey("transfer-encoding")) {
            respond(client, 403, null); return false;
        }
        if (request.startsWith("GET /") && request.endsWith(" HTTP/1.1")) {
            String asset = request.substring(5, request.length() - 9);
            if (asset.isEmpty()) asset = "controller.html";
            // The in-memory asset manifest is the complete allowlist. Never read a request path from disk.
            if (!assets.containsKey(asset)) { respond(client, 404, null); return false; }
            String type = asset.endsWith(".js") ? "text/javascript" : asset.endsWith(".css") ? "text/css" : "text/html";
            respond(client, 200, assets.get(asset), type, false);
            return false;
        }
        boolean mic = request.equals("POST /microphone HTTP/1.1");
        boolean photo = request.equals("POST /benchmark-photo HTTP/1.1");
        if (!mic && !photo && !request.equals("POST /api HTTP/1.1")) { respond(client, 404, null); return false; }
        if (!expected.equals(origin)) { respond(client, 403, null); return false; }
        String stream = headers.getOrDefault("x-pocketosc-stream", "");
        boolean secureRequest = tls || (client.getLocalAddress().isLoopbackAddress() && client.getInetAddress().isLoopbackAddress());
        if (mic && (microphone == null || !stream.matches("[0-9a-f]{32}") || !secureRequest)) {
            respond(client, 403, null); return false;
        }
        String photoTicket = headers.getOrDefault("x-pocketosc-benchmark", "");
        if (photo && (!secureRequest || !photoTicket.matches("[a-f0-9-]{36}"))) {
            respond(client, 403, null); return false;
        }
        String type = headers.get("content-type");
        boolean audio = mic && "application/octet-stream".equals(type);
        String length = headers.getOrDefault("content-length", "");
        String number = headers.getOrDefault("x-pocketosc-sequence", "");
        String window = headers.get("x-pocketosc-window");
        // The JPEG endpoint has its own size cap. API and audio requests keep the small limit.
        if (!length.matches(photo ? "[0-9]{1,7}" : "[0-9]{1,4}") ||
                Integer.parseInt(length) > (photo ? 1_572_864 : 6144) ||
                (window != null && (!audio || !window.matches("[0-9]{1,12}"))) ||
                (audio ? !number.matches("[0-9]{1,9}") : !(photo ? "image/jpeg" : "application/json").equals(type))) {
            respond(client, 400, null); return false;
        }
        int bytes = Integer.parseInt(length);
        if (bytes == 0 || audio && bytes % 640 != 0) { respond(client, 400, null); return false; }
        byte[] data = new byte[bytes];
        String response;
        try {
            new java.io.DataInputStream(in).readFully(data);
            if (closed) return false;
            if (!claim(client.getInetAddress())) { respond(client, 409, null); return false; }
            if (mic) {
                response = microphone.request(client.getInetAddress(), stream, audio ? Integer.parseInt(number) : -1,
                        window == null ? -1L : Long.parseLong(window),
                        audio ? data : null, audio ? null : new String(data, StandardCharsets.UTF_8));
            } else if (photo) {
                response = control.request(client.getInetAddress(), photoTicket, true, data);
            } else {
                response = control.request(client.getInetAddress(), new String(data, StandardCharsets.UTF_8), secureRequest, null);
            }
        } finally {
            if (audio || photo) Arrays.fill(data, (byte) 0);
        }
        if (response == null) { respond(client, 503, null); return false; }
        // Keep audio batches on a single low-latency connection, avoiding a handshake per packet.
        boolean reuse = reusable && !closed && (tls || mic) && !"close".equalsIgnoreCase(headers.get("connection"));
        respond(client, 200, response.getBytes(StandardCharsets.UTF_8), "application/json", reuse);
        return reuse;
    }

    private boolean allowedHost(Socket client, String value) {
        var address = client.getLocalAddress();
        int port = client.getLocalPort();
        return (address.getHostAddress() + ":" + port).equals(value)
                || (address.isLoopbackAddress() && ("localhost:" + port).equals(value));
    }

    private void respond(Socket socket, int status, byte[] body) throws IOException {
        respond(socket, status, body, "application/json", false);
    }

    private void respond(Socket socket, int status, byte[] body, String type, boolean reuse) throws IOException {
        var stream = socket.getOutputStream();
        String headers = "HTTP/1.1 " + status + (status == 200 ? " OK" : " Error")
                + "\r\nConnection: " + (reuse ? "keep-alive" : "close")
                + "\r\nPermissions-Policy: microphone=(self), camera=()"
                + "\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer"
                + "\r\nContent-Security-Policy: default-src 'none'; script-src 'self'; style-src 'self';"
                + " worker-src 'self'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'"
                + "\r\nX-Content-Type-Options: nosniff\r\nContent-Type: " + type + "; charset=utf-8"
                + "\r\nContent-Length: " + (body == null ? 0 : body.length) + "\r\n\r\n";
        stream.write(headers.getBytes(StandardCharsets.US_ASCII));
        if (body != null) stream.write(body);
        stream.flush();
    }

    @Override public void close() {
        closed = true;
        if (secure != null) try { secure.close(); } catch (IOException ignored) { }
        try { server.close(); } catch (IOException ignored) { }
        if (loopback != null) try { loopback.close(); } catch (IOException ignored) { }
        // The browser can close its own session. Let its last response finish.
        // Other requests are rejected by closed and RemotePanel's generation check.
        workers.shutdown();
    }
}
