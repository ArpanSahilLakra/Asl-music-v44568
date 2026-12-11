package com.mochyy.mochymusic.firebase

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

@Keep
@IgnoreExtraProperties
data class CloudUserProfile(
    val userId: String = "",
    val displayName: String = "",
    val photoUrl: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class CloudPlaylist(
    @DocumentId val id: String = "",
    val userId: String = "",
    val name: String = "",
    val description: String = "",
    val thumbnailUrl: String = "",
    val browseId: String = "",
    val songIds: List<String> = emptyList(),
    val songCount: Int = 0,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class CloudFavoriteSong(
    @DocumentId val id: String = "",
    val userId: String = "",
    val songId: String = "",
    val title: String = "",
    val artistName: String = "",
    val albumName: String = "",
    val thumbnailUrl: String = "",
    val durationSec: Int = -1,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class CloudUserSettings(
    val userId: String = "",
    val darkMode: String = "",
    val pureBlack: Boolean = false,
    val dynamicTheme: Boolean = true,
    val audioQuality: String = "AUTO",
    val performanceMode: String = "AUTO",
    val showLyrics: Boolean = false,
    val audioNormalization: Boolean = true,
    val skipSilence: Boolean = false,
    val autoLoadMore: Boolean = true,
    val dataSaver: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

data class CloudSyncSummary(
    val playlistsPushed: Int = 0,
    val favoritesPushed: Int = 0,
    val playlistsPulled: Int = 0,
    val favoritesPulled: Int = 0,
    val settingsSynced: Boolean = false,
    val syncedAtEpochMs: Long = System.currentTimeMillis(),
)

sealed interface CloudSyncStatus {
    data object Idle : CloudSyncStatus
    data object Syncing : CloudSyncStatus
    data class Success(val summary: CloudSyncSummary) : CloudSyncStatus
    data class Error(val message: String) : CloudSyncStatus
}
