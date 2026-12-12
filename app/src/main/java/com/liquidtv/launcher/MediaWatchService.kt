package com.liquidtv.launcher

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.provider.Settings
import android.service.notification.NotificationListenerService

/**
 * Notification-listener service used only to read media sessions (what is playing and its title)
 * for [AutoPictureMode]. Android only lets an enabled notification listener read other apps'
 * media sessions. It does not read or act on notifications.
 */
class MediaWatchService : NotificationListenerService() {

    private var msm: MediaSessionManager? = null
    private val controllers = mutableListOf<Pair<MediaController, MediaController.Callback>>()

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        track(list.orEmpty())
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        connected = true
        try {
            val m = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            msm = m
            val me = ComponentName(this, MediaWatchService::class.java)
            m.addOnActiveSessionsChangedListener(sessionsListener, me)
            track(m.getActiveSessions(me))
        } catch (_: Exception) {
        }
    }

    override fun onListenerDisconnected() {
        connected = false
        clear()
        try {
            msm?.removeOnActiveSessionsChangedListener(sessionsListener)
        } catch (_: Exception) {
        }
        super.onListenerDisconnected()
    }

    private fun clear() {
        controllers.forEach { (c, cb) -> try { c.unregisterCallback(cb) } catch (_: Exception) { } }
        controllers.clear()
    }

    private fun track(list: List<MediaController>) {
        clear()
        list.forEach { c ->
            val cb = object : MediaController.Callback() {
                override fun onMetadataChanged(metadata: MediaMetadata?) = report()
                override fun onPlaybackStateChanged(state: PlaybackState?) = report()
            }
            try {
                c.registerCallback(cb)
                controllers.add(c to cb)
            } catch (_: Exception) {
            }
        }
        report()
    }

    private fun report() {
        // The session that is playing (first one if several).
        val playing = controllers.map { it.first }.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
        val c = playing ?: controllers.firstOrNull()?.first
        val md = c?.metadata
        val title = md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?: md?.getString(MediaMetadata.METADATA_KEY_TITLE)
        AutoPictureMode.onMedia(this, c?.packageName, title, playing != null)
    }

    companion object {
        /** True while the system has this listener bound (Friday's bug scan reads it). */
        @Volatile var connected = false

        /** Turns this listener on (the app holds WRITE_SECURE_SETTINGS). Safe to call repeatedly. */
        fun ensureEnabled(context: Context) {
            try {
                val me = ComponentName(context, MediaWatchService::class.java).flattenToString()
                val key = "enabled_notification_listeners"
                val cur = Settings.Secure.getString(context.contentResolver, key).orEmpty()
                if (cur.split(':').contains(me)) return
                val next = if (cur.isBlank()) me else "$cur:$me"
                Settings.Secure.putString(context.contentResolver, key, next)
            } catch (_: Exception) {
            }
        }
    }
}
