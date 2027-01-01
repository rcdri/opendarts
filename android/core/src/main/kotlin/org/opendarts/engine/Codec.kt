package org.opendarts.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/** Matches as JSON. The same format is used for saved matches, exports and rooms, and by the web version. */
object Codec {
    fun put(v: Any): JsonPrimitive = when (v) { is Boolean -> JsonPrimitive(v); is Number -> JsonPrimitive(v); else -> JsonPrimitive(v.toString()) }
    fun opts(o: Opts) = JsonObject(o.mapValues { put(it.value) })
    fun opts(o: JsonObject): Opts = o.mapValues { (_, v) -> v.jsonPrimitive.let { p -> if (p.isString) p.content else p.booleanOrNull ?: p.intOrNull ?: p.content } }

    fun dart(d: Dart) = buildJsonObject {
        put("s", d.s); put("m", d.m)
        if (d.x != null && d.y != null) { put("x", d.x); put("y", d.y) }
        if (d.fell) put("fell", true)
    }
    fun dart(o: JsonObject) = Dart(o["s"]!!.jsonPrimitive.int, o["m"]!!.jsonPrimitive.int, o["x"]?.jsonPrimitive?.doubleOrNull, o["y"]?.jsonPrimitive?.doubleOrNull, o["fell"]?.jsonPrimitive?.booleanOrNull == true)

    fun player(p: Player) = buildJsonObject { put("id", p.id); put("name", p.name); put("color", p.color); if (p.bot > 0) put("bot", p.bot) }
    fun player(o: JsonObject) = Player(o.text("id"), o.text("name"), o.text("color"), o["bot"]?.jsonPrimitive?.intOrNull ?: 0)

    fun match(m: Match) = buildJsonObject {
        put("id", m.id); put("game", m.game); put("opts", opts(m.opts)); put("players", JsonArray(m.players.map(::player)))
        put("seed", m.seed); put("at", m.at)
        put("ev", JsonArray(m.ev.map { e -> buildJsonObject { put("t", if (e.d != null) "d" else "n"); e.d?.let { put("d", dart(it)) } } }))
    }
    fun match(o: JsonObject): Match {
        rulesOf(o.text("game")) // refuse games this version does not know
        return Match(o.text("id"), o.text("game"), opts(o["opts"]!!.jsonObject), o["players"]!!.jsonArray.map { player(it.jsonObject) }, o["seed"]!!.jsonPrimitive.long, o["at"]!!.jsonPrimitive.long,
            o["ev"]!!.jsonArray.map { e -> Ev(if (e.jsonObject.text("t") == "d") dart(e.jsonObject["d"]!!.jsonObject) else null) })
    }
    fun parse(s: String): JsonElement = Json.parseToJsonElement(s)
    private fun JsonObject.text(k: String) = this[k]?.jsonPrimitive?.contentOrNull ?: error("No $k")
}
