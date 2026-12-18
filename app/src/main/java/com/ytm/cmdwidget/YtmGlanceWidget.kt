package com.ytm.cmdwidget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.AudioManager
import android.net.Uri
import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.RowScope
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.layout.wrapContentHeight
import androidx.glance.layout.wrapContentWidth
import androidx.glance.text.FontFamily
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import kotlinx.coroutines.delay

class YtmWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = YtmGlanceWidget()
}

class YtmGlanceWidget : GlanceAppWidget() {

    companion object {
        // 4x2 (compact / MVP 2) et 4x3 (complet / MVP 3)
        private val COMPACT_SIZE = DpSize(220.dp, 120.dp)
        private val EXPANDED_SIZE = DpSize(220.dp, 205.dp)

        val PARAM_STYLE = ActionParameters.Key<String>("style")
        val PARAM_SLOT_INDEX = ActionParameters.Key<Int>("slot_index")
    }

    override val sizeMode: SizeMode = SizeMode.Responsive(
        setOf(COMPACT_SIZE, EXPANDED_SIZE)
    )

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val initialState = MusicRepository.loadWidgetUiState(context)

        // Si aucune pochette n'est encore en cache au premier ajout, lance le Worker
        if (initialState.suggestions.any { it.second == null }) {
            SuggestionsWorker.enqueue(context, initialState.activeStyle, forceNetwork = false)
        }

        provideContent {
            val state by MusicRepository.observeWidgetUiState(context)
                .collectAsState(initial = initialState)
            val isCompact = LocalSize.current.height < 200.dp

            WidgetRoot(state = state, isCompact = isCompact)
        }
    }

    @Composable
    private fun WidgetRoot(state: WidgetUiState, isCompact: Boolean) {
        val cmdGreen = Color(0xFF38B05A)
        val cmdGreenDim = Color(0x2238B05A)
        val textPrimary = Color(0xFFF5F5F5)
        val textMuted = Color(0xFF8A8A8A)
        val cardSurface = Color(state.playback.ambientColor)
        val pillDark = Color(0xFF1A1A1A)
        val borderSubtle = Color(0xFF2E2E2E)

        if (isCompact) {
            CompactWidgetLayout(
                state = state,
                cmdGreen = cmdGreen,
                cmdGreenDim = cmdGreenDim,
                textPrimary = textPrimary,
                textMuted = textMuted,
                cardSurface = cardSurface,
                pillDark = pillDark,
                borderSubtle = borderSubtle
            )
        } else {
            ExpandedWidgetLayout(
                state = state,
                cmdGreen = cmdGreen,
                cmdGreenDim = cmdGreenDim,
                textPrimary = textPrimary,
                textMuted = textMuted,
                cardSurface = cardSurface,
                pillDark = pillDark,
                borderSubtle = borderSubtle
            )
        }
    }

    // ====================================================
    // MODE COMPACT 4x2 (MVP 2) : Lecteur + Onglets styles
    // ====================================================
    @Composable
    private fun CompactWidgetLayout(
        state: WidgetUiState,
        cmdGreen: Color,
        cmdGreenDim: Color,
        textPrimary: Color,
        textMuted: Color,
        cardSurface: Color,
        pillDark: Color,
        borderSubtle: Color
    ) {
        Box(
            modifier = GlanceModifier
                .fillMaxWidth()
                .wrapContentHeight()
                .background(borderSubtle)
                .cornerRadius(20.dp)
                .padding(1.dp)
        ) {
            Column(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .background(cardSurface)
                    .cornerRadius(19.dp)
                    .padding(8.dp)
            ) {
                val pending = state.pendingDislike
                if (pending != null) {
                    DislikeConfirmBlock(pending, cmdGreen, textPrimary, textMuted, pillDark)
                } else {
                    Row(
                        modifier = GlanceModifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AlbumArtBox(
                            playback = state.playback,
                            sizeDp = 50,
                            cmdGreen = cmdGreen,
                            borderSubtle = borderSubtle
                        )
                        Spacer(modifier = GlanceModifier.width(8.dp))
                        Column(
                            modifier = GlanceModifier.defaultWeight(),
                            horizontalAlignment = Alignment.Start
                        ) {
                            Image(
                                provider = ImageProvider(state.dotTitleBitmap),
                                contentDescription = state.playback.title,
                                contentScale = ContentScale.Fit,
                                modifier = GlanceModifier
                                    .wrapContentWidth()
                                    .height(15.dp)
                            )
                            Text(
                                text = state.playback.artist,
                                maxLines = 1,
                                style = TextStyle(
                                    color = ColorProvider(textMuted),
                                    fontSize = 9.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            )
                            Spacer(modifier = GlanceModifier.height(4.dp))
                            Row(
                                modifier = GlanceModifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                ControlPill("<<", pillDark, textPrimary, actionRunCallback<PrevAction>(), weight = 1f)
                                Spacer(modifier = GlanceModifier.width(4.dp))
                                ControlPill(
                                    if (state.playback.isPlaying) "II" else "▶",
                                    cmdGreen,
                                    Color.Black,
                                    actionRunCallback<PlayPauseAction>(),
                                    weight = 1.2f
                                )
                                Spacer(modifier = GlanceModifier.width(4.dp))
                                ControlPill(">>", pillDark, textPrimary, actionRunCallback<NextAction>(), weight = 1f)
                                Spacer(modifier = GlanceModifier.width(4.dp))
                                ControlPill(
                                    if (state.isLiked) "♥" else "♡",
                                    if (state.isLiked) cmdGreenDim else pillDark,
                                    if (state.isLiked) cmdGreen else textMuted,
                                    actionRunCallback<ToggleLikeAction>(),
                                    weight = 0.9f
                                )
                                Spacer(modifier = GlanceModifier.width(4.dp))
                                ControlPill(
                                    "✕",
                                    pillDark,
                                    textMuted,
                                    actionRunCallback<RequestDislikeAction>(),
                                    weight = 0.9f
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = GlanceModifier.height(6.dp))
                StyleChipsRow(state.activeStyle, cmdGreen, pillDark, textMuted, verticalPaddingDp = 5)
            }
        }
    }

    // ====================================================
    // MODE COMPLET 4x3 (MVP 3) : Lecteur + 4 pochettes
    // ====================================================
    @Composable
    private fun ExpandedWidgetLayout(
        state: WidgetUiState,
        cmdGreen: Color,
        cmdGreenDim: Color,
        textPrimary: Color,
        textMuted: Color,
        cardSurface: Color,
        pillDark: Color,
        borderSubtle: Color
    ) {
        Column(
            modifier = GlanceModifier
                .fillMaxWidth()
                .wrapContentHeight()
                .background(Color.Transparent)
        ) {
            // BLOC 1 : LECTEUR NOTHING OS / CMD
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
                        .padding(8.dp)
                ) {
                    val pending = state.pendingDislike
                    if (pending != null) {
                        DislikeConfirmBlock(pending, cmdGreen, textPrimary, textMuted, pillDark)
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
                                val badgeSuffix = if (state.isRefreshing) " ..." else ""
                                Text(
                                    text = "● ${state.activeStyle.uppercase()}$badgeSuffix",
                                    maxLines = 1,
                                    style = TextStyle(
                                        color = ColorProvider(cmdGreen),
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace
                                    )
                                )
                            }

                            Spacer(modifier = GlanceModifier.defaultWeight())

                            IconActionPill(
                                symbol = if (state.isLiked) "♥" else "♡",
                                bg = if (state.isLiked) cmdGreenDim else pillDark,
                                fg = if (state.isLiked) cmdGreen else textMuted,
                                action = actionRunCallback<ToggleLikeAction>()
                            )
                            Spacer(modifier = GlanceModifier.width(6.dp))
                            IconActionPill(
                                symbol = "✕",
                                bg = pillDark,
                                fg = textMuted,
                                action = actionRunCallback<RequestDislikeAction>()
                            )
                        }

                        Spacer(modifier = GlanceModifier.height(6.dp))

                        Row(
                            modifier = GlanceModifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AlbumArtBox(
                                playback = state.playback,
                                sizeDp = 60,
                                cmdGreen = cmdGreen,
                                borderSubtle = borderSubtle
                            )

                            Spacer(modifier = GlanceModifier.width(10.dp))

                            Column(
                                modifier = GlanceModifier.defaultWeight(),
                                horizontalAlignment = Alignment.Start
                            ) {
                                Image(
                                    provider = ImageProvider(state.dotTitleBitmap),
                                    contentDescription = state.playback.title,
                                    contentScale = ContentScale.Fit,
                                    modifier = GlanceModifier
                                        .wrapContentWidth()
                                        .height(16.dp)
                                )

                                Text(
                                    text = state.playback.artist,
                                    maxLines = 1,
                                    style = TextStyle(
                                        color = ColorProvider(textMuted),
                                        fontSize = 10.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                )

                                Text(
                                    text = "················································",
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
                                    ControlPill("<<", pillDark, textPrimary, actionRunCallback<PrevAction>(), weight = 1f)
                                    Spacer(modifier = GlanceModifier.width(5.dp))
                                    ControlPill(
                                        if (state.playback.isPlaying) "PAUSE" else "PLAY",
                                        cmdGreen,
                                        Color.Black,
                                        actionRunCallback<PlayPauseAction>(),
                                        weight = 1.6f
                                    )
                                    Spacer(modifier = GlanceModifier.width(5.dp))
                                    ControlPill(">>", pillDark, textPrimary, actionRunCallback<NextAction>(), weight = 1f)
                                    Spacer(modifier = GlanceModifier.width(5.dp))
                                    ControlPill(
                                        "↻",
                                        pillDark,
                                        if (state.isRefreshing) textMuted else cmdGreen,
                                        actionRunCallback<RefreshSuggestionsAction>(),
                                        weight = 0.9f,
                                        fontSizeSp = 12
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = GlanceModifier.height(6.dp))

            // BLOC 2 : STYLES + 4 POCHETTES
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
                        .padding(8.dp)
                ) {
                    StyleChipsRow(state.activeStyle, cmdGreen, pillDark, textMuted, verticalPaddingDp = 6)

                    Spacer(modifier = GlanceModifier.height(6.dp))

                    Row(
                        modifier = GlanceModifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        for (index in 0 until TrackConstants.SLOTS_COUNT) {
                            if (index > 0) Spacer(modifier = GlanceModifier.width(6.dp))
                            CoverSlot(
                                item = state.suggestions.getOrNull(index),
                                slotIndex = index,
                                pillDark = pillDark,
                                cmdGreen = cmdGreen
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun DislikeConfirmBlock(
        pending: PendingDislike,
        cmdGreen: Color,
        textPrimary: Color,
        textMuted: Color,
        pillDark: Color
    ) {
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
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            )
            Spacer(modifier = GlanceModifier.height(4.dp))
            Text(
                text = pending.title,
                maxLines = 1,
                style = TextStyle(
                    color = ColorProvider(textPrimary),
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    textAlign = TextAlign.Center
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
    }

    @Composable
    private fun AlbumArtBox(
        playback: PlaybackSnapshot,
        sizeDp: Int,
        cmdGreen: Color,
        borderSubtle: Color
    ) {
        Box(
            modifier = GlanceModifier
                .size(sizeDp.dp)
                .background(if (playback.isPlaying) cmdGreen else borderSubtle)
                .cornerRadius(13.dp)
                .padding(1.dp),
            contentAlignment = Alignment.Center
        ) {
            if (playback.cover != null) {
                Image(
                    provider = ImageProvider(playback.cover),
                    contentDescription = "Pochette de ${playback.title}",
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
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                    )
                }
            }
        }
    }

    @Composable
    private fun StyleChipsRow(
        activeStyle: String,
        cmdGreen: Color,
        pillDark: Color,
        textMuted: Color,
        verticalPaddingDp: Int
    ) {
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TrackConstants.STYLES.forEachIndexed { idx, style ->
                if (idx > 0) Spacer(modifier = GlanceModifier.width(4.dp))
                val selected = activeStyle == style.id
                Box(
                    modifier = GlanceModifier
                        .defaultWeight()
                        .background(if (selected) cmdGreen else pillDark)
                        .cornerRadius(8.dp)
                        .padding(horizontal = 2.dp, vertical = verticalPaddingDp.dp)
                        .clickable(
                            actionRunCallback<SelectStyleAction>(
                                actionParametersOf(PARAM_STYLE to style.id)
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = style.chipLabel,
                        maxLines = 1,
                        style = TextStyle(
                            color = ColorProvider(if (selected) Color.Black else textMuted),
                            fontSize = 8.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            textAlign = TextAlign.Center
                        )
                    )
                }
            }
        }
    }

    @Composable
    private fun RowScope.CoverSlot(
        item: Pair<TrackSuggestion, Bitmap?>?,
        slotIndex: Int,
        pillDark: Color,
        cmdGreen: Color
    ) {
        val track = item?.first
        val bmp = item?.second
        val clickModifier = if (track != null) {
            GlanceModifier.clickable(
                actionRunCallback<PlaySlotAction>(
                    actionParametersOf(PARAM_SLOT_INDEX to slotIndex)
                )
            )
        } else {
            GlanceModifier
        }

        Box(
            modifier = GlanceModifier
                .defaultWeight()
                .height(60.dp)
                .then(clickModifier),
            contentAlignment = Alignment.Center
        ) {
            if (bmp != null && track != null) {
                Image(
                    provider = ImageProvider(bmp),
                    contentDescription = "${track.title} — ${track.artist}",
                    contentScale = ContentScale.Crop,
                    modifier = GlanceModifier
                        .fillMaxSize()
                        .cornerRadius(11.dp)
                )
            } else {
                Box(
                    modifier = GlanceModifier
                        .fillMaxSize()
                        .background(pillDark)
                        .cornerRadius(11.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "▶",
                        style = TextStyle(
                            color = ColorProvider(cmdGreen),
                            fontSize = 14.sp
                        )
                    )
                }
            }
        }
    }

    @Composable
    private fun IconActionPill(
        symbol: String,
        bg: Color,
        fg: Color,
        action: Action
    ) {
        Box(
            modifier = GlanceModifier
                .background(bg)
                .cornerRadius(8.dp)
                .padding(horizontal = 10.dp, vertical = 4.dp)
                .clickable(action),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = symbol,
                style = TextStyle(
                    color = ColorProvider(fg),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            )
        }
    }

    @Composable
    private fun RowScope.ControlPill(
        symbol: String,
        bgColor: Color,
        fgColor: Color,
        action: Action,
        weight: Float,
        fontSizeSp: Int = 9
    ) {
        Box(
            modifier = GlanceModifier
                .defaultWeight()
                .background(bgColor)
                .cornerRadius(8.dp)
                .padding(vertical = 5.dp)
                .clickable(action),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = symbol,
                maxLines = 1,
                style = TextStyle(
                    color = ColorProvider(fgColor),
                    fontSize = fontSizeSp.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    textAlign = TextAlign.Center
                )
            )
        }
    }
}

private fun dispatchMediaButton(context: Context, keyCode: Int): Boolean? {
    val controller = MusicListenerService.getYtmController(context)
    return if (controller != null) {
        when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> MusicListenerService.togglePlayPause(context)
            KeyEvent.KEYCODE_MEDIA_NEXT -> {
                controller.transportControls.skipToNext()
                true
            }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                controller.transportControls.skipToPrevious()
                true
            }
            else -> null
        }
    } else {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val now = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
        null
    }
}

class PlayPauseAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val optimisticPlaying = dispatchMediaButton(context, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        if (optimisticPlaying != null) {
            MusicRepository.updatePlayingFlag(context, optimisticPlaying)
            YtmGlanceWidget().updateAll(context)
        }
        delay(350)
        MusicListenerService.syncWithActiveMediaSessionSuspend(context)
        YtmGlanceWidget().updateAll(context)
    }
}

class NextAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        dispatchMediaButton(context, KeyEvent.KEYCODE_MEDIA_NEXT)
        delay(550)
        MusicListenerService.syncWithActiveMediaSessionSuspend(context)
        YtmGlanceWidget().updateAll(context)
    }
}

class PrevAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        dispatchMediaButton(context, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        delay(550)
        MusicListenerService.syncWithActiveMediaSessionSuspend(context)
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
        MusicRepository.requestDislikeCurrent(context)
        YtmGlanceWidget().updateAll(context)
    }
}

class CancelDislikeAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        MusicRepository.cancelPendingDislike(context)
        YtmGlanceWidget().updateAll(context)
    }
}

class ConfirmDislikeAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val shouldSkip = MusicRepository.confirmPendingDislike(context)
        val style = MusicRepository.getActiveStyle(context)
        if (shouldSkip) {
            dispatchMediaButton(context, KeyEvent.KEYCODE_MEDIA_NEXT)
            delay(500)
            MusicListenerService.syncWithActiveMediaSessionSuspend(context)
        }
        YtmGlanceWidget().updateAll(context)
        SuggestionsWorker.enqueue(context, style = style, forceNetwork = false)
    }
}

class SelectStyleAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val style = parameters[YtmGlanceWidget.PARAM_STYLE] ?: return
        val needsWork = MusicRepository.switchStyleLocally(context, style)
        YtmGlanceWidget().updateAll(context)
        if (needsWork) {
            SuggestionsWorker.enqueue(context, style = style, forceNetwork = false)
        }
    }
}

class RefreshSuggestionsAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val style = MusicRepository.getActiveStyle(context)
        SuggestionsWorker.enqueue(context, style = style, forceNetwork = true)
    }
}

class PlaySlotAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val index = parameters[YtmGlanceWidget.PARAM_SLOT_INDEX] ?: return
        val track = MusicRepository.getSlotTrack(context, index) ?: return

        MusicRepository.recordLaunchedTrack(context, track)
        val previousTitle = MusicRepository.getCurrentTitle(context)
        val audioUri = Uri.parse("https://music.youtube.com/watch?v=${track.videoId}")

        val ytmIntent = Intent(Intent.ACTION_VIEW, audioUri).apply {
            setPackage(TrackConstants.YTM_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val launchIntent = if (ytmIntent.resolveActivity(context.packageManager) != null) {
            ytmIntent
        } else {
            Intent(Intent.ACTION_VIEW, audioUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        try {
            context.startActivity(launchIntent)
        } catch (_: Exception) {
            return
        }

        // Attente séquentielle (zéro tempête de coroutines concurrentes)
        var started = false
        var elapsed = 0L
        while (elapsed < 2500L) {
            delay(300L)
            elapsed += 300L
            MusicListenerService.syncWithActiveMediaSessionSuspend(context)
            val controller = MusicListenerService.getYtmController(context)
            val currentTitle = MusicRepository.getCurrentTitle(context)
            if (MusicListenerService.isActivelyPlaying(controller?.playbackState?.state) &&
                currentTitle != previousTitle
            ) {
                started = true
                break
            }
        }

        if (started) {
            try {
                val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                context.startActivity(homeIntent)
            } catch (_: Exception) { }
            delay(250L)
        }

        MusicListenerService.syncWithActiveMediaSessionSuspend(context)
        YtmGlanceWidget().updateAll(context)
    }
}
