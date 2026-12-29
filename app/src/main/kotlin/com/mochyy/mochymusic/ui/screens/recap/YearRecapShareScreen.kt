// YearRecapShareScreen.kt
//
// Preview & share screen for the vertical 1080x1920 "Mera ASL Beats Year" Story Card
// and on-device H.264 MP4 Recap Video. Reads real listening stats from RecapRepository
// (zero duplicate stats DB) and shares files via cacheDir + FileProvider (zero storage permission).

package com.mochyy.mochymusic.ui.screens.recap

import android.graphics.Bitmap
import android.net.Uri
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.navigation.NavController
import com.mochyy.mochymusic.LocalDatabase
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.ui.theme.InterFontFamily
import com.mochyy.mochymusic.ui.utils.stableSystemBars
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

private val TealAccent = Color(0xFF14B8A6)
private val PurpleAccent = Color(0xFF8B5CF6)
private val CardSurface = Color(0xFF101522)
private val MutedText = Color(0xFFCBD5E1)
private val SubtleBorder = Color.White.copy(alpha = 0.14f)

private enum class SharePreviewTab {
    IMAGE,
    VIDEO,
}

private sealed interface VideoUiState {
    data object Idle : VideoUiState
    data class Generating(val progress: Float) : VideoUiState
    data class Ready(val file: File, val uri: Uri, val durationMs: Long) : VideoUiState
    data class Error(val message: String) : VideoUiState
}

private fun recapStyle(
    size: Float,
    weight: FontWeight = FontWeight.Bold,
    color: Color = Color.White,
) = TextStyle(
    fontFamily = InterFontFamily,
    fontWeight = weight,
    fontSize = size.sp,
    color = color,
)

@Composable
fun YearRecapShareScreen(
    navController: NavController,
    year: Int,
) {
    val database = LocalDatabase.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val insets = WindowInsets.stableSystemBars.asPaddingValues()

    var shareState by remember(year) { mutableStateOf<YearRecapShareState>(YearRecapShareState.Loading) }
    var activeTab by remember { mutableStateOf(SharePreviewTab.IMAGE) }

    var artworkBundle by remember(year) { mutableStateOf<RecapArtworkBundle?>(null) }
    var videoPlan by remember(year) { mutableStateOf<RecapVideoPlan?>(null) }
    var cardBitmap by remember(year) { mutableStateOf<Bitmap?>(null) }
    var cardUri by remember(year) { mutableStateOf<Uri?>(null) }
    var cardError by remember(year) { mutableStateOf<String?>(null) }

    var videoState by remember(year) { mutableStateOf<VideoUiState>(VideoUiState.Idle) }
    var videoJob by remember { mutableStateOf<Job?>(null) }

    // Clean up owned bitmaps and cancel any running video encode when leaving the screen.
    DisposableEffect(Unit) {
        onDispose {
            videoJob?.cancel()
            cardBitmap?.takeIf { !it.isRecycled }?.recycle()
            artworkBundle?.recycle()
        }
    }

    // Load year stats from existing RecapRepository + most-played playlist from Room.
    LaunchedEffect(year) {
        shareState = YearRecapShareState.Loading
        cardError = null
        val range = StatsRange(StatsRange.Kind.Year, year)
        val stats = runCatching { RecapRepository.load(database, range) }.getOrNull()
        if (stats == null) {
            shareState = YearRecapShareState.Empty(YearRecapEmptyMessage)
            return@LaunchedEffect
        }

        val topPlaylist = runCatching {
            database.mostPlayedPlaylists(
                fromTimeStamp = range.start.toStoredMillis(),
                limit = 1,
                offset = 0,
                toTimeStamp = range.endExclusive.toStoredMillis(),
            ).firstOrNull()?.firstOrNull()
        }.getOrNull()

        val mapped = mapListeningStatsToShareData(
            stats = stats,
            mostPlayedPlaylist = topPlaylist?.title,
            mostPlayedPlaylistCoverUrl = topPlaylist?.thumbnails?.firstOrNull(),
        )
        shareState = mapped

        if (mapped is YearRecapShareState.Ready) {
            val loadedArtwork = YearRecapCardRenderer.loadArtworkBundle(context, mapped.data)
            artworkBundle?.recycle()
            artworkBundle = loadedArtwork

            val plan = buildPersonalizedVideoPlan(mapped.data, loadedArtwork.extractedColors)
            videoPlan = plan

            val rendered = runCatching {
                withContext(Dispatchers.Default) {
                    YearRecapCardRenderer.renderCardBitmap(mapped.data, loadedArtwork, plan.palette)
                }
            }.getOrNull()

            if (rendered != null) {
                cardBitmap?.takeIf { !it.isRecycled }?.recycle()
                cardBitmap = rendered
                runCatching {
                    YearRecapCardRenderer.saveCardPngToCache(context, rendered, year)
                }.onSuccess { (_, uri) ->
                    cardUri = uri
                }.onFailure { err ->
                    cardError = "Card save nahi ho paya (${err.javaClass.simpleName}). Dobara try karo."
                }
            } else {
                cardError = "Card render karne mein problem aayi."
            }
        }
    }

    fun startVideoGeneration() {
        val ready = shareState as? YearRecapShareState.Ready ?: return
        val bundle = artworkBundle ?: return
        val plan = videoPlan ?: buildPersonalizedVideoPlan(ready.data, bundle.extractedColors)
        videoJob?.cancel()
        videoState = VideoUiState.Generating(0.02f)

        videoJob = scope.launch {
            val result = YearRecapVideoEncoder.generateRecapVideo(
                context = context,
                data = ready.data,
                plan = plan,
                artwork = bundle,
                onProgress = { progress ->
                    videoState = VideoUiState.Generating(progress)
                },
            )
            videoState = when (result) {
                is YearRecapVideoResult.Success -> {
                    val uri = YearRecapCardRenderer.cacheUriForFile(context, result.file)
                    VideoUiState.Ready(result.file, uri, result.durationMs)
                }
                is YearRecapVideoResult.Error -> VideoUiState.Error(result.userMessage)
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xFF0A0F1D), Color(0xFF05070D), Color.Black),
                ),
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = insets.calculateTopPadding(), bottom = insets.calculateBottomPadding()),
        ) {
            // Top bar with >=48dp back button
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
            ) {
                IconButton(
                    onClick = { navController.popBackStack() },
                    modifier = Modifier.testTag("year_recap_back_button"),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.arrow_back),
                        contentDescription = "Back",
                        tint = Color.White,
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = YearRecapHeading,
                        style = recapStyle(19f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "$year · Story Share & Video",
                        style = recapStyle(12f, FontWeight.Medium, MutedText),
                    )
                }
                Box(
                    modifier = Modifier
                        .padding(end = 10.dp)
                        .clip(CircleShape)
                        .background(Brush.horizontalGradient(listOf(TealAccent.copy(alpha = 0.25f), PurpleAccent.copy(alpha = 0.25f))))
                        .border(1.dp, TealAccent.copy(alpha = 0.55f), CircleShape)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text("$year", style = recapStyle(13f, FontWeight.Bold, TealAccent))
                }
            }

            when (val state = shareState) {
                YearRecapShareState.Loading -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(color = TealAccent, strokeWidth = 3.dp)
                            Spacer(Modifier.height(14.dp))
                            Text(
                                text = "Tera $year recap ready ho raha hai...",
                                style = recapStyle(14f, FontWeight.Medium, MutedText),
                            )
                        }
                    }
                }

                is YearRecapShareState.Empty -> {
                    RecapEmptyState(
                        message = state.message,
                        onBack = { navController.popBackStack() },
                    )
                }

                is YearRecapShareState.Ready -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp, vertical = 6.dp),
                    ) {
                        // Image Card / Recap Video segmented tab switch
                        ShareModeToggle(
                            selected = activeTab,
                            onSelect = { activeTab = it },
                        )

                        Spacer(Modifier.height(16.dp))

                        AnimatedContent(
                            targetState = activeTab,
                            transitionSpec = { fadeIn() togetherWith fadeOut() },
                            label = "recapShareTab",
                        ) { tab ->
                            when (tab) {
                                SharePreviewTab.IMAGE -> {
                                    ImageCardTabContent(
                                        bitmap = cardBitmap,
                                        error = cardError,
                                        canShare = cardUri != null,
                                        onShare = {
                                            val uri = cardUri ?: return@ImageCardTabContent
                                            YearRecapCardRenderer.shareRecapFile(
                                                context = context,
                                                uri = uri,
                                                mimeType = "image/png",
                                                chooserTitle = "Share my $year ASL Beats Year",
                                                text = "Mera $year ASL Beats Year! Download: $YearRecapFooterDomain",
                                            )
                                        },
                                        onSwitchToVideo = { activeTab = SharePreviewTab.VIDEO },
                                    )
                                }

                                SharePreviewTab.VIDEO -> {
                                    VideoRecapTabContent(
                                        data = state.data,
                                        plan = videoPlan,
                                        videoState = videoState,
                                        onGenerate = ::startVideoGeneration,
                                        onCancel = {
                                            videoJob?.cancel()
                                            videoState = VideoUiState.Idle
                                        },
                                        onShare = { uri ->
                                            YearRecapCardRenderer.shareRecapFile(
                                                context = context,
                                                uri = uri,
                                                mimeType = "video/mp4",
                                                chooserTitle = "Share $year Recap Video",
                                                text = "Mera $year ASL Beats Video Recap! Download: $YearRecapFooterDomain",
                                            )
                                        },
                                        onFallbackToImage = { activeTab = SharePreviewTab.IMAGE },
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.height(24.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun ShareModeToggle(
    selected: SharePreviewTab,
    onSelect: (SharePreviewTab) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 420.dp)
            .clip(CircleShape)
            .background(CardSurface)
            .border(1.dp, SubtleBorder, CircleShape)
            .padding(4.dp),
    ) {
        ShareModePill(
            label = "Image Card",
            iconRes = R.drawable.image,
            selected = selected == SharePreviewTab.IMAGE,
            tag = "recap_tab_image",
            onClick = { onSelect(SharePreviewTab.IMAGE) },
            modifier = Modifier.weight(1f),
        )
        ShareModePill(
            label = "Recap Video",
            iconRes = R.drawable.slow_motion_video,
            selected = selected == SharePreviewTab.VIDEO,
            tag = "recap_tab_video",
            onClick = { onSelect(SharePreviewTab.VIDEO) },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ShareModePill(
    label: String,
    iconRes: Int,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bgBrush = if (selected) {
        Brush.horizontalGradient(listOf(TealAccent, PurpleAccent))
    } else {
        Brush.horizontalGradient(listOf(Color.Transparent, Color.Transparent))
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(48.dp)
            .clip(CircleShape)
            .background(bgBrush)
            .clickable(onClick = onClick)
            .testTag(tag),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = if (selected) Color.White else MutedText,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = label,
                style = recapStyle(13.5f, if (selected) FontWeight.Bold else FontWeight.SemiBold, if (selected) Color.White else MutedText),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun ImageCardTabContent(
    bitmap: Bitmap?,
    error: String?,
    canShare: Boolean,
    onShare: () -> Unit,
    onSwitchToVideo: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .widthIn(max = 310.dp)
                .fillMaxWidth()
                .aspectRatio(9f / 16f)
                .clip(RoundedCornerShape(26.dp))
                .background(CardSurface)
                .border(1.5.dp, Brush.linearGradient(listOf(TealAccent.copy(alpha = 0.6f), PurpleAccent.copy(alpha = 0.6f))), RoundedCornerShape(26.dp)),
        ) {
            if (bitmap != null && !bitmap.isRecycled) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = "Year Recap Share Card preview",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else if (error != null) {
                Text(
                    text = error,
                    style = recapStyle(13f, FontWeight.Medium, MutedText),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(24.dp),
                )
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = TealAccent, strokeWidth = 3.dp)
                    Spacer(Modifier.height(10.dp))
                    Text("Card ban raha hai...", style = recapStyle(13f, FontWeight.Medium, MutedText))
                }
            }
        }

        Spacer(Modifier.height(18.dp))

        Button(
            onClick = onShare,
            enabled = canShare,
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(containerColor = TealAccent, contentColor = Color(0xFF041412)),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 360.dp)
                .height(52.dp)
                .testTag("recap_share_image_button"),
        ) {
            Icon(painter = painterResource(R.drawable.share), contentDescription = null, modifier = Modifier.size(19.dp))
            Spacer(Modifier.width(8.dp))
            Text("Share Image Card", style = recapStyle(15f, FontWeight.Bold, Color(0xFF041412)))
        }

        Spacer(Modifier.height(10.dp))

        OutlinedButton(
            onClick = onSwitchToVideo,
            shape = CircleShape,
            border = BorderStroke(1.dp, PurpleAccent.copy(alpha = 0.7f)),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 360.dp)
                .height(48.dp)
                .testTag("recap_switch_to_video_button"),
        ) {
            Icon(painter = painterResource(R.drawable.slow_motion_video), contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Make Recap Video (MP4)", style = recapStyle(13.5f, FontWeight.SemiBold, Color.White))
        }

        Spacer(Modifier.height(8.dp))
        Text(
            text = "1080×1920 Story PNG · No storage permission needed",
            style = recapStyle(11.5f, FontWeight.Medium, MutedText.copy(alpha = 0.75f)),
        )
    }
}

@Composable
private fun VideoRecapTabContent(
    data: YearRecapCardData,
    plan: RecapVideoPlan?,
    videoState: VideoUiState,
    onGenerate: () -> Unit,
    onCancel: () -> Unit,
    onShare: (Uri) -> Unit,
    onFallbackToImage: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth(),
    ) {
        when (videoState) {
            VideoUiState.Idle -> {
                Surface(
                    shape = RoundedCornerShape(26.dp),
                    color = CardSurface,
                    border = BorderStroke(1.dp, SubtleBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 380.dp),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(22.dp),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(68.dp)
                                .clip(CircleShape)
                                .background(Brush.linearGradient(listOf(TealAccent.copy(alpha = 0.28f), PurpleAccent.copy(alpha = 0.35f)))),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.slow_motion_video),
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(34.dp),
                            )
                        }
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = "Personalized Year Recap Video",
                            style = recapStyle(18f),
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = plan?.highlightLabel ?: data.archetype.hinglishTagline,
                            style = recapStyle(13f, FontWeight.Medium, TealAccent),
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(12.dp))
                        val secs = ((plan?.totalDurationMs ?: 18_000L) / 1000L)
                        Text(
                            text = "Aapke real stats se on-device ~${secs}s vertical 1080×1920 MP4 banega. No server, no API key, no copyrighted audio.",
                            style = recapStyle(12.5f, FontWeight.Medium, MutedText),
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(14.dp))
                        SceneChipRow(plan = plan)
                        Spacer(Modifier.height(18.dp))
                        Button(
                            onClick = onGenerate,
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(containerColor = PurpleAccent, contentColor = Color.White),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                                .testTag("recap_generate_video_button"),
                        ) {
                            Icon(painter = painterResource(R.drawable.sparks), contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Generate Recap Video", style = recapStyle(15f))
                        }
                    }
                }
            }

            is VideoUiState.Generating -> {
                val pct = (videoState.progress * 100f).roundToInt().coerceIn(0, 100)
                Surface(
                    shape = RoundedCornerShape(26.dp),
                    color = CardSurface,
                    border = BorderStroke(1.dp, TealAccent.copy(alpha = 0.4f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 380.dp),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(26.dp),
                    ) {
                        CircularProgressIndicator(
                            progress = { videoState.progress.coerceIn(0f, 1f) },
                            color = TealAccent,
                            trackColor = Color.White.copy(alpha = 0.14f),
                            strokeWidth = 5.dp,
                            modifier = Modifier.size(72.dp),
                        )
                        Spacer(Modifier.height(16.dp))
                        Text("Video ban raha hai... $pct%", style = recapStyle(18f))
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "On-device H.264 render chal raha hai. Screen khuli rakho.",
                            style = recapStyle(12.5f, FontWeight.Medium, MutedText),
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(14.dp))
                        LinearProgressIndicator(
                            progress = { videoState.progress.coerceIn(0f, 1f) },
                            color = PurpleAccent,
                            trackColor = Color.White.copy(alpha = 0.12f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(CircleShape),
                        )
                        Spacer(Modifier.height(16.dp))
                        OutlinedButton(
                            onClick = onCancel,
                            shape = CircleShape,
                            border = BorderStroke(1.dp, SubtleBorder),
                            modifier = Modifier.height(48.dp).testTag("recap_cancel_video_button"),
                        ) {
                            Text("Cancel", style = recapStyle(13.5f, FontWeight.SemiBold, Color.White))
                        }
                    }
                }
            }

            is VideoUiState.Ready -> {
                Box(
                    modifier = Modifier
                        .widthIn(max = 300.dp)
                        .fillMaxWidth()
                        .aspectRatio(9f / 16f)
                        .clip(RoundedCornerShape(26.dp))
                        .background(Color.Black)
                        .border(1.5.dp, Brush.linearGradient(listOf(PurpleAccent, TealAccent)), RoundedCornerShape(26.dp)),
                ) {
                    RecapVideoPreviewPlayer(uri = videoState.uri)
                }

                Spacer(Modifier.height(16.dp))
                Text(
                    text = "${(videoState.durationMs / 1000L)}s · 1080×1920 MP4 (Silent — add your favorite music on Reels!)",
                    style = recapStyle(11.5f, FontWeight.Medium, MutedText),
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(14.dp))

                Button(
                    onClick = { onShare(videoState.uri) },
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = TealAccent, contentColor = Color(0xFF041412)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 360.dp)
                        .height(52.dp)
                        .testTag("recap_share_video_button"),
                ) {
                    Icon(painter = painterResource(R.drawable.share), contentDescription = null, modifier = Modifier.size(19.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Share Recap Video", style = recapStyle(15f, FontWeight.Bold, Color(0xFF041412)))
                }

                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = onGenerate,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, SubtleBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 360.dp)
                        .height(48.dp)
                        .testTag("recap_regenerate_video_button"),
                ) {
                    Icon(painter = painterResource(R.drawable.refresh), contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Regenerate", style = recapStyle(13.5f, FontWeight.SemiBold, Color.White))
                }
            }

            is VideoUiState.Error -> {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = Color(0xFF1F1220),
                    border = BorderStroke(1.dp, Color(0xFFFB7185).copy(alpha = 0.55f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 380.dp),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(22.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.error),
                            contentDescription = null,
                            tint = Color(0xFFFB7185),
                            modifier = Modifier.size(40.dp),
                        )
                        Spacer(Modifier.height(10.dp))
                        Text("Video nahi ban paya", style = recapStyle(17f))
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = videoState.message,
                            style = recapStyle(13f, FontWeight.Medium, MutedText),
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(16.dp))
                        Button(
                            onClick = onFallbackToImage,
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(containerColor = TealAccent, contentColor = Color(0xFF041412)),
                            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("recap_fallback_image_button"),
                        ) {
                            Text("Share Image Card Instead", style = recapStyle(14f, FontWeight.Bold, Color(0xFF041412)))
                        }
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = onGenerate,
                            shape = CircleShape,
                            border = BorderStroke(1.dp, SubtleBorder),
                            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("recap_retry_video_button"),
                        ) {
                            Text("Retry Video", style = recapStyle(13.5f, FontWeight.SemiBold, Color.White))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SceneChipRow(plan: RecapVideoPlan?) {
    val labels = plan?.scenes?.mapNotNull { scene ->
        when (scene.type) {
            RecapVideoSceneType.INTRO_TIME -> "Time Count-up"
            RecapVideoSceneType.TOP_SONGS -> "Top 3"
            RecapVideoSceneType.TOP_ARTIST -> "Top Artist"
            RecapVideoSceneType.PLAYLIST_SPOTLIGHT -> "Playlist"
            RecapVideoSceneType.TIME_OF_DAY -> "Peak Hour"
            RecapVideoSceneType.OUTRO -> "End Card"
        }
    } ?: listOf("Time Count-up", "Top 3", "Top Artist", "Peak Hour", "End Card")

    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        modifier = Modifier.fillMaxWidth(),
    ) {
        labels.take(4).forEach { chip ->
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.08f))
                    .border(1.dp, SubtleBorder, CircleShape)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Text(chip, style = recapStyle(10.5f, FontWeight.SemiBold, MutedText), maxLines = 1)
            }
        }
    }
}

@Composable
private fun RecapVideoPreviewPlayer(uri: Uri) {
    val context = LocalContext.current
    val player = remember(uri) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(uri))
            repeatMode = Player.REPEAT_MODE_ALL
            playWhenReady = true
            prepare()
        }
    }

    DisposableEffect(player) {
        onDispose {
            player.release()
        }
    }

    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                this.player = player
                useController = true
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
        },
        modifier = Modifier.fillMaxSize().fillMaxHeight(),
    )
}

@Composable
private fun RecapEmptyState(
    message: String,
    onBack: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = CardSurface,
            border = BorderStroke(1.dp, SubtleBorder),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 380.dp),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(28.dp),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(Brush.linearGradient(listOf(TealAccent.copy(alpha = 0.25f), PurpleAccent.copy(alpha = 0.25f)))),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.music_note),
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(34.dp),
                    )
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    text = message,
                    style = recapStyle(18f),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("recap_empty_state_text"),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Jaise hi tum gaane sunoge, yahan tumhara shareable Year Recap card aur video ban jayega.",
                    style = recapStyle(13f, FontWeight.Medium, MutedText),
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(20.dp))
                Button(
                    onClick = onBack,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = TealAccent, contentColor = Color(0xFF041412)),
                    modifier = Modifier.height(48.dp).testTag("recap_empty_back_button"),
                ) {
                    Text("Wapas jao", style = recapStyle(14f, FontWeight.Bold, Color(0xFF041412)))
                }
            }
        }
    }
}
