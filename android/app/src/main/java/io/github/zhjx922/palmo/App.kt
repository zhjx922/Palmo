package io.github.zhjx922.palmo

import android.app.Application
import io.github.zhjx922.palmo.core.Haptics
import io.github.zhjx922.palmo.link.LinkManager
import io.github.zhjx922.palmo.mouse.DeskMouse
import io.github.zhjx922.palmo.settings.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class App : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    lateinit var settings: SettingsStore
        private set
    lateinit var haptics: Haptics
        private set
    lateinit var links: LinkManager
        private set
    lateinit var deskMouse: DeskMouse
        private set

    override fun onCreate() {
        super.onCreate()
        settings = SettingsStore(this, scope)
        haptics = Haptics(this)
        links = LinkManager(this, scope, settings.settings) { address ->
            settings.update { it.copy(bluetoothHost = address) }
        }
        deskMouse = DeskMouse(this, links)
        scope.launch { settings.settings.collect { haptics.enabled = it.haptics } }
    }
}
