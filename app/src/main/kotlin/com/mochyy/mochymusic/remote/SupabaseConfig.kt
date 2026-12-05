package com.mochyy.mochymusic.remote

import com.mochyy.mochymusic.BuildConfig

/**
 * Single configuration entry point for Supabase remote control.
 *
 * Only the public project URL and publishable key are ever used here.
 * NEVER add a secret key, service_role key, or admin credentials to the Android app.
 *
 * Values can be supplied via the AI Studio Secrets panel (`SUPABASE_URL`, `SUPABASE_PUBLISHABLE_KEY`),
 * or by replacing the placeholders below directly.
 */
object SupabaseConfig {
    private const val PLACEHOLDER_URL = "https://hqvoacamtndljfuumwkd.supabase.co"
    private const val PLACEHOLDER_PUBLISHABLE_KEY = "sb_publishable_FLU5Ip4KMTxV0EZfUznZcA_uJ-eTZi3"

    /**
     * Public privacy policy URL opened from the first-launch privacy dialog and Settings.
     * Update this constant to point to your hosted privacy policy page.
     */
    const val PRIVACY_POLICY_URL = "https://github.com/ArpanSahilLakra/Asl-music-v44568/blob/main/PRIVACY_POLICY.md"

    val SUPABASE_URL: String
        get() = BuildConfig.SUPABASE_URL
            .trim()
            .takeIf { it.isNotBlank() && it != "YOUR_SUPABASE_URL" }
            ?.trimEnd('/')
            ?: PLACEHOLDER_URL

    val SUPABASE_PUBLISHABLE_KEY: String
        get() = BuildConfig.SUPABASE_PUBLISHABLE_KEY
            .trim()
            .takeIf { it.isNotBlank() && !it.startsWith("YOUR_SUPABASE", ignoreCase = true) }
            ?: PLACEHOLDER_PUBLISHABLE_KEY

    val isConfigured: Boolean
        get() {
            val url = SUPABASE_URL
            val key = SUPABASE_PUBLISHABLE_KEY
            return url.startsWith("https://", ignoreCase = true) &&
                !url.contains("YOUR_PROJECT_ID", ignoreCase = true) &&
                !url.contains("YOUR_SUPABASE_URL", ignoreCase = true) &&
                key.isNotBlank() &&
                !key.startsWith("YOUR_SUPABASE", ignoreCase = true)
        }
}
