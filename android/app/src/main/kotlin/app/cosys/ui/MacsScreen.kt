package app.cosys.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.cosys.R
import app.cosys.core.Hub
import app.cosys.core.Peer
import app.cosys.core.Store
import java.text.DateFormat
import java.util.Date

@Composable
fun MacsScreen(onBack: () -> Unit, onPair: () -> Unit) {
    val store = Store.get(LocalContext.current)
    val peers by store.peers.collectAsStateWithLifecycle()
    val link by Hub.link.collectAsStateWithLifecycle()
    var removing by remember { mutableStateOf<Peer?>(null) }

    Page(title = "Paired Macs", onBack = onBack) {
        if (peers.isNotEmpty()) item {
            Group {
                peers.forEachIndexed { i, p ->
                    val live = link.peerName == p.name
                    GroupRow(
                        i, peers.size, p.name,
                        if (live) "Connected now" else "Paired " + DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(p.pairedAt)),
                        leading = { RowIcon(R.drawable.ic_laptop_mac, shape = if (live) MaterialShapes.Cookie9Sided else MaterialShapes.Square) },
                        trailing = { IconButton(onClick = { removing = p }) { Icon(painterResource(R.drawable.ic_delete), contentDescription = "Forget ${p.name}") } },
                    )
                }
            }
        }
        item {
            Button(onClick = onPair, shapes = ButtonDefaults.shapes(), modifier = Modifier.padding(top = 16.dp).fillMaxWidth().heightIn(min = 64.dp)) { Text("Pair a Mac", style = MaterialTheme.typography.titleLarge) }
        }
        item {
            Text(
                "Both screens show a code; confirm on each when they match. This phone only accepts pairing while the Pair a Mac screen is open.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
    removing?.let { p ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Forget ${p.name}?") },
            text = { Text("It won't be able to connect until you pair again.") },
            confirmButton = { TextButton(onClick = { store.removePeer(p.key); removing = null }) { Text("Forget") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
}
