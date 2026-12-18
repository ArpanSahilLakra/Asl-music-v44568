// CanvasArtworkUtils.kt

package com.mochyy.mochymusic.ui.player

import com.mochyy.mochymusic.canvas.CanvasArtwork

object CanvasArtworkPlaybackCache {
    private const val defaultMaxSize = 256

    private data class CachedCanvasEntry(
        val artwork: CanvasArtwork,
        val normalizedTitleKey: String,
        val normalizedArtistKey: String,
    )

    private val map = LinkedHashMap<String, CachedCanvasEntry>(defaultMaxSize, 0.75f, true)
    @Volatile private var maxSize = defaultMaxSize

    @Synchronized
    fun get(
        mediaId: String,
        expectedTitle: String? = null,
        expectedArtist: String? = null,
    ): CanvasArtwork? {
        if (maxSize <= 0) return null
        val entry = map[mediaId] ?: return null
        val wantedTitle = expectedTitle?.takeIf { it.isNotBlank() }?.let(::normalizeCanvasSongTitle)?.lowercase()
        val wantedArtist = expectedArtist?.takeIf { it.isNotBlank() }?.let(::normalizeCanvasArtistName)?.lowercase()
        if (wantedTitle != null && entry.normalizedTitleKey.isNotEmpty() && entry.normalizedTitleKey != wantedTitle) {
            map.remove(mediaId)
            return null
        }
        if (wantedArtist != null && entry.normalizedArtistKey.isNotEmpty() && entry.normalizedArtistKey != wantedArtist) {
            map.remove(mediaId)
            return null
        }
        return entry.artwork
    }

    @Synchronized
    fun put(
        mediaId: String,
        artwork: CanvasArtwork,
        expectedTitle: String? = null,
        expectedArtist: String? = null,
    ) {
        val limit = maxSize
        if (limit <= 0) return
        if (mediaId.isBlank()) return
        val titleKey = expectedTitle?.takeIf { it.isNotBlank() }?.let(::normalizeCanvasSongTitle)?.lowercase().orEmpty()
        val artistKey = expectedArtist?.takeIf { it.isNotBlank() }?.let(::normalizeCanvasArtistName)?.lowercase().orEmpty()
        map[mediaId] = CachedCanvasEntry(artwork, titleKey, artistKey)
        while (map.size > limit) {
            val it = map.entries.iterator()
            if (it.hasNext()) {
                it.next()
                it.remove()
            }
        }
    }

    @Synchronized
    fun invalidate(mediaId: String) {
        map.remove(mediaId)
    }

    @Synchronized
    fun clear() {
        map.clear()
    }

    @Synchronized
    fun setMaxSize(value: Int) {
        maxSize = value.coerceAtLeast(0)
        if (maxSize == 0) {
            map.clear()
            return
        }
        while (map.size > maxSize) {
            val it = map.entries.iterator()
            if (it.hasNext()) {
                it.next()
                it.remove()
            } else {
                break
            }
        }
    }
}

internal fun normalizeCanvasSongTitle(raw: String): String {
    val stripped =
        raw
            .replace(Regex("\\s*\\[[^]]*]"), "")
            .replace(
                Regex(
                    "\\s*\\((?:feat\\.?|ft\\.?|featuring|with)\\b[^)]*\\)",
                    RegexOption.IGNORE_CASE,
                ),
                "",
            )
            .replace(
                Regex(
                    "\\s*\\((?:official\\s*)?(?:music\\s*)?(?:video|mv|lyrics?|audio|visualizer|live|remaster(?:ed)?|version|edit|mix|remix)[^)]*\\)",
                    RegexOption.IGNORE_CASE,
                ),
                "",
            )
            .replace(
                Regex(
                    "\\s*-\\s*(?:official\\s*)?(?:music\\s*)?(?:video|mv|lyrics?|audio|visualizer|live|remaster(?:ed)?|version|edit|mix|remix)\\b.*$",
                    RegexOption.IGNORE_CASE,
                ),
                "",
            )
            .replace(Regex("\\s+"), " ")
            .trim()

    return stripped
        .trim('-')
        .replace(Regex("\\s+"), " ")
        .trim()
}

internal fun normalizeCanvasArtistName(raw: String): String {
    val first =
        raw
            .split(
                Regex(
                    "(?:\\s*,\\s*|\\s*&\\s*|\\s+×\\s+|\\s+x\\s+|\\bfeat\\.?\\b|\\bft\\.?\\b|\\bfeaturing\\b|\\bwith\\b)",
                    RegexOption.IGNORE_CASE,
                ),
                limit = 2,
            ).firstOrNull().orEmpty()

    return first.replace(Regex("\\s+"), " ").trim()
}
