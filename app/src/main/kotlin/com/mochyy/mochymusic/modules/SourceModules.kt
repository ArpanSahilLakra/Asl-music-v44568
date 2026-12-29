// where songs play and download from: the provider order and the download order over youtube and the modules that add audio, and the walk down each

package com.mochyy.mochymusic.modules

import android.content.Context
import androidx.core.content.edit
import com.mochyy.mochymusic.module.AccountState
import com.mochyy.mochymusic.module.ModuleFeature
import com.mochyy.mochymusic.module.ResolveResult
import com.mochyy.mochymusic.module.SourceModule
import com.mochyy.mochymusic.module.SourceStream
import com.mochyy.mochymusic.module.StreamFormat
import com.mochyy.mochymusic.module.TrackQuery
import com.mochyy.mochymusic.module.applemusic.AppleMusicModule
import com.mochyy.mochymusic.module.jiosaavn.JioSaavnModule
import com.mochyy.mochymusic.module.monochrome.MonochromeModule
import com.mochyy.mochymusic.utils.DataSaver
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SourceModules @Inject constructor(
    @ApplicationContext private val context: Context,
    private val registry: ModuleRegistry,
) {
    private val prefs = context.getSharedPreferences("source_modules", Context.MODE_PRIVATE)

    // where modules look songs up, apart from whoever asked, so a call that won't stop never keeps a song waiting
    private val resolveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // ---- provider order -----------------------------------------------------------------------
    //
    // The order songs are looked for in: the modules and YouTube Music. Each song plays from the
    // first switched-on provider that has it. YouTube is on unless the user turns it off, and then
    // a song none of the modules have is skipped rather than quietly played from YouTube.

    private val _order = MutableStateFlow(readOrder())

    val order: StateFlow<List<String>> = _order.asStateFlow()

    private fun readOrder(): List<String> {
        var saved = prefs.getString("provider_order", null)?.split(',')?.filter { it.isNotBlank() }.orEmpty()
        if (!prefs.getBoolean(OrderMigrationV1Key, false)) {
            val extras = saved.filter { it !in KnownOrder }
            saved = KnownOrder + extras
            prefs.edit {
                putString("provider_order", saved.joinToString(","))
                putBoolean("order_monochrome_first", true)
                putBoolean("order_jiosaavn_fallback", true)
                putBoolean(OrderMigrationV1Key, true)
            }
            android.util.Log.i(Tag, "Migrated provider_order to new default: ${saved.joinToString(" -> ")}")
            return saved
        }
        return (saved + KnownOrder).distinct()
    }

    fun setOrder(ids: List<String>) {
        val full = (ids + _order.value).distinct()
        prefs.edit { putString("provider_order", full.joinToString(",")) }
        _order.value = full
    }

    /** a new order for the providers a page shows; the ones it hides (modules switched off) keep their places */
    fun setVisibleOrder(visible: List<String>) = setOrder(reorderVisible(_order.value, visible))

    // downloads walk their own order, started as a copy of the playback one, since a kept file may want another source than what plays
    private val _downloadOrder = MutableStateFlow(readDownloadOrder())

    val downloadOrder: StateFlow<List<String>> = _downloadOrder.asStateFlow()

    private fun readDownloadOrder(): List<String> {
        val saved = prefs.getString("download_order", null)?.split(',')?.filter { it.isNotBlank() }
        if (!prefs.getBoolean(DownloadOrderMigrationV1Key, false)) {
            val extras = saved.orEmpty().filter { it !in KnownOrder }
            val migrated = KnownOrder + extras
            prefs.edit {
                putString("download_order", migrated.joinToString(","))
                putBoolean(DownloadOrderMigrationV1Key, true)
            }
            android.util.Log.i(Tag, "Migrated download_order to new default: ${migrated.joinToString(" -> ")}")
            return migrated
        }
        if (saved != null) return (saved + KnownOrder).distinct()
        val copy = _order.value
        prefs.edit { putString("download_order", copy.joinToString(",")) }
        return copy
    }

    fun setDownloadOrder(ids: List<String>) {
        val full = (ids + _downloadOrder.value).distinct()
        prefs.edit { putString("download_order", full.joinToString(",")) }
        _downloadOrder.value = full
    }

    fun setVisibleDownloadOrder(visible: List<String>) = setDownloadOrder(reorderVisible(_downloadOrder.value, visible))

    private fun reorderVisible(current: List<String>, visible: List<String>): List<String> {
        val shown = visible.toSet()
        val reordered = ArrayDeque(visible)
        return current.map { if (it in shown && reordered.isNotEmpty()) reordered.removeFirst() else it } + reordered
    }

    @Volatile
    internal var moduleTimeoutMs: Long = DefaultModuleTimeoutMs

    /** whether [id] can play anything now: YouTube while it's on; signed-in modules require SignedIn, no-account modules remain usable while enabled */
    fun isUsable(id: String): Boolean {
        if (!isEnabled(id)) return false
        if (id == YouTubeId) return true
        val mod = module(id) ?: return false
        val state = mod.accountState()
        return if (mod.signIn != null) {
            state is AccountState.SignedIn
        } else {
            state !is AccountState.SignedOut
        }
    }

    /** whether [id] can give a download: youtube always, since downloads have always fallen back to it, a module when on and signed in */
    fun isUsableForDownload(id: String): Boolean = id == YouTubeId || isUsable(id)

    fun nameOf(id: String): String = if (id == YouTubeId) "YouTube Music" else module(id)?.info?.name ?: id

    /** where a song plays from */
    sealed interface Route {
        data class Module(val module: SourceModule, val stream: SourceStream) : Route
        /** hand it to YouTube, by its video id */
        data object YouTube : Route
        /** every provider in [skip] or without it */
        data class Exhausted(
            val triedModuleIds: List<String> = emptyList(),
            val triedModuleNames: List<String> = emptyList(),
        ) : Route
    }

    /**
     * Walks the provider order for [track], passing over the providers in [skip] (the ones that
     * already failed on this song). YouTube in the order means "play it from YouTube now".
     * [onUndecodable] hears of each stream passed over because this phone has no decoder for it.
     */
    suspend fun route(
        track: TrackQuery?,
        skip: Set<String>,
        onUndecodable: (id: String, stream: SourceStream) -> Unit = { _, _ -> },
    ): Route = walk(effectiveOrder(_order.value, skip), track, skip, ::isUsable, ::playbackPicks) { id, stream ->
        // a stream this phone has no decoder for would play in silence: the next provider has it
        DeviceDecoders.canPlay(stream).also { playable ->
            if (!playable) {
                android.util.Log.i(Tag, "$id: ${track?.title}: this phone can't decode ${stream.codec} at ${stream.sampleRateHz} Hz, passing over")
                onUndecodable(id, stream)
            }
        }
    }

    /** the download order's walk: the first provider that gives one whole file this phone can play, else youtube */
    suspend fun downloadRoute(track: TrackQuery?, skip: Set<String>): Route =
        walk(_downloadOrder.value, track, skip, ::isUsableForDownload, { id, _ -> picks(id) }) { id, stream ->
            // a download is saved as one file, so a stream in pieces or one only a cdm can open can't be kept
            (stream.format == StreamFormat.Progressive && stream.drm == null && DeviceDecoders.canPlay(stream)).also { savable ->
                if (!savable) android.util.Log.i(Tag, "$id: ${track?.title}: can't download a ${stream.format} ${stream.codec} stream, passing over")
            }
        }

    private fun effectiveOrder(baseOrder: List<String>, skip: Set<String>): List<String> {
        if (registry.entries.value.isEmpty()) {
            registry.refresh()
        }
        val screenAudioOrder = registry.entries.value
            .filter { it.adds(ModuleFeature.AudioSource) }
            .map { it.id }
        return if (YouTubeId in skip && screenAudioOrder.isNotEmpty()) {
            (screenAudioOrder + baseOrder + KnownOrder).distinct()
        } else {
            (baseOrder + KnownOrder).distinct()
        }
    }

    private suspend fun walk(
        order: List<String>,
        track: TrackQuery?,
        skip: Set<String>,
        usable: (String) -> Boolean,
        picksFor: (id: String, module: SourceModule) -> Map<String, String>,
        accept: (id: String, stream: SourceStream) -> Boolean,
    ): Route = withContext(Dispatchers.IO) {
        val label = track?.title ?: "<no-title>"
        val asked = mutableListOf<String>()
        for (id in order) {
            if (id in skip) {
                android.util.Log.d(Tag, "skip[$label]: $id (already failed/skipped)")
                continue
            }
            if (!usable(id)) {
                android.util.Log.d(Tag, "skip[$label]: $id (disabled or not signed in)")
                continue
            }
            asked += id
            if (id == YouTubeId) break
        }
        android.util.Log.i(Tag, "route[$label]: order=${order.joinToString(" -> ")} active=${asked.joinToString(" -> ")}")
        val triedIds = mutableListOf<String>()
        val triedNames = mutableListOf<String>()
        val timeoutMs = moduleTimeoutMs.coerceAtLeast(1L)

        for (id in asked) {
            if (id == YouTubeId) {
                android.util.Log.i(Tag, "try[$label]: youtube selected (handed off to YouTube player)")
                return@withContext Route.YouTube
            }
            val module = module(id) ?: run {
                android.util.Log.w(Tag, "skip[$label]: $id has no audio module instance")
                continue
            }
            triedIds += id
            triedNames += module.info.name
            if (track == null) continue

            val startMs = System.currentTimeMillis()
            var failureMessage: String? = null
            val answer = resolveScope.async {
                runCatching { module.resolve(track, picksFor(id, module)) }
                    .onFailure {
                        if (it !is CancellationException) {
                            failureMessage = it.message ?: it::class.java.simpleName
                            android.util.Log.w(Tag, "try[$label]: $id exception: $failureMessage", it)
                        }
                    }
                    .getOrNull()
            }
            val result = try {
                withTimeoutOrNull(timeoutMs) { answer.await() }
            } finally {
                if (answer.isActive) answer.cancel()
            }
            val elapsedMs = System.currentTimeMillis() - startMs
            if (result == null) {
                val reason = failureMessage ?: "timeout after ${timeoutMs}ms"
                android.util.Log.i(Tag, "fail[$label]: $id failed ($reason) in ${elapsedMs}ms, moving to next provider")
                continue
            }
            when (result) {
                is ResolveResult.Found -> {
                    if (!accept(id, result.stream)) {
                        android.util.Log.i(Tag, "fail[$label]: $id rejected (${result.stream.format} ${result.stream.codec}) in ${elapsedMs}ms, moving to next provider")
                        continue
                    }
                    android.util.Log.i(Tag, "ok[$label]: $id -> ${result.stream.matched.title} (${result.stream.qualityLabel}) in ${elapsedMs}ms")
                    return@withContext Route.Module(module, result.stream)
                }
                is ResolveResult.NotFound -> android.util.Log.i(Tag, "fail[$label]: $id not_found (${result.reason}) in ${elapsedMs}ms, moving to next provider")
                is ResolveResult.Unavailable -> android.util.Log.i(Tag, "fail[$label]: $id unavailable (${result.reason}) in ${elapsedMs}ms, moving to next provider")
            }
        }
        android.util.Log.w(Tag, "exhausted[$label]: all eligible providers failed; tried=${triedNames.joinToString(", ")}")
        Route.Exhausted(
            triedModuleIds = triedIds.toList(),
            triedModuleNames = triedNames.toList(),
        )
    }

    /** every module, whatever it adds; playback only looks at the ones that add audio */
    val entries: StateFlow<List<ModuleEntry>> = registry.entries

    /** a module songs can play from; null for youtube and for modules that only add lyrics or a look */
    fun module(id: String): SourceModule? =
        (registry.module(id) as? SourceModule)?.takeIf { ModuleFeature.AudioSource in it.adds }

    fun isEnabled(id: String): Boolean = registry.isEnabled(id)

    private val _youTubeEnabled = MutableStateFlow(isEnabled(YouTubeId))

    /** youtube music isn't a module, so it has no entry: the settings watch its switch here */
    val youTubeEnabled: StateFlow<Boolean> = _youTubeEnabled.asStateFlow()

    fun setEnabled(id: String, enabled: Boolean) {
        registry.setEnabled(id, enabled)
        if (id == YouTubeId) _youTubeEnabled.value = enabled
        refresh()
    }

    fun picks(id: String): Map<String, String> = registry.picks(id)

    /**
     * the picks a song plays with: with data saver on, a module's stream quality steps down to its
     * "high" option (or one below its best when it has none), and a lighter pick stays as it is
     */
    fun playbackPicks(id: String, module: SourceModule): Map<String, String> {
        val picks = picks(id)
        if (!DataSaver.isActive(context)) return picks
        val quality = module.choices.firstOrNull { it.id == QualityChoice }?.options ?: return picks
        val cap = quality.indexOfFirst { it.id == SaverOption }.takeIf { it >= 0 } ?: 1
        val picked = quality.indexOfFirst { it.id == picks[QualityChoice] }.takeIf { it >= 0 } ?: 0
        if (picked >= cap || cap >= quality.size) return picks
        return picks + (QualityChoice to quality[cap].id)
    }

    fun setPick(id: String, choiceId: String, optionId: String) = registry.setPick(id, choiceId, optionId)

    fun refresh() {
        registry.refresh()
        val installed = registry.all().filter { ModuleFeature.AudioSource in it.adds }.map { it.info.id }
        slotIn(installed, _order.value, ::setOrder)
        slotIn(installed, _downloadOrder.value, ::setDownloadOrder)
    }

    // slot newly installed modules in canonical order: JioSaavn ahead of YouTube, others after YouTube
    private fun slotIn(installed: List<String>, current: List<String>, save: (List<String>) -> Unit) {
        val missing = installed.filter { it !in current }
        if (missing.isEmpty()) return
        val beforeYouTube = missing.filter { it == JioSaavnModule.Id }
        val afterYouTube = missing.filter { it != JioSaavnModule.Id }
        val withBefore = if (beforeYouTube.isEmpty()) current else beforeYouTube + current
        val updated = if (afterYouTube.isEmpty()) withBefore else withBefore + afterYouTube
        save(updated)
    }

    companion object {
        private const val Tag = "SourceModules"
        private const val OrderMigrationV1Key = "order_jiosaavn_yt_apple_mono_v1"
        private const val DownloadOrderMigrationV1Key = "download_order_jiosaavn_yt_apple_mono_v1"
        // how long each enabled module may take to find a song before the next module is tried
        internal const val DefaultModuleTimeoutMs = 6_000L
        // the choice every module names its stream quality with, and the option data saver steps down to
        const val QualityChoice = "quality"
        private const val SaverOption = "high"
        /** youtube music in the provider order: not a module, and needs no account */
        const val YouTubeId = "youtube"
        internal val KnownOrder = listOf(JioSaavnModule.Id, YouTubeId, AppleMusicModule.Id, MonochromeModule.Id)
    }
}
