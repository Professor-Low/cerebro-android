package life.cerebro.android

import android.app.Application
import life.cerebro.android.core.Messages
import life.cerebro.android.push.PushRegistrar

class CerebroApplication : Application() {
    /** One registrar per process: the FCM service and the UI both talk to it. */
    lateinit var push: PushRegistrar
        private set

    override fun onCreate() {
        super.onCreate()
        Messages.device = if (resources.configuration.smallestScreenWidthDp >= 600) "tablet" else "phone"
        push = PushRegistrar(this)
    }
}
