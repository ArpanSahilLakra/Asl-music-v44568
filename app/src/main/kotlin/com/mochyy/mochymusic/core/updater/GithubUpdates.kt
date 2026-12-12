package com.mochyy.mochymusic.core.updater

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import com.mochyy.mochymusic.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

const val GithubOwner = "ArpanSahilLakra"
const val GithubRepo = "Asl-music-v44568"

const val GithubProfileUrl = "https://github.com/$GithubOwner"
const val GithubRepoUrl = "https://github.com/$GithubOwner/$GithubRepo"
const val InstagramUrl = "https://www.instagram.com/furfurrfoxx/"
// Threads names follow the Instagram one
const val ThreadsUrl = "https://www.threads.net/@furfurrfoxx"
// dev spaces hides the discord row while this is blank
const val DiscordUrl = "https://discord.gg/NTmqVphbRY"

const val VersionManifestUrl =
    "https://raw.githubusercontent.com/$GithubOwner/$GithubRepo/main/version.json"

const val UnreadableUpdateMessage =
    "The update file could not be read. This phone may be too old for it, or the download is incomplete."

private const val ReleasesApi =
    "https://api.github.com/repos/$GithubOwner/$GithubRepo/releases?per_page=20"

data class GithubRelease(
    val title: String,
    val tag: String,
    val version: String,
    val body: String,
    val htmlUrl: String,
    val apkUrl: String?,
    val apkName: String?,
    val apkSizeBytes: Long,
    val publishedAt: String,
    val minSdk: Int = 0,
)

sealed interface UpdateState {
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val release: GithubRelease) : UpdateState
    data class IncompatibleAndroid(val minSdk: Int) : UpdateState
    data class Failed(val message: String) : UpdateState
}

fun androidVersionNameForSdk(sdkInt: Int): String = when (sdkInt) {
    26 -> "8.0"
    27 -> "8.1"
    28 -> "9"
    29 -> "10"
    30 -> "11"
    31 -> "12"
    32 -> "12L"
    33 -> "13"
    34 -> "14"
    35 -> "15"
    36 -> "16"
    else -> "API $sdkInt"
}

fun isUpdateSupportedOnThisDevice(
    minSdk: Int,
    deviceSdk: Int = Build.VERSION.SDK_INT,
): Boolean = minSdk <= 0 || deviceSdk >= minSdk

fun incompatibleUpdateMessage(minSdk: Int): String =
    "The newest version needs Android ${androidVersionNameForSdk(minSdk)} or newer. You can keep using your current version."

data class FullVersion(
    val major: Int = 0,
    val minor: Int = 0,
    val patch: Int = 0,
    val buildNumber: Int = 0
) : Comparable<FullVersion> {
    override fun compareTo(other: FullVersion): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        if (patch != other.patch) return patch.compareTo(other.patch)
        return buildNumber.compareTo(other.buildNumber)
    }
}

fun parseFullVersion(text: String): FullVersion {
    val semverRegex = Regex("""(\d+)\.(\d+)(?:\.(\d+))?""")
    val buildNumRegex = Regex("""(?:build#|\(#|#|\()(\d+)\)?""", RegexOption.IGNORE_CASE)

    val semverMatch = semverRegex.find(text)
    val major = semverMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
    val minor = semverMatch?.groupValues?.get(2)?.toIntOrNull() ?: 0
    val patch = semverMatch?.groupValues?.getOrNull(3)?.toIntOrNull() ?: 0

    val buildMatch = buildNumRegex.find(text)
    val buildNumber = buildMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0

    return FullVersion(major, minor, patch, buildNumber)
}

private const val CacheTtlMillis = 15L * 60L * 1000L

// older releases in this repo are the app under its old id, so "downgrade" to one would add a second app instead
private val FirstReleaseWithThisId = FullVersion(major = 8, minor = 2, patch = 3)

/** A release with the version it was parsed to, so it can be compared without parsing again. */
private class ParsedRelease(val version: FullVersion, val release: GithubRelease)

private val cacheLock = Any()
private var cachedAt = 0L
private var cachedResult: Result<List<ParsedRelease>>? = null
private var inFlight: kotlinx.coroutines.Deferred<Result<List<ParsedRelease>>>? = null

private val updateScope = kotlinx.coroutines.CoroutineScope(
    kotlinx.coroutines.SupervisorJob() + Dispatchers.IO
)

/** Every published release, asked for once and shared for [CacheTtlMillis] unless [force]d. */
private suspend fun getReleases(force: Boolean): Result<List<ParsedRelease>> {
    val deferred = synchronized(cacheLock) {
        if (!force) {
            val cached = cachedResult
            if (cached != null && System.currentTimeMillis() - cachedAt < CacheTtlMillis) {
                return cached
            }
        }
        inFlight ?: updateScope.async { fetchReleases() }.also { inFlight = it }
    }

    val result = deferred.await()
    synchronized(cacheLock) {
        if (inFlight === deferred) inFlight = null
        if (result.isSuccess) {
            cachedResult = result
            cachedAt = System.currentTimeMillis()
        }
    }
    return result
}

private var cachedMinSdkAt = 0L
private var cachedMinSdk: Int? = null

/**
 * Reads optional `minSdk` from `version.json` (missing or unreadable means 0).
 */
suspend fun fetchVersionManifestMinSdk(force: Boolean = false): Int {
    synchronized(cacheLock) {
        if (!force) {
            val cached = cachedMinSdk
            if (cached != null && System.currentTimeMillis() - cachedMinSdkAt < CacheTtlMillis) {
                return cached
            }
        }
    }
    val parsed = withContext(Dispatchers.IO) {
        runCatching {
            val connection = (URL(VersionManifestUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "mochy-android")
            }
            try {
                if (connection.responseCode !in 200..299) return@runCatching 0
                val body = connection.inputStream.bufferedReader().use { it.readText() }
                JSONObject(body).optInt("minSdk", 0).coerceAtLeast(0)
            } finally {
                connection.disconnect()
            }
        }.getOrDefault(0)
    }
    synchronized(cacheLock) {
        cachedMinSdk = parsed
        cachedMinSdkAt = System.currentTimeMillis()
    }
    return parsed
}

/** The newest release, whatever is installed. */
suspend fun getLatestRelease(force: Boolean = false): Result<GithubRelease?> {
    val minSdk = fetchVersionManifestMinSdk(force)
    return getReleases(force).map { list ->
        list.maxByOrNull { it.version }?.release?.copy(minSdk = minSdk)
    }
}

/**
 * The newest release from before the installed version (by its x.y.z, so an older build of the
 * same version doesn't count). What "Downgrade to" offers; null when there is none.
 */
suspend fun getPreviousRelease(force: Boolean = false): Result<GithubRelease?> {
    val installed = parseFullVersion(BuildConfig.VERSION_NAME).copy(buildNumber = 0)
    return getReleases(force).map { list ->
        list.filter { it.version.copy(buildNumber = 0) < installed }.maxByOrNull { it.version }?.release
    }
}

private suspend fun fetchReleases(): Result<List<ParsedRelease>> = withContext(Dispatchers.IO) {
    runCatching {
        val connection = (URL(ReleasesApi).openConnection() as HttpURLConnection).apply {
            connectTimeout = 12_000
            readTimeout = 12_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "mochy-android")
        }
        val json = connection.inputStream.bufferedReader().use { it.readText() }
        val releases = JSONArray(json)
        val appArch = runCatching { BuildConfig.ARCHITECTURE }.getOrDefault("universal")

        buildList {
            for (i in 0 until releases.length()) {
                val release = releases.getJSONObject(i)
                if (release.optBoolean("draft", false)) continue

                val tag = release.optString("tag_name").orEmpty()
                val title = release.optString("name").orEmpty().ifBlank { tag }
                val fullVer = parseFullVersion("$title $tag")

                if (fullVer.major == 0 && fullVer.minor == 0 && fullVer.patch == 0) continue
                if (fullVer.copy(buildNumber = 0) < FirstReleaseWithThisId) continue

                val displayVersion = if (fullVer.buildNumber > 0) {
                    "${fullVer.major}.${fullVer.minor}.${fullVer.patch} (${fullVer.buildNumber})"
                } else {
                    "${fullVer.major}.${fullVer.minor}.${fullVer.patch}"
                }

                val assets = release.optJSONArray("assets")
                var selectedUrl: String? = null
                var selectedName: String? = null
                var selectedSize = 0L

                var universalUrl: String? = null
                var universalName: String? = null
                var universalSize = 0L

                var fallbackUrl: String? = null
                var fallbackName: String? = null
                var fallbackSize = 0L

                if (assets != null) {
                    for (a in 0 until assets.length()) {
                        val asset = assets.getJSONObject(a)
                        val name = asset.optString("name").orEmpty()
                        if (!name.endsWith(".apk", ignoreCase = true)) continue
                        val url = asset.optString("browser_download_url").orEmpty()
                        val size = asset.optLong("size", 0L)

                        if (appArch.isNotBlank() && appArch != "universal" && name.contains(appArch, ignoreCase = true)) {
                            selectedUrl = url
                            selectedName = name
                            selectedSize = size
                        } else if (name.contains("universal", ignoreCase = true)) {
                            universalUrl = url
                            universalName = name
                            universalSize = size
                        } else if (fallbackUrl == null) {
                            fallbackUrl = url
                            fallbackName = name
                            fallbackSize = size
                        }
                    }
                }

                val apkUrl = selectedUrl ?: universalUrl ?: fallbackUrl
                val apkName = selectedName ?: universalName ?: fallbackName
                val apkSize = when {
                    selectedUrl != null -> selectedSize
                    universalUrl != null -> universalSize
                    else -> fallbackSize
                }

                add(
                    ParsedRelease(
                        version = fullVer,
                        release = GithubRelease(
                            title = title,
                            tag = tag,
                            version = displayVersion,
                            body = release.optString("body").orEmpty(),
                            htmlUrl = release.optString("html_url").orEmpty().ifBlank { "$GithubRepoUrl/releases" },
                            apkUrl = apkUrl,
                            apkName = apkName,
                            apkSizeBytes = apkSize,
                            publishedAt = release.optString("published_at").orEmpty(),
                        ),
                    ),
                )
            }
        }
    }
}

fun isNewerThanInstalled(candidateVersionText: String): Boolean {
    val candidate = parseFullVersion(candidateVersionText)
    val installed = parseFullVersion(BuildConfig.VERSION_NAME)
    return candidate > installed
}

private const val AllowedReleaseHost = "github.com"
private const val AllowedReleasePathPrefix = "/$GithubOwner/$GithubRepo/releases/"
private const val MaxHttpRedirects = 8

/**
 * Returns true only for HTTPS URLs pointing to this app's GitHub releases
 * (`https://github.com/ArpanSahilLakra/Asl-music-v44568/releases/...`).
 */
fun isAllowedReleaseDownloadUrl(rawUrl: String?): Boolean {
    val trimmed = rawUrl?.trim().orEmpty()
    if (trimmed.isEmpty()) return false
    return runCatching {
        val uri = android.net.Uri.parse(trimmed)
        val path = uri.encodedPath ?: uri.path ?: return@runCatching false
        uri.scheme.equals("https", ignoreCase = true) &&
            uri.host.equals(AllowedReleaseHost, ignoreCase = true) &&
            uri.userInfo == null &&
            path.startsWith(AllowedReleasePathPrefix) &&
            !path.contains("..") &&
            !path.contains("\\")
    }.getOrDefault(false)
}

private fun openHttpsFollowingRedirects(initialUrl: String): HttpURLConnection {
    var currentUrl = initialUrl
    var redirects = 0
    while (true) {
        val parsed = URL(currentUrl)
        if (!parsed.protocol.equals("https", ignoreCase = true)) {
            error("Refused non-HTTPS download URL")
        }
        val connection = (parsed.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = false
            setRequestProperty("User-Agent", "mochy-android")
            setRequestProperty("Accept", "application/octet-stream, */*")
        }
        val code = connection.responseCode
        if (code in listOf(
                HttpURLConnection.HTTP_MOVED_PERM,
                HttpURLConnection.HTTP_MOVED_TEMP,
                HttpURLConnection.HTTP_SEE_OTHER,
                307,
                308,
            )
        ) {
            val location = connection.getHeaderField("Location")
            connection.disconnect()
            if (location.isNullOrBlank()) {
                error("Redirect missing Location header (HTTP $code)")
            }
            if (++redirects > MaxHttpRedirects) {
                error("Too many HTTP redirects")
            }
            currentUrl = URL(parsed, location).toString()
            continue
        }
        if (code !in 200..299) {
            connection.disconnect()
            error("Update server returned HTTP $code")
        }
        return connection
    }
}

suspend fun downloadApkFromUrl(
    context: Context,
    apkUrl: String,
    fileName: String = "asl-beats-update.apk",
    onProgress: (progress: Float, downloadedBytes: Long, totalBytes: Long) -> Unit,
): Result<File> = withContext(Dispatchers.IO) {
    if (!isAllowedReleaseDownloadUrl(apkUrl)) {
        return@withContext Result.failure(IllegalArgumentException("Disallowed update download URL"))
    }
    var connection: HttpURLConnection? = null
    var target: File? = null
    try {
        clearDownloadedApks(context)
        val dir = getDownloadedApksDir(context)
        if (!dir.exists()) dir.mkdirs()
        val outputFile = File(dir, fileName)
        target = outputFile
        if (outputFile.exists()) outputFile.delete()

        connection = openHttpsFollowingRedirects(apkUrl)
        val total = connection.contentLengthLong.takeIf { it > 0L } ?: -1L

        withContext(Dispatchers.Main) {
            onProgress(0f, 0L, total)
        }

        connection.inputStream.use { input ->
            outputFile.outputStream().use { output ->
                val buffer = ByteArray(32 * 1024)
                var written = 0L
                var lastReportMs = 0L
                while (true) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read == -1) break
                    output.write(buffer, 0, read)
                    written += read
                    val now = System.currentTimeMillis()
                    if (now - lastReportMs >= 100L || (total > 0L && written >= total)) {
                        lastReportMs = now
                        val progress = if (total > 0L) (written.toFloat() / total).coerceIn(0f, 1f) else 0f
                        withContext(Dispatchers.Main) {
                            onProgress(progress, written, total)
                        }
                    }
                }
            }
        }

        if (!outputFile.exists() || outputFile.length() <= 0L) {
            outputFile.delete()
            return@withContext Result.failure(IllegalStateException("Downloaded APK is empty"))
        }

        withContext(Dispatchers.Main) {
            onProgress(1f, outputFile.length(), total.takeIf { it > 0L } ?: outputFile.length())
        }
        Result.success(outputFile)
    } catch (e: kotlinx.coroutines.CancellationException) {
        target?.let { runCatching { if (it.exists()) it.delete() } }
        throw e
    } catch (e: Exception) {
        target?.let { runCatching { if (it.exists()) it.delete() } }
        Result.failure(e)
    } finally {
        connection?.disconnect()
    }
}

enum class ApkVerificationResult {
    VERIFIED,
    SIGNATURE_MISMATCH,
    INVALID_ARCHIVE,
}

/**
 * Verifies that [apk] belongs to this app's package and its signing certificate(s)
 * match the currently installed app.
 *
 * Uses a 3-tier extraction strategy so verification stays reliable across Android 9-12
 * and OEM ROMs where `PackageManager.getPackageArchiveInfo(..., GET_SIGNING_CERTIFICATES)`
 * can return null or empty `signingInfo`:
 * 1. `GET_SIGNING_CERTIFICATES` (modern API 28+)
 * 2. Legacy `GET_SIGNATURES` fallback
 * 3. Cryptographically verified v1 JAR certificates from `AndroidManifest.xml` via `JarFile`
 */
fun verifyDownloadedUpdateApk(context: Context, apk: File): ApkVerificationResult {
    if (!apk.exists() || apk.length() <= 0L) return ApkVerificationResult.INVALID_ARCHIVE
    return runCatching {
        val pm = context.packageManager

        val installedCerts = getInstalledAppCertSha256Set(pm, context.packageName)
        if (installedCerts.isEmpty()) return@runCatching ApkVerificationResult.INVALID_ARCHIVE

        val archiveInfoModern = getArchiveInfoCompat(pm, apk.absolutePath, useLegacySignatures = false)
        val archiveInfoLegacy = if (archiveInfoModern == null || extractCertSha256Set(archiveInfoModern).isEmpty()) {
            getArchiveInfoCompat(pm, apk.absolutePath, useLegacySignatures = true)
        } else {
            null
        }
        val archiveInfo = archiveInfoModern ?: archiveInfoLegacy ?: return@runCatching ApkVerificationResult.INVALID_ARCHIVE

        if (archiveInfo.packageName != context.packageName) {
            return@runCatching ApkVerificationResult.INVALID_ARCHIVE
        }

        val archiveCerts = buildSet {
            archiveInfoModern?.let { addAll(extractCertSha256Set(it)) }
            archiveInfoLegacy?.let { addAll(extractCertSha256Set(it)) }
            if (isEmpty()) {
                addAll(extractVerifiedJarCertSha256Set(apk))
            }
        }
        if (archiveCerts.isEmpty()) return@runCatching ApkVerificationResult.INVALID_ARCHIVE

        if (installedCerts.intersect(archiveCerts).isNotEmpty()) {
            ApkVerificationResult.VERIFIED
        } else {
            ApkVerificationResult.SIGNATURE_MISMATCH
        }
    }.getOrDefault(ApkVerificationResult.INVALID_ARCHIVE)
}

fun verifyApkSignatureMatchesInstalled(context: Context, apk: File): Boolean =
    verifyDownloadedUpdateApk(context, apk) == ApkVerificationResult.VERIFIED

private fun getInstalledAppCertSha256Set(
    pm: android.content.pm.PackageManager,
    packageName: String,
): Set<String> {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val modernInfo = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(
                    packageName,
                    android.content.pm.PackageManager.PackageInfoFlags.of(
                        android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES.toLong()
                    ),
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
            }
        }.getOrNull()

        val modernCerts = modernInfo?.let { extractCertSha256Set(it) }.orEmpty()
        if (modernCerts.isNotEmpty()) return modernCerts
    }

    @Suppress("DEPRECATION")
    val legacyInfo = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(
                packageName,
                android.content.pm.PackageManager.PackageInfoFlags.of(
                    android.content.pm.PackageManager.GET_SIGNATURES.toLong()
                ),
            )
        } else {
            pm.getPackageInfo(packageName, android.content.pm.PackageManager.GET_SIGNATURES)
        }
    }.getOrNull()

    return legacyInfo?.let { extractCertSha256Set(it) }.orEmpty()
}

private fun getArchiveInfoCompat(
    pm: android.content.pm.PackageManager,
    apkPath: String,
    useLegacySignatures: Boolean,
): android.content.pm.PackageInfo? {
    if (!useLegacySignatures && Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
        return null
    }
    return runCatching {
        @Suppress("DEPRECATION")
        val flag = if (useLegacySignatures || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            android.content.pm.PackageManager.GET_SIGNATURES
        } else {
            android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(
                apkPath,
                android.content.pm.PackageManager.PackageInfoFlags.of(flag.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkPath, flag)
        }
    }.getOrNull()
}

private fun extractCertSha256Set(packageInfo: android.content.pm.PackageInfo): Set<String> {
    val result = linkedSetOf<String>()
    val md = java.security.MessageDigest.getInstance("SHA-256")

    fun addSignatureBytes(bytes: ByteArray?) {
        if (bytes == null || bytes.isEmpty()) return
        md.reset()
        result.add(md.digest(bytes).joinToString("") { "%02x".format(it) })
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val signingInfo = packageInfo.signingInfo
        if (signingInfo != null) {
            signingInfo.apkContentsSigners?.forEach { addSignatureBytes(it.toByteArray()) }
            signingInfo.signingCertificateHistory?.forEach { addSignatureBytes(it.toByteArray()) }
        }
    }

    if (result.isEmpty()) {
        @Suppress("DEPRECATION")
        packageInfo.signatures?.forEach { addSignatureBytes(it.toByteArray()) }
    }

    return result
}

private fun extractVerifiedJarCertSha256Set(apk: File): Set<String> {
    return runCatching {
        java.util.jar.JarFile(apk, true).use { jar ->
            val manifestEntry = jar.getJarEntry("AndroidManifest.xml") ?: return@use emptySet()
            // Reading the full entry triggers JarFile's built-in cryptographic signature verification.
            jar.getInputStream(manifestEntry).use { stream ->
                val buf = ByteArray(16 * 1024)
                while (stream.read(buf) != -1) {
                    // drain to populate certificates
                }
            }
            val certs = manifestEntry.certificates
            if (certs.isNullOrEmpty()) return@use emptySet()
            val md = java.security.MessageDigest.getInstance("SHA-256")
            certs.mapNotNull { cert ->
                runCatching {
                    md.reset()
                    md.digest(cert.encoded).joinToString("") { "%02x".format(it) }
                }.getOrNull()
            }.toSet()
        }
    }.getOrDefault(emptySet())
}

suspend fun downloadApk(
    context: Context,
    release: GithubRelease,
    onProgress: (Float) -> Unit,
): Result<File> = withContext(Dispatchers.IO) {
    runCatching {
        if (!isUpdateSupportedOnThisDevice(release.minSdk)) {
            error(incompatibleUpdateMessage(release.minSdk))
        }
        val url = release.apkUrl ?: error("This release has no APK attached")
        val target = apkFileFor(context, release)

        if (isDownloaded(context, release)) {
            onProgress(1f)
            return@runCatching target
        }
        if (target.exists()) target.delete()

        val connection = openHttpsFollowingRedirects(url)
        try {
            val total = release.apkSizeBytes.takeIf { it > 0 }
                ?: connection.contentLengthLong.takeIf { it > 0 }
                ?: -1L

            connection.inputStream.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var written = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        written += read
                        if (total > 0) onProgress((written.toFloat() / total).coerceIn(0f, 1f))
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
        onProgress(1f)
        target
    }
}

fun apkFileFor(context: Context, release: GithubRelease): File =
    File(context.cacheDir, release.apkName ?: "mochy-update.apk")

fun isDownloaded(context: Context, release: GithubRelease): Boolean {
    val f = apkFileFor(context, release)
    if (!f.exists() || f.length() <= 0L) return false
    return release.apkSizeBytes <= 0L || f.length() == release.apkSizeBytes
}

fun canInstallPackages(context: Context): Boolean =
    runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)

fun createInstallPermissionIntent(context: Context, newTask: Boolean = false): Intent =
    Intent(
        android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
        android.net.Uri.parse("package:" + context.packageName),
    ).apply {
        if (newTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

fun requestInstallPermission(context: Context) {
    runCatching {
        context.startActivity(createInstallPermissionIntent(context, newTask = true))
    }
}

fun createInstallApkIntent(context: Context, apk: File, newTask: Boolean = false): Intent {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.FileProvider", apk)
    return Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, "application/vnd.android.package-archive")
        clipData = android.content.ClipData.newRawUri("apk", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (newTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

fun installApk(context: Context, apk: File): Boolean {
    if (!canInstallPackages(context)) {
        requestInstallPermission(context)
        return false
    }
    return runCatching {
        context.startActivity(createInstallApkIntent(context, apk, newTask = true))
        true
    }.getOrDefault(false)
}

fun formatBytes(bytes: Long): String = when {
    bytes <= 0 -> "unknown size"
    bytes >= 1_000_000 -> String.format("%.1f MB", bytes / 1_000_000f)
    else -> String.format("%.0f KB", bytes / 1000f)
}
