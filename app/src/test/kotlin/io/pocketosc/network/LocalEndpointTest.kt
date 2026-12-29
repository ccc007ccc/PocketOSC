package io.pocketosc.network

import org.junit.Assert.*
import org.junit.Test

class LocalEndpointTest {
    @Test fun pasteReplacesBothFieldsOrNeither() {
        val endpoint = checkNotNull(pastedEndpoint(" 192.168.1.2:05123 "))
        assertEquals("192.168.1.2", endpoint.address.hostAddress)
        assertEquals(5123, endpoint.port)
        assertEquals(1, pastedEndpoint("10.0.0.3:1")?.port)
        assertEquals(65535, pastedEndpoint("127.0.0.1:65535")?.port)
        for (input in listOf("192.168.1.2", "127.0.0.1:0", "127.0.0.1:65536", "10.0.0.1:+9",
            "192.168.1.2:1:2", "172.32.0.1:5555", "10.00.0.1:5555", "1.1.1.1:9999",
            "localhost:5555", "http://10.0.0.1:5555", "10.0.0.1:５５５５", "10.0.0.1:5555/")) {
            assertNull(input, pastedEndpoint(input))
        }
    }
}
