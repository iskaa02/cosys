package app.cosys.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.cosys.R
import app.cosys.core.Hub
import app.cosys.core.Store
import app.cosys.feature.HotspotTrigger

@Composable
fun HotspotScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val store = Store.get(ctx)
    val saved by store.hotspot.collectAsStateWithLifecycle()
    val status by Hub.status.collectAsStateWithLifecycle()
    var ssid by rememberSaveable { mutableStateOf(saved.first) }
    var pass by rememberSaveable { mutableStateOf(saved.second) }
    var show by rememberSaveable { mutableStateOf(false) }
    val on = status.hotspot == "on" || status.hotspot == "enabling"
    val routines = ctx.packageManager.getLaunchIntentForPackage("com.samsung.android.app.routines")

    Page(title = "Hotspot", onBack = onBack) {
        item {
            val scheme = MaterialTheme.colorScheme
            Card(color = if (on) scheme.primaryContainer else scheme.surfaceContainer) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MorphBadge(
                        MaterialShapes.Circle, MaterialShapes.Clover8Leaf, atEnd = on, spinning = status.hotspot == "enabling",
                        container = if (on) scheme.primary else scheme.secondaryContainer,
                        content = if (on) scheme.onPrimary else scheme.onSecondaryContainer,
                        icon = if (on) R.drawable.ic_wifi_tethering else R.drawable.ic_wifi_tethering_off, size = 64.dp,
                    )
                    Column(Modifier.padding(start = 16.dp).weight(1f)) {
                        Text(
                            when (status.hotspot) { "on" -> "Hotspot is on"; "enabling" -> "Turning on…"; "disabling" -> "Turning off…"; "failed" -> "Couldn't start"; else -> "Hotspot is off" },
                            style = MaterialTheme.typography.titleLarge,
                        )
                        Text(
                            "Your Mac turns it on and joins with one click.",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                val switching = status.hotspot == "enabling" || status.hotspot == "disabling"
                if (on) FilledTonalButton(
                    onClick = { HotspotTrigger.fire(ctx, false) }, shapes = ButtonDefaults.shapes(), enabled = !switching,
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                ) { Text("Turn off") }
                else Button(
                    onClick = { HotspotTrigger.fire(ctx, true) }, shapes = ButtonDefaults.shapes(), enabled = !switching,
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                ) { Text("Turn on") }
            }
        }

        item { SectionLabel("Network your Mac joins") }
        item {
            Card {
                Text(
                    "Android doesn't let apps read hotspot settings, so enter them once. They're sent to your Mac only over the encrypted link.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
                OutlinedTextField(
                    ssid, { ssid = it }, label = { Text("Network name") }, singleLine = true,
                    shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    pass, { pass = it }, label = { Text("Password") }, singleLine = true,
                    shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth(),
                    visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        IconButton(onClick = { show = !show }) {
                            Icon(painterResource(if (show) R.drawable.ic_visibility_off else R.drawable.ic_visibility), contentDescription = if (show) "Hide password" else "Show password")
                        }
                    },
                )
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = { store.setHotspot(ssid.trim(), pass); Toast.makeText(ctx, "Saved", Toast.LENGTH_SHORT).show() },
                    enabled = ssid.isNotBlank() && (ssid.trim() != saved.first || pass != saved.second),
                    shapes = ButtonDefaults.shapes(), modifier = Modifier.align(Alignment.End),
                ) { Text("Save") }
            }
        }

        item { SectionLabel("Routine on this phone") }
        item {
            Card {
                Text(
                    "Android doesn't let apps switch the hotspot. A Modes and Routines routine does it when Cosys shows a short notification.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
                Step(1, "Open Modes and Routines › Routines › +")
                Step(2, "If: Notification received › Cosys, with the keyword") { Keyword(HotspotTrigger.KEYWORD_ON) }
                Step(3, "Then: Mobile Hotspot › On")
                Step(4, "Make a second routine with this keyword and Mobile Hotspot › Off") { Keyword(HotspotTrigger.KEYWORD_OFF) }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (routines != null) FilledTonalButton(onClick = { ctx.startActivity(routines) }, shapes = ButtonDefaults.shapes()) {
                        Icon(painterResource(R.drawable.ic_open_in_new), contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(8.dp))
                        Text("Modes and Routines")
                    }
                    OutlinedButton(onClick = { HotspotTrigger.fire(ctx, true) }, shapes = ButtonDefaults.shapes()) { Text("Test") }
                }
            }
        }
    }
}

@Composable
private fun Step(n: Int, text: String, extra: (@Composable () -> Unit)? = null) {
    Row(Modifier.padding(bottom = 14.dp)) {
        Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.size(28.dp)) {
                Box(contentAlignment = Alignment.Center) { Text("$n", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSecondaryContainer) }
            }
        }
        Column(Modifier.padding(start = 12.dp, top = 3.dp)) {
            Text(text, style = MaterialTheme.typography.bodyLarge)
            extra?.let { Spacer(Modifier.height(8.dp)); it() }
        }
    }
}

@Composable
private fun Keyword(word: String) {
    val ctx = LocalContext.current
    Surface(
        onClick = {
            ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Keyword", word))
        },
        shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest,
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(word, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.size(10.dp))
            Icon(painterResource(R.drawable.ic_content_copy), contentDescription = "Copy", modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
        }
    }
}
