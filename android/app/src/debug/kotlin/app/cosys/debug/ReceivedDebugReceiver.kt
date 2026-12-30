package app.cosys.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.cosys.feature.Transfers

/**
 * Debug builds only: saves a file and posts its "Received" notification as if a Mac had sent it.
 * adb shell am broadcast -n app.cosys/.debug.ReceivedDebugReceiver --es name notes.md --es text hello
 */
class ReceivedDebugReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Transfers.debugReceived(ctx, intent.getStringExtra("name") ?: return, intent.getStringExtra("text").orEmpty())
    }
}
