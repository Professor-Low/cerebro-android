package life.cerebro.android

import android.Manifest
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import life.cerebro.android.app.AppModel
import life.cerebro.android.app.TailscaleProbe
import life.cerebro.android.ui.CerebroTheme
import life.cerebro.android.ui.RootScreen
import life.cerebro.android.web.WebShellHost

class MainActivity : FragmentActivity(), WebShellHost {
    private val model: AppModel by viewModels()

    private var resultCallback: ((Int, Intent?) -> Unit)? = null
    private val resultLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r: ActivityResult ->
        resultCallback?.also { resultCallback = null }?.invoke(r.resultCode, r.data)
    }
    private var permissionCallback: ((Map<String, Boolean>) -> Unit)? = null
    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        permissionCallback?.also { permissionCallback = null }?.invoke(r)
    }
    private val notificationLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        model.push.markAsked()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        if (BuildConfig.DEBUG) applyTestOverrides(intent)

        setContent {
            CerebroTheme {
                val ask by model.askNotifications.collectAsState()
                LaunchedEffect(ask) {
                    if (ask) {
                        model.askNotifications.value = false
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            model.push.markAsked()
                        }
                    }
                }
                RootScreen(model, this)
            }
        }
        model.start()
        if (savedInstanceState == null) handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        model.onResume()
    }

    private fun handleIntent(intent: Intent?) {
        intent ?: return
        // Notification taps: our own data notifications put EXTRA_URL; system-drawn FCM notifications put the data keys.
        (intent.getStringExtra(EXTRA_URL) ?: intent.getStringExtra("url"))?.let { model.push.handleTap(it) }
        if (intent.action == Intent.ACTION_VIEW) intent.dataString?.let { model.handleOpenUrl(it) }
    }

    /** Debug builds only: emulators have no tailnet, and UI tests need a deterministic pair screen. */
    private fun applyTestOverrides(intent: Intent?) {
        when (intent?.getStringExtra("tailscaleOverride")) {
            "on" -> TailscaleProbe.override = true
            "off" -> TailscaleProbe.override = false
        }
    }

    // ---- WebShellHost

    override fun launchForResult(intent: Intent, onResult: (resultCode: Int, data: Intent?) -> Unit) {
        resultCallback = onResult
        resultLauncher.launch(intent)
    }

    override fun requestPermissions(permissions: Array<String>, onResult: (Map<String, Boolean>) -> Unit) {
        permissionCallback = onResult
        permissionLauncher.launch(permissions)
    }

    companion object {
        const val EXTRA_URL = "life.cerebro.android.extra.URL"
    }
}
