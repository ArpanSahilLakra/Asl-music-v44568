package com.mochyy.mochymusic.remote

import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * ASL Beats brand gradient tokens for animated remote popups.
 * Card surfaces and body text continue to come from [MaterialTheme.colorScheme]
 * so both light and dark themes remain legible and native.
 */
private object RemotePopupBrand {
    val TealPrimary = Color(0xFF0D9488)
    val TealAccent = Color(0xFF14B8A6)
    val PurpleAccent = Color(0xFF8B5CF6)
    val PurplePrimary = Color(0xFF7C3AED)
    val SparkleCyan = Color(0xFF2DD4BF)
    val SparkleViolet = Color(0xFFA78BFA)
}

/**
 * Resolved headline and body for remote notices, warnings, and announcements.
 */
@Immutable
internal data class RemotePopupText(
    val headline: String,
    val body: String,
)

private val LEADING_THANKS_YOU_REGEX = Regex("""^(thanks you)(?=$|[\s,.!?;:])""", RegexOption.IGNORE_CASE)

/**
 * Safely corrects a leading "Thanks you" typo at display time without rewriting
 * any other remote copy. Preserves original casing ("Thanks you" -> "Thank you",
 * "thanks you" -> "thank you", "THANKS YOU" -> "THANK YOU").
 */
internal fun normalizeLeadingThankYou(text: String): String {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return ""
    val match = LEADING_THANKS_YOU_REGEX.find(trimmed) ?: return trimmed
    val matched = match.value
    val replacement = when {
        matched.all { !it.isLetter() || it.isUpperCase() } -> "THANK YOU"
        matched.first().isUpperCase() -> "Thank you"
        else -> "thank you"
    }
    return replacement + trimmed.substring(match.range.last + 1)
}

/**
 * Deduplicates remote title/body when both carry the same text (trimmed,
 * case-insensitive), applies [normalizeLeadingThankYou], and falls back to
 * [fallbackHeadline] when the title is blank.
 */
internal fun resolveRemotePopupText(
    rawTitle: String,
    rawBody: String,
    fallbackHeadline: String,
): RemotePopupText {
    val title = normalizeLeadingThankYou(rawTitle)
    val body = normalizeLeadingThankYou(rawBody)
    if (title.isEmpty()) {
        return RemotePopupText(
            headline = fallbackHeadline,
            body = body,
        )
    }
    if (body.isNotEmpty() && title.equals(body, ignoreCase = true)) {
        return RemotePopupText(
            headline = title,
            body = "",
        )
    }
    return RemotePopupText(
        headline = title,
        body = body,
    )
}

private data class SparkleSpec(
    val angleRad: Float,
    val distanceFactor: Float,
    val radiusDp: Float,
    val isStar: Boolean,
    val color: Color,
    val startFraction: Float,
)

private fun buildSparkleSpecs(isWarning: Boolean, errorColor: Color): List<SparkleSpec> {
    val colors = if (isWarning) {
        listOf(errorColor, errorColor.copy(alpha = 0.72f))
    } else {
        listOf(
            RemotePopupBrand.SparkleCyan,
            RemotePopupBrand.SparkleViolet,
            RemotePopupBrand.TealAccent,
            RemotePopupBrand.PurpleAccent,
        )
    }
    // 10 evenly spaced yet organically offset dots & 4-point stars around the icon badge
    val anglesDeg = listOf(-160f, -128f, -96f, -58f, -22f, 18f, 54f, 108f, 146f, 186f)
    val distances = listOf(0.84f, 0.96f, 0.80f, 0.94f, 0.86f, 0.95f, 0.82f, 0.92f, 0.88f, 0.96f)
    val radii = listOf(3.2f, 4.6f, 2.8f, 4.8f, 3.0f, 4.4f, 2.6f, 4.2f, 3.4f, 2.8f)
    return anglesDeg.indices.map { i ->
        SparkleSpec(
            angleRad = (anglesDeg[i] * PI / 180.0).toFloat(),
            distanceFactor = distances[i],
            radiusDp = radii[i],
            isStar = i % 2 == 1,
            color = colors[i % colors.size],
            startFraction = (i * 0.045f).coerceAtMost(0.45f),
        )
    }
}

private fun isReducedMotionEnabled(context: Context): Boolean {
    val animatorDisabled = runCatching {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        ) == 0f
    }.getOrDefault(false)
    if (animatorDisabled) return true
    return runCatching {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        am != null && am.isEnabled && am.isTouchExplorationEnabled
    }.getOrDefault(false)
}

/**
 * Shared animated, ASL Beats-branded popup dialog used by remote direct messages
 * (Priority 5) and one-time announcements (Priority 7).
 *
 * Keeps all callbacks, double-tap protection, reduced-motion accessibility, and
 * testTags intact while replacing the plain Material3 AlertDialog chrome.
 */
@Composable
fun AnimatedRemotePopup(
    title: String,
    body: String,
    iconContentDescription: String,
    primaryButtonText: String,
    primaryButtonTestTag: String,
    onPrimaryClick: () -> Unit,
    onDismiss: () -> Unit,
    iconPainter: Painter? = null,
    iconVector: ImageVector? = null,
    isWarning: Boolean = false,
    secondaryButtonText: String? = null,
    secondaryButtonTestTag: String? = null,
    onSecondaryClick: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    val reducedMotion = remember(context) { isReducedMotionEnabled(context) }

    val colorScheme = MaterialTheme.colorScheme
    val borderBrush = remember(isWarning, colorScheme.error) {
        if (isWarning) {
            Brush.linearGradient(
                listOf(colorScheme.error, colorScheme.error.copy(alpha = 0.65f)),
            )
        } else {
            Brush.linearGradient(
                listOf(RemotePopupBrand.TealAccent, RemotePopupBrand.PurpleAccent),
            )
        }
    }
    val buttonBrush = remember(isWarning, colorScheme.error) {
        if (isWarning) {
            Brush.horizontalGradient(
                listOf(colorScheme.error, colorScheme.error),
            )
        } else {
            Brush.horizontalGradient(
                listOf(RemotePopupBrand.TealPrimary, RemotePopupBrand.PurplePrimary),
            )
        }
    }
    val badgeBrush = remember(isWarning, colorScheme.errorContainer) {
        if (isWarning) {
            Brush.linearGradient(
                listOf(colorScheme.errorContainer, colorScheme.errorContainer.copy(alpha = 0.85f)),
            )
        } else {
            Brush.linearGradient(
                listOf(RemotePopupBrand.TealAccent, RemotePopupBrand.PurpleAccent),
            )
        }
    }
    val sparkleSpecs = remember(isWarning, colorScheme.error) {
        buildSparkleSpecs(isWarning = isWarning, errorColor = colorScheme.error)
    }

    // Animation specs (remembered once)
    val cardSpringSpec = remember {
        spring<Float>(
            dampingRatio = Spring.DampingRatioLowBouncy,
            stiffness = Spring.StiffnessMediumLow,
        )
    }
    val staggerSpec = remember { tween<Float>(durationMillis = 260, easing = FastOutSlowInEasing) }
    val dismissTweenSpec = remember { tween<Float>(durationMillis = 180, easing = FastOutSlowInEasing) }
    val sparkleTweenSpec = remember { tween<Float>(durationMillis = 760, easing = LinearOutSlowInEasing) }
    val bellSwingSpec = remember {
        keyframes<Float> {
            durationMillis = 1200
            0f at 0 using FastOutSlowInEasing
            -8f at 130 using FastOutSlowInEasing
            8f at 290 using FastOutSlowInEasing
            -6f at 460 using FastOutSlowInEasing
            5f at 640 using FastOutSlowInEasing
            -3f at 820 using FastOutSlowInEasing
            2f at 980 using FastOutSlowInEasing
            0f at 1200 using FastOutSlowInEasing
        }
    }

    val slideOffsetPx = remember(density) { with(density) { 20.dp.toPx() } }
    val staggerSlidePx = remember(density) { with(density) { 10.dp.toPx() } }

    // Entrance & exit animatables
    val scrimAlpha = remember { Animatable(if (reducedMotion) 1f else 0f) }
    val cardScale = remember { Animatable(if (reducedMotion) 1f else 0.85f) }
    val cardAlpha = remember { Animatable(if (reducedMotion) 1f else 0f) }
    val cardSlide = remember { Animatable(if (reducedMotion) 0f else slideOffsetPx) }

    val iconReveal = remember { Animatable(if (reducedMotion) 1f else 0f) }
    val headlineReveal = remember { Animatable(if (reducedMotion) 1f else 0f) }
    val bodyReveal = remember { Animatable(if (reducedMotion) 1f else 0f) }
    val buttonReveal = remember { Animatable(if (reducedMotion) 1f else 0f) }

    val sparkleProgress = remember { Animatable(if (reducedMotion) 1f else 0f) }
    val bellRotation = remember { Animatable(0f) }

    var isDismissing by remember { mutableStateOf(false) }
    var callbackFired by remember { mutableStateOf(false) }

    fun dismissWithAnimation(withHaptic: Boolean, action: () -> Unit) {
        if (isDismissing || callbackFired) return
        isDismissing = true
        if (withHaptic) {
            runCatching { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
        }
        if (reducedMotion) {
            callbackFired = true
            action()
            return
        }
        scope.launch {
            coroutineScope {
                launch { scrimAlpha.animateTo(0f, dismissTweenSpec) }
                launch { cardAlpha.animateTo(0f, dismissTweenSpec) }
                launch { cardScale.animateTo(0.92f, dismissTweenSpec) }
            }
            if (!callbackFired) {
                callbackFired = true
                action()
            }
        }
    }

    LaunchedEffect(reducedMotion) {
        if (reducedMotion) return@LaunchedEffect
        // Card & scrim entrance
        launch { scrimAlpha.animateTo(1f, tween(280, easing = FastOutSlowInEasing)) }
        launch { cardAlpha.animateTo(1f, tween(300, easing = FastOutSlowInEasing)) }
        launch { cardScale.animateTo(1f, cardSpringSpec) }
        launch { cardSlide.animateTo(0f, tween(380, easing = FastOutSlowInEasing)) }

        // Staggered internal reveal: icon -> headline -> body -> button (70ms apart)
        launch { iconReveal.animateTo(1f, staggerSpec) }
        launch {
            sparkleProgress.animateTo(1f, sparkleTweenSpec)
        }
        if (!isWarning) {
            launch {
                delay(120L)
                bellRotation.animateTo(0f, bellSwingSpec)
            }
        }
        launch {
            delay(70L)
            headlineReveal.animateTo(1f, staggerSpec)
        }
        launch {
            delay(140L)
            bodyReveal.animateTo(1f, staggerSpec)
        }
        launch {
            delay(210L)
            buttonReveal.animateTo(1f, staggerSpec)
        }
    }

    // Gentle looping pulse on the icon badge only when animations are active and dialog is open
    val pulseScale: Float = if (!reducedMotion && !isDismissing) {
        val infiniteTransition = rememberInfiniteTransition(label = "remote_popup_icon_pulse")
        val value by infiniteTransition.animateFloat(
            initialValue = 1.0f,
            targetValue = 1.08f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1800, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "remote_popup_badge_scale",
        )
        value
    } else {
        1.0f
    }

    val cardShape = remember { RoundedCornerShape(28.dp) }
    val hasBody = body.isNotBlank()
    val useStartAlignForBody = body.length > 120 || body.contains('\n')

    val primaryInteractionSource = remember { MutableInteractionSource() }
    val primaryPressed by primaryInteractionSource.collectIsPressedAsState()
    val primaryPressScale by animateFloatAsState(
        targetValue = if (primaryPressed && !reducedMotion) 0.96f else 1f,
        animationSpec = remember { tween(durationMillis = 90) },
        label = "remote_popup_primary_press_scale",
    )

    val glowColor = if (isWarning) colorScheme.error else RemotePopupBrand.PurpleAccent

    Dialog(
        onDismissRequest = { dismissWithAnimation(withHaptic = false, action = onDismiss) },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = true,
        ),
    ) {
        // Clear the default abrupt platform dim so our Compose scrim animates in/out smoothly
        val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            dialogWindow?.setDimAmount(0f)
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.56f * scrimAlpha.value))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { dismissWithAnimation(withHaptic = false, action = onDismiss) },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = cardShape,
                color = colorScheme.surfaceContainerHigh,
                tonalElevation = 6.dp,
                modifier = Modifier
                    .fillMaxWidth(0.85f)
                    .widthIn(max = 400.dp)
                    .graphicsLayer {
                        scaleX = cardScale.value
                        scaleY = cardScale.value
                        alpha = cardAlpha.value
                        translationY = cardSlide.value
                    }
                    .shadow(
                        elevation = 20.dp,
                        shape = cardShape,
                        clip = false,
                        ambientColor = glowColor.copy(alpha = 0.35f),
                        spotColor = glowColor.copy(alpha = 0.45f),
                    )
                    .border(
                        width = 1.5.dp,
                        brush = borderBrush,
                        shape = cardShape,
                    )
                    // Consume taps on the card itself so they don't bubble to the scrim
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // Animated icon badge + one-shot staggered entrance sparkles
                    Box(
                        modifier = Modifier
                            .size(112.dp)
                            .graphicsLayer {
                                alpha = iconReveal.value
                                translationY = (1f - iconReveal.value) * staggerSlidePx
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val progress = sparkleProgress.value
                            if (progress <= 0f) return@Canvas
                            val center = Offset(size.width / 2f, size.height / 2f)
                            val maxRadius = size.minDimension / 2f
                            for (spec in sparkleSpecs) {
                                val local = ((progress - spec.startFraction) / 0.55f).coerceIn(0f, 1f)
                                if (local <= 0f) continue
                                // Pop up gently to full size and settle cleanly at 0.85 opacity
                                val popScale = if (local < 0.65f) {
                                    (local / 0.65f) * 1.15f
                                } else {
                                    1.15f - ((local - 0.65f) / 0.35f) * 0.25f
                                }
                                val sparkAlpha = (local * 1.4f).coerceAtMost(0.88f)
                                val dist = maxRadius * spec.distanceFactor * (0.6f + 0.4f * local)
                                val x = center.x + cos(spec.angleRad) * dist
                                val y = center.y + sin(spec.angleRad) * dist
                                val r = spec.radiusDp.dp.toPx() * popScale
                                if (spec.isStar) {
                                    val inner = r * 0.34f
                                    val path = Path().apply {
                                        moveTo(x, y - r)
                                        lineTo(x + inner, y - inner)
                                        lineTo(x + r, y)
                                        lineTo(x + inner, y + inner)
                                        lineTo(x, y + r)
                                        lineTo(x - inner, y + inner)
                                        lineTo(x - r, y)
                                        lineTo(x - inner, y - inner)
                                        close()
                                    }
                                    drawPath(path = path, color = spec.color.copy(alpha = sparkAlpha))
                                } else {
                                    drawCircle(
                                        color = spec.color.copy(alpha = sparkAlpha),
                                        radius = r * 0.72f,
                                        center = Offset(x, y),
                                    )
                                }
                            }
                        }

                        // Soft outer halo ring behind the badge
                        Box(
                            modifier = Modifier
                                .size(76.dp)
                                .graphicsLayer {
                                    scaleX = pulseScale
                                    scaleY = pulseScale
                                }
                                .clip(CircleShape)
                                .background(
                                    if (isWarning) {
                                        colorScheme.error.copy(alpha = 0.16f)
                                    } else {
                                        RemotePopupBrand.PurpleAccent.copy(alpha = 0.18f)
                                    },
                                ),
                        )

                        // Gradient circular icon badge
                        Box(
                            modifier = Modifier
                                .size(62.dp)
                                .graphicsLayer {
                                    scaleX = pulseScale
                                    scaleY = pulseScale
                                    rotationZ = if (isWarning) 0f else bellRotation.value
                                    transformOrigin = TransformOrigin(0.5f, 0.25f)
                                }
                                .clip(CircleShape)
                                .background(badgeBrush)
                                .border(
                                    width = 1.5.dp,
                                    color = if (isWarning) {
                                        colorScheme.error.copy(alpha = 0.45f)
                                    } else {
                                        Color.White.copy(alpha = 0.35f)
                                    },
                                    shape = CircleShape,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            val iconTint = if (isWarning) colorScheme.onErrorContainer else Color.White
                            when {
                                iconVector != null -> Icon(
                                    imageVector = iconVector,
                                    contentDescription = iconContentDescription,
                                    tint = iconTint,
                                    modifier = Modifier.size(30.dp),
                                )
                                iconPainter != null -> Icon(
                                    painter = iconPainter,
                                    contentDescription = iconContentDescription,
                                    tint = iconTint,
                                    modifier = Modifier.size(30.dp),
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    // Headline
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        color = if (isWarning) colorScheme.error else colorScheme.onSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { heading() }
                            .graphicsLayer {
                                alpha = headlineReveal.value
                                translationY = (1f - headlineReveal.value) * staggerSlidePx
                            },
                    )

                    // Optional scrollable body
                    if (hasBody) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 280.dp)
                                .verticalScroll(rememberScrollState())
                                .graphicsLayer {
                                    alpha = bodyReveal.value
                                    translationY = (1f - bodyReveal.value) * staggerSlidePx
                                },
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (isWarning) {
                                Surface(
                                    color = colorScheme.errorContainer,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        text = body,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colorScheme.onErrorContainer,
                                        textAlign = if (useStartAlignForBody) TextAlign.Start else TextAlign.Center,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(14.dp),
                                    )
                                }
                            } else {
                                Text(
                                    text = body,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colorScheme.onSurfaceVariant,
                                    textAlign = if (useStartAlignForBody) TextAlign.Start else TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(24.dp))

                    // Primary pill button (gradient or error color) + optional quiet secondary button
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .graphicsLayer {
                                alpha = buttonReveal.value
                                translationY = (1f - buttonReveal.value) * staggerSlidePx
                            },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .graphicsLayer {
                                    scaleX = primaryPressScale
                                    scaleY = primaryPressScale
                                }
                                .clip(RoundedCornerShape(50))
                                .background(buttonBrush)
                                .clickable(
                                    interactionSource = primaryInteractionSource,
                                    indication = androidx.compose.material3.ripple(color = Color.White),
                                    enabled = !isDismissing,
                                    role = Role.Button,
                                    onClick = { dismissWithAnimation(withHaptic = true, action = onPrimaryClick) },
                                )
                                .testTag(primaryButtonTestTag)
                                .padding(horizontal = 24.dp, vertical = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = primaryButtonText,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isWarning) colorScheme.onError else Color.White,
                                textAlign = TextAlign.Center,
                            )
                        }

                        if (secondaryButtonText != null && onSecondaryClick != null) {
                            TextButton(
                                onClick = { dismissWithAnimation(withHaptic = true, action = onSecondaryClick) },
                                enabled = !isDismissing,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .let { mod ->
                                        if (secondaryButtonTestTag != null) mod.testTag(secondaryButtonTestTag) else mod
                                    },
                            ) {
                                Text(
                                    text = secondaryButtonText,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
