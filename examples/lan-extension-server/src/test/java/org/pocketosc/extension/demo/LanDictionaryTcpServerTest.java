package org.pocketosc.extension.demo;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import javax.jmdns.ServiceInfo;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class LanDictionaryTcpServerTest {
    @Test public void publishesThePocketOscDnsSdTypeAndRequiredTxtAttributes() throws Exception {
        ServiceInfo info = LanDictionaryTcpServer.serviceInfo(47_470);

        assertEquals("_pocketosc-ext._tcp.local.", info.getType());
        assertEquals("PocketOSC-EXT-org.pocketosc.extension.dictionary-lan-demo", info.getName());
        assertEquals(47_470, info.getPort());
        assertEquals("org.pocketosc.extension.dictionary-lan-demo", info.getPropertyString("id"));
        assertEquals("1", info.getPropertyString("api"));
        assertEquals("translation", info.getPropertyString("caps"));
        assertEquals("offline,lan", info.getPropertyString("runtime"));
    }

    @Test public void translatesUsingThePocketOscLanWireFormat() throws Exception {
        try (LanDictionaryTcpServer server = new LanDictionaryTcpServer(InetAddress.getLoopbackAddress(), 0)) {
            int port = server.start();
            try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), port)) {
                DataOutputStream output = new DataOutputStream(socket.getOutputStream());
                output.writeInt(0x504f5845);
                output.writeInt(1);
                output.writeInt(1);
                writeString(output, "org.pocketosc.extension.dictionary-lan-demo");
                ByteArrayOutputStream requestBytes = new ByteArrayOutputStream();
                try (DataOutputStream request = new DataOutputStream(requestBytes)) {
                    writeString(request, "hello");
                    request.writeBoolean(false);
                    writeString(request, "zh-CN");
                }
                writePacket(output, 5, requestBytes.toByteArray());

                DataInputStream input = new DataInputStream(socket.getInputStream());
                int packetSize = input.readInt();
                assertEquals(104, input.readUnsignedByte());
                byte[] responseBytes = new byte[packetSize - 1];
                input.readFully(responseBytes);
                try (DataInputStream response = new DataInputStream(new ByteArrayInputStream(responseBytes))) {
                    assertEquals("你好", readString(response));
                    assertEquals(null, response.readBoolean() ? readString(response) : null);
                    assertEquals("zh-CN", readString(response));
                    assertEquals(0, response.available());
                }
            }
        }
    }

    @Test public void unsupportedCapabilityReturnsAProtocolError() throws Exception {
        try (LanDictionaryTcpServer server = new LanDictionaryTcpServer(InetAddress.getLoopbackAddress(), 0)) {
            try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.start())) {
                DataOutputStream output = new DataOutputStream(socket.getOutputStream());
                output.writeInt(0x504f5845);
                output.writeInt(1);
                output.writeInt(1);
                writeString(output, "org.pocketosc.extension.dictionary-lan-demo");
                writePacket(output, 1, new byte[0]);

                DataInputStream input = new DataInputStream(socket.getInputStream());
                int packetSize = input.readInt();
                assertEquals(103, input.readUnsignedByte());
                byte[] responseBytes = new byte[packetSize - 1];
                input.readFully(responseBytes);
                try (DataInputStream response = new DataInputStream(new ByteArrayInputStream(responseBytes))) {
                    assertEquals("unsupported_capability", readString(response));
                    assertEquals("This example only provides translation", readString(response));
                    assertEquals(0, response.available());
                }
            }
        }
    }

    private static void writeString(DataOutputStream output, String value) throws Exception {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        output.writeInt(bytes.length);
        output.write(bytes);
    }

    private static void writePacket(DataOutputStream output, int type, byte[] payload) throws Exception {
        output.writeInt(payload.length + 1);
        output.writeByte(type);
        output.write(payload);
        output.flush();
    }

    private static String readString(DataInputStream input) throws Exception {
        byte[] bytes = new byte[input.readInt()];
        input.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
