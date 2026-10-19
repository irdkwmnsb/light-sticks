package com.lightsticks.remote.preset

import com.lightsticks.remote.fleet.Stick
import com.lightsticks.remote.lsbp.Mac
import com.lightsticks.remote.lsbp.Rgb
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/**
 * A saved color per stick. Keyed by MAC, not ID: IDs get reassigned, the
 * MAC is the stick (implementation_v1.md, 1.1).
 */
data class Preset(val id: Long, val name: String, val colors: Map<Mac, Rgb>) {
    /** The colors it uses, the most common first. */
    val swatches: List<Rgb>
        get() = colors.values.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }

    companion object {
        /** What the sticks show now: the target color, or the reported one for an unmanaged stick. */
        fun capture(id: Long, name: String, sticks: Collection<Stick>): Preset =
            Preset(id, name, sticks.associate { it.mac to (it.desired ?: it.color) })
    }
}

/** Name for a new preset: [name] of the first N not taken, like "Preset N". */
fun nextPresetName(presets: Collection<Preset>, name: (Int) -> String): String {
    val names = presets.mapTo(HashSet()) { it.name }
    return generateSequence(1) { it + 1 }.map(name).first { it !in names }
}

object PresetCodec {
    private const val FORMAT = 1

    fun encode(presets: Collection<Preset>): String = buildJsonObject {
        put("format", FORMAT)
        put("presets", buildJsonArray {
            for (p in presets) add(buildJsonObject {
                put("id", p.id)
                put("name", p.name)
                put("colors", buildJsonObject {
                    for ((mac, rgb) in p.colors) put(mac.toString(), rgb.toJson())
                })
            })
        })
    }.toString()

    /** Throws if the file is not a preset list at all; a broken preset is skipped. */
    fun decode(text: String): List<Preset> {
        val root = Json.parseToJsonElement(text).jsonObject
        val format = root["format"]?.jsonPrimitive?.intOrNull
        require(format == FORMAT) { "unknown presets format: $format" }
        return root.getValue("presets").jsonArray.mapNotNull { e -> runCatching { decodePreset(e.jsonObject) }.getOrNull() }
    }

    private fun decodePreset(o: JsonObject) = Preset(
        id = o.getValue("id").jsonPrimitive.long,
        name = o.getValue("name").jsonPrimitive.content,
        colors = o.getValue("colors").jsonObject.entries.associate { (mac, rgb) -> Mac.parse(mac) to rgb.toRgb() },
    )

    private fun Rgb.toJson() = JsonArray(listOf(JsonPrimitive(r), JsonPrimitive(g), JsonPrimitive(b)))

    private fun JsonElement.toRgb(): Rgb {
        val (r, g, b) = jsonArray.map { it.jsonPrimitive.int }
        return Rgb(r, g, b)
    }
}
