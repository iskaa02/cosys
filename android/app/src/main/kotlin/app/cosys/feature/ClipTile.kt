package app.cosys.feature

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.cosys.R
import app.cosys.core.Hub
import app.cosys.core.LinkPhase

/** Quick Settings tile: "Send clipboard" to the connected Mac. */
class ClipTile : TileService() {
    override fun onStartListening() {
        val tile = qsTile ?: return
        val link = Hub.link.value
        tile.icon = Icon.createWithResource(this, R.drawable.ic_content_copy)
        tile.label = "Send clipboard"
        if (link.phase == LinkPhase.Connected) {
            tile.state = Tile.STATE_INACTIVE
            tile.subtitle = "To ${link.peerName}"
        } else {
            tile.state = Tile.STATE_UNAVAILABLE
            tile.subtitle = "Mac not connected"
        }
        tile.updateTile()
    }

    override fun onClick() {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, ClipSendActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE,
        )
        startActivityAndCollapse(pi)
    }
}
