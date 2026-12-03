package life.cerebro.android.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import life.cerebro.android.app.AppModel
import life.cerebro.android.web.WebShell
import life.cerebro.android.web.WebShellHost

/** Phase -> screen, plus the confirm sheet and the Settings overlay. */
@Composable
fun RootScreen(model: AppModel, host: WebShellHost) {
    val phase by model.phase.collectAsState()
    val pending by model.pendingLink.collectAsState()
    val showSettings by model.showSettings.collectAsState()

    Box(Modifier.fillMaxSize().background(Tokens.background).semantics { testTagsAsResourceId = true }) {
        AnimatedContent(
            targetState = phase,
            contentKey = { it::class },   // a new phase type animates; updates within one (detail text) don't
            transitionSpec = {
                (fadeIn(Tokens.enter()) + slideInVertically(Tokens.enter()) { it / 24 }) togetherWith fadeOut(Tokens.enter(200))
            },
            label = "phase",
        ) { p ->
            when (p) {
                AppModel.Phase.Launching -> SplashScreen(null)
                is AppModel.Phase.Locked -> LockScreen(model, p.serverName, p.error)
                is AppModel.Phase.Connecting -> SplashScreen("Connecting to ${p.serverName}…")
                is AppModel.Phase.AwaitingApproval -> AwaitingApprovalScreen(model, p.serverName)
                is AppModel.Phase.Unreachable -> UnreachableScreen(model, p.serverName, p.detail)
                AppModel.Phase.Pairing -> PairScreen(model)
                is AppModel.Phase.Web -> WebShell(model, p.session, host)
            }
        }

        AnimatedVisibility(
            showSettings,
            enter = slideInVertically(Tokens.enter(400)) { it } + fadeIn(Tokens.enter(200)),
            exit = slideOutVertically(Tokens.enter(300)) { it } + fadeOut(Tokens.enter(200)),
        ) {
            SettingsScreen(model)
        }

        pending?.let { PairConfirmSheet(model, it) }
    }
}
