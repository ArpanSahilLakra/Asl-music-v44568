package com.mochyy.mochymusic.ui.screens.settings

import android.Manifest
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.annotation.DrawableRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavController
import com.mochyy.mochymusic.LocalPlayerAwareWindowInsets
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.permissions.AppPermissionHelper
import com.mochyy.mochymusic.permissions.FirstRunSetupOverlay
import com.mochyy.mochymusic.permissions.rememberAppPermissionRequester

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PermissionsSettingsScreen(
    navController: NavController,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var notificationsAllowed by remember { mutableStateOf(AppPermissionHelper.isNotificationsGranted(context)) }
    var audioLibraryAllowed by remember { mutableStateOf(AppPermissionHelper.isAudioLibraryGranted(context)) }
    var batteryUnrestricted by remember { mutableStateOf(AppPermissionHelper.isBatteryUnrestricted(context)) }
    var microphoneAllowed by remember { mutableStateOf(AppPermissionHelper.isMicrophoneGranted(context)) }
    var exactAlarmsAllowed by remember { mutableStateOf(AppPermissionHelper.isExactAlarmGranted(context)) }
    var showGuidedSetup by remember { mutableStateOf(false) }

    fun refreshAll() {
        notificationsAllowed = AppPermissionHelper.isNotificationsGranted(context)
        audioLibraryAllowed = AppPermissionHelper.isAudioLibraryGranted(context)
        batteryUnrestricted = AppPermissionHelper.isBatteryUnrestricted(context)
        microphoneAllowed = AppPermissionHelper.isMicrophoneGranted(context)
        exactAlarmsAllowed = AppPermissionHelper.isExactAlarmGranted(context)
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshAll()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val notificationsRequester = rememberAppPermissionRequester(
        permission = Manifest.permission.POST_NOTIFICATIONS,
        title = stringResource(R.string.setup_notifications_title),
        rationale = stringResource(R.string.setup_notifications_reason),
    ) { refreshAll() }

    val audioLibraryRequester = rememberAppPermissionRequester(
        permission = AppPermissionHelper.audioLibraryPermission(),
        title = stringResource(R.string.setup_music_files_title),
        rationale = stringResource(R.string.setup_music_files_reason),
    ) { refreshAll() }

    val microphoneRequester = rememberAppPermissionRequester(
        permission = Manifest.permission.RECORD_AUDIO,
        title = stringResource(R.string.setup_later_mic_title),
        rationale = stringResource(R.string.setup_later_mic_reason),
    ) { refreshAll() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.settings_permissions_and_setup),
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = { navController.navigateUp() },
                        modifier = Modifier.testTag("permissions_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.back),
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .windowInsetsPadding(LocalPlayerAwareWindowInsets.current.only(WindowInsetsSides.Bottom))
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.permissions_screen_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // Guided setup launcher card
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("permissions_run_setup_card"),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.permissions_setup_guide_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Text(
                            text = stringResource(R.string.permissions_setup_guide_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                        )
                    }
                    Button(
                        onClick = { showGuidedSetup = true },
                        modifier = Modifier.testTag("permissions_run_setup_button"),
                    ) {
                        Text(stringResource(R.string.permissions_setup_guide_button))
                    }
                }
            }

            PermissionStatusCard(
                iconRes = R.drawable.notification,
                title = stringResource(R.string.setup_notifications_title),
                description = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    stringResource(R.string.setup_notifications_reason)
                } else {
                    stringResource(R.string.permissions_notifications_legacy_desc)
                },
                allowed = notificationsAllowed,
                actionLabel = stringResource(if (notificationsAllowed) R.string.permissions_manage else R.string.setup_allow),
                testTag = "permission_item_notifications",
                onAction = {
                    if (notificationsAllowed) {
                        AppPermissionHelper.openAppSettings(context)
                    } else {
                        notificationsRequester.request()
                    }
                },
            )

            PermissionStatusCard(
                iconRes = R.drawable.library_music,
                title = stringResource(R.string.setup_music_files_title),
                description = stringResource(R.string.setup_music_files_reason),
                allowed = audioLibraryAllowed,
                actionLabel = stringResource(if (audioLibraryAllowed) R.string.permissions_manage else R.string.setup_allow),
                testTag = "permission_item_audio",
                onAction = {
                    if (audioLibraryAllowed) {
                        AppPermissionHelper.openAppSettings(context)
                    } else {
                        audioLibraryRequester.request()
                    }
                },
            )

            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("permission_item_battery"),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_battery_unrestricted),
                            contentDescription = stringResource(R.string.setup_battery_title),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(24.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.setup_battery_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = if (batteryUnrestricted) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.errorContainer
                            },
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Icon(
                                    imageVector = if (batteryUnrestricted) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
                                    contentDescription = stringResource(
                                        if (batteryUnrestricted) R.string.permissions_status_allowed else R.string.permissions_status_restricted,
                                    ),
                                    tint = if (batteryUnrestricted) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onErrorContainer
                                    },
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = stringResource(
                                        if (batteryUnrestricted) R.string.permissions_status_allowed else R.string.permissions_status_restricted,
                                    ),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (batteryUnrestricted) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onErrorContainer
                                    },
                                )
                            }
                        }
                    }

                    Text(
                        text = stringResource(R.string.setup_battery_reason),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        if (batteryUnrestricted) {
                            OutlinedButton(
                                onClick = { AppPermissionHelper.openBatteryOptimizationSettings(context) },
                                modifier = Modifier.testTag("permission_item_battery_action"),
                            ) {
                                Text(stringResource(R.string.permissions_manage))
                            }
                        } else {
                            Button(
                                onClick = { AppPermissionHelper.openBatteryOptimizationSettings(context) },
                                modifier = Modifier.testTag("permission_item_battery_action"),
                            ) {
                                Text(stringResource(R.string.setup_open_settings))
                            }
                        }
                    }
                }
            }

            PermissionStatusCard(
                iconRes = R.drawable.mic,
                title = stringResource(R.string.setup_later_mic_title),
                description = stringResource(R.string.setup_later_mic_reason),
                allowed = microphoneAllowed,
                actionLabel = stringResource(if (microphoneAllowed) R.string.permissions_manage else R.string.setup_allow),
                testTag = "permission_item_microphone",
                onAction = {
                    if (microphoneAllowed) {
                        AppPermissionHelper.openAppSettings(context)
                    } else {
                        microphoneRequester.request()
                    }
                },
            )

            PermissionStatusCard(
                iconRes = R.drawable.timer,
                title = stringResource(R.string.setup_later_alarms_title),
                description = stringResource(R.string.setup_later_alarms_reason),
                allowed = exactAlarmsAllowed,
                actionLabel = stringResource(if (exactAlarmsAllowed) R.string.permissions_manage else R.string.setup_open_settings),
                testTag = "permission_item_exact_alarms",
                onAction = { AppPermissionHelper.openExactAlarmSettings(context) },
            )

            Spacer(Modifier.height(16.dp))
        }
    }

    if (showGuidedSetup) {
        FirstRunSetupOverlay(
            reopenedFromSettings = true,
            onFinished = {
                showGuidedSetup = false
                refreshAll()
            },
        )
    }
}

@Composable
private fun PermissionStatusCard(
    @DrawableRes iconRes: Int,
    title: String,
    description: String,
    allowed: Boolean,
    actionLabel: String,
    testTag: String,
    onAction: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = title,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (allowed) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.errorContainer
                    },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Icon(
                            imageVector = if (allowed) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
                            contentDescription = if (allowed) "Allowed" else "Not allowed",
                            tint = if (allowed) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onErrorContainer
                            },
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = if (allowed) "Allowed" else "Not allowed",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = if (allowed) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onErrorContainer
                            },
                        )
                    }
                }
            }

            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                if (allowed) {
                    OutlinedButton(
                        onClick = onAction,
                        modifier = Modifier.testTag("${testTag}_action"),
                    ) {
                        Text(actionLabel)
                    }
                } else {
                    Button(
                        onClick = onAction,
                        modifier = Modifier.testTag("${testTag}_action"),
                    ) {
                        Text(actionLabel)
                    }
                }
            }
        }
    }
}
