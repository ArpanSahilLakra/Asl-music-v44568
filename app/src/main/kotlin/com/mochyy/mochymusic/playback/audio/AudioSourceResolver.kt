package com.mochyy.mochymusic.playback.audio

import androidx.media3.common.MediaItem
import com.mochyy.mochymusic.db.AuthorizedAudioRepository
import com.mochyy.mochymusic.domain.audio.AudioSourceResolverContract
import com.mochyy.mochymusic.domain.audio.AuthorizedMediaStream
import com.mochyy.mochymusic.domain.audio.DomainAudioResolution
import com.mochyy.mochymusic.domain.audio.TrackMetadataDescriptor
import com.mochyy.mochymusic.domain.audio.UnavailableAudioSource
import com.mochyy.mochymusic.extensions.metadata
import com.mochyy.mochymusic.models.MediaMetadata
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

data class UnavailablePlaybackNotice(
    val songId: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String?,
    val reason: String,
    val externalYoutubeMusicUrl: String,
    val localSuggestions: List<LocalAudioSuggestion>,
    val triedModules: List<String> = emptyList(),
)

@Singleton
class AudioSourceResolver @Inject constructor(
    private val localAudioProvider: LocalAudioProvider,
    private val licensedAudioProvider: LicensedAudioProvider,
    private val authorizedAudioRepository: AuthorizedAudioRepository? = null,
) : AudioSourceResolverContract {
    private data class CachedStream(
        val stream: AudioSourceResult.AuthorizedStream,
        val expiresAtMs: Long,
        val cacheKey: String,
        val headers: Map<String, String> = emptyMap(),
        val moduleId: String? = null,
    ) {
        fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs >= expiresAtMs
    }

    private val resolvedCache = ConcurrentHashMap<String, CachedStream>()
    private val failedStreamUris = ConcurrentHashMap<String, MutableSet<String>>()

    private val _unavailableNotice = MutableStateFlow<UnavailablePlaybackNotice?>(null)
    override val unavailableNotice: StateFlow<UnavailablePlaybackNotice?> = _unavailableNotice.asStateFlow()

    private val _activeAuthorizedSource = MutableStateFlow<AudioSourceResult.AuthorizedStream?>(null)
    override val activeAuthorizedSource: StateFlow<AudioSourceResult.AuthorizedStream?> =
        _activeAuthorizedSource.asStateFlow()

    override fun dismissUnavailableNotice() {
        _unavailableNotice.value = null
    }

    override fun getCachedAuthorizedStream(songId: String): AudioSourceResult.AuthorizedStream? {
        val entry = resolvedCache[songId] ?: return null
        if (entry.isExpired()) {
            resolvedCache.remove(songId, entry)
            return null
        }
        return entry.stream
    }

    internal fun getCachedEntryKey(songId: String): String? {
        val entry = resolvedCache[songId] ?: return null
        if (entry.isExpired()) {
            resolvedCache.remove(songId, entry)
            return null
        }
        return entry.cacheKey
    }

    internal fun getCachedHeaders(songId: String): Map<String, String> =
        resolvedCache[songId]?.headers.orEmpty()

    internal fun getCachedModuleId(songId: String): String? =
        resolvedCache[songId]?.moduleId

    private fun cacheStream(
        songId: String,
        stream: AudioSourceResult.AuthorizedStream,
        headers: Map<String, String> = emptyMap(),
        moduleId: String? = null,
    ) {
        val expiresAtMs = if (stream.sourceType == AuthorizedSourceType.LOCAL_DEVICE) {
            Long.MAX_VALUE
        } else {
            System.currentTimeMillis() + REMOTE_STREAM_URL_TTL_MS
        }
        val cacheKey = AuthorizedAudioRepository.buildMatchCacheKey(
            songId = songId,
            matchedId = stream.matchedTrackId,
            durationSeconds = stream.durationSeconds,
        )
        resolvedCache[songId] = CachedStream(
            stream = stream,
            expiresAtMs = expiresAtMs,
            cacheKey = cacheKey,
            headers = headers,
            moduleId = moduleId,
        )
    }

    suspend fun cacheModuleMatch(
        songId: String,
        metadata: MediaMetadata?,
        module: com.mochyy.mochymusic.module.SourceModule,
        stream: com.mochyy.mochymusic.module.SourceStream,
    ) {
        if (stream.drm != null || stream.format != com.mochyy.mochymusic.module.StreamFormat.Progressive) {
            return
        }
        val durationSec = stream.matched.durationMs?.div(1000L)?.toInt()?.takeIf { it > 0 }
            ?: metadata?.duration?.takeIf { it > 0 }
        val mimeType = when (stream.codec?.uppercase()) {
            "FLAC" -> "audio/flac"
            "ALAC", "AAC", "HE-AAC" -> "audio/mp4"
            "MP3" -> "audio/mpeg"
            "OPUS" -> "audio/ogg"
            else -> null
        }
        val matchedId = stream.matched.id.takeIf { it.isNotBlank() } ?: songId
        val authorized = AudioSourceResult.AuthorizedStream(
            uri = stream.url,
            title = stream.matched.title.ifBlank { metadata?.title.orEmpty() },
            artist = stream.matched.artist.ifBlank {
                metadata?.artists?.joinToString(", ") { it.name }.orEmpty()
            },
            sourceType = AuthorizedSourceType.LICENSED_CREATIVE_COMMONS,
            providerLabel = module.info.name,
            licenseLabel = stream.qualityLabel,
            mimeType = mimeType,
            durationSeconds = durationSec,
            matchedTrackId = matchedId,
            artworkUrl = metadata?.thumbnailUrl,
        )
        cacheStream(
            songId = songId,
            stream = authorized,
            headers = stream.headers,
            moduleId = module.info.id,
        )
        _activeAuthorizedSource.value = authorized
        _unavailableNotice.value = null

        val lowerUrl = stream.url.lowercase()
        if (lowerUrl.startsWith("http://") || lowerUrl.startsWith("https://")) {
            val rawTitleForNorm = metadata?.title?.takeIf { it.isNotBlank() } ?: authorized.title
            val normTitle = LocalAudioProvider.normalizeToken(rawTitleForNorm)
            val normArtist = (metadata?.artists?.firstOrNull()?.name ?: authorized.artist)
                .let { LocalAudioProvider.normalizeToken(it) }
            runCatching {
                authorizedAudioRepository?.saveAuthorizedStream(
                    songId = songId,
                    normalizedTitle = normTitle,
                    normalizedArtist = normArtist,
                    stream = authorized,
                )
            }
        }
    }

    suspend fun publishUnavailableNotice(
        metadata: MediaMetadata,
        triedModules: List<String> = emptyList(),
    ) {
        val externalUrl = "https://music.youtube.com/watch?v=${metadata.id}"
        val suggestions = localAudioProvider.getAvailableLocalSuggestions(limit = 5)
        _activeAuthorizedSource.value = null
        _unavailableNotice.value = UnavailablePlaybackNotice(
            songId = metadata.id,
            title = metadata.title,
            artist = metadata.artists.joinToString(", ") { it.name }.ifBlank { "Unknown Artist" },
            thumbnailUrl = metadata.thumbnailUrl,
            reason = "Audio source unavailable",
            externalYoutubeMusicUrl = externalUrl,
            localSuggestions = suggestions,
            triedModules = triedModules.distinct(),
        )
    }

    /**
     * Evicts a cached authorized stream for [songId] (for example after an HTTP/IO playback error)
     * and remembers [failedUri] so the next resolution attempt falls back to a fresh or alternate
     * stream variant/provider rather than retrying the exact same failing URL.
     */
    fun invalidateStream(songId: String, failedUri: String? = null) {
        val removed = resolvedCache.remove(songId)?.stream
        val uriToExclude = failedUri?.takeIf { it.isNotBlank() } ?: removed?.uri?.takeIf { it.isNotBlank() }
        if (uriToExclude != null) {
            failedStreamUris.getOrPut(songId) { ConcurrentHashMap.newKeySet() }.add(uriToExclude)
        }
    }

    companion object {
        private const val REMOTE_STREAM_URL_TTL_MS = 45L * 60L * 1000L
    }

    override suspend fun resolveToMedia3Item(
        mediaItem: MediaItem,
        emitUnavailableUiNotice: Boolean,
    ): MediaItem? {
        val metadata = mediaItem.metadata ?: MediaMetadata(
            id = mediaItem.mediaId,
            title = mediaItem.mediaMetadata.title?.toString().orEmpty(),
            artists = listOfNotNull(
                mediaItem.mediaMetadata.artist?.toString()?.takeIf { it.isNotBlank() }?.let {
                    MediaMetadata.Artist(id = null, name = it)
                }
            ),
            duration = -1,
            thumbnailUrl = mediaItem.mediaMetadata.artworkUri?.toString(),
            localUri = mediaItem.localConfiguration?.uri?.toString(),
        )
        return when (val result = resolve(metadata, emitUnavailableUiNotice)) {
            is AudioSourceResult.AuthorizedStream ->
                result.toMedia3MediaItem(mediaId = metadata.id, fallbackMetadata = metadata)
            is AudioSourceResult.Unavailable -> null
        }
    }

    override suspend fun resolveDomainTrack(
        track: TrackMetadataDescriptor,
        emitUnavailableUiNotice: Boolean,
    ): DomainAudioResolution {
        val appMetadata = track.toAppMediaMetadata()
        return when (val result = resolve(appMetadata, emitUnavailableUiNotice)) {
            is AudioSourceResult.AuthorizedStream -> {
                val providerId = if (result.sourceType == AuthorizedSourceType.LOCAL_DEVICE) {
                    localAudioProvider.providerId
                } else {
                    licensedAudioProvider.providerId
                }
                val domainStream = AuthorizedMediaStream.fromAuthorizedStreamResult(
                    trackId = track.trackId,
                    providerId = providerId,
                    result = result,
                    albumTitle = track.albumTitle,
                )
                DomainAudioResolution.Authorized(
                    stream = domainStream,
                    mediaItem = domainStream.toMedia3MediaItem(fallbackMetadata = appMetadata),
                )
            }
            is AudioSourceResult.Unavailable -> {
                DomainAudioResolution.Unavailable(
                    details = UnavailableAudioSource(
                        trackId = track.trackId,
                        title = track.title,
                        artist = track.artist,
                        reason = result.reason,
                        officialExternalPlaybackUrl = result.externalUrl
                            ?: "https://music.youtube.com/watch?v=${track.trackId}",
                        localAlternatives = result.localSuggestions,
                    ),
                )
            }
        }
    }

    private fun isStreamValidForMetadata(
        stream: AudioSourceResult.AuthorizedStream,
        metadata: MediaMetadata,
    ): Boolean {
        if (stream.providerLabel.equals("Public Domain Stream", ignoreCase = true) ||
            stream.uri.contains("Beethoven_Moonlight_Sonata", ignoreCase = true)
        ) {
            return false
        }
        if (stream.sourceType == AuthorizedSourceType.LOCAL_DEVICE) {
            if (stream.matchedTrackId == metadata.id || metadata.localUri == stream.uri) return true
        }
        val expectedDuration = metadata.duration.takeIf { it > 0 }
        if (stream.licenseLabel.equals("AAC 256kbps Preview", ignoreCase = true) &&
            (stream.durationSeconds ?: 30) <= 35 &&
            (expectedDuration == null || expectedDuration > 45)
        ) {
            return false
        }
        val targetTitle = LocalAudioProvider.normalizeToken(metadata.title)
        if (targetTitle.isBlank()) return stream.sourceType == AuthorizedSourceType.LOCAL_DEVICE
        val targetArtists = metadata.artists
            .map { LocalAudioProvider.normalizeToken(it.name) }
            .filter { it.isNotEmpty() }
        val candTitle = LocalAudioProvider.normalizeToken(stream.title)
        val candArtists = stream.artist
            .split(",")
            .map { LocalAudioProvider.normalizeToken(it) }
            .filter { it.isNotEmpty() }
        val score = LocalAudioProvider.scoreCandidate(
            targetTitle = targetTitle,
            targetArtists = targetArtists,
            targetDurationSec = expectedDuration,
            candidateTitle = candTitle,
            candidateArtists = candArtists,
            candidateDurationSec = stream.durationSeconds,
            rawTargetTitle = metadata.title,
            rawCandidateTitle = stream.title,
        )
        return score >= 75
    }

    override suspend fun resolve(
        metadata: MediaMetadata,
        emitUnavailableUiNotice: Boolean,
    ): AudioSourceResult = resolve(
        metadata = metadata,
        emitUnavailableUiNotice = emitUnavailableUiNotice,
        includeLicensedProviders = true,
        excludedProviderIds = emptySet(),
    )

    suspend fun resolve(
        metadata: MediaMetadata,
        emitUnavailableUiNotice: Boolean,
        includeLicensedProviders: Boolean,
        excludedProviderIds: Set<String> = emptySet(),
        preferredRemoteModuleId: String? = null,
        preferredRemoteProviderName: String? = null,
    ): AudioSourceResult {
        val excludedUris = failedStreamUris[metadata.id]?.toSet().orEmpty()
        fun matchesPreferredRemote(moduleId: String?, providerLabel: String): Boolean {
            if (preferredRemoteModuleId.isNullOrBlank() && preferredRemoteProviderName.isNullOrBlank()) return true
            val idMatch = !preferredRemoteModuleId.isNullOrBlank() &&
                (moduleId.equals(preferredRemoteModuleId, ignoreCase = true) ||
                    providerLabel.equals(preferredRemoteModuleId, ignoreCase = true))
            val nameMatch = !preferredRemoteProviderName.isNullOrBlank() &&
                providerLabel.equals(preferredRemoteProviderName, ignoreCase = true)
            return idMatch || nameMatch
        }
        resolvedCache[metadata.id]?.takeIf { !it.isExpired() }?.let { cachedEntry ->
            val cached = cachedEntry.stream
            val isLocalCached = cached.sourceType == AuthorizedSourceType.LOCAL_DEVICE
            val providerExcluded = cachedEntry.moduleId in excludedProviderIds ||
                cached.providerLabel in excludedProviderIds
            val orderMismatch = !isLocalCached && !matchesPreferredRemote(cachedEntry.moduleId, cached.providerLabel)
            if (orderMismatch) {
                android.util.Log.i(
                    "SourceModules",
                    "cache-skip[${metadata.title}]: cached remote provider=${cachedEntry.moduleId ?: cached.providerLabel} != top=${preferredRemoteModuleId ?: preferredRemoteProviderName}",
                )
            } else if (!providerExcluded && cached.uri !in excludedUris && isStreamValidForMetadata(cached, metadata)) {
                _activeAuthorizedSource.value = cached
                _unavailableNotice.value = null
                return cached
            } else if (!isLocalCached || !isStreamValidForMetadata(cached, metadata)) {
                resolvedCache.remove(metadata.id, cachedEntry)
                if (!isStreamValidForMetadata(cached, metadata)) {
                    runCatching { authorizedAudioRepository?.deleteBySongId(metadata.id) }
                }
            }
        }

        val normTitle = LocalAudioProvider.normalizeToken(metadata.title)
        val normArtist = metadata.artists.firstOrNull()?.name
            ?.let { LocalAudioProvider.normalizeToken(it) }
            .orEmpty()

        // 1. Check user's local device library first
        localAudioProvider.resolve(metadata)?.let { localStream ->
            val enriched = localStream.copy(
                matchedTrackId = localStream.matchedTrackId ?: metadata.id,
                artworkUrl = metadata.thumbnailUrl ?: localStream.artworkUrl,
            )
            cacheStream(metadata.id, enriched)
            runCatching {
                authorizedAudioRepository?.saveAuthorizedStream(
                    songId = metadata.id,
                    normalizedTitle = normTitle,
                    normalizedArtist = normArtist,
                    stream = enriched,
                )
            }
            _activeAuthorizedSource.value = enriched
            _unavailableNotice.value = null
            return enriched
        }

        // 2. Check persisted SQLite authorized audio cache (skip any previously failed or unreachable URI)
        val sqlCached = runCatching {
            authorizedAudioRepository?.getCachedStream(
                songId = metadata.id,
                normalizedTitle = normTitle,
                normalizedArtist = normArtist,
                expectedTitle = metadata.title,
                expectedArtists = metadata.artists.map { it.name },
                expectedDurationSec = metadata.duration.takeIf { it > 0 },
            )
        }.getOrNull()
        if (sqlCached != null && isStreamValidForMetadata(sqlCached, metadata)) {
            val isLocalCached = sqlCached.sourceType == AuthorizedSourceType.LOCAL_DEVICE
            val providerExcluded = sqlCached.providerLabel in excludedProviderIds ||
                sqlCached.providerLabel.lowercase() in excludedProviderIds
            val orderMismatch = !isLocalCached && !matchesPreferredRemote(null, sqlCached.providerLabel)
            if (orderMismatch) {
                android.util.Log.i(
                    "SourceModules",
                    "sql-cache-skip[${metadata.title}]: cached remote provider=${sqlCached.providerLabel} != top=${preferredRemoteModuleId ?: preferredRemoteProviderName}",
                )
            }
            val verifiedStream = when {
                orderMismatch -> null
                providerExcluded -> null
                sqlCached.uri in excludedUris -> null
                isLocalCached -> sqlCached
                else -> {
                    val probe = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        licensedAudioProvider.probeStreamUrl(sqlCached.uri)
                    }
                    probe.playableUrl?.takeIf { it !in excludedUris }?.let { finalUrl ->
                        sqlCached.copy(uri = finalUrl)
                    }
                }
            }
            if (verifiedStream != null) {
                cacheStream(metadata.id, verifiedStream)
                _activeAuthorizedSource.value = verifiedStream
                _unavailableNotice.value = null
                return verifiedStream
            } else if (!providerExcluded && !orderMismatch) {
                runCatching { authorizedAudioRepository?.deleteBySongId(metadata.id) }
            }
        } else if (sqlCached != null) {
            runCatching { authorizedAudioRepository?.deleteBySongId(metadata.id) }
        }

        // 3. Check independently authorized Creative Commons / public stream provider when requested
        if (includeLicensedProviders) {
            licensedAudioProvider.resolve(metadata, excludedUris)?.let { licensedStream ->
                val enriched = licensedStream.copy(
                    matchedTrackId = licensedStream.matchedTrackId ?: metadata.id,
                    artworkUrl = metadata.thumbnailUrl ?: licensedStream.artworkUrl,
                )
                cacheStream(metadata.id, enriched)
                runCatching {
                    authorizedAudioRepository?.saveAuthorizedStream(
                        songId = metadata.id,
                        normalizedTitle = normTitle,
                        normalizedArtist = normArtist,
                        stream = enriched,
                    )
                }
                _activeAuthorizedSource.value = enriched
                _unavailableNotice.value = null
                return enriched
            }
        }

        // 4. No authorized stream exists — never extract YouTube audio
        val externalUrl = "https://music.youtube.com/watch?v=${metadata.id}"
        val suggestions = localAudioProvider.getAvailableLocalSuggestions(limit = 5)
        val unavailable = AudioSourceResult.Unavailable(
            reason = "Audio source unavailable",
            externalUrl = externalUrl,
            localSuggestions = suggestions,
        )

        _activeAuthorizedSource.value = null
        if (emitUnavailableUiNotice) {
            _unavailableNotice.value = UnavailablePlaybackNotice(
                songId = metadata.id,
                title = metadata.title,
                artist = metadata.artists.joinToString(", ") { it.name }.ifBlank { "Unknown Artist" },
                thumbnailUrl = metadata.thumbnailUrl,
                reason = unavailable.reason,
                externalYoutubeMusicUrl = externalUrl,
                localSuggestions = suggestions,
            )
        }
        return unavailable
    }
}
