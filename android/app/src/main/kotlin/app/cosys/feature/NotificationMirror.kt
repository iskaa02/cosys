package app.cosys.feature

import android.app.Notification
import android.app.NotificationManager
import android.app.RemoteInput
import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.Bundle
import android.os.PowerManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Base64
import app.cosys.core.Hub
import app.cosys.core.Store
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * Mirrors chosen apps' notifications to the Mac, with rules that keep it quiet:
 * only apps the user picked, no ongoing/progress/group-summary/silent notifications, no repeats of the same text,
 * and nothing while the phone is unlocked and in use (unless the user turns that on).
 */
class NotificationMirror : NotificationListenerService() {
    private val lastSent = HashMap<String, Int>()   // key -> content hash
    private val dismissedByMac = HashSet<String>()
    private val newest = HashMap<String, Long>()    // key -> time of the last message it showed
    private val seen = HashMap<String, Long>()      // key -> messages up to this time were dismissed or opened

    private val main = Handler(Looper.getMainLooper())
    private var lastBar = ""

    override fun onListenerConnected() { instance = this; publishStatusBar(force = true); MediaBridge.start(this); CallWatch.start(this) }
    override fun onListenerDisconnected() { if (instance === this) instance = null; MediaBridge.stop() }

    override fun onNotificationPosted(sbn: StatusBarNotification, map: RankingMap) {
        publishStatusBar()
        // Calls go to the Mac whatever the allowlist says, and only as calls. Tracked while disconnected too, so a
        // session that starts mid-call learns about it.
        if (CallWatch.isCall(sbn)) { CallWatch.posted(sbn); return }
        // Before the checks below, and here because a removed notification comes without its extras.
        messages(sbn.notification).lastOrNull()?.let { newest[sbn.key] = it.getLong("time") }
        if (!Hub.connected) return
        val store = Store.get(this)
        if (sbn.packageName == packageName) return
        if (sbn.packageName !in (store.allowedApps.value ?: emptySet())) return
        val n = sbn.notification
        if (sbn.isOngoing || n.flags and Notification.FLAG_GROUP_SUMMARY != 0 || n.flags and Notification.FLAG_FOREGROUND_SERVICE != 0) return
        if (n.category == Notification.CATEGORY_PROGRESS || n.category == Notification.CATEGORY_TRANSPORT) return
        if (n.extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0) > 0) return
        val r = Ranking()
        if (map.getRanking(sbn.key, r) && r.importance < NotificationManager.IMPORTANCE_DEFAULT) return
        if (!store.mirrorWhileUsing.value && phoneInUse()) return

        val title = n.extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)
            ?: n.extras.getCharSequence(Notification.EXTRA_TITLE) ?: ""
        val text = lastMessage(n) ?: n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: n.extras.getCharSequence(Notification.EXTRA_TEXT) ?: ""
        if (title.isBlank() && text.isBlank()) return
        // The message's time tells a second "ok" from the first one posted again.
        val hash = (title.toString() + "|" + text + "|" + (messages(n).lastOrNull()?.getLong("time") ?: 0)).hashCode()
        if (lastSent[sbn.key] == hash) return
        lastSent[sbn.key] = hash

        val actions = JSONArray()
        n.actions?.forEachIndexed { i, a ->
            val reply = a.remoteInputs?.any { it.allowFreeFormInput } == true
            if (actions.length() < 3 && (reply || a.semanticAction == Notification.Action.SEMANTIC_ACTION_MARK_AS_READ || a.semanticAction == Notification.Action.SEMANTIC_ACTION_NONE))
                actions.put(JSONObject().put("i", i).put("title", a.title?.toString().orEmpty()).put("reply", reply))
        }
        val msg = JSONObject()
            .put("t", "notif").put("key", sbn.key).put("pkg", sbn.packageName).put("app", appLabel(sbn.packageName))
            .put("title", title.toString()).put("text", text.toString()).put("when", sbn.postTime).put("actions", actions)
        unread(n, seen[sbn.key] ?: 0).takeIf { it.size > 1 && it.last() == text.toString() }?.let { msg.put("messages", JSONArray(it)) }
        if (iconsSent.add(sbn.packageName)) appIcon(sbn.packageName)?.let { msg.put("icon", it) }
        Hub.send(msg)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification, map: RankingMap, reason: Int) {
        publishStatusBar()
        if (CallWatch.isCall(sbn)) CallWatch.removed(sbn)
        // Not when the app removes it itself: some do that only to post it again with the next message.
        val last = newest.remove(sbn.key)
        if (last != null && reason in SEEN_REASONS) seen[sbn.key] = last
        if (lastSent.remove(sbn.key) == null) return
        if (dismissedByMac.remove(sbn.key)) return
        Hub.send(JSONObject().put("t", "notif_rm").put("key", sbn.key))
    }

    fun dismissFromMac(key: String) {
        dismissedByMac.add(key)
        runCatching { cancelNotification(key) }
    }

    /** Runs action [i] of notification [key], filling in [reply] for reply actions. */
    fun act(key: String, i: Int, reply: String?): Boolean {
        val sbn = runCatching { activeNotifications }.getOrNull()?.firstOrNull { it.key == key } ?: return false
        val action = sbn.notification.actions?.getOrNull(i) ?: return false
        return runCatching {
            val inputs = action.remoteInputs
            if (reply != null && inputs != null && inputs.isNotEmpty()) {
                val intent = Intent()
                val results = Bundle().apply { inputs.forEach { putCharSequence(it.resultKey, reply) } }
                RemoteInput.addResultsToIntent(inputs, intent, results)
                action.actionIntent.send(this, 0, intent)
            } else action.actionIntent.send()
            true
        }.getOrDefault(false)
    }

    /**
     * Sends the Mac the icons the phone's status bar shows: the small icons of the top three apps with visible
     * notifications, in ranking order. Only icons, never content, so it covers every app, not just mirrored ones.
     * Debounced, and sent only when the list changes (or [force], for a new session).
     */
    fun publishStatusBar(force: Boolean = false) {
        main.removeCallbacks(barTask)
        if (force) lastBar = ""
        main.postDelayed(barTask, if (force) 0 else 600)
    }

    private val barTask = Runnable {
        if (!Hub.connected) return@Runnable
        val active = runCatching { activeNotifications }.getOrNull() ?: return@Runnable
        val ranking = currentRanking
        val r = Ranking()
        val rank = HashMap<String, Int>()
        // The status bar leaves out silent notifications, so do the same.
        val visible = active.filter { sbn ->
            sbn.packageName != packageName && sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 &&
                ranking.getRanking(sbn.key, r) && r.importance >= NotificationManager.IMPORTANCE_DEFAULT &&
                rank.put(sbn.key, r.rank).let { true }
        }.sortedBy { rank[it.key] ?: Int.MAX_VALUE }
        val apps = visible.distinctBy { it.packageName }
        val top = apps.take(3)
        val sig = top.joinToString(",") { it.packageName } + "|" + (apps.size - top.size)
        if (sig == lastBar) return@Runnable
        lastBar = sig
        val icons = JSONArray()
        top.forEach { sbn -> smallIcon(sbn)?.let { icons.put(JSONObject().put("pkg", sbn.packageName).put("png", it)) } }
        Hub.send(JSONObject().put("t", "sbar").put("icons", icons).put("more", apps.size - top.size))
    }

    /** The notification's small icon as a white 48 px PNG; the Mac tints it like a template image. */
    private fun smallIcon(sbn: StatusBarNotification): String? = runCatching {
        val d = sbn.notification.smallIcon?.loadDrawable(this)?.mutate() ?: return null
        d.setTint(Color.WHITE)
        val bmp = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, 48, 48); d.draw(Canvas(bmp))
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }.getOrNull()

    private fun lastMessage(n: Notification): CharSequence? {
        return line(n, messages(n).lastOrNull() ?: return null)
    }

    /** The messages of a chat notification (MessagingStyle), oldest first. */
    private fun messages(n: Notification): List<Bundle> =
        n.extras.getParcelableArray(Notification.EXTRA_MESSAGES, android.os.Parcelable::class.java)?.filterIsInstance<Bundle>().orEmpty()

    private fun line(n: Notification, m: Bundle): CharSequence? {
        val text = m.getCharSequence("text") ?: return null
        val sender = m.getCharSequence("sender")
        val isGroup = n.extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION)
        return if (isGroup && sender != null) "$sender: $text" else text
    }

    /** The last few messages since the user's own last one (it has no sender) and since [after], oldest first. */
    private fun unread(n: Notification, after: Long): List<String> =
        messages(n).takeLastWhile { it.getCharSequence("sender") != null && it.getLong("time") > after }
            .mapNotNull { line(n, it)?.toString() }.takeLast(MERGED)

    private fun phoneInUse(): Boolean =
        getSystemService(PowerManager::class.java).isInteractive && !getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private fun appLabel(pkg: String): String =
        runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)

    private fun appIcon(pkg: String): String? = runCatching {
        val d = packageManager.getApplicationIcon(pkg)
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, 64, 64); d.draw(Canvas(bmp))
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }.getOrNull()

    companion object {
        /** How many messages of a conversation the Mac shows in one notification. */
        private const val MERGED = 3
        /** Removals that mean the user saw it: swiped away, cleared, opened, or dismissed on the Mac. */
        private val SEEN_REASONS = setOf(REASON_CANCEL, REASON_CANCEL_ALL, REASON_CLICK, REASON_LISTENER_CANCEL)

        @Volatile var instance: NotificationMirror? = null
        /** Apps whose icon the current Mac session already has. Reset on each new session. */
        val iconsSent: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())

        /** Preselected on first run if installed: messaging and calls, the things worth seeing on a Mac. */
        val SUGGESTED = setOf(
            "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "org.thoughtcrime.securesms",
            "com.google.android.apps.messaging", "com.samsung.android.messaging", "com.discord", "com.Slack",
            "com.samsung.android.dialer", "com.google.android.dialer", "com.facebook.orca", "com.instagram.android",
        )
    }
}
