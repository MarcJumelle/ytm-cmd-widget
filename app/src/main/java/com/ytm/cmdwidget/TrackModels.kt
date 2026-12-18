package com.ytm.cmdwidget

import java.text.Normalizer
import java.util.Locale

data class TrackSuggestion(
    val videoId: String,
    val title: String,
    val artist: String,
    val style: String,
    // mqdefault (16:9) évite les bandes noires intégrées de hqdefault (4:3)
    val fallbackThumb: String = "https://i.ytimg.com/vi/$videoId/mqdefault.jpg"
)

data class PendingDislike(
    val key: String,
    val title: String,
    val videoId: String?
)

object TrackConstants {
    const val YTM_PACKAGE = "com.google.android.apps.youtube.music"
    const val DEFAULT_TITLE = "En attente de lecture..."
    const val DEFAULT_ARTIST = "Ouvre YouTube Music"
    const val UNKNOWN_ARTIST = "YouTube Music"
    const val DEFAULT_AMBIENT_COLOR = 0xFF141414.toInt()
    const val COVER_SIZE_PX = 160
    const val SLOTS_COUNT = 4

    private val PLAYLIST_IDS: Map<String, String> = mapOf(
        "metal" to "PLhQCJTkrHOwSX8LUnIMgaTq3chP1tiTut",
        "rock" to "PL3485902CC4FB6C67",
        "rock classique" to "PL3485902CC4FB6C67",
        "jazz" to "PL8F6B0753B2BB128D",
        "electro" to "PLw-VjHDlEOgs658kAHR_LAaILBXb-s6Q5",
        "fr" to "PL4fGSI1pDJn50iCQRBwXXUyGjYrMH5Pg1",
        "variété française" to "PL4fGSI1pDJn50iCQRBwXXUyGjYrMH5Pg1"
    )

    val STYLES: List<StyleConfig> = WidgetConfigStore.DEFAULT_STYLES

    val DEFAULT_STYLE: String = STYLES.first().id

    fun playlistIdFor(style: String): String {
        val key = style.trim().lowercase(Locale.ROOT)
        return PLAYLIST_IDS[key] ?: PLAYLIST_IDS.getValue("metal")
    }

    fun fallbackTracksFor(style: String): List<TrackSuggestion> =
        when (style.trim().lowercase(Locale.ROOT)) {
            "metal" -> listOf(
                TrackSuggestion("E0ozmU9cJDg", "Master of Puppets", "Metallica", style),
                TrackSuggestion("xnKhsTXoKCI", "Painkiller", "Judas Priest", style),
                TrackSuggestion("delg2p7_f3w", "Fear of the Dark", "Iron Maiden", style),
                TrackSuggestion("CSvFpBOe8eY", "Chop Suey!", "System Of A Down", style)
            )
            "rock", "rock classique" -> listOf(
                TrackSuggestion("fJ9rUzIMcZQ", "Bohemian Rhapsody", "Queen", style),
                TrackSuggestion("QkF3oxziUI4", "Stairway to Heaven", "Led Zeppelin", style),
                TrackSuggestion("1w7OgIMMRc4", "Sweet Child O' Mine", "Guns N' Roses", style),
                TrackSuggestion("u9Dg-g7t2l4", "Wish You Were Here", "Pink Floyd", style)
            )
            "jazz" -> listOf(
                TrackSuggestion("zqNTltOGh5c", "So What", "Miles Davis", style),
                TrackSuggestion("vmDDOFXSgAs", "Take Five", "Dave Brubeck", style),
                TrackSuggestion("30FTr6G53VU", "Giant Steps", "John Coltrane", style),
                TrackSuggestion("c5QfXjsoudU", "Autumn Leaves", "Chet Baker", style)
            )
            "electro" -> listOf(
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

object TrackUtils {
    private val BRACKETED_REGEX = Regex("\\(.*?\\)|\\[.*?\\]")
    private val NOISE_REGEX = Regex(
        "\\b(official\\s+music\\s+video|official\\s+video|official\\s+audio|clip\\s+officiel|lyric\\s+video|lyrics|remastered(?:\\s+\\d{4})?|hd|4k)\\b",
        RegexOption.IGNORE_CASE
    )
    private val ARTIST_NOISE_REGEX = Regex("(-\\s*topic|vevo)$", RegexOption.IGNORE_CASE)
    private val COMBINING_MARKS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val NON_ALNUM_REGEX = Regex("[^a-z0-9]+")
    private val MULTI_SPACE_REGEX = Regex("\\s+")

    fun cleanTrackQuery(rawTitle: String, rawArtist: String): String {
        val cleanTitle = rawTitle
            .replace(BRACKETED_REGEX, " ")
            .replace(NOISE_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        val cleanArtist = rawArtist
            .replace(ARTIST_NOISE_REGEX, "")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()

        // Ne supprime l'artiste que si le titre contient un vrai séparateur " - "
        return when {
            cleanTitle.contains(" - ") -> cleanTitle
            cleanArtist.isBlank() || cleanArtist.equals(TrackConstants.UNKNOWN_ARTIST, ignoreCase = true) -> cleanTitle
            else -> "$cleanArtist $cleanTitle".trim()
        }
    }

    fun normalizeTrackKey(rawTitle: String, rawArtist: String): String {
        val query = cleanTrackQuery(rawTitle, rawArtist)
        val noAccents = Normalizer.normalize(query, Normalizer.Form.NFD)
            .replace(COMBINING_MARKS_REGEX, "")
        return noAccents
            .lowercase(Locale.ROOT)
            .replace(NON_ALNUM_REGEX, " ")
            .trim()
    }

    fun splitArtistAndTitle(rawTitle: String): Pair<String, String>? {
        val parts = rawTitle.split(" - ", limit = 2)
        if (parts.size != 2) return null
        val artist = parts[0].trim()
        val title = parts[1].trim()
        if (artist.isBlank() || title.isBlank()) return null
        return artist to title
    }

    fun isValidRssTitle(title: String): Boolean {
        val normalized = title.trim().lowercase(Locale.ROOT)
        if (normalized.isBlank()) return false
        return normalized !in setOf(
            "deleted video",
            "private video",
            "[deleted video]",
            "[private video]"
        )
    }

    fun selectSuggestions(
        pool: List<TrackSuggestion>,
        likedKeys: Set<String>,
        dislikedKeys: Set<String>,
        excludeVideoIds: Set<String> = emptySet(),
        count: Int = TrackConstants.SLOTS_COUNT,
        randomSeed: java.util.Random? = null
    ): List<TrackSuggestion> {
        val allowed = pool.filter { track ->
            val key = normalizeTrackKey(track.title, track.artist)
            track.videoId !in dislikedKeys && key !in dislikedKeys
        }
        if (allowed.isEmpty()) return emptyList()

        val fresh = if (excludeVideoIds.isNotEmpty()) {
            val notShown = allowed.filterNot { it.videoId in excludeVideoIds }
            if (notShown.size >= count) notShown else (notShown + allowed.filter { it.videoId in excludeVideoIds })
        } else {
            allowed
        }

        val prioritized = fresh.sortedByDescending { track ->
            val key = normalizeTrackKey(track.title, track.artist)
            track.videoId in likedKeys || key in likedKeys
        }
        val candidates = prioritized.take(12).toMutableList()
        if (randomSeed != null) {
            candidates.shuffle(randomSeed)
        } else {
            candidates.shuffle()
        }
        return candidates.take(count)
    }
}
