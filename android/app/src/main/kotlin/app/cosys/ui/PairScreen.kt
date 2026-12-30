package app.cosys.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.cosys.R
import app.cosys.core.PairWindow
import app.cosys.core.Store

/** The phone accepts pairing only while this screen is in front. */
@Composable
fun PairScreen(onBack: () -> Unit) {
    val store = Store.get(LocalContext.current)
    val peers by store.peers.collectAsStateWithLifecycle()
    val window by PairWindow.state.collectAsStateWithLifecycle()
    val openedAt = remember { System.currentTimeMillis() }

    LifecycleResumeEffect(Unit) {
        PairWindow.open()
        onPauseOrDispose { PairWindow.close() }
    }
    LaunchedEffect(peers) { if (peers.any { it.pairedAt >= openedAt }) onBack() }

    val tooMany = window == PairWindow.State.TooManyTries
    Page(title = "Pair a Mac", onBack = onBack) {
        item {
            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                ShapeBadge(
                    if (tooMany) MaterialShapes.Cookie9Sided else MaterialShapes.SoftBurst, spinning = !tooMany, size = 208.dp,
                    container = if (tooMany) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer,
                    content = if (tooMany) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer,
                    icon = R.drawable.ic_laptop_mac,
                )
                Spacer(Modifier.height(32.dp))
                Text(
                    if (tooMany) "Pairing stopped" else "Waiting for your Mac",
                    style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    if (tooMany) "There were too many failed tries. If they weren't yours, someone nearby may be trying to connect."
                    else "Open Cosys on your Mac, choose Pair Phone and pick this phone. Keep this screen open until both show a code.",
                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                )
                if (tooMany) {
                    Spacer(Modifier.height(24.dp))
                    Button(onClick = { PairWindow.open() }, shapes = ButtonDefaults.shapes()) { Text("Try again") }
                }
            }
        }
    }
}
