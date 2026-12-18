package com.ytm.cmdwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class TrackUtilsTest {

    @Test
    fun cleanTrackQuery_addsSpaceBetweenArtistAndTitle() {
        assertEquals(
            "Metallica Master of Puppets",
            TrackUtils.cleanTrackQuery("Master of Puppets (Remastered)", "Metallica")
        )
    }

    @Test
    fun cleanTrackQuery_keepsArtistForHyphenatedTitle() {
        assertEquals(
            "The Offspring Self-Esteem",
            TrackUtils.cleanTrackQuery("Self-Esteem", "The Offspring")
        )
    }

    @Test
    fun cleanTrackQuery_removesNoiseAndTopicSuffix() {
        assertEquals(
            "Indila Dernière Danse",
            TrackUtils.cleanTrackQuery("Dernière Danse (Clip Officiel)", "Indila - Topic")
        )
    }

    @Test
    fun normalizeTrackKey_matchesYtmAndRssFormats() {
        val fromYtm = TrackUtils.normalizeTrackKey("Sweet Child O' Mine", "Guns N' Roses")
        val fromRss = TrackUtils.normalizeTrackKey(
            "Guns N' Roses - Sweet Child O' Mine (Official Music Video)",
            "GunsNRosesVEVO"
        )
        assertEquals(fromYtm, fromRss)
    }

    @Test
    fun normalizeTrackKey_stripsFrenchAccents() {
        assertEquals(
            "charles aznavour la boheme",
            TrackUtils.normalizeTrackKey("La Bohème", "Charles Aznavour")
        )
    }

    @Test
    fun splitArtistAndTitle_splitsOnlyOnSpacedDash() {
        assertEquals(
            "Guns N' Roses" to "Sweet Child O' Mine",
            TrackUtils.splitArtistAndTitle("Guns N' Roses - Sweet Child O' Mine")
        )
        assertNull(TrackUtils.splitArtistAndTitle("Self-Esteem"))
    }

    @Test
    fun isValidRssTitle_rejectsDeletedAndPrivateEntries() {
        assertFalse(TrackUtils.isValidRssTitle("Deleted video"))
        assertFalse(TrackUtils.isValidRssTitle("[Private video]"))
        assertFalse(TrackUtils.isValidRssTitle("   "))
        assertTrue(TrackUtils.isValidRssTitle("Take Five"))
    }

    @Test
    fun selectSuggestions_filtersDislikesAndExcludesCurrentlyDisplayed() {
        val pool = (1..6).map { i ->
            TrackSuggestion("id$i", "Track $i", "Artist $i", "Metal")
        }
        val disliked = setOf(TrackUtils.normalizeTrackKey("Track 1", "Artist 1"))
        val excluded = setOf("id2", "id3")

        val picked = TrackUtils.selectSuggestions(
            pool = pool,
            likedKeys = emptySet(),
            dislikedKeys = disliked,
            excludeVideoIds = excluded,
            count = 3,
            randomSeed = Random(42L)
        )
        val pickedIds = picked.map { it.videoId }.toSet()
        assertEquals(3, picked.size)
        assertFalse("id1" in pickedIds)
        assertTrue(pickedIds.containsAll(setOf("id4", "id5", "id6")))
    }
}
