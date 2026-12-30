package app.cosys.ui

import android.text.format.DateFormat
import android.text.format.Formatter
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.cosys.R
import app.cosys.core.MacAwake
import app.cosys.core.MacInfo
import app.cosys.core.MacStats
import kotlinx.coroutines.delay
import java.text.NumberFormat
import java.util.Date
import kotlin.math.roundToInt

/** How many places show the Mac: leaving one for another must not stop what the other asked for. */
private var watchers = 0

/** Has the Mac send its state while this is on screen. */
@Composable
fun WatchMac(transport: String?) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // A new transport is a new session, which has to be asked again.
    LaunchedEffect(lifecycle, transport) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            watchers++
            try {
                while (true) { MacInfo.watch(true); delay(30_000) }
            } finally { if (--watchers == 0) MacInfo.watch(false) }
        }
    }
}

/** The Mac's load as tiles. What it doesn't know is left out. */
@Composable
fun MacTiles(s: MacStats) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    fun size(b: Long) = Formatter.formatShortFileSize(ctx, b)
    val memory = if (s.memUsed != null && s.memTotal != null && s.memTotal > 0) s.memUsed.toFloat() / s.memTotal else null
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (s.cpu != null || memory != null) TilePair {
            s.cpu?.let { cpu ->
                Gauge("Processor", s.cpuTemp?.let { "${it.roundToInt()} °C" } ?: "Busy", cpu, scheme.primaryContainer, scheme.onPrimaryContainer, pace = 8 + 16 * (cpu * 3).roundToInt(), Modifier.share())
            }
            memory?.let {
                val strained = s.memPressure == "critical"
                Gauge(
                    "Memory", when (s.memPressure) { "warning" -> "Under pressure"; "critical" -> "Running out"; else -> "${gib(s.memUsed!!)} of ${gib(s.memTotal!!)} GB" }, it,
                    if (strained) scheme.errorContainer else scheme.secondaryContainer, if (strained) scheme.onErrorContainer else scheme.onSecondaryContainer, pace = 8, Modifier.share(),
                )
            }
        }
        val disk = if (s.diskFree != null && s.diskTotal != null && s.diskTotal > 0) 1f - s.diskFree.toFloat() / s.diskTotal else null
        if (disk != null || s.battery != null) TilePair {
            disk?.let {
                val full = it > 0.95f
                Figure(
                    R.drawable.ic_hard_drive, size(s.diskFree!!), "free of ${size(s.diskTotal!!)}", it, waving = false,
                    if (full) scheme.errorContainer else scheme.surfaceContainerHigh, if (full) scheme.onErrorContainer else scheme.onSurface, Modifier.share(),
                )
            }
            s.battery?.let {
                val low = it <= 15 && !s.plugged
                Figure(
                    if (s.charging) R.drawable.ic_battery_charging_full else R.drawable.ic_battery_full, "$it%",
                    when { s.charging -> "Charging"; s.plugged -> "Plugged in"; else -> "On battery" }, it / 100f, waving = s.charging,
                    if (low) scheme.errorContainer else scheme.tertiaryContainer, if (low) scheme.onErrorContainer else scheme.onTertiaryContainer, Modifier.share(),
                )
            }
        }
        if (s.netDown != null && s.netUp != null) Surface(shape = RoundedCornerShape(50), color = scheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(horizontal = 24.dp, vertical = 14.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Network", style = MaterialTheme.typography.titleSmall)
                Text("↓ ${size(s.netDown)}/s    ↑ ${size(s.netUp)}/s", style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"), color = scheme.onSurfaceVariant)
            }
        }
    }
}

/** Memory is sold and shown in binary units (a 16 GB Mac has 17.2 billion bytes), unlike storage. */
private fun gib(bytes: Long): String = NumberFormat.getInstance().apply { maximumFractionDigits = 1 }.format(bytes / 1073741824.0)

@Composable
private fun shownFraction(f: Float, label: String): Float {
    val shown by animateFloatAsState(f.coerceIn(0f, 1f), MaterialTheme.motionScheme.slowEffectsSpec(), label = label)
    return shown.coerceIn(0f, 1f)
}

@Composable
private fun rounded(width: Dp) = with(LocalDensity.current) { Stroke(width.toPx(), cap = StrokeCap.Round) }

/** A wavy ring, turning [pace] dp a second: faster the harder the Mac works. */
@Composable
private fun Gauge(label: String, detail: String, fraction: Float, container: Color, ink: Color, pace: Int, modifier: Modifier) {
    val shown = shownFraction(fraction, label)
    Surface(shape = RoundedCornerShape(36.dp), color = container, contentColor = ink, modifier = modifier.semantics(mergeDescendants = true) {}) {
        Column(Modifier.padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(contentAlignment = Alignment.Center) {
                CircularWavyProgressIndicator(
                    { shown }, Modifier.size(116.dp).clearAndSetSemantics {}, ink, ink.copy(alpha = 0.14f), rounded(9.dp), rounded(9.dp),
                    // Only 0 or 1: the ring stays flat at a steady value in between.
                    amplitude = { 1f }, wavelength = 38.dp, waveSpeed = pace.dp,
                )
                Text("${(fraction * 100).roundToInt()}%", style = MaterialTheme.typography.headlineSmall, maxLines = 1)
            }
            Spacer(Modifier.height(12.dp))
            Text(label, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = ink.copy(alpha = 0.8f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Figure(@DrawableRes icon: Int, figure: String, detail: String, fraction: Float, waving: Boolean, container: Color, ink: Color, modifier: Modifier) {
    val shown = shownFraction(fraction, detail)
    Surface(shape = RoundedCornerShape(28.dp), color = container, contentColor = ink, modifier = modifier.semantics(mergeDescendants = true) {}) {
        Column(Modifier.padding(18.dp)) {
            Icon(painterResource(icon), contentDescription = null, tint = ink, modifier = Modifier.size(28.dp))
            Spacer(Modifier.height(10.dp))
            Text(figure, style = MaterialTheme.typography.headlineMedium, maxLines = 1, softWrap = false)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = ink.copy(alpha = 0.8f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(12.dp))
            LinearWavyProgressIndicator(
                { shown }, Modifier.fillMaxWidth().clearAndSetSemantics {}, ink, ink.copy(alpha = 0.14f), rounded(6.dp), rounded(6.dp),
                stopSize = 0.dp, amplitude = { if (waving) 1f else 0f },
            )
        }
    }
}

@Composable
fun KeepAwake(a: MacAwake) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    Card(color = if (a.on) scheme.primaryContainer else scheme.surfaceContainer) {
        Row(
            Modifier.fillMaxWidth().toggleable(a.on, role = Role.Switch) {
                haptics.performHapticFeedback(if (it) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff); MacInfo.setAwake(it)
            },
            horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            ShapeBadge(
                if (a.on) MaterialShapes.Sunny else MaterialShapes.Circle, if (a.on) scheme.primary else scheme.surfaceContainerHighest,
                if (a.on) scheme.onPrimary else scheme.onSurfaceVariant, R.drawable.ic_coffee, size = 56.dp,
            )
            Column(Modifier.weight(1f)) {
                Text("Keep awake", style = MaterialTheme.typography.titleLarge)
                Text(
                    when {
                        a.on && a.until != null -> "Until ${DateFormat.getTimeFormat(ctx).format(Date(a.until))}"
                        a.on -> "Until you turn it off"
                        a.others.isNotEmpty() -> "Off, but kept awake by ${a.others.joinToString(", ")}"
                        else -> "Your Mac sleeps as usual"
                    },
                    style = MaterialTheme.typography.bodyMedium, color = if (a.on) scheme.onPrimaryContainer.copy(alpha = 0.8f) else scheme.onSurfaceVariant,
                )
            }
            Switch(checked = a.on, onCheckedChange = null)
        }
        Row(Modifier.padding(top = 16.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
            val times = listOf("1 hour" to 60, "2 hours" to 120, "4 hours" to 240)
            times.forEachIndexed { i, (label, minutes) ->
                FilledTonalButton(
                    onClick = { haptics.performHapticFeedback(HapticFeedbackType.Confirm); MacInfo.setAwake(true, minutes) },
                    shapes = ButtonDefaults.shapes(
                        shape = RoundedCornerShape(topStart = end(i == 0), bottomStart = end(i == 0), topEnd = end(i == times.lastIndex), bottomEnd = end(i == times.lastIndex)),
                        pressedShape = RoundedCornerShape(8.dp),
                    ),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) { Text(label, maxLines = 1) }
            }
        }
    }
}

private fun end(outer: Boolean) = if (outer) 24.dp else 8.dp
