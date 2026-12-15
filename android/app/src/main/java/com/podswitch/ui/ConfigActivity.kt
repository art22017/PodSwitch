package com.podswitch.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.*
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.core.app.NotificationManagerCompat
import com.podswitch.SwitchService
import com.podswitch.core.*
import com.podswitch.platform.*

class ConfigActivity : ComponentActivity() {
    private val store by lazy { AndroidSettingsStore(this) }
    private var config by mutableStateOf<Config?>(null)
    private var title by mutableStateOf("AirPods Pro")
    private var status by mutableStateOf("")
    private var guard by mutableStateOf(true)
    private var warm by mutableStateOf(true)
    private var ears by mutableStateOf(false)
    private var ready by mutableStateOf(false)
    private var connected by mutableStateOf(false)
    private var notifications by mutableStateOf(false)
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refresh()
    }
    private val permissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null && !hasBluetooth()) {
            permissions.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.POST_NOTIFICATIONS))
        }
        setContent {
            PodSwitchTheme {
                val running by SwitchService.running.collectAsState()
                val message by SwitchService.message.collectAsState()
                val worn by Peer.wearing.collectAsState()
                val guardInfo by SpeakerGuard.info.collectAsState()
                config?.let { current ->
                    ConfigScreen(
                        current, title, if (ready && !connected) message ?: status else status,
                        running, ready, connected, notifications,
                        onConnect = {
                            when {
                                !hasBluetooth() -> details()
                                !ready || connected || message == "Open Bluetooth settings" ->
                                    startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                                else -> {
                                    store.setEnabled(true)
                                    refresh()
                                    SwitchService.sync(this, store, connect = true)
                                }
                            }
                        },
                        onEnable = { store.setEnabled(it); refresh() },
                        onMode = { store.setMode(it); refresh() },
                        onCategory = { category, value -> store.setCategoryEnabled(category, value); refresh() },
                        worn = worn, guard = guard, warm = warm, ears = ears, guardInfo = guardInfo,
                        onFeature = { key, value ->
                            store.prefs.edit().putBoolean(key, value).apply()
                            refresh()
                        },
                        onDetails = ::details,
                    )
                }
            }
        }
    }

    private val outputs = object : android.media.AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out android.media.AudioDeviceInfo>) = refresh()
        override fun onAudioDevicesRemoved(removed: Array<out android.media.AudioDeviceInfo>) = refresh()
    }

    override fun onStart() {
        super.onStart()
        getSystemService(android.media.AudioManager::class.java).registerAudioDeviceCallback(outputs, null)
        registerReceiver(receiver, IntentFilter().apply {
            addAction(android.media.AudioManager.ACTION_HEADSET_PLUG)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        }, RECEIVER_EXPORTED)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onStop() {
        getSystemService(android.media.AudioManager::class.java).unregisterAudioDeviceCallback(outputs)
        unregisterReceiver(receiver)
        super.onStop()
    }

    @SuppressLint("MissingPermission")
    private fun refresh() {
        val adapter = getSystemService(BluetoothManager::class.java).adapter
        notifications = NotificationManagerCompat.from(this).areNotificationsEnabled()
        ready = false
        connected = false
        status = when {
            !hasBluetooth() -> "Allow nearby devices"
            adapter?.isEnabled != true -> "Bluetooth is off"
            else -> {
                val devices = adapter.bondedDevices.orEmpty()
                val provisioned = runCatching { java.io.File(filesDir, "target").readText().trim() }
                    .getOrNull()?.takeIf(BluetoothAdapter::checkBluetoothAddress)
                val saved = provisioned ?: store.currentConfig().targetDeviceId
                val target = if (saved != null) devices.find { it.address == saved }
                    else devices.singleOrNull { it.name?.startsWith("AirPods Pro", true) == true }
                        ?: devices.singleOrNull { it.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.AUDIO_VIDEO }
                if (target == null) "Check Bluetooth pairing" else {
                    title = target.name ?: "Headphones"
                    if (target.address != store.currentConfig().targetDeviceId) store.select(target.address)
                    if (provisioned != null && !store.prefs.contains("enabled")) store.setEnabled(true)
                    ready = true
                    val audio = getSystemService(android.media.AudioManager::class.java)
                    connected = audio.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
                        .any { it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP && it.address == target.address }
                    if (connected) "Connected to this phone" else "Not connected"
                }
            }
        }
        guard = store.prefs.getBoolean("guard", true)
        warm = store.prefs.getBoolean("warm", true)
        ears = store.prefs.getBoolean("ears", false)
        config = store.currentConfig()
        SwitchService.sync(this, store)
    }

    private fun details() = startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", packageName, null)))
}
