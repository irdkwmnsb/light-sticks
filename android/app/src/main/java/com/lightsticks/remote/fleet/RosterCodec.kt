package com.lightsticks.remote.fleet

import com.lightsticks.remote.lsbp.Mac
import com.lightsticks.remote.lsbp.Rgb
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * The roster as it survives restarts (1.3): identity, user data, last known
 * state and the target. Link state is not stored: after a start every stick
 * is bailed until it pings.
 */
object RosterCodec {
    private const val FORMAT = 1

    fun encode(sticks: Collection<Stick>): String = buildJsonObject {
        put("format", FORMAT)
        put("sticks", buildJsonArray {
            for (s in sticks) add(buildJsonObject {
                put("mac", s.mac.toString())
                put("id", s.id)
                put("model", s.model)
                put("fw", s.fw)
                put("label", s.label)
                put("color", s.color.toJson())
                put("battery", s.battery)
                put("desired", s.desired?.toJson() ?: JsonNull)
                put("desired_id", s.desiredId)
            })
        })
    }.toString()

    /**
     * Throws if the file is not a roster at all; a broken entry is skipped
     * and counted in [Decoded.skipped].
     */
    fun decode(text: String): Decoded {
        val root = Json.parseToJsonElement(text).jsonObject
        val format = root["format"]?.jsonPrimitive?.intOrNull
        require(format == FORMAT) { "unknown roster format: $format" }
        val entries = root.getValue("sticks").jsonArray
        val sticks = entries.mapNotNull { e -> runCatching { decodeStick(e.jsonObject) }.getOrNull() }
        return Decoded(sticks, entries.size - sticks.size)
    }

    class Decoded(val sticks: List<Stick>, val skipped: Int)

    private fun decodeStick(o: JsonObject): Stick = Stick(
        mac = Mac.parse(o.getValue("mac").jsonPrimitive.content),
        id = o.getValue("id").jsonPrimitive.int,
        model = o.getValue("model").jsonPrimitive.int,
        fw = o.getValue("fw").jsonPrimitive.int,
        label = o.nullable("label")?.jsonPrimitive?.content,
        color = o.getValue("color").toRgb(),
        battery = o.nullable("battery")?.jsonPrimitive?.int,
        desired = o.nullable("desired")?.toRgb(),
        desiredId = o.nullable("desired_id")?.jsonPrimitive?.int,
    )

    private fun Rgb.toJson() = JsonArray(listOf(JsonPrimitive(r), JsonPrimitive(g), JsonPrimitive(b)))

    private fun JsonElement.toRgb(): Rgb {
        val (r, g, b) = jsonArray.map { it.jsonPrimitive.int }
        return Rgb(r, g, b)
    }

    private fun JsonObject.nullable(key: String): JsonElement? = get(key)?.takeUnless { it is JsonNull }
}
