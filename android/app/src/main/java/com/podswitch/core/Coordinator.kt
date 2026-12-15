package com.podswitch.core

class Coordinator(
    private val settings: SettingsStore,
    private val connector: BluetoothConnector,
    private val notifier: NotificationPresenter,
) {
    private var pending: Config? = null

    fun reset() {
        if (pending != null) notifier.clearAsk()
        pending = null
    }

    fun handle(event: SwitchEvent) {
        if (event == SwitchEvent.AudioStopped) return reset()
        val config = settings.currentConfig()
        if (pending != config) reset()
        val target = config.targetDeviceId ?: return
        if (!config.enabled) return
        if (event == SwitchEvent.UserAcceptedSwitch && pending == null) return
        if (event is SwitchEvent.AudioStarted &&
            (event.category !in config.enabledCategories || pending != null)) return
        val paired = connector.isPaired(target)
        val status = DeviceStatus(paired, paired && connector.isActiveOutput(target), pending != null)
        val action = SwitchEngine.decide(event, config, status)
        if (event == SwitchEvent.UserAcceptedSwitch) reset()
        when (action) {
            SwitchAction.None -> Unit
            SwitchAction.Notify -> {
                pending = config
                notifier.showAsk()
            }
            SwitchAction.Connect -> connector.connect(target)
        }
    }
}
