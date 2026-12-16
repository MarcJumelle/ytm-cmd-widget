package com.ytm.cmdwidget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.AudioManager
import android.net.Uri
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

class YtmWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = YtmGlanceWidget()
}

class YtmGlanceWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        MusicListenerService.syncWithActiveMediaSession(context)
        val activeStyle = MusicRepository.getActiveStyle(context)
        val isLiked = MusicRepository.isCurrentLiked(context)
        val pendingDislike = MusicRepository.getPendingDislike(context)
        val suggestions = MusicRepository.fetchSuggestionsForStyle(context, activeStyle)

        val coverBitmaps = suggestions.map { track ->
            track to MusicRepository.downloadBitmap(track.coverUrl)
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
        val cmdGreenDim = Color(0x2438B05A)
        val textPrimary = Color(0xFFF5F5F5)
        val textMuted = Color(0xFF8A8A8A)
        val cardSurface = Color(MusicRepository.ambientColor)
        val pillDark = Color(0xFF1A1A1A)
        val borderSubtle = Color(0xFF2B2B2B)

        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(Color.Transparent)
                .padding(2.dp)
        ) {
            // ==========================================
            // BLOC 1 : LECTEUR NOTHING OS / CMD (HAUT)
            // ==========================================
            Box(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .background(borderSubtle)
                    .cornerRadius(22.dp)
                    .padding(1.dp)
            ) {
                Column(
                    modifier = GlanceModifier
                        .fillMaxWidth()
                        .background(cardSurface)
                        .cornerRadius(21.dp)
                        .padding(12.dp)
                ) {
                    if (pendingDislike != null) {
                        Column(
                            modifier = GlanceModifier
                                .fillMaxWidth()
                                .background(Color(0xFF0E0E0E))
                                .cornerRadius(14.dp)
                                .padding(10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "[ MASQUER CE TITRE ? ]",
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
                                        text = "CONFIRMER",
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
                        // Ligne supérieure : Badge style + Coeur + Dislike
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

                        // Pochette + Infos + Contrôles tactiles larges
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
                                        .size(58.dp)
                                        .cornerRadius(12.dp)
                                )
                            } else {
                                Box(
                                    modifier = GlanceModifier
                                        .size(58.dp)
                                        .background(Color(0xFF0A0A0A))
                                        .cornerRadius(12.dp),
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

                            Spacer(modifier = GlanceModifier.width(10.dp))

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

            // ==========================================
            // BLOC 2 : STYLES + 4 POCHETTES (BAS)
            // ==========================================
            Box(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .background(borderSubtle)
                    .cornerRadius(22.dp)
                    .padding(1.dp)
            ) {
                Column(
                    modifier = GlanceModifier
                        .fillMaxWidth()
                        .background(cardSurface)
                        .cornerRadius(21.dp)
                        .padding(10.dp)
                ) {
                    // Sélecteur de style réparti sur toute la largeur (zones tactiles larges)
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

                    // 4 pochettes carrées côte à côte
                    Row(
                        modifier = GlanceModifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        suggestionsWithArt.take(4).forEachIndexed { idx, (track, bmp) ->
                            Box(
                                modifier = GlanceModifier
                                    .defaultWeight()
                                    .height(64.dp)
                                    .clickable(
                                        actionRunCallback<PlaySuggestionAction>(
                                            actionParametersOf(VIDEO_ID_KEY to track.videoId)
                                        )
                                    )
                            ) {
                                if (bmp != null) {
                                    Image(
                                        provider = ImageProvider(bmp),
                                        contentDescription = track.title,
                                        modifier = GlanceModifier
                                            .fillMaxSize()
                                            .cornerRadius(10.dp)
                                    )
                                } else {
                                    Box(
                                        modifier = GlanceModifier
                                            .fillMaxSize()
                                            .background(pillDark)
                                            .cornerRadius(10.dp),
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
                                Spacer(modifier = GlanceModifier.width(6.dp))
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

// Envoie la commande via MediaController ET via AudioManager (secours universel Samsung)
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
        YtmGlanceWidget().updateAll(context)
    }
}

class NextAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        dispatchMediaButton(context, KeyEvent.KEYCODE_MEDIA_NEXT)
        YtmGlanceWidget().updateAll(context)
    }
}

class PrevAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        dispatchMediaButton(context, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        YtmGlanceWidget().updateAll(context)
    }
}

class ToggleLikeAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        MusicRepository.toggleLikeCurrent(context)
        YtmGlanceWidget().updateAll(context)
    }
}

class RequestDislikeAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val key = "${MusicRepository.currentTitle.lowercase()}|${MusicRepository.currentArtist.lowercase()}"
        MusicRepository.setPendingDislike(context, key)
        YtmGlanceWidget().updateAll(context)
    }
}

class CancelDislikeAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        MusicRepository.setPendingDislike(context, null)
        YtmGlanceWidget().updateAll(context)
    }
}

class ConfirmDislikeAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val pending = MusicRepository.getPendingDislike(context)
        if (pending != null) {
            MusicRepository.confirmDislike(context, pending)
            dispatchMediaButton(context, KeyEvent.KEYCODE_MEDIA_NEXT)
        }
        YtmGlanceWidget().updateAll(context)
    }
}

class SelectStyleAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val style = parameters[STYLE_KEY] ?: return
        MusicRepository.setActiveStyle(context, style)
        YtmGlanceWidget().updateAll(context)
    }
}

class RefreshSuggestionsAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val style = MusicRepository.getActiveStyle(context)
        MusicRepository.fetchSuggestionsForStyle(context, style, forceRefresh = true)
        YtmGlanceWidget().updateAll(context)
    }
}

class PlaySuggestionAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val videoId = parameters[VIDEO_ID_KEY] ?: return
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://music.youtube.com/watch?v=$videoId")).apply {
            setPackage("com.google.android.apps.youtube.music")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://music.youtube.com/watch?v=$videoId")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(webIntent)
        }
    }
}
