package com.podswitch

import android.app.Service
import android.bluetooth.*
import android.content.*
import android.content.pm.ServiceInfo
import android.util.Log
import android.media.AudioManager
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import com.podswitch.core.*
import com.podswitch.platform.*
import kotlinx.coroutines.flow.MutableStateFlow

class SwitchService : Service() {
    private val settings by lazy { AndroidSettingsStore(this) }
    private val notifier by lazy { AndroidNotificationPresenter(this) }
    private val connector by lazy { AndroidBluetoothConnector(this) { message.value = it } }
    private var peer: Peer? = null
    private val guard by lazy { SpeakerGuard(this) }
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val main = Handler(Looper.getMainLooper())
    private var lastUnlock = -60000L
    private var reason = Handoff.MEDIA
    private var callActive = false
    private var voicePlayback = false
    private var earEnabled = false
    private fun inCall() = callActive || voicePlayback

    private fun updateCall(mode: Boolean = callActive, voice: Boolean = voicePlayback) {
        val wasActive = inCall()
        callActive = mode
        voicePlayback = voice
        if (wasActive != inCall()) {
            if (wasActive) peer?.callEnded() else peer?.callStarted()
        }
    }
    private val modeListener = AudioManager.OnModeChangedListener { mode ->
        val call = mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION ||
            mode == AudioManager.MODE_RINGTONE
        updateCall(mode = call)
        guard.refresh()
    }
    private val unlock = Runnable {
        val now = SystemClock.elapsedRealtime()
        if (settings.prefs.getBoolean("warm", true) && config?.mode == Mode.STEAL &&
            now - lastUnlock >= 60000 && !inCall() && !audio.isMusicActive) {
            lastUnlock = now
            peer?.take(Handoff.UNLOCK)
        }
    }
    private val coordinator by lazy {
        Coordinator(settings, object : BluetoothConnector by connector {
            override fun connect(targetDeviceId: String) {
                peer?.take(if (config?.mode == Mode.ASK && reason != Handoff.CALL) Handoff.MANUAL else reason)
            }
        }, notifier)
    }
    private var monitor: AudioMonitor? = null
    private var config: Config? = null

    private val changed = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            "guard" -> guard.set(settings.prefs.getBoolean("guard", true))
            "warm" -> main.removeCallbacks(unlock)
            else -> configure()
        }
    }
    private val bluetooth = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_USER_PRESENT) {
                main.removeCallbacks(unlock)
                main.postDelayed(unlock, 750)
                return
            }
            if (intent.action == "android.media.VOLUME_CHANGED_ACTION") {
                if (intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) ==
                    AudioManager.STREAM_MUSIC) guard.checkRoute()
                return
            }
            guard.refresh()
            if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                configure()
                return
            }
            val id = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                ?.address ?: return
            if (id == config?.targetDeviceId &&
                intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) == BluetoothProfile.STATE_DISCONNECTED) {
                if (!connector.linked(id)) peer?.released(true)
                if (intent.action == BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
                    connector.disconnected(id)
            }
            if (intent.action == BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED &&
                id == config?.targetDeviceId &&
                intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) == BluetoothProfile.STATE_CONNECTED &&
                connector.isActiveOutput(id)) {
                Log.i("PodSwitch", "A2DP connected")
                connector.connected(id)
                coordinator.reset()
            }
        }
    }

    override fun onBind(intent: Intent) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!running.value) {
            if (!hasBluetooth() || runCatching {
                    startForeground(AndroidNotificationPresenter.ID_ONGOING, notifier.buildOngoing(),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
                }.isFailure) {
                stopSelf()
                return START_NOT_STICKY
            }
            running.value = true
            notifier.clearAsk()
            guard.start()
            audio.addOnModeChangedListener(mainExecutor, modeListener)
            modeListener.onModeChanged(audio.mode)
            settings.prefs.registerOnSharedPreferenceChangeListener(changed)
            registerReceiver(bluetooth, IntentFilter().apply {
                addAction(Intent.ACTION_USER_PRESENT)
                addAction("android.media.VOLUME_CHANGED_ACTION")
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
                addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            }, RECEIVER_EXPORTED)
            connector.acquireProxy()
            configure()
        }
        when (intent?.action) {
            ACTION_ACCEPT -> coordinator.handle(SwitchEvent.UserAcceptedSwitch)
            ACTION_CONNECT -> peer?.take(Handoff.MANUAL)
        }
        return START_STICKY
    }

    private fun configure() {
        val next = settings.currentConfig()
        guard.set(next.enabled && settings.prefs.getBoolean("guard", true))
        coordinator.reset()
        peer?.cancel(true)
        if (!next.enabled || next.targetDeviceId == null || !hasBluetooth()) {
            config = null
            stopSelf()
            return
        }
        val enabled = runCatching { getSystemService(BluetoothManager::class.java).adapter.isEnabled }
            .getOrDefault(false)
        val restart = config?.enabledCategories != next.enabledCategories ||
            config?.targetDeviceId != next.targetDeviceId
        val ears = settings.prefs.getBoolean("ears", false)
        if (config?.targetDeviceId != next.targetDeviceId || !enabled || ears != earEnabled) {
            earEnabled = ears
            peer?.close()
            peer = null
        }
        config = next
        if (enabled && peer == null) {
            peer = Peer(this, next.targetDeviceId, connector, earEnabled, ::inCall) { message.value = it }.also { it.start() }
        }
        if (restart || !enabled) {
            monitor?.stop()
            monitor = null
            updateCall(voice = false)
        }
        if (enabled && monitor == null && next.enabledCategories.isNotEmpty()) {
            monitor = AudioMonitor(this, next.enabledCategories).also {
                it.start { event ->
                    updateCall(voice = event is SwitchEvent.AudioStarted && event.category == Category.CALL)
                    if (event is SwitchEvent.AudioStarted) {
                        guard.checkRoute()
                        reason = when (event.category) {
                            Category.CALL -> Handoff.CALL
                            Category.MEDIA -> Handoff.MEDIA
                            Category.NOTIFICATION -> Handoff.NOTIFICATION
                        }
                    }
                    coordinator.handle(event)
                    if (event == SwitchEvent.AudioStopped) peer?.cancel()
                }
            }
        }
    }

    override fun onDestroy() {
        if (running.value) {
            running.value = false
            settings.prefs.unregisterOnSharedPreferenceChangeListener(changed)
            unregisterReceiver(bluetooth)
            main.removeCallbacksAndMessages(null)
            audio.removeOnModeChangedListener(modeListener)
            if (!settings.currentConfig().enabled) guard.set(false)
            guard.close()
            monitor?.stop()
            coordinator.reset()
            notifier.clearAsk()
            peer?.close()
            connector.releaseProxy()
        }
        super.onDestroy()
    }

    companion object {
        val running = MutableStateFlow(false)
        val message = MutableStateFlow<String?>(null)
        const val ACTION_ACCEPT = "com.podswitch.action.ACCEPT_SWITCH"
        const val ACTION_CONNECT = "com.podswitch.action.CONNECT"

        fun sync(context: Context, store: AndroidSettingsStore, connect: Boolean = false) {
            val config = store.currentConfig()
            val intent = Intent(context, SwitchService::class.java)
            if (!config.enabled || config.targetDeviceId == null || !context.hasBluetooth()) {
                context.stopService(intent)
            } else if (!running.value || connect) {
                if (connect) intent.action = ACTION_CONNECT
                runCatching { context.startForegroundService(intent) }.onFailure {
                    message.value = "Could not start background service"
                    Log.w("PodSwitch", "Foreground start failed", it)
                }
            }
        }
    }
}
