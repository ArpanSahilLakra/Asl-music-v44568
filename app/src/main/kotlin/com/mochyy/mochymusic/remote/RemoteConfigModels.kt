package com.mochyy.mochymusic.remote

import android.net.Uri
import androidx.compose.runtime.Immutable
import com.mochyy.mochymusic.BuildConfig
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonNames
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * Accepts both string/UUID and numeric JSON IDs (e.g. Postgres bigint or uuid) without failing.
 */
object FlexibleIdSerializer : KSerializer<String> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("FlexibleId", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: String) {
        encoder.encodeString(value)
    }

    override fun deserialize(decoder: Decoder): String {
        val jsonDecoder = decoder as? JsonDecoder
        if (jsonDecoder != null) {
            return when (val el = jsonDecoder.decodeJsonElement()) {
                is JsonNull -> ""
                is JsonPrimitive -> el.contentOrNull.orEmpty()
                else -> el.toString()
            }
        }
        return decoder.decodeString()
    }
}

/**
 * Decodes `songs` whether Supabase stores it as a JSON array of strings, a JSON array of song
 * objects (`{"title": ..., "artist": ...}` / `{"query": ...}`), a JSON-encoded array string,
 * null, or a newline-separated string.
 */
object FlexibleStringListSerializer : KSerializer<List<String>> {
    private val listSerializer = ListSerializer(String.serializer())
    override val descriptor: SerialDescriptor = listSerializer.descriptor

    override fun serialize(encoder: Encoder, value: List<String>) {
        listSerializer.serialize(encoder, value)
    }

    override fun deserialize(decoder: Decoder): List<String> {
        val jsonDecoder = decoder as? JsonDecoder ?: return listSerializer.deserialize(decoder)
        return decodeElement(jsonDecoder.decodeJsonElement())
    }

    private fun decodeElement(el: kotlinx.serialization.json.JsonElement): List<String> = when (el) {
        is JsonNull -> emptyList()
        is JsonArray -> el.mapNotNull { item -> extractSongQuery(item) }
        is JsonPrimitive -> {
            val raw = el.contentOrNull?.trim().orEmpty()
            if (raw.isEmpty()) {
                emptyList()
            } else if (raw.startsWith("[") && raw.endsWith("]")) {
                runCatching { Json.parseToJsonElement(raw) }
                    .getOrNull()
                    ?.let { decodeElement(it) }
                    ?: raw.lines().map { it.trim() }.filter { it.isNotEmpty() }
            } else {
                raw.lines()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
            }
        }
        is JsonObject -> listOfNotNull(extractSongQuery(el))
        else -> emptyList()
    }

    private fun extractSongQuery(item: kotlinx.serialization.json.JsonElement): String? = when (item) {
        is JsonPrimitive -> item.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        is JsonObject -> {
            val query = (item["query"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?: (item["song"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?: (item["name"] as? JsonPrimitive)?.contentOrNull?.trim()
            if (!query.isNullOrEmpty()) {
                query
            } else {
                val title = (item["title"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val artist = (item["artist"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                listOf(title, artist).filter { it.isNotEmpty() }.joinToString(" ").takeIf { it.isNotEmpty() }
            }
        }
        else -> null
    }
}

@Serializable
data class RemoteAppConfig(
    @SerialName("maintenance_on") val maintenanceOn: Boolean = false,
    @SerialName("maintenance_message") val maintenanceMessage: String = "",
    @SerialName("min_version_code") val minVersionCode: Int = 0,
    @SerialName("latest_version_code") val latestVersionCode: Int = 0,
    @SerialName("latest_version_name") val latestVersionName: String = "",
    @SerialName("changelog") val changelog: String = "",
    @SerialName("download_url") val downloadUrl: String = "",
    @SerialName("share_url") val shareUrl: String = DEFAULT_SHARE_URL,
    @SerialName("share_message") val shareMessage: String = DEFAULT_SHARE_MESSAGE,
) {
    companion object {
        const val DEFAULT_SHARE_URL = "https://arpansahillakra.github.io/"
        const val DEFAULT_SHARE_MESSAGE = "Try ASL Beats, a free music app!"
        const val MAX_SHARE_MESSAGE_LENGTH = 200
    }
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class RemoteAdConfig(
    @SerialName("ads_enabled") val adsEnabled: Boolean = true,
    @SerialName("banner_on")
    @JsonNames("banner_enabled")
    val bannerOn: Boolean = true,
    @SerialName("native_on")
    @JsonNames("native_enabled")
    val nativeOn: Boolean = true,
    @SerialName("app_open_on")
    @JsonNames("app_open_enabled")
    val appOpenOn: Boolean = true,
    @SerialName("rewarded_on")
    @JsonNames("rewarded_enabled")
    val rewardedOn: Boolean = true,
    @SerialName("banner_unit_id") val bannerUnitId: String = "",
    @SerialName("native_unit_id") val nativeUnitId: String = "",
    @SerialName("app_open_unit_id") val appOpenUnitId: String = "",
    @SerialName("rewarded_unit_id") val rewardedUnitId: String = "",
    @SerialName("app_open_gap_minutes") val appOpenGapMinutes: Int = 0,
    @SerialName("native_every_n_items") val nativeEveryNItems: Int = 0,
    @SerialName("ad_source") val adSource: String = "admob",
)

@Immutable
@Serializable
data class RemoteCustomAd(
    @Serializable(with = FlexibleIdSerializer::class)
    @SerialName("id") val id: String,
    @SerialName("placement") val placement: String = Placement.BANNER,
    @SerialName("title") val title: String,
    @SerialName("body") val body: String? = null,
    @SerialName("image_url") val imageUrl: String? = null,
    @SerialName("link_url") val linkUrl: String? = null,
    @SerialName("button_text") val buttonText: String? = null,
    @SerialName("weight") val weight: Int = 1,
    @SerialName("active") val active: Boolean = true,
    @SerialName("starts_at") val startsAt: String? = null,
    @SerialName("ends_at") val endsAt: String? = null,
    @SerialName("impressions") val impressions: Long = 0L,
    @SerialName("clicks") val clicks: Long = 0L,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("media_type") val mediaType: String = MEDIA_TYPE_IMAGE,
    @SerialName("video_url") val videoUrl: String? = null,
    @SerialName("muted") val muted: Boolean = true,
    @SerialName("skip_after_seconds") val skipAfterSeconds: Int = DEFAULT_SKIP_AFTER_SECONDS,
    @SerialName("max_per_day") val maxPerDay: Int = 0,
) {
    val isVideoAd: Boolean
        get() = mediaType.equals(MEDIA_TYPE_VIDEO, ignoreCase = true) && !videoUrl.isNullOrBlank()

    val effectiveSkipAfterSeconds: Int
        get() = if (skipAfterSeconds > 0) skipAfterSeconds else DEFAULT_SKIP_AFTER_SECONDS

    object Placement {
        const val BANNER = "banner"
        const val NATIVE = "native"
        const val HOME_TOP = "home_top"
        const val SEARCH_TOP = "search_top"
        const val SEARCH_LIST = "search_list"
        const val LIBRARY = "library"
        const val PLAYER_BOTTOM = "player_bottom"
        const val INTERSTITIAL = "interstitial"
    }

    companion object {
        const val MEDIA_TYPE_IMAGE = "image"
        const val MEDIA_TYPE_VIDEO = "video"
        const val DEFAULT_SKIP_AFTER_SECONDS = 5
    }
}

@Serializable
data class RemoteFeatureFlag(
    @SerialName("key") val key: String = "",
    @SerialName("enabled") val enabled: Boolean = true,
    @SerialName("message") val message: String? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class RemoteHomeItem(
    @Serializable(with = FlexibleIdSerializer::class)
    @SerialName("id") val id: String = "",
    @SerialName("type") val type: String = "",
    @SerialName("title") val title: String = "",
    @SerialName("subtitle")
    @JsonNames("description", "body")
    val subtitle: String? = null,
    @SerialName("image_url")
    @JsonNames("image", "thumbnail_url", "cover_url")
    val imageUrl: String? = null,
    @SerialName("link_url")
    @JsonNames("url", "action_url")
    val linkUrl: String? = null,
    @Serializable(with = FlexibleStringListSerializer::class)
    @SerialName("songs") val songs: List<String> = emptyList(),
    @SerialName("sort_order")
    @JsonNames("order", "position")
    val sortOrder: Int = 0,
    @SerialName("starts_at") val startsAt: String? = null,
    @SerialName("ends_at") val endsAt: String? = null,
    @SerialName("active")
    @JsonNames("is_active", "enabled")
    val active: Boolean = true,
)

@Serializable
data class RemoteAnnouncement(
    @Serializable(with = FlexibleIdSerializer::class)
    @SerialName("id") val id: String = "",
    @SerialName("title") val title: String = "",
    @SerialName("message") val message: String = "",
    @SerialName("body") val body: String? = null,
    @SerialName("button_text") val buttonText: String? = null,
    @SerialName("button_url") val buttonUrl: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("ends_at") val endsAt: String? = null,
) {
    val displayMessage: String
        get() = message.ifBlank { body.orEmpty() }
}

@Serializable
data class RemoteDirectMessage(
    @Serializable(with = FlexibleIdSerializer::class)
    @SerialName("id") val id: String = "",
    @SerialName("kind") val kind: String = "notice",
    @SerialName("title") val title: String = "",
    @SerialName("body") val body: String = "",
) {
    val isWarning: Boolean
        get() = kind.equals("warning", ignoreCase = true)
}

@Serializable
data class HeartbeatReply(
    @SerialName("banned") val banned: Boolean = false,
    @SerialName("ban_reason") val banReason: String? = null,
    @SerialName("banned_until") val bannedUntil: String? = null,
    @SerialName("vip") val vip: Boolean = false,
    @SerialName("messages") val messages: List<RemoteDirectMessage> = emptyList(),
    @SerialName("config_version") val configVersion: Long = 0,
)

/**
 * Persisted user status from the latest successful `heartbeat` reply.
 * Works offline: a saved ban stays active until [bannedUntil] passes or the server replies `banned=false`.
 */
@Serializable
data class RemoteUserState(
    val banned: Boolean = false,
    val banReason: String? = null,
    val bannedUntil: String? = null,
    val vip: Boolean = false,
) {
    fun isCurrentlyBanned(now: Instant = Instant.now()): Boolean {
        if (!banned) return false
        val until = bannedUntil?.trim().orEmpty()
        if (until.isEmpty()) return true
        return !isTimestampPassed(until, now)
    }

    fun formattedBannedUntil(): String? {
        val raw = bannedUntil?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val instant = parseIsoInstantOrNull(raw) ?: return raw
        return runCatching {
            DateTimeFormatter
                .ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                .withLocale(Locale.getDefault())
                .withZone(ZoneId.systemDefault())
                .format(instant)
        }.getOrDefault(raw)
    }
}

@Serializable
data class RemoteUsageCounters(
    val plays: Int = 0,
    val downloads: Int = 0,
    val aiDj: Int = 0,
    val humSearch: Int = 0,
    val rewardedAds: Int = 0,
)

@Serializable
data class RemoteConfigSnapshot(
    val appConfig: RemoteAppConfig = RemoteAppConfig(),
    val adConfig: RemoteAdConfig = RemoteAdConfig(),
    val featureFlags: List<RemoteFeatureFlag> = emptyList(),
    val homeItems: List<RemoteHomeItem> = emptyList(),
    val announcements: List<RemoteAnnouncement> = emptyList(),
    val customAds: List<RemoteCustomAd> = emptyList(),
    val fetchedAtEpochMs: Long = 0L,
) {
    fun isFreshWithin24Hours(nowMs: Long = System.currentTimeMillis()): Boolean =
        fetchedAtEpochMs > 0L && (nowMs - fetchedAtEpochMs) in 0L..FRESHNESS_WINDOW_MS

    fun shouldShowMaintenance(nowMs: Long = System.currentTimeMillis()): Boolean =
        isFreshWithin24Hours(nowMs) && appConfig.maintenanceOn

    fun shouldForceUpdate(
        currentVersionCode: Int = BuildConfig.VERSION_CODE,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean =
        isFreshWithin24Hours(nowMs) &&
            !appConfig.maintenanceOn &&
            appConfig.minVersionCode > 0 &&
            currentVersionCode < appConfig.minVersionCode

    fun shouldShowOptionalUpdate(
        dismissedVersionCode: Int,
        currentVersionCode: Int = BuildConfig.VERSION_CODE,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean =
        !shouldShowMaintenance(nowMs) &&
            !shouldForceUpdate(currentVersionCode, nowMs) &&
            appConfig.latestVersionCode > currentVersionCode &&
            appConfig.latestVersionCode > dismissedVersionCode &&
            safeExternalUriOrNull(appConfig.downloadUrl) != null

    fun flag(key: String): RemoteFeatureFlag? =
        featureFlags.firstOrNull { it.key.equals(key, ignoreCase = true) }

    /** Missing flag defaults to enabled. */
    fun isFeatureEnabled(key: String): Boolean = flag(key)?.enabled ?: true

    fun featureDisabledMessage(key: String): String =
        flag(key)?.message?.trim()?.takeIf { it.isNotEmpty() }
            ?: "This feature is temporarily unavailable."

    fun activeHomeItems(nowInstant: Instant = Instant.now()): List<RemoteHomeItem> =
        homeItems
            .filter {
                it.active &&
                    !isTimestampInFuture(it.startsAt, nowInstant) &&
                    !isTimestampPassed(it.endsAt, nowInstant)
            }
            .sortedBy { it.sortOrder }

    fun activeSongsOfDay(nowInstant: Instant = Instant.now()): List<RemoteHomeItem> =
        activeHomeItems(nowInstant).filter { it.type.trim().equals("song_of_day", ignoreCase = true) }

    fun activeSongOfDay(nowInstant: Instant = Instant.now()): RemoteHomeItem? =
        activeSongsOfDay(nowInstant).firstOrNull()

    fun activePlaylists(nowInstant: Instant = Instant.now()): List<RemoteHomeItem> =
        activeHomeItems(nowInstant).filter { it.type.trim().equals("playlist", ignoreCase = true) }

    /**
     * Includes explicit `banner` items plus any unrecognized/generic active home item types
     * (so newly added Admin panel card types are never silently dropped).
     */
    fun activeBanners(nowInstant: Instant = Instant.now()): List<RemoteHomeItem> =
        activeHomeItems(nowInstant).filter { item ->
            val normalizedType = item.type.trim()
            !normalizedType.equals("playlist", ignoreCase = true) &&
                !normalizedType.equals("song_of_day", ignoreCase = true)
        }

    fun nextUnseenAnnouncement(
        seenIds: Set<String>,
        nowInstant: Instant = Instant.now(),
    ): RemoteAnnouncement? =
        announcements.firstOrNull { ann ->
            ann.id.isNotBlank() &&
                ann.id !in seenIds &&
                !isTimestampPassed(ann.endsAt, nowInstant) &&
                (ann.title.isNotBlank() || ann.displayMessage.isNotBlank())
        }

    fun customAdsFor(
        placement: String,
        now: Instant = Instant.now(),
    ): List<RemoteCustomAd> =
        customAds.filter { ad ->
            ad.id.isNotBlank() &&
                ad.active &&
                ad.placement.equals(placement, ignoreCase = true) &&
                !isTimestampInFuture(ad.startsAt, now) &&
                !isTimestampPassed(ad.endsAt, now)
        }

    fun customAdsFor(
        placement: String,
        dailyCounts: Map<String, Int>,
        now: Instant = Instant.now(),
    ): List<RemoteCustomAd> =
        customAdsFor(placement, now).filter { ad ->
            ad.maxPerDay <= 0 || (dailyCounts[ad.id] ?: 0) < ad.maxPerDay
        }

    fun pickWeighted(list: List<RemoteCustomAd>): RemoteCustomAd? {
        if (list.isEmpty()) return null
        if (list.size == 1) return list.first()
        val totalWeight = list.sumOf { it.weight.coerceIn(1, 100) }
        if (totalWeight <= 0) return list.random()
        var roll = kotlin.random.Random.nextInt(totalWeight)
        for (ad in list) {
            roll -= ad.weight.coerceIn(1, 100)
            if (roll < 0) return ad
        }
        return list.last()
    }

    companion object {
        const val FRESHNESS_WINDOW_MS = 24L * 60L * 60L * 1000L
        const val FLAG_AI_DJ = "ai_dj"
        const val FLAG_CROSSFADE = "crossfade"
        const val FLAG_VISUALIZER = "visualizer"
        const val FLAG_HUM_SEARCH = "hum_search"
    }
}

enum class FeedbackType(val rpcValue: String, val label: String) {
    BUG("bug", "Bug"),
    SONG_REQUEST("song_request", "Song request"),
    IDEA("idea", "Idea"),
}

sealed interface FeedbackResult {
    data object Sent : FeedbackResult
    data object DailyLimitReached : FeedbackResult
    data class Error(val message: String) : FeedbackResult
}

/**
 * Resolves effective AdMob switches, unit IDs, VIP bypass, and pacing from [RemoteAdConfig].
 * - If [isVip] is true, NO ads are ever loaded or shown and rewarded-ad features unlock directly.
 * - Debug builds ALWAYS use Google's official test ad unit IDs.
 */
object RemoteAdPolicy {
    const val TEST_BANNER_UNIT_ID = "ca-app-pub-3940256099942544/6300978111"
    const val TEST_NATIVE_UNIT_ID = "ca-app-pub-3940256099942544/2247696110"
    const val TEST_APP_OPEN_UNIT_ID = "ca-app-pub-3940256099942544/9257395921"
    const val TEST_REWARDED_UNIT_ID = "ca-app-pub-3940256099942544/5224354917"

    fun isBannerEnabled(config: RemoteAdConfig, isVip: Boolean = false): Boolean =
        !isVip && config.adsEnabled && config.bannerOn

    fun isNativeEnabled(config: RemoteAdConfig, isVip: Boolean = false): Boolean =
        !isVip && config.adsEnabled && config.nativeOn

    fun isAppOpenEnabled(config: RemoteAdConfig, isVip: Boolean = false): Boolean =
        !isVip && config.adsEnabled && config.appOpenOn

    fun isRewardedEnabled(config: RemoteAdConfig, isVip: Boolean = false): Boolean =
        !isVip && config.adsEnabled && config.rewardedOn

    /**
     * Returns true when anything normally gated behind a rewarded ad should unlock immediately
     * (either because the user is VIP or because rewarded ads/all ads are turned off remotely).
     */
    fun isRewardedUnlockDirect(config: RemoteAdConfig, isVip: Boolean): Boolean =
        isVip || !config.adsEnabled || !config.rewardedOn

    fun resolveBannerUnitId(config: RemoteAdConfig, builtInUnitId: String): String =
        if (BuildConfig.DEBUG) TEST_BANNER_UNIT_ID
        else config.bannerUnitId.trim().ifBlank { builtInUnitId }

    fun resolveNativeUnitId(config: RemoteAdConfig, builtInUnitId: String): String =
        if (BuildConfig.DEBUG) TEST_NATIVE_UNIT_ID
        else config.nativeUnitId.trim().ifBlank { builtInUnitId }

    fun resolveAppOpenUnitId(config: RemoteAdConfig, builtInUnitId: String): String =
        if (BuildConfig.DEBUG) TEST_APP_OPEN_UNIT_ID
        else config.appOpenUnitId.trim().ifBlank { builtInUnitId }

    fun resolveRewardedUnitId(config: RemoteAdConfig, builtInUnitId: String): String =
        if (BuildConfig.DEBUG) TEST_REWARDED_UNIT_ID
        else config.rewardedUnitId.trim().ifBlank { builtInUnitId }

    fun effectiveAppOpenGapMinutes(config: RemoteAdConfig, defaultMinutes: Int): Int =
        if (config.appOpenGapMinutes > 0) config.appOpenGapMinutes else defaultMinutes

    fun effectiveNativeEveryNItems(config: RemoteAdConfig, defaultItems: Int): Int =
        if (config.nativeEveryNItems > 0) config.nativeEveryNItems else defaultItems
}

/**
 * Safely validates external links from remote config to permit only http/https URLs.
 */
fun safeExternalUriOrNull(rawUrl: String?): Uri? {
    val trimmed = rawUrl?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    val uri = runCatching { Uri.parse(trimmed) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase()
    if (scheme != "https" && scheme != "http") return null
    if (uri.host.isNullOrBlank()) return null
    return uri
}

/**
 * Validates that [rawUrl] is a well-formed https URL with a non-empty host.
 */
fun safeHttpsUrlOrNull(rawUrl: String?): String? {
    val trimmed = rawUrl?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    val uri = runCatching { Uri.parse(trimmed) }.getOrNull() ?: return null
    if (!uri.scheme.equals("https", ignoreCase = true)) return null
    if (uri.host.isNullOrBlank()) return null
    return trimmed
}

fun parseIsoInstantOrNull(raw: String?): Instant? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    val normalized = normalizeIsoTimestamp(trimmed)
    return runCatching { OffsetDateTime.parse(normalized).toInstant() }.getOrNull()
        ?: runCatching { Instant.parse(normalized) }.getOrNull()
        ?: runCatching { LocalDateTime.parse(normalized).atZone(ZoneId.systemDefault()).toInstant() }.getOrNull()
        ?: runCatching { LocalDate.parse(normalized).atTime(23, 59, 59).atZone(ZoneId.systemDefault()).toInstant() }.getOrNull()
}

private fun normalizeIsoTimestamp(raw: String): String {
    var result = if (raw.length > 10 && raw[10] == ' ') {
        raw.substring(0, 10) + "T" + raw.substring(11)
    } else {
        raw
    }
    // Normalize short Postgres timezone offsets: +00 -> +00:00, +0530 -> +05:30
    val shortHourOffset = Regex("([+-]\\d{2})$")
    val compactOffset = Regex("([+-]\\d{2})(\\d{2})$")
    result = when {
        shortHourOffset.containsMatchIn(result) ->
            result.replace(shortHourOffset, "$1:00")
        compactOffset.containsMatchIn(result) ->
            result.replace(compactOffset, "$1:$2")
        else -> result
    }
    return result
}

fun isTimestampPassed(raw: String?, now: Instant = Instant.now()): Boolean {
    val instant = parseIsoInstantOrNull(raw) ?: return false
    return instant.isBefore(now)
}

fun isTimestampInFuture(raw: String?, now: Instant = Instant.now()): Boolean {
    val instant = parseIsoInstantOrNull(raw) ?: return false
    return instant.isAfter(now)
}
