package com.mochyy.mochymusic.remote

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Star
import androidx.compose.ui.res.painterResource
import com.mochyy.mochymusic.R
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil3.compose.AsyncImage
import com.mochyy.mochymusic.LocalPlayerConnection
import com.mochyy.mochymusic.extensions.toMediaItem
import com.mochyy.mochymusic.playback.queues.ListQueue
import com.music.innertube.YouTube
import com.music.innertube.models.SongItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.time.Instant

/**
 * Renders Supabase-curated `home_items` on the Home screen:
 * - First active `song_of_day` as a highlight card
 * - Active `banner` items as tappable cards opening `link_url`
 * - Active `playlist` items as curated playlists resolving `songs` via YouTube search
 *
 * Hides items whose `ends_at` has passed and renders nothing when empty.
 */
@Composable
fun RemoteHomeSection(
    modifier: Modifier = Modifier,
) {
    val repository = LocalRemoteConfigRepository.current ?: return
    val playerConnection = LocalPlayerConnection.current
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    val snapshot by repository.snapshot.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    var clockTickMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                clockTickMs = System.currentTimeMillis()
                repository.triggerRefresh(force = false)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(snapshot.homeItems) {
        if (snapshot.homeItems.any { !it.startsAt.isNullOrBlank() || !it.endsAt.isNullOrBlank() }) {
            while (true) {
                delay(60_000L)
                clockTickMs = System.currentTimeMillis()
            }
        }
    }

    val nowInstant = remember(clockTickMs) { Instant.ofEpochMilli(clockTickMs) }
    val songsOfDay = remember(snapshot, nowInstant) { snapshot.activeSongsOfDay(nowInstant) }
    val banners = remember(snapshot, nowInstant) { snapshot.activeBanners(nowInstant) }
    val playlists = remember(snapshot, nowInstant) { snapshot.activePlaylists(nowInstant) }

    if (songsOfDay.isEmpty() && banners.isEmpty() && playlists.isEmpty()) return

    var loadingItemId by remember { mutableStateOf<String?>(null) }

    fun playRemoteSongs(itemKey: String, queueTitle: String, queries: List<String>) {
        if (loadingItemId != null) return
        val connection = playerConnection
        if (connection == null) {
            Toast.makeText(context, "Player is starting up, please try again", Toast.LENGTH_SHORT).show()
            return
        }
        val cleanQueries = queries.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanQueries.isEmpty()) {
            Toast.makeText(context, "No songs configured for this item", Toast.LENGTH_SHORT).show()
            return
        }

        loadingItemId = itemKey
        coroutineScope.launch {
            val found = withContext(Dispatchers.IO) {
                val semaphore = Semaphore(4)
                coroutineScope {
                    cleanQueries.map { query ->
                        async {
                            semaphore.withPermit {
                                runCatching {
                                    YouTube.search(query, YouTube.SearchFilter.FILTER_SONG)
                                        .getOrNull()
                                        ?.items
                                        ?.filterIsInstance<SongItem>()
                                        ?.firstOrNull()
                                }.getOrNull()
                            }
                        }
                    }.awaitAll().filterNotNull()
                }
            }
            loadingItemId = null
            if (found.isEmpty()) {
                Toast.makeText(context, "Could not find songs to play", Toast.LENGTH_SHORT).show()
            } else {
                connection.playQueue(
                    ListQueue(
                        title = queueTitle.ifBlank { "Featured" },
                        items = found.map { it.toMediaItem() },
                    )
                )
            }
        }
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .testTag("remote_home_section"),
    ) {
        songsOfDay.forEachIndexed { index, songOfDay ->
            val itemKey = "sotd_${songOfDay.id.ifBlank { "${songOfDay.title}_$index" }}"
            val queries = songOfDay.songs.ifEmpty {
                listOf(
                    listOfNotNull(
                        songOfDay.title.trim().takeIf { it.isNotEmpty() },
                        songOfDay.subtitle?.trim()?.takeIf { it.isNotEmpty() },
                    ).joinToString(" ")
                )
            }
            SongOfDayCard(
                item = songOfDay,
                isLoading = loadingItemId == itemKey,
                onPlay = {
                    if (songOfDay.songs.isEmpty() && safeExternalUriOrNull(songOfDay.linkUrl) != null) {
                        openExternalUrlSafely(context, songOfDay.linkUrl)
                    } else {
                        playRemoteSongs(
                            itemKey = itemKey,
                            queueTitle = songOfDay.title.ifBlank { "Song of the Day" },
                            queries = queries.take(1),
                        )
                    }
                },
            )
        }

        if (banners.isNotEmpty()) {
            if (banners.size == 1) {
                RemoteBannerCard(
                    item = banners.first(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    onClick = { openExternalUrlSafely(context, banners.first().linkUrl) },
                )
            } else {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(
                        items = banners,
                        key = { "banner_${it.id.ifBlank { it.title }}_${it.sortOrder}" },
                    ) { banner ->
                        RemoteBannerCard(
                            item = banner,
                            modifier = Modifier.width(288.dp),
                            onClick = { openExternalUrlSafely(context, banner.linkUrl) },
                        )
                    }
                }
            }
        }

        if (playlists.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 16.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.queue_music),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Curated Playlists",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }

                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(
                        items = playlists,
                        key = { "playlist_${it.id.ifBlank { it.title }}_${it.sortOrder}" },
                    ) { playlist ->
                        val itemKey = "pl_${playlist.id.ifBlank { playlist.title }}_${playlist.sortOrder}"
                        CuratedPlaylistCard(
                            item = playlist,
                            isLoading = loadingItemId == itemKey,
                            onClick = {
                                if (playlist.songs.isEmpty() && safeExternalUriOrNull(playlist.linkUrl) != null) {
                                    openExternalUrlSafely(context, playlist.linkUrl)
                                } else {
                                    val fallbackQueries = playlist.songs.ifEmpty {
                                        listOfNotNull(playlist.title.trim().takeIf { it.isNotEmpty() })
                                    }
                                    playRemoteSongs(
                                        itemKey = itemKey,
                                        queueTitle = playlist.title.ifBlank { "Curated Playlist" },
                                        queries = fallbackQueries,
                                    )
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SongOfDayCard(
    item: RemoteHomeItem,
    isLoading: Boolean,
    onPlay: () -> Unit,
) {
    val safeImage = remember(item.imageUrl) { safeExternalUriOrNull(item.imageUrl)?.toString() }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f),
                        MaterialTheme.colorScheme.surfaceContainerHigh,
                    )
                )
            )
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                shape = RoundedCornerShape(20.dp),
            )
            .clickable(enabled = !isLoading, onClick = onPlay)
            .padding(14.dp)
            .testTag("remote_song_of_day_card"),
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            if (safeImage != null) {
                AsyncImage(
                    model = safeImage,
                    contentDescription = item.title.ifBlank { "Song of the Day" },
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    painter = painterResource(R.drawable.music_note),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(30.dp),
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Star,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = "SONG OF THE DAY",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    letterSpacing = 0.6.sp,
                )
            }
            Text(
                text = item.title.ifBlank { item.songs.firstOrNull().orEmpty() },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!item.subtitle.isNullOrBlank()) {
                Text(
                    text = item.subtitle.trim(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(48.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "Play song of the day",
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(26.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun RemoteBannerCard(
    item: RemoteHomeItem,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val safeImage = remember(item.imageUrl) { safeExternalUriOrNull(item.imageUrl)?.toString() }
    val hasLink = remember(item.linkUrl) { safeExternalUriOrNull(item.linkUrl) != null }

    Box(
        modifier = modifier
            .height(112.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                shape = RoundedCornerShape(18.dp),
            )
            .clickable(enabled = hasLink, onClick = onClick)
            .testTag("remote_banner_card_${item.id.ifBlank { item.sortOrder.toString() }}"),
    ) {
        if (safeImage != null) {
            AsyncImage(
                model = safeImage,
                contentDescription = item.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.15f),
                                Color.Black.copy(alpha = 0.72f),
                            )
                        )
                    )
            )
        }

        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxSize()
                .padding(14.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (item.title.isNotBlank()) {
                    Text(
                        text = item.title.trim(),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (safeImage != null) Color.White else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!item.subtitle.isNullOrBlank()) {
                    Text(
                        text = item.subtitle.trim(),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (safeImage != null) Color.White.copy(alpha = 0.85f) else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (hasLink) {
                Spacer(Modifier.width(8.dp))
                Icon(
                    painter = painterResource(R.drawable.web_link),
                    contentDescription = "Open link",
                    tint = if (safeImage != null) Color.White else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun CuratedPlaylistCard(
    item: RemoteHomeItem,
    isLoading: Boolean,
    onClick: () -> Unit,
) {
    val safeImage = remember(item.imageUrl) { safeExternalUriOrNull(item.imageUrl)?.toString() }

    Column(
        modifier = Modifier
            .width(156.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f),
                shape = RoundedCornerShape(16.dp),
            )
            .clickable(enabled = !isLoading, onClick = onClick)
            .testTag("remote_playlist_card_${item.id.ifBlank { item.sortOrder.toString() }}"),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(112.dp)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            if (safeImage != null) {
                AsyncImage(
                    model = safeImage,
                    contentDescription = item.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    painter = painterResource(R.drawable.queue_music),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(36.dp),
                )
            }

            Surface(
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.65f),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp)
                    .size(34.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = Color.White,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = "Play curated playlist",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }

        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = item.title.ifBlank { "Curated Playlist" },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val secondary = item.subtitle?.trim()?.takeIf { it.isNotEmpty() }
                ?: if (item.songs.isNotEmpty()) "${item.songs.size} songs" else null
            if (secondary != null) {
                Text(
                    text = secondary,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
