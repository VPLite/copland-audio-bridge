package com.copland.audiobridge

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.service.notification.NotificationListenerService

/** Reads no notifications: Android tells which song plays only to an app that has this access. */
class MediaAccess : NotificationListenerService()

/** The song that plays now; asked about once a second, only while the wallpaper shows. */
object NowPlaying {
    var title = ""
        private set
    var artist = ""
        private set
    var duration = 0.0
        private set
    var playing = false
        private set
    @Volatile var allowed = false
        private set
    private var position = 0.0
    private var at = 0L
    private var speed = 1f

    fun refresh(context: Context) {
        val sessions = try {
            context.getSystemService(MediaSessionManager::class.java).getActiveSessions(ComponentName(context, MediaAccess::class.java)).also { allowed = true }
        } catch (e: SecurityException) {
            allowed = false
            emptyList()
        }
        val c = sessions.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
        playing = c != null
        val s = c?.playbackState ?: return
        title = c.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        artist = c.metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
        duration = (c.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L) / 1000.0
        position = s.position / 1000.0
        at = s.lastPositionUpdateTime
        speed = s.playbackSpeed
    }

    fun seconds(): Double = position + (SystemClock.elapsedRealtime() - at) / 1000.0 * speed
}
