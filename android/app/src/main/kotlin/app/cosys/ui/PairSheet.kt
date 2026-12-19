package app.cosys.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.cosys.R
import app.cosys.core.Hub
import app.cosys.core.PairRequest

@Composable
fun PairSheet(req: PairRequest) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = { Hub.pairDecision?.invoke(false) },
        sheetState = sheet,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            MorphBadge(
                from = MaterialShapes.Cookie9Sided, to = MaterialShapes.Cookie9Sided, atEnd = true, spinning = !req.waitingForMac,
                container = MaterialTheme.colorScheme.primaryContainer, content = MaterialTheme.colorScheme.onPrimaryContainer,
                icon = R.drawable.ic_laptop_mac, size = 72.dp,
            )
            Spacer(Modifier.height(20.dp))
            Text("Pair with ${req.macName}?", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Text(
                "Check that your Mac shows the same code.",
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                req.code.chunked(3).forEach {
                    Text(
                        it, style = MaterialTheme.typography.displayLarge.copy(fontFeatureSettings = "tnum", letterSpacing = MaterialTheme.typography.displayLarge.letterSpacing),
                        fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Spacer(Modifier.height(32.dp))
            AnimatedContent(req.waitingForMac, label = "pair") { waiting ->
                if (waiting) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LoadingIndicator(Modifier.size(40.dp))
                        Spacer(Modifier.width(12.dp))
                        Text("Confirm on your Mac", style = MaterialTheme.typography.titleMedium)
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(
                            onClick = { Hub.pairDecision?.invoke(false) }, shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.weight(1f).height(56.dp),
                        ) { Text("Doesn't match") }
                        Button(
                            onClick = { Hub.pairDecision?.invoke(true) }, shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.weight(1f).height(56.dp),
                        ) { Text("Pair") }
                    }
                }
            }
        }
    }
}
