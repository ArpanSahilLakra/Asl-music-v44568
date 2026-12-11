package com.mochyy.mochymusic.remote

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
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
import com.mochyy.mochymusic.permissions.AppPermissionHelper
import com.mochyy.mochymusic.permissions.FirstRunSetupOverlay
import com.mochyy.mochymusic.core.updater.canInstallPackages
import com.mochyy.mochymusic.core.updater.clearDownloadedApks
import com.mochyy.mochymusic.core.updater.createInstallApkIntent
import com.mochyy.mochymusic.core.updater.createInstallPermissionIntent
import com.mochyy.mochymusic.core.updater.downloadApkFromUrl
import com.mochyy.mochymusic.core.updater.downloadmanager.DownloadNotificationManager
import com.mochyy.mochymusic.core.updater.formatBytes
import com.mochyy.mochymusic.core.updater.isAllowedReleaseDownloadUrl
import com.mochyy.mochymusic.core.updater.verifyApkSignatureMatchesInstalled
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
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
        Toast.makeText(context, context.getString(R.string.remote_update_open_link_failed), Toast.LENGTH_SHORT).show()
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
    val coroutineScope = rememberCoroutineScope()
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
    val isPlaying by repository.isPlaying.collectAsState()
    val interstitialStateLoaded by repository.interstitialStateLoaded.collectAsState()
    val accountManager = com.mochyy.mochymusic.account.LocalAccountManager.current
    val driveBackupManager = com.mochyy.mochymusic.backup.LocalDriveBackupManager.current
    val accountState = accountManager?.accountState?.collectAsState()?.value
        ?: com.mochyy.mochymusic.account.AccountState.Guest
    val accountLoaded = accountManager?.isLoaded?.collectAsState()?.value ?: true
    val firstLaunchSignInHandled = accountManager?.isFirstLaunchPromptHandled?.collectAsState()?.value ?: true
    val freshInstallBackupOffer = driveBackupManager?.freshInstallBackupOffer?.collectAsState()?.value
    var isFirstLaunchSigningIn by remember { mutableStateOf(false) }
    var firstLaunchSignInError by remember { mutableStateOf<String?>(null) }
    var confirmingFreshInstallRestore by remember { mutableStateOf(false) }
    var isRestoringFreshInstall by remember { mutableStateOf(false) }
    var activeInterstitialAd by remember { mutableStateOf<RemoteCustomAd?>(null) }
    var setupDismissedThisSession by remember { mutableStateOf(false) }
    val firstRunSetupCompleted by androidx.compose.runtime.produceState<Boolean?>(
        initialValue = null,
        context,
    ) {
        AppPermissionHelper.firstRunSetupCompletedFlow(context).collect { value = it }
    }

    // In-app update download & installer state (kept at host root so ActivityResult callbacks survive dialog dismissal)
    var updateDownloadJob by remember { mutableStateOf<Job?>(null) }
    var isDownloadingUpdate by remember { mutableStateOf(false) }
    var isVerifyingUpdate by remember { mutableStateOf(false) }
    var updateDownloadProgress by remember { mutableFloatStateOf(0f) }
    var updateDownloadedBytes by remember { mutableLongStateOf(0L) }
    var updateTotalBytes by remember { mutableLongStateOf(-1L) }
    var activeApkFile by remember { mutableStateOf<File?>(null) }
    var pendingPermissionUrl by remember { mutableStateOf<String?>(null) }
    var pendingPermissionOptionalVersion by remember { mutableIntStateOf(0) }
    var notificationInitialized by remember { mutableStateOf(false) }

    // Clean up any leftover APK from a previous install on app startup
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            clearDownloadedApks(context)
        }
    }

    fun cleanupDownloadedUpdate() {
        val fileToDelete = activeApkFile
        activeApkFile = null
        pendingPermissionUrl = null
        pendingPermissionOptionalVersion = 0
        if (notificationInitialized) {
            runCatching { DownloadNotificationManager.cancelNotification() }
        }
        coroutineScope.launch(Dispatchers.IO) {
            fileToDelete?.let { runCatching { if (it.exists()) it.delete() } }
            clearDownloadedApks(context)
        }
    }

    fun fallbackToBrowser(downloadUrl: String, toastResId: Int, optionalVersionCode: Int? = null) {
        cleanupDownloadedUpdate()
        isDownloadingUpdate = false
        isVerifyingUpdate = false
        updateDownloadProgress = 0f
        updateDownloadedBytes = 0L
        updateTotalBytes = -1L
        Toast.makeText(context, context.getString(toastResId), Toast.LENGTH_SHORT).show()
        if (optionalVersionCode != null && optionalVersionCode > 0) {
            repository.dismissOptionalUpdate(optionalVersionCode)
        }
        openExternalUrlSafely(context, downloadUrl)
    }

    val installApkLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) {
        // Delete downloaded APK once user returns from the system package installer
        cleanupDownloadedUpdate()
    }

    fun launchSystemInstaller(apkFile: File, downloadUrl: String, optionalVersionCode: Int?) {
        val launched = runCatching {
            val intent = createInstallApkIntent(context, apkFile, newTask = false)
            installApkLauncher.launch(intent)
            true
        }.getOrDefault(false)

        if (launched) {
            if (notificationInitialized) {
                runCatching { DownloadNotificationManager.cancelNotification() }
            }
            if (optionalVersionCode != null && optionalVersionCode > 0) {
                repository.dismissOptionalUpdate(optionalVersionCode)
            }
        } else {
            fallbackToBrowser(downloadUrl, R.string.remote_update_fallback_browser, optionalVersionCode)
        }
    }

    val installPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) {
        val apk = activeApkFile
        val url = pendingPermissionUrl
        val optVersion = pendingPermissionOptionalVersion.takeIf { it > 0 }
        pendingPermissionUrl = null
        pendingPermissionOptionalVersion = 0

        if (apk != null && apk.exists() && canInstallPackages(context)) {
            launchSystemInstaller(apk, url.orEmpty(), optVersion)
        } else if (!url.isNullOrBlank()) {
            fallbackToBrowser(url, R.string.remote_update_fallback_no_permission, optVersion)
        } else {
            cleanupDownloadedUpdate()
        }
    }

    fun startInAppUpdate(downloadUrl: String, versionLabel: String, optionalVersionCode: Int?) {
        if (isDownloadingUpdate || isVerifyingUpdate) return

        if (!isAllowedReleaseDownloadUrl(downloadUrl)) {
            fallbackToBrowser(downloadUrl, R.string.remote_update_fallback_invalid_url, optionalVersionCode)
            return
        }

        val displayVersion = versionLabel.trim().ifBlank { "latest" }
        runCatching {
            DownloadNotificationManager.initialize(context.applicationContext)
            notificationInitialized = true
            DownloadNotificationManager.updateDownloadProgress(0, displayVersion)
        }

        isDownloadingUpdate = true
        isVerifyingUpdate = false
        updateDownloadProgress = 0f
        updateDownloadedBytes = 0L
        updateTotalBytes = -1L

        updateDownloadJob?.cancel()
        updateDownloadJob = coroutineScope.launch {
            var lastNotifiedPercent = 0
            val downloadResult = downloadApkFromUrl(
                context = context,
                apkUrl = downloadUrl,
                onProgress = { progress, downloaded, total ->
                    updateDownloadProgress = progress
                    updateDownloadedBytes = downloaded
                    updateTotalBytes = total
                    val pct = (progress * 100).toInt().coerceIn(0, 100)
                    if (notificationInitialized && pct != lastNotifiedPercent && (pct == 100 || pct - lastNotifiedPercent >= 5)) {
                        lastNotifiedPercent = pct
                        runCatching {
                            DownloadNotificationManager.updateDownloadProgress(pct, displayVersion)
                        }
                    }
                },
            )

            val apkFile = downloadResult.getOrNull()
            if (apkFile == null || !apkFile.exists()) {
                fallbackToBrowser(downloadUrl, R.string.remote_update_fallback_download_failed, optionalVersionCode)
                return@launch
            }

            isDownloadingUpdate = false
            isVerifyingUpdate = true
            val signatureValid = withContext(Dispatchers.IO) {
                verifyApkSignatureMatchesInstalled(context, apkFile)
            }
            isVerifyingUpdate = false

            if (!signatureValid) {
                runCatching { apkFile.delete() }
                fallbackToBrowser(downloadUrl, R.string.remote_update_fallback_verification_failed, optionalVersionCode)
                return@launch
            }

            activeApkFile = apkFile

            if (canInstallPackages(context)) {
                launchSystemInstaller(apkFile, downloadUrl, optionalVersionCode)
            } else {
                pendingPermissionUrl = downloadUrl
                pendingPermissionOptionalVersion = optionalVersionCode ?: 0
                Toast.makeText(
                    context,
                    context.getString(R.string.remote_update_install_permission_needed),
                    Toast.LENGTH_SHORT,
                ).show()
                val settingsLaunched = runCatching {
                    installPermissionLauncher.launch(createInstallPermissionIntent(context, newTask = false))
                    true
                }.getOrDefault(false)
                if (!settingsLaunched) {
                    fallbackToBrowser(downloadUrl, R.string.remote_update_fallback_no_permission, optionalVersionCode)
                }
            }
        }
    }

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
            isDownloading = isDownloadingUpdate,
            isVerifying = isVerifyingUpdate,
            downloadProgress = updateDownloadProgress,
            downloadedBytes = updateDownloadedBytes,
            totalBytes = updateTotalBytes,
            onDownload = {
                startInAppUpdate(
                    downloadUrl = snapshot.appConfig.downloadUrl,
                    versionLabel = snapshot.appConfig.latestVersionName,
                    optionalVersionCode = null,
                )
            },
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

    // Priority 4.5: First-run Permissions Setup (shown once, strictly after Privacy Notice is accepted)
    if (privacyConsentLoaded && privacyConsentAccepted && firstRunSetupCompleted == false && !setupDismissedThisSession) {
        FirstRunSetupOverlay(
            onFinished = {
                setupDismissedThisSession = true
                coroutineScope.launch {
                    AppPermissionHelper.markFirstRunSetupCompleted(context)
                }
            },
        )
        return
    }

    // Priority 4.75: Optional Google Sign-In prompt (shown once right after FirstRunSetupOverlay)
    if (
        privacyConsentLoaded &&
        privacyConsentAccepted &&
        accountManager != null &&
        accountManager.isGoogleSignInConfigured &&
        accountLoaded &&
        !firstLaunchSignInHandled &&
        accountState is com.mochyy.mochymusic.account.AccountState.Guest
    ) {
        var showShareConsentBeforeFirstLaunchSignIn by remember { mutableStateOf(false) }

        if (showShareConsentBeforeFirstLaunchSignIn) {
            com.mochyy.mochymusic.account.ShareAccountConsentDialog(
                onContinue = {
                    showShareConsentBeforeFirstLaunchSignIn = false
                    if (isFirstLaunchSigningIn) return@ShareAccountConsentDialog
                    isFirstLaunchSigningIn = true
                    firstLaunchSignInError = null
                    coroutineScope.launch {
                        when (val result = accountManager.signInWithGoogle(context)) {
                            is com.mochyy.mochymusic.account.SignInResult.Success -> {
                                isFirstLaunchSigningIn = false
                                driveBackupManager?.checkFreshInstallBackupSilently()
                            }
                            com.mochyy.mochymusic.account.SignInResult.Cancelled -> {
                                isFirstLaunchSigningIn = false
                                firstLaunchSignInError = context.getString(R.string.account_sign_in_cancelled)
                            }
                            is com.mochyy.mochymusic.account.SignInResult.Error -> {
                                isFirstLaunchSigningIn = false
                                firstLaunchSignInError = result.message
                            }
                        }
                    }
                },
                onCancel = {
                    showShareConsentBeforeFirstLaunchSignIn = false
                },
            )
            return
        }

        AlertDialog(
            onDismissRequest = {
                if (!isFirstLaunchSigningIn) {
                    firstLaunchSignInError = null
                    accountManager.markContinueAsGuest()
                }
            },
            properties = DialogProperties(
                dismissOnBackPress = !isFirstLaunchSigningIn,
                dismissOnClickOutside = !isFirstLaunchSigningIn,
            ),
            icon = {
                Icon(
                    painter = painterResource(R.drawable.account),
                    contentDescription = stringResource(R.string.account_first_launch_title),
                    tint = MaterialTheme.colorScheme.primary,
                )
            },
            title = {
                Text(
                    text = stringResource(R.string.account_first_launch_title),
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.account_first_launch_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(R.string.account_developer_notice),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!firstLaunchSignInError.isNullOrBlank()) {
                        Text(
                            text = firstLaunchSignInError.orEmpty(),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (isFirstLaunchSigningIn) return@Button
                        showShareConsentBeforeFirstLaunchSignIn = true
                    },
                    enabled = !isFirstLaunchSigningIn,
                    modifier = Modifier.testTag("first_launch_google_sign_in_button"),
                ) {
                    if (isFirstLaunchSigningIn) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.account_signing_in))
                    } else {
                        Text(stringResource(R.string.account_sign_in_google))
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        firstLaunchSignInError = null
                        accountManager.markContinueAsGuest()
                    },
                    enabled = !isFirstLaunchSigningIn,
                    modifier = Modifier.testTag("first_launch_continue_guest_button"),
                ) {
                    Text(stringResource(R.string.account_continue_guest))
                }
            },
        )
        return
    }

    // Priority 4.85: Fresh-install Google Drive backup found after sign-in
    if (freshInstallBackupOffer != null && driveBackupManager != null) {
        if (confirmingFreshInstallRestore) {
            AlertDialog(
                onDismissRequest = {
                    if (!isRestoringFreshInstall) confirmingFreshInstallRestore = false
                },
                title = {
                    Text(
                        text = stringResource(R.string.drive_backup_restore_confirm_title),
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                text = {
                    Text(
                        text = stringResource(R.string.drive_backup_restore_confirm_message),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            if (isRestoringFreshInstall) return@Button
                            isRestoringFreshInstall = true
                            coroutineScope.launch {
                                val res = driveBackupManager.restoreFromDrive(context, freshInstallBackupOffer.id)
                                isRestoringFreshInstall = false
                                confirmingFreshInstallRestore = false
                                if (res is com.mochyy.mochymusic.backup.DriveBackupOpResult.Error) {
                                    Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        enabled = !isRestoringFreshInstall,
                        modifier = Modifier.testTag("fresh_install_restore_confirm_button"),
                    ) {
                        if (isRestoringFreshInstall) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.drive_backup_restoring))
                        } else {
                            Text(stringResource(R.string.drive_backup_action_restore))
                        }
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = { confirmingFreshInstallRestore = false },
                        enabled = !isRestoringFreshInstall,
                        modifier = Modifier.testTag("fresh_install_restore_back_button"),
                    ) {
                        Text(stringResource(android.R.string.cancel))
                    }
                },
            )
        } else {
            AlertDialog(
                onDismissRequest = { driveBackupManager.dismissFreshInstallOfferPermanently() },
                icon = {
                    Icon(
                        painter = painterResource(R.drawable.cloud),
                        contentDescription = stringResource(R.string.drive_backup_fresh_install_title),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                },
                title = {
                    Text(
                        text = stringResource(R.string.drive_backup_fresh_install_title),
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                text = {
                    Text(
                        text = stringResource(R.string.drive_backup_fresh_install_message),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                confirmButton = {
                    Button(
                        onClick = { confirmingFreshInstallRestore = true },
                        modifier = Modifier.testTag("fresh_install_restore_button"),
                    ) {
                        Text(stringResource(R.string.drive_backup_action_restore))
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = { driveBackupManager.dismissFreshInstallOfferPermanently() },
                        modifier = Modifier.testTag("fresh_install_not_now_button"),
                    ) {
                        Text(stringResource(R.string.drive_backup_action_not_now))
                    }
                },
            )
        }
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
        val latestVersionName = snapshot.appConfig.latestVersionName
        val changelog = snapshot.appConfig.changelog.trim()
        val isBusy = isDownloadingUpdate || isVerifyingUpdate
        AlertDialog(
            onDismissRequest = {
                if (!isBusy) {
                    repository.dismissOptionalUpdate(latestVersionCode)
                }
            },
            properties = DialogProperties(
                dismissOnBackPress = !isBusy,
                dismissOnClickOutside = !isBusy,
            ),
            icon = {
                Icon(
                    painter = painterResource(R.drawable.update),
                    contentDescription = stringResource(R.string.remote_update_available_title),
                    tint = MaterialTheme.colorScheme.primary,
                )
            },
            title = {
                Text(
                    text = stringResource(R.string.remote_update_available_title),
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = if (changelog.isNotBlank()) changelog else stringResource(R.string.remote_update_default_changelog),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (isBusy) {
                        UpdateDownloadProgressSection(
                            isVerifying = isVerifyingUpdate,
                            progress = updateDownloadProgress,
                            downloadedBytes = updateDownloadedBytes,
                            totalBytes = updateTotalBytes,
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        startInAppUpdate(
                            downloadUrl = snapshot.appConfig.downloadUrl,
                            versionLabel = latestVersionName,
                            optionalVersionCode = latestVersionCode,
                        )
                    },
                    enabled = !isBusy,
                    modifier = Modifier.testTag("remote_optional_update_download_button"),
                ) {
                    if (isBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (isVerifyingUpdate) {
                                stringResource(R.string.remote_update_verifying)
                            } else if (updateTotalBytes > 0L) {
                                stringResource(R.string.remote_update_downloading_percent, (updateDownloadProgress * 100).toInt().coerceIn(0, 100))
                            } else {
                                stringResource(R.string.remote_update_downloading)
                            },
                        )
                    } else {
                        Icon(
                            painter = painterResource(R.drawable.download),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.remote_update_download_button))
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        updateDownloadJob?.cancel()
                        updateDownloadJob = null
                        isDownloadingUpdate = false
                        isVerifyingUpdate = false
                        updateDownloadProgress = 0f
                        updateDownloadedBytes = 0L
                        updateTotalBytes = -1L
                        cleanupDownloadedUpdate()
                        repository.dismissOptionalUpdate(latestVersionCode)
                    },
                    modifier = Modifier.testTag("remote_optional_update_later_button"),
                ) {
                    Text(stringResource(R.string.remote_update_later_button))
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
        return
    }

    // Priority 8: Full-screen custom interstitial on app open (never while music is playing,
    // never back-to-back, at most once per 20 minutes or app_open_gap_minutes).
    val adSource = snapshot.adConfig.adSource.trim().lowercase()
    val wantsCustomInterstitial = adSource == "custom" || adSource == "both"
    val canEvaluateInterstitial = launchIntroDone &&
        privacyConsentLoaded &&
        privacyConsentAccepted &&
        interstitialStateLoaded &&
        wantsCustomInterstitial &&
        RemoteAdPolicy.isAppOpenEnabled(snapshot.adConfig, isVip = userState.vip)

    LaunchedEffect(
        canEvaluateInterstitial,
        isPlaying,
        snapshot.customAds,
        activeInterstitialAd,
    ) {
        if (!canEvaluateInterstitial || isPlaying || activeInterstitialAd != null) return@LaunchedEffect
        if (!repository.canShowInterstitial()) return@LaunchedEffect
        val eligible = repository.filterEligibleCustomAds(
            snapshot.customAdsFor(RemoteCustomAd.Placement.INTERSTITIAL, Instant.now()),
        )
        val picked = snapshot.pickWeighted(eligible) ?: return@LaunchedEffect
        repository.markInterstitialShown()
        activeInterstitialAd = picked
    }

    activeInterstitialAd?.let { interstitialAd ->
        com.mochyy.mochymusic.ui.component.CustomInterstitialAd(
            ad = interstitialAd,
            onDismiss = { activeInterstitialAd = null },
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
                text = "ASL Beats sends a scrambled phone ID, phone model, Android and app version, whether music is playing, usage counts, crash reports, and feedback you write. These are used for statistics, support, and blocking abuse. If you sign in with Google, your name and email are visible to the app developer for support.",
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
private fun UpdateDownloadProgressSection(
    isVerifying: Boolean,
    progress: Float,
    downloadedBytes: Long,
    totalBytes: Long,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (isVerifying || totalBytes <= 0L) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(50)),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                strokeCap = StrokeCap.Round,
            )
        } else {
            LinearProgressIndicator(
                progress = { progress.coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(50)),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                strokeCap = StrokeCap.Round,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = when {
                    isVerifying -> stringResource(R.string.remote_update_verifying)
                    totalBytes > 0L -> "${formatBytes(downloadedBytes)} / ${formatBytes(totalBytes)}"
                    downloadedBytes > 0L -> formatBytes(downloadedBytes)
                    else -> stringResource(R.string.remote_update_downloading)
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!isVerifying && totalBytes > 0L) {
                Text(
                    text = "${(progress * 100).toInt().coerceIn(0, 100)}%",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun ForcedUpdateBlockingScreen(
    changelog: String,
    downloadUrl: String,
    isRefreshing: Boolean,
    isDownloading: Boolean,
    isVerifying: Boolean,
    downloadProgress: Float,
    downloadedBytes: Long,
    totalBytes: Long,
    onDownload: () -> Unit,
    onRetry: () -> Unit,
) {
    BackHandler(enabled = true) { /* Prevent dismissing forced update screen */ }

    val hasValidDownload = safeExternalUriOrNull(downloadUrl) != null
    val isBusy = isDownloading || isVerifying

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
                        contentDescription = stringResource(R.string.remote_update_required_title),
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(36.dp),
                    )
                }

                Text(
                    text = stringResource(R.string.remote_update_required_title),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )

                Text(
                    text = stringResource(R.string.remote_update_required_desc),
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
                                text = stringResource(R.string.remote_update_whats_new),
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

                if (isBusy) {
                    UpdateDownloadProgressSection(
                        isVerifying = isVerifying,
                        progress = downloadProgress,
                        downloadedBytes = downloadedBytes,
                        totalBytes = totalBytes,
                    )
                }

                Spacer(Modifier.height(4.dp))

                if (hasValidDownload) {
                    Button(
                        onClick = onDownload,
                        enabled = !isBusy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("remote_force_update_download_button"),
                    ) {
                        if (isBusy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = if (isVerifying) {
                                    stringResource(R.string.remote_update_verifying)
                                } else if (totalBytes > 0L) {
                                    stringResource(R.string.remote_update_downloading_percent, (downloadProgress * 100).toInt().coerceIn(0, 100))
                                } else {
                                    stringResource(R.string.remote_update_downloading)
                                },
                            )
                        } else {
                            Icon(
                                painter = painterResource(R.drawable.download),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.remote_update_download_button))
                        }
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
                        Text(
                            if (isRefreshing) {
                                stringResource(R.string.remote_update_checking)
                            } else {
                                stringResource(R.string.remote_update_check_again)
                            },
                        )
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
