package com.podswitch.platform

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager
import com.podswitch.core.BluetoothConnector

fun Context.hasBluetooth() = ContextCompat.checkSelfPermission(
    this, Manifest.permission.BLUETOOTH_CONNECT
) == PackageManager.PERMISSION_GRANTED

@SuppressLint("MissingPermission")
class AndroidBluetoothConnector(
    private val context: Context,
    private val report: (String?) -> Unit,
) : BluetoothConnector, BluetoothProfile.ServiceListener {
    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val handler = Handler(Looper.getMainLooper())
    private var profile: BluetoothProfile? = null
    private var headset: BluetoothProfile? = null
    private var released = false
    private var waiting: String? = null
    private var attempts = 0
    private val timeout = Runnable { attempt() }

    override fun onServiceConnected(type: Int, proxy: BluetoothProfile) {
        if (released) {
            runCatching { adapter?.closeProfileProxy(type, proxy) }
            return
        }
        if (type == BluetoothProfile.HEADSET) {
            headset = proxy
            return
        }
        profile = proxy
        if (waiting != null) attempt()
    }

    override fun onServiceDisconnected(type: Int) {
        if (type == BluetoothProfile.HEADSET) headset = null else profile = null
    }

    fun acquireProxy() {
        runCatching { adapter?.getProfileProxy(context, this, BluetoothProfile.HEADSET) }
        runCatching { adapter?.getProfileProxy(context, this, BluetoothProfile.A2DP) }
    }

    fun releaseProxy() {
        released = true
        headset?.let { runCatching { adapter?.closeProfileProxy(BluetoothProfile.HEADSET, it) } }
        headset = null
        cancel()
        profile?.let { runCatching { adapter?.closeProfileProxy(BluetoothProfile.A2DP, it) } }
        profile = null
    }

    private fun device(id: String) = runCatching { adapter?.getRemoteDevice(id) }.getOrNull()

    override fun isPaired(targetDeviceId: String) = runCatching {
        context.hasBluetooth() && device(targetDeviceId)?.bondState == BluetoothDevice.BOND_BONDED
    }.getOrDefault(false)

    private fun state(id: String) = runCatching {
        device(id)?.let { profile?.getConnectionState(it) }
    }.getOrNull()

    override fun isActiveOutput(targetDeviceId: String) =
        state(targetDeviceId) == BluetoothProfile.STATE_CONNECTED

    val connecting get() = waiting != null

    fun linked(id: String): Boolean = runCatching {
        val target = device(id) ?: return false
        listOfNotNull(profile, headset).any {
            it.getConnectionState(target) != BluetoothProfile.STATE_DISCONNECTED
        }
    }.getOrDefault(true)

    fun connectVoice(id: String) {
        val target = device(id) ?: return
        val proxy = headset ?: return
        runCatching {
            if (proxy.getConnectionState(target) == BluetoothProfile.STATE_DISCONNECTED)
                proxy.javaClass.getMethod("connect", BluetoothDevice::class.java).invoke(proxy, target)
        }
    }

    fun disconnect(id: String): Boolean {
        val target = device(id) ?: return false
        var accepted = false
        for (proxy in listOfNotNull(headset, profile)) {
            if (runCatching {
                    proxy.getConnectionState(target) == BluetoothProfile.STATE_CONNECTED &&
                        proxy.javaClass.getMethod("disconnect", BluetoothDevice::class.java)
                            .invoke(proxy, target) == true
                }.getOrDefault(false)) accepted = true
        }
        return accepted
    }

    fun disconnected(id: String) {
        if (waiting == id && attempts == 1 && state(id) == BluetoothProfile.STATE_DISCONNECTED) {
            handler.removeCallbacks(timeout)
            handler.postDelayed(timeout, 250)
        }
    }

    fun connected(id: String) {
        if (waiting == id) cancel()
    }

    fun cancel(message: String? = null) {
        handler.removeCallbacks(timeout)
        waiting = null
        attempts = 0
        report(message)
    }

    override fun connect(targetDeviceId: String) {
        if (released || waiting == targetDeviceId) return
        cancel()
        waiting = targetDeviceId
        report("Connecting…")
        if (profile != null) attempt() else handler.postDelayed(timeout, 3000)
    }

    // The A2DP broadcast completes the request. A single deadline covers missed broadcasts.
    private fun attempt() {
        handler.removeCallbacks(timeout)
        val id = waiting ?: return
        val proxy = profile ?: return cancel("Bluetooth unavailable")
        val target = device(id) ?: return cancel("Check Bluetooth pairing")
        val current = state(id)
        if (current == BluetoothProfile.STATE_CONNECTED) return cancel()
        if (attempts >= 2) return cancel("No response from headphones")
        attempts++
        if (current != BluetoothProfile.STATE_CONNECTING) {
            val accepted = runCatching {
                proxy.javaClass.getMethod("connect", BluetoothDevice::class.java)
                    .invoke(proxy, target) as Boolean
            }.getOrElse {
                Log.w("PodSwitch", "A2DP unavailable", it)
                return cancel("Open Bluetooth settings")
            }
            Log.i("PodSwitch", "A2DP request accepted=$accepted")
            if (!accepted && attempts == 2) return cancel("Connection failed")
        }
        handler.postDelayed(timeout, 7200)
    }
}
