package com.mochyy.mochymusic

import com.mochyy.mochymusic.module.CatalogTrack
import com.mochyy.mochymusic.module.TrackMatcher
import com.mochyy.mochymusic.module.TrackQuery
import com.mochyy.mochymusic.playback.audio.LocalAudioProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression: ytmusicapi karaoke row "Stephen Sanchez - Until I Found You" / "Sing King". */
class KaraokeCatalogueMatchTest {

    private val karaokeRow = TrackQuery(
        title = "Stephen Sanchez - Until I Found You",
        artists = listOf("Sing King"),
        durationMs = 177_000L,
    )
    private val original = CatalogTrack(
        id = "orig1",
        title = "Until I Found You",
        artist = "Stephen Sanchez",
        durationMs = 177_000L,
    )

    @Test
    fun karaokeRow_matchesOriginalRecording() {
        val ranked = TrackMatcher.ranked(karaokeRow, listOf(original))
        assertEquals("orig1", ranked.firstOrNull()?.track?.id)
    }

    @Test
    fun karaokeRow_searchQueriesUseRealArtistAndTitle() {
        val queries = TrackMatcher.searchQueries(karaokeRow)
        assertTrue(queries.any { it.equals("until i found you stephen sanchez", true) })
        assertTrue(queries.none { it.contains("sing king", true) })
    }

    @Test
    fun originalQuery_stillRejectsKaraokeCandidate() {
        val query = TrackQuery("Until I Found You", listOf("Stephen Sanchez"), durationMs = 177_000L)
        val karaoke = CatalogTrack("k1", "Until I Found You (Karaoke Version)", "Sing King", durationMs = 177_000L)
        assertTrue(TrackMatcher.ranked(query, listOf(karaoke)).isEmpty())
    }

    @Test
    fun localGate_acceptsKaraokeRowAgainstOriginalStream() {
        val score = LocalAudioProvider.scoreCandidate(
            targetTitle = LocalAudioProvider.normalizeToken(karaokeRow.title),
            targetArtists = listOf(LocalAudioProvider.normalizeToken("Sing King")),
            targetDurationSec = 177,
            candidateTitle = LocalAudioProvider.normalizeToken("Until I Found You"),
            candidateArtists = listOf(LocalAudioProvider.normalizeToken("Stephen Sanchez")),
            candidateDurationSec = 177,
            rawTargetTitle = karaokeRow.title,
            rawCandidateTitle = "Until I Found You",
        )
        assertTrue("expected >=75, got $score", score >= 75)
    }
}
