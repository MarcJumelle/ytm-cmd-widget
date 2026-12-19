package com.ytm.cmdwidget

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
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
import androidx.glance.text.FontFamily
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import kotlinx.coroutines.delay
import java.net.URLEncoder
import java.util.Locale

class YtmWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = YtmGlanceWidget()
}

class YtmGlanceWidget : GlanceAppWidget() {

    companion object {
        val PARAM_STYLE = ActionParameters.Key<String>("style")
        val PARAM_SLOT_INDEX = ActionParameters.Key<Int>("slot_index")
    }

    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val initialState = MusicRepository.loadWidgetUiState(context)
        val initialConfig = WidgetConfigStore.get(context)

        val needsBackgroundPrep = initialState.suggestions.any { (track, bmp) ->
            bmp == null || DeezerRecommendationEngine.needsYoutubeIdPrefetch(context, track.videoId)
        }
        if (needsBackgroundPrep) {
            SuggestionsWorker.enqueue(context, initialState.activeStyle, forceNetwork = false)
        }

        provideContent {
            val state by MusicRepository.observeWidgetUiState(context)
                .collectAsState(initial = initialState)
            val config by WidgetConfigStore.observe(context)
                .collectAsState(initial = initialConfig)
            val isCompact = LocalSize.current.height < 195.dp

            WidgetRoot(state = state, config = config, isCompact = isCompact)
        }
    }

    @Composable
    private fun WidgetRoot(
        state: WidgetUiState,
        config: WidgetConfig,
        isCompact: Boolean
    ) {
        val cmdGreen = Color(0xFF38B05A)
        val cmdGreenText = Color(0xFF46C96B)
        val textPrimary = Color(0xFFF5F5F5)
        val textMuted = Color(0xFFB4B4B4)
        val cardSurface = Color(state.playback.ambientColor)
        val borderColor = Color(state.playback.borderColor)
        val pillColor = Color(state.playback.pillColor)

        if (isCompact) {
            CompactWidgetLayout(
                state = state,
                config = config,
                cmdGreen = cmdGreen,
                cmdGreenText = cmdGreenText,
                textPrimary = textPrimary,
                textMuted = textMuted,
                cardSurface = cardSurface,
                pillColor = pillColor,
                borderColor = borderColor
            )
        } else {
            ExpandedWidgetLayout(
                state = state,
                config = config,
                cmdGreen = cmdGreen,
                cmdGreenText = cmdGreenText,
                textPrimary = textPrimary,
                textMuted = textMuted,
                cardSurface = cardSurface,
                pillColor = pillColor,
                borderColor = borderColor
            )
        }
    }

    @Composable
    private fun DotMatrixTitleImage(
        title: String,
        maxWidthDp: Float,
        textColor: Color,
        preserveAccents: Boolean
    ) {
        val context = LocalContext.current
        val density = context.resources.displayMetrics.density
        val titleBmp = DotMatrixRenderer.renderTitleBitmap(
            context = context,
            rawText = title,
            maxWidthDp = maxWidthDp.coerceAtLeast(80f),
            textColor = textColor.toArgb(),
            preserveAccents = preserveAccents
        )
        Image(
            provider = ImageProvider(titleBmp),
            contentDescription = title,
            contentScale = ContentScale.Fit,
            modifier = GlanceModifier
                .width((titleBmp.width / density).dp)
                .height((titleBmp.height / density).dp)
        )
    }

    @Composable
    private fun CompactWidgetLayout(
        state: WidgetUiState,
        config: WidgetConfig,
        cmdGreen: Color,
        cmdGreenText: Color,
        textPrimary: Color,
        textMuted: Color,
        cardSurface: Color,
        pillColor: Color,
        borderColor: Color
    ) {
        val widgetSize = LocalSize.current
        Box(
            modifier = GlanceModifier
                .fillMaxWidth()
                .wrapContentHeight()
                .background(borderColor)
                .cornerRadius(20.dp)
                .padding(1.dp)
        ) {
            Column(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .background(cardSurface)
                    .cornerRadius(19.dp)
                    .padding(horizontal = 9.dp, vertical = 8.dp)
            ) {
                val pending = state.pendingDislike
                if (pending != null) {
                    DislikeConfirmBlock(pending, cmdGreen, cmdGreenText, textPrimary, textMuted, pillColor)
                } else {
                    Row(
                        modifier = GlanceModifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AlbumArtBox(
                            playback = state.playback,
                            sizeDp = 58,
                            cmdGreen = cmdGreen,
                            borderColor = borderColor
                        )
                        Spacer(modifier = GlanceModifier.width(9.dp))
                        Column(
                            modifier = GlanceModifier.defaultWeight(),
                            horizontalAlignment = Alignment.Start
                        ) {
                            DotMatrixTitleImage(
                                title = state.playback.title,
                                maxWidthDp = widgetSize.width.value - 96f,
                                textColor = textPrimary,
                                preserveAccents = config.preserveDotAccents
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
                            Spacer(modifier = GlanceModifier.height(4.dp))
                            Row(
                                modifier = GlanceModifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                ControlPill("<<", pillColor, textPrimary, actionRunCallback<PrevAction>(), heightDp = 32, fontSizeSp = 10)
                                Spacer(modifier = GlanceModifier.width(4.dp))
                                ControlPill(
                                    if (state.playback.isPlaying) "II" else "▶",
                                    cmdGreen,
                                    Color.Black,
                                    actionRunCallback<PlayPauseAction>(),
                                    heightDp = 32,
                                    fontSizeSp = 11
                                )
                                Spacer(modifier = GlanceModifier.width(4.dp))
                                ControlPill(">>", pillColor, textPrimary, actionRunCallback<NextAction>(), heightDp = 32, fontSizeSp = 10)
                                Spacer(modifier = GlanceModifier.width(4.dp))
                                ControlPill(
                                    if (state.isLiked) "♥" else "♡",
                                    pillColor,
                                    if (state.isLiked) cmdGreenText else textMuted,
                                    actionRunCallback<ToggleLikeAction>(),
                                    heightDp = 32,
                                    fontSizeSp = 13
                                )
                                Spacer(modifier = GlanceModifier.width(4.dp))
                                ControlPill(
                                    "✕",
                                    pillColor,
                                    textMuted,
                                    actionRunCallback<RequestDislikeAction>(),
                                    heightDp = 32,
                                    fontSizeSp = 12
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = GlanceModifier.height(6.dp))
                StyleChipsRow(
                    activeStyle = state.activeStyle,
                    styles = config.enabledStyles(),
                    cmdGreen = cmdGreen,
                    pillColor = pillColor,
                    textMuted = textMuted,
                    chipHeightDp = 30
                )
            }
        }
    }

    @Composable
    private fun ExpandedWidgetLayout(
        state: WidgetUiState,
        config: WidgetConfig,
        cmdGreen: Color,
        cmdGreenText: Color,
        textPrimary: Color,
        textMuted: Color,
        cardSurface: Color,
        pillColor: Color,
        borderColor: Color
    ) {
        val widgetSize = LocalSize.current
        val maxFromWidth = (widgetSize.width.value - 38f) / 4f
        val maxFromHeight = widgetSize.height.value - 234f
        val coverSizeDp = minOf(maxFromWidth, maxFromHeight).coerceIn(46f, 86f).dp
        val badgeLabel = config.findStyle(state.activeStyle)?.badgeLabel?.uppercase(Locale.FRENCH)
            ?: state.activeStyle.uppercase(Locale.FRENCH)

        Column(
            modifier = GlanceModifier
                .fillMaxWidth()
                .wrapContentHeight()
                .background(Color.Transparent)
        ) {
            Box(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .background(borderColor)
                    .cornerRadius(22.dp)
                    .padding(1.dp)
            ) {
                Column(
                    modifier = GlanceModifier
                        .fillMaxWidth()
                        .background(cardSurface)
                        .cornerRadius(21.dp)
                        .padding(horizontal = 9.dp, vertical = 8.dp)
                ) {
                    val pending = state.pendingDislike
                    if (pending != null) {
                        DislikeConfirmBlock(pending, cmdGreen, cmdGreenText, textPrimary, textMuted, pillColor)
                    } else {
                        Row(
                            modifier = GlanceModifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = GlanceModifier
                                    .background(pillColor)
                                    .cornerRadius(8.dp)
                                    .clickable(actionStartActivity<MainActivity>())
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            ) {
                                val badgeSuffix = if (state.isRefreshing) " ..." else ""
                                Text(
                                    text = "● $badgeLabel$badgeSuffix",
                                    maxLines = 1,
                                    style = TextStyle(
                                        color = ColorProvider(cmdGreenText),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace
                                    )
                                )
                            }

                            Spacer(modifier = GlanceModifier.defaultWeight())

                            IconActionPill(
                                symbol = if (state.isLiked) "♥" else "♡",
                                bg = pillColor,
                                fg = if (state.isLiked) cmdGreenText else textMuted,
                                action = actionRunCallback<ToggleLikeAction>()
                            )
                            Spacer(modifier = GlanceModifier.width(7.dp))
                            IconActionPill(
                                symbol = "✕",
                                bg = pillColor,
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
                                sizeDp = 68,
                                cmdGreen = cmdGreen,
                                borderColor = borderColor
                            )

                            Spacer(modifier = GlanceModifier.width(10.dp))

                            Column(
                                modifier = GlanceModifier.defaultWeight(),
                                horizontalAlignment = Alignment.Start
                            ) {
                                DotMatrixTitleImage(
                                    title = state.playback.title,
                                    maxWidthDp = widgetSize.width.value - 108f,
                                    textColor = textPrimary,
                                    preserveAccents = config.preserveDotAccents
                                )

                                Text(
                                    text = state.playback.artist,
                                    maxLines = 1,
                                    style = TextStyle(
                                        color = ColorProvider(textMuted),
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                )

                                Text(
                                    text = "················································",
                                    maxLines = 1,
                                    style = TextStyle(
                                        color = ColorProvider(cmdGreenText),
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace
                                    )
                                )

                                Spacer(modifier = GlanceModifier.height(4.dp))

                                Row(
                                    modifier = GlanceModifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    ControlPill("<<", pillColor, textPrimary, actionRunCallback<PrevAction>(), heightDp = 32, fontSizeSp = 11)
                                    Spacer(modifier = GlanceModifier.width(5.dp))
                                    ControlPill(
                                        if (state.playback.isPlaying) "PAUSE" else "PLAY",
                                        cmdGreen,
                                        Color.Black,
                                        actionRunCallback<PlayPauseAction>(),
                                        heightDp = 32,
                                        fontSizeSp = 10
                                    )
                                    Spacer(modifier = GlanceModifier.width(5.dp))
                                    ControlPill(">>", pillColor, textPrimary, actionRunCallback<NextAction>(), heightDp = 32, fontSizeSp = 11)
                                    Spacer(modifier = GlanceModifier.width(5.dp))
                                    ControlPill(
                                        "↻",
                                        pillColor,
                                        if (state.isRefreshing) textMuted else cmdGreenText,
                                        actionRunCallback<RefreshSuggestionsAction>(),
                                        heightDp = 32,
                                        fontSizeSp = 15
                                    )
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
                    .background(borderColor)
                    .cornerRadius(22.dp)
                    .padding(1.dp)
            ) {
                Column(
                    modifier = GlanceModifier
                        .fillMaxWidth()
                        .background(cardSurface)
                        .cornerRadius(21.dp)
                        .padding(horizontal = 9.dp, vertical = 8.dp)
                ) {
                    StyleChipsRow(
                        activeStyle = state.activeStyle,
                        styles = config.enabledStyles(),
                        cmdGreen = cmdGreen,
                        pillColor = pillColor,
                        textMuted = textMuted,
                        chipHeightDp = 32
                    )

                    Spacer(modifier = GlanceModifier.height(7.dp))

                    Row(
                        modifier = GlanceModifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top
                    ) {
                        for (index in 0 until TrackConstants.SLOTS_COUNT) {
                            if (index > 0) Spacer(modifier = GlanceModifier.width(5.dp))
                            CoverSlot(
                                item = state.suggestions.getOrNull(index),
                                slotIndex = index,
                                coverSizeDp = coverSizeDp,
                                pillColor = pillColor,
                                cmdGreenText = cmdGreenText,
                                textPrimary = textPrimary,
                                textMuted = textMuted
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
        cmdGreenText: Color,
        textPrimary: Color,
        textMuted: Color,
        pillColor: Color
    ) {
        Column(
            modifier = GlanceModifier
                .fillMaxWidth()
                .background(pillColor)
                .cornerRadius(14.dp)
                .padding(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "[ EXCLURE CE MORCEAU ? ]",
                style = TextStyle(
                    color = ColorProvider(cmdGreenText),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            )
            Spacer(modifier = GlanceModifier.height(5.dp))
            Text(
                text = pending.title,
                maxLines = 1,
                style = TextStyle(
                    color = ColorProvider(textPrimary),
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    textAlign = TextAlign.Center
                )
            )
            Spacer(modifier = GlanceModifier.height(8.dp))
            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = GlanceModifier
                        .height(34.dp)
                        .background(Color(0xFF262626))
                        .cornerRadius(9.dp)
                        .padding(horizontal = 18.dp)
                        .clickable(actionRunCallback<CancelDislikeAction>()),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "ANNULER",
                        style = TextStyle(
                            color = ColorProvider(textMuted),
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    )
                }
                Spacer(modifier = GlanceModifier.width(12.dp))
                Box(
                    modifier = GlanceModifier
                        .height(34.dp)
                        .background(cmdGreen)
                        .cornerRadius(9.dp)
                        .padding(horizontal = 18.dp)
                        .clickable(actionRunCallback<ConfirmDislikeAction>()),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "MASQUER",
                        style = TextStyle(
                            color = ColorProvider(Color.Black),
                            fontSize = 11.sp,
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
        borderColor: Color
    ) {
        Box(
            modifier = GlanceModifier
                .size(sizeDp.dp)
                .background(if (playback.isPlaying) cmdGreen else borderColor)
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
                            fontSize = 11.sp,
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
        styles: List<StyleConfig>,
        cmdGreen: Color,
        pillColor: Color,
        textMuted: Color,
        chipHeightDp: Int
    ) {
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            styles.forEachIndexed { idx, style ->
                if (idx > 0) Spacer(modifier = GlanceModifier.width(4.dp))
                val selected = activeStyle == style.id
                Box(
                    modifier = GlanceModifier
                        .defaultWeight()
                        .height(chipHeightDp.dp)
                        .background(if (selected) cmdGreen else pillColor)
                        .cornerRadius(9.dp)
                        .padding(horizontal = 2.dp)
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
                            fontSize = 9.sp,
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
        coverSizeDp: Dp,
        pillColor: Color,
        cmdGreenText: Color,
        textPrimary: Color,
        textMuted: Color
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

        Column(
            modifier = GlanceModifier
                .defaultWeight()
                .wrapContentHeight()
                .then(clickModifier),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = GlanceModifier.size(coverSizeDp),
                contentAlignment = Alignment.Center
            ) {
                if (bmp != null && track != null) {
                    Image(
                        provider = ImageProvider(bmp),
                        contentDescription = "${track.title} — ${track.artist}",
                        contentScale = ContentScale.Crop,
                        modifier = GlanceModifier
                            .fillMaxSize()
                            .cornerRadius(12.dp)
                    )
                } else {
                    Box(
                        modifier = GlanceModifier
                            .fillMaxSize()
                            .background(pillColor)
                            .cornerRadius(12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "▶",
                            style = TextStyle(
                                color = ColorProvider(cmdGreenText),
                                fontSize = 16.sp
                            )
                        )
                    }
                }
            }

            Spacer(modifier = GlanceModifier.height(4.dp))

            Text(
                text = track?.title.orEmpty(),
                modifier = GlanceModifier.fillMaxWidth(),
                maxLines = 1,
                style = TextStyle(
                    color = ColorProvider(textPrimary),
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    textAlign = TextAlign.Center
                )
            )

            Text(
                text = track?.artist.orEmpty(),
                modifier = GlanceModifier.fillMaxWidth(),
                maxLines = 1,
                style = TextStyle(
                    color = ColorProvider(textMuted),
                    fontSize = 8.sp,
                    fontFamily = FontFamily.Monospace,
                    textAlign = TextAlign.Center
                )
            )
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
                .width(42.dp)
                .height(32.dp)
                .background(bg)
                .cornerRadius(9.dp)
                .clickable(action),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = symbol,
                style = TextStyle(
                    color = ColorProvider(fg),
                    fontSize = 14.sp,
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
        heightDp: Int = 32,
        fontSizeSp: Int = 10
    ) {
        Box(
            modifier = GlanceModifier
                .defaultWeight()
                .height(heightDp.dp)
                .background(bgColor)
                .cornerRadius(9.dp)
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

private fun startFirstAvailable(context: Context, primary: Intent, fallback: Intent): Boolean {
    return try {
        context.startActivity(primary)
        true
    } catch (_: Exception) {
        try {
            context.startActivity(fallback)
            true
        } catch (_: Exception) {
            false
        }
    }
}

private fun openBrowserFallback(
    context: Context,
    track: TrackSuggestion,
    directVideoId: String?
): Boolean {
    val fallbackUri = if (!directVideoId.isNullOrBlank()) {
        Uri.parse("https://music.youtube.com/watch?v=$directVideoId")
    } else {
        val searchQuery = "${track.artist} ${track.title}".trim()
        val q = URLEncoder.encode(searchQuery, "UTF-8")
        Uri.parse("https://music.youtube.com/search?q=$q")
    }
    return runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, fallbackUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess
}

private fun openYtmOrBrowserFallback(
    context: Context,
    track: TrackSuggestion,
    directVideoId: String?
): Boolean {
    return if (!directVideoId.isNullOrBlank()) {
        val audioUri = Uri.parse("https://music.youtube.com/watch?v=$directVideoId")
        val ytmIntent = Intent(Intent.ACTION_VIEW, audioUri).apply {
            setPackage(TrackConstants.YTM_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val browserFallback = Intent(Intent.ACTION_VIEW, audioUri)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startFirstAvailable(context, ytmIntent, browserFallback)
    } else {
        val searchQuery = "${track.artist} ${track.title}".trim()
        val playSearchIntent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
            setPackage(TrackConstants.YTM_PACKAGE)
            putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/audio")
            putExtra(MediaStore.EXTRA_MEDIA_ARTIST, track.artist)
            putExtra(MediaStore.EXTRA_MEDIA_TITLE, track.title)
            putExtra(SearchManager.QUERY, searchQuery)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val q = URLEncoder.encode(searchQuery, "UTF-8")
        val webSearchFallback = Intent(Intent.ACTION_VIEW, Uri.parse("https://music.youtube.com/search?q=$q"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startFirstAvailable(context, playSearchIntent, webSearchFallback)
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

        val directVideoId = if (DeezerRecommendationEngine.isExternalRecId(track.videoId)) {
            DeezerRecommendationEngine.resolveYoutubeVideoId(context, track, allowRetryMiss = true)
        } else {
            track.videoId
        }

        val playResult = YtmPlaybackController.playOrOpen(
            context = context,
            title = track.title,
            artist = track.artist,
            videoId = directVideoId
        )

        var openedApp = playResult == YtmPlayResult.OPENED_APP
        if (playResult == YtmPlayResult.FAILED) {
            if (!openBrowserFallback(context, track, directVideoId)) return
        }

        val replaceResult = MusicRepository.replaceSlotWithNewTrack(context, index, track.videoId)
        if (replaceResult != null) {
            val (style, needsWork) = replaceResult
            YtmGlanceWidget().updateAll(context)
            if (needsWork) {
                SuggestionsWorker.enqueue(context, style = style, forceNetwork = false)
            }
        }

        if (playResult == YtmPlayResult.FAILED) return

        var started = false
        if (playResult == YtmPlayResult.SENT_BACKGROUND) {
            var elapsed = 0L
            var sawBuffering = false
            while (elapsed < 5000L) {
                delay(300L)
                elapsed += 300L
                MusicListenerService.syncWithActiveMediaSessionSuspend(context)
                val state = MusicListenerService.getYtmController(context)?.playbackState?.state
                val currentTitle = MusicRepository.getCurrentTitle(context)
                if (state == PlaybackState.STATE_BUFFERING || state == PlaybackState.STATE_CONNECTING) {
                    sawBuffering = true
                }
                if (MusicListenerService.isActivelyPlaying(state) && currentTitle != previousTitle) {
                    started = true
                    break
                }
                if (!sawBuffering && elapsed >= 2700L) {
                    break
                }
            }

            // Si la session en arrière-plan a ignoré playFromSearch (ex: compte gratuit / session figée),
            // on ouvre YT Music directement sans interrompre un chargement déjà en cours.
            if (!started && !(sawBuffering && MusicRepository.getCurrentTitle(context) != previousTitle)) {
                openedApp = openYtmOrBrowserFallback(context, track, directVideoId)
            }
        }

        if (openedApp && !started) {
            var elapsed = 0L
            while (elapsed < 4500L) {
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
        }

        MusicListenerService.syncWithActiveMediaSessionSuspend(context)
        YtmGlanceWidget().updateAll(context)
    }
}
