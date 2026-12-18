package com.ytm.cmdwidget

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.glance.appwidget.updateAll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class MusicListenerService : NotificationListenerService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var mediaSessionManager: MediaSessionManager? = null
    private var activeController: MediaController? = null

    private val sessionsChangedListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            val ytm = controllers?.firstOrNull { it.packageName == TrackConstants.YTM_PACKAGE }
            attachController(ytm)
            serviceScope.launch {
                syncFromControllerSuspend(applicationContext, ytm)
            }
        }

    private val controllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            serviceScope.launch {
                syncFromControllerSuspend(applicationContext, activeController)
            }
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            serviceScope.launch {
                syncFromControllerSuspend(applicationContext, activeController)
            }
        }

        override fun onSessionDestroyed() {
            attachController(null)
            serviceScope.launch {
                MusicRepository.updatePlayingFlag(applicationContext, false)
                YtmGlanceWidget().updateAll(applicationContext)
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        try {
            val manager = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            mediaSessionManager = manager
            val component = ComponentName(this, MusicListenerService::class.java)
            manager.addOnActiveSessionsChangedListener(sessionsChangedListener, component, mainHandler)
            val ytm = manager.getActiveSessions(component)
                .firstOrNull { it.packageName == TrackConstants.YTM_PACKAGE }
            attachController(ytm)
            serviceScope.launch {
                syncFromControllerSuspend(applicationContext, ytm)
            }
        } catch (_: SecurityException) { }
    }

    override fun onListenerDisconnected() {
        detachListeners()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        detachListeners()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn?.packageName != TrackConstants.YTM_PACKAGE) return
        val ytm = getYtmController(applicationContext)
        attachController(ytm)
        serviceScope.launch {
            syncFromControllerSuspend(applicationContext, ytm)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn?.packageName != TrackConstants.YTM_PACKAGE) return
        serviceScope.launch {
            // Ne passe en pause que si la lecture est réellement arrêtée
            val controller = getYtmController(applicationContext)
            val state = controller?.playbackState?.state
            val stillActive = state == PlaybackState.STATE_PLAYING ||
                state == PlaybackState.STATE_BUFFERING ||
                state == PlaybackState.STATE_CONNECTING
            if (!stillActive) {
                MusicRepository.updatePlayingFlag(applicationContext, false)
                YtmGlanceWidget().updateAll(applicationContext)
            }
        }
    }

    private fun attachController(controller: MediaController?) {
        if (activeController?.sessionToken == controller?.sessionToken) return
        try {
            activeController?.unregisterCallback(controllerCallback)
        } catch (_: Exception) { }
        activeController = controller
        try {
            controller?.registerCallback(controllerCallback, mainHandler)
        } catch (_: Exception) { }
    }

    private fun detachListeners() {
        attachController(null)
        try {
            mediaSessionManager?.removeOnActiveSessionsChangedListener(sessionsChangedListener)
        } catch (_: Exception) { }
        mediaSessionManager = null
    }

    companion object {
        fun getYtmController(context: Context): MediaController? {
            return try {
                val manager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
                val component = ComponentName(context, MusicListenerService::class.java)
                manager.getActiveSessions(component)
                    .firstOrNull { it.packageName == TrackConstants.YTM_PACKAGE }
            } catch (_: Exception) {
                null
            }
        }

        fun isActivelyPlaying(state: Int?): Boolean =
            state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING

        fun togglePlayPause(context: Context): Boolean? {
            val controller = getYtmController(context) ?: return null
            val playing = isActivelyPlaying(controller.playbackState?.state)
            if (playing) {
                controller.transportControls.pause()
            } else {
                controller.transportControls.play()
            }
            return !playing
        }

        suspend fun syncWithActiveMediaSessionSuspend(context: Context): Boolean {
            val controller = getYtmController(context)
            return syncFromControllerSuspend(context.applicationContext, controller)
        }

        private suspend fun syncFromControllerSuspend(
            context: Context,
            controller: MediaController?
        ): Boolean {
            if (controller == null) return false
            val meta = try {
                controller.metadata
            } catch (_: Exception) {
                null
            } ?: return false

            val rawTitle = meta.getString(MediaMetadata.METADATA_KEY_TITLE)
                ?: meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
                ?: return false
            val rawArtist = meta.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                ?: meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
                ?: ""

            val (title, artist) = if (rawArtist.isBlank()) {
                val split = TrackUtils.splitArtistAndTitle(rawTitle)
                if (split != null) split.second to split.first else rawTitle to TrackConstants.UNKNOWN_ARTIST
            } else {
                rawTitle to rawArtist
            }

            val playing = try {
                isActivelyPlaying(controller.playbackState?.state)
            } catch (_: Exception) {
                false
            }

            val normKey = TrackUtils.normalizeTrackKey(title, artist)
            val (prevKey, hasPrevCover, _) = MusicRepository.getCurrentTrackKeyAndCoverStatus(context)
            val isSameTrack = prevKey == normKey

            val directBmp = try {
                meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                    ?: meta.getBitmap(MediaMetadata.METADATA_KEY_ART)
                    ?: meta.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
            } catch (_: Exception) {
                null
            }

            val coverUpdate: CoverUpdate = when {
                directBmp != null && !directBmp.isRecycled -> {
                    if (isSameTrack && hasPrevCover) CoverUpdate.Keep else CoverUpdate.Provided(directBmp)
                }
                isSameTrack && hasPrevCover -> CoverUpdate.Keep
                else -> {
                    val uriStr = meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
                        ?: meta.getString(MediaMetadata.METADATA_KEY_ART_URI)
                    val loaded = resolveCoverFromUri(context, uriStr)
                    when {
                        loaded != null -> CoverUpdate.Provided(loaded)
                        !isSameTrack -> CoverUpdate.Clear
                        else -> CoverUpdate.Keep
                    }
                }
            }

            val changed = MusicRepository.savePlaybackState(
                context = context,
                title = title,
                artist = artist,
                playing = playing,
                coverUpdate = coverUpdate
            )
            if (changed) {
                YtmGlanceWidget().updateAll(context)
            }
            return changed
        }

        private suspend fun resolveCoverFromUri(context: Context, uriString: String?): Bitmap? {
            if (uriString.isNullOrBlank()) return null
            return try {
                val uri = Uri.parse(uriString)
                when (uri.scheme?.lowercase()) {
                    "http", "https" -> MusicRepository.downloadBitmapFromUrl(uriString)
                    "content", "file" -> context.contentResolver.openInputStream(uri)?.use { stream ->
                        BitmapFactory.decodeStream(stream)
                    }
                    else -> null
                }
            } catch (_: Exception) {
                null
            }
        }
    }
}
