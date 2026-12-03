package life.cerebro.android.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import life.cerebro.android.app.AppInfo
import life.cerebro.android.app.AppModel
import life.cerebro.android.core.Messages
import life.cerebro.android.core.PairingLink

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = Tokens.accent,
    unfocusedBorderColor = Tokens.border,
    focusedContainerColor = Tokens.surface,
    unfocusedContainerColor = Tokens.surface,
    cursorColor = Tokens.accent,
    focusedLabelColor = Tokens.accent,
    unfocusedLabelColor = Tokens.textSecondary,
    unfocusedPlaceholderColor = Tokens.textSecondary.copy(alpha = 0.6f),
    focusedPlaceholderColor = Tokens.textSecondary.copy(alpha = 0.6f),
)

/** Sheet header: Cancel · title · confirm, like a native form sheet. */
@Composable
private fun SheetBar(title: String, confirm: String, confirmEnabled: Boolean, busy: Boolean, onCancel: () -> Unit, onConfirm: () -> Unit,
                     confirmTag: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = Tokens.s2), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        TextButton(onClick = onCancel, enabled = !busy) { Text("Cancel", style = Type.body, color = Tokens.textSecondary) }
        Text(title, style = Type.headline, color = Tokens.text, modifier = Modifier.weight(1f),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        if (busy) {
            androidx.compose.material3.CircularProgressIndicator(Modifier.padding(horizontal = 20.dp).size(20.dp), color = Tokens.accent, strokeWidth = 2.dp)
        } else {
            TextButton(onClick = onConfirm, enabled = confirmEnabled, modifier = Modifier.testTag(confirmTag)) {
                Text(confirm, style = Type.body.copy(fontWeight = FontWeight.SemiBold), color = if (confirmEnabled) Tokens.accent else Tokens.textSecondary)
            }
        }
    }
}

/** Pairing without the camera: a server address plus the pasted QR text (or just its code). Also the review/demo path. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManualPairSheet(onDismiss: () -> Unit, onLink: (PairingLink) -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var server by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }

    fun close(then: () -> Unit) = scope.launch { sheet.hide() }.invokeOnCompletion { then() }

    fun submit() {
        try {
            val link = PairingLink.manual(server, code)
            close { onLink(link) }
        } catch (e: PairingLink.ParseError) {
            error = Messages.parse(e)
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = Tokens.background, dragHandle = null) {
        Column(Modifier.semantics { testTagsAsResourceId = true }.navigationBarsPadding().imePadding().padding(top = Tokens.s2)) {
            SheetBar("Enter manually", "Continue", confirmEnabled = code.isNotBlank(), busy = false,
                onCancel = { close(onDismiss) }, onConfirm = ::submit, confirmTag = "manual.continue")
            // Under the bar, not under the form: with the keyboard up, the bottom of the form is hidden.
            error?.let { WarningLine(it, Modifier.padding(horizontal = Tokens.s4, vertical = Tokens.s2), tag = "manual.error") }
            Column(Modifier.verticalScroll(rememberScrollState()).padding(Tokens.s4), verticalArrangement = Arrangement.spacedBy(Tokens.s6)) {
                Section("Server address", footer = "Shown under the QR code on your computer. Not needed if you paste the full pairing link below.",
                    card = false) {
                    OutlinedTextField(
                        value = server, onValueChange = { server = it; error = null },
                        placeholder = { Text("100.64.0.1:59000 or host.tailnet.ts.net", style = Type.body) },
                        singleLine = true, textStyle = Type.body, colors = fieldColors(), shape = Tokens.shape,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("manual.server"),
                    )
                }
                Section("Pairing code", card = false,
                    footer = "Use Copy under the QR code on your computer, then paste it here. Codes expire after 10 minutes.") {
                    OutlinedTextField(
                        value = code, onValueChange = { code = it; error = null },
                        placeholder = { Text("cerebro://pair?… or the code", style = Type.mono) },
                        minLines = 2, maxLines = 5, textStyle = Type.mono, colors = fieldColors(), shape = Tokens.shape,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false,
                            keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { if (code.isNotBlank()) submit() }),
                        modifier = Modifier.fillMaxWidth().testTag("manual.code"),
                    )
                    SecondaryButton("Paste", Modifier.padding(top = Tokens.s3), tag = "manual.paste") {
                        val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
                        clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()?.let { code = it; error = null }
                    }
                }
            }
        }
    }
    LaunchedEffect(Unit) { try { focus.requestFocus() } catch (_: IllegalStateException) {} }
}

/** Shown for every scanned, pasted or opened link, so a stray `cerebro://` link can't pair silently. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PairConfirmSheet(model: AppModel, link: PairingLink) {
    val context = LocalContext.current
    val view = LocalView.current
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val tailscaleOn by model.tailscaleOn.collectAsState()
    var deviceName by rememberSaveable(link.token) { mutableStateOf(AppInfo.deviceName(context)) }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val record by model.record.collectAsState()
    val host = link.serverHost ?: "the server"

    val warning = when {
        record != null -> "This replaces the current pairing with ${record?.serverName}."
        link.serverUrl.startsWith("http://") && !PairingLink.isTailnetIp(host) && !host.endsWith(".ts.net") ->
            "This address isn't on a Tailscale network. Only continue if you trust this network."
        else -> null
    }

    fun cancel() {
        if (working) return
        scope.launch { sheet.hide() }.invokeOnCompletion { model.pendingLink.value = null }
    }

    fun pair() {
        working = true
        error = null
        scope.launch {
            try {
                model.completePairing(link, deviceName)
                view.performHapticFeedback(Haptics.confirm)
            } catch (e: Exception) {
                view.performHapticFeedback(Haptics.reject)
                error = Messages.pairing(e, host, afterNoReply = model.pairGotNoReply)
                working = false
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = { if (!working) model.pendingLink.value = null },
        sheetState = sheet, containerColor = Tokens.background, dragHandle = null,
    ) {
        Column(Modifier.semantics { testTagsAsResourceId = true }.navigationBarsPadding().imePadding().padding(top = Tokens.s2).testTag("confirm.sheet")) {
            SheetBar("Pair this ${Messages.device}?", "Pair", confirmEnabled = true, busy = working, onCancel = ::cancel, onConfirm = ::pair,
                confirmTag = "confirm.pair")
            error?.let { WarningLine(it, Modifier.padding(horizontal = Tokens.s4, vertical = Tokens.s2), tag = "confirm.error") }
            Column(Modifier.verticalScroll(rememberScrollState()).padding(Tokens.s4), verticalArrangement = Arrangement.spacedBy(Tokens.s6)) {
                // Pairing a home server travels over the tailnet: say so before Pair, not after a 15 s timeout.
                // A public https server (a hosted demo) doesn't need Tailscale, so the note would only mislead.
                if (!tailscaleOn && !PairingLink.isPublicHttps(link.serverUrl)) {
                    Column(verticalArrangement = Arrangement.spacedBy(Tokens.s3), modifier = Modifier.testTag("confirm.tailscaleOff")) {
                        NoticeCard("Tailscale looks off", "Turn it on, signed in with the same account as your computer, then tap Pair.",
                            icon = Icons.Outlined.Warning, tint = Tokens.warning)
                        TailscaleButtons(prominent = false)
                    }
                }
                Section(null, footer = warning) {
                    LabeledRow("Server") { ValueText(link.displayName) }
                    RowDivider()
                    LabeledRow("Address") { ValueText(link.serverUrl, mono = true) }
                }
                Section("This ${Messages.device}", card = false,
                    footer = "How this ${Messages.device} appears in Cerebro → Settings → Remote Access, where you can revoke it any time.") {
                    OutlinedTextField(
                        value = deviceName, onValueChange = { deviceName = it.take(80) }, singleLine = true,
                        label = { Text("Device name") }, textStyle = Type.body, colors = fieldColors(), shape = Tokens.shape,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { if (!working) pair() }),
                        modifier = Modifier.fillMaxWidth().testTag("confirm.deviceName"),
                    )
                }
            }
        }
    }
}
