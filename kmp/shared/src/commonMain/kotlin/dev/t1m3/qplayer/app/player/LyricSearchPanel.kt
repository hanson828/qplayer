package dev.t1m3.qplayer.app.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.t1m3.qplayer.app.bridge.LyricRow
import dev.t1m3.qplayer.app.bridge.LyricsState
import dev.t1m3.qplayer.app.bridge.PlayerBridge
import dev.t1m3.qplayer.app.components.GlyphIconButton
import dev.t1m3.qplayer.app.design.BasicText
import dev.t1m3.qplayer.app.design.PlaybackDockedSheet
import dev.t1m3.qplayer.app.design.Ui
import dev.t1m3.qplayer.app.design.uiText
import dev.t1m3.qplayer.app.pages.detail.FilterField
import dev.t1m3.qplayer.app.pages.detail.NoMatchesText
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Lyric search and full-lyrics copy sheet inside [LyricOverlay], sharing [PlaybackDockedSheet]
 * visuals and physics with [LyricQueuePanel] and [SongCommentsPanel].
 */
@Composable
fun LyricSearchPanel(
    bridge: PlayerBridge,
    lyrics: LyricsState,
    open: Boolean,
    topPad: Dp,
    bottomInset: Dp,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    backdrop: Backdrop? = null,
    anchorX: Dp? = null,
) {
    var filterText by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val rows = lyrics.lyrics
    val query = filterText.trim().lowercase()

    val indexedMatches = remember(rows, query) {
        buildList {
            rows.forEachIndexed { idx, row ->
                if (row.text.isBlank()) return@forEachIndexed
                if (query.isEmpty() ||
                    row.text.lowercase().contains(query) ||
                    row.translation.lowercase().contains(query) ||
                    row.romaji.lowercase().contains(query)
                ) {
                    add(idx to row)
                }
            }
        }
    }

    LaunchedEffect(open) {
        if (!open) {
            filterText = ""
        } else {
            val targetPos = if (lyrics.lyricIndex >= 0) {
                val matchPos = indexedMatches.indexOfFirst { it.first == lyrics.lyricIndex }
                if (matchPos >= 0) (matchPos - 2).coerceAtLeast(0) else 0
            } else {
                0
            }
            listState.scrollToItem(targetPos)
        }
    }

    fun copyAllLyrics() {
        val formatted = buildString {
            rows.forEach { row ->
                if (row.text.isNotBlank()) {
                    if (isNotEmpty()) append('\n')
                    append(row.text)
                    if (row.translation.isNotBlank()) {
                        append('\n')
                        append(row.translation)
                    }
                }
            }
        }
        if (formatted.isNotEmpty()) {
            bridge.system.copyText(formatted, bridge.text("lyric.copy.done"))
        }
    }

    PlaybackDockedSheet(
        open = open,
        title = bridge.text("lyric.search.title"),
        subtitle = bridge.text("lyric.search.lineCount", rows.count { it.text.isNotBlank() }),
        topPad = topPad,
        onDismiss = onDismiss,
        modifier = modifier,
        bottomInset = bottomInset,
        backdrop = backdrop,
        anchorX = anchorX,
        headerActions = {
            val actionBg = if (Ui.colors.dark) Color.White.copy(alpha = 0.07f) else Color.Black.copy(alpha = 0.05f)
            val canCopy = rows.any { it.text.isNotBlank() }
            GlyphIconButton(
                icon = "content_copy",
                onClick = ::copyAllLyrics,
                enabled = canCopy,
                width = 34.dp,
                height = 34.dp,
                iconSize = 18.dp,
                containerColor = if (canCopy) actionBg else Color.Transparent,
                contentColor = if (canCopy) Ui.colors.textPrimary else Color.Unspecified,
            )
        },
    ) { _, sheetW ->
        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            FilterField(
                bridge = bridge,
                text = filterText,
                onTextChange = { filterText = it },
                enabled = rows.isNotEmpty(),
                width = (sheetW - 32.dp).coerceAtLeast(0.dp),
                label = bridge.text("lyric.search.placeholder"),
            )
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (indexedMatches.isEmpty()) {
                NoMatchesText(
                    bridge,
                    Modifier.align(Alignment.TopCenter).padding(horizontal = 24.dp, vertical = 24.dp),
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 4.dp,
                        bottom = bottomInset + 20.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(
                        items = indexedMatches,
                        key = { (idx, row) -> "${idx}_${row.startMs}" },
                    ) { (idx, row) ->
                        LyricSearchLineCard(
                            row = row,
                            active = idx == lyrics.lyricIndex,
                            onClick = {
                                bridge.playback.seek((row.startMs + lyrics.lyricOffsetMs).coerceAtLeast(0L))
                                onDismiss()
                            },
                            onCopyLine = {
                                val lineText = buildString {
                                    append(row.text)
                                    if (row.translation.isNotBlank()) {
                                        append('\n')
                                        append(row.translation)
                                    }
                                }
                                bridge.system.copyText(lineText, bridge.text("lyric.copyLine.done"))
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LyricSearchLineCard(
    row: LyricRow,
    active: Boolean,
    onClick: () -> Unit,
    onCopyLine: () -> Unit,
) {
    val colors = Ui.colors
    val cardColor = if (active) colors.accentSoft else MiuixTheme.colorScheme.surfaceContainer
    val shape = RoundedCornerShape(Ui.radiusMd)
    val badgeShape = RoundedCornerShape(Ui.radiusSm)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(cardColor, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .padding(top = 2.dp)
                .background(
                    if (active) colors.accent.copy(alpha = 0.16f) else MiuixTheme.colorScheme.surfaceContainerHigh,
                    badgeShape,
                )
                .padding(horizontal = 6.dp, vertical = 2.dp),
        ) {
            BasicText(
                text = Ui.formatTime(row.startMs.coerceAtLeast(0L)),
                style = uiText(Ui.textMicro, bold = active, color = if (active) colors.accent else colors.textTertiary),
                maxLines = 1,
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            BasicText(
                text = row.text,
                style = uiText(Ui.textBody, bold = active, color = if (active) colors.accent else colors.textPrimary),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (row.translation.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                BasicText(
                    text = row.translation,
                    style = uiText(Ui.textCaption, color = colors.textSecondary),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(6.dp))
        GlyphIconButton(
            icon = "content_copy",
            onClick = onCopyLine,
            width = 30.dp,
            height = 30.dp,
            iconSize = 16.dp,
            containerColor = Color.Transparent,
            contentColor = if (active) colors.accent else colors.textTertiary,
        )
    }
}
