package com.podswitch.platform

import android.content.Context
import android.media.AudioManager
import android.view.KeyEvent

fun Context.pauseMedia() {
    val audio = getSystemService(AudioManager::class.java)
    if (!audio.isMusicActive || audio.mode != AudioManager.MODE_NORMAL) return
    runCatching {
        for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP))
            audio.dispatchMediaKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_MEDIA_PAUSE))
    }
}
