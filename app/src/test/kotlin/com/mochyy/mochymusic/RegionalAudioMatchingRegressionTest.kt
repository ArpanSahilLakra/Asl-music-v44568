package com.mochyy.mochymusic

import com.mochyy.mochymusic.module.CatalogTrack
import com.mochyy.mochymusic.module.HttpRequest
import com.mochyy.mochymusic.module.HttpResponse
import com.mochyy.mochymusic.module.ModuleHost
import com.mochyy.mochymusic.module.ModuleStorage
import com.mochyy.mochymusic.module.ResolveResult
import com.mochyy.mochymusic.module.TrackMatcher
import com.mochyy.mochymusic.module.TrackQuery
import com.mochyy.mochymusic.module.jiosaavn.JioSaavnModule
import com.mochyy.mochymusic.playback.audio.LocalAudioProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlin.io.encoding.Base64

class RegionalAudioMatchingRegressionTest {

    private class MemoryStorage : ModuleStorage {
        private val map = ConcurrentHashMap<String, String>()
        override fun get(key: String): String? = map[key]
        override fun set(key: String, value: String?) {
            if (value == null) map.remove(key) else map[key] = value
        }
    }

    private fun encryptSaavnUrl(url: String): String {
        val cipher = Cipher.getInstance("DES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec("38346591".toByteArray(), "DES"))
        return Base64.Mime.encode(cipher.doFinal(url.toByteArray()))
    }

    @Test
    fun spellingVariantAndRepeatedWords_generateQueriesAndMatch() {
        val query = TrackQuery(
            title = "KHOJO NA MOI GUIYA GUIYA RE",
            artists = listOf("MORNINGSTAR PRODUCTION"),
            durationMs = 246_000L,
        )

        val queries = TrackMatcher.searchQueries(query)
        assertTrue(
            "Expected collapsed repeated-word query in $queries",
            queries.any { it.equals("khojo na moi guiya re", ignoreCase = true) },
        )
        assertTrue(
            "Expected oi->oye spelling swap query in $queries",
            queries.any { it.equals("khojo na moye guiya re", ignoreCase = true) },
        )

        val candidates = listOf(
            CatalogTrack("v_moye", "Khojo Na Moye Guiya Re", "Yamuna Hansda, Tom Murmu", durationMs = 246_000L),
            CatalogTrack("v_khojoo", "Khojoo Na Moi Guiyan Re", "Yamuna Hansda", durationMs = 245_000L),
            CatalogTrack("v_unrelated", "Nagpuri DJ Nonstop", "DJ Rahul", durationMs = 246_000L),
        )
        val ranked = TrackMatcher.ranked(query, candidates)
        assertEquals(2, ranked.size)
        assertTrue(ranked.any { it.track.id == "v_moye" })
        assertTrue(ranked.any { it.track.id == "v_khojoo" })
        assertTrue(ranked.none { it.track.id == "v_unrelated" })
    }

    @Test
    fun jioSaavn_deepSearchRequests25Results_andFindsMatchPastTop10() = runBlocking {
        val requestedUrls = mutableListOf<String>()
        val validUrl = encryptSaavnUrl("https://aac.saavncdn.com/test/khojo_160.mp4")

        val resultsJson = buildString {
            append("""{"results":[""")
            for (i in 1..18) {
                if (i > 1) append(',')
                val title = if (i == 18) "Khojo Na Moye Guiya Re" else "Unrelated Regional Song $i"
                val artist = if (i == 18) "Yamuna Hansda, Tom Murmu" else "Other Singer $i"
                val duration = if (i == 18) "246" else "210"
                val id = if (i == 18) "saavn_deep_18" else "wrong_$i"
                append(
                    """{"id":"$id","title":"$title","more_info":{"encrypted_media_url":"$validUrl","duration":"$duration","320kbps":"true","artistMap":{"primary_artists":[{"name":"$artist"}]}}}"""
                )
            }
            append("]}")
        }

        val module = JioSaavnModule()
        module.attach(
            object : ModuleHost {
                override val storage: ModuleStorage = MemoryStorage()
                override val folder: File = Files.createTempDirectory("regional_audio_test").toFile()
                override fun log(message: String) = Unit
                override fun http(request: HttpRequest): HttpResponse {
                    requestedUrls.add(request.url)
                    return if (request.url.contains("search")) {
                        HttpResponse(200, resultsJson.toByteArray())
                    } else {
                        HttpResponse(200, byteArrayOf(0, 0))
                    }
                }
            }
        )

        val result = module.resolve(
            TrackQuery(
                title = "KHOJO NA MOI GUIYA GUIYA RE",
                artists = listOf("MORNINGSTAR PRODUCTION"),
                durationMs = 338_000L, // 5:38 music video vs 4:06 audio
            ),
            picks = mapOf(JioSaavnModule.ChoiceQuality to JioSaavnModule.Option160),
        )

        assertTrue(
            "Expected JioSaavn search URL to request n=25, got $requestedUrls",
            requestedUrls.any { it.contains("n=25") },
        )
        assertTrue("Expected deep match at index 18, got $result", result is ResolveResult.Found)
        val found = result as ResolveResult.Found
        assertEquals("saavn_deep_18", found.stream.matched.id)
    }

    @Test
    fun durationGate_relaxesOnlyForChannelArtistWithStrongTitle() {
        // 4:06 audio (246s) vs 5:38 video (338s) -> 92s diff
        val channelQuery = TrackQuery(
            title = "KHOJO NA MOI GUIYA GUIYA RE",
            artists = listOf("MORNINGSTAR PRODUCTION"),
            durationMs = 338_000L,
        )
        val audioCandidate = CatalogTrack(
            id = "audio_4_06",
            title = "Khojo Na Moi Guiya Re",
            artist = "Yamuna Hansda, Tom Murmu",
            durationMs = 246_000L,
        )
        assertNotNull(
            "Strong title + production channel should allow MV/audio duration gap (92s)",
            TrackMatcher.best(channelQuery, listOf(audioCandidate)),
        )

        // Same channel artist, weak/partial title (<0.90) with 92s diff -> MUST be rejected
        val weakTitleCandidate = CatalogTrack(
            id = "weak_title",
            title = "Khojo Na Guiya",
            artist = "Yamuna Hansda",
            durationMs = 246_000L,
        )
        assertTrue(
            "Weak title (<0.90) must stay rejected on 92s duration gap",
            TrackMatcher.ranked(channelQuery, listOf(weakTitleCandidate)).isEmpty(),
        )

        // Channel artist, exact title, absurdly wrong duration (>120s) -> MUST be rejected
        val jukeboxCandidate = CatalogTrack(
            id = "jukebox_long",
            title = "Khojo Na Moi Guiya Re",
            artist = "Yamuna Hansda",
            durationMs = 600_000L,
        )
        assertTrue(
            "Duration diff > 120s must stay rejected even for channel artists",
            TrackMatcher.ranked(channelQuery, listOf(jukeboxCandidate)).isEmpty(),
        )

        // Normal artist track with exact title and 92s diff -> MUST stay strictly rejected
        val normalArtistQuery = TrackQuery(
            title = "Khojo Na Moi Guiya Re",
            artists = listOf("Yamuna Hansda"),
            durationMs = 338_000L,
        )
        assertTrue(
            "Normal artist tracks must NOT relax the 12s duration limit",
            TrackMatcher.ranked(normalArtistQuery, listOf(audioCandidate)).isEmpty(),
        )

        // LocalAudioProvider honors the exact same rule
        val localChannelScore = LocalAudioProvider.scoreCandidate(
            targetTitle = LocalAudioProvider.normalizeToken(channelQuery.title),
            targetArtists = listOf(LocalAudioProvider.normalizeToken("MORNINGSTAR PRODUCTION")),
            targetDurationSec = 338,
            candidateTitle = LocalAudioProvider.normalizeToken("Khojo Na Moi Guiya Re"),
            candidateArtists = listOf(LocalAudioProvider.normalizeToken("Yamuna Hansda")),
            candidateDurationSec = 246,
            rawTargetTitle = channelQuery.title,
            rawCandidateTitle = "Khojo Na Moi Guiya Re",
        )
        assertTrue("LocalAudioProvider should accept strong channel MV match, got $localChannelScore", localChannelScore >= 75)

        val localNormalScore = LocalAudioProvider.scoreCandidate(
            targetTitle = LocalAudioProvider.normalizeToken(normalArtistQuery.title),
            targetArtists = listOf(LocalAudioProvider.normalizeToken("Yamuna Hansda")),
            targetDurationSec = 338,
            candidateTitle = LocalAudioProvider.normalizeToken("Khojo Na Moi Guiya Re"),
            candidateArtists = listOf(LocalAudioProvider.normalizeToken("Yamuna Hansda")),
            candidateDurationSec = 246,
            rawTargetTitle = normalArtistQuery.title,
            rawCandidateTitle = "Khojo Na Moi Guiya Re",
        )
        assertEquals("LocalAudioProvider must keep strict 12s gate for normal artists", 0, localNormalScore)
    }

    @Test
    fun wrongVersions_alwaysRejectedEvenWithRelaxedDuration_andKaraokeRulePreserved() {
        val channelQuery = TrackQuery(
            title = "KHOJO NA MOI GUIYA GUIYA RE",
            artists = listOf("MORNINGSTAR PRODUCTION"),
            durationMs = 338_000L,
        )
        val wrongVersions = listOf(
            CatalogTrack("remix", "Khojo Na Moi Guiya Re (DJ Remix)", "Yamuna Hansda", durationMs = 246_000L),
            CatalogTrack("live", "Khojo Na Moi Guiya Re (Live)", "Yamuna Hansda", durationMs = 246_000L),
            CatalogTrack("inst", "Khojo Na Moi Guiya Re (Instrumental)", "Yamuna Hansda", durationMs = 246_000L),
            CatalogTrack("karaoke", "Khojo Na Moi Guiya Re (Karaoke)", "Sing King", durationMs = 246_000L),
            CatalogTrack("cover", "Khojo Na Moi Guiya Re (Cover)", "Other Singer", durationMs = 246_000L),
        )
        assertTrue(
            "Wrong versions must always be rejected",
            TrackMatcher.ranked(channelQuery, wrongVersions).isEmpty(),
        )

        // Original query rejects karaoke/cover; karaoke row still falls back to original
        val originalQuery = TrackQuery("Until I Found You", listOf("Stephen Sanchez"), durationMs = 177_000L)
        val karaokeCand = CatalogTrack("k1", "Until I Found You (Karaoke Version)", "Sing King", durationMs = 177_000L)
        val originalCand = CatalogTrack("o1", "Until I Found You", "Stephen Sanchez", durationMs = 177_000L)
        assertTrue(TrackMatcher.ranked(originalQuery, listOf(karaokeCand)).isEmpty())

        val karaokeQuery = TrackQuery("Stephen Sanchez - Until I Found You (Karaoke)", listOf("Sing King"), durationMs = 177_000L)
        assertEquals("o1", TrackMatcher.best(karaokeQuery, listOf(originalCand))?.track?.id)
    }
}
