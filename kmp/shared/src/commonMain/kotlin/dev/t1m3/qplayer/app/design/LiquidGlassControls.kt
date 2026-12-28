// Apple iOS 26–inspired Liquid Glass interactive controls adapted from miuix v0.9.4
// (Copyright 2026, compose-miuix-ui contributors / Kyant0/AndroidLiquidGlass, Apache-2.0).

package dev.t1m3.qplayer.app.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.draw.innerShadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import dev.t1m3.qplayer.app.settings.rememberTabWidths
import dev.t1m3.qplayer.app.settings.tabContentWidth
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.RadioButton
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.TabRowDefaults
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.blur.highlight.BloomStroke
import top.yukonga.miuix.kmp.blur.highlight.Highlight
import top.yukonga.miuix.kmp.blur.highlight.LightPosition
import top.yukonga.miuix.kmp.blur.highlight.LightSource
import top.yukonga.miuix.kmp.blur.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import kotlin.math.abs
import kotlin.math.roundToInt

/** Global Liquid Glass & Gaussian Blur configuration provided by [QPlayerApp]. */
@Immutable
internal data class LiquidGlassConfig(
    val enabled: Boolean = false,
    val style: Int = 0, // 0 = Liquid Glass, 1 = Gaussian Blur
    val opacity: Float = 0.40f, // 0.10f..0.90f
) {
    val isLiquidGlass: Boolean get() = enabled && style == 0
    val isGaussianBlur: Boolean get() = enabled && style == 1
}

internal val LocalLiquidGlassConfig = staticCompositionLocalOf { LiquidGlassConfig() }
internal val LocalLiquidGlassOpacityOverride = staticCompositionLocalOf<MutableState<Float?>?> { null }

/** Track width of the Apple-inspired Liquid Glass switch pill. */
internal val LiquidGlassSwitchWidth: Dp = 58.dp
private val LiquidGlassSwitchHeight: Dp = 30.dp
private val LiquidGlassSwitchThumbW: Dp = 34.dp
private val LiquidGlassSwitchThumbH: Dp = 24.dp
private val LiquidGlassSwitchInset: Dp = 3.dp

private val LiquidGlassSliderThumbW: Dp = 36.dp
private val LiquidGlassSliderThumbH: Dp = 22.dp
private val LiquidGlassSliderHeight: Dp = 36.dp

private val DropletShadow = Shadow(radius = 5.dp, color = Color.Black.copy(alpha = 0.18f))
private val SegmentedShadow = Shadow(radius = 4.dp, color = Color.Black.copy(alpha = 0.10f))

internal val AppleSpecularHighlight = Highlight(
    width = 1.dp,
    style = BloomStroke(
        color = Color.White.copy(alpha = 0.22f),
        innerBlurRadius = 1.5.dp,
        primaryLight = LightSource(LightPosition(0.5f, -0.35f, -0.05f), Color.White, 1f),
        secondaryLight = LightSource(LightPosition(0.5f, 0.85f, -0.5f), Color.White, 0.45f),
        dualPeak = true,
    ),
)

private val SwitchSpring = spring<Float>(dampingRatio = 0.72f, stiffness = 460f, visibilityThreshold = 0.001f)
private val PressSpring = spring<Float>(dampingRatio = 0.65f, stiffness = 420f, visibilityThreshold = 0.001f)
private val SettleSpring = spring<Float>(dampingRatio = 0.78f, stiffness = 500f, visibilityThreshold = 0.001f)

/**
 * Adaptive switch: renders an Apple iOS 26 Liquid Glass capsule switch when Liquid Glass
 * is active and runtime shaders are supported, otherwise delegates to Miuix [Switch].
 */
@Composable
internal fun AppSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val glass = LocalLiquidGlassConfig.current
    if (!glass.enabled || !isRuntimeShaderSupported()) {
        Switch(checked = checked, onCheckedChange = onCheckedChange, modifier = modifier, enabled = enabled)
        return
    }
    LiquidGlassSwitch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        glass = glass,
        modifier = modifier,
        enabled = enabled,
    )
}

@Composable
private fun LiquidGlassSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    glass: LiquidGlassConfig,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = Ui.colors
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val latestChecked by rememberUpdatedState(checked)
    val latestOnChange by rememberUpdatedState(onCheckedChange)
    val latestEnabled by rememberUpdatedState(enabled)

    val fraction = remember { Animatable(if (checked) 1f else 0f) }
    val pressAnim = remember { Animatable(0f) }
    LaunchedEffect(checked) {
        fraction.animateTo(if (checked) 1f else 0f, SwitchSpring)
    }

    val trackOffColor = if (colors.dark) {
        Color.White.copy(alpha = (0.14f + 0.14f * glass.opacity).coerceIn(0.14f, 0.34f))
    } else {
        Color(0xFF787880).copy(alpha = (0.16f + 0.14f * glass.opacity).coerceIn(0.16f, 0.36f))
    }
    val trackOnColor = colors.accent
    val refractActive by remember { derivedStateOf { pressAnim.value > 0.005f } }
    val trackBackdrop = rememberLayerBackdrop()

    val maxTravelPx = with(density) { (LiquidGlassSwitchWidth - LiquidGlassSwitchThumbW - LiquidGlassSwitchInset * 2).toPx() }
    val insetPx = with(density) { LiquidGlassSwitchInset.toPx() }

    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()

    val pointerMod = Modifier
        .hoverable(interaction, enabled = enabled)
        .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
        .pointerInput(rtl, maxTravelPx) {
            val touchSlop = viewConfiguration.touchSlop
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (!latestEnabled || latestOnChange == null) return@awaitEachGesture
                down.consume()
                val startX = down.position.x
                val startFraction = fraction.value
                var dragging = false
                var currentFraction = startFraction
                val pressJob = scope.launch { pressAnim.animateTo(1f, PressSpring) }
                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            change.consume()
                            val next = if (dragging) currentFraction >= 0.5f else !latestChecked
                            scope.launch { fraction.animateTo(if (next) 1f else 0f, SwitchSpring) }
                            if (next != latestChecked) {
                                latestOnChange?.invoke(next)
                            }
                            break
                        }
                        val dx = change.position.x - startX
                        if (!dragging && abs(dx) > touchSlop) dragging = true
                        if (dragging && maxTravelPx > 0f) {
                            val delta = (if (rtl) -dx else dx) / maxTravelPx
                            currentFraction = (startFraction + delta).coerceIn(0f, 1f)
                            scope.launch { fraction.snapTo(currentFraction) }
                            change.consume()
                        }
                    }
                } finally {
                    pressJob.cancel()
                    scope.launch { pressAnim.animateTo(0f, SettleSpring) }
                }
            }
        }

    Box(
        modifier = modifier
            .size(LiquidGlassSwitchWidth, LiquidGlassSwitchHeight)
            .alpha(if (enabled) 1f else 0.45f)
            .semantics {
                role = Role.Switch
                toggleableState = ToggleableState(checked)
            }
            .then(pointerMod),
        contentAlignment = Alignment.CenterStart,
    ) {
        val trackRimColor = if (colors.dark) Color.White.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.36f)
        // Sibling 1: switch track, recorded into local LayerBackdrop only while pressed/dragged.
        Box(
            Modifier
                .fillMaxSize()
                .then(if (refractActive) Modifier.layerBackdrop(trackBackdrop) else Modifier)
                .clip(CircleShape)
                .background(lerp(trackOffColor, trackOnColor, fraction.value.coerceIn(0f, 1f)), CircleShape)
                .border(0.75.dp, trackRimColor, CircleShape)
                .innerShadow(CircleShape) {
                    radius = 4.dp.toPx()
                    color = Color.Black.copy(alpha = if (colors.dark) 0.22f else 0.10f)
                    alpha = 1f
                },
        )

        // Sibling 2: elongated Apple glass pill thumb. Zero shader cost when idle.
        val hoverBump = if (hovered && enabled) 0.04f else 0f
        val thumbOpacity = (0.76f + 0.22f * glass.opacity).coerceIn(0.76f, 0.98f)
        val thumbBase = Modifier
            .offset {
                val t = fraction.value.coerceIn(0f, 1f)
                val xPx = if (rtl) insetPx + (1f - t) * maxTravelPx else insetPx + t * maxTravelPx
                IntOffset(xPx.roundToInt(), 0)
            }
            .size(LiquidGlassSwitchThumbW, LiquidGlassSwitchThumbH)

        if (!refractActive) {
            Box(
                thumbBase
                    .graphicsLayer {
                        val s = 1f + hoverBump
                        scaleX = s
                        scaleY = s
                    }
                    .dropShadow(CircleShape, DropletShadow)
                    .background(Color.White.copy(alpha = thumbOpacity), CircleShape)
                    .border(0.75.dp, Color.White.copy(alpha = if (colors.dark) 0.55f else 0.88f), CircleShape),
            )
        } else {
            Box(
                thumbBase
                    .drawBackdrop(
                        backdrop = trackBackdrop,
                        shape = { CircleShape },
                        effects = {
                            val p = pressAnim.value.coerceIn(0f, 1f)
                            if (p > 0.01f) {
                                if (glass.isGaussianBlur) {
                                    blur(10.dp.toPx() * p)
                                } else {
                                    blur(1.5.dp.toPx() * p)
                                    capsuleLens(6.dp.toPx() * p, 10.dp.toPx() * p, depth = true, dispersion = 0.65f)
                                }
                            }
                        },
                        highlight = {
                            val p = pressAnim.value.coerceIn(0f, 1f)
                            if (p > 0.01f) AppleSpecularHighlight.copy(alpha = p) else null
                        },
                        layerBlock = {
                            val p = pressAnim.value.coerceIn(0f, 1.1f)
                            val velSquash = (abs(fraction.velocity) * 0.015f).coerceIn(0f, 0.14f)
                            scaleX = 1f + 0.24f * p + velSquash
                            scaleY = (1f + 0.18f * p - velSquash * 0.45f).coerceAtLeast(0.85f)
                        },
                        onDrawSurface = {
                            val p = pressAnim.value.coerceIn(0f, 1f)
                            val glassWhite = (glass.opacity * 0.24f).coerceIn(0.05f, 0.26f)
                            drawRect(Color.White.copy(alpha = lerp(thumbOpacity, glassWhite, p)))
                        },
                    )
                    .innerShadow(CircleShape) {
                        val p = pressAnim.value.coerceIn(0f, 1f)
                        radius = (5.dp.toPx() * p).coerceAtLeast(0.1f)
                        color = Color.Black.copy(alpha = 0.14f)
                        alpha = p
                    },
            )
        }
    }
}

/**
 * Adaptive slider: renders an Apple iOS 26 Liquid Glass continuous/stepped slider when Liquid Glass
 * is active and runtime shaders are supported, otherwise delegates to Miuix [Slider].
 */
@Composable
internal fun AppSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
    showKeyPoints: Boolean = false,
    keyPoints: List<Float> = emptyList(),
) {
    val glass = LocalLiquidGlassConfig.current
    if (!glass.enabled || !isRuntimeShaderSupported()) {
        Slider(
            value = value,
            onValueChange = onValueChange,
            modifier = modifier,
            enabled = enabled,
            valueRange = valueRange,
            steps = steps,
            onValueChangeFinished = onValueChangeFinished,
            showKeyPoints = showKeyPoints,
            keyPoints = keyPoints,
        )
        return
    }
    LiquidGlassSlider(
        value = value,
        onValueChange = onValueChange,
        glass = glass,
        modifier = modifier,
        enabled = enabled,
        valueRange = valueRange,
        steps = steps,
        onValueChangeFinished = onValueChangeFinished,
        showKeyPoints = showKeyPoints,
        keyPoints = keyPoints,
    )
}

@Composable
private fun LiquidGlassSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    glass: LiquidGlassConfig,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
    showKeyPoints: Boolean = false,
    keyPoints: List<Float> = emptyList(),
) {
    val colors = Ui.colors
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(1e-5f)
    val latestOnChange by rememberUpdatedState(onValueChange)
    val latestOnFinished by rememberUpdatedState(onValueChangeFinished)
    val latestEnabled by rememberUpdatedState(enabled)

    fun fractionOf(v: Float): Float = ((v - valueRange.start) / span).coerceIn(0f, 1f)
    fun snapValue(fraction: Float): Float {
        val raw = valueRange.start + fraction.coerceIn(0f, 1f) * span
        return if (steps > 0) {
            val stepSize = span / (steps + 1)
            val idx = ((raw - valueRange.start) / stepSize).roundToInt()
            (valueRange.start + idx * stepSize).coerceIn(valueRange.start, valueRange.endInclusive)
        } else {
            raw.coerceIn(valueRange.start, valueRange.endInclusive)
        }
    }

    val pressAnim = remember { Animatable(0f) }
    val rubberBand = remember { Animatable(0f) }
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(fractionOf(value)) }
    val displayFraction = if (dragging) dragFraction else fractionOf(value)

    val refractActive by remember { derivedStateOf { pressAnim.value > 0.005f } }
    val trackBackdrop = rememberLayerBackdrop()
    val thumbW = LiquidGlassSliderThumbW
    val thumbH = LiquidGlassSliderThumbH
    val thumbWPx = with(density) { thumbW.toPx() }
    var trackWidthPx by remember { mutableFloatStateOf(0f) }

    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()

    val inactiveTrackColor = if (colors.dark) {
        Color.White.copy(alpha = (0.16f + 0.14f * glass.opacity).coerceIn(0.16f, 0.34f))
    } else {
        Color(0xFF787880).copy(alpha = (0.16f + 0.14f * glass.opacity).coerceIn(0.16f, 0.34f))
    }
    val activeTrackColor = colors.accent
    val dotColor = if (colors.dark) Color.White.copy(alpha = 0.42f) else Color.Black.copy(alpha = 0.24f)

    Box(
        modifier = modifier
            .height(LiquidGlassSliderHeight)
            .alpha(if (enabled) 1f else 0.45f)
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(value, valueRange, steps)
            }
            .onSizeChanged { trackWidthPx = it.width.toFloat() }
            .hoverable(interaction, enabled = enabled)
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .pointerInput(rtl, valueRange, steps) {
                fun pointerFraction(xPx: Float): Float {
                    val travel = (trackWidthPx - thumbWPx).coerceAtLeast(1f)
                    val raw = (xPx - thumbWPx * 0.5f) / travel
                    return if (rtl) 1f - raw else raw
                }
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!latestEnabled) return@awaitEachGesture
                    down.consume()
                    dragging = true
                    val initialRaw = pointerFraction(down.position.x)
                    dragFraction = initialRaw.coerceIn(0f, 1f)
                    latestOnChange(snapValue(dragFraction))
                    val pressJob = scope.launch { pressAnim.animateTo(1f, PressSpring) }
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            change.consume()
                            val raw = pointerFraction(change.position.x)
                            dragFraction = raw.coerceIn(0f, 1f)
                            val over = when {
                                raw < 0f -> (raw * 0.35f).coerceIn(-0.18f, 0f)
                                raw > 1f -> ((raw - 1f) * 0.35f).coerceIn(0f, 0.18f)
                                else -> 0f
                            }
                            scope.launch { rubberBand.snapTo(over) }
                            latestOnChange(snapValue(dragFraction))
                        }
                        latestOnFinished?.invoke()
                    } finally {
                        dragging = false
                        pressJob.cancel()
                        scope.launch { pressAnim.animateTo(0f, SettleSpring) }
                        if (rubberBand.value != 0f) {
                            scope.launch { rubberBand.animateTo(0f, SettleSpring) }
                        }
                    }
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val travelPx = (trackWidthPx - thumbWPx).coerceAtLeast(0f)
        val thumbCenterPx = (thumbWPx * 0.5f) + (if (rtl) 1f - displayFraction else displayFraction) * travelPx

        // Sibling 1: slider track + active bar + key-point dots, recorded only while pressed.
        Canvas(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val over = rubberBand.value
                    if (over != 0f) {
                        translationX = over * 8.dp.toPx() * (if (rtl) -1f else 1f)
                        scaleX = 1f + abs(over) * 0.04f
                        scaleY = 1f - abs(over) * 0.16f
                    }
                }
                .then(if (refractActive) Modifier.layerBackdrop(trackBackdrop) else Modifier),
        ) {
            val press = pressAnim.value.coerceIn(0f, 1f)
            val trackH = (6.dp + 2.dp * press).toPx()
            val top = (size.height - trackH) * 0.5f
            val r = CornerRadius(trackH * 0.5f)
            drawRoundRect(inactiveTrackColor, Offset(0f, top), Size(size.width, trackH), r)
            val activeLeft = if (rtl) thumbCenterPx else 0f
            val activeRight = if (rtl) size.width else thumbCenterPx
            val activeW = (activeRight - activeLeft).coerceIn(0f, size.width)
            if (activeW > 0f) {
                drawRoundRect(activeTrackColor, Offset(activeLeft, top), Size(activeW, trackH), r)
            }
            if (showKeyPoints && keyPoints.isNotEmpty() && travelPx > 0f) {
                val dotRadius = 1.5.dp.toPx()
                val cy = size.height * 0.5f
                keyPoints.forEach { pt ->
                    val kf = fractionOf(pt)
                    val cx = thumbWPx * 0.5f + (if (rtl) 1f - kf else kf) * travelPx
                    drawCircle(dotColor, radius = dotRadius, center = Offset(cx, cy))
                }
            }
        }

        // Sibling 2: Apple Liquid Glass pill thumb.
        val hoverBump = if (hovered && enabled) 0.04f else 0f
        val thumbOpacity = (0.76f + 0.22f * glass.opacity).coerceIn(0.76f, 0.98f)
        val thumbMod = Modifier
            .offset {
                val over = rubberBand.value * 8.dp.toPx() * (if (rtl) -1f else 1f)
                val xPx = (if (rtl) 1f - displayFraction else displayFraction) * travelPx + over
                IntOffset(xPx.roundToInt(), 0)
            }
            .size(thumbW, thumbH)

        if (!refractActive) {
            Box(
                thumbMod
                    .graphicsLayer {
                        val s = 1f + hoverBump
                        scaleX = s
                        scaleY = s
                    }
                    .dropShadow(CircleShape, DropletShadow)
                    .background(Color.White.copy(alpha = thumbOpacity), CircleShape)
                    .border(0.75.dp, Color.White.copy(alpha = if (colors.dark) 0.55f else 0.88f), CircleShape),
            )
        } else {
            Box(
                thumbMod
                    .drawBackdrop(
                        backdrop = trackBackdrop,
                        shape = { CircleShape },
                        effects = {
                            val p = pressAnim.value.coerceIn(0f, 1f)
                            if (p > 0.01f) {
                                if (glass.isGaussianBlur) {
                                    blur(12.dp.toPx() * p)
                                } else {
                                    blur(1.5.dp.toPx() * p)
                                    capsuleLens(8.dp.toPx() * p, 14.dp.toPx() * p, depth = true, dispersion = 0.7f)
                                }
                            }
                        },
                        highlight = {
                            val p = pressAnim.value.coerceIn(0f, 1f)
                            if (p > 0.01f) AppleSpecularHighlight.copy(alpha = p) else null
                        },
                        layerBlock = {
                            val p = pressAnim.value.coerceIn(0f, 1.1f)
                            scaleX = 1f + 0.26f * p
                            scaleY = 1f + 0.22f * p
                        },
                        onDrawSurface = {
                            val p = pressAnim.value.coerceIn(0f, 1f)
                            val glassWhite = (glass.opacity * 0.20f).coerceIn(0.04f, 0.24f)
                            drawRect(Color.White.copy(alpha = lerp(thumbOpacity, glassWhite, p)))
                        },
                    )
                    .innerShadow(CircleShape) {
                        val p = pressAnim.value.coerceIn(0f, 1f)
                        radius = (5.dp.toPx() * p).coerceAtLeast(0.1f)
                        color = Color.Black.copy(alpha = 0.14f)
                        alpha = p
                    },
            )
        }
    }
}

/**
 * Adaptive radio button: renders an Apple glass circular lens indicator when Liquid Glass
 * is active and runtime shaders are supported, otherwise delegates to Miuix [RadioButton].
 */
@Composable
internal fun AppRadioButton(
    selected: Boolean,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val glass = LocalLiquidGlassConfig.current
    if (!glass.enabled || !isRuntimeShaderSupported()) {
        RadioButton(selected = selected, onClick = onClick, modifier = modifier, enabled = enabled)
        return
    }
    val colors = Ui.colors
    val dotScale by animateFloatAsState(if (selected) 1f else 0f, SwitchSpring, label = "glassRadioDot")
    val ringColor by animateColorAsState(
        if (selected) colors.accent else colors.textTertiary.copy(alpha = 0.55f),
        tween(150, easing = Ui.easeEnter),
        label = "glassRadioRing",
    )
    val fillAlpha = (0.14f + 0.35f * glass.opacity).coerceIn(0.14f, 0.52f)
    Box(
        modifier = modifier
            .size(22.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(CircleShape)
            .background(
                if (selected) colors.accent.copy(alpha = fillAlpha * 0.55f)
                else (if (colors.dark) Color.White else Color.Black).copy(alpha = fillAlpha * 0.18f),
                CircleShape,
            )
            .border(if (selected) 1.5.dp else 1.25.dp, ringColor, CircleShape)
            .then(
                if (onClick != null) {
                    Modifier
                        .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            enabled = enabled,
                            role = Role.RadioButton,
                            onClick = onClick,
                        )
                } else Modifier,
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (dotScale > 0.01f) {
            Box(
                Modifier
                    .size(10.dp)
                    .graphicsLayer {
                        scaleX = dotScale
                        scaleY = dotScale
                    }
                    .background(colors.accent, CircleShape)
                    .border(0.5.dp, Color.White.copy(alpha = 0.45f), CircleShape),
            )
        }
    }
}

/**
 * Adaptive segmented tab strip for callers using `TabRowWithContour` (e.g. LoginDialog, LibraryPage).
 */
@Composable
internal fun AppTabRow(
    tabs: List<String>,
    selectedTabIndex: Int,
    onTabSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 44.dp,
    cornerRadius: Dp = Ui.radiusSm,
) {
    val glass = LocalLiquidGlassConfig.current
    val colors = Ui.colors
    if (!glass.enabled || !isRuntimeShaderSupported()) {
        TabRowWithContour(
            tabs = tabs,
            selectedTabIndex = selectedTabIndex,
            onTabSelected = onTabSelected,
            modifier = modifier,
            colors = TabRowDefaults.tabRowColors(
                backgroundColor = colors.surfaceSunken,
                contentColor = colors.textSecondary,
                selectedBackgroundColor = colors.accentSoft,
                selectedContentColor = colors.accent,
            ),
            height = height,
            cornerRadius = cornerRadius,
        )
        return
    }
    LiquidGlassTabRow(
        tabs = tabs,
        selectedIndex = selectedTabIndex,
        onTabSelected = onTabSelected,
        glass = glass,
        modifier = modifier.height(height),
        cornerRadius = cornerRadius,
        selectedContentColor = colors.accent,
        contentColor = colors.textSecondary,
    )
}

private val SegmentedContourPadding: Dp = 4.dp
private val SegmentedTabSpacing: Dp = 4.dp

/**
 * Apple iOS 26–style Liquid Glass segmented pill bar: a translucent recessed capsule
 * with an elevated glass indicator pill that refracts tab labels as it slides/stretches.
 */
@Composable
internal fun LiquidGlassTabRow(
    tabs: List<String>,
    selectedIndex: Int,
    onTabSelected: (Int) -> Unit,
    glass: LiquidGlassConfig,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = Ui.radiusSm,
    selectedContentColor: Color = Ui.colors.accent,
    contentColor: Color = Ui.colors.textSecondary,
) {
    if (tabs.isEmpty()) return
    val colors = Ui.colors
    val widths = rememberTabWidths(tabs)
    val content = tabContentWidth(widths)
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    val indicatorX = remember { Animatable(0f) }
    val pressAnim = remember { Animatable(0f) }
    val placed = remember { booleanArrayOf(false) }
    val starts = remember(widths) {
        var x = 0.dp
        widths.map { w -> x.also { x += w + SegmentedTabSpacing } }
    }
    val valid = selectedIndex in tabs.indices
    val refractActive by remember { derivedStateOf { pressAnim.value > 0.005f || indicatorX.isRunning } }
    val trackBackdrop = rememberLayerBackdrop()

    val outerShape: Shape = CircleShape
    val thumbShape: Shape = CircleShape
    val outerAlpha = if (colors.dark) {
        (0.08f + 0.14f * glass.opacity).coerceIn(0.08f, 0.28f)
    } else {
        (0.05f + 0.12f * glass.opacity).coerceIn(0.05f, 0.22f)
    }
    val trackFill = if (colors.dark) Color.White.copy(alpha = outerAlpha) else Color.Black.copy(alpha = outerAlpha)
    val restPillFill = if (colors.dark) {
        Color.White.copy(alpha = (0.12f + 0.18f * glass.opacity).coerceIn(0.12f, 0.34f))
    } else {
        Color.White.copy(alpha = (0.64f + 0.32f * glass.opacity).coerceIn(0.64f, 0.96f))
    }

    BoxWithConstraints(modifier) {
        val rowWidth = maxWidth
        val offset = max(0.dp, (rowWidth - content) / 2)
        val isScrollable = content > rowWidth + 1.dp

        LaunchedEffect(selectedIndex, starts, rowWidth) {
            if (!valid) return@LaunchedEffect
            val target = with(density) { starts[selectedIndex].toPx() }
            if (!placed[0]) {
                placed[0] = true
                indicatorX.snapTo(target)
            } else {
                launch {
                    pressAnim.animateTo(1f, PressSpring)
                }
                indicatorX.animateTo(target, SwitchSpring)
                pressAnim.animateTo(0f, SettleSpring)
            }
        }
        LaunchedEffect(selectedIndex, starts, rowWidth) {
            if (!valid) return@LaunchedEffect
            val itemX = with(density) { (SegmentedContourPadding + starts[selectedIndex]).toPx() }
            val itemW = with(density) { widths[selectedIndex].toPx() }
            val target = (itemX - (with(density) { rowWidth.toPx() } - itemW) / 2).toInt()
                .coerceIn(0, scroll.maxValue)
            scroll.animateScrollTo(target, tween(200, easing = Ui.easeEnter))
        }

        // Outer glass contour track
        Box(
            Modifier
                .offset(x = offset)
                .width(min(rowWidth, content))
                .fillMaxHeight()
                .background(trackFill, outerShape)
                .border(0.75.dp, Color.White.copy(alpha = if (colors.dark) 0.14f else 0.38f), outerShape),
        )

        val dragModifier = if (!isScrollable) {
            val latestOnSelect by rememberUpdatedState(onTabSelected)
            Modifier.pointerInput(starts, widths, content) {
                fun indexAt(localX: Float): Int {
                    val padPx = SegmentedContourPadding.toPx()
                    val xInContent = localX - padPx
                    var best = 0
                    var bestDist = Float.MAX_VALUE
                    widths.forEachIndexed { idx, w ->
                        val startPx = starts[idx].toPx()
                        val center = startPx + w.toPx() * 0.5f
                        val dist = abs(xInContent - center)
                        if (dist < bestDist) {
                            bestDist = dist
                            best = idx
                        }
                    }
                    return best
                }
                detectHorizontalDragGestures(
                    onDragStart = { pos ->
                        scope.launch { pressAnim.animateTo(1f, PressSpring) }
                        val idx = indexAt(pos.x)
                        if (idx in tabs.indices) latestOnSelect(idx)
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val idx = indexAt(change.position.x)
                        if (idx in tabs.indices) latestOnSelect(idx)
                    },
                    onDragEnd = { scope.launch { pressAnim.animateTo(0f, SettleSpring) } },
                    onDragCancel = { scope.launch { pressAnim.animateTo(0f, SettleSpring) } },
                )
            }
        } else Modifier

        Box(Modifier.fillMaxSize().horizontalScroll(scroll)) {
            Box(
                Modifier
                    .padding(start = offset)
                    .width(content)
                    .fillMaxHeight()
                    .padding(SegmentedContourPadding)
                    .then(dragModifier),
            ) {
                if (valid && !refractActive) {
                    Box(
                        Modifier
                            .offset { IntOffset(indicatorX.value.roundToInt(), 0) }
                            .width(widths[selectedIndex])
                            .fillMaxHeight()
                            .dropShadow(thumbShape, SegmentedShadow)
                            .background(restPillFill, thumbShape)
                            .border(0.75.dp, Color.White.copy(alpha = if (colors.dark) 0.24f else 0.72f), thumbShape),
                    )
                }

                // Labels sit above the resting capsule, and feed trackBackdrop while the glass droplet slides.
                Row(
                    Modifier
                        .fillMaxHeight()
                        .then(if (refractActive) Modifier.layerBackdrop(trackBackdrop) else Modifier),
                    horizontalArrangement = Arrangement.spacedBy(SegmentedTabSpacing),
                ) {
                    tabs.forEachIndexed { index, label ->
                        val selected = index == selectedIndex
                        Box(
                            Modifier
                                .width(widths[index])
                                .fillMaxHeight()
                                .clip(thumbShape)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable(remember { MutableInteractionSource() }, indication = null) {
                                    onTabSelected(index)
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            BasicText(
                                label,
                                Modifier.padding(horizontal = 12.dp),
                                style = uiText(
                                    14.sp,
                                    color = if (selected) selectedContentColor else contentColor,
                                ).copy(
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                    textAlign = TextAlign.Center,
                                ),
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }

                if (valid && refractActive) {
                    Box(
                        Modifier
                            .offset { IntOffset(indicatorX.value.roundToInt(), 0) }
                            .width(widths[selectedIndex])
                            .fillMaxHeight()
                            .drawBackdrop(
                                backdrop = trackBackdrop,
                                shape = { thumbShape },
                                effects = {
                                    val p = pressAnim.value.coerceIn(0f, 1f)
                                    if (p > 0.01f) {
                                        if (glass.isGaussianBlur) {
                                            blur(12.dp.toPx() * p)
                                        } else {
                                            blur(2.dp.toPx() * p)
                                            capsuleLens(7.dp.toPx() * p, 11.dp.toPx() * p, depth = true, dispersion = 0.55f)
                                        }
                                    }
                                },
                                highlight = {
                                    val p = pressAnim.value.coerceIn(0f, 1f)
                                    if (p > 0.01f) AppleSpecularHighlight.copy(alpha = p * 0.85f) else null
                                },
                                layerBlock = {
                                    val p = pressAnim.value.coerceIn(0f, 1.1f)
                                    scaleX = 1f + 0.05f * p
                                    scaleY = 1f + 0.07f * p
                                },
                                onDrawSurface = {
                                    val p = pressAnim.value.coerceIn(0f, 1f)
                                    val movingAlpha = (glass.opacity * (if (colors.dark) 0.22f else 0.40f)).coerceIn(0.04f, 0.36f)
                                    drawRect(Color.White.copy(alpha = movingAlpha * p))
                                },
                            )
                            .innerShadow(thumbShape) {
                                val p = pressAnim.value.coerceIn(0f, 1f)
                                radius = (4.dp.toPx() * p).coerceAtLeast(0.1f)
                                color = Color.Black.copy(alpha = 0.12f)
                                alpha = p
                            },
                    )
                }
            }
        }
    }
}
