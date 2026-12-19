package com.ytm.cmdwidget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.glance.appwidget.updateAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        setContent {
            CmdConfigApp()
        }
    }
}

private enum class ConfigTab(val label: String) {
    GENRES("GENRES"),
    SEEDS("INSPIRATIONS"),
    SYSTEM("SYST.")
}

private enum class InspirationsSubTab(val label: String) {
    SEEDS("INSPIRATIONS"),
    FEEDBACK("LIKÉS / DISLIKÉS")
}

private enum class FeedbackFilter {
    ALL,
    LIKED,
    DISLIKED
}

internal data class CmdPalette(
    val rootBg: Color = Color(0xFF0A0A0A),
    val cardSurface: Color = Color(0xFF141414),
    val border: Color = Color(0xFF2E2E2E),
    val pill: Color = Color(0xFF202020),
    val cmdGreen: Color = Color(0xFF38B05A),
    val cmdGreenText: Color = Color(0xFF46C96B),
    val textPrimary: Color = Color(0xFFF5F5F5),
    val textMuted: Color = Color(0xFFB4B4B4),
    val danger: Color = Color(0xFFE06C75)
)

internal fun isNotificationListenerEnabled(context: Context): Boolean {
    val flat = Settings.Secure.getString(
        context.contentResolver,
        "enabled_notification_listeners"
    ) ?: return false
    return flat.split(":").any { it.contains(context.packageName) }
}

private fun parseBatchLines(raw: String): List<Pair<String, String>> {
    val out = mutableListOf<Pair<String, String>>()
    raw.lineSequence().forEach { line ->
        val clean = line.trim()
        if (clean.isBlank()) return@forEach
        val sepIndex = when {
            " - " in clean -> clean.indexOf(" - ")
            " — " in clean -> clean.indexOf(" — ")
            " – " in clean -> clean.indexOf(" – ")
            else -> -1
        }
        if (sepIndex > 0) {
            val artist = clean.substring(0, sepIndex).trim()
            val title = clean.substring(sepIndex + 3).trim()
            if (artist.isNotBlank() && title.isNotBlank()) out.add(artist to title)
        } else {
            out.add("" to clean)
        }
    }
    return out
}

@Composable
private fun CmdConfigApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val palette = remember { CmdPalette() }

    val savedConfig by WidgetConfigStore.observe(context).collectAsState()
    var activeTab by remember { mutableStateOf(ConfigTab.GENRES) }
    var configVersion by remember { mutableIntStateOf(0) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var isSyncing by remember { mutableStateOf(false) }
    var listenerEnabled by remember { mutableStateOf(isNotificationListenerEnabled(context)) }
    var nowTitle by remember { mutableStateOf("") }
    var nowArtist by remember { mutableStateOf("") }
    var showOnboarding by remember { mutableStateOf(!OnboardingPrefs.isDone(context)) }

    fun reloadNowPlaying() {
        scope.launch {
            val uiState = withContext(Dispatchers.IO) { MusicRepository.loadWidgetUiState(context) }
            nowTitle = uiState.playback.title
            nowArtist = uiState.playback.artist
            listenerEnabled = isNotificationListenerEnabled(context)
        }
    }

    LaunchedEffect(Unit) { reloadNowPlaying() }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        val json = WidgetConfigStore.exportToJsonString(context)
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(json.toByteArray(Charsets.UTF_8))
                        }
                    }.isSuccess
                }
                statusMessage = if (ok) "Export JSON terminé." else "Échec de l'export JSON."
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val raw = context.contentResolver.openInputStream(uri)?.use {
                            it.readBytes().toString(Charsets.UTF_8)
                        } ?: error("Fichier vide")
                        val imported = WidgetConfigStore.importFromJsonString(context, raw).getOrThrow()
                        DeezerRecommendationEngine.applyConfigSeeds(context, imported.seeds)
                        YtmGlanceWidget().updateAll(context)
                        SuggestionsWorker.enqueue(
                            context,
                            style = imported.enabledStyles().first().id,
                            forceNetwork = true
                        )
                    }
                }
                if (result.isSuccess) {
                    configVersion++
                    statusMessage = "Config importée et synchronisée."
                } else {
                    statusMessage = "JSON invalide : import annulé."
                }
            }
        }
    }

    fun triggerGlobalSync(forceNetwork: Boolean, message: String) {
        scope.launch {
            isSyncing = true
            withContext(Dispatchers.IO) {
                val enabledIds = savedConfig.enabledStyles().map { it.id }
                val styleId = MusicRepository.getActiveStyle(context)
                    .takeIf { it in enabledIds }
                    ?: enabledIds.first()
                DeezerRecommendationEngine.applyConfigSeeds(context, savedConfig.seeds)
                YtmGlanceWidget().updateAll(context)
                SuggestionsWorker.enqueue(context, style = styleId, forceNetwork = forceNetwork)
            }
            reloadNowPlaying()
            statusMessage = message
            isSyncing = false
        }
    }

    if (showOnboarding) {
        OnboardingScreen(
            savedConfig = savedConfig,
            palette = palette,
            onFinished = {
                showOnboarding = false
                configVersion++
                reloadNowPlaying()
            }
        )
    } else {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.rootBg)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CmdCard(palette = palette) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(palette.pill)
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            val suffix = if (isSyncing) " ..." else ""
                            CmdText(
                                text = "● YTM CMD CONFIG$suffix",
                                color = palette.cmdGreenText,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(modifier = Modifier.weight(1f))
                        CmdPillButton(
                            text = "↻ SYNC",
                            bg = palette.pill,
                            fg = if (isSyncing) palette.textMuted else palette.cmdGreenText,
                            height = 30.dp,
                            horizontalPadding = 12.dp,
                            fontSize = 10.sp,
                            onClick = {
                                triggerGlobalSync(forceNetwork = true, message = "Synchronisation envoyée au widget.")
                            }
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    DotMatrixBanner(
                        text = "YTM CMD",
                        textColor = palette.textPrimary,
                        preserveAccents = savedConfig.preserveDotAccents,
                        maxWidthDp = LocalConfiguration.current.screenWidthDp.toFloat() - 60f
                    )

                    Spacer(modifier = Modifier.height(3.dp))
                    CmdText(
                        text = "Genres, inspirations & rendu dot-matrix",
                        color = palette.textMuted,
                        fontSize = 10.sp
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    CmdDottedLine(palette)
                    Spacer(modifier = Modifier.height(6.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        ConfigTab.values().forEach { tab ->
                            val selected = tab == activeTab
                            CmdPillButton(
                                text = tab.label,
                                bg = if (selected) palette.cmdGreen else palette.pill,
                                fg = if (selected) Color.Black else palette.textMuted,
                                modifier = Modifier.weight(1f),
                                height = 32.dp,
                                fontSize = 10.sp,
                                onClick = {
                                    activeTab = tab
                                    statusMessage = null
                                    if (tab == ConfigTab.SYSTEM) reloadNowPlaying()
                                }
                            )
                        }
                    }
                }

                if (statusMessage != null) {
                    CmdCard(palette = palette) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CmdText(
                                text = "● $statusMessage",
                                color = palette.cmdGreenText,
                                fontSize = 10.sp,
                                modifier = Modifier.weight(1f),
                                maxLines = 2
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            CmdPillButton(
                                text = "OK",
                                bg = palette.pill,
                                fg = palette.textMuted,
                                height = 26.dp,
                                horizontalPadding = 10.dp,
                                fontSize = 9.sp,
                                onClick = { statusMessage = null }
                            )
                        }
                    }
                }

                when (activeTab) {
                    ConfigTab.GENRES -> GenresTabContent(
                        savedConfig = savedConfig,
                        configVersion = configVersion,
                        palette = palette,
                        onSaveStyles = { updatedStyles, changedQueryStyleIds, msg ->
                            scope.launch {
                                // Ne détache que les inspirations d'un style supprimé ; les styles désactivés gardent les leurs
                                val newSeeds = savedConfig.seeds.map { seed ->
                                    if (seed.styleId != null && updatedStyles.none { it.id == seed.styleId }) {
                                        seed.copy(styleId = null)
                                    } else {
                                        seed
                                    }
                                }
                                val saved = withContext(Dispatchers.IO) {
                                    val next = WidgetConfigStore.save(
                                        context,
                                        savedConfig.copy(styles = updatedStyles, seeds = newSeeds)
                                    )
                                    val enabledIds = next.enabledStyles().map { it.id }
                                    if (MusicRepository.getActiveStyle(context) !in enabledIds) {
                                        MusicRepository.switchStyleLocally(context, enabledIds.first())
                                    }
                                    DeezerRecommendationEngine.applyConfigSeeds(context, next.seeds)
                                    YtmGlanceWidget().updateAll(context)
                                    changedQueryStyleIds.forEach { sid ->
                                        if (sid in enabledIds) {
                                            SuggestionsWorker.enqueue(context, style = sid, forceNetwork = true)
                                        }
                                    }
                                    next
                                }
                                if (msg != null) {
                                    val count = saved.enabledStyles().size
                                    statusMessage = "$msg ($count actif${if (count > 1) "s" else ""})"
                                }
                            }
                        },
                        onError = { statusMessage = it }
                    )

                    ConfigTab.SEEDS -> SeedsTabContent(
                        savedConfig = savedConfig,
                        palette = palette,
                        nowTitle = nowTitle,
                        nowArtist = nowArtist,
                        onUpdateSeeds = { updatedSeeds, targetStyleId, msg ->
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    val next = WidgetConfigStore.save(
                                        context,
                                        savedConfig.copy(seeds = updatedSeeds)
                                    )
                                    DeezerRecommendationEngine.applyConfigSeeds(context, next.seeds)
                                    if (targetStyleId != null) {
                                        SuggestionsWorker.enqueue(context, style = targetStyleId, forceNetwork = true)
                                    }
                                    YtmGlanceWidget().updateAll(context)
                                }
                                statusMessage = msg
                            }
                        },
                        onError = { statusMessage = it }
                    )

                    ConfigTab.SYSTEM -> SystemTabContent(
                        savedConfig = savedConfig,
                        palette = palette,
                        listenerEnabled = listenerEnabled,
                        onOpenListenerSettings = {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                            }
                        },
                        onRefreshStatus = { reloadNowPlaying() },
                        onToggleAccents = { enabled ->
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    WidgetConfigStore.save(context, savedConfig.copy(preserveDotAccents = enabled))
                                    YtmGlanceWidget().updateAll(context)
                                }
                                statusMessage = if (enabled) {
                                    "Accents dot-matrix activés (É, È, Ç)."
                                } else {
                                    "Mode ASCII activé (E, C)."
                                }
                            }
                        },
                        onExportJson = { exportLauncher.launch("ytm_cmd_config.json") },
                        onImportJson = {
                            importLauncher.launch(
                                arrayOf("application/json", "text/plain", "application/octet-stream")
                            )
                        },
                        onResetAll = {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    val reset = WidgetConfigStore.resetToDefaults(context)
                                    DeezerRecommendationEngine.applyConfigSeeds(context, reset.seeds)
                                    MusicRepository.switchStyleLocally(context, reset.enabledStyles().first().id)
                                    YtmGlanceWidget().updateAll(context)
                                    SuggestionsWorker.enqueue(
                                        context,
                                        style = reset.enabledStyles().first().id,
                                        forceNetwork = true
                                    )
                                }
                                configVersion++
                                statusMessage = "Configuration réinitialisée par défaut."
                            }
                        },
                        onOpenOnboarding = { showOnboarding = true }
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))
            }
        }
    }
}

@Composable
private fun GenresTabContent(
    savedConfig: WidgetConfig,
    configVersion: Int,
    palette: CmdPalette,
    onSaveStyles: (List<StyleConfig>, List<String>, String?) -> Unit,
    onError: (String) -> Unit
) {
    var draftStyles by remember(configVersion) { mutableStateOf(savedConfig.styles) }
    var expandedId by remember { mutableStateOf<String?>(null) }
    var pendingDeleteId by remember { mutableStateOf<String?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    var previewSelectedId by remember { mutableStateOf(savedConfig.enabledStyles().first().id) }

    var deezerGenres by remember { mutableStateOf<List<DeezerGenreTag>>(emptyList()) }
    var loadingGenres by remember { mutableStateOf(false) }
    var focusedQueryStyleId by remember { mutableStateOf<String?>(null) }
    var dismissedAutocompleteFor by remember { mutableStateOf<Pair<String, String>?>(null) }

    var pendingTextSaveTick by remember { mutableIntStateOf(0) }
    var pendingTextStyleId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        loadingGenres = true
        deezerGenres = WidgetConfigStore.fetchDeezerGenres()
        loadingGenres = false
    }

    // Sauvegarde auto après une pause de saisie pour éviter les appels réseau à chaque lettre
    LaunchedEffect(pendingTextSaveTick) {
        if (pendingTextSaveTick == 0 || pendingTextStyleId == null) return@LaunchedEffect
        delay(600L)
        val oldById = savedConfig.styles.associateBy { it.id }
        val normalized = WidgetConfigStore.normalizeStyles(draftStyles)
        val changedQueries = normalized.filter { st ->
            val prev = oldById[st.id]
            st.apiQuery.trim().length >= 3 &&
                (prev == null || !prev.apiQuery.equals(st.apiQuery, ignoreCase = true))
        }.map { it.id }
        onSaveStyles(normalized, changedQueries, null)
        pendingTextStyleId = null
    }

    fun persistNow(
        nextStyles: List<StyleConfig>,
        changedQueries: List<String> = emptyList(),
        message: String? = null
    ) {
        pendingTextStyleId = null
        draftStyles = nextStyles
        onSaveStyles(WidgetConfigStore.normalizeStyles(nextStyles), changedQueries, message)
    }

    val enabledPreview = draftStyles
        .filter { it.enabled }
        .sortedBy { it.order }
        .take(WidgetConfigStore.MAX_ACTIVE_STYLES)

    val previewActive = enabledPreview.firstOrNull { it.id == previewSelectedId }
        ?: enabledPreview.firstOrNull()

    CmdCard(palette = palette) {
        CmdText(text = "APERÇU WIDGET", color = palette.textMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        Spacer(modifier = Modifier.height(6.dp))
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(palette.pill)
                .padding(horizontal = 10.dp, vertical = 5.dp)
        ) {
            CmdText(
                text = "● ${(previewActive?.badgeLabel ?: "STYLE").uppercase()}",
                color = palette.cmdGreenText,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(modifier = Modifier.height(7.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            enabledPreview.forEach { st ->
                val selected = st.id == previewActive?.id
                CmdPillButton(
                    text = st.chipLabel,
                    bg = if (selected) palette.cmdGreen else palette.pill,
                    fg = if (selected) Color.Black else palette.textMuted,
                    modifier = Modifier.weight(1f),
                    height = 30.dp,
                    fontSize = 9.sp,
                    onClick = { previewSelectedId = st.id }
                )
            }
        }
    }

    CmdCard(palette = palette) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            CmdText(
                text = "ACTIFS : ${enabledPreview.size} / ${WidgetConfigStore.MAX_ACTIVE_STYLES}",
                color = palette.cmdGreenText,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            CmdPillButton(
                text = "+ AJOUTER GENRE",
                bg = palette.pill,
                fg = palette.textPrimary,
                height = 30.dp,
                horizontalPadding = 12.dp,
                fontSize = 9.sp,
                onClick = {
                    val existingIds = draftStyles.map { it.id }.toSet()
                    val newId = WidgetConfigStore.buildSafeStyleId("genre", existingIds)
                    val canEnable = enabledPreview.size < WidgetConfigStore.MAX_ACTIVE_STYLES
                    val next = draftStyles + StyleConfig(
                        id = newId,
                        apiQuery = "pop",
                        chipLabel = "NEW",
                        badgeLabel = "NOUVEAU GENRE",
                        enabled = canEnable,
                        order = draftStyles.size
                    )
                    expandedId = newId
                    persistNow(
                        nextStyles = next,
                        changedQueries = if (canEnable) listOf(newId) else emptyList(),
                        message = if (canEnable) "Genre ajouté et initialisé" else null
                    )
                    if (!canEnable) {
                        onError("5 genres actifs max : désactivez-en un pour activer le nouveau.")
                    }
                }
            )
        }
    }

    draftStyles.sortedBy { it.order }.forEachIndexed { idx, style ->
        val isExpanded = expandedId == style.id
        val styleSeedCount = WidgetConfigStore.seedCountForStyle(savedConfig, style.id)

        CmdCard(palette = palette) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                CmdPillButton(
                    text = if (style.enabled) "ON" else "OFF",
                    bg = if (style.enabled) palette.cmdGreen else palette.pill,
                    fg = if (style.enabled) Color.Black else palette.textMuted,
                    width = 40.dp,
                    height = 30.dp,
                    fontSize = 9.sp,
                    onClick = {
                        when {
                            style.enabled && enabledPreview.size <= WidgetConfigStore.MIN_ACTIVE_STYLES ->
                                onError("Gardez au moins 1 genre actif.")
                            !style.enabled && enabledPreview.size >= WidgetConfigStore.MAX_ACTIVE_STYLES ->
                                onError("Maximum 5 genres actifs sur le widget.")
                            else -> {
                                val next = draftStyles.map {
                                    if (it.id == style.id) it.copy(enabled = !style.enabled) else it
                                }
                                persistNow(
                                    nextStyles = next,
                                    changedQueries = if (!style.enabled) listOf(style.id) else emptyList(),
                                    message = if (!style.enabled) "${style.chipLabel} activé" else "${style.chipLabel} désactivé (inspirations conservées)"
                                )
                            }
                        }
                    }
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { expandedId = if (isExpanded) null else style.id }
                ) {
                    CmdText(
                        text = "${style.chipLabel} · ${style.badgeLabel}",
                        color = if (style.enabled) palette.textPrimary else palette.textMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                    CmdText(
                        text = "Deezer: ${style.apiQuery} · $styleSeedCount/${WidgetConfigStore.MAX_SEEDS_PER_STYLE} insp.",
                        color = palette.textMuted,
                        fontSize = 9.sp
                    )
                }
                CmdPillButton(
                    text = "↑",
                    bg = palette.pill,
                    fg = if (idx > 0) palette.textPrimary else palette.border,
                    width = 28.dp,
                    height = 28.dp,
                    fontSize = 11.sp,
                    onClick = {
                        if (idx > 0) {
                            val sorted = draftStyles.sortedBy { it.order }.toMutableList()
                            val tmp = sorted[idx - 1]
                            sorted[idx - 1] = sorted[idx]
                            sorted[idx] = tmp
                            persistNow(sorted.mapIndexed { i, s -> s.copy(order = i) })
                        }
                    }
                )
                Spacer(modifier = Modifier.width(3.dp))
                CmdPillButton(
                    text = "↓",
                    bg = palette.pill,
                    fg = if (idx < draftStyles.lastIndex) palette.textPrimary else palette.border,
                    width = 28.dp,
                    height = 28.dp,
                    fontSize = 11.sp,
                    onClick = {
                        if (idx < draftStyles.lastIndex) {
                            val sorted = draftStyles.sortedBy { it.order }.toMutableList()
                            val tmp = sorted[idx + 1]
                            sorted[idx + 1] = sorted[idx]
                            sorted[idx] = tmp
                            persistNow(sorted.mapIndexed { i, s -> s.copy(order = i) })
                        }
                    }
                )
                Spacer(modifier = Modifier.width(3.dp))
                CmdPillButton(
                    text = if (isExpanded) "▾" else "▸",
                    bg = palette.pill,
                    fg = palette.cmdGreenText,
                    width = 28.dp,
                    height = 28.dp,
                    fontSize = 11.sp,
                    onClick = { expandedId = if (isExpanded) null else style.id }
                )
            }

            if (isExpanded) {
                Spacer(modifier = Modifier.height(8.dp))
                CmdDottedLine(palette)
                Spacer(modifier = Modifier.height(8.dp))

                CmdText(
                    text = "TEXTE PASTILLE BAS (MAX ${WidgetConfigStore.MAX_CHIP_LABEL_LEN} CAR.)",
                    color = palette.textMuted,
                    fontSize = 9.sp
                )
                Spacer(modifier = Modifier.height(3.dp))
                CmdTextInput(
                    value = style.chipLabel,
                    placeholder = "EX: FR",
                    palette = palette,
                    onValueChange = { raw ->
                        val nextChip = raw.uppercase().take(WidgetConfigStore.MAX_CHIP_LABEL_LEN)
                        draftStyles = draftStyles.map {
                            if (it.id == style.id) it.copy(chipLabel = nextChip) else it
                        }
                        pendingTextStyleId = style.id
                        pendingTextSaveTick++
                    }
                )

                Spacer(modifier = Modifier.height(7.dp))
                CmdText(text = "TEXTE BADGE HAUT", color = palette.textMuted, fontSize = 9.sp)
                Spacer(modifier = Modifier.height(3.dp))
                CmdTextInput(
                    value = style.badgeLabel,
                    placeholder = "EX: VARIÉTÉ FRANÇAISE",
                    palette = palette,
                    onValueChange = { raw ->
                        val nextBadge = raw.take(WidgetConfigStore.MAX_BADGE_LABEL_LEN)
                        draftStyles = draftStyles.map {
                            if (it.id == style.id) it.copy(badgeLabel = nextBadge) else it
                        }
                        pendingTextStyleId = style.id
                        pendingTextSaveTick++
                    }
                )

                Spacer(modifier = Modifier.height(7.dp))
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    CmdText(
                        text = "TAG / GENRE DEEZER (AUTO-COMPLÉTION)",
                        color = palette.textMuted,
                        fontSize = 9.sp,
                        modifier = Modifier.weight(1f)
                    )
                    if (loadingGenres) {
                        CmdText(text = "CHARGEMENT...", color = palette.cmdGreenText, fontSize = 8.sp)
                    }
                }
                Spacer(modifier = Modifier.height(3.dp))
                CmdTextInput(
                    value = style.apiQuery,
                    placeholder = "Tapez un genre (ex: jazz, electro, chanson...)",
                    palette = palette,
                    imeAction = ImeAction.Done,
                    onFocusChanged = { focused ->
                        focusedQueryStyleId = if (focused) style.id else if (focusedQueryStyleId == style.id) null else focusedQueryStyleId
                    },
                    onImeAction = {
                        dismissedAutocompleteFor = style.id to style.apiQuery
                        persistNow(
                            nextStyles = draftStyles,
                            changedQueries = listOf(style.id),
                            message = "Recommandations initialisées : ${style.apiQuery}"
                        )
                    },
                    onValueChange = { raw ->
                        dismissedAutocompleteFor = null
                        draftStyles = draftStyles.map {
                            if (it.id == style.id) it.copy(apiQuery = raw) else it
                        }
                        pendingTextStyleId = style.id
                        pendingTextSaveTick++
                    }
                )

                val showDropdown = focusedQueryStyleId == style.id &&
                    dismissedAutocompleteFor != (style.id to style.apiQuery)
                if (showDropdown) {
                    val suggestions = remember(style.apiQuery, deezerGenres) {
                        WidgetConfigStore.suggestStyleTags(style.apiQuery, deezerGenres, limit = 8)
                    }
                    if (suggestions.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(palette.pill)
                                .border(1.dp, palette.border, RoundedCornerShape(10.dp))
                                .padding(4.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            suggestions.forEach { preset ->
                                val active = style.apiQuery.equals(preset.apiQuery, ignoreCase = true)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(if (active) palette.cmdGreen.copy(alpha = 0.22f) else palette.cardSurface)
                                        .clickable {
                                            val next = draftStyles.map {
                                                if (it.id == style.id) {
                                                    it.copy(
                                                        apiQuery = preset.apiQuery,
                                                        chipLabel = preset.chipLabel,
                                                        badgeLabel = preset.badgeLabel
                                                    )
                                                } else it
                                            }
                                            dismissedAutocompleteFor = style.id to preset.apiQuery
                                            persistNow(
                                                nextStyles = next,
                                                changedQueries = listOf(style.id),
                                                message = "Tag Deezer : ${preset.apiQuery}"
                                            )
                                        }
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    CmdText(
                                        text = preset.apiQuery,
                                        color = if (active) palette.cmdGreenText else palette.textPrimary,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.weight(1f)
                                    )
                                    CmdText(
                                        text = preset.badgeLabel,
                                        color = palette.textMuted,
                                        fontSize = 9.sp
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
                CmdText(text = "PRESETS RAPIDES", color = palette.textMuted, fontSize = 9.sp)
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    WidgetConfigStore.STYLE_PRESETS.forEach { preset ->
                        val active = style.apiQuery.equals(preset.apiQuery, ignoreCase = true)
                        CmdPillButton(
                            text = preset.chipLabel,
                            bg = if (active) palette.cmdGreen else palette.pill,
                            fg = if (active) Color.Black else palette.textMuted,
                            height = 26.dp,
                            horizontalPadding = 9.dp,
                            fontSize = 9.sp,
                            onClick = {
                                val next = draftStyles.map {
                                    if (it.id == style.id) {
                                        it.copy(
                                            apiQuery = preset.apiQuery,
                                            chipLabel = preset.chipLabel,
                                            badgeLabel = preset.badgeLabel
                                        )
                                    } else it
                                }
                                dismissedAutocompleteFor = style.id to preset.apiQuery
                                persistNow(
                                    nextStyles = next,
                                    changedQueries = listOf(style.id),
                                    message = "Tag Deezer : ${preset.apiQuery}"
                                )
                            }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                if (pendingDeleteId == style.id) {
                    InlineConfirmBar(
                        label = "[ SUPPRIMER ${style.chipLabel} ? ]",
                        confirmText = "SUPPRIMER",
                        palette = palette,
                        onCancel = { pendingDeleteId = null },
                        onConfirm = {
                            if (draftStyles.size <= 1) {
                                onError("Impossible de supprimer le dernier genre.")
                            } else {
                                val next = draftStyles.filterNot { it.id == style.id }
                                    .mapIndexed { i, s -> s.copy(order = i) }
                                expandedId = null
                                persistNow(nextStyles = next, message = "Genre supprimé")
                            }
                            pendingDeleteId = null
                        }
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        CmdPillButton(
                            text = "SUPPRIMER",
                            bg = palette.pill,
                            fg = palette.danger,
                            modifier = Modifier.weight(1f),
                            height = 30.dp,
                            fontSize = 9.sp,
                            onClick = {
                                if (draftStyles.size <= 1) {
                                    onError("Gardez au moins 1 genre.")
                                } else {
                                    pendingDeleteId = style.id
                                }
                            }
                        )
                        CmdPillButton(
                            text = "FERMER",
                            bg = palette.pill,
                            fg = palette.textPrimary,
                            modifier = Modifier.weight(1f),
                            height = 30.dp,
                            fontSize = 9.sp,
                            onClick = { expandedId = null }
                        )
                    }
                }
            }
        }
    }

    CmdCard(palette = palette) {
        if (confirmReset) {
            InlineConfirmBar(
                label = "[ REMETTRE LES 5 GENRES PAR DÉFAUT ? ]",
                confirmText = "RESET",
                palette = palette,
                onCancel = { confirmReset = false },
                onConfirm = {
                    confirmReset = false
                    persistNow(
                        nextStyles = WidgetConfigStore.DEFAULT_STYLES,
                        changedQueries = WidgetConfigStore.DEFAULT_STYLES.map { it.id },
                        message = "Genres réinitialisés"
                    )
                }
            )
        } else {
            CmdPillButton(
                text = "RÉINITIALISER LES GENRES PAR DÉFAUT",
                bg = palette.pill,
                fg = palette.textMuted,
                modifier = Modifier.fillMaxWidth(),
                height = 34.dp,
                fontSize = 9.sp,
                onClick = { confirmReset = true }
            )
        }
    }
}

@Composable
private fun SeedsTabContent(
    savedConfig: WidgetConfig,
    palette: CmdPalette,
    nowTitle: String,
    nowArtist: String,
    onUpdateSeeds: (List<SeedTrack>, String?, String) -> Unit,
    onError: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val enabledStyles = savedConfig.enabledStyles()

    var subTab by remember { mutableStateOf(InspirationsSubTab.SEEDS) }
    var targetStyleId by remember { mutableStateOf<String?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var isSearching by remember { mutableStateOf(false) }
    var searchResults by remember { mutableStateOf<List<DeezerTrackHit>>(emptyList()) }
    val coverCache = remember { mutableStateMapOf<String, Bitmap>() }

    var showBatchInput by remember { mutableStateOf(false) }
    var batchText by remember { mutableStateOf("") }
    var batchProgress by remember { mutableStateOf<String?>(null) }
    var pendingRemoveKey by remember { mutableStateOf<String?>(null) }

    val targetLabel = targetStyleId?.let { id -> savedConfig.findStyle(id)?.chipLabel ?: "AUTO" } ?: "AUTO"
    val targetCount = WidgetConfigStore.seedCountForStyle(savedConfig, targetStyleId)

    CmdCard(palette = palette) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            InspirationsSubTab.values().forEach { tab ->
                val selected = tab == subTab
                CmdPillButton(
                    text = tab.label,
                    bg = if (selected) palette.cmdGreen else palette.pill,
                    fg = if (selected) Color.Black else palette.textMuted,
                    modifier = Modifier.weight(1f),
                    height = 30.dp,
                    fontSize = 9.sp,
                    onClick = { subTab = tab }
                )
            }
        }
    }

    if (subTab == InspirationsSubTab.FEEDBACK) {
        FeedbackTracksSection(
            palette = palette,
            onStatus = onError
        )
        return
    }

    LaunchedEffect(searchResults) {
        searchResults.forEach { hit ->
            val url = hit.coverUrl
            if (url != null && url !in coverCache) {
                WidgetConfigStore.downloadCoverBitmap(url)?.let { coverCache[url] = it }
            }
        }
    }

    fun runSearch() {
        val q = searchQuery.trim()
        if (q.length < 2) {
            onError("Tapez au moins 2 caractères.")
            return
        }
        scope.launch {
            isSearching = true
            searchResults = WidgetConfigStore.searchDeezerTracks(q, limit = 10)
            isSearching = false
            if (searchResults.isEmpty()) onError("Aucun résultat Deezer pour « $q ».")
        }
    }

    CmdCard(palette = palette) {
        CmdText(
            text = "GENRE CIBLE ($targetCount / ${WidgetConfigStore.MAX_SEEDS_PER_STYLE})",
            color = palette.textMuted,
            fontSize = 9.sp
        )
        Spacer(modifier = Modifier.height(5.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            CmdPillButton(
                text = "AUTO",
                bg = if (targetStyleId == null) palette.cmdGreen else palette.pill,
                fg = if (targetStyleId == null) Color.Black else palette.textMuted,
                height = 28.dp,
                horizontalPadding = 10.dp,
                fontSize = 9.sp,
                onClick = { targetStyleId = null }
            )
            enabledStyles.forEach { st ->
                val selected = targetStyleId == st.id
                CmdPillButton(
                    text = st.chipLabel,
                    bg = if (selected) palette.cmdGreen else palette.pill,
                    fg = if (selected) Color.Black else palette.textMuted,
                    height = 28.dp,
                    horizontalPadding = 10.dp,
                    fontSize = 9.sp,
                    onClick = { targetStyleId = st.id }
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            CmdTextInput(
                value = searchQuery,
                placeholder = "Artiste ou titre (Deezer)...",
                palette = palette,
                modifier = Modifier.weight(1f),
                imeAction = ImeAction.Search,
                onImeAction = { runSearch() },
                onValueChange = { searchQuery = it }
            )
            CmdPillButton(
                text = if (isSearching) "..." else "⌕",
                bg = palette.cmdGreen,
                fg = Color.Black,
                width = 42.dp,
                height = 38.dp,
                fontSize = 14.sp,
                onClick = { runSearch() }
            )
        }

        Spacer(modifier = Modifier.height(7.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            CmdPillButton(
                text = "+ PISTE EN COURS",
                bg = palette.pill,
                fg = palette.cmdGreenText,
                modifier = Modifier.weight(1f),
                height = 30.dp,
                fontSize = 9.sp,
                onClick = {
                    if (nowTitle.isBlank() || nowTitle == "YTM CMD" || nowArtist.isBlank()) {
                        onError("Aucune piste en cours détectée.")
                    } else if (!WidgetConfigStore.canAddSeedForStyle(savedConfig, targetStyleId)) {
                        onError("Limite de ${WidgetConfigStore.MAX_SEEDS_PER_STYLE} inspirations atteinte pour $targetLabel.")
                    } else {
                        scope.launch {
                            val match = WidgetConfigStore.searchDeezerTracks("$nowArtist $nowTitle", limit = 1)
                                .firstOrNull()
                            val key = WidgetConfigStore.buildSeedKey(nowTitle, nowArtist)
                            if (savedConfig.seeds.any { it.key == key }) {
                                onError("Cette piste est déjà enregistrée.")
                            } else {
                                val added = SeedTrack(
                                    key = key,
                                    title = match?.title ?: nowTitle,
                                    artist = match?.artist ?: nowArtist,
                                    deezerArtistId = match?.deezerArtistId ?: 0L,
                                    coverUrl = match?.coverUrl,
                                    styleId = targetStyleId
                                )
                                onUpdateSeeds(
                                    listOf(added) + savedConfig.seeds,
                                    targetStyleId,
                                    "Inspiration ajoutée : ${added.title}"
                                )
                            }
                        }
                    }
                }
            )
            CmdPillButton(
                text = if (showBatchInput) "FERMER LISTE" else "+ COLLER LISTE",
                bg = palette.pill,
                fg = palette.textPrimary,
                modifier = Modifier.weight(1f),
                height = 30.dp,
                fontSize = 9.sp,
                onClick = { showBatchInput = !showBatchInput }
            )
        }

        if (showBatchInput) {
            Spacer(modifier = Modifier.height(8.dp))
            CmdText(text = "1 ligne = Artiste - Titre", color = palette.textMuted, fontSize = 9.sp)
            Spacer(modifier = Modifier.height(3.dp))
            CmdTextInput(
                value = batchText,
                placeholder = "Daft Punk - One More Time\nMylène Farmer - Désenchantée",
                palette = palette,
                singleLine = false,
                minHeight = 84.dp,
                onValueChange = { batchText = it }
            )
            Spacer(modifier = Modifier.height(6.dp))
            CmdPillButton(
                text = batchProgress ?: "RÉSOUDRE & AJOUTER",
                bg = palette.cmdGreen,
                fg = Color.Black,
                modifier = Modifier.fillMaxWidth(),
                height = 32.dp,
                fontSize = 10.sp,
                onClick = {
                    if (batchProgress != null) return@CmdPillButton
                    val entries = parseBatchLines(batchText)
                    if (entries.isEmpty()) {
                        onError("Collez au moins une ligne valide.")
                        return@CmdPillButton
                    }
                    val remaining = WidgetConfigStore.MAX_SEEDS_PER_STYLE - targetCount
                    if (remaining <= 0) {
                        onError("Limite de ${WidgetConfigStore.MAX_SEEDS_PER_STYLE} inspirations atteinte pour $targetLabel.")
                        return@CmdPillButton
                    }
                    scope.launch {
                        val existing = savedConfig.seeds.associateBy { it.key }.toMutableMap()
                        var addedCount = 0
                        var skippedQuota = 0
                        entries.forEachIndexed { idx, (artist, title) ->
                            if (addedCount >= remaining) {
                                skippedQuota++
                                return@forEachIndexed
                            }
                            batchProgress = "RECHERCHE ${idx + 1}/${entries.size}..."
                            val hit = WidgetConfigStore.searchDeezerTracks("$artist $title".trim(), limit = 1)
                                .firstOrNull()
                            val finalTitle = hit?.title ?: title
                            val finalArtist = hit?.artist ?: artist.ifBlank { "Inconnu" }
                            val key = WidgetConfigStore.buildSeedKey(finalTitle, finalArtist)
                            if (key !in existing) {
                                existing[key] = SeedTrack(
                                    key = key,
                                    title = finalTitle,
                                    artist = finalArtist,
                                    deezerArtistId = hit?.deezerArtistId ?: 0L,
                                    coverUrl = hit?.coverUrl,
                                    styleId = targetStyleId
                                )
                                addedCount++
                            }
                        }
                        batchProgress = null
                        batchText = ""
                        showBatchInput = false
                        val suffix = if (skippedQuota > 0) " ($skippedQuota ignorée(s), max ${WidgetConfigStore.MAX_SEEDS_PER_STYLE}/style)" else ""
                        onUpdateSeeds(
                            existing.values.sortedByDescending { it.addedAt },
                            targetStyleId,
                            "$addedCount inspiration(s) ajoutée(s)$suffix."
                        )
                    }
                }
            )
        }
    }

    if (searchResults.isNotEmpty()) {
        CmdCard(palette = palette) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                CmdText(
                    text = "RÉSULTATS DEEZER (${searchResults.size})",
                    color = palette.cmdGreenText,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                CmdPillButton(
                    text = "EFFACER",
                    bg = palette.pill,
                    fg = palette.textMuted,
                    height = 24.dp,
                    horizontalPadding = 8.dp,
                    fontSize = 8.sp,
                    onClick = { searchResults = emptyList() }
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            searchResults.forEachIndexed { idx, hit ->
                if (idx > 0) Spacer(modifier = Modifier.height(5.dp))
                val key = WidgetConfigStore.buildSeedKey(hit.title, hit.artist)
                val existingSeed = savedConfig.seeds.firstOrNull { it.key == key }
                val alreadySaved = existingSeed != null
                val bmp = hit.coverUrl?.let { coverCache[it] }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.pill)
                        .padding(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CoverThumbnail(bmp = bmp, palette = palette, size = 40.dp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        CmdText(text = hit.title, color = palette.textPrimary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        CmdText(text = hit.artist, color = palette.textMuted, fontSize = 9.sp)
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    CmdPillButton(
                        text = if (alreadySaved) "✓" else "+",
                        bg = if (alreadySaved) palette.cardSurface else palette.cmdGreen,
                        fg = if (alreadySaved) palette.cmdGreenText else Color.Black,
                        width = 34.dp,
                        height = 34.dp,
                        fontSize = 14.sp,
                        onClick = {
                            if (alreadySaved) {
                                onUpdateSeeds(
                                    savedConfig.seeds.filterNot { it.key == key },
                                    existingSeed?.styleId,
                                    "Inspiration retirée : ${hit.title}"
                                )
                            } else if (!WidgetConfigStore.canAddSeedForStyle(savedConfig, targetStyleId)) {
                                onError("Limite de ${WidgetConfigStore.MAX_SEEDS_PER_STYLE} inspirations atteinte pour $targetLabel.")
                            } else {
                                val seed = SeedTrack(
                                    key = key,
                                    title = hit.title,
                                    artist = hit.artist,
                                    deezerArtistId = hit.deezerArtistId,
                                    coverUrl = hit.coverUrl,
                                    styleId = targetStyleId
                                )
                                onUpdateSeeds(
                                    listOf(seed) + savedConfig.seeds,
                                    targetStyleId,
                                    "Inspiration ajoutée : ${hit.title}"
                                )
                            }
                        }
                    )
                }
            }
        }
    }

    CmdCard(palette = palette) {
        CmdText(
            text = "INSPIRATIONS · $targetLabel ($targetCount / ${WidgetConfigStore.MAX_SEEDS_PER_STYLE})",
            color = palette.cmdGreenText,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold
        )
        CmdText(
            text = "Total tous styles (actifs et désactivés) : ${savedConfig.seeds.size}",
            color = palette.textMuted,
            fontSize = 9.sp
        )
        Spacer(modifier = Modifier.height(6.dp))

        if (savedConfig.seeds.isEmpty()) {
            CmdText(
                text = "Aucune inspiration enregistrée. Ajoutez des morceaux ci-dessus pour orienter les recommandations dès le premier lancement.",
                color = palette.textMuted,
                fontSize = 10.sp,
                maxLines = 3
            )
        } else {
            savedConfig.seeds.forEachIndexed { idx, seed ->
                if (idx > 0) Spacer(modifier = Modifier.height(5.dp))
                val styleObj = seed.styleId?.let { id -> savedConfig.findStyle(id) }
                val styleChip = when {
                    styleObj == null -> "AUTO"
                    styleObj.enabled -> styleObj.chipLabel
                    else -> "${styleObj.chipLabel} (OFF)"
                }

                if (pendingRemoveKey == seed.key) {
                    InlineConfirmBar(
                        label = "[ RETIRER ${seed.title} ? ]",
                        confirmText = "RETIRER",
                        palette = palette,
                        onCancel = { pendingRemoveKey = null },
                        onConfirm = {
                            onUpdateSeeds(
                                savedConfig.seeds.filterNot { it.key == seed.key },
                                seed.styleId,
                                "Inspiration retirée : ${seed.title}"
                            )
                            pendingRemoveKey = null
                        }
                    )
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.pill)
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(palette.cardSurface)
                                .padding(horizontal = 6.dp, vertical = 3.dp)
                        ) {
                            CmdText(
                                text = styleChip,
                                color = if (styleObj?.enabled == false) palette.textMuted else palette.cmdGreenText,
                                fontSize = 8.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            CmdText(text = seed.title, color = palette.textPrimary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            CmdText(text = seed.artist, color = palette.textMuted, fontSize = 9.sp)
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        CmdPillButton(
                            text = "✕",
                            bg = palette.cardSurface,
                            fg = palette.textMuted,
                            width = 28.dp,
                            height = 28.dp,
                            fontSize = 11.sp,
                            onClick = { pendingRemoveKey = seed.key }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FeedbackTracksSection(
    palette: CmdPalette,
    onStatus: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var items by remember { mutableStateOf<List<FeedbackTrackItem>>(emptyList()) }
    var filter by remember { mutableStateOf(FeedbackFilter.ALL) }
    var isLoading by remember { mutableStateOf(true) }

    fun reload() {
        scope.launch {
            isLoading = true
            items = withContext(Dispatchers.IO) { MusicRepository.getFeedbackTracks(context) }
            isLoading = false
        }
    }

    LaunchedEffect(Unit) { reload() }

    val likedCount = items.count { it.status == TrackFeedback.LIKED }
    val dislikedCount = items.count { it.status == TrackFeedback.DISLIKED }
    val displayed = when (filter) {
        FeedbackFilter.ALL -> items
        FeedbackFilter.LIKED -> items.filter { it.status == TrackFeedback.LIKED }
        FeedbackFilter.DISLIKED -> items.filter { it.status == TrackFeedback.DISLIKED }
    }

    fun applyChange(item: FeedbackTrackItem, nextStatus: TrackFeedback) {
        scope.launch {
            items = withContext(Dispatchers.IO) {
                val updated = MusicRepository.updateFeedbackFromApp(context, item, nextStatus)
                YtmGlanceWidget().updateAll(context)
                updated
            }
            val msg = when (nextStatus) {
                TrackFeedback.LIKED -> "Passé en liké : ${item.title}"
                TrackFeedback.DISLIKED -> "Passé en disliké : ${item.title}"
                TrackFeedback.NONE -> if (item.status == TrackFeedback.LIKED) {
                    "Like retiré : ${item.title}"
                } else {
                    "Dislike retiré : ${item.title}"
                }
            }
            onStatus(msg)
        }
    }

    CmdCard(palette = palette) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CmdText(
                text = "AVIS WIDGET (${items.size})",
                color = palette.cmdGreenText,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            CmdPillButton(
                text = "↻",
                bg = palette.pill,
                fg = palette.textMuted,
                width = 28.dp,
                height = 28.dp,
                fontSize = 12.sp,
                onClick = { reload() }
            )
        }

        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            CmdPillButton(
                text = "TOUS (${items.size})",
                bg = if (filter == FeedbackFilter.ALL) palette.cmdGreen else palette.pill,
                fg = if (filter == FeedbackFilter.ALL) Color.Black else palette.textMuted,
                modifier = Modifier.weight(1f),
                height = 28.dp,
                fontSize = 9.sp,
                onClick = { filter = FeedbackFilter.ALL }
            )
            CmdPillButton(
                text = "♥ ($likedCount)",
                bg = if (filter == FeedbackFilter.LIKED) palette.cmdGreen else palette.pill,
                fg = if (filter == FeedbackFilter.LIKED) Color.Black else palette.cmdGreenText,
                modifier = Modifier.weight(1f),
                height = 28.dp,
                fontSize = 9.sp,
                onClick = { filter = FeedbackFilter.LIKED }
            )
            CmdPillButton(
                text = "✕ ($dislikedCount)",
                bg = if (filter == FeedbackFilter.DISLIKED) palette.danger else palette.pill,
                fg = if (filter == FeedbackFilter.DISLIKED) Color.Black else palette.danger,
                modifier = Modifier.weight(1f),
                height = 28.dp,
                fontSize = 9.sp,
                onClick = { filter = FeedbackFilter.DISLIKED }
            )
        }

        Spacer(modifier = Modifier.height(5.dp))
        CmdText(
            text = "Touchez le statut actif pour le retirer, ou l'autre bouton pour inverser.",
            color = palette.textMuted,
            fontSize = 9.sp,
            maxLines = 2
        )

        Spacer(modifier = Modifier.height(8.dp))

        when {
            isLoading -> {
                CmdText(
                    text = "Chargement des titres...",
                    color = palette.textMuted,
                    fontSize = 10.sp
                )
            }
            displayed.isEmpty() -> {
                val emptyText = when (filter) {
                    FeedbackFilter.ALL -> "Aucun titre liké ou disliké pour l'instant. Utilisez ♥ ou ✕ sur le widget."
                    FeedbackFilter.LIKED -> "Aucun titre liké."
                    FeedbackFilter.DISLIKED -> "Aucun titre disliké."
                }
                CmdText(
                    text = emptyText,
                    color = palette.textMuted,
                    fontSize = 10.sp,
                    maxLines = 3
                )
            }
            else -> {
                displayed.forEachIndexed { idx, item ->
                    if (idx > 0) Spacer(modifier = Modifier.height(5.dp))
                    val isLiked = item.status == TrackFeedback.LIKED
                    val isDisliked = item.status == TrackFeedback.DISLIKED

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.pill)
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(palette.cardSurface)
                                .padding(horizontal = 6.dp, vertical = 3.dp)
                        ) {
                            CmdText(
                                text = if (isLiked) "♥" else "✕",
                                color = if (isLiked) palette.cmdGreenText else palette.danger,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            CmdText(
                                text = item.title,
                                color = palette.textPrimary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                            CmdText(
                                text = item.artist,
                                color = palette.textMuted,
                                fontSize = 9.sp
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        CmdPillButton(
                            text = "♥",
                            bg = if (isLiked) palette.cmdGreen else palette.cardSurface,
                            fg = if (isLiked) Color.Black else palette.cmdGreenText,
                            width = 30.dp,
                            height = 28.dp,
                            fontSize = 12.sp,
                            onClick = {
                                val next = if (isLiked) TrackFeedback.NONE else TrackFeedback.LIKED
                                applyChange(item, next)
                            }
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        CmdPillButton(
                            text = "✕",
                            bg = if (isDisliked) palette.danger else palette.cardSurface,
                            fg = if (isDisliked) Color.Black else palette.danger,
                            width = 30.dp,
                            height = 28.dp,
                            fontSize = 11.sp,
                            onClick = {
                                val next = if (isDisliked) TrackFeedback.NONE else TrackFeedback.DISLIKED
                                applyChange(item, next)
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SystemTabContent(
    savedConfig: WidgetConfig,
    palette: CmdPalette,
    listenerEnabled: Boolean,
    onOpenListenerSettings: () -> Unit,
    onRefreshStatus: () -> Unit,
    onToggleAccents: (Boolean) -> Unit,
    onExportJson: () -> Unit,
    onImportJson: () -> Unit,
    onResetAll: () -> Unit,
    onOpenOnboarding: () -> Unit
) {
    var confirmReset by remember { mutableStateOf(false) }

    CmdCard(palette = palette) {
        CmdText(text = "ACCÈS AUX NOTIFICATIONS", color = palette.textMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        Spacer(modifier = Modifier.height(5.dp))
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            CmdText(
                text = if (listenerEnabled) "● ACTIF (LECTURE DÉTECTÉE)" else "● INACTIF",
                color = if (listenerEnabled) palette.cmdGreenText else palette.danger,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            CmdPillButton(
                text = "↻",
                bg = palette.pill,
                fg = palette.textMuted,
                width = 30.dp,
                height = 30.dp,
                fontSize = 12.sp,
                onClick = onRefreshStatus
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        CmdPillButton(
            text = "OUVRIR PARAMÈTRES ANDROID",
            bg = palette.pill,
            fg = palette.textPrimary,
            modifier = Modifier.fillMaxWidth(),
            height = 34.dp,
            fontSize = 10.sp,
            onClick = onOpenListenerSettings
        )
    }

    CmdCard(palette = palette) {
        CmdText(text = "RENDU DOT-MATRIX (APERÇU ACCENTS)", color = palette.textMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        Spacer(modifier = Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(palette.pill)
                .padding(horizontal = 12.dp, vertical = 12.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            DotMatrixBanner(
                text = "DÉSENCHANTÉE ÇA",
                textColor = palette.textPrimary,
                preserveAccents = savedConfig.preserveDotAccents,
                maxWidthDp = LocalConfiguration.current.screenWidthDp.toFloat() - 80f
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            CmdPillButton(
                text = "ACCENTS (É, Ç)",
                bg = if (savedConfig.preserveDotAccents) palette.cmdGreen else palette.pill,
                fg = if (savedConfig.preserveDotAccents) Color.Black else palette.textMuted,
                modifier = Modifier.weight(1f),
                height = 32.dp,
                fontSize = 9.sp,
                onClick = { onToggleAccents(true) }
            )
            CmdPillButton(
                text = "ASCII (E, C)",
                bg = if (!savedConfig.preserveDotAccents) palette.cmdGreen else palette.pill,
                fg = if (!savedConfig.preserveDotAccents) Color.Black else palette.textMuted,
                modifier = Modifier.weight(1f),
                height = 32.dp,
                fontSize = 9.sp,
                onClick = { onToggleAccents(false) }
            )
        }
    }

    CmdCard(palette = palette) {
        CmdText(text = "SAUVEGARDE & RESET", color = palette.textMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        Spacer(modifier = Modifier.height(6.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            CmdPillButton(
                text = "EXPORTER JSON",
                bg = palette.pill,
                fg = palette.textPrimary,
                modifier = Modifier.weight(1f),
                height = 34.dp,
                fontSize = 9.sp,
                onClick = onExportJson
            )
            CmdPillButton(
                text = "IMPORTER JSON",
                bg = palette.pill,
                fg = palette.textPrimary,
                modifier = Modifier.weight(1f),
                height = 34.dp,
                fontSize = 9.sp,
                onClick = onImportJson
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        if (confirmReset) {
            InlineConfirmBar(
                label = "[ TOUT RÉINITIALISER (GENRES + INSPIRATIONS) ? ]",
                confirmText = "RESET",
                palette = palette,
                onCancel = { confirmReset = false },
                onConfirm = {
                    confirmReset = false
                    onResetAll()
                }
            )
        } else {
            CmdPillButton(
                text = "RÉINITIALISER LA CONFIGURATION",
                bg = palette.pill,
                fg = palette.danger,
                modifier = Modifier.fillMaxWidth(),
                height = 34.dp,
                fontSize = 9.sp,
                onClick = { confirmReset = true }
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        CmdPillButton(
            text = "RELANCER LE GUIDE DE DÉMARRAGE",
            bg = palette.pill,
            fg = palette.cmdGreenText,
            modifier = Modifier.fillMaxWidth(),
            height = 34.dp,
            fontSize = 9.sp,
            onClick = onOpenOnboarding
        )
    }
}

@Composable
internal fun CmdCard(palette: CmdPalette, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(palette.cardSurface)
            .border(1.dp, palette.border, RoundedCornerShape(22.dp))
            .padding(horizontal = 11.dp, vertical = 10.dp)
    ) {
        content()
    }
}

@Composable
internal fun CmdPillButton(
    text: String,
    bg: Color,
    fg: Color,
    modifier: Modifier = Modifier,
    width: Dp? = null,
    height: Dp = 32.dp,
    horizontalPadding: Dp = 6.dp,
    fontSize: TextUnit = 10.sp,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .then(if (width != null) Modifier.width(width) else Modifier)
            .height(height)
            .clip(RoundedCornerShape(9.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = horizontalPadding),
        contentAlignment = Alignment.Center
    ) {
        CmdText(text = text, color = fg, fontSize = fontSize, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun CmdTextInput(
    value: String,
    placeholder: String,
    palette: CmdPalette,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    minHeight: Dp = 38.dp,
    imeAction: ImeAction = ImeAction.Done,
    onImeAction: () -> Unit = {},
    onFocusChanged: (Boolean) -> Unit = {},
    onValueChange: (String) -> Unit
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = minHeight)
            .clip(RoundedCornerShape(9.dp))
            .background(palette.pill)
            .border(1.dp, palette.border, RoundedCornerShape(9.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart
    ) {
        if (value.isEmpty()) {
            CmdText(
                text = placeholder,
                color = palette.textMuted.copy(alpha = 0.6f),
                fontSize = 11.sp,
                maxLines = if (singleLine) 1 else 3
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = singleLine,
            cursorBrush = SolidColor(palette.cmdGreenText),
            textStyle = TextStyle(color = palette.textPrimary, fontSize = 11.sp, fontFamily = FontFamily.Monospace),
            keyboardOptions = KeyboardOptions(imeAction = imeAction),
            keyboardActions = KeyboardActions(onSearch = { onImeAction() }, onDone = { onImeAction() }),
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { onFocusChanged(it.isFocused) }
                .heightIn(min = if (singleLine) 0.dp else (minHeight - 16.dp).coerceAtLeast(0.dp))
        )
    }
}

@Composable
private fun InlineConfirmBar(
    label: String,
    confirmText: String,
    palette: CmdPalette,
    onCancel: () -> Unit,
    onConfirm: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(palette.pill)
            .padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        CmdText(text = label, color = palette.cmdGreenText, fontSize = 10.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 2)
        Spacer(modifier = Modifier.height(7.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CmdPillButton(text = "ANNULER", bg = Color(0xFF262626), fg = palette.textMuted, modifier = Modifier.weight(1f), height = 32.dp, fontSize = 10.sp, onClick = onCancel)
            CmdPillButton(text = confirmText, bg = palette.cmdGreen, fg = Color.Black, modifier = Modifier.weight(1f), height = 32.dp, fontSize = 10.sp, onClick = onConfirm)
        }
    }
}

@Composable
private fun CoverThumbnail(bmp: Bitmap?, palette: CmdPalette, size: Dp) {
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(size)
                .clip(RoundedCornerShape(10.dp))
        )
    } else {
        Box(
            modifier = Modifier
                .size(size)
                .clip(RoundedCornerShape(10.dp))
                .background(palette.cardSurface),
            contentAlignment = Alignment.Center
        ) {
            CmdText(text = "♪", color = palette.cmdGreenText, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
internal fun DotMatrixBanner(
    text: String,
    textColor: Color,
    preserveAccents: Boolean,
    maxWidthDp: Float
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val argb = textColor.toArgb()
    val bitmap = remember(text, argb, preserveAccents, maxWidthDp) {
        DotMatrixRenderer.renderTitleBitmap(
            context = context,
            rawText = text,
            maxWidthDp = maxWidthDp.coerceAtLeast(100f),
            textColor = argb,
            preserveAccents = preserveAccents
        )
    }
    Image(
        bitmap = bitmap.asImageBitmap(),
        contentDescription = text,
        contentScale = ContentScale.Fit,
        filterQuality = FilterQuality.None,
        modifier = Modifier
            .width(with(density) { bitmap.width.toDp() })
            .height(with(density) { bitmap.height.toDp() })
    )
}

@Composable
internal fun CmdDottedLine(palette: CmdPalette) {
    CmdText(
        text = "········································································",
        color = palette.cmdGreenText,
        fontSize = 9.sp,
        fontWeight = FontWeight.Bold
    )
}

@Composable
internal fun CmdText(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 11.sp,
    fontWeight: FontWeight = FontWeight.Normal,
    textAlign: TextAlign = TextAlign.Start,
    maxLines: Int = 1
) {
    BasicText(
        text = text,
        modifier = modifier,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        style = TextStyle(
            color = color,
            fontSize = fontSize,
            fontWeight = fontWeight,
            fontFamily = FontFamily.Monospace,
            textAlign = textAlign
        )
    )
}
