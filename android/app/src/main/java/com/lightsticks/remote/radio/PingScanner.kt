package com.lightsticks.remote.radio

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.util.Log
import com.lightsticks.remote.lsbp.COMPANY_ID
import com.lightsticks.remote.lsbp.MAGIC
import com.lightsticks.remote.lsbp.Mac
import com.lightsticks.remote.lsbp.Message
import com.lightsticks.remote.lsbp.Parsed
import com.lightsticks.remote.lsbp.PingRecord
import com.lightsticks.remote.lsbp.findMessage
import com.lightsticks.remote.lsbp.parse

private const val TAG = "PingScanner"

/**
 * One scan for the whole session (Android allows 5 starts per 30 s), low
 * latency, filtered to LSBP manufacturer data (implementation_v1.md, 1.6).
 * Callbacks arrive on the main thread.
 */
@SuppressLint("MissingPermission")
class PingScanner(
    private val adapter: BluetoothAdapter,
    private val onPing: (mac: Mac, ping: PingRecord, rssi: Int, timeMs: Long) -> Unit,
    private val onFailed: (errorCode: Int) -> Unit,
) {
    private var running = false

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) = handle(result)

        override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach(::handle)

        override fun onScanFailed(errorCode: Int) {
            Log.w(TAG, "scan failed: $errorCode")
            running = false
            onFailed(errorCode)
        }
    }

    fun start(): Boolean {
        if (running) return true
        val scanner = adapter.bluetoothLeScanner ?: return false
        val filter = ScanFilter.Builder()
            .setManufacturerData(COMPANY_ID, MAGIC, byteArrayOf(-1, -1))
            .build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .setReportDelay(0)
            .build()
        scanner.startScan(listOf(filter), settings, callback)
        running = true
        return true
    }

    fun stop() {
        if (!running) return
        running = false
        runCatching { adapter.bluetoothLeScanner?.stopScan(callback) }
    }

    private fun handle(result: ScanResult) {
        val bytes = result.scanRecord?.bytes ?: return
        val message = findMessage(bytes) ?: return
        val parsed = parse(message) as? Parsed.Ok ?: return
        // Our own commands match the filter too; only pings matter here (7.3).
        val ping = (parsed.message as? Message.Ping)?.records?.firstOrNull() ?: return
        val mac = runCatching { Mac.parse(result.device.address) }.getOrNull() ?: return
        onPing(mac, ping, result.rssi, result.timestampNanos / 1_000_000)
    }
}
