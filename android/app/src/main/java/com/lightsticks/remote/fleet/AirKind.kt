package com.lightsticks.remote.fleet

import com.lightsticks.remote.lsbp.Capability
import com.lightsticks.remote.lsbp.capabilitiesOf

/** On link: pinged within [Timing.BAIL_SILENCE], i.e. not bailed (protocol, 7.4). */
fun Stick.onLink(now: Long): Boolean = lastSeen != null && now - lastSeen <= Timing.BAIL_SILENCE

/**
 * Common capabilities of the sticks on link (protocol, 7.4): the
 * intersection of their models' sets. With nobody on link — every
 * capability the remote knows.
 */
fun airCaps(sticks: Collection<Stick>, now: Long): Set<Capability> {
    val caps = Capability.entries.toMutableSet()
    for (s in sticks) if (s.onLink(now)) caps.retainAll(capabilitiesOf(s.model))
    return caps
}

/**
 * Whether commands go in extended advertising (implementation_v1.md, 1.4):
 * the controller can do it and every stick on link receives it.
 */
fun useExtended(controllerExtended: Boolean, caps: Set<Capability>): Boolean =
    controllerExtended && Capability.EXT_ADV_RX in caps

/**
 * The kind to switch to, or null to stay. A downgrade is due at once, an
 * upgrade waits for a tick (implementation_v1.md, 1.4).
 */
fun nextExtended(current: Boolean, wanted: Boolean, tick: Boolean): Boolean? = when {
    wanted == current -> null
    !wanted -> false
    tick -> true
    else -> null
}
