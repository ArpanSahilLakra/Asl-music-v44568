package com.mochyy.mochymusic.ui.screens.settings

import android.app.Activity
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.account.AccountState
import com.mochyy.mochymusic.account.LocalAccountManager
import com.mochyy.mochymusic.backup.DriveAuthResult
import com.mochyy.mochymusic.backup.DriveBackupFile
import com.mochyy.mochymusic.backup.DriveBackupManager
import com.mochyy.mochymusic.backup.DriveBackupOpResult
import com.mochyy.mochymusic.backup.DriveListResult
import com.mochyy.mochymusic.backup.LocalDriveBackupManager
import com.mochyy.mochymusic.constants.DriveBackupEnabledKey
import com.mochyy.mochymusic.constants.DriveBackupLastErrorKey
import com.mochyy.mochymusic.constants.DriveBackupLastSuccessKey
import com.mochyy.mochymusic.ui.component.SubSettingsScaffold
import com.mochyy.mochymusic.ui.component.TopToaster
import com.mochyy.mochymusic.ui.theme.InterFontFamily
import com.mochyy.mochymusic.utils.rememberPreference
import com.mochyy.mochymusic.viewmodels.BackupRestoreViewModel
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

const val ROUTE_BACKUP_RESTORE = "backup_restore"

private val BackupCardBg = Color(0xFF1C1C1E)
private val BackupIconBg = Color(0xFF2C2C2E)

private enum class PendingDriveConsentAction {
    ENABLE_SWITCH,
    BACKUP_NOW,
    LIST_FOR_RESTORE,
    RESTORE_FILE,
}

@Composable
fun BackupAndRestoreScreen(
    navController: NavController,
    viewModel: BackupRestoreViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val accountManager = LocalAccountManager.current
    val driveBackupManager = LocalDriveBackupManager.current

    val accountState = accountManager?.accountState?.collectAsStateWithLifecycle()?.value ?: AccountState.Guest
    val isSignedIn = accountState is AccountState.SignedIn
    val isDriveBusy = driveBackupManager?.isBusy?.collectAsStateWithLifecycle()?.value ?: false

    val (driveEnabled) = rememberPreference(DriveBackupEnabledKey, false)
    val (lastSuccessMillis) = rememberPreference(DriveBackupLastSuccessKey, 0L)
    val (lastError) = rememberPreference(DriveBackupLastErrorKey, "")

    var isLoadingList by remember { mutableStateOf(false) }
    var isRestoring by remember { mutableStateOf(false) }
    var driveBackupsList by remember { mutableStateOf<List<DriveBackupFile>?>(null) }
    var selectedDriveBackupToConfirm by remember { mutableStateOf<DriveBackupFile?>(null) }
    var pendingLocalRestoreUri by remember { mutableStateOf<Uri?>(null) }

    var pendingConsentAction by remember { mutableStateOf<PendingDriveConsentAction?>(null) }
    var pendingRestoreFileId by remember { mutableStateOf<String?>(null) }

    fun handleListResult(result: DriveListResult, launchConsent: (android.app.PendingIntent) -> Unit) {
        when (result) {
            is DriveListResult.Success -> {
                if (result.files.isEmpty()) {
                    TopToaster.show(context.getString(R.string.drive_backup_none_found))
                } else {
                    driveBackupsList = result.files
                }
            }
            is DriveListResult.NeedsConsent -> {
                pendingConsentAction = PendingDriveConsentAction.LIST_FOR_RESTORE
                launchConsent(result.pendingIntent)
            }
            is DriveListResult.Error -> {
                TopToaster.error(result.message)
            }
        }
    }

    val consentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { activityResult ->
        val action = pendingConsentAction
        val restoreId = pendingRestoreFileId
        pendingConsentAction = null
        pendingRestoreFileId = null

        if (activityResult.resultCode != Activity.RESULT_OK || driveBackupManager == null) {
            return@rememberLauncherForActivityResult
        }

        val token = driveBackupManager.extractTokenFromConsentResult(context, activityResult.data)
        if (token.isNullOrBlank()) {
            TopToaster.error(context.getString(R.string.drive_backup_please_sign_in_again))
            return@rememberLauncherForActivityResult
        }

        scope.launch {
            when (action) {
                PendingDriveConsentAction.ENABLE_SWITCH -> {
                    driveBackupManager.setDriveBackupEnabled(true)
                    val op = driveBackupManager.backupNowInteractive(context, explicitAccessToken = token)
                    if (op is DriveBackupOpResult.Success) {
                        TopToaster.show(context.getString(R.string.backup_create_success), iconRes = R.drawable.cloud)
                    } else if (op is DriveBackupOpResult.Error) {
                        TopToaster.error(op.message)
                    }
                }
                PendingDriveConsentAction.BACKUP_NOW -> {
                    val op = driveBackupManager.backupNowInteractive(context, explicitAccessToken = token)
                    if (op is DriveBackupOpResult.Success) {
                        TopToaster.show(context.getString(R.string.backup_create_success), iconRes = R.drawable.cloud)
                    } else if (op is DriveBackupOpResult.Error) {
                        TopToaster.error(op.message)
                    }
                }
                PendingDriveConsentAction.LIST_FOR_RESTORE -> {
                    isLoadingList = true
                    val listRes = driveBackupManager.listBackupsInteractive(context, explicitAccessToken = token)
                    isLoadingList = false
                    when (listRes) {
                        is DriveListResult.Success -> {
                            if (listRes.files.isEmpty()) {
                                TopToaster.show(context.getString(R.string.drive_backup_none_found))
                            } else {
                                driveBackupsList = listRes.files
                            }
                        }
                        is DriveListResult.Error -> TopToaster.error(listRes.message)
                        is DriveListResult.NeedsConsent -> TopToaster.error(context.getString(R.string.drive_backup_please_sign_in_again))
                    }
                }
                PendingDriveConsentAction.RESTORE_FILE -> {
                    if (!restoreId.isNullOrBlank()) {
                        isRestoring = true
                        val op = driveBackupManager.restoreFromDrive(context, restoreId, explicitAccessToken = token)
                        isRestoring = false
                        if (op is DriveBackupOpResult.Error) {
                            TopToaster.error(op.message)
                        }
                    }
                }
                null -> Unit
            }
        }
    }

    fun launchConsent(pendingIntent: android.app.PendingIntent) {
        runCatching {
            consentLauncher.launch(IntentSenderRequest.Builder(pendingIntent.intentSender).build())
        }.onFailure {
            pendingConsentAction = null
            pendingRestoreFileId = null
            TopToaster.error(context.getString(R.string.drive_backup_please_sign_in_again))
        }
    }

    val createLocalBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        if (uri != null) {
            viewModel.backup(context, uri)
        }
    }

    val openLocalBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            pendingLocalRestoreUri = uri
        }
    }

    // Dialog 1: List backups stored in Google Drive appDataFolder
    driveBackupsList?.let { files ->
        AlertDialog(
            onDismissRequest = { if (!isRestoring) driveBackupsList = null },
            title = {
                Text(
                    text = stringResource(R.string.drive_backup_list_title),
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(files, key = { it.id }) { file ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable {
                                    driveBackupsList = null
                                    selectedDriveBackupToConfirm = file
                                }
                                .testTag("drive_backup_item_${file.id}"),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 56.dp)
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.restore),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = formatBackupTimestamp(file.parsedTimestampMillis),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = Formatter.formatShortFileSize(context, file.sizeBytes),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { driveBackupsList = null },
                    modifier = Modifier.testTag("drive_backup_list_close_button"),
                ) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }

    // Dialog 2: Confirmation before restoring from Google Drive
    selectedDriveBackupToConfirm?.let { file ->
        AlertDialog(
            onDismissRequest = { if (!isRestoring) selectedDriveBackupToConfirm = null },
            title = {
                Text(
                    text = stringResource(R.string.drive_backup_restore_confirm_title),
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.drive_backup_restore_confirm_message),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = "${formatBackupTimestamp(file.parsedTimestampMillis)} • ${Formatter.formatShortFileSize(context, file.sizeBytes)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (isRestoring || driveBackupManager == null) return@Button
                        val targetId = file.id
                        selectedDriveBackupToConfirm = null
                        isRestoring = true
                        scope.launch {
                            val result = driveBackupManager.restoreFromDrive(context, targetId)
                            isRestoring = false
                            when (result) {
                                DriveBackupOpResult.Success -> Unit
                                is DriveBackupOpResult.NeedsConsent -> {
                                    pendingRestoreFileId = targetId
                                    pendingConsentAction = PendingDriveConsentAction.RESTORE_FILE
                                    launchConsent(result.pendingIntent)
                                }
                                is DriveBackupOpResult.Error -> {
                                    TopToaster.error(result.message)
                                }
                            }
                        }
                    },
                    enabled = !isRestoring,
                    modifier = Modifier.testTag("drive_restore_confirm_button"),
                ) {
                    Text(stringResource(R.string.drive_backup_action_restore))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { selectedDriveBackupToConfirm = null },
                    modifier = Modifier.testTag("drive_restore_cancel_button"),
                ) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }

    // Dialog 3: Confirmation before restoring from local file
    pendingLocalRestoreUri?.let { uri ->
        AlertDialog(
            onDismissRequest = { pendingLocalRestoreUri = null },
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
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingLocalRestoreUri = null
                        viewModel.restore(context, uri)
                    },
                    modifier = Modifier.testTag("local_restore_confirm_button"),
                ) {
                    Text(stringResource(R.string.drive_backup_action_restore))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingLocalRestoreUri = null },
                    modifier = Modifier.testTag("local_restore_cancel_button"),
                ) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }

    SubSettingsScaffold(
        title = stringResource(R.string.backup_restore),
        onBack = { navController.navigateUp() },
    ) {
        if (accountManager?.isGoogleSignInConfigured == true && driveBackupManager != null) {
            Text(
                text = stringResource(R.string.drive_backup_section_title),
                fontFamily = InterFontFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp,
                color = Color.White,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(10.dp))

            Surface(
                color = BackupCardBg,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(BackupIconBg),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.cloud),
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.drive_backup_switch_title),
                                fontFamily = InterFontFamily,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp,
                                color = if (isSignedIn) Color.White else Color.White.copy(alpha = 0.5f),
                            )
                            Text(
                                text = if (!isSignedIn) {
                                    stringResource(R.string.drive_backup_guest_hint)
                                } else {
                                    val lastText = if (lastSuccessMillis > 0L) {
                                        formatBackupTimestamp(lastSuccessMillis)
                                    } else {
                                        stringResource(R.string.drive_backup_never)
                                    }
                                    stringResource(R.string.drive_backup_last_label, lastText)
                                },
                                fontFamily = InterFontFamily,
                                fontSize = 12.sp,
                                color = Color.White.copy(alpha = 0.6f),
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(
                            checked = isSignedIn && driveEnabled,
                            enabled = isSignedIn && !isDriveBusy && !isRestoring,
                            onCheckedChange = { wantEnable ->
                                if (!isSignedIn) return@Switch
                                scope.launch {
                                    if (!wantEnable) {
                                        driveBackupManager.setDriveBackupEnabled(false)
                                    } else {
                                        when (val auth = driveBackupManager.authorizeDriveScope(context)) {
                                            is DriveAuthResult.Authorized -> {
                                                driveBackupManager.setDriveBackupEnabled(true)
                                            }
                                            is DriveAuthResult.NeedsConsent -> {
                                                pendingConsentAction = PendingDriveConsentAction.ENABLE_SWITCH
                                                launchConsent(auth.pendingIntent)
                                            }
                                            is DriveAuthResult.Failed -> {
                                                TopToaster.error(auth.message)
                                            }
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.testTag("drive_backup_switch"),
                        )
                    }

                    if (!isSignedIn) {
                        OutlinedButton(
                            onClick = { navController.navigate(ROUTE_ACCOUNT_SETTINGS) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("drive_backup_open_sign_in_button"),
                        ) {
                            Text(stringResource(R.string.account_sign_in_google))
                        }
                    }

                    if (isSignedIn && lastError.isNotBlank()) {
                        Text(
                            text = lastError,
                            fontFamily = InterFontFamily,
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("drive_backup_error_text"),
                        )
                    }

                    if (isSignedIn) {
                        Button(
                            onClick = {
                                if (isDriveBusy || isRestoring) return@Button
                                scope.launch {
                                    when (val op = driveBackupManager.backupNowInteractive(context)) {
                                        DriveBackupOpResult.Success -> {
                                            TopToaster.show(context.getString(R.string.backup_create_success), iconRes = R.drawable.cloud)
                                        }
                                        is DriveBackupOpResult.NeedsConsent -> {
                                            pendingConsentAction = PendingDriveConsentAction.BACKUP_NOW
                                            launchConsent(op.pendingIntent)
                                        }
                                        is DriveBackupOpResult.Error -> {
                                            TopToaster.error(op.message)
                                        }
                                    }
                                }
                            },
                            enabled = !isDriveBusy && !isRestoring,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("drive_backup_now_button"),
                        ) {
                            if (isDriveBusy && !isRestoring) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.drive_backup_backing_up))
                            } else {
                                Icon(
                                    painter = painterResource(R.drawable.backup),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.drive_backup_now))
                            }
                        }

                        OutlinedButton(
                            onClick = {
                                if (isLoadingList || isDriveBusy || isRestoring) return@OutlinedButton
                                isLoadingList = true
                                scope.launch {
                                    val res = driveBackupManager.listBackupsInteractive(context)
                                    isLoadingList = false
                                    handleListResult(res, ::launchConsent)
                                }
                            },
                            enabled = !isLoadingList && !isDriveBusy && !isRestoring,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("drive_backup_restore_button"),
                        ) {
                            if (isLoadingList || isRestoring) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    stringResource(
                                        if (isRestoring) R.string.drive_backup_restoring else R.string.drive_backup_loading_list,
                                    ),
                                )
                            } else {
                                Icon(
                                    painter = painterResource(R.drawable.restore),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.drive_backup_restore))
                            }
                        }
                    }

                    HorizontalDivider(color = Color.White.copy(alpha = 0.08f))

                    Text(
                        text = stringResource(R.string.drive_backup_info),
                        fontFamily = InterFontFamily,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = Color.White.copy(alpha = 0.62f),
                    )
                }
            }

            Spacer(Modifier.height(22.dp))
        }

        Text(
            text = stringResource(R.string.local_backup_section_title),
            fontFamily = InterFontFamily,
            fontWeight = FontWeight.SemiBold,
            fontSize = 16.sp,
            color = Color.White,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        Spacer(Modifier.height(10.dp))

        Surface(
            color = BackupCardBg,
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(
                    onClick = {
                        val suggestedName = DriveBackupManager.formatBackupFileName(LocalDateTime.now())
                        createLocalBackupLauncher.launch(suggestedName)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("local_backup_create_button"),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.backup),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.local_backup_create))
                }

                OutlinedButton(
                    onClick = {
                        openLocalBackupLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("local_backup_restore_button"),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.restore),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.local_backup_restore))
                }
            }
        }
    }
}

internal fun formatBackupTimestamp(epochMillis: Long): String {
    if (epochMillis <= 0L) return ""
    return runCatching {
        val dt = Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).toLocalDateTime()
        dt.format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT))
    }.getOrDefault("")
}
