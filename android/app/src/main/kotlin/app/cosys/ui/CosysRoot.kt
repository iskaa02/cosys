package app.cosys.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.material3.MaterialTheme
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.cosys.core.Hub

enum class Screen { Home, Notifications, Hotspot, Macs, Pair }

@Composable
fun CosysRoot() {
    var screen by rememberSaveable { mutableStateOf(Screen.Home) }
    BackHandler(enabled = screen != Screen.Home) { screen = Screen.Home }
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<androidx.compose.ui.unit.IntOffset>()
    val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    AnimatedContent(
        targetState = screen,
        transitionSpec = {
            val forward = targetState != Screen.Home
            (slideInHorizontally(spatial) { w -> if (forward) w / 4 else -w / 4 } + fadeIn(effects)) togetherWith
                (slideOutHorizontally(spatial) { w -> if (forward) -w / 4 else w / 4 } + fadeOut(effects))
        },
        label = "screen",
    ) { s ->
        when (s) {
            Screen.Home -> HomeScreen(open = { screen = it })
            Screen.Notifications -> NotificationsScreen(onBack = { screen = Screen.Home })
            Screen.Hotspot -> HotspotScreen(onBack = { screen = Screen.Home })
            Screen.Macs -> MacsScreen(onBack = { screen = Screen.Home }, onPair = { screen = Screen.Pair })
            Screen.Pair -> PairScreen(onBack = { screen = Screen.Home })
        }
    }
    val pair by Hub.pair.collectAsStateWithLifecycle()
    pair?.let { PairSheet(it) }
}
