package com.mochyy.mochymusic.firebase

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.datastore.preferences.core.edit
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import com.mochyy.mochymusic.constants.AudioNormalizationKey
import com.mochyy.mochymusic.constants.AudioQualityKey
import com.mochyy.mochymusic.constants.AutoLoadMoreKey
import com.mochyy.mochymusic.constants.DarkModeKey
import com.mochyy.mochymusic.constants.DataSaverKey
import com.mochyy.mochymusic.constants.DynamicThemeKey
import com.mochyy.mochymusic.constants.PerformanceModeKey
import com.mochyy.mochymusic.constants.PureBlackKey
import com.mochyy.mochymusic.constants.ShowLyricsKey
import com.mochyy.mochymusic.constants.SkipSilenceKey
import com.mochyy.mochymusic.db.MusicDatabase
import com.mochyy.mochymusic.db.entities.ArtistEntity
import com.mochyy.mochymusic.db.entities.PlaylistEntity
import com.mochyy.mochymusic.db.entities.PlaylistSongMap
import com.mochyy.mochymusic.db.entities.SongArtistMap
import com.mochyy.mochymusic.db.entities.SongEntity
import com.mochyy.mochymusic.utils.dataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton

val LocalCloudSyncRepository = staticCompositionLocalOf<CloudSyncRepository?> { null }

@Singleton
class CloudSyncRepository @Inject constructor(
    private val firestore: FirebaseFirestore,
    private val auth: FirebaseAuth,
    private val database: MusicDatabase,
    @ApplicationContext private val context: Context,
) {
    private val _syncStatus = MutableStateFlow<CloudSyncStatus>(CloudSyncStatus.Idle)
    val syncStatus: StateFlow<CloudSyncStatus> = _syncStatus.asStateFlow()

    private val _lastSyncedEpochMs = MutableStateFlow<Long?>(null)
    val lastSyncedEpochMs: StateFlow<Long?> = _lastSyncedEpochMs.asStateFlow()

    private fun requireUserId(): String {
        val uid = auth.currentUser?.uid
        if (uid.isNullOrBlank()) {
            throw IllegalStateException("Sign in with Google to use Firestore cloud sync.")
        }
        return uid
    }

    private fun userDocRef(uid: String): DocumentReference =
        firestore.collection(COLLECTION_USERS).document(uid)

    private fun playlistsCollection(uid: String) =
        userDocRef(uid).collection(COLLECTION_PLAYLISTS)

    private fun favoritesCollection(uid: String) =
        userDocRef(uid).collection(COLLECTION_FAVORITES)

    private fun settingsDocRef(uid: String): DocumentReference =
        userDocRef(uid).collection(COLLECTION_SETTINGS).document(DOC_PREFERENCES)

    /**
     * Real-time observer for the authenticated user's synced playlists.
     * Caller must only collect while [uid] matches the currently signed-in Firebase user.
     */
    fun observePlaylists(uid: String): Flow<List<CloudPlaylist>> {
        val path = "$COLLECTION_USERS/$uid/$COLLECTION_PLAYLISTS"
        return playlistsCollection(uid)
            .snapshots()
            .map { snapshot ->
                snapshot.documents.mapNotNull { doc ->
                    doc.toObject(CloudPlaylist::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                }
            }
            .catch { err ->
                val unwrapped = unwrapCancellationError(err)
                if (unwrapped is CancellationException) throw unwrapped
                logFirestoreError(unwrapped, OperationType.LIST, path)
                emit(emptyList())
            }
    }

    /**
     * Real-time observer for the authenticated user's synced favorite songs.
     */
    fun observeFavorites(uid: String): Flow<List<CloudFavoriteSong>> {
        val path = "$COLLECTION_USERS/$uid/$COLLECTION_FAVORITES"
        return favoritesCollection(uid)
            .snapshots()
            .map { snapshot ->
                snapshot.documents.mapNotNull { doc ->
                    doc.toObject(CloudFavoriteSong::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                }
            }
            .catch { err ->
                val unwrapped = unwrapCancellationError(err)
                if (unwrapped is CancellationException) throw unwrapped
                logFirestoreError(unwrapped, OperationType.LIST, path)
                emit(emptyList())
            }
    }

    /**
     * Real-time observer for the authenticated user's synced preferences document.
     */
    fun observeSettings(uid: String): Flow<CloudUserSettings?> {
        val path = "$COLLECTION_USERS/$uid/$COLLECTION_SETTINGS/$DOC_PREFERENCES"
        return settingsDocRef(uid)
            .snapshots()
            .map { doc ->
                if (doc.exists()) {
                    doc.toObject(CloudUserSettings::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                } else {
                    null
                }
            }
            .catch { err ->
                val unwrapped = unwrapCancellationError(err)
                if (unwrapped is CancellationException) throw unwrapped
                logFirestoreError(unwrapped, OperationType.GET, path)
                emit(null)
            }
    }

    /**
     * Performs a safe two-way sync:
     * 1. Pulls cloud favorites, playlists, and settings into Room/DataStore first (safe for fresh installs).
     * 2. Pushes local profile, playlists, favorites, and safe settings up to Firestore.
     */
    suspend fun syncNow(): Result<CloudSyncSummary> = withContext(Dispatchers.IO) {
        _syncStatus.value = CloudSyncStatus.Syncing
        try {
            val pulled = pullCloudLibraryToLocalInternal()
            val pushed = pushLocalLibraryToCloudInternal()
            val summary = CloudSyncSummary(
                playlistsPushed = pushed.playlistsPushed,
                favoritesPushed = pushed.favoritesPushed,
                playlistsPulled = pulled.playlistsPulled,
                favoritesPulled = pulled.favoritesPulled,
                settingsSynced = pulled.settingsSynced || pushed.settingsSynced,
                syncedAtEpochMs = System.currentTimeMillis(),
            )
            _lastSyncedEpochMs.value = summary.syncedAtEpochMs
            _syncStatus.value = CloudSyncStatus.Success(summary)
            Result.success(summary)
        } catch (e: CancellationException) {
            _syncStatus.value = CloudSyncStatus.Idle
            throw e
        } catch (e: Exception) {
            val uid = auth.currentUser?.uid
            logFirestoreError(e, OperationType.WRITE, uid?.let { "$COLLECTION_USERS/$it" })
            val msg = friendlyErrorMessage(e)
            _syncStatus.value = CloudSyncStatus.Error(msg)
            Result.failure(e)
        }
    }

    /**
     * Pulls cloud favorites, playlists, and settings from Firestore into local Room and DataStore.
     */
    suspend fun pullFromCloud(): Result<CloudSyncSummary> = withContext(Dispatchers.IO) {
        _syncStatus.value = CloudSyncStatus.Syncing
        try {
            val summary = pullCloudLibraryToLocalInternal()
            _lastSyncedEpochMs.value = summary.syncedAtEpochMs
            _syncStatus.value = CloudSyncStatus.Success(summary)
            Result.success(summary)
        } catch (e: CancellationException) {
            _syncStatus.value = CloudSyncStatus.Idle
            throw e
        } catch (e: Exception) {
            val uid = auth.currentUser?.uid
            logFirestoreError(e, OperationType.LIST, uid?.let { "$COLLECTION_USERS/$it" })
            val msg = friendlyErrorMessage(e)
            _syncStatus.value = CloudSyncStatus.Error(msg)
            Result.failure(e)
        }
    }

    /**
     * Pushes local playlists, favorites, and safe preferences up to Firestore.
     */
    suspend fun pushToCloud(): Result<CloudSyncSummary> = withContext(Dispatchers.IO) {
        _syncStatus.value = CloudSyncStatus.Syncing
        try {
            val summary = pushLocalLibraryToCloudInternal()
            _lastSyncedEpochMs.value = summary.syncedAtEpochMs
            _syncStatus.value = CloudSyncStatus.Success(summary)
            Result.success(summary)
        } catch (e: CancellationException) {
            _syncStatus.value = CloudSyncStatus.Idle
            throw e
        } catch (e: Exception) {
            val uid = auth.currentUser?.uid
            logFirestoreError(e, OperationType.WRITE, uid?.let { "$COLLECTION_USERS/$it" })
            val msg = friendlyErrorMessage(e)
            _syncStatus.value = CloudSyncStatus.Error(msg)
            Result.failure(e)
        }
    }

    /**
     * Deletes a single synced playlist document from Firestore for the current user.
     */
    suspend fun deleteCloudPlaylist(playlistId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val uid = runCatching { requireUserId() }.getOrElse { return@withContext Result.failure(it) }
        if (!isValidDocId(playlistId)) {
            return@withContext Result.failure(IllegalArgumentException("Invalid playlist ID"))
        }
        val path = "$COLLECTION_USERS/$uid/$COLLECTION_PLAYLISTS/$playlistId"
        try {
            playlistsCollection(uid).document(playlistId).delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    /**
     * Deletes a single synced favorite song document from Firestore for the current user.
     */
    suspend fun deleteCloudFavorite(songId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val uid = runCatching { requireUserId() }.getOrElse { return@withContext Result.failure(it) }
        if (!isValidDocId(songId)) {
            return@withContext Result.failure(IllegalArgumentException("Invalid song ID"))
        }
        val path = "$COLLECTION_USERS/$uid/$COLLECTION_FAVORITES/$songId"
        try {
            favoritesCollection(uid).document(songId).delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    fun resetStatusOnSignOut() {
        _syncStatus.value = CloudSyncStatus.Idle
        _lastSyncedEpochMs.value = null
    }

    private suspend fun pushLocalLibraryToCloudInternal(): CloudSyncSummary {
        val uid = requireUserId()
        val firebaseUser = auth.currentUser

        // 1. Upsert user profile document (/users/{uid})
        upsertUserProfile(
            uid = uid,
            displayName = (firebaseUser?.displayName ?: "").take(120),
            photoUrl = (firebaseUser?.photoUrl?.toString() ?: "").take(1024),
        )

        // 2. Push liked / favorite songs (non-local tracks with valid doc IDs)
        val localLiked = database.likedSongsByCreateDateAsc().first()
        var favoritesPushed = 0
        for (songWithMeta in localLiked) {
            val entity = songWithMeta.song
            if (entity.isLocal) continue
            val songId = entity.id.trim()
            if (!isValidDocId(songId)) continue

            val title = entity.title.trim().ifEmpty { songId }.take(256)
            val artistName = songWithMeta.artists
                .map { it.name.trim() }
                .filter { it.isNotEmpty() }
                .joinToString(", ")
                .take(256)
            val albumName = (entity.albumName ?: songWithMeta.album?.title).orEmpty().trim().take(256)
            val thumbnailUrl = entity.thumbnailUrl.orEmpty().trim().take(1024)
            val durationSec = entity.duration.coerceIn(-1, 86400)

            upsertFavorite(
                uid = uid,
                songId = songId,
                title = title,
                artistName = artistName,
                albumName = albumName,
                thumbnailUrl = thumbnailUrl,
                durationSec = durationSec,
            )
            favoritesPushed++
        }

        // 3. Push playlists (with ordered song IDs capped to 500)
        val localPlaylists = database.playlistsByCreateDateAsc().first()
        var playlistsPushed = 0
        for (playlist in localPlaylists) {
            val entity = playlist.playlist
            val playlistId = entity.id.trim()
            if (!isValidDocId(playlistId)) continue
            val name = entity.name.trim().ifEmpty { "Playlist" }.take(160)
            val description = entity.description.orEmpty().trim().take(500)
            val thumbnailUrl = entity.thumbnailUrl
                ?.takeIf { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
                .orEmpty()
                .take(1024)
            val browseId = entity.browseId.orEmpty().trim().take(128)
            val songIds = database.playlistSongs(playlistId)
                .first()
                .map { it.song.id.trim() }
                .filter { isValidDocId(it) }
                .take(MAX_PLAYLIST_SONGS)

            upsertPlaylist(
                uid = uid,
                playlistId = playlistId,
                name = name,
                description = description,
                thumbnailUrl = thumbnailUrl,
                browseId = browseId,
                songIds = songIds,
            )
            playlistsPushed++
        }

        // 4. Push safe user settings (never includes AiKeyStore or credentials)
        val prefs = context.dataStore.data.first()
        upsertSettings(
            uid = uid,
            darkMode = (prefs[DarkModeKey] ?: "AUTO").take(32),
            pureBlack = prefs[PureBlackKey] ?: false,
            dynamicTheme = prefs[DynamicThemeKey] ?: true,
            audioQuality = (prefs[AudioQualityKey] ?: "AUTO").take(32),
            performanceMode = (prefs[PerformanceModeKey] ?: "AUTO").take(32),
            showLyrics = prefs[ShowLyricsKey] ?: false,
            audioNormalization = prefs[AudioNormalizationKey] ?: true,
            skipSilence = prefs[SkipSilenceKey] ?: false,
            autoLoadMore = prefs[AutoLoadMoreKey] ?: true,
            dataSaver = prefs[DataSaverKey] ?: false,
        )

        return CloudSyncSummary(
            playlistsPushed = playlistsPushed,
            favoritesPushed = favoritesPushed,
            settingsSynced = true,
            syncedAtEpochMs = System.currentTimeMillis(),
        )
    }

    private suspend fun pullCloudLibraryToLocalInternal(): CloudSyncSummary {
        val uid = requireUserId()

        // 1. Pull favorites FIRST so song rows exist before mapping playlist songs
        val favSnap = favoritesCollection(uid).get().await()
        val cloudFavorites = favSnap.documents.mapNotNull { doc ->
            doc.toObject(CloudFavoriteSong::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }

        var favoritesPulled = 0
        if (cloudFavorites.isNotEmpty()) {
            database.withTransaction {
                val now = LocalDateTime.now()
                for (fav in cloudFavorites) {
                    val songId = fav.songId.ifBlank { fav.id }.trim()
                    if (!isValidDocId(songId)) continue
                    val existing = getSongByIdBlocking(songId)
                    if (existing == null) {
                        val newSong = SongEntity(
                            id = songId,
                            title = fav.title.ifBlank { songId },
                            duration = fav.durationSec,
                            thumbnailUrl = fav.thumbnailUrl.takeIf { it.isNotBlank() },
                            albumName = fav.albumName.takeIf { it.isNotBlank() },
                            liked = true,
                            likedDate = now,
                            inLibrary = now,
                            addedByLike = true,
                        )
                        insert(newSong)
                        if (fav.artistName.isNotBlank()) {
                            val primaryArtist = fav.artistName.substringBefore(",").trim()
                            if (primaryArtist.isNotEmpty()) {
                                val artistId = ArtistEntity.generateArtistId()
                                insert(ArtistEntity(id = artistId, name = primaryArtist))
                                insert(SongArtistMap(songId = songId, artistId = artistId, position = 0))
                            }
                        }
                        favoritesPulled++
                    } else if (!existing.song.liked) {
                        upsert(
                            existing.song.copy(
                                liked = true,
                                likedDate = existing.song.likedDate ?: now,
                                inLibrary = existing.song.inLibrary ?: now,
                            ),
                        )
                        favoritesPulled++
                    }
                }
            }
        }

        // 2. Pull playlists and merge songs that exist locally
        val playlistSnap = playlistsCollection(uid).get().await()
        val cloudPlaylists = playlistSnap.documents.mapNotNull { doc ->
            doc.toObject(CloudPlaylist::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }

        var playlistsPulled = 0
        if (cloudPlaylists.isNotEmpty()) {
            database.withTransaction {
                val now = LocalDateTime.now()
                for (cloudPl in cloudPlaylists) {
                    val playlistId = cloudPl.id.trim()
                    if (!isValidDocId(playlistId)) continue
                    val existingPl = playlistEntity(playlistId)
                    if (existingPl == null) {
                        insert(
                            PlaylistEntity(
                                id = playlistId,
                                name = cloudPl.name.ifBlank { "Playlist" },
                                browseId = cloudPl.browseId.takeIf { it.isNotBlank() },
                                createdAt = now,
                                lastUpdateTime = now,
                                bookmarkedAt = now,
                                thumbnailUrl = cloudPl.thumbnailUrl.takeIf { it.isNotBlank() },
                                description = cloudPl.description.takeIf { it.isNotBlank() },
                            ),
                        )
                        playlistsPulled++
                    } else if (existingPl.name != cloudPl.name && cloudPl.name.isNotBlank()) {
                        update(
                            existingPl.copy(
                                name = cloudPl.name,
                                description = cloudPl.description.takeIf { it.isNotBlank() } ?: existingPl.description,
                                lastUpdateTime = now,
                            ),
                        )
                    }

                    // Append any cloud songs that exist in the local song table without violating FK constraints
                    val existingSongIds = playlistSongMaps(playlistId, 0).map { it.songId }.toMutableSet()
                    var nextPos = existingSongIds.size
                    for (sid in cloudPl.songIds) {
                        if (sid in existingSongIds) continue
                        if (getSongByIdBlocking(sid) != null) {
                            insert(
                                PlaylistSongMap(
                                    playlistId = playlistId,
                                    songId = sid,
                                    position = nextPos++,
                                ),
                            )
                            existingSongIds.add(sid)
                        }
                    }
                }
            }
        }

        // 3. Pull safe user settings if present in cloud
        val settingsDoc = settingsDocRef(uid).get().await()
        var settingsPulled = false
        if (settingsDoc.exists()) {
            val cloudSettings = settingsDoc.toObject(
                CloudUserSettings::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
            )
            if (cloudSettings != null) {
                context.dataStore.edit { prefs ->
                    if (cloudSettings.darkMode.isNotBlank()) {
                        prefs[DarkModeKey] = cloudSettings.darkMode
                    }
                    prefs[PureBlackKey] = cloudSettings.pureBlack
                    prefs[DynamicThemeKey] = cloudSettings.dynamicTheme
                    if (cloudSettings.audioQuality.isNotBlank()) {
                        prefs[AudioQualityKey] = cloudSettings.audioQuality
                    }
                    if (cloudSettings.performanceMode.isNotBlank()) {
                        prefs[PerformanceModeKey] = cloudSettings.performanceMode
                    }
                    prefs[ShowLyricsKey] = cloudSettings.showLyrics
                    prefs[AudioNormalizationKey] = cloudSettings.audioNormalization
                    prefs[SkipSilenceKey] = cloudSettings.skipSilence
                    prefs[AutoLoadMoreKey] = cloudSettings.autoLoadMore
                    prefs[DataSaverKey] = cloudSettings.dataSaver
                }
                settingsPulled = true
            }
        }

        return CloudSyncSummary(
            playlistsPulled = playlistsPulled,
            favoritesPulled = favoritesPulled,
            settingsSynced = settingsPulled,
            syncedAtEpochMs = System.currentTimeMillis(),
        )
    }

    private suspend fun upsertUserProfile(
        uid: String,
        displayName: String,
        photoUrl: String,
    ) {
        val docRef = userDocRef(uid)
        val existing = docRef.get().await()
        if (existing.exists()) {
            docRef.update(
                mapOf(
                    "displayName" to displayName,
                    "photoUrl" to photoUrl,
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            ).await()
        } else {
            docRef.set(
                mapOf(
                    "userId" to uid,
                    "displayName" to displayName,
                    "photoUrl" to photoUrl,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            ).await()
        }
    }

    private suspend fun upsertPlaylist(
        uid: String,
        playlistId: String,
        name: String,
        description: String,
        thumbnailUrl: String,
        browseId: String,
        songIds: List<String>,
    ) {
        val docRef = playlistsCollection(uid).document(playlistId)
        val existing = docRef.get().await()
        if (existing.exists()) {
            docRef.update(
                mapOf(
                    "name" to name,
                    "description" to description,
                    "thumbnailUrl" to thumbnailUrl,
                    "browseId" to browseId,
                    "songIds" to songIds,
                    "songCount" to songIds.size,
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            ).await()
        } else {
            docRef.set(
                mapOf(
                    "userId" to uid,
                    "name" to name,
                    "description" to description,
                    "thumbnailUrl" to thumbnailUrl,
                    "browseId" to browseId,
                    "songIds" to songIds,
                    "songCount" to songIds.size,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            ).await()
        }
    }

    private suspend fun upsertFavorite(
        uid: String,
        songId: String,
        title: String,
        artistName: String,
        albumName: String,
        thumbnailUrl: String,
        durationSec: Int,
    ) {
        val docRef = favoritesCollection(uid).document(songId)
        val existing = docRef.get().await()
        if (existing.exists()) {
            docRef.update(
                mapOf(
                    "title" to title,
                    "artistName" to artistName,
                    "albumName" to albumName,
                    "thumbnailUrl" to thumbnailUrl,
                    "durationSec" to durationSec,
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            ).await()
        } else {
            docRef.set(
                mapOf(
                    "userId" to uid,
                    "songId" to songId,
                    "title" to title,
                    "artistName" to artistName,
                    "albumName" to albumName,
                    "thumbnailUrl" to thumbnailUrl,
                    "durationSec" to durationSec,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            ).await()
        }
    }

    private suspend fun upsertSettings(
        uid: String,
        darkMode: String,
        pureBlack: Boolean,
        dynamicTheme: Boolean,
        audioQuality: String,
        performanceMode: String,
        showLyrics: Boolean,
        audioNormalization: Boolean,
        skipSilence: Boolean,
        autoLoadMore: Boolean,
        dataSaver: Boolean,
    ) {
        val docRef = settingsDocRef(uid)
        val existing = docRef.get().await()
        if (existing.exists()) {
            docRef.update(
                mapOf(
                    "darkMode" to darkMode,
                    "pureBlack" to pureBlack,
                    "dynamicTheme" to dynamicTheme,
                    "audioQuality" to audioQuality,
                    "performanceMode" to performanceMode,
                    "showLyrics" to showLyrics,
                    "audioNormalization" to audioNormalization,
                    "skipSilence" to skipSilence,
                    "autoLoadMore" to autoLoadMore,
                    "dataSaver" to dataSaver,
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            ).await()
        } else {
            docRef.set(
                mapOf(
                    "userId" to uid,
                    "darkMode" to darkMode,
                    "pureBlack" to pureBlack,
                    "dynamicTheme" to dynamicTheme,
                    "audioQuality" to audioQuality,
                    "performanceMode" to performanceMode,
                    "showLyrics" to showLyrics,
                    "audioNormalization" to audioNormalization,
                    "skipSilence" to skipSilence,
                    "autoLoadMore" to autoLoadMore,
                    "dataSaver" to dataSaver,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            ).await()
        }
    }

    private fun unwrapCancellationError(error: Throwable): Throwable {
        if (error is CancellationException) {
            val cause = error.cause
            if (cause is FirebaseFirestoreException) return cause
            if (cause?.cause is FirebaseFirestoreException) return cause.cause!!
        }
        return error
    }

    private fun friendlyErrorMessage(error: Throwable): String {
        val fsError = error as? FirebaseFirestoreException
            ?: error.cause as? FirebaseFirestoreException
        return when (fsError?.code) {
            FirebaseFirestoreException.Code.PERMISSION_DENIED ->
                "Sign in again to access your cloud sync."
            FirebaseFirestoreException.Code.UNAVAILABLE ->
                "Offline — cloud sync will retry when you reconnect."
            else -> error.message?.take(120) ?: "Cloud sync failed."
        }
    }

    companion object {
        private const val COLLECTION_USERS = "users"
        private const val COLLECTION_PLAYLISTS = "playlists"
        private const val COLLECTION_FAVORITES = "favorites"
        private const val COLLECTION_SETTINGS = "settings"
        private const val DOC_PREFERENCES = "preferences"
        private const val MAX_PLAYLIST_SONGS = 500
        private val VALID_DOC_ID_REGEX = Regex("^[a-zA-Z0-9._-]{1,128}$")

        fun isValidDocId(id: String): Boolean = VALID_DOC_ID_REGEX.matches(id)
    }
}
