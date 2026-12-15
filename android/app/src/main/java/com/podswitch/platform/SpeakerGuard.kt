package com.podswitch.platform

import android.content.Context
import android.media.*
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow

/** One UI keeps a separate music index for the speaker and for Bluetooth.
 * Never copy a speaker index onto headphones, calls or alarms. */
class SpeakerGuard(context: Context) : AudioDeviceCallback() {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val state = context.getSharedPreferences("speaker", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val music = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
    private val settle = Runnable { checkRoute() }
    private var enabled = false

    fun start() = audio.registerAudioDeviceCallback(this, main)

    fun set(active: Boolean) {
        enabled = active
        refresh()
    }

    override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = refresh()
    override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = refresh()

    fun refresh() {
        checkRoute()
        main.removeCallbacks(settle)
        main.postDelayed(settle, 300)
    }

    private fun speaker() = audio.getAudioDevicesForAttributes(music)
        .singleOrNull()?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER

    fun checkRoute() {
        runCatching {
            if (!speaker()) {
                info.value = if (enabled) "Speaker guard armed" else ""
                return
            }
            val stream = AudioManager.STREAM_MUSIC
            val index = audio.getStreamVolume(stream)
            if (enabled) {
                if (!state.contains("before")) state.edit().putInt("before", index).apply()
                if (index > 0 && speaker()) {
                    audio.setStreamVolume(stream, 0, 0)
                }
                info.value = if (audio.getStreamVolume(stream) == 0)
                    "Speaker media muted" else "Check media volume"
            } else {
                val before = state.getInt("before", 0)
                if (state.contains("before") && speaker()) {
                    if (before > 0 && index == 0) audio.setStreamVolume(stream, before, 0)
                    state.edit().remove("before").apply()
                }
                info.value = ""
            }
        }.onFailure {
            info.value = "Check media volume"
            Log.w("PodSwitch", "Speaker guard unavailable", it)
        }
    }

    fun close() {
        main.removeCallbacksAndMessages(null)
        audio.unregisterAudioDeviceCallback(this)
    }

    companion object { val info = MutableStateFlow("") }
}
