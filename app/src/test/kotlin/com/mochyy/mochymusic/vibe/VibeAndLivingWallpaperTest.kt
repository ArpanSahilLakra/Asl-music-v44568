package com.mochyy.mochymusic.vibe

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import com.mochyy.mochymusic.ui.player.LivingArtworkPalette
import com.mochyy.mochymusic.wallpaper.LivingWallpaperMode
import com.mochyy.mochymusic.wallpaper.LivingWallpaperRenderer
import com.mochyy.mochymusic.wallpaper.LivingWallpaperService
import com.mochyy.mochymusic.wallpaper.LivingWallpaperSettings
import com.mochyy.mochymusic.wallpaper.LivingWallpaperSettingsRepository
import com.mochyy.mochymusic.wallpaper.MusicVisualState
import com.mochyy.mochymusic.wallpaper.MusicVisualStateBus
import com.mochyy.mochymusic.wallpaper.WallpaperFollowSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VibeAndLivingWallpaperTest {

    @Before
    fun setUp() {
        MusicVisualStateBus.resetConsumersForTest()
        VibeVisualMapper.clearCustomRules()
    }

    @After
    fun tearDown() {
        MusicVisualStateBus.resetConsumersForTest()
        VibeVisualMapper.clearCustomRules()
    }

    @Test
    fun vibeProfileParser_parsesFencedJsonAndClampsOutOfRangeValues() {
        val raw = """
            ```json
            {
              "vibeName": "Rainy Neon Solitude",
              "primaryMood": "Melancholic",
              "secondaryMood": "Dreamy",
              "energyScore": 145,
              "emotionalIntensity": -12,
              "tempoPreference": "slow",
              "atmosphereTags": ["Rainy", "Late Night", "rainy", "Cinematic"],
              "genreFlexibility": "OPEN",
              "languagePreference": "Any",
              "searchQueries": ["melancholic dreamy late night", "sad ambient indie"]
            }
            ```
        """.trimIndent()

        val parsed = VibeProfileParser.parseJson(raw, fallbackSource = VibeAnalysisSource.BYOK_AI)
        assertNotNull(parsed)
        requireNotNull(parsed)
        assertEquals("Rainy Neon Solitude", parsed.vibeName)
        assertEquals("Melancholic", parsed.primaryMood)
        assertEquals(100, parsed.energyScore)
        assertEquals(0, parsed.emotionalIntensity)
        assertEquals(TempoPreference.SLOW, parsed.tempoPreference)
        assertEquals(GenreFlexibility.OPEN, parsed.genreFlexibility)
        // Duplicate "rainy" tag deduplicated case-insensitively
        assertEquals(3, parsed.atmosphereTags.size)
        assertEquals(VibeAnalysisSource.BYOK_AI, parsed.analysisSource)

        // Invalid JSON returns null safely
        assertNull(VibeProfileParser.parseJson("not json at all"))
        assertNull(VibeProfileParser.parseJson("""{"energyScore": 50}"""))
    }

    @Test
    fun deterministicFallback_reportsReducedConfidenceAndMissingSignalsHonest() {
        val sparseSeed = VibeSeedSong(
            id = "track_sparse",
            title = "Untitled 04",
            artist = "Unknown Indie",
        )
        val sparseProfile = VibeAnalysisEngine.buildDeterministicFallback(sparseSeed)
        assertEquals(VibeAnalysisSource.METADATA_FALLBACK, sparseProfile.analysisSource)
        assertEquals(VibeConfidence.LOW, sparseProfile.analysisConfidence)
        assertTrue(sparseProfile.missingSignals.contains("BPM"))
        assertTrue(sparseProfile.missingSignals.contains("Lyrics"))
        assertTrue(sparseProfile.analysedSignals.contains("Title"))
        assertTrue(sparseProfile.searchQueries.isNotEmpty())

        // With live PCM spectrum + lyrics + genre, confidence rises and energy reflects telemetry
        val richSeed = VibeSeedSong(
            id = "track_rich",
            title = "Rainy Heartbreak",
            artist = "Velvet Echo",
            genre = "Indie Soul",
            bpm = 72,
            lyricsExcerpt = "Standing in the rain remembering your soft voice at midnight",
            liveTelemetry = LiveAudioTelemetry(
                bassEnergy = 0.25f,
                midEnergy = 0.30f,
                trebleEnergy = 0.20f,
                estimatedDynamicIntensity = 0.26f,
                hasRealSpectrum = true,
            ),
        )
        val richProfile = VibeAnalysisEngine.buildDeterministicFallback(richSeed)
        assertEquals("Melancholic", richProfile.primaryMood)
        assertEquals(TempoPreference.SLOW, richProfile.tempoPreference)
        assertEquals(VibeConfidence.HIGH, richProfile.analysisConfidence)
        assertTrue(richProfile.analysedSignals.contains("Live PCM spectrum"))
        assertTrue(richProfile.analysedSignals.contains("Lyrical themes"))
        assertFalse(richProfile.missingSignals.contains("BPM"))
    }

    @Test
    fun recommendationRanking_respectsConfigurableWeightsAndPreventsDuplicates() {
        val profile = VibeProfile(
            vibeName = "Rainy Heartbreak",
            primaryMood = "Melancholic",
            secondaryMood = "Dreamy",
            energyScore = 30,
            emotionalIntensity = 85,
            tempoPreference = TempoPreference.SLOW,
            atmosphereTags = listOf("Rainy", "Late Night", "Bittersweet"),
            genreFlexibility = GenreFlexibility.OPEN,
            seedSongId = "seed_1",
            seedSongArtist = "Seed Artist",
        )

        val candidates = listOf(
            // Seed song must be excluded
            VibeCandidateTrack(
                songId = "seed_1",
                title = "Rainy Seed",
                artist = "Seed Artist",
                album = "Seed Album",
                moodKeywords = listOf("melancholic", "rainy", "dreamy"),
                estimatedEnergy = 30,
            ),
            // Exact mood & atmosphere match from different artist
            VibeCandidateTrack(
                songId = "c_mood_best",
                title = "Midnight Rain Melancholy",
                artist = "Luna Shade",
                album = "Blue Hours",
                moodKeywords = listOf("melancholic", "dreamy", "rainy", "late", "night"),
                estimatedEnergy = 32,
                estimatedTempo = TempoPreference.SLOW,
            ),
            // Duplicate song ID should never appear twice
            VibeCandidateTrack(
                songId = "c_mood_best",
                title = "Midnight Rain Melancholy (Dup)",
                artist = "Luna Shade",
                album = "Blue Hours",
                moodKeywords = listOf("melancholic", "rainy"),
                estimatedEnergy = 32,
            ),
            // High user history affinity track from favorite artist, weaker mood match
            VibeCandidateTrack(
                songId = "c_history_fav",
                title = "Bright Highway",
                artist = "Favorite Artist",
                album = "Sunburst",
                moodKeywords = listOf("bright", "highway"),
                estimatedEnergy = 78,
                estimatedTempo = TempoPreference.UPBEAT,
                isLiked = true,
                playCount = 25,
            ),
            // Three songs from same artist + same album to verify diversity caps
            VibeCandidateTrack(
                songId = "c_same_1",
                title = "Rainy Window 1",
                artist = "Repeat Artist",
                album = "Same Album",
                moodKeywords = listOf("melancholic", "rainy"),
                estimatedEnergy = 35,
            ),
            VibeCandidateTrack(
                songId = "c_same_2",
                title = "Rainy Window 2",
                artist = "Repeat Artist",
                album = "Same Album",
                moodKeywords = listOf("melancholic", "rainy"),
                estimatedEnergy = 35,
            ),
            VibeCandidateTrack(
                songId = "c_same_3",
                title = "Rainy Window 3",
                artist = "Repeat Artist",
                album = "Other Album",
                moodKeywords = listOf("melancholic", "rainy"),
                estimatedEnergy = 35,
            ),
            VibeCandidateTrack(
                songId = "c_same_4",
                title = "Rainy Window 4",
                artist = "Repeat Artist",
                album = "Third Album",
                moodKeywords = listOf("melancholic", "rainy"),
                estimatedEnergy = 35,
            ),
        )

        // Default weights prioritize emotional mood & atmosphere
        val defaultRanked = VibeRecommendationRepository.rankCandidates(
            profile = profile,
            candidates = candidates,
            weights = VibeRankingWeights.Default,
            excludeSongIds = setOf("already_seen_page_0"),
            preferredArtists = setOf("favorite artist"),
            limit = 10,
            maxPerArtist = 2,
            maxPerAlbum = 1,
        )

        val defaultIds = defaultRanked.map { it.songId }
        assertFalse("Seed song must be excluded", defaultIds.contains("seed_1"))
        assertEquals("Duplicate IDs must be prevented", defaultIds.size, defaultIds.distinct().size)
        assertEquals("c_mood_best", defaultIds.first())
        assertTrue(defaultRanked.first().matchExplanation.isNotBlank())

        // Diversity caps: max 1 from Same Album, max 2 from Repeat Artist
        val sameAlbumCount = defaultRanked.count { it.album == "Same Album" }
        val repeatArtistCount = defaultRanked.count { it.artist == "Repeat Artist" }
        assertTrue("Max 1 song per album enforced", sameAlbumCount <= 1)
        assertTrue("Max 2 songs per artist enforced", repeatArtistCount <= 2)

        // Heavy userListeningPreference weight shifts ranking toward Favorite Artist
        val historyHeavyWeights = VibeRankingWeights(
            moodSimilarity = 0.05f,
            energySimilarity = 0.05f,
            emotionalIntensity = 0.05f,
            tempoCompatibility = 0.05f,
            atmosphereSimilarity = 0.05f,
            genreCompatibility = 0.02f,
            languagePreference = 0.03f,
            userListeningPreference = 0.70f,
        )
        val historyRanked = VibeRecommendationRepository.rankCandidates(
            profile = profile,
            candidates = candidates,
            weights = historyHeavyWeights,
            preferredArtists = setOf("favorite artist"),
            limit = 10,
        )
        assertEquals("c_history_fav", historyRanked.first().songId)
    }

    @Test
    fun vibeVisualMapper_mapsMoodsCorrectlyAndSupportsCustomRules() {
        val melancholic = VibeVisualMapper.mapToVisualTheme(
            VibeProfile(
                vibeName = "Rainy Heartbreak",
                primaryMood = "Melancholic",
                secondaryMood = "Reflective",
                energyScore = 28,
                emotionalIntensity = 88,
                tempoPreference = TempoPreference.SLOW,
                atmosphereTags = listOf("Rainy", "Late Night"),
                genreFlexibility = GenreFlexibility.OPEN,
            ),
        )
        assertEquals(LivingWallpaperMode.DREAM, melancholic.recommendedMode)
        assertEquals(VibeParticleStyle.RAIN_DRIFT, melancholic.particleStyle)

        val energetic = VibeVisualMapper.mapToVisualTheme(
            VibeProfile(
                vibeName = "Neon Overdrive",
                primaryMood = "Energetic",
                secondaryMood = "Hype",
                energyScore = 92,
                emotionalIntensity = 80,
                tempoPreference = TempoPreference.HIGH_ENERGY,
                atmosphereTags = listOf("Neon", "Bass"),
                genreFlexibility = GenreFlexibility.OPEN,
            ),
        )
        assertEquals(LivingWallpaperMode.PULSE, energetic.recommendedMode)
        assertEquals(VibeParticleStyle.NEON_SPARKS, energetic.particleStyle)
        assertTrue(energetic.motionSpeed > melancholic.motionSpeed)

        val peaceful = VibeVisualMapper.mapToVisualTheme(
            VibeProfile(
                vibeName = "Morning Dew",
                primaryMood = "Peaceful",
                secondaryMood = "Calm",
                energyScore = 25,
                emotionalIntensity = 40,
                tempoPreference = TempoPreference.DOWNTEMPO,
                atmosphereTags = listOf("Serene", "Morning"),
                genreFlexibility = GenreFlexibility.OPEN,
            ),
        )
        assertEquals(LivingWallpaperMode.AMBIENT, peaceful.recommendedMode)

        // Custom extensible rule overrides default mapping when registered
        VibeVisualMapper.registerCustomRule(
            MoodVisualRule(
                keywords = setOf("cyberpunk"),
                label = "Cyberpunk Custom",
                mode = LivingWallpaperMode.COSMOS,
                primaryArgb = 0xFF00FFCC.toInt(),
                secondaryArgb = 0xFFFF00AA.toInt(),
                accentArgb = 0xFFFFFFFF.toInt(),
                backgroundArgb = 0xFF000000.toInt(),
                particleStyle = VibeParticleStyle.STARFIELD,
                baseMotionSpeed = 1.2f,
                baseBeatSensitivity = 1.1f,
            ),
        )
        val customMapped = VibeVisualMapper.mapToVisualTheme(
            VibeProfile(
                vibeName = "Cyberpunk Rain",
                primaryMood = "Cyberpunk",
                secondaryMood = "Futuristic",
                energyScore = 70,
                emotionalIntensity = 75,
                tempoPreference = TempoPreference.UPBEAT,
                atmosphereTags = listOf("Cyberpunk"),
                genreFlexibility = GenreFlexibility.OPEN,
            ),
        )
        assertEquals(LivingWallpaperMode.COSMOS, customMapped.recommendedMode)
        assertEquals(0xFF00FFCC.toInt(), customMapped.primaryColorArgb)
    }

    @Test
    fun livingWallpaperSettings_enforcesFpsBatterySaverAndReducedMotionCaps() {
        val sixtyFps = LivingWallpaperSettings(fpsLimit = 60, mode = LivingWallpaperMode.PULSE)
        assertEquals(60, sixtyFps.effectiveFps(systemPowerSaveMode = false))
        assertEquals(15, sixtyFps.effectiveFps(systemPowerSaveMode = true))

        val batterySaver = sixtyFps.copy(batterySaverMode = true)
        assertEquals(15, batterySaver.effectiveFps())
        assertTrue(batterySaver.effectiveParticleMultiplier() < sixtyFps.effectiveParticleMultiplier())
        assertTrue(batterySaver.effectiveSpeedMultiplier() < sixtyFps.effectiveSpeedMultiplier())

        val ambient = LivingWallpaperSettings(fpsLimit = 60, mode = LivingWallpaperMode.AMBIENT)
        assertEquals(24, ambient.effectiveFps())

        val reducedMotion = LivingWallpaperSettings(fpsLimit = 60, reducedMotion = true)
        assertEquals(15, reducedMotion.effectiveFps())
        assertTrue(reducedMotion.effectiveSpeedMultiplier() <= 0.45f)

        // SharedPreferences mirror roundtrip
        val context = RuntimeEnvironment.getApplication()
        val custom = LivingWallpaperSettings(
            enabled = true,
            mode = LivingWallpaperMode.COSMOS,
            followSource = WallpaperFollowSource.FIXED_THEME,
            fixedThemeId = "deep_cosmos",
            fpsLimit = 24,
            amoledBlackMode = true,
            batterySaverMode = true,
        )
        LivingWallpaperSettingsRepository.mirrorToPrefs(context, custom)
        val restored = LivingWallpaperSettingsRepository.readMirroredSync(context)
        assertEquals(LivingWallpaperMode.COSMOS, restored.mode)
        assertEquals(WallpaperFollowSource.FIXED_THEME, restored.followSource)
        assertEquals("deep_cosmos", restored.fixedThemeId)
        assertEquals(24, restored.fpsLimit)
        assertTrue(restored.batterySaverMode)
    }

    @Test
    fun musicVisualStateBus_tracksConsumersSwitchesTracksAndRoundtripsSnapshots() {
        val context = RuntimeEnvironment.getApplication()
        assertFalse(MusicVisualStateBus.hasActiveConsumers())

        assertEquals(1, MusicVisualStateBus.registerVisualConsumer())
        assertTrue(MusicVisualStateBus.hasActiveConsumers())
        assertEquals(0, MusicVisualStateBus.unregisterVisualConsumer())
        assertFalse(MusicVisualStateBus.hasActiveConsumers())
        // Extra unregister never goes negative
        assertEquals(0, MusicVisualStateBus.unregisterVisualConsumer())

        MusicVisualStateBus.publishPlaybackFrame(
            context = context,
            songId = "song_A",
            title = "Midnight Rain",
            artist = "Luna",
            album = "Afterglow",
            artworkUrl = "https://img.example/a.jpg",
            isPlaying = true,
            positionMs = 12_000L,
            durationMs = 210_000L,
            bassEnergy = 0.72f,
            midEnergy = 0.44f,
            trebleEnergy = 0.31f,
            beatImpulse = 0.65f,
            spectrumBins = List(16) { 0.4f },
            hasRealAudioSpectrum = true,
            palette = LivingArtworkPalette.Default,
        )
        assertEquals("song_A", MusicVisualStateBus.state.value.songId)
        assertTrue(MusicVisualStateBus.state.value.isPlaying)

        // Switch song
        MusicVisualStateBus.publishPlaybackFrame(
            context = context,
            songId = "song_B",
            title = "Neon Pulse",
            artist = "Synth Rider",
            album = "Hyperdrive",
            artworkUrl = "https://img.example/b.jpg",
            isPlaying = false,
            positionMs = 0L,
            durationMs = 195_000L,
            bassEnergy = 0f,
            midEnergy = 0f,
            trebleEnergy = 0f,
            beatImpulse = 0f,
            spectrumBins = emptyList(),
            hasRealAudioSpectrum = false,
            palette = LivingArtworkPalette.Default,
        )
        assertEquals("song_B", MusicVisualStateBus.state.value.songId)
        assertFalse(MusicVisualStateBus.state.value.isPlaying)

        val persisted = MusicVisualStateBus.readPersistedSnapshot(context)
        assertEquals("song_B", persisted.songId)
        assertEquals("Neon Pulse", persisted.title)

        // Broadcast decode roundtrip
        val intent = Intent(MusicVisualStateBus.ACTION_VISUAL_STATE_UPDATED)
            .putExtra("songId", "song_C")
            .putExtra("title", "Cosmos Drift")
            .putExtra("artist", "Nova")
            .putExtra("isPlaying", true)
            .putExtra("bassEnergy", 0.55f)
            .putExtra("hasRealAudioSpectrum", true)
        val decoded = MusicVisualStateBus.decodeBroadcastIntent(intent, persisted)
        assertEquals("song_C", decoded.songId)
        assertEquals("Cosmos Drift", decoded.title)
        assertTrue(decoded.isPlaying)
        assertEquals(0.55f, decoded.bassEnergy, 0.001f)
    }

    @Test
    fun livingWallpaperRenderer_rendersAllFiveModesPlayingAndIdleWithoutCrashing() {
        val renderer = LivingWallpaperRenderer(maxParticles = 64)
        val surfaceBitmap = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(surfaceBitmap)
        val artworkBitmap = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.MAGENTA)
        }

        val playingState = MusicVisualState(
            songId = "track_live",
            title = "Electric Horizon",
            artist = "Pulse",
            isPlaying = true,
            bassEnergy = 0.8f,
            midEnergy = 0.5f,
            trebleEnergy = 0.4f,
            beatImpulse = 0.7f,
            spectrumSummary = List(16) { idx -> (idx + 1) / 16f },
            hasRealAudioSpectrum = true,
        )

        val idleState = MusicVisualState.Idle

        for (mode in LivingWallpaperMode.entries) {
            val settings = LivingWallpaperSettings(
                enabled = true,
                mode = mode,
                amoledBlackMode = true,
                beatReaction = true,
                dynamicAlbumArtwork = true,
                particleIntensity = 0.85f,
            )
            // Render multiple frames playing + paused/no-spectrum
            repeat(3) {
                renderer.renderFrame(canvas, 360, 640, 0.033f, settings, playingState, artworkBitmap)
            }
            renderer.renderFrame(canvas, 360, 640, 0.033f, settings, idleState, null)
        }

        // Disabled mode should still draw cleanly without crashing
        renderer.renderFrame(
            canvas,
            360,
            640,
            0.033f,
            LivingWallpaperSettings(enabled = false),
            idleState,
            null,
        )
        artworkBitmap.recycle()
        surfaceBitmap.recycle()
    }

    @Test
    fun livingWallpaperService_buildsOfficialLiveWallpaperPreviewIntent() {
        val context = RuntimeEnvironment.getApplication()
        val intent = LivingWallpaperService.buildPreviewAndApplyIntent(context)
        assertTrue(
            intent.action == WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER ||
                intent.action == WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER,
        )
        if (intent.action == WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER) {
            @Suppress("DEPRECATION")
            val component = intent.getParcelableExtra<ComponentName>(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT)
            assertNotNull(component)
            assertEquals(LivingWallpaperService::class.java.name, component?.className)
        }
    }
}
