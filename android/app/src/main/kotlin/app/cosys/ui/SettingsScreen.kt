package app.cosys.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.cosys.R
import app.cosys.core.Store
import app.cosys.feature.Calls
import app.cosys.feature.Messages
import app.cosys.service.CosysService

/** What Cosys shares with the Mac, and which Macs. */
@Composable
fun SettingsScreen(open: (Screen) -> Unit) {
    val ctx = LocalContext.current
    val store = Store.get(ctx)
    val scheme = MaterialTheme.colorScheme
    val peers by store.peers.collectAsStateWithLifecycle()
    val allowed by store.allowedApps.collectAsStateWithLifecycle()
    val hotspot by store.hotspot.collectAsStateWithLifecycle()
    val setup = rememberSetup()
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

    Page(title = "Settings") {
        if (!setup.complete) {
            item { SetupGroup(setup) }
            item { SectionLabel("On your Mac") }
        }
        item {
            val apps = allowed.orEmpty()
            Group {
                GroupRow(
                    0, 4, "Notifications",
                    when { !setup.listener -> "Needs notification access"; apps.isEmpty() -> "No apps chosen"; else -> "${apps.size} app${if (apps.size == 1) "" else "s"} mirrored" },
                    onClick = { open(Screen.Notifications) },
                    leading = { RowIcon(R.drawable.ic_notifications, scheme.primaryContainer, scheme.onPrimaryContainer, MaterialShapes.Cookie6Sided) },
                    trailing = { Chevron() },
                )
                GroupRow(
                    1, 4, "Messages", "Read and send texts from your Mac",
                    onClick = { if (!smsAllowed) askSms.launch(Messages.PERMISSIONS) },
                    leading = { RowIcon(R.drawable.ic_sms, scheme.secondaryContainer, scheme.onSecondaryContainer, MaterialShapes.Cookie4Sided) },
                    trailing = { Allowed(smsAllowed) { askSms.launch(Messages.PERMISSIONS) } },
                )
                GroupRow(
                    2, 4, "Calls", "Recents, contacts and dialing, when both use the same Bluetooth headset",
                    onClick = { if (!callsAllowed) askCalls.launch(Calls.PERMISSIONS) },
                    leading = { RowIcon(R.drawable.ic_ring_volume, scheme.tertiaryContainer, scheme.onTertiaryContainer, MaterialShapes.Sunny) },
                    trailing = { Allowed(callsAllowed) { askCalls.launch(Calls.PERMISSIONS) } },
                )
                GroupRow(
                    3, 4, "Hotspot", if (hotspot.first.isBlank()) "Set up one-click hotspot" else hotspot.first,
                    onClick = { open(Screen.Hotspot) },
                    leading = { RowIcon(R.drawable.ic_wifi_tethering, scheme.primaryContainer, scheme.onPrimaryContainer, MaterialShapes.Clover4Leaf) },
                    trailing = { Chevron() },
                )
            }
        }
        item { SectionLabel("Paired Macs") }
        item {
            Group {
                GroupRow(
                    0, 1, when (peers.size) { 0 -> "None yet"; 1 -> peers[0].name; else -> "${peers.size} Macs" }, "Add or forget a Mac",
                    onClick = { open(Screen.Macs) },
                    leading = { RowIcon(R.drawable.ic_laptop_mac, scheme.secondaryContainer, scheme.onSecondaryContainer, MaterialShapes.Cookie9Sided) },
                    trailing = { Chevron() },
                )
            }
        }
        item {
            Text(
                "Your clipboard is never synced on its own. Send it from Home, the Quick Settings tile, the share sheet, or Send to Mac when you select text.",
                style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp, vertical = 24.dp),
            )
        }
    }
}

@Composable
fun Chevron() = Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Allowed(yes: Boolean, ask: () -> Unit) {
    if (yes) RowIcon(R.drawable.ic_check, MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.onPrimary, MaterialShapes.Cookie12Sided, "On", 28.dp)
    else FilledTonalButton(onClick = ask, shapes = ButtonDefaults.shapes()) { Text("Allow") }
}
