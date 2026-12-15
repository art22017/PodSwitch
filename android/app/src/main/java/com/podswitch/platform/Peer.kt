package com.podswitch.platform

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.*
import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.podswitch.core.Packet
import java.io.File

/** Only signed request/response bursts. No heartbeat or device name in advertisements. */
@SuppressLint("MissingPermission")
class Peer(
    private val context: Context, private val address: String,
    private val connector: AndroidBluetoothConnector,
    private val report: (String?) -> Unit,
) {
    private val adapter = context.getSystemService(BluetoothManager::class.java).adapter
    private val audio = context.getSystemService(AudioManager::class.java)
    private val store = context.getSharedPreferences("peer", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private var packet: Packet? = null
    private var request = 0L
    private var release = 0L
    private var manual = false
    private var last = store.getLong("last", 0)
    private var advertising: AdvertiseCallback? = null
    private val silence = Runnable { stopSending() }
    private val fallback = Runnable {
        Log.i("PodSwitch", "No BLE response")
        finishRequest(true)
    }
    private val verify = Runnable { released(!connector.linked(address)) }

    private val filter = ScanFilter.Builder().setManufacturerData(COMPANY, byteArrayOf(80,83)).build()
    private var boost: ScanCallback? = null
    private var lastBoost = -8000L

    // Briefly widen the scan window while waiting for a reply. Keep the
    // low-power registration intact and cap new registrations to four per 30 s.
    private fun listenForReply() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastBoost < 8000) return
        lastBoost = now
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                results.onScanResult(callbackType, result)
            }
        }
        boost = cb
        runCatching {
            adapter.bluetoothLeScanner?.startScan(listOf(filter), ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb)
        }
    }

    private fun endBoost() {
        boost?.let { runCatching { adapter.bluetoothLeScanner?.stopScan(it) } }
        boost = null
    }

    private val results: ScanCallback = object : ScanCallback() {
        override fun onScanFailed(errorCode: Int) {
            Log.w("PodSwitch", "BLE scan failed: $errorCode")
            close()
        }
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val bytes = result.scanRecord?.getManufacturerSpecificData(COMPANY) ?: return
            val (cmd, time) = packet?.decode(bytes, System.currentTimeMillis()) ?: return
            when (cmd) {
                2, 3, 7 -> {
                    if (request == time && cmd != 7) {
                        Log.i("PodSwitch", "BLE reply $cmd")
                        finishRequest(cmd == 2)
                    }
                }
                else -> {
                    if (time <= last) return
                    last = time
                    store.edit().putLong("last", time).apply()
                    Log.i("PodSwitch", "BLE received $cmd")
                    if (cmd == 6) {
                        if (request == 0L && release == 0L) send(7, time)
                        return
                    }
                    // Phone wins simultaneous requests. Do not interrupt calls.
                    if (request != 0L || release != 0L ||
                        audio.mode != AudioManager.MODE_NORMAL || connector.connecting) {
                        if (request == 0L) send(3, time)
                        return
                    }
                    if (!connector.linked(address)) send(2, time)
                    else if (connector.disconnect(address)) {
                        release = time
                        handler.postDelayed(verify, 2400)
                    } else send(3, time)
                }
            }
        }
    }

    fun start(): Boolean = runCatching {
        val key = File(context.filesDir, "pair.key").readBytes()
        require(key.size == 32 && adapter.isMultipleAdvertisementSupported)
        val scanner = adapter.bluetoothLeScanner ?: return false
        packet = Packet(key, address)
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build()
        scanner.startScan(listOf(filter), settings, results)
        Log.i("PodSwitch", "BLE ready")
        true
    }.getOrElse { packet = null; false }

    private fun send(cmd: Int, time: Long): Boolean {
        val encoded = packet?.encode(cmd, time) ?: return false
        stopSending()
        return runCatching {
            val advertiser = adapter.bluetoothLeAdvertiser ?: return false
            val settings = AdvertiseSettings.Builder().setConnectable(false)
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTimeout(3600).build()
            val data = AdvertiseData.Builder().addManufacturerData(COMPANY, encoded).build()
            val callback = object : AdvertiseCallback() {
                override fun onStartFailure(errorCode: Int) {
                    Log.w("PodSwitch", "BLE advertising failed: $errorCode")
                }
            }
            advertising = callback
            advertiser.startAdvertising(settings, data, callback)
            handler.postDelayed(silence, 3500)
            true
        }.getOrDefault(false)
    }

    fun take(user: Boolean) {
        if (request != 0L || connector.connecting || release != 0L) return
        if (connector.isActiveOutput(address)) return
        manual = user
        request = System.currentTimeMillis()
        val cmd = if (audio.mode != AudioManager.MODE_NORMAL) 5 else if (user) 4 else 1
        if (send(cmd, request)) {
            listenForReply()
            report("Connecting…")
            handler.postDelayed(fallback, 3200)
        } else finishRequest(true)
    }

    private fun finishRequest(ok: Boolean) {
        if (request == 0L) return
        request = 0
        handler.removeCallbacks(fallback)
        endBoost()
        stopSending()
        if (ok) connector.connect(address) else report("Computer busy")
    }

    fun released(ok: Boolean) {
        if (release == 0L) return
        handler.removeCallbacks(verify)
        send(if (ok) 2 else 3, release)
        release = 0
    }

    private fun stopSending() {
        handler.removeCallbacks(silence)
        advertising?.let { runCatching { adapter.bluetoothLeAdvertiser?.stopAdvertising(it) } }
        advertising = null
    }

    fun cancel(force: Boolean = false) {
        if (manual && !force) return
        if (request != 0L) stopSending()
        request = 0
        handler.removeCallbacks(fallback)
        endBoost()
        connector.cancel()
    }

    fun close() {
        cancel(true)
        handler.removeCallbacksAndMessages(null)
        stopSending()
        if (packet != null) runCatching { adapter.bluetoothLeScanner?.stopScan(results) }
        packet = null
        release = 0
    }

    private companion object { const val COMPANY = 0xffff }
}
