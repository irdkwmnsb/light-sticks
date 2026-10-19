package com.lightsticks.remote.fleet

import com.lightsticks.remote.lsbp.Mac
import com.lightsticks.remote.lsbp.Rgb

/** Constants of docs/implementation_v1.md, 1.7. Times in milliseconds. */
object Timing {
    const val PING_PERIOD = 1_000L
    const val LAG_SILENCE = 3_500L
    const val BAIL_SILENCE = 10_000L
    const val LOSS_WINDOW = 10_000L
    const val LOSS_MIN_PINGS = 5
    const val LAG_AIRINGS = 3
    const val RECOVER_PINGS = 3
    const val TICK = 300L
    const val MAX_SLOTS = 4
    const val BATTERY_LOW = 20

    /** A ping no later than this after the previous one is on time. */
    const val ON_TIME = PING_PERIOD * 3 / 2

    /**
     * Reports closer than this to the previous one count as one ping: the
     * same advertising event, or the fast pings after a change (protocol
     * 3.2). They still update the state, but do not pad the loss window.
     */
    const val PING_DEDUP = PING_PERIOD / 2
}

enum class LinkStatus { RESPONSIVE, LAGGING, BAILED }

enum class LagReason { LOSING_PINGS, NOT_APPLYING }

data class Link(val status: LinkStatus, val reason: LagReason? = null) {
    companion object {
        val RESPONSIVE = Link(LinkStatus.RESPONSIVE)
        val BAILED = Link(LinkStatus.BAILED)
    }
}

/**
 * A stick in the roster, keyed by MAC (implementation_v1.md, 1.1). Times are
 * on the monotonic clock of the phone; `lastSeen == null` means not seen
 * since the app started.
 */
data class Stick(
    val mac: Mac,
    val id: Int,
    val model: Int,
    val fw: Int,
    val color: Rgb,
    /** 0..100, or null when unknown. */
    val battery: Int?,
    val label: String? = null,
    val rssi: Int? = null,
    val lastSeen: Long? = null,
    val aliveSince: Long? = null,
    val pings: List<Long> = emptyList(),
    val onTimeStreak: Int = 0,
    /** Target color; null — the stick is not managed. */
    val desired: Rgb? = null,
    val pendingSince: Long? = null,
    val airings: Int = 0,
    val overdueSince: Long? = null,
    /** Target ID after `SET_ID`; null — no reassignment. */
    val desiredId: Int? = null,
    val conflict: Boolean = false,
    val link: Link = Link.BAILED,
) {
    val colorPending: Boolean get() = desired != null && desired != color
    val idPending: Boolean get() = desiredId != null && desiredId != id
    val unconfirmed: Boolean get() = colorPending || idPending
    val bailed: Boolean get() = link.status == LinkStatus.BAILED

    /** Has a command to deliver (1.5). */
    val pending: Boolean get() = !bailed && unconfirmed

    val lowBattery: Boolean get() = battery != null && battery <= Timing.BATTERY_LOW
}

/** Link status of `stick` at `now`, given its previous status (1.2). */
fun nextLinkStatus(prev: Link, stick: Stick, now: Long): Link {
    val lastSeen = stick.lastSeen ?: return Link.BAILED
    if (now - lastSeen > Timing.BAIL_SILENCE) return Link.BAILED

    val aliveSince = stick.aliveSince ?: lastSeen
    val overdueSince = stick.overdueSince
    val reason = when {
        now - lastSeen > Timing.LAG_SILENCE -> LagReason.LOSING_PINGS
        now - aliveSince >= Timing.LOSS_WINDOW &&
            stick.pings.count { it > now - Timing.LOSS_WINDOW } < Timing.LOSS_MIN_PINGS -> LagReason.LOSING_PINGS
        overdueSince != null && lastSeen > overdueSince && stick.unconfirmed -> LagReason.NOT_APPLYING
        else -> null
    }
    if (reason != null) return Link(LinkStatus.LAGGING, reason)
    if (prev.status == LinkStatus.LAGGING && stick.onTimeStreak < Timing.RECOVER_PINGS) return prev
    return Link.RESPONSIVE
}
