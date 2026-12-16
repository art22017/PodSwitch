package com.podswitch

import android.graphics.drawable.Icon
import android.app.NotificationManager
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.podswitch.core.Mode
import com.podswitch.platform.AndroidSettingsStore


/**
 * Quick Settings tile that toggles the switch mode (STEAL/ASK) from the notification shade.
 */
class ModeTileService : TileService() {

    private val store by lazy { AndroidSettingsStore(applicationContext) }

    override fun onStartListening() {
        super.onStartListening()
        render(store.currentConfig().mode)
    }

    override fun onClick() {
        super.onClick()
        val next = if (store.currentConfig().mode == Mode.STEAL) Mode.ASK else Mode.STEAL
        store.setMode(next)
        render(next)
    }

    private fun render(mode: Mode) {
        val tile = qsTile ?: return
        val steal = mode == Mode.STEAL
        tile.state = if (steal) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.qs_tile_label)
        tile.icon = Icon.createWithResource(this, R.drawable.ic_qs_podswitch)
        tile.subtitle = when {
            steal -> "Automatic"
            getSystemService(NotificationManager::class.java).areNotificationsEnabled() -> "Ask first"
            else -> "Manual"
        }
        tile.stateDescription = tile.subtitle
        tile.updateTile()
    }
}
