package org.opendarts.app

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.opendarts.engine.Codec
import org.opendarts.engine.Match
import org.opendarts.engine.Opts
import org.opendarts.engine.Player
import java.io.File
import java.util.concurrent.Executors
import kotlin.random.Random

val COLORS = listOf("#c21f32", "#0e754c", "#1d5bb8", "#8f6300", "#7a3b8f", "#0d767d", "#bd4a12", "#48566a")
private const val ID = "abcdefghijklmnopqrstuvwxyz0123456789"
fun uid() = String(CharArray(8) { ID[Random.nextInt(ID.length)] })

/** [lens] is the id of the chosen camera, or empty for the normal one on the back, and [zoom] how far it is zoomed in. */
data class Settings(val voice: Boolean = true, val autoNext: Boolean = true, val pad: Boolean = false, val camera: Boolean = false, val lens: String = "", val zoom: Float = 1f, val relay: String = "")

/** Everything the app remembers, as small files in its private folder. Nothing leaves the phone. */
class Store(private val dir: File) {
    private val disk = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val past = File(dir, "matches")

    private fun read(name: String): JsonElement? = try { File(dir, "$name.json").takeIf { it.exists() }?.readText()?.let(Codec::parse) } catch (_: Exception) { null }
    private fun write(f: File, v: JsonElement) = disk.execute {
        // write next to it first, so that a dead battery never leaves half a file
        try { f.parentFile!!.mkdirs(); val t = File(f.path + ".new"); t.writeText(v.toString()); t.renameTo(f) } catch (_: java.io.IOException) {}
    }
    private fun write(name: String, v: JsonElement) = write(File(dir, "$name.json"), v)
    private fun <T> safe(or: T, f: () -> T): T = try { f() } catch (_: Exception) { or }

    private val settingsState = mutableStateOf(safe(Settings()) {
        val o = read("settings")?.jsonObject ?: return@safe Settings()
        fun yes(k: String, d: Boolean) = o[k]?.jsonPrimitive?.booleanOrNull ?: d
        fun text(k: String) = o[k]?.jsonPrimitive?.contentOrNull ?: ""
        Settings(yes("voice", true), yes("autoNext", true), yes("pad", false), yes("camera", false), text("lens"), o["zoom"]?.jsonPrimitive?.floatOrNull ?: 1f, text("relay"))
    })
    var settings: Settings
        get() = settingsState.value
        set(s) { settingsState.value = s; write("settings", buildJsonObject { put("voice", s.voice); put("autoNext", s.autoNext); put("pad", s.pad); put("camera", s.camera); put("lens", s.lens); put("zoom", s.zoom); put("relay", s.relay) }) }

    private val playersState = mutableStateOf(safe(emptyList<Player>()) { read("players")?.jsonArray?.map { Codec.player(it.jsonObject) } ?: emptyList() })
    var players: List<Player>
        get() = playersState.value
        set(v) { playersState.value = v; write("players", JsonArray(v.map(Codec::player))) }

    private val lineupState = mutableStateOf(safe(emptyList<String>()) { read("lineup")?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList() })
    /** Ids of the players who are in, in the order they throw. */
    var lineup: List<String>
        get() = lineupState.value
        set(v) { lineupState.value = v; write("lineup", JsonArray(v.map(::JsonPrimitive))) }

    private var opts = safe(emptyMap<String, Opts>()) { read("opts")?.jsonObject?.mapValues { Codec.opts(it.value.jsonObject) } ?: emptyMap() }
    var lastGame by mutableStateOf(safe("x01") { read("game")?.jsonPrimitive?.contentOrNull ?: "x01" }); private set
    fun optsOf(game: String): Opts = opts[game] ?: emptyMap()
    fun remember(game: String, o: Opts) {
        lastGame = game; opts = opts + (game to o)
        write("game", JsonPrimitive(game)); write("opts", JsonObject(opts.mapValues { Codec.opts(it.value) }))
    }

    /** The match that was open when the app was last used. */
    fun savedMatch(): Match? = safe(null) { (read("live") as? JsonObject)?.let(Codec::match) }
    fun saveMatch(m: Match?) = write("live", m?.let(Codec::match) ?: JsonNull)

    /** Finished matches, newest first. Null until they have been read. */
    var history by mutableStateOf<List<Match>?>(null); private set
    private fun file(id: String) = File(past, id.filter { it in ID }.take(40).ifEmpty { "x" } + ".json")
    fun loadHistory() = disk.execute {
        val all = past.listFiles { f -> f.name.endsWith(".json") }.orEmpty().mapNotNull { f -> safe(null) { Codec.match(Codec.parse(f.readText()).jsonObject) } }.sortedByDescending { it.at }
        main.post { history = all }
    }
    fun keep(ms: List<Match>) { ms.forEach { write(file(it.id), Codec.match(it)) }; loadHistory() }
    fun forget(id: String) { disk.execute { file(id).delete() }; loadHistory() }
    fun backup() = JsonArray(history.orEmpty().map(Codec::match)).toString()
    /** Returns how many matches were in the file, or null when it is not a backup. */
    fun restore(text: String): Int? = safe(null) { Codec.parse(text).jsonArray.mapNotNull { m -> safe(null) { Codec.match(m.jsonObject) } } }?.also(::keep)?.size
}
