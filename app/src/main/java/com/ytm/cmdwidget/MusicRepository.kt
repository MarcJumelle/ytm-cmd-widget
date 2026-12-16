package com.ytm.cmdwidget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.palette.graphics.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.regex.Pattern

val Context.dataStore by preferencesDataStore(name = "ytm_cmd_prefs")

data class TrackSuggestion(
    val videoId: String,
    val title: String,
    val artist: String,
    val style: String,
    val fallbackThumb: String = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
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

    private val KEY_ACTIVE_STYLE = stringPreferencesKey("active_style")
    private val KEY_LIKED_IDS = stringSetPreferencesKey("liked_ids")
    private val KEY_DISLIKED_IDS = stringSetPreferencesKey("disliked_ids")
    private val KEY_PENDING_DISLIKE = stringPreferencesKey("pending_dislike_id")
    private val KEY_CURRENT_SLOTS = stringPreferencesKey("current_slots_serialized")

    var currentTitle: String = "En attente de lecture..."
    var currentArtist: String = "Ouvre YouTube Music"
    var currentCover: Bitmap? = null
    var isPlaying: Boolean = false
    var ambientColor: Int = Color.parseColor("#141414")

    private val stylePoolCache = mutableMapOf<String, List<TrackSuggestion>>()

    fun updateAmbientColorFromBitmap(bitmap: Bitmap?) {
        if (bitmap == null) {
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
        val trackKey = "${currentTitle.lowercase()}|${currentArtist.lowercase()}"
        context.dataStore.edit { prefs ->
            val current = prefs[KEY_LIKED_IDS]?.toMutableSet() ?: mutableSetOf()
            if (current.contains(trackKey)) current.remove(trackKey) else current.add(trackKey)
            prefs[KEY_LIKED_IDS] = current
        }
    }

    suspend fun isCurrentLiked(context: Context): Boolean {
        val trackKey = "${currentTitle.lowercase()}|${currentArtist.lowercase()}"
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

    // Sauvegarde sur disque les 4 morceaux actuellement affichés dans le widget
    suspend fun saveDisplayedSlots(context: Context, style: String, tracks: List<TrackSuggestion>) {
        val serialized = tracks.take(4).joinToString(";;") {
            "${it.videoId}||${it.title.replace("||", " ")}||${it.artist.replace("||", " ")}||$style"
        }
        context.dataStore.edit { it[KEY_CURRENT_SLOTS] = serialized }
    }

    // Relit sur disque les 4 morceaux affichés (survit à la fermeture du processus par Android)
    suspend fun getDisplayedSlots(context: Context, expectedStyle: String): List<TrackSuggestion> {
        val raw = context.dataStore.data.first()[KEY_CURRENT_SLOTS] ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        val parsed = raw.split(";;").mapNotNull { entry ->
            val parts = entry.split("||")
            if (parts.size >= 4) {
                TrackSuggestion(parts[0], parts[1], parts[2], parts[3])
            } else null
        }
        return if (parsed.isNotEmpty() && parsed.first().style == expectedStyle) parsed else emptyList()
    }

    fun cleanTrackQuery(rawTitle: String, rawArtist: String): String {
        val cleanTitle = rawTitle
            .replace(Regex("\\(.*?\\)|\\[.*?\\]"), "")
            .replace("Official Video", "", ignoreCase = true)
            .replace("Official Audio", "", ignoreCase = true)
            .trim()
        val cleanArtist = rawArtist.replace("- Topic", "").replace("VEVO", "").trim()
        return if (cleanTitle.contains("-")) cleanTitle else "$cleanArtist $cleanTitle".trim()
    }

    // Génère et sauvegarde 4 suggestions pour un style donné
    suspend fun generateAndSaveSuggestions(context: Context, style: String, forceNetwork: Boolean = false): List<TrackSuggestion> =
        withContext(Dispatchers.IO) {
            val disliked = getDislikedIds(context)
            val liked = getLikedIds(context)

            val pool = if (!forceNetwork && stylePoolCache.containsKey(style)) {
                stylePoolCache[style]!!
            } else {
                val playlistId = DEFAULT_PLAYLISTS[style] ?: DEFAULT_PLAYLISTS["Metal"]!!
                val fetched = mutableListOf<TrackSuggestion>()
                try {
                    val conn = (URL("https://www.youtube.com/feeds/videos.xml?playlist_id=$playlistId").openConnection() as HttpURLConnection).apply {
                        connectTimeout = 3000
                        readTimeout = 3000
                        setRequestProperty("User-Agent", "Mozilla/5.0")
                    }
                    val xml = conn.inputStream.bufferedReader().use { it.readText() }
                    val entryPattern = Pattern.compile("<entry>(.*?)</entry>", Pattern.DOTALL)
                    val idPattern = Pattern.compile("<yt:videoId>(.*?)</yt:videoId>")
                    val titlePattern = Pattern.compile("<title>(.*?)</title>")
                    val authorPattern = Pattern.compile("<name>(.*?)</name>")

                    val matcher = entryPattern.matcher(xml)
                    while (matcher.find()) {
                        val entry = matcher.group(1) ?: continue
                        val idM = idPattern.matcher(entry)
                        val titleM = titlePattern.matcher(entry)
                        val authorM = authorPattern.matcher(entry)
                        if (idM.find() && titleM.find()) {
                            val vId = idM.group(1) ?: continue
                            val rawTitle = titleM.group(1)?.replace("&amp;", "&")?.replace("&#39;", "'") ?: ""
                            val author = if (authorM.find()) authorM.group(1) ?: style else style
                            fetched.add(TrackSuggestion(vId, rawTitle, author, style))
                        }
                    }
                } catch (_: Exception) { }

                if (fetched.isEmpty()) fetched.addAll(getFallbackTracksByStyle(style))
                stylePoolCache[style] = fetched
                fetched
            }

            val filtered = pool.filter {
                val key = "${it.title.lowercase()}|${it.artist.lowercase()}"
                !disliked.contains(it.videoId) && !disliked.contains(key)
            }

            val prioritized = filtered.sortedByDescending {
                liked.contains(it.videoId) || liked.contains("${it.title.lowercase()}|${it.artist.lowercase()}")
            }
            val selected = prioritized.take(12).shuffled().take(4)
            saveDisplayedSlots(context, style, selected)
            selected
        }

    // Cache disque des pochettes d'album pour affichage instantané sans latence réseau
    suspend fun getOrFetchSquareAlbumArt(context: Context, track: TrackSuggestion): Bitmap? = withContext(Dispatchers.IO) {
        val cacheFile = File(context.cacheDir, "art_${track.videoId}.jpg")
        if (cacheFile.exists()) {
            BitmapFactory.decodeFile(cacheFile.absolutePath)?.let { return@withContext it }
        }

        val query = cleanTrackQuery(track.title, track.artist)
        try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val apiUrl = "https://itunes.apple.com/search?term=$encoded&entity=song&limit=1"
            val conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 2500
                readTimeout = 2500
            }
            val jsonStr = conn.inputStream.bufferedReader().use { it.readText() }
            val results = JSONObject(jsonStr).getJSONArray("results")
            if (results.length() > 0) {
                val artUrl = results.getJSONObject(0)
                    .getString("artworkUrl100")
                    .replace("100x100bb", "300x300bb")
                val bmp = downloadRawBitmap(artUrl)
                if (bmp != null) {
                    saveBitmapToCache(cacheFile, bmp)
                    return@withContext bmp
                }
            }
        } catch (_: Exception) { }

        val raw = downloadRawBitmap(track.fallbackThumb) ?: return@withContext null
        val size = minOf(raw.width, raw.height)
        val x = (raw.width - size) / 2
        val y = (raw.height - size) / 2
        val square = Bitmap.createBitmap(raw, x, y, size, size)
        saveBitmapToCache(cacheFile, square)
        square
    }

    private fun saveBitmapToCache(file: File, bmp: Bitmap) {
        try {
            FileOutputStream(file).use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
            }
        } catch (_: Exception) { }
    }

    private fun downloadRawBitmap(urlString: String): Bitmap? {
        return try {
            val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 2500
                readTimeout = 2500
            }
            BitmapFactory.decodeStream(conn.inputStream)
        } catch (_: Exception) {
            null
        }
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
