package com.mochyy.mochymusic.ui.screens.settings

import android.os.Build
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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.mochyy.mochymusic.BuildConfig
import com.mochyy.mochymusic.LocalPlayerAwareWindowInsets
import com.mochyy.mochymusic.remote.FeedbackResult
import com.mochyy.mochymusic.remote.FeedbackType
import com.mochyy.mochymusic.remote.LocalRemoteConfigRepository
import com.mochyy.mochymusic.remote.RemoteConfigRepository
import kotlinx.coroutines.launch

const val ROUTE_SEND_FEEDBACK = "send_feedback"

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SendFeedbackScreen(
    navController: NavController,
) {
    val repository = LocalRemoteConfigRepository.current
    val scope = rememberCoroutineScope()

    var selectedTypeName by rememberSaveable { mutableStateOf(FeedbackType.BUG.name) }
    val selectedType = remember(selectedTypeName) {
        FeedbackType.entries.firstOrNull { it.name == selectedTypeName } ?: FeedbackType.BUG
    }
    var message by rememberSaveable { mutableStateOf("") }
    var isSubmitting by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var statusIsSuccess by remember { mutableStateOf(false) }

    val phoneModel = remember { Build.MODEL?.trim().orEmpty().ifBlank { "Android" } }
    val maxChars = RemoteConfigRepository.MAX_FEEDBACK_LENGTH

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Send feedback", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(
                        onClick = { navController.navigateUp() },
                        modifier = Modifier.testTag("send_feedback_back_button"),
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
                    text = "What would you like to share?",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FeedbackType.entries.forEach { type ->
                        FilterChip(
                            selected = selectedType == type,
                            onClick = {
                                selectedTypeName = type.name
                                statusText = null
                            },
                            label = { Text(type.label) },
                            modifier = Modifier.testTag("feedback_type_${type.rpcValue}"),
                        )
                    }
                }

                OutlinedTextField(
                    value = message,
                    onValueChange = { updated ->
                        if (updated.length <= maxChars) {
                            message = updated
                            statusText = null
                        }
                    },
                    label = { Text("Your message") },
                    placeholder = {
                        Text(
                            when (selectedType) {
                                FeedbackType.BUG -> "Describe the issue and how to reproduce it..."
                                FeedbackType.SONG_REQUEST -> "Tell us the song name and artist..."
                                FeedbackType.IDEA -> "Share your feature idea or suggestion..."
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
                            Text("${message.length} / $maxChars")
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
                            text = "When you send feedback, your app version (${BuildConfig.VERSION_NAME}, build ${BuildConfig.VERSION_CODE}) and phone model ($phoneModel) are included to help diagnose issues. No personal or account details are sent.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                statusText?.let { notice ->
                    Surface(
                        color = if (statusIsSuccess) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.errorContainer
                        },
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
                                imageVector = if (statusIsSuccess) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
                                contentDescription = null,
                                tint = if (statusIsSuccess) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onErrorContainer
                                },
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = notice,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (statusIsSuccess) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onErrorContainer
                                },
                            )
                        }
                    }
                }

                Button(
                    onClick = {
                        if (isSubmitting) return@Button
                        if (repository == null) {
                            statusIsSuccess = false
                            statusText = "Feedback service is unavailable right now."
                            return@Button
                        }
                        isSubmitting = true
                        statusText = null
                        scope.launch {
                            when (val result = repository.sendFeedback(selectedType, message)) {
                                FeedbackResult.Sent -> {
                                    statusIsSuccess = true
                                    statusText = "Thanks! Your feedback was sent."
                                    message = ""
                                }
                                FeedbackResult.DailyLimitReached -> {
                                    statusIsSuccess = false
                                    statusText = "Could not send now, try again tomorrow"
                                }
                                is FeedbackResult.Error -> {
                                    statusIsSuccess = false
                                    statusText = result.message
                                }
                            }
                            isSubmitting = false
                        }
                    },
                    enabled = !isSubmitting && message.trim().isNotEmpty(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 50.dp)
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
                        Text("Send feedback")
                    }
                }

                Spacer(Modifier.height(12.dp))
            }
        }
    }
}
