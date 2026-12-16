package com.ytm.cmdwidget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.*
import androidx.glance.text.FontFamily
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay

class YtmWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = YtmGlanceWidget()
}

class YtmGlanceWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val activeStyle = MusicRepository.getActiveStyle(context)
        val isLiked = MusicRepository.isCurrentLiked(context)
        val pendingDislike = MusicRepository.getPendingDislike(context)
        val suggestions = MusicRepository.fetchSuggestionsForStyle(context, activeStyle)

        val coverBitmaps = coroutineScope {
            suggestions.map { track ->
                async(Dispatchers.IO) {
                    track to MusicRepository.fetchSquareAlbumArt(track)
                }
            }.awaitAll()
        }

        provideContent {
            WidgetContent(
                activeStyle = activeStyle,
                isLiked = isLiked,
                pendingDislike = pendingDislike,
                suggestionsWithArt = coverBitmaps
            )
        }
    }

    @Composable
    private fun WidgetContent(
        activeStyle: String,
        isLiked: Boolean,
        pendingDislike: String?,
        suggestionsWithArt: List<Pair<TrackSuggestion, Bitmap?>>
    ) {
        val cmdGreen = Color(0xFF38B05A)
        val cmdGreenDim = Color(0x2638B05A)
        val textPrimary = Color(0xFFF4F4F4)
        val textMuted = Color(0xFF888888)
        val cardSurface = Color(MusicRepository.ambientColor)
        val pillDark = Color(0xFF161616)
        val borderSubtle = Color(0xFF2C2C2C)

        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(Color.Transparent)
                .padding(2.dp)
        ) {
            Box(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .background(borderSubtle)
                    .cornerRadius(24.dp)
                    .padding(1.dp)
            ) {
                Column(
                    modifier = GlanceModifier
                        .fillMaxWidth()
                        .background(cardSurface)
                        .cornerRadius(23.dp)
                        .padding(12.dp)
                ) {
                    if (pendingDislike != null) {
                        Column(
                            modifier = GlanceModifier
                                .fillMaxWidth()
                                .background(Color(0xFF0C0C0C))
                                .cornerRadius(14.dp)
                                .padding(10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "[ EXCLURE CE MORCEAU ? ]",
                                style = TextStyle(
                                    color = ColorProvider(cmdGreen),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace
                                )
                            )
                            Spacer(modifier = GlanceModifier.height(4.dp))
                            Text(
                                text = MusicRepository.currentTitle,
                                maxLines = 1,
                                style = TextStyle(
                                    color = ColorProvider(textPrimary),
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            )
                            Spacer(modifier = GlanceModifier.height(8.dp))
                            Row(
                                modifier = GlanceModifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Box(
                                    modifier = GlanceModifier
                                        .background(pillDark)
                                        .cornerRadius(8.dp)
                                        .padding(horizontal = 14.dp, vertical = 6.dp)
                                        .clickable(actionRunCallback<CancelDislikeAction>())
                                ) {
                                    Text(
                                        text = "ANNULER",
                                        style = TextStyle(
                                            color = ColorProvider(textMuted),
                                            fontSize = 10.sp,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    )
                                }
                                Spacer(modifier = GlanceModifier.width(10.dp))
                                Box(
                                    modifier = GlanceModifier
                                        .background(cmdGreen)
                                        .cornerRadius(8.dp)
                                        .padding(horizontal = 14.dp, vertical = 6.dp)
                                        .clickable(actionRunCallback<ConfirmDislikeAction>())
                                ) {
                                    Text(
                                        text = "MASQUER",
                                        style = TextStyle(
                                            color = ColorProvider(Color.Black),
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    )
                                }
                            }
                        }
                    } else {
                        Row(
                            modifier = GlanceModifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = GlanceModifier
                                    .background(cmdGreenDim)
                                    .cornerRadius(6.dp)
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = "● ${activeStyle.uppercase()}",
                                    style = TextStyle(
                                        color = ColorProvider(cmdGreen),
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace
                                    )
                                )
                            }

                            Spacer(modifier = GlanceModifier.defaultWeight())

                            Box(
                                modifier = GlanceModifier
                                    .background(if (isLiked) cmdGreenDim else pillDark)
                                    .cornerRadius(8.dp)
                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                                    .clickable(actionRunCallback<ToggleLikeAction>())
                            ) {
                                Text(
                                    text = if (isLiked) "♥" else "♡",
                                    style = TextStyle(
                                        color = ColorProvider(if (isLiked) cmdGreen else textMuted),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                )
                            }

                            Spacer(modifier = GlanceModifier.width(6.dp))

                            Box(
                                modifier = GlanceModifier
                                    .background(pillDark)
                                    .cornerRadius(8.dp)
                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                                    .clickable(actionRunCallback<RequestDislikeAction>())
                            ) {
                                Text(
                                    text = "✕",
                                    style = TextStyle(
                                        color = ColorProvider(textMuted),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace
                                    )
                                )
                            }
                        }

                        Spacer(modifier = GlanceModifier.height(8.dp))

                        Row(
                            modifier = GlanceModifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val cover = MusicRepository.currentCover
                            if (cover != null) {
                                Image(
                                    provider = ImageProvider(cover),
                                    contentDescription = "Jaquette",
                                    modifier = GlanceModifier
                                        .size(62.dp)
                                        .cornerRadius(14.dp)
                                )
                            } else {
                                Box(
                                    modifier = GlanceModifier
                                        .size(62.dp)
                                        .background(Color(0xFF0A0A0A))
                                        .cornerRadius(14.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "YTM",
                                        style = TextStyle(
                                            color = ColorProvider(cmdGreen),
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    )
                                }
                            }

                            Spacer(modifier = GlanceModifier.width(12.dp))

                            Column(modifier = GlanceModifier.defaultWeight()) {
                                Text(
                                    text = MusicRepository.currentTitle,
                                    maxLines = 1,
                                    style = TextStyle(
                                        color = ColorProvider(textPrimary),
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace
                                    )
                                )
                                Text(
                                    text = MusicRepository.currentArtist,
                                    maxLines = 1,
                                    style = TextStyle(
                                        color = ColorProvider(textMuted),
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                )

                                Spacer(modifier = GlanceModifier.height(5.dp))

                                Row(
                                    modifier = GlanceModifier
                                        .fillMaxWidth()
                                        .height(2.dp)
                                        .background(Color(0xFF2E2E2E))
                                ) {
                                    Box(
                                        modifier = GlanceModifier
                                            .width(90.dp)
                                            .height(2.dp)
                                            .background(cmdGreen)
                                    ) {}
                                }

                                Spacer(modifier = GlanceModifier.height(7.dp))

                                Row(
                                    modifier = GlanceModifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    ControlPill("<<", pillDark, textPrimary, actionRunCallback<PrevAction>())
                                    Spacer(modifier = GlanceModifier.width(6.dp))
                                    ControlPill(
                                        if (MusicRepository.isPlaying) "PAUSE" else "PLAY",
                                        cmdGreen,
                                        Color.Black,
                                        actionRunCallback<PlayPauseAction>()
                                    )
                                    Spacer(modifier = GlanceModifier.width(6.dp))
                                    ControlPill(">>", pillDark, textPrimary, actionRunCallback<NextAction>())
                                    Spacer(modifier = GlanceModifier.width(6.dp))
                                    ControlPill("↻", pillDark, cmdGreen, actionRunCallback<RefreshSuggestionsAction>())
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = GlanceModifier.height(6.dp))

            Box(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .background(borderSubtle)
                    .cornerRadius(24.dp)
                    .padding(1.dp)
            ) {
                Column(
                    modifier = GlanceModifier
                        .fillMaxWidth()
                        .background(cardSurface)
                        .cornerRadius(23.dp)
                        .padding(10.dp)
                ) {
                    Row(
                        modifier = GlanceModifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val shortNames = mapOf(
                            "Metal" to "METAL",
                            "Rock classique" to "ROCK",
                            "Jazz" to "JAZZ",
                            "Electro" to "ELECTRO",
                            "Variété française" to "FR"
                        )
                        MusicRepository.STYLES.forEachIndexed { idx, style ->
                            val selected = style == activeStyle
                            Box(
                                modifier = GlanceModifier
                                    .defaultWeight()
                                    .background(if (selected) cmdGreen else pillDark)
                                    .cornerRadius(8.dp)
                                    .padding(vertical = 6.dp)
                                    .clickable(
                                        actionRunCallback<SelectStyleAction>(
                                            actionParametersOf(STYLE_KEY to style)
                                        )
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = shortNames[style] ?: style,
                                    maxLines = 1,
                                    style = TextStyle(
                                        color = ColorProvider(if (selected) Color.Black else textMuted),
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace,
                                        textAlign = TextAlign.Center
                                    )
                                )
                            }
                            if (idx < MusicRepository.STYLES.lastIndex) {
                                Spacer(modifier = GlanceModifier.width(4.dp))
                            }
                        }
                    }

                    Spacer(modifier = GlanceModifier.height(8.dp))

                    Row(
                        modifier = GlanceModifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        suggestionsWithArt.take(4).forEachIndexed { idx, (track, bmp) ->
                            val query = MusicRepository.cleanTrackQuery(track.title, track.artist)
                            Box(
                                modifier = GlanceModifier
                                    .size(72.dp)
                                    .clickable(
                                        actionRunCallback<PlaySuggestionAction>(
                                            actionParametersOf(
                                                VIDEO_ID_KEY to track.videoId,
                                                QUERY_KEY to query
                                            )
                                        )
                                    )
                            ) {
                                if (bmp != null) {
                                    Image(
                                        provider = ImageProvider(bmp),
                                        contentDescription = track.title,
                                        modifier = GlanceModifier
                                            .fillMaxSize()
                                            .cornerRadius(12.dp)
                                    )
                                } else {
                                    Box(
                                        modifier = GlanceModifier
                                            .fillMaxSize()
                                            .background(pillDark)
                                            .cornerRadius(12.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "▶",
                                            style = TextStyle(color = ColorProvider(cmdGreen))
                                        )
                                    }
                                }
                            }
                            if (idx < 3) {
                                Spacer(modifier = GlanceModifier.defaultWeight())
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun ControlPill(
        symbol: String,
        bgColor: Color,
        fgColor: Color,
        action: androidx.glance.action.Action
    ) {
        Box(
            modifier = GlanceModifier
                .background(bgColor)
                .cornerRadius(8.dp)
                .padding(horizontal = 9.dp, vertical = 5.dp)
                .clickable(action),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = symbol,
                style = TextStyle(
                    color = ColorProvider(fgColor),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            )
        }
    }
}

val STYLE_KEY = ActionParameters.Key<String>("style_key")
val VIDEO_ID_KEY = ActionParameters.Key<String>("video_id_key")
val QUERY_KEY = ActionParameters.Key<String>("query_key")

private fun dispatchMediaButton(context: Context, keyCode: Int) {
    val controller = MusicListenerService.getYtmController(context)
    if (controller != null) {
        when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> MusicListenerService.togglePlayPause(context)
            KeyEvent.KEYCODE_MEDIA_NEXT -> controller.transportControls.skipToNext()
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> controller.transportControls.skipToPrevious()
        }
    } else {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val now = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
    }
}

class PlayPauseAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        MusicRepository.isPlaying = !MusicRepository.isPlaying
        dispatchMediaButton(context, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        YtmGlanceWidget().update(context, glanceId)
    }
}

class NextAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        dispatchMediaButton(context, KeyEvent.KEYCODE_MEDIA_NEXT)
        delay(500)
        MusicListenerService.syncWithActiveMediaSession(context)
    }
}

class PrevAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        dispatchMediaButton(context, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        delay(500)
        MusicListenerService.syncWithActiveMediaSession(context)
    }
}

class ToggleLikeAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        MusicRepository.toggleLikeCurrent(context)
        YtmGlanceWidget().update(context, glanceId)
    }
}

class RequestDislikeAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val key = "${MusicRepository.currentTitle.lowercase()}|${MusicRepository.currentArtist.lowercase()}"
        MusicRepository.setPendingDislike(context, key)
        YtmGlanceWidget().update(context, glanceId)
    }
}

class CancelDislikeAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        MusicRepository.setPendingDislike(context, null)
        YtmGlanceWidget().update(context, glanceId)
    }
}

class ConfirmDislikeAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val pending = MusicRepository.getPendingDislike(context)
        if (pending != null) {
            MusicRepository.confirmDislike(context, pending)
            dispatchMediaButton(context, KeyEvent.KEYCODE_MEDIA_NEXT)
            delay(500)
        }
        MusicListenerService.syncWithActiveMediaSession(context)
    }
}

class SelectStyleAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val style = parameters[STYLE_KEY] ?: return
        MusicRepository.setActiveStyle(context, style)
        YtmGlanceWidget().update(context, glanceId)
    }
}

class RefreshSuggestionsAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val style = MusicRepository.getActiveStyle(context)
        MusicRepository.fetchSuggestionsForStyle(context, style, forceRefresh = true)
        YtmGlanceWidget().update(context, glanceId)
    }
}

class PlaySuggestionAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val query = parameters[QUERY_KEY] ?: ""
        val videoId = parameters[VIDEO_ID_KEY] ?: return

        val controller = MusicListenerService.getYtmController(context)
        if (controller != null && query.isNotBlank()) {
            try {
                controller.transportControls.playFromSearch(query, Bundle())
                delay(800)
                MusicListenerService.syncWithActiveMediaSession(context)
                return
            } catch (_: Exception) { }
        }

        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://music.youtube.com/watch?v=$videoId")).apply {
            setPackage("com.google.android.apps.youtube.music")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) { }
    }
}
