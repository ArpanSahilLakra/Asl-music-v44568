package com.mochyy.mochymusic.ui.screens.vibe

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import com.mochyy.mochymusic.LocalPlayerConnection
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.extensions.toMediaItem
import com.mochyy.mochymusic.playback.queues.ListQueue
import com.mochyy.mochymusic.vibe.VibeAnalysisSource
import com.mochyy.mochymusic.vibe.VibeConfidence
import com.mochyy.mochymusic.vibe.VibeDiscoveryCategories
import com.mochyy.mochymusic.vibe.VibeProfile
import com.mochyy.mochymusic.vibe.VibeRecommendation
import com.mochyy.mochymusic.vibe.VibeSeedSong
import com.mochyy.mochymusic.vibe.VibeVisualMapper
import com.mochyy.mochymusic.viewmodels.VibeDiscoveryViewModel

const val ROUTE_FIND_THIS_VIBE = "find_this_vibe"

fun buildFindThisVibeRoute(
    songId: String? = null,
    title: String? = null,
    artist: String? = null,
    album: String? = null,
    thumbnailUrl: String? = null,
): String {
    if (songId.isNullOrBlank() && title.isNullOrBlank()) return ROUTE_FIND_THIS_VIBE
    val params = buildList {
        songId?.takeIf { it.isNotBlank() }?.let { add("songId=${android.net.Uri.encode(it)}") }
        title?.takeIf { it.isNotBlank() }?.let { add("title=${android.net.Uri.encode(it)}") }
        artist?.takeIf { it.isNotBlank() }?.let { add("artist=${android.net.Uri.encode(it)}") }
        album?.takeIf { it.isNotBlank() }?.let { add("album=${android.net.Uri.encode(it)}") }
        thumbnailUrl?.takeIf { it.isNotBlank() }?.let { add("thumb=${android.net.Uri.encode(it)}") }
    }
    return if (params.isEmpty()) ROUTE_FIND_THIS_VIBE else "$ROUTE_FIND_THIS_VIBE?${params.joinToString("&")}"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FindThisVibeScreen(
    navController: NavController,
    songId: String? = null,
    title: String? = null,
    artist: String? = null,
    album: String? = null,
    thumbnailUrl: String? = null,
    viewModel: VibeDiscoveryViewModel = hiltViewModel(),
) {
    val playerConnection = LocalPlayerConnection.current
    val nowPlayingMeta by playerConnection?.mediaMetadata?.collectAsState()
        ?: remember { mutableStateOf(null) }
    val uiState by viewModel.uiState.collectAsState()
    val savedVibes by viewModel.savedVibes.collectAsState()

    var showEditDialog by remember { mutableStateOf(false) }
    var showSavedDialog by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    val nowPlayingSeed = remember(nowPlayingMeta) {
        nowPlayingMeta?.let { meta ->
            VibeSeedSong(
                id = meta.id,
                title = meta.title,
                artist = meta.artists.joinToString(", ") { it.name }.ifBlank { "Unknown Artist" },
                album = meta.album?.title,
                durationSec = meta.duration,
                thumbnailUrl = meta.thumbnailUrl,
                isLocal = !meta.localUri.isNullOrBlank(),
            )
        }
    }

    LaunchedEffect(songId, title, artist, album, thumbnailUrl) {
        viewModel.initializeFromRoute(
            songId = songId,
            title = title,
            artist = artist,
            album = album,
            thumbnailUrl = thumbnailUrl,
            fallbackNowPlaying = nowPlayingSeed,
        )
    }

    LaunchedEffect(uiState.actionFeedback) {
        val message = uiState.actionFeedback ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        viewModel.clearFeedback()
    }

    val mappedVisual = remember(uiState.profile) {
        uiState.profile?.let { VibeVisualMapper.mapToVisualTheme(it) }
    }
    val primaryAccent by animateColorAsState(
        targetValue = Color(mappedVisual?.primaryColorArgb ?: 0xFF6366F1.toInt()),
        animationSpec = tween(550),
        label = "vibePrimaryAccent",
    )
    val secondaryAccent by animateColorAsState(
        targetValue = Color(mappedVisual?.secondaryColorArgb ?: 0xFFEC4899.toInt()),
        animationSpec = tween(550),
        label = "vibeSecondaryAccent",
    )

    Scaffold(
        containerColor = Color(0xFF05060B),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(primaryAccent.copy(alpha = 0.28f), Color(0xFF05060B)),
                        ),
                    )
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .padding(horizontal = 8.dp, vertical = 10.dp),
            ) {
                IconButton(
                    onClick = { navController.popBackStack() },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("vibe_back_button"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = Color.White,
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.find_this_vibe_title),
                        color = Color.White,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = stringResource(R.string.find_this_vibe_subtitle),
                        color = Color.White.copy(alpha = 0.68f),
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(
                    onClick = { showSavedDialog = true },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("vibe_saved_list_button"),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.star),
                        contentDescription = "Saved Vibes",
                        tint = if (savedVibes.isNotEmpty()) primaryAccent else Color.White.copy(alpha = 0.8f),
                        modifier = Modifier.size(22.dp),
                    )
                }
                IconButton(
                    onClick = { navController.navigate("living_lock_screen") },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("vibe_open_wallpaper_studio_button"),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.lock),
                        contentDescription = stringResource(R.string.living_lock_screen_title),
                        tint = Color.White.copy(alpha = 0.9f),
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter,
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 680.dp)
                    .navigationBarsPadding(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // 1. Seed song analysis card (or quick Now Playing prompt)
                item(key = "seed_analysis_card") {
                    SeedSongAnalysisCard(
                        seedSong = uiState.seedSong,
                        nowPlayingSeed = nowPlayingSeed,
                        profile = uiState.profile,
                        isAnalyzing = uiState.isAnalyzing,
                        primaryAccent = primaryAccent,
                        onAnalyzeNowPlaying = { seed -> viewModel.analyzeSeedSong(seed) },
                    )
                }

                // 2. Transparent fallback / offline notice if applicable
                if (!uiState.fallbackNotice.isNullOrBlank() || !uiState.catalogueWarning.isNullOrBlank()) {
                    item(key = "notices") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            uiState.fallbackNotice?.let { notice ->
                                InfoNoticeBanner(
                                    text = notice,
                                    accent = Color(0xFFF59E0B),
                                )
                            }
                            uiState.catalogueWarning?.let { warning ->
                                InfoNoticeBanner(
                                    text = warning,
                                    accent = Color(0xFF38BDF8),
                                )
                            }
                        }
                    }
                }

                // 3. Animated Vibe Profile Card
                uiState.profile?.let { profile ->
                    item(key = "vibe_profile_card") {
                        AnimatedVibeProfileCard(
                            profile = profile,
                            primaryAccent = primaryAccent,
                            secondaryAccent = secondaryAccent,
                            onEditClick = { showEditDialog = true },
                        )
                    }

                    // 4. Primary Action Controls
                    item(key = "vibe_actions") {
                        VibeActionsRow(
                            primaryAccent = primaryAccent,
                            secondaryAccent = secondaryAccent,
                            isSavingPlaylist = uiState.isSavingPlaylist,
                            hasRecommendations = uiState.recommendations.isNotEmpty(),
                            onUseAsWallpaper = {
                                viewModel.useCurrentVibeAsWallpaper()
                                navController.navigate("living_lock_screen")
                            },
                            onGeneratePlaylist = { viewModel.generatePlaylist() },
                            onSaveVibe = { viewModel.saveCurrentVibe() },
                            onRefresh = { viewModel.refreshRecommendations() },
                        )
                    }
                }

                // 5. 10 Dynamic Atmosphere Discovery Categories
                item(key = "atmosphere_categories") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Explore Atmospheres",
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(VibeDiscoveryCategories.All, key = { it.id }) { category ->
                                val selected = uiState.selectedCategoryId == category.id
                                val catVisual = remember(category.id) {
                                    VibeVisualMapper.mapToVisualTheme(category.toProfile())
                                }
                                val catColor = Color(catVisual.primaryColorArgb)
                                Column(
                                    modifier = Modifier
                                        .width(156.dp)
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(
                                            if (selected) catColor.copy(alpha = 0.24f)
                                            else Color.White.copy(alpha = 0.05f),
                                        )
                                        .border(
                                            width = if (selected) 1.5.dp else 1.dp,
                                            color = if (selected) catColor else Color.White.copy(alpha = 0.1f),
                                            shape = RoundedCornerShape(16.dp),
                                        )
                                        .clickable { viewModel.selectCategory(category) }
                                        .padding(12.dp)
                                        .testTag("vibe_category_${category.id}"),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box(
                                            modifier = Modifier
                                                .size(8.dp)
                                                .clip(CircleShape)
                                                .background(catColor),
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = category.primaryMood,
                                            color = catColor,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                    Text(
                                        text = category.name,
                                        color = Color.White,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = category.subtitle,
                                        color = Color.White.copy(alpha = 0.64f),
                                        fontSize = 11.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        lineHeight = 14.sp,
                                    )
                                }
                            }
                        }
                    }
                }

                // 6. Recommendations Header + Play All
                item(key = "recommendations_header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Matching Songs",
                                color = Color.White,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = if (uiState.recommendations.isNotEmpty()) {
                                    "${uiState.recommendations.size} real catalogue tracks ranked by emotional fit"
                                } else {
                                    "Ranked by mood, energy, tempo & atmosphere"
                                },
                                color = Color.White.copy(alpha = 0.6f),
                                fontSize = 12.sp,
                            )
                        }
                        if (uiState.recommendations.isNotEmpty() && playerConnection != null) {
                            OutlinedButton(
                                onClick = {
                                    val playable = uiState.recommendations.mapNotNull { it.songItem }
                                    if (playable.isNotEmpty()) {
                                        playerConnection.playQueue(
                                            ListQueue(
                                                title = uiState.profile?.vibeName ?: "Find This Vibe",
                                                items = playable.map { it.toMediaItem() },
                                                startIndex = 0,
                                            ),
                                        )
                                    }
                                },
                                shape = RoundedCornerShape(20.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("vibe_play_all_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.PlayArrow,
                                    contentDescription = "Play Vibe Queue",
                                    tint = primaryAccent,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Play Mix", color = Color.White, fontSize = 13.sp)
                            }
                        }
                    }
                }

                // 7. Loading / Error / Empty / Track list
                when {
                    uiState.isAnalyzing || uiState.isLoadingTracks -> {
                        item(key = "loading_state") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(Color.White.copy(alpha = 0.04f))
                                    .padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                CircularProgressIndicator(color = primaryAccent)
                                Text(
                                    text = if (uiState.isAnalyzing) {
                                        "Analyzing emotional atmosphere & audio signals..."
                                    } else {
                                        "Curating matching tracks across the catalogue..."
                                    },
                                    color = Color.White.copy(alpha = 0.8f),
                                    fontSize = 13.sp,
                                )
                            }
                        }
                    }

                    !uiState.errorMessage.isNullOrBlank() -> {
                        item(key = "error_state") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(Color(0xFF26121A))
                                    .border(1.dp, Color(0xFFF43F5E).copy(alpha = 0.45f), RoundedCornerShape(18.dp))
                                    .padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = uiState.errorMessage.orEmpty(),
                                    color = Color(0xFFFDA4AF),
                                    fontSize = 13.sp,
                                )
                                Button(
                                    onClick = { viewModel.refreshRecommendations() },
                                    colors = ButtonDefaults.buttonColors(containerColor = primaryAccent),
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text("Retry", color = Color.White)
                                }
                            }
                        }
                    }

                    uiState.recommendations.isEmpty() -> {
                        item(key = "empty_state") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(Color.White.copy(alpha = 0.04f))
                                    .padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "No matching tracks found yet",
                                    color = Color.White,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 15.sp,
                                )
                                Text(
                                    text = "Try broadening Genre Flexibility in Edit Vibe, picking an Atmosphere category above, or connecting online.",
                                    color = Color.White.copy(alpha = 0.68f),
                                    fontSize = 13.sp,
                                )
                            }
                        }
                    }

                    else -> {
                        itemsIndexed(
                            items = uiState.recommendations,
                            key = { _, item -> item.songId },
                        ) { index, rec ->
                            VibeRecommendationCard(
                                recommendation = rec,
                                primaryAccent = primaryAccent,
                                onClick = {
                                    val playable = uiState.recommendations.mapNotNull { it.songItem }
                                    val clickedIdx = playable.indexOfFirst { it.id == rec.songId }.coerceAtLeast(0)
                                    if (playable.isNotEmpty() && playerConnection != null) {
                                        playerConnection.playQueue(
                                            ListQueue(
                                                title = uiState.profile?.vibeName ?: "Find This Vibe",
                                                items = playable.map { it.toMediaItem() },
                                                startIndex = clickedIdx,
                                            ),
                                        )
                                    }
                                },
                                modifier = Modifier.testTag("vibe_track_card_$index"),
                            )
                        }

                        if (uiState.hasMore) {
                            item(key = "discover_more_footer") {
                                OutlinedButton(
                                    onClick = { viewModel.discoverMore() },
                                    enabled = !uiState.isLoadingMore,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 50.dp)
                                        .testTag("vibe_discover_more_button"),
                                ) {
                                    if (uiState.isLoadingMore) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            strokeWidth = 2.dp,
                                            color = primaryAccent,
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text("Discovering more...", color = Color.White)
                                    } else {
                                        Text(
                                            text = stringResource(R.string.vibe_discover_more),
                                            color = Color.White,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "bottom_spacer") {
                    Spacer(modifier = Modifier.height(72.dp))
                }
            }
        }
    }

    if (showEditDialog && uiState.profile != null) {
        EditVibeProfileDialog(
            profile = uiState.profile!!,
            accentColor = primaryAccent,
            onDismiss = { showEditDialog = false },
            onSave = { updated ->
                showEditDialog = false
                viewModel.updateProfile(updated)
            },
        )
    }

    if (showSavedDialog) {
        SavedVibesDialog(
            savedVibes = savedVibes,
            onDismiss = { showSavedDialog = false },
            onSelect = { viewModel.loadSavedVibe(it) },
            onDelete = { viewModel.deleteSavedVibe(it) },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SeedSongAnalysisCard(
    seedSong: VibeSeedSong?,
    nowPlayingSeed: VibeSeedSong?,
    profile: VibeProfile?,
    isAnalyzing: Boolean,
    primaryAccent: Color,
    onAnalyzeNowPlaying: (VibeSeedSong) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(Color.White.copy(alpha = 0.05f))
            .border(1.dp, primaryAccent.copy(alpha = 0.28f), RoundedCornerShape(20.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (seedSong != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(62.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(primaryAccent.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (!seedSong.thumbnailUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = seedSong.thumbnailUrl,
                            contentDescription = seedSong.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Icon(
                            painter = painterResource(R.drawable.music_note),
                            contentDescription = null,
                            tint = primaryAccent,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isAnalyzing) "ANALYZING SONG" else "SEED TRACK",
                        color = primaryAccent,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp,
                    )
                    Text(
                        text = seedSong.title,
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = listOfNotNull(
                            seedSong.artist.takeIf { it.isNotBlank() },
                            seedSong.album?.takeIf { it.isNotBlank() },
                        ).joinToString(" • "),
                        color = Color.White.copy(alpha = 0.7f),
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (profile != null) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    StatusBadge(
                        text = profile.analysisSource.label,
                        tint = if (profile.analysisSource == VibeAnalysisSource.METADATA_FALLBACK) {
                            Color(0xFFF59E0B)
                        } else {
                            Color(0xFF34D399)
                        },
                    )
                    StatusBadge(
                        text = "${profile.analysisConfidence.label} (${profile.confidenceScore}%)",
                        tint = when (profile.analysisConfidence) {
                            VibeConfidence.HIGH -> Color(0xFF34D399)
                            VibeConfidence.MEDIUM -> Color(0xFF38BDF8)
                            VibeConfidence.LOW -> Color(0xFFFBBF24)
                        },
                    )
                }
                if (profile.analysedSignals.isNotEmpty()) {
                    Text(
                        text = "Used signals: ${profile.analysedSignals.joinToString(", ")}",
                        color = Color.White.copy(alpha = 0.65f),
                        fontSize = 11.sp,
                    )
                }
                if (profile.missingSignals.isNotEmpty()) {
                    Text(
                        text = "Unavailable signals (not fabricated): ${profile.missingSignals.joinToString(", ")}",
                        color = Color.White.copy(alpha = 0.45f),
                        fontSize = 11.sp,
                    )
                }
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Atmosphere Discovery Mode",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                    )
                    Text(
                        text = if (nowPlayingSeed != null) {
                            "Currently playing: ${nowPlayingSeed.title}"
                        } else {
                            "Pick any atmosphere below or open Find This Vibe from a song menu."
                        },
                        color = Color.White.copy(alpha = 0.68f),
                        fontSize = 12.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (nowPlayingSeed != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = { onAnalyzeNowPlaying(nowPlayingSeed) },
                        colors = ButtonDefaults.buttonColors(containerColor = primaryAccent),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("vibe_analyze_now_playing_button"),
                    ) {
                        Text("Analyze Playing", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AnimatedVibeProfileCard(
    profile: VibeProfile,
    primaryAccent: Color,
    secondaryAccent: Color,
    onEditClick: () -> Unit,
) {
    val animatedEnergy by animateFloatAsState(
        targetValue = profile.energyScore / 100f,
        animationSpec = tween(650, easing = FastOutSlowInEasing),
        label = "vibeEnergyProgress",
    )
    val animatedIntensity by animateFloatAsState(
        targetValue = profile.emotionalIntensity / 100f,
        animationSpec = tween(750, easing = FastOutSlowInEasing),
        label = "vibeIntensityProgress",
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(
                Brush.linearGradient(
                    listOf(
                        primaryAccent.copy(alpha = 0.22f),
                        secondaryAccent.copy(alpha = 0.14f),
                        Color(0xFF0C0F1C),
                    ),
                ),
            )
            .border(1.dp, primaryAccent.copy(alpha = 0.42f), RoundedCornerShape(22.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "VIBE PROFILE",
                    color = primaryAccent,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.2.sp,
                )
                Text(
                    text = profile.vibeName,
                    color = Color.White,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.ExtraBold,
                )
            }
            OutlinedButton(
                onClick = onEditClick,
                shape = RoundedCornerShape(14.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("vibe_edit_profile_button"),
            ) {
                Icon(
                    painter = painterResource(R.drawable.edit),
                    contentDescription = "Edit Vibe Profile",
                    tint = Color.White,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Edit", color = Color.White, fontSize = 13.sp)
            }
        }

        if (profile.atmosphereDescription.isNotBlank()) {
            Text(
                text = profile.atmosphereDescription,
                color = Color.White.copy(alpha = 0.82f),
                fontSize = 13.sp,
                lineHeight = 18.sp,
            )
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            StatusBadge(text = profile.primaryMood, tint = primaryAccent)
            StatusBadge(text = profile.secondaryMood, tint = secondaryAccent)
            StatusBadge(text = profile.tempoPreference.label, tint = Color(0xFF38BDF8))
            StatusBadge(text = profile.genreFlexibility.label, tint = Color(0xFFA78BFA))
            if (!profile.languagePreference.equals("Any", ignoreCase = true)) {
                StatusBadge(text = profile.languagePreference, tint = Color(0xFF34D399))
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            VibeScoreMeter(
                label = "Energy",
                score = profile.energyScore,
                progress = animatedEnergy,
                color = primaryAccent,
                modifier = Modifier.weight(1f),
            )
            VibeScoreMeter(
                label = "Emotion",
                score = profile.emotionalIntensity,
                progress = animatedIntensity,
                color = secondaryAccent,
                modifier = Modifier.weight(1f),
            )
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            profile.atmosphereTags.forEach { tag ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.White.copy(alpha = 0.08f))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    Text(
                        text = "#$tag",
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 12.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun VibeScoreMeter(
    label: String,
    score: Int,
    progress: Float,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(text = label, color = Color.White.copy(alpha = 0.72f), fontSize = 12.sp)
            Text(text = "$score/100", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        LinearProgressIndicator(
            progress = { progress.coerceIn(0f, 1f) },
            color = color,
            trackColor = Color.White.copy(alpha = 0.12f),
            modifier = Modifier
                .fillMaxWidth()
                .height(7.dp)
                .clip(RoundedCornerShape(4.dp)),
        )
    }
}

@Composable
private fun VibeActionsRow(
    primaryAccent: Color,
    secondaryAccent: Color,
    isSavingPlaylist: Boolean,
    hasRecommendations: Boolean,
    onUseAsWallpaper: () -> Unit,
    onGeneratePlaylist: () -> Unit,
    onSaveVibe: () -> Unit,
    onRefresh: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(
            onClick = onUseAsWallpaper,
            colors = ButtonDefaults.buttonColors(containerColor = primaryAccent),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 50.dp)
                .testTag("vibe_use_as_wallpaper_button"),
        ) {
            Icon(
                painter = painterResource(R.drawable.lock),
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.vibe_use_as_wallpaper),
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onGeneratePlaylist,
                enabled = hasRecommendations && !isSavingPlaylist,
                shape = RoundedCornerShape(14.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier
                    .weight(1.2f)
                    .heightIn(min = 48.dp)
                    .testTag("vibe_generate_playlist_button"),
            ) {
                Icon(
                    painter = painterResource(R.drawable.playlist_add),
                    contentDescription = null,
                    tint = secondaryAccent,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (isSavingPlaylist) "Saving..." else stringResource(R.string.vibe_generate_playlist),
                    color = Color.White,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            OutlinedButton(
                onClick = onSaveVibe,
                shape = RoundedCornerShape(14.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier
                    .weight(0.95f)
                    .heightIn(min = 48.dp)
                    .testTag("vibe_save_button"),
            ) {
                Icon(
                    painter = painterResource(R.drawable.star),
                    contentDescription = null,
                    tint = Color(0xFFFBBF24),
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.vibe_save),
                    color = Color.White,
                    fontSize = 12.sp,
                    maxLines = 1,
                )
            }

            OutlinedButton(
                onClick = onRefresh,
                shape = RoundedCornerShape(14.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("vibe_refresh_button"),
            ) {
                Icon(
                    painter = painterResource(R.drawable.refresh),
                    contentDescription = stringResource(R.string.vibe_refresh),
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun VibeRecommendationCard(
    recommendation: VibeRecommendation,
    primaryAccent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pct = (recommendation.matchScore * 100f).toInt().coerceIn(1, 99)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = 0.05f))
            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(primaryAccent.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            if (!recommendation.thumbnailUrl.isNullOrBlank()) {
                AsyncImage(
                    model = recommendation.thumbnailUrl,
                    contentDescription = recommendation.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    painter = painterResource(R.drawable.music_note),
                    contentDescription = null,
                    tint = primaryAccent,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = recommendation.title,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(primaryAccent.copy(alpha = 0.22f))
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = "$pct% match",
                        color = primaryAccent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            Text(
                text = listOfNotNull(
                    recommendation.artist.takeIf { it.isNotBlank() },
                    recommendation.album?.takeIf { it.isNotBlank() },
                ).joinToString(" • "),
                color = Color.White.copy(alpha = 0.66f),
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = recommendation.matchExplanation,
                color = Color.White.copy(alpha = 0.82f),
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 15.sp,
            )
        }
    }
}

@Composable
private fun StatusBadge(
    text: String,
    tint: Color,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(tint.copy(alpha = 0.16f))
            .border(1.dp, tint.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
            .padding(horizontal = 9.dp, vertical = 4.dp),
    ) {
        Text(
            text = text,
            color = tint,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun InfoNoticeBanner(
    text: String,
    accent: Color,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(accent.copy(alpha = 0.12f))
            .border(1.dp, accent.copy(alpha = 0.32f), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Icon(
            painter = painterResource(R.drawable.info),
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = text,
            color = Color.White.copy(alpha = 0.86f),
            fontSize = 12.sp,
            lineHeight = 16.sp,
        )
    }
}
