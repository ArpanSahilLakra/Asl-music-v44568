// App.kt

package com.mochyy.mochymusic

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import androidx.datastore.preferences.core.edit
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.svg.SvgDecoder
import coil3.request.CachePolicy
import coil3.request.allowHardware
import coil3.request.bitmapConfig
import coil3.request.crossfade
import com.music.innertube.YouTube
import com.music.innertube.models.IpVersion
import com.music.innertube.models.YouTubeLocale
import com.music.kugou.KuGou
import com.mochyy.mochymusic.constants.*
import com.mochyy.mochymusic.di.ApplicationScope
import com.mochyy.mochymusic.i18n.AppLanguage
import com.mochyy.mochymusic.extensions.toEnum
import com.mochyy.mochymusic.utils.CrashHandler
import com.mochyy.mochymusic.utils.PreferencesCache
import com.mochyy.mochymusic.utils.cipher.CipherDeobfuscator
import com.mochyy.mochymusic.utils.dataStore
import com.mochyy.mochymusic.utils.AppProxy
import com.mochyy.mochymusic.utils.BotDetectionMitigator
import com.mochyy.mochymusic.utils.reportException
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import com.mochyy.mochymusic.link.isTelevision

// how long after the launch intro the PoToken WebView may boot (Home's reveal runs ~1s)
private const val PoTokenAfterIntroMillis = 2_500L

@HiltAndroidApp
class App : Application(), SingletonImageLoader.Factory {

    @Inject
    @ApplicationScope
    lateinit var applicationScope: CoroutineScope

    @Inject
    lateinit var musicDatabase: com.mochyy.mochymusic.db.MusicDatabase

    // only built once a tv is paired, it pulls in the downloads
    @Inject
    lateinit var phoneLink: dagger.Lazy<com.mochyy.mochymusic.link.phone.PhoneLinkHost>

    @Inject
    lateinit var inactivityReengagementManager: com.mochyy.mochymusic.notifications.InactivityReengagementManager

    override fun onCreate() {
        // before super, because that's where hilt builds the database and the player caches
        com.mochyy.mochymusic.importer.transfer.TransferRestore.applyPending(this)
        com.mochyy.mochymusic.backup.BackupManager.applyPendingPostRestoreSanitize(this)
        super.onCreate()

        AppLanguage.initialize(this)
        CrashHandler.install(this)
        com.mochyy.mochymusic.remote.SanitizedCrashReporter.install(this)
        com.mochyy.mochymusic.core.device.LiteMode.initialize(this)
        com.mochyy.mochymusic.core.device.Realme15DeviceCapabilityManager.initialize(this)

        CipherDeobfuscator.initialize(this)

        if (BuildConfig.DEBUG || BuildConfig.BUILD_TYPE == "fast") {
            Timber.plant(Timber.DebugTree())
        }
        if (BuildConfig.DEBUG) {
            android.os.StrictMode.setThreadPolicy(
                android.os.StrictMode.ThreadPolicy.Builder()
                    .detectDiskReads()
                    .detectDiskWrites()
                    .detectNetwork()
                    .penaltyLog()
                    .build()
            )
            android.os.StrictMode.setVmPolicy(
                android.os.StrictMode.VmPolicy.Builder()
                    .detectLeakedClosableObjects()
                    .detectActivityLeaks()
                    .detectLeakedRegistrationObjects()
                    .penaltyLog()
                    .build()
            )
        }

        PreferencesCache.start(this, applicationScope)
        applicationScope.launch(Dispatchers.IO) {
            // Leftover cache folder cleanup, NotRecommended prefs load, and one-time duplicate launcher icon fix off the main thread.
            com.mochyy.mochymusic.playback.StoragePlaces.cleanUpLeftovers(this@App)
            com.mochyy.mochymusic.utils.NotRecommended.init(this@App)
            com.mochyy.mochymusic.utils.AppIcons.ensureSingleLauncherAliasOnce(this@App)
        }

        applicationScope.launch {
            initializeSettings()
            observeSettingsChanges()
        }

        // PoToken WebView pre-warming is intentionally skipped: YouTube audio extraction is
        // disabled in ASL Beats, avoiding a ~70MB Chromium WebView cold start on the main thread.

        // Defer non-critical startup work until after the first frame / launch intro completes
        // so cold start keeps CPU, disk I/O, SQLite locks, and network free for Home.
        applicationScope.launch(Dispatchers.IO) {
            com.mochyy.mochymusic.ui.launch.LaunchGate.awaitIntro()
            runCatching { com.mochyy.mochymusic.ai.AiRepository.ensureSignedIn() }
        }

        applicationScope.launch(Dispatchers.IO) {
            com.mochyy.mochymusic.ui.launch.LaunchGate.awaitIntro()
            try {
                musicDatabase.query { purgeTimestampArtists() }
            } catch (e: Exception) {
                reportException(e)
            }
        }

        applicationScope.launch(Dispatchers.IO) {
            // lyrics saved by older versions are cleared once, the first time 7.1.0 runs, so every
            // song fetches them fresh. only the lyrics table is touched (songs, playlists, the
            // library and the profile stay), and lyrics someone typed in or edited by hand are kept.
            com.mochyy.mochymusic.ui.launch.LaunchGate.awaitIntro()
            try {
                if ((dataStore.data.first()[LyricsCacheWipeKey] ?: 0) < LyricsCacheWipeGeneration) {
                    musicDatabase.clearFetchedLyrics(
                        keepProviders = listOf(
                            com.mochyy.mochymusic.viewmodels.LyricsMenuViewModel.USER_EDITED,
                            "Manual",
                        ),
                    )
                    dataStore.edit { it[LyricsCacheWipeKey] = LyricsCacheWipeGeneration }
                }
            } catch (e: Exception) {
                reportException(e)
            }
        }

        applicationScope.launch(Dispatchers.IO) {
            // a paired tv can reach this phone again as soon as mochy is up, after the intro has had the main thread
            if (isTelevision() || !com.mochyy.mochymusic.link.phone.PhoneLinkHost.hasPairedTvs(this@App)) return@launch
            com.mochyy.mochymusic.ui.launch.LaunchGate.awaitIntro()
            phoneLink.get().refresh()
            com.mochyy.mochymusic.link.phone.PhoneLinkService.start(this@App)
        }

        applicationScope.launch(Dispatchers.IO) {
            // Local songs whose cover file was cleared away get it back from the song's own file.
            // After the intro, so it doesn't share the disk with the first frames.
            com.mochyy.mochymusic.ui.launch.LaunchGate.awaitIntro()
            runCatching { com.mochyy.mochymusic.importer.LocalArtwork.repair(this@App, musicDatabase) }
                .onFailure { Timber.w(it, "Repairing local covers failed") }
        }

        applicationScope.launch(Dispatchers.IO) {
            // Initialize Google Mobile Ads SDK after the first frame so cold start stays snappy.
            com.mochyy.mochymusic.ui.launch.LaunchGate.awaitIntro()
            runCatching {
                com.google.android.gms.ads.MobileAds.initialize(this@App) {}
            }.onFailure { Timber.w(it, "Google Mobile Ads initialization skipped") }
        }

        applicationScope.launch(Dispatchers.IO) {
            com.mochyy.mochymusic.ui.launch.LaunchGate.awaitIntro()
            val remindersEnabled = runCatching {
                dataStore.data.first()[AiReengagementNotificationsKey] ?: true
            }.getOrDefault(true)
            inactivityReengagementManager.setEnabled(remindersEnabled)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        AppLanguage.refreshApplicationResources(this)
    }

    private suspend fun initializeSettings() {
        val settings = dataStore.data.first()
        val perfMode = settings[PerformanceModeKey].toEnum(
            defaultValue = com.mochyy.mochymusic.core.device.PerformanceMode.AUTO,
        )
        com.mochyy.mochymusic.core.device.LiteMode.setMode(perfMode)
        com.mochyy.mochymusic.ui.utils.AppMotion.liteMode = com.mochyy.mochymusic.core.device.LiteMode.isEnabled
        com.mochyy.mochymusic.core.device.Realme15DeviceCapabilityManager.refreshSnapshot(this)

        com.mochyy.mochymusic.utils.OfflineMode.set(settings[OfflineModeKey] ?: false)
        com.mochyy.mochymusic.utils.DataSaver.attach(this)
        val locale = AppLanguage.systemLocale(this)
        val languageTag = locale.language

        YouTube.locale = YouTubeLocale(
            gl = settings[ContentCountryKey]?.takeIf { it != SYSTEM_DEFAULT }
                ?: locale.country.takeIf { it in CountryCodeToName }
                ?: "US",
            hl = settings[ContentLanguageKey]?.takeIf { it != SYSTEM_DEFAULT }
                ?: locale.language.takeIf { it in LanguageCodeToName }
                ?: languageTag.takeIf { it in LanguageCodeToName }
                ?: "en"
        )

        if (languageTag == "zh-TW") {
            KuGou.useTraditionalChinese = true
        }

        // before anything asks youtube, so the first requests already go through the proxy
        AppProxy.apply(AppProxy.configFrom(settings))

        YouTube.useLoginForBrowse = settings[UseLoginForBrowse] ?: true
        YouTube.ipVersion = settings[IpVersionKey]?.toEnum(defaultValue = IpVersion.AUTO) ?: IpVersion.AUTO

        if (settings[LegacyChannelsCleanedKey] != true) {
            val nm = getSystemService(NotificationManager::class.java)
            nm?.deleteNotificationChannel("updates")
            dataStore.edit { it[LegacyChannelsCleanedKey] = true }
        }
    }

    private fun observeSettingsChanges() {
        applicationScope.launch(Dispatchers.IO) {
            dataStore.data
                .map { it[PerformanceModeKey].toEnum(defaultValue = com.mochyy.mochymusic.core.device.PerformanceMode.AUTO) }
                .distinctUntilChanged()
                .collect { mode ->
                    com.mochyy.mochymusic.core.device.LiteMode.setMode(mode)
                    com.mochyy.mochymusic.ui.utils.AppMotion.liteMode = com.mochyy.mochymusic.core.device.LiteMode.isEnabled
                    com.mochyy.mochymusic.core.device.Realme15DeviceCapabilityManager.refreshSnapshot(this@App)
                }
        }

        applicationScope.launch(Dispatchers.IO) {
            dataStore.data
                .map { it[OfflineModeKey] ?: false }
                .distinctUntilChanged()
                .collect { com.mochyy.mochymusic.utils.OfflineMode.set(it) }
        }

        applicationScope.launch(Dispatchers.IO) {
            dataStore.data
                .map { it[VisitorDataKey] }
                .distinctUntilChanged()
                .collect { visitorData ->
                    YouTube.visitorData = visitorData?.takeIf { it != "null" }
                        ?: YouTube.visitorData().getOrNull()?.also { newVisitorData ->
                            dataStore.edit { settings ->
                                settings[VisitorDataKey] = newVisitorData
                            }
                        }
                }
        }

        applicationScope.launch(Dispatchers.IO) {
            dataStore.data
                .map { it[DataSyncIdKey] }
                .distinctUntilChanged()
                .collect { dataSyncId ->
                    YouTube.dataSyncId = dataSyncId?.let {
                        it.takeIf { !it.contains("||") }
                            ?: it.takeIf { it.endsWith("||") }?.substringBefore("||")
                            ?: it.substringAfter("||")
                    }
                }
        }

        applicationScope.launch(Dispatchers.IO) {
            dataStore.data
                .map { it[InnerTubeCookieKey] }
                .distinctUntilChanged()
                .collect { cookie ->
                    try {
                        YouTube.cookie = cookie
                    } catch (e: Exception) {
                        Timber.e(e, "Could not parse cookie. Clearing existing cookie.")
                        forgetAccount(this@App)
                    }
                }
        }

        applicationScope.launch(Dispatchers.IO) {
            dataStore.data
                .map { it[ContentCountryKey] to it[ContentLanguageKey] }
                .distinctUntilChanged()
                .collect { (contentCountry, contentLanguage) ->
                    // UI language must not silently change content preferences.
                    val systemLocale = AppLanguage.systemLocale(this@App)
                    YouTube.locale = YouTubeLocale(
                        gl = contentCountry?.takeIf { it != SYSTEM_DEFAULT }
                            ?: systemLocale.country.takeIf { it in CountryCodeToName }
                            ?: "US",
                        hl = contentLanguage?.takeIf { it != SYSTEM_DEFAULT }
                            ?: systemLocale.toLanguageTag().takeIf { it in LanguageCodeToName }
                            ?: systemLocale.language.takeIf { it in LanguageCodeToName }
                            ?: "en"
                    )
                }
        }

        applicationScope.launch(Dispatchers.IO) {
            dataStore.data
                .map { AppProxy.configFrom(it) }
                .distinctUntilChanged()
                .collect { config ->
                    // a new way out gets a fresh guest session too, the old one may be what youtube flagged
                    if (AppProxy.apply(config) && YouTube.cookie == null) BotDetectionMitigator.rotateGuestSession()
                }
        }

        applicationScope.launch(Dispatchers.IO) {
            dataStore.data
                .map { it[IpVersionKey] }
                .distinctUntilChanged()
                .collect { ipVersion ->
                    YouTube.ipVersion = ipVersion?.toEnum(defaultValue = IpVersion.AUTO) ?: IpVersion.AUTO
                }
        }

        applicationScope.launch(Dispatchers.IO) {
            dataStore.data
                .map { it[AiReengagementNotificationsKey] ?: true }
                .distinctUntilChanged()
                .collect { enabled ->
                    inactivityReengagementManager.setEnabled(enabled)
                }
        }
    }

    // the screen went to the background or device RAM is under pressure: release cached bitmaps and palettes
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level == android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            com.mochyy.mochymusic.core.device.Realme15DeviceCapabilityManager.onAppVisibilityChanged(this, false)
            com.mochyy.mochymusic.ui.component.BlurEffectCache.clear()
            SingletonImageLoader.get(this).memoryCache?.let { cache ->
                if (com.mochyy.mochymusic.core.device.LiteMode.isEnabled) {
                    cache.clear()
                } else {
                    cache.trimToSize(cache.size / 4)
                }
            }
        } else if (
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE ||
            level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        ) {
            com.mochyy.mochymusic.core.device.Realme15DeviceCapabilityManager.onLowMemorySignal(this)
            com.mochyy.mochymusic.ui.player.LivingArtworkPaletteCache.trimOnLowMemory()
            com.mochyy.mochymusic.ui.player.CanvasArtworkPlaybackCache.clear()
            com.mochyy.mochymusic.ui.component.BlurEffectCache.clear()
            SingletonImageLoader.get(this).memoryCache?.clear()
        } else if (
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        ) {
            com.mochyy.mochymusic.core.device.Realme15DeviceCapabilityManager.onLowMemorySignal(this)
            com.mochyy.mochymusic.ui.player.LivingArtworkPaletteCache.trimOnLowMemory()
            com.mochyy.mochymusic.ui.component.BlurEffectCache.clear()
            SingletonImageLoader.get(this).memoryCache?.let { cache -> cache.trimToSize(cache.size / 3) }
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        com.mochyy.mochymusic.core.device.Realme15DeviceCapabilityManager.onLowMemorySignal(this)
        com.mochyy.mochymusic.ui.player.LivingArtworkPaletteCache.trimOnLowMemory()
        com.mochyy.mochymusic.ui.player.CanvasArtworkPlaybackCache.clear()
        com.mochyy.mochymusic.ui.component.BlurEffectCache.clear()
        SingletonImageLoader.get(this).memoryCache?.clear()
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        val liteMode = com.mochyy.mochymusic.core.device.LiteMode.isEnabled ||
            com.mochyy.mochymusic.core.device.isLowEndDevice(this)
        val cacheSize = PreferencesCache.current(dataStore)[MaxImageCacheSizeKey]
            ?: if (liteMode) 128 else 512
        val profilePercent = com.mochyy.mochymusic.core.device.Realme15DeviceCapabilityManager
            .renderingProfile.value.coilMemoryCachePercent
        val memoryCachePercent = if (liteMode) minOf(profilePercent, 0.15) else profilePercent
        return ImageLoader.Builder(this).apply {
            components {
                add(SvgDecoder.Factory())
            }
            // covers ease in quickly as they arrive; lite mode shortens fades and uses RGB_565 + inexact sizing
            crossfade(if (liteMode) 80 else 180)
            allowHardware(true)
            if (liteMode) {
                bitmapConfig(android.graphics.Bitmap.Config.RGB_565)
                precision(coil3.size.Precision.INEXACT)
            }
            memoryCachePolicy(CachePolicy.ENABLED)

            memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, memoryCachePercent)
                    .build()
            }
            if (cacheSize == 0) {
                diskCachePolicy(CachePolicy.DISABLED)
            } else {
                diskCachePolicy(CachePolicy.ENABLED)
                diskCache(
                    DiskCache.Builder()
                        .directory(cacheDir.resolve("coil"))
                        .maxSizeBytes(cacheSize * 1024 * 1024L)
                        .build()
                )
            }
        }.build()
    }

    companion object {
        suspend fun forgetAccount(context: Context) {
            Timber.d("forgetAccount: Starting logout process")

            Timber.d("forgetAccount: Clearing DataStore preferences")
            context.dataStore.edit { settings ->
                settings.remove(InnerTubeCookieKey)
                settings.remove(VisitorDataKey)
                settings.remove(DataSyncIdKey)
                settings.remove(AccountNameKey)
                settings.remove(AccountEmailKey)
                settings.remove(AccountChannelHandleKey)
            }
            Timber.d("forgetAccount: DataStore preferences cleared")

            Timber.d("forgetAccount: Clearing YouTube object auth state")
            Timber.d("forgetAccount: Before - cookie=${YouTube.cookie?.take(50)}, visitorData=${YouTube.visitorData?.take(20)}, dataSyncId=${YouTube.dataSyncId?.take(20)}")
            YouTube.cookie = null
            YouTube.visitorData = null
            YouTube.dataSyncId = null
            Timber.d("forgetAccount: After - cookie=${YouTube.cookie}, visitorData=${YouTube.visitorData}, dataSyncId=${YouTube.dataSyncId}")

            Timber.d("forgetAccount: Clearing WebView CookieManager")
            withContext(Dispatchers.Main) {
                android.webkit.CookieManager.getInstance().apply {
                    removeAllCookies { removed ->
                        Timber.d("forgetAccount: CookieManager.removeAllCookies callback: removed=$removed")
                    }
                    flush()
                }
            }
            Timber.d("forgetAccount: Logout process complete")
        }
    }
}
