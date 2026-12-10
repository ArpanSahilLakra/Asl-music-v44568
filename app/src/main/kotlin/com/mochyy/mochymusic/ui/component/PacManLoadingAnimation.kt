package com.mochyy.mochymusic.ui.component

import android.provider.Settings
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.mochyy.mochymusic.R

/**
 * Reusable Pac-Man style loading/buffering indicator drawn purely on Compose Canvas.
 *
 * - Pac-Man moves across a row of dots while opening/closing its mouth and eating dots in a loop.
 * - Uses Material theme colors (`primary` for Pac-Man, `onSurfaceVariant` for dots) by default.
 * - Zero allocations inside `onDraw`.
 * - Automatically stops its animation when the lifecycle is not resumed, and renders a static
 *   dots indicator when the system "Remove animations" setting (`ANIMATOR_DURATION_SCALE == 0f`)
 *   is enabled.
 */
@Composable
fun PacmanLoader(
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
    color: Color = MaterialTheme.colorScheme.primary,
    dotColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    dotCount: Int = 4,
    contentDescription: String = stringResource(R.string.pacman_loading_desc),
) {
    val context = LocalContext.current
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val animationsDisabled = remember(context, lifecycleState) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }
    val shouldAnimate = !animationsDisabled &&
        !com.mochyy.mochymusic.core.device.LiteMode.isEnabled &&
        !com.mochyy.mochymusic.ui.utils.AppMotion.shouldSkipHeavyAnimations &&
        lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val trackWidth = size * 4.2f

    if (shouldAnimate) {
        AnimatedPacmanCanvas(
            modifier = modifier
                .width(trackWidth)
                .height(size)
                .testTag("pacman_loader")
                .semantics { this.contentDescription = contentDescription },
            color = color,
            dotColor = dotColor,
            dotCount = dotCount,
        )
    } else {
        StaticDotsCanvas(
            modifier = modifier
                .width(trackWidth)
                .height(size)
                .testTag("pacman_loader_static")
                .semantics { this.contentDescription = contentDescription },
            color = color,
            dotColor = dotColor,
            dotCount = dotCount,
        )
    }
}

@Composable
private fun AnimatedPacmanCanvas(
    modifier: Modifier,
    color: Color,
    dotColor: Color,
    dotCount: Int,
) {
    val transition = rememberInfiniteTransition(label = "pacmanLoader")

    // Mouth opens and closes continuously as Pac-Man moves across the track
    val mouthAngle by transition.animateFloat(
        initialValue = 4f,
        targetValue = 40f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 190, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pacmanMouth",
    )

    // Pac-Man travels from left to right along the row of dots, looping cleanly
    val travelProgress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1350, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "pacmanTravel",
    )

    Canvas(modifier = modifier) {
        val radius = (this.size.height * 0.44f).coerceAtLeast(3f)
        val diameter = radius * 2f
        val centerY = this.size.height * 0.5f
        val startX = radius + 2f
        val endX = (this.size.width - radius - 2f).coerceAtLeast(startX + 1f)
        val pacX = startX + travelProgress * (endX - startX)

        val count = dotCount.coerceAtLeast(2)
        val firstDotX = startX + radius * 1.15f
        val lastDotX = endX
        val dotSpan = (lastDotX - firstDotX).coerceAtLeast(1f)
        val dotStep = if (count > 1) dotSpan / (count - 1) else 0f
        val dotRadius = (radius * 0.22f).coerceAtLeast(1.8f)
        val eatEdgeX = pacX + radius * 0.12f

        for (i in 0 until count) {
            val dotX = firstDotX + i * dotStep
            if (dotX <= eatEdgeX) continue
            val eatFade = ((dotX - eatEdgeX) / (radius * 0.55f)).coerceIn(0f, 1f)
            drawCircle(
                color = dotColor.copy(alpha = (dotColor.alpha * 0.85f * eatFade).coerceIn(0f, 1f)),
                radius = dotRadius,
                center = Offset(dotX, centerY),
            )
        }

        drawArc(
            color = color,
            startAngle = mouthAngle,
            sweepAngle = 360f - mouthAngle * 2f,
            useCenter = true,
            topLeft = Offset(pacX - radius, centerY - radius),
            size = Size(diameter, diameter),
        )
    }
}

@Composable
private fun StaticDotsCanvas(
    modifier: Modifier,
    color: Color,
    dotColor: Color,
    dotCount: Int,
) {
    Canvas(modifier = modifier) {
        val radius = (this.size.height * 0.44f).coerceAtLeast(3f)
        val centerY = this.size.height * 0.5f
        val count = dotCount.coerceAtLeast(3)
        val dotRadius = (radius * 0.26f).coerceAtLeast(2f)
        val spacing = dotRadius * 3.6f
        val totalSpan = spacing * (count - 1)
        val startX = (this.size.width - totalSpan) * 0.5f

        for (i in 0 until count) {
            drawCircle(
                color = if (i == 0) color else dotColor.copy(alpha = (dotColor.alpha * 0.72f).coerceIn(0f, 1f)),
                radius = dotRadius,
                center = Offset(startX + i * spacing, centerY),
            )
        }
    }
}

/**
 * Compatibility wrapper delegating to [PacmanLoader] using Material theme colors.
 */
@Composable
fun PacManLoadingAnimation(
    modifier: Modifier = Modifier,
    pacManColor: Color = MaterialTheme.colorScheme.primary,
    pelletColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    height: Dp = 24.dp,
    pelletCount: Int = 4,
    contentDescriptionText: String = stringResource(R.string.pacman_loading_desc),
) {
    PacmanLoader(
        modifier = modifier,
        size = height,
        color = pacManColor,
        dotColor = pelletColor,
        dotCount = pelletCount,
        contentDescription = contentDescriptionText,
    )
}

/**
 * Compact inline Pac-Man buffering indicator for the player bar.
 * Shown only while ExoPlayer is in STATE_BUFFERING for > ~400 ms.
 */
@Composable
fun PacManBufferingIndicator(
    modifier: Modifier = Modifier,
    label: String = stringResource(R.string.player_buffering_label),
    textStyle: TextStyle = MaterialTheme.typography.labelMedium,
    textColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    pacManColor: Color = MaterialTheme.colorScheme.primary,
    pelletColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier.testTag("player_buffering_pacman"),
    ) {
        PacmanLoader(
            size = 16.dp,
            color = pacManColor,
            dotColor = pelletColor,
            dotCount = 3,
            contentDescription = stringResource(R.string.pacman_loading_desc),
        )
        Text(
            text = label,
            style = textStyle,
            color = textColor,
            maxLines = 1,
        )
    }
}

/**
 * Centered Pac-Man loading banner with optional label for search and home loading states.
 */
@Composable
fun PacManLoadingBanner(
    modifier: Modifier = Modifier,
    label: String = stringResource(R.string.searching_label),
    pacManColor: Color = MaterialTheme.colorScheme.primary,
    pelletColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    textColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier.padding(vertical = 12.dp),
    ) {
        PacmanLoader(
            size = 26.dp,
            color = pacManColor,
            dotColor = pelletColor,
            dotCount = 4,
            contentDescription = stringResource(R.string.pacman_loading_desc),
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = textColor,
            maxLines = 1,
        )
    }
}
