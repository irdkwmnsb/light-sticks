package com.lightsticks.remote.fleet

import com.lightsticks.remote.lsbp.Capability
import com.lightsticks.remote.lsbp.LEGACY_ADV_DATA_MAX
import com.lightsticks.remote.lsbp.Mac
import com.lightsticks.remote.lsbp.Model
import com.lightsticks.remote.lsbp.PingRecord
import com.lightsticks.remote.lsbp.Rgb
import com.lightsticks.remote.lsbp.capabilitiesOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

private val ALL = setOf(Capability.EXT_ADV_RX)

private fun mac(n: Int) = Mac(0xAABBCC000000L + n)

private fun ping(id: Int, model: Int) = PingRecord(id = id, model = model, fw = 1, color = Rgb.BLACK, battery = 255)

class AirKindTest {
    private val fleet = Fleet(random = Random(1))
    private var now = 1_000L

    /** What the controller does on a ping or a tick: the kind to switch to, or null. */
    private fun decide(current: Boolean, tick: Boolean, controller: Boolean = true): Boolean? =
        nextExtended(current, useExtended(controller, fleet.airCaps(now)), tick)

    @Test
    fun registry() {
        assertEquals(emptySet<Capability>(), capabilitiesOf(Model.METER))
        assertEquals(ALL, capabilitiesOf(Model.HALF))
        assertEquals(emptySet<Capability>(), capabilitiesOf(0x00))
        assertEquals(emptySet<Capability>(), capabilitiesOf(0x7F))
    }

    @Test
    fun nobodyOnLinkHasAllCaps() {
        assertEquals(ALL, airCaps(emptyList(), now))
        assertEquals(ALL, fleet.airCaps(now))
    }

    @Test
    fun halvesKeepExtended() {
        fleet.onPing(mac(1), ping(1, Model.HALF), -50, now)
        fleet.onPing(mac(2), ping(2, Model.HALF), -50, now)
        assertEquals(ALL, fleet.airCaps(now))
        assertTrue(useExtended(true, fleet.airCaps(now)))
    }

    @Test
    fun meterOnLinkTakesCapsAway() {
        fleet.onPing(mac(1), ping(1, Model.HALF), -50, now)
        fleet.onPing(mac(2), ping(2, Model.METER), -50, now)
        assertEquals(emptySet<Capability>(), fleet.airCaps(now))
        assertFalse(useExtended(true, fleet.airCaps(now)))
    }

    @Test
    fun unknownModelHasNoCaps() {
        fleet.onPing(mac(1), ping(1, 0x42), -50, now)
        assertEquals(emptySet<Capability>(), fleet.airCaps(now))
    }

    @Test
    fun bailedStickDoesNotCount() {
        fleet.onPing(mac(1), ping(1, Model.METER), -50, now)
        fleet.onPing(mac(2), ping(2, Model.HALF), -50, now + Timing.BAIL_SILENCE)
        // The meter's last ping is exactly BAIL_SILENCE old: still on link.
        now += Timing.BAIL_SILENCE
        assertEquals(emptySet<Capability>(), fleet.airCaps(now))
        now += 1
        assertEquals(ALL, fleet.airCaps(now))
    }

    @Test
    fun controllerWithoutExtendedStaysLegacy() {
        assertFalse(useExtended(false, ALL))
        assertNull(decide(current = false, tick = true, controller = false))
    }

    @Test
    fun legacyNeededDowngradesAtOnce() {
        assertEquals(false, nextExtended(current = true, wanted = false, tick = false))
        assertEquals(false, nextExtended(current = true, wanted = false, tick = true))
    }

    @Test
    fun upgradeWaitsForTick() {
        assertNull(nextExtended(current = false, wanted = true, tick = false))
        assertEquals(true, nextExtended(current = false, wanted = true, tick = true))
    }

    @Test
    fun sameKindStays() {
        assertNull(nextExtended(current = true, wanted = true, tick = true))
        assertNull(nextExtended(current = false, wanted = false, tick = false))
    }

    /** Implementation 1.4: a meter appears — legacy after its ping; it bails — extended on a tick. */
    @Test
    fun meterComesAndGoes() {
        var extended = true
        fun step(tick: Boolean) {
            decide(extended, tick)?.let { extended = it }
        }

        fleet.onPing(mac(1), ping(1, Model.HALF), -50, now)
        step(tick = true)
        assertTrue(extended)

        now += Timing.PING_PERIOD
        fleet.onPing(mac(1), ping(1, Model.HALF), -50, now)
        fleet.onPing(mac(2), ping(2, Model.METER), -50, now)
        step(tick = false)
        assertFalse(extended)

        // The half keeps pinging, the meter is gone.
        val lastMeterPing = now
        while (now - lastMeterPing <= Timing.BAIL_SILENCE) {
            now += Timing.TICK
            if (now % Timing.PING_PERIOD < Timing.TICK) fleet.onPing(mac(1), ping(1, Model.HALF), -50, now)
            fleet.tick(now, AirMode(LEGACY_ADV_DATA_MAX), 4)
            step(tick = false)
            assertFalse(extended)
            if (now - lastMeterPing <= Timing.BAIL_SILENCE) {
                step(tick = true)
                assertFalse("meter is still on link at ${now - lastMeterPing} ms", extended)
            }
        }
        assertTrue(fleet[mac(2)]!!.bailed)
        step(tick = true)
        assertTrue(extended)

        // It comes back.
        now += Timing.PING_PERIOD
        fleet.onPing(mac(2), ping(2, Model.METER), -50, now)
        step(tick = false)
        assertFalse(extended)
    }
}
