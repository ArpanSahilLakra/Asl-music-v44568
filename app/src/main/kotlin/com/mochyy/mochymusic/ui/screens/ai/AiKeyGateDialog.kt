package com.mochyy.mochymusic.ui.screens.ai

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.ai.AiKeyStore

const val ROUTE_AI_API_KEYS_SETTINGS = "ai_api_keys_settings"
const val ROUTE_PERMISSIONS_SETTINGS = "permissions_settings"
const val ROUTE_ABOUT_SETTINGS = "about_settings"

val LocalAiKeyStore = compositionLocalOf<AiKeyStore?> { null }

/**
 * Reusable BYOK popup shown on app launch (when no key is saved yet) and whenever the user
 * taps an AI feature while no personal API key is configured.
 *
 * Non-AI music streaming and local playback remain fully usable when dismissed.
 */
@Composable
fun AiKeyRequiredDialog(
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
    dismissLabel: String = "Continue without AI",
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                painter = painterResource(R.drawable.key),
                contentDescription = "API key required",
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        title = {
            Text(
                text = "API Key Required for AI Features",
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Text(
                text = "You can't use AI features unless you enter your own API key in Settings. Music streaming, offline downloads, equalizer, and local playback still work normally without an API key.",
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            Button(
                onClick = onOpenSettings,
                modifier = Modifier.testTag("ai_gate_open_settings_button"),
            ) {
                Text("Open Settings")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("ai_gate_continue_without_ai_button"),
            ) {
                Text(dismissLabel)
            }
        },
    )
}
