package dev.t1m3.qplayer.app.player

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import dev.t1m3.qplayer.app.design.BasicText
import dev.t1m3.qplayer.app.design.PlaybackPanelTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.t1m3.qplayer.app.bridge.PlaybackState
import dev.t1m3.qplayer.app.bridge.PlayerBridge
import dev.t1m3.qplayer.app.bridge.SettingValue
import dev.t1m3.qplayer.app.components.GlyphIconButton
import dev.t1m3.qplayer.app.components.MarqueeText
import dev.t1m3.qplayer.app.components.collectDerived
import dev.t1m3.qplayer.app.design.Glyph
import dev.t1m3.qplayer.app.design.Ui
import dev.t1m3.qplayer.app.design.uiText
import dev.t1m3.qplayer.app.shell.BackPriority
import dev.t1m3.qplayer.app.shell.NoticeStack
import dev.t1m3.qplayer.app.shell.NoticeStackState
import dev.t1m3.qplayer.app.shell.ShellBackHandler
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.blur.Backdrop
import kotlin.math.roundToLong

// Chrome palette: the page always sits on a dark backdrop, so controls are white in both themes.
private val ChromeFg = Color(0xFFFFFFFF)
private val ChromeFgSecondary = Color(0xB3FFFFFF)
private val ChromeFgTertiary = Color(0x80FFFFFF)

/** Translucent white disc behind a toggled-on top-row button. */
private val ChromeActiveFill = Color(0x2EFFFFFF)

private const val FullWidthKey = "lyricFullWidth"

/** Lyric-page progress style: `lyricProgressStyle == 0` is the wave. */
private fun wavyProgress(values: Map<String, SettingValue>): Boolean =
    (values["lyricProgressStyle"] as? SettingValue.Integer)?.value == 0

/** `lyricCoverStyle == 1` is the vinyl record. */
private fun vinylCover(values: Map<String, SettingValue>): Boolean =
    (values["lyricCoverStyle"] as? SettingValue.Integer)?.value == 1

private fun canOpenArtist(playback: PlaybackState): Boolean =
    playback.playingArtistIdsCsv.isNotEmpty() || playback.playingArtistId != 0L

/**
 * Lyric page chrome (`LyricOverlay.qml`) over the scene's backdrop and lyric column.
 *
 * Portrait: title / artist under the top row, a centred cover in cover mode and the
 * transport band at the bottom. Landscape: cover, title, progress and transport in
 * the left half (the whole width in cover mode), sliding off to the left as the
 * full-width layout (desktop) takes over with a 152 dp band along the bottom. The
 * top row holds back, keep-awake (Android), and on the right the lyric offset panel,
 * cover mode and the full-width toggle (desktop, landscape).
 *
 * @param topPad y of the top row: 6 on desktop (the title bar hides), else status bar + 6
 */
@Composable
fun LyricOverlay(
    bridge: PlayerBridge,
    motion: LyricMotion,
    toasts: NoticeStackState,
    topPad: Dp,
    onCloseRequested: () -> Unit,
    onPanelOpenChanged: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
    panelBackdrop: Backdrop? = null,
    onPanelBackdropNeededChanged: (Boolean) -> Unit = {},
    onSleepTimerRequested: () -> Unit = {},
) {
    val playback by bridge.playback.state.collectDerived { it.copy(positionMs = 0L) }
    val lyrics by bridge.lyrics.state.collectAsState()
    val settings by bridge.settings.state.collectAsState()
    val system by bridge.system.state.collectAsState()
    val coverOnly = lyrics.lyricsCoverOnly || lyrics.coverModeManual
    val wavy = wavyProgress(settings.values)
    val vinyl = vinylCover(settings.values)
    val bottomInset = system.insets.bottom.dp
    val interactive = LocalLyricInteractive.current
    val shown by remember(motion) { derivedStateOf { motion.slide > 0.001f } }
    val overlayActive = shown && !lyrics.temperaOpen
    val marqueeEnabled = overlayActive && interactive

    var offsetPanelOpen by remember { mutableStateOf(false) }
    var queuePanelOpen by remember { mutableStateOf(false) }
    var searchPanelOpen by remember { mutableStateOf(false) }
    var effectsPanelOpen by remember { mutableStateOf(false) }
    var posterSheetOpen by remember { mutableStateOf(false) }
    var panelSynced by remember { mutableStateOf(false) }
    val anyPanelOpen = offsetPanelOpen || queuePanelOpen || searchPanelOpen || effectsPanelOpen || posterSheetOpen || lyrics.songCommentsPanelOpen
    val rightChromeAlpha = animateFloatAsState(
        if (anyPanelOpen) 0f else 1f,
        Ui.springSnappy(visibilityThreshold = 0.001f),
        label = "rightChromeAlpha",
    )
    val panelDepthScale = animateFloatAsState(
        if (anyPanelOpen) 0.965f else 1f,
        Ui.springSmooth(visibilityThreshold = 0.001f),
        label = "panelDepthScale",
    )
    val abLoopActive = playback.abLoopStartMs >= 0L && playback.abLoopEndMs > playback.abLoopStartMs
    val sleepTimerActive = playback.sleepTimerRemainingMinutes > 0 || playback.sleepTimerWaitingTrackEnd
    var panelBackdropNeeded by remember { mutableStateOf(false) }
    LaunchedEffect(anyPanelOpen) { onPanelOpenChanged(anyPanelOpen) }
    LaunchedEffect(anyPanelOpen, lyrics.lyricsOpen) {
        if (!lyrics.lyricsOpen) {
            panelBackdropNeeded = false
        } else if (anyPanelOpen) {
            panelBackdropNeeded = true
        } else {
            delay(Ui.motionBase.toLong() + 60L)
            panelBackdropNeeded = false
        }
    }
    LaunchedEffect(panelBackdropNeeded) { onPanelBackdropNeededChanged(panelBackdropNeeded) }
    LaunchedEffect(offsetPanelOpen) {
        if (panelSynced || offsetPanelOpen) bridge.lyrics.setLyricOffsetPanelOpen(offsetPanelOpen)
        panelSynced = true
    }
    LaunchedEffect(lyrics.songCommentsPanelOpen) {
        if (lyrics.songCommentsPanelOpen) {
            offsetPanelOpen = false
            queuePanelOpen = false
            searchPanelOpen = false
            effectsPanelOpen = false
            posterSheetOpen = false
        }
    }
    // Host actions can close the page too; drop the local panel with it.
    LaunchedEffect(lyrics.lyricsOpen) {
        if (!lyrics.lyricsOpen) {
            offsetPanelOpen = false
            queuePanelOpen = false
            searchPanelOpen = false
            effectsPanelOpen = false
            posterSheetOpen = false
            if (lyrics.songCommentsPanelOpen) bridge.lyrics.setSongCommentsPanelOpen(false)
        }
    }
    ShellBackHandler(
        BackPriority.LyricOverlay,
        enabled = anyPanelOpen && interactive,
    ) {
        if (posterSheetOpen) posterSheetOpen = false
        if (effectsPanelOpen) effectsPanelOpen = false
        if (searchPanelOpen) searchPanelOpen = false
        if (offsetPanelOpen) offsetPanelOpen = false
        if (queuePanelOpen) queuePanelOpen = false
        if (lyrics.songCommentsPanelOpen) bridge.lyrics.setSongCommentsPanelOpen(false)
    }

    fun seekRatio(ratio: Float) {
        if (playback.durationMs > 0) bridge.playback.seek((ratio * playback.durationMs).roundToLong())
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val w = maxWidth
        val h = maxHeight
        val landscape = w > h
        val showWideChrome by remember(motion) { derivedStateOf { motion.fullWidth > 0.005f } }
        val showFullWidth = landscape && !coverOnly && settings.has(FullWidthKey)
        val showLyricSearch = !coverOnly && lyrics.lyrics.isNotEmpty()
        val showLyricTranslate = !coverOnly && lyrics.lyrics.isNotEmpty()
        val rightCount = 3 + (if (!coverOnly) 1 else 0) + (if (showFullWidth) 1 else 0) +
            (if (lyrics.songCommentsSupported) 1 else 0) + (if (showLyricSearch) 1 else 0) +
            (if (showLyricTranslate) 1 else 0)
        val leftUsed = if (settings.has(KeepAwakeKey)) 96.dp else 50.dp
        val slotStep = minOf(46.dp, ((w - leftUsed - 8.dp) / rightCount.coerceAtLeast(1)).coerceAtLeast(32.dp))
        val rightBtnSize = minOf(40.dp, slotStep - 2.dp)
        val rightEdgePad = if (slotStep >= 44.dp) 6.dp else 4.dp
        fun rightSlotX(slot: Int): Dp = w - rightEdgePad - rightBtnSize - slotStep * (slot - 1)
        fun rightAnchorX(slot: Int): Dp = rightSlotX(slot) + rightBtnSize / 2
        val rightSpan = rightEdgePad + rightBtnSize + slotStep * (rightCount - 1).coerceAtLeast(0)
        val statusPillMinW = if (abLoopActive && sleepTimerActive) 260.dp else 164.dp
        val statusPillsFitTopCenter = w - maxOf(leftUsed, rightSpan) * 2 >= statusPillMinW
        val effectsAnchorX = rightAnchorX(1)
        val offsetAnchorX = rightAnchorX(2)
        val queueAnchorX = rightAnchorX(3)
        val searchSlot = 4 + (if (!coverOnly) 1 else 0) + (if (showFullWidth) 1 else 0) + (if (lyrics.songCommentsSupported) 1 else 0)
        val searchAnchorX = rightAnchorX(searchSlot)
        val commentsSlot = 4 + (if (!coverOnly) 1 else 0) + (if (showFullWidth) 1 else 0)
        val commentsAnchorX = rightAnchorX(commentsSlot)

        // Portrait only has a cover endpoint in cover mode. Otherwise the small
        // MiniPlayer art flies toward the centre and fades on its own.
        val pCoverAlpha = animateFloatAsState(
            if (coverOnly) 1f else 0f,
            Ui.springSmooth(visibilityThreshold = 0.001f),
            label = "pCoverAlpha",
        )
        val pCoverScale = animateFloatAsState(
            if (coverOnly) 1f else 0.94f,
            Ui.springSpatial(visibilityThreshold = 0.001f),
            label = "pCoverScale",
        )
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val s = panelDepthScale.value
                    scaleX = s
                    scaleY = s
                },
        ) {
        val coverFading by remember(pCoverAlpha) { derivedStateOf { pCoverAlpha.value > 0.01f } }
        if (!landscape && (coverOnly || coverFading)) {
            val coverSize = minOf(w, h, maxOf(160.dp, minOf(w - 96.dp, h - 360.dp, 420.dp)))
            PlaybackCoverImage(
                source = playback.coverPath.ifEmpty { playback.coverUrl },
                playing = playback.playing,
                vinyl = vinyl,
                lyricMotion = motion,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(coverSize)
                    .graphicsLayer { alpha = pCoverAlpha.value },
                radius = coverSize * LyricCoverRoundness,
                iconSize = 72.dp,
                animationActive = overlayActive,
                baseScale = { pCoverScale.value },
                swipeEnabled = interactive && !anyPanelOpen,
                onSwipeNext = if (interactive) bridge.playback::next else null,
                onSwipePrev = if (interactive) bridge.playback::prev else null,
                onTap = if (interactive) {
                    { bridge.lyrics.setCoverMode(false) }
                } else null,
                onDoubleTap = if (interactive) bridge.playback::toggle else null,
                shadowAlpha = { ((lyricEase(motion.slide) - 0.2f) / 0.75f).coerceIn(0f, 1f) * pCoverAlpha.value },
            )
        }

        // ---- top row ---------------------------------------------------------------
        GlyphIconButton(
            icon = "expand_more",
            onClick = onCloseRequested,
            modifier = Modifier.offset(6.dp, topPad).lyricTopChrome(motion, edge = -1),
            enabled = interactive,
            contentColor = ChromeFg,
        )
        if (settings.has(KeepAwakeKey)) {
            val awake = settings.bool(KeepAwakeKey)
            KeepAwakeButton(
                bridge = bridge,
                awake = awake,
                foreground = ChromeFg,
                activeColor = Color(0xFFFFDA92),
                modifier = Modifier.offset(52.dp, topPad).lyricTopChrome(motion, edge = -1),
                enabled = interactive,
                onChanged = { next ->
                    toasts.show(bridge.text(if (next) "lyric.keepAwake.on" else "lyric.keepAwake.off"))
                },
            )
        }
        var rightSlot = 1
        GlyphIconButton(
            icon = "tune",
            onClick = {
                val next = !effectsPanelOpen
                effectsPanelOpen = next
                if (next) {
                    offsetPanelOpen = false
                    queuePanelOpen = false
                    searchPanelOpen = false
                    posterSheetOpen = false
                    if (lyrics.songCommentsPanelOpen) bridge.lyrics.setSongCommentsPanelOpen(false)
                }
            },
            modifier = Modifier.offset(rightSlotX(rightSlot++), topPad).lyricTopChrome(motion, edge = 1).graphicsLayer {
                val a = rightChromeAlpha.value
                alpha = a
                val s = 0.84f + 0.16f * a
                scaleX = s
                scaleY = s
            },
            enabled = interactive && !anyPanelOpen,
            width = rightBtnSize,
            height = rightBtnSize,
            containerColor = if (effectsPanelOpen || abLoopActive) ChromeActiveFill else Color.Transparent,
            contentColor = ChromeFg,
        )
        GlyphIconButton(
            icon = "sync",
            onClick = {
                val next = !offsetPanelOpen
                offsetPanelOpen = next
                if (next) {
                    queuePanelOpen = false
                    searchPanelOpen = false
                    effectsPanelOpen = false
                    posterSheetOpen = false
                    if (lyrics.songCommentsPanelOpen) bridge.lyrics.setSongCommentsPanelOpen(false)
                }
            },
            modifier = Modifier.offset(rightSlotX(rightSlot++), topPad).lyricTopChrome(motion, edge = 1).graphicsLayer {
                val a = rightChromeAlpha.value
                alpha = a
                val s = 0.84f + 0.16f * a
                scaleX = s
                scaleY = s
            },
            enabled = interactive && !anyPanelOpen,
            width = rightBtnSize,
            height = rightBtnSize,
            containerColor = if (offsetPanelOpen || lyrics.lyricOffsetMs != 0) ChromeActiveFill else Color.Transparent,
            contentColor = ChromeFg,
        )
        GlyphIconButton(
            icon = "queue_music",
            onClick = {
                val next = !queuePanelOpen
                queuePanelOpen = next
                if (next) {
                    offsetPanelOpen = false
                    searchPanelOpen = false
                    effectsPanelOpen = false
                    posterSheetOpen = false
                    if (lyrics.songCommentsPanelOpen) bridge.lyrics.setSongCommentsPanelOpen(false)
                }
            },
            modifier = Modifier.offset(rightSlotX(rightSlot++), topPad).lyricTopChrome(motion, edge = 1).graphicsLayer {
                val a = rightChromeAlpha.value
                alpha = a
                val s = 0.84f + 0.16f * a
                scaleX = s
                scaleY = s
            },
            enabled = interactive && !anyPanelOpen,
            width = rightBtnSize,
            height = rightBtnSize,
            containerColor = if (queuePanelOpen) ChromeActiveFill else Color.Transparent,
            contentColor = ChromeFg,
        )
        if (!coverOnly) {
            GlyphIconButton(
                icon = "image",
                onClick = { bridge.lyrics.setCoverMode(true) },
                modifier = Modifier.offset(rightSlotX(rightSlot++), topPad).lyricTopChrome(motion, edge = 1).graphicsLayer {
                    val a = rightChromeAlpha.value
                    alpha = a
                    val s = 0.84f + 0.16f * a
                    scaleX = s
                    scaleY = s
                },
                enabled = interactive && !anyPanelOpen,
                width = rightBtnSize,
                height = rightBtnSize,
                contentColor = ChromeFg,
            )
        }
        if (showFullWidth) {
            val wide = settings.bool(FullWidthKey)
            GlyphIconButton(
                icon = if (wide) "fullscreen_exit" else "fullscreen",
                onClick = { bridge.settings.setValue(FullWidthKey, !wide) },
                modifier = Modifier.offset(rightSlotX(rightSlot++), topPad).lyricTopChrome(motion, edge = 1).graphicsLayer {
                    val a = rightChromeAlpha.value
                    alpha = a
                    val s = 0.84f + 0.16f * a
                    scaleX = s
                    scaleY = s
                },
                enabled = interactive && !anyPanelOpen,
                width = rightBtnSize,
                height = rightBtnSize,
                containerColor = if (wide) ChromeActiveFill else Color.Transparent,
                contentColor = ChromeFg,
            )
        }
        if (lyrics.songCommentsSupported) {
            GlyphIconButton(
                icon = "chat_bubble_outline",
                onClick = {
                    val next = !lyrics.songCommentsPanelOpen
                    if (next) {
                        offsetPanelOpen = false
                        queuePanelOpen = false
                        searchPanelOpen = false
                        effectsPanelOpen = false
                        posterSheetOpen = false
                    }
                    bridge.lyrics.setSongCommentsPanelOpen(next)
                },
                modifier = Modifier.offset(rightSlotX(rightSlot++), topPad).lyricTopChrome(motion, edge = 1).graphicsLayer {
                    val a = rightChromeAlpha.value
                    alpha = a
                    val s = 0.84f + 0.16f * a
                    scaleX = s
                    scaleY = s
                },
                enabled = interactive && !anyPanelOpen,
                width = rightBtnSize,
                height = rightBtnSize,
                containerColor = if (lyrics.songCommentsPanelOpen) ChromeActiveFill else Color.Transparent,
                contentColor = ChromeFg,
            )
        }
        if (showLyricSearch) {
            GlyphIconButton(
                icon = "search",
                onClick = {
                    val next = !searchPanelOpen
                    searchPanelOpen = next
                    if (next) {
                        offsetPanelOpen = false
                        queuePanelOpen = false
                        effectsPanelOpen = false
                        posterSheetOpen = false
                        if (lyrics.songCommentsPanelOpen) bridge.lyrics.setSongCommentsPanelOpen(false)
                    }
                },
                modifier = Modifier.offset(rightSlotX(rightSlot++), topPad).lyricTopChrome(motion, edge = 1).graphicsLayer {
                    val a = rightChromeAlpha.value
                    alpha = a
                    val s = 0.84f + 0.16f * a
                    scaleX = s
                    scaleY = s
                },
                enabled = interactive && !anyPanelOpen,
                width = rightBtnSize,
                height = rightBtnSize,
                containerColor = if (searchPanelOpen) ChromeActiveFill else Color.Transparent,
                contentColor = ChromeFg,
            )
        }
        if (showLyricTranslate) {
            val translateActive = lyrics.translating || (lyrics.hasTranslation && lyrics.translationVisible)
            val translateLabel = bridge.text("lyric.translate.buttonDesc")
            GlyphIconButton(
                icon = "translate",
                onClick = {
                    if (lyrics.translating) return@GlyphIconButton
                    if (lyrics.hasTranslation) {
                        val next = !lyrics.translationVisible
                        bridge.settings.setValue("lyricShowTranslation", next)
                        toasts.show(
                            bridge.text(
                                if (next) "toast.lyricTranslate.shown" else "toast.lyricTranslate.hidden",
                            ),
                        )
                    } else {
                        if (!lyrics.translationVisible) {
                            bridge.settings.setValue("lyricShowTranslation", true)
                        }
                        bridge.lyrics.toggleLyricTranslation()
                    }
                },
                onLongClick = {
                    if (lyrics.translating) return@GlyphIconButton
                    if (!lyrics.translationVisible) {
                        bridge.settings.setValue("lyricShowTranslation", true)
                    }
                    bridge.lyrics.retranslateCurrentLyrics()
                },
                loading = lyrics.translating,
                modifier = Modifier
                    .offset(rightSlotX(rightSlot++), topPad)
                    .lyricTopChrome(motion, edge = 1)
                    .graphicsLayer {
                        val a = rightChromeAlpha.value
                        alpha = a
                        val s = 0.84f + 0.16f * a
                        scaleX = s
                        scaleY = s
                    }
                    .semantics { contentDescription = translateLabel },
                enabled = interactive && !anyPanelOpen,
                width = rightBtnSize,
                height = rightBtnSize,
                containerColor = if (translateActive) ChromeActiveFill else Color.Transparent,
                contentColor = if (lyrics.hasTranslation && !lyrics.translationVisible) ChromeFgTertiary else ChromeFg,
            )
        }
        if (abLoopActive || sleepTimerActive) {
            val pillShape = RoundedCornerShape(16.dp)
            val pillsAtTop = statusPillsFitTopCenter || landscape
            val pillPosition = when {
                statusPillsFitTopCenter -> Modifier.align(Alignment.TopCenter).padding(top = topPad + 6.dp)
                landscape -> Modifier.align(Alignment.TopCenter).padding(top = topPad + 44.dp)
                else -> Modifier.align(Alignment.BottomCenter).padding(bottom = bottomInset + 136.dp)
            }
            val pillMotion = if (pillsAtTop) Modifier.lyricTopChrome(motion, edge = 0) else Modifier.lyricChrome(motion)
            Row(
                pillPosition
                    .then(pillMotion)
                    .graphicsLayer { alpha = rightChromeAlpha.value },
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (abLoopActive) {
                    Row(
                        Modifier
                            .clip(pillShape)
                            .background(Color(0x66000000), pillShape)
                            .border(1.dp, Color(0x40FFFFFF), pillShape)
                            .clickable(enabled = interactive && !anyPanelOpen) { bridge.playback.clearAbLoop() }
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicText(
                            text = bridge.text(
                                "abLoop.active",
                                Ui.formatTime(playback.abLoopStartMs),
                                Ui.formatTime(playback.abLoopEndMs),
                            ),
                            style = uiText(Ui.textMicro, bold = true, color = ChromeFg),
                            maxLines = 1,
                        )
                        Spacer(Modifier.width(6.dp))
                        BasicText(
                            text = "\u00D7",
                            style = uiText(Ui.textCaption, bold = true, color = ChromeFgSecondary),
                        )
                    }
                }
                if (sleepTimerActive) {
                    Row(
                        Modifier
                            .clip(pillShape)
                            .background(Color(0x66000000), pillShape)
                            .border(1.dp, Color(0x40FFFFFF), pillShape)
                            .clickable(enabled = interactive && !anyPanelOpen) { onSleepTimerRequested() }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Glyph("bedtime", size = 14.dp, color = ChromeFg)
                        Spacer(Modifier.width(5.dp))
                        BasicText(
                            text = if (playback.sleepTimerWaitingTrackEnd) {
                                bridge.text("sleepTimer.waitingTrackEndShort")
                            } else {
                                bridge.text("sleepTimer.remainingShort", playback.sleepTimerRemainingMinutes)
                            },
                            style = uiText(Ui.textMicro, bold = true, color = ChromeFg),
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        if (!landscape) {
            // ---- portrait title / artist ----------------------------------------------
            Column(Modifier.offset(0.dp, topPad + 42.dp).fillMaxWidth().padding(horizontal = 28.dp).lyricChrome(motion)) {
                MarqueeText(
                    text = playback.title,
                    style = uiText(Ui.textTitle1, bold = true, color = ChromeFg),
                    scrollingEnabled = marqueeEnabled,
                )
                Spacer(Modifier.height(4.dp))
                ArtistLine(bridge, playback, uiText(Ui.textBody, color = ChromeFgSecondary), centered = false, scrollingEnabled = marqueeEnabled)
            }
            // ---- portrait transport -----------------------------------------------------
            PortraitTransport(
                bridge = bridge,
                playback = playback,
                motion = motion,
                wavy = wavy,
                active = overlayActive,
                onSeek = if (interactive) ::seekRatio else null,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 28.dp, end = 28.dp, bottom = bottomInset + 12.dp)
                    .fillMaxWidth()
                    .height(120.dp),
            )
        } else {
            LandscapeChrome(
                bridge = bridge,
                playback = playback,
                motion = motion,
                coverOnly = coverOnly,
                wavy = wavy,
                vinyl = vinyl,
                pageWidth = w,
                pageHeight = h,
                onSeek = if (interactive) ::seekRatio else null,
                shown = overlayActive,
                marqueeEnabled = marqueeEnabled,
                swipeEnabled = interactive && !anyPanelOpen,
            )
            if (showWideChrome) {
                WideChrome(
                    bridge = bridge,
                    playback = playback,
                    motion = motion,
                    wavy = wavy,
                    active = overlayActive,
                    pageWidth = w,
                    marqueeEnabled = marqueeEnabled,
                    onSeek = if (interactive) ::seekRatio else null,
                    modifier = Modifier.graphicsLayer {
                        translationY = (h - 152.dp * motion.fullWidth).toPx()
                    },
                )
            }
        }
        }

        // ---- panels ------------------------------------------------------------------
        // Defer PlaybackPanelTheme past the ~300ms expand burst, then pre-mount while
        // open == false so subsequent panel opens still animate from 0f -> 1f.
        var panelsWarm by remember { mutableStateOf(false) }
        LaunchedEffect(interactive) {
            if (interactive) {
                delay(350L)
                panelsWarm = true
            } else {
                panelsWarm = false
            }
        }
        if (interactive && (panelsWarm || anyPanelOpen || panelBackdropNeeded)) {
            PlaybackPanelTheme(settings.appearance) {
                LyricOffsetPanel(
                    bridge = bridge,
                    open = offsetPanelOpen,
                    offsetMs = lyrics.lyricOffsetMs,
                    parentWidth = w,
                    topPad = topPad,
                    onDismiss = { offsetPanelOpen = false },
                    backdrop = panelBackdrop,
                    anchorX = offsetAnchorX,
                    modifier = Modifier.fillMaxSize(),
                )
                SongCommentsPanel(
                    bridge = bridge,
                    lyrics = lyrics,
                    topPad = topPad,
                    bottomInset = bottomInset,
                    onDismiss = { bridge.lyrics.setSongCommentsPanelOpen(false) },
                    backdrop = panelBackdrop,
                    anchorX = commentsAnchorX,
                    modifier = Modifier.fillMaxSize(),
                )
                LyricQueuePanel(
                    bridge = bridge,
                    open = queuePanelOpen,
                    topPad = topPad,
                    bottomInset = bottomInset,
                    onDismiss = { queuePanelOpen = false },
                    backdrop = panelBackdrop,
                    anchorX = queueAnchorX,
                    modifier = Modifier.fillMaxSize(),
                )
                LyricSearchPanel(
                    bridge = bridge,
                    lyrics = lyrics,
                    open = searchPanelOpen,
                    topPad = topPad,
                    bottomInset = bottomInset,
                    onDismiss = { searchPanelOpen = false },
                    backdrop = panelBackdrop,
                    anchorX = searchAnchorX,
                    modifier = Modifier.fillMaxSize(),
                )
                PlaybackEffectsPanel(
                    bridge = bridge,
                    playback = playback,
                    open = effectsPanelOpen,
                    canExportPoster = lyrics.lyrics.isNotEmpty(),
                    topPad = topPad,
                    bottomInset = bottomInset,
                    onOpenPoster = {
                        effectsPanelOpen = false
                        posterSheetOpen = true
                    },
                    onDismiss = { effectsPanelOpen = false },
                    backdrop = panelBackdrop,
                    anchorX = effectsAnchorX,
                    modifier = Modifier.fillMaxSize(),
                )
                LyricPosterSheet(
                    bridge = bridge,
                    playback = playback,
                    rows = lyrics.lyrics,
                    activeLyricIndex = lyrics.lyricIndex,
                    open = posterSheetOpen,
                    toasts = toasts,
                    topPad = topPad,
                    bottomInset = bottomInset,
                    onDismiss = { posterSheetOpen = false },
                    backdrop = panelBackdrop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        NoticeStack(toasts, Modifier.fillMaxSize().lyricChrome(motion), bottomInset = 24.dp)
    }
}

/** The artist line: opens the playing artist when the track has a provider identity. */
@Composable
private fun ArtistLine(
    bridge: PlayerBridge,
    playback: PlaybackState,
    style: androidx.compose.ui.text.TextStyle,
    centered: Boolean,
    scrollingEnabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val link = LocalLyricInteractive.current && canOpenArtist(playback)
    MarqueeText(
        text = playback.artist,
        style = style,
        centered = centered,
        scrollingEnabled = scrollingEnabled,
        modifier = if (!link) modifier else modifier
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = null, indication = null) { bridge.lyrics.openPlayingArtist() },
    )
}

/** Two time labels under a progress bar: position left (1Hz), duration right. */
@Composable
private fun TimeLabels(bridge: PlayerBridge, durationMs: Long, active: Boolean, modifier: Modifier) {
    val positionSec by bridge.playback.state.collectDerived { if (active) it.positionMs / 1000L else 0L }
    val style = uiText(Ui.textMicro, color = ChromeFgTertiary)
    Box(modifier.fillMaxWidth()) {
        BasicText(Ui.formatTime(positionSec * 1000L), Modifier.align(Alignment.TopStart), style = style)
        BasicText(Ui.formatTime(durationMs), Modifier.align(Alignment.TopEnd), style = style)
    }
}

/** Portrait transport band (120 tall): progress at +18, times 6 below it, transport row 8 above the bottom. */
@Composable
private fun PortraitTransport(
    bridge: PlayerBridge,
    playback: PlaybackState,
    motion: LyricMotion,
    wavy: Boolean,
    active: Boolean,
    onSeek: ((Float) -> Unit)?,
    modifier: Modifier,
) {
    val barH = if (wavy) 16.dp else 4.dp
    Box(modifier) {
        PlayerProgress(
            motion = motion,
            indeterminate = playback.loading,
            wavy = wavy,
            active = active,
            playing = playback.playing,
            modifier = Modifier.offset(0.dp, 18.dp - 10.dp).fillMaxWidth().lyricChrome(motion),
            seekSlop = 10.dp,
            onSeek = onSeek,
        )
        TimeLabels(bridge, playback.durationMs, active, Modifier.offset(0.dp, 18.dp + barH + 6.dp).lyricChrome(motion))
        LyricTransportRow(
            bridge = bridge,
            modifier = Modifier.align(Alignment.BottomStart).padding(bottom = 8.dp),
            gap = 18.dp,
        )
    }
}

/**
 * Landscape left column (`lyricLandscapeChrome`): half the page beside the lyrics or
 * the whole page in cover mode (420 ms OutBack), sliding off to the left on the
 * full-width ease and hidden once gone.
 */
@Composable
private fun LandscapeChrome(
    bridge: PlayerBridge,
    playback: PlaybackState,
    motion: LyricMotion,
    coverOnly: Boolean,
    wavy: Boolean,
    vinyl: Boolean,
    pageWidth: Dp,
    pageHeight: Dp,
    onSeek: ((Float) -> Unit)?,
    shown: Boolean,
    marqueeEnabled: Boolean,
    swipeEnabled: Boolean,
) {
    val showLeftColumn by remember(motion) { derivedStateOf { motion.fullWidth < 0.995f } }
    val targetWidth = if (coverOnly) pageWidth else pageWidth / 2
    val width by animateDpAsState(targetWidth, Ui.springSpatial(visibilityThreshold = 0.5.dp), label = "landscapeWidth")
    val targetCover = minOf(targetWidth, pageHeight, maxOf(120.dp, minOf(targetWidth - 96.dp, pageHeight - 248.dp, 360.dp)))
    val cover by animateDpAsState(targetCover, Ui.springSpatial(visibilityThreshold = 0.5.dp), label = "landscapeCover")
    if (!showLeftColumn) return
    val colW = maxOf(cover, minOf(width - 48.dp, 280.dp))
    val colH = cover + 196.dp
    val interactive = LocalLyricInteractive.current
    Box(
        Modifier
            .graphicsLayer { translationX = -width.toPx() * motion.fullWidth }
            .width(width)
            .height(pageHeight),
    ) {
        Box(Modifier.align(Alignment.Center).width(colW).height(colH)) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                PlaybackCoverImage(
                    source = playback.coverPath.ifEmpty { playback.coverUrl },
                    playing = playback.playing,
                    vinyl = vinyl,
                    lyricMotion = motion,
                    modifier = Modifier.size(cover),
                    radius = cover * LyricCoverRoundness,
                    iconSize = 64.dp,
                    animationActive = shown,
                    swipeEnabled = swipeEnabled,
                    onSwipeNext = if (interactive) bridge.playback::next else null,
                    onSwipePrev = if (interactive) bridge.playback::prev else null,
                    onTap = if (interactive) {
                        { bridge.lyrics.setCoverMode(false) }
                    } else null,
                    onDoubleTap = if (interactive) bridge.playback::toggle else null,
                    shadowAlpha = { ((lyricEase(motion.slide) - 0.2f) / 0.75f).coerceIn(0f, 1f) },
                )
                Spacer(Modifier.height(20.dp))
                MarqueeText(
                    text = playback.title,
                    style = uiText(Ui.textTitle2, bold = true, color = ChromeFg).copy(fontSize = (Ui.textTitle2.value + 2f).sp),
                    centered = true,
                    scrollingEnabled = marqueeEnabled,
                    modifier = Modifier.fillMaxWidth().lyricChrome(motion),
                )
                Spacer(Modifier.height(4.dp))
                ArtistLine(
                    bridge, playback, uiText(Ui.textCallout, color = ChromeFgSecondary), centered = true,
                    scrollingEnabled = marqueeEnabled,
                    modifier = Modifier.fillMaxWidth().lyricChrome(motion),
                )
                Spacer(Modifier.height(22.dp - 10.dp))
                PlayerProgress(
                    motion = motion,
                    indeterminate = playback.loading,
                    wavy = wavy,
                    active = shown,
                    playing = playback.playing,
                    modifier = Modifier.fillMaxWidth().lyricChrome(motion),
                    seekSlop = 10.dp,
                    onSeek = onSeek,
                )
                TimeLabels(bridge, playback.durationMs, shown, Modifier.offset(0.dp, 6.dp - 10.dp).lyricChrome(motion))
            }
            LyricTransportRow(
                bridge = bridge,
                modifier = Modifier.align(Alignment.BottomStart),
                gap = ((colW - 200.dp) / 4).coerceIn(4.dp, 18.dp),
            )
        }
    }
}

/** Full-width bottom band (`lyricWideChrome`, 152 tall): title, transport, "pos / dur" and progress. */
@Composable
private fun WideChrome(
    bridge: PlayerBridge,
    playback: PlaybackState,
    motion: LyricMotion,
    wavy: Boolean,
    active: Boolean,
    pageWidth: Dp,
    marqueeEnabled: Boolean,
    onSeek: ((Float) -> Unit)?,
    modifier: Modifier,
) {
    val titleW = maxOf(140.dp, pageWidth * 0.24f)
    Box(modifier.fillMaxWidth().height(152.dp)) {
        Column(Modifier.offset(28.dp, 18.dp).width(titleW).lyricChrome(motion)) {
            MarqueeText(
                text = playback.title,
                style = uiText(Ui.textTitle2, bold = true, color = ChromeFg),
                scrollingEnabled = marqueeEnabled,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(3.dp))
            ArtistLine(
                bridge, playback, uiText(Ui.textCallout, color = ChromeFgSecondary), centered = false,
                scrollingEnabled = marqueeEnabled,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        val rowH = lyricTransportHeight(pageWidth - 56.dp)
        LyricTransportRow(
            bridge = bridge,
            modifier = Modifier.padding(start = 28.dp, end = 28.dp, top = 16.dp),
            gap = 20.dp,
        )
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .padding(top = 16.dp, end = 28.dp)
                .height(rowH)
                .lyricChrome(motion),
            contentAlignment = Alignment.CenterEnd,
        ) {
            WideTimeLabel(bridge, playback.durationMs, active)
        }
        PlayerProgress(
            motion = motion,
            indeterminate = playback.loading,
            wavy = wavy,
            active = active,
            playing = playback.playing,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 28.dp, end = 28.dp, bottom = 30.dp - 12.dp)
                .fillMaxWidth()
                .lyricChrome(motion),
            seekSlop = 12.dp,
            onSeek = onSeek,
        )
    }
}

// Playback advances on its own frame clock. Only the progress widget observes it.
@Composable
private fun WideTimeLabel(bridge: PlayerBridge, durationMs: Long, active: Boolean) {
    val positionSec by bridge.playback.state.collectDerived { if (active) it.positionMs / 1000L else 0L }
    BasicText(
        text = Ui.formatTime(positionSec * 1000L) + " / " + Ui.formatTime(durationMs),
        style = uiText(Ui.textCaption, color = ChromeFgTertiary).copy(textAlign = TextAlign.End),
    )
}

@Composable
private fun PlayerProgress(
    motion: LyricMotion,
    indeterminate: Boolean,
    wavy: Boolean,
    active: Boolean,
    playing: Boolean,
    modifier: Modifier,
    seekSlop: Dp,
    onSeek: ((Float) -> Unit)?,
) = LyricProgress(
    progress = { motion.progress },
    indeterminate = indeterminate,
    wavy = wavy,
    modifier = modifier,
    seekSlop = seekSlop,
    active = active,
    playing = playing,
    onSeek = onSeek,
)
