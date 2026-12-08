package com.mochyy.mochymusic.permissions

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import com.mochyy.mochymusic.alarm.MusicAlarmScheduler
import com.mochyy.mochymusic.utils.dataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.map

object AppPermissionHelper {
    private const val PREFS_NAME = "asl_beats_permission_prefs"
    private const val KEY_DENIAL_PREFIX = "denials_"
    private const val KEY_FIRST_DOWNLOAD_NOTIF_ASKED = "first_download_notif_asked"

    val FirstRunSetupCompletedKey = booleanPreferencesKey("first_run_setup_completed")

    private val _downloadStartedEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val downloadStartedEvents: SharedFlow<Unit> = _downloadStartedEvents.asSharedFlow()

    fun notifyDownloadStarted() {
        _downloadStartedEvents.tryEmit(Unit)
    }

    fun firstRunSetupCompletedFlow(context: Context): Flow<Boolean> =
        context.applicationContext.dataStore.data.map { prefs ->
            prefs[FirstRunSetupCompletedKey] ?: false
        }

    suspend fun markFirstRunSetupCompleted(context: Context) {
        runCatching {
            context.applicationContext.dataStore.edit { prefs ->
                prefs[FirstRunSetupCompletedKey] = true
            }
        }
    }

    fun audioLibraryPermission(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    fun isPermissionGranted(context: Context, permission: String): Boolean {
        if (permission == Manifest.permission.POST_NOTIFICATIONS &&
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
        ) {
            return true
        }
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    fun isNotificationsGranted(context: Context): Boolean =
        isPermissionGranted(context, Manifest.permission.POST_NOTIFICATIONS)

    fun isAudioLibraryGranted(context: Context): Boolean =
        isPermissionGranted(context, audioLibraryPermission())

    fun isMicrophoneGranted(context: Context): Boolean =
        isPermissionGranted(context, Manifest.permission.RECORD_AUDIO)

    fun isExactAlarmGranted(context: Context): Boolean =
        MusicAlarmScheduler.canScheduleExactAlarms(context)

    fun isBatteryUnrestricted(context: Context): Boolean {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return runCatching { powerManager.isIgnoringBatteryOptimizations(context.packageName) }
            .getOrDefault(true)
    }

    fun isIgnoreBatteryPermissionDeclared(context: Context): Boolean {
        return runCatching {
            val pm = context.packageManager
            val packageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
            }
            packageInfo.requestedPermissions?.any {
                it == Manifest.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
            } == true
        }.getOrDefault(false)
    }

    fun openBatteryOptimizationSettings(context: Context) {
        if (isIgnoreBatteryPermissionDeclared(context)) {
            val directIntent = Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val launched = runCatching {
                context.startActivity(directIntent)
                true
            }.getOrDefault(false)
            if (launched) return
        }

        val settingsIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(settingsIntent) }
            .onFailure { openAppSettings(context) }
    }

    fun findActivity(context: Context): Activity? {
        var current: Context? = context
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return null
    }

    fun isPermanentlyDenied(
        context: Context,
        permission: String,
        askedThisRun: Boolean,
    ): Boolean {
        if (isPermissionGranted(context, permission)) return false
        if (getDenialCount(context, permission) >= 2) return true
        if (!askedThisRun) return false
        val activity = findActivity(context) ?: return false
        return !ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
    }

    fun getDenialCount(context: Context, permission: String): Int =
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_DENIAL_PREFIX + permission, 0)

    fun recordDenial(context: Context, permission: String): Int {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val next = prefs.getInt(KEY_DENIAL_PREFIX + permission, 0) + 1
        prefs.edit().putInt(KEY_DENIAL_PREFIX + permission, next).apply()
        return next
    }

    fun resetDenials(context: Context, permission: String) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_DENIAL_PREFIX + permission, 0)
            .apply()
    }

    fun hasAskedFirstDownloadNotification(context: Context): Boolean =
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_FIRST_DOWNLOAD_NOTIF_ASKED, false)

    fun markFirstDownloadNotificationAsked(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_FIRST_DOWNLOAD_NOTIF_ASKED, true)
            .apply()
    }

    fun openAppSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    fun openExactAlarmSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val intent = Intent(
                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                Uri.fromParts("package", context.packageName, null),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
                .onFailure { openAppSettings(context) }
        } else {
            openAppSettings(context)
        }
    }
}

@Stable
class AppPermissionRequester internal constructor(
    private val onRequest: () -> Unit,
) {
    fun request() = onRequest()
}

/**
 * Reusable Compose permission helper:
 * 1. If already granted (or exempt on older API), invokes [onResult](true) immediately.
 * 2. Shows a short rationale dialog before triggering the system runtime permission popup.
 * 3. If the user denies twice ("Don't allow" twice), shows an "Open Settings" dialog
 *    pointing straight to this app's Android Settings page.
 */
@Composable
fun rememberAppPermissionRequester(
    permission: String,
    title: String,
    rationale: String,
    settingsHint: String = "You previously denied this permission. Open Settings to allow it for ASL Beats.",
    onResult: (Boolean) -> Unit,
): AppPermissionRequester {
    val context = LocalContext.current
    var showRationaleDialog by remember { mutableStateOf(false) }
    var showOpenSettingsDialog by remember { mutableStateOf(false) }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            AppPermissionHelper.resetDenials(context, permission)
            onResult(true)
        } else {
            val count = AppPermissionHelper.recordDenial(context, permission)
            if (count >= 2) {
                showOpenSettingsDialog = true
            }
            onResult(false)
        }
    }

    if (showRationaleDialog) {
        AlertDialog(
            onDismissRequest = {
                showRationaleDialog = false
                onResult(false)
            },
            title = { Text(text = title, fontWeight = FontWeight.Bold) },
            text = { Text(text = rationale, style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                Button(
                    onClick = {
                        showRationaleDialog = false
                        launcher.launch(permission)
                    },
                    modifier = Modifier.testTag("permission_rationale_continue_button"),
                ) {
                    Text("Continue")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showRationaleDialog = false
                        onResult(false)
                    },
                    modifier = Modifier.testTag("permission_rationale_cancel_button"),
                ) {
                    Text("Not now")
                }
            },
        )
    }

    if (showOpenSettingsDialog) {
        AlertDialog(
            onDismissRequest = { showOpenSettingsDialog = false },
            title = { Text(text = title, fontWeight = FontWeight.Bold) },
            text = { Text(text = settingsHint, style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                Button(
                    onClick = {
                        showOpenSettingsDialog = false
                        AppPermissionHelper.openAppSettings(context)
                    },
                    modifier = Modifier.testTag("permission_open_settings_button"),
                ) {
                    Text("Open Settings")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showOpenSettingsDialog = false },
                    modifier = Modifier.testTag("permission_settings_cancel_button"),
                ) {
                    Text("Cancel")
                }
            },
        )
    }

    return remember(permission, context, onResult) {
        AppPermissionRequester {
            if (AppPermissionHelper.isPermissionGranted(context, permission)) {
                AppPermissionHelper.resetDenials(context, permission)
                onResult(true)
            } else if (AppPermissionHelper.getDenialCount(context, permission) >= 2) {
                showOpenSettingsDialog = true
            } else {
                showRationaleDialog = true
            }
        }
    }
}

/**
 * Allows download actions anywhere in the Compose tree to trigger the on-demand
 * POST_NOTIFICATIONS permission prompt ONLY on the user's first download (Android 13+).
 * Even if denied, the download proceeds normally.
 */
@Stable
class DownloadNotificationGate(
    private val trigger: (onProceed: () -> Unit) -> Unit,
) {
    fun runDownload(onProceed: () -> Unit) = trigger(onProceed)
}

val LocalDownloadNotificationGate = compositionLocalOf<DownloadNotificationGate> {
    DownloadNotificationGate { onProceed -> onProceed() }
}

@Composable
fun rememberDownloadNotificationGate(): DownloadNotificationGate {
    val context = LocalContext.current
    var pendingDownload by remember { mutableStateOf<(() -> Unit)?>(null) }

    val notificationRequester = rememberAppPermissionRequester(
        permission = Manifest.permission.POST_NOTIFICATIONS,
        title = "Allow Download Notifications",
        rationale = "ASL Beats uses notifications to show offline download progress and let you know when songs finish saving. Playback controls work even if you decline.",
        settingsHint = "Notifications are currently turned off. Open Settings if you want to see download progress notifications.",
    ) { _ ->
        val action = pendingDownload
        pendingDownload = null
        action?.invoke()
    }

    return remember(context, notificationRequester) {
        DownloadNotificationGate { onProceed ->
            val shouldAsk = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !AppPermissionHelper.isNotificationsGranted(context) &&
                !AppPermissionHelper.hasAskedFirstDownloadNotification(context)
            if (shouldAsk) {
                AppPermissionHelper.markFirstDownloadNotificationAsked(context)
                pendingDownload = onProceed
                notificationRequester.request()
            } else {
                onProceed()
            }
        }
    }
}
