package com.lightsticks.remote

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.lightsticks.remote.fleet.Fleet
import com.lightsticks.remote.fleet.RosterCodec
import com.lightsticks.remote.fleet.Stick
import com.lightsticks.remote.fleet.Timing
import com.lightsticks.remote.fleet.nextExtended
import com.lightsticks.remote.fleet.useExtended
import com.lightsticks.remote.lsbp.Capability
import com.lightsticks.remote.lsbp.Mac
import com.lightsticks.remote.lsbp.Rgb
import com.lightsticks.remote.lsbp.capabilitiesOf
import com.lightsticks.remote.radio.Advertiser
import com.lightsticks.remote.radio.PingScanner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

private const val TAG = "FleetController"
private const val SAVE_PERIOD_MS = 5_000L

/**
 * How long the radio keeps running after the UI hides: rotations and quick
 * app switches must not restart the scan, Android allows 5 starts per 30 s.
 */
private const val STOP_GRACE_MS = 5_000L

sealed interface RadioState {
    data object Idle : RadioState
    data object BluetoothOff : RadioState
    data object Starting : RadioState
    data class Running(val extended: Boolean, val slots: Int, val advDataMax: Int) : RadioState
    data class Failed(val failure: RadioFailure, val detail: String? = null) : RadioState
}

/** Why the radio is not running; the UI words it. */
enum class RadioFailure {
    NO_BLE,
    SCANNER_UNAVAILABLE,

    /** `detail` is the scan error code. */
    SCAN_FAILED,

    /** `detail` is the exception message. */
    ERROR,
}

data class FleetState(
    val sticks: List<Stick> = emptyList(),
    val allColor: Rgb? = null,
    val radio: RadioState = RadioState.Idle,
    /** Monotonic time of the snapshot, for "seen N s ago". */
    val now: Long = 0,
)

/**
 * Runs the remote: one scan for pings, advertising slots for commands and
 * the scheduler tick. Everything runs on the main thread; [Fleet] is not
 * touched from anywhere else, and only the radio job talks to [Advertiser].
 */
class FleetController(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val adapter: BluetoothAdapter? =
        context.getSystemService(BluetoothManager::class.java)?.adapter
    private val rosterFile = File(context.filesDir, "roster.json")
    private val fleet = Fleet(loadRoster())

    private val advertiser = adapter?.let { Advertiser(it) }
    private val advertiserExtended: Boolean get() = advertiser?.extended == true
    private val scanner = adapter?.let {
        PingScanner(
            it,
            onPing = { mac, ping, rssi, time ->
                if (fleet.onPing(mac, ping, rssi, time)) dirty = true
                // A stick deaf to extended: go legacy right away (protocol, 7.4).
                if (advertiserExtended && Capability.EXT_ADV_RX !in capabilitiesOf(ping.model)) replan.trySend(Unit)
            },
            onFailed = { code -> fail(RadioFailure.SCAN_FAILED, code.toString()) },
        )
    }

    /** Saves run one at a time, in order. */
    private val io = Dispatchers.IO.limitedParallelism(1)

    /** Wakes the radio job to rebuild the air after a command. */
    private val replan = Channel<Unit>(Channel.CONFLATED)
    private var urgent = false
    private var dirty = false
    private var radioJob: Job? = null
    private var pendingStop: Job? = null
    private var foreground = false
    private var permitted = false

    private val _state = MutableStateFlow(FleetState())
    val state: StateFlow<FleetState> = _state.asStateFlow()

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refresh()
    }

    init {
        ContextCompat.registerReceiver(
            context,
            btReceiver,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        publish()
    }

    val bluetoothEnabled: Boolean get() = adapter?.isEnabled == true

    /** The UI is visible. The radio runs while it is, plus [STOP_GRACE_MS]. */
    fun setForeground(on: Boolean) {
        pendingStop?.cancel()
        pendingStop = null
        if (on) {
            foreground = true
            refresh()
        } else {
            save()
            pendingStop = scope.launch {
                delay(STOP_GRACE_MS)
                foreground = false
                refresh()
            }
        }
    }

    fun setPermitted(on: Boolean) {
        permitted = on
        refresh()
    }

    // Commands. Each one changes the target and rebuilds the air right away (1.5).

    fun setColor(mac: Mac, color: Rgb) = command { fleet.setColor(mac, color, it) }

    fun setAllColor(color: Rgb) = command { fleet.setAllColor(color, it) }

    /** Individual records for each stick; leaves the "all" mode. */
    fun setColors(macs: Collection<Mac>, color: Rgb) = command { now ->
        for (mac in macs) fleet.setColor(mac, color, now)
    }

    /** A color per stick in one command, e.g. a preset; unknown MACs are skipped. */
    fun setColors(colors: Map<Mac, Rgb>) = command { now ->
        for ((mac, color) in colors) fleet.setColor(mac, color, now)
    }

    fun release(mac: Mac) = command { fleet.release(mac, it) }

    /** While held: the stick shows a random color; then its own one comes back. */
    fun locate(mac: Mac, on: Boolean) = command { if (on) fleet.locate(mac, it) else fleet.endLocate(mac, it) }

    fun setId(mac: Mac, id: Int): Boolean {
        var ok = false
        command { ok = fleet.setId(mac, id, it) }
        return ok
    }

    fun resolveConflicts() = command { fleet.resolveConflicts(it) }

    // Roster edits. They do not touch the air.

    fun setLabel(mac: Mac, label: String?) = edit { fleet.setLabel(mac, label) }

    /** A removed stick is bailed, so it has nothing on air. */
    fun remove(mac: Mac) = edit { fleet.remove(mac) }

    fun isIdFree(id: Int, mac: Mac): Boolean = fleet.isIdFree(id, mac)

    fun freeId(): Int = fleet.freeId()

    private fun command(change: (now: Long) -> Unit) {
        change(SystemClock.elapsedRealtime())
        urgent = true
        replan.trySend(Unit)
        edit {}
    }

    private fun edit(change: () -> Unit) {
        change()
        dirty = true
        publish()
        save()
    }

    private fun refresh() {
        val shouldRun = foreground && permitted && bluetoothEnabled
        when {
            shouldRun && radioJob?.isActive != true -> startRadio()
            !shouldRun && radioJob != null -> stopRadio(if (permitted && !bluetoothEnabled) RadioState.BluetoothOff else RadioState.Idle)
            !shouldRun && permitted && !bluetoothEnabled -> setRadio(RadioState.BluetoothOff)
        }
    }

    private fun startRadio() {
        val advertiser = advertiser
        val scanner = scanner
        if (advertiser == null || scanner == null) {
            setRadio(RadioState.Failed(RadioFailure.NO_BLE))
            return
        }
        setRadio(RadioState.Starting)
        radioJob = scope.launch {
            try {
                if (!scanner.start()) {
                    fail(RadioFailure.SCANNER_UNAVAILABLE)
                    return@launch
                }
                val caps = fleet.airCaps(SystemClock.elapsedRealtime())
                if (!advertiser.start(extended = Capability.EXT_ADV_RX in caps)) {
                    Log.w(TAG, "no advertising sets: commands will not be sent")
                }
                setRunning()
                runAir(advertiser)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // SecurityException when a permission is revoked, or the
                // stack throwing while Bluetooth goes down.
                Log.e(TAG, "radio failed", e)
                fail(RadioFailure.ERROR, e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /** The scheduler: a tick every [Timing.TICK], a replan as soon as a command comes. */
    private suspend fun CoroutineScope.runAir(advertiser: Advertiser) {
        replan.tryReceive()
        urgent = true
        var nextTick = 0L
        var lastSave = SystemClock.elapsedRealtime()
        while (isActive) {
            val wait = nextTick - SystemClock.elapsedRealtime()
            val woken = wait > 0 && withTimeoutOrNull(wait) { replan.receive() } != null
            if (woken) {
                air(advertiser, tick = false)
                continue
            }
            air(advertiser, tick = true)
            val now = SystemClock.elapsedRealtime()
            nextTick = now + Timing.TICK
            if (now - lastSave >= SAVE_PERIOD_MS) {
                save()
                lastSave = now
            }
        }
    }

    private fun stopRadio(next: RadioState) {
        radioJob?.cancel()
        radioJob = null
        scanner?.stop()
        advertiser?.stop()
        setRadio(next)
    }

    private suspend fun air(advertiser: Advertiser, tick: Boolean) {
        val now = SystemClock.elapsedRealtime()
        matchKind(advertiser, now, tick)
        val plan = if (tick) {
            fleet.tick(now, advertiser.mode, advertiser.slotCount)
        } else {
            fleet.replan(advertiser.mode, advertiser.slotCount)
        }
        val wasUrgent = urgent
        urgent = false
        val shown = advertiser.show(plan.packets.map { it.bytes }, wasUrgent)
        // Only what really went on air counts as an airing (1.5).
        if (tick) fleet.markAired(shown.onAir.map { plan.packets[it] })
        if (shown.dataTooLarge && advertiser.extended) {
            Log.w(TAG, "controller rejected extended data, switching to legacy")
            advertiser.fallBackToLegacy()
            setRunning()
            val legacy = fleet.replan(advertiser.mode, advertiser.slotCount)
            advertiser.show(legacy.packets.map { it.bytes }, urgent = true)
        }
        if (tick) publish()
    }

    /**
     * Switches the advertising kind to what the sticks on link receive
     * (implementation_v1.md, 1.4). The new sets start empty, and the next
     * plan goes on air urgently in the new mode.
     */
    private suspend fun matchKind(advertiser: Advertiser, now: Long, tick: Boolean) {
        val wanted = useExtended(advertiser.canExtend, fleet.airCaps(now))
        val next = nextExtended(advertiser.extended, wanted, tick) ?: return
        Log.i(TAG, "switching to ${if (next) "extended" else "legacy"} advertising")
        advertiser.restart(next)
        setRunning()
        urgent = true
    }

    private fun setRunning() {
        val a = advertiser ?: return
        setRadio(RadioState.Running(a.extended, a.slotCount, a.mode.advDataMax))
    }

    private fun fail(failure: RadioFailure, detail: String? = null) {
        stopRadio(RadioState.Failed(failure, detail))
    }

    private fun setRadio(radio: RadioState) {
        _state.value = _state.value.copy(radio = radio)
    }

    private fun publish() {
        _state.value = _state.value.copy(
            sticks = fleet.roster.sortedWith(compareBy({ it.id }, { it.mac.value })),
            allColor = fleet.allColor,
            now = SystemClock.elapsedRealtime(),
        )
    }

    private fun loadRoster(): List<Stick> {
        if (!rosterFile.exists()) return emptyList()
        return try {
            val decoded = RosterCodec.decode(rosterFile.readText())
            if (decoded.skipped > 0) Log.w(TAG, "skipped ${decoded.skipped} broken roster entries")
            decoded.sticks
        } catch (e: Exception) {
            // Keep the file for a human: the next save would overwrite it.
            val backup = File(rosterFile.parentFile, "roster.bad-${System.currentTimeMillis()}.json")
            Log.e(TAG, "cannot read roster, moved to ${backup.name}", e)
            rosterFile.renameTo(backup)
            emptyList()
        }
    }

    private fun save() {
        if (!dirty) return
        dirty = false
        // Sticks are immutable: the snapshot is safe to encode off the main thread.
        val snapshot = fleet.roster
        scope.launch {
            withContext(io) {
                runCatching {
                    val tmp = File(rosterFile.parentFile, rosterFile.name + ".tmp")
                    tmp.writeText(RosterCodec.encode(snapshot))
                    if (!tmp.renameTo(rosterFile)) error("rename failed")
                }.onFailure { Log.e(TAG, "cannot save roster", it) }
            }
        }
    }
}
