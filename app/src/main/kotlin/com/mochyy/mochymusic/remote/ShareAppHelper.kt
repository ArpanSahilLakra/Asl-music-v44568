package com.mochyy.mochymusic.remote

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mochyy.mochymusic.LocalPlayerConnection
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.extensions.shareText
import com.mochyy.mochymusic.utils.dataStore
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private val ShareHomeCardHiddenAtMsKey = longPreferencesKey("share_home_card_hidden_at_ms")
private const val SHARE_HOME_CARD_COOLDOWN_MS = 7L * 24L * 60L * 60L * 1000L

/**
 * Shares ASL Beats using the system share sheet (`Intent.ACTION_SEND` + `Intent.createChooser`).
 *
 * - Prefers [RemoteAppConfig.shareUrl] (https only), falling back to [RemoteAppConfig.downloadUrl]
 *   (https only). If neither is valid, shows `R.string.download_link_not_available_yet`.
 * - Caps `share_message` to 200 characters and falls back to the default message if blank.
 */
fun shareAslBeatsApp(
    context: Context,
    appConfig: RemoteAppConfig,
): Boolean {
    val resolvedUrl = safeHttpsUrlOrNull(appConfig.shareUrl)
        ?: safeHttpsUrlOrNull(appConfig.downloadUrl)
    if (resolvedUrl == null) {
        Toast.makeText(
            context,
            context.getString(R.string.download_link_not_available_yet),
            Toast.LENGTH_SHORT,
        ).show()
        return false
    }

    val message = appConfig.shareMessage
        .trim()
        .take(RemoteAppConfig.MAX_SHARE_MESSAGE_LENGTH)
        .ifBlank { RemoteAppConfig.DEFAULT_SHARE_MESSAGE }

    context.shareText(
        subject = context.getString(R.string.share_asl_beats_title),
        text = "$message\n$resolvedUrl",
    )
    return true
}

/**
 * Small, dismissible Home card inviting the user to share ASL Beats with friends.
 *
 * Visibility rules:
 * - Shown at most once per 7 days (persisted in DataStore when dismissed or shared).
 * - Never shown while music is actively playing.
 */
@Composable
fun ShareAslBeatsHomeCard(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val remoteRepo = LocalRemoteConfigRepository.current
    val playerConnection = LocalPlayerConnection.current

    val playerIsPlaying by (playerConnection?.isEffectivelyPlaying?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(false) })
    val remoteIsPlaying by (remoteRepo?.isPlaying?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(false) })
    val isPlaying = playerIsPlaying || remoteIsPlaying

    var hiddenThisSession by remember { mutableStateOf(false) }
    val lastHiddenMs by produceState<Long?>(initialValue = null, context) {
        context.applicationContext.dataStore.data
            .map { prefs -> prefs[ShareHomeCardHiddenAtMsKey] ?: 0L }
            .collect { value = it }
    }

    val loadedHiddenMs = lastHiddenMs ?: return
    if (hiddenThisSession || isPlaying) return
    val nowMs = System.currentTimeMillis()
    if (loadedHiddenMs > 0L && (nowMs - loadedHiddenMs) < SHARE_HOME_CARD_COOLDOWN_MS) return

    fun markHiddenForWeek() {
        hiddenThisSession = true
        coroutineScope.launch {
            runCatching {
                context.applicationContext.dataStore.edit { prefs ->
                    prefs[ShareHomeCardHiddenAtMsKey] = System.currentTimeMillis()
                }
            }
        }
    }

    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .testTag("home_share_app_card"),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = 6.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        painter = painterResource(R.drawable.share),
                        contentDescription = stringResource(R.string.share_asl_beats),
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(R.string.share_home_card_title),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            FilledTonalButton(
                onClick = {
                    val appConfig = remoteRepo?.snapshot?.value?.appConfig ?: RemoteAppConfig()
                    shareAslBeatsApp(context, appConfig)
                    markHiddenForWeek()
                },
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("home_share_app_button"),
            ) {
                Text(
                    text = stringResource(R.string.share),
                    fontWeight = FontWeight.SemiBold,
                )
            }

            IconButton(
                onClick = { markHiddenForWeek() },
                modifier = Modifier.testTag("home_share_app_dismiss_button"),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.custom_ad_close),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}
