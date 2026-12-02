package life.cerebro.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.launch
import life.cerebro.android.R
import life.cerebro.android.app.AppModel
import life.cerebro.android.app.DeviceAuth
import life.cerebro.android.core.Messages

/** Centered icon + title + message, with a bottom action area. Shared by the status screens. */
@Composable
private fun StatusLayout(
    icon: @Composable () -> Unit,
    title: String,
    message: String?,
    modifier: Modifier = Modifier,
    top: @Composable () -> Unit = {},
    middle: @Composable () -> Unit = {},
    bottom: @Composable () -> Unit = {},
) {
    Column(modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = Tokens.s6).padding(bottom = Tokens.s6),
        horizontalAlignment = Alignment.CenterHorizontally) {
        top()
        Column(
            Modifier.weight(1f).widthIn(max = 520.dp).verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Spacer(Modifier.weight(1f, fill = false))
            icon()
            Text(title, style = Type.title, color = Tokens.text, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 20.dp))
            if (message != null) {
                Text(message, style = Type.footnote, color = Tokens.textSecondary, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 6.dp))
            }
            middle()
        }
        Column(Modifier.widthIn(max = 520.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) { bottom() }
    }
}

@Composable
fun SplashScreen(status: String?) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        LogoMark(72.dp)
        if (status != null) {
            Row(Modifier.padding(top = 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Tokens.s2)) {
                CircularProgressIndicator(Modifier.size(14.dp), color = Tokens.textSecondary, strokeWidth = 2.dp)
                Text(status, style = Type.footnote, color = Tokens.textSecondary)
            }
        }
    }
}

/** After `POST /pair` the computer still has to click Allow (CONTRACT-v2 §4). AppModel polls /whoami meanwhile. */
@Composable
fun AwaitingApprovalScreen(model: AppModel, serverName: String) {
    var cancelling by remember { mutableStateOf(false) }
    StatusLayout(
        modifier = Modifier.testTag("approval.screen"),
        icon = { Icon(painterResource(R.drawable.ic_computer), null, tint = Tokens.accent, modifier = Modifier.size(44.dp)) },
        title = "Confirm on your computer",
        message = "$serverName is asking whether to allow this ${Messages.device}. Click Allow on your computer.",
        middle = {
            Row(Modifier.padding(top = Tokens.s6), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Tokens.s2)) {
                CircularProgressIndicator(Modifier.size(14.dp), color = Tokens.textSecondary, strokeWidth = 2.dp)
                Text("Waiting for your computer…", style = Type.caption, color = Tokens.textSecondary)
            }
        },
        bottom = {
            SecondaryButton("Cancel", busy = cancelling, tag = "approval.cancel") {
                cancelling = true
                model.cancelApproval()
            }
        },
    )
}

@Composable
fun UnreachableScreen(model: AppModel, serverName: String, detail: String) {
    val scope = rememberCoroutineScope()
    var retrying by remember { mutableStateOf(false) }
    StatusLayout(
        modifier = Modifier.testTag("unreachable.screen"),
        top = {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                IconButton(onClick = { model.showSettings.value = true }, modifier = Modifier.testTag("unreachable.settings")) {
                    Icon(Icons.Outlined.Settings, contentDescription = "Settings", tint = Tokens.textSecondary)
                }
            }
        },
        icon = { Icon(painterResource(R.drawable.ic_link_off), null, tint = Tokens.textSecondary, modifier = Modifier.size(44.dp)) },
        title = "Can't reach $serverName",
        message = detail,
        middle = {
            Column(Modifier.padding(top = Tokens.s8), verticalArrangement = Arrangement.spacedBy(Tokens.s3)) {
                NoticeCard("Is Tailscale on?", Messages.tailscaleHint)
                TailscaleButtons(prominent = false)
            }
        },
        bottom = {
            PrimaryButton("Retry", busy = retrying, tag = "unreachable.retry") {
                retrying = true
                scope.launch {
                    model.connectNow()
                    retrying = false
                }
            }
        },
    )
}

@Composable
fun LockScreen(model: AppModel, serverName: String, error: String?) {
    val activity = LocalActivity.current as FragmentActivity
    var confirmForget by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val auth = remember { model.deviceAuth }
    fun unlock() = model.unlock { title -> DeviceAuth.authenticate(activity, title) }

    // Ask straight away on launch, like Face ID on iOS; the button is there after a cancel.
    LaunchedEffect(Unit) { if (error == null) unlock() }

    StatusLayout(
        modifier = Modifier.testTag("lock.screen"),
        icon = { LogoMark(72.dp) },
        title = "Cerebro is locked",
        message = "Connected to $serverName",
        middle = {
            if (error != null) WarningLine(error, Modifier.padding(top = Tokens.s4))
        },
        bottom = {
            PrimaryButton(if (auth.hasBiometrics) "Unlock" else "Unlock with screen lock", tag = "lock.unlock") { unlock() }
            TextButton(onClick = { confirmForget = true }, modifier = Modifier.padding(top = Tokens.s3)) {
                Icon(Icons.Outlined.Lock, null, tint = Tokens.danger, modifier = Modifier.size(16.dp))
                Text("  Forget this server", style = Type.footnote, color = Tokens.danger)
            }
        },
    )

    if (confirmForget) {
        AlertDialog(
            onDismissRequest = { confirmForget = false },
            containerColor = Tokens.surfaceRaised,
            title = { Text("Forget $serverName?", style = Type.title) },
            text = { Text("This erases the pairing on this ${Messages.device}. Remove it from Cerebro → Settings → Remote Access on your computer too.", style = Type.footnote) },
            confirmButton = {
                TextButton(onClick = { confirmForget = false; scope.launch { model.unpair() } }) {
                    Text("Forget and pair again", color = Tokens.danger)
                }
            },
            dismissButton = { TextButton(onClick = { confirmForget = false }) { Text("Cancel", color = Tokens.textSecondary) } },
        )
    }
}
