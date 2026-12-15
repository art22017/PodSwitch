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
import com.podswitch.core.EarHint
import com.podswitch.core.Handoff as H
import android.os.SystemClock
import android.os.PowerManager
import android.app.KeyguardManager
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow

/** Only signed request/response bursts. No heartbeat or device name in advertisements. */
@SuppressLint("MissingPermission")
class Peer(
    private val context: Context, private val address: String,
    private val connector: AndroidBluetoothConnector,
    private val ears: Boolean,
    private val inCall: () -> Boolean,
    private val report: (String?) -> Unit,
) {
    private val adapter = context.getSystemService(BluetoothManager::class.java).adapter
    private val audio = context.getSystemService(AudioManager::class.java)
    private val store = context.getSharedPreferences("peer", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private var packet: Packet? = null
    private var request = 0L
    private var release = 0L
    private val earHint = EarHint()
    private val expireHint = Runnable { wearing.value = null }
    private var reason = 0
    private var releaseReason = 0
    private var lentUntil = 0L
    private var borrowed = false
    private var suppressUntil = 0L
    private val interactive get() = context.getSystemService(PowerManager::class.java).isInteractive &&
        !context.getSystemService(KeyguardManager::class.java).isKeyguardLocked
    private val returnAfterCall = Runnable {
        if (borrowed && !inCall() && audio.mode == AudioManager.MODE_NORMAL) {
            borrowed = false
            if (!audio.isMusicActive && connector.linked(address) && release == 0L)
                releaseFor(H.RETURN, System.currentTimeMillis())
        }
    }

    fun callEnded() {
        handler.removeCallbacks(returnAfterCall)
        if (reason == H.CALL && request != 0L) cancel(true)
        handler.postDelayed(returnAfterCall, 1200)
    }

    fun callStarted() = handler.removeCallbacks(returnAfterCall)

    private var last = store.getLong("last", 0)
    private var advertising: AdvertiseCallback? = null
    private val silence = Runnable { stopSending() }
    private val fallback = Runnable {
        Log.i("PodSwitch", "No BLE response")
        finishRequest(reason != H.UNLOCK && reason != H.NOTIFICATION)
    }
    private val verify = Runnable { released(!connector.linked(address)) }

    private val filter = ScanFilter.Builder().setManufacturerData(COMPANY, byteArrayOf(80,83)).build()
    private var boost: ScanCallback? = null
    private var lastBoost = -8000L
    private val stopBoost = Runnable { endBoost() }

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
        handler.postDelayed(stopBoost, 4200)
        runCatching {
            adapter.bluetoothLeScanner?.startScan(listOf(filter), ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb)
        }
    }

    private fun endBoost() {
        handler.removeCallbacks(stopBoost)
        boost?.let { runCatching { adapter.bluetoothLeScanner?.stopScan(it) } }
        boost = null
    }

    private val results: ScanCallback = object : ScanCallback() {
        override fun onScanFailed(errorCode: Int) {
            Log.w("PodSwitch", "BLE scan failed: $errorCode")
            close()
        }
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val record = result.scanRecord ?: return
            val bytes = record.getManufacturerSpecificData(COMPANY)
            if (bytes == null) {
                if (!ears || packet == null || request != 0L || release != 0L || inCall()) return
                val apple = record.getManufacturerSpecificData(0x4c) ?: return
                val now = SystemClock.elapsedRealtime()
                val removed = earHint.removed(result.device.address, apple, result.rssi, now)
                if (earHint.stable != null && earHint.last == now) {
                    if (earHint.stable != wearing.value)
                        Log.i("PodSwitch", "Ear hint: worn=${earHint.stable}")
                    wearing.value = earHint.stable
                    handler.removeCallbacks(expireHint)
                    handler.postDelayed(expireHint, 12000)
                }
                if (removed && advertising == null && !connector.connecting && audio.mode == AudioManager.MODE_NORMAL) {
                    if (connector.isActiveOutput(address)) context.pauseMedia()
                    else send(H.EARS_OUT, System.currentTimeMillis())
                }
                return
            }
            val (cmd, time) = packet?.decode(bytes, System.currentTimeMillis()) ?: return
            when (cmd) {
                H.RELEASED, H.BUSY, H.PONG, H.LOAN -> {
                    if (request == time && cmd != H.PONG) {
                        Log.i("PodSwitch", "BLE reply $cmd")
                        if (cmd == H.LOAN && reason == H.CALL) borrowed = true
                        finishRequest(cmd != H.BUSY)
                    }
                }
                else -> {
                    if (time <= last) return
                    last = time
                    store.edit().putLong("last", time).apply()
                    Log.i("PodSwitch", "BLE received $cmd")
                    if (cmd == H.PING) {
                        if (request == 0L && release == 0L && advertising == null) send(H.PONG, time)
                        return
                    }
                    if (cmd == H.RETURN) {
                        if (lentUntil > SystemClock.elapsedRealtime() && request == 0L && release == 0L &&
                            !connector.connecting && !connector.linked(address) && !inCall() && audio.mode == AudioManager.MODE_NORMAL) {
                            lentUntil = 0
                            connector.connect(address)
                        }
                        return
                    }
                    if (cmd == H.EARS_OUT) return
                    if (release != 0L) return
                    if (cmd == H.UNLOCK && wearing.value == false) {
                        if (request == 0L) send(H.BUSY, time)
                        return
                    }
                    val pending = if (request != 0L) reason else 0
                    if (connector.connecting || H.refuse(cmd, pending,
                            inCall() || audio.mode != AudioManager.MODE_NORMAL, audio.isMusicActive, interactive)) {
                        if (request == 0L) send(H.BUSY, time)
                        return
                    }
                    if (request != 0L) cancel(true)
                    borrowed = false
                    if (!connector.linked(address)) send(H.RELEASED, time)
                    else releaseFor(cmd, time)
                }
            }
        }
    }

    private fun releaseFor(cmd: Int, time: Long) {
        suppressUntil = SystemClock.elapsedRealtime() + 4500
        if (connector.isActiveOutput(address)) context.pauseMedia()
        if (connector.disconnect(address)) {
            release = time
            releaseReason = cmd
            handler.postDelayed(verify, 2400)
        } else if (cmd != H.RETURN) send(H.BUSY, time)
    }

    fun start(): Boolean = runCatching {
        val key = File(context.filesDir, "pair.key").readBytes()
        require(key.size == 32 && adapter.isMultipleAdvertisementSupported)
        val scanner = adapter.bluetoothLeScanner ?: return false
        packet = Packet(key, address)
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build()
        val filters = mutableListOf(filter)
        if (ears) filters += ScanFilter.Builder().setManufacturerData(0x4c, byteArrayOf(7,25,1)).build()
        scanner.startScan(filters, settings, results)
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

    fun take(cmd: Int) {
        if (release != 0L || connector.isActiveOutput(address)) return
        if (cmd != H.MANUAL && cmd != H.CALL && SystemClock.elapsedRealtime() < suppressUntil) return
        if (cmd == H.UNLOCK && (wearing.value == false || audio.isMusicActive || inCall() || audio.mode != AudioManager.MODE_NORMAL)) return
        if (request != 0L || connector.connecting) {
            if (H.rank(cmd) <= H.rank(reason)) return
            cancel(true)
        }
        lentUntil = 0
        reason = if (cmd == H.MEDIA && !interactive) H.BACKGROUND else cmd
        request = System.currentTimeMillis()
        if (send(reason, request)) {
            listenForReply()
            report("Connecting…")
            handler.postDelayed(fallback, 3800)
        } else finishRequest(reason != H.UNLOCK && reason != H.NOTIFICATION)
    }

    private fun finishRequest(ok: Boolean) {
        if (request == 0L) return
        request = 0
        handler.removeCallbacks(fallback)
        endBoost()
        stopSending()
        if (ok) {
            if (reason == H.CALL) connector.connectVoice(address)
            connector.connect(address)
        } else report(if (reason == H.UNLOCK) null else "Computer busy")
    }

    fun released(ok: Boolean) {
        if (release == 0L) return
        handler.removeCallbacks(verify)
        when {
            releaseReason == H.RETURN -> if (ok) send(H.RETURN, System.currentTimeMillis())
            !ok -> send(H.BUSY, release)
            releaseReason == H.CALL -> {
                lentUntil = SystemClock.elapsedRealtime() + 4 * 60 * 60 * 1000
                send(H.LOAN, release)
            }
            else -> send(H.RELEASED, release)
        }
        releaseReason = 0
        release = 0
    }

    private fun stopSending() {
        handler.removeCallbacks(silence)
        advertising?.let { runCatching { adapter.bluetoothLeAdvertiser?.stopAdvertising(it) } }
        advertising = null
    }

    fun cancel(force: Boolean = false) {
        if (!force && (reason == H.MANUAL || reason == H.UNLOCK || reason == H.CALL)) return
        reason = 0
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
        wearing.value = null
        release = 0
    }

    companion object {
        private const val COMPANY = 0xffff
        val wearing = MutableStateFlow<Boolean?>(null)
    }
}
