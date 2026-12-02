package life.cerebro.android.push

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import life.cerebro.android.R
import life.cerebro.android.core.CerebroClient
import life.cerebro.android.core.Messages
import life.cerebro.android.core.SessionBootstrap
import life.cerebro.android.core.UrlParts
import kotlin.coroutines.resume

/**
 * FCM registration and token upload (`POST /devices/{id}/push-token` with `{"fcm_token", "platform": "android"}`,
 * docs/CONTRACT-ANDROID.md). Push needs a Firebase config (google-services.json) at build time; without one,
 * [available] is false and everything here is a no-op. Payloads are only stored by the desktop today (no sender yet).
 */
class PushRegistrar(private val context: Context) {
    data class Target(val serverUrl: String, val deviceId: String, val credential: String)

    enum class Status { UNAVAILABLE, NOT_ASKED, ON, OFF }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lock = Mutex()
    private val prefs = context.getSharedPreferences("push", Context.MODE_PRIVATE)

    private val _status = MutableStateFlow(Status.UNAVAILABLE)
    val status: StateFlow<Status> = _status
    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError

    /** Notification taps carrying a `url` land here; the web shell routes to it. */
    var onOpenUrl: ((String) -> Unit)? = null

    private var target: Target? = null
    /** A tap that cold-launched the app arrives before the pairing is unlocked; held until [activate]. */
    private var pendingTapUrl: String? = null

    /** True when this build carries a Firebase config (google-services.json). */
    val available: Boolean
        get() = FirebaseApp.getApps(context).isNotEmpty()

    val needsPermissionPrompt: Boolean
        get() = available && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !prefs.getBoolean(ASKED, false)

    init {
        createChannel(context)
        refreshStatus()
    }

    fun refreshStatus() {
        _status.value = when {
            !available -> Status.UNAVAILABLE
            NotificationManagerCompat.from(context).areNotificationsEnabled() -> Status.ON
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !prefs.getBoolean(ASKED, false) -> Status.NOT_ASKED
            else -> Status.OFF
        }
    }

    fun markAsked() {
        prefs.edit().putBoolean(ASKED, true).apply()
        refreshStatus()
    }

    /** Called once a paired session is unlocked. Fetches the token on every launch and uploads it when it changed. */
    fun activate(target: Target) {
        this.target = target
        pendingTapUrl?.let { pendingTapUrl = null; route(it) }
        refreshStatus()
        if (!available) return
        scope.launch {
            val token = fetchToken() ?: return@launch
            flush(token)
        }
    }

    fun deactivate() {
        target = null
        prefs.edit().remove(UPLOADED).apply()
    }

    /** From [CerebroMessagingService.onNewToken]. */
    fun onNewToken(token: String) {
        scope.launch { flush(token) }
    }

    /** A notification tap (or a cold launch from one) with a `url` extra. */
    fun handleTap(raw: String) {
        if (target == null) pendingTapUrl = raw else route(raw)
    }

    private fun route(raw: String) {
        val base = target?.serverUrl ?: run { pendingTapUrl = raw; return }
        val absolute = resolve(raw, base) ?: return
        if (SessionBootstrap.sameOrigin(absolute, base)) onOpenUrl?.invoke(absolute)
    }

    @Suppress("DEPRECATION")   // FirebaseMessaging.getToken() is the supported call; Kotlin sees the Java getter as deprecated
    private suspend fun fetchToken(): String? = suspendCancellableCoroutine { cont ->
        try {
            FirebaseMessaging.getInstance().token
                .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                .addOnFailureListener {
                    _lastError.value = "Couldn't register for notifications: ${it.message ?: "FCM unavailable"}"
                    if (cont.isActive) cont.resume(null)
                }
        } catch (e: Exception) {
            if (cont.isActive) cont.resume(null)
        }
    }

    private suspend fun flush(token: String) = lock.withLock {
        val t = target ?: return@withLock
        val fingerprint = "${t.serverUrl}|${t.deviceId}|$token"
        if (prefs.getString(UPLOADED, null) == fingerprint) return@withLock
        try {
            CerebroClient(t.serverUrl).registerPushToken(t.deviceId, token, t.credential)
            prefs.edit().putString(UPLOADED, fingerprint).apply()
            _lastError.value = null
            Log.i(TAG, "push token registered for ${t.deviceId}")
        } catch (e: Exception) {
            _lastError.value = "Couldn't register for notifications: " +
                Messages.connect(e, UrlParts.parse(t.serverUrl)?.host ?: "server")
        }
    }

    companion object {
        private const val TAG = "CerebroPush"
        const val CHANNEL_ID = "cerebro"
        private const val ASKED = "permission_asked"
        private const val UPLOADED = "uploaded"

        fun createChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, context.getString(R.string.notification_channel_name), NotificationManager.IMPORTANCE_HIGH)
                    .apply { description = context.getString(R.string.notification_channel_description) },
            )
        }

        fun resolve(raw: String, base: String): String? = try {
            java.net.URI(SessionBootstrap.originUrl(base) + "/").resolve(raw.trim()).toString()
        } catch (_: Exception) {
            null
        }
    }
}
