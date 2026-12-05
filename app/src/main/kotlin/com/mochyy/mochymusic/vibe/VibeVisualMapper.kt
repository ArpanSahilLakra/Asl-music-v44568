package com.mochyy.mochymusic.vibe

import androidx.compose.runtime.Immutable
import com.mochyy.mochymusic.wallpaper.LivingWallpaperMode

enum class VibeParticleStyle {
    RAIN_DRIFT,
    NEON_SPARKS,
    STARFIELD,
    FLOATING_ORBS,
    WARM_BOKEH,
}

/**
 * Visual theme parameters produced by mapping a [VibeProfile] to Living Lock Screen visuals.
 */
@Immutable
data class VibeVisualTheme(
    val id: String,
    val label: String,
    val recommendedMode: LivingWallpaperMode,
    val primaryColorArgb: Int,
    val secondaryColorArgb: Int,
    val accentColorArgb: Int,
    val backgroundColorArgb: Int,
    val particleStyle: VibeParticleStyle,
    val particleDensity: Float,
    val motionSpeed: Float,
    val beatSensitivity: Float,
)

data class MoodVisualRule(
    val keywords: Set<String>,
    val label: String,
    val mode: LivingWallpaperMode,
    val primaryArgb: Int,
    val secondaryArgb: Int,
    val accentArgb: Int,
    val backgroundArgb: Int,
    val particleStyle: VibeParticleStyle,
    val baseMotionSpeed: Float,
    val baseBeatSensitivity: Float,
)

/**
 * Configurable, extensible Vibe-to-Visual mapper bridging Find This Vibe and Living Lock Screen.
 */
object VibeVisualMapper {

    private val customRules = mutableListOf<MoodVisualRule>()

    val DefaultRules: List<MoodVisualRule> = listOf(
        MoodVisualRule(
            keywords = setOf("melancholic", "sad", "heartbreak", "rain", "rainy", "lonely", "reflective", "bittersweet", "blue"),
            label = "Melancholic Rain",
            mode = LivingWallpaperMode.DREAM,
            primaryArgb = 0xFF3B82F6.toInt(),
            secondaryArgb = 0xFF6D28D9.toInt(),
            accentArgb = 0xFF93C5FD.toInt(),
            backgroundArgb = 0xFF040610.toInt(),
            particleStyle = VibeParticleStyle.RAIN_DRIFT,
            baseMotionSpeed = 0.65f,
            baseBeatSensitivity = 0.55f,
        ),
        MoodVisualRule(
            keywords = setOf("energetic", "hype", "workout", "bass", "party", "electronic", "neon", "drive", "fast", "upbeat", "cinematic"),
            label = "Neon Pulse",
            mode = LivingWallpaperMode.PULSE,
            primaryArgb = 0xFF06B6D4.toInt(),
            secondaryArgb = 0xFFEC4899.toInt(),
            accentArgb = 0xFF8B5CF6.toInt(),
            backgroundArgb = 0xFF04040A.toInt(),
            particleStyle = VibeParticleStyle.NEON_SPARKS,
            baseMotionSpeed = 1.45f,
            baseBeatSensitivity = 1.35f,
        ),
        MoodVisualRule(
            keywords = setOf("romantic", "love", "tender", "sensual", "velvet", "candlelight", "warm", "intimate"),
            label = "Warm Rose Glow",
            mode = LivingWallpaperMode.DREAM,
            primaryArgb = 0xFFF43F5E.toInt(),
            secondaryArgb = 0xFFA855F7.toInt(),
            accentArgb = 0xFFFDA4AF.toInt(),
            backgroundArgb = 0xFF0A040A.toInt(),
            particleStyle = VibeParticleStyle.WARM_BOKEH,
            baseMotionSpeed = 0.72f,
            baseBeatSensitivity = 0.65f,
        ),
        MoodVisualRule(
            keywords = setOf("dreamy", "ethereal", "floating", "hazy", "lofi", "lo-fi", "nostalgic", "cozy", "vintage"),
            label = "Dreamy Haze",
            mode = LivingWallpaperMode.DREAM,
            primaryArgb = 0xFF818CF8.toInt(),
            secondaryArgb = 0xFFF59E0B.toInt(),
            accentArgb = 0xFFC7D2FE.toInt(),
            backgroundArgb = 0xFF07060F.toInt(),
            particleStyle = VibeParticleStyle.FLOATING_ORBS,
            baseMotionSpeed = 0.75f,
            baseBeatSensitivity = 0.6f,
        ),
        MoodVisualRule(
            keywords = setOf("cosmic", "space", "star", "galaxy", "dark", "noir", "hypnotic", "nocturnal", "midnight"),
            label = "Deep Cosmos",
            mode = LivingWallpaperMode.COSMOS,
            primaryArgb = 0xFF6366F1.toInt(),
            secondaryArgb = 0xFF14B8A6.toInt(),
            accentArgb = 0xFFA5B4FC.toInt(),
            backgroundArgb = 0xFF020308.toInt(),
            particleStyle = VibeParticleStyle.STARFIELD,
            baseMotionSpeed = 0.85f,
            baseBeatSensitivity = 0.85f,
        ),
        MoodVisualRule(
            keywords = setOf("peaceful", "calm", "serene", "morning", "focused", "focus", "ambient", "study", "chill", "acoustic"),
            label = "Calm Horizon",
            mode = LivingWallpaperMode.AMBIENT,
            primaryArgb = 0xFF10B981.toInt(),
            secondaryArgb = 0xFF0EA5E9.toInt(),
            accentArgb = 0xFF6EE7B7.toInt(),
            backgroundArgb = 0xFF030808.toInt(),
            particleStyle = VibeParticleStyle.FLOATING_ORBS,
            baseMotionSpeed = 0.48f,
            baseBeatSensitivity = 0.40f,
        ),
    )

    val FixedThemes: List<VibeVisualTheme> = listOf(
        VibeVisualTheme(
            id = "midnight_rain",
            label = "Midnight Rain",
            recommendedMode = LivingWallpaperMode.DREAM,
            primaryColorArgb = 0xFF3B82F6.toInt(),
            secondaryColorArgb = 0xFF6D28D9.toInt(),
            accentColorArgb = 0xFF93C5FD.toInt(),
            backgroundColorArgb = 0xFF040610.toInt(),
            particleStyle = VibeParticleStyle.RAIN_DRIFT,
            particleDensity = 0.75f,
            motionSpeed = 0.65f,
            beatSensitivity = 0.6f,
        ),
        VibeVisualTheme(
            id = "neon_pulse",
            label = "Neon Pulse",
            recommendedMode = LivingWallpaperMode.PULSE,
            primaryColorArgb = 0xFF06B6D4.toInt(),
            secondaryColorArgb = 0xFFEC4899.toInt(),
            accentColorArgb = 0xFF8B5CF6.toInt(),
            backgroundColorArgb = 0xFF04040A.toInt(),
            particleStyle = VibeParticleStyle.NEON_SPARKS,
            particleDensity = 0.95f,
            motionSpeed = 1.35f,
            beatSensitivity = 1.25f,
        ),
        VibeVisualTheme(
            id = "rose_velvet",
            label = "Rose Velvet",
            recommendedMode = LivingWallpaperMode.DREAM,
            primaryColorArgb = 0xFFF43F5E.toInt(),
            secondaryColorArgb = 0xFFA855F7.toInt(),
            accentColorArgb = 0xFFFDA4AF.toInt(),
            backgroundColorArgb = 0xFF0A040A.toInt(),
            particleStyle = VibeParticleStyle.WARM_BOKEH,
            particleDensity = 0.65f,
            motionSpeed = 0.70f,
            beatSensitivity = 0.65f,
        ),
        VibeVisualTheme(
            id = "deep_cosmos",
            label = "Deep Cosmos",
            recommendedMode = LivingWallpaperMode.COSMOS,
            primaryColorArgb = 0xFF6366F1.toInt(),
            secondaryColorArgb = 0xFF14B8A6.toInt(),
            accentColorArgb = 0xFFC7D2FE.toInt(),
            backgroundColorArgb = 0xFF020308.toInt(),
            particleStyle = VibeParticleStyle.STARFIELD,
            particleDensity = 0.90f,
            motionSpeed = 0.85f,
            beatSensitivity = 0.80f,
        ),
        VibeVisualTheme(
            id = "calm_aurora",
            label = "Calm Aurora",
            recommendedMode = LivingWallpaperMode.AMBIENT,
            primaryColorArgb = 0xFF10B981.toInt(),
            secondaryColorArgb = 0xFF0EA5E9.toInt(),
            accentColorArgb = 0xFF6EE7B7.toInt(),
            backgroundColorArgb = 0xFF030808.toInt(),
            particleStyle = VibeParticleStyle.FLOATING_ORBS,
            particleDensity = 0.45f,
            motionSpeed = 0.48f,
            beatSensitivity = 0.45f,
        ),
    )

    fun registerCustomRule(rule: MoodVisualRule) {
        synchronized(customRules) {
            customRules.add(0, rule)
        }
    }

    fun clearCustomRules() {
        synchronized(customRules) {
            customRules.clear()
        }
    }

    fun findFixedTheme(id: String?): VibeVisualTheme =
        FixedThemes.firstOrNull { it.id == id } ?: FixedThemes.first()

    fun mapToVisualTheme(profile: VibeProfile): VibeVisualTheme {
        val tokens = buildSet {
            addAll(profile.primaryMood.lowercase().split(" ", "-", "/"))
            addAll(profile.secondaryMood.lowercase().split(" ", "-", "/"))
            addAll(profile.vibeName.lowercase().split(" ", "-", "/"))
            profile.atmosphereTags.forEach { tag ->
                addAll(tag.lowercase().split(" ", "-", "/"))
            }
        }.filter { it.isNotBlank() }.toSet()

        val rules = synchronized(customRules) { customRules.toList() + DefaultRules }
        val matchedRule = rules.maxByOrNull { rule ->
            val primaryHit = if (rule.keywords.any { profile.primaryMood.lowercase().contains(it) }) 3 else 0
            val tokenHits = tokens.count { token -> rule.keywords.any { kw -> token.contains(kw) || kw.contains(token) } }
            primaryHit + tokenHits
        }?.takeIf { rule ->
            tokens.any { token -> rule.keywords.any { kw -> token.contains(kw) || kw.contains(token) } }
        } ?: inferRuleFromEnergy(profile.energyScore, profile.emotionalIntensity)

        val energyNorm = profile.energyScore.coerceIn(0, 100) / 100f
        val intensityNorm = profile.emotionalIntensity.coerceIn(0, 100) / 100f

        val mode = when {
            energyNorm >= 0.72f -> LivingWallpaperMode.PULSE
            energyNorm <= 0.30f && intensityNorm <= 0.55f -> LivingWallpaperMode.AMBIENT
            else -> matchedRule.mode
        }

        val speed = (matchedRule.baseMotionSpeed * (0.65f + energyNorm * 0.75f)).coerceIn(0.35f, 1.9f)
        val density = (0.45f + energyNorm * 0.45f + intensityNorm * 0.25f).coerceIn(0.35f, 1.25f)
        val beatSens = (matchedRule.baseBeatSensitivity * (0.6f + energyNorm * 0.75f)).coerceIn(0.3f, 1.5f)

        return VibeVisualTheme(
            id = "vibe_${profile.id}",
            label = profile.vibeName,
            recommendedMode = mode,
            primaryColorArgb = matchedRule.primaryArgb,
            secondaryColorArgb = matchedRule.secondaryArgb,
            accentColorArgb = matchedRule.accentArgb,
            backgroundColorArgb = matchedRule.backgroundArgb,
            particleStyle = matchedRule.particleStyle,
            particleDensity = density,
            motionSpeed = speed,
            beatSensitivity = beatSens,
        )
    }

    private fun inferRuleFromEnergy(energy: Int, intensity: Int): MoodVisualRule = when {
        energy >= 70 -> DefaultRules[1] // Neon Pulse
        energy <= 35 && intensity >= 65 -> DefaultRules[0] // Melancholic Rain
        energy <= 40 -> DefaultRules[5] // Calm Horizon
        intensity >= 75 -> DefaultRules[2] // Warm Rose Glow
        else -> DefaultRules[4] // Deep Cosmos
    }
}
