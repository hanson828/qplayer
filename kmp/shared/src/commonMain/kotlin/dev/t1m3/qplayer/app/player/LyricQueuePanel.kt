package dev.t1m3.qplayer.app.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.t1m3.qplayer.app.bridge.PlayerBridge
import dev.t1m3.qplayer.app.components.EmptyState
import dev.t1m3.qplayer.app.components.GlyphIconButton
import dev.t1m3.qplayer.app.components.SongPlaylistButton
import dev.t1m3.qplayer.app.components.VirtualSongList
import dev.t1m3.qplayer.app.components.collectDerived
import dev.t1m3.qplayer.app.components.rememberVirtualListState
import dev.t1m3.qplayer.app.design.PlaybackDockedSheet
import dev.t1m3.qplayer.app.design.Ui
import dev.t1m3.qplayer.app.dialogs.DialogTextField
import dev.t1m3.qplayer.app.dialogs.MiuixDialog
import dev.t1m3.qplayer.app.pages.detail.FilterField
import dev.t1m3.qplayer.app.pages.detail.NoMatchesText
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.blur.Backdrop

/**
 * Playback queue overlay inside [LyricOverlay], styled identically to [SongCommentsPanel]:
 * - Landscape: docked flush to the top, right, and bottom edges with left corners rounded
 *   and the header padded below [topPad].
 * - Portrait: floating bottom sheet with top corners rounded.
 */
@Composable
fun LyricQueuePanel(
    bridge: PlayerBridge,
    open: Boolean,
    topPad: Dp,
    bottomInset: Dp,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    backdrop: Backdrop? = null,
    anchorX: Dp? = null,
) {
    val queue by bridge.playback.state.collectDerived { it.queue }
    val currentIndex by bridge.playback.state.collectDerived { it.currentIndex }
    val trackCount = queue.size
    val empty = trackCount == 0
    val listState = rememberVirtualListState()
    val scope = rememberCoroutineScope()
    var clearOpen by remember { mutableStateOf(false) }
    var saveDialogOpen by remember { mutableStateOf(false) }
    var savePlaylistName by remember { mutableStateOf("") }
    var filterText by remember { mutableStateOf("") }
    var pendingScrollIndex by remember { mutableStateOf(-1) }

    val query = filterText.trim().lowercase()
    val filteredEntries = remember(queue, query) {
        queue.mapIndexedNotNull { idx, s ->
            if (query.isEmpty() ||
                s.title.lowercase().contains(query) ||
                s.artist.lowercase().contains(query) ||
                s.album.lowercase().contains(query)
            ) idx to s else null
        }
    }
    val filteredSongs = remember(filteredEntries) { filteredEntries.map { it.second } }
    val filteredIndices = remember(filteredEntries) { filteredEntries.map { it.first } }

    LaunchedEffect(open) {
        if (!open) {
            clearOpen = false
            saveDialogOpen = false
            filterText = ""
            pendingScrollIndex = -1
        } else if (currentIndex >= 0) {
            listState.scrollToIndex(currentIndex)
        }
    }

    LaunchedEffect(pendingScrollIndex, filteredSongs.size) {
        if (pendingScrollIndex >= 0 && query.isEmpty()) {
            val target = pendingScrollIndex
            pendingScrollIndex = -1
            listState.scrollToIndex(target)
        }
    }

    PlaybackDockedSheet(
        open = open,
        title = bridge.text("nav.queue"),
        subtitle = bridge.text("common.songCount", trackCount),
        topPad = topPad,
        onDismiss = onDismiss,
        modifier = modifier,
        bottomInset = bottomInset,
        backdrop = backdrop,
        anchorX = anchorX,
        headerActions = {
            val actionBg = if (Ui.colors.dark) Color.White.copy(alpha = 0.07f) else Color.Black.copy(alpha = 0.05f)
            queue.getOrNull(currentIndex)?.let { SongPlaylistButton(bridge, it, Ui.colors.textSecondary) }
            val locateEnabled = currentIndex >= 0
            GlyphIconButton(
                icon = "my_location",
                onClick = {
                    val idx = bridge.playback.state.value.currentIndex
                    if (idx >= 0) {
                        val visibleIdx = filteredEntries.indexOfFirst { it.first == idx }
                        if (visibleIdx >= 0) {
                            scope.launch { listState.scrollToIndex(visibleIdx) }
                        } else {
                            filterText = ""
                            pendingScrollIndex = idx
                        }
                    }
                },
                enabled = locateEnabled,
                width = 34.dp,
                height = 34.dp,
                iconSize = 18.dp,
                containerColor = if (locateEnabled) actionBg else Color.Transparent,
                contentColor = if (locateEnabled) Ui.colors.textPrimary else Color.Unspecified,
            )
            val saveEnabled = !empty
            GlyphIconButton(
                icon = "playlist_add",
                onClick = {
                    savePlaylistName = bridge.text("queue.saveDefaultName")
                    saveDialogOpen = true
                },
                enabled = saveEnabled,
                width = 34.dp,
                height = 34.dp,
                iconSize = 18.dp,
                containerColor = if (saveEnabled) actionBg else Color.Transparent,
                contentColor = if (saveEnabled) Ui.colors.textPrimary else Color.Unspecified,
            )
            val dedupEnabled = trackCount > 1
            GlyphIconButton(
                icon = "filter_list",
                onClick = { bridge.playback.deduplicateQueue() },
                enabled = dedupEnabled,
                width = 34.dp,
                height = 34.dp,
                iconSize = 18.dp,
                containerColor = if (dedupEnabled) actionBg else Color.Transparent,
                contentColor = if (dedupEnabled) Ui.colors.textPrimary else Color.Unspecified,
            )
            GlyphIconButton(
                icon = "shuffle",
                onClick = { bridge.playback.shuffleQueue() },
                enabled = dedupEnabled,
                width = 34.dp,
                height = 34.dp,
                iconSize = 18.dp,
                containerColor = if (dedupEnabled) actionBg else Color.Transparent,
                contentColor = if (dedupEnabled) Ui.colors.textPrimary else Color.Unspecified,
            )
            val clearEnabled = !empty
            GlyphIconButton(
                icon = "delete_sweep",
                onClick = { clearOpen = true },
                enabled = clearEnabled,
                width = 34.dp,
                height = 34.dp,
                iconSize = 18.dp,
                containerColor = if (clearEnabled) actionBg else Color.Transparent,
                contentColor = if (clearEnabled) Ui.colors.textPrimary else Color.Unspecified,
            )
        },
    ) { _, sheetW ->
        if (!empty) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                FilterField(
                    bridge = bridge,
                    text = filterText,
                    onTextChange = { filterText = it },
                    enabled = true,
                    width = (sheetW - 32.dp).coerceAtLeast(0.dp),
                    label = bridge.text("queue.search"),
                )
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (empty) {
                EmptyState(
                    icon = "queue_music",
                    title = bridge.text("queue.empty.title"),
                    message = bridge.text("queue.empty.desc"),
                    modifier = Modifier.fillMaxSize().padding(24.dp),
                )
            } else if (query.isNotEmpty() && filteredSongs.isEmpty()) {
                NoMatchesText(
                    bridge,
                    Modifier.align(Alignment.TopCenter).padding(horizontal = 24.dp, vertical = 24.dp),
                )
            } else {
                VirtualSongList(
                    bridge = bridge,
                    songs = filteredSongs,
                    modifier = Modifier.fillMaxSize(),
                    state = listState,
                    rowInset = 12.dp,
                    horizontalPadding = 16.dp,
                    itemSpacing = 10.dp,
                    cardStyle = true,
                    bottomContentInset = bottomInset + 20.dp,
                    removable = true,
                    reorderable = query.isEmpty(),
                    queueList = true,
                    songMenu = true,
                    sourceIndices = if (query.isNotEmpty()) filteredIndices else null,
                    onActivated = bridge.playback::playQueueIndex,
                    onRemove = bridge.playback::removeFromQueue,
                    onMove = { from, to -> bridge.playback.moveQueueItem(from, to) },
                )
            }
        }
    }

    MiuixDialog(
        show = clearOpen,
        onDismissRequest = { clearOpen = false },
        icon = "delete_sweep",
        title = bridge.text("queue.clear.title"),
        text = bridge.text("queue.clear.body", trackCount),
        acceptText = bridge.text("queue.clear.action"),
        rejectText = bridge.text("common.cancel"),
        onAccept = { bridge.playback.clearQueue() },
    )

    MiuixDialog(
        show = saveDialogOpen,
        onDismissRequest = { saveDialogOpen = false },
        icon = "playlist_add",
        title = bridge.text("queue.saveDialog.title"),
        acceptText = bridge.text("queue.saveAsPlaylist"),
        rejectText = bridge.text("common.cancel"),
        onAccept = {
            bridge.playback.saveQueueAsLocalPlaylist(savePlaylistName)
            saveDialogOpen = false
        },
    ) {
        DialogTextField(
            value = savePlaylistName,
            onValueChange = { savePlaylistName = it },
            label = bridge.text("queue.saveDialog.placeholder"),
            leadingIcon = "playlist_add",
            onAccepted = {
                bridge.playback.saveQueueAsLocalPlaylist(savePlaylistName)
                saveDialogOpen = false
            },
        )
    }
}
