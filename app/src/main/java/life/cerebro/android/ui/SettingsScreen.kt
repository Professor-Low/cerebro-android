package life.cerebro.android.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.launch
import life.cerebro.android.R
import life.cerebro.android.app.AppInfo
import life.cerebro.android.app.AppModel
import life.cerebro.android.app.DeviceAuth
import life.cerebro.android.app.TailscaleProbe
import life.cerebro.android.core.Messages
import life.cerebro.android.core.PairedDevice
import life.cerebro.android.push.PushRegistrar
import java.text.DateFormat
import java.util.Date

private enum class LoadState { LOADING, LOADED, FAILED }

/** Native settings: the app's own surface, independent of the web frontend. */
@Composable
fun SettingsScreen(model: AppModel) {
    val context = LocalContext.current
    val activity = LocalActivity.current as FragmentActivity
    val scope = rememberCoroutineScope()
    val record by model.record.collectAsState()
    val phase by model.phase.collectAsState()
    val pushStatus by model.push.status.collectAsState()
    val pushError by model.push.lastError.collectAsState()
    var devices by remember { mutableStateOf<List<PairedDevice>>(emptyList()) }
    var devicesState by remember { mutableStateOf(LoadState.LOADING) }
    var confirmUnpair by remember { mutableStateOf(false) }
    var unpairing by remember { mutableStateOf(false) }
    var authBusy by remember { mutableStateOf(false) }
    var authError by remember { mutableStateOf<String?>(null) }
    val auth = remember(record) { model.deviceAuth }

    fun close() { model.showSettings.value = false }
    BackHandler { close() }

    suspend fun loadDevices() {
        if (!model.hasCredential) { devicesState = LoadState.FAILED; return }
        devicesState = LoadState.LOADING
        devicesState = try {
            devices = model.fetchDevices()
            LoadState.LOADED
        } catch (e: Exception) {
            LoadState.FAILED
        }
    }

    LaunchedEffect(Unit) {
        model.push.refreshStatus()
        loadDevices()
    }

    Column(Modifier.fillMaxSize().background(Tokens.background).safeDrawingPadding().testTag("settings.screen")) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = Tokens.s2), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f))
            Text("Settings", style = Type.headline, color = Tokens.text)
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                TextButton(onClick = ::close, modifier = Modifier.testTag("settings.done")) {
                    Text("Done", style = Type.body.copy(fontWeight = FontWeight.SemiBold), color = Tokens.accent)
                }
            }
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Tokens.s4, vertical = Tokens.s2),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 640.dp), verticalArrangement = Arrangement.spacedBy(Tokens.s6)) {
                val r = record
                if (r != null) {
                    Section("Server") {
                        LabeledRow("Name") { ValueText(r.serverName) }
                        RowDivider()
                        LabeledRow("Address") { ValueText(r.serverUrl, mono = true) }
                        RowDivider()
                        LabeledRow("Status") {
                            val (text, color) = when (phase) {
                                is AppModel.Phase.Web -> "Connected" to Tokens.success
                                is AppModel.Phase.Connecting -> "Connecting…" to Tokens.textSecondary
                                is AppModel.Phase.AwaitingApproval -> "Waiting for approval" to Tokens.textSecondary
                                is AppModel.Phase.Unreachable -> "Unreachable" to Tokens.warning
                                is AppModel.Phase.Locked -> "Locked" to Tokens.textSecondary
                                else -> "—" to Tokens.textSecondary
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Tokens.s2)) {
                                Box(Modifier.size(8.dp).clip(CircleShape).background(color))
                                Text(text, style = Type.body, color = Tokens.textSecondary)
                            }
                        }
                    }

                    Section("This device") {
                        LabeledRow("Name") { ValueText(r.deviceName) }
                        RowDivider()
                        LabeledRow("Device ID") { ValueText(r.deviceId, mono = true) }
                        RowDivider()
                        LabeledRow("Paired") {
                            ValueText(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(r.pairedAt)))
                        }
                    }

                    Section("Security", footer = if (auth.canAuthenticate)
                        "Asks for your ${auth.label} when Cerebro opens. The device credential is sealed by this ${Messages.device}'s Android Keystore and never leaves it."
                    else "Set a screen lock in Android Settings to lock the pairing behind your fingerprint or PIN.") {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                                .padding(horizontal = Tokens.s4, vertical = Tokens.s2),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Require screen lock", style = Type.body, color = Tokens.text, modifier = Modifier.weight(1f))
                            Switch(
                                checked = r.requiresDeviceOwnerAuth,
                                enabled = !authBusy && (auth.canAuthenticate || r.requiresDeviceOwnerAuth),
                                onCheckedChange = { on ->
                                    authBusy = true
                                    authError = null
                                    scope.launch {
                                        authError = model.setDeviceOwnerAuth(on) { title -> DeviceAuth.authenticate(activity, title) }
                                        authBusy = false
                                    }
                                },
                                colors = SwitchDefaults.colors(checkedTrackColor = Tokens.accent, uncheckedTrackColor = Tokens.surfaceRaised,
                                    uncheckedBorderColor = Tokens.border, uncheckedThumbColor = Tokens.textSecondary),
                                modifier = Modifier.testTag("settings.lockToggle"),
                            )
                        }
                        authError?.let { RowDivider(); WarningLine(it, Modifier.padding(Tokens.s4)) }
                    }

                    Section("Notifications", footer = if (pushStatus == PushRegistrar.Status.UNAVAILABLE)
                        "This build has no push configuration, so your computer can't notify this ${Messages.device} yet." else null) {
                        LabeledRow("Status") {
                            ValueText(when (pushStatus) {
                                PushRegistrar.Status.ON -> "On"
                                PushRegistrar.Status.OFF -> "Off"
                                PushRegistrar.Status.NOT_ASKED -> "Not set up"
                                PushRegistrar.Status.UNAVAILABLE -> "Not available"
                            })
                        }
                        if (pushStatus != PushRegistrar.Status.UNAVAILABLE) {
                            RowDivider()
                            ActionRow(if (pushStatus == PushRegistrar.Status.NOT_ASKED) "Turn On Notifications" else "Notification Settings") {
                                if (pushStatus == PushRegistrar.Status.NOT_ASKED) {
                                    model.askNotifications.value = true
                                } else {
                                    context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                                }
                            }
                        }
                        pushError?.let { RowDivider(); WarningLine(it, Modifier.padding(Tokens.s4)) }
                    }

                    Section("Paired devices", footer = "Revoke other devices from Cerebro → Settings → Remote Access on your computer.") {
                        when (devicesState) {
                            LoadState.LOADING -> Row(Modifier.padding(Tokens.s4), horizontalArrangement = Arrangement.spacedBy(Tokens.s2),
                                verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(14.dp), color = Tokens.textSecondary, strokeWidth = 2.dp)
                                Text("Loading…", style = Type.body, color = Tokens.textSecondary)
                            }
                            LoadState.FAILED -> ActionRow("Couldn't load devices. Try again") { scope.launch { loadDevices() } }
                            LoadState.LOADED -> if (devices.isEmpty()) {
                                Text("No devices", style = Type.body, color = Tokens.textSecondary, modifier = Modifier.padding(Tokens.s4))
                            } else {
                                devices.forEachIndexed { i, d ->
                                    if (i > 0) RowDivider()
                                    DeviceRow(d, isThisDevice = d.deviceId == r.deviceId)
                                }
                            }
                        }
                    }

                    Section(null, footer = "Revokes this ${Messages.device} on ${r.serverName} and erases its credential.") {
                        ActionRow("Unpair This ${Messages.device.replaceFirstChar { it.uppercase() }}", color = Tokens.danger, busy = unpairing,
                            tag = "settings.unpair") { confirmUnpair = true }
                    }
                }

                Section("About") {
                    LabeledRow("Version") { ValueText("${AppInfo.VERSION} (${AppInfo.BUILD})") }
                    RowDivider()
                    ActionRow("Get Tailscale for Android") { TailscaleProbe.openStore(context) }
                    RowDivider()
                    ActionRow("Support", tag = "settings.support") { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AppInfo.SUPPORT_URL))) }
                    RowDivider()
                    ActionRow("Privacy Policy", tag = "settings.privacy") {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AppInfo.PRIVACY_POLICY_URL)))
                    }
                }
                Box(Modifier.heightIn(min = Tokens.s6))
            }
        }
    }

    if (confirmUnpair) {
        AlertDialog(
            onDismissRequest = { confirmUnpair = false },
            containerColor = Tokens.surfaceRaised,
            title = { Text("Unpair this ${Messages.device}?", style = Type.title) },
            text = {
                Text("${record?.serverName ?: "The server"} will stop accepting this ${Messages.device}, and its credential is erased here. " +
                    "You can pair again with a new QR code.", style = Type.footnote)
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmUnpair = false
                    unpairing = true
                    model.unpairInBackground()
                }, modifier = Modifier.testTag("settings.unpair.confirm")) { Text("Unpair", color = Tokens.danger, style = Type.body.copy(fontWeight = FontWeight.SemiBold)) }
            },
            dismissButton = { TextButton(onClick = { confirmUnpair = false }) { Text("Cancel", color = Tokens.textSecondary) } },
        )
    }
}

@Composable
private fun DeviceRow(device: PairedDevice, isThisDevice: Boolean) {
    val icon = when (device.platform.lowercase()) {
        "ios", "android" -> R.drawable.ic_phone
        else -> R.drawable.ic_computer
    }
    val subtitle = buildList {
        add(when (device.platform.lowercase()) { "ios" -> "iOS"; "android" -> "Android"; else -> device.platform.replaceFirstChar { it.uppercase() } })
        device.appVersion?.let { add(it) }
        device.lastSeen?.let {
            // Clamp: the computer's clock may run a little ahead of this one ("seen in 0 minutes").
            val now = System.currentTimeMillis()
            val at = minOf(it.toEpochMilli(), now)
            add(if (now - at < DateUtils.MINUTE_IN_MILLIS) "seen just now"
            else "seen " + DateUtils.getRelativeTimeSpanString(at, now, DateUtils.MINUTE_IN_MILLIS))
        }
    }.joinToString(" · ")
    Row(Modifier.fillMaxWidth().padding(horizontal = Tokens.s4, vertical = Tokens.s3).testTag("settings.device"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Tokens.s3)) {
        Icon(painterResource(icon), null, tint = Tokens.textSecondary, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(device.deviceName, style = Type.body, color = Tokens.text, maxLines = 1, modifier = Modifier.weight(1f, fill = false))
                if (isThisDevice) {
                    Text("This ${Messages.device}", style = Type.caption.copy(fontWeight = FontWeight.SemiBold), color = Tokens.accent,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(Tokens.accent.copy(alpha = 0.2f))
                            .padding(horizontal = 6.dp, vertical = 2.dp))
                }
            }
            Text(subtitle, style = Type.caption, color = Tokens.textSecondary)
        }
    }
}
