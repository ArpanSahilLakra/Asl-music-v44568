package com.mochyy.mochymusic.ui.component

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.drawable.toBitmap
import android.widget.Toast
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.core.updater.ApkVerificationResult
import com.mochyy.mochymusic.core.updater.installApk
import com.mochyy.mochymusic.core.updater.isUpdateSupportedOnThisDevice
import com.mochyy.mochymusic.core.updater.verifyDownloadedUpdateApk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

data class RemoteAppVersionInfo(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val releaseNotes: String,
    val forceUpdate: Boolean,
    val minSdk: Int = 0,
)

sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data class Available(val info: RemoteAppVersionInfo) : UpdateUiState
    data class Downloading(
        val progress: Float,
        val downloadedBytes: Long = 0L,
        val totalBytes: Long = 0L,
    ) : UpdateUiState
    data class UnreadableArchive(val info: RemoteAppVersionInfo) : UpdateUiState
    data class Error(val message: String) : UpdateUiState
}

class AppUpdater(private val context: Context) {
    suspend fun downloadApkFile(
        apkUrl: String,
        onProgress: (progress: Float, downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        if (!apkUrl.startsWith("https://", ignoreCase = true)) {
            return@withContext Result.failure(IllegalArgumentException("Invalid update download URL"))
        }
        var connection: HttpURLConnection? = null
        try {
            val targetDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: File(context.cacheDir, "updates").apply { mkdirs() }
            if (!targetDir.exists()) targetDir.mkdirs()
            val apkFile = File(targetDir, "update.apk")
            if (apkFile.exists()) apkFile.delete()

            connection = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = 15_000
                readTimeout = 30_000
                connect()
            }

            val statusCode = connection.responseCode
            if (statusCode !in 200..299) {
                return@withContext Result.failure(
                    IllegalStateException("Update server returned HTTP $statusCode")
                )
            }

            val totalBytes = connection.contentLengthLong
            connection.inputStream.use { input ->
                FileOutputStream(apkFile).use { output ->
                    val buffer = ByteArray(8 * 1024)
                    var downloaded = 0L
                    var bytesRead: Int
                    var lastUpdate = 0L

                    while (input.read(buffer).also { bytesRead = it } != -1) {
                        output.write(buffer, 0, bytesRead)
                        downloaded += bytesRead

                        val now = System.currentTimeMillis()
                        if (now - lastUpdate >= 100 || (totalBytes > 0 && downloaded == totalBytes)) {
                            lastUpdate = now
                            val progress = if (totalBytes > 0) {
                                (downloaded.toFloat() / totalBytes).coerceIn(0f, 1f)
                            } else 0f

                            withContext(Dispatchers.Main) {
                                onProgress(progress, downloaded, totalBytes)
                            }
                        }
                    }
                }
            }

            if (!apkFile.exists() || apkFile.length() <= 0L) {
                return@withContext Result.failure(IllegalStateException("Downloaded update file is empty"))
            }

            Result.success(apkFile)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            connection?.disconnect()
        }
    }

    suspend fun downloadAndInstall(
        apkUrl: String,
        onProgress: (progress: Float, downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): Result<Unit> {
        val result = downloadApkFile(apkUrl, onProgress)
        val apkFile = result.getOrElse { return Result.failure(it) }
        withContext(Dispatchers.Main) { installApk(context, apkFile) }
        return Result.success(Unit)
    }
}

/**
 * Checks [jsonUrl] on launch and shows [CustomUpdateDialog] whenever
 * the remote `versionCode` is greater than [currentVersionCode] and the update
 * supports this device's Android version.
 */
@Composable
fun AppUpdateChecker(
    jsonUrl: String,
    currentVersionCode: Int,
    forceUpdate: Boolean = false,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val updater = remember(context) { AppUpdater(context) }
    var uiState by remember(jsonUrl, currentVersionCode) {
        mutableStateOf<UpdateUiState>(UpdateUiState.Idle)
    }

    LaunchedEffect(jsonUrl, currentVersionCode, forceUpdate) {
        val fetched = withContext(Dispatchers.IO) {
            fetchRemoteVersionInfo(jsonUrl = jsonUrl, defaultForceUpdate = forceUpdate)
        }
        if (fetched != null &&
            fetched.versionCode > currentVersionCode &&
            isUpdateSupportedOnThisDevice(fetched.minSdk)
        ) {
            uiState = UpdateUiState.Available(fetched)
        }
    }

    val openBrowser: (String) -> Unit = { url ->
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    val startDownloadFor: (RemoteAppVersionInfo) -> Unit = { info ->
        if (isUpdateSupportedOnThisDevice(info.minSdk)) {
            scope.launch {
                uiState = UpdateUiState.Downloading(0f)
                val downloadResult = updater.downloadApkFile(info.apkUrl) { progress, downloaded, total ->
                    uiState = UpdateUiState.Downloading(progress, downloaded, total)
                }
                val apkFile = downloadResult.getOrNull()
                if (apkFile == null) {
                    uiState = UpdateUiState.Error(
                        downloadResult.exceptionOrNull()?.message ?: "Download failed"
                    )
                    return@launch
                }
                when (withContext(Dispatchers.IO) { verifyDownloadedUpdateApk(context, apkFile) }) {
                    ApkVerificationResult.VERIFIED -> {
                        installApk(context, apkFile)
                        uiState = UpdateUiState.Idle
                    }
                    ApkVerificationResult.INVALID_ARCHIVE -> {
                        runCatching { if (apkFile.exists()) apkFile.delete() }
                        uiState = UpdateUiState.UnreadableArchive(info)
                    }
                    ApkVerificationResult.SIGNATURE_MISMATCH -> {
                        runCatching { if (apkFile.exists()) apkFile.delete() }
                        Toast.makeText(
                            context,
                            context.getString(R.string.remote_update_fallback_signature_mismatch),
                            Toast.LENGTH_LONG,
                        ).show()
                        openBrowser(info.apkUrl)
                        uiState = UpdateUiState.Idle
                    }
                }
            }
        }
    }

    val effectiveForceUpdate = forceUpdate ||
        ((uiState as? UpdateUiState.Available)?.info?.forceUpdate == true) ||
        ((uiState as? UpdateUiState.UnreadableArchive)?.info?.forceUpdate == true)

    CustomUpdateDialog(
        state = uiState,
        forceUpdate = effectiveForceUpdate,
        onUpdateClick = {
            val info = when (val current = uiState) {
                is UpdateUiState.Available -> current.info
                is UpdateUiState.UnreadableArchive -> current.info
                else -> null
            } ?: return@CustomUpdateDialog
            startDownloadFor(info)
        },
        onOpenInBrowser = { url ->
            openBrowser(url)
            if (!effectiveForceUpdate) {
                uiState = UpdateUiState.Idle
            }
        },
        onDismiss = { uiState = UpdateUiState.Idle },
    )
}

@Composable
fun CustomUpdateDialog(
    state: UpdateUiState,
    forceUpdate: Boolean = false,
    onUpdateClick: () -> Unit,
    onDismiss: () -> Unit,
    onOpenInBrowser: (String) -> Unit = {},
) {
    if (state is UpdateUiState.Idle) return

    val context = LocalContext.current
    val canDismiss = !forceUpdate && state !is UpdateUiState.Downloading
    val isDownloading = state is UpdateUiState.Downloading
    val colorScheme = MaterialTheme.colorScheme
    val cardShape = RoundedCornerShape(22.dp)
    val accentGlow = colorScheme.primary.copy(alpha = 0.14f)

    // Safely load launcher icon via PackageManager so adaptive XML icons never crash.
    val appIcon = remember(context.packageName) {
        runCatching {
            context.packageManager
                .getApplicationIcon(context.packageName)
                .toBitmap()
                .asImageBitmap()
        }.getOrNull()
    }

    val infiniteTransition = rememberInfiniteTransition(label = "update_icon_pulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 700, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "icon_scale",
    )

    Dialog(
        onDismissRequest = { if (canDismiss) onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = canDismiss,
            dismissOnClickOutside = canDismiss,
            usePlatformDefaultWidth = true,
        ),
    ) {
        Surface(
            shape = cardShape,
            color = colorScheme.surfaceVariant,
            tonalElevation = 6.dp,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 420.dp)
                .clip(cardShape)
                .drawBehind {
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(accentGlow, colorScheme.surfaceVariant.copy(alpha = 0f)),
                            center = Offset(x = size.width * 0.5f, y = 0f),
                            radius = size.width * 0.85f,
                        ),
                    )
                }
                .border(
                    width = 1.5.dp,
                    color = colorScheme.outlineVariant.copy(alpha = 0.55f),
                    shape = cardShape,
                )
                .testTag("app_update_dialog"),
        ) {
            Column(
                modifier = Modifier.padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Top App Icon with subtle pulse while downloading
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(64.dp)
                        .scale(if (isDownloading) pulseScale else 1f)
                        .clip(RoundedCornerShape(16.dp))
                        .background(colorScheme.secondaryContainer.copy(alpha = 0.75f))
                        .border(
                            width = 1.5.dp,
                            color = if (isDownloading) {
                                colorScheme.primary
                            } else {
                                colorScheme.outlineVariant.copy(alpha = 0.55f)
                            },
                            shape = RoundedCornerShape(16.dp),
                        ),
                ) {
                    if (appIcon != null) {
                        Image(
                            bitmap = appIcon,
                            contentDescription = stringResource(R.string.update_app_icon_desc),
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(12.dp)),
                        )
                    } else {
                        Icon(
                            painter = painterResource(R.drawable.update),
                            contentDescription = stringResource(R.string.update_icon_desc),
                            tint = colorScheme.primary,
                            modifier = Modifier.size(30.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                AnimatedContent(
                    targetState = state,
                    transitionSpec = {
                        fadeIn(animationSpec = tween(220)) togetherWith fadeOut(animationSpec = tween(160))
                    },
                    label = "update_state_transition",
                ) { targetState ->
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        when (targetState) {
                            is UpdateUiState.Available -> {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(colorScheme.primary.copy(alpha = 0.15f))
                                        .border(
                                            width = 1.dp,
                                            color = colorScheme.primary.copy(alpha = 0.28f),
                                            shape = RoundedCornerShape(50),
                                        )
                                        .padding(horizontal = 12.dp, vertical = 4.dp),
                                ) {
                                    Text(
                                        text = stringResource(
                                            R.string.update_version_badge,
                                            targetState.info.versionName,
                                        ),
                                        color = colorScheme.primary,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.6.sp,
                                    )
                                }

                                Spacer(modifier = Modifier.height(10.dp))

                                Text(
                                    text = stringResource(R.string.update_available_heading),
                                    color = colorScheme.onSurface,
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center,
                                )

                                Spacer(modifier = Modifier.height(12.dp))

                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 180.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(colorScheme.secondaryContainer.copy(alpha = 0.65f))
                                        .border(
                                            width = 1.dp,
                                            color = colorScheme.outlineVariant.copy(alpha = 0.35f),
                                            shape = RoundedCornerShape(14.dp),
                                        )
                                        .verticalScroll(rememberScrollState())
                                        .padding(14.dp),
                                ) {
                                    Text(
                                        text = targetState.info.releaseNotes.ifBlank {
                                            stringResource(R.string.update_default_notes)
                                        },
                                        color = colorScheme.onSurfaceVariant.copy(alpha = 0.88f),
                                        style = MaterialTheme.typography.bodyMedium,
                                        lineHeight = 20.sp,
                                    )
                                }

                                Spacer(modifier = Modifier.height(20.dp))

                                Button(
                                    onClick = onUpdateClick,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("update_now_button"),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = colorScheme.primary,
                                        contentColor = colorScheme.onPrimary,
                                    ),
                                ) {
                                    Text(
                                        text = stringResource(R.string.update_now),
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }

                                if (!forceUpdate) {
                                    Spacer(modifier = Modifier.height(6.dp))
                                    TextButton(
                                        onClick = onDismiss,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .testTag("update_later_button"),
                                        shape = RoundedCornerShape(14.dp),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.update_later),
                                            color = colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                                            style = MaterialTheme.typography.labelLarge,
                                        )
                                    }
                                }
                            }

                            is UpdateUiState.Downloading -> {
                                val animatedProgress by animateFloatAsState(
                                    targetValue = targetState.progress,
                                    animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
                                    label = "smoothProgress",
                                )

                                val downloadedMb = targetState.downloadedBytes / (1024f * 1024f)
                                val totalMb = targetState.totalBytes / (1024f * 1024f)
                                val sizeText = if (targetState.totalBytes > 0) {
                                    String.format(Locale.US, "%.1f / %.1f MB", downloadedMb, totalMb)
                                } else {
                                    String.format(Locale.US, "%.1f MB", downloadedMb)
                                }

                                Text(
                                    text = "Downloading Update...",
                                    color = colorScheme.onSurface,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold,
                                )

                                Spacer(modifier = Modifier.height(16.dp))

                                LinearProgressIndicator(
                                    progress = { animatedProgress },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(8.dp)
                                        .clip(RoundedCornerShape(50)),
                                    color = colorScheme.primary,
                                    trackColor = colorScheme.secondaryContainer,
                                    strokeCap = StrokeCap.Round,
                                )

                                Spacer(modifier = Modifier.height(10.dp))

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = sizeText,
                                        color = colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                                        fontSize = 13.sp,
                                    )
                                    Text(
                                        text = "${(animatedProgress * 100).toInt()}%",
                                        color = colorScheme.onSurface,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                    )
                                }
                            }

                            is UpdateUiState.UnreadableArchive -> {
                                Text(
                                    text = stringResource(R.string.remote_update_unreadable_file),
                                    color = colorScheme.onSurfaceVariant.copy(alpha = 0.92f),
                                    style = MaterialTheme.typography.bodyMedium,
                                    lineHeight = 20.sp,
                                    textAlign = TextAlign.Center,
                                )

                                Spacer(modifier = Modifier.height(18.dp))

                                Button(
                                    onClick = onUpdateClick,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("update_unreadable_try_again_button"),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = colorScheme.primary,
                                        contentColor = colorScheme.onPrimary,
                                    ),
                                ) {
                                    Text(
                                        text = stringResource(R.string.remote_update_try_again),
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }

                                Spacer(modifier = Modifier.height(8.dp))

                                TextButton(
                                    onClick = { onOpenInBrowser(targetState.info.apkUrl) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("update_unreadable_open_browser_button"),
                                    shape = RoundedCornerShape(14.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.remote_update_open_in_browser),
                                        color = colorScheme.primary,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }

                            is UpdateUiState.Error -> {
                                Text(
                                    text = stringResource(R.string.update_failed_title),
                                    color = colorScheme.error,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center,
                                )

                                Spacer(modifier = Modifier.height(8.dp))

                                Text(
                                    text = targetState.message,
                                    color = colorScheme.onSurfaceVariant.copy(alpha = 0.88f),
                                    style = MaterialTheme.typography.bodyMedium,
                                    lineHeight = 20.sp,
                                    textAlign = TextAlign.Center,
                                )

                                Spacer(modifier = Modifier.height(18.dp))

                                Button(
                                    onClick = onDismiss,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("update_error_ok_button"),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = colorScheme.primary,
                                        contentColor = colorScheme.onPrimary,
                                    ),
                                ) {
                                    Text(
                                        text = stringResource(R.string.update_ok),
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }

                            is UpdateUiState.Idle -> Unit
                        }
                    }
                }
            }
        }
    }
}

internal fun parseRemoteVersionInfo(
    rawJson: String,
    defaultForceUpdate: Boolean = false,
): RemoteAppVersionInfo? {
    val json = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
    val versionCode = json.optInt("versionCode", -1)
    val versionName = json.optString("versionName", "").trim()
    val apkUrl = json.optString("apkUrl", "").trim()
    val releaseNotes = json.optString("releaseNotes", "").trim()
    val remoteForce = json.optBoolean("forceUpdate", defaultForceUpdate)
    val minSdk = json.optInt("minSdk", 0).coerceAtLeast(0)

    if (versionCode <= 0 || versionName.isEmpty() || !apkUrl.startsWith("https://", ignoreCase = true)) {
        return null
    }
    return RemoteAppVersionInfo(
        versionCode = versionCode,
        versionName = versionName,
        apkUrl = apkUrl,
        releaseNotes = releaseNotes,
        forceUpdate = defaultForceUpdate || remoteForce,
        minSdk = minSdk,
    )
}

private fun fetchRemoteVersionInfo(
    jsonUrl: String,
    defaultForceUpdate: Boolean,
): RemoteAppVersionInfo? {
    if (!jsonUrl.startsWith("https://", ignoreCase = true)) return null
    return runCatching {
        val separator = if ('?' in jsonUrl) '&' else '?'
        val requestUrl = "$jsonUrl${separator}t=${System.currentTimeMillis()}"
        val connection = (URL(requestUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 6_000
            readTimeout = 6_000
            useCaches = false
            setRequestProperty("Cache-Control", "no-cache")
            setRequestProperty("Accept", "application/json")
        }
        try {
            if (connection.responseCode !in 200..299) {
                Timber.d("AppUpdateChecker HTTP %d from %s", connection.responseCode, jsonUrl)
                return@runCatching null
            }
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            parseRemoteVersionInfo(body, defaultForceUpdate)
        } finally {
            connection.disconnect()
        }
    }.onFailure { err ->
        Timber.d(err, "AppUpdateChecker skipped update check")
    }.getOrNull()
}
