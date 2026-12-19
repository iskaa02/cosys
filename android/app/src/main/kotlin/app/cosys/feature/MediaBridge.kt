package app.cosys.feature

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import app.cosys.R
import app.cosys.core.Hub
import app.cosys.ui.MainActivity
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * Media in both directions (docs/PROTOCOL.md, "Media").
 * Phone to Mac: follows the phone's active media session (through the notification listener's access) and sends
 * what's playing; the Mac controls it with media_cmd.
 * Mac to phone: shows what the Mac plays as a media session of our own, so it appears in the phone's media player
 * (Quick Settings), and turns its buttons into mac_media_cmd.
 */
object MediaBridge {
    private const val CH_MAC = "mac_media"
    private const val NOTIF_MAC = 5
    private val main = Handler(Looper.getMainLooper())
    private lateinit var app: Context
    private var msm: MediaSessionManager? = null
    private var controller: MediaController? = null
    private var lastSent = ""
    private var lastArtKey = ""

    // --- phone media, shown on the Mac ---

    fun start(ctx: Context) {
        app = ctx.applicationContext
        val m = app.getSystemService(MediaSessionManager::class.java) ?: return
        msm = m
        val comp = ComponentName(app, NotificationMirror::class.java)
        runCatching {
            m.addOnActiveSessionsChangedListener(sessions, comp, main)
            pick(m.getActiveSessions(comp))
        }
    }

    fun stop() {
        runCatching { msm?.removeOnActiveSessionsChangedListener(sessions) }
        controller?.unregisterCallback(callback)
        controller = null
    }

    private val sessions = MediaSessionManager.OnActiveSessionsChangedListener { list -> pick(list.orEmpty()) }

    private fun pick(list: List<MediaController>) {
        val others = list.filter { it.packageName != app.packageName }
        val best = others.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: others.firstOrNull()
        if (best?.sessionToken != controller?.sessionToken) {
            controller?.unregisterCallback(callback)
            controller = best
            best?.registerCallback(callback, main)
        }
        publish()
    }

    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            // Another app may have started playing: follow whichever plays.
            if (state?.state != PlaybackState.STATE_PLAYING) runCatching {
                msm?.getActiveSessions(ComponentName(app, NotificationMirror::class.java))?.let(::pick)
            } else publish()
        }
        override fun onMetadataChanged(metadata: MediaMetadata?) = publish()
        override fun onSessionDestroyed() {
            controller?.unregisterCallback(this); controller = null
            runCatching { msm?.getActiveSessions(ComponentName(app, NotificationMirror::class.java))?.let(::pick) } 
        }
    }

    /** Sends the phone's media to the Mac (debounced). [force] resends everything, art included, for a new session. */
    fun publish(force: Boolean = false) {
        if (!::app.isInitialized) return
        if (force) { lastSent = ""; lastArtKey = "" }
        main.removeCallbacks(publishTask)
        main.postDelayed(publishTask, 250)
    }

    private val publishTask = Runnable {
        if (!Hub.connected) return@Runnable
        val c = controller
        val md = c?.metadata
        val st = c?.playbackState
        val msg = JSONObject().put("t", "media")
        if (c == null || md == null || (md.getString(MediaMetadata.METADATA_KEY_TITLE) ?: md.description?.title?.toString()).isNullOrBlank()) {
            msg.put("active", false)
        } else {
            val title = md.getString(MediaMetadata.METADATA_KEY_TITLE) ?: md.description?.title?.toString().orEmpty()
            val artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                ?: md.description?.subtitle?.toString().orEmpty()
            val album = md.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty()
            val playing = st?.state == PlaybackState.STATE_PLAYING || st?.state == PlaybackState.STATE_BUFFERING
            msg.put("active", true).put("pkg", c.packageName).put("app", label(c.packageName))
                .put("title", title).put("artist", artist).put("album", album).put("playing", playing)
                .put("dur", md.getLong(MediaMetadata.METADATA_KEY_DURATION).coerceAtLeast(0))
                .put("canSeek", (st?.actions ?: 0L) and PlaybackState.ACTION_SEEK_TO != 0L)
            if (st != null) {
                // Position as of a wall-clock time, so the Mac can extrapolate it.
                val at = System.currentTimeMillis() - (SystemClock.elapsedRealtime() - st.lastPositionUpdateTime)
                msg.put("pos", st.position.coerceAtLeast(0)).put("at", at).put("speed", st.playbackSpeed.toDouble())
            }
            val artKey = "$title|$artist|$album"
            if (artKey != lastArtKey) {
                lastArtKey = artKey
                val bmp = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: md.getBitmap(MediaMetadata.METADATA_KEY_ART)
                    ?: md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
                msg.put("art", bmp?.let(::jpeg) ?: "")
            }
        }
        val s = msg.toString()
        if (s == lastSent) return@Runnable
        lastSent = s
        Hub.send(msg)
    }

    /** media_cmd from the Mac. */
    fun command(m: JSONObject) {
        val c = controller ?: return
        val tc = c.transportControls
        when (m.optString("action")) {
            "play" -> tc.play()
            "pause" -> tc.pause()
            "toggle" -> if (c.playbackState?.state == PlaybackState.STATE_PLAYING) tc.pause() else tc.play()
            "next" -> tc.skipToNext()
            "prev" -> tc.skipToPrevious()
            "seek" -> tc.seekTo(m.optLong("pos"))
        }
    }

    // --- Mac media, shown on the phone ---

    private var macSession: MediaSession? = null
    private var macArt: Bitmap? = null

    /** mac_media from the Mac. */
    fun showMac(ctx: Context, m: JSONObject) = main.post {
        if (!::app.isInitialized) app = ctx.applicationContext
        if (!m.optBoolean("active")) { clearMac(); return@post }
        val nm = app.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_MAC, "Playing on your Mac", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Media controls for what your Mac is playing"
            setShowBadge(false)
        })
        val s = macSession ?: MediaSession(app, "CosysMac").also { s ->
            s.setCallback(object : MediaSession.Callback() {
                override fun onPlay() = macCmd("play")
                override fun onPause() = macCmd("pause")
                override fun onSkipToNext() = macCmd("next")
                override fun onSkipToPrevious() = macCmd("prev")
                override fun onSeekTo(pos: Long) { Hub.send(JSONObject().put("t", "mac_media_cmd").put("action", "seek").put("pos", pos)) }
            })
            // Without a session activity or content intent, tapping the player makes One UI open a phone music
            // app instead: the music is on the Mac, so open Cosys.
            s.setSessionActivity(openApp())
            macSession = s
        }
        if (m.has("art")) macArt = m.optString("art").takeIf { it.isNotEmpty() }?.let {
            runCatching { Base64.decode(it, Base64.NO_WRAP).let { b -> BitmapFactory.decodeByteArray(b, 0, b.size) } }.getOrNull()
        }
        val title = m.optString("title")
        val artist = m.optString("artist")
        val playing = m.optBoolean("playing")
        val md = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
            .putString(MediaMetadata.METADATA_KEY_ALBUM, m.optString("album"))
            .putLong(MediaMetadata.METADATA_KEY_DURATION, m.optLong("dur"))
        macArt?.let { md.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) }
        s.setMetadata(md.build())
        val updated = SystemClock.elapsedRealtime() - (System.currentTimeMillis() - m.optLong("at", System.currentTimeMillis())).coerceAtLeast(0)
        s.setPlaybackState(
            PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                    PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO)
                .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, m.optLong("pos"),
                    if (playing) m.optDouble("speed", 1.0).toFloat() else 0f, updated)
                .build(),
        )
        s.isActive = true
        val n = Notification.Builder(app, CH_MAC)
            .setSmallIcon(R.drawable.ic_stat_cosys)
            .setContentTitle(title.ifEmpty { "Playing on your Mac" })
            .setContentText(listOf(artist, Hub.link.value.peerName ?: "Mac").filter { it.isNotEmpty() }.joinToString(" · "))
            .setLargeIcon(macArt)
            .setContentIntent(openApp())
            .setStyle(Notification.MediaStyle().setMediaSession(s.sessionToken))
            .setOngoing(playing)
            .setShowWhen(false)
            .build()
        nm.notify(NOTIF_MAC, n)
    }

    fun clearMac() = main.post {
        macSession?.let { it.isActive = false; it.release() }
        macSession = null
        macArt = null
        if (::app.isInitialized) app.getSystemService(NotificationManager::class.java).cancel(NOTIF_MAC)
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        app, 9, Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE,
    )

    private fun macCmd(action: String) { Hub.send(JSONObject().put("t", "mac_media_cmd").put("action", action)) }

    private fun jpeg(b: Bitmap): String? = runCatching {
        val side = 160
        val scaled = Bitmap.createScaledBitmap(b, side, (side * b.height / b.width.coerceAtLeast(1)).coerceAtLeast(1), true)
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 80, out)
        Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }.getOrNull()

    private fun label(pkg: String) = runCatching {
        app.packageManager.getApplicationLabel(app.packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)
}
