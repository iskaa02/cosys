package app.cosys.ui

import android.text.format.DateUtils
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.FilledTonalToggleButtonDefaults
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.cosys.R
import app.cosys.core.Hub
import app.cosys.core.LinkPhase
import app.cosys.core.MacAgent
import app.cosys.core.MacInfo
import app.cosys.core.MacProcess
import app.cosys.core.MacSound
import app.cosys.core.Store
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** The Mac: its load and its controls. Everything but the pairing comes from Vorssaint there. */
@Composable
fun MacScreen(open: (Screen) -> Unit) {
    val link by Hub.link.collectAsStateWithLifecycle()
    val peers by Store.get(LocalContext.current).peers.collectAsStateWithLifecycle()
    val connected = link.phase == LinkPhase.Connected
    if (connected) WatchMac(link.transport)
    SayMac()
    val stats by MacInfo.stats.collectAsStateWithLifecycle()
    val awake by MacInfo.awake.collectAsStateWithLifecycle()
    val sound by MacInfo.sound.collectAsStateWithLifecycle()
    val displays by MacInfo.displays.collectAsStateWithLifecycle()
    val busy by MacInfo.busy.collectAsStateWithLifecycle()
    val downloads by MacInfo.downloads.collectAsStateWithLifecycle()
    val agents by MacInfo.agents.collectAsStateWithLifecycle()
    var quitting by remember { mutableStateOf<MacProcess?>(null) }
    val ready = connected && stats?.ok == true

    // Measured only when asked, unlike the rest.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, ready) {
        if (ready) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) { MacInfo.ask("busy"); delay(6_000) } }
    }

    Page(title = link.peerName?.takeIf { connected } ?: "Your Mac") {
        val s = stats
        if (!ready || s == null) {
            item {
                when {
                    !connected && peers.isEmpty() -> Blank("No Mac yet", "Pair one to see its load and control it from here.", MaterialShapes.Circle) {
                        Button(onClick = { open(Screen.Pair) }, shapes = ButtonDefaults.shapes(), modifier = Modifier.heightIn(min = 56.dp)) { Text("Pair a Mac") }
                    }
                    !connected -> Blank("Looking for your Mac", "It connects by itself when it's nearby and Cosys is open on it.", MaterialShapes.SoftBurst, spinning = true)
                    else -> Blank("Open Vorssaint on your Mac", "It tells Cosys how your Mac is doing, and does what you ask from here.", MaterialShapes.Cookie7Sided)
                }
            }
            return@Page
        }
        item { MacTiles(s) }
        item {
            val scheme = MaterialTheme.colorScheme
            TilePair(Modifier.padding(top = 8.dp)) {
                val a = remember { MutableInteractionSource() }
                val b = remember { MutableInteractionSource() }
                ActionTile(
                    R.drawable.ic_screenshot_monitor, "Screenshot", "Saved to Downloads", container = scheme.tertiaryContainer, content = scheme.onTertiaryContainer,
                    shape = MaterialShapes.Cookie4Sided, interaction = a, onClick = { MacInfo.ask("screenshot") }, modifier = Modifier.swell(a),
                )
                ActionTile(
                    R.drawable.ic_content_paste, "Clipboard history", "Pick a copy", container = scheme.secondaryContainer, content = scheme.onSecondaryContainer,
                    shape = MaterialShapes.Clover4Leaf, interaction = b, onClick = { open(Screen.Clips) }, modifier = Modifier.swell(b),
                )
            }
        }
        awake?.takeIf { it.available }?.let { a -> item { Column(Modifier.padding(top = 8.dp)) { KeepAwake(a) } } }
        sound?.let { v ->
            item { SectionLabel("Sound") }
            item { Card { Sound(v) } }
        }
        displays?.let { d ->
            item { SectionLabel("Brightness") }
            item {
                val list = d.items
                Card {
                    if (list == null) Off("Turn on Brightness in Vorssaint to change it from here.")
                    else if (d.asleep) Off("Your Mac's screen is off.")
                    else if (list.isEmpty()) Off("No display that can be changed.")
                    else Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        list.forEach { x -> Level(x.name, x.level, R.drawable.ic_brightness_6) { MacInfo.ask("brightness", "id" to x.id, "level" to it.toDouble()) } }
                    }
                }
            }
        }
        item { SectionLabel("Busiest apps") }
        item { Busy(busy) { quitting = it } }
        agents?.let { a ->
            item { SectionLabel("AI agents") }
            item {
                val list = a.items
                Card {
                    if (list == null) Off("Turn on AI Agents in Vorssaint's Dynamic Island to see limits and hear when a task finishes.")
                    else if (list.isEmpty()) Off("Nothing used on your Mac yet.")
                    else Column(verticalArrangement = Arrangement.spacedBy(24.dp)) { list.forEach { Agent(it) } }
                }
            }
        }
        downloads?.let { d ->
            item { SectionLabel("Downloads") }
            item {
                val list = d.items
                val ctx = LocalContext.current
                Card {
                    if (list == null) Off("Choose a downloads folder in Vorssaint's Dynamic Island to follow them here.")
                    else if (list.isEmpty()) Off("Nothing downloading.")
                    else Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
                        list.forEach { f ->
                            val state = when { f.done -> "Done"; f.fraction != null -> "${(f.fraction * 100).roundToInt()}%"; f.bytes != null -> Formatter.formatShortFileSize(ctx, f.bytes); else -> "Downloading" }
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Labelled(f.name, state)
                                if (!f.done) {
                                    if (f.fraction != null) LinearWavyProgressIndicator({ f.fraction }, Modifier.fillMaxWidth())
                                    else LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    quitting?.let { p ->
        AlertDialog(
            onDismissRequest = { quitting = null },
            icon = { Icon(painterResource(R.drawable.ic_power_settings_new), contentDescription = null) },
            title = { Text("Quit ${p.name}?") },
            text = { Text("It closes on your Mac. If it has unsaved work, it may ask there first.") },
            confirmButton = { Button(onClick = { MacInfo.ask("quit", "pid" to p.pid, "start" to p.start!!); quitting = null }, shapes = ButtonDefaults.shapes()) { Text("Quit") } },
            dismissButton = { TextButton(onClick = { quitting = null }, shapes = ButtonDefaults.shapes()) { Text("Cancel") } },
        )
    }
}

/** A page with nothing to show yet: why, and what to do about it. */
@Composable
fun Blank(title: String, body: String, shape: RoundedPolygon, spinning: Boolean = false, icon: Int = R.drawable.ic_laptop_mac, action: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        ShapeBadge(shape, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer, icon, size = 176.dp, spinning = spinning)
        Spacer(Modifier.height(32.dp))
        Text(title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        Text(
            body, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 12.dp),
        )
        if (action != null) { Spacer(Modifier.height(28.dp)); action() }
    }
}

/** What was copied on the Mac, loaded only because this was opened; tapping one brings it to this phone. */
@Composable
fun ClipsScreen(onBack: () -> Unit) {
    val link by Hub.link.collectAsStateWithLifecycle()
    val clips by MacInfo.clips.collectAsStateWithLifecycle()
    LaunchedEffect(link.phase, link.transport) { if (link.phase == LinkPhase.Connected) MacInfo.ask("clips") }
    // It can hold anything that was copied: don't keep it once this closes.
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { MacInfo.clips.value = null } }
    WatchMac(link.transport)
    SayMac()
    Page(title = "Clipboard history", subtitle = link.peerName, onBack = onBack) {
        val list = clips
        when {
            link.phase != LinkPhase.Connected -> item { Blank("Your Mac isn't connected", "Its clipboard history shows here once it is.", MaterialShapes.SoftBurst, spinning = true) }
            list == null -> item { Box(Modifier.fillMaxWidth().padding(64.dp), contentAlignment = Alignment.Center) { ContainedLoadingIndicator(Modifier.size(72.dp)) } }
            list.items == null -> item { Blank("Clipboard history is off", "Turn it on in Vorssaint on your Mac to see it here.", MaterialShapes.Clover4Leaf, icon = R.drawable.ic_content_paste) }
            list.items.isEmpty() -> item { Blank("Nothing copied yet", "What you copy on your Mac shows here.", MaterialShapes.Clover4Leaf, icon = R.drawable.ic_content_paste) }
            else -> item {
                Group {
                    list.items.forEachIndexed { i, c ->
                        GroupRow(
                            i, list.items.size,
                            when (c.kind) { "image" -> "Image ${c.text}"; else -> c.text },
                            DateUtils.getRelativeTimeSpanString(c.at, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString() +
                                if (c.kind == "text") "" else " · goes to Downloads",
                            onClick = { MacInfo.ask("clip", "id" to c.id) },
                            leading = {
                                when (c.kind) {
                                    "image" -> RowIcon(R.drawable.ic_image, MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer, MaterialShapes.Cookie4Sided)
                                    "text" -> RowIcon(R.drawable.ic_content_copy, shape = MaterialShapes.Clover4Leaf)
                                    else -> RowIcon(R.drawable.ic_description, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer, MaterialShapes.Slanted)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SayMac() {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { MacInfo.said.collect { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() } }
}

@Composable
private fun Off(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Labelled(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A 0-1 slider that follows the Mac, except while and just after it's moved here: the Mac's answer is a moment late. */
@Composable
private fun Level(label: String, value: Float, icon: Int, small: Boolean = false, onChange: (Float) -> Unit) {
    var here by remember { mutableFloatStateOf(value) }
    var sent by remember { mutableFloatStateOf(value) }
    var touched by remember { mutableLongStateOf(0L) }
    LaunchedEffect(value, touched) {
        val wait = touched + 1_000 - System.currentTimeMillis()
        if (wait > 0) delay(wait)
        here = value
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Labelled(label, "${(here * 100).roundToInt()}%")
        ThickSlider(
            value = here.coerceIn(0f, 1f), label = label, icon = icon, height = if (small) 40.dp else 56.dp,
            onChange = {
                here = it; touched = System.currentTimeMillis()
                if (abs(it - sent) >= 0.03f) { sent = it; onChange(it) }
            },
            onDone = { touched = System.currentTimeMillis(); sent = here; onChange(here) },
        )
    }
}

@Composable
private fun held() = FilledTonalToggleButtonDefaults.colors(
    containerColor = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    checkedContainerColor = MaterialTheme.colorScheme.primary, checkedContentColor = MaterialTheme.colorScheme.onPrimary,
)

/** A wide button that stays pressed in: colored and squarer while on. */
@Composable
private fun RowScope.Hold(label: String, icon: Int, on: Boolean, onChange: (Boolean) -> Unit) {
    val haptics = LocalHapticFeedback.current
    FilledTonalToggleButton(
        checked = on, onCheckedChange = { haptics.performHapticFeedback(if (it) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff); onChange(it) },
        shapes = ToggleButtonDefaults.shapesFor(56.dp), modifier = Modifier.weight(1f).heightIn(min = 56.dp),
        colors = held(),
    ) {
        Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(22.dp))
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Sound(s: MacSound) {
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        if (!s.on) Off("Turn on Volume Mixer in Vorssaint to change the sound from here.")
        s.volume?.let { v ->
            Level(s.outputs.firstOrNull { it.id == s.output }?.name ?: "Volume", v, if (s.muted == true) R.drawable.ic_volume_off else R.drawable.ic_volume_up) { MacInfo.ask("sound", "volume" to it.toDouble()) }
        }
        if (s.outputs.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            s.outputs.forEach { o ->
                FilledTonalToggleButton(o.id == s.output, { if (o.id != s.output) MacInfo.ask("sound", "output" to o.id) }, Modifier.heightIn(min = 48.dp), colors = held()) { Text(o.name) }
            }
        }
        if (s.muted != null || s.micMuted != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            s.muted?.let { m -> Hold(if (m) "Muted" else "Mute", if (m) R.drawable.ic_volume_off else R.drawable.ic_volume_up, m) { MacInfo.ask("sound", "muted" to it) } }
            s.micMuted?.let { m -> Hold(if (m) "Mic is off" else "Mute mic", if (m) R.drawable.ic_mic_off else R.drawable.ic_mic, m) { MacInfo.ask("sound", "micMuted" to it) } }
        }
        // Above 100% is Vorssaint's boost, which stays the Mac's to set.
        s.apps.forEach { a ->
            Level(a.name + if (a.playing) " · playing" else "", a.volume.coerceAtMost(1f), R.drawable.ic_volume_up, small = true) { MacInfo.ask("app_volume", "id" to a.id, "volume" to it.toDouble()) }
        }
    }
}

@Composable
private fun Busy(b: Pair<List<MacProcess>, List<MacProcess>>?, onQuit: (MacProcess) -> Unit) {
    val ctx = LocalContext.current
    var memory by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Choice(listOf("Processor", "Memory"), if (memory) 1 else 0, { memory = it == 1 })
        val rows = b?.let { if (memory) it.second else it.first }
        if (rows == null) Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.size(56.dp)) }
        else Group {
            rows.forEachIndexed { i, p ->
                GroupRow(
                    i, rows.size, p.name, if (memory) Formatter.formatShortFileSize(ctx, p.value.toLong()) else "${p.value.roundToInt()}%",
                    trailing = if (p.start == null) null else { { FilledTonalButton(onClick = { onQuit(p) }, shapes = ButtonDefaults.shapes()) { Text("Quit") } } },
                )
            }
        }
    }
}

@Composable
private fun Agent(a: MacAgent) {
    val busy = a.working.isNotEmpty()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            ShapeBadge(
                if (busy) MaterialShapes.SoftBurst else MaterialShapes.Cookie6Sided, if (busy) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer,
                if (busy) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer, R.drawable.ic_smart_toy, size = 48.dp, spinning = busy,
            )
            Column {
                Text(a.name, style = MaterialTheme.typography.titleMedium)
                Off(if (!busy) "Idle" else "Working" + a.working.filter { it.isNotBlank() }.distinct().joinToString(", ").let { if (it.isEmpty()) "" else " on $it" })
            }
        }
        a.limits.forEach { l ->
            val name = when (l.kind) { "session" -> "Session"; "weekly" -> "This week"; else -> "Limit" } + (l.scope?.let { " ($it)" } ?: "")
            val resets = l.resets?.takeIf { it > System.currentTimeMillis() }?.let { ", resets " + DateUtils.getRelativeTimeSpanString(it, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString().replaceFirstChar(Char::lowercase) } ?: ""
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Off("$name: ${(l.used * 100).roundToInt()}% used$resets")
                LinearWavyProgressIndicator(
                    { l.used }, Modifier.fillMaxWidth(), if (l.used >= 0.9f) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    amplitude = { if (busy) 1f else 0f },
                )
            }
        }
    }
}
