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
import android.text.TextPaint
import android.text.TextUtils
import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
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
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.*
import androidx.glance.state.PreferencesGlanceStateDefinition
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
    private var cachedKey: String = ""
    private var cachedBitmap: Bitmap? = null

    fun getOrRenderDotText(text: String, textSizePx: Float, colorInt: Int, maxWidthPx: Int = 560): Bitmap {
        val key = "$text|$textSizePx|$colorInt|$maxWidthPx"
        cachedBitmap?.let { bmp ->
            if (cachedKey == key && !bmp.isRecycled) return bmp
        }

        val srcPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textSize = textSizePx
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        val ellipsized = TextUtils.ellipsize(text, srcPaint, maxWidthPx.toFloat(), TextUtils.TruncateAt.END).toString()
        val rawW = srcPaint.measureText(ellipsized).toInt().coerceIn(20, maxWidthPx)
        val rawH = (textSizePx * 1.35f).toInt().coerceAtLeast(28)

        val srcBmp = Bitmap.createBitmap(rawW, rawH, Bitmap.Config.ARGB_8888)
        Canvas(srcBmp).drawText(ellipsized, 0f, textSizePx, srcPaint)

        val outBmp = Bitmap.createBitmap(rawW, rawH, Bitmap.Config.ARGB_8888)
        val outCanvas = Canvas(outBmp)
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorInt
            style = Paint.Style.FILL
        }

        // Points bien séparés pour un rendu matriciel net sur Samsung One UI
        val step = (textSizePx / 7f).toInt().coerceIn(5, 6)
        val radius = step * 0.34f

        for (y in 0 until rawH step step) {
            for (x in 0 until rawW step step) {
                if (android.graphics.Color.alpha(srcBmp.getPixel(x, y)) > 90) {
                    outCanvas.drawCircle(x + step / 2f, y + step / 2f, radius, dotPaint)
                }
            }
        }
        srcBmp.recycle()

        cachedKey = key
        cachedBitmap = outBmp
        return outBmp
    }
}

class YtmGlanceWidget : GlanceAppWidget() {

    override val stateDefinition = PreferencesGlanceStateDefinition

    companion object {
        val GLANCE_STYLE_KEY = stringPreferencesKey("glance_active_style")
        val GLANCE_SLOTS_KEY = stringPreferencesKey("glance_slots_json")
        val GLANCE_TICK_KEY = stringPreferencesKey("glance_render_tick")
    }

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val snapshot = MusicRepository.loadPlaybackSnapshot(context)
        val currentGlancePrefs = try {
            getAppWidgetState(context, PreferencesGlanceStateDefinition, id)
        } catch (_: Exception) {
            null
        }

        val activeStyle = currentGlancePrefs?.get(GLANCE_STYLE_KEY)
            ?: MusicRepository.getActiveStyle(context)

        var suggestions = MusicRepository.parseTracksFromJson(currentGlancePrefs?.get(GLANCE_SLOTS_KEY))
        if (suggestions.isEmpty()) {
            suggestions = MusicRepository.getDisplayedSlots(context, activeStyle)
        }
        if (suggestions.isEmpty()) {
            suggestions = MusicRepository.generateAndSaveSuggestions(context, activeStyle, forceNetwork = false)
        }

        val coverBitmaps = coroutineScope {
            suggestions.take(4).map { track ->
                async(Dispatchers.IO) {
                    track to MusicRepository.getOrFetchSquareAlbumArt(context, track)
                }
            }.awaitAll()
        }

        val dotTitleBmp = NothingDotRenderer.getOrRenderDotText(
            text = snapshot.title.uppercase(),
            textSizePx = 42f,
            colorInt = android.graphics.Color.parseColor("#F5F5F5")
        )

        val isLiked = MusicRepository.isCurrentLiked(context)
        val pendingDislike = MusicRepository.getPendingDislike(context)

        provideContent {
            val prefs = currentState<Preferences>()
            val reactiveStyle = prefs[GLANCE_STYLE_KEY] ?: activeStyle
            val renderTick = prefs[GLANCE_TICK_KEY] ?: "0"

            WidgetContent(
                snapshot = snapshot,
                activeStyle = reactiveStyle,
                renderTick = renderTick,
                dotTitleBmp = dotTitleBmp,
                isLiked = isLiked,
                pendingDislike = pendingDislike,
                suggestionsWithArt = coverBitmaps
            )
        }
    }

    @Composable
    private fun WidgetContent(
        snapshot: PlaybackSnapshot,
        activeStyle: String,
        renderTick: String,
        dotTitleBmp: Bitmap,
        isLiked: Boolean,
        pendingDislike: String?,
        suggestionsWithArt: List<Pair<TrackSuggestion, Bitmap?>>
    ) {
        val cmdGreen = Color(0xFF38B05A)
        val cmdGreenDim = Color(0x2238B05A)
        val textPrimary = Color(0xFFF5F5F5)
        val textMuted = Color(0xFF8A8A8A)
        val cardSurface = Color(snapshot.ambientColor)
        val pillDark = Color(0xFF141414)
        val borderSubtle = Color(0xFF2E2E2E)

        Column(
            modifier = GlanceModifier
                .fillMaxWidth()
                .wrapContentHeight()
                .background(Color.Transparent)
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
                                text = snapshot.title,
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
                            Box(
                                modifier = GlanceModifier
                                    .size(62.dp)
                                    .background(if (snapshot.isPlaying) cmdGreen else Color.Transparent)
                                    .cornerRadius(13.dp)
                                    .padding(1.dp)
                            ) {
                                if (snapshot.cover != null) {
                                    Image(
                                        provider = ImageProvider(snapshot.cover),
                                        contentDescription = "Jaquette_${snapshot.title}",
                                        contentScale = ContentScale.Crop,
                                        modifier = GlanceModifier
                                            .fillMaxSize()
                                            .cornerRadius(12.dp)
                                    )
                                } else {
                                    Box(
                                        modifier = GlanceModifier
                                            .fillMaxSize()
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
                            }

                            Spacer(modifier = GlanceModifier.width(10.dp))

                            Column(modifier = GlanceModifier.defaultWeight()) {
                                Image(
                                    provider = ImageProvider(dotTitleBmp),
                                    contentDescription = snapshot.title,
                                    modifier = GlanceModifier.height(18.dp)
                                )

                                Text(
                                    text = snapshot.artist,
                                    maxLines = 1,
                                    style = TextStyle(
                                        color = ColorProvider(textMuted),
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                )

                                Text(
                                    text = "············································",
                                    maxLines = 1,
                                    style = TextStyle(
                                        color = ColorProvider(cmdGreen),
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                )

                                Spacer(modifier = GlanceModifier.height(5.dp))

                                Row(
                                    modifier = GlanceModifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    ControlPill("<<", pillDark, textPrimary, actionRunCallback<PrevAction>())
                                    Spacer(modifier = GlanceModifier.width(8.dp))
                                    ControlPill(
                                        if (snapshot.isPlaying) "PAUSE" else "PLAY",
                                        cmdGreen,
                                        Color.Black,
                                        actionRunCallback<PlayPauseAction>()
                                    )
                                    Spacer(modifier = GlanceModifier.width(8.dp))
                                    ControlPill(">>", pillDark, textPrimary, actionRunCallback<NextAction>())
                                    Spacer(modifier = GlanceModifier.defaultWeight())
                                    ControlPill("↻", pillDark, cmdGreen, actionRunCallback<RefreshSuggestionsAction>(), fontSizeSp = 12)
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
                        CoverSlot(suggestionsWithArt.getOrNull(0), renderTick, pillDark, cmdGreen, actionRunCallback<PlaySlot0Action>())
                        Spacer(modifier = GlanceModifier.defaultWeight())
                        CoverSlot(suggestionsWithArt.getOrNull(1), renderTick, pillDark, cmdGreen, actionRunCallback<PlaySlot1Action>())
                        Spacer(modifier = GlanceModifier.defaultWeight())
                        CoverSlot(suggestionsWithArt.getOrNull(2), renderTick, pillDark, cmdGreen, actionRunCallback<PlaySlot2Action>())
                        Spacer(modifier = GlanceModifier.defaultWeight())
                        CoverSlot(suggestionsWithArt.getOrNull(3), renderTick, pillDark, cmdGreen, actionRunCallback<PlaySlot3Action>())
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
                .padding(vertical = 7.dp)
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
        renderTick: String,
        pillDark: Color,
        cmdGreen: Color,
        action: androidx.glance.action.Action
    ) {
        val bmp = item?.second
        val cacheKey = "${item?.first?.videoId ?: "empty"}_$renderTick"
        Box(
            modifier = GlanceModifier
                .size(64.dp)
                .clickable(action)
        ) {
            if (bmp != null) {
                Image(
                    provider = ImageProvider(bmp),
                    contentDescription = cacheKey,
                    contentScale = ContentScale.Crop,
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
        action: androidx.glance.action.Action,
        fontSizeSp: Int = 10
    ) {
        Box(
            modifier = GlanceModifier
                .background(bgColor)
                .cornerRadius(8.dp)
                .padding(horizontal = 11.dp, vertical = 5.dp)
                .clickable(action),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = symbol,
                style = TextStyle(
                    color = ColorProvider(fgColor),
                    fontSize = fontSizeSp.sp,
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
        val snap = MusicRepository.loadPlaybackSnapshot(context)
        MusicRepository.savePlaybackState(context, snap.title, snap.artist, !snap.isPlaying)
        dispatchMediaButton(context, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        YtmGlanceWidget().update(context, glanceId)
    }
}

class NextAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        dispatchMediaButton(context, KeyEvent.KEYCODE_MEDIA_NEXT)
        delay(600)
        MusicListenerService.syncWithActiveMediaSession(context)
        YtmGlanceWidget().update(context, glanceId)
    }
}

class PrevAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        dispatchMediaButton(context, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        delay(600)
        MusicListenerService.syncWithActiveMediaSession(context)
        YtmGlanceWidget().update(context, glanceId)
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
        val snap = MusicRepository.loadPlaybackSnapshot(context)
        if (snap.title == "En attente de lecture...") return
        val key = "${snap.title.lowercase()}|${snap.artist.lowercase()}"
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
            delay(600)
        }
        MusicListenerService.syncWithActiveMediaSession(context)
        YtmGlanceWidget().update(context, glanceId)
    }
}

private suspend fun switchStyleAndUpdate(
    context: Context,
    glanceId: GlanceId,
    newStyle: String,
    forceNetwork: Boolean = false
) {
    MusicRepository.setActiveStyle(context, newStyle)
    val tracks = MusicRepository.generateAndSaveSuggestions(context, newStyle, forceNetwork = forceNetwork)
    val json = MusicRepository.serializeTracksToJson(tracks.take(4))

    coroutineScope {
        tracks.take(4).map { track ->
            async(Dispatchers.IO) {
                MusicRepository.getOrFetchSquareAlbumArt(context, track)
            }
        }.awaitAll()
    }

    updateAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId) { prefs ->
        prefs.toMutablePreferences().apply {
            this[YtmGlanceWidget.GLANCE_STYLE_KEY] = newStyle
            this[YtmGlanceWidget.GLANCE_SLOTS_KEY] = json
            this[YtmGlanceWidget.GLANCE_TICK_KEY] = System.currentTimeMillis().toString()
        }
    }
    YtmGlanceWidget().update(context, glanceId)
}

class SelectMetalAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        switchStyleAndUpdate(context, glanceId, "Metal")
    }
}

class SelectRockAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        switchStyleAndUpdate(context, glanceId, "Rock classique")
    }
}

class SelectJazzAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        switchStyleAndUpdate(context, glanceId, "Jazz")
    }
}

class SelectElectroAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        switchStyleAndUpdate(context, glanceId, "Electro")
    }
}

class SelectFrAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        switchStyleAndUpdate(context, glanceId, "Variété française")
    }
}

class RefreshSuggestionsAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val style = MusicRepository.getActiveStyle(context)
        switchStyleAndUpdate(context, glanceId, style, forceNetwork = true)
    }
}

private suspend fun triggerSlotPlayback(context: Context, glanceId: GlanceId, index: Int) {
    val glancePrefs = try {
        getAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId)
    } catch (_: Exception) {
        null
    }
    val activeStyle = glancePrefs?.get(YtmGlanceWidget.GLANCE_STYLE_KEY)
        ?: MusicRepository.getActiveStyle(context)

    val glanceSlots = MusicRepository.parseTracksFromJson(glancePrefs?.get(YtmGlanceWidget.GLANCE_SLOTS_KEY))
    val track = glanceSlots.getOrNull(index)
        ?: MusicRepository.getDisplayedSlots(context, activeStyle).getOrNull(index)
        ?: MusicRepository.getFallbackTracksByStyle(activeStyle).getOrNull(index)
        ?: return

    val previousTitle = MusicRepository.loadPlaybackSnapshot(context).title
    val audioUri = Uri.parse("https://music.youtube.com/watch?v=${track.videoId}")
    val intent = Intent(Intent.ACTION_VIEW, audioUri).apply {
        setPackage("com.google.android.apps.youtube.music")
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }

    try {
        context.startActivity(intent)

        var elapsed = 0L
        while (elapsed < 2500L) {
            delay(250L)
            elapsed += 250L
            MusicListenerService.syncWithActiveMediaSession(context)
            if (MusicRepository.isPlaying && MusicRepository.currentTitle != previousTitle) {
                break
            }
        }

        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        context.startActivity(homeIntent)
        delay(300L)
        MusicListenerService.syncWithActiveMediaSession(context)
        YtmGlanceWidget().updateAll(context)
    } catch (_: Exception) { }
}

class PlaySlot0Action : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        triggerSlotPlayback(context, glanceId, 0)
    }
}

class PlaySlot1Action : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        triggerSlotPlayback(context, glanceId, 1)
    }
}

class PlaySlot2Action : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        triggerSlotPlayback(context, glanceId, 2)
    }
}

class PlaySlot3Action : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        triggerSlotPlayback(context, glanceId, 3)
    }
}
