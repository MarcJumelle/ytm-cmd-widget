package com.ytm.cmdwidget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.LruCache
import android.util.Xml
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.palette.graphics.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale

val Context.dataStore by preferencesDataStore(name = "ytm_cmd_prefs")

sealed class CoverUpdate {
    object Keep : CoverUpdate()
    object Clear : CoverUpdate()
    data class Provided(val bitmap: Bitmap) : CoverUpdate()
}

data class PlaybackSnapshot(
    val title: String,
    val artist: String,
    val isPlaying: Boolean,
    val ambientColor: Int,
    val borderColor: Int,
    val pillColor: Int,
    val trackKey: String,
    val videoId: String?,
    val cover: Bitmap?
)

data class WidgetUiState(
    val playback: PlaybackSnapshot,
    val dotTitleBitmap: Bitmap,
    val activeStyle: String,
    val isLiked: Boolean,
    val pendingDislike: PendingDislike?,
    val suggestions: List<Pair<TrackSuggestion, Bitmap?>>,
    val isRefreshing: Boolean
)

object MusicRepository {
    private const val MAX_CACHE_FILES = 100
    private const val MAX_NP_CACHE_FILES = 60
    private const val POOL_MAX_AGE_MS = 6L * 60L * 60L * 1000L
    private const val MAX_DOWNLOAD_BYTES = 4 * 1024 * 1024
    private const val AMBIENT_ALGO_VERSION = 2
    private const val LAUNCH_MATCH_WINDOW_MS = 15_000L
    private const val MAX_RECENT_SLOT_IDS = 40

    private const val COVER_SOURCE_NONE = "none"
    private const val COVER_SOURCE_YTM = "ytm"
    private const val COVER_SOURCE_SUGGESTION = "suggestion"
    private const val COVER_SOURCE_ITUNES = "itunes"

    private val KEY_ACTIVE_STYLE = stringPreferencesKey("active_style")
    private val KEY_LIKED_KEYS = stringSetPreferencesKey("liked_keys")
    private val KEY_DISLIKED_KEYS = stringSetPreferencesKey("disliked_keys")

    private val KEY_PENDING_DISLIKE_KEY = stringPreferencesKey("pending_dislike_key")
    private val KEY_PENDING_DISLIKE_TITLE = stringPreferencesKey("pending_dislike_title")
    private val KEY_PENDING_DISLIKE_VIDEO_ID = stringPreferencesKey("pending_dislike_video_id")

    private val KEY_CURRENT_SLOTS_JSON = stringPreferencesKey("current_slots_json")
    private val KEY_SLOTS_VERSION = longPreferencesKey("slots_version")
    private val KEY_IS_REFRESHING = booleanPreferencesKey("is_refreshing")

    private val KEY_NOW_TITLE = stringPreferencesKey("now_title")
    private val KEY_NOW_ARTIST = stringPreferencesKey("now_artist")
    private val KEY_NOW_PLAYING = booleanPreferencesKey("now_playing")
    private val KEY_NOW_AMBIENT = intPreferencesKey("now_ambient")
    private val KEY_AMBIENT_VERSION = intPreferencesKey("ambient_algo_version")
    private val KEY_NOW_TRACK_KEY = stringPreferencesKey("now_track_key")
    private val KEY_NOW_VIDEO_ID = stringPreferencesKey("now_video_id")
    private val KEY_NOW_COVER_VERSION = longPreferencesKey("now_cover_version")
    private val KEY_NOW_COVER_SOURCE = stringPreferencesKey("now_cover_source")
    private val KEY_NOW_ITUNES_ATTEMPTED_KEY = stringPreferencesKey("now_itunes_attempted_key")

    private val KEY_LAUNCHED_KEY = stringPreferencesKey("launched_track_key")
    private val KEY_LAUNCHED_VIDEO_ID = stringPreferencesKey("launched_video_id")
    private val KEY_LAUNCHED_AT = longPreferencesKey("launched_at_ms")
    private val KEY_RECENT_SLOT_IDS = stringPreferencesKey("recent_slot_ids")

    private val ioMutex = Mutex()
    private val coverMemoryCache = LruCache<String, Bitmap>(24)

    private data class RawWidgetPrefs(
        val title: String,
        val artist: String,
        val isPlaying: Boolean,
        val ambientColor: Int,
        val ambientVersion: Int,
        val trackKey: String,
        val videoId: String?,
        val coverVersion: Long,
        val activeStyle: String,
        val likedKeys: Set<String>,
        val pendingDislike: PendingDislike?,
        val slotsJson: String?,
        val slotsVersion: Long,
        val isRefreshing: Boolean
    )

    private sealed class ItunesSearchResult {
        data class Found(val artUrl: String) : ItunesSearchResult()
        object NotFound : ItunesSearchResult()
        object NetworkError : ItunesSearchResult()
    }

    private fun appContext(context: Context): Context = context.applicationContext

    private fun stylePoolCacheFile(context: Context, style: String): File {
        val safeName = style.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "_")
        return File(context.cacheDir, "pool_$safeName.json")
    }

    private fun styleLastSlotsFile(context: Context, style: String): File {
        val safeName = style.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "_")
        return File(context.cacheDir, "slots_$safeName.json")
    }

    private fun artCacheFile(context: Context, videoId: String): File =
        File(context.cacheDir, "art_$videoId.jpg")

    private fun currentCoverFile(context: Context): File =
        File(context.cacheDir, "current_cover.jpg")

    private fun nowPlayingArtFile(context: Context, normKey: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(normKey.toByteArray(Charsets.UTF_8))
        val hex = digest.take(8).joinToString("") { String.format(Locale.ROOT, "%02x", it) }
        return File(context.cacheDir, "np_art_$hex.jpg")
    }

    fun observeWidgetUiState(context: Context): Flow<WidgetUiState> {
        val ctx = appContext(context)
        return ctx.dataStore.data
            .map { prefs ->
                val title = prefs[KEY_NOW_TITLE] ?: TrackConstants.DEFAULT_TITLE
                val artist = prefs[KEY_NOW_ARTIST] ?: TrackConstants.DEFAULT_ARTIST
                val pendingKey = prefs[KEY_PENDING_DISLIKE_KEY]
                val pendingTitle = prefs[KEY_PENDING_DISLIKE_TITLE]
                val pending = if (!pendingKey.isNullOrBlank()) {
                    PendingDislike(
                        key = pendingKey,
                        title = pendingTitle?.ifBlank { title } ?: title,
                        videoId = prefs[KEY_PENDING_DISLIKE_VIDEO_ID]
                    )
                } else null

                RawWidgetPrefs(
                    title = title,
                    artist = artist,
                    isPlaying = prefs[KEY_NOW_PLAYING] ?: false,
                    ambientColor = prefs[KEY_NOW_AMBIENT] ?: TrackConstants.DEFAULT_AMBIENT_COLOR,
                    ambientVersion = prefs[KEY_AMBIENT_VERSION] ?: 0,
                    trackKey = prefs[KEY_NOW_TRACK_KEY] ?: TrackUtils.normalizeTrackKey(title, artist),
                    videoId = prefs[KEY_NOW_VIDEO_ID],
                    coverVersion = prefs[KEY_NOW_COVER_VERSION] ?: 0L,
                    activeStyle = prefs[KEY_ACTIVE_STYLE] ?: TrackConstants.DEFAULT_STYLE,
                    likedKeys = prefs[KEY_LIKED_KEYS] ?: emptySet(),
                    pendingDislike = pending,
                    slotsJson = prefs[KEY_CURRENT_SLOTS_JSON],
                    slotsVersion = prefs[KEY_SLOTS_VERSION] ?: 0L,
                    isRefreshing = prefs[KEY_IS_REFRESHING] ?: false
                )
            }
            .distinctUntilChanged()
            .map { raw -> buildWidgetUiState(ctx, raw) }
            .flowOn(Dispatchers.IO)
    }

    suspend fun loadWidgetUiState(context: Context): WidgetUiState =
        observeWidgetUiState(context).first()

    private suspend fun buildWidgetUiState(context: Context, raw: RawWidgetPrefs): WidgetUiState {
        val cover = if (raw.coverVersion > 0L) {
            loadCurrentCover(context, raw.coverVersion)
        } else null

        val resolvedAmbient = if (cover != null && raw.ambientVersion != AMBIENT_ALGO_VERSION) {
            extractAmbientColor(cover)
        } else {
            raw.ambientColor
        }

        val isLiked = raw.title != TrackConstants.DEFAULT_TITLE && (
            raw.trackKey in raw.likedKeys || (raw.videoId != null && raw.videoId in raw.likedKeys)
            )

        val parsedSlots = parseTracksFromJson(raw.slotsJson)
            .filter { it.style == raw.activeStyle }
            .ifEmpty { loadSavedStyleSlots(context, raw.activeStyle) }
            .ifEmpty { TrackConstants.fallbackTracksFor(raw.activeStyle) }
            .take(TrackConstants.SLOTS_COUNT)

        val suggestionsWithArt = parsedSlots.map { track ->
            track to loadCachedCover(context, track.videoId)
        }

        val dotTitleBmp = NothingDotRenderer.getOrRenderDotText(
            text = raw.title.uppercase(Locale.ROOT),
            textSizePx = 44f,
            colorInt = Color.parseColor("#F5F5F5"),
            maxWidthPx = 560
        )

        val snapshot = PlaybackSnapshot(
            title = raw.title,
            artist = raw.artist,
            isPlaying = raw.isPlaying,
            ambientColor = resolvedAmbient,
            borderColor = deriveBorderColor(resolvedAmbient),
            pillColor = derivePillColor(resolvedAmbient),
            trackKey = raw.trackKey,
            videoId = raw.videoId,
            cover = cover
        )

        return WidgetUiState(
            playback = snapshot,
            dotTitleBitmap = dotTitleBmp,
            activeStyle = raw.activeStyle,
            isLiked = isLiked,
            pendingDislike = raw.pendingDislike,
            suggestions = suggestionsWithArt,
            isRefreshing = raw.isRefreshing
        )
    }

    suspend fun savePlaybackState(
        context: Context,
        title: String,
        artist: String,
        playing: Boolean,
        coverUpdate: CoverUpdate = CoverUpdate.Keep
    ): Boolean = withContext(Dispatchers.IO) {
        val ctx = appContext(context)
        val safeTitle = title.ifBlank { TrackConstants.DEFAULT_TITLE }
        val safeArtist = artist.ifBlank {
            if (safeTitle == TrackConstants.DEFAULT_TITLE) TrackConstants.DEFAULT_ARTIST else TrackConstants.UNKNOWN_ARTIST
        }
        val normKey = TrackUtils.normalizeTrackKey(safeTitle, safeArtist)

        val stateChanged = ioMutex.withLock {
            val prefs = ctx.dataStore.data.first()
            val prevKey = prefs[KEY_NOW_TRACK_KEY]
            val prevVideoId = prefs[KEY_NOW_VIDEO_ID]
            val prevCoverVersion = prefs[KEY_NOW_COVER_VERSION] ?: 0L
            val prevAmbientVersion = prefs[KEY_AMBIENT_VERSION] ?: 0
            val prevCoverSource = prefs[KEY_NOW_COVER_SOURCE] ?: COVER_SOURCE_NONE
            val prevAttemptedKey = prefs[KEY_NOW_ITUNES_ATTEMPTED_KEY]

            val launchedKey = prefs[KEY_LAUNCHED_KEY]
            val launchedVideoId = prefs[KEY_LAUNCHED_VIDEO_ID]
            val launchedAt = prefs[KEY_LAUNCHED_AT] ?: 0L

            val nowMs = System.currentTimeMillis()
            val withinLaunchWindow = launchedAt > 0L && (nowMs - launchedAt) in 0L..LAUNCH_MATCH_WINDOW_MS
            val trackChanged = prevKey != normKey

            val launchExactMatch = !launchedVideoId.isNullOrBlank() && launchedKey == normKey
            val launchWindowMatch = !launchedVideoId.isNullOrBlank() && trackChanged && withinLaunchWindow
            val consumedLaunch = launchExactMatch || launchWindowMatch

            val resolvedVideoId = when {
                consumedLaunch -> launchedVideoId
                !trackChanged -> prevVideoId
                else -> null
            }

            var newAmbient = prefs[KEY_NOW_AMBIENT] ?: TrackConstants.DEFAULT_AMBIENT_COLOR
            var newAmbientVersion = prevAmbientVersion
            var newCoverVersion = prevCoverVersion
            var newCoverSource = prevCoverSource
            var newAttemptedKey = if (trackChanged) null else prevAttemptedKey
            val coverFile = currentCoverFile(ctx)

            // 1. Priorité : jaquette carrée en cache de la suggestion lancée
            val suggestionCoverFile = resolvedVideoId?.let { artCacheFile(ctx, it) }
            val hasSuggestionCover = suggestionCoverFile != null && suggestionCoverFile.exists()
            val shouldApplySuggestionCover = hasSuggestionCover && (
                trackChanged ||
                    prevVideoId != resolvedVideoId ||
                    prevCoverSource != COVER_SOURCE_SUGGESTION ||
                    prevCoverVersion == 0L ||
                    !coverFile.exists()
                )

            // 2. Priorité : pochette carrée iTunes déjà en cache pour ce morceau
            val npArtFile = if (safeTitle != TrackConstants.DEFAULT_TITLE && normKey.isNotBlank()) {
                nowPlayingArtFile(ctx, normKey)
            } else null
            val hasItunesArt = npArtFile != null && npArtFile.exists()
            val shouldApplyItunesCover = !hasSuggestionCover && hasItunesArt && (
                trackChanged ||
                    prevCoverSource != COVER_SOURCE_ITUNES ||
                    prevCoverVersion == 0L ||
                    !coverFile.exists()
                )

            var appliedCleanCover = false
            if (shouldApplySuggestionCover && suggestionCoverFile != null) {
                val suggestionBmp = decodeSquareBitmapFromFile(suggestionCoverFile)
                if (suggestionBmp != null) {
                    newAmbient = extractAmbientColor(suggestionBmp)
                    newAmbientVersion = AMBIENT_ALGO_VERSION
                    if (saveBitmapAtomically(coverFile, suggestionBmp)) {
                        newCoverVersion = if (nowMs > prevCoverVersion) nowMs else prevCoverVersion + 1L
                        newCoverSource = COVER_SOURCE_SUGGESTION
                        newAttemptedKey = normKey
                        coverMemoryCache.put("__current__@$newCoverVersion", suggestionBmp)
                    }
                    appliedCleanCover = true
                }
            } else if (shouldApplyItunesCover && npArtFile != null) {
                val itunesBmp = decodeSquareBitmapFromFile(npArtFile)
                if (itunesBmp != null) {
                    touchFile(npArtFile)
                    newAmbient = extractAmbientColor(itunesBmp)
                    newAmbientVersion = AMBIENT_ALGO_VERSION
                    if (saveBitmapAtomically(coverFile, itunesBmp)) {
                        newCoverVersion = if (nowMs > prevCoverVersion) nowMs else prevCoverVersion + 1L
                        newCoverSource = COVER_SOURCE_ITUNES
                        newAttemptedKey = normKey
                        coverMemoryCache.put("__current__@$newCoverVersion", itunesBmp)
                    }
                    appliedCleanCover = true
                }
            }

            // 3. Fallback temporaire YTM (protège les pochettes carrées déjà en place)
            val protectExistingCleanCover = !trackChanged &&
                (prevCoverSource == COVER_SOURCE_SUGGESTION || prevCoverSource == COVER_SOURCE_ITUNES) &&
                coverFile.exists()

            if (!appliedCleanCover && !protectExistingCleanCover) {
                when (coverUpdate) {
                    is CoverUpdate.Provided -> {
                        val rawBmp = coverUpdate.bitmap
                        if (!rawBmp.isRecycled) {
                            val square = cropAndScaleToSquare(rawBmp, TrackConstants.COVER_SIZE_PX)
                            newAmbient = extractAmbientColor(square)
                            newAmbientVersion = AMBIENT_ALGO_VERSION
                            if (saveBitmapAtomically(coverFile, square)) {
                                newCoverVersion = if (nowMs > prevCoverVersion) nowMs else prevCoverVersion + 1L
                                newCoverSource = COVER_SOURCE_YTM
                                coverMemoryCache.put("__current__@$newCoverVersion", square)
                            }
                        }
                    }
                    CoverUpdate.Clear -> {
                        if (coverFile.exists()) coverFile.delete()
                        newAmbient = TrackConstants.DEFAULT_AMBIENT_COLOR
                        newAmbientVersion = AMBIENT_ALGO_VERSION
                        newCoverVersion = 0L
                        newCoverSource = COVER_SOURCE_NONE
                    }
                    CoverUpdate.Keep -> {
                        if (trackChanged && !coverFile.exists()) {
                            newAmbient = TrackConstants.DEFAULT_AMBIENT_COLOR
                            newAmbientVersion = AMBIENT_ALGO_VERSION
                            newCoverVersion = 0L
                            newCoverSource = COVER_SOURCE_NONE
                        } else if (prevAmbientVersion != AMBIENT_ALGO_VERSION && coverFile.exists()) {
                            decodeSquareBitmapFromFile(coverFile)?.let { cachedBmp ->
                                newAmbient = extractAmbientColor(cachedBmp)
                                newAmbientVersion = AMBIENT_ALGO_VERSION
                            }
                        }
                    }
                }
            }

            val changed = prevKey != normKey ||
                prevVideoId != resolvedVideoId ||
                prevCoverSource != newCoverSource ||
                prefs[KEY_NOW_TITLE] != safeTitle ||
                prefs[KEY_NOW_ARTIST] != safeArtist ||
                prefs[KEY_NOW_PLAYING] != playing ||
                prefs[KEY_NOW_AMBIENT] != newAmbient ||
                prevAmbientVersion != newAmbientVersion ||
                prefs[KEY_NOW_COVER_VERSION] != newCoverVersion

            if (changed || prevAttemptedKey != newAttemptedKey || consumedLaunch) {
                ctx.dataStore.edit { editPrefs ->
                    if (changed) {
                        editPrefs[KEY_NOW_TITLE] = safeTitle
                        editPrefs[KEY_NOW_ARTIST] = safeArtist
                        editPrefs[KEY_NOW_PLAYING] = playing
                        editPrefs[KEY_NOW_AMBIENT] = newAmbient
                        editPrefs[KEY_AMBIENT_VERSION] = newAmbientVersion
                        editPrefs[KEY_NOW_TRACK_KEY] = normKey
                        editPrefs[KEY_NOW_COVER_VERSION] = newCoverVersion
                        editPrefs[KEY_NOW_COVER_SOURCE] = newCoverSource
                        if (resolvedVideoId != null) {
                            editPrefs[KEY_NOW_VIDEO_ID] = resolvedVideoId
                        } else {
                            editPrefs.remove(KEY_NOW_VIDEO_ID)
                        }
                    }
                    if (newAttemptedKey != null) {
                        editPrefs[KEY_NOW_ITUNES_ATTEMPTED_KEY] = newAttemptedKey
                    } else {
                        editPrefs.remove(KEY_NOW_ITUNES_ATTEMPTED_KEY)
                    }
                    if (consumedLaunch) {
                        editPrefs.remove(KEY_LAUNCHED_KEY)
                        editPrefs.remove(KEY_LAUNCHED_VIDEO_ID)
                        editPrefs.remove(KEY_LAUNCHED_AT)
                    }
                }
            }
            changed
        }

        if (safeTitle != TrackConstants.DEFAULT_TITLE) {
            DeezerRecommendationEngine.onPlaybackObserved(ctx, safeTitle, safeArtist, playing)
        }
        stateChanged
    }

    suspend fun updatePlayingFlag(context: Context, playing: Boolean) = withContext(Dispatchers.IO) {
        val ctx = appContext(context)
        ioMutex.withLock {
            ctx.dataStore.edit { prefs ->
                prefs[KEY_NOW_PLAYING] = playing
            }
        }
    }

    suspend fun getCurrentTrackKeyAndCoverStatus(context: Context): Triple<String?, Boolean, Long> =
        withContext(Dispatchers.IO) {
            val prefs = appContext(context).dataStore.data.first()
            val key = prefs[KEY_NOW_TRACK_KEY]
            val version = prefs[KEY_NOW_COVER_VERSION] ?: 0L
            Triple(key, version > 0L, version)
        }

    suspend fun getCurrentTitle(context: Context): String =
        appContext(context).dataStore.data.first()[KEY_NOW_TITLE] ?: TrackConstants.DEFAULT_TITLE

    suspend fun recordLaunchedTrack(context: Context, track: TrackSuggestion) = withContext(Dispatchers.IO) {
        val ctx = appContext(context)
        val normKey = TrackUtils.normalizeTrackKey(track.title, track.artist)
        ioMutex.withLock {
            val cachedFile = artCacheFile(ctx, track.videoId)
            if (cachedFile.exists()) {
                touchFile(cachedFile)
            }
            ctx.dataStore.edit { prefs ->
                prefs[KEY_LAUNCHED_KEY] = normKey
                prefs[KEY_LAUNCHED_VIDEO_ID] = track.videoId
                prefs[KEY_LAUNCHED_AT] = System.currentTimeMillis()
            }
        }
    }

    suspend fun replaceSlotWithNewTrack(
        context: Context,
        slotIndex: Int,
        launchedVideoId: String
    ): Pair<String, Boolean>? = withContext(Dispatchers.IO) {
        val ctx = appContext(context)
        ioMutex.withLock {
            val prefs = ctx.dataStore.data.first()
            val activeStyle = prefs[KEY_ACTIVE_STYLE] ?: TrackConstants.DEFAULT_STYLE
            val disliked = prefs[KEY_DISLIKED_KEYS] ?: emptySet()
            val liked = prefs[KEY_LIKED_KEYS] ?: emptySet()

            val currentSlots = parseTracksFromJson(prefs[KEY_CURRENT_SLOTS_JSON])
                .filter { it.style == activeStyle }
                .ifEmpty { loadSavedStyleSlots(ctx, activeStyle) }
                .ifEmpty { TrackConstants.fallbackTracksFor(activeStyle) }
                .take(TrackConstants.SLOTS_COUNT)
                .toMutableList()

            val target = currentSlots.getOrNull(slotIndex) ?: return@withLock null
            if (target.videoId != launchedVideoId) return@withLock null

            val recentIds = prefs[KEY_RECENT_SLOT_IDS]
                ?.split(",")
                ?.filter { it.isNotBlank() }
                ?.toMutableList()
                ?: mutableListOf()
            recentIds.remove(launchedVideoId)
            recentIds.add(launchedVideoId)
            while (recentIds.size > MAX_RECENT_SLOT_IDS) {
                recentIds.removeAt(0)
            }

            val currentIds = currentSlots.map { it.videoId }.toSet()
            val otherIds = currentSlots
                .filterIndexed { idx, _ -> idx != slotIndex }
                .map { it.videoId }
                .toSet()
            val otherArtists = currentSlots
                .filterIndexed { idx, _ -> idx != slotIndex }
                .map { DeezerRecommendationEngine.normalizeSimple(it.artist) }
                .toSet()

            val diskPool = loadPoolFromDisk(ctx, activeStyle)
            val pool = if (diskPool.isNotEmpty()) diskPool else TrackConstants.fallbackTracksFor(activeStyle)

            val allowed = pool.filter { track ->
                val key = TrackUtils.normalizeTrackKey(track.title, track.artist)
                track.videoId !in disliked && key !in disliked && track.videoId !in currentIds
            }

            val freshCandidates = allowed.filterNot { it.videoId in recentIds }
            val online = isOnline(ctx)
            val candidatePool = when {
                freshCandidates.isNotEmpty() -> {
                    if (!online) freshCandidates.filter { artCacheFile(ctx, it.videoId).exists() }.ifEmpty { freshCandidates }
                    else freshCandidates
                }
                allowed.isNotEmpty() -> {
                    if (!online) allowed.filter { artCacheFile(ctx, it.videoId).exists() }.ifEmpty { allowed }
                    else allowed
                }
                else -> emptyList()
            }

            val replacement = candidatePool
                .sortedByDescending { track ->
                    val key = TrackUtils.normalizeTrackKey(track.title, track.artist)
                    track.videoId in liked || key in liked
                }
                .take(16)
                .shuffled()
                .firstOrNull {
                    it.videoId !in otherIds &&
                        it.videoId != launchedVideoId &&
                        DeezerRecommendationEngine.normalizeSimple(it.artist) !in otherArtists
                }
                ?: candidatePool.firstOrNull { it.videoId !in otherIds && it.videoId != launchedVideoId }

            val updatedRecentStr = recentIds.joinToString(",")
            if (replacement == null) {
                ctx.dataStore.edit { it[KEY_RECENT_SLOT_IDS] = updatedRecentStr }
                return@withLock null
            }

            currentSlots[slotIndex] = replacement
            val json = serializeTracksToJson(currentSlots)
            writeTextSafely(styleLastSlotsFile(ctx, activeStyle), json)

            val needsArt = !artCacheFile(ctx, replacement.videoId).exists()
            val needsYtId = online && DeezerRecommendationEngine.needsYoutubeIdPrefetch(ctx, replacement.videoId)
            val needsWork = needsArt || needsYtId
            ctx.dataStore.edit { editPrefs ->
                editPrefs[KEY_CURRENT_SLOTS_JSON] = json
                editPrefs[KEY_SLOTS_VERSION] = System.currentTimeMillis()
                editPrefs[KEY_RECENT_SLOT_IDS] = updatedRecentStr
                if (needsArt) {
                    editPrefs[KEY_IS_REFRESHING] = true
                }
            }
            activeStyle to needsWork
        }
    }

    suspend fun getActiveStyle(context: Context): String =
        appContext(context).dataStore.data.first()[KEY_ACTIVE_STYLE] ?: TrackConstants.DEFAULT_STYLE

    suspend fun toggleLikeCurrent(context: Context) = withContext(Dispatchers.IO) {
        val ctx = appContext(context)
        var newlyLiked: Pair<String, String>? = null
        ioMutex.withLock {
            ctx.dataStore.edit { prefs ->
                val title = prefs[KEY_NOW_TITLE] ?: return@edit
                if (title == TrackConstants.DEFAULT_TITLE) return@edit
                val artist = prefs[KEY_NOW_ARTIST] ?: ""
                val key = prefs[KEY_NOW_TRACK_KEY] ?: TrackUtils.normalizeTrackKey(title, artist)
                val videoId = prefs[KEY_NOW_VIDEO_ID]
                val updated = prefs[KEY_LIKED_KEYS]?.toMutableSet() ?: mutableSetOf()
                val alreadyLiked = key in updated || (videoId != null && videoId in updated)
                if (alreadyLiked) {
                    updated.remove(key)
                    if (videoId != null) updated.remove(videoId)
                } else {
                    updated.add(key)
                    if (videoId != null) updated.add(videoId)
                    newlyLiked = title to artist
                }
                prefs[KEY_LIKED_KEYS] = updated
            }
        }
        val likedPair = newlyLiked
        if (likedPair != null) {
            DeezerRecommendationEngine.recordFeedback(ctx, likedPair.first, likedPair.second, isLike = true)
        }
    }

    suspend fun requestDislikeCurrent(context: Context) = withContext(Dispatchers.IO) {
        val ctx = appContext(context)
        ioMutex.withLock {
            ctx.dataStore.edit { prefs ->
                val title = prefs[KEY_NOW_TITLE] ?: return@edit
                if (title == TrackConstants.DEFAULT_TITLE) return@edit
                val artist = prefs[KEY_NOW_ARTIST] ?: ""
                val key = prefs[KEY_NOW_TRACK_KEY] ?: TrackUtils.normalizeTrackKey(title, artist)
                prefs[KEY_PENDING_DISLIKE_KEY] = key
                prefs[KEY_PENDING_DISLIKE_TITLE] = title
                val videoId = prefs[KEY_NOW_VIDEO_ID]
                if (videoId != null) {
                    prefs[KEY_PENDING_DISLIKE_VIDEO_ID] = videoId
                } else {
                    prefs.remove(KEY_PENDING_DISLIKE_VIDEO_ID)
                }
            }
        }
    }

    suspend fun cancelPendingDislike(context: Context) = withContext(Dispatchers.IO) {
        val ctx = appContext(context)
        ioMutex.withLock {
            ctx.dataStore.edit { prefs ->
                prefs.remove(KEY_PENDING_DISLIKE_KEY)
                prefs.remove(KEY_PENDING_DISLIKE_TITLE)
                prefs.remove(KEY_PENDING_DISLIKE_VIDEO_ID)
            }
        }
    }

    suspend fun confirmPendingDislike(context: Context): Boolean = withContext(Dispatchers.IO) {
        val ctx = appContext(context)
        var dislikedPair: Pair<String, String>? = null
        val shouldSkip = ioMutex.withLock {
            var skip = false
            ctx.dataStore.edit { prefs ->
                val pendingKey = prefs[KEY_PENDING_DISLIKE_KEY] ?: return@edit
                val pendingTitle = prefs[KEY_PENDING_DISLIKE_TITLE] ?: prefs[KEY_NOW_TITLE].orEmpty()
                val pendingVideoId = prefs[KEY_PENDING_DISLIKE_VIDEO_ID]
                val currentKey = prefs[KEY_NOW_TRACK_KEY]
                val artist = if (currentKey == pendingKey) prefs[KEY_NOW_ARTIST].orEmpty() else ""
                skip = currentKey == pendingKey
                if (pendingTitle.isNotBlank() && artist.isNotBlank()) {
                    dislikedPair = pendingTitle to artist
                }

                val disliked = prefs[KEY_DISLIKED_KEYS]?.toMutableSet() ?: mutableSetOf()
                disliked.add(pendingKey)
                if (!pendingVideoId.isNullOrBlank()) disliked.add(pendingVideoId)
                prefs[KEY_DISLIKED_KEYS] = disliked

                val liked = prefs[KEY_LIKED_KEYS]?.toMutableSet()
                if (liked != null) {
                    liked.remove(pendingKey)
                    if (!pendingVideoId.isNullOrBlank()) liked.remove(pendingVideoId)
                    prefs[KEY_LIKED_KEYS] = liked
                }

                prefs.remove(KEY_PENDING_DISLIKE_KEY)
                prefs.remove(KEY_PENDING_DISLIKE_TITLE)
                prefs.remove(KEY_PENDING_DISLIKE_VIDEO_ID)
            }
            skip
        }
        val pair = dislikedPair
        if (pair != null) {
            DeezerRecommendationEngine.recordFeedback(ctx, pair.first, pair.second, isLike = false)
        }
        shouldSkip
    }

    suspend fun switchStyleLocally(context: Context, newStyle: String): Boolean =
        withContext(Dispatchers.IO) {
            val ctx = appContext(context)
            ioMutex.withLock {
                val prefs = ctx.dataStore.data.first()
                val disliked = prefs[KEY_DISLIKED_KEYS] ?: emptySet()
                val liked = prefs[KEY_LIKED_KEYS] ?: emptySet()
                val recentIds = prefs[KEY_RECENT_SLOT_IDS]
                    ?.split(",")
                    ?.filter { it.isNotBlank() }
                    ?.toSet()
                    ?: emptySet()

                val cachedSlots = loadSavedStyleSlots(ctx, newStyle).filter {
                    it.videoId !in disliked && TrackUtils.normalizeTrackKey(it.title, it.artist) !in disliked
                }
                val pool = loadPoolFromDisk(ctx, newStyle)
                val poolFile = stylePoolCacheFile(ctx, newStyle)
                val hasLegacyRssPool = pool.isNotEmpty() &&
                    pool.none { DeezerRecommendationEngine.isExternalRecId(it.videoId) }
                val poolExpired = !poolFile.exists() ||
                    hasLegacyRssPool ||
                    (System.currentTimeMillis() - poolFile.lastModified() > POOL_MAX_AGE_MS)

                val immediateSlots = when {
                    cachedSlots.size == TrackConstants.SLOTS_COUNT && !hasLegacyRssPool -> cachedSlots
                    pool.isNotEmpty() -> DeezerRecommendationEngine.selectDiverseSuggestions(
                        pool, liked, disliked, recentIds
                    ).ifEmpty { TrackConstants.fallbackTracksFor(newStyle) }
                    else -> TrackConstants.fallbackTracksFor(newStyle)
                }

                val missingArt = immediateSlots.any { !artCacheFile(ctx, it.videoId).exists() }
                val missingYtId = isOnline(ctx) && immediateSlots.any {
                    DeezerRecommendationEngine.needsYoutubeIdPrefetch(ctx, it.videoId)
                }
                val needsWork = pool.isEmpty() || poolExpired || missingArt || missingYtId

                val json = serializeTracksToJson(immediateSlots)
                writeTextSafely(styleLastSlotsFile(ctx, newStyle), json)

                ctx.dataStore.edit { editPrefs ->
                    editPrefs[KEY_ACTIVE_STYLE] = newStyle
                    editPrefs[KEY_CURRENT_SLOTS_JSON] = json
                    editPrefs[KEY_SLOTS_VERSION] = System.currentTimeMillis()
                    editPrefs[KEY_IS_REFRESHING] = pool.isEmpty() || poolExpired || missingArt
                }
                needsWork
            }
        }

    suspend fun setRefreshing(context: Context, style: String, refreshing: Boolean) =
        withContext(Dispatchers.IO) {
            val ctx = appContext(context)
            ioMutex.withLock {
                val prefs = ctx.dataStore.data.first()
                if (prefs[KEY_ACTIVE_STYLE] == style || !refreshing) {
                    ctx.dataStore.edit { it[KEY_IS_REFRESHING] = refreshing }
                }
            }
        }

    suspend fun getSlotTrack(context: Context, index: Int): TrackSuggestion? =
        withContext(Dispatchers.IO) {
            val ctx = appContext(context)
            val prefs = ctx.dataStore.data.first()
            val activeStyle = prefs[KEY_ACTIVE_STYLE] ?: TrackConstants.DEFAULT_STYLE
            val slots = parseTracksFromJson(prefs[KEY_CURRENT_SLOTS_JSON])
                .filter { it.style == activeStyle }
                .ifEmpty { loadSavedStyleSlots(ctx, activeStyle) }
                .ifEmpty { TrackConstants.fallbackTracksFor(activeStyle) }
            slots.getOrNull(index)
        }

    suspend fun refreshSuggestionsAndCovers(
        context: Context,
        style: String,
        forceNetwork: Boolean,
        isCancelled: () -> Boolean
    ) = withContext(Dispatchers.IO) {
        val ctx = appContext(context)
        val initialPrefs = ctx.dataStore.data.first()
        val disliked = initialPrefs[KEY_DISLIKED_KEYS] ?: emptySet()
        val liked = initialPrefs[KEY_LIKED_KEYS] ?: emptySet()
        val recentIds = initialPrefs[KEY_RECENT_SLOT_IDS]
            ?.split(",")
            ?.filter { it.isNotBlank() }
            ?.toMutableList()
            ?: mutableListOf()
        val currentlyShownIds = parseTracksFromJson(initialPrefs[KEY_CURRENT_SLOTS_JSON])
            .filter { it.style == style }
            .map { it.videoId }
            .toSet()

        val poolFile = stylePoolCacheFile(ctx, style)
        val existingPool = loadPoolFromDisk(ctx, style)
        val hasLegacyRssPool = existingPool.isNotEmpty() &&
            existingPool.none { DeezerRecommendationEngine.isExternalRecId(it.videoId) }
        val poolExpired = !poolFile.exists() ||
            hasLegacyRssPool ||
            (System.currentTimeMillis() - poolFile.lastModified() > POOL_MAX_AGE_MS)

        var pool = existingPool
        val online = isOnline(ctx)
        if ((forceNetwork || existingPool.isEmpty() || poolExpired) && online) {
            val fetchedDeezer = DeezerRecommendationEngine.buildPoolForStyle(ctx, style, isCancelled)
            val fetched = if (fetchedDeezer.isNotEmpty()) {
                fetchedDeezer
            } else {
                val playlistId = TrackConstants.playlistIdFor(style)
                val xml = httpGetString("https://www.youtube.com/feeds/videos.xml?playlist_id=$playlistId")
                if (!xml.isNullOrBlank()) parseRssXml(xml, style) else emptyList()
            }

            if (fetched.isNotEmpty()) {
                pool = fetched
                ioMutex.withLock {
                    writeTextSafely(poolFile, serializeTracksToJson(fetched))
                }
            }
        }

        if (isCancelled()) return@withContext

        val sourcePool = if (pool.isNotEmpty()) pool else TrackConstants.fallbackTracksFor(style)
        val excludeSet = if (forceNetwork || hasLegacyRssPool) {
            (recentIds + currentlyShownIds).toSet()
        } else {
            emptySet()
        }

        val selected = if (forceNetwork || hasLegacyRssPool || currentlyShownIds.size < TrackConstants.SLOTS_COUNT) {
            DeezerRecommendationEngine.selectDiverseSuggestions(
                pool = sourcePool,
                likedKeys = liked,
                dislikedKeys = disliked,
                excludeVideoIds = excludeSet
            ).ifEmpty {
                DeezerRecommendationEngine.selectDiverseSuggestions(
                    pool = sourcePool,
                    likedKeys = liked,
                    dislikedKeys = disliked,
                    excludeVideoIds = currentlyShownIds
                )
            }.ifEmpty {
                TrackConstants.fallbackTracksFor(style)
            }
        } else {
            val currentTracks = parseTracksFromJson(initialPrefs[KEY_CURRENT_SLOTS_JSON])
                .filter { it.style == style }
                .filter { it.videoId !in disliked && TrackUtils.normalizeTrackKey(it.title, it.artist) !in disliked }
            if (currentTracks.size == TrackConstants.SLOTS_COUNT) {
                currentTracks
            } else {
                DeezerRecommendationEngine.selectDiverseSuggestions(sourcePool, liked, disliked, excludeSet)
                    .ifEmpty { TrackConstants.fallbackTracksFor(style) }
            }
        }

        coroutineScope {
            selected.map { track ->
                async(Dispatchers.IO) {
                    if (!isCancelled()) {
                        fetchAndCacheSquareAlbumArt(ctx, track)
                    }
                    if (!isCancelled() &&
                        online &&
                        DeezerRecommendationEngine.needsYoutubeIdPrefetch(ctx, track.videoId)
                    ) {
                        DeezerRecommendationEngine.resolveYoutubeVideoId(ctx, track)
                    }
                }
            }.awaitAll()
        }

        if (isCancelled()) return@withContext

        ioMutex.withLock {
            val latestStyle = ctx.dataStore.data.first()[KEY_ACTIVE_STYLE] ?: TrackConstants.DEFAULT_STYLE
            if (latestStyle != style) return@withLock

            selected.forEach { t ->
                recentIds.remove(t.videoId)
                recentIds.add(t.videoId)
            }
            while (recentIds.size > MAX_RECENT_SLOT_IDS) {
                recentIds.removeAt(0)
            }

            val json = serializeTracksToJson(selected)
            writeTextSafely(styleLastSlotsFile(ctx, style), json)
            ctx.dataStore.edit { editPrefs ->
                editPrefs[KEY_CURRENT_SLOTS_JSON] = json
                editPrefs[KEY_SLOTS_VERSION] = System.currentTimeMillis()
                editPrefs[KEY_RECENT_SLOT_IDS] = recentIds.joinToString(",")
                editPrefs[KEY_IS_REFRESHING] = false
            }
        }
    }

    suspend fun downloadBitmapFromUrl(urlString: String): Bitmap? = withContext(Dispatchers.IO) {
        downloadAndDecodeSquareBitmap(urlString)
    }

    private suspend fun fetchAndCacheSquareAlbumArt(context: Context, track: TrackSuggestion): Bitmap? =
        withContext(Dispatchers.IO) {
            loadCachedCover(context, track.videoId)?.let { return@withContext it }
            if (!isOnline(context)) return@withContext null

            val cacheFile = artCacheFile(context, track.videoId)
            val query = TrackUtils.cleanTrackQuery(track.title, track.artist)

            try {
                val encoded = URLEncoder.encode(query, "UTF-8")
                val jsonStr = httpGetString("https://itunes.apple.com/search?term=$encoded&entity=song&limit=1")
                if (!jsonStr.isNullOrBlank()) {
                    val results = JSONObject(jsonStr).optJSONArray("results")
                    if (results != null && results.length() > 0) {
                        val artUrl = results.optJSONObject(0)
                            ?.optString("artworkUrl100")
                            ?.replace("100x100bb", "300x300bb")
                        if (!artUrl.isNullOrBlank()) {
                            val bmp = downloadAndDecodeSquareBitmap(artUrl)
                            if (bmp != null) {
                                saveAndIndexCover(context, cacheFile, track.videoId, bmp)
                                return@withContext bmp
                            }
                        }
                    }
                }
            } catch (_: Exception) { }

            try {
                val encoded = URLEncoder.encode("${track.artist} ${track.title}".trim(), "UTF-8")
                val jsonStr = httpGetString("https://api.deezer.com/search?q=$encoded&limit=1")
                if (!jsonStr.isNullOrBlank()) {
                    val data = JSONObject(jsonStr).optJSONArray("data")
                    if (data != null && data.length() > 0) {
                        val artUrl = data.optJSONObject(0)
                            ?.optJSONObject("album")
                            ?.optString("cover_medium")
                        if (!artUrl.isNullOrBlank()) {
                            val bmp = downloadAndDecodeSquareBitmap(artUrl)
                            if (bmp != null) {
                                saveAndIndexCover(context, cacheFile, track.videoId, bmp)
                                return@withContext bmp
                            }
                        }
                    }
                }
            } catch (_: Exception) { }

            if (DeezerRecommendationEngine.isExternalRecId(track.videoId)) return@withContext null

            val fallbackBmp = downloadAndDecodeSquareBitmap(track.fallbackThumb) ?: return@withContext null
            saveAndIndexCover(context, cacheFile, track.videoId, fallbackBmp)
            fallbackBmp
        }

    private suspend fun saveAndIndexCover(context: Context, file: File, videoId: String, bmp: Bitmap) {
        ioMutex.withLock {
            if (saveBitmapAtomically(file, bmp)) {
                coverMemoryCache.put("${videoId}@${file.lastModified()}", bmp)
                pruneArtCache(context)
            }
        }
    }

    private fun loadCurrentCover(context: Context, coverVersion: Long): Bitmap? {
        val cacheKey = "__current__@$coverVersion"
        coverMemoryCache.get(cacheKey)?.let { if (!it.isRecycled) return it }
        val file = currentCoverFile(context)
        if (!file.exists()) return null
        return decodeSquareBitmapFromFile(file)?.also {
            coverMemoryCache.put(cacheKey, it)
        }
    }

    private fun loadCachedCover(context: Context, videoId: String): Bitmap? {
        val file = artCacheFile(context, videoId)
        if (!file.exists()) return null
        val cacheKey = "${videoId}@${file.lastModified()}"
        coverMemoryCache.get(cacheKey)?.let { if (!it.isRecycled) return it }
        return decodeSquareBitmapFromFile(file)?.also {
            touchFile(file)
            coverMemoryCache.put("${videoId}@${file.lastModified()}", it)
        }
    }

    private fun decodeSquareBitmapFromFile(file: File): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val opts = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, TrackConstants.COVER_SIZE_PX)
            }
            val raw = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
            val square = cropAndScaleToSquare(raw, TrackConstants.COVER_SIZE_PX)
            if (square !== raw && !raw.isRecycled) raw.recycle()
            square
        } catch (_: Exception) {
            null
        }
    }

    private fun downloadAndDecodeSquareBitmap(urlString: String): Bitmap? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 3500
                readTimeout = 3500
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
            val bytes = conn.inputStream.use { readBytesWithLimit(it, MAX_DOWNLOAD_BYTES) } ?: return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val opts = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, TrackConstants.COVER_SIZE_PX)
            }
            val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
            val square = cropAndScaleToSquare(raw, TrackConstants.COVER_SIZE_PX)
            if (square !== raw && !raw.isRecycled) raw.recycle()
            square
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun readBytesWithLimit(input: InputStream, maxBytes: Int): ByteArray? {
        val buffer = ByteArray(8192)
        val out = ByteArrayOutputStream()
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            total += read
            if (total > maxBytes) return null
            out.write(buffer, 0, read)
        }
        return out
