package com.mochyy.mochymusic.ui.screens.settings

import android.text.format.DateUtils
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import coil3.compose.SubcomposeAsyncImage
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.account.AccountState
import com.mochyy.mochymusic.account.LocalAccountManager
import com.mochyy.mochymusic.account.LocalDeveloperAccountLinkManager
import com.mochyy.mochymusic.account.ShareAccountConsentDialog
import com.mochyy.mochymusic.account.SignInResult
import com.mochyy.mochymusic.backup.LocalDriveBackupManager
import com.mochyy.mochymusic.firebase.CloudSyncRepository
import com.mochyy.mochymusic.firebase.CloudSyncStatus
import com.mochyy.mochymusic.firebase.LocalCloudSyncRepository
import com.mochyy.mochymusic.ui.component.SubSettingsScaffold
import com.mochyy.mochymusic.ui.component.TopToaster
import com.mochyy.mochymusic.ui.theme.InterFontFamily
import kotlinx.coroutines.launch

const val ROUTE_ACCOUNT_SETTINGS = "account_settings"

@Composable
fun AccountSettingsScreen(
    navController: NavController,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val accountManager = LocalAccountManager.current
    val driveBackupManager = LocalDriveBackupManager.current
    val cloudSyncRepository = LocalCloudSyncRepository.current
    val developerAccountLinkManager = LocalDeveloperAccountLinkManager.current

    val accountState = accountManager?.accountState?.collectAsStateWithLifecycle()?.value ?: AccountState.Guest
    val firebaseUser = accountManager?.firebaseUser?.collectAsStateWithLifecycle()?.value
    val shareWithDeveloper = developerAccountLinkManager?.shareWithDeveloper?.collectAsStateWithLifecycle()?.value ?: true

    var isWorking by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var pendingSignInIsReconnect by remember { mutableStateOf<Boolean?>(null) }

    val startGoogleSignIn: (Boolean) -> Unit = { isReconnect ->
        if (!isWorking && accountManager != null) {
            isWorking = true
            statusMessage = null
            scope.launch {
                when (val result = accountManager.signInWithGoogle(context)) {
                    is SignInResult.Success -> {
                        isWorking = false
                        if (isReconnect) {
                            TopToaster.show(context.getString(R.string.firebase_auth_connected_badge))
                        } else {
                            TopToaster.show(
                                result.state.displayName.ifBlank {
                                    context.getString(R.string.account_signed_in_as)
                                },
                            )
                            driveBackupManager?.checkFreshInstallBackupSilently()
                        }
                    }
                    SignInResult.Cancelled -> {
                        isWorking = false
                        statusMessage = context.getString(R.string.account_sign_in_cancelled)
                    }
                    is SignInResult.Error -> {
                        isWorking = false
                        statusMessage = result.message
                    }
                }
            }
        }
    }

    pendingSignInIsReconnect?.let { isReconnect ->
        ShareAccountConsentDialog(
            onContinue = {
                pendingSignInIsReconnect = null
                startGoogleSignIn(isReconnect)
            },
            onCancel = {
                pendingSignInIsReconnect = null
            },
        )
    }

    val cardContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val subtleContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val onSurface = MaterialTheme.colorScheme.onSurface
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant

    SubSettingsScaffold(
        title = stringResource(R.string.firebase_auth_title),
        onBack = { navController.navigateUp() },
    ) {
        // Primary Firebase Auth & Profile Card
        Surface(
            color = cardContainerColor,
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when (val state = accountState) {
                    is AccountState.SignedIn -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            GoogleAvatarCircle(
                                photoUrl = state.photoUrl,
                                sizeDp = 64,
                            )
                            Spacer(Modifier.width(16.dp))
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = state.displayName.ifBlank { stringResource(R.string.account_signed_in_as) },
                                    fontFamily = InterFontFamily,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 18.sp,
                                    color = onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (state.email.isNotBlank()) {
                                    Text(
                                        text = state.email,
                                        fontFamily = InterFontFamily,
                                        fontSize = 13.sp,
                                        color = onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (firebaseUser != null) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        shape = RoundedCornerShape(999.dp),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.CheckCircle,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.size(14.dp),
                                            )
                                            Text(
                                                text = stringResource(R.string.firebase_auth_connected_badge),
                                                fontFamily = InterFontFamily,
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 11.sp,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // If signed into legacy Google mode without an active Firebase session, offer one-tap reconnect.
                        if (firebaseUser == null && accountManager?.isGoogleSignInConfigured == true) {
                            Surface(
                                color = subtleContainerColor,
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.firebase_auth_reconnect_title),
                                        fontFamily = InterFontFamily,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp,
                                        color = onSurface,
                                    )
                                    Text(
                                        text = stringResource(R.string.firebase_auth_reconnect_subtitle),
                                        fontFamily = InterFontFamily,
                                        fontSize = 12.sp,
                                        color = onSurfaceVariant,
                                    )
                                    Button(
                                        onClick = {
                                            if (isWorking) return@Button
                                            pendingSignInIsReconnect = true
                                        },
                                        enabled = !isWorking,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .testTag("account_reconnect_firebase_button"),
                                    ) {
                                        if (isWorking) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(18.dp),
                                                strokeWidth = 2.dp,
                                                color = MaterialTheme.colorScheme.onPrimary,
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text(stringResource(R.string.account_signing_in))
                                        } else {
                                            Icon(
                                                painter = painterResource(R.drawable.login),
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text(stringResource(R.string.account_sign_in_google))
                                        }
                                    }
                                }
                            }
                        }

                        // Developer name & email sharing switch (on by default after sign-in)
                        if (developerAccountLinkManager != null) {
                            Surface(
                                color = subtleContainerColor,
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable {
                                        developerAccountLinkManager.setShareWithDeveloper(!shareWithDeveloper)
                                    },
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 56.dp)
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.share_account_switch_title),
                                            fontFamily = InterFontFamily,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 14.sp,
                                            color = onSurface,
                                        )
                                        Text(
                                            text = stringResource(R.string.share_account_switch_subtitle),
                                            fontFamily = InterFontFamily,
                                            fontSize = 12.sp,
                                            color = onSurfaceVariant,
                                            lineHeight = 16.sp,
                                        )
                                    }
                                    Switch(
                                        checked = shareWithDeveloper,
                                        onCheckedChange = { checked ->
                                            developerAccountLinkManager.setShareWithDeveloper(checked)
                                        },
                                        modifier = Modifier.testTag("share_developer_account_switch"),
                                    )
                                }
                            }
                        }

                        Text(
                            text = stringResource(R.string.account_sign_out_note),
                            fontFamily = InterFontFamily,
                            fontSize = 12.sp,
                            color = onSurfaceVariant.copy(alpha = 0.8f),
                        )

                        OutlinedButton(
                            onClick = {
                                if (isWorking || accountManager == null) return@OutlinedButton
                                isWorking = true
                                statusMessage = null
                                scope.launch {
                                    accountManager.signOut(context)
                                    isWorking = false
                                    TopToaster.show(context.getString(R.string.account_guest))
                                }
                            },
                            enabled = !isWorking,
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("account_sign_out_button"),
                        ) {
                            if (isWorking) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                )
                            } else {
                                Icon(
                                    painter = painterResource(R.drawable.logout),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.account_sign_out))
                            }
                        }
                    }

                    AccountState.Guest -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            GoogleAvatarCircle(
                                photoUrl = null,
                                sizeDp = 64,
                            )
                            Spacer(Modifier.width(16.dp))
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.account_guest),
                                    fontFamily = InterFontFamily,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 18.sp,
                                    color = onSurface,
                                )
                                Text(
                                    text = stringResource(R.string.account_guest_subtitle),
                                    fontFamily = InterFontFamily,
                                    fontSize = 13.sp,
                                    color = onSurfaceVariant,
                                )
                            }
                        }

                        Text(
                            text = stringResource(R.string.account_developer_notice),
                            fontFamily = InterFontFamily,
                            fontSize = 12.sp,
                            color = onSurfaceVariant,
                        )

                        if (accountManager?.isGoogleSignInConfigured == true) {
                            Button(
                                onClick = {
                                    if (isWorking) return@Button
                                    pendingSignInIsReconnect = false
                                },
                                enabled = !isWorking,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("account_sign_in_google_button"),
                            ) {
                                if (isWorking) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(stringResource(R.string.account_signing_in))
                                } else {
                                    Icon(
                                        painter = painterResource(R.drawable.login),
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(stringResource(R.string.account_sign_in_google))
                                }
                            }
                        } else {
                            Text(
                                text = stringResource(R.string.account_not_configured),
                                fontFamily = InterFontFamily,
                                fontSize = 13.sp,
                                color = onSurfaceVariant,
                            )
                        }
                    }
                }

                if (!statusMessage.isNullOrBlank()) {
                    Text(
                        text = statusMessage.orEmpty(),
                        fontFamily = InterFontFamily,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("account_status_message"),
                    )
                }
            }
        }

        // Firestore Cloud Sync Dashboard (strictly gated behind authenticated FirebaseUser with key(uid))
        if (firebaseUser != null && cloudSyncRepository != null) {
            Spacer(Modifier.height(16.dp))
            key(firebaseUser.uid) {
                FirestoreCloudSyncSection(
                    uid = firebaseUser.uid,
                    cloudSyncRepository = cloudSyncRepository,
                )
            }
        } else {
            // Honest info card for Email/Password Auth provider setup in Firebase Console
            Spacer(Modifier.height(16.dp))
            Surface(
                color = cardContainerColor,
                shape = RoundedCornerShape(22.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("email_auth_info_card"),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(subtleContainerColor),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.firebase_auth_email_info_title),
                            fontFamily = InterFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                            color = onSurface,
                        )
                        Text(
                            text = stringResource(R.string.firebase_auth_email_info_body),
                            fontFamily = InterFontFamily,
                            fontSize = 12.sp,
                            color = onSurfaceVariant,
                            lineHeight = 18.sp,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // Shortcut card to Backup and restore (Google Drive + local backup)
        Surface(
            color = cardContainerColor,
            shape = RoundedCornerShape(22.dp),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .clickable { navController.navigate(ROUTE_BACKUP_RESTORE) }
                .testTag("account_open_backup_restore_row"),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(subtleContainerColor),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.cloud),
                        contentDescription = null,
                        tint = onSurface,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.backup_restore),
                        fontFamily = InterFontFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 16.sp,
                        color = onSurface,
                    )
                    Text(
                        text = stringResource(R.string.drive_backup_section_title),
                        fontFamily = InterFontFamily,
                        fontSize = 12.sp,
                        color = onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun FirestoreCloudSyncSection(
    uid: String,
    cloudSyncRepository: CloudSyncRepository,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val playlistsFlow = remember(uid) { cloudSyncRepository.observePlaylists(uid) }
    val favoritesFlow = remember(uid) { cloudSyncRepository.observeFavorites(uid) }
    val settingsFlow = remember(uid) { cloudSyncRepository.observeSettings(uid) }

    val cloudPlaylists by playlistsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val cloudFavorites by favoritesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val cloudSettings by settingsFlow.collectAsStateWithLifecycle(initialValue = null)
    val syncStatus by cloudSyncRepository.syncStatus.collectAsStateWithLifecycle()
    val lastSyncedEpochMs by cloudSyncRepository.lastSyncedEpochMs.collectAsStateWithLifecycle()

    val isSyncing = syncStatus is CloudSyncStatus.Syncing
    val onSurface = MaterialTheme.colorScheme.onSurface
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("firestore_cloud_sync_card"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.cloud_sync_section_title),
                    fontFamily = InterFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp,
                    color = onSurface,
                )
                Text(
                    text = stringResource(R.string.cloud_sync_section_subtitle),
                    fontFamily = InterFontFamily,
                    fontSize = 12.sp,
                    color = onSurfaceVariant,
                    lineHeight = 17.sp,
                )
            }

            // Real-time Firestore counts
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CloudMetricTile(
                    label = stringResource(R.string.cloud_sync_playlists_label),
                    value = cloudPlaylists.size.toString(),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("cloud_sync_playlists_count"),
                )
                CloudMetricTile(
                    label = stringResource(R.string.cloud_sync_favorites_label),
                    value = cloudFavorites.size.toString(),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("cloud_sync_favorites_count"),
                )
                CloudMetricTile(
                    label = stringResource(R.string.cloud_sync_settings_label),
                    value = if (cloudSettings != null) {
                        stringResource(R.string.cloud_sync_settings_ready)
                    } else {
                        stringResource(R.string.cloud_sync_settings_pending)
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("cloud_sync_settings_status"),
                )
            }

            // Status / last synced subtitle
            val statusText = when (val st = syncStatus) {
                CloudSyncStatus.Syncing -> stringResource(R.string.cloud_sync_in_progress)
                is CloudSyncStatus.Error -> st.message
                is CloudSyncStatus.Success -> stringResource(
                    R.string.cloud_sync_completed_summary,
                    st.summary.playlistsPushed + st.summary.playlistsPulled,
                    st.summary.favoritesPushed + st.summary.favoritesPulled,
                )
                CloudSyncStatus.Idle -> {
                    val lastMs = lastSyncedEpochMs
                    if (lastMs != null) {
                        val rel = DateUtils.getRelativeTimeSpanString(
                            lastMs,
                            System.currentTimeMillis(),
                            DateUtils.MINUTE_IN_MILLIS,
                        ).toString()
                        stringResource(R.string.cloud_sync_last_synced, rel)
                    } else {
                        stringResource(R.string.cloud_sync_never)
                    }
                }
            }

            Text(
                text = statusText,
                fontFamily = InterFontFamily,
                fontSize = 12.sp,
                color = if (syncStatus is CloudSyncStatus.Error) {
                    MaterialTheme.colorScheme.error
                } else {
                    onSurfaceVariant
                },
                modifier = Modifier.testTag("cloud_sync_status_text"),
            )

            // Action buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                FilledTonalButton(
                    onClick = {
                        if (isSyncing) return@FilledTonalButton
                        scope.launch {
                            val result = cloudSyncRepository.syncNow()
                            result.onSuccess {
                                TopToaster.show(context.getString(R.string.cloud_sync_section_title))
                            }
                        }
                    },
                    enabled = !isSyncing,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("cloud_sync_now_button"),
                ) {
                    if (isSyncing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.cloud_sync_now_button),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                OutlinedButton(
                    onClick = {
                        if (isSyncing) return@OutlinedButton
                        scope.launch {
                            val result = cloudSyncRepository.pullFromCloud()
                            result.onSuccess {
                                TopToaster.show(context.getString(R.string.cloud_sync_pull_button))
                            }
                        }
                    },
                    enabled = !isSyncing,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("cloud_sync_pull_button"),
                ) {
                    Text(
                        text = stringResource(R.string.cloud_sync_pull_button),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun CloudMetricTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = value,
                fontFamily = InterFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = label,
                fontFamily = InterFontFamily,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun GoogleAvatarCircle(
    photoUrl: String?,
    sizeDp: Int,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        if (!photoUrl.isNullOrBlank()) {
            SubcomposeAsyncImage(
                model = photoUrl,
                contentDescription = stringResource(R.string.settings_account),
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(sizeDp.dp)
                    .clip(CircleShape),
                error = {
                    Icon(
                        painter = painterResource(R.drawable.person),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size((sizeDp / 2).dp),
                    )
                },
            )
        } else {
            Icon(
                painter = painterResource(R.drawable.person),
                contentDescription = stringResource(R.string.settings_account),
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size((sizeDp / 2).dp),
            )
        }
    }
}
