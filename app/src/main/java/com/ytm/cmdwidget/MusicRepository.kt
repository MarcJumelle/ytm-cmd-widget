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
import java.net.URL
import java.util.regex.Pattern

val Context.dataStore by preferencesDataStore(name = "ytm_cmd_prefs")

data class TrackSuggestion(
    val videoId: String,
    val title: String,
    val artist: String,
    val style: String,
    val coverUrl: String = "https://i.ytimg.com/vi/$videoId/mqdefault.jpg"
)

object MusicRepository {
    val STYLES = listOf("Metal", "Rock classique", "Jazz", "Electro", "Variété française")

    // Playlists publiques YouTube Music par défaut (modifiables dans l'app)
    val DEFAULT_PLAYLISTS = mapOf(
        "Metal" to "PL9tY0BWXOZFt_6-5p1_g2_oG5n5y4V6v2",
        "Rock classique" to "PL3485902CC4FB6C67",
        "Jazz" to "PL8F6B0753B2BB128D",
        "Electro" to "PL4fGSI1pDJn6O1LS0XSdF3RyO0Rq_LDeI",
        "Variété française" to "PL4fGSI1pDJn50iCQRBwXXUyGjYrMH5Pg1"
    )

    private val KEY_ACTIVE_STYLE = stringPreferencesKey("active_style")
    private val KEY_LIKED_IDS = stringSetPreferencesKey("liked_ids")
    private val KEY_DISLIKED_IDS = stringSetPreferencesKey("disliked_ids")
    private val KEY_PENDING_DISLIKE = stringPreferencesKey("pending_dislike_id")

    // État en lecture temps réel (alimenté par MusicListenerService)
    var currentTitle: String = "Master of Puppets"
    var currentArtist: String = "Metallica"
    var currentCover: Bitmap? = null
    var isPlaying: Boolean = false
    var ambientColor: Int = Color.parseColor("#180C0E") // Teinte sombre dynamique
    var cachedSuggestions: List<TrackSuggestion> = emptyList()

    fun updateAmbientColorFromBitmap(bitmap: Bitmap?) {
        if (bitmap == null) {
            ambientColor = Color.parseColor("#121212")
            return
        }
        val palette = Palette.from(bitmap).generate()
        val dominant = palette.getDarkVibrantColor(
            palette.getDarkMutedColor(
                palette.getDominantColor(Color.parseColor("#121212"))
            )
        )
        // Assombrit la teinte à 22% pour conserver le contraste Nothing OS / Terminal CMD
        val r = (Color.red(dominant) * 0.22f).toInt().coerceIn(10, 48)
        val g = (Color.green(dominant) * 0.22f).toInt().coerceIn(10, 48)
        val b = (Color.blue(dominant) * 0.22f).toInt().coerceIn(10, 48)
        ambientColor = Color.rgb(r, g, b)
    }

    suspend fun getActiveStyle(context: Context): String {
        val prefs = context.dataStore.data.first()
        return prefs[KEY_ACTIVE_STYLE] ?: "Metal"
    }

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

            val liked = prefs[KEY_LIKED_IDS]?.toMutableSet() ?: mutableSetOf()
            liked.remove(trackKey)
            prefs[KEY_LIKED_IDS] = liked

            prefs.remove(KEY_PENDING_DISLIKE)
        }
    }

    suspend fun fetchSuggestionsForStyle(context: Context, style: String): List<TrackSuggestion> =
        withContext(Dispatchers.IO) {
            val disliked = getDislikedIds(context)
            val liked = getLikedIds(context)
            val playlistId = DEFAULT_PLAYLISTS[style] ?: DEFAULT_PLAYLISTS["Metal"]!!
            val results = mutableListOf<TrackSuggestion>()

            try {
                val xml = URL("https://www.youtube.com/feeds/videos.xml?playlist_id=$playlistId").readText()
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
                        val key = "${rawTitle.lowercase()}|${author.lowercase()}"
                        if (!disliked.contains(vId) && !disliked.contains(key)) {
                            results.add(TrackSuggestion(vId, rawTitle, author, style))
                        }
                    }
                }
            } catch (_: Exception) {
                // Secours hors-ligne si pas de réseau
                results.addAll(getFallbackTracks(style))
            }

            // Priorise les morceaux aimés puis mélange pour varier les propositions
            val prioritized = results.sortedByDescending {
                liked.contains(it.videoId) || liked.contains("${it.title.lowercase()}|${it.artist.lowercase()}")
            }
            val finalSelection = prioritized.take(10).shuffled().take(4)
            cachedSuggestions = finalSelection
            finalSelection
        }

    suspend fun downloadBitmap(urlString: String): Bitmap? = withContext(Dispatchers.IO) {
        try {
            val stream = URL(urlString).openStream()
            BitmapFactory.decodeStream(stream)
        } catch (_: Exception) {
            null
        }
    }

    private fun getFallbackTracks(style: String): List<TrackSuggestion> = listOf(
        TrackSuggestion("E0ozmU9cJDg", "Master of Puppets", "Metallica", style),
        TrackSuggestion("fJ9rUzIMcZQ", "Bohemian Rhapsody", "Queen", style),
        TrackSuggestion("zqNTltOGh5c", "So What", "Miles Davis", style),
        TrackSuggestion("FGBhQbmPwH8", "One More Time", "Daft Punk", style)
    )
}
