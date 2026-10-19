package com.lightsticks.remote.fleet

import com.lightsticks.remote.lsbp.BROADCAST_ID
import com.lightsticks.remote.lsbp.EXTENDED_ADV_DATA_MAX
import com.lightsticks.remote.lsbp.LEGACY_ADV_DATA_MAX
import com.lightsticks.remote.lsbp.Mac
import com.lightsticks.remote.lsbp.Message
import com.lightsticks.remote.lsbp.Model
import com.lightsticks.remote.lsbp.Parsed
import com.lightsticks.remote.lsbp.PingRecord
import com.lightsticks.remote.lsbp.Rgb
import com.lightsticks.remote.lsbp.SetColorRecord
import com.lightsticks.remote.lsbp.SetIdRecord
import com.lightsticks.remote.lsbp.hex
import com.lightsticks.remote.lsbp.parse
import com.lightsticks.remote.lsbp.payloadMax
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

private val LEGACY = AirMode(LEGACY_ADV_DATA_MAX)
private val EXTENDED = AirMode(EXTENDED_ADV_DATA_MAX)
private val RED = Rgb(255, 0, 0)
private val GREEN = Rgb(0, 255, 0)
private val BLUE = Rgb(0, 0, 255)

private fun mac(n: Int) = Mac(0xAABBCC000000L + n)

private fun ping(id: Int, color: Rgb = Rgb.BLACK, battery: Int = 255) =
    PingRecord(id = id, model = Model.HALF, fw = 1, color = color, battery = battery)

private fun AirPlan.messages(): List<Message> = packets.map { (parse(it.bytes) as Parsed.Ok).message }

private fun AirPlan.colorRecords() = messages().filterIsInstance<Message.SetColor>().flatMap { it.records }

private fun AirPlan.idRecords() = messages().filterIsInstance<Message.SetId>().flatMap { it.records }

class FleetTest {
    private val fleet = Fleet(random = Random(1))
    private var now = 1_000L

    /** Every stick in `ids` pings once with its current color, then time moves by a second. */
    private fun second(vararg sticks: Pair<Int, Int>, colorOf: (Mac) -> Rgb = { fleet[it]?.color ?: Rgb.BLACK }) {
        for ((n, id) in sticks) fleet.onPing(mac(n), ping(id, colorOf(mac(n))), -50, now)
        now += Timing.PING_PERIOD
    }

    @Test
    fun newStickIsResponsiveAndUnmanaged() {
        fleet.onPing(mac(1), ping(42, battery = 80), -50, now)
        val s = fleet[mac(1)]!!
        assertEquals(Link.RESPONSIVE, s.link)
        assertNull(s.desired)
        assertEquals(80, s.battery)
        assertTrue(fleet.tick(now, LEGACY, 4).packets.isEmpty())
    }

    @Test
    fun unknownBatteryIsNull() {
        fleet.onPing(mac(1), ping(42, battery = 101), -50, now)
        assertNull(fleet[mac(1)]!!.battery)
    }

    @Test
    fun setColorIsRepeatedUntilPingConfirms() {
        fleet.onPing(mac(1), ping(42), -50, now)
        fleet.setColor(mac(1), RED, now)

        val plan = fleet.replan(LEGACY, 4)
        assertEquals(1, plan.packets.size)
        assertArrayEquals(hex("4C 53 01 01 2A 00 FF 00 00"), plan.packets[0].bytes)
        assertEquals(plan.packets[0].bytes.toList(), fleet.tick(now + 300, LEGACY, 4).packets[0].bytes.toList())

        fleet.onPing(mac(1), ping(42, RED), -50, now + 500)
        val s = fleet[mac(1)]!!
        assertFalse(s.pending)
        assertNull(s.pendingSince)
        assertTrue(fleet.tick(now + 600, LEGACY, 4).packets.isEmpty())
    }

    @Test
    fun legacyPacketsHoldFourColorsAndRotate() {
        for (n in 1..6) fleet.onPing(mac(n), ping(n), -50, now)
        for (n in 1..6) fleet.setColor(mac(n), RED, now + n)

        val plan = fleet.replan(LEGACY, 1)
        assertEquals(listOf(1, 2, 3, 4), plan.colorRecords().map { it.id })
        assertTrue(plan.packets.all { it.bytes.size <= payloadMax(LEGACY_ADV_DATA_MAX) })
        assertEquals(listOf(5, 6), fleet.tick(now + 300, LEGACY, 1).colorRecords().map { it.id })
        assertEquals(listOf(1, 2, 3, 4), fleet.tick(now + 600, LEGACY, 1).colorRecords().map { it.id })

        // Extended packs all six in one message.
        assertEquals(1, fleet.replan(EXTENDED, 1).packets.size)
    }

    @Test
    fun allModeBroadcastsOneRecordAndAdoptsNewSticks() {
        second(1 to 1, 2 to 2)
        fleet.setAllColor(BLUE, now)

        val plan = fleet.replan(LEGACY, 4)
        assertEquals(listOf(SetColorRecord(BROADCAST_ID, BLUE)), plan.colorRecords())
        assertEquals(setOf(mac(1), mac(2)), plan.aired)

        fleet.onPing(mac(3), ping(3), -50, now)
        assertEquals(BLUE, fleet[mac(3)]!!.desired)

        // An individual command ends the mode; the rest are sent one by one.
        fleet.setColor(mac(1), GREEN, now)
        assertNull(fleet.allColor)
        val records = fleet.replan(LEGACY, 4).colorRecords()
        assertEquals(setOf(SetColorRecord(1, GREEN), SetColorRecord(2, BLUE), SetColorRecord(3, BLUE)), records.toSet())
    }

    @Test
    fun allModeEndsWhenEveryLiveStickConfirms() {
        second(1 to 1, 2 to 2)
        fleet.setAllColor(BLUE, now)
        fleet.tick(now, LEGACY, 4)
        second(1 to 1, 2 to 2) { BLUE }
        assertTrue(fleet.tick(now, LEGACY, 4).packets.isEmpty())
        assertNull(fleet.allColor)
    }

    @Test
    fun conflictingIdsBlockIndividualColorUntilResolved() {
        second(1 to 7, 2 to 7)
        fleet.tick(now, LEGACY, 4)
        assertTrue(fleet[mac(1)]!!.conflict && fleet[mac(2)]!!.conflict)

        fleet.setColor(mac(1), RED, now)
        assertTrue("the record would also recolor mac 2", fleet.replan(LEGACY, 4).packets.isEmpty())

        assertEquals(1, fleet.resolveConflicts(now))
        val moved = fleet[mac(2)]!!
        val idPlan = fleet.replan(LEGACY, 4)
        assertEquals(listOf(SetIdRecord(mac(2), moved.desiredId!!)), idPlan.idRecords())
        // Mac 2 keeps ID 7 until its ping confirms the move.
        assertTrue(idPlan.colorRecords().isEmpty())

        fleet.onPing(mac(2), ping(moved.desiredId), -50, now)
        assertNull(fleet[mac(2)]!!.desiredId)
        val plan = fleet.tick(now + 300, LEGACY, 4)
        assertFalse(fleet[mac(1)]!!.conflict)
        assertEquals(listOf(SetColorRecord(7, RED)), plan.colorRecords())
    }

    @Test
    fun sharedIdIsAddressableWhenAllWantTheSameColor() {
        second(1 to 7, 2 to 7)
        fleet.setColor(mac(1), RED, now)
        fleet.setColor(mac(2), RED, now)
        val plan = fleet.replan(LEGACY, 4)
        assertEquals(listOf(SetColorRecord(7, RED)), plan.colorRecords())
        assertEquals(setOf(mac(1), mac(2)), plan.aired)
    }

    @Test
    fun setIdGoesFirstAndColorWaitsForIt() {
        second(1 to 1, 2 to 2)
        fleet.setColor(mac(1), RED, now)
        fleet.setColor(mac(2), RED, now)
        assertTrue(fleet.setId(mac(1), 100, now))
        assertFalse("taken", fleet.setId(mac(2), 100, now))
        assertFalse("reserved", fleet.setId(mac(2), 0xFFFF, now))

        val messages = fleet.replan(LEGACY, 4).messages()
        assertEquals(Message.SetId(listOf(SetIdRecord(mac(1), 100))), messages[0])
        assertEquals(Message.SetColor(listOf(SetColorRecord(2, RED))), messages[1])
    }

    @Test
    fun silenceMakesLaggingThenBailed() {
        second(1 to 1)
        val last = now - Timing.PING_PERIOD
        fleet.tick(last + 3_400, LEGACY, 4)
        assertEquals(Link.RESPONSIVE, fleet[mac(1)]!!.link)
        fleet.tick(last + 3_600, LEGACY, 4)
        assertEquals(Link(LinkStatus.LAGGING, LagReason.LOSING_PINGS), fleet[mac(1)]!!.link)
        fleet.tick(last + 10_100, LEGACY, 4)
        assertEquals(Link.BAILED, fleet[mac(1)]!!.link)
    }

    @Test
    fun lostPingsMakeLagging() {
        // Two pings of three are lost: 4 pings in 10 s.
        repeat(5) {
            fleet.onPing(mac(1), ping(1), -50, now)
            fleet.tick(now, LEGACY, 4)
            now += 3 * Timing.PING_PERIOD
        }
        assertEquals(Link(LinkStatus.LAGGING, LagReason.LOSING_PINGS), fleet[mac(1)]!!.link)

        // Back to one per second: lagging until the window holds enough pings.
        repeat(3) {
            fleet.onPing(mac(1), ping(1), -50, now)
            fleet.tick(now, LEGACY, 4)
            now += Timing.PING_PERIOD
        }
        assertEquals(LinkStatus.LAGGING, fleet[mac(1)]!!.link.status)
        fleet.onPing(mac(1), ping(1), -50, now)
        fleet.tick(now, LEGACY, 4)
        assertEquals(Link.RESPONSIVE, fleet[mac(1)]!!.link)
    }

    @Test
    fun recoveryFromLaggingNeedsOnTimePings() {
        val t0 = now
        fleet.onPing(mac(1), ping(1), -50, t0)
        fleet.tick(t0 + 4_000, LEGACY, 4)
        assertEquals(LinkStatus.LAGGING, fleet[mac(1)]!!.link.status)

        for (k in 4..6) {
            fleet.onPing(mac(1), ping(1), -50, t0 + k * 1_000L)
            assertEquals("ping at +${k}s", LinkStatus.LAGGING, fleet[mac(1)]!!.link.status)
        }
        fleet.onPing(mac(1), ping(1), -50, t0 + 7_000)
        assertEquals(Link.RESPONSIVE, fleet[mac(1)]!!.link)
    }

    @Test
    fun fastPingAfterAChangeConfirmsIt() {
        fleet.onPing(mac(1), ping(1), -50, now)
        fleet.setColor(mac(1), RED, now)
        assertTrue(fleet[mac(1)]!!.pending)
        // A burst ping (protocol 3.2), well within PING_DEDUP of the last one.
        fleet.onPing(mac(1), ping(1, RED), -50, now + 200)
        val s = fleet[mac(1)]!!
        assertFalse(s.pending)
        assertEquals(RED, s.color)
        assertEquals(1, s.pings.size)
    }

    @Test
    fun occasionalLostPingsAreTolerated() {
        // Three pings of ten are lost, two of them in a row.
        val t0 = now
        for (k in 0 until 30) {
            if (k % 10 !in setOf(3, 4, 7)) fleet.onPing(mac(1), ping(1), -50, t0 + k * Timing.PING_PERIOD)
            for (t in 0 until Timing.PING_PERIOD step Timing.TICK) {
                fleet.tick(t0 + k * Timing.PING_PERIOD + t, LEGACY, 4)
                assertEquals("at +${k}s", Link.RESPONSIVE, fleet[mac(1)]!!.link)
            }
        }
    }

    @Test
    fun stickThatPingsButDoesNotApplyIsLagging() {
        second(1 to 1)
        fleet.setColor(mac(1), RED, now)
        fleet.replan(LEGACY, 4)
        // The first tick after a replan does not count: the record was not on air for all of it.
        repeat(Timing.LAG_AIRINGS + 1) {
            now += Timing.TICK
            fleet.tick(now, LEGACY, 4)
        }
        assertEquals(Timing.LAG_AIRINGS, fleet[mac(1)]!!.airings)
        assertEquals(LinkStatus.RESPONSIVE, fleet[mac(1)]!!.link.status)

        fleet.onPing(mac(1), ping(1, Rgb.BLACK), -50, now + 1)
        assertEquals(Link(LinkStatus.LAGGING, LagReason.NOT_APPLYING), fleet[mac(1)]!!.link)
    }

    @Test
    fun laggingSticksGoFirst() {
        second(1 to 1, 2 to 2, 3 to 3, 4 to 4, 5 to 5)
        for (n in 1..5) fleet.setColor(mac(n), RED, now + n)
        // Stick 5 goes silent long enough to lag, the rest keep pinging.
        repeat(3) { second(1 to 1, 2 to 2, 3 to 3, 4 to 4) { Rgb.BLACK } }
        assertEquals(5, fleet.tick(now, LEGACY, 1).colorRecords().first().id)
    }

    @Test
    fun repeatedReportsOfOneEventAreOnePing() {
        fleet.onPing(mac(1), ping(1), -50, now)
        fleet.onPing(mac(1), ping(1), -50, now + 100)
        assertEquals(1, fleet[mac(1)]!!.pings.size)
        assertEquals(now, fleet[mac(1)]!!.lastSeen)
    }

    @Test
    fun rebootedStickGetsItsColorBack() {
        second(1 to 1)
        fleet.setColor(mac(1), RED, now)
        second(1 to 1) { RED }
        assertTrue(fleet.tick(now, LEGACY, 4).packets.isEmpty())
        second(1 to 1) { Rgb.BLACK }
        assertEquals(listOf(SetColorRecord(1, RED)), fleet.tick(now, LEGACY, 4).colorRecords())
    }

    @Test
    fun onlyBailedSticksCanBeRemoved() {
        second(1 to 1)
        assertFalse(fleet.remove(mac(1)))
        fleet.tick(now + Timing.BAIL_SILENCE, LEGACY, 4)
        assertTrue(fleet.remove(mac(1)))
        assertNull(fleet[mac(1)])
    }

    @Test
    fun restoredRosterIsBailedAndResendsDesiredOnPing() {
        val restored = Fleet(RosterCodec.decode(RosterCodec.encode(listOf(
            Stick(mac(1), 1, Model.METER, 1, RED, 50, label = "левая", desired = GREEN),
        ))).sticks)
        val s = restored[mac(1)]!!
        assertEquals(Link.BAILED, s.link)
        assertEquals("левая", s.label)
        assertEquals(GREEN, s.desired)
        assertTrue(restored.tick(now, LEGACY, 4).packets.isEmpty())

        restored.onPing(mac(1), ping(1, Rgb.BLACK), -50, now)
        assertEquals(listOf(SetColorRecord(1, GREEN)), restored.tick(now, LEGACY, 4).colorRecords())
    }

    @Test
    fun brokenRosterEntryIsSkipped() {
        val good = RosterCodec.encode(listOf(Stick(mac(1), 1, Model.METER, 1, RED, null)))
        val text = good.replace("\"sticks\":[", "\"sticks\":[{\"mac\":\"zz\"},")
        val decoded = RosterCodec.decode(text)
        assertEquals(listOf(mac(1)), decoded.sticks.map { it.mac })
        assertEquals(1, decoded.skipped)
    }

    @Test
    fun onlyAiredPacketsCountAsAirings() {
        second(1 to 1, 2 to 2)
        fleet.setColor(mac(1), RED, now)
        fleet.setColor(mac(2), RED, now)
        val plan = fleet.replan(EXTENDED, 4)
        fleet.tick(now + 300, EXTENDED, 4)
        fleet.markAired(emptyList()) // the controller refused the data
        fleet.tick(now + 600, EXTENDED, 4)
        assertEquals(0, fleet[mac(1)]!!.airings)
        fleet.markAired(plan.packets)
        fleet.tick(now + 900, EXTENDED, 4)
        assertEquals(1, fleet[mac(1)]!!.airings)
    }

    @Test
    fun stickWithReservedIdIsMovedOffIt() {
        fleet.onPing(mac(1), ping(0x0000), -50, now)
        val s = fleet[mac(1)]!!
        assertTrue(s.idPending)
        assertEquals(listOf(SetIdRecord(mac(1), s.desiredId!!)), fleet.tick(now, LEGACY, 4).idRecords())
    }

    @Test
    fun pingReportsPersistentChangesOnly() {
        assertTrue("new stick", fleet.onPing(mac(1), ping(1), -50, now))
        assertFalse("same state", fleet.onPing(mac(1), ping(1), -60, now + 1_000))
        assertTrue("color changed", fleet.onPing(mac(1), ping(1, RED), -50, now + 2_000))
    }

    /** Protocol 7.2 under random commands and pings. */
    @Test
    fun airIsAlwaysConsistent() {
        val rnd = Random(42)
        val colors = listOf(RED, GREEN, BLUE, Rgb.BLACK)
        val ids = IntArray(20) { rnd.nextInt(1, 8) } // few IDs → conflicts
        val seen = HashSet<String>()
        repeat(2_000) { step ->
            val n = rnd.nextInt(20)
            when (rnd.nextInt(10)) {
                0 -> fleet.setColor(mac(n), colors.random(rnd), now)
                1 -> if (step % 50 == 0) fleet.setAllColor(colors.random(rnd), now)
                2 -> fleet.resolveConflicts(now)
                3 -> fleet.setId(mac(n), rnd.nextInt(1, 30), now)
                else -> {
                    val s = fleet[mac(n)]
                    // Sticks apply what they get with some probability.
                    val id = s?.desiredId?.takeIf { rnd.nextBoolean() } ?: s?.id ?: ids[n]
                    val color = s?.desired?.takeIf { rnd.nextBoolean() } ?: s?.color ?: Rgb.BLACK
                    fleet.onPing(mac(n), ping(id, color), -50, now)
                }
            }
            now += 37
            val plan = if (step % 3 == 0) fleet.tick(now, LEGACY, 4) else fleet.replan(LEGACY, 4)
            assertConsistent(plan)
            plan.messages().forEach { m ->
                seen += when {
                    m is Message.SetId -> "id"
                    m is Message.SetColor && m.records.any { it.id == BROADCAST_ID } -> "all"
                    else -> "color"
                }
            }
        }
        assertEquals("the run exercises every kind of packet", setOf("id", "all", "color"), seen)
    }

    private fun assertConsistent(plan: AirPlan) {
        val idMacs = plan.idRecords().map { it.mac }
        assertEquals("one SET_ID record per MAC", idMacs.size, idMacs.toSet().size)
        assertTrue(plan.idRecords().all { fleet.isIdFree(it.newId, it.mac) })

        val colorMessages = plan.messages().filterIsInstance<Message.SetColor>()
        for (s in fleet.roster.filter { !it.bailed }) {
            val applicable = colorMessages.count { m -> m.records.any { it.id == s.id || it.id == BROADCAST_ID } }
            assertTrue("stick ${s.mac} is addressed by $applicable messages", applicable <= 1)
            for (m in colorMessages) {
                val last = m.records.lastOrNull { it.id == s.id || it.id == BROADCAST_ID } ?: continue
                assertEquals("stick ${s.mac} would get a color it does not want", s.desired, last.color)
            }
        }
    }

    @Test
    fun locateShowsAnotherColorAndPutsTheOldOneBack() {
        fleet.onPing(mac(1), ping(42, RED), -50, now)
        fleet.setColor(mac(1), RED, now)
        fleet.locate(mac(1), now)
        val lit = fleet[mac(1)]!!.desired!!
        assertTrue(lit != RED)
        assertEquals(listOf(SetColorRecord(42, lit)), fleet.replan(LEGACY, 4).colorRecords())

        // A second press while held keeps the color to go back to.
        fleet.locate(mac(1), now)
        fleet.endLocate(mac(1), now)
        assertEquals(RED, fleet[mac(1)]!!.desired)
    }

    @Test
    fun locateLeavesAnUnmanagedStickOnItsColor() {
        fleet.onPing(mac(1), ping(42, GREEN), -50, now)
        fleet.locate(mac(1), now)
        fleet.endLocate(mac(1), now)
        assertEquals(GREEN, fleet[mac(1)]!!.desired)
    }

    @Test
    fun commandDuringLocateWins() {
        fleet.onPing(mac(1), ping(42, RED), -50, now)
        fleet.locate(mac(1), now)
        fleet.setColor(mac(1), BLUE, now)
        fleet.endLocate(mac(1), now)
        assertEquals(BLUE, fleet[mac(1)]!!.desired)
    }
}
