package com.mochyy.mochymusic.ui.component

import android.content.Context
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.view.TextureView
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.getSystemService
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Size
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.constants.DataSaverKey
import com.mochyy.mochymusic.remote.LocalRemoteConfigRepository
import com.mochyy.mochymusic.remote.RemoteCustomAd
import com.mochyy.mochymusic.utils.rememberPreference
import timber.log.Timber

private const val AD_VIDEO_MIN_BUFFER_MS = 1_500
private const val AD_VIDEO_MAX_BUFFER_MS = 5_000
private const val AD_VIDEO_BUFFER_FOR_PLAYBACK_MS = 1_000
private const val AD_VIDEO_BUFFER_AFTER_REBUFFER_MS = 1_500
private const val AD_VIDEO_MAX_BUFFER_BYTES = 2 * 1024 * 1024

private fun isWifiConnected(context: Context): Boolean {
    val cm = context.getSystemService<ConnectivityManager>() ?: return false
    val active = cm.activeNetwork ?: return false
    val caps = cm.getNetworkCapabilities(active) ?: return false
    return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
}

private fun isSystemDataSaverBlocking(context: Context): Boolean {
    val cm = context.getSystemService<ConnectivityManager>() ?: return false
    return cm.isActiveNetworkMetered &&
        cm.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
}

/**
 * Video ads may only autoplay on Wi-Fi or when Data Saver is off.
 */
@Composable
internal fun rememberCanAutoPlayAdVideo(): Boolean {
    val context = LocalContext.current
    val (dataSaverEnabled) = rememberPreference(DataSaverKey, defaultValue = false)
    var isOnWifi by remember(context) { mutableStateOf(isWifiConnected(context)) }
    var systemDataSaver by remember(context) { mutableStateOf(isSystemDataSaverBlocking(context)) }

    DisposableEffect(context) {
        val cm = context.getSystemService<ConnectivityManager>()
        if (cm == null) return@DisposableEffect onDispose {}
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                isOnWifi = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                systemDataSaver = isSystemDataSaverBlocking(context)
            }

            override fun onLost(network: Network) {
                isOnWifi = isWifiConnected(context)
                systemDataSaver = isSystemDataSaverBlocking(context)
            }
        }
        runCatching { cm.registerDefaultNetworkCallback(callback) }
        onDispose { runCatching { cm.unregisterNetworkCallback(callback) } }
    }

    if (com.mochyy.mochymusic.core.device.LiteMode.isEnabled) return false
    return isOnWifi || (!dataSaverEnabled && !systemDataSaver)
}

/**
 * Lightweight, self-contained video ad player using a dedicated Media3 [ExoPlayer] instance.
 *
 * - Never touches or pauses the app's music player.
 * - Does NOT request audio focus while muted (`handleAudioFocus = false`).
 * - Requests `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` only when the user explicitly taps Unmute,
 *   and abandons it immediately when muted, paused, or disposed.
 * - Plays only while visibly on screen, lifecycle-resumed, and allowed by Wi-Fi / Data Saver rules.
 * - Invokes [onVideoUnavailable] on playback failure or Data Saver restriction so the caller can
 *   fall back to the large image/gradient card.
 */
@OptIn(UnstableApi::class)
@Composable
fun CustomVideoAd(
    ad: RemoteCustomAd,
    modifier: Modifier = Modifier,
    loop: Boolean = true,
    allowAudioUnmute: Boolean = true,
    showAdBadge: Boolean = true,
    muteButtonAlignment: Alignment = Alignment.TopEnd,
    onVideoUnavailable: () -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val remoteRepo = LocalRemoteConfigRepository.current
    val isMusicPlaying by (remoteRepo?.isPlaying?.collectAsState() ?: remember { mutableStateOf(false) })
    val canAutoPlay = rememberCanAutoPlayAdVideo()
    val safeVideoUrl = remember(ad.videoUrl) { safeHttpsAdUrlOrNull(ad.videoUrl) }
    val safePosterUrl = remember(ad.imageUrl) { safeHttpsAdUrlOrNull(ad.imageUrl) }
    val latestOnUnavailable by rememberUpdatedState(onVideoUnavailable)

    if (safeVideoUrl == null || !canAutoPlay) {
        LaunchedEffect(safeVideoUrl, canAutoPlay) {
            latestOnUnavailable()
        }
        return
    }

    var isResumed by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    var isVisibleOnScreen by remember { mutableStateOf(true) }
    var firstFrameRendered by remember(ad.id, safeVideoUrl) { mutableStateOf(false) }
    var hasError by remember(ad.id, safeVideoUrl) { mutableStateOf(false) }

    // Always start muted when unmute is disallowed or while user music is playing;
    // otherwise respect ad.muted (which defaults to true).
    var isMuted by remember(ad.id, safeVideoUrl, allowAudioUnmute) {
        mutableStateOf(if (!allowAudioUnmute || isMusicPlaying) true else ad.muted)
    }
    var userRequestedUnmute by remember(ad.id, safeVideoUrl) { mutableStateOf(false) }

    if (hasError) {
        LaunchedEffect(hasError) {
            latestOnUnavailable()
        }
        return
    }

    // Track transient ducking audio focus strictly for user-initiated unmute.
    val audioManager = remember(context) { context.getSystemService<AudioManager>() }
    val focusHolder = remember(ad.id) {
        object {
            var request: AudioFocusRequest? = null
            var legacyGranted: Boolean = false
            val listener = AudioManager.OnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS ||
                    change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                ) {
                    isMuted = true
                    userRequestedUnmute = false
                }
            }

            fun requestDucking() {
                val am = audioManager ?: return
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    if (request != null) return
                    val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                        .setAudioAttributes(
                            PlatformAudioAttributes.Builder()
                                .setUsage(PlatformAudioAttributes.USAGE_MEDIA)
                                .setContentType(PlatformAudioAttributes.CONTENT_TYPE_MOVIE)
                                .build(),
                        )
                        .setOnAudioFocusChangeListener(listener)
                        .build()
                    val result = runCatching { am.requestAudioFocus(req) }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
                    if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                        request = req
                    }
                } else {
                    if (legacyGranted) return
                    @Suppress("DEPRECATION")
                    val result = runCatching {
                        am.requestAudioFocus(
                            listener,
                            AudioManager.STREAM_MUSIC,
                            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
                        )
                    }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
                    legacyGranted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                }
            }

            fun abandon() {
                val am = audioManager ?: return
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    request?.let { req ->
                        runCatching { am.abandonAudioFocusRequest(req) }
                    }
                    request = null
                } else if (legacyGranted) {
                    @Suppress("DEPRECATION")
                    runCatching { am.abandonAudioFocus(listener) }
                    legacyGranted = false
                }
            }
        }
    }

    val aspectRatioFrame = remember(context) {
        AspectRatioFrameLayout(context).apply {
            layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        }
    }

    val exoPlayer = remember(context, safeVideoUrl, loop) {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                AD_VIDEO_MIN_BUFFER_MS,
                AD_VIDEO_MAX_BUFFER_MS,
                AD_VIDEO_BUFFER_FOR_PLAYBACK_MS,
                AD_VIDEO_BUFFER_AFTER_REBUFFER_MS,
            )
            .setTargetBufferBytes(AD_VIDEO_MAX_BUFFER_BYTES)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val attrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        ExoPlayer.Builder(context)
            .setLoadControl(loadControl)
            .setAudioAttributes(attrs, /* handleAudioFocus = */ false)
            .build()
            .apply {
                repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                volume = 0f
                setMediaItem(MediaItem.fromUri(safeVideoUrl))
                prepare()
            }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> isResumed = true
                Lifecycle.Event.ON_PAUSE -> isResumed = false
                Lifecycle.Event.ON_STOP -> {
                    isResumed = false
                    focusHolder.abandon()
                    runCatching {
                        exoPlayer.playWhenReady = false
                        exoPlayer.stop()
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    DisposableEffect(exoPlayer, aspectRatioFrame) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    val ratio = (videoSize.width * videoSize.pixelWidthHeightRatio) / videoSize.height.toFloat()
                    if (ratio.isFinite() && ratio > 0f) {
                        aspectRatioFrame.setAspectRatio(ratio)
                    }
                }
            }

            override fun onRenderedFirstFrame() {
                firstFrameRendered = true
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED && !loop) {
                    focusHolder.abandon()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Timber.d(error, "CustomVideoAd failed to play video for ad=%s", ad.id)
                focusHolder.abandon()
                hasError = true
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            focusHolder.abandon()
            runCatching {
                exoPlayer.clearVideoSurface()
                exoPlayer.release()
            }
        }
    }

    val shouldPlay = isResumed && isVisibleOnScreen && !hasError

    LaunchedEffect(exoPlayer, shouldPlay) {
        exoPlayer.playWhenReady = shouldPlay
        if (!shouldPlay) {
            focusHolder.abandon()
        } else if (allowAudioUnmute && userRequestedUnmute && !isMuted) {
            focusHolder.requestDucking()
        }
    }

    LaunchedEffect(exoPlayer, isMuted, allowAudioUnmute, userRequestedUnmute, shouldPlay) {
        val effectiveMuted = !allowAudioUnmute || isMuted
        exoPlayer.volume = if (effectiveMuted) 0f else 1f
        if (!effectiveMuted && userRequestedUnmute && shouldPlay) {
            focusHolder.requestDucking()
        } else {
            focusHolder.abandon()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .onGloballyPositioned { coords ->
                isVisibleOnScreen = if (coords.isAttached) {
                    val bounds = coords.boundsInWindow()
                    bounds.width > 1f && bounds.height > 1f
                } else {
                    false
                }
            }
            .testTag("custom_video_ad_${ad.id}"),
    ) {
        if (!firstFrameRendered && safePosterUrl != null) {
            val posterRequest = remember(context, safePosterUrl) {
                ImageRequest.Builder(context)
                    .data(safePosterUrl)
                    .size(Size.ORIGINAL)
                    .crossfade(200)
                    .build()
            }
            AsyncImage(
                model = posterRequest,
                contentDescription = ad.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }

        AndroidView(
            factory = { viewContext ->
                if (aspectRatioFrame.childCount == 0) {
                    val textureView = TextureView(viewContext).apply {
                        layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
                    }
                    aspectRatioFrame.addView(textureView)
                    exoPlayer.setVideoTextureView(textureView)
                }
                aspectRatioFrame
            },
            update = { frame ->
                val textureView = frame.getChildAt(0) as? TextureView
                if (textureView != null) {
                    exoPlayer.setVideoTextureView(textureView)
                }
            },
            modifier = Modifier.fillMaxSize(),
        )

        if (showAdBadge) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp),
            ) {
                AdBadgeLabel(onDarkMedia = true)
            }
        }

        if (allowAudioUnmute) {
            val muteDescription = stringResource(
                if (isMuted) R.string.custom_ad_unmute else R.string.custom_ad_mute,
            )
            IconButton(
                onClick = {
                    val nextMuted = !isMuted
                    isMuted = nextMuted
                    userRequestedUnmute = !nextMuted
                    if (nextMuted) {
                        focusHolder.abandon()
                    } else if (shouldPlay) {
                        focusHolder.requestDucking()
                    }
                },
                modifier = Modifier
                    .align(muteButtonAlignment)
                    .padding(4.dp)
                    .size(48.dp)
                    .testTag("custom_video_ad_mute_${ad.id}"),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.58f)),
                ) {
                    Icon(
                        painter = painterResource(
                            if (isMuted) R.drawable.volume_off else R.drawable.volume_up,
                        ),
                        contentDescription = muteDescription,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}
