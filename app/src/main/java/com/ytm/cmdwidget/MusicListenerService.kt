package com.ytm.cmdwidget

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.glance.appwidget.updateAll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class MusicListenerService : NotificationListenerService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onListenerConnected() {
        super.onListenerConnected()
        syncWithActiveMediaSession(applicationContext)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn?.packageName == YTM_PACKAGE) {
            syncWithActiveMediaSession(applicationContext)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn?.packageName == YTM_PACKAGE) {
            serviceScope.launch {
                val snap = MusicRepository.loadPlaybackSnapshot(applicationContext)
                MusicRepository.savePlaybackState(
                    context = applicationContext,
                    title = snap.title,
                    artist = snap.artist,
                    playing = false,
                    cover = snap.cover
                )
                YtmGlanceWidget().updateAll(applicationContext)
            }
        }
    }

    companion object {
        const val YTM_PACKAGE = "com.google.android.apps.youtube.music"
        private val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun getYtmController(context: Context): MediaController? {
            return try {
                val manager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
                val component = ComponentName(context, MusicListenerService::class.java)
                val sessions = manager.getActiveSessions(component)
                sessions.firstOrNull { it.packageName == YTM_PACKAGE }
            } catch (_: Exception) {
                null
            }
        }

        fun togglePlayPause(context: Context) {
            val controller = getYtmController(context) ?: return
            val state = controller.playbackState?.state
            if (state == PlaybackState.STATE_PLAYING) {
                controller.transportControls.pause()
            } else {
                controller.transportControls.play()
            }
        }

        fun syncWithActiveMediaSession(context: Context) {
            val controller = getYtmController(context) ?: return
            val meta = controller.metadata ?: return
            val title = meta.getString(MediaMetadata.METADATA_KEY_TITLE)
                ?: meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
                ?: return
            val artist = meta.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                ?: ""
            val cover = meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: meta.getBitmap(MediaMetadata.METADATA_KEY_ART)
            val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
                ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
                ?: return
            val artist = meta.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                ?: ""
            val cover = meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: meta.getBitmap(MediaMetadata.METADATA_KEY_ART)
            val playing = controller.playbackState?.state == PlaybackState.STATE_PLAYING

            syncScope.launch {
                MusicRepository.savePlaybackState(
                    context = context.applicationContext,
                    title = title,
                    artist = artist,
                    playing = playing,
                    cover = cover
                )
                YtmGlanceWidget().updateAll(context.applicationContext)
            }
        }
    }
}
