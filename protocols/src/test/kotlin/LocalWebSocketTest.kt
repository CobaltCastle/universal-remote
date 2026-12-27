package io.github.rakiir.universalremote.protocols

import io.github.rakiir.universalremote.core.net.LocalEndpoint
import io.github.rakiir.universalremote.core.net.LocalWebSocket
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress

class LocalWebSocketTest {
    @Test fun fragmentsPingsLongMessagesAndClose() = runBlocking {
        val long = "x".repeat(40_000)
        val pong = java.util.concurrent.LinkedBlockingQueue<Pair<Int, String>>()
        FakeServer(plainServerSocket()) { socket ->
            val ws = FakeWebSocket(socket)
            ws.frame(0x01, "Hel".toByteArray())
            ws.frame(0x89, "p".toByteArray())
            ws.frame(0x80, "lo".toByteArray())
            pong += ws.receiveFrame()
            ws.send(ws.receive())
            ws.frame(0x88, byteArrayOf(3, -24))
            ws.receiveFrame()
        }.use { server ->
            LocalWebSocket.connect(LocalEndpoint(InetAddress.getLoopbackAddress(), server.port), "/", null).use { client ->
                assertEquals("Hello", client.receive(2_000))
                assertEquals(0xA to "p", pong.take())
                client.send(long)
                assertEquals(long, client.receive(2_000))
                assertTrue(runCatching { client.receive(2_000) }.exceptionOrNull() is IOException)
                assertTrue(!client.isOpen)
            }
        }
    }
}
