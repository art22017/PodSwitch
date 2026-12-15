package com.podswitch.platform

import android.content.Context
import android.media.AudioAttributes.*
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Handler
import android.os.Looper
import com.podswitch.core.*

class AudioMonitor(context: Context, private val categories: Set<Category>) : AudioSource {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var listener: ((SwitchEvent) -> Unit)? = null
    private var playing: Category? = null
    private val stopped = Runnable {
        playing = null
        listener?.invoke(SwitchEvent.AudioStopped)
    }
    private val callback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) {
            evaluate(configs)
        }
    }
    private val modeChanged = AudioManager.OnModeChangedListener {
        evaluate(audio.activePlaybackConfigurations)
    }

    override fun start(onEvent: (SwitchEvent) -> Unit) {
        listener = onEvent
        audio.registerAudioPlaybackCallback(callback, handler)
        if (Category.CALL in categories) audio.addOnModeChangedListener(handler::post, modeChanged)
        evaluate(audio.activePlaybackConfigurations)
    }

    override fun stop() {
        listener = null
        audio.unregisterAudioPlaybackCallback(callback)
        if (Category.CALL in categories) audio.removeOnModeChangedListener(modeChanged)
        handler.removeCallbacks(stopped)
        playing = null
    }

    private fun evaluate(configs: List<AudioPlaybackConfiguration>) {
        if (listener == null) return
        val call = Category.CALL in categories && when (audio.mode) {
            AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION, AudioManager.MODE_RINGTONE -> true
            else -> false
        }
        val next = if (call) Category.CALL else configs.mapNotNull {
            val category = when (it.audioAttributes.usage) {
                USAGE_MEDIA, USAGE_GAME, USAGE_UNKNOWN -> Category.MEDIA
                USAGE_VOICE_COMMUNICATION, USAGE_VOICE_COMMUNICATION_SIGNALLING,
                USAGE_NOTIFICATION_RINGTONE -> Category.CALL
                USAGE_NOTIFICATION, USAGE_NOTIFICATION_EVENT, USAGE_NOTIFICATION_COMMUNICATION_REQUEST,
                USAGE_NOTIFICATION_COMMUNICATION_INSTANT, USAGE_NOTIFICATION_COMMUNICATION_DELAYED,
                USAGE_ALARM -> Category.NOTIFICATION
                else -> null // Ignore UI taps and other system sounds.
            }
            category?.takeIf(categories::contains)
        }.minByOrNull { when (it) {
            Category.CALL -> 0
            Category.MEDIA -> 1
            Category.NOTIFICATION -> 2
        } }
        if (next != null) {
            handler.removeCallbacks(stopped)
            if (playing != next) {
                playing = next
                listener?.invoke(SwitchEvent.AudioStarted(next))
            }
        } else if (playing != null && !handler.hasCallbacks(stopped)) {
            handler.postDelayed(stopped, 450)
        }
    }
}
