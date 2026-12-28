package dev.t1m3.qplayer.app.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.innerShadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.t1m3.qplayer.app.design.AppleSpecularHighlight
import dev.t1m3.qplayer.app.design.LocalLiquidGlassConfig
import dev.t1m3.qplayer.app.design.Ui
import dev.t1m3.qplayer.app.design.capsuleLens
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.blur.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private val TrackColor = Color(0x33FFFFFF)
private val ActiveColor = Color(0xF2FFFFFF)
private val LightTrackColor = Color(0x2E262420)
private val LightActiveColor = Color(0xE6262420)
private const val TwoPi = (2 * PI).toFloat()

/** One indeterminate bar of the straight style, as fractions of the track width. */
@Stable
private class SweepBar {
    var x by mutableFloatStateOf(-1f)
    var width by mutableFloatStateOf(0f)

    fun reset() {
        x = -1f
        width = 0f
    }
}

/**
 * Lyric-page playback progress (`LyricProgress.qml`, MD3 linear progress), white on
 * the dark backdrop: track #33FFFFFF, active #F2FFFFFF.
 *
 * Straight (4 dp): a rounded fill; indeterminate runs two bars (the second delayed
 * 1000 ms) across the track over 2000 ms. Wavy (16 dp): a sine wave flowing at 1 Hz;
 * indeterminate is a half-width segment sweeping with the phase. Leaving
 * indeterminate lets the running sweep finish, then the value grows from zero over
 * 450 ms OutCubic.
 *
 * @param seekSlop extra touch height above and below the bar; the composable is
 *   that much taller on each side, with the bar centred
 * @param onSeek press and drag seek continuously to the ratio under the pointer
 */
@Composable
fun LyricProgress(
    progress: () -> Float,
    indeterminate: Boolean,
    wavy: Boolean,
    modifier: Modifier = Modifier,
    seekSlop: Dp = 0.dp,
    active: Boolean = true,
    playing: Boolean = true,
    onSeek: ((Float) -> Unit)? = null,
    lightChrome: Boolean = false,
) {
    val progressNow by rememberUpdatedState(progress)
    val indeterminateNow by rememberUpdatedState(indeterminate)
    val playingNow by rememberUpdatedState(playing)

    // Shown instead of the value while the post-loading catch-up runs.
    var catchUp by remember { mutableStateOf<Float?>(null) }
    var straightIndet by remember { mutableStateOf(false) }
    var wavyIndet by remember { mutableStateOf(indeterminate) }
    var phase by remember { mutableFloatStateOf(0f) }
    val bar1 = remember { SweepBar() }
    val bar2 = remember { SweepBar() }

    suspend fun beginDeterminateTransition() {
        val to = progressNow().coerceIn(0f, 1f)
        if (to <= 0f) {
            catchUp = null
            return
        }
        catchUp = 0f
        val begin = withFrameNanos { it }
        while (!indeterminateNow) {
            val now = withFrameNanos { it }
            val f = ((now - begin) / 450_000_000f).coerceIn(0f, 1f)
            catchUp = to * Ui.easeEnter.transform(f)
            if (f >= 1f) break
        }
        catchUp = null
    }

    suspend fun runBar(bar: SweepBar, delayMs: Long) {
        do {
            val start = withFrameNanos { it }
            while (true) {
                val t = (withFrameNanos { it } - start) / 1_000_000f - delayMs
                if (t < 0f) continue
                val f = (t / 2000f).coerceIn(0f, 1f)
                bar.x = -1f + 2f * Ui.easeMove.transform(f)
                bar.width = if (t < 1000f) {
                    0.5f * Ui.easeEnter.transform(t / 1000f)
                } else {
                    0.5f * (1f - Ui.easeLeave.transform(((t - 1000f) / 1000f).coerceIn(0f, 1f)))
                }
                if (f >= 1f) break
            }
        } while (indeterminateNow)
    }

    if (!wavy) {
        LaunchedEffect(wavy, active) {
            wavyIndet = false
            if (!active) {
                straightIndet = false
                catchUp = null
                return@LaunchedEffect
            }
            while (true) {
                snapshotFlow { indeterminateNow }.first { it }
                catchUp = null
                bar1.reset()
                bar2.reset()
                straightIndet = true
                coroutineScope {
                    launch { runBar(bar1, 0L) }
                    launch { runBar(bar2, 1000L) }
                }
                straightIndet = false
                beginDeterminateTransition()
            }
        }
    } else {
        LaunchedEffect(wavy, active) {
            straightIndet = false
            if (!active) {
                wavyIndet = indeterminateNow
                catchUp = null
                return@LaunchedEffect
            }
            wavyIndet = indeterminateNow
            var catchJob: Job? = null
            var start = 0L
            var pausedOffsetMs = 0L
            var lastPhase = phase
            while (true) {
                if (!playingNow && !indeterminateNow && !wavyIndet && catchUp == null) {
                    snapshotFlow { playingNow || indeterminateNow || wavyIndet || catchUp != null }.first { it }
                    start = 0L
                    continue
                }
                val now = withFrameNanos { it }
                if (start == 0L) {
                    start = now - pausedOffsetMs * 1_000_000L
                }
                val elapsedMs = ((now - start) / 1_000_000L) % 1000L
                pausedOffsetMs = elapsedMs
                val p = elapsedMs / 1000f * TwoPi
                phase = p
                if (indeterminateNow && !wavyIndet) {
                    catchJob?.cancel()
                    catchUp = null
                    wavyIndet = true
                }
                // At the wave's loop boundary the latched sweep returns to determinate.
                if (p < lastPhase) {
                    val was = wavyIndet
                    wavyIndet = indeterminateNow
                    if (was && !wavyIndet) catchJob = launch { beginDeterminateTransition() }
                }
                lastPhase = p
            }
        }
    }

    var pressed by remember { mutableStateOf(false) }
    val pressState = animateFloatAsState(
        if (pressed && onSeek != null) 1f else 0f,
        Ui.springSnappy(),
        label = "lyricProgressPress",
    )
    val trackPath = remember { Path() }
    val activePath = remember { Path() }
    val strokeCache = remember { WavyStrokeCache() }
    val seek by rememberUpdatedState(onSeek)
    val input = if (onSeek == null) Modifier else Modifier.pointerInput(Unit) {
        fun ratio(x: Float) = (x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            pressed = true
            try {
                seek?.invoke(ratio(down.position.x))
                while (true) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) {
                        change.consume()
                        break
                    }
                    if (change.position != change.previousPosition) seek?.invoke(ratio(change.position.x))
                    change.consume()
                }
            } finally {
                pressed = false
            }
        }
    }
    val glass = LocalLiquidGlassConfig.current
    val dropletActive by remember(glass, wavy) {
        derivedStateOf { glass.enabled && isRuntimeShaderSupported() && !wavy && pressState.value > 0.01f }
    }
    val trackBackdrop = rememberLayerBackdrop()
    val baseTrack = if (lightChrome) LightTrackColor else TrackColor
    val baseActive = if (lightChrome) LightActiveColor else ActiveColor
    val baseH = if (wavy) 16.dp else 4.dp
    BoxWithConstraints(modifier.then(input), contentAlignment = Alignment.CenterStart) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(baseH + seekSlop * 2)
                .then(if (dropletActive && !straightIndet) Modifier.layerBackdrop(trackBackdrop) else Modifier),
        ) {
            val display = catchUp ?: progress().coerceIn(0f, 1f)
            val press = pressState.value.coerceAtLeast(0f)
            if (wavy) {
                drawWavy(display, wavyIndet, phase, trackPath, activePath, strokeCache, press, baseTrack, baseActive)
            } else {
                drawStraight(display, straightIndet, bar1, bar2, trackPath, 4.dp.toPx(), press, baseTrack, baseActive)
            }
        }
        if (dropletActive && !straightIndet) {
            val knobW = 32.dp
            val knobH = 18.dp
            Box(
                Modifier
                    .offset {
                        val display = (catchUp ?: progress()).coerceIn(0f, 1f)
                        val travelPx = (maxWidth - knobW).coerceAtLeast(0.dp).toPx()
                        IntOffset((display * travelPx).roundToInt(), 0)
                    }
                    .size(knobW, knobH)
                    .drawBackdrop(
                        backdrop = trackBackdrop,
                        shape = { CircleShape },
                        effects = {
                            val p = pressState.value.coerceIn(0f, 1f)
                            if (p > 0.01f) {
                                if (glass.isGaussianBlur) {
                                    blur(10.dp.toPx() * p)
                                } else {
                                    blur(1.5.dp.toPx() * p)
                                    capsuleLens(7.dp.toPx() * p, 11.dp.toPx() * p, depth = true, dispersion = 0.65f)
                                }
                            }
                        },
                        highlight = {
                            val p = pressState.value.coerceIn(0f, 1f)
                            if (p > 0.01f) AppleSpecularHighlight.copy(alpha = p) else null
                        },
                        layerBlock = {
                            val p = pressState.value.coerceIn(0f, 1.1f)
                            val s = 0.72f + 0.42f * p
                            scaleX = s
                            scaleY = s
                            alpha = (p * 1.4f).coerceIn(0f, 1f)
                        },
                        onDrawSurface = {
                            val surfaceAlpha = (glass.opacity * 0.22f).coerceIn(0.05f, 0.26f)
                            drawRect(Color.White.copy(alpha = surfaceAlpha))
                        },
                    )
                    .innerShadow(CircleShape) {
                        val p = pressState.value.coerceIn(0f, 1f)
                        radius = (4.dp.toPx() * p).coerceAtLeast(0.1f)
                        color = Color.Black.copy(alpha = 0.14f)
                        alpha = p
                    },
            )
        }
    }
}

private fun DrawScope.drawStraight(
    display: Float,
    indet: Boolean,
    bar1: SweepBar,
    bar2: SweepBar,
    trackPath: Path,
    baseHeightPx: Float,
    press: Float,
    baseTrack: Color,
    baseActive: Color,
) {
    val w = size.width
    val h = (baseHeightPx + 6.dp.toPx() * press).coerceAtMost(size.height)
    val top = (size.height - h) / 2f
    val r = CornerRadius(h / 2f)
    val colorMix = press.coerceIn(0f, 1f)
    val trackColor = lerp(baseTrack, if (baseTrack == LightTrackColor) baseTrack else Color(0x4DFFFFFF), colorMix)
    val activeColor = lerp(baseActive, if (baseActive == LightActiveColor) baseActive else Color.White, colorMix)
    drawRoundRect(trackColor, Offset(0f, top), Size(w, h), cornerRadius = r)
    trackPath.rewind()
    trackPath.addRoundRect(RoundRect(0f, top, w, top + h, r))
    clipPath(trackPath) {
        if (!indet) {
            drawRoundRect(activeColor, Offset(0f, top), Size(w * display, h), cornerRadius = r)
        } else {
            if (bar1.width > 0f) {
                drawRoundRect(activeColor, Offset(bar1.x * w, top), Size(bar1.width * w, h), r)
            }
            if (bar2.width > 0f) {
                drawRoundRect(activeColor, Offset(bar2.x * w, top), Size(bar2.width * w, h), r)
            }
        }
    }
}

private class WavyStrokeCache {
    private var lastWidth = Float.NaN
    private var cached = Stroke(width = 1f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    fun get(width: Float): Stroke {
        if (width != lastWidth) {
            lastWidth = width
            cached = Stroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round)
        }
        return cached
    }
}

private fun DrawScope.drawWavy(
    display: Float,
    indet: Boolean,
    phase: Float,
    trackPath: Path,
    activePath: Path,
    strokeCache: WavyStrokeCache,
    press: Float,
    baseTrack: Color,
    baseActive: Color,
) {
    val dp = 1.dp.toPx()
    val lw = (4f + 3f * press) * dp
    val cy = size.height / 2f
    // Inset by half the stroke so the round caps stay inside the canvas.
    val m = lw / 2f + dp
    val x0 = m
    val x1 = size.width - m
    if (x1 <= x0) return
    val baseAmp = 4f * dp
    val amplitude = minOf(baseAmp * (1f + 0.15f * press), (size.height - lw) / 2f).coerceAtLeast(0f)
    val frequency = 0.1f / dp
    val step = 2 * dp
    val stroke = strokeCache.get(lw)
    val colorMix = press.coerceIn(0f, 1f)
    val trackColor = lerp(baseTrack, if (baseTrack == LightTrackColor) baseTrack else Color(0x4DFFFFFF), colorMix)
    val activeColor = lerp(baseActive, if (baseActive == LightActiveColor) baseActive else Color.White, colorMix)

    val dAngle = step * frequency
    val cd = cos(dAngle)
    val sd = sin(dAngle)

    if (!indet) {
        val endX = x0 + (x1 - x0) * display.coerceIn(0f, 1f)
        trackPath.rewind()
        activePath.rewind()
        var x = x0
        val a0 = x0 * frequency + phase
        var s = sin(a0)
        var c = cos(a0)
        var started = false
        var activeStarted = false
        var activeEnded = false
        while (x <= x1) {
            val y = cy + amplitude * s
            if (!started) {
                trackPath.moveTo(x, y)
                started = true
            } else {
                trackPath.lineTo(x, y)
            }
            if (x < endX) {
                if (!activeStarted) {
                    activePath.moveTo(x, y)
                    activeStarted = true
                } else {
                    activePath.lineTo(x, y)
                }
            } else if (!activeEnded && activeStarted) {
                activePath.lineTo(endX, cy + amplitude * sin(endX * frequency + phase))
                activeEnded = true
            }
            val nextS = s * cd + c * sd
            val nextC = c * cd - s * sd
            s = nextS
            c = nextC
            x += step
        }
        if (activeStarted && !activeEnded) {
            activePath.lineTo(endX, cy + amplitude * sin(endX * frequency + phase))
        }
        drawPath(trackPath, trackColor, style = stroke)
        if (activeStarted) {
            drawPath(activePath, activeColor, style = stroke)
        }
        return
    }

    fun fillWave(path: Path, from: Float, to: Float): Path {
        path.rewind()
        var x = from
        val a0 = from * frequency + phase
        var s = sin(a0)
        var c = cos(a0)
        var started = false
        while (x <= to) {
            val y = cy + amplitude * s
            if (!started) {
                path.moveTo(x, y)
                started = true
            } else {
                path.lineTo(x, y)
            }
            val nextS = s * cd + c * sd
            val nextC = c * cd - s * sd
            s = nextS
            c = nextC
            x += step
        }
        return path
    }

    drawPath(fillWave(trackPath, x0, x1), trackColor, style = stroke)
    val progress = (phase % TwoPi) / TwoPi
    val span = x1 - x0
    val barWidth = span * 0.5f
    val startX = x0 + (span + barWidth) * progress - barWidth
    val endX = startX + barWidth
    val firstX = x0 + maxOf(0f, ceil((startX - x0) / step)) * step
    drawPath(fillWave(activePath, firstX, minOf(x1, endX)), activeColor, style = stroke)
}
