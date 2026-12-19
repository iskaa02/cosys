package app.cosys.feature

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import android.util.Log
import android.widget.Toast
import app.cosys.core.Hub
import app.cosys.core.Store
import kotlin.concurrent.thread

/**
 * Sends to the Mac, only when the user asks: text from the Quick Settings tile or the notification button
 * (reads the clipboard), the share sheet, or the "Send to Mac" item in the text selection menu; files from the
 * share sheet. Invisible: Android only lets the focused app read the clipboard, so this window exists just long
 * enough to do it. For files it stays (untouchable) until they're copied, because the read grant ends with it.
 */
class ClipSendActivity : Activity() {
    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uris = streams(intent)
        if (uris.isNotEmpty()) { done = true; sendFiles(uris); return }
        val text = when (intent?.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_PROCESS_TEXT -> intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
            else -> null
        }
        if (text != null) send(text)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || done) return
        val clip = getSystemService(ClipboardManager::class.java).primaryClip
        val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        send(text.orEmpty())
    }

    private fun send(text: String) = finishWith(Hub.sendClip(text))

    private fun finishWith(message: String) {
        Log.i("CosysFiles", "share: $message")
        done = true
        Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
        finish()
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
    }

    // --- files ---

    private fun streams(i: Intent?): List<Uri> = when (i?.action) {
        Intent.ACTION_SEND -> listOfNotNull(i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        Intent.ACTION_SEND_MULTIPLE -> i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        else -> emptyList()
    }

    private fun sendFiles(uris: List<Uri>) {
        if (!Hub.connected) { finishWith("Your Mac isn't connected"); return }
        val picked = Transfers.describe(this, uris)
        val total = picked.sumOf { maxOf(it.size, 0) }
        // A size the sharing app doesn't report could be anything: ask, as for a big file.
        val unknown = picked.any { it.size <= 0 }
        Log.i("CosysFiles", "share ${picked.size} files, $total B, link ${Hub.link.value.transport}")
        if (Hub.link.value.transport != "Bluetooth" || (total < Transfers.SMALL_BYTES && !unknown)) { start(picked, hotspot = false); return }

        // Too big for Bluetooth: connect over the hotspot, or wait until both are on the same Wi-Fi.
        val title = if (picked.size == 1) picked[0].name else "${picked.size} files"
        val hasHotspot = Store.get(this).hotspot.value.first.isNotBlank()
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val theme = if (night) android.R.style.Theme_DeviceDefault_Dialog_Alert else android.R.style.Theme_DeviceDefault_Light_Dialog_Alert
        val msg = (if (unknown) "$title may be too big to send quickly over Bluetooth.\n\n" else "$title is ${Transfers.size(total)}: ${Transfers.bluetoothEta(total)} over Bluetooth.\n\n") +
            (if (hasHotspot) "Connect your Mac to this phone's hotspot to send it now, or send it when both are on the same Wi-Fi."
            else "It will send when your Mac and phone are on the same Wi-Fi. (Set up the hotspot in Cosys to send it right away.)")
        val b = AlertDialog.Builder(this, theme)
            .setTitle("Too big for Bluetooth")
            .setMessage(msg)
            .setNegativeButton("Cancel") { _, _ -> finishWith("Not sent") }
            .setOnCancelListener { finishWith("Not sent") }
        if (hasHotspot) {
            b.setPositiveButton("Use hotspot") { _, _ -> start(picked, hotspot = true) }
            b.setNeutralButton("Wait for Wi-Fi") { _, _ -> start(picked, hotspot = false) }
        } else {
            b.setPositiveButton("Wait for Wi-Fi") { _, _ -> start(picked, hotspot = false) }
        }
        b.show()
    }

    private fun start(picked: List<Transfers.Picked>, hotspot: Boolean) {
        // Stay alive (but let touches through) until the files are copied: the read grant ends with this activity.
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        Toast.makeText(applicationContext, if (hotspot) "Connecting your Mac to the hotspot…" else "Sending to Mac…", Toast.LENGTH_SHORT).show()
        if (hotspot) Transfers.useHotspot()
        thread(name = "cosys-file-prepare") {
            Transfers.queue(applicationContext, picked)
            runOnUiThread { finish(); overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0) }
        }
    }
}
