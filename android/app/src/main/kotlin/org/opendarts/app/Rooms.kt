package org.opendarts.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.opendarts.engine.Codec
import org.opendarts.engine.Match
import org.opendarts.net.Codes
import org.opendarts.net.Relay
import org.opendarts.play.Move
import org.opendarts.vision.Tip
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import kotlin.math.min

enum class Role { NONE, HOST, GUEST }

/**
 * Rooms: several devices on one match. The device that opened the room owns the match. The others show it, play a seat in it,
 * or lend their camera as a second viewpoint. On the same Wi-Fi the phone itself passes the messages on, so no server is needed.
 * For playing from another place there is a small relay, see ../server.
 */
class Rooms(private val app: Context, private val store: Store, private val live: Live) {
    var role by mutableStateOf(Role.NONE); private set
    var code by mutableStateOf(""); private set
    /** What to type into a browser on the same Wi-Fi, for devices without the app. */
    var page by mutableStateOf(""); private set
    var connected by mutableStateOf(false); private set
    var error by mutableStateOf(""); private set
    /** player id -> device playing that seat from elsewhere */
    var seats by mutableStateOf(mapOf<String, String>()); private set
    var seat by mutableStateOf(""); private set
    var lending by mutableStateOf(false)
    /** What a second camera on the same board saw. */
    var onTips: (List<Tip>) -> Unit = {}

    private val me = uid()
    private val main = Handler(Looper.getMainLooper())
    private val http by lazy { OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).connectTimeout(8, TimeUnit.SECONDS).build() }
    private var socket: WebSocket? = null
    private var relay: Relay? = null
    private var url = ""
    private var tries = 0
    private var stash: Match? = null
    private var sent: Pair<Match?, Map<String, String>>? = null

    init {
        live.table.mine = ::mine
        live.listeners += { if (role == Role.HOST) state() }
    }

    /** Whether this device plays for that player. */
    fun mine(id: String) = if (role == Role.GUEST) seat == id else id !in seats

    private fun send(o: JsonObject) { socket?.send(o.toString()) }
    private fun msg(t: String, f: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}) = buildJsonObject { put("t", t); f() }
    private fun state(again: Boolean = false) {
        val now = live.match to seats
        if (!again && now == sent) return
        sent = now
        send(msg("state") { put("m", live.match?.let(Codec::match) ?: JsonNull); put("seats", JsonObject(seats.mapValues { JsonPrimitive(it.value) })) })
    }
    fun shareTips(tips: List<Tip>) {
        if (lending) send(msg("tips") { put("tips", JsonArray(tips.map { t -> buildJsonObject { put("x", t.x); put("y", t.y); put("conf", t.conf); put("ax", t.ax); put("ay", t.ay); if (t.hidden) put("hidden", true) } })) })
    }

    private fun connect() {
        val at = url
        socket = http.newWebSocket(Request.Builder().url(at).build(), object : WebSocketListener() {
            private fun here(ws: WebSocket, f: () -> Unit) { main.post { if (socket === ws) f() } }
            override fun onOpen(webSocket: WebSocket, response: Response) = here(webSocket) {
                tries = 0; connected = true; error = ""
                if (role == Role.HOST) state(true) else { send(msg("hi")); if (seat.isNotEmpty()) seatMsg(seat, true) }
            }
            override fun onMessage(webSocket: WebSocket, text: String) = here(webSocket) { try { heard(Codec.parse(text).jsonObject) } catch (_: Exception) { /* not one of ours */ } }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null); again(webSocket) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = again(webSocket)
            private fun again(ws: WebSocket) = here(ws) {
                connected = false
                if (tries > 0) error = "No connection to the room. Trying again."
                main.postDelayed({ if (socket === ws && url == at) connect() }, min(15000L, 500L shl min(tries++, 5)))
            }
        })
    }

    private fun tip(q: JsonObject): Tip {
        fun v(k: String) = q[k]?.jsonPrimitive?.doubleOrNull ?: 0.0
        return Tip(q["x"]!!.jsonPrimitive.double, q["y"]!!.jsonPrimitive.double, v("conf"), v("ax"), v("ay"), q["hidden"]?.jsonPrimitive?.booleanOrNull == true)
    }
    private fun heard(o: JsonObject) {
        val t = o["t"]!!.jsonPrimitive.content
        if (role == Role.HOST) when (t) {
            "hi" -> state(true)
            "seat" -> {
                val p = o["p"]!!.jsonPrimitive.content; val who = o["who"]!!.jsonPrimitive.content
                seats = if (o["on"]!!.jsonPrimitive.boolean) seats + (p to who) else if (seats[p] == who) seats - p else seats
                state()
            }
            "tips" -> onTips(o["tips"]!!.jsonArray.map { tip(it.jsonObject) })
            "move" -> if (o["who"]!!.jsonPrimitive.content in seats.values) {
                val m = o["m"]!!.jsonObject
                when (m["t"]!!.jsonPrimitive.content) {
                    "dart" -> live.throwDart(Codec.dart(m["d"]!!.jsonObject)); "next" -> live.table.next(); "undo" -> live.table.undoLast()
                    "fix" -> live.table.replaceDart(m["i"]!!.jsonPrimitive.int, Codec.dart(m["d"]!!.jsonObject))
                }
            }
        } else if (t == "state") {
            seats = o["seats"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content }
            live.table.set((o["m"] as? JsonObject)?.let(Codec::match))
        }
    }
    private fun move(m: Move) = send(msg("move") {
        put("who", me)
        put("m", buildJsonObject { when (m) { is Move.Throw -> { put("t", "dart"); put("d", Codec.dart(m.d)) }; is Move.Fix -> { put("t", "fix"); put("i", m.i); put("d", Codec.dart(m.d)) }; Move.Next -> put("t", "next"); Move.Undo -> put("t", "undo") } })
    })
    private fun seatMsg(p: String, on: Boolean) = send(msg("seat") { put("p", p); put("on", on); put("who", me) })

    private fun relayUrl(code: String) = store.settings.relay.trim().trimEnd('/').let { (if ("://" in it) it else "https://$it").replaceFirst("http", "ws") } + "/room/$code"

    /** The address of this phone on the home network. */
    private fun address(): ByteArray? = NetworkInterface.getNetworkInterfaces().asSequence().filter { it.isUp && !it.isLoopback && !it.isPointToPoint }.sortedBy { n -> listOf("wlan", "ap", "swlan", "eth").indexOfFirst { n.name.startsWith(it) }.let { if (it < 0) 9 else it } }
        .flatMap { it.inetAddresses.asSequence() }.filterIsInstance<Inet4Address>().map { it.address }.firstOrNull { Codes.home(it[0].toInt() and 255, it[1].toInt() and 255) }

    /** Opens a room on this Wi-Fi, or through the relay so that people elsewhere can join. */
    fun open(far: Boolean) {
        seats = emptyMap(); tries = 0; error = ""; sent = null
        if (far) {
            val r = SecureRandom(); code = Codes.random { r.nextInt(it) }; url = relayUrl(code); page = store.settings.relay.trim()
        } else try {
            val ip = address() ?: return fail("This phone is not on Wi-Fi. Connect to it first, or turn on the phone's hotspot and let the others join that.")
            val q = Relay({ name -> try { app.assets.open(name) } catch (_: java.io.IOException) { null } }, { Base64.encodeToString(it, Base64.NO_WRAP) }).also { it.start(Codes.PORTS) }
            relay = q; code = Codes.local(ip, q.port); url = "ws://127.0.0.1:${q.port}/room/$code"; page = ip.joinToString(".") { "${it.toInt() and 255}" } + ":${q.port}"
        } catch (e: java.io.IOException) { return fail("The room could not be opened: ${e.message}") }
        role = Role.HOST
        connect()
    }
    private fun fail(t: String) { error = t }

    fun join(text: String) {
        val c = text.trim().uppercase(); val near = Codes.address(c)
        if (near == null && store.settings.relay.isBlank()) return fail("That code is not from a phone on this Wi-Fi. Check it, or fill in the relay server below if the room was opened through one.")
        stash = live.match; error = ""; tries = 0; seat = ""; page = ""; code = c
        url = if (near != null) "ws://$near/room/$c" else relayUrl(c)
        role = Role.GUEST
        live.table.link = ::move
        live.table.set(null)
        connect()
    }
    fun take(p: String) {
        if (seat.isNotEmpty()) seatMsg(seat, false)
        seat = p
        if (p.isNotEmpty()) seatMsg(p, true)
        live.listeners.forEach { it() }
    }
    fun leave() {
        if (seat.isNotEmpty()) take("")
        val guest = role == Role.GUEST; val s = socket; val r = relay
        socket = null; relay = null; role = Role.NONE; code = ""; page = ""; connected = false; error = ""; seats = emptyMap(); lending = false
        s?.close(1000, null)
        if (r != null) Thread { r.close() }.start()
        if (guest) { live.table.link = null; live.table.set(stash) }
        stash = null
    }
}
