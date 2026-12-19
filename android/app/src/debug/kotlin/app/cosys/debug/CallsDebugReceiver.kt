package app.cosys.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import app.cosys.core.Hub
import app.cosys.feature.Calls
import app.cosys.feature.Messages
import org.json.JSONObject

/**
 * Debug builds only: runs a Calls request without a Mac, for the emulator.
 * adb shell am broadcast -n app.cosys/.debug.CallsDebugReceiver --es json '{"t":"dial","number":"5551234"}'
 */
class CallsDebugReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Calls.init(ctx)
        Messages.init(ctx)
        // Log what would go to the Mac: the type and how many items, not the content.
        Hub.debugTap = { out -> Log.i("CosysCalls", "to Mac: " + out.optString("t") + " items=" + (out.optJSONArray("items")?.length() ?: -1) + " ok=" + out.opt("ok") + " why=" + out.optString("why")) }
        val m = runCatching { JSONObject(intent.getStringExtra("json") ?: return) }.getOrElse { Log.w("CosysCalls", "debug: bad json"); return }
        Log.i("CosysCalls", "debug request " + m.optString("t") + " (Mac connected: " + Hub.connected + ")")
        if (m.optString("t").startsWith("sms_")) Messages.onMessage(m) else Calls.onMessage(m)
    }
}
