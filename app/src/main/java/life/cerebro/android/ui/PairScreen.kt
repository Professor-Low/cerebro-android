package life.cerebro.android.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import life.cerebro.android.app.AppInfo
import life.cerebro.android.app.AppModel
import life.cerebro.android.core.Messages
import life.cerebro.android.core.PairingLink

@Composable
fun PairScreen(model: AppModel) {
    val tailscaleOn by model.tailscaleOn.collectAsState()
    val notice by model.pairingNotice.collectAsState()
    val pending by model.pendingLink.collectAsState()
    var scanError by remember { mutableStateOf<String?>(null) }
    var showManual by rememberSaveable { mutableStateOf(false) }
    val view = LocalView.current

    // Tailscale is switched on in another app, so look again every couple of seconds while this is up.
    LaunchedEffect(Unit) {
        while (true) {
            model.refreshTailscale()
            delay(2000)
        }
    }

    fun handleScan(text: String) {
        try {
            val link = PairingLink.parse(text)
            scanError = null
            view.performHapticFeedback(Haptics.confirm)
            model.pendingLink.value = link
        } catch (e: PairingLink.ParseError) {
            scanError = Messages.parse(e)
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        // Landscape with room to spare (tablets, big phones on their side): guide left, camera right.
        val wide = maxWidth > maxHeight && maxWidth >= 700.dp
        val scannerWidth = minOf(440.dp, maxOf(260.dp, maxHeight - 48.dp))
        val scannerActive = pending == null && !showManual
        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
            if (wide) {
                Row(Modifier.padding(Tokens.s6), horizontalArrangement = Arrangement.spacedBy(40.dp)) {
                    Column(Modifier.widthIn(max = 440.dp)) {
                        Guide(notice, tailscaleOn)
                        ManualEntry { showManual = true }
                        LegalLinks()
                    }
                    Column(Modifier.width(scannerWidth)) {
                        ScannerCard(active = scannerActive, onCode = ::handleScan)
                        ScanError(scanError)
                    }
                }
            } else {
                Column(Modifier.widthIn(max = 520.dp).padding(Tokens.s6)) {
                    Guide(notice, tailscaleOn)
                    Spacer(Modifier.height(Tokens.s4))
                    ScannerCard(active = scannerActive, onCode = ::handleScan)
                    ScanError(scanError)
                    ManualEntry { showManual = true }
                    LegalLinks()
                }
            }
        }
    }

    if (showManual) {
        ManualPairSheet(onDismiss = { showManual = false }, onLink = { link ->
            showManual = false
            model.pendingLink.value = link
        })
    }
}

/** Header, then the two steps. The scanner works in either Tailscale state: detection can be wrong. */
@Composable
private fun Guide(notice: String?, tailscaleOn: Boolean) {
    Column {
        LogoMark(56.dp)
        Text("Pair with your Cerebro", style = Type.display, color = Tokens.text, modifier = Modifier.padding(top = 20.dp))
        Text("Two steps, then your Cerebro opens here.", style = Type.footnote, color = Tokens.textSecondary,
            modifier = Modifier.padding(top = 6.dp))
        if (notice != null) {
            NoticeCard("Not paired", notice, Modifier.padding(top = 20.dp).testTag("pair.notice"))
        }
        StepRow(
            number = 1,
            done = tailscaleOn,
            title = if (tailscaleOn) "Tailscale is on" else "Turn on Tailscale",
            message = if (tailscaleOn) "Check it's signed in with the same account as your computer."
            else "Cerebro reaches your computer through Tailscale. Sign in with the same account as your computer.",
            modifier = Modifier.padding(top = 28.dp).testTag(if (tailscaleOn) "tailscale.step.on" else "tailscale.step.off"),
        ) {
            AnimatedVisibility(!tailscaleOn, enter = fadeIn(Tokens.enter()) + expandVertically(Tokens.enter()),
                exit = fadeOut(Tokens.enter(200)) + shrinkVertically(Tokens.enter(200))) {
                Column(Modifier.padding(top = Tokens.s4), verticalArrangement = Arrangement.spacedBy(Tokens.s3)) {
                    TailscaleButtons()
                    Text("Already installed? Open Tailscale and switch it on.", style = Type.caption, color = Tokens.textSecondary)
                }
            }
        }
        StepRow(
            number = 2,
            title = "Scan the code on your computer",
            message = "On your computer, open Cerebro → Settings → Remote Access and point this camera at the code.",
            modifier = Modifier.padding(top = 28.dp),
        )
    }
}

@Composable
private fun ScanError(text: String?) {
    AnimatedVisibility(text != null, enter = fadeIn(Tokens.enter(200)), exit = fadeOut(Tokens.enter(150))) {
        WarningLine(text.orEmpty(), Modifier.padding(top = Tokens.s3), tag = "pair.scanError")
    }
}

@Composable
private fun ManualEntry(onClick: () -> Unit) {
    SecondaryButton("Enter server address manually", Modifier.padding(top = Tokens.s6), tag = "pair.manual", onClick = onClick)
}

@Composable
private fun LegalLinks() {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth().padding(top = Tokens.s4), horizontalArrangement = Arrangement.Center) {
        TextButton(onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AppInfo.PRIVACY_POLICY_URL))) }) {
            Text("Privacy Policy", style = Type.footnote, color = Tokens.textSecondary)
        }
        TextButton(onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AppInfo.SUPPORT_URL))) }) {
            Text("Support", style = Type.footnote, color = Tokens.textSecondary)
        }
    }
}
