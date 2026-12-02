package life.cerebro.android.web

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import life.cerebro.android.app.AppModel
import life.cerebro.android.ui.Tokens
import life.cerebro.android.ui.Type

/** The signed-in web view, with a native cover until first paint and the one-time Settings tip. */
@Composable
fun WebShell(model: AppModel, session: AppModel.WebSession, host: WebShellHost) {
    val activity = LocalActivity.current!!
    var loaded by remember(session.id) { mutableStateOf(false) }
    val controller = remember(session.id) { WebShellController(activity, host, model, session) { loaded = true } }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val showSettings by model.showSettings.collectAsState()
    val notificationUrl by model.notificationUrl.collectAsState()

    DisposableEffect(controller, lifecycle) {
        val observer = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_PAUSE -> controller.onPause()
                Lifecycle.Event.ON_RESUME -> controller.onResume()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            controller.destroy()
        }
    }

    LaunchedEffect(notificationUrl, controller) {
        notificationUrl?.let {
            model.notificationUrl.value = null
            controller.open(it)
        }
    }

    BackHandler(enabled = !showSettings) {
        if (!controller.goBack()) activity.moveTaskToBack(true)
    }

    Box(Modifier.fillMaxSize().background(Tokens.background).safeDrawingPadding().testTag("web.shell")) {
        AndroidView(factory = { controller.root }, modifier = Modifier.fillMaxSize())
        AnimatedVisibility(!loaded, enter = fadeIn(), exit = fadeOut(Tokens.enter(250))) {
            Box(Modifier.fillMaxSize().background(Tokens.background), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(22.dp), color = Tokens.textSecondary, strokeWidth = 2.dp)
            }
        }
        if (loaded) SettingsTip(Modifier.align(Alignment.BottomCenter))
    }
}

/** Discoverability for the settings gesture: shown once, ever. */
@Composable
private fun SettingsTip(modifier: Modifier) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("ui", Context.MODE_PRIVATE) }
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (prefs.getBoolean(KEY_TIP, false)) return@LaunchedEffect
        prefs.edit().putBoolean(KEY_TIP, true).apply()
        delay(600)
        visible = true
        delay(5000)
        visible = false
    }
    AnimatedVisibility(
        visible, modifier = modifier.padding(bottom = 88.dp, start = 24.dp, end = 24.dp),
        enter = fadeIn(Tokens.enter()) + slideInVertically(Tokens.enter()) { it / 4 },
        exit = fadeOut(Tokens.enter(250)),
    ) {
        Text(
            "Tip: press and hold with two fingers for app settings",
            style = Type.footnote, color = Tokens.text, textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 420.dp).clip(Tokens.shape).background(Tokens.surface.copy(alpha = 0.96f))
                .border(1.dp, Tokens.border, Tokens.shape).padding(horizontal = 14.dp, vertical = 10.dp).testTag("web.tip"),
        )
    }
}

private const val KEY_TIP = "settingsHintShown"
