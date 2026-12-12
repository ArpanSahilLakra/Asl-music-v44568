package com.mochyy.mochymusic.ui.screens.auth

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.EaseInOutSine
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.annotation.DrawableRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.ui.theme.InterFontFamily
import com.mochyy.mochymusic.ui.theme.bbhBartle
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.sin

private val LoginObsidian = Color(0xFF06070D)
private val LoginDeepMidnight = Color(0xFF0B0E1A)
private val LoginElectricViolet = Color(0xFF8B5CF6)
private val LoginNeonMagenta = Color(0xFFEC4899)
private val LoginCyanPulse = Color(0xFF22D3EE)
private val LoginGlassSurface = Color(0xCC121526)
private val LoginGlassBorder = Color(0x38FFFFFF)
private val LoginSubtleText = Color(0xFFB4BCD3)
private val LoginErrorBg = Color(0x38EF4444)
private val LoginErrorBorder = Color(0x80F87171)
private val LoginErrorText = Color(0xFFFCA5A5)

/**
 * Full-screen, edge-to-edge animated login page for ASL Beats.
 * Supports Google Sign-In exclusively via Credential Manager + Firebase Auth.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AslBeatsLoginScreen(
    isSigningIn: Boolean,
    errorMessage: String?,
    onSignInWithGoogle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val infiniteTransition = rememberInfiniteTransition(label = "asl_login_motion")

    // Subtle breathing motion on the aurora backdrop
    val backdropScale by infiniteTransition.animateFloat(
        initialValue = 1.04f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 9000, easing = EaseInOutSine),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "backdrop_scale",
    )
    val backdropShiftY by infiniteTransition.animateFloat(
        initialValue = -14f,
        targetValue = 14f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 11000, easing = EaseInOutSine),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "backdrop_shift_y",
    )

    // Continuous waveform phase
    val wavePhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "wave_phase",
    )

    // Rotating luminous ring around emblem
    val ringRotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 12000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "ring_rotation",
    )

    // Sonar beat pulse (0..1)
    val pulseProgress by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "pulse_progress",
    )

    // Subtle shimmer sweep across the Google button halo
    val buttonHaloRotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 6000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "button_halo_rotation",
    )

    // Staggered spring entrance reveals
    var showHero by remember { mutableStateOf(false) }
    var showHeadline by remember { mutableStateOf(false) }
    var showPills by remember { mutableStateOf(false) }
    var showCta by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        showHero = true
        delay(110L)
        showHeadline = true
        delay(110L)
        showPills = true
        delay(110L)
        showCta = true
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(LoginObsidian)
            .testTag("asl_login_screen"),
    ) {
        // 1. Bespoke breathing liquid-silk aurora backdrop
        Image(
            painter = painterResource(R.drawable.img_login_aurora_backdrop_1796994767261),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = backdropScale
                    scaleY = backdropScale
                    translationY = backdropShiftY
                    alpha = 0.88f
                },
        )

        // 2. Vertical luxury obsidian scrim for crisp legibility at top & bottom
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colorStops = arrayOf(
                            0.0f to LoginObsidian.copy(alpha = 0.35f),
                            0.42f to LoginDeepMidnight.copy(alpha = 0.52f),
                            0.68f to LoginObsidian.copy(alpha = 0.90f),
                            1.0f to LoginObsidian,
                        ),
                    ),
                ),
        )

        // 3. Live harmonic soundwave ribbons drawn smoothly on Canvas
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val centerY = h * 0.43f

            fun drawHarmonicWave(
                amplitude: Float,
                frequency: Float,
                phaseShift: Float,
                yOffset: Float,
                strokeWidth: Float,
                colors: List<Color>,
            ) {
                val path = Path()
                val steps = 72
                for (i in 0..steps) {
                    val t = i.toFloat() / steps
                    val x = t * w
                    val envelope = sin(t * PI).toFloat()
                    val y = centerY + yOffset +
                        sin(t * frequency * 2f * PI + wavePhase + phaseShift).toFloat() * amplitude * envelope
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(
                    path = path,
                    brush = Brush.horizontalGradient(colors = colors),
                    style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
                )
            }

            drawHarmonicWave(
                amplitude = h * 0.032f,
                frequency = 1.6f,
                phaseShift = 0f,
                yOffset = -10.dp.toPx(),
                strokeWidth = 2.2.dp.toPx(),
                colors = listOf(
                    Color.Transparent,
                    LoginCyanPulse.copy(alpha = 0.48f),
                    LoginElectricViolet.copy(alpha = 0.56f),
                    LoginNeonMagenta.copy(alpha = 0.42f),
                    Color.Transparent,
                ),
            )
            drawHarmonicWave(
                amplitude = h * 0.022f,
                frequency = 2.3f,
                phaseShift = 1.7f,
                yOffset = 8.dp.toPx(),
                strokeWidth = 1.6.dp.toPx(),
                colors = listOf(
                    Color.Transparent,
                    LoginNeonMagenta.copy(alpha = 0.36f),
                    LoginCyanPulse.copy(alpha = 0.42f),
                    Color.Transparent,
                ),
            )
            drawHarmonicWave(
                amplitude = h * 0.015f,
                frequency = 3.1f,
                phaseShift = 3.2f,
                yOffset = 22.dp.toPx(),
                strokeWidth = 1.2.dp.toPx(),
                colors = listOf(
                    Color.Transparent,
                    LoginElectricViolet.copy(alpha = 0.30f),
                    LoginCyanPulse.copy(alpha = 0.25f),
                    Color.Transparent,
                ),
            )
        }

        // 4. Foreground adaptive content respecting status bar & navigation bar insets
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            val isCompactHeight = maxHeight < 660.dp

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .heightIn(min = maxHeight)
                    .padding(horizontal = 24.dp, vertical = if (isCompactHeight) 16.dp else 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                // Top live status pill
                AnimatedVisibility(
                    visible = showHero,
                    enter = fadeIn(tween(420)) + slideInVertically(
                        animationSpec = spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessLow),
                        initialOffsetY = { -it / 2 },
                    ),
                ) {
                    LiveEqualizerBadge(wavePhase = wavePhase)
                }

                Spacer(Modifier.height(if (isCompactHeight) 18.dp else 32.dp))

                // Center Hero: Pulsing Vinyl Emblem + Editorial Brand Title + Feature Pills
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 460.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    AnimatedVisibility(
                        visible = showHero,
                        enter = fadeIn(tween(500)) + slideInVertically(
                            animationSpec = spring(
                                dampingRatio = 0.72f,
                                stiffness = Spring.StiffnessMediumLow,
                            ),
                            initialOffsetY = { it / 4 },
                        ),
                    ) {
                        PulsingSoundEmblem(
                            ringRotation = ringRotation,
                            pulseProgress = pulseProgress,
                            wavePhase = wavePhase,
                            compact = isCompactHeight,
                        )
                    }

                    Spacer(Modifier.height(if (isCompactHeight) 20.dp else 28.dp))

                    AnimatedVisibility(
                        visible = showHeadline,
                        enter = fadeIn(tween(450)) + slideInVertically(
                            animationSpec = spring(
                                dampingRatio = 0.78f,
                                stiffness = Spring.StiffnessMediumLow,
                            ),
                            initialOffsetY = { it / 3 },
                        ),
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.app_name),
                                style = TextStyle(
                                    fontFamily = bbhBartle,
                                    fontSize = if (isCompactHeight) 32.sp else 38.sp,
                                    letterSpacing = 1.2.sp,
                                    brush = Brush.linearGradient(
                                        colors = listOf(
                                            Color.White,
                                            Color(0xFFE0E7FF),
                                            LoginCyanPulse,
                                        ),
                                    ),
                                ),
                                textAlign = TextAlign.Center,
                            )

                            Text(
                                text = stringResource(R.string.login_hero_tagline),
                                fontFamily = InterFontFamily,
                                fontWeight = FontWeight.Medium,
                                fontSize = if (isCompactHeight) 15.sp else 16.sp,
                                lineHeight = 23.sp,
                                color = LoginSubtleText,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 8.dp),
                            )
                        }
                    }

                    Spacer(Modifier.height(if (isCompactHeight) 20.dp else 28.dp))

                    AnimatedVisibility(
                        visible = showPills,
                        enter = fadeIn(tween(450)) + slideInVertically(
                            animationSpec = spring(
                                dampingRatio = 0.8f,
                                stiffness = Spring.StiffnessMediumLow,
                            ),
                            initialOffsetY = { it / 2 },
                        ),
                    ) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                        ) {
                            LoginFeaturePill(
                                iconRes = R.drawable.equalizer,
                                label = stringResource(R.string.login_pill_audio),
                                tint = LoginCyanPulse,
                            )
                            LoginFeaturePill(
                                iconRes = R.drawable.lyrics,
                                label = stringResource(R.string.login_pill_lyrics),
                                tint = LoginNeonMagenta,
                            )
                            LoginFeaturePill(
                                iconRes = R.drawable.cloud,
                                label = stringResource(R.string.login_pill_sync),
                                tint = LoginElectricViolet,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(if (isCompactHeight) 24.dp else 44.dp))

                // Bottom Action Card — ONLY Google Sign-In
                AnimatedVisibility(
                    visible = showCta,
                    enter = fadeIn(tween(450)) + slideInVertically(
                        animationSpec = spring(
                            dampingRatio = 0.78f,
                            stiffness = Spring.StiffnessMediumLow,
                        ),
                        initialOffsetY = { it / 2 },
                    ),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 440.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        // Inline animated error banner if sign-in fails or is cancelled
                        AnimatedVisibility(
                            visible = !errorMessage.isNullOrBlank(),
                            enter = fadeIn(tween(220)) + expandVertically(),
                            exit = fadeOut(tween(180)) + shrinkVertically(),
                        ) {
                            Surface(
                                color = LoginErrorBg,
                                shape = RoundedCornerShape(16.dp),
                                border = BorderStroke(1.dp, LoginErrorBorder),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("asl_login_error_banner"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Warning,
                                        contentDescription = null,
                                        tint = LoginErrorText,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Text(
                                        text = errorMessage.orEmpty(),
                                        fontFamily = InterFontFamily,
                                        fontSize = 13.sp,
                                        lineHeight = 18.sp,
                                        color = LoginErrorText,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }

                        // Primary luminous Google Sign-In CTA
                        TrendingGoogleSignInButton(
                            isSigningIn = isSigningIn,
                            haloRotation = buttonHaloRotation,
                            onClick = onSignInWithGoogle,
                        )

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(top = 2.dp, bottom = 4.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.sparks),
                                contentDescription = null,
                                tint = LoginCyanPulse.copy(alpha = 0.85f),
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = stringResource(R.string.login_sync_footnote),
                                fontFamily = InterFontFamily,
                                fontSize = 12.sp,
                                color = LoginSubtleText.copy(alpha = 0.78f),
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveEqualizerBadge(wavePhase: Float) {
    Surface(
        color = LoginGlassSurface,
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, LoginGlassBorder),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            MiniAnimatedEqualizer(wavePhase = wavePhase)
            Text(
                text = stringResource(R.string.login_badge_label),
                fontFamily = InterFontFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 11.sp,
                letterSpacing = 1.1.sp,
                color = Color.White.copy(alpha = 0.9f),
            )
        }
    }
}

@Composable
private fun MiniAnimatedEqualizer(wavePhase: Float) {
    Canvas(modifier = Modifier.size(width = 22.dp, height = 14.dp)) {
        val barCount = 4
        val gap = 2.5.dp.toPx()
        val barWidth = (size.width - gap * (barCount - 1)) / barCount
        val colors = listOf(LoginCyanPulse, LoginElectricViolet, LoginNeonMagenta, LoginCyanPulse)

        for (i in 0 until barCount) {
            val factor = 0.30f + 0.70f * ((sin(wavePhase * 2f + i * 1.15f) + 1f) / 2f)
            val barHeight = (size.height * factor).coerceAtLeast(3.dp.toPx())
            val x = i * (barWidth + gap)
            val y = (size.height - barHeight) / 2f
            drawRoundRect(
                color = colors[i % colors.size],
                topLeft = Offset(x, y),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
            )
        }
    }
}

@Composable
private fun PulsingSoundEmblem(
    ringRotation: Float,
    pulseProgress: Float,
    wavePhase: Float,
    compact: Boolean,
) {
    val containerSize = if (compact) 142.dp else 168.dp
    val coreSize = if (compact) 94.dp else 108.dp

    Box(
        modifier = Modifier.size(containerSize),
        contentAlignment = Alignment.Center,
    ) {
        // Concentric expanding sonar beat rings + rotating luminous gradient ring
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val maxRadius = size.minDimension / 2f
            val baseRadius = coreSize.toPx() / 2f

            // Two staggered expanding beat pulses
            for (i in 0..1) {
                val p = (pulseProgress + i * 0.5f) % 1f
                val radius = baseRadius + (maxRadius - baseRadius) * p
                val alpha = (1f - p) * 0.42f
                drawCircle(
                    color = if (i == 0) LoginCyanPulse.copy(alpha = alpha) else LoginNeonMagenta.copy(alpha = alpha),
                    radius = radius,
                    center = center,
                    style = Stroke(width = 1.6.dp.toPx()),
                )
            }

            // Soft ambient halo glow behind core
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        LoginElectricViolet.copy(alpha = 0.38f),
                        LoginNeonMagenta.copy(alpha = 0.14f),
                        Color.Transparent,
                    ),
                    center = center,
                    radius = maxRadius * 0.92f,
                ),
                radius = maxRadius * 0.92f,
                center = center,
            )

            // Rotating iridescent sweep ring
            rotate(degrees = ringRotation, pivot = center) {
                drawCircle(
                    brush = Brush.sweepGradient(
                        colors = listOf(
                            LoginCyanPulse,
                            LoginElectricViolet,
                            LoginNeonMagenta,
                            Color.White.copy(alpha = 0.85f),
                            LoginCyanPulse,
                        ),
                        center = center,
                    ),
                    radius = baseRadius + 4.dp.toPx(),
                    center = center,
                    style = Stroke(width = 2.8.dp.toPx()),
                )
            }
        }

        // Core obsidian glass disc with live acoustic equalizer bars
        Box(
            modifier = Modifier
                .size(coreSize)
                .clip(CircleShape)
                .background(
                    Brush.linearGradient(
                        colors = listOf(
                            Color(0xFF171B30),
                            Color(0xFF0A0C16),
                        ),
                    ),
                )
                .border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.size(coreSize * 0.52f)) {
                val bars = 5
                val gap = 4.dp.toPx()
                val barW = (size.width - gap * (bars - 1)) / bars
                val barWeights = listOf(0.55f, 0.88f, 1.0f, 0.82f, 0.58f)
                val barBrush = Brush.verticalGradient(
                    colors = listOf(
                        LoginCyanPulse,
                        Color.White,
                        LoginNeonMagenta,
                    ),
                )
                for (i in 0 until bars) {
                    val wave = (sin(wavePhase * 1.8f + i * 0.95f) + 1f) / 2f
                    val hFrac = (0.28f + 0.72f * wave) * barWeights[i]
                    val barH = (size.height * hFrac).coerceAtLeast(6.dp.toPx())
                    val x = i * (barW + gap)
                    val y = (size.height - barH) / 2f
                    drawRoundRect(
                        brush = barBrush,
                        topLeft = Offset(x, y),
                        size = Size(barW, barH),
                        cornerRadius = CornerRadius(barW / 2f, barW / 2f),
                    )
                }
            }
        }
    }
}

@Composable
private fun LoginFeaturePill(
    @DrawableRes iconRes: Int,
    label: String,
    tint: Color,
) {
    Surface(
        color = LoginGlassSurface,
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, LoginGlassBorder),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = label,
                fontFamily = InterFontFamily,
                fontWeight = FontWeight.Medium,
                fontSize = 11.5.sp,
                color = Color.White.copy(alpha = 0.88f),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun TrendingGoogleSignInButton(
    isSigningIn: Boolean,
    haloRotation: Float,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (isPressed) 0.97f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "google_btn_press_scale",
    )

    val buttonLabel = if (isSigningIn) {
        stringResource(R.string.account_signing_in)
    } else {
        stringResource(R.string.login_continue_with_google)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .scale(pressScale)
            .drawBehind {
                // Soft ambient gradient glow under the button
                drawRoundRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            LoginCyanPulse.copy(alpha = 0.34f),
                            LoginElectricViolet.copy(alpha = 0.42f),
                            LoginNeonMagenta.copy(alpha = 0.34f),
                        ),
                    ),
                    topLeft = Offset(-2.dp.toPx(), 4.dp.toPx()),
                    size = Size(size.width + 4.dp.toPx(), size.height + 2.dp.toPx()),
                    cornerRadius = CornerRadius(32.dp.toPx(), 32.dp.toPx()),
                )
            }
            .clip(RoundedCornerShape(999.dp))
            .drawBehind {
                val center = Offset(size.width / 2f, size.height / 2f)
                val sweepDiameter = maxOf(size.width, size.height) * 1.4f
                rotate(degrees = haloRotation, pivot = center) {
                    drawRect(
                        brush = Brush.sweepGradient(
                            colors = listOf(
                                LoginCyanPulse.copy(alpha = 0.80f),
                                LoginElectricViolet.copy(alpha = 0.90f),
                                LoginNeonMagenta.copy(alpha = 0.80f),
                                Color.White.copy(alpha = 0.92f),
                                LoginCyanPulse.copy(alpha = 0.80f),
                            ),
                            center = center,
                        ),
                        topLeft = Offset(center.x - sweepDiameter / 2f, center.y - sweepDiameter / 2f),
                        size = Size(sweepDiameter, sweepDiameter),
                    )
                }
            }
            .padding(1.5.dp),
    ) {
        Button(
            onClick = onClick,
            enabled = !isSigningIn,
            interactionSource = interactionSource,
            shape = RoundedCornerShape(999.dp),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 16.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = Color.White,
                contentColor = Color(0xFF0C0F1A),
                disabledContainerColor = Color.White.copy(alpha = 0.88f),
                disabledContentColor = Color(0xFF0C0F1A).copy(alpha = 0.72f),
            ),
            elevation = ButtonDefaults.buttonElevation(
                defaultElevation = 0.dp,
                pressedElevation = 0.dp,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 58.dp)
                .semantics { contentDescription = buttonLabel }
                .testTag("asl_login_google_button"),
        ) {
            if (isSigningIn) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.4.dp,
                    color = LoginElectricViolet,
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    text = buttonLabel,
                    fontFamily = InterFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                )
            } else {
                GoogleGLogo(modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(12.dp))
                Text(
                    text = buttonLabel,
                    fontFamily = InterFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    letterSpacing = 0.1.sp,
                )
            }
        }
    }
}

/**
 * Clean, crisp 4-color Google "G" mark rendered directly on Canvas (no external drawable dependency).
 */
@Composable
private fun GoogleGLogo(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val strokeWidth = size.minDimension * 0.21f
        val inset = strokeWidth / 2f
        val arcSize = Size(size.width - strokeWidth, size.height - strokeWidth)
        val topLeft = Offset(inset, inset)

        // Red (top)
        drawArc(
            color = Color(0xFFEA4335),
            startAngle = 215f,
            sweepAngle = 100f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Butt),
        )
        // Yellow (left)
        drawArc(
            color = Color(0xFFFBBC05),
            startAngle = 140f,
            sweepAngle = 78f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Butt),
        )
        // Green (bottom)
        drawArc(
            color = Color(0xFF34A853),
            startAngle = 42f,
            sweepAngle = 100f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Butt),
        )
        // Blue (right + inner crossbar)
        drawArc(
            color = Color(0xFF4285F4),
            startAngle = -8f,
            sweepAngle = 54f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Butt),
        )
        val midY = size.height / 2f
        drawLine(
            color = Color(0xFF4285F4),
            start = Offset(size.width * 0.52f, midY),
            end = Offset(size.width - inset * 0.35f, midY),
            strokeWidth = strokeWidth * 0.92f,
            cap = StrokeCap.Butt,
        )
    }
}
