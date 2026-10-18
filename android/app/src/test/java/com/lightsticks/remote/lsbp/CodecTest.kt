package com.lightsticks.remote.lsbp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CodecTest {
    @Test
    fun sizeLimitsMatchSection5() {
        assertEquals(24, payloadMax(LEGACY_ADV_DATA_MAX))
        assertEquals(4, RecordType.SetColor.maxRecords(LEGACY_ADV_DATA_MAX))
        assertEquals(2, RecordType.SetId.maxRecords(LEGACY_ADV_DATA_MAX))
        assertEquals(244, payloadMax(EXTENDED_ADV_DATA_MAX))
        assertEquals(48, RecordType.SetColor.maxRecords(EXTENDED_ADV_DATA_MAX))
        assertEquals(30, RecordType.SetId.maxRecords(EXTENDED_ADV_DATA_MAX))
    }

    @Test
    fun fullLegacyMessagesFitPayload() {
        val color = encode(RecordType.SetColor, List(4) { SetColorRecord(it + 1, Rgb.BLACK) })
        val id = encode(RecordType.SetId, List(2) { SetIdRecord(Mac(it.toLong()), 1) })
        assertTrue(color.size <= payloadMax(LEGACY_ADV_DATA_MAX))
        assertTrue(id.size <= payloadMax(LEGACY_ADV_DATA_MAX))
    }

    @Test
    fun macIsBigEndian() {
        val mac = Mac.parse("AA:BB:CC:DD:EE:FF")
        assertEquals(0xAABBCCDDEEFFL, mac.value)
        assertArrayEquals(hex("AA BB CC DD EE FF"), mac.toBytes())
        assertEquals("AA:BB:CC:DD:EE:FF", mac.toString())
        assertEquals(mac, Mac.parse("aa:bb:cc:dd:ee:ff"))
    }

    @Test
    fun encodesA3() {
        val msg = encode(RecordType.SetId, listOf(SetIdRecord(Mac.parse("AA:BB:CC:DD:EE:FF"), 7)))
        assertArrayEquals(hex("4C 53 01 02 AA BB CC DD EE FF 07 00"), msg)
    }

    @Test
    fun assignableIds() {
        assertFalse(isAssignableId(0x0000))
        assertTrue(isAssignableId(0x0001))
        assertTrue(isAssignableId(0xFFFE))
        assertFalse(isAssignableId(0xFFFF))
    }
}
