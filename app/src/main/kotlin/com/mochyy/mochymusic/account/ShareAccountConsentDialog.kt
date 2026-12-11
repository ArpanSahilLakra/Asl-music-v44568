package com.mochyy.mochymusic.account

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.mochyy.mochymusic.R

/**
 * Shared pre-sign-in notice shown everywhere Google sign-in can be started.
 * Tapping Continue begins the Google sign-in flow; tapping Cancel dismisses and does nothing.
 */
@Composable
fun ShareAccountConsentDialog(
    onContinue: () -> Unit,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = {
            Text(
                text = stringResource(R.string.share_account_dialog_title),
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Text(
                text = stringResource(R.string.share_account_dialog_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        confirmButton = {
            Button(
                onClick = onContinue,
                modifier = Modifier.testTag("share_account_consent_continue_button"),
            ) {
                Text(stringResource(R.string.share_account_dialog_continue))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onCancel,
                modifier = Modifier.testTag("share_account_consent_cancel_button"),
            ) {
                Text(stringResource(R.string.share_account_dialog_cancel))
            }
        },
    )
}
