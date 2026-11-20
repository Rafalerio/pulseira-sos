package br.edu.pulseirasos.android.app

import android.app.Application
import br.edu.pulseirasos.android.platform.NotificationChannelsConfig

class SosApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        NotificationChannelsConfig.registerAll(this)
        container = AppContainer(this)
    }
}
