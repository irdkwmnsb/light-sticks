// Light Sticks Broadcast Protocol (LSBP), version 1: codec for the messages
// defined in docs/protocol_v1.md. Pure functions, no Android APIs.
package com.lightsticks.remote.lsbp

/** Company ID carrying LSBP messages (3.3). */
const val COMPANY_ID = 0xFFFF
const val VERSION = 0x01
const val HEADER_LEN = 4

/** `SET_COLOR` record ID addressing every stick (2.2). */
const val BROADCAST_ID = 0xFFFF

/** `Battery` value meaning "unknown" (10.3). */
const val BATTERY_UNKNOWN = 255

private const val MAGIC_0: Byte = 0x4C // 'L'
private const val MAGIC_1: Byte = 0x53 // 'S'
private const val AD_TYPE_MANUFACTURER_DATA = 0xFF

/** Prefix of every LSBP message, for scan filters. */
val MAGIC: ByteArray get() = byteArrayOf(MAGIC_0, MAGIC_1)

/** Message types (10.1). */
object MsgType {
    const val SET_COLOR = 0x01
    const val SET_ID = 0x02
    const val PING = 0x10
}

/** Stick models (10.2). */
object Model {
    const val METER = 0x01
    const val HALF = 0x02
}

/** Stick capabilities (10.4). A capability is a property of the model (2.4). */
enum class Capability { EXT_ADV_RX }

/** Capabilities of `model` (10.2); an unknown model has none (7.3). */
fun capabilitiesOf(model: Int): Set<Capability> = when (model) {
    Model.METER -> emptySet()
    Model.HALF -> setOf(Capability.EXT_ADV_RX)
    else -> emptySet()
}

/** Whether `id` may be assigned to a stick (2.2). */
fun isAssignableId(id: Int): Boolean = id in 0x0001..0xFFFE

data class Rgb(val r: Int, val g: Int, val b: Int) {
    init {
        require(r in 0..255 && g in 0..255 && b in 0..255) { "channel out of range: $r, $g, $b" }
    }

    override fun toString(): String = "#%02X%02X%02X".format(r, g, b)

    companion object {
        val BLACK = Rgb(0, 0, 0)
    }
}

/** Public BLE address, 48 bits. `value` holds the display order: `AA:BB:..` is `0xAABB..`. */
@JvmInline
value class Mac(val value: Long) {
    init {
        require(value in 0L..0xFFFF_FFFF_FFFFL)
    }

    /** Display (big-endian) byte order, as in `SET_ID` (4.6). */
    fun toBytes(): ByteArray = ByteArray(6) { i -> (value shr (8 * (5 - i))).toByte() }

    override fun toString(): String =
        toBytes().joinToString(":") { "%02X".format(it.toInt() and 0xFF) }

    companion object {
        fun parse(text: String): Mac {
            val parts = text.split(':')
            require(parts.size == 6) { "bad MAC: $text" }
            return Mac(parts.fold(0L) { acc, p -> (acc shl 8) or p.toLong(16).also { require(it in 0..255) } })
        }

        fun fromBytes(b: ByteArray, off: Int = 0): Mac =
            Mac((0 until 6).fold(0L) { acc, i -> (acc shl 8) or (b[off + i].toLong() and 0xFF) })
    }
}

/** `SET_COLOR` record (4.5). */
data class SetColorRecord(val id: Int, val color: Rgb)

/** `SET_ID` record (4.6). `newId` is raw: check it with [isAssignableId] before use. */
data class SetIdRecord(val mac: Mac, val newId: Int)

/** `PING` record (4.7). */
data class PingRecord(
    val id: Int,
    val model: Int,
    val fw: Int,
    val color: Rgb,
    val battery: Int,
)

/** Fixed-length record of a message type. */
sealed class RecordType<T>(val type: Int, val len: Int) {
    abstract fun decode(b: ByteArray, off: Int): T
    abstract fun encode(record: T, out: ByteArray, off: Int)

    /** Records per message for advertising data of `advDataMax` bytes (5). */
    fun maxRecords(advDataMax: Int): Int = (payloadMax(advDataMax) - HEADER_LEN) / len

    data object SetColor : RecordType<SetColorRecord>(MsgType.SET_COLOR, 5) {
        override fun decode(b: ByteArray, off: Int) =
            SetColorRecord(u16(b, off), Rgb(u8(b, off + 2), u8(b, off + 3), u8(b, off + 4)))

        override fun encode(record: SetColorRecord, out: ByteArray, off: Int) {
            putU16(out, off, record.id)
            out[off + 2] = record.color.r.toByte()
            out[off + 3] = record.color.g.toByte()
            out[off + 4] = record.color.b.toByte()
        }
    }

    data object SetId : RecordType<SetIdRecord>(MsgType.SET_ID, 8) {
        override fun decode(b: ByteArray, off: Int) = SetIdRecord(Mac.fromBytes(b, off), u16(b, off + 6))

        override fun encode(record: SetIdRecord, out: ByteArray, off: Int) {
            record.mac.toBytes().copyInto(out, off)
            putU16(out, off + 6, record.newId)
        }
    }

    data object Ping : RecordType<PingRecord>(MsgType.PING, 8) {
        override fun decode(b: ByteArray, off: Int) = PingRecord(
            id = u16(b, off),
            model = u8(b, off + 2),
            fw = u8(b, off + 3),
            color = Rgb(u8(b, off + 4), u8(b, off + 5), u8(b, off + 6)),
            battery = u8(b, off + 7),
        )

        override fun encode(record: PingRecord, out: ByteArray, off: Int) {
            putU16(out, off, record.id)
            out[off + 2] = record.model.toByte()
            out[off + 3] = record.fw.toByte()
            out[off + 4] = record.color.r.toByte()
            out[off + 5] = record.color.g.toByte()
            out[off + 6] = record.color.b.toByte()
            out[off + 7] = record.battery.toByte()
        }
    }
}

sealed interface Message {
    data class SetColor(val records: List<SetColorRecord>) : Message
    data class SetId(val records: List<SetIdRecord>) : Message
    data class Ping(val records: List<PingRecord>) : Message
}

/** Why a message was dropped without processing (4.3). */
enum class Discard { TOO_SHORT, BAD_MAGIC, BAD_VERSION, UNKNOWN_TYPE }

sealed interface Parsed {
    data class Ok(val message: Message) : Parsed
    data class Dropped(val reason: Discard) : Parsed
}

/**
 * Parses an LSBP message: the Manufacturer Specific Data value after the
 * Company ID (3.3). An incomplete trailing record is skipped (4.3, rule 4).
 */
fun parse(message: ByteArray): Parsed {
    if (message.size < HEADER_LEN) return Parsed.Dropped(Discard.TOO_SHORT)
    if (message[0] != MAGIC_0 || message[1] != MAGIC_1) return Parsed.Dropped(Discard.BAD_MAGIC)
    if (u8(message, 2) != VERSION) return Parsed.Dropped(Discard.BAD_VERSION)
    return when (u8(message, 3)) {
        MsgType.SET_COLOR -> Parsed.Ok(Message.SetColor(records(RecordType.SetColor, message)))
        MsgType.SET_ID -> Parsed.Ok(Message.SetId(records(RecordType.SetId, message)))
        MsgType.PING -> Parsed.Ok(Message.Ping(records(RecordType.Ping, message)))
        else -> Parsed.Dropped(Discard.UNKNOWN_TYPE)
    }
}

private fun <T> records(type: RecordType<T>, message: ByteArray): List<T> {
    val n = (message.size - HEADER_LEN) / type.len
    return List(n) { i -> type.decode(message, HEADER_LEN + i * type.len) }
}

/** Builds a message with `records`. */
fun <T> encode(type: RecordType<T>, records: List<T>): ByteArray {
    val out = ByteArray(HEADER_LEN + records.size * type.len)
    out[0] = MAGIC_0
    out[1] = MAGIC_1
    out[2] = VERSION.toByte()
    out[3] = type.type.toByte()
    records.forEachIndexed { i, r -> type.encode(r, out, HEADER_LEN + i * type.len) }
    return out
}

/**
 * Finds the LSBP message in raw advertising data: the value of the first
 * Manufacturer Specific Data structure with Company ID `0xFFFF`. Other AD
 * structures are skipped (3.3). Malformed data yields `null`.
 */
fun findMessage(advData: ByteArray): ByteArray? {
    var pos = 0
    while (pos < advData.size) {
        val len = u8(advData, pos)
        if (len == 0 || pos + 1 + len > advData.size) return null
        val start = pos + 1
        if (u8(advData, start) == AD_TYPE_MANUFACTURER_DATA && len >= 3 && u16(advData, start + 1) == COMPANY_ID) {
            return advData.copyOfRange(start + 3, start + len)
        }
        pos = start + len
    }
    return null
}

/** Advertising data limits (5). */
const val LEGACY_ADV_DATA_MAX = 31
const val EXTENDED_ADV_DATA_MAX = 251

/** Message length that fits `advDataMax` with room for Flags and the AD header (5). */
fun payloadMax(advDataMax: Int): Int = advDataMax - 3 - 4

private fun u8(b: ByteArray, off: Int): Int = b[off].toInt() and 0xFF

private fun u16(b: ByteArray, off: Int): Int = u8(b, off) or (u8(b, off + 1) shl 8)

private fun putU16(out: ByteArray, off: Int, v: Int) {
    out[off] = v.toByte()
    out[off + 1] = (v shr 8).toByte()
}
