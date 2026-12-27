package dev.t1m3.qplayer.app.dialogs

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.t1m3.qplayer.app.bridge.SongItem
import dev.t1m3.qplayer.app.bridge.SongKind
import dev.t1m3.qplayer.app.components.CoverImage
import dev.t1m3.qplayer.app.components.collectDerived
import dev.t1m3.qplayer.app.design.BasicText
import dev.t1m3.qplayer.app.design.Ui
import dev.t1m3.qplayer.app.design.uiText
import dev.t1m3.qplayer.app.shell.PageHost

internal object TrackInfoDialogState {
    var song: SongItem? by mutableStateOf(null)
}

/** Modal displaying full metadata & identifier for a [SongItem] opened from [SongContextMenu]. */
@Composable
internal fun TrackInfoDialog(host: PageHost) {
    val bridge = host.bridge
    val activeSong = TrackInfoDialogState.song
    var retained by remember { mutableStateOf<SongItem?>(null) }
    if (activeSong != null) retained = activeSong
    val song = activeSong ?: retained
    val cachedSongs by bridge.localLibrary.state.collectDerived { it.cachedSongs }
    val colors = Ui.colors

    MiuixDialog(
        show = activeSong != null,
        onDismissRequest = { TrackInfoDialogState.song = null },
        icon = "info",
        title = bridge.text("trackInfo.title"),
        acceptText = bridge.text("trackInfo.copy"),
        rejectText = bridge.text("common.close"),
        onAccept = {
            if (song != null) {
                val label = if (song.artist.isNotEmpty()) "${song.title} - ${song.artist}" else song.title
                bridge.system.copyText(label, bridge.text("trackInfo.copied"))
            }
            TrackInfoDialogState.song = null
        },
    ) {
        if (song != null) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Ui.space3)) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CoverImage(
                        source = song.coverThumbPath.ifEmpty { song.coverUrl },
                        modifier = Modifier.size(56.dp),
                        radius = Ui.radiusMd,
                        crop = true,
                    )
                    Spacer(Modifier.width(Ui.space3))
                    Column(Modifier.weight(1f)) {
                        BasicText(
                            text = song.title,
                            style = uiText(Ui.textBody, bold = true, color = colors.textPrimary),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (song.artist.isNotEmpty()) {
                            Spacer(Modifier.height(2.dp))
                            BasicText(
                                text = song.artist,
                                style = uiText(Ui.textCallout, color = colors.textSecondary),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                val sourceLabel = when (song.kind) {
                    SongKind.LocalFile -> bridge.text("trackInfo.source.local")
                    SongKind.Media -> song.providerId.ifEmpty { song.mediaId.substringBefore(':', "") }
                    SongKind.NeteaseSong -> "NetEase"
                    SongKind.None -> ""
                }
                val identifier = song.filePath.ifEmpty {
                    song.mediaId.ifEmpty {
                        if (song.songId > 0L) song.songId.toString() else ""
                    }
                }
                val isCached = song.cachedOffline || song.kind == SongKind.LocalFile || cachedSongs.any { cached ->
                    (song.mediaId.isNotEmpty() && cached.mediaId == song.mediaId) ||
                        (song.songId > 0L && cached.songId == song.songId)
                }
                val cacheLabel = bridge.text(
                    if (isCached) "trackInfo.cached.yes"
                    else "trackInfo.cached.no",
                )

                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(colors.surfaceRaised, RoundedCornerShape(Ui.radiusMd))
                        .padding(horizontal = Ui.space3, vertical = Ui.space2),
                    verticalArrangement = Arrangement.spacedBy(Ui.space2),
                ) {
                    if (song.album.isNotEmpty()) {
                        InfoLine(bridge.text("trackInfo.album"), song.album)
                    }
                    if (song.durationMs > 0L) {
                        InfoLine(bridge.text("trackInfo.duration"), Ui.formatTime(song.durationMs))
                    }
                    if (sourceLabel.isNotEmpty()) {
                        InfoLine(bridge.text("trackInfo.source"), sourceLabel)
                    }
                    InfoLine(bridge.text("trackInfo.status"), cacheLabel)
                    if (identifier.isNotEmpty()) {
                        InfoLine(bridge.text("trackInfo.identifier"), identifier, maxLines = 2)
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoLine(label: String, value: String, maxLines: Int = 1) {
    val colors = Ui.colors
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        BasicText(
            text = label,
            style = uiText(Ui.textCaption, color = colors.textTertiary),
            modifier = Modifier.padding(end = Ui.space3),
            maxLines = 1,
        )
        BasicText(
            text = value,
            style = uiText(Ui.textCaption, color = colors.textPrimary),
            modifier = Modifier.weight(1f),
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
