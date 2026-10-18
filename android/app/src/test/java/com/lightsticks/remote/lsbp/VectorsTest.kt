package com.lightsticks.remote.lsbp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Shared vectors from testvectors/lsbp_v1.json, also used by lsbp-rs. */
class VectorsTest {
    private val vectors: JsonObject = run {
        val path = System.getProperty("lsbp.vectors") ?: "../../testvectors/lsbp_v1.json"
        Json.parseToJsonElement(File(path).readText()).jsonObject
    }

    @Test
    fun messages() {
        val cases = vectors.getValue("messages").jsonArray
        assertTrue(cases.isNotEmpty())
        for (case in cases) {
            val c = case.jsonObject
            val name = c.str("name")
            val bytes = hex(c.str("hex"))
            val result = c.getValue("result").jsonObject
            val parsed = parse(bytes)

            val discard = result["discard"]?.jsonPrimitive?.content
            if (discard != null) {
                assertEquals(name, Parsed.Dropped(Discard.valueOf(discard.uppercase())), parsed)
                continue
            }

            val message = (parsed as? Parsed.Ok)?.message ?: error("$name: dropped as $parsed")
            val records = result.getValue("records").jsonArray.map { it.jsonObject }
            when (result.str("type")) {
                "SET_COLOR" -> assertEquals(
                    name,
                    Message.SetColor(records.map { SetColorRecord(it.int("id"), it.rgb()) }),
                    message,
                )
                "SET_ID" -> assertEquals(
                    name,
                    Message.SetId(records.map { SetIdRecord(Mac.parse(it.str("mac")), it.int("new_id")) }),
                    message,
                )
                "PING" -> assertEquals(
                    name,
                    Message.Ping(records.map {
                        PingRecord(it.int("id"), it.int("model"), it.int("fw"), it.rgb(), it.int("battery"))
                    }),
                    message,
                )
                else -> error("$name: unexpected type")
            }

            // Encoding the parsed records gives the message back, minus any
            // incomplete or trailing bytes.
            val reencoded = when (message) {
                is Message.SetColor -> encode(RecordType.SetColor, message.records)
                is Message.SetId -> encode(RecordType.SetId, message.records)
                is Message.Ping -> encode(RecordType.Ping, message.records)
            }
            assertArrayEquals(name, bytes.copyOf(reencoded.size), reencoded)
        }
    }

    @Test
    fun advertising() {
        for (case in vectors.getValue("advertising").jsonArray) {
            val c = case.jsonObject
            val expected = c.getValue("message").takeUnless { it is JsonNull }?.jsonPrimitive?.content
            val found = findMessage(hex(c.str("hex")))
            if (expected == null) {
                assertNull(c.str("name"), found)
            } else {
                assertArrayEquals(c.str("name"), hex(expected), found)
            }
        }
    }

    private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content
    private fun JsonObject.int(key: String) = getValue(key).jsonPrimitive.int
    private fun JsonObject.rgb() = Rgb(int("r"), int("g"), int("b"))
}

fun hex(s: String): ByteArray =
    s.split(' ').filter { it.isNotEmpty() }.map { it.toInt(16).toByte() }.toByteArray()
