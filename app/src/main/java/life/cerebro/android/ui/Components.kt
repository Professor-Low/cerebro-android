package life.cerebro.android.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import android.os.Build
import android.view.HapticFeedbackConstants
import life.cerebro.android.R
import life.cerebro.android.app.TailscaleProbe

/** The app mark, shared by every native screen. */
@Composable
fun LogoMark(size: Dp = 64.dp) {
    Image(
        painter = painterResource(R.drawable.logo),
        contentDescription = null,
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.22f))
            .border(1.dp, Tokens.border, RoundedCornerShape(size * 0.22f)),
    )
}

@Composable
private fun pressScale(source: MutableInteractionSource, pressed: Float): Float {
    val isPressed by source.collectIsPressedAsState()
    val v by animateFloatAsState(if (isPressed) pressed else 1f, Tokens.enter(90), label = "press")
    return v
}

/** Accent-filled call to action. One per screen. */
@Composable
fun PrimaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, busy: Boolean = false, tag: String? = null, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val scale = pressScale(source, 0.98f)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale; alpha = if (enabled) 1f else 0.5f }
            .clip(Tokens.shape)
            .background(Tokens.accent)
            .clickable(source, indication = null, enabled = enabled && !busy, role = Role.Button, onClick = onClick)
            .then(if (tag != null) Modifier.testTag(tag) else Modifier),
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
        else Text(text, style = Type.body.copy(fontWeight = FontWeight.SemiBold), color = Color.White)
    }
}

@Composable
fun SecondaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, busy: Boolean = false, tag: String? = null, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val scale = pressScale(source, 0.98f)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale; alpha = if (enabled) 1f else 0.5f }
            .clip(Tokens.shape)
            .background(Tokens.surface)
            .border(1.dp, Tokens.border, Tokens.shape)
            .clickable(source, indication = null, enabled = enabled && !busy, role = Role.Button, onClick = onClick)
            .then(if (tag != null) Modifier.testTag(tag) else Modifier),
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(20.dp), color = Tokens.text, strokeWidth = 2.dp)
        else Text(text, style = Type.body.copy(fontWeight = FontWeight.Medium), color = Tokens.text)
    }
}

/** An inline explanatory card (offline hint, pairing notices). */
@Composable
fun NoticeCard(title: String, message: String, modifier: Modifier = Modifier, icon: ImageVector = Icons.Outlined.Info, tint: Color = Tokens.accent) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(Tokens.shape)
            .background(Tokens.surface)
            .border(1.dp, Tokens.border, Tokens.shape)
            .padding(Tokens.s4),
        horizontalArrangement = Arrangement.spacedBy(Tokens.s3),
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp).padding(top = 1.dp))
        Column(verticalArrangement = Arrangement.spacedBy(Tokens.s1)) {
            Text(title, style = Type.footnote.copy(fontWeight = FontWeight.SemiBold), color = Tokens.text)
            Text(message, style = Type.footnote, color = Tokens.textSecondary)
        }
    }
}

/** A warning line under a form (scan errors, pairing failures). */
@Composable
fun WarningLine(text: String, modifier: Modifier = Modifier, tag: String? = null) {
    Row(modifier.then(if (tag != null) Modifier.testTag(tag) else Modifier), horizontalArrangement = Arrangement.spacedBy(Tokens.s2)) {
        Icon(Icons.Outlined.Warning, contentDescription = null, tint = Tokens.warning, modifier = Modifier.size(18.dp).padding(top = 1.dp))
        Text(text, style = Type.footnote, color = Tokens.warning)
    }
}

/** A numbered step marker that turns into a checkmark once the step is done. */
@Composable
fun StepBadge(number: Int, done: Boolean) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(if (done) Tokens.success.copy(alpha = 0.16f) else Tokens.surface)
            .border(1.dp, if (done) Tokens.success.copy(alpha = 0.5f) else Tokens.border, CircleShape),
    ) {
        AnimatedContent(done, transitionSpec = {
            (fadeIn(Tokens.enter(200)) + scaleIn(Tokens.enter(200), initialScale = 0.6f)) togetherWith fadeOut(Tokens.enter(150))
        }, label = "step") { isDone ->
            if (isDone) Icon(Icons.Filled.Check, contentDescription = null, tint = Tokens.success, modifier = Modifier.size(14.dp))
            else Text("$number", style = Type.caption.copy(fontWeight = FontWeight.SemiBold), color = Tokens.textSecondary)
        }
    }
}

/** One numbered step of the pairing guide, with optional actions under its text. */
@Composable
fun StepRow(number: Int, title: String, message: String, done: Boolean = false, modifier: Modifier = Modifier, actions: @Composable ColumnScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        StepBadge(number, done)
        Column(Modifier.padding(top = 3.dp).weight(1f), verticalArrangement = Arrangement.spacedBy(Tokens.s1)) {
            Text(title, style = Type.headline, color = Tokens.text)
            Text(message, style = Type.footnote, color = Tokens.textSecondary)
            actions()
        }
    }
}

/** "Get Tailscale" and "Open Tailscale" side by side. */
@Composable
fun TailscaleButtons(prominent: Boolean = true, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Tokens.s3)) {
        if (prominent) PrimaryButton("Get Tailscale", Modifier.weight(1f), tag = "tailscale.get") { TailscaleProbe.openStore(context) }
        else SecondaryButton("Get Tailscale", Modifier.weight(1f), tag = "tailscale.get") { TailscaleProbe.openStore(context) }
        SecondaryButton("Open Tailscale", Modifier.weight(1f), tag = "tailscale.open") { TailscaleProbe.open(context) }
    }
}

/** A grouped list section for Settings and the sheets: caption header, rows in one card, optional footer. */
@Composable
fun Section(header: String?, modifier: Modifier = Modifier, footer: String? = null, card: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth()) {
        if (header != null) {
            Text(header, style = Type.caption.copy(fontWeight = FontWeight.Medium), color = Tokens.textSecondary,
                modifier = Modifier.padding(start = Tokens.s4, bottom = Tokens.s2))
        }
        // Text fields bring their own outline, so their sections skip the card (no double border).
        Column(
            if (card) Modifier.fillMaxWidth().clip(Tokens.shape).background(Tokens.surface).border(1.dp, Tokens.border, Tokens.shape)
            else Modifier.fillMaxWidth(),
        ) { content() }
        if (footer != null) {
            Text(footer, style = Type.caption, color = Tokens.textSecondary,
                modifier = Modifier.padding(start = Tokens.s4, end = Tokens.s4, top = Tokens.s2))
        }
    }
}

/** Hairline between rows inside a [Section]. */
@Composable
fun RowDivider() {
    Box(Modifier.fillMaxWidth().padding(start = Tokens.s4).heightIn(min = 1.dp, max = 1.dp).background(Tokens.border))
}

/** Label on the left, value (or any content) on the right. */
@Composable
fun LabeledRow(label: String, modifier: Modifier = Modifier, value: @Composable () -> Unit) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = Tokens.s4, vertical = Tokens.s3),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = Type.body, color = Tokens.text)
        Spacer(Modifier.width(Tokens.s4))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { value() }
    }
}

@Composable
fun ValueText(text: String, mono: Boolean = false) {
    Text(text, style = if (mono) Type.mono else Type.body, color = Tokens.textSecondary, maxLines = 1,
        overflow = androidx.compose.ui.text.style.TextOverflow.MiddleEllipsis)
}

/** A tappable row with an accent label (actions inside a [Section]). */
@Composable
fun ActionRow(text: String, modifier: Modifier = Modifier, color: Color = Tokens.accent, enabled: Boolean = true, busy: Boolean = false,
              tag: String? = null, onClick: () -> Unit) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(enabled = enabled && !busy, role = Role.Button, onClick = onClick)
            .then(if (tag != null) Modifier.testTag(tag) else Modifier)
            .padding(horizontal = Tokens.s4, vertical = Tokens.s3),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = Type.body, color = if (enabled) color else Tokens.textSecondary, modifier = Modifier.weight(1f))
        if (busy) CircularProgressIndicator(Modifier.size(16.dp), color = Tokens.textSecondary, strokeWidth = 2.dp)
    }
}

/** CONFIRM / REJECT exist from API 30; older phones get the closest classic effect. */
object Haptics {
    val confirm: Int
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY
    val reject: Int
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS
}
