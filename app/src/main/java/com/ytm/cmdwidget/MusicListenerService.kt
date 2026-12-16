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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn?.packageName == "com.google.android.apps.youtube.music") {
            syncWithActiveMediaSession(this)
        }
    }

    companion object {
        fun getYtmController(context: Context): MediaController? {
            return try {
                val manager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
                val component = ComponentName(context, MusicListenerService::class.java)
                val sessions = manager.getActiveSessions(component)
                sessions.firstOrNull { it.packageName == "com.google.android.apps.youtube.music" }
                    ?: sessions.firstOrNull()
            } catch (_: Exception) {
                null
            }
        }

        fun syncWithActiveMediaSession(context: Context) {
            val controller = getYtmController(context) ?: return
            val metadata = controller.metadata
            val state = controller.playbackState

            metadata?.let {
                MusicRepository.currentTitle =
                    it.getString(MediaMetadata.METADATA_KEY_TITLE) ?: MusicRepository.currentTitle
                MusicRepository.currentArtist =
                    it.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: MusicRepository.currentArtist
                val art = it.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                    ?: it.getBitmap(MediaMetadata.METADATA_KEY_ART)
                if (art != null) {
                    MusicRepository.currentCover = art
                    MusicRepository.updateAmbientColorFromBitmap(art)
                }
            }
            MusicRepository.isPlaying = (state?.state == PlaybackState.STATE_PLAYING)

            CoroutineScope(Dispatchers.IO).launch {
                YtmGlanceWidget().updateAll(context)
            }
        }

        fun togglePlayPause(context: Context) {
            val controller = getYtmController(context) ?: return
            if (controller.playbackState?.state == PlaybackState.STATE_PLAYING) {
                controller.transportControls.pause()
                MusicRepository.isPlaying = false
            } else {
                controller.transportControls.play()
                MusicRepository.isPlaying = true
            }
            CoroutineScope(Dispatchers.IO).launch { YtmGlanceWidget().updateAll(context) }
        }

        fun skipNext(context: Context) {
            getYtmController(context)?.transportControls?.skipToNext()
        }

        fun skipPrevious(context: Context) {
            getYtmController(context)?.transportControls?.skipToPrevious()
        }
    }
}
