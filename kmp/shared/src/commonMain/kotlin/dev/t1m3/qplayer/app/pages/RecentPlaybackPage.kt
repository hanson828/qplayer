package dev.t1m3.qplayer.app.pages

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import coil3.compose.AsyncImage
import dev.t1m3.qplayer.app.bridge.ListeningStatsSummary
import dev.t1m3.qplayer.app.bridge.PlayMode
import dev.t1m3.qplayer.app.bridge.PlayerBridge
import dev.t1m3.qplayer.app.bridge.TopPlayedItem
import dev.t1m3.qplayer.app.components.ButtonType
import dev.t1m3.qplayer.app.components.EmptyState
import dev.t1m3.qplayer.app.components.GlyphIconButton
import dev.t1m3.qplayer.app.components.IconButtonType
import dev.t1m3.qplayer.app.components.MiuixButton
import dev.t1m3.qplayer.app.components.ScrollBarLazyColumn
import dev.t1m3.qplayer.app.components.ScrollToTopFab
import dev.t1m3.qplayer.app.components.SectionHeader
import dev.t1m3.qplayer.app.components.VirtualSongList
import dev.t1m3.qplayer.app.components.collectDerived
import dev.t1m3.qplayer.app.components.coverModel
import dev.t1m3.qplayer.app.components.rememberVirtualListState
import dev.t1m3.qplayer.app.components.stateLayer
import dev.t1m3.qplayer.app.design.BasicText
import dev.t1m3.qplayer.app.design.Glyph
import dev.t1m3.qplayer.app.design.Ui
import dev.t1m3.qplayer.app.design.uiText
import dev.t1m3.qplayer.app.pages.detail.LoadingIndicator
import dev.t1m3.qplayer.app.pages.detail.TitleCaption
import dev.t1m3.qplayer.app.pages.detail.swallowTaps
import dev.t1m3.qplayer.app.pages.root.ChoiceChip
import dev.t1m3.qplayer.app.shell.PageHost
import dev.t1m3.qplayer.app.shell.RouteHeader

private enum class RecentTab { History, Stats }

/**
 * Recently played tracks and asynchronous local listening statistics / Top Played summary
 * (`route = recent`).
 */
@Composable
fun RecentPlaybackPage(host: PageHost, modifier: Modifier = Modifier) {
    val bridge = host.bridge
    val localLib by bridge.localLibrary.state.collectDerived { it }
    val rows = localLib.historyTracks
    val stats = localLib.listeningStats
    val statsLoading = localLib.listeningStatsLoading
    val playMode by bridge.playback.state.collectDerived { it.playMode }

    var tab by rememberSaveable { mutableStateOf(RecentTab.History) }
    val historyListState = rememberVirtualListState()
    val statsListState = rememberLazyListState()
    val density = LocalDensity.current

    LaunchedEffect(Unit) {
        bridge.localLibrary.loadPlaybackHistory()
    }
    LaunchedEffect(tab) {
        if (tab == RecentTab.Stats) {
            bridge.localLibrary.loadListeningStats()
        }
    }

    val title = bridge.text("nav.recent")
    val emptyHistory = rows.isEmpty()

    fun playAll() {
        if (rows.isEmpty()) return
        if (playMode == PlayMode.SHUFFLE) bridge.playback.setPlayMode(PlayMode.LIST_LOOP)
        bridge.localLibrary.playHistoryTrack(rows[0].mediaId)
    }

    fun shufflePlay() {
        if (rows.isEmpty()) return
        bridge.playback.setPlayMode(PlayMode.SHUFFLE)
        bridge.localLibrary.playHistoryTrack(rows.random().mediaId)
    }

    val tabBarHeight = Ui.pillHeight + Ui.space3

    BoxWithConstraints(modifier.fillMaxSize().background(Ui.colors.background).swallowTaps()) {
        val compact = maxWidth < Ui.compactMax
        val gutter = Ui.gutter(maxWidth)
        val listInset = max(0.dp, gutter - 12.dp)
        val topInset = Ui.headerHeight + tabBarHeight

        val blockHeight = if (compact) 76.dp else 88.dp
        val headerThresholdPx = with(density) { 1.dp.toPx() }

        AnimatedContent(
            targetState = tab,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = {
                val forward = targetState.ordinal > initialState.ordinal
                (fadeIn(tween(Ui.motionBase, easing = Ui.easeEnter)) +
                    slideInHorizontally(tween(Ui.motionBase, easing = Ui.easeEnter)) {
                        if (forward) it / 8 else -it / 8
                    }) togetherWith
                    (fadeOut(tween(Ui.motionFast, easing = Ui.easeLeave)) +
                        slideOutHorizontally(tween(Ui.motionFast, easing = Ui.easeLeave)) {
                            if (forward) -it / 8 else it / 8
                        })
            },
            label = "Recent tab",
        ) { activeTab ->
            if (activeTab == RecentTab.History) {
                Box(Modifier.fillMaxSize()) {
                    VirtualSongList(
                        bridge = bridge,
                        songs = rows,
                        modifier = Modifier
                            .padding(top = topInset, start = listInset, end = listInset)
                            .fillMaxSize(),
                        state = historyListState,
                        header = if (emptyHistory) null else {
                            {
                                Row(Modifier.fillMaxWidth().height(blockHeight)) {
                                    TitleCaption(
                                        title,
                                        bridge.text("common.songCount", rows.size),
                                        compact,
                                        Modifier.weight(1f).padding(start = 12.dp, end = Ui.space3),
                                    )
                                    GlyphIconButton("shuffle", ::shufflePlay, type = IconButtonType.FilledTonal)
                                    Spacer(Modifier.width(Ui.space2))
                                    MiuixButton(
                                        text = bridge.text("list.playAll"),
                                        onClick = ::playAll,
                                        modifier = Modifier.height(Ui.iconButton),
                                        icon = "play_arrow",
                                        type = ButtonType.Filled,
                                        cornerRadius = Ui.radiusFull,
                                    )
                                    Spacer(Modifier.width(12.dp))
                                }
                            }
                        },
                        headerHeight = if (emptyHistory) 0.dp else blockHeight,
                        bottomContentInset = host.bottomContentInset,
                        highlightCurrent = true,
                        onActivated = { i -> rows.getOrNull(i)?.let { bridge.localLibrary.playHistoryTrack(it.mediaId) } },
                    )

                    if (emptyHistory) {
                        EmptyState(
                            icon = "history",
                            title = bridge.text("recent.empty.title"),
                            message = bridge.text("recent.empty.desc"),
                            modifier = Modifier
                                .padding(top = topInset, bottom = host.bottomContentInset)
                                .fillMaxSize(),
                        )
                    }

                    ScrollToTopFab(
                        historyListState,
                        Modifier.align(Alignment.BottomEnd).padding(end = gutter, bottom = 16.dp + host.bottomContentInset),
                    )
                }
            } else {
                ListeningStatsView(
                    bridge = bridge,
                    stats = stats,
                    loading = statsLoading,
                    compact = compact,
                    gutter = gutter,
                    topInset = topInset,
                    bottomInset = host.bottomContentInset,
                    listState = statsListState,
                    onPlayTrack = { canonicalId -> bridge.localLibrary.playHistoryTrack(canonicalId) },
                )
            }
        }

        Box(Modifier.align(Alignment.TopStart)) {
            RouteHeader(
                title = title,
                onBack = host::popPage,
                titleOpacityProvider = {
                    if (tab == RecentTab.Stats || emptyHistory) 1f
                    else ((with(density) { historyListState.contentY.toDp() } - 16.dp) / 28.dp).coerceIn(0f, 1f)
                },
                elevatedProvider = {
                    if (tab == RecentTab.History) {
                        historyListState.contentY > headerThresholdPx
                    } else {
                        statsListState.firstVisibleItemIndex > 0 ||
                            statsListState.firstVisibleItemScrollOffset > headerThresholdPx.toInt()
                    }
                },
            ) {
                if (tab == RecentTab.Stats) {
                    GlyphIconButton(
                        "refresh",
                        onClick = { bridge.localLibrary.loadListeningStats() },
                        enabled = !statsLoading,
                    )
                }
            }
        }

        // Pill tab bar under RouteHeader
        Row(
            Modifier
                .align(Alignment.TopStart)
                .padding(top = Ui.headerHeight, start = gutter, end = gutter, bottom = Ui.space2)
                .height(Ui.pillHeight),
            horizontalArrangement = Arrangement.spacedBy(Ui.space2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChoiceChip(
                label = bridge.text("recent.tab.history"),
                active = tab == RecentTab.History,
                onClick = { tab = RecentTab.History },
                height = Ui.pillHeight,
                hPad = Ui.space4,
                minWidth = 64.dp,
                count = rows.size,
            )
            ChoiceChip(
                label = bridge.text("recent.tab.stats"),
                active = tab == RecentTab.Stats,
                onClick = { tab = RecentTab.Stats },
                height = Ui.pillHeight,
                hPad = Ui.space4,
                minWidth = 64.dp,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ListeningStatsView(
    bridge: PlayerBridge,
    stats: ListeningStatsSummary,
    loading: Boolean,
    compact: Boolean,
    gutter: androidx.compose.ui.unit.Dp,
    topInset: androidx.compose.ui.unit.Dp,
    bottomInset: androidx.compose.ui.unit.Dp,
    listState: androidx.compose.foundation.lazy.LazyListState,
    onPlayTrack: (String) -> Unit,
) {
    val colors = Ui.colors
    if (loading && stats.totalPlays == 0) {
        Box(Modifier.padding(top = topInset, bottom = bottomInset).fillMaxSize()) {
            LoadingIndicator(Modifier.align(Alignment.Center))
        }
        return
    }
    if (stats.totalPlays == 0) {
        EmptyState(
            icon = "equalizer",
            title = bridge.text("recent.stats.empty.title"),
            message = bridge.text("recent.stats.empty.desc"),
            modifier = Modifier.padding(top = topInset, bottom = bottomInset).fillMaxSize(),
        )
        return
    }

    val durationText = formatListeningDuration(bridge, stats.totalDurationMs)
    val topArtistName = stats.topArtists.firstOrNull()?.name ?: "—"

    ScrollBarLazyColumn(
        modifier = Modifier
            .padding(top = topInset)
            .fillMaxSize(),
        state = listState,
        trackPadding = PaddingValues(bottom = bottomInset),
        contentPadding = PaddingValues(start = gutter, end = gutter, top = Ui.space2, bottom = bottomInset + Ui.space6),
        verticalArrangement = Arrangement.spacedBy(Ui.space4),
    ) {
        item(key = "overview") {
            Column(verticalArrangement = Arrangement.spacedBy(Ui.space2)) {
                SectionHeader(title = bridge.text("recent.stats.overview"))
                if (compact) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Ui.space2)) {
                        StatMetricCard(
                            label = bridge.text("recent.stats.totalPlays"),
                            value = stats.totalPlays.toString(),
                            icon = "play_arrow",
                            modifier = Modifier.weight(1f),
                        )
                        StatMetricCard(
                            label = bridge.text("recent.stats.uniqueTracks"),
                            value = stats.uniqueTracks.toString(),
                            icon = "music_note",
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Ui.space2)) {
                        StatMetricCard(
                            label = bridge.text("recent.stats.totalDuration"),
                            value = durationText,
                            icon = "schedule",
                            modifier = Modifier.weight(1f),
                        )
                        StatMetricCard(
                            label = bridge.text("recent.stats.topArtist"),
                            value = topArtistName,
                            icon = "person",
                            modifier = Modifier.weight(1f),
                        )
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Ui.space3)) {
                        StatMetricCard(
                            label = bridge.text("recent.stats.totalPlays"),
                            value = stats.totalPlays.toString(),
                            icon = "play_arrow",
                            modifier = Modifier.weight(1f),
                        )
                        StatMetricCard(
                            label = bridge.text("recent.stats.uniqueTracks"),
                            value = stats.uniqueTracks.toString(),
                            icon = "music_note",
                            modifier = Modifier.weight(1f),
                        )
                        StatMetricCard(
                            label = bridge.text("recent.stats.totalDuration"),
                            value = durationText,
                            icon = "schedule",
                            modifier = Modifier.weight(1f),
                        )
                        StatMetricCard(
                            label = bridge.text("recent.stats.topArtist"),
                            value = topArtistName,
                            icon = "person",
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        if (stats.topArtists.isNotEmpty()) {
            item(key = "top_artists") {
                val maxPlays = stats.topArtists.first().playCount.coerceAtLeast(1)
                Column(verticalArrangement = Arrangement.spacedBy(Ui.space2)) {
                    SectionHeader(title = bridge.text("recent.stats.topArtists"))
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(Ui.radiusLg))
                            .background(colors.surfaceRaised)
                            .border(1.dp, colors.hairline, RoundedCornerShape(Ui.radiusLg))
                            .padding(Ui.space4),
                        verticalArrangement = Arrangement.spacedBy(Ui.space3),
                    ) {
                        stats.topArtists.forEachIndexed { idx, artist ->
                            val fraction = (artist.playCount.toFloat() / maxPlays.toFloat()).coerceIn(0.08f, 1f)
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    BasicText(
                                        "${idx + 1}. ${artist.name}",
                                        Modifier.weight(1f),
                                        style = uiText(Ui.textBody, bold = idx == 0, color = colors.textPrimary),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(Modifier.width(Ui.space2))
                                    BasicText(
                                        bridge.text("recent.stats.playCount", artist.playCount),
                                        style = uiText(Ui.textCaption, color = colors.textSecondary),
                                        maxLines = 1,
                                    )
                                }
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(CircleShape)
                                        .background(colors.surfaceSunken),
                                ) {
                                    Box(
                                        Modifier
                                            .fillMaxWidth(fraction)
                                            .height(6.dp)
                                            .clip(CircleShape)
                                            .background(if (idx == 0) colors.accent else colors.accent.copy(alpha = 0.65f)),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (stats.sourceStats.isNotEmpty()) {
            item(key = "sources") {
                Column(verticalArrangement = Arrangement.spacedBy(Ui.space2)) {
                    SectionHeader(title = bridge.text("recent.stats.sources"))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(Ui.space2),
                        verticalArrangement = Arrangement.spacedBy(Ui.space2),
                    ) {
                        stats.sourceStats.forEach { src ->
                            Row(
                                Modifier
                                    .clip(CircleShape)
                                    .background(colors.surfaceRaised)
                                    .border(1.dp, colors.hairline, CircleShape)
                                    .padding(horizontal = Ui.space3, vertical = Ui.space2),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                BasicText(
                                    src.label,
                                    style = uiText(Ui.textCaption, bold = true, color = colors.textPrimary),
                                    maxLines = 1,
                                )
                                BasicText(
                                    bridge.text("recent.stats.playCount", src.playCount),
                                    style = uiText(Ui.textMicro, color = colors.accent),
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }

        if (stats.topPlayed.isNotEmpty()) {
            item(key = "top_played_header") {
                SectionHeader(
                    title = bridge.text("recent.stats.topPlayed"),
                    caption = bridge.text("recent.stats.topPlayedDesc"),
                )
            }
            itemsIndexed(stats.topPlayed, key = { _, item -> item.song.key }) { index, item ->
                TopPlayedRow(
                    bridge = bridge,
                    rank = index + 1,
                    item = item,
                    onClick = { onPlayTrack(item.song.mediaId) },
                )
            }
        }
    }
}

@Composable
private fun StatMetricCard(
    label: String,
    value: String,
    icon: String,
    modifier: Modifier = Modifier,
) {
    val colors = Ui.colors
    val shape = RoundedCornerShape(Ui.radiusLg)
    Column(
        modifier
            .clip(shape)
            .background(colors.surfaceRaised)
            .border(1.dp, colors.hairline, shape)
            .padding(Ui.space4),
        verticalArrangement = Arrangement.spacedBy(Ui.space2),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Glyph(icon, size = 16.dp, color = colors.accent)
            BasicText(
                label,
                style = uiText(Ui.textCaption, color = colors.textSecondary),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        BasicText(
            value,
            style = uiText(Ui.textTitle2, bold = true, color = colors.textPrimary),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun TopPlayedRow(
    bridge: PlayerBridge,
    rank: Int,
    item: TopPlayedItem,
    onClick: () -> Unit,
) {
    val colors = Ui.colors
    val shape = RoundedCornerShape(Ui.radiusMd)
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    val song = item.song
    val thumb = song.cover

    Row(
        Modifier
            .fillMaxWidth()
            .height(64.dp)
            .clip(shape)
            .background(if (hovered) colors.surfaceHover else colors.surfaceRaised)
            .border(1.dp, colors.hairline, shape)
            .hoverable(source)
            .stateLayer(source, colors.textPrimary, shape)
            .clickable(source, indication = null, onClick = onClick)
            .padding(horizontal = Ui.space3),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(if (rank <= 3) colors.accentSoft else colors.surfaceSunken),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                rank.toString(),
                style = uiText(
                    Ui.textCaption,
                    bold = rank <= 3,
                    color = if (rank <= 3) colors.accent else colors.textSecondary,
                ).copy(textAlign = TextAlign.Center),
                maxLines = 1,
            )
        }
        Spacer(Modifier.width(Ui.space3))
        Box(
            Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(Ui.radiusSm))
                .background(colors.surfaceSunken),
            contentAlignment = Alignment.Center,
        ) {
            val model = remember(thumb) { coverModel(thumb) }
            if (model != null) {
                AsyncImage(
                    model,
                    null,
                    Modifier.fillMaxSize().clip(RoundedCornerShape(Ui.radiusSm)),
                    contentScale = ContentScale.Crop,
                )
            } else {
                Glyph("music_note", size = 20.dp, color = colors.textTertiary)
            }
        }
        Spacer(Modifier.width(Ui.space3))
        Column(Modifier.weight(1f)) {
            BasicText(
                song.title,
                style = uiText(Ui.textBody, bold = rank == 1, color = colors.textPrimary),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            BasicText(
                song.artist,
                style = uiText(Ui.textCaption, color = colors.textSecondary),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(Ui.space2))
        Box(
            Modifier
                .clip(CircleShape)
                .background(colors.accentSoft)
                .padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            BasicText(
                bridge.text("recent.stats.playCount", item.playCount),
                style = uiText(Ui.textMicro, bold = true, color = colors.accent),
                maxLines = 1,
            )
        }
    }
}

private fun formatListeningDuration(bridge: PlayerBridge, durationMs: Long): String {
    val totalMinutes = (durationMs / 60_000L).toInt()
    if (totalMinutes <= 0) return bridge.text("recent.stats.minutes", 0)
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    return if (hours > 0) bridge.text("recent.stats.hoursMinutes", hours, minutes)
    else bridge.text("recent.stats.minutes", minutes)
}
