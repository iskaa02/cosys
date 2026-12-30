package app.cosys.ui

import android.Manifest
import android.content.ClipboardManager
import android.content.Intent
import android.text.format.DateFormat
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.cosys.R
import app.cosys.core.Hub
import app.cosys.core.LinkPhase
import app.cosys.core.MacInfo
import app.cosys.core.Store
import app.cosys.feature.ClipSendActivity
import app.cosys.feature.HotspotTrigger
import app.cosys.service.CosysService
import kotlinx.coroutines.delay
import java.util.Date
import kotlin.math.roundToInt

@Composable
fun HomeScreen(open: (Screen) -> Unit) {
    val ctx = LocalContext.current
    val store = Store.get(ctx)
    val link by Hub.link.collectAsStateWithLifecycle()
    val status by Hub.status.collectAsStateWithLifecycle()
    val peers by store.peers.collectAsStateWithLifecycle()
    val stats by MacInfo.stats.collectAsStateWithLifecycle()
    val awake by MacInfo.awake.collectAsStateWithLifecycle()
    val agents by MacInfo.agents.collectAsStateWithLifecycle()
    val downloads by MacInfo.downloads.collectAsStateWithLifecycle()
    val setup = rememberSetup()
    val connected = link.phase == LinkPhase.Connected
    if (connected) WatchMac(link.transport)

    val askNearby = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        CosysService.start(ctx, CosysService.ACTION_REFRESH)
    }
    // Before the first pairing, ask right away: without Nearby devices the Mac can't find the phone over Bluetooth,
    // which is the only way when they aren't on the same Wi-Fi.
    var askedOnce by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!askedOnce && peers.isEmpty() && (!setup.nearby || !setup.notifications)) {
            askedOnce = true
            askNearby.launch(Setup.NEARBY + Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        // The same way as from the share sheet, which asks when it's too big for Bluetooth.
        if (uris.isNotEmpty()) ctx.startActivity(
            Intent(ctx, ClipSendActivity::class.java).setAction(Intent.ACTION_SEND_MULTIPLE)
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
        )
    }
    // Counts what was sent, for the tile's word and the line's rush.
    var sent by remember { mutableIntStateOf(0) }
    var justSent by remember { mutableStateOf(false) }
    LaunchedEffect(sent) { if (sent > 0) { justSent = true; delay(2_200); justSent = false } }

    PageList(top = 0.dp) {
        item {
            Text(
                "Cosys", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.statusBarsPadding().padding(start = 8.dp, top = 16.dp, bottom = 16.dp).semantics { heading() },
            )
        }
        item {
            LinkHero(connected, link.peerName, link.transport, stats?.battery, stats?.charging == true, peers.isNotEmpty(), rush = justSent, onPair = { open(Screen.Pair) })
        }
        item {
            val scheme = MaterialTheme.colorScheme
            Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TilePair {
                    val a = remember { MutableInteractionSource() }
                    val b = remember { MutableInteractionSource() }
                    ActionTile(
                        if (justSent) R.drawable.ic_check else R.drawable.ic_content_paste, "Send clipboard",
                        when { justSent -> "Sent"; connected -> "Copied text goes to your Mac"; else -> "Mac not connected" },
                        enabled = connected, container = scheme.tertiaryContainer, content = scheme.onTertiaryContainer,
                        shape = if (justSent) MaterialShapes.Sunny else MaterialShapes.Clover4Leaf, interaction = a,
                        onClick = {
                            val text = ctx.getSystemService(ClipboardManager::class.java).primaryClip
                                ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()
                            val said = Hub.sendClip(text)
                            if (said.startsWith("Sent")) sent++ else Toast.makeText(ctx, said, Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.swell(a).semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    ActionTile(
                        R.drawable.ic_send, "Send files", if (connected) "Photos, videos, anything" else "Mac not connected",
                        enabled = connected, container = scheme.secondaryContainer, content = scheme.onSecondaryContainer,
                        shape = MaterialShapes.Slanted, interaction = b, onClick = { pickFiles.launch(arrayOf("*/*")) }, modifier = Modifier.swell(b),
                    )
                }
                TilePair {
                    val a = remember { MutableInteractionSource() }
                    val b = remember { MutableInteractionSource() }
                    val on = status.hotspot == "on" || status.hotspot == "enabling"
                    // Not while it's switching: a tap then could send the opposite command.
                    val switching = status.hotspot == "enabling" || status.hotspot == "disabling"
                    ActionTile(
                        if (on) R.drawable.ic_wifi_tethering else R.drawable.ic_wifi_tethering_off, "Hotspot", hotspotState(status.hotspot),
                        active = on, enabled = !switching, busy = switching, toggle = true, shape = MaterialShapes.Circle, interaction = a,
                        onClick = { if (!HotspotTrigger.fire(ctx, on = !on)) Toast.makeText(ctx, "Wait a moment…", Toast.LENGTH_SHORT).show() },
                        modifier = Modifier.swell(a),
                    )
                    awake?.takeIf { connected && it.available }?.let { w ->
                        ActionTile(
                            R.drawable.ic_coffee, "Keep Mac awake",
                            when {
                                w.on && w.until != null -> "Until ${DateFormat.getTimeFormat(ctx).format(Date(w.until))}"
                                w.on -> "Until you turn it off"
                                else -> "Off"
                            },
                            active = w.on, toggle = true, shape = MaterialShapes.Circle, interaction = b,
                            onClick = { MacInfo.setAwake(!w.on) }, modifier = Modifier.swell(b),
                        )
                    }
                }
            }
        }

        val working = agents?.items.orEmpty().filter { it.working.isNotEmpty() }
        val loading = downloads?.items.orEmpty().filter { !it.done }
        if (connected && (working.isNotEmpty() || loading.isNotEmpty())) {
            item { SectionLabel("Right now on your Mac") }
            item {
                Card {
                    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
                        working.forEach { a ->
                            val on = a.working.filter { it.isNotBlank() }.distinct().joinToString(", ")
                            NowRow(R.drawable.ic_smart_toy, "${a.name} is working", on, null)
                        }
                        loading.take(3).forEach { d -> NowRow(R.drawable.ic_download, d.name, d.fraction?.let { "${(it * 100).roundToInt()}%" }.orEmpty(), d.fraction) }
                    }
                }
            }
        }

        if (!setup.complete) {
            item { SectionLabel("Finish setting up") }
            item { SetupGroup(setup) }
        }
    }
}

fun hotspotState(s: String) = when (s) {
    "on" -> "On"; "enabling" -> "Turning on…"; "disabling" -> "Turning off…"; "failed" -> "Couldn't start"; else -> "Off"
}

/** Something under way: its line waves for as long as it does. [fraction] null: nobody knows how far. */
@Composable
private fun NowRow(icon: Int, title: String, detail: String, fraction: Float?) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        RowIcon(icon, shape = MaterialShapes.Cookie6Sided)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End, modifier = Modifier.weight(0.8f))
            }
            if (fraction == null) LinearWavyProgressIndicator(Modifier.fillMaxWidth().clearAndSetSemantics {})
            else LinearWavyProgressIndicator({ fraction }, Modifier.fillMaxWidth().clearAndSetSemantics {})
        }
    }
}

private class SetupRow(val icon: Int, val title: String, val body: String, val action: () -> Unit)

/** What the phone still has to allow. */
@Composable
fun SetupGroup(setup: Setup) {
    val ctx = LocalContext.current
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { CosysService.start(ctx, CosysService.ACTION_REFRESH) }
    val rows = buildList {
        if (!setup.notifications) add(SetupRow(R.drawable.ic_notifications, "Notifications", "Keeps Cosys running and lets it switch your hotspot") { askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) })
        if (!setup.nearby) add(SetupRow(R.drawable.ic_bluetooth, "Nearby devices", "Needed to pair, and lets your Mac reach this phone over Bluetooth and Wi-Fi") { ask.launch(Setup.NEARBY) })
        if (!setup.listener) add(SetupRow(R.drawable.ic_notifications_active, "Notification access", "To mirror apps you choose. Greyed out? App info › ⋮ › Allow restricted settings") { ctx.startActivity(Setup.listenerSettings(ctx)) })
        if (!setup.sims) add(SetupRow(R.drawable.ic_signal_cellular_alt, "Both SIM cards", "Shows each SIM's network (5G, LTE…) and signal on your Mac") { ask.launch(arrayOf(Manifest.permission.READ_PHONE_STATE)) })
        if (!setup.battery) add(SetupRow(R.drawable.ic_bolt, "Run in background", "So One UI doesn't put Cosys to sleep") { ctx.startActivity(Setup.batterySettings(ctx)) })
    }
    Group {
        rows.forEachIndexed { i, r ->
            GroupRow(
                i, rows.size, r.title, r.body, onClick = r.action,
                leading = { RowIcon(r.icon, MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer, MaterialShapes.Cookie7Sided) },
                trailing = { FilledTonalButton(onClick = r.action, shapes = ButtonDefaults.shapes()) { Text("Allow") } },
            )
        }
    }
}

/** What the Mac's badge turns into when it's tapped. */
private val Toys = listOf(
    MaterialShapes.Cookie9Sided, MaterialShapes.Flower, MaterialShapes.Sunny, MaterialShapes.Clover8Leaf, MaterialShapes.PuffyDiamond,
    MaterialShapes.Ghostish, MaterialShapes.Gem, MaterialShapes.Heart, MaterialShapes.Cookie12Sided,
)

/** This phone and the Mac, and the line between them: it waves while they're linked, and rushes when something is sent. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LinkHero(
    connected: Boolean, peer: String?, transport: String?, battery: Int?, charging: Boolean, hasPeers: Boolean, rush: Boolean, onPair: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val haptics = LocalHapticFeedback.current
    val container by animateColorAsState(if (connected) scheme.primaryContainer else scheme.surfaceContainerHigh, motion.defaultEffectsSpec(), label = "hero")
    val ink = if (connected) scheme.onPrimaryContainer else scheme.onSurface
    var toy by remember { mutableIntStateOf(0) }
    Surface(shape = RoundedCornerShape(44.dp), color = container, contentColor = ink, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ShapeBadge(
                    MaterialShapes.Cookie4Sided, if (connected) scheme.tertiary else scheme.tertiaryContainer,
                    if (connected) scheme.onTertiary else scheme.onTertiaryContainer, R.drawable.ic_smartphone, size = 84.dp,
                )
                LinkLine(connected, searching = hasPeers && !connected, rush)
                ShapeBadge(
                    when { connected -> Toys[toy % Toys.size]; hasPeers -> MaterialShapes.SoftBurst; else -> MaterialShapes.Circle },
                    if (connected) scheme.primary else scheme.secondaryContainer, if (connected) scheme.onPrimary else scheme.onSecondaryContainer,
                    R.drawable.ic_laptop_mac, size = 104.dp, spinning = !connected && hasPeers,
                    onTap = { if (connected) { toy++; haptics.performHapticFeedback(HapticFeedbackType.ContextClick) } },
                )
            }
            Spacer(Modifier.height(24.dp))
            AnimatedContent(when { connected -> peer ?: "Your Mac"; hasPeers -> "Looking for your Mac"; else -> "Pair your Mac" }, label = "name") {
                Text(it, style = MaterialTheme.typography.displaySmall, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
            }
            if (!connected) Text(
                if (hasPeers) "It connects by itself when your Mac is nearby and Cosys is open on it." else "Both screens will show a code to confirm.",
                style = MaterialTheme.typography.bodyLarge, color = ink.copy(alpha = 0.8f), modifier = Modifier.padding(top = 8.dp),
            )
            AnimatedVisibility(!connected && !hasPeers) {
                Button(
                    onClick = onPair, shapes = ButtonDefaults.shapes(), modifier = Modifier.padding(top = 20.dp).fillMaxWidth().heightIn(min = 64.dp),
                ) { Text("Pair a Mac", style = MaterialTheme.typography.titleLarge) }
            }
            AnimatedVisibility(connected) {
                FlowRow(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill(if (transport == "Bluetooth") R.drawable.ic_bluetooth else R.drawable.ic_wifi, transport ?: "Wi-Fi")
                    battery?.let { Pill(if (charging) R.drawable.ic_battery_charging_full else R.drawable.ic_battery_full, "$it%") }
                    Pill(R.drawable.ic_lock, "Encrypted")
                }
            }
        }
    }
}

@Composable
private fun RowScope.LinkLine(connected: Boolean, searching: Boolean, rush: Boolean) {
    val stroke = with(LocalDensity.current) { Stroke(6.dp.toPx(), cap = StrokeCap.Round) }
    val swing by animateFloatAsState(if (!connected) 0f else if (rush) 1f else 0.6f, MaterialTheme.motionScheme.slowEffectsSpec(), label = "swing")
    val modifier = Modifier.weight(1f).padding(horizontal = 6.dp).height(24.dp).clearAndSetSemantics {}
    val color = MaterialTheme.colorScheme.primary
    if (searching) LinearWavyProgressIndicator(modifier, color, color.copy(alpha = 0.16f), stroke, stroke)
    else LinearWavyProgressIndicator(
        { if (connected) 1f else 0f }, modifier, color, MaterialTheme.colorScheme.outlineVariant, stroke, stroke,
        stopSize = 0.dp, amplitude = { swing }, wavelength = 32.dp, waveSpeed = if (rush) 120.dp else 20.dp,
    )
}

@Composable
private fun Pill(icon: Int, text: String) {
    Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(text, style = MaterialTheme.typography.labelLarge)
        }
    }
}
