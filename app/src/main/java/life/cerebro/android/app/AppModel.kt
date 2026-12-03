package life.cerebro.android.app

import android.app.Application
import android.webkit.CookieManager
import android.webkit.WebStorage
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import life.cerebro.android.CerebroApplication
import life.cerebro.android.core.CerebroApiException
import life.cerebro.android.core.CerebroClient
import life.cerebro.android.core.Messages
import life.cerebro.android.core.PairRequest
import life.cerebro.android.core.PairedDevice
import life.cerebro.android.core.PairingLink
import life.cerebro.android.core.WhoAmIResponse
import life.cerebro.android.push.PushRegistrar
import java.util.UUID
import kotlin.coroutines.resume

/** Launch -> (credential? -> screen-lock gate -> whoami -> [awaiting approval ->] web) | pair. Mirrors iOS `AppModel`. */
class AppModel(app: Application) : AndroidViewModel(app) {
    data class WebSession(val record: PairingRecord, val credential: String, val id: String = UUID.randomUUID().toString())

    sealed interface Phase {
        data object Launching : Phase
        data class Locked(val serverName: String, val error: String? = null) : Phase
        data class Connecting(val serverName: String) : Phase
        /** Paired, but the computer still has to click Allow (CONTRACT-v2 §4); /whoami is polled meanwhile. */
        data class AwaitingApproval(val serverName: String) : Phase
        data class Unreachable(val serverName: String, val detail: String) : Phase
        data object Pairing : Phase
        data class Web(val session: WebSession) : Phase
    }

    private val store = CredentialStore(app)
    val push: PushRegistrar = (app as CerebroApplication).push

    private val _phase = MutableStateFlow<Phase>(Phase.Launching)
    val phase: StateFlow<Phase> = _phase.asStateFlow()
    private val _record = MutableStateFlow<PairingRecord?>(null)
    val record: StateFlow<PairingRecord?> = _record.asStateFlow()

    /** Shown on the pair screen after an unpair/revocation, so the user knows why they're here. */
    val pairingNotice = MutableStateFlow<String?>(null)
    /** A scanned or opened pairing link awaiting the user's confirmation. */
    val pendingLink = MutableStateFlow<PairingLink?>(null)
    val showSettings = MutableStateFlow(false)
    /** A notification tap's same-origin URL for the web shell to route to. */
    val notificationUrl = MutableStateFlow<String?>(null)
    /** Set after a successful pair: the activity asks for POST_NOTIFICATIONS, then clears it. */
    val askNotifications = MutableStateFlow(false)
    /** This device has a tailnet address. Refreshed on resume and polled by the pair screen. */
    private val _tailscaleOn = MutableStateFlow(TailscaleProbe.isOn(app))
    val tailscaleOn: StateFlow<Boolean> = _tailscaleOn.asStateFlow()

    /**
     * A `/pair` this session timed out or couldn't connect. The computer may have saved that pairing anyway, so a
     * rescan's 401 means "code already used", not "expired".
     */
    var pairGotNoReply = false
        private set

    private var credential: String? = null
    private var started = false
    private var approvalJob: Job? = null

    val isPaired: Boolean get() = _record.value != null
    val hasCredential: Boolean get() = credential != null
    val deviceAuth: DeviceAuth.Availability get() = DeviceAuth.availability(getApplication())

    init {
        push.onOpenUrl = { notificationUrl.value = it }
    }

    // ---- Launch

    fun start() {
        if (started) return
        started = true
        viewModelScope.launch {
            val record = try {
                withContext(Dispatchers.IO) { store.loadRecord() }
            } catch (e: Exception) {
                runCatching { store.wipe() }
                null
            }
            _record.value = record
            if (record == null) {
                _phase.value = Phase.Pairing
                return@launch
            }
            if (record.requiresDeviceOwnerAuth) {
                // The lock screen asks for the screen lock as soon as it appears.
                _phase.value = Phase.Locked(record.serverName)
            } else {
                credential = runCatching { withContext(Dispatchers.IO) { store.loadCredential() } }.getOrNull()
                connect()
            }
        }
    }

    /** Called by the lock screen with a way to show the system prompt. */
    fun unlock(authenticate: suspend (title: String) -> DeviceAuth.Result) {
        val record = _record.value ?: run { _phase.value = Phase.Pairing; return }
        viewModelScope.launch {
            if (!deviceAuth.canAuthenticate) {
                forget("The screen lock on this ${Messages.device} was turned off, so the saved pairing can't be opened. Pair again.")
                return@launch
            }
            when (val r = authenticate("Unlock your connection to ${record.serverName}")) {
                DeviceAuth.Result.Success -> {
                    try {
                        credential = withContext(Dispatchers.IO) { store.loadCredential() }
                        connect()
                    } catch (e: CredentialError.KeyInvalidated) {
                        forget("The screen lock on this ${Messages.device} changed, so the saved pairing can't be opened. Pair again.")
                    } catch (e: CredentialError.AuthenticationRequired) {
                        _phase.value = Phase.Locked(record.serverName, "That unlock wasn't accepted for the saved pairing. Try again with your PIN, pattern or password.")
                    } catch (e: CredentialError) {
                        forget("The saved pairing was incomplete. Pair again.")
                    }
                }
                DeviceAuth.Result.Cancelled -> _phase.value = Phase.Locked(record.serverName)   // stay on the lock screen
                is DeviceAuth.Result.Failed -> _phase.value = Phase.Locked(record.serverName, r.message)
            }
        }
    }

    fun connect() {
        viewModelScope.launch { connectNow() }
    }

    suspend fun connectNow() {
        val record = _record.value ?: run { _phase.value = Phase.Pairing; return }
        val credential = credential ?: run { forget("The saved pairing was incomplete. Pair again."); return }
        _phase.value = Phase.Connecting(record.serverName)
        try {
            val me = CerebroClient(record.serverUrl).whoami(credential)
            connected(me, record, credential)
        } catch (e: CerebroApiException.ApprovalPending) {
            waitForApproval(record, credential)
        } catch (e: CerebroApiException.Unauthorized) {
            revoked()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _phase.value = Phase.Unreachable(record.serverName, Messages.connect(e, hostOf(record)))
        }
    }

    private suspend fun connected(me: WhoAmIResponse, record: PairingRecord, credential: String) {
        var current = record
        if (me.serverName != record.serverName || me.deviceName != record.deviceName) {
            current = record.copy(serverName = me.serverName, deviceName = me.deviceName)
            runCatching { withContext(Dispatchers.IO) { store.save(current, credential) } }
            _record.value = current
        }
        _phase.value = Phase.Web(WebSession(current, credential))
        push.activate(PushRegistrar.Target(current.serverUrl, current.deviceId, credential))
    }

    // ---- Approval wait

    /**
     * Polls /whoami every 2 s until the computer allows (-> web), denies or lets it expire (401 -> pair screen),
     * or 10 minutes have passed since pairing. Network errors keep waiting: the phone may just be between networks.
     */
    private fun waitForApproval(record: PairingRecord, credential: String) {
        approvalJob?.cancel()
        _phase.value = Phase.AwaitingApproval(record.serverName)
        val deadline = record.pairedAt + APPROVAL_TIMEOUT_MS
        approvalJob = viewModelScope.launch {
            while (isActive) {
                delay(APPROVAL_POLL_MS)
                // A re-pair, unpair or relaunch path took over.
                if (_phase.value !is Phase.AwaitingApproval || _record.value?.deviceId != record.deviceId) return@launch
                if (System.currentTimeMillis() >= deadline) {
                    approvalJob = null
                    forget(Messages.notAllowed)
                    return@launch
                }
                try {
                    val me = CerebroClient(record.serverUrl).whoami(credential)
                    if (!isActive || _record.value?.deviceId != record.deviceId) return@launch
                    approvalJob = null
                    connected(me, _record.value ?: record, credential)
                    return@launch
                } catch (e: CerebroApiException.Unauthorized) {
                    approvalJob = null
                    forget(Messages.notAllowed)
                    return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Network errors keep waiting.
                }
            }
        }
    }

    /**
     * Cancel on the waiting screen: drop the pairing here. The computer forgets a pending device on its own
     * (Deny or 10 minutes), so the best-effort revoke may well be refused.
     */
    fun cancelApproval() {
        approvalJob?.cancel()
        approvalJob = null
        viewModelScope.launch {
            val record = _record.value
            val credential = credential
            if (record != null && credential != null) {
                runCatching { CerebroClient(record.serverUrl).revoke(record.deviceId, credential) }
            }
            forget(null)
        }
    }

    fun refreshTailscale() {
        val on = TailscaleProbe.isOn(getApplication())
        if (on != _tailscaleOn.value) _tailscaleOn.value = on
    }

    /** Coming back from the Tailscale app (or anywhere) while stranded on the offline screen retries by itself. */
    fun onResume() {
        refreshTailscale()
        push.refreshStatus()
        if (_phase.value is Phase.Unreachable) connect()
    }

    // ---- Pairing

    /** `cerebro://pair?…` deep links and `https://(www.)cerebro.life/pair#…` App Links both land here. */
    fun handleOpenUrl(url: String) {
        if (!PairingLink.isPairingUrl(url)) return
        val link = try {
            PairingLink.parse(url)
        } catch (e: PairingLink.ParseError) {
            pairingNotice.value = if (e is PairingLink.ParseError.UnsupportedVersion) Messages.parse(e)
            else "That link isn't a valid Cerebro pairing code."
            return
        }
        if (showSettings.value) {
            showSettings.value = false
            viewModelScope.launch {
                delay(350)
                pendingLink.value = link
            }
        } else {
            pendingLink.value = link
        }
    }

    suspend fun completePairing(link: PairingLink, deviceName: String) {
        val app = getApplication<Application>()
        val name = deviceName.trim().ifEmpty { AppInfo.deviceName(app) }
        val response = try {
            CerebroClient(link.serverUrl).pair(PairRequest(pairingToken = link.token, deviceName = name, appVersion = AppInfo.VERSION))
        } catch (e: Exception) {
            if (Messages.isNoReply(e)) pairGotNoReply = true
            throw e
        }
        pairGotNoReply = false

        val old = _record.value
        val oldCredential = credential
        if (old != null && oldCredential != null && (old.serverUrl != link.serverUrl || old.deviceId != response.deviceId)) {
            runCatching { CerebroClient(old.serverUrl).revoke(old.deviceId, oldCredential) }
        }
        approvalJob?.cancel()
        // The single-use token is spent now, so never fail here for want of a screen lock: fall back to an
        // unprotected credential and let Settings offer the toggle once a screen lock exists.
        var newRecord = PairingRecord(link.serverUrl, response.serverName, response.deviceId, name, System.currentTimeMillis(),
            requiresDeviceOwnerAuth = deviceAuth.canAuthenticate)
        withContext(Dispatchers.IO) {
            try {
                store.save(newRecord, response.credential)
            } catch (e: Exception) {
                if (!newRecord.requiresDeviceOwnerAuth) throw e
                newRecord = newRecord.copy(requiresDeviceOwnerAuth = false)
                store.save(newRecord, response.credential)
            }
        }
        clearWebData()
        _record.value = newRecord
        credential = response.credential
        pairingNotice.value = null
        // The rest outlives the confirm sheet (clearing pendingLink removes it and cancels its scope).
        viewModelScope.launch {
            connectNow()
            // connect set the upload target; a grant makes the next activate() upload the token.
            if (push.needsPermissionPrompt) askNotifications.value = true
        }
        pendingLink.value = null
    }

    // ---- Settings

    suspend fun fetchDevices(): List<PairedDevice> {
        val record = _record.value ?: return emptyList()
        val credential = credential ?: return emptyList()
        return CerebroClient(record.serverUrl).devices(credential)
    }

    /** Returns null on success, else a message. */
    suspend fun setDeviceOwnerAuth(enabled: Boolean, authenticate: suspend (title: String) -> DeviceAuth.Result): String? {
        val record = _record.value ?: return null
        val credential = credential ?: return null
        if (record.requiresDeviceOwnerAuth == enabled) return null
        val result = authenticate(if (enabled) "Turn on screen lock for Cerebro" else "Turn off screen lock for Cerebro")
        if (result != DeviceAuth.Result.Success) return (result as? DeviceAuth.Result.Failed)?.message
        val updated = record.copy(requiresDeviceOwnerAuth = enabled)
        return try {
            withContext(Dispatchers.IO) { store.save(updated, credential) }
            _record.value = updated
            null
        } catch (e: Exception) {
            "Couldn't update the saved pairing."
        }
    }

    /** [unpair] in the model's scope, for screens that leave composition when it finishes. */
    fun unpairInBackground() {
        viewModelScope.launch { unpair() }
    }

    /** Revokes this device on the server (best effort) and erases it locally. Returns whether the server confirmed. */
    suspend fun unpair(): Boolean {
        var revokedOnServer = false
        val record = _record.value
        val credential = credential
        if (record != null && credential != null) {
            try {
                CerebroClient(record.serverUrl).revoke(record.deviceId, credential)
                revokedOnServer = true
            } catch (e: CerebroApiException.Unauthorized) {
                revokedOnServer = true   // already gone
            } catch (_: Exception) {
            }
        }
        val server = record?.serverName ?: "your computer"
        forget(if (revokedOnServer) null
        else "$server couldn't be reached, so this ${Messages.device} is still listed there. Remove it in Cerebro → Settings → Remote Access.")
        return revokedOnServer
    }

    // ---- Web shell events

    fun webShellUnreachable(detail: String) {
        val record = _record.value ?: return
        _phase.value = Phase.Unreachable(record.serverName, detail)
    }

    fun webShellUnauthorized() {
        viewModelScope.launch { revoked() }
    }

    // ----

    private suspend fun revoked() {
        val server = _record.value?.serverName ?: "your computer"
        forget("This ${Messages.device} was unpaired from $server. Scan a new code to reconnect.")
    }

    private suspend fun forget(notice: String?) {
        approvalJob?.cancel()
        approvalJob = null
        withContext(Dispatchers.IO) { runCatching { store.wipe() } }
        clearWebData()
        push.deactivate()
        _record.value = null
        credential = null
        showSettings.value = false
        pairingNotice.value = notice
        _phase.value = Phase.Pairing
    }

    /** The app only ever talks to one server, so a re-pair or unpair drops every cookie and localStorage entry. */
    private suspend fun clearWebData() {
        try {
            WebStorage.getInstance().deleteAllData()
            suspendCancellableCoroutine { cont ->
                CookieManager.getInstance().removeAllCookies { if (cont.isActive) cont.resume(Unit) }
            }
            CookieManager.getInstance().flush()
        } catch (_: Exception) {
            // No WebView provider (rare): nothing was stored either.
        }
    }

    private fun hostOf(record: PairingRecord): String =
        life.cerebro.android.core.UrlParts.parse(record.serverUrl)?.host ?: "The server"

    companion object {
        /** The computer drops a pending device 10 minutes after `POST /pair`; polling stops then too. */
        const val APPROVAL_TIMEOUT_MS = 10 * 60 * 1000L
        const val APPROVAL_POLL_MS = 2000L
    }
}
