package org.opendarts.net

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.WebSocket
import java.util.Base64
import java.util.concurrent.CompletionStage
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RelayTest {
    private val http = HttpClient.newHttpClient()
    private class Box : WebSocket.Listener {
        val got = LinkedBlockingQueue<String>(); private val part = StringBuilder()
        override fun onText(ws: WebSocket, d: CharSequence, last: Boolean): CompletionStage<*>? { part.append(d); if (last) { got += part.toString(); part.clear() }; ws.request(1); return null }
        fun next() = got.poll(3, TimeUnit.SECONDS)
    }
    private fun Relay.join(room: String, b: Box) = http.newWebSocketBuilder().buildAsync(URI("ws://127.0.0.1:$port/room/$room"), b).get(3, TimeUnit.SECONDS)
    private fun relay() = Relay({ if (it == "index.html") "<p>hi".byteInputStream() else null }, { Base64.getEncoder().encodeToString(it) }).apply { start(listOf(0)) }

    @Test fun passesMessagesInsideARoom() = relay().use { r ->
        val a = Box(); val b = Box(); val c = Box(); val wa = r.join("ABCD", a); r.join("ABCD", b); r.join("WXYZ", c)
        val long = "x".repeat(150_000)
        wa.sendText("hello", true).get(); wa.sendText(long.take(70_000), false).get(); wa.sendText(long.drop(70_000), true).get()
        assertEquals("hello", b.next()); assertEquals(long, b.next())
        assertEquals(0, a.got.size); assertEquals(0, c.got.size)
    }
    @Test fun handsOutTheWebVersion() = relay().use { r ->
        fun get(p: String) = http.send(HttpRequest.newBuilder(URI("http://127.0.0.1:${r.port}$p")).build(), HttpResponse.BodyHandlers.ofString())
        assertEquals("<p>hi", get("/").body()); assertEquals("text/html; charset=utf-8", get("/").headers().firstValue("content-type").get())
        assertEquals(404, get("/nope.js").statusCode()); assertEquals(404, get("/../index.html").statusCode())
    }
    @Test fun codesHoldAnAddress() {
        for ((ip, port) in listOf(listOf(192, 168, 1, 20) to 4747, listOf(10, 255, 0, 1) to 4752, listOf(172, 16, 9, 250) to 4749)) {
            val code = Codes.local(ip.map { it.toByte() }.toByteArray(), port)
            assertEquals(7, code.length); assertEquals("${ip.joinToString(".")}:$port", Codes.address(code))
        }
        assertNull(Codes.address(Codes.local(byteArrayOf(8, 8, 8, 8), 4747))) // not a home network
        assertNull(Codes.address("ABCDEF")); assertNull(Codes.address("ABCDEF0"))
    }
}
