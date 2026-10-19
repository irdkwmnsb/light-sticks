package com.lightsticks.remote.fleet

import com.lightsticks.remote.color.hsvToRgb
import com.lightsticks.remote.color.rgbToHsv
import com.lightsticks.remote.lsbp.BROADCAST_ID
import com.lightsticks.remote.lsbp.Capability
import com.lightsticks.remote.lsbp.Mac
import com.lightsticks.remote.lsbp.PingRecord
import com.lightsticks.remote.lsbp.RecordType
import com.lightsticks.remote.lsbp.Rgb
import com.lightsticks.remote.lsbp.SetColorRecord
import com.lightsticks.remote.lsbp.SetIdRecord
import com.lightsticks.remote.lsbp.encode
import com.lightsticks.remote.lsbp.isAssignableId
import kotlin.random.Random

/** Records per message the advertiser can carry (protocol, 5). */
data class AirMode(val advDataMax: Int) {
    val colorsPerPacket: Int = RecordType.SetColor.maxRecords(advDataMax)
    val idsPerPacket: Int = RecordType.SetId.maxRecords(advDataMax)
}

/** An LSBP message and the sticks whose commands it carries. */
class Packet(val bytes: ByteArray, val macs: Set<Mac>)

/** What goes on air until the next tick: one packet per advertising slot. */
class AirPlan(val packets: List<Packet>) {
    val aired: Set<Mac> = packets.flatMapTo(HashSet()) { it.macs }
}

/**
 * The phone side of LSBP as a pure state machine (implementation_v1.md,
 * 1.1–1.5): the roster, link statuses, and the scheduler that turns target
 * state into packets. Time is passed in; nothing here touches BLE.
 *
 * Invariant (protocol, 7.2): every plan holds at most one record per MAC
 * for `SET_ID` and at most one applicable `SET_COLOR` message per stick.
 */
class Fleet(roster: Collection<Stick> = emptyList(), private val random: Random = Random.Default) {
    private val sticks = LinkedHashMap<Mac, Stick>().apply { roster.forEach { put(it.mac, it) } }
    private var cursor = 0
    private var lastAired: Set<Mac> = emptySet()

    /** Sticks being located, and the color each goes back to afterwards. */
    private val locating = HashMap<Mac, Rgb>()

    /** Color of the "all sticks" mode; null — the mode is off. */
    var allColor: Rgb? = null
        private set

    val roster: List<Stick> get() = sticks.values.toList()

    operator fun get(mac: Mac): Stick? = sticks[mac]

    /** Common capabilities of the sticks on link at `now` (protocol, 7.4). */
    fun airCaps(now: Long): Set<Capability> = airCaps(sticks.values, now)

    /**
     * Handles a ping. Returns true if something the roster stores changed:
     * a new stick, or its ID, model, firmware, color or battery.
     */
    fun onPing(mac: Mac, ping: PingRecord, rssi: Int?, now: Long): Boolean {
        val before = sticks[mac]
        val base = before ?: Stick(
            mac = mac,
            id = ping.id,
            model = ping.model,
            fw = ping.fw,
            color = ping.color,
            battery = null,
            desired = allColor,
        )
        var s = base.copy(
            id = ping.id,
            model = ping.model,
            fw = ping.fw,
            color = ping.color,
            battery = ping.battery.takeIf { it in 0..100 },
            rssi = rssi,
            lastSeen = now,
        )
        val last = base.lastSeen
        s = when {
            base.bailed -> s.copy(aliveSince = now, pings = listOf(now), onTimeStreak = 0, airings = 0, overdueSince = null)
            // Another report of the same advertising event.
            last != null && now - last < Timing.PING_DEDUP -> s.copy(lastSeen = last)
            else -> s.copy(
                pings = (base.pings + now).filter { it > now - Timing.LOSS_WINDOW },
                onTimeStreak = if (last != null && now - last <= Timing.ON_TIME) base.onTimeStreak + 1 else 0,
            )
        }
        if (s.desiredId == s.id) s = s.copy(desiredId = null)
        // ID 0x0000 and 0xFFFF are not addressable (2.2): move the stick off it.
        if (!isAssignableId(s.id) && s.desiredId == null) s = s.copy(desiredId = freeId())
        s = trackPending(before, s, now)
        sticks[mac] = s.copy(link = nextLinkStatus(s.link, s, now))
        return before == null || before.id != s.id || before.model != s.model || before.fw != s.fw ||
            before.color != s.color || before.battery != s.battery || before.desiredId != s.desiredId
    }

    /**
     * Scheduler tick (1.5): counts airings, refreshes statuses and returns
     * the next `slots` packets of the queue.
     */
    fun tick(now: Long, mode: AirMode, slots: Int): AirPlan {
        for (mac in lastAired) {
            val s = sticks[mac] ?: continue
            if (!s.pending) continue
            val airings = s.airings + 1
            val overdue = s.overdueSince ?: now.takeIf { airings >= Timing.LAG_AIRINGS }
            sticks[mac] = s.copy(airings = airings, overdueSince = overdue)
        }
        for (e in sticks.entries) {
            val s = e.value.copy(pings = e.value.pings.filter { it > now - Timing.LOSS_WINDOW })
            e.setValue(s.copy(link = nextLinkStatus(s.link, s, now)))
        }
        refreshConflicts(now)
        if (allColor != null && sticks.values.none { !it.bailed && it.colorPending }) allColor = null

        val plan = take(buildQueue(mode), slots)
        lastAired = plan.aired
        return plan
    }

    /**
     * Narrows the last tick's airings to the packets that really went on
     * air; by default [tick] assumes all of them did.
     */
    fun markAired(packets: Collection<Packet>) {
        lastAired = packets.flatMapTo(HashSet()) { it.macs }
    }

    /**
     * Rebuilds the plan right after a change of target state (1.5). The
     * packets aired so far are not counted as a full tick.
     */
    fun replan(mode: AirMode, slots: Int): AirPlan {
        cursor = 0
        lastAired = emptySet()
        return take(buildQueue(mode), slots)
    }

    /** Sets one stick's color and leaves the "all" mode. */
    fun setColor(mac: Mac, color: Rgb, now: Long) {
        val s = sticks[mac] ?: return
        allColor = null
        locating.remove(mac)
        retarget(s.copy(desired = color), now)
    }

    /** Stops managing the stick: whatever it shows stays. */
    fun release(mac: Mac, now: Long) {
        val s = sticks[mac] ?: return
        allColor = null
        locating.remove(mac)
        retarget(s.copy(desired = null), now)
    }

    /**
     * Lights the stick in a random saturated hue far from what it shows, to
     * find it in the crowd; [endLocate] puts the old color back. Leaves the
     * "all" mode, like [setColor].
     */
    fun locate(mac: Mac, now: Long) {
        val s = sticks[mac] ?: return
        val back = locating.getOrPut(mac) { s.desired ?: s.color }
        val hue = rgbToHsv(back).first + random.nextInt(90, 271)
        allColor = null
        retarget(s.copy(desired = hsvToRgb(hue, 1f, 1f)), now)
    }

    /**
     * Ends [locate]: the stick goes back to the color it had. An unmanaged
     * stick stays managed with that color, or it would keep the random one.
     * Does nothing if a command changed the stick in between.
     */
    fun endLocate(mac: Mac, now: Long) {
        val back = locating.remove(mac) ?: return
        val s = sticks[mac] ?: return
        retarget(s.copy(desired = back), now)
    }

    /** Sets every stick of the roster, and every stick found while the mode lasts. */
    fun setAllColor(color: Rgb, now: Long) {
        allColor = color
        locating.clear()
        for (s in sticks.values.toList()) retarget(s.copy(desired = color), now)
    }

    /** Whether `id` is free for `mac`: no other stick has or is getting it. */
    fun isIdFree(id: Int, mac: Mac? = null): Boolean =
        isAssignableId(id) && sticks.values.none { it.mac != mac && (it.id == id || it.desiredId == id) }

    /** Reassigns the stick's ID. Returns false if `newId` is taken or invalid. */
    fun setId(mac: Mac, newId: Int, now: Long): Boolean {
        val s = sticks[mac] ?: return false
        if (!isIdFree(newId, mac)) return false
        retarget(s.copy(desiredId = newId.takeIf { it != s.id }), now)
        return true
    }

    fun freeId(): Int {
        while (true) {
            val id = random.nextInt(0x0001, 0xFFFF)
            if (isIdFree(id)) return id
        }
    }

    /** Moves all but one stick of each conflicting ID to a free ID (1.3). */
    fun resolveConflicts(now: Long): Int {
        val groups = sticks.values
            .filter { it.conflict && !it.idPending }
            .groupBy { it.id }
            .values
            .filter { it.size > 1 }
        var moved = 0
        for (group in groups) {
            for (s in group.sortedBy { it.mac.value }.drop(1)) {
                if (setId(s.mac, freeId(), now)) moved++
            }
        }
        return moved
    }

    fun setLabel(mac: Mac, label: String?) {
        val s = sticks[mac] ?: return
        sticks[mac] = s.copy(label = label?.trim()?.takeIf { it.isNotEmpty() })
    }

    /** Removes a bailed stick; it comes back as new if it pings again (1.3). */
    fun remove(mac: Mac): Boolean {
        if (sticks[mac]?.bailed != true) return false
        sticks.remove(mac)
        locating.remove(mac)
        return true
    }

    private fun retarget(s: Stick, now: Long) {
        val t = if (s.unconfirmed) {
            s.copy(pendingSince = now, airings = 0, overdueSince = null)
        } else {
            s.copy(pendingSince = null, airings = 0, overdueSince = null)
        }
        sticks[s.mac] = t.copy(link = nextLinkStatus(t.link, t, now))
        lastAired = lastAired - s.mac
    }

    private fun trackPending(before: Stick?, after: Stick, now: Long): Stick = when {
        !after.unconfirmed -> after.copy(pendingSince = null, airings = 0, overdueSince = null)
        before?.unconfirmed != true -> after.copy(pendingSince = now, airings = 0, overdueSince = null)
        else -> after
    }

    /** Two MACs with one ID within LOSS_WINDOW are both in conflict (1.3). */
    private fun refreshConflicts(now: Long) {
        val recent = sticks.values.filter { it.lastSeen != null && now - it.lastSeen <= Timing.LOSS_WINDOW }
        val counts = recent.groupingBy { it.id }.eachCount()
        val recentMacs = recent.mapTo(HashSet()) { it.mac }
        for (e in sticks.entries) {
            val conflict = e.key in recentMacs && (counts[e.value.id] ?: 0) > 1
            if (conflict != e.value.conflict) e.setValue(e.value.copy(conflict = conflict))
        }
    }

    private fun buildQueue(mode: AirMode): List<Packet> {
        val order = compareBy<Stick>({ it.link.status != LinkStatus.LAGGING }, { it.pendingSince ?: Long.MAX_VALUE })
        val pending = sticks.values.filter { it.pending }.sortedWith(order)
        val queue = ArrayList<Packet>()

        pending.filter { it.idPending && isIdFree(it.desiredId!!, it.mac) }.chunked(mode.idsPerPacket).mapTo(queue) { chunk ->
            Packet(
                encode(RecordType.SetId, chunk.map { SetIdRecord(it.mac, it.desiredId!!) }),
                chunk.mapTo(HashSet()) { it.mac },
            )
        }

        val all = allColor
        val live = sticks.values.filter { !it.bailed }
        if (all != null) {
            val covered = live.filter { it.colorPending }.mapTo(HashSet()) { it.mac }
            if (covered.isNotEmpty()) {
                queue += Packet(encode(RecordType.SetColor, listOf(SetColorRecord(BROADCAST_ID, all))), covered)
            }
            return queue
        }

        // One record per ID. Sticks sharing an ID are addressed together and
        // only when they all want the same color (1.1); a stick moving to a
        // new ID waits for the move.
        val byId = live.groupBy { it.id }
        val records = pending
            .filter { it.colorPending && !it.idPending && isAssignableId(it.id) }
            .distinctBy { it.id }
            .filter { s -> byId.getValue(s.id).all { it.desired == s.desired } }
        records.chunked(mode.colorsPerPacket).mapTo(queue) { chunk ->
            Packet(
                encode(RecordType.SetColor, chunk.map { SetColorRecord(it.id, it.desired!!) }),
                chunk.flatMapTo(HashSet()) { s -> byId.getValue(s.id).filter { it.colorPending }.map { it.mac } },
            )
        }
        return queue
    }

    private fun take(queue: List<Packet>, slots: Int): AirPlan {
        if (queue.size <= slots) {
            cursor = 0
            return AirPlan(queue)
        }
        val start = cursor % queue.size
        cursor = (start + slots) % queue.size
        return AirPlan(List(slots) { queue[(start + it) % queue.size] })
    }
}
