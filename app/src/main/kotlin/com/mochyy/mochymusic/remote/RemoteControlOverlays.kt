package com.mochyy.mochymusic.remote

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mochyy.mochymusic.R
import kotlinx.coroutines.delay
import java.time.Instant

/**
 * Opens an external http/https URL safely using ACTION_VIEW.
 * Returns true if an activity was launched.
 */
fun openExternalUrlSafely(context: Context, rawUrl: String?): Boolean {
    val uri = safeExternalUriOrNull(rawUrl) ?: return false
    return runCatching {
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.onFailure {
        Toast.makeText(context, "Could not open link", Toast.LENGTH_SHORT).show()
    }.getOrDefault(false)
}

/**
 * Hosts remote Suspended (ban), Maintenance, Forced Update, Privacy Notice, Direct Messages,
 * Optional Update, and one-time Announcement UI driven by [RemoteConfigRepository].
 */
@Composable
fun RemoteControlOverlayHost(
    repository: RemoteConfigRepository,
    launchIntroDone: Boolean,
) {
    val context = LocalContext.current
    val snapshot by repository.snapshot.collectAsState()
    val isRefreshing by repository.isRefreshing.collectAsState()
    val isHeartbeatRefreshing by repository.isHeartbeatRefreshing.collectAsState()
    val dismissedOptionalVersion by repository.dismissedOptionalUpdateVersion.collectAsState()
    val seenAnnouncementIds by repository.seenAnnouncementIds.collectAsState()
    val privacyConsentLoaded by repository.privacyConsentLoaded.collectAsState()
    val privacyConsentAccepted by repository.privacyConsentAccepted.collectAsState()
    val userState by repository.userState.collectAsState()
    val shortUserId by repository.shortUserId.collectAsState()
    val pendingDirectMessages by repository.pendingDirectMessages.collectAsState()

    // Re-evaluate ban expiry, 24h freshness, and announcement ends_at on resume and periodically
    val lifecycleOwner = LocalLifecycleOwner.current
    var clockTickMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                clockTickMs = System.currentTimeMillis()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(
        userState.banned,
        userState.bannedUntil,
        snapshot.fetchedAtEpochMs,
        snapshot.appConfig.maintenanceOn,
        snapshot.appConfig.minVersionCode,
        snapshot.announcements.size,
    ) {
        val needsPeriodicTick =
            (userState.banned && !userState.bannedUntil.isNullOrBlank()) ||
                (snapshot.fetchedAtEpochMs > 0L && (snapshot.appConfig.maintenanceOn || snapshot.appConfig.minVersionCode > 0)) ||
                snapshot.announcements.any { !it.endsAt.isNullOrBlank() }
        if (needsPeriodicTick) {
            while (true) {
                clockTickMs = System.currentTimeMillis()
                delay(30_000L)
            }
        }
    }

    val nowMs = maxOf(clockTickMs, System.currentTimeMillis())
    val nowInstant = Instant.ofEpochMilli(nowMs)

    // Priority 1: Suspended (Ban) full-screen blocker
    if (userState.isCurrentlyBanned(nowInstant)) {
        SuspendedBlockingScreen(
            reason = userState.banReason?.trim().orEmpty()
                .ifBlank { "Access to ASL Beats has been suspended." },
            bannedUntilFormatted = userState.formattedBannedUntil(),
            shortUserId = shortUserId,
            isRefreshing = isHeartbeatRefreshing,
            onRetry = { repository.retryHeartbeatNow() },
        )
        return
    }

    // Priority 2: Maintenance full-screen blocker (24h freshness rule)
    if (snapshot.shouldShowMaintenance(nowMs = nowMs)) {
        MaintenanceBlockingScreen(
            message = snapshot.appConfig.maintenanceMessage
                .trim()
                .ifBlank { "ASL Beats is undergoing maintenance right now. Please try again shortly." },
            isRefreshing = isRefreshing,
            onRetry = { repository.triggerRefresh(force = true) },
        )
        return
    }

    // Priority 3: Forced Update full-screen blocker (24h freshness rule)
    if (snapshot.shouldForceUpdate(nowMs = nowMs)) {
        ForcedUpdateBlockingScreen(
            changelog = snapshot.appConfig.changelog.trim(),
            downloadUrl = snapshot.appConfig.downloadUrl,
            isRefreshing = isRefreshing,
            onDownload = { openExternalUrlSafely(context, snapshot.appConfig.downloadUrl) },
            onRetry = { repository.triggerRefresh(force = true) },
        )
        return
    }

    if (!launchIntroDone) return

    // Priority 4: First-launch Privacy Notice (gates heartbeat, mark_message_read, send_feedback)
    if (privacyConsentLoaded && !privacyConsentAccepted) {
        PrivacyNoticeDialog(
            onAgree = { repository.acceptPrivacyNotice() },
            onOpenPrivacyPolicy = { openExternalUrlSafely(context, SupabaseConfig.PRIVACY_POLICY_URL) },
        )
        return
    }

    // Priority 5: Direct messages from heartbeat reply (shown once each; OK calls mark_message_read)
    val directMessage = pendingDirectMessages.firstOrNull()
    if (privacyConsentAccepted && directMessage != null) {
        DirectMessageDialog(
            message = directMessage,
            onConfirm = { repository.acknowledgeDirectMessage(directMessage.id) },
        )
        return
    }

    // Priority 6: Optional update popup (once per versionCode)
    if (snapshot.shouldShowOptionalUpdate(dismissedOptionalVersion, nowMs = nowMs)) {
        val latestVersionCode = snapshot.appConfig.latestVersionCode
        val changelog = snapshot.appConfig.changelog.trim()
        AlertDialog(
            onDismissRequest = { repository.dismissOptionalUpdate(latestVersionCode) },
            icon = {
                Icon(
                    painter = painterResource(R.drawable.update),
                    contentDescription = "Update available",
                    tint = MaterialTheme.colorScheme.primary,
                )
            },
            title = {
                Text(
                    text = "Update Available",
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = if (changelog.isNotBlank()) changelog else "A newer version of ASL Beats is ready to download.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        repository.dismissOptionalUpdate(latestVersionCode)
                        openExternalUrlSafely(context, snapshot.appConfig.downloadUrl)
                    },
                    modifier = Modifier.testTag("remote_optional_update_download_button"),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.download),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Download")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { repository.dismissOptionalUpdate(latestVersionCode) },
                    modifier = Modifier.testTag("remote_optional_update_later_button"),
                ) {
                    Text("Later")
                }
            },
        )
        return
    }

    // Priority 7: One-time announcements
    val announcement = snapshot.nextUnseenAnnouncement(seenAnnouncementIds, nowInstant = nowInstant)
    if (announcement != null) {
        val hasActionButton = !announcement.buttonText.isNullOrBlank() &&
            safeExternalUriOrNull(announcement.buttonUrl) != null
        AlertDialog(
            onDismissRequest = { repository.markAnnouncementSeen(announcement.id) },
            icon = {
                Icon(
                    painter = painterResource(R.drawable.notification),
                    contentDescription = "Announcement",
                    tint = MaterialTheme.colorScheme.primary,
                )
            },
            title = {
                Text(
                    text = announcement.title.trim().ifBlank { "Announcement" },
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 280.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    if (announcement.displayMessage.isNotBlank()) {
                        Text(
                            text = announcement.displayMessage.trim(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                if (hasActionButton) {
                    Button(
                        onClick = {
                            repository.markAnnouncementSeen(announcement.id)
                            openExternalUrlSafely(context, announcement.buttonUrl)
                        },
                        modifier = Modifier.testTag("remote_announcement_action_button"),
                    ) {
                        Text(announcement.buttonText!!.trim())
                    }
                } else {
                    Button(
                        onClick = { repository.markAnnouncementSeen(announcement.id) },
                        modifier = Modifier.testTag("remote_announcement_ok_button"),
                    ) {
                        Text("Got it")
                    }
                }
            },
            dismissButton = if (hasActionButton) {
                {
                    TextButton(
                        onClick = { repository.markAnnouncementSeen(announcement.id) },
                        modifier = Modifier.testTag("remote_announcement_dismiss_button"),
                    ) {
                        Text("Close")
                    }
                }
            } else null,
        )
    }
}

@Composable
private fun PrivacyNoticeDialog(
    onAgree: () -> Unit,
    onOpenPrivacyPolicy: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { /* User must tap Agree and continue */ },
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
        ),
        icon = {
            Icon(
                painter = painterResource(R.drawable.security),
                contentDescription = "Privacy notice",
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        title = {
            Text(
                text = "Privacy Notice",
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Text(
                text = "ASL Beats sends a scrambled phone ID, phone model, Android and app version, whether music is playing, usage counts, crash reports, and feedback you write. These are used for statistics, support, and blocking abuse.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        confirmButton = {
            Button(
                onClick = onAgree,
                modifier = Modifier.testTag("privacy_notice_agree_button"),
            ) {
                Text("Agree and continue")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onOpenPrivacyPolicy,
                modifier = Modifier.testTag("privacy_notice_policy_button"),
            ) {
                Text("Privacy policy")
            }
        },
    )
}

@Composable
private fun DirectMessageDialog(
    message: RemoteDirectMessage,
    onConfirm: () -> Unit,
) {
    val isWarning = message.isWarning
    AlertDialog(
        onDismissRequest = onConfirm,
        icon = {
            if (isWarning) {
                Icon(
                    imageVector = Icons.Rounded.Warning,
                    contentDescription = "Warning",
                    tint = MaterialTheme.colorScheme.error,
                )
            } else {
                Icon(
                    painter = painterResource(R.drawable.notification),
                    contentDescription = "Notice",
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        },
        title = {
            Text(
                text = message.title.trim().ifBlank { if (isWarning) "Warning" else "Notice" },
                fontWeight = FontWeight.SemiBold,
                color = if (isWarning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 280.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (isWarning) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = message.body.trim(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                } else {
                    Text(
                        text = message.body.trim(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = if (isWarning) {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    )
                } else {
                    ButtonDefaults.buttonColors()
                },
                modifier = Modifier.testTag("remote_direct_message_ok_button"),
            ) {
                Text("OK")
            }
        },
    )
}

@Composable
private fun SuspendedBlockingScreen(
    reason: String,
    bannedUntilFormatted: String?,
    shortUserId: String,
    isRefreshing: Boolean,
    onRetry: () -> Unit,
) {
    BackHandler(enabled = true) { /* Prevent dismissing Suspended screen */ }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxSize()
            .zIndex(1100f)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            )
            .testTag("remote_suspended_screen"),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 460.dp)
                    .fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.errorContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Warning,
                        contentDescription = "Suspended",
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(36.dp),
                    )
                }

                Text(
                    text = "Suspended",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                )

                Text(
                    text = reason,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )

                if (!bannedUntilFormatted.isNullOrBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "Ends",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = bannedUntilFormatted,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }

                if (shortUserId.isNotBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "ASL ID",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = shortUserId.take(12),
                                style = MaterialTheme.typography.titleMedium,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.testTag("remote_suspended_short_id"),
                            )
                        }
                    }
                }

                Spacer(Modifier.height(4.dp))

                Button(
                    onClick = onRetry,
                    enabled = !isRefreshing,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("remote_suspended_retry_button"),
                ) {
                    if (isRefreshing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Retry")
                    }
                }
            }
        }
    }
}

@Composable
private fun MaintenanceBlockingScreen(
    message: String,
    isRefreshing: Boolean,
    onRetry: () -> Unit,
) {
    BackHandler(enabled = true) { /* Prevent dismissing blocking maintenance screen */ }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxSize()
            .zIndex(1000f)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            )
            .testTag("remote_maintenance_screen"),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 460.dp)
                    .fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Build,
                        contentDescription = "Maintenance",
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(36.dp),
                    )
                }

                Text(
                    text = "Under Maintenance",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )

                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )

                Spacer(Modifier.height(8.dp))

                Button(
                    onClick = onRetry,
                    enabled = !isRefreshing,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("remote_maintenance_retry_button"),
                ) {
                    if (isRefreshing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Retry")
                    }
                }
            }
        }
    }
}

@Composable
private fun ForcedUpdateBlockingScreen(
    changelog: String,
    downloadUrl: String,
    isRefreshing: Boolean,
    onDownload: () -> Unit,
    onRetry: () -> Unit,
) {
    BackHandler(enabled = true) { /* Prevent dismissing forced update screen */ }

    val hasValidDownload = safeExternalUriOrNull(downloadUrl) != null

    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxSize()
            .zIndex(1000f)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            )
            .testTag("remote_force_update_screen"),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 460.dp)
                    .fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.update),
                        contentDescription = "Update required",
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(36.dp),
                    )
                }

                Text(
                    text = "Update Required",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )

                Text(
                    text = "Please update ASL Beats to the latest version to continue.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )

                if (changelog.isNotBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .verticalScroll(rememberScrollState())
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "What's New",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = changelog,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(4.dp))

                if (hasValidDownload) {
                    Button(
                        onClick = onDownload,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("remote_force_update_download_button"),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.download),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Download")
                    }
                } else {
                    OutlinedButton(
                        onClick = onRetry,
                        enabled = !isRefreshing,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("remote_force_update_retry_button"),
                    ) {
                        Text(if (isRefreshing) "Checking..." else "Check Again")
                    }
                }
            }
        }
    }
}

/**
 * Safe fallback screen shown when a feature is switched off via Supabase `feature_flags`.
 */
@Composable
fun FeatureDisabledScreen(
    title: String,
    message: String,
    onBack: () -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .testTag("feature_disabled_back_button"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                )
            }

            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .widthIn(max = 420.dp)
                    .padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.secondaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(32.dp),
                    )
                }

                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )

                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )

                Spacer(Modifier.height(8.dp))

                Button(
                    onClick = onBack,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("feature_disabled_close_button"),
                ) {
                    Text("Go Back")
                }
            }
        }
    }
}
