package app.cosys.ui

import androidx.activity.compose.PredictiveBackHandler
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.cosys.R
import app.cosys.core.Hub
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** In order: going to a later one slides forward, to an earlier one back. The first three are on the floating bar. */
enum class Screen { Home, Mac, Settings, Notifications, Hotspot, Macs, Clips, Pair }

private enum class Tab(val screen: Screen, val label: String, @DrawableRes val icon: Int) {
    Home(Screen.Home, "Home", R.drawable.ic_home),
    Mac(Screen.Mac, "Mac", R.drawable.ic_laptop_mac),
    Settings(Screen.Settings, "Settings", R.drawable.ic_settings),
}

private val BarHeight = 64.dp

@Composable
fun CosysRoot() {
    var stack by rememberSaveable { mutableStateOf(listOf(Screen.Home)) }
    val screen = stack.last()
    val onTab = Tab.entries.any { it.screen == screen }
    val open: (Screen) -> Unit = { if (stack.last() != it) stack = stack + it }
    val back = { if (stack.size > 1) stack = stack.dropLast(1) }

    // The page shrinks under the back gesture, and springs back if it's let go.
    val pull = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val motion = MaterialTheme.motionScheme
    PredictiveBackHandler(enabled = stack.size > 1) { gesture ->
        try {
            gesture.collect { pull.snapTo(it.progress) }
            back()
        } catch (e: CancellationException) {
            scope.launch { pull.animateTo(0f, motion.fastSpatialSpec()) }
            throw e
        }
        scope.launch { pull.animateTo(0f, motion.defaultSpatialSpec()) }
    }

    val spatial = motion.defaultSpatialSpec<IntOffset>()
    val effects = motion.defaultEffectsSpec<Float>()
    val saved = rememberSaveableStateHolder()
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        CompositionLocalProvider(
            LocalBarSpace provides if (onTab) BarHeight + FloatingToolbarDefaults.ScreenOffset else 0.dp,
            // Text outside any card would be black, also in the dark.
            LocalContentColor provides MaterialTheme.colorScheme.onSurface,
        ) {
            AnimatedContent(
                targetState = screen,
                transitionSpec = {
                    val forward = targetState > initialState
                    (slideInHorizontally(spatial) { w -> if (forward) w / 4 else -w / 4 } + fadeIn(effects)) togetherWith
                        (slideOutHorizontally(spatial) { w -> if (forward) -w / 4 else w / 4 } + fadeOut(effects))
                },
                modifier = Modifier.graphicsLayer {
                    val p = pull.value.coerceIn(0f, 1f)
                    scaleX = 1f - 0.1f * p; scaleY = scaleX
                    if (p > 0f) { clip = true; shape = RoundedCornerShape(40.dp * p) }
                },
                label = "screen",
            ) { s ->
                // Tabs keep their place; the pages opened from them start fresh.
                val page = @Composable {
                    when (s) {
                        Screen.Home -> HomeScreen(open)
                        Screen.Mac -> MacScreen(open)
                        Screen.Settings -> SettingsScreen(open)
                        Screen.Notifications -> NotificationsScreen(onBack = back)
                        Screen.Hotspot -> HotspotScreen(onBack = back)
                        Screen.Macs -> MacsScreen(onBack = back, onPair = { open(Screen.Pair) })
                        Screen.Clips -> ClipsScreen(onBack = back)
                        Screen.Pair -> PairScreen(onBack = { if (stack.last() == Screen.Pair) back() })
                    }
                }
                if (Tab.entries.any { it.screen == s }) saved.SaveableStateProvider(s) { page() } else page()
            }
        }
        // Home has no app bar: what scrolls up fades out behind the clock instead of running into it.
        val page = MaterialTheme.colorScheme.surface
        if (screen == Screen.Home) Box(
            Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars)
                .background(Brush.verticalGradient(0f to page, 0.7f to page.copy(alpha = 0.9f), 1f to page.copy(alpha = 0f))),
        )
        AnimatedVisibility(
            onTab, modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(spatial) { it } + fadeIn(effects), exit = slideOutVertically(spatial) { it } + fadeOut(effects),
        ) {
            FloatingBar(screen) { tab -> stack = if (tab == Screen.Home) listOf(Screen.Home) else listOf(Screen.Home, tab) }
        }
    }
    val pair by Hub.pair.collectAsStateWithLifecycle()
    pair?.let { PairSheet(it) }
}

@Composable
private fun FloatingBar(current: Screen, onSelect: (Screen) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val haptics = LocalHapticFeedback.current
    HorizontalFloatingToolbar(
        expanded = true,
        colors = FloatingToolbarDefaults.vibrantFloatingToolbarColors(),
        contentPadding = PaddingValues(8.dp),
        modifier = Modifier.navigationBarsPadding().padding(bottom = FloatingToolbarDefaults.ScreenOffset).height(BarHeight).selectableGroup(),
    ) {
        Tab.entries.forEach { t ->
            val on = t.screen == current
            ToggleButton(
                checked = on,
                onCheckedChange = { if (!on) { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick); onSelect(t.screen) } },
                colors = ToggleButtonDefaults.colors(
                    containerColor = Color.Transparent, contentColor = scheme.onPrimaryContainer,
                    checkedContainerColor = scheme.primary, checkedContentColor = scheme.onPrimary,
                ),
                contentPadding = PaddingValues(horizontal = 18.dp),
                modifier = Modifier.height(48.dp).semantics { role = Role.Tab; selected = on; contentDescription = t.label },
            ) {
                Icon(painterResource(t.icon), contentDescription = null, modifier = Modifier.size(24.dp))
                AnimatedVisibility(on, enter = expandHorizontally(motion.fastSpatialSpec()) + fadeIn(effects()), exit = shrinkHorizontally(motion.fastSpatialSpec()) + fadeOut(effects())) {
                    Text(t.label, maxLines = 1, softWrap = false, modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}

@Composable
private fun effects() = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
