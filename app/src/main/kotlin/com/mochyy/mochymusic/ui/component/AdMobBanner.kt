package com.mochyy.mochymusic.ui.component

import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil3.compose.AsyncImage
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.LoadAdError
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.remote.LocalRemoteConfigRepository
import com.mochyy.mochymusic.remote.RemoteAdConfig
import com.mochyy.mochymusic.remote.RemoteAdPolicy
import com.mochyy.mochymusic.remote.RemoteCustomAd
import com.mochyy.mochymusic.remote.openExternalUrlSafely
import com.mochyy.mochymusic.remote.safeExternalUriOrNull
import timber.log.Timber

/**
 * Resolves only HTTPS external URLs for custom ad images.
 */
private fun safeHttpsUriOrNull(rawUrl: String?): String? {
    val uri = safeExternalUriOrNull(rawUrl) ?: return null
    return if (uri.scheme.equals("https", ignoreCase = true)) uri.toString() else null
}

/**
 * Custom (house) banner advertisement card served from Supabase `custom_ads`.
 */
@Composable
fun CustomBannerAd(
    ad: RemoteCustomAd,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val remoteRepo = LocalRemoteConfigRepository.current
    val safeImageUrl = remember(ad.imageUrl) { safeHttpsUriOrNull(ad.imageUrl) }
    val hasLink = remember(ad.linkUrl) { safeExternalUriOrNull(ad.linkUrl) != null }
    val buttonLabel = ad.buttonText?.trim()?.takeIf { it.isNotEmpty() }
        ?: stringResource(R.string.custom_ad_default_cta)

    LaunchedEffect(ad.id) {
        remoteRepo?.recordCustomAdImpression(ad.id)
    }

    val onAdClick: () -> Unit = {
        remoteRepo?.recordCustomAdClick(ad.id)
        if (hasLink) {
            openExternalUrlSafely(context, ad.linkUrl)
        }
    }

    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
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
                .padding(12.dp)
                .testTag("custom_banner_ad_${ad.id}"),
        ) {
            if (safeImageUrl != null) {
                AsyncImage(
                    model = safeImageUrl,
                    contentDescription = ad.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AdBadgeLabel()
                    Text(
                        text = ad.title.trim(),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!ad.body.isNullOrBlank()) {
                    Text(
                        text = ad.body.trim(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (hasLink || !ad.buttonText.isNullOrBlank()) {
                FilledTonalButton(
                    onClick = onAdClick,
                    enabled = hasLink,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .heightIn(min = 36.dp)
                        .testTag("custom_banner_ad_cta_${ad.id}"),
                ) {
                    Text(
                        text = buttonLabel,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * Custom (house) native advertisement card served from Supabase `custom_ads`.
 */
@Composable
fun CustomNativeAd(
    ad: RemoteCustomAd,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val remoteRepo = LocalRemoteConfigRepository.current
    val safeImageUrl = remember(ad.imageUrl) { safeHttpsUriOrNull(ad.imageUrl) }
    val hasLink = remember(ad.linkUrl) { safeExternalUriOrNull(ad.linkUrl) != null }
    val buttonLabel = ad.buttonText?.trim()?.takeIf { it.isNotEmpty() }
        ?: stringResource(R.string.custom_ad_default_cta)

    LaunchedEffect(ad.id) {
        remoteRepo?.recordCustomAdImpression(ad.id)
    }

    val onAdClick: () -> Unit = {
        remoteRepo?.recordCustomAdClick(ad.id)
        if (hasLink) {
            openExternalUrlSafely(context, ad.linkUrl)
        }
    }

    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .widthIn(max = 600.dp)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .border(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                    shape = RoundedCornerShape(20.dp),
                )
                .clickable(enabled = hasLink, onClick = onAdClick)
                .padding(14.dp)
                .testTag("custom_native_ad_${ad.id}"),
        ) {
            if (safeImageUrl != null) {
                AsyncImage(
                    model = safeImageUrl,
                    contentDescription = ad.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(148.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        AdBadgeLabel()
                        Text(
                            text = ad.title.trim(),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (!ad.body.isNullOrBlank()) {
                        Text(
                            text = ad.body.trim(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                if (hasLink || !ad.buttonText.isNullOrBlank()) {
                    Button(
                        onClick = onAdClick,
                        enabled = hasLink,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        modifier = Modifier
                            .heightIn(min = 40.dp)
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

@Composable
private fun AdBadgeLabel() {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(4.dp),
    ) {
        Text(
            text = stringResource(R.string.custom_ad_label),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
        )
    }
}

/**
 * Renders a native ad slot according to `ad_config` (`ad_source`, `ads_enabled`, `native_on`),
 * VIP status, and privacy notice acceptance.
 */
@Composable
fun RemoteNativeAdSlot(
    modifier: Modifier = Modifier,
    slotKey: String = "default",
) {
    if (LocalInspectionMode.current) return

    val remoteRepo = LocalRemoteConfigRepository.current ?: return
    val remoteSnapshot by remoteRepo.snapshot.collectAsState()
    val remoteUserState by remoteRepo.userState.collectAsState()
    val privacyAccepted by remoteRepo.privacyConsentAccepted.collectAsState()

    val adConfig = remoteSnapshot.adConfig
    val isVip = remoteUserState.vip
    if (!RemoteAdPolicy.isNativeEnabled(adConfig, isVip = isVip)) return

    val source = adConfig.adSource.trim().lowercase()
    val wantsCustom = source == "custom" || source == "both"
    if (!wantsCustom || !privacyAccepted) return

    val eligibleNativeAds = remember(remoteSnapshot.customAds) {
        remoteSnapshot.customAdsFor("native")
    }
    val chosenAd = remember(eligibleNativeAds, slotKey) {
        remoteSnapshot.pickWeighted(eligibleNativeAds)
    }

    if (chosenAd != null) {
        CustomNativeAd(
            ad = chosenAd,
            modifier = modifier,
        )
    }
}

/**
 * Adaptive Google AdMob banner (with custom house ad support via `ad_source`) wrapped cleanly
 * for Jetpack Compose.
 *
 * Uses [BoxWithConstraints] to compute the anchored adaptive banner width dynamically,
 * forwards lifecycle pause/resume/destroy events to [AdView], and collapses seamlessly
 * when offline, in Compose previews, when disabled via remote config, or if ad loading fails.
 */
@Composable
fun AdMobBanner(
    modifier: Modifier = Modifier,
    adUnitId: String = stringResource(R.string.admob_banner_unit_id),
) {
    if (LocalInspectionMode.current) return

    val remoteRepo = LocalRemoteConfigRepository.current
    val remoteSnapshot by (remoteRepo?.snapshot?.collectAsState() ?: remember { mutableStateOf(null) })
    val remoteUserState by (remoteRepo?.userState?.collectAsState() ?: remember { mutableStateOf(null) })
    val privacyAccepted by (remoteRepo?.privacyConsentAccepted?.collectAsState() ?: remember { mutableStateOf(false) })
    val adConfig = remoteSnapshot?.adConfig ?: RemoteAdConfig()
    val isVip = remoteUserState?.vip == true

    if (!RemoteAdPolicy.isBannerEnabled(adConfig, isVip = isVip)) return

    val source = adConfig.adSource.trim().lowercase()
    val eligibleCustomBanners = remember(remoteSnapshot?.customAds, privacyAccepted) {
        if (privacyAccepted && remoteSnapshot != null) {
            remoteSnapshot!!.customAdsFor("banner")
        } else {
            emptyList()
        }
    }
    val chosenCustomBanner = remember(eligibleCustomBanners) {
        remoteSnapshot?.pickWeighted(eligibleCustomBanners)
    }

    when (source) {
        "custom" -> {
            if (privacyAccepted && chosenCustomBanner != null) {
                CustomBannerAd(ad = chosenCustomBanner, modifier = modifier)
            }
            return
        }
        "both" -> {
            if (privacyAccepted && chosenCustomBanner != null) {
                CustomBannerAd(ad = chosenCustomBanner, modifier = modifier)
                return
            }
            // Fall through to AdMob when no custom banner is available
        }
    }

    val effectiveAdUnitId = RemoteAdPolicy.resolveBannerUnitId(adConfig, adUnitId)
    if (effectiveAdUnitId.isBlank()) return

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val bannerDescription = stringResource(R.string.ad_banner_content_description)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .testTag("admob_banner_container")
            .semantics { contentDescription = bannerDescription },
        contentAlignment = Alignment.Center,
    ) {
        val horizontalInsetDp = 16
        val availableWidthDp = (maxWidth.value.toInt() - horizontalInsetDp * 2)
            .coerceIn(320, 600)

        var isLoaded by remember(effectiveAdUnitId, availableWidthDp) { mutableStateOf(false) }
        var hasFailed by remember(effectiveAdUnitId, availableWidthDp) { mutableStateOf(false) }

        val adView = remember(context, effectiveAdUnitId, availableWidthDp) {
            runCatching {
                val adSize = AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(
                    context,
                    availableWidthDp,
                )
                AdView(context).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                    this.adUnitId = effectiveAdUnitId
                    setAdSize(adSize)
                    adListener = object : AdListener() {
                        override fun onAdLoaded() {
                            isLoaded = true
                            hasFailed = false
                        }

                        override fun onAdFailedToLoad(error: LoadAdError) {
                            Timber.d("AdMobBanner failed to load: code=%d msg=%s", error.code, error.message)
                            isLoaded = false
                            hasFailed = true
                        }
                    }
                    loadAd(AdRequest.Builder().build())
                }
            }.onFailure { throwable ->
                Timber.w(throwable, "AdMobBanner could not initialize AdView")
                hasFailed = true
            }.getOrNull()
        }

        if (adView == null || hasFailed) {
            DisposableEffect(adView) {
                onDispose {
                    runCatching { adView?.destroy() }
                }
            }
            return@BoxWithConstraints
        }

        DisposableEffect(lifecycleOwner, adView) {
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> runCatching { adView.resume() }
                    Lifecycle.Event.ON_PAUSE -> runCatching { adView.pause() }
                    else -> Unit
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
                runCatching { adView.destroy() }
            }
        }

        val containerModifier = if (isLoaded) {
            Modifier
                .widthIn(max = 600.dp)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
        } else {
            Modifier
                .widthIn(max = 600.dp)
                .fillMaxWidth()
                .wrapContentHeight()
        }

        Box(
            modifier = containerModifier,
            contentAlignment = Alignment.Center,
        ) {
            AndroidView(
                factory = { adView },
                modifier = Modifier
                    .fillMaxWidth()
                    .wrapContentHeight(),
            )
        }
    }
}
