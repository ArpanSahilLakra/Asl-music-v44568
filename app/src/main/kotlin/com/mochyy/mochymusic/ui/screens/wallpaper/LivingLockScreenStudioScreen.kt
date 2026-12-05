package com.mochyy.mochymusic.ui.screens.wallpaper

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavController
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.size.Size as CoilSize
import coil3.toBitmap
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.ui.screens.vibe.ROUTE_FIND_THIS_VIBE
import com.mochyy.mochymusic.vibe.VibeVisualMapper
import com.mochyy.mochymusic.viewmodels.LivingWallpaperViewModel
import com.mochyy.mochymusic.wallpaper.LivingWallpaperMode
import com.mochyy.mochymusic.wallpaper.LivingWallpaperRenderer
import com.mochyy.mochymusic.wallpaper.LivingWallpaperService
import com.mochyy.mochymusic.wallpaper.LivingWallpaperSettings
import com.mochyy.mochymusic.wallpaper.MusicVisualState
import com.mochyy.mochymusic.wallpaper.MusicVisualStateBus
import com.mochyy.mochymusic.wallpaper.WallpaperFollowSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

const val ROUTE_LIVING_LOCK_SCREEN = "living_lock_screen"

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LivingLockScreenStudioScreen(
    navController: NavController,
    viewModel: LivingWallpaperViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val settings by viewModel.settings.collectAsState()
    val visualState by viewModel.visualState.collectAsState()
    val isWallpaperActive by viewModel.isWallpaperActive.collectAsState()

    var isScreenResumed by remember { mutableStateOf(true) }

    // Register preview as a lightweight visual consumer ONLY while this Studio screen is active
    DisposableEffect(lifecycleOwner) {
        MusicVisualStateBus.registerVisualConsumer()
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    isScreenResumed = true
                    viewModel.refreshWallpaperActiveStatus()
                }
                Lifecycle.Event.ON_PAUSE -> {
                    isScreenResumed = false
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            MusicVisualStateBus.unregisterVisualConsumer()
        }
    }

    // Load current album artwork software bitmap for ALBUM mode live preview
    var previewArtworkBitmap by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(visualState.artworkUrl) {
        val url = visualState.artworkUrl
        previewArtworkBitmap = if (url.isNullOrBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) {
                runCatching {
                    val req = ImageRequest.Builder(context)
                        .data(url)
                        .size(CoilSize(384, 384))
                        .allowHardware(false)
                        .build()
                    context.imageLoader.execute(req).image?.toBitmap()
                }.getOrNull()
            }
        }
    }

    val previewRenderer = remember { LivingWallpaperRenderer(maxParticles = 96) }
    val resolvedVisuals = remember(settings, visualState) {
        previewRenderer.resolveVisualTheme(settings, visualState)
    }
    val accentColor = Color(resolvedVisuals.primaryArgb)
    val secondaryColor = Color(resolvedVisuals.secondaryArgb)

    Scaffold(
        containerColor = Color(0xFF05060B),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(accentColor.copy(alpha = 0.25f), Color(0xFF05060B)),
                        ),
                    )
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .padding(horizontal = 8.dp, vertical = 10.dp),
            ) {
                IconButton(
                    onClick = { navController.popBackStack() },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("wallpaper_back_button"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = Color.White,
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.living_lock_screen_title),
                        color = Color.White,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = stringResource(R.string.living_lock_screen_subtitle),
                        color = Color.White.copy(alpha = 0.68f),
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (isWallpaperActive) Color(0xFF10B981).copy(alpha = 0.22f)
                            else Color.White.copy(alpha = 0.08f),
                        )
                        .border(
                            1.dp,
                            if (isWallpaperActive) Color(0xFF34D399) else Color.White.copy(alpha = 0.16f),
                            RoundedCornerShape(10.dp),
                        )
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    Text(
                        text = if (isWallpaperActive) "Active" else "Preview",
                        color = if (isWallpaperActive) Color(0xFF34D399) else Color.White.copy(alpha = 0.78f),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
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
                // 1. Real-time Canvas Preview Phone Mockup
                item(key = "live_preview") {
                    LiveWallpaperPreviewFrame(
                        renderer = previewRenderer,
                        settings = settings,
                        visualState = visualState,
                        artworkBitmap = previewArtworkBitmap,
                        isActive = isScreenResumed,
                        accentColor = accentColor,
                    )
                }

                // 2. Primary Preview & Apply System Live Wallpaper CTA
                item(key = "apply_cta") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = {
                                runCatching {
                                    context.startActivity(LivingWallpaperService.buildPreviewAndApplyIntent(context))
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = accentColor),
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .testTag("wallpaper_preview_apply_button"),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.lock),
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.living_wallpaper_preview_apply),
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                            )
                        }

                        // OEM Lock Screen Compatibility Notice
                        Row(
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color.White.copy(alpha = 0.05f))
                                .border(1.dp, Color.White.copy(alpha = 0.1f), RoundedCornerShape(14.dp))
                                .padding(12.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.info),
                                contentDescription = null,
                                tint = Color(0xFF38BDF8),
                                modifier = Modifier
                                    .padding(top = 2.dp)
                                    .size(18.dp),
                            )
                            Text(
                                text = stringResource(R.string.living_wallpaper_compatibility_notice),
                                color = Color.White.copy(alpha = 0.74f),
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                            )
                        }
                    }
                }

                // 3. Connected Find This Vibe Bridge Banner
                item(key = "vibe_bridge") {
                    val activeVibe = visualState.activeVibeProfile ?: settings.activeVibeProfile
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(
                                Brush.horizontalGradient(
                                    listOf(accentColor.copy(alpha = 0.18f), secondaryColor.copy(alpha = 0.12f)),
                                ),
                            )
                            .border(1.dp, accentColor.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                            .padding(14.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (activeVibe != null) "CONNECTED VIBE" else "FIND THIS VIBE BRIDGE",
                                color = accentColor,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp,
                            )
                            Text(
                                text = activeVibe?.vibeName ?: "Match wallpaper to any song's mood",
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = activeVibe?.let {
                                    "${it.primaryMood} • ${it.secondaryMood} • Energy ${it.energyScore}/100"
                                } ?: "Analyze a song in Find This Vibe to auto-style your lock screen.",
                                color = Color.White.copy(alpha = 0.68f),
                                fontSize = 12.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = { navController.navigate(ROUTE_FIND_THIS_VIBE) },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("wallpaper_open_find_vibe_button"),
                        ) {
                            Text("Find Vibe", color = Color.White, fontSize = 12.sp)
                        }
                    }
                }

                // 4. Master Enable Switch
                item(key = "enable_toggle") {
                    StudioToggleCard(
                        title = "Enable Living Lock Screen",
                        subtitle = "When disabled, wallpaper rests on a static dark canvas",
                        checked = settings.enabled,
                        accentColor = accentColor,
                        onCheckedChange = viewModel::setEnabled,
                        testTagName = "wallpaper_enabled_switch",
                    )
                }

                // 5. Visual Mode Selector (5 Modes)
                item(key = "visual_modes") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Visual Mode",
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(LivingWallpaperMode.entries, key = { it.name }) { mode ->
                                val selected = settings.mode == mode
                                Column(
                                    modifier = Modifier
                                        .width(152.dp)
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(
                                            if (selected) accentColor.copy(alpha = 0.24f)
                                            else Color.White.copy(alpha = 0.05f),
                                        )
                                        .border(
                                            width = if (selected) 1.5.dp else 1.dp,
                                            color = if (selected) accentColor else Color.White.copy(alpha = 0.1f),
                                            shape = RoundedCornerShape(16.dp),
                                        )
                                        .clickable { viewModel.setMode(mode) }
                                        .padding(12.dp)
                                        .testTag("wallpaper_mode_${mode.name.lowercase()}"),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = mode.title,
                                        color = Color.White,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Text(
                                        text = mode.subtitle,
                                        color = Color.White.copy(alpha = 0.65f),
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

                // 6. Follow Source & Fixed Themes
                item(key = "follow_source") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color.White.copy(alpha = 0.05f))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "Theme Source",
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            WallpaperFollowSource.entries.forEach { source ->
                                FilterChip(
                                    selected = settings.followSource == source,
                                    onClick = { viewModel.setFollowSource(source) },
                                    label = { Text(source.title, fontSize = 12.sp) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = accentColor.copy(alpha = 0.28f),
                                        selectedLabelColor = Color.White,
                                        labelColor = Color.White.copy(alpha = 0.72f),
                                    ),
                                    modifier = Modifier.testTag("wallpaper_source_${source.name.lowercase()}"),
                                )
                            }
                        }
                        Text(
                            text = settings.followSource.subtitle,
                            color = Color.White.copy(alpha = 0.62f),
                            fontSize = 12.sp,
                        )

                        if (settings.followSource == WallpaperFollowSource.FIXED_THEME) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Fixed Theme Palette",
                                color = Color.White.copy(alpha = 0.85f),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(VibeVisualMapper.FixedThemes, key = { it.id }) { theme ->
                                    val selected = settings.fixedThemeId == theme.id
                                    val c1 = Color(theme.primaryColorArgb)
                                    val c2 = Color(theme.secondaryColorArgb)
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(
                                                if (selected) c1.copy(alpha = 0.26f)
                                                else Color.White.copy(alpha = 0.06f),
                                            )
                                            .border(
                                                1.dp,
                                                if (selected) c1 else Color.White.copy(alpha = 0.14f),
                                                RoundedCornerShape(14.dp),
                                            )
                                            .clickable { viewModel.setFixedTheme(theme.id) }
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(16.dp)
                                                .clip(CircleShape)
                                                .background(Brush.linearGradient(listOf(c1, c2))),
                                        )
                                        Text(
                                            text = theme.label,
                                            color = Color.White,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 7. Visual & Audio Sliders
                item(key = "sliders") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color.White.copy(alpha = 0.05f))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "Motion & Intensity",
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        StudioSliderRow(
                            label = "Particle Intensity",
                            valueText = "${(settings.particleIntensity * 100).roundToInt()}%",
                            value = settings.particleIntensity,
                            valueRange = 0f..1f,
                            accentColor = accentColor,
                            onValueChange = viewModel::setParticleIntensity,
                            testTagName = "wallpaper_particle_slider",
                        )
                        StudioSliderRow(
                            label = "Animation Speed",
                            valueText = String.format(Locale.US, "%.2fx", settings.animationSpeed),
                            value = settings.animationSpeed,
                            valueRange = 0.25f..2.0f,
                            accentColor = accentColor,
                            onValueChange = viewModel::setAnimationSpeed,
                            testTagName = "wallpaper_speed_slider",
                        )
                        StudioSliderRow(
                            label = "Brightness",
                            valueText = "${(settings.brightness * 100).roundToInt()}%",
                            value = settings.brightness,
                            valueRange = 0.2f..1.0f,
                            accentColor = accentColor,
                            onValueChange = viewModel::setBrightness,
                            testTagName = "wallpaper_brightness_slider",
                        )
                    }
                }

                // 8. Reactivity & Style Switches
                item(key = "reactivity_switches") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        StudioToggleCard(
                            title = "Dynamic Album Artwork",
                            subtitle = "Blend album palette colors & artwork blur in Album Mode",
                            checked = settings.dynamicAlbumArtwork,
                            accentColor = accentColor,
                            onCheckedChange = viewModel::setDynamicAlbumArtwork,
                            testTagName = "wallpaper_dynamic_artwork_switch",
                        )
                        StudioToggleCard(
                            title = "Beat Reaction",
                            subtitle = "Pulse glow & waves with live bass energy from MusicService",
                            checked = settings.beatReaction,
                            accentColor = accentColor,
                            onCheckedChange = viewModel::setBeatReaction,
                            testTagName = "wallpaper_beat_reaction_switch",
                        )
                        StudioToggleCard(
                            title = "Auto Theme Selection",
                            subtitle = "Automatically map song vibes to matching palette & motion",
                            checked = settings.autoThemeSelection,
                            accentColor = accentColor,
                            onCheckedChange = viewModel::setAutoThemeSelection,
                            testTagName = "wallpaper_auto_theme_switch",
                        )
                    }
                }

                // 9. Performance, AMOLED & Battery Controls
                item(key = "performance_section") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color.White.copy(alpha = 0.05f))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Frame Rate Limit",
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "Effective: ${settings.effectiveFps()} FPS",
                                color = accentColor,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            LivingWallpaperSettings.AllowedFpsOptions.forEach { fps ->
                                FilterChip(
                                    selected = settings.fpsLimit == fps,
                                    onClick = { viewModel.setFpsLimit(fps) },
                                    label = { Text("$fps FPS", fontSize = 12.sp) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = accentColor.copy(alpha = 0.28f),
                                        selectedLabelColor = Color.White,
                                        labelColor = Color.White.copy(alpha = 0.72f),
                                    ),
                                    modifier = Modifier.testTag("wallpaper_fps_$fps"),
                                )
                            }
                        }
                    }
                }

                item(key = "battery_switches") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        StudioToggleCard(
                            title = "AMOLED Black Mode",
                            subtitle = "Uses true black base (#000000) to minimize OLED pixel power",
                            checked = settings.amoledBlackMode,
                            accentColor = accentColor,
                            onCheckedChange = viewModel::setAmoledBlackMode,
                            testTagName = "wallpaper_amoled_switch",
                        )
                        StudioToggleCard(
                            title = "Battery Saver Mode",
                            subtitle = "Caps rendering to 15 FPS and reduces particle density",
                            checked = settings.batterySaverMode,
                            accentColor = accentColor,
                            onCheckedChange = viewModel::setBatterySaverMode,
                            testTagName = "wallpaper_battery_saver_switch",
                        )
                        StudioToggleCard(
                            title = "Reduced Motion",
                            subtitle = "Gentle low-motion visuals without sharp beat pulses",
                            checked = settings.reducedMotion,
                            accentColor = accentColor,
                            onCheckedChange = viewModel::setReducedMotion,
                            testTagName = "wallpaper_reduced_motion_switch",
                        )
                    }
                }

                // 10. Reset Settings
                item(key = "reset_button") {
                    OutlinedButton(
                        onClick = viewModel::resetSettings,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("wallpaper_reset_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.living_wallpaper_reset),
                            color = Color.White.copy(alpha = 0.85f),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }

                item(key = "bottom_spacer") {
                    Spacer(modifier = Modifier.height(72.dp))
                }
            }
        }
    }
}

@Composable
private fun LiveWallpaperPreviewFrame(
    renderer: LivingWallpaperRenderer,
    settings: LivingWallpaperSettings,
    visualState: MusicVisualState,
    artworkBitmap: Bitmap?,
    isActive: Boolean,
    accentColor: Color,
) {
    var frameTickNanos by remember { mutableLongStateOf(0L) }
    var lastFrameNanos by remember { mutableLongStateOf(0L) }
    var deltaSec by remember { mutableStateOf(0.016f) }

    LaunchedEffect(isActive, settings.fpsLimit, settings.batterySaverMode, settings.reducedMotion) {
        if (!isActive) return@LaunchedEffect
        lastFrameNanos = 0L
        while (isActive) {
            withFrameNanos { now ->
                val targetFps = settings.effectiveFps().coerceAtLeast(15)
                val minFrameIntervalNanos = 1_000_000_000L / targetFps
                if (lastFrameNanos == 0L || now - lastFrameNanos >= minFrameIntervalNanos) {
                    deltaSec = if (lastFrameNanos == 0L) {
                        0.033f
                    } else {
                        ((now - lastFrameNanos) / 1_000_000_000f).coerceIn(0.008f, 0.1f)
                    }
                    lastFrameNanos = now
                    frameTickNanos = now
                }
            }
        }
    }

    val timeLabel = remember {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
    }
    val dateLabel = remember {
        SimpleDateFormat("EEE, MMM d", Locale.getDefault()).format(Date())
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(16f / 11f)
            .clip(RoundedCornerShape(26.dp))
            .border(1.5.dp, accentColor.copy(alpha = 0.45f), RoundedCornerShape(26.dp))
            .background(Color.Black),
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .testTag("wallpaper_live_preview_canvas"),
        ) {
            // Read frameTickNanos so Compose redraws at the throttled effective FPS
            val tick = frameTickNanos
            if (tick >= 0L) {
                drawIntoCanvas { canvas ->
                    renderer.renderFrame(
                        canvas = canvas.nativeCanvas,
                        width = size.width.toInt().coerceAtLeast(1),
                        height = size.height.toInt().coerceAtLeast(1),
                        dtSec = deltaSec,
                        settings = settings,
                        visualState = visualState,
                        artworkBitmap = artworkBitmap,
                    )
                }
            }
        }

        // Subtle Lock Screen clock & now-playing overlay preview
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 18.dp),
        ) {
            Text(
                text = timeLabel,
                color = Color.White.copy(alpha = 0.94f),
                fontSize = 36.sp,
                fontWeight = FontWeight.Light,
                letterSpacing = 1.sp,
            )
            Text(
                text = dateLabel,
                color = Color.White.copy(alpha = 0.72f),
                fontSize = 12.sp,
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(14.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color.Black.copy(alpha = 0.55f))
                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (visualState.isPlaying) Color(0xFF34D399) else accentColor),
            )
            Text(
                text = if (visualState.title.isNotBlank()) {
                    "${visualState.title} • ${visualState.artist.ifBlank { settings.mode.title }}"
                } else {
                    "${settings.mode.title} • ${settings.effectiveFps()} FPS Preview"
                },
                color = Color.White.copy(alpha = 0.9f),
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun StudioToggleCard(
    title: String,
    subtitle: String,
    checked: Boolean,
    accentColor: Color,
    onCheckedChange: (Boolean) -> Unit,
    testTagName: String,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = 0.05f))
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
            )
            Text(
                text = subtitle,
                color = Color.White.copy(alpha = 0.62f),
                fontSize = 12.sp,
                lineHeight = 16.sp,
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = accentColor,
            ),
            modifier = Modifier.testTag(testTagName),
        )
    }
}

@Composable
private fun StudioSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    accentColor: Color,
    onValueChange: (Float) -> Unit,
    testTagName: String,
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(text = label, color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp)
            Text(
                text = valueText,
                color = accentColor,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = accentColor,
                activeTrackColor = accentColor,
            ),
            modifier = Modifier.testTag(testTagName),
        )
    }
}
