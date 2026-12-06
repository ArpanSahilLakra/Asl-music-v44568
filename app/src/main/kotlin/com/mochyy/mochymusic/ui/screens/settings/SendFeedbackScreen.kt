package com.mochyy.mochymusic.ui.screens.settings

import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.mochyy.mochymusic.BuildConfig
import com.mochyy.mochymusic.LocalPlayerAwareWindowInsets
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.remote.FeedbackResult
import com.mochyy.mochymusic.remote.FeedbackType
import com.mochyy.mochymusic.remote.LocalRemoteConfigRepository
import com.mochyy.mochymusic.remote.RemoteConfigRepository
import com.mochyy.mochymusic.remote.SupabaseConfig
import com.mochyy.mochymusic.remote.openExternalUrlSafely
import kotlinx.coroutines.launch

const val ROUTE_SEND_FEEDBACK = "send_feedback"

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SendFeedbackScreen(
    navController: NavController,
) {
    val repository = LocalRemoteConfigRepository.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val privacyConsentAccepted = if (repository != null) {
        repository.privacyConsentAccepted.collectAsStateWithLifecycle().value
    } else {
        true
    }

    var selectedTypeName by rememberSaveable { mutableStateOf(FeedbackType.BUG.name) }
    val selectedType = remember(selectedTypeName) {
        FeedbackType.entries.firstOrNull { it.name == selectedTypeName } ?: FeedbackType.BUG
    }
    var message by rememberSaveable { mutableStateOf("") }
    var isSubmitting by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var showPrivacyDialog by remember { mutableStateOf(!privacyConsentAccepted) }
    var pendingSubmitAfterConsent by remember { mutableStateOf(false) }

    val phoneModel = remember { Build.MODEL?.trim().orEmpty().ifBlank { "Android" } }
    val maxChars = RemoteConfigRepository.MAX_FEEDBACK_LENGTH

    fun submitFeedback() {
        if (isSubmitting || message.isBlank()) return
        if (repository == null) {
            errorMessage = context.getString(R.string.feedback_service_unavailable)
            return
        }
        if (!repository.privacyConsentAccepted.value) {
            pendingSubmitAfterConsent = true
            showPrivacyDialog = true
            return
        }

        isSubmitting = true
        errorMessage = null
        scope.launch {
            when (val result = repository.sendFeedback(selectedType, message)) {
                FeedbackResult.Sent -> {
                    Toast.makeText(
                        context,
                        context.getString(R.string.feedback_sent_toast),
                        Toast.LENGTH_SHORT,
                    ).show()
                    message = ""
                    isSubmitting = false
                    navController.navigateUp()
                    return@launch
                }
                FeedbackResult.DailyLimitReached -> {
                    val limitText = context.getString(R.string.feedback_daily_limit_toast)
                    Toast.makeText(context, limitText, Toast.LENGTH_LONG).show()
                    errorMessage = limitText
                }
                is FeedbackResult.Error -> {
                    errorMessage = result.message
                }
            }
            isSubmitting = false
        }
    }

    if (showPrivacyDialog && !privacyConsentAccepted && repository != null) {
        AlertDialog(
            onDismissRequest = {
                pendingSubmitAfterConsent = false
                showPrivacyDialog = false
            },
            icon = {
                Icon(
                    painter = painterResource(R.drawable.security),
                    contentDescription = stringResource(R.string.feedback_privacy_icon_desc),
                    tint = MaterialTheme.colorScheme.primary,
                )
            },
            title = {
                Text(
                    text = stringResource(R.string.feedback_privacy_dialog_title),
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.feedback_privacy_dialog_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(
                        onClick = { openExternalUrlSafely(context, SupabaseConfig.PRIVACY_POLICY_URL) },
                        modifier = Modifier.testTag("feedback_privacy_policy_button"),
                    ) {
                        Text(stringResource(R.string.feedback_privacy_policy))
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        repository.acceptPrivacyNotice()
                        showPrivacyDialog = false
                        if (pendingSubmitAfterConsent) {
                            pendingSubmitAfterConsent = false
                            submitFeedback()
                        }
                    },
                    modifier = Modifier.testTag("feedback_privacy_accept_button"),
                ) {
                    Text(stringResource(R.string.feedback_privacy_accept))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        pendingSubmitAfterConsent = false
                        showPrivacyDialog = false
                    },
                    modifier = Modifier.testTag("feedback_privacy_cancel_button"),
                ) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.send_feedback),
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = { navController.navigateUp() },
                        modifier = Modifier.testTag("send_feedback_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.back_button_desc),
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
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 600.dp)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    text = stringResource(R.string.feedback_category_prompt),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FeedbackType.entries.forEach { type ->
                        val chipLabel = when (type) {
                            FeedbackType.BUG -> stringResource(R.string.feedback_type_bug)
                            FeedbackType.SONG_REQUEST -> stringResource(R.string.feedback_type_song_request)
                            FeedbackType.IDEA -> stringResource(R.string.feedback_type_idea)
                        }
                        FilterChip(
                            selected = selectedType == type,
                            onClick = {
                                selectedTypeName = type.name
                                errorMessage = null
                            },
                            label = { Text(chipLabel) },
                            modifier = Modifier.testTag("feedback_type_${type.rpcValue}"),
                        )
                    }
                }

                OutlinedTextField(
                    value = message,
                    onValueChange = { updated ->
                        message = updated.take(maxChars)
                        errorMessage = null
                    },
                    label = { Text(stringResource(R.string.feedback_message_label)) },
                    placeholder = {
                        Text(
                            when (selectedType) {
                                FeedbackType.BUG -> stringResource(R.string.feedback_placeholder_bug)
                                FeedbackType.SONG_REQUEST -> stringResource(R.string.feedback_placeholder_song_request)
                                FeedbackType.IDEA -> stringResource(R.string.feedback_placeholder_idea)
                            }
                        )
                    },
                    minLines = 5,
                    maxLines = 10,
                    supportingText = {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.feedback_char_counter,
                                    message.length,
                                    maxChars,
                                )
                            )
                        }
                    },
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("send_feedback_message_input"),
                )

                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = stringResource(
                                R.string.feedback_device_info_note,
                                BuildConfig.VERSION_NAME,
                                BuildConfig.VERSION_CODE,
                                phoneModel,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                errorMessage?.let { error ->
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("send_feedback_status_banner"),
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Warning,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = error,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedButton(
                        onClick = { navController.navigateUp() },
                        enabled = !isSubmitting,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("send_feedback_cancel_button"),
                    ) {
                        Text(stringResource(R.string.cancel))
                    }

                    Button(
                        onClick = { submitFeedback() },
                        enabled = !isSubmitting && message.isNotBlank(),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("send_feedback_submit_button"),
                    ) {
                        if (isSubmitting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.send))
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
            }
        }
    }
}
