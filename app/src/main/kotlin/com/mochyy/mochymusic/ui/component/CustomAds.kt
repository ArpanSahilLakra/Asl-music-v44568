package com.mochyy.mochymusic.ui.component

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Size
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.remote.LocalRemoteConfigRepository
import com.mochyy.mochymusic.remote.RemoteAdPolicy
import com.mochyy.mochymusic.remote.RemoteCustomAd
import com.mochyy.mochymusic.remote.openExternalUrlSafely
import com.mochyy.mochymusic.remote.safeExternalUriOrNull
import kotlinx.coroutines.delay

private const val IMPRESSION_VISIBLE_DELAY_MS = 1_000L

/**
 * Resolves only HTTPS external URLs for custom ad images and videos.
 */
internal fun safeHttpsAdUrlOrNull(rawUrl: String?): String? {
    val uri = safeExternalUriOrNull(rawUrl) ?: return null
    return if (uri.scheme.equals("https", ignoreCase = true)) uri.toString() else null
}

/**
 * Tracks screen visibility and lifecycle resume state, firing a single `impression`
 * event only after the ad has remained visibly on screen for ~1 second.
 */
@Composable
private fun rememberAdVisibilityTracker(adId: String): Modifier {
    val remoteRepo = LocalRemoteConfigRepository.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var isVisibleOnScreen by remember(adId) { mutableStateOf(false) }
    var isResumed by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> isResumed = true
                Lifecycle.Event.ON_PAUSE -> isResumed = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(adId, isVisibleOnScreen, isResumed) {
        if (!isVisibleOnScreen || !isResumed) return@LaunchedEffect
        delay(IMPRESSION_VISIBLE_DELAY_MS)
        remoteRepo?.recordCustomAdImpression(adId)
    }

    return Modifier.onGloballyPositioned { coords ->
        isVisibleOnScreen = if (coords.isAttached) {
            val bounds = coords.boundsInWindow()
            bounds.width > 1f && bounds.height > 1f
        } else {
            false
        }
    }
}

@Composable
internal fun AdBadgeLabel(
    onDarkMedia: Boolean = false,
) {
    Surface(
        color = if (onDarkMedia) {
            Color.Black.copy(alpha = 0.62f)
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        },
        shape = RoundedCornerShape(6.dp),
    ) {
        Text(
            text = stringResource(R.string.custom_ad_label),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            fontSize = 10.sp,
            color = if (onDarkMedia) Color.White else MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun CustomAdMediaSurface(
    ad: RemoteCustomAd,
    allowAudioUnmute: Boolean,
    muteButtonAlignment: Alignment = Alignment.TopEnd,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val safeImageUrl = remember(ad.imageUrl) { safeHttpsAdUrlOrNull(ad.imageUrl) }
    var videoUnavailable by remember(ad.id, ad.videoUrl) { mutableStateOf(false) }
    val showVideo = ad.isVideoAd && !videoUnavailable

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        when {
            showVideo -> {
                CustomVideoAd(
                    ad = ad,
                    loop = true,
                    allowAudioUnmute = allowAudioUnmute,
                    showAdBadge = false,
                    muteButtonAlignment = muteButtonAlignment,
                    onVideoUnavailable = { videoUnavailable = true },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            safeImageUrl != null -> {
                val request = remember(context, safeImageUrl) {
                    ImageRequest.Builder(context)
                        .data(safeImageUrl)
                        .size(Size.ORIGINAL)
                        .crossfade(200)
                        .build()
                }
                AsyncImage(
                    model = request,
                    contentDescription = ad.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            else -> {
                CustomAdGradientArt(modifier = Modifier.fillMaxSize())
            }
        }
    }
}

@Composable
private fun CustomAdGradientArt(
    modifier: Modifier = Modifier,
) {
    val primaryContainer = MaterialTheme.colorScheme.primaryContainer
    val tertiaryContainer = MaterialTheme.colorScheme.tertiaryContainer
    val secondaryContainer = MaterialTheme.colorScheme.secondaryContainer
    val primary = MaterialTheme.colorScheme.primary
    val tertiary = MaterialTheme.colorScheme.tertiary

    Box(
        modifier = modifier.background(
            Brush.linearGradient(
                colors = listOf(
                    primaryContainer,
                    secondaryContainer,
                    tertiaryContainer,
                ),
            ),
        ),
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 12.dp, end = 24.dp)
                .size(120.dp)
                .clip(CircleShape)
                .background(primary.copy(alpha = 0.16f)),
        )
        Box(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(bottom = 8.dp, start = 16.dp)
                .size(96.dp)
                .clip(CircleShape)
                .background(tertiary.copy(alpha = 0.16f)),
        )
    }
}

/**
 * Large full-width custom banner ad card (`banner`, `home_top`, `search_top`, `library`, `player_bottom`).
 *
 * Uses a 16:9 media canvas (or 21:9 for `player_bottom`) with rounded 16dp corners,
 * `ContentScale.Crop`, a dark bottom gradient scrim for title/body/CTA, and a top-start "Ad" badge.
 * Falls back to a rich Material 3 gradient card when no image or video is available.
 */
@Composable
fun CustomBannerAd(
    ad: RemoteCustomAd,
    modifier: Modifier = Modifier,
    aspectRatio: Float = 16f / 9f,
    allowAudioUnmute: Boolean = true,
    compact: Boolean = false,
) {
    val context = LocalContext.current
    val remoteRepo = LocalRemoteConfigRepository.current
    val safeImageUrl = remember(ad.imageUrl) { safeHttpsAdUrlOrNull(ad.imageUrl) }
    val hasLink = remember(ad.linkUrl) { safeExternalUriOrNull(ad.linkUrl) != null }
    val buttonLabel = ad.buttonText?.trim()?.takeIf { it.isNotEmpty() }
        ?: stringResource(R.string.custom_ad_default_cta)
    var videoUnavailable by remember(ad.id, ad.videoUrl) { mutableStateOf(false) }
    val hasVisualMedia = (ad.isVideoAd && !videoUnavailable) || safeImageUrl != null
    val visibilityModifier = rememberAdVisibilityTracker(ad.id)

    val onAdClick: () -> Unit = {
        remoteRepo?.recordCustomAdClick(ad.id)
        if (hasLink) {
            openExternalUrlSafely(context, ad.linkUrl)
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .then(visibilityModifier),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = 600.dp)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(16.dp))
                .aspectRatio(aspectRatio)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .border(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f),
                    shape = RoundedCornerShape(16.dp),
                )
                .clickable(enabled = hasLink, onClick = onAdClick)
                .testTag("custom_banner_ad_${ad.id}"),
        ) {
            when {
                ad.isVideoAd && !videoUnavailable -> {
                    CustomVideoAd(
                        ad = ad,
                        loop = true,
                        allowAudioUnmute = allowAudioUnmute,
                        showAdBadge = false,
                        muteButtonAlignment = Alignment.TopEnd,
                        onVideoUnavailable = { videoUnavailable = true },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                safeImageUrl != null -> {
                    val request = remember(context, safeImageUrl) {
                        ImageRequest.Builder(context)
                            .data(safeImageUrl)
                            .size(Size.ORIGINAL)
                            .crossfade(200)
                            .build()
                    }
                    AsyncImage(
                        model = request,
                        contentDescription = ad.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                else -> {
                    CustomAdGradientArt(modifier = Modifier.fillMaxSize())
                }
            }

            // Bottom gradient scrim for readable text over photography/video.
            if (hasVisualMedia) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colorStops = arrayOf(
                                    0.0f to Color.Black.copy(alpha = 0.16f),
                                    0.42f to Color.Transparent,
                                    0.72f to Color.Black.copy(alpha = 0.58f),
                                    1.0f to Color.Black.copy(alpha = 0.84f),
                                ),
                            ),
                        ),
                )
            }

            // Top-start "Ad" label.
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(12.dp),
            ) {
                AdBadgeLabel(onDarkMedia = hasVisualMedia)
            }

            // Title, body, and CTA overlaid at bottom.
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = if (compact) 10.dp else 14.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = ad.title.trim(),
                        style = if (compact) {
                            MaterialTheme.typography.titleSmall
                        } else {
                            MaterialTheme.typography.titleMedium
                        },
                        fontWeight = FontWeight.Bold,
                        color = if (hasVisualMedia) {
                            Color.White
                        } else {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        },
                        maxLines = if (compact) 1 else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!ad.body.isNullOrBlank()) {
                        Text(
                            text = ad.body.trim(),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (hasVisualMedia) {
                                Color.White.copy(alpha = 0.88f)
                            } else {
                                MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                            },
                            maxLines = if (compact) 1 else 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                if (hasLink || !ad.buttonText.isNullOrBlank()) {
                    FilledTonalButton(
                        onClick = onAdClick,
                        enabled = hasLink,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(
                            horizontal = if (compact) 12.dp else 16.dp,
                            vertical = if (compact) 6.dp else 8.dp,
                        ),
                        colors = if (hasVisualMedia) {
                            ButtonDefaults.filledTonalButtonColors(
                                containerColor = Color.White,
                                contentColor = Color(0xFF121212),
                            )
                        } else {
                            ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            )
                        },
                        modifier = Modifier
                            .heightIn(min = 40.dp)
                            .testTag("custom_banner_ad_cta_${ad.id}"),
                    ) {
                        Text(
                            text = buttonLabel,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Large full-width custom native advertisement card (`native`, `search_list`).
 *
 * Shows a full-width 16:9 image/video (or Material 3 gradient hero) at the top of the card
 * with the "Ad" badge, followed by title, body, and CTA button below inside the same rounded card.
 */
@Composable
fun CustomNativeAd(
    ad: RemoteCustomAd,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val remoteRepo = LocalRemoteConfigRepository.current
    val hasLink = remember(ad.linkUrl) { safeExternalUriOrNull(ad.linkUrl) != null }
    val buttonLabel = ad.buttonText?.trim()?.takeIf { it.isNotEmpty() }
        ?: stringResource(R.string.custom_ad_default_cta)
    val visibilityModifier = rememberAdVisibilityTracker(ad.id)

    val onAdClick: () -> Unit = {
        remoteRepo?.recordCustomAdClick(ad.id)
        if (hasLink) {
            openExternalUrlSafely(context, ad.linkUrl)
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .then(visibilityModifier),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 600.dp)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .border(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                    shape = RoundedCornerShape(16.dp),
                )
                .clickable(enabled = hasLink, onClick = onAdClick)
                .testTag("custom_native_ad_${ad.id}"),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f),
            ) {
                CustomAdMediaSurface(
                    ad = ad,
                    allowAudioUnmute = true,
                    muteButtonAlignment = Alignment.TopEnd,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp),
                ) {
                    AdBadgeLabel(onDarkMedia = true)
                }
            }

            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
            ) {
                Text(
                    text = ad.title.trim(),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!ad.body.isNullOrBlank()) {
                    Text(
                        text = ad.body.trim(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (hasLink || !ad.buttonText.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Button(
                        onClick = onAdClick,
                        enabled = hasLink,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("custom_native_ad_cta_${ad.id}"),
                    ) {
                        Text(
                            text = buttonLabel,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Full-screen custom interstitial advertisement (`interstitial`).
 *
 * Displays full-width media in the top 60% of the screen, title/body/CTA in the bottom 40%,
 * a clearly visible Skip/Close button after `skip_after_seconds` (default 5s), and supports
 * closing via the system Back button.
 */
@Composable
fun CustomInterstitialAd(
    ad: RemoteCustomAd,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val remoteRepo = LocalRemoteConfigRepository.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val hasLink = remember(ad.linkUrl) { safeExternalUriOrNull(ad.linkUrl) != null }
    val buttonLabel = ad.buttonText?.trim()?.takeIf { it.isNotEmpty() }
        ?: stringResource(R.string.custom_ad_default_cta)
    val visibilityModifier = rememberAdVisibilityTracker(ad.id)

    var secondsRemaining by remember(ad.id) { mutableIntStateOf(ad.effectiveSkipAfterSeconds) }
    var isResumed by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> isResumed = true
                Lifecycle.Event.ON_PAUSE -> isResumed = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(ad.id, isResumed) {
        while (secondsRemaining > 0 && isResumed) {
            delay(1_000L)
            secondsRemaining = (secondsRemaining - 1).coerceAtLeast(0)
        }
    }

    // Always allow closing via the Back button.
    BackHandler(enabled = true) {
        onDismiss()
    }

    val onAdClick: () -> Unit = {
        remoteRepo?.recordCustomAdClick(ad.id)
        if (hasLink) {
            openExternalUrlSafely(context, ad.linkUrl)
            onDismiss()
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = modifier
            .fillMaxSize()
            .then(visibilityModifier)
            .testTag("custom_interstitial_ad_${ad.id}"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // Top 60% full-width media showcase.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.6f)
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .clickable(enabled = hasLink, onClick = onAdClick),
            ) {
                CustomAdMediaSurface(
                    ad = ad,
                    allowAudioUnmute = true,
                    muteButtonAlignment = Alignment.BottomEnd,
                    modifier = Modifier.fillMaxSize(),
                )

                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(14.dp),
                ) {
                    AdBadgeLabel(onDarkMedia = true)
                }

                // Skip / Close control in top-end corner.
                val canSkip = secondsRemaining <= 0
                Surface(
                    onClick = { if (canSkip) onDismiss() },
                    enabled = canSkip,
                    shape = RoundedCornerShape(999.dp),
                    color = Color.Black.copy(alpha = 0.68f),
                    contentColor = Color.White,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
                        .heightIn(min = 48.dp)
                        .testTag("custom_interstitial_skip_button"),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        if (canSkip) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.custom_ad_close),
                                tint = Color.White,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = stringResource(R.string.custom_ad_close),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                            )
                        } else {
                            Text(
                                text = stringResource(R.string.custom_ad_skip_in, secondsRemaining),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White.copy(alpha = 0.92f),
                            )
                        }
                    }
                }
            }

            // Bottom 40% copy and primary CTA.
            Column(
                verticalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.4f)
                    .padding(horizontal = 24.dp, vertical = 16.dp),
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = ad.title.trim(),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!ad.body.isNullOrBlank()) {
                        Text(
                            text = ad.body.trim(),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 600.dp)
                        .align(Alignment.CenterHorizontally),
                ) {
                    if (hasLink || !ad.buttonText.isNullOrBlank()) {
                        Button(
                            onClick = onAdClick,
                            enabled = hasLink,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .testTag("custom_interstitial_ad_cta_${ad.id}"),
                        ) {
                            Text(
                                text = buttonLabel,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    if (secondsRemaining <= 0) {
                        TextButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("custom_interstitial_dismiss_text"),
                        ) {
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = stringResource(R.string.custom_ad_skip),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Renders a placement-specific custom ad slot (`home_top`, `search_top`, `search_list`,
 * `library`, `player_bottom`, `banner`, or `native`) honoring `ads_enabled`, per-type switches,
 * `ad_source`, VIP bypass, privacy notice acceptance, and per-ad daily frequency caps.
 */
@Composable
fun RemoteCustomPlacementAdSlot(
    placement: String,
    slotKey: String,
    modifier: Modifier = Modifier,
) {
    if (LocalInspectionMode.current) return

    val remoteRepo = LocalRemoteConfigRepository.current ?: return
    val remoteSnapshot by remoteRepo.snapshot.collectAsState()
    val remoteUserState by remoteRepo.userState.collectAsState()
    val privacyAccepted by remoteRepo.privacyConsentAccepted.collectAsState()

    val adConfig = remoteSnapshot.adConfig
    val isVip = remoteUserState.vip
    val normalizedPlacement = placement.trim().lowercase()
    val isNativeStyle = normalizedPlacement == RemoteCustomAd.Placement.NATIVE ||
        normalizedPlacement == RemoteCustomAd.Placement.SEARCH_LIST

    val enabledByType = if (isNativeStyle) {
        RemoteAdPolicy.isNativeEnabled(adConfig, isVip = isVip)
    } else {
        RemoteAdPolicy.isBannerEnabled(adConfig, isVip = isVip)
    }
    if (!enabledByType) return

    val source = adConfig.adSource.trim().lowercase()
    val wantsCustom = source == "custom" || source == "both"
    if (!wantsCustom || !privacyAccepted) return

    // Pick once per snapshot/slot using current daily caps so an already-shown card never
    // vanishes mid-view when its own 1-second impression increments the counter.
    val chosenAd = remember(remoteSnapshot.customAds, normalizedPlacement, slotKey) {
        val eligible = remoteRepo.filterEligibleCustomAds(
            remoteSnapshot.customAdsFor(normalizedPlacement),
        )
        remoteSnapshot.pickWeighted(eligible)
    } ?: return

    when (normalizedPlacement) {
        RemoteCustomAd.Placement.NATIVE,
        RemoteCustomAd.Placement.SEARCH_LIST,
        -> CustomNativeAd(
            ad = chosenAd,
            modifier = modifier,
        )
        RemoteCustomAd.Placement.PLAYER_BOTTOM -> CustomBannerAd(
            ad = chosenAd,
            modifier = modifier,
            aspectRatio = 21f / 9f,
            allowAudioUnmute = false,
            compact = true,
        )
        else -> CustomBannerAd(
            ad = chosenAd,
            modifier = modifier,
            aspectRatio = 16f / 9f,
            allowAudioUnmute = true,
            compact = false,
        )
    }
}
