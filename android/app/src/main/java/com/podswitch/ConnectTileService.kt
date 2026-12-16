package com.podswitch

import android.bluetooth.BluetoothManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.podswitch.platform.AndroidSettingsStore
import com.podswitch.platform.hasBluetooth

class ConnectTileService : TileService() {
    private val store by lazy { AndroidSettingsStore(applicationContext) }
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = render()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = render()
    }

    override fun onStartListening() {
        super.onStartListening()
        audio.registerAudioDeviceCallback(callback, null)
        render()
    }

    override fun onStopListening() {
        audio.unregisterAudioDeviceCallback(callback)
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) unlockAndRun { connect() } else connect()
    }

    private fun connect() {
        if (!available()) return
        store.setEnabled(true)
        SwitchService.sync(this, store, connect = true)
        render()
    }

    private fun available() = store.currentConfig().targetDeviceId != null && hasBluetooth() &&
        getSystemService(BluetoothManager::class.java).adapter?.isEnabled == true

    private fun render() {
        val tile = qsTile ?: return
        val target = store.currentConfig().targetDeviceId
        val ready = available()
        val connected = ready && audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP && it.address.equals(target, true)
        }
        tile.state = when {
            !ready -> Tile.STATE_UNAVAILABLE
            connected -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        tile.label = "Connect audio"
        tile.subtitle = if (connected) "Connected" else if (ready) "Use this phone" else "Unavailable"
        tile.stateDescription = tile.subtitle
        tile.updateTile()
    }
}
