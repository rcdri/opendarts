package org.opendarts.net

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import kotlin.concurrent.thread

private const val MAX_MESSAGE = 256 * 1024
private const val MAX_DEVICES = 24
private const val PER_SECOND = 40
private const val MAGIC = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
private val ROOM = Regex("/room/([A-Z0-9]{4,8})")
private val TYPES = mapOf("html" to "text/html; charset=utf-8", "js" to "text/javascript", "css" to "text/css", "svg" to "image/svg+xml", "png" to "image/png", "jpg" to "image/jpeg", "json" to "application/json", "woff2" to "font/woff2", "webmanifest" to "application/manifest+json")

/**
 * A tiny web server inside the app. It does the same job as server/server.js: it passes messages between the devices in a
 * room, and hands out the web version, so any browser on the same Wi-Fi can be a scoreboard. Nothing leaves the network.
 * [file] opens a file of the web version and may return null. [encode] is Base64, which old Android versions keep in another place.
 */
class Relay(private val file: (String) -> InputStream?, private val encode: (ByteArray) -> String) : AutoCloseable {
    private inner class Peer(val room: String, val socket: Socket, val out: OutputStream) {
        private var left = PER_SECOND
        private var since = 0L
        fun mayTalk(): Boolean { val now = System.nanoTime(); if (now - since > 1_000_000_000) { left = PER_SECOND; since = now }; return left-- > 0 }
        fun send(op: Int, d: ByteArray) {
            val n = d.size
            val head = when { n < 126 -> byteArrayOf((128 or op).toByte(), n.toByte()); n < 65536 -> byteArrayOf((128 or op).toByte(), 126, (n shr 8).toByte(), n.toByte()); else -> byteArrayOf((128 or op).toByte(), 127, 0, 0, 0, 0, (n shr 24).toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte()) }
            try { synchronized(out) { out.write(head + d); out.flush() } } catch (_: IOException) { socket.close() }
        }
    }

    private val server = ServerSocket()
    private val peers = ArrayList<Peer>()
    private val open = HashSet<Socket>()
    val port get() = server.localPort

    /** Listens on the first free port of [ports]. */
    fun start(ports: Iterable<Int>) {
        server.reuseAddress = true
        var last: IOException? = null
        for (p in ports) try { server.bind(InetSocketAddress(p)); last = null; break } catch (e: IOException) { last = e }
        last?.let { throw it }
        thread(name = "relay", isDaemon = true) {
            while (!server.isClosed) {
                val s = try { server.accept() } catch (_: IOException) { break }
                val ok = synchronized(open) { open.size < 2 * MAX_DEVICES && open.add(s) }
                if (!ok) { s.close(); continue }
                thread(name = "relay device", isDaemon = true) { try { s.use(::serve) } catch (_: IOException) {} finally { synchronized(open) { open.remove(s) } } }
            }
        }
    }

    private fun InputStream.line(): String? {
        val b = StringBuilder()
        while (true) { val c = read(); if (c < 0) return null; if (c == 10) return b.trimEnd('\r').toString(); if (b.length > 8000) throw IOException("Line too long"); b.append(c.toChar()) }
    }

    private fun serve(s: Socket) {
        s.soTimeout = 15000; s.tcpNoDelay = true
        val input = DataInputStream(s.getInputStream().buffered()); val out = s.getOutputStream().buffered()
        while (true) {
            val (method, target) = input.line()?.split(' ')?.takeIf { it.size == 3 } ?: return
            val head = HashMap<String, String>()
            while (true) { val l = input.line() ?: return; if (l.isEmpty()) break; if (head.size > 60) return; head[l.substringBefore(':').trim().lowercase()] = l.substringAfter(':').trim() }
            val path = target.substringBefore('?'); val room = ROOM.matchEntire(path)?.groupValues?.get(1); val key = head["sec-websocket-key"]
            if (room != null && key != null) {
                out.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: ${encode(MessageDigest.getInstance("SHA-1").digest((key + MAGIC).toByteArray()))}\r\n\r\n".toByteArray()); out.flush()
                return talk(Peer(room, s, out), input)
            }
            val name = path.trim('/').ifEmpty { "index.html" }; val get = method == "GET"
            val body = if ((get || method == "HEAD") && ".." !in name && '%' !in name) file(name)?.use { it.readBytes() } else null
            val b = body ?: "Not found".toByteArray()
            out.write("HTTP/1.1 ${if (body != null) "200 OK" else "404 Not Found"}\r\nContent-Type: ${if (body == null) "text/plain" else TYPES[name.substringAfterLast('.')] ?: "application/octet-stream"}\r\nContent-Length: ${b.size}\r\nCache-Control: no-cache\r\nX-Content-Type-Options: nosniff\r\n\r\n".toByteArray())
            if (get) out.write(b)
            out.flush()
            if (head["connection"].equals("close", true)) return
        }
    }

    private fun talk(me: Peer, input: DataInputStream) {
        synchronized(peers) { if (peers.count { it.room == me.room } >= MAX_DEVICES) return; peers += me }
        try {
            me.socket.soTimeout = 40000
            val text = ByteArrayOutputStream(); var isText = false; var quiet = false
            while (true) {
                val a = try { input.readUnsignedByte() } catch (e: java.net.SocketTimeoutException) { if (quiet) return; quiet = true; me.send(9, ByteArray(0)); continue }
                quiet = false
                val l = input.readUnsignedByte(); val op = a and 15
                if (l and 128 == 0) return // browsers always mask
                val n = when (val q = l and 127) { 126 -> input.readUnsignedShort().toLong(); 127 -> input.readLong(); else -> q.toLong() }
                if (n < 0 || n + text.size() > MAX_MESSAGE) return
                val mask = ByteArray(4).also(input::readFully); val d = ByteArray(n.toInt()).also(input::readFully)
                for (i in d.indices) d[i] = (d[i].toInt() xor mask[i and 3].toInt()).toByte()
                when (op) {
                    8 -> { me.send(8, d.copyOf(minOf(2, d.size))); return }
                    9 -> me.send(10, d)
                    0, 1, 2 -> {
                        if (op != 0) { text.reset(); isText = op == 1 }
                        text.write(d)
                        if (a and 128 != 0) {
                            val m = text.toByteArray(); text.reset()
                            if (isText && me.mayTalk()) synchronized(peers) { peers.filter { it !== me && it.room == me.room } }.forEach { it.send(1, m) }
                        }
                    }
                }
            }
        } finally { synchronized(peers) { peers -= me } }
    }

    override fun close() { server.close(); synchronized(open) { open.toList() }.forEach { it.close() } }
}

/** Room codes. Six letters go through a relay on the internet. Seven letters are the address of a phone on the same Wi-Fi. */
object Codes {
    const val LETTERS = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
    const val PORT = 4747
    val PORTS = PORT until PORT + 6

    fun random(pick: (Int) -> Int) = String(CharArray(6) { LETTERS[pick(LETTERS.length)] })
    fun local(ip: ByteArray, port: Int): String {
        var v = (port - PORT).toLong()
        for (b in ip) v = v shl 8 or (b.toLong() and 255)
        return String(CharArray(7) { LETTERS[(v % LETTERS.length).toInt()].also { v /= LETTERS.length } })
    }
    /** "192.168.1.20:4747", or null when this is not such a code. Only addresses inside a home network count. */
    fun address(code: String): String? {
        if (code.length != 7 || code.any { it !in LETTERS }) return null
        val v = code.foldRight(0L) { c, a -> a * LETTERS.length + LETTERS.indexOf(c) }
        val ip = List(4) { v shr (24 - 8 * it) and 255 }; val port = PORT + (v shr 32).toInt()
        return if (port in PORTS && home(ip[0].toInt(), ip[1].toInt())) ip.joinToString(".") + ":$port" else null
    }
    fun home(a: Int, b: Int) = a == 10 || a == 192 && b == 168 || a == 172 && b in 16..31 || a == 169 && b == 254 || a == 100 && b in 64..127
}
