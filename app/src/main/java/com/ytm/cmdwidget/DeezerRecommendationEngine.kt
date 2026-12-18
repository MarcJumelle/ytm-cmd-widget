package com.ytm.cmdwidget

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale

object DeezerRecommendationEngine {
    const val ID_PREFIX = "dzr_"

    private const val DEEZER_API = "https://api.deezer.com"
    private const val MB_API = "https://musicbrainz.org/ws/2"
    private const val DEEZER_USER_AGENT = "YtmCmdWidget/2.1 (Android)"
    // MusicBrainz exige un User-Agent avec contact (URL ou email), sinon HTTP 403
    private const val MB_USER_AGENT = "YtmCmdWidget/2.1 (https://github.com/ytm-cmd-widget)"

    private const val HISTORY_FILE = "listening_history.json"
    private const val MAX_HISTORY_ENTRIES = 250
    private const val MAX_POOL_SIZE = 80
    private const val MAX_TRACKS_PER_ARTIST_IN_POOL = 2
    private const val MAX_TAG_AGE_MS = 30L * 24L * 60L * 60L * 1000L
    private const val MIN_PLAY_MS = 25_000L
    private const val QUICK_SKIP_MS = 12_000L
    private const val MAX_TICK_GAP_MS = 5L * 60L * 1000L
    private const val MB_RATE_DELAY_MS = 1_100L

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
    private var cachedDeezerGenres: List<Pair<Long, String>>? = null
    private var lastMbRequestMs: Long = 0L

    fun isExternalRecId(videoId: String): Boolean = videoId.startsWith(ID_PREFIX)

    fun syntheticTrackId(title: String, artist: String): String {
        val raw = "${normalizeSimple(artist)}|${normalizeSimple(title)}"
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
        val hex = digest.take(6).joinToString("") { String.format(Locale.ROOT, "%02x", it) }
        return "$ID_PREFIX$hex"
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
            .replace(Regex("\\s*\\[(?:official|clip|video|audio|lyrics|hd|4k)[^]]*]", RegexOption.IGNORE_CASE), "")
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

    // ====================================================
    // 1. SUIVI D'HISTORIQUE LOCAL (Écoutes / Skips / Likes)
    // ====================================================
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

    // ====================================================
    // 2. GÉNÉRATION DU POOL VIA DEEZER + MUSICBRAINZ
    // ====================================================
    suspend fun buildPoolForStyle(
        context: Context,
        style: String,
        isCancelled: () -> Boolean
    ): List<TrackSuggestion> = withContext(Dispatchers.IO) {
        val ctx = context.applicationContext
        val wantedStyle = styleKey(style)

        // Classe jusqu'à 3 artistes récents de ton historique via MusicBrainz (1 req/s)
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

        // Sélectionne jusqu'à 3 artistes graines variés dans le style demandé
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

        // A. Depuis tes graines : radio d'artiste + artistes similaires -> top titres
        for (seed in seeds) {
            if (isCancelled()) return@withContext emptyList()
            val dzArtistId = resolveAndCacheDeezerArtistId(ctx, seed)
            if (dzArtistId <= 0L) continue

            // 1. Radio de l'artiste (mélange direct de titres proches sur Deezer)
            fetchDeezerArtistRadio(dzArtistId, limit = 25).forEach { (t, a) ->
                val bonus = if (normalizeSimple(a) in seedArtists) 0.1 else 0.85
                addCandidate(t, a, bonus)
            }

            if (isCancelled()) return@withContext emptyList()

            // 2. Artistes similaires -> leurs meilleurs titres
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

        // B. Complément ou démarrage à froid via playlists publiques Deezer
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

        // C. Dernier filet : artistes par genre Deezer -> top titres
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

        // Limite à 2 titres par artiste dans le pool pour garantir une vraie variété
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

    // ====================================================
    // 3. SÉLECTION DIVERSIFIÉE (1 titre max par artiste)
    // ====================================================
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

        // Passe 1 : strictement 1 titre par artiste
        for (track in ordered) {
            if (picked.size >= count) break
            val aKey = normalizeSimple(track.artist)
            if (aKey !in usedArtists && track.videoId !in usedIds) {
                picked.add(track)
                usedArtists.add(aKey)
                usedIds.add(track.videoId)
            }
        }

        // Passe 2 : complète uniquement si le pool compte moins de 4 artistes distincts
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

    // ====================================================
    // 4. CLASSIFICATION DES ARTISTES VIA MUSICBRAINZ
    // ====================================================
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
            val info = fetchMusicBrainzArtistTags(artist)
            if (info != null) {
                resolved[normalizeSimple(artist)] = mapTagsAndCountryToStyles(info.first, info.second)
            } else {
                resolved[normalizeSimple(artist)] = emptyList()
            }
        }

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
                // Évite que "french touch" ou "french metal" fasse basculer l'artiste uniquement en FR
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

        // Un artiste de France orienté pop/chanson/rap nourrit FR sans détourner Gojira ou Daft Punk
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

    // ====================================================
    // 5. APPELS HTTP DEEZER (public, sans clé API)
    // ====================================================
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

    private fun httpGet(urlString: String, userAgent: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                setRequestProperty("User-Agent", userAgent)
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else null
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    // ====================================================
    // 6. PERSISTANCE DISQUE DE L'HISTORIQUE (filesDir)
    // ====================================================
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
