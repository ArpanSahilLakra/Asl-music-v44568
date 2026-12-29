package com.mochyy.mochymusic.ui.screens.recap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YearRecapShareDataTest {

    private fun emptyStats(year: Int = 2026) = ListeningStats(
        range = StatsRange(StatsRange.Kind.Year, year),
        totalMs = 0L,
        plays = 0,
        songCount = 0,
        artistCount = 0,
        albumCount = 0,
        topSongs = emptyList(),
        topArtists = emptyList(),
        weekdayMs = List(7) { 0L },
        hourMs = List(24) { 0L },
        bucketMs = List(12) { 0L },
    )

    private fun sampleSongs() = listOf(
        RecapSong("s1", "First Song", "Artist A", "https://art/a.jpg", "https://art/1.jpg", 1_800_000L, 12),
        RecapSong("s2", "Second Song", "Artist B", null, null, 1_200_000L, 9),
        RecapSong("s3", "Third Song", "Artist C", "https://art/c.jpg", "https://art/3.jpg", 900_000L, 7),
        RecapSong("s4", "Fourth Song", "Artist D", "https://art/d.jpg", "https://art/4.jpg", 600_000L, 5),
    )

    private fun sampleStats(
        hourPeak: Int = 23,
        topArtistMs: Long = 1_500_000L,
        totalMs: Long = 4_500_000L, // 1h 15m
        artistCount: Int = 6,
        songCount: Int = 18,
        plays: Int = 33,
    ): ListeningStats {
        val hours = MutableList(24) { 0L }
        hours[hourPeak] = totalMs
        val artists = listOf(
            RecapArtist("a1", "Artist A", "https://art/a.jpg", topArtistMs, 15, sampleSongs().first()),
            RecapArtist("a2", "Artist B", null, totalMs - topArtistMs, 18, sampleSongs()[1]),
        )
        return ListeningStats(
            range = StatsRange(StatsRange.Kind.Year, 2026),
            totalMs = totalMs,
            plays = plays,
            songCount = songCount,
            artistCount = artistCount,
            albumCount = 5,
            topSongs = sampleSongs(),
            topArtists = artists,
            weekdayMs = List(7) { totalMs / 7L },
            hourMs = hours,
            bucketMs = List(12) { totalMs / 12L },
        )
    }

    @Test
    fun emptyStats_mapsToFriendlyHinglishEmptyState() {
        val result = mapListeningStatsToShareData(emptyStats())
        assertTrue(result is YearRecapShareState.Empty)
        assertEquals(
            "Abhi stats ban rahe hain, kuch gaane suno pehle!",
            (result as YearRecapShareState.Empty).message,
        )
    }

    @Test
    fun normalStats_mapsTop3SongsTopArtistAndTotalsCorrectly() {
        val result = mapListeningStatsToShareData(
            stats = sampleStats(totalMs = 4_500_000L, songCount = 18, plays = 33),
            mostPlayedPlaylist = "Late Night Mix",
        )
        assertTrue(result is YearRecapShareState.Ready)
        val data = (result as YearRecapShareState.Ready).data

        assertEquals(2026, data.year)
        assertEquals("Mera ASL Beats Year", data.heading)
        assertEquals("1h 15m", data.formattedListeningTime)
        assertEquals(18, data.totalSongsPlayed)
        assertEquals(33, data.totalPlays)
        assertEquals("Artist A", data.topArtistName)
        assertEquals("Late Night Mix", data.mostPlayedPlaylist)
        assertEquals("arpansahillakra.github.io", data.footerDomain)

        assertEquals(3, data.topSongs.size)
        assertEquals(listOf("First Song", "Second Song", "Third Song"), data.topSongs.map { it.title })
        assertEquals(listOf(1, 2, 3), data.topSongs.map { it.rank })
        // Missing artwork is preserved as null so renderer draws a placeholder safely.
        assertNull(data.topSongs[1].thumbnailUrl)
    }

    @Test
    fun personalizedVideoPlan_variesOrderBetweenNightOwlAndSuperfan() {
        val nightState = mapListeningStatsToShareData(
            sampleStats(hourPeak = 23, topArtistMs = 900_000L, totalMs = 4_500_000L),
            mostPlayedPlaylist = "Midnight Drive",
        ) as YearRecapShareState.Ready
        val superfanState = mapListeningStatsToShareData(
            sampleStats(hourPeak = 18, topArtistMs = 3_600_000L, totalMs = 4_500_000L, artistCount = 4),
            mostPlayedPlaylist = null,
        ) as YearRecapShareState.Ready

        val nightPlan = buildPersonalizedVideoPlan(nightState.data)
        val superfanPlan = buildPersonalizedVideoPlan(superfanState.data)

        assertEquals(RecapListenerArchetype.NIGHT_OWL, nightPlan.archetype)
        assertEquals(RecapListenerArchetype.SUPERFAN, superfanPlan.archetype)
        assertNotEquals(
            nightPlan.scenes.map { it.type },
            superfanPlan.scenes.map { it.type },
        )
        assertEquals(RecapVideoSceneType.TIME_OF_DAY, nightPlan.scenes[1].type)
        assertEquals(RecapVideoSceneType.TOP_ARTIST, superfanPlan.scenes[1].type)
        assertTrue(nightPlan.scenes.any { it.type == RecapVideoSceneType.PLAYLIST_SPOTLIGHT })
        assertTrue(superfanPlan.scenes.none { it.type == RecapVideoSceneType.PLAYLIST_SPOTLIGHT })
        assertTrue(nightPlan.totalDurationMs in 15_000L..30_000L)
        assertTrue(superfanPlan.totalDurationMs in 15_000L..30_000L)
    }

    @Test
    fun formatYearListeningTime_handlesZeroAndMinutesCorrectly() {
        assertEquals("0h 00m", formatYearListeningTime(0L))
        assertEquals("0h 42m", formatYearListeningTime(42L * 60_000L))
        assertEquals("12h 05m", formatYearListeningTime((12L * 60L + 5L) * 60_000L))
    }

    @Test
    fun morningRiserWithNoPlaylist_staysWithin15To30Seconds() {
        val morning = mapListeningStatsToShareData(
            sampleStats(hourPeak = 8, topArtistMs = 900_000L, totalMs = 4_500_000L),
        ) as YearRecapShareState.Ready
        val plan = buildPersonalizedVideoPlan(morning.data)
        assertEquals(RecapListenerArchetype.MORNING_RISER, plan.archetype)
        assertTrue("Expected 15-30s, got ${plan.totalDurationMs}ms", plan.totalDurationMs in 15_000L..30_000L)
    }
}
