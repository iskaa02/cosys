package app.cosys.feature

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Process
import app.cosys.service.CosysService

/**
 * How apps on this phone use Cosys to reach theirs on the Mac (docs/PROTOCOL.md, "Apps"): opening
 * content://app.cosys.link/<app> gives a socket to it. Only apps signed with Cosys's own key get an answer.
 */
class AppLinkProvider : ContentProvider() {
    private fun check() {
        if (context!!.packageManager.checkSignatures(Binder.getCallingUid(), Process.myUid()) != android.content.pm.PackageManager.SIGNATURE_MATCH) {
            throw SecurityException("not signed as Cosys is")
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        check()
        return AppLinks.open(uri.lastPathSegment.orEmpty())
    }

    /** "status": the connected Mac's name, or none, and how it is reached. */
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        check()
        // The caller is in front, so the service may be started if it isn't running.
        runCatching { CosysService.start(context!!) }
        return Bundle().apply {
            putString("mac", AppLinks.mac)
            putString("transport", AppLinks.transport)
        }
    }

    override fun onCreate() = true
    override fun getType(uri: Uri): String? = null
    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
}
