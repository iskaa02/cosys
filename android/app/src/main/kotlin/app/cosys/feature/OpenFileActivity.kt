package app.cosys.feature

import android.app.Activity
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.Toast

/**
 * Opens a received file when its notification is tapped, then closes. Invisible. The notification can't point at
 * the file directly: when no app opens the file's type, Android ignores the tap without a word.
 */
class OpenFileActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent?.data
        if (uri == null) showDownloads(null) else open(uri, intent.type ?: UNKNOWN)
        finish()
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
    }

    private fun open(uri: Uri, type: String) {
        val head = try {
            contentResolver.openInputStream(uri)!!.use { it.readNBytes(4096) }
        } catch (e: Exception) {
            Log.w(TAG, "open: can't read it", e)
            return showDownloads("The file isn't in Downloads/Cosys anymore")
        }
        // Without REQUEST_INSTALL_PACKAGES the installer closes itself at once. The Downloads app can install it.
        if (type == APK) return showDownloads("Open it from Downloads to install it")
        if (type != UNKNOWN && view(uri, type)) return
        // Source code, Markdown, logs…: Android has no type for them, or no app claims it.
        if (head.isNotEmpty() && head.none { it == 0.toByte() } && view(uri, "text/plain")) return
        if (type == UNKNOWN && view(uri, type)) return
        showDownloads("No app on this phone opens this kind of file")
    }

    private fun view(uri: Uri, type: String) = start(
        Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
    )

    private fun showDownloads(why: String?) {
        if (why != null) Toast.makeText(applicationContext, why, Toast.LENGTH_LONG).show()
        start(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS))
    }

    private fun start(i: Intent): Boolean = try {
        startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (e: ActivityNotFoundException) {
        Log.i(TAG, "open: no app for ${i.type ?: i.action}"); false
    } catch (e: SecurityException) {
        Log.w(TAG, "open: refused for ${i.type ?: i.action}", e); false
    }

    companion object {
        private const val TAG = "CosysFiles"
        private const val UNKNOWN = "application/octet-stream"
        private const val APK = "application/vnd.android.package-archive"

        /** Opens the file, or the Downloads list if [uri] is null (several files). */
        fun intent(ctx: Context, uri: Uri?, type: String?): Intent =
            Intent(ctx, OpenFileActivity::class.java).setDataAndType(uri, type).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
