package com.ytm.cmdwidget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.Xml
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.palette.graphics.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileOutputStream
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

val Context.dataStore by preferencesDataStore(name = "ytm_cmd_prefs")

data class TrackSuggestion(
    val videoId: String,
    val title: String,
    val artist: String,
    val style: String,
    val fallbackThumb: String = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
)

data class PlaybackSnapshot(
    val title: String,
    val artist: String,
    val isPlaying: Boolean,
    val ambientColor: Int,
    val cover: Bitmap?
)

object MusicRepository {
    val STYLES = listOf("Metal", "Rock classique", "Jazz", "Electro", "Variété française")

    val DEFAULT_PLAYLISTS = mapOf(
        "Metal" to "PLhQCJTkrHOwSX8LUnIMgaTq3chP1tiTut",
        "Rock classique" to "PL3485902CC4FB6C67",
        "Jazz" to "PL8F6B0753B2BB128D",
        "Electro" to "PLw-VjHDlEOgs658kAHR_LAaILBXb-s6Q5",
        "Variété française" to "PL4fGSI1pDJn50iCQRBwXXUyGjYrMH5Pg1"
    )

    private const val MAX_CACHE_FILES = 30
    private val KEY_ACTIVE_STYLE = stringPreferencesKey("active_style")
    private val KEY_LIKED_IDS = stringSetPreferencesKey("liked_ids")
    private val KEY_DISLIKED_IDS = stringSetPreferencesKey("disliked_ids")
    private val KEY_PENDING_DISLIKE = stringPreferencesKey("pending_dislike_id")
    private val KEY_CURRENT_SLOTS_JSON = stringPreferencesKey("current_slots_json")

    private val KEY_NOW_TITLE = stringPreferencesKey("now_title")
    private val KEY_NOW_ARTIST = stringPreferencesKey("now_artist")
    private val KEY_NOW_PLAYING = booleanPreferencesKey("now_playing")
    private val KEY_NOW_AMBIENT = intPreferencesKey("now_ambient")

    @Volatile var currentTitle: String = "En attente de lecture..."
    @Volatile var currentArtist: String = "Ouvre YouTube Music"
    @Volatile var currentCover: Bitmap? = null
    @Volatile var isPlaying: Boolean = false
    @Volatile var ambientColor: Int = Color.parseColor("#141414")

    private fun stylePoolCacheFile(context: Context, style: String): File {
        val safeName = style.lowercase().replace(Regex("[^a-z0-9]"), "_")
        return File(context.cacheDir, "pool_$safeName.json")
    }

    private fun currentCoverFile(context: Context): File =
        File(context.cacheDir, "current_cover.jpg")

    suspend fun savePlaybackState(
        context: Context,
        title: String,
        artist: String,
        playing: Boolean,
        cover: Bitmap? = currentCover
    ) = withContext(Dispatchers.IO) {
        currentTitle = title.ifBlank { "En attente de lecture..." }
        currentArtist = artist.ifBlank { "Ouvre YouTube Music" }
        isPlaying = playing
        if (cover != null && !cover.isRecycled) {
            currentCover = cover
            updateAmbientColorFromBitmap(cover)
            saveBitmapToCache(currentCoverFile(context), cover)
        }
        context.dataStore.edit { prefs ->
            prefs[KEY_NOW_TITLE] = currentTitle
            prefs[KEY_NOW_ARTIST] = currentArtist
            prefs[KEY_NOW_PLAYING] = isPlaying
            prefs[KEY_NOW_AMBIENT] = ambientColor
        }
    }

    suspend fun loadPlaybackSnapshot(context: Context): PlaybackSnapshot = withContext(Dispatchers.IO) {
        val prefs = context.dataStore.data.first()
        val title = prefs[KEY_NOW_TITLE] ?: currentTitle
        val artist = prefs[KEY_NOW_ARTIST] ?: currentArtist
        val playing = prefs[KEY_NOW_PLAYING] ?: isPlaying
        val ambient = prefs[KEY_NOW_AMBIENT] ?: ambientColor

        val coverFile = currentCoverFile(context)
        val cover = currentCover ?: if (coverFile.exists()) {
            try {
                BitmapFactory.decodeFile(coverFile.absolutePath)
            } catch (_: Exception) {
                null
            }
        } else null

        currentTitle = title
        currentArtist = artist
        isPlaying = playing
        ambientColor = ambient
        currentCover = cover

        PlaybackSnapshot(title, artist, playing, ambient, cover)
    }

    fun updateAmbientColorFromBitmap(bitmap: Bitmap?) {
        if (bitmap == null || bitmap.isRecycled) {
            ambientColor = Color.parseColor("#141414")
            return
        }
        val palette = Palette.from(bitmap).generate()
        val dominant = palette.getDarkVibrantColor(
            palette.getDarkMutedColor(
                palette.getDominantColor(Color.parseColor("#141414"))
            )
        )
        val r = (Color.red(dominant) * 0.25f).toInt().coerceIn(14, 52)
        val g = (Color.green(dominant) * 0.25f).toInt().coerceIn(14, 52)
        val b = (Color.blue(dominant) * 0.25f).toInt().coerceIn(14, 52)
        ambientColor = Color.rgb(r, g, b)
    }

    suspend fun getActiveStyle(context: Context): String =
        context.dataStore.data.first()[KEY_ACTIVE_STYLE] ?: "Metal"

    suspend fun setActiveStyle(context: Context, style: String) {
        context.dataStore.edit { it[KEY_ACTIVE_STYLE] = style }
    }

    suspend fun getLikedIds(context: Context): Set<String> =
        context.dataStore.data.first()[KEY_LIKED_IDS] ?: emptySet()

    suspend fun getDislikedIds(context: Context): Set<String> =
        context.dataStore.data.first()[KEY_DISLIKED_IDS] ?: emptySet()

    suspend fun toggleLikeCurrent(context: Context) {
        val snap = loadPlaybackSnapshot(context)
        if (snap.title == "En attente de lecture...") return
        val trackKey = "${snap.title.lowercase()}\vert{}${snap.artist.lowercase()}"
        context.dataStore.edit { prefs ->
            val current = prefs[KEY_LIKED_IDS]?.toMutableSet() ?: mutableSetOf()
            if (current.contains(trackKey)) current.remove(trackKey) else current.add(trackKey)
            prefs[KEY_LIKED_IDS] = current
        }
    }

    suspend fun isCurrentLiked(context: Context): Boolean {
        val snap = loadPlaybackSnapshot(context)
        val trackKey = "${snap.title.lowercase()}\vert{}${snap.artist.lowercase()}"
        return getLikedIds(context).contains(trackKey)
    }

    suspend fun setPendingDislike(context: Context, trackKey: String?) {
        context.dataStore.edit { prefs ->
            if (trackKey == null) prefs.remove(KEY_PENDING_DISLIKE)
            else prefs[KEY_PENDING_DISLIKE] = trackKey
        }
    }

    suspend fun getPendingDislike(context: Context): String? =
        context.dataStore.data.first()[KEY_PENDING_DISLIKE]

    suspend fun confirmDislike(context: Context, trackKey: String) {
        context.dataStore.edit { prefs ->
            val disliked = prefs[KEY_DISLIKED_IDS]?.toMutableSet() ?: mutableSetOf()
            disliked.add(trackKey)
            prefs[KEY_DISLIKED_IDS] = disliked
            prefs.remove(KEY_PENDING_DISLIKE)
        }
    }

    fun serializeTracksToJson(tracks: List<TrackSuggestion>): String {
        val arr = JSONArray()
        tracks.forEach { t ->
            val obj = JSONObject().apply {
                put("videoId", t.videoId)
                put("title", t.title)
                put("artist", t.artist)
                put("style", t.style)
            }
            arr.put(obj)
        }
        return arr.toString()
    }

    fun parseTracksFromJson(raw: String?): List<TrackSuggestion> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val vId = obj.optString("videoId")
                    if (vId.isNotBlank()) {
                        add(
                            TrackSuggestion(
                                videoId = vId,
                                title = obj.optString("title"),
                                artist = obj.optString("artist"),
                                style = obj.optString("style")
                            )
                        )
                    }
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun saveDisplayedSlots(context: Context, tracks: List<TrackSuggestion>) {
        val json = serializeTracksToJson(tracks.take(4))
        context.dataStore.edit { it[KEY_CURRENT_SLOTS_JSON] = json }
    }

    suspend fun getDisplayedSlots(context: Context, expectedStyle: String): List<TrackSuggestion> {
        val raw = context.dataStore.data.first()[KEY_CURRENT_SLOTS_JSON]
        val parsed = parseTracksFromJson(raw)
        return if (parsed.isNotEmpty() && parsed.first().style == expectedStyle) parsed else emptyList()
    }

    fun cleanTrackQuery(rawTitle: String, rawArtist: String): String {
        val cleanTitle = rawTitle
            .replace(Regex("\\(.*?\\)|\\[.*?\\]"), "")
            .replace("Official Video", "", ignoreCase = true)
            .replace("Official Audio", "", ignoreCase = true)
            .trim()
        val cleanArtist = rawArtist.replace("- Topic", "").replace("VEVO", "").trim()
        return if (cleanTitle.contains("-")) cleanTitle else "$cleanArtist$cleanTitle".trim()
    }

    private fun parseRssXml(xml: String, style: String): List<TrackSuggestion> {
        val list = mutableListOf<TrackSuggestion>()
        try {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(StringReader(xml))

            var eventType = parser.eventType
            var insideEntry = false
            var currentTag = ""
            var videoId = ""
            var title = ""
            var author = ""

            while (eventType != XmlPullParser.END_DOCUMENT) {
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        currentTag = parser.name ?: ""
                        if (currentTag == "entry") {
                            insideEntry = true
                            videoId = ""
                            title = ""
                            author = ""
                        }
                    }
                    XmlPullParser.TEXT -> if (insideEntry) {
                        val txt = parser.text ?: ""
                        when (currentTag) {
                            "yt:videoId" -> videoId += txt
                            "title" -> title += txt
                            "name" -> author += txt
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (parser.name == "entry" && insideEntry) {
                            if (videoId.isNotBlank() && title.isNotBlank()) {
                                list.add(
                                    TrackSuggestion(
                                        videoId = videoId.trim(),
                                        title = title.trim(),
                                        artist = author.trim().ifBlank { style },
                                        style = style
                                    )
                                )
                            }
                            insideEntry = false
                        }
                        currentTag = ""
                    }
                }
                eventType = parser.next()
            }
        } catch (_: Exception) { }
        return list
    }

    suspend fun generateAndSaveSuggestions(
        context: Context,
        style: String,
        forceNetwork: Boolean = false
    ): List<TrackSuggestion> = withContext(Dispatchers.IO) {
        val disliked = getDislikedIds(context)
        val liked = getLikedIds(context)
        val poolFile = stylePoolCacheFile(context, style)

        var pool = if (!forceNetwork && poolFile.exists()) {
            parseTracksFromJson(poolFile.readText())
        } else {
            emptyList()
        }

        if (pool.isEmpty() || forceNetwork) {
            val playlistId = DEFAULT_PLAYLISTS[style] ?: DEFAULT_PLAYLISTS["Metal"]!!
            val xml = httpGetString("https://www.youtube.com/feeds/videos.xml?playlist_id=$playlistId")
            val fetched = if (!xml.isNullOrBlank()) parseRssXml(xml, style) else emptyList()
            pool = if (fetched.isNotEmpty()) {
                try {
                    poolFile.writeText(serializeTracksToJson(fetched))
                } catch (_: Exception) { }
                fetched
            } else {
                getFallbackTracksByStyle(style)
            }
        }

        val filtered = pool.filter {
            val key = "${it.title.lowercase()}\vert{}${it.artist.lowercase()}"
            !disliked.contains(it.videoId) && !disliked.contains(key)
        }.ifEmpty { getFallbackTracksByStyle(style) }

        val prioritized = filtered.sortedByDescending {
            liked.contains(it.videoId) || liked.contains("${it.title.lowercase()}\vert{}${it.artist.lowercase()}")
        }
        val selected = prioritized.take(12).shuffled().take(4)
        saveDisplayedSlots(context, selected)
        selected
    }

    suspend fun getOrFetchSquareAlbumArt(context: Context, track: TrackSuggestion): Bitmap? =
        withContext(Dispatchers.IO) {
            val cacheFile = File(context.cacheDir, "art_${track.videoId}.jpg")
            if (cacheFile.exists()) {
                BitmapFactory.decodeFile(cacheFile.absolutePath)?.let { return@withContext it }
            }

            val query = cleanTrackQuery(track.title, track.artist)
            try {
                val encoded = URLEncoder.encode(query, "UTF-8")
                val jsonStr = httpGetString("https://itunes.apple.com/search?term=$encoded&entity=song&limit=1")
                if (!jsonStr.isNullOrBlank()) {
                    val results = JSONObject(jsonStr).getJSONArray("results")
                    if (results.length() > 0) {
                        val artUrl = results.getJSONObject(0)
                            .getString("artworkUrl100")
                            .replace("100x100bb", "300x300bb")
                        val bmp = downloadRawBitmap(artUrl)
                        if (bmp != null) {
                            saveBitmapToCache(cacheFile, bmp)
                            pruneArtCache(context)
                            return@withContext bmp
                        }
                    }
                }
            } catch (_: Exception) { }

            val raw = downloadRawBitmap(track.fallbackThumb) ?: return@withContext null
            val size = minOf(raw.width, raw.height)
            val x = (raw.width - size) / 2
            val y = (raw.height - size) / 2
            val square = Bitmap.createBitmap(raw, x, y, size, size)
            saveBitmapToCache(cacheFile, square)
            pruneArtCache(context)
            square
        }

    private fun pruneArtCache(context: Context) {
        try {
            val files = context.cacheDir.listFiles { f -> f.name.startsWith("art_") && f.name.endsWith(".jpg") }
                ?: return
            if (files.size > MAX_CACHE_FILES) {
                files.sortedBy { it.lastModified() }
                    .take(files.size - MAX_CACHE_FILES)
                    .forEach { it.delete() }
            }
        } catch (_: Exception) { }
    }

    private fun httpGetString(urlString: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 3000
                readTimeout = 3000
                setRequestProperty("User-Agent", "Mozilla/5.0")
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

    private fun downloadRawBitmap(urlString: String): Bitmap? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 2500
                readTimeout = 2500
            }
            if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                conn.inputStream.use { BitmapFactory.decodeStream(it) }
            } else null
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun saveBitmapToCache(file: File, bmp: Bitmap) {
        try {
            val tempFile = File(file.parent, "${file.name}.tmp")
            FileOutputStream(tempFile).use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
            }
            tempFile.renameTo(file)
        } catch (_: Exception) { }
    }

    fun getFallbackTracksByStyle(style: String): List<TrackSuggestion> = when (style) {
        "Metal" -> listOf(
            TrackSuggestion("E0ozmU9cJDg", "Master of Puppets", "Metallica", style),
            TrackSuggestion("xnKhsTXoKCI", "Painkiller", "Judas Priest", style),
            TrackSuggestion("delg2p7_f3w", "Fear of the Dark", "Iron Maiden", style),
            TrackSuggestion("CSvFpBOe8eY", "Chop Suey!", "System Of A Down", style)
        )
        "Rock classique" -> listOf(
            TrackSuggestion("fJ9rUzIMcZQ", "Bohemian Rhapsody", "Queen", style),
            TrackSuggestion("QkF3oxziUI4", "Stairway to Heaven", "Led Zeppelin", style),
            TrackSuggestion("1w7OgIMMRc4", "Sweet Child O' Mine", "Guns N' Roses", style),
            TrackSuggestion("u9Dg-g7t2l4", "Wish You Were Here", "Pink Floyd", style)
        )
        "Jazz" -> listOf(
            TrackSuggestion("zqNTltOGh5c", "So What", "Miles Davis", style),
            TrackSuggestion("vmDDOFXSgAs", "Take Five", "Dave Brubeck", style),
            TrackSuggestion("30FTr6G53VU", "Giant Steps", "John Coltrane", style),
            TrackSuggestion("c5QfXjsoudU", "Autumn Leaves", "Chet Baker", style)
        )
        "Electro" -> listOf(
            TrackSuggestion("FGBhQbmPwH8", "One More Time", "Daft Punk", style),
            TrackSuggestion("gCYcHz2k5x0", "Animals", "Martin Garrix", style),
            TrackSuggestion("IcrbM1l_BoI", "Wake Me Up", "Avicii", style),
            TrackSuggestion("y6120QOlsfU", "Sandstorm", "Darude", style)
        )
        else -> listOf(
            TrackSuggestion("K5KAc5CoCuk", "Dernière Danse", "Indila", style),
            TrackSuggestion("oiKj0Z_Xnjc", "Papaoutai", "Stromae", style),
            TrackSuggestion("zYxkezBw82Y", "La Bohème", "Charles Aznavour", style),
            TrackSuggestion("7-uothzTaaQ", "L'Aventurier", "Indochine", style)
        )
    }
}
