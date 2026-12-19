package com.ytm.cmdwidget

import android.app.SearchManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore

enum class YtmPlayResult {
    SENT_BACKGROUND,
    OPENED_APP,
    FAILED
}

object YtmPlaybackController {
    private const val YTM_PACKAGE = "com.google.android.apps.youtube.music"

    fun playOrOpen(
        context: Context,
        title: String,
        artist: String,
        videoId: String? = null,
        listenerServiceClass: Class<*> = MusicListenerService::class.java
    ): YtmPlayResult {
        val cleanTitle = title.trim()
        val cleanArtist = artist.trim()
        val query = listOf(cleanArtist, cleanTitle)
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .trim()

        if (query.isBlank() && videoId.isNullOrBlank()) {
            return YtmPlayResult.FAILED
        }

        // 1. Si YT Music a déjà une session média active -> lecture silencieuse en arrière-plan
        val activeController = findActiveYtmController(context, listenerServiceClass)
        if (activeController != null && canSendBackgroundSearch(activeController)) {
            val extras = Bundle().apply {
                putString(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/audio")
                if (cleanArtist.isNotBlank()) putString(MediaStore.EXTRA_MEDIA_ARTIST, cleanArtist)
                if (cleanTitle.isNotBlank()) putString(MediaStore.EXTRA_MEDIA_TITLE, cleanTitle)
            }
            val sent = runCatching {
                activeController.transportControls.playFromSearch(query, extras)
            }.isSuccess
            if (sent) return YtmPlayResult.SENT_BACKGROUND
        }

        // 2. Sinon (1ère fois / YT Music fermé) -> ouverture directe dans YT Music
        return if (openYouTubeMusic(context, query, cleanArtist, cleanTitle, videoId)) {
            YtmPlayResult.OPENED_APP
        } else {
            YtmPlayResult.FAILED
        }
    }

    private fun findActiveYtmController(
        context: Context,
        listenerServiceClass: Class<*>
    ): MediaController? {
        if (!isNotificationListenerEnabled(context)) return null
        val msm = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
            ?: return null
        val component = ComponentName(context, listenerServiceClass)
        return runCatching {
            msm.getActiveSessions(component).firstOrNull { it.packageName == YTM_PACKAGE }
        }.getOrNull()
    }

    private fun canSendBackgroundSearch(controller: MediaController): Boolean {
        val state = controller.playbackState ?: return false
        if (state.state == PlaybackState.STATE_ERROR || state.state == PlaybackState.STATE_NONE) {
            return false
        }
        val actions = state.actions
        return actions == 0L || (actions and PlaybackState.ACTION_PLAY_FROM_SEARCH) != 0L
    }

    private fun openYouTubeMusic(
        context: Context,
        query: String,
        artist: String,
        title: String,
        videoId: String?
    ): Boolean {
        val pm = context.packageManager

        if (!videoId.isNullOrBlank()) {
            val viewIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://music.youtube.com/watch?v=${videoId.trim()}")
            ).apply {
                setPackage(YTM_PACKAGE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (runCatching { context.startActivity(viewIntent) }.isSuccess) return true
        }

        val searchIntent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
            setPackage(YTM_PACKAGE)
            putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/audio")
            if (artist.isNotBlank()) putExtra(MediaStore.EXTRA_MEDIA_ARTIST, artist)
            if (title.isNotBlank()) putExtra(MediaStore.EXTRA_MEDIA_TITLE, title)
            putExtra(SearchManager.QUERY, query)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (searchIntent.resolveActivity(pm) != null &&
            runCatching { context.startActivity(searchIntent) }.isSuccess
        ) {
            return true
        }

        val launchIntent = pm.getLaunchIntentForPackage(YTM_PACKAGE)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } ?: return false
        return runCatching { context.startActivity(launchIntent) }.isSuccess
    }
}
