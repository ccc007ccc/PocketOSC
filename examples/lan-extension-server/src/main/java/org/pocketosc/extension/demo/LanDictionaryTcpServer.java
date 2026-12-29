package org.pocketosc.extension.demo;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Inet4Address;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.jmdns.JmDNS;
import javax.jmdns.ServiceInfo;

/** Small plain-TCP provider implementing the PocketOSC LAN extension wire protocol. */
public final class LanDictionaryTcpServer implements AutoCloseable {
    private static final int MAGIC = 0x504f5845;
    private static final int PROTOCOL_VERSION = 1;
    private static final int API_VERSION = 1;
    private static final int MAX_PACKET_BYTES = 128 * 1024;
    private static final String EXTENSION_ID = "org.pocketosc.extension.dictionary-lan-demo";
    private static final Map<String, String> DICTIONARY = Map.of(
            "hello", "你好",
            "good morning", "早上好",
            "thank you", "谢谢");

    private final InetAddress bindAddress;
    private final int requestedPort;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Set<Socket> clients = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(
            4, 4, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(16));
    private volatile ServerSocket listener;
    private volatile Thread acceptThread;

    public LanDictionaryTcpServer(InetAddress bindAddress, int port) {
        if (!(bindAddress instanceof Inet4Address) || bindAddress.isAnyLocalAddress() || bindAddress.isMulticastAddress()) {
            throw new IllegalArgumentException("Bind to a concrete IPv4 interface address");
        }
        if (port < 0 || port > 65_535) throw new IllegalArgumentException("Port is outside 0..65535");
        this.bindAddress = bindAddress;
        this.requestedPort = port;
    }

    public synchronized int start() throws IOException {
        if (closed.get()) throw new IllegalStateException("Server has been closed");
        if (listener != null) throw new IllegalStateException("Server is already running");
        ServerSocket socket = new ServerSocket();
        socket.setReuseAddress(true);
        socket.bind(new InetSocketAddress(bindAddress, requestedPort), 8);
        listener = socket;
        acceptThread = new Thread(() -> accept(socket), "pocketosc-lan-extension-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
        return socket.getLocalPort();
    }

    private void accept(ServerSocket socket) {
        while (!closed.get()) {
            try {
                Socket client = socket.accept();
                client.setSoTimeout(120_000);
                clients.add(client);
                try {
                    workers.execute(() -> handle(client));
                } catch (RejectedExecutionException error) {
                    clients.remove(client);
                    try { client.close(); } catch (IOException ignored) { }
                }
            } catch (SocketException error) {
                if (!closed.get()) System.err.println("LAN extension listener stopped: " + error.getMessage());
                return;
            } catch (IOException error) {
                if (!closed.get()) System.err.println("LAN extension accept failed: " + error.getMessage());
            }
        }
    }

    private void handle(Socket socket) {
        try (socket;
             DataInputStream input = new DataInputStream(socket.getInputStream());
             DataOutputStream output = new DataOutputStream(socket.getOutputStream())) {
            if (input.readInt() != MAGIC || input.readInt() != PROTOCOL_VERSION ||
                    input.readInt() != API_VERSION || !readString(input, 96).equals(EXTENSION_ID)) {
                return;
            }
            Packet request = readPacket(input);
            if (request.type == 5) {
                translate(request.payload, output);
            } else if (request.type == 1) {
                writeError(output, "unsupported_capability", "This example only provides translation");
            } else {
                writeError(output, "unsupported_request", "The requested operation is not supported");
            }
        } catch (EOFException ignored) {
            // A peer may close the connection during a request.
        } catch (IOException error) {
            if (!closed.get()) System.err.println("LAN extension request failed: " + error.getMessage());
        } finally {
            clients.remove(socket);
        }
    }

    private static void translate(byte[] payload, DataOutputStream output) throws IOException {
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(payload))) {
            String text = readString(input, 16_384);
            String source = readNullableString(input, 64);
            String target = readString(input, 64);
            if (input.available() != 0) throw new IOException("Unexpected translation payload bytes");
            String result = DICTIONARY.getOrDefault(text.toLowerCase(Locale.ROOT), text);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream response = new DataOutputStream(bytes)) {
                writeString(response, result, 16_384);
                writeNullableString(response, source, 64);
                writeString(response, target, 64);
            }
            writePacket(output, 104, bytes.toByteArray());
        }
    }

    private static void writeError(DataOutputStream output, String code, String message) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream response = new DataOutputStream(bytes)) {
            writeString(response, code, 128);
            writeString(response, message, 2_048);
        }
        writePacket(output, 103, bytes.toByteArray());
    }

    private static Packet readPacket(DataInputStream input) throws IOException {
        int length = input.readInt();
        if (length < 1 || length > MAX_PACKET_BYTES) throw new IOException("Invalid packet size");
        int type = input.readUnsignedByte();
        byte[] payload = new byte[length - 1];
        input.readFully(payload);
        return new Packet(type, payload);
    }

    private static void writePacket(DataOutputStream output, int type, byte[] payload) throws IOException {
        if (payload.length + 1 > MAX_PACKET_BYTES) throw new IOException("Packet exceeds the 128 KiB limit");
        output.writeInt(payload.length + 1);
        output.writeByte(type);
        output.write(payload);
        output.flush();
    }

    private static String readNullableString(DataInputStream input, int maxChars) throws IOException {
        return input.readBoolean() ? readString(input, maxChars) : null;
    }

    private static String readString(DataInputStream input, int maxChars) throws IOException {
        int size = input.readInt();
        if (size < 0 || size > maxChars * 4) throw new IOException("Invalid UTF-8 string size");
        byte[] bytes = new byte[size];
        input.readFully(bytes);
        try {
            String value = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
            if (value.length() > maxChars) throw new IOException("String exceeds its character limit");
            return value;
        } catch (CharacterCodingException error) {
            throw new IOException("Invalid UTF-8 string", error);
        }
    }

    private static void writeNullableString(DataOutputStream output, String value, int maxChars) throws IOException {
        output.writeBoolean(value != null);
        if (value != null) writeString(output, value, maxChars);
    }

    private static void writeString(DataOutputStream output, String value, int maxChars) throws IOException {
        if (value.length() > maxChars) throw new IOException("String exceeds its character limit");
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > maxChars * 4) throw new IOException("String exceeds its UTF-8 byte limit");
        output.writeInt(bytes.length);
        output.write(bytes);
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        ServerSocket socket = listener;
        if (socket != null) {
            try { socket.close(); } catch (IOException ignored) { }
        }
        for (Socket client : clients) {
            try { client.close(); } catch (IOException ignored) { }
        }
        workers.shutdownNow();
    }

    private static final class Packet {
        private final int type;
        private final byte[] payload;

        private Packet(int type, byte[] payload) {
            this.type = type;
            this.payload = payload;
        }
    }

    public static void main(String[] arguments) throws Exception {
        String host = "127.0.0.1";
        int port = 47_470;
        for (int index = 0; index < arguments.length; index++) {
            String option = arguments[index];
            if (index + 1 >= arguments.length) {
                throw new IllegalArgumentException("Missing value for " + option);
            }
            String value = arguments[++index];
            switch (option) {
                case "--bind" -> host = value;
                case "--port" -> port = Integer.parseInt(value);
                default -> throw new IllegalArgumentException("Use --bind ADDRESS and --port PORT");
            }
        }
        LanDictionaryTcpServer server = new LanDictionaryTcpServer(InetAddress.getByName(host), port);
        JmDNS dnsSd = null;
        try (server) {
            int activePort = server.start();
            InetAddress address = InetAddress.getByName(host);
            if (!address.isLoopbackAddress()) {
                dnsSd = JmDNS.create(address);
                dnsSd.registerService(serviceInfo(activePort));
                System.out.println("Published _pocketosc-ext._tcp. on " + address.getHostAddress());
            }
            Runtime.getRuntime().addShutdownHook(new Thread(server::close));
            System.out.println("PocketOSC dictionary extension listening on " + host + ":" + activePort);
            new java.util.concurrent.CountDownLatch(1).await();
        } finally {
            if (dnsSd != null) dnsSd.close();
        }
    }

    static ServiceInfo serviceInfo(int port) throws IOException {
        Map<String, String> attributes = Map.of(
                "id", EXTENSION_ID,
                "name", "PocketOSC LAN Dictionary Demo",
                "version", "1.0.0",
                "api", "1",
                "caps", "translation",
                "runtime", "offline,lan",
                "langs", "en-US,zh-CN");
        return ServiceInfo.create("_pocketosc-ext._tcp.local.",
                "PocketOSC-EXT-" + EXTENSION_ID.substring(0, Math.min(49, EXTENSION_ID.length())),
                port, 0, 0, attributes);
    }
}
