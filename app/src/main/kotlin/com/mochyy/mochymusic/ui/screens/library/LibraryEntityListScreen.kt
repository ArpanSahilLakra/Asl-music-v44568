// LibraryEntityListScreen.kt
//
// The generic A-Z list behind Songs, Artists, Playlists and each import source's songs. One
// implementation for all of them: the only real differences are the subtitle and what a tap does.

package com.mochyy.mochymusic.ui.screens.library

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mochyy.mochymusic.LocalPlayerAwareWindowInsets
import com.mochyy.mochymusic.LocalPlayerConnection
import com.mochyy.mochymusic.ui.component.GlassState
import com.mochyy.mochymusic.ui.screens.search.rememberCollapseProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A flattened row: either a section header or an item. */
private sealed interface IndexedRow<out T> {
    data class Header(val section: IndexSection) : IndexedRow<Nothing>
    data class Entry<T>(val item: T) : IndexedRow<T>
}

@Composable
fun <T> LibraryEntityListScreen(
    title: String,
    subtitle: String,
    searchPlaceholder: String,
    items: List<T>,
    idOf: (T) -> String,
    nameOf: (T) -> String,
    subtitleOf: (T) -> String?,
    thumbnailOf: (T) -> String?,
    onClick: (T) -> Unit,
    onLongClick: (T) -> Unit,
    modifier: Modifier = Modifier,
    pureBlack: Boolean = false,
    // the id of the playing song, for lists of songs: its row shows the playing indicator
    playingIdOf: ((T) -> String)? = null,
    // artists: round pictures
    roundThumbnails: Boolean = false,
    // playlists: the key their page grows out of the cover with, as from Home
    sharedElementKeyOf: ((T) -> String?)? = null,
    // wraps each entry's row, e.g. to let songs slide to the queue or the library
    rowWrapper: @Composable (item: T, row: @Composable () -> Unit) -> Unit = { _, row -> row() },
    // shown at the end of the header, where the Library home has its avatar
    trailing: (@Composable () -> Unit)? = null,
) {
    var query by remember { mutableStateOf(TextFieldValue()) }
    val listState = rememberLazyListState()
    val glassState = remember { GlassState() }
    val collapse = rememberCollapseProgress(listState)
    val scope = rememberCoroutineScope()
    val bottomInset = LocalPlayerAwareWindowInsets.current.asPaddingValues().calculateBottomPadding()

    val playerConnection = LocalPlayerConnection.current
    val idle = remember { MutableStateFlow<com.mochyy.mochymusic.models.MediaMetadata?>(null) }
    val metadataFlow = if (playingIdOf != null) playerConnection?.mediaMetadata ?: idle else idle
    val nowPlaying by metadataFlow.collectAsStateWithLifecycle()
    val isPlaying by (playerConnection?.isEffectivelyPlaying ?: remember { MutableStateFlow(false) }).collectAsStateWithLifecycle()

    // Sectioned here rather than trusting the caller: an index rail against an unsorted list is
    // meaningless, and every caller wants it in index order anyway. Large libraries sort off the main thread.
    val computed by produceState(
        initialValue = remember(items) {
            if (items.size <= 120) {
                val secs = indexSections(items, nameOf)
                Triple(
                    secs.map { it.first },
                    buildList<IndexedRow<T>> {
                        secs.forEach { (section, entries) ->
                            add(IndexedRow.Header(section))
                            entries.forEach { add(IndexedRow.Entry(it)) }
                        }
                    },
                    secs,
                )
            } else {
                Triple(emptyList(), emptyList(), emptyList())
            }
        },
        key1 = items,
        key2 = query.text,
    ) {
        val q = query.text.trim()
        val result = if (items.size <= 120) {
            val visible = if (q.isBlank()) items else items.filter {
                nameOf(it).contains(q, ignoreCase = true) || subtitleOf(it)?.contains(q, ignoreCase = true) == true
            }
            val secs = indexSections(visible, nameOf)
            val flatRows = buildList<IndexedRow<T>> {
                secs.forEach { (section, entries) ->
                    add(IndexedRow.Header(section))
                    entries.forEach { add(IndexedRow.Entry(it)) }
                }
            }
            Triple(secs.map { it.first }, flatRows, secs)
        } else {
            withContext(Dispatchers.Default) {
                val visible = if (q.isBlank()) items else items.filter {
                    nameOf(it).contains(q, ignoreCase = true) || subtitleOf(it)?.contains(q, ignoreCase = true) == true
                }
                val secs = indexSections(visible, nameOf)
                val flatRows = buildList<IndexedRow<T>> {
                    secs.forEach { (section, entries) ->
                        add(IndexedRow.Header(section))
                        entries.forEach { add(IndexedRow.Entry(it)) }
                    }
                }
                Triple(secs.map { it.first }, flatRows, secs)
            }
        }
        value = result
    }

    val sectionHeaders = computed.first
    val rows = computed.second

    val sectionIndex = remember(rows) {
        buildMap {
            rows.forEachIndexed { index, row ->
                // +1 for the leading rule item, so the rail scrolls to the right place.
                if (row is IndexedRow.Header) put(row.section.key, index + 1)
            }
        }
    }

    androidx.compose.foundation.layout.Box(modifier = modifier.fillMaxSize()) {
        LibraryScaffold(
            title = title,
            subtitle = subtitle,
            searchPlaceholder = searchPlaceholder,
            query = query,
            onQueryChange = { query = it },
            listState = listState,
            glassState = glassState,
            collapseProvider = { collapse.value },
            pureBlack = pureBlack,
            bottomInset = bottomInset,
            trailing = trailing,
        ) {
            item(key = "top_rule") {
                LibraryRule()
                Spacer(modifier = Modifier.height(8.dp))
            }

            if (rows.isEmpty()) {
                item(key = "empty") { LibraryEmptyState() }
                return@LibraryScaffold
            }

            itemsIndexed(
                items = rows,
                key = { _, row ->
                    when (row) {
                        is IndexedRow.Header -> "h_${row.section.key}"
                        is IndexedRow.Entry -> idOf(row.item)
                    }
                },
                contentType = { _, row -> if (row is IndexedRow.Header) "header" else "entry" },
            ) { _, row ->
                when (row) {
                    is IndexedRow.Header -> LibraryLetterHeader(row.section.label)
                    is IndexedRow.Entry -> rowWrapper(row.item) {
                        val active = playingIdOf != null && nowPlaying?.id == playingIdOf(row.item)
                        LibraryListRow(
                            title = nameOf(row.item),
                            subtitle = subtitleOf(row.item),
                            thumbnailUrl = thumbnailOf(row.item),
                            isActive = active,
                            isPlaying = active && isPlaying,
                            round = roundThumbnails,
                            sharedElementKey = sharedElementKeyOf?.invoke(row.item),
                            // only song lists say which song a row is
                            songId = playingIdOf?.invoke(row.item),
                            onClick = { onClick(row.item) },
                            onLongClick = { onLongClick(row.item) },
                        )
                    }
                }
            }
        }

        if (sectionIndex.isNotEmpty()) {
            LibraryIndexRail(
                sections = sectionHeaders,
                onSectionSelected = { key ->
                    sectionIndex[key]?.let { index ->
                        scope.launch { listState.animateScrollToItem(index) }
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
