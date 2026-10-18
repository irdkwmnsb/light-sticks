package com.lightsticks.remote.radio

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.util.Log
import com.lightsticks.remote.fleet.AirMode
import com.lightsticks.remote.fleet.Timing
import com.lightsticks.remote.lsbp.COMPANY_ID
import com.lightsticks.remote.lsbp.EXTENDED_ADV_DATA_MAX
import com.lightsticks.remote.lsbp.LEGACY_ADV_DATA_MAX
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "Advertiser"
private const val OP_TIMEOUT_MS = 1_000L
private const val STATUS_TIMEOUT = -1

/**
 * Result of [Advertiser.show]: indices of the packets that are on air now,
 * and whether the controller refused the data as too large.
 */
class ShowResult(val onAir: Set<Int>, val dataTooLarge: Boolean)

/**
 * Up to [Timing.MAX_SLOTS] non-connectable, non-scannable advertising sets
 * (implementation_v1.md, 1.4). Data of a running set is swapped with
 * `setAdvertisingData` without restarting it.
 *
 * Not thread-safe: call from the main thread, one operation at a time.
 */
@SuppressLint("MissingPermission")
class Advertiser(private val adapter: BluetoothAdapter) {
    private var slots: List<Slot> = emptyList()

    var extended: Boolean = false
        private set

    var mode: AirMode = AirMode(LEGACY_ADV_DATA_MAX)
        private set

    /** K: sets that started. */
    val slotCount: Int get() = slots.size

    /** Starts the sets, extended if the controller claims support. */
    suspend fun start(): Boolean {
        stop()
        if (adapter.isLeExtendedAdvertisingSupported) {
            val status = startSlots(extended = true)
            if (slots.isNotEmpty()) return true
            Log.w(TAG, "extended advertising failed ($status), falling back to legacy")
        }
        startSlots(extended = false)
        return slots.isNotEmpty()
    }

    /** Downgrades to legacy, for a controller that rejects our extended data. */
    suspend fun fallBackToLegacy(): Boolean {
        stop()
        startSlots(extended = false)
        return slots.isNotEmpty()
    }

    /**
     * Puts `packets` on air, one per slot; slots beyond them are disabled.
     * With `urgent`, slots whose content changes are disabled first, so no
     * stale packet is on air together with a new one (protocol, 7.2).
     */
    suspend fun show(packets: List<ByteArray>, urgent: Boolean): ShowResult {
        // A snapshot: stop() may replace the list while we are suspended.
        val slots = slots
        val wanted = packets.take(slots.size)
        // Packet index per slot. Packets already on air stay where they are.
        val assignment = arrayOfNulls<Int>(slots.size)
        val rest = ArrayList<Int>()
        for ((k, p) in wanted.withIndex()) {
            val i = slots.indices.firstOrNull { assignment[it] == null && slots[it].payload?.contentEquals(p) == true }
            if (i != null) assignment[i] = k else rest += k
        }
        for (k in rest) assignment[assignment.indexOfFirst { it == null }] = k

        if (urgent) {
            for ((i, slot) in slots.withIndex()) {
                val p = assignment[i]?.let { packets[it] }
                if (slot.enabled != false && slot.payload?.contentEquals(p) != true) slot.enable(false)
            }
        }
        val onAir = HashSet<Int>()
        var tooLarge = false
        for ((i, slot) in slots.withIndex()) {
            val k = assignment[i]
            if (k == null) {
                if (slot.enabled != false) slot.enable(false)
                continue
            }
            val p = packets[k]
            if (slot.payload?.contentEquals(p) != true) {
                val status = slot.setData(p)
                if (status != AdvertisingSetCallback.ADVERTISE_SUCCESS) {
                    Log.w(TAG, "setAdvertisingData failed: $status")
                    if (status == AdvertisingSetCallback.ADVERTISE_FAILED_DATA_TOO_LARGE) tooLarge = true
                    // Unknown content must not stay on air.
                    if (slot.enabled != false) slot.enable(false)
                    continue
                }
            }
            if (slot.enabled != true) slot.enable(true)
            if (slot.enabled == true) onAir += k
        }
        return ShowResult(onAir, tooLarge)
    }

    fun stop() {
        val advertiser = adapter.bluetoothLeAdvertiser
        for (slot in slots) {
            runCatching { advertiser?.stopAdvertisingSet(slot) }
        }
        slots = emptyList()
    }

    /** Starts as many sets as the controller gives, up to MAX_SLOTS. Returns the last status. */
    private suspend fun startSlots(extended: Boolean): Int {
        val advertiser = adapter.bluetoothLeAdvertiser ?: return STATUS_TIMEOUT
        this.extended = extended
        mode = AirMode(
            if (extended) minOf(adapter.leMaximumAdvertisingDataLength, EXTENDED_ADV_DATA_MAX) else LEGACY_ADV_DATA_MAX,
        )
        val params = AdvertisingSetParameters.Builder()
            .setLegacyMode(!extended)
            .setConnectable(false)
            .setScannable(false)
            .setInterval(AdvertisingSetParameters.INTERVAL_MIN)
            .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_HIGH)
            .apply {
                if (extended) {
                    setPrimaryPhy(BluetoothDevice.PHY_LE_1M)
                    setSecondaryPhy(BluetoothDevice.PHY_LE_1M)
                }
            }
            .build()

        val started = ArrayList<Slot>()
        var status = AdvertisingSetCallback.ADVERTISE_SUCCESS
        for (n in 0 until Timing.MAX_SLOTS) {
            val slot = Slot()
            // A set starts enabled; empty data is harmless: sticks ignore it.
            status = runCatching {
                slot.await(Op.Start) {
                    advertiser.startAdvertisingSet(params, AdvertiseData.Builder().build(), null, null, null, slot)
                }
            }.getOrElse {
                Log.w(TAG, "startAdvertisingSet threw", it)
                STATUS_TIMEOUT
            }
            if (status != AdvertisingSetCallback.ADVERTISE_SUCCESS || slot.set == null) {
                runCatching { advertiser.stopAdvertisingSet(slot) }
                break
            }
            slot.enabled = true
            slot.enable(false)
            started += slot
        }
        slots = started
        if (started.isNotEmpty()) {
            Log.i(TAG, "started ${started.size} ${if (extended) "extended" else "legacy"} sets, adv data ${mode.advDataMax} B")
        }
        return status
    }

    private sealed interface Op {
        data object Start : Op
        data object Data : Op
        data class Enable(val on: Boolean) : Op
    }

    private class Slot : AdvertisingSetCallback() {
        var set: AdvertisingSet? = null
        var payload: ByteArray? = null

        /** Whether the set is transmitting; null — unknown after a lost callback. */
        var enabled: Boolean? = false

        private var waitingFor: Op? = null
        private var waiting: CompletableDeferred<Int>? = null

        /**
         * Runs `call` and waits for its callback. A callback of another
         * operation, e.g. one that arrives after its own timeout, is ignored.
         */
        suspend fun await(op: Op, call: () -> Unit): Int {
            val done = CompletableDeferred<Int>()
            waitingFor = op
            waiting = done
            try {
                call()
                return withTimeoutOrNull(OP_TIMEOUT_MS) { done.await() } ?: STATUS_TIMEOUT
            } finally {
                if (waiting === done) {
                    waiting = null
                    waitingFor = null
                }
            }
        }

        suspend fun setData(p: ByteArray): Int {
            val data = AdvertiseData.Builder()
                .addManufacturerData(COMPANY_ID, p)
                .setIncludeDeviceName(false)
                .setIncludeTxPowerLevel(false)
                .build()
            val status = await(Op.Data) { set?.setAdvertisingData(data) }
            payload = if (status == ADVERTISE_SUCCESS) p else null
            return status
        }

        suspend fun enable(on: Boolean) {
            val status = await(Op.Enable(on)) { set?.enableAdvertising(on, 0, 0) }
            enabled = when (status) {
                ADVERTISE_SUCCESS -> on
                STATUS_TIMEOUT -> null
                else -> enabled
            }
            if (status != ADVERTISE_SUCCESS) Log.w(TAG, "enableAdvertising($on) failed: $status")
        }

        private fun complete(op: Op, status: Int) {
            if (waitingFor != op) return
            waiting?.complete(status)
        }

        override fun onAdvertisingSetStarted(set: AdvertisingSet?, txPower: Int, status: Int) {
            this.set = set
            complete(Op.Start, status)
        }

        override fun onAdvertisingDataSet(set: AdvertisingSet?, status: Int) = complete(Op.Data, status)

        override fun onAdvertisingEnabled(set: AdvertisingSet?, enable: Boolean, status: Int) =
            complete(Op.Enable(enable), status)
    }
}
