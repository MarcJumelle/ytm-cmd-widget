package com.ytm.cmdwidget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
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

object NothingDotRenderer {
    fun renderDotText(text: String, textSizePx: Float, colorInt: Int, maxWidthPx: Int = 520): Bitmap {
        val srcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textSize = textSizePx
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        val rawW = srcPaint.measureText(text).toInt().coerceIn(20, maxWidthPx)
        val rawH = (textSizePx * 1.35f).toInt().coerceAtLeast(24)

        val srcBmp = Bitmap.createBitmap(rawW, rawH, Bitmap.Config.ARGB_8888)
        val srcCanvas = Canvas(srcBmp)
        srcCanvas.drawText(text, 0f, textSizePx, srcPaint)

        val outBmp = Bitmap.createBitmap(rawW, rawH, Bitmap.Config.ARGB_8888)
        val outCanvas = Canvas(outBmp)
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorInt
            style = Paint.Style.FILL
        }

        val step = (textSizePx / 9f).toInt().coerceIn(3, 5)
        val radius = step * 0.38f

        for (y in 0 until rawH step step) {
            for (x in 0 until rawW step step) {
                val pixel = srcBmp.getPixel(x, y)
                val alpha = android.graphics.Color.alpha(pixel)
                if (alpha > 90) {
                    outCanvas.drawCircle(x + step / 2f, y + step / 2f, radius, dotPaint)
                }
            }
        }
        srcBmp.recycle()
        return outBmp
    }
}

class YtmGlanceWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val activeStyle = MusicRepository.getActiveStyle(context)
        val isLiked = MusicRepository.isCurrentLiked(context)
        val pendingDislike = MusicRepository.getPendingDislike(context)

        // Relit les suggestions déjà enregistrées pour ce style (ne retire JAMAIS au hasard tout seul)
        var suggestions = MusicRepository.getDisplayedSlots(context, activeStyle)
        if (suggestions.isEmpty()) {
            suggestions = MusicRepository.generateAndSaveSuggestions(context, activeStyle, forceNetwork = false)
        }

        val coverBitmaps = coroutineScope {
            suggestions.map { track ->
                async(Dispatchers.IO) {
                    track to MusicRepository.getOrFetchSquareAlbumArt(context, track)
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
        val cmdGreenDim = Color(0x2238B05A)
        val textPrimary = Color(0xFFF5F5F5)
        val textMuted = Color(0xFF8A8A8A)
        val cardSurface = Color(MusicRepository.ambientColor)
        val pillDark = Color(0xFF141414)
        val borderSubtle = Color(0xFF2E2E2E)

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
                        .padding(10.dp)
                ) {
                    if (pendingDislike != null) {
                        Column(
                            modifier = GlanceModifier
                                .fillMaxWidth()
                                .background(Color(0xFF0A0A0A))
                                .cornerRadius(14.dp)
                                .padding(8.dp),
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
                            Spacer(modifier = GlanceModifier.height(6.dp))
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

                        Spacer(modifier = GlanceModifier.height(6.dp))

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
                                val dotTitleBmp = NothingDotRenderer.renderDotText(
                                    text = MusicRepository.currentTitle.uppercase(),
                                    textSizePx = 32f,
                                    colorInt = android.graphics.Color.parseColor("#F5F5F5")
                                )
                                Image(
                                    provider = ImageProvider(dotTitleBmp),
                                    contentDescription = MusicRepository.currentTitle,
                                    modifier = GlanceModifier.height(16.dp)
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

                                Text(
                                    text = "····································",
                                    maxLines = 1,
                                    style = TextStyle(
                                        color = ColorProvider(cmdGreen),
                                        fontSize = 9.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                )

                                Spacer(modifier = GlanceModifier.height(4.dp))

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
            // BLOC 2 : STYLES + 4 POCHETTES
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
                    Row(
                        modifier = GlanceModifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StyleChip("METAL", activeStyle == "Metal", cmdGreen, pillDark, textMuted, actionRunCallback<SelectMetalAction>())
                        Spacer(modifier = GlanceModifier.width(4.dp))
                        StyleChip("ROCK", activeStyle == "Rock classique", cmdGreen, pillDark, textMuted, actionRunCallback<SelectRockAction>())
                        Spacer(modifier = GlanceModifier.width(4.dp))
                        StyleChip("JAZZ", activeStyle == "Jazz", cmdGreen, pillDark, textMuted, actionRunCallback<SelectJazzAction>())
                        Spacer(modifier = GlanceModifier.width(4.dp))
                        StyleChip("ELECTRO", activeStyle == "Electro", cmdGreen, pillDark, textMuted, actionRunCallback<SelectElectroAction>())
                        Spacer(modifier = GlanceModifier.width(4.dp))
                        StyleChip("FR", activeStyle == "Variété française", cmdGreen, pillDark, textMuted, actionRunCallback<SelectFrAction>())
                    }

                    Spacer(modifier = GlanceModifier.height(8.dp))

                    Row(
                        modifier = GlanceModifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CoverSlot(suggestionsWithArt.getOrNull(0), pillDark, cmdGreen, actionRunCallback<PlaySlot0Action>())
                        Spacer(modifier = GlanceModifier.defaultWeight())
                        CoverSlot(suggestionsWithArt.getOrNull(1), pillDark, cmdGreen, actionRunCallback<PlaySlot1Action>())
                        Spacer(modifier = GlanceModifier.defaultWeight())
                        CoverSlot(suggestionsWithArt.getOrNull(2), pillDark, cmdGreen, actionRunCallback<PlaySlot2Action>())
                        Spacer(modifier = GlanceModifier.defaultWeight())
                        CoverSlot(suggestionsWithArt.getOrNull(3), pillDark, cmdGreen, actionRunCallback<PlaySlot3Action>())
                    }
                }
            }
        }
    }

    @Composable
    private fun RowScope.StyleChip(
        label: String,
        selected: Boolean,
        cmdGreen: Color,
        pillDark: Color,
        textMuted: Color,
        action: androidx.glance.action.Action
    ) {
        Box(
            modifier = GlanceModifier
                .defaultWeight()
                .background(if (selected) cmdGreen else pillDark)
                .cornerRadius(8.dp)
                .padding(vertical = 8.dp)
                .clickable(action),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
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
    }

    @Composable
    private fun CoverSlot(
        item: Pair<TrackSuggestion, Bitmap?>?,
        pillDark: Color,
        cmdGreen: Color,
        action: androidx.glance.action.Action
    ) {
        val bmp = item?.second
        Box(
            modifier = GlanceModifier
                .size(66.dp)
                .clickable(action)
        ) {
            if (bmp != null) {
                Image(
                    provider = ImageProvider(bmp),
                    contentDescription = item?.first?.title ?: "Morceau",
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
        delay(550)
        MusicListenerService.syncWithActiveMediaSession(context)
        YtmGlanceWidget().updateAll(context)
    }
}

class PrevAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        dispatchMediaButton(context, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        delay(550)
        MusicListenerService.syncWithActiveMediaSession(context)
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
            delay(550)
        }
        MusicListenerService.syncWithActiveMediaSession(context)
        YtmGlanceWidget().updateAll(context)
    }
}

private suspend fun switchStyleAndUpdate(context: Context, newStyle: String) {
    MusicRepository.setActiveStyle(context, newStyle)
    MusicRepository.generateAndSaveSuggestions(context, newStyle, forceNetwork = false)
    YtmGlanceWidget().updateAll(context)
}

class SelectMetalAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        switchStyleAndUpdate(context, "Metal")
    }
}

class SelectRockAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        switchStyleAndUpdate(context, "Rock classique")
    }
}

class SelectJazzAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        switchStyleAndUpdate(context, "Jazz")
    }
}

class SelectElectroAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        switchStyleAndUpdate(context, "Electro")
    }
}

class SelectFrAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        switchStyleAndUpdate(context, "Variété française")
    }
}

class RefreshSuggestionsAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val style = MusicRepository.getActiveStyle(context)
        MusicRepository.generateAndSaveSuggestions(context, style, forceNetwork = true)
        YtmGlanceWidget().updateAll(context)
    }
}

// Lit le slot persistant sur disque (ne dépend plus jamais d'une variable RAM volatile)
private suspend fun triggerSlotPlayback(context: Context, index: Int) {
    val activeStyle = MusicRepository.getActiveStyle(context)
    val savedSlots = MusicRepository.getDisplayedSlots(context, activeStyle)
    val track = savedSlots.getOrNull(index)
        ?: MusicRepository.getFallbackTracksByStyle(activeStyle).getOrNull(index)
        ?: return

    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://music.youtube.com/watch?v=${track.videoId}")).apply {
        setPackage("com.google.android.apps.youtube.music")
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }
    try {
        context.startActivity(intent)
    } catch (_: Exception) {
        val fallbackIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://music.youtube.com/watch?v=${track.videoId}")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(fallbackIntent)
    }
}

class PlaySlot0Action : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        triggerSlotPlayback(context, 0)
    }
}

class PlaySlot1Action : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        triggerSlotPlayback(context, 1)
    }
}

class PlaySlot2Action : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        triggerSlotPlayback(context, 2)
    }
}

class PlaySlot3Action : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        triggerSlotPlayback(context, 3)
    }
}
