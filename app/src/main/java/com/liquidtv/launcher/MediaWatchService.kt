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
        // Nothing is heard of a playing show from here on: "playing" left standing held back Jarvis's
        // jobs and kept the show's picture mode until the TV was restarted.
        playbackRank = 0
        com.liquidtv.launcher.data.AppWatch.onPlayback(this, null, null)
        AutoPictureMode.onMedia(this, null, null, null, active = false)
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
        val sessions = controllers.map { it.first }
        // The session that is playing; else one that is only buffering, seeking or paused. A pause or
        // a buffering stall used to drop the title, so a match flipped from Sport to the app's own
        // mode and back on resume. Ties go to the app on screen, then to the app already in use.
        val best = sessions.maxWithOrNull(
            compareBy<MediaController> { activityRank(it.playbackState?.state) }
                .thenBy { if (it.packageName == AutoPictureMode.screenApp) 1 else 0 }
                .thenBy { if (it.packageName == AutoPictureMode.titleApp) 1 else 0 }
        )
        val active = best != null && activityRank(best.playbackState?.state) > 0
        val c = if (active) best else sessions.firstOrNull()
        val md = c?.metadata
        val title = md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?: md?.getString(MediaMetadata.METADATA_KEY_TITLE)
        val rankBefore = playbackRank
        playbackRank = activityRank(c?.playbackState?.state)
        com.liquidtv.launcher.data.AppWatch.onPlayback(this, c?.packageName, c?.playbackState?.state)
        // The show stopped: what was held back may be shown now.
        if (rankBefore >= 2 && playbackRank < 2) Notices.next(this)
        AutoPictureMode.onMedia(this, c?.packageName, title, md?.description?.subtitle?.toString(), active)
    }

    /** 3 playing, 2 loading or moving (buffering, seeking, next item), 1 paused, 0 stopped/none/error. */
    private fun activityRank(state: Int?): Int = when (state) {
        PlaybackState.STATE_PLAYING -> 3
        PlaybackState.STATE_BUFFERING, PlaybackState.STATE_CONNECTING,
        PlaybackState.STATE_FAST_FORWARDING, PlaybackState.STATE_REWINDING,
        PlaybackState.STATE_SKIPPING_TO_NEXT, PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
        PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM -> 2
        PlaybackState.STATE_PAUSED -> 1
        else -> 0
    }

    companion object {
        /** True while the system has this listener bound (Friday's bug scan reads it). */
        @Volatile var connected = false

        /** Rank of the main media session: 3 playing, 2 loading/seeking, 1 paused, 0 none. */
        @Volatile var playbackRank = 0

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
