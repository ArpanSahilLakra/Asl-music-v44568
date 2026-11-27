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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavController
import com.mochyy.mochymusic.LocalPlayerAwareWindowInsets
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.permissions.AppPermissionHelper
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
    var microphoneAllowed by remember { mutableStateOf(AppPermissionHelper.isMicrophoneGranted(context)) }
    var exactAlarmsAllowed by remember { mutableStateOf(AppPermissionHelper.isExactAlarmGranted(context)) }

    fun refreshAll() {
        notificationsAllowed = AppPermissionHelper.isNotificationsGranted(context)
        audioLibraryAllowed = AppPermissionHelper.isAudioLibraryGranted(context)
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
        title = "Allow Notifications",
        rationale = "ASL Beats uses notifications for offline download progress and scheduled music alarms. Media playback controls always work even without this permission.",
    ) { refreshAll() }

    val audioLibraryRequester = rememberAppPermissionRequester(
        permission = AppPermissionHelper.audioLibraryPermission(),
        title = "Allow Music & Audio Files",
        rationale = "ASL Beats needs access to your device's audio files to scan and play your local music library.",
    ) { refreshAll() }

    val microphoneRequester = rememberAppPermissionRequester(
        permission = Manifest.permission.RECORD_AUDIO,
        title = "Allow Microphone Access",
        rationale = "ASL Beats only uses the microphone when you tap the mic for AI DJ voice commands or Hum Search.",
    ) { refreshAll() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Permissions", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(
                        onClick = { navController.navigateUp() },
                        modifier = Modifier.testTag("permissions_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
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
                text = "ASL Beats only asks for permissions when you use the feature that needs them. Streaming, media controls, equalizer, and offline downloads into app storage work with minimal access.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            PermissionStatusCard(
                iconRes = R.drawable.notification,
                title = "Notifications",
                description = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    "Shows offline download progress and music alarm alerts. Playback notifications remain available even if turned off."
                } else {
                    "Allowed automatically on Android 12 and earlier."
                },
                allowed = notificationsAllowed,
                actionLabel = if (notificationsAllowed) "Manage" else "Allow",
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
                title = "Music & audio files",
                description = "Lets ASL Beats scan and play audio tracks stored on your device in Local Library.",
                allowed = audioLibraryAllowed,
                actionLabel = if (audioLibraryAllowed) "Manage" else "Allow",
                testTag = "permission_item_audio",
                onAction = {
                    if (audioLibraryAllowed) {
                        AppPermissionHelper.openAppSettings(context)
                    } else {
                        audioLibraryRequester.request()
                    }
                },
            )

            PermissionStatusCard(
                iconRes = R.drawable.mic,
                title = "Microphone",
                description = "Used only when you tap the mic for AI DJ voice requests or Hum Search. Audio visualizer does not need microphone access.",
                allowed = microphoneAllowed,
                actionLabel = if (microphoneAllowed) "Manage" else "Allow",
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
                title = "Alarms & reminders",
                description = "Lets Music Alarms wake you with music at the exact minute instead of a few minutes late.",
                allowed = exactAlarmsAllowed,
                actionLabel = if (exactAlarmsAllowed) "Manage" else "Open Settings",
                testTag = "permission_item_exact_alarms",
                onAction = { AppPermissionHelper.openExactAlarmSettings(context) },
            )

            Spacer(Modifier.height(16.dp))
        }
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
