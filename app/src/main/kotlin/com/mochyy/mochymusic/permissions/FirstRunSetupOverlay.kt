package com.mochyy.mochymusic.permissions

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mochyy.mochymusic.R

private enum class FirstRunSetupStep {
    Notifications,
    MusicFiles,
    Battery,
    LaterFeatures,
    AllSet,
}

/**
 * Friendly, skippable step-by-step permissions setup shown once after the Privacy Notice is
 * accepted, and reopenable anytime from Settings -> Permissions and setup.
 *
 * - Asks only permissions that apply to this device's Android version, one by one.
 * - Never asks for Microphone, Exact Alarms, or Install Unknown Apps here (shows Later info rows).
 * - Never loops or nags: each permission step is requested at most once per run; permanently
 *   denied permissions offer "Open settings" instead of re-prompting.
 */
@Composable
fun FirstRunSetupOverlay(
    onFinished: () -> Unit,
    reopenedFromSettings: Boolean = false,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val steps = remember(reopenedFromSettings) {
        buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                (reopenedFromSettings || !AppPermissionHelper.isNotificationsGranted(context))
            ) {
                add(FirstRunSetupStep.Notifications)
            }
            if (reopenedFromSettings || !AppPermissionHelper.isAudioLibraryGranted(context)) {
                add(FirstRunSetupStep.MusicFiles)
            }
            if (!AppPermissionHelper.isBatteryUnrestricted(context)) {
                add(FirstRunSetupStep.Battery)
            }
            add(FirstRunSetupStep.LaterFeatures)
            add(FirstRunSetupStep.AllSet)
        }
    }

    var currentIndex by remember(steps) { mutableIntStateOf(0) }
    var askedSteps by remember { mutableStateOf(setOf<FirstRunSetupStep>()) }
    var openedSettingsForStep by remember { mutableStateOf<FirstRunSetupStep?>(null) }
    var statusRefreshTick by remember { mutableIntStateOf(0) }

    val currentStep = steps.getOrElse(currentIndex) { FirstRunSetupStep.AllSet }

    fun advanceStep() {
        if (currentIndex < steps.lastIndex) {
            currentIndex += 1
        } else {
            onFinished()
        }
    }

    // Refresh permission state on return from system settings (e.g. Battery or App Settings)
    DisposableEffect(lifecycleOwner, currentStep, openedSettingsForStep) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                statusRefreshTick += 1
                val returnedFrom = openedSettingsForStep
                if (returnedFrom != null) {
                    openedSettingsForStep = null
                    when (returnedFrom) {
                        FirstRunSetupStep.Battery -> {
                            // Asked once; advance whether the user changed battery settings or not
                            if (currentStep == FirstRunSetupStep.Battery) {
                                advanceStep()
                            }
                        }
                        FirstRunSetupStep.Notifications -> {
                            if (currentStep == FirstRunSetupStep.Notifications &&
                                AppPermissionHelper.isNotificationsGranted(context)
                            ) {
                                AppPermissionHelper.resetDenials(context, Manifest.permission.POST_NOTIFICATIONS)
                                advanceStep()
                            }
                        }
                        FirstRunSetupStep.MusicFiles -> {
                            if (currentStep == FirstRunSetupStep.MusicFiles &&
                                AppPermissionHelper.isAudioLibraryGranted(context)
                            ) {
                                AppPermissionHelper.resetDenials(context, AppPermissionHelper.audioLibraryPermission())
                                advanceStep()
                            }
                        }
                        else -> Unit
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val notificationsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            AppPermissionHelper.resetDenials(context, Manifest.permission.POST_NOTIFICATIONS)
            advanceStep()
        } else {
            AppPermissionHelper.recordDenial(context, Manifest.permission.POST_NOTIFICATIONS)
            statusRefreshTick += 1
            val permanentlyDenied = AppPermissionHelper.isPermanentlyDenied(
                context = context,
                permission = Manifest.permission.POST_NOTIFICATIONS,
                askedThisRun = true,
            )
            if (!permanentlyDenied) {
                // Asked once this run; move on smoothly without nagging
                advanceStep()
            }
        }
    }

    val audioFilesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val permission = AppPermissionHelper.audioLibraryPermission()
        if (granted) {
            AppPermissionHelper.resetDenials(context, permission)
            advanceStep()
        } else {
            AppPermissionHelper.recordDenial(context, permission)
            statusRefreshTick += 1
            val permanentlyDenied = AppPermissionHelper.isPermanentlyDenied(
                context = context,
                permission = permission,
                askedThisRun = true,
            )
            if (!permanentlyDenied) {
                advanceStep()
            }
        }
    }

    // Back always skips/dismisses so onboarding never traps the user
    BackHandler { onFinished() }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(90f)
            .testTag("first_run_setup_overlay"),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Top bar: step indicator + Skip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 520.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(
                        R.string.setup_step_counter,
                        currentIndex + 1,
                        steps.size,
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (currentStep != FirstRunSetupStep.AllSet) {
                    TextButton(
                        onClick = onFinished,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("first_run_setup_skip_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.setup_skip),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                } else {
                    Spacer(Modifier.height(48.dp))
                }
            }

            Spacer(Modifier.height(8.dp))

            // Segmented step progress bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 520.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                steps.indices.forEach { index ->
                    val filled = index <= currentIndex
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(
                                if (filled) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceContainerHighest,
                            ),
                    )
                }
            }

            Spacer(Modifier.height(24.dp))

            // Step content
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .widthIn(max = 520.dp),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedContent(
                    targetState = Pair(currentStep, statusRefreshTick),
                    transitionSpec = {
                        fadeIn(tween(180)) togetherWith fadeOut(tween(140))
                    },
                    label = "first_run_setup_step",
                ) { (step, _) ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        when (step) {
                            FirstRunSetupStep.Notifications -> {
                                val granted = AppPermissionHelper.isNotificationsGranted(context)
                                val permanentlyDenied = AppPermissionHelper.isPermanentlyDenied(
                                    context = context,
                                    permission = Manifest.permission.POST_NOTIFICATIONS,
                                    askedThisRun = step in askedSteps,
                                )
                                SetupStepIconBadge(
                                    iconRes = R.drawable.notification,
                                    contentDescription = stringResource(R.string.setup_notifications_title),
                                )
                                Text(
                                    text = stringResource(R.string.setup_notifications_title),
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center,
                                )
                                Text(
                                    text = stringResource(R.string.setup_notifications_reason),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                                if (granted) {
                                    AlreadyAllowedChip()
                                } else if (permanentlyDenied) {
                                    Text(
                                        text = stringResource(R.string.setup_permission_denied_hint),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }

                            FirstRunSetupStep.MusicFiles -> {
                                val permission = AppPermissionHelper.audioLibraryPermission()
                                val granted = AppPermissionHelper.isAudioLibraryGranted(context)
                                val permanentlyDenied = AppPermissionHelper.isPermanentlyDenied(
                                    context = context,
                                    permission = permission,
                                    askedThisRun = step in askedSteps,
                                )
                                SetupStepIconBadge(
                                    iconRes = R.drawable.library_music,
                                    contentDescription = stringResource(R.string.setup_music_files_title),
                                )
                                Text(
                                    text = stringResource(R.string.setup_music_files_title),
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center,
                                )
                                Text(
                                    text = stringResource(R.string.setup_music_files_reason),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                                if (granted) {
                                    AlreadyAllowedChip()
                                } else if (permanentlyDenied) {
                                    Text(
                                        text = stringResource(R.string.setup_permission_denied_hint),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }

                            FirstRunSetupStep.Battery -> {
                                SetupStepIconBadge(
                                    iconRes = R.drawable.ic_battery_unrestricted,
                                    contentDescription = stringResource(R.string.setup_battery_title),
                                )
                                Text(
                                    text = stringResource(R.string.setup_battery_title),
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center,
                                )
                                Text(
                                    text = stringResource(R.string.setup_battery_reason),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                                Text(
                                    text = stringResource(R.string.setup_battery_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                            }

                            FirstRunSetupStep.LaterFeatures -> {
                                SetupStepIconBadge(
                                    iconRes = R.drawable.security,
                                    contentDescription = stringResource(R.string.setup_later_title),
                                )
                                Text(
                                    text = stringResource(R.string.setup_later_title),
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center,
                                )
                                Text(
                                    text = stringResource(R.string.setup_later_subtitle),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                                Spacer(Modifier.height(4.dp))
                                LaterPermissionInfoRow(
                                    iconRes = R.drawable.mic,
                                    title = stringResource(R.string.setup_later_mic_title),
                                    reason = stringResource(R.string.setup_later_mic_reason),
                                )
                                LaterPermissionInfoRow(
                                    iconRes = R.drawable.timer,
                                    title = stringResource(R.string.setup_later_alarms_title),
                                    reason = stringResource(R.string.setup_later_alarms_reason),
                                )
                            }

                            FirstRunSetupStep.AllSet -> {
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    modifier = Modifier.size(84.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Rounded.CheckCircle,
                                            contentDescription = stringResource(R.string.setup_all_set_title),
                                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.size(44.dp),
                                        )
                                    }
                                }
                                Text(
                                    text = stringResource(R.string.setup_all_set_title),
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center,
                                )
                                Text(
                                    text = stringResource(R.string.setup_all_set_subtitle),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(20.dp))

            // Action buttons
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 520.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (currentStep) {
                    FirstRunSetupStep.Notifications -> {
                        val granted = AppPermissionHelper.isNotificationsGranted(context)
                        val permanentlyDenied = AppPermissionHelper.isPermanentlyDenied(
                            context = context,
                            permission = Manifest.permission.POST_NOTIFICATIONS,
                            askedThisRun = currentStep in askedSteps,
                        )
                        if (granted) {
                            Button(
                                onClick = { advanceStep() },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 52.dp)
                                    .testTag("setup_notifications_continue_button"),
                            ) {
                                Text(stringResource(R.string.setup_continue), fontWeight = FontWeight.SemiBold)
                            }
                        } else {
                            Button(
                                onClick = {
                                    if (permanentlyDenied) {
                                        openedSettingsForStep = FirstRunSetupStep.Notifications
                                        AppPermissionHelper.openAppSettings(context)
                                    } else if (currentStep !in askedSteps) {
                                        askedSteps = askedSteps + currentStep
                                        notificationsLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    } else {
                                        advanceStep()
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 52.dp)
                                    .testTag("setup_notifications_allow_button"),
                            ) {
                                Text(
                                    text = stringResource(
                                        if (permanentlyDenied) R.string.setup_open_settings else R.string.setup_allow,
                                    ),
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            OutlinedButton(
                                onClick = { advanceStep() },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("setup_notifications_not_now_button"),
                            ) {
                                Text(stringResource(R.string.setup_not_now))
                            }
                        }
                    }

                    FirstRunSetupStep.MusicFiles -> {
                        val permission = AppPermissionHelper.audioLibraryPermission()
                        val granted = AppPermissionHelper.isAudioLibraryGranted(context)
                        val permanentlyDenied = AppPermissionHelper.isPermanentlyDenied(
                            context = context,
                            permission = permission,
                            askedThisRun = currentStep in askedSteps,
                        )
                        if (granted) {
                            Button(
                                onClick = { advanceStep() },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 52.dp)
                                    .testTag("setup_music_continue_button"),
                            ) {
                                Text(stringResource(R.string.setup_continue), fontWeight = FontWeight.SemiBold)
                            }
                        } else {
                            Button(
                                onClick = {
                                    if (permanentlyDenied) {
                                        openedSettingsForStep = FirstRunSetupStep.MusicFiles
                                        AppPermissionHelper.openAppSettings(context)
                                    } else if (currentStep !in askedSteps) {
                                        askedSteps = askedSteps + currentStep
                                        audioFilesLauncher.launch(permission)
                                    } else {
                                        advanceStep()
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 52.dp)
                                    .testTag("setup_music_allow_button"),
                            ) {
                                Text(
                                    text = stringResource(
                                        if (permanentlyDenied) R.string.setup_open_settings else R.string.setup_allow,
                                    ),
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            OutlinedButton(
                                onClick = { advanceStep() },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("setup_music_not_now_button"),
                            ) {
                                Text(stringResource(R.string.setup_not_now))
                            }
                        }
                    }

                    FirstRunSetupStep.Battery -> {
                        Button(
                            onClick = {
                                if (currentStep !in askedSteps) {
                                    askedSteps = askedSteps + currentStep
                                    openedSettingsForStep = FirstRunSetupStep.Battery
                                    AppPermissionHelper.openBatteryOptimizationSettings(context)
                                } else {
                                    advanceStep()
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .testTag("setup_battery_allow_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.setup_allow),
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        OutlinedButton(
                            onClick = { advanceStep() },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("setup_battery_not_now_button"),
                        ) {
                            Text(stringResource(R.string.setup_not_now))
                        }
                    }

                    FirstRunSetupStep.LaterFeatures -> {
                        Button(
                            onClick = { advanceStep() },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .testTag("setup_later_continue_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.setup_continue),
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    FirstRunSetupStep.AllSet -> {
                        Button(
                            onClick = onFinished,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .testTag("setup_done_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.setup_done),
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SetupStepIconBadge(
    iconRes: Int,
    contentDescription: String,
) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier.size(80.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = contentDescription,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(36.dp),
            )
        }
    }
}

@Composable
private fun AlreadyAllowedChip() {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = stringResource(R.string.setup_already_allowed),
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = stringResource(R.string.setup_already_allowed),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

@Composable
private fun LaterPermissionInfoRow(
    iconRes: Int,
    title: String,
    reason: String,
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        painter = painterResource(iconRes),
                        contentDescription = title,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                    ) {
                        Text(
                            text = stringResource(R.string.setup_later_badge),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
                Text(
                    text = reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
