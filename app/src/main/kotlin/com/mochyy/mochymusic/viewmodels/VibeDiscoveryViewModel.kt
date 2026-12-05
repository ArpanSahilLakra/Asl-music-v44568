package com.mochyy.mochymusic.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mochyy.mochymusic.db.MusicDatabase
import com.mochyy.mochymusic.vibe.GenreFlexibility
import com.mochyy.mochymusic.vibe.VibeAnalysisEngine
import com.mochyy.mochymusic.vibe.VibeDiscoveryCategories
import com.mochyy.mochymusic.vibe.VibeDiscoveryCategory
import com.mochyy.mochymusic.vibe.VibeProfile
import com.mochyy.mochymusic.vibe.VibeRankingWeights
import com.mochyy.mochymusic.vibe.VibeRecommendation
import com.mochyy.mochymusic.vibe.VibeRecommendationRepository
import com.mochyy.mochymusic.vibe.VibeSeedSong
import com.mochyy.mochymusic.wallpaper.LivingWallpaperSettingsRepository
import com.mochyy.mochymusic.wallpaper.MusicVisualStateBus
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class VibeDiscoveryUiState(
    val seedSong: VibeSeedSong? = null,
    val profile: VibeProfile? = null,
    val recommendations: List<VibeRecommendation> = emptyList(),
    val selectedCategoryId: String? = null,
    val rankingWeights: VibeRankingWeights = VibeRankingWeights.Default,
    val isAnalyzing: Boolean = false,
    val isLoadingTracks: Boolean = false,
    val isLoadingMore: Boolean = false,
    val hasMore: Boolean = false,
    val currentPage: Int = 0,
    val usedOnlineCatalogue: Boolean = false,
    val fallbackNotice: String? = null,
    val catalogueWarning: String? = null,
    val errorMessage: String? = null,
    val actionFeedback: String? = null,
    val isSavingPlaylist: Boolean = false,
    val lastSavedPlaylistId: String? = null,
)

@HiltViewModel
class VibeDiscoveryViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: MusicDatabase,
    private val analysisEngine: VibeAnalysisEngine,
    private val recommendationRepository: VibeRecommendationRepository,
    private val wallpaperSettingsRepository: LivingWallpaperSettingsRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(VibeDiscoveryUiState())
    val uiState: StateFlow<VibeDiscoveryUiState> = _uiState.asStateFlow()

    val savedVibes: StateFlow<List<VibeProfile>> = recommendationRepository.savedVibes
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private var activeDiscoveryJob: Job? = null
    private var lastInitializedSeedKey: String? = null

    fun initializeFromRoute(
        songId: String?,
        title: String?,
        artist: String?,
        album: String?,
        thumbnailUrl: String?,
        fallbackNowPlaying: VibeSeedSong?,
    ) {
        val candidateSeed = when {
            !songId.isNullOrBlank() && !title.isNullOrBlank() -> VibeSeedSong(
                id = songId,
                title = title,
                artist = artist.orEmpty().ifBlank { "Unknown Artist" },
                album = album?.takeIf { it.isNotBlank() },
                thumbnailUrl = thumbnailUrl?.takeIf { it.isNotBlank() },
            )
            fallbackNowPlaying != null -> fallbackNowPlaying
            else -> null
        }

        val key = candidateSeed?.let { "${it.id}|${it.title}|${it.artist}" } ?: "default_category"
        if (key == lastInitializedSeedKey && _uiState.value.profile != null) return
        lastInitializedSeedKey = key

        if (candidateSeed != null) {
            analyzeSeedSong(candidateSeed)
        } else if (_uiState.value.profile == null) {
            selectCategory(VibeDiscoveryCategories.All.first())
        }
    }

    fun analyzeSeedSong(seed: VibeSeedSong) {
        activeDiscoveryJob?.cancel()
        activeDiscoveryJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    seedSong = seed,
                    selectedCategoryId = null,
                    isAnalyzing = true,
                    isLoadingTracks = false,
                    errorMessage = null,
                    fallbackNotice = null,
                    catalogueWarning = null,
                    recommendations = emptyList(),
                    currentPage = 0,
                    hasMore = false,
                )
            }
            try {
                val enriched = analysisEngine.enrichSeedSong(seed)
                val result = analysisEngine.analyzeSong(
                    rawSeed = enriched,
                    languagePreference = _uiState.value.profile?.languagePreference ?: "Any",
                    genreFlexibility = _uiState.value.profile?.genreFlexibility ?: GenreFlexibility.OPEN,
                )
                _uiState.update {
                    it.copy(
                        seedSong = enriched,
                        profile = result.profile,
                        isAnalyzing = false,
                        fallbackNotice = result.fallbackReason,
                    )
                }
                loadRecommendationsForProfile(result.profile, page = 0, append = false)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isAnalyzing = false,
                        isLoadingTracks = false,
                        errorMessage = e.message ?: "Unable to analyze this song's vibe right now.",
                    )
                }
            }
        }
    }

    fun analyzeSongById(songId: String) {
        viewModelScope.launch {
            val dbSong = runCatching { database.song(songId).firstOrNull() }.getOrNull()
            if (dbSong != null) {
                analyzeSeedSong(
                    VibeSeedSong(
                        id = dbSong.id,
                        title = dbSong.song.title,
                        artist = dbSong.artists.joinToString(", ") { it.name }.ifBlank { "Unknown Artist" },
                        album = dbSong.album?.title,
                        durationSec = dbSong.song.duration,
                        thumbnailUrl = dbSong.song.thumbnailUrl,
                        isLocal = dbSong.song.isLocal,
                    ),
                )
            }
        }
    }

    fun selectCategory(category: VibeDiscoveryCategory) {
        activeDiscoveryJob?.cancel()
        val profile = category.toProfile()
        activeDiscoveryJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    seedSong = null,
                    selectedCategoryId = category.id,
                    profile = profile,
                    isAnalyzing = false,
                    isLoadingTracks = true,
                    errorMessage = null,
                    fallbackNotice = null,
                    catalogueWarning = null,
                    recommendations = emptyList(),
                    currentPage = 0,
                    hasMore = false,
                )
            }
            loadRecommendationsForProfile(profile, page = 0, append = false)
        }
    }

    fun updateProfile(edited: VibeProfile) {
        val clean = edited.validated()
        activeDiscoveryJob?.cancel()
        activeDiscoveryJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    profile = clean,
                    selectedCategoryId = null,
                    errorMessage = null,
                    currentPage = 0,
                    recommendations = emptyList(),
                )
            }
            loadRecommendationsForProfile(clean, page = 0, append = false)
        }
    }

    fun updateRankingWeights(weights: VibeRankingWeights) {
        val profile = _uiState.value.profile ?: return
        _uiState.update { it.copy(rankingWeights = weights) }
        activeDiscoveryJob?.cancel()
        activeDiscoveryJob = viewModelScope.launch {
            loadRecommendationsForProfile(profile, page = 0, append = false)
        }
    }

    fun refreshRecommendations() {
        val profile = _uiState.value.profile ?: return
        val nextSeedPage = (_uiState.value.currentPage + 1) % 3
        activeDiscoveryJob?.cancel()
        activeDiscoveryJob = viewModelScope.launch {
            loadRecommendationsForProfile(profile, page = nextSeedPage, append = false)
        }
    }

    fun discoverMore() {
        val state = _uiState.value
        val profile = state.profile ?: return
        if (state.isLoadingMore || state.isLoadingTracks || !state.hasMore) return

        viewModelScope.launch {
            loadRecommendationsForProfile(
                profile = profile,
                page = state.currentPage + 1,
                append = true,
            )
        }
    }

    fun saveCurrentVibe() {
        val profile = _uiState.value.profile ?: return
        viewModelScope.launch {
            runCatching {
                recommendationRepository.saveVibeProfile(profile)
            }.onSuccess {
                _uiState.update { it.copy(actionFeedback = "Saved \"${profile.vibeName}\" to your Vibes") }
            }.onFailure { err ->
                _uiState.update { it.copy(actionFeedback = err.message ?: "Failed to save vibe") }
            }
        }
    }

    fun deleteSavedVibe(profileId: String) {
        viewModelScope.launch {
            recommendationRepository.deleteSavedVibe(profileId)
        }
    }

    fun loadSavedVibe(profile: VibeProfile) {
        activeDiscoveryJob?.cancel()
        activeDiscoveryJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    seedSong = null,
                    selectedCategoryId = null,
                    profile = profile,
                    fallbackNotice = null,
                    errorMessage = null,
                    recommendations = emptyList(),
                    currentPage = 0,
                )
            }
            loadRecommendationsForProfile(profile, page = 0, append = false)
        }
    }

    fun generatePlaylist() {
        val state = _uiState.value
        val profile = state.profile ?: return
        if (state.recommendations.isEmpty() || state.isSavingPlaylist) return

        viewModelScope.launch {
            _uiState.update { it.copy(isSavingPlaylist = true) }
            runCatching {
                recommendationRepository.saveVibePlaylist(profile, state.recommendations)
            }.onSuccess { playlistId ->
                _uiState.update {
                    it.copy(
                        isSavingPlaylist = false,
                        lastSavedPlaylistId = playlistId,
                        actionFeedback = "Created playlist \"${profile.vibeName} • Vibe Mix\"",
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isSavingPlaylist = false,
                        actionFeedback = err.message ?: "Could not create playlist",
                    )
                }
            }
        }
    }

    fun useCurrentVibeAsWallpaper() {
        val profile = _uiState.value.profile ?: return
        viewModelScope.launch {
            runCatching {
                wallpaperSettingsRepository.applyVibeAsWallpaper(profile)
                MusicVisualStateBus.publishActiveVibe(context, profile)
            }.onSuccess {
                _uiState.update {
                    it.copy(
                        actionFeedback = "Applied \"${profile.vibeName}\" to Living Lock Screen",
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(actionFeedback = err.message ?: "Unable to apply vibe to wallpaper")
                }
            }
        }
    }

    fun clearFeedback() {
        _uiState.update { it.copy(actionFeedback = null) }
    }

    private suspend fun loadRecommendationsForProfile(
        profile: VibeProfile,
        page: Int,
        append: Boolean,
    ) {
        _uiState.update {
            it.copy(
                isLoadingTracks = !append,
                isLoadingMore = append,
                errorMessage = null,
            )
        }
        try {
            val existingIds = if (append) {
                _uiState.value.recommendations.map { it.songId }.toSet()
            } else {
                emptySet()
            }
            val discoveryPage = recommendationRepository.discoverTracks(
                profile = profile,
                weights = _uiState.value.rankingWeights,
                excludeSongIds = existingIds,
                page = page,
                pageSize = 12,
            )
            _uiState.update { current ->
                val merged = if (append) {
                    val seen = current.recommendations.map { it.songId }.toHashSet()
                    current.recommendations + discoveryPage.recommendations.filter { seen.add(it.songId) }
                } else {
                    discoveryPage.recommendations
                }
                current.copy(
                    recommendations = merged,
                    isLoadingTracks = false,
                    isLoadingMore = false,
                    hasMore = discoveryPage.hasMore && discoveryPage.recommendations.isNotEmpty(),
                    currentPage = page,
                    usedOnlineCatalogue = discoveryPage.usedOnlineCatalogue,
                    catalogueWarning = discoveryPage.warningMessage,
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            _uiState.update {
                it.copy(
                    isLoadingTracks = false,
                    isLoadingMore = false,
                    errorMessage = e.message ?: "Unable to discover matching songs right now.",
                )
            }
        }
    }
}
