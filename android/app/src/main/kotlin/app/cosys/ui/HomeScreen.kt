package app.cosys.ui

import android.Manifest
import android.content.ClipboardManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.cosys.R
import app.cosys.core.Hub
import app.cosys.core.LinkPhase
import app.cosys.core.Store
import app.cosys.feature.Calls
import app.cosys.feature.Messages
import app.cosys.feature.HotspotTrigger
import app.cosys.service.CosysService

@Composable
fun HomeScreen(open: (Screen) -> Unit) {
    val ctx = LocalContext.current
    val store = Store.get(ctx)
    val link by Hub.link.collectAsStateWithLifecycle()
    val status by Hub.status.collectAsStateWithLifecycle()
    val peers by store.peers.collectAsStateWithLifecycle()
    val allowed by store.allowedApps.collectAsStateWithLifecycle()
    val hotspotCreds by store.hotspot.collectAsStateWithLifecycle()
    val setup = rememberSetup()
    val connected = link.phase == LinkPhase.Connected

    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val askNearby = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        CosysService.start(ctx, CosysService.ACTION_REFRESH)
    }
    val askPhone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        CosysService.start(ctx, CosysService.ACTION_REFRESH)
    }
    var callsAllowed by rememberSaveable { mutableStateOf(Calls.granted(ctx)) }
    val askCalls = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        callsAllowed = Calls.granted(ctx)
        CosysService.start(ctx, CosysService.ACTION_REFRESH)
    }
    var smsAllowed by rememberSaveable { mutableStateOf(Messages.granted(ctx)) }
    val askSms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        smsAllowed = Messages.granted(ctx)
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

    Page(title = "Cosys", subtitle = if (connected) "Linked with ${link.peerName}" else null) {
        item { LinkHero(connected, link.peerName, link.transport, hasPeers = peers.isNotEmpty(), onPair = { open(Screen.Pair) }) }

        item {
            Row(
                Modifier.fillMaxWidth().padding(top = 12.dp).height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ActionTile(
                    icon = R.drawable.ic_content_copy, label = "Send clipboard",
                    state = if (connected) "To ${link.peerName}" else "Mac not connected",
                    active = false, enabled = connected,
                    onClick = {
                        val text = ctx.getSystemService(ClipboardManager::class.java).primaryClip
                            ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()
                        Toast.makeText(ctx, Hub.sendClip(text), Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
                val on = status.hotspot == "on" || status.hotspot == "enabling"
                ActionTile(
                    icon = if (on) R.drawable.ic_wifi_tethering else R.drawable.ic_wifi_tethering_off, label = "Hotspot",
                    state = when (status.hotspot) {
                        "on" -> "On"; "enabling" -> "Turning on…"; "disabling" -> "Turning off…"; "failed" -> "Couldn't start"; else -> "Off"
                    },
                    // Not while it's switching: a tap then could send the opposite command.
                    active = on, enabled = status.hotspot != "enabling" && status.hotspot != "disabling",
                    onClick = {
                        if (!HotspotTrigger.fire(ctx, on = !on)) Toast.makeText(ctx, "Wait a moment…", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            }
        }

        if (!setup.complete) {
            item { SectionLabel("Finish setting up") }
            item {
                val rows = buildList {
                    if (!setup.notifications) add(SetupRow(R.drawable.ic_notifications, "Notifications", "Keeps Cosys running and lets it switch your hotspot") { askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) })
                    if (!setup.nearby) add(SetupRow(R.drawable.ic_bluetooth, "Nearby devices", "Needed to pair, and lets your Mac reach this phone over Bluetooth and Wi-Fi") {
                        askNearby.launch(Setup.NEARBY)
                    })
                    if (!setup.listener) add(SetupRow(R.drawable.ic_notifications_active, "Notification access", "To mirror apps you choose. Greyed out? App info › ⋮ › Allow restricted settings") {
                        ctx.startActivity(Setup.listenerSettings(ctx))
                    })
                    if (!setup.sims) add(SetupRow(R.drawable.ic_signal_cellular_alt, "Both SIM cards", "Shows each SIM's network (5G, LTE…) and signal on your Mac") {
                        askPhone.launch(Manifest.permission.READ_PHONE_STATE)
                    })
                    if (!setup.battery) add(SetupRow(R.drawable.ic_bolt, "Run in background", "So One UI doesn't put Cosys to sleep") { ctx.startActivity(Setup.batterySettings(ctx)) })
                }
                Group {
                    rows.forEachIndexed { i, r ->
                        GroupRow(
                            i, rows.size, r.title, r.body, onClick = r.action,
                            leading = { RowIcon(r.icon, MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer) },
                            trailing = { FilledTonalButton(onClick = r.action, shapes = ButtonDefaults.shapes()) { Text("Allow") } },
                        )
                    }
                }
            }
        }

        item { SectionLabel("Features") }
        item {
            val apps = allowed.orEmpty()
            Group {
                GroupRow(
                    0, 5, "Notifications",
                    when { !setup.listener -> "Needs notification access"; apps.isEmpty() -> "No apps chosen"; else -> "${apps.size} app${if (apps.size == 1) "" else "s"} mirrored to your Mac" },
                    onClick = { open(Screen.Notifications) },
                    leading = { RowIcon(R.drawable.ic_notifications, shape = MaterialShapes.Cookie6Sided) },
                    trailing = { Chevron() },
                )
                GroupRow(
                    1, 5, "Hotspot",
                    if (hotspotCreds.first.isBlank()) "Set up one-click hotspot" else hotspotCreds.first,
                    onClick = { open(Screen.Hotspot) },
                    leading = { RowIcon(R.drawable.ic_wifi_tethering, shape = MaterialShapes.Clover4Leaf) },
                    trailing = { Chevron() },
                )
                GroupRow(
                    2, 5, "Calls from your Mac",
                    if (callsAllowed) "Recents, contacts and dialing, when both use the same headset" else "Call from your Mac through a shared Bluetooth headset",
                    onClick = { if (!callsAllowed) askCalls.launch(Calls.PERMISSIONS) },
                    leading = { RowIcon(R.drawable.ic_ring_volume, shape = MaterialShapes.Sunny) },
                    trailing = {
                        if (!callsAllowed) FilledTonalButton(onClick = { askCalls.launch(Calls.PERMISSIONS) }, shapes = ButtonDefaults.shapes()) { Text("Allow") }
                        else Icon(painterResource(R.drawable.ic_check), contentDescription = "On", tint = MaterialTheme.colorScheme.primary)
                    },
                )
                GroupRow(
                    3, 5, "Messages on your Mac",
                    if (smsAllowed) "Read and send texts from your Mac" else "Read and send SMS from your Mac",
                    onClick = { if (!smsAllowed) askSms.launch(Messages.PERMISSIONS) },
                    leading = { RowIcon(R.drawable.ic_sms, shape = MaterialShapes.Cookie4Sided) },
                    trailing = {
                        if (!smsAllowed) FilledTonalButton(onClick = { askSms.launch(Messages.PERMISSIONS) }, shapes = ButtonDefaults.shapes()) { Text("Allow") }
                        else Icon(painterResource(R.drawable.ic_check), contentDescription = "On", tint = MaterialTheme.colorScheme.primary)
                    },
                )
                GroupRow(
                    4, 5, "Paired Macs",
                    when (peers.size) { 0 -> "None yet"; 1 -> peers[0].name; else -> "${peers.size} Macs" },
                    onClick = { open(Screen.Macs) },
                    leading = { RowIcon(R.drawable.ic_laptop_mac, shape = MaterialShapes.Pill) },
                    trailing = { Chevron() },
                )
            }
        }
        item {
            Text(
                "Clipboard is never synced on its own. Send it from here, the Quick Settings tile, the share sheet or Send to Mac when you select text.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 20.dp),
            )
        }
    }
}

private class SetupRow(val icon: Int, val title: String, val body: String, val action: () -> Unit)

@Composable
fun Chevron() = Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun LinkHero(connected: Boolean, peer: String?, transport: String?, hasPeers: Boolean, onPair: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val container by animateColorAsState(if (connected) scheme.primaryContainer else scheme.surfaceContainerHigh, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "hero")
    val onContainer = if (connected) scheme.onPrimaryContainer else scheme.onSurface
    Surface(shape = RoundedCornerShape(36.dp), color = container, contentColor = onContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(24.dp)) {
            MorphBadge(
                from = MaterialShapes.SoftBurst, to = MaterialShapes.Cookie9Sided, atEnd = connected, spinning = !connected,
                container = if (connected) scheme.primary else scheme.secondaryContainer,
                content = if (connected) scheme.onPrimary else scheme.onSecondaryContainer,
                icon = R.drawable.ic_laptop_mac,
            )
            Spacer(Modifier.height(20.dp))
            Text(
                when { connected -> peer ?: "Your Mac"; hasPeers -> "Looking for your Mac"; else -> "Pair your Mac" },
                style = MaterialTheme.typography.headlineMedium,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                when {
                    connected -> "Connected over ${transport ?: "Wi-Fi"}"
                    hasPeers -> "It connects by itself when your Mac is nearby and Cosys is open on it."
                    else -> "Both screens will show a code to confirm."
                },
                style = MaterialTheme.typography.bodyLarge, color = onContainer.copy(alpha = 0.8f),
            )
            AnimatedVisibility(!connected && !hasPeers) {
                Button(onClick = onPair, shapes = ButtonDefaults.shapes(), modifier = Modifier.padding(top = 16.dp)) { Text("Pair a Mac") }
            }
            AnimatedVisibility(connected) {
                Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill(if (transport == "Bluetooth") R.drawable.ic_bluetooth else R.drawable.ic_wifi, transport ?: "Wi-Fi")
                    Pill(R.drawable.ic_lock, "End-to-end encrypted")
                }
            }
        }
    }
}

@Composable
private fun Pill(icon: Int, text: String) {
    Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(text, style = MaterialTheme.typography.labelLarge)
        }
    }
}
