package com.ytm.cmdwidget

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale

object DeezerRecommendationEngine {
    const val ID_PREFIX = "dzr_"

    private const val DEEZER_API = "https://api.deezer.com"
    private const val MB_API = "https://musicbrainz.org/ws/2"
    private const val YTM_ORIGIN = "https://music.youtube.com"
    private const val YTM_SEARCH_SONGS_PARAMS = "EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D"
    private const val YTM_CLIENT_ID_WEB_REMIX = "67"
    private const val WEB_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private const val WEB_CONSENT_COOKIE = "CONSENT=YES+cb.20210328-17-p0.en+FX+999"

    private const val DEEZER_USER_AGENT = "YtmCmdWidget/2.1 (Android)"
    // Remplace l'URL par celle de ton dépôt GitHub si tu veux personnaliser le contact MusicBrainz
    private const val MB_USER_AGENT = "YtmCmdWidget/2.1 (https://github.com/ytm-cmd-widget)"

    private const val HISTORY_FILE = "listening_history.json"
    private const val YT_ID_CACHE_FILE = "yt_id_cache.json"
    private const val MAX_YT_ID_CACHE_ENTRIES = 400
    private const val YT_CONFIG_MAX_AGE_MS = 12L * 60L * 60L * 1000L
    private const val YT_MISS_RETRY_MS = 30L * 60L * 1000L
    private const val MAX_HTTP_BYTES = 2_500_000

    private const val MAX_HISTORY_ENTRIES = 250
    private const val MAX_POOL_SIZE = 80
    private const val MAX_TRACKS_PER_ARTIST_IN_POOL = 2
    private const val MAX_TAG_AGE_MS = 30L * 24L * 60L * 60L * 1000L
    private const val MIN_PLAY_MS = 25_000L
    private const val QUICK_SKIP_MS = 12_000L
    private const val MAX_TICK_GAP_MS = 5L * 60L * 1000L
    private const val MB_RATE_DELAY_MS = 1_100L

    private val YT_VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")
    private val INNERTUBE_KEY_REGEX = Regex("\"INNERTUBE_API_KEY\"\\s*:\\s*\"([^\"]+)\"")
    private val INNERTUBE_VERSION_REGEX = Regex("\"INNERTUBE_CLIENT_VERSION\"\\s*:\\s*\"([^\"]+)\"")
    private val YT_RENDERER_START_REGEX =
        Regex("\"videoRenderer\"\\s*:\\s*\\{\\s*\"videoId\"\\s*:\\s*\"([A-Za-z0-9_-]{11})\"")
    private val YT_TITLE_RUN_REGEX =
        Regex("\"title\"\\s*:\\s*\\{\\s*\"runs\"\\s*:\\s*\\[\\s*\\{\\s*\"text\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
    private val YT_OWNER_RUN_REGEX =
        Regex("\"(?:ownerText|longBylineText)\"\\s*:\\s*\\{\\s*\"runs\"\\s*:\\s*\\[\\s*\\{\\s*\"text\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")

    private data class HistoryEntry(
        val key: String,
        val title: String,
        val artist: String,
        val playCount: Int = 0,
        val skipCount: Int = 0,
        val liked: Boolean = false,
        val disliked: Boolean = false,
        val lastPlayedAt: Long = 0L,
        val styles: List<String> = emptyList(),
        val tagsCheckedAt: Long = 0L,
        val deezerArtistId: Long = 0L
    )

    private data class Candidate(
        val track: TrackSuggestion,
        val score: Double
    )

    private data class InnerTubeConfig(
        val apiKey: String,
        val clientVersion: String,
        val fetchedAtMs: Long
    )

    private data class YtCandidate(
        val videoId: String,
        val score: Int
    )

    private class ActiveSession(
        var normKey: String = "",
        var title: String = "",
        var artist: String = "",
        var accumMs: Long = 0L,
        var lastPlayingTs: Long = 0L,
        var countedAsPlay: Boolean = false
    )

    private val historyMutex = Mutex()
    private val activeSession = ActiveSession()
    private var cachedHistory: MutableMap<String, HistoryEntry>? = null

    private val ytIdLock = Any()
    private var cachedYtIds: LinkedHashMap<String, String>? = null
    private val recentYtMisses = HashMap<String, Long>()

    @Volatile
    private var cachedInnerTubeConfig: InnerTubeConfig? = null

    @Volatile
    private var cachedDeezerGenres: List<Pair<Long, String>>? = null

    @Volatile
    private var lastMbRequestMs: Long = 0L

    fun isExternalRecId(videoId: String): Boolean = videoId.startsWith(ID_PREFIX)

    fun syntheticTrackId(title: String, artist: String): String {
        val raw = "${normalizeSimple(artist)}|${normalizeSimple(title)}"
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
        val hex = digest.take(6).joinToString("") { String.format(Locale.ROOT, "%02x", it) }
        return "$ID_PREFIX$hex"
    }

    fun getCachedYoutubeVideoId(context: Context, trackId: String): String? {
        if (!isExternalRecId(trackId)) {
            return trackId.takeIf { YT_VIDEO_ID_REGEX.matches(it) }
        }
        val appCtx = context.applicationContext
        synchronized(ytIdLock) {
            return loadYtIdCacheLocked(appCtx)[trackId]?.takeIf { YT_VIDEO_ID_REGEX.matches(it) }
        }
    }

    fun needsYoutubeIdPrefetch(context: Context, trackId: String): Boolean {
        if (!isExternalRecId(trackId)) return false
        val appCtx = context.applicationContext
        val now = System.currentTimeMillis()
        synchronized(ytIdLock) {
            if (loadYtIdCacheLocked(appCtx).containsKey(trackId)) return false
            val missedAt = recentYtMisses[trackId] ?: return true
            return now - missedAt > YT_MISS_RETRY_MS
        }
    }

    suspend fun resolveYoutubeVideoId(
        context: Context,
        track: TrackSuggestion,
        allowRetryMiss: Boolean = false
    ): String? = withContext(Dispatchers.IO) {
        if (!isExternalRecId(track.videoId)) {
            return@withContext track.videoId.takeIf { YT_VIDEO_ID_REGEX.matches(it) }
        }

        val appCtx = context.applicationContext
        val now = System.currentTimeMillis()
        synchronized(ytIdLock) {
            val cached = loadYtIdCacheLocked(appCtx)[track.videoId]
            if (cached != null && YT_VIDEO_ID_REGEX.matches(cached)) return@withContext cached
            if (!allowRetryMiss) {
                val missedAt = recentYtMisses[track.videoId]
                if (missedAt != null && now - missedAt <= YT_MISS_RETRY_MS) {
                    return@withContext null
                }
            }
        }

        val cleanT = cleanTitle(track.title)
        val cleanA = cleanArtist(track.artist)
        val query = "$cleanA $cleanT".trim()
        if (query.isBlank()) return@withContext null

        // 1. Priorité : recherche interne YouTube Music filtrée sur "Titres"
        val found = searchYoutubeMusicSongId(query, cleanT, cleanA)
            // 2. Secours : recherche YouTube web classique (sans clé API)
            ?: searchYoutubeWebVideoId(query, cleanT, cleanA)

        synchronized(ytIdLock) {
            if (found != null && YT_VIDEO_ID_REGEX.matches(found)) {
                val map = loadYtIdCacheLocked(appCtx)
                map.remove(track.videoId)
                map[track.videoId] = found
                while (map.size > MAX_YT_ID_CACHE_ENTRIES) {
                    val oldestKey = map.entries.firstOrNull()?.key ?: break
                    map.remove(oldestKey)
                }
                recentYtMisses.remove(track.videoId)
                saveYtIdCacheLocked(appCtx, map)
            } else {
                recentYtMisses[track.videoId] = System.currentTimeMillis()
            }
        }
        found
    }

    private fun fetchInnerTubeConfig(): InnerTubeConfig? {
        val now = System.currentTimeMillis()
        val existing = cachedInnerTubeConfig
        if (existing != null && now - existing.fetchedAtMs < YT_CONFIG_MAX_AGE_MS) {
            return existing
        }

        val html = httpGet(
            urlString = "$YTM_ORIGIN/",
            userAgent = WEB_USER_AGENT,
            timeoutMs = 2500,
            extraHeaders = mapOf(
                "Cookie" to WEB_CONSENT_COOKIE,
                "Accept-Language" to "fr-FR,fr;q=0.9,en;q=0.8",
                "Accept" to "text/html,application/xhtml+xml"
            )
        ) ?: return existing

        val apiKey = INNERTUBE_KEY_REGEX.find(html)?.groupValues?.getOrNull(1)
        val clientVersion = INNERTUBE_VERSION_REGEX.find(html)?.groupValues?.getOrNull(1)
        if (apiKey.isNullOrBlank() || clientVersion.isNullOrBlank()) {
            return existing
        }

        return InnerTubeConfig(apiKey = apiKey, clientVersion = clientVersion, fetchedAtMs = now)
            .also { cachedInnerTubeConfig = it }
    }

    private fun searchYoutubeMusicSongId(
        query: String,
        wantTitle: String,
        wantArtist: String
    ): String? {
        val config = fetchInnerTubeConfig() ?: return null
        val payload = JSONObject().apply {
            put(
                "context",
                JSONObject().apply {
                    put(
                        "client",
                        JSONObject().apply {
                            put("clientName", "WEB_REMIX")
                            put("clientVersion", config.clientVersion)
                            put("hl", "fr")
                            put("gl", "FR")
                        }
                    )
                }
            )
            put("query", query)
            put("params", YTM_SEARCH_SONGS_PARAMS)
        }

        val body = httpPostJson(
            urlString = "$YTM_ORIGIN/youtubei/v1/search?key=${enc(config.apiKey)}&prettyPrint=false",
            jsonBody = payload.toString(),
            timeoutMs = 2500,
            extraHeaders = mapOf(
                "User-Agent" to WEB_USER_AGENT,
                "Origin" to YTM_ORIGIN,
                "Referer" to "$YTM_ORIGIN/",
                "X-Goog-Api-Key" to config.apiKey,
                "X-YouTube-Client-Name" to YTM_CLIENT_ID_WEB_REMIX,
                "X-YouTube-Client-Version" to config.clientVersion,
                "Cookie" to WEB_CONSENT_COOKIE,
                "Accept-Language" to "fr-FR,fr;q=0.9,en;q=0.8"
            )
        ) ?: return null

        return try {
            val root = JSONObject(body)
            var best: YtCandidate? = null
            val seen = HashSet<String>()

            fun visit(node: Any?, depth: Int) {
                if (node == null || depth > 24 || seen.size >= 15) return
                when (node) {
                    is JSONObject -> {
                        val renderer = node.optJSONObject("musicResponsiveListItemRenderer")
                        if (renderer != null) {
                            val cand = parseMusicListItem(renderer, wantTitle, wantArtist)
                            if (cand != null && seen.add(cand.videoId)) {
                                val currentBest = best
                                if (currentBest == null || cand.score > currentBest.score) {
                                    best = cand
                                }
                            }
                            return
                        }
                        val keys = node.keys()
                        while (keys.hasNext()) {
                            visit(node.opt(keys.next()), depth + 1)
                        }
                    }
                    is JSONArray -> {
                        for (i in 0 until node.length()) {
                            visit(node.opt(i), depth + 1)
                        }
                    }
                }
            }

            visit(root, 0)
            best?.takeIf { it.score >= 5 }?.videoId
        } catch (_: Exception) {
            null
        }
    }

    private fun parseMusicListItem(
        renderer: JSONObject,
        wantTitle: String,
        wantArtist: String
    ): YtCandidate? {
        val flexColumns = renderer.optJSONArray("flexColumns")
        val titleColRuns = flexColumns
            ?.optJSONObject(0)
            ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
            ?.optJSONObject("text")
            ?.optJSONArray("runs")
        val subtitleColRuns = flexColumns
            ?.optJSONObject(1)
            ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
            ?.optJSONObject("text")
            ?.optJSONArray("runs")

        val title = joinRunsText(titleColRuns)
        val subtitle = joinRunsText(subtitleColRuns)

        val videoId = renderer.optJSONObject("playlistItemData")?.optString("videoId")
            ?.takeIf { YT_VIDEO_ID_REGEX.matches(it) }
            ?: renderer.optJSONObject("overlay")
                ?.optJSONObject("musicItemThumbnailOverlayRenderer")
                ?.optJSONObject("content")
                ?.optJSONObject("musicPlayButtonRenderer")
                ?.optJSONObject("playNavigationEndpoint")
                ?.optJSONObject("watchEndpoint")
                ?.optString("videoId")
                ?.takeIf { YT_VIDEO_ID_REGEX.matches(it) }
            ?: titleColRuns
                ?.optJSONObject(0)
                ?.optJSONObject("navigationEndpoint")
                ?.optJSONObject("watchEndpoint")
                ?.optString("videoId")
                ?.takeIf { YT_VIDEO_ID_REGEX.matches(it) }
            ?: return null

        val score = scoreYoutubeCandidate(wantTitle, wantArtist, title, subtitle)
        if (score <= 0) return null
        return YtCandidate(videoId = videoId, score = score)
    }

    private fun joinRunsText(runs: JSONArray?): String {
        if (runs == null) return ""
        val sb = StringBuilder()
        for (i in 0 until runs.length()) {
            val txt = runs.optJSONObject(i)?.optString("text").orEmpty()
            if (txt.isNotEmpty()) sb.append(txt)
        }
        return sb.toString()
    }

    private fun searchYoutubeWebVideoId(
        query: String,
        wantTitle: String,
        wantArtist: String
    ): String? {
        val html = httpGet(
            urlString = "https://www.youtube.com/results?search_query=${enc(query)}",
            userAgent = WEB_USER_AGENT,
            timeoutMs = 2500,
            extraHeaders = mapOf(
                "Cookie" to WEB_CONSENT_COOKIE,
                "Accept-Language" to "fr-FR,fr;q=0.9,en;q=0.8",
                "Accept" to "text/html,application/xhtml+xml"
            )
        ) ?: return null

        val matches = YT_RENDERER_START_REGEX.findAll(html).take(12).toList()
        if (matches.isEmpty()) return null

        var best: YtCandidate? = null
        for (i in matches.indices) {
            val m = matches[i]
            val videoId = m.groupValues[1]
            val end = if (i + 1 < matches.size) {
                minOf(matches[i + 1].range.first, m.range.last + 4000)
            } else {
                minOf(html.length, m.range.last + 4000)
            }
            val chunk = html.substring(m.range.last + 1, end)
            val rawTitle = YT_TITLE_RUN_REGEX.find(chunk)?.groupValues?.getOrNull(1) ?: continue
            val rawOwner = YT_OWNER_RUN_REGEX.find(chunk)?.groupValues?.getOrNull(1).orEmpty()
            val title = decodeJsonString(rawTitle)
            val owner = decodeJsonString(rawOwner)
            val score = scoreYoutubeCandidate(wantTitle, wantArtist, title, owner)
            val currentBest = best
            if (score > 0 && (currentBest == null || score > currentBest.score)) {
                best = YtCandidate(videoId = videoId, score = score)
            }
        }
        return best?.takeIf { it.score >= 5 }?.videoId
    }

    private fun decodeJsonString(raw: String): String {
        return try {
            JSONObject("{\"s\":\"$raw\"}").optString("s", raw)
        } catch (_: Exception) {
            raw
        }
    }

    private fun scoreYoutubeCandidate(
        wantTitle: String,
        wantArtist: String,
        candTitle: String,
        candMeta: String
    ): Int {
        val wt = normalizeForYtMatch(wantTitle)
        val gt = normalizeForYtMatch(candTitle)
        val wa = normalizeSimple(wantArtist)
        val gm = normalizeSimple(candMeta)
        if (wt.isBlank() || gt.isBlank()) return 0

        val wtTokens = wt.split(" ").filter { it.length >= 2 }
        val gtTokens = gt.split(" ").filter { it.length >= 2 }.toSet()

        val titleScore = when {
            gt == wt -> 6
            gt.contains(wt) || wt.contains(gt) -> 4
            wtTokens.isNotEmpty() && wtTokens.count { it in gtTokens } * 2 >= wtTokens.size -> 3
            else -> 0
        }
        if (titleScore == 0) return 0

        val artistScore = if (wa.isNotBlank()) {
            val waTokens = wa.split(" ").filter { it.length >= 2 }
            val gmTokens = gm.split(" ").toSet()
            when {
                gm.contains(wa) || gt.contains(wa) -> 4
                waTokens.isNotEmpty() && waTokens.count { it in gmTokens || it in gtTokens } * 2 >= waTokens.size -> 2
                else -> 0
            }
        } else 0

        val gtLower = candTitle.lowercase(Locale.ROOT)
        val wtLower = wantTitle.lowercase(Locale.ROOT)
        var penalty = 0
        val avoidKeywords = listOf(
            "karaoke", "instrumental", "cover", "reaction",
            "slowed", "sped up", "8d audio", "nightcore", "live at"
        )
        for (bad in avoidKeywords) {
            if (gtLower.contains(bad) && !wtLower.contains(bad)) {
                penalty += 4
            }
        }

        val bonus = if (
            gtLower.contains("official audio") ||
            gtLower.contains("audio officiel") ||
            candMeta.lowercase(Locale.ROOT).contains("topic")
        ) 1 else 0

        return titleScore + artistScore + bonus - penalty
    }

    private fun normalizeForYtMatch(raw: String): String {
        val noFeat = raw
            .replace(Regex("\\s*[\\[(](?:feat|ft)\\.?[^\\])]*[\\])]", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+(?:feat|ft)\\.?\\s+.*$", RegexOption.IGNORE_CASE), "")
        return normalizeSimple(noFeat)
    }

    fun normalizeSimple(text: String): String {
        return text
            .lowercase(Locale.ROOT)
            .replace(Regex("\\s+-\\s+topic$"), "")
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
    }

    private fun cleanArtist(raw: String): String {
        return raw
            .replace(Regex("\\s+-\\s+Topic$", RegexOption.IGNORE_CASE), "")
            .trim()
    }

    private fun cleanTitle(raw: String): String {
        return raw
            .replace(Regex("\\s*\\((?:official|clip|video|audio|lyrics|hd|4k)[^)]*\\)", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s*\\[(?:official|clip|video|audio|lyrics|hd|4k)[^\\]]*\\]", RegexOption.IGNORE_CASE), "")
            .trim()
    }

    private fun styleKey(style: String): String = style.trim().lowercase(Locale.ROOT)

    private fun isKnownGenericArtist(artist: String): Boolean {
        val norm = normalizeSimple(artist)
        return norm.isBlank() ||
            norm == "youtube music" ||
            norm == "artiste inconnu" ||
            norm == "unknown artist"
    }

    suspend fun onPlaybackObserved(
        context: Context,
        rawTitle: String,
        rawArtist: String,
        playing: Boolean
    ) = withContext(Dispatchers.IO) {
        val title = cleanTitle(rawTitle)
        val artist = cleanArtist(rawArtist)
        if (title.isBlank() || title == TrackConstants.DEFAULT_TITLE || isKnownGenericArtist(artist)) {
            return@withContext
        }

        val key = "${normalizeSimple(artist)}|${normalizeSimple(title)}"
        if (key == "|") return@withContext
        val now = System.currentTimeMillis()

        historyMutex.withLock {
            val map = loadHistoryLocked(context.applicationContext)
            var dirty = false

            if (activeSession.normKey.isNotEmpty() && activeSession.normKey != key) {
                if (activeSession.lastPlayingTs > 0L) {
                    activeSession.accumMs += (now - activeSession.lastPlayingTs).coerceIn(0L, MAX_TICK_GAP_MS)
                    activeSession.lastPlayingTs = 0L
                }
                val prevEntry = map[activeSession.normKey]
                if (prevEntry != null) {
                    if (!activeSession.countedAsPlay && activeSession.accumMs >= MIN_PLAY_MS) {
                        map[activeSession.normKey] = prevEntry.copy(playCount = prevEntry.playCount + 1)
                        dirty = true
                    } else if (!activeSession.countedAsPlay && activeSession.accumMs in 1_500L until QUICK_SKIP_MS) {
                        map[activeSession.normKey] = prevEntry.copy(skipCount = prevEntry.skipCount + 1)
                        dirty = true
                    }
                }

                activeSession.normKey = key
                activeSession.title = title
                activeSession.artist = artist
                activeSession.accumMs = 0L
                activeSession.lastPlayingTs = if (playing) now else 0L
                activeSession.countedAsPlay = false

                val existing = map[key]
                map[key] = if (existing != null) {
                    existing.copy(title = title, artist = artist, lastPlayedAt = now)
                } else {
                    HistoryEntry(key = key, title = title, artist = artist, lastPlayedAt = now)
                }
                dirty = true
            } else if (activeSession.normKey.isEmpty()) {
                activeSession.normKey = key
                activeSession.title = title
                activeSession.artist = artist
                activeSession.accumMs = 0L
                activeSession.lastPlayingTs = if (playing) now else 0L
                activeSession.countedAsPlay = false

                val existing = map[key]
                map[key] = if (existing != null) {
                    existing.copy(title = title, artist = artist, lastPlayedAt = now)
                } else {
                    HistoryEntry(key = key, title = title, artist = artist, lastPlayedAt = now)
                }
                dirty = true
            } else {
                if (playing) {
                    if (activeSession.lastPlayingTs == 0L) {
                        activeSession.lastPlayingTs = now
                    } else {
                        val elapsed = (now - activeSession.lastPlayingTs).coerceIn(0L, MAX_TICK_GAP_MS)
                        activeSession.accumMs += elapsed
                        activeSession.lastPlayingTs = now
                    }
                    if (!activeSession.countedAsPlay && activeSession.accumMs >= MIN_PLAY_MS) {
                        activeSession.countedAsPlay = true
                        val existing = map[key]
                        if (existing != null) {
                            map[key] = existing.copy(playCount = existing.playCount + 1, lastPlayedAt = now)
                            dirty = true
                        }
                    }
                } else if (activeSession.lastPlayingTs > 0L) {
                    activeSession.accumMs += (now - activeSession.lastPlayingTs).coerceIn(0L, MAX_TICK_GAP_MS)
                    activeSession.lastPlayingTs = 0L
                    if (!activeSession.countedAsPlay && activeSession.accumMs >= MIN_PLAY_MS) {
                        activeSession.countedAsPlay = true
                        val existing = map[key]
                        if (existing != null) {
                            map[key] = existing.copy(playCount = existing.playCount + 1, lastPlayedAt = now)
                            dirty = true
                        }
                    }
                }
            }

            if (dirty) {
                pruneHistoryLocked(map)
                saveHistoryLocked(context.applicationContext, map)
            }
        }
    }

    suspend fun recordFeedback(
        context: Context,
        rawTitle: String,
        rawArtist: String,
        isLike: Boolean
    ) = withContext(Dispatchers.IO) {
        val title = cleanTitle(rawTitle)
        val artist = cleanArtist(rawArtist)
        if (title.isBlank() || title == TrackConstants.DEFAULT_TITLE || isKnownGenericArtist(artist)) {
            return@withContext
        }

        val key = "${normalizeSimple(artist)}|${normalizeSimple(title)}"
        if (key == "|") return@withContext
        val now = System.currentTimeMillis()

        historyMutex.withLock {
            val map = loadHistoryLocked(context.applicationContext)
            val existing = map[key]
            map[key] = if (existing != null) {
                if (isLike) {
                    existing.copy(liked = true, disliked = false, lastPlayedAt = now)
                } else {
                    existing.copy(liked = false, disliked = true, lastPlayedAt = now)
                }
            } else {
                HistoryEntry(
                    key = key,
                    title = title,
                    artist = artist,
                    liked = isLike,
                    disliked = !isLike,
                    lastPlayedAt = now
                )
            }
            pruneHistoryLocked(map)
            saveHistoryLocked(context.applicationContext, map)
        }
    }

    suspend fun buildPoolForStyle(
        context: Context,
        style: String,
        isCancelled: () -> Boolean
    ): List<TrackSuggestion> = withContext(Dispatchers.IO) {
        val ctx = context.applicationContext
        val wantedStyle = styleKey(style)

        tagPendingHistoryArtists(ctx, isCancelled)
        if (isCancelled()) return@withContext emptyList()

        val historySnapshot = historyMutex.withLock {
            loadHistoryLocked(ctx).values.toList()
        }

        val now = System.currentTimeMillis()
        val dislikedTrackKeys = historySnapshot
            .filter { it.disliked }
            .map { it.key }
            .toSet()

        val seeds = historySnapshot
            .filter { !it.disliked && it.styles.any { s -> styleKey(s) == wantedStyle } }
            .sortedByDescending { entry ->
                val ageDays = ((now - entry.lastPlayedAt).coerceAtLeast(0L) / 86_400_000.0)
                val recencyBonus = 2.0 / (1.0 + ageDays / 7.0)
                val likeBonus = if (entry.liked) 5.0 else 0.0
                val playBonus = entry.playCount.coerceAtMost(10) * 1.3
                val skipPenalty = entry.skipCount.coerceAtMost(6) * 0.9
                likeBonus + playBonus + recencyBonus - skipPenalty
            }
            .distinctBy { normalizeSimple(it.artist) }
            .take(6)
            .shuffled()
            .take(3)

        val candidatesById = LinkedHashMap<String, Candidate>()
        val seedKeys = seeds.map { it.key }.toSet()
        val seedArtists = seeds.map { normalizeSimple(it.artist) }.toSet()

        fun addCandidate(titleRaw: String, artistRaw: String, score: Double) {
            val t = cleanTitle(titleRaw)
            val a = cleanArtist(artistRaw)
            if (t.isBlank() || a.isBlank()) return
            val normKey = "${normalizeSimple(a)}|${normalizeSimple(t)}"
            if (normKey in dislikedTrackKeys || normKey in seedKeys) return
            val id = syntheticTrackId(t, a)
            val existing = candidatesById[id]
            if (existing == null || score > existing.score) {
                candidatesById[id] = Candidate(
                    track = TrackSuggestion(videoId = id, title = t, artist = a, style = style),
                    score = score
                )
            }
        }

        for (seed in seeds) {
            if (isCancelled()) return@withContext emptyList()
            val dzArtistId = resolveAndCacheDeezerArtistId(ctx, seed)
            if (dzArtistId <= 0L) continue

            fetchDeezerArtistRadio(dzArtistId, limit = 25).forEach { (t, a) ->
                val bonus = if (normalizeSimple(a) in seedArtists) 0.1 else 0.85
                addCandidate(t, a, bonus)
            }

            if (isCancelled()) return@withContext emptyList()

            val related = fetchDeezerRelatedArtists(dzArtistId, limit = 12)
                .filter { normalizeSimple(it.second) !in seedArtists }
                .shuffled()
                .take(4)

            for ((relId, _) in related) {
                if (isCancelled()) return@withContext emptyList()
                fetchDeezerArtistTopTracks(relId, limit = 4).forEach { (t, a) ->
                    addCandidate(t, a, 0.75)
                }
            }
        }

        if (candidatesById.size < 32) {
            val queries = playlistQueriesForStyle(wantedStyle).shuffled().take(2)
            for (query in queries) {
                if (isCancelled()) return@withContext emptyList()
                val playlistIds = searchDeezerPlaylists(query, limit = 5).shuffled().take(2)
                for (pid in playlistIds) {
                    if (isCancelled()) return@withContext emptyList()
                    fetchDeezerPlaylistTracks(pid, limit = 40).forEach { (t, a) ->
                        addCandidate(t, a, 0.35)
                    }
                    if (candidatesById.size >= 60) break
                }
            }
        }

        if (candidatesById.size < 24) {
            val genreId = resolveDeezerGenreId(wantedStyle)
            if (genreId > 0L) {
                val artists = fetchDeezerGenreArtists(genreId).shuffled().take(6)
                for (artistId in artists) {
                    if (isCancelled()) return@withContext emptyList()
                    fetchDeezerArtistTopTracks(artistId, limit = 4).forEach { (t, a) ->
                        addCandidate(t, a, 0.25)
                    }
                }
            }
        }

        if (candidatesById.isEmpty()) return@withContext emptyList()

        val artistCounts = HashMap<String, Int>()
        candidatesById.values
            .sortedByDescending { it.score + (Math.random() * 0.30) }
            .filter { cand ->
                val aKey = normalizeSimple(cand.track.artist)
                val count = artistCounts[aKey] ?: 0
                if (count >= MAX_TRACKS_PER_ARTIST_IN_POOL) {
                    false
                } else {
                    artistCounts[aKey] = count + 1
                    true
                }
            }
            .take(MAX_POOL_SIZE)
            .map { it.track }
    }

    fun selectDiverseSuggestions(
        pool: List<TrackSuggestion>,
        likedKeys: Set<String>,
        dislikedKeys: Set<String>,
        excludeVideoIds: Set<String> = emptySet(),
        count: Int = TrackConstants.SLOTS_COUNT
    ): List<TrackSuggestion> {
        val allowed = pool.filter { track ->
            val key = TrackUtils.normalizeTrackKey(track.title, track.artist)
            track.videoId !in dislikedKeys && key !in dislikedKeys
        }
        if (allowed.isEmpty()) return emptyList()

        val fresh = allowed.filter { it.videoId !in excludeVideoIds }
        val source = if (fresh.size >= count) fresh else allowed

        val ordered = source
            .sortedByDescending { track ->
                val key = TrackUtils.normalizeTrackKey(track.title, track.artist)
                val likedBoost = if (track.videoId in likedKeys || key in likedKeys) 1.0 else 0.0
                likedBoost + Math.random()
            }

        val picked = mutableListOf<TrackSuggestion>()
        val usedArtists = mutableSetOf<String>()
        val usedIds = mutableSetOf<String>()

        for (track in ordered) {
            if (picked.size >= count) break
            val aKey = normalizeSimple(track.artist)
            if (aKey !in usedArtists && track.videoId !in usedIds) {
                picked.add(track)
                usedArtists.add(aKey)
                usedIds.add(track.videoId)
            }
        }

        if (picked.size < count) {
            for (track in ordered) {
                if (picked.size >= count) break
                if (track.videoId !in usedIds) {
                    picked.add(track)
                    usedIds.add(track.videoId)
                }
            }
        }
        return picked
    }

    private suspend fun tagPendingHistoryArtists(
        context: Context,
        isCancelled: () -> Boolean
    ) {
        val now = System.currentTimeMillis()
        val artistsToCheck = historyMutex.withLock {
            loadHistoryLocked(context).values
                .filter { !it.disliked && (it.tagsCheckedAt == 0L || now - it.tagsCheckedAt > MAX_TAG_AGE_MS) }
                .sortedByDescending { it.lastPlayedAt }
                .distinctBy { normalizeSimple(it.artist) }
                .take(3)
                .map { it.artist }
        }
        if (artistsToCheck.isEmpty()) return

        val resolved = HashMap<String, List<String>>()
        for (artist in artistsToCheck) {
            if (isCancelled()) return
            val info = fetchMusicBrainzArtistTags(artist) ?: continue
            resolved[normalizeSimple(artist)] = mapTagsAndCountryToStyles(info.first, info.second)
        }
        if (resolved.isEmpty()) return

        historyMutex.withLock {
            val map = loadHistoryLocked(context)
            var changed = false
            for ((normArtist, matchedStyles) in resolved) {
                for ((k, entry) in map) {
                    if (normalizeSimple(entry.artist) == normArtist) {
                        map[k] = entry.copy(
                            styles = if (matchedStyles.isNotEmpty()) matchedStyles else entry.styles,
                            tagsCheckedAt = now
                        )
                        changed = true
                    }
                }
            }
            if (changed) saveHistoryLocked(context, map)
        }
    }

    private suspend fun throttleMusicBrainz() {
        val now = System.currentTimeMillis()
        val waitMs = MB_RATE_DELAY_MS - (now - lastMbRequestMs)
        if (waitMs > 0L) {
            delay(waitMs)
        }
        lastMbRequestMs = System.currentTimeMillis()
    }

    private suspend fun fetchMusicBrainzArtistTags(artist: String): Pair<String, List<Pair<String, Int>>>? {
        val escaped = artist.replace("\\", "\\\\").replace("\"", "\\\"")
        val query = enc("artist:\"$escaped\"")
        throttleMusicBrainz()
        val searchBody = httpGet(
            urlString = "$MB_API/artist/?query=$query&fmt=json&limit=3",
            userAgent = MB_USER_AGENT
        ) ?: return null

        val match = try {
            val artists = JSONObject(searchBody).optJSONArray("artists") ?: return null
            val targetNorm = normalizeSimple(artist)
            var best: JSONObject? = null
            for (i in 0 until artists.length()) {
                val obj = artists.optJSONObject(i) ?: continue
                val name = obj.optString("name")
                val score = obj.optInt("score", 0)
                if (normalizeSimple(name) == targetNorm && score >= 70) {
                    best = obj
                    break
                }
                if (best == null && score >= 85) best = obj
            }
            best
        } catch (_: Exception) {
            null
        } ?: return null

        val mbid = match.optString("id")
        var country = match.optString("country")
        val inlineTags = parseMbTags(match.optJSONArray("tags"))
        if (inlineTags.isNotEmpty() || mbid.isBlank()) {
            return country to inlineTags
        }

        throttleMusicBrainz()
        val detailBody = httpGet(
            urlString = "$MB_API/artist/$mbid?inc=tags&fmt=json",
            userAgent = MB_USER_AGENT
        ) ?: return country to emptyList()

        return try {
            val obj = JSONObject(detailBody)
            if (country.isBlank()) country = obj.optString("country")
            country to parseMbTags(obj.optJSONArray("tags"))
        } catch (_: Exception) {
            country to emptyList()
        }
    }

    private fun parseMbTags(arr: JSONArray?): List<Pair<String, Int>> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val name = obj.optString("name")
                val count = obj.optInt("count", 0)
                if (name.isNotBlank() && count > 0) {
                    add(name to count)
                }
            }
        }
    }

    private fun mapTagsAndCountryToStyles(
        country: String,
        tags: List<Pair<String, Int>>
    ): List<String> {
        val scores = mutableMapOf(
            "metal" to 0,
            "rock" to 0,
            "jazz" to 0,
            "electro" to 0,
            "fr" to 0
        )
        var hasPopOrChansonCue = false

        for ((rawName, weight) in tags) {
            val tag = rawName.lowercase(Locale.ROOT)
            val w = weight.coerceIn(1, 100)

            if (tag.contains("metal") || tag.contains("thrash") || tag.contains("metalcore") ||
                tag.contains("deathcore") || tag.contains("doom") || tag.contains("sludge") ||
                tag.contains("djent") || tag.contains("grind")
            ) {
                scores["metal"] = scores.getValue("metal") + w
            }
            if (tag.contains("jazz") || tag.contains("bebop") || tag.contains("bossa") ||
                tag.contains("swing") || tag.contains("acid jazz") || tag.contains("nu jazz")
            ) {
                scores["jazz"] = scores.getValue("jazz") + w
            }
            if (tag.contains("electronic") || tag.contains("electro") || tag.contains("techno") ||
                tag.contains("house") || tag.contains("trance") || tag.contains("dubstep") ||
                tag.contains("drum and bass") || tag.contains("dnb") || tag.contains("synthwave") ||
                tag.contains("edm") || tag.contains("trip-hop") || tag.contains("downtempo") ||
                tag.contains("idm") || tag.contains("french touch")
            ) {
                scores["electro"] = scores.getValue("electro") + w
            }
            if (tag.contains("rock") || tag.contains("punk") || tag.contains("grunge") ||
                tag.contains("shoegaze") || tag.contains("emo") || tag.contains("hardcore")
            ) {
                scores["rock"] = scores.getValue("rock") + w
            }
            if (tag.contains("french") || tag.contains("francais") || tag.contains("francaise") ||
                tag.contains("chanson") || tag.contains("francophone") || tag.contains("variete") ||
                tag.contains("rap fr")
            ) {
                if (!tag.contains("touch") && !tag.contains("metal") && !tag.contains("house")) {
                    scores["fr"] = scores.getValue("fr") + w
                }
            }
            if (tag.contains("pop") || tag.contains("chanson") || tag.contains("hip hop") ||
                tag.contains("rap") || tag.contains("r&b") || tag.contains("soul") ||
                tag.contains("variete") || tag.contains("folk")
            ) {
                hasPopOrChansonCue = true
            }
        }

        val dominantNonFr = listOf("metal", "jazz", "electro", "rock").maxOf { scores.getValue(it) }
        if (country.equals("FR", ignoreCase = true) && (hasPopOrChansonCue || dominantNonFr == 0)) {
            scores["fr"] = scores.getValue("fr") + 12
        }

        val topScore = scores.values.maxOrNull() ?: 0
        if (topScore < 2) return emptyList()

        return scores.entries
            .filter { it.value >= 2 && it.value * 100 >= topScore * 35 }
            .sortedByDescending { it.value }
            .take(2)
            .map { it.key }
    }

    private fun playlistQueriesForStyle(wantedStyle: String): List<String> = when (wantedStyle) {
        "metal" -> listOf("heavy metal classics", "metal essentials", "modern metal")
        "rock" -> listOf("classic rock essentials", "alternative rock hits", "rock legends")
        "jazz" -> listOf("jazz classics", "modern jazz", "nu jazz")
        "electro" -> listOf("electro french touch", "electronic classics", "house essentials")
        "fr" -> listOf("chanson francaise", "variete francaise", "pop francaise", "rap francais")
        else -> listOf(wantedStyle)
    }

    private suspend fun resolveAndCacheDeezerArtistId(context: Context, seed: HistoryEntry): Long {
        if (seed.deezerArtistId > 0L) return seed.deezerArtistId

        val url = "$DEEZER_API/search/artist?q=${enc(seed.artist)}&limit=3"
        val body = httpGet(url, DEEZER_USER_AGENT) ?: return 0L
        val foundId = try {
            val root = JSONObject(body)
            if (root.has("error")) return 0L
            val arr = root.optJSONArray("data") ?: return 0L
            val wantNorm = normalizeSimple(seed.artist)
            var matched = 0L
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optLong("id", 0L)
                val name = normalizeSimple(obj.optString("name"))
                if (id <= 0L || name.isBlank()) continue
                if (name == wantNorm) {
                    matched = id
                    break
                }
                if (matched == 0L && (name.contains(wantNorm) || wantNorm.contains(name))) {
                    matched = id
                }
            }
            matched
        } catch (_: Exception) {
            0L
        }

        if (foundId > 0L) {
            historyMutex.withLock {
                val map = loadHistoryLocked(context)
                val normArtist = normalizeSimple(seed.artist)
                var changed = false
                for ((k, entry) in map) {
                    if (normalizeSimple(entry.artist) == normArtist && entry.deezerArtistId == 0L) {
                        map[k] = entry.copy(deezerArtistId = foundId)
                        changed = true
                    }
                }
                if (changed) saveHistoryLocked(context, map)
            }
        }
        return foundId
    }

    private fun fetchDeezerArtistRadio(artistId: Long, limit: Int): List<Pair<String, String>> {
        val body = httpGet("$DEEZER_API/artist/$artistId/radio?limit=$limit", DEEZER_USER_AGENT)
            ?: return emptyList()
        return parseDeezerTrackList(body)
    }

    private fun fetchDeezerArtistTopTracks(artistId: Long, limit: Int): List<Pair<String, String>> {
        val body = httpGet("$DEEZER_API/artist/$artistId/top?limit=$limit", DEEZER_USER_AGENT)
            ?: return emptyList()
        return parseDeezerTrackList(body)
    }

    private fun fetchDeezerRelatedArtists(artistId: Long, limit: Int): List<Pair<Long, String>> {
        val body = httpGet("$DEEZER_API/artist/$artistId/related?limit=$limit", DEEZER_USER_AGENT)
            ?: return emptyList()
        return try {
            val root = JSONObject(body)
            if (root.has("error")) return emptyList()
            val arr = root.optJSONArray("data") ?: return emptyList()
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optLong("id", 0L)
                    val name = obj.optString("name")
                    if (id > 0L && name.isNotBlank()) add(id to name)
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun searchDeezerPlaylists(query: String, limit: Int): List<Long> {
        val body = httpGet("$DEEZER_API/search/playlist?q=${enc(query)}&limit=$limit", DEEZER_USER_AGENT)
            ?: return emptyList()
        return try {
            val root = JSONObject(body)
            if (root.has("error")) return emptyList()
            val arr = root.optJSONArray("data") ?: return emptyList()
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optLong("id", 0L)
                    val nbTracks = obj.optInt("nb_tracks", 0)
                    if (id > 0L && nbTracks >= 10) add(id)
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun fetchDeezerPlaylistTracks(playlistId: Long, limit: Int): List<Pair<String, String>> {
        val body = httpGet("$DEEZER_API/playlist/$playlistId/tracks?limit=$limit", DEEZER_USER_AGENT)
            ?: return emptyList()
        return parseDeezerTrackList(body)
    }

    private fun resolveDeezerGenreId(wantedStyle: String): Long {
        val genres = cachedDeezerGenres ?: run {
            val body = httpGet("$DEEZER_API/genre", DEEZER_USER_AGENT) ?: return 0L
            val parsed = try {
                val arr = JSONObject(body).optJSONArray("data") ?: return 0L
                buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val id = obj.optLong("id", 0L)
                        val name = obj.optString("name").lowercase(Locale.ROOT)
                        if (id > 0L && name.isNotBlank()) add(id to name)
                    }
                }
            } catch (_: Exception) {
                emptyList()
            }
            if (parsed.isNotEmpty()) cachedDeezerGenres = parsed
            parsed
        }

        val keywords = when (wantedStyle) {
            "metal" -> listOf("metal", "rock")
            "rock" -> listOf("rock")
            "jazz" -> listOf("jazz")
            "electro" -> listOf("electro", "electronic", "dance")
            "fr" -> listOf("chanson", "french", "pop")
            else -> listOf(wantedStyle)
        }
        for (kw in keywords) {
            val found = genres.firstOrNull { it.second.contains(kw) }
            if (found != null) return found.first
        }
        return 0L
    }

    private fun fetchDeezerGenreArtists(genreId: Long): List<Long> {
        val body = httpGet("$DEEZER_API/genre/$genreId/artists", DEEZER_USER_AGENT)
            ?: return emptyList()
        return try {
            val root = JSONObject(body)
            if (root.has("error")) return emptyList()
            val arr = root.optJSONArray("data") ?: return emptyList()
            buildList {
                for (i in 0 until arr.length()) {
                    val id = arr.optJSONObject(i)?.optLong("id", 0L) ?: 0L
                    if (id > 0L) add(id)
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun parseDeezerTrackList(body: String): List<Pair<String, String>> {
        return try {
            val root = JSONObject(body)
            if (root.has("error")) return emptyList()
            val arr = root.optJSONArray("data")
                ?: root.optJSONObject("tracks")?.optJSONArray("data")
                ?: return emptyList()
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    if (!obj.optBoolean("readable", true)) continue
                    val title = obj.optString("title")
                    val artist = obj.optJSONObject("artist")?.optString("name").orEmpty()
                    if (title.isNotBlank() && artist.isNotBlank()) {
                        add(title to artist)
                    }
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun readStreamWithLimit(input: InputStream, maxBytes: Int): String {
        val buffer = ByteArray(8192)
        val out = ByteArrayOutputStream()
        var total = 0
        while (total < maxBytes) {
            val remaining = maxBytes - total
            val read = input.read(buffer, 0, minOf(buffer.size, remaining))
            if (read == -1) break
            out.write(buffer, 0, read)
            total += read
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun httpGet(
        urlString: String,
        userAgent: String,
        timeoutMs: Int = 5000,
        extraHeaders: Map<String, String> = emptyMap()
    ): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", userAgent)
                if (!extraHeaders.containsKey("Accept")) {
                    setRequestProperty("Accept", "application/json")
                }
                extraHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                conn.inputStream.use { readStreamWithLimit(it, MAX_HTTP_BYTES) }
            } else null
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

        private fun httpPostJson(
        urlString: String,
        jsonBody: String,
        timeoutMs: Int = 2500,
        extraHeaders: Map<String, String> = emptyMap()
    ): String? {
        var conn: HttpURLConnection? = null
        return try {
            val bytes = jsonBody.toByteArray(Charsets.UTF_8)
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setFixedLengthStreamingMode(bytes.size)
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Accept", "application/json")
                extraHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            conn.outputStream.use { it.write(bytes) }
            if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                conn.inputStream.use { readStreamWithLimit(it, MAX_HTTP_BYTES) }
            } else null
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun ytIdCacheFile(context: Context): File = File(context.filesDir, YT_ID_CACHE_FILE)

    private fun loadYtIdCacheLocked(context: Context): LinkedHashMap<String, String> {
        cachedYtIds?.let { return it }
        val result = LinkedHashMap<String, String>()
        try {
            val file = ytIdCacheFile(context)
            if (file.exists()) {
                val obj = JSONObject(file.readText())
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.optString(k)
                    if (isExternalRecId(k) && YT_VIDEO_ID_REGEX.matches(v)) {
                        result[k] = v
                    }
                }
            }
        } catch (_: Exception) { }
        cachedYtIds = result
        return result
    }

    private fun saveYtIdCacheLocked(context: Context, map: LinkedHashMap<String, String>) {
        var tempFile: File? = null
        try {
            val obj = JSONObject()
            map.forEach { (k, v) -> obj.put(k, v) }
            val target = ytIdCacheFile(context)
            tempFile = File.createTempFile("ytm_ids_", ".tmp", context.filesDir)
            tempFile.writeText(obj.toString())
            if (!tempFile.renameTo(target)) {
                tempFile.copyTo(target, overwrite = true)
            }
        } catch (_: Exception) {
        } finally {
            try {
                if (tempFile != null && tempFile.exists()) tempFile.delete()
            } catch (_: Exception) { }
        }
    }

    private fun historyFile(context: Context): File = File(context.filesDir, HISTORY_FILE)

    private fun loadHistoryLocked(context: Context): MutableMap<String, HistoryEntry> {
        cachedHistory?.let { return it }
        val result = LinkedHashMap<String, HistoryEntry>()
        try {
            val file = historyFile(context)
            if (file.exists()) {
                val arr = JSONArray(file.readText())
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val key = obj.optString("key")
                    val title = obj.optString("title")
                    val artist = obj.optString("artist")
                    if (key.isBlank() || title.isBlank() || artist.isBlank()) continue
                    val stylesArr = obj.optJSONArray("styles")
                    val styles = if (stylesArr != null) {
                        buildList {
                            for (j in 0 until stylesArr.length()) {
                                val s = stylesArr.optString(j)
                                if (s.isNotBlank()) add(s)
                            }
                        }
                    } else emptyList()

                    result[key] = HistoryEntry(
                        key = key,
                        title = title,
                        artist = artist,
                        playCount = obj.optInt("playCount", 0),
                        skipCount = obj.optInt("skipCount", 0),
                        liked = obj.optBoolean("liked", false),
                        disliked = obj.optBoolean("disliked", false),
                        lastPlayedAt = obj.optLong("lastPlayedAt", 0L),
                        styles = styles,
                        tagsCheckedAt = obj.optLong("tagsCheckedAt", 0L),
                        deezerArtistId = obj.optLong("deezerArtistId", 0L)
                    )
                }
            }
        } catch (_: Exception) { }
        cachedHistory = result
        return result
    }

    private fun pruneHistoryLocked(map: MutableMap<String, HistoryEntry>) {
        if (map.size <= MAX_HISTORY_ENTRIES) return
        val toRemove = map.values
            .filter { !it.liked && !it.disliked }
            .sortedBy { it.lastPlayedAt }
            .take(map.size - MAX_HISTORY_ENTRIES)
        toRemove.forEach { map.remove(it.key) }
    }

    private fun saveHistoryLocked(context: Context, map: MutableMap<String, HistoryEntry>) {
        var tempFile: File? = null
        try {
            val arr = JSONArray()
            map.values.forEach { e ->
                arr.put(
                    JSONObject().apply {
                        put("key", e.key)
                        put("title", e.title)
                        put("artist", e.artist)
                        put("playCount", e.playCount)
                        put("skipCount", e.skipCount)
                        put("liked", e.liked)
                        put("disliked", e.disliked)
                        put("lastPlayedAt", e.lastPlayedAt)
                        put("styles", JSONArray(e.styles))
                        put("tagsCheckedAt", e.tagsCheckedAt)
                        put("deezerArtistId", e.deezerArtistId)
                    }
                )
            }
            val target = historyFile(context)
            tempFile = File.createTempFile("ytm_hist_", ".tmp", context.filesDir)
            tempFile.writeText(arr.toString())
            if (!tempFile.renameTo(target)) {
                tempFile.copyTo(target, overwrite = true)
            }
        } catch (_: Exception) {
        } finally {
            try {
                if (tempFile != null && tempFile.exists()) tempFile.delete()
            } catch (_: Exception) { }
        }
    }
}
