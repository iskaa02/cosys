package app.cosys.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.cosys.core.Hub
import app.cosys.core.LinkPhase
import app.cosys.core.LinkState
import app.cosys.core.MacInfo
import app.cosys.core.PairRequest
import app.cosys.core.Store
import org.json.JSONObject

/**
 * Debug builds only: fills the screens as if a Mac were connected, to look at them without one.
 * adb shell am broadcast -n app.cosys/.debug.DemoReceiver --es show mac|searching|unpaired|novorssaint|pair|off
 */
class DemoReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val store = Store.get(ctx)
        val key = "demo".toByteArray()
        fun mac(json: String) = MacInfo.onMessage(JSONObject(json))
        MacInfo.clear(); Hub.pair.value = null
        Hub.sender = { true }   // or everything asked says that the Mac is not there
        when (intent.getStringExtra("show")) {
            "unpaired" -> { store.peers.value.forEach { store.removePeer(it.key) }; Hub.link.value = LinkState(LinkPhase.Waiting) }
            "searching" -> { store.addPeer(key, "MacBook Air"); Hub.link.value = LinkState(LinkPhase.Waiting) }
            "pair" -> Hub.pair.value = PairRequest("MacBook Air", "482913", intent.getBooleanExtra("waiting", false))
            "novorssaint" -> { store.addPeer(key, "MacBook Air"); Hub.link.value = LinkState(LinkPhase.Connected, "MacBook Air", "Bluetooth"); mac("""{"t":"mac_stats","ok":false}""") }
            "mac" -> {
                store.addPeer(key, "MacBook Air")
                Hub.link.value = LinkState(LinkPhase.Connected, "MacBook Air", "Wi-Fi")
                val hour = System.currentTimeMillis() + 3_600_000
                val low = intent.getBooleanExtra("low", false)
                mac("""{"t":"mac_stats","ok":true,"cpu":${if (low) 0.97 else 0.34},"cpuTemp":${if (low) 98 else 57},"memUsed":13200000000,"memTotal":17179869184,"memPressure":"${if (low) "critical" else "normal"}","diskFree":${if (low) 9000000000 else 156000000000},"diskTotal":494332366848,"netDown":1450000,"netUp":18000,"battery":${if (low) 9 else 74},"charging":${!low},"plugged":${!low}}""")
                mac("""{"t":"mac_awake","on":${!low},"available":true,"until":$hour,"others":[]}""")
                mac("""{"t":"mac_info","info":"sound","on":true,"outputs":[{"id":"a","name":"MacBook Air Speakers"},{"id":"b","name":"Headphones"}],"output":"a","volume":0.63,"muted":$low,"micMuted":false,"apps":[{"id":"m","name":"Music","volume":0.8,"playing":true}]}""")
                mac("""{"t":"mac_info","info":"displays","on":true,"items":[{"id":1,"name":"Built-in Retina Display","level":0.37}]}""")
                mac("""{"t":"mac_info","info":"agents","on":true,"items":[{"name":"Claude","working":["cosystem"],"limits":[{"kind":"session","used":0.42,"resets":$hour},{"kind":"weekly","used":0.93,"resets":${hour * 1}}]}]}""")
                mac("""{"t":"mac_info","info":"downloads","on":true,"items":[{"name":"Big film.mp4","done":false,"fraction":0.42},{"name":"photo.jpg","done":true}]}""")
                mac("""{"t":"mac_info","info":"clips","on":true,"items":[{"id":"1","kind":"text","text":"Meeting at 5, bring the charger","at":${System.currentTimeMillis() - 60000}},{"id":"2","kind":"image","text":"600×300","at":${System.currentTimeMillis() - 900000}},{"id":"3","kind":"files","text":"Notes.txt","at":${System.currentTimeMillis() - 9000000}}]}""")
                mac("""{"t":"mac_info","info":"busy","cpu":[{"name":"Xcode","value":84,"pid":1,"start":"1"},{"name":"Safari","value":12,"pid":2,"start":"2"},{"name":"WindowServer","value":9,"pid":3}],"memory":[{"name":"Xcode","value":3400000000,"pid":1,"start":"1"}]}""")
            }
        }
    }
}
