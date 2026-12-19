package app.cosys.ui

import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.cosys.R
import app.cosys.core.Store
import app.cosys.feature.NotificationMirror
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private class AppInfo(val pkg: String, val label: String, val icon: ImageBitmap)

@Composable
fun NotificationsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val store = Store.get(ctx)
    val setup = rememberSetup()
    val allowed by store.allowedApps.collectAsStateWithLifecycle()
    val whileUsing by store.mirrorWhileUsing.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableIntStateOf(0) }   // 0 all, 1 on, 2 off

    val apps by produceState<List<AppInfo>?>(null) {
        value = withContext(Dispatchers.IO) {
            val pm = ctx.packageManager
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .map { it.activityInfo.packageName }.distinct().filter { it != ctx.packageName }
                .map { pkg ->
                    val info = pm.getApplicationInfo(pkg, 0)
                    AppInfo(pkg, pm.getApplicationLabel(info).toString(), pm.getApplicationIcon(info).toBitmap(96, 96).asImageBitmap())
                }
                .sortedBy { it.label.lowercase() }
        }
    }
    // First visit: preselect messaging and call apps that are installed.
    LaunchedEffect(apps) {
        val list = apps ?: return@LaunchedEffect
        if (store.allowedApps.value == null) store.setAllowed(list.map { it.pkg }.filter { it in NotificationMirror.SUGGESTED }.toSet())
    }
    // Keep the order stable while toggling; it's recomputed when the screen opens.
    val initialAllowed = remember(apps) { store.allowedApps.value.orEmpty() }

    Page(title = "Notifications", onBack = onBack) {
        if (!setup.listener) item {
            Card(color = MaterialTheme.colorScheme.errorContainer) {
                Text("Cosys can't see notifications yet", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onErrorContainer)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Turn on notification access. If the switch is greyed out, open App info for Cosys, tap ⋮ and choose Allow restricted settings first.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer,
                )
                Spacer(Modifier.height(12.dp))
                FilledTonalButton(onClick = { ctx.startActivity(Setup.listenerSettings(ctx)) }, shapes = ButtonDefaults.shapes()) { Text("Open settings") }
            }
            Spacer(Modifier.height(12.dp))
        }
        item {
            Group {
                GroupRow(
                    0, 2, "While using this phone",
                    if (whileUsing) "Mirrored even when you're looking at your phone" else "Paused while your phone is unlocked and on",
                    onClick = { store.setMirrorWhileUsing(!whileUsing) },
                    trailing = { Switch(checked = whileUsing, onCheckedChange = store::setMirrorWhileUsing) },
                )
                GroupRow(
                    1, 2, "Kept quiet",
                    "Silent, ongoing, progress and repeated notifications are never sent. Dismissing on one device clears the other.",
                    leading = { RowIcon(R.drawable.ic_do_not_disturb_on) },
                )
            }
        }
        item {
            SectionLabel("Apps")
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                placeholder = { Text("Search apps") },
                leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null) },
                shape = RoundedCornerShape(28.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                    unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                ),
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            )
            Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                listOf("All", "On", "Off").forEachIndexed { i, label ->
                    FilterChip(selected = filter == i, onClick = { filter = i }, label = { Text(label) })
                }
            }
        }
        val list = apps
        if (list == null) {
            item { LoadingIndicator(Modifier.padding(32.dp).size(48.dp)) }
        } else {
            val on = allowed.orEmpty()
            val shown = list.filter { query.isBlank() || it.label.contains(query, ignoreCase = true) }
                .filter { when (filter) { 1 -> it.pkg in on; 2 -> it.pkg !in on; else -> true } }
                .sortedByDescending { it.pkg in initialAllowed }
            // Applies to what's listed, so search or a filter narrows it down first.
            item {
                Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val scope = if (query.isBlank() && filter == 0) "all" else "${shown.size} shown"
                    OutlinedButton(
                        onClick = { store.setAllowed(on + shown.map { it.pkg }) }, enabled = shown.any { it.pkg !in on },
                        shapes = ButtonDefaults.shapes(), modifier = Modifier.weight(1f),
                    ) { Text("Turn on $scope") }
                    OutlinedButton(
                        onClick = { store.setAllowed(on - shown.map { it.pkg }.toSet()) }, enabled = shown.any { it.pkg in on },
                        shapes = ButtonDefaults.shapes(), modifier = Modifier.weight(1f),
                    ) { Text("Turn off $scope") }
                }
            }
            if (shown.isEmpty()) item {
                Text(
                    if (filter == 1) "No apps are mirrored yet" else "No apps match",
                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(24.dp),
                )
            }
            itemsIndexed(shown, key = { _, a -> a.pkg }) { i, app ->
                val on = app.pkg in allowed.orEmpty()
                Spacer(Modifier.height(if (i == 0) 0.dp else androidx.compose.material3.ListItemDefaults.SegmentedGap))
                GroupRow(
                    i, shown.size, app.label,
                    onClick = { store.setAppAllowed(app.pkg, !on) },
                    leading = { Image(app.icon, contentDescription = null, modifier = Modifier.size(40.dp)) },
                    trailing = { Switch(checked = on, onCheckedChange = { store.setAppAllowed(app.pkg, it) }) },
                )
            }
        }
    }
}
