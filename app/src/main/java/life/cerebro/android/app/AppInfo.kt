package life.cerebro.android.app

import android.content.Context
import android.os.Build
import android.provider.Settings
import life.cerebro.android.BuildConfig

object AppInfo {
    const val VERSION = BuildConfig.VERSION_NAME
    const val BUILD = BuildConfig.VERSION_CODE
    const val PRIVACY_POLICY_URL = "https://cerebro.life/privacy"
    const val SUPPORT_URL = "https://www.cerebro.life/contact"

    /** The name the user gave this device ("Alex's Pixel"), else the model. Shown in Cerebro → Remote Access. */
    fun deviceName(context: Context): String {
        val named = runCatching { Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull()
        if (!named.isNullOrBlank()) return named.trim()
        val model = Build.MODEL.orEmpty()
        val maker = Build.MANUFACTURER.orEmpty().replaceFirstChar { it.uppercase() }
        return if (model.startsWith(maker, ignoreCase = true) || maker.isEmpty()) model else "$maker $model"
    }
}
