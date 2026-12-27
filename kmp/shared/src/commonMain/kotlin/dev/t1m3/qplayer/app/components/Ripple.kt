package dev.t1m3.qplayer.app.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.unit.dp
import dev.t1m3.qplayer.app.design.Ui
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** QML `Ripple.longPressMs`: the hold that counts as a long press. */
const val LongPressMs: Long = 480L

/**
 * The flat miuix state layer of the QML `Ripple` / `IconButton` / `Button`: [color] at
 * +0.06 while hovered, +0.08 while focused and +[pressedAlpha] while pressed, drawn in
 * [shape] over this node's content. Fades in 120 ms while pressed, 200 ms otherwise
 * (OutCubic), or always [durationMs] when given (IconButton uses 160).
 */
@Composable
fun Modifier.stateLayer(
    interactionSource: MutableInteractionSource,
    color: Color,
    shape: Shape = RectangleShape,
    enabled: Boolean = true,
    pressedAlpha: Float = 0.10f,
    durationMs: Int? = null,
): Modifier = this then StateLayerElement(
    interactionSource = interactionSource,
    color = color,
    shape = shape,
    enabled = enabled,
    pressedAlpha = pressedAlpha,
    durationMs = durationMs,
)

private data class StateLayerElement(
    val interactionSource: MutableInteractionSource,
    val color: Color,
    val shape: Shape,
    val enabled: Boolean,
    val pressedAlpha: Float,
    val durationMs: Int?,
) : ModifierNodeElement<StateLayerNode>() {
    override fun create(): StateLayerNode = StateLayerNode(
        interactionSource = interactionSource,
        color = color,
        shape = shape,
        enabled = enabled,
        pressedAlpha = pressedAlpha,
        durationMs = durationMs,
    )

    override fun update(node: StateLayerNode) {
        node.update(interactionSource, color, shape, enabled, pressedAlpha, durationMs)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "stateLayer"
        properties["enabled"] = enabled
    }
}

private class StateLayerNode(
    private var interactionSource: MutableInteractionSource,
    private var color: Color,
    private var shape: Shape,
    private var enabled: Boolean,
    private var pressedAlpha: Float,
    private var durationMs: Int?,
) : Modifier.Node(), DrawModifierNode {
    private val alphaAnim = Animatable(0f)
    private var collectJob: Job? = null
    private var animJob: Job? = null
    private var hovered = false
    private var pressed = false
    private var focused = false

    private var cachedOutline: Outline? = null
    private var cachedSize: Size = Size.Unspecified
    private var cachedDir: LayoutDirection? = null
    private var cachedShape: Shape? = null

    override fun onAttach() {
        startCollecting()
    }

    override fun onDetach() {
        collectJob?.cancel()
        collectJob = null
        animJob?.cancel()
        animJob = null
        hovered = false
        pressed = false
        focused = false
    }

    fun update(
        interactionSource: MutableInteractionSource,
        color: Color,
        shape: Shape,
        enabled: Boolean,
        pressedAlpha: Float,
        durationMs: Int?,
    ) {
        val sourceChanged = this.interactionSource !== interactionSource
        val targetChanged = this.enabled != enabled || this.pressedAlpha != pressedAlpha || this.durationMs != durationMs
        val visualChanged = this.color != color || this.shape != shape
        this.interactionSource = interactionSource
        this.color = color
        this.shape = shape
        this.enabled = enabled
        this.pressedAlpha = pressedAlpha
        this.durationMs = durationMs
        if (sourceChanged && isAttached) {
            hovered = false
            pressed = false
            focused = false
            startCollecting()
            animateToTarget()
        } else if (targetChanged && isAttached) {
            animateToTarget()
        }
        if (visualChanged) {
            cachedOutline = null
            if (isAttached) invalidateDraw()
        }
    }

    private fun startCollecting() {
        collectJob?.cancel()
        val source = interactionSource
        collectJob = coroutineScope.launch {
            source.interactions.collect { interaction ->
                when (interaction) {
                    is HoverInteraction.Enter -> hovered = true
                    is HoverInteraction.Exit -> hovered = false
                    is PressInteraction.Press -> pressed = true
                    is PressInteraction.Release, is PressInteraction.Cancel -> pressed = false
                    is FocusInteraction.Focus -> focused = true
                    is FocusInteraction.Unfocus -> focused = false
                    else -> return@collect
                }
                animateToTarget()
            }
        }
    }

    private fun animateToTarget() {
        val target = if (!enabled) 0f else {
            (if (hovered) 0.06f else 0f) + (if (focused) 0.08f else 0f) + (if (pressed) pressedAlpha else 0f)
        }
        if (alphaAnim.targetValue == target && (animJob?.isActive == true || alphaAnim.value == target)) return
        animJob?.cancel()
        val spec = durationMs?.let { tween<Float>(it, easing = Ui.easeEnter) }
            ?: Ui.springSnappy(visibilityThreshold = 0.001f)
        animJob = coroutineScope.launch {
            alphaAnim.animateTo(target, spec) { invalidateDraw() }
            invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        val a = alphaAnim.value
        if (a <= 0f) return
        val outline = if (cachedOutline != null && cachedSize == size && cachedDir == layoutDirection && cachedShape == shape) {
            cachedOutline!!
        } else {
            shape.createOutline(size, layoutDirection, this).also {
                cachedOutline = it
                cachedSize = size
                cachedDir = layoutDirection
                cachedShape = shape
            }
        }
        drawOutline(outline, color, alpha = a)
    }
}

/** HyperOS-style spring press feedback scaled in the draw phase without relayout. */
@Composable
fun Modifier.hyperPressScale(
    interactionSource: MutableInteractionSource,
    enabled: Boolean = true,
    pressedScale: Float = 0.96f,
    bouncy: Boolean = false,
): Modifier {
    if (!bouncy) {
        val pressed by interactionSource.collectIsPressedAsState()
        val scale = animateFloatAsState(
            targetValue = if (enabled && pressed) pressedScale else 1f,
            animationSpec = Ui.springSnappy(visibilityThreshold = 0.001f),
            label = "hyperPressScale",
        )
        return graphicsLayer {
            val s = scale.value
            scaleX = s
            scaleY = s
        }
    }

    val scale = remember(interactionSource) { Animatable(1f) }
    LaunchedEffect(interactionSource, enabled, pressedScale) {
        if (!enabled) {
            scale.snapTo(1f)
            return@LaunchedEffect
        }
        var animJob: Job? = null
        interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is PressInteraction.Press -> {
                    animJob?.cancel()
                    animJob = launch {
                        scale.animateTo(pressedScale, Ui.springSnappy(visibilityThreshold = 0.001f))
                    }
                }
                is PressInteraction.Release -> {
                    animJob?.cancel()
                    animJob = launch {
                        if (scale.value > (1f + pressedScale) * 0.5f) {
                            scale.animateTo(pressedScale, tween(55, easing = Ui.easeEnter))
                        }
                        scale.animateTo(
                            1f,
                            spring(dampingRatio = 0.56f, stiffness = 480f, visibilityThreshold = 0.001f),
                        )
                    }
                }
                is PressInteraction.Cancel -> {
                    animJob?.cancel()
                    animJob = launch {
                        scale.animateTo(1f, Ui.springSnappy(visibilityThreshold = 0.001f))
                    }
                }
            }
        }
    }
    return graphicsLayer {
        val s = scale.value
        scaleX = s
        scaleY = s
    }
}

/**
 * The pointer half of the QML `Ripple` (a MouseArea): hover, press, click, a 480 ms long
 * press that a move of more than 10 dp cancels, and the desktop right click
 * (`contextMenuRequested`, accepted only when [longPressEnabled], as the QML did).
 *
 * Press/hover are published to [interactionSource] so [stateLayer] can draw them. A press
 * that a scrolling parent takes over (it consumes the move) is cancelled without a click,
 * like a Flickable stealing a MouseArea's grab. A long press or right click does not also
 * click on release (the QML suppressed that click with `_menuArmed`).
 */
@Composable
fun Modifier.rippleGestures(
    interactionSource: MutableInteractionSource,
    enabled: Boolean = true,
    longPressEnabled: Boolean = false,
    onLongPress: (Offset) -> Unit = {},
    onContextMenu: (Offset) -> Unit = onLongPress,
    onClick: () -> Unit,
): Modifier {
    val click by rememberUpdatedState(onClick)
    val longPress by rememberUpdatedState(onLongPress)
    val contextMenu by rememberUpdatedState(onContextMenu)
    return hoverable(interactionSource, enabled).pointerInput(interactionSource, enabled, longPressEnabled) {
        if (!enabled) return@pointerInput
        val slop = 10.dp.toPx()
        awaitEachGesture {
            val down = if (longPressEnabled) awaitMenuDown() else
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
            if (currentEvent.buttons.isSecondaryPressed) {
                if (longPressEnabled) {
                    down.consume()
                    contextMenu(down.position)
                }
                return@awaitEachGesture
            }
            val press = PressInteraction.Press(down.position)
            interactionSource.tryEmit(press)
            var longFired = false
            var holdArmed = longPressEnabled
            var finished = false
            while (!finished) {
                val event = try {
                    if (holdArmed) {
                        val elapsed = currentEvent.changes.first().uptimeMillis - down.uptimeMillis
                        withTimeout((LongPressMs - elapsed).coerceAtLeast(1L)) {
                            awaitPointerEvent(PointerEventPass.Main)
                        }
                    } else {
                        awaitPointerEvent(PointerEventPass.Main)
                    }
                } catch (_: PointerEventTimeoutCancellationException) {
                    holdArmed = false
                    longFired = true
                    interactionSource.tryEmit(PressInteraction.Release(press))
                    longPress(down.position)
                    null
                }
                if (event == null) continue
                val change = event.changes.firstOrNull { it.id == down.id } ?: event.changes.first()
                if (!change.pressed) {
                    finished = true
                    if (longFired) break
                    val inside = change.position.x in 0f..size.width.toFloat() &&
                        change.position.y in 0f..size.height.toFloat()
                    if (change.isConsumed || !inside) {
                        interactionSource.tryEmit(PressInteraction.Cancel(press))
                    } else {
                        change.consume()
                        interactionSource.tryEmit(PressInteraction.Release(press))
                        click()
                    }
                } else if (change.isConsumed) {
                    // Something inside took the gesture.
                    if (!longFired) interactionSource.tryEmit(PressInteraction.Cancel(press))
                    finished = true
                } else {
                    if (holdArmed && (change.position - down.position).getDistance() > slop) holdArmed = false
                    // A scrolling parent consumes on the main pass after this node: check on the final pass.
                    val final = awaitPointerEvent(PointerEventPass.Final)
                    if (final.changes.any { it.id == down.id && it.pressed && it.isConsumed }) {
                        if (!longFired) interactionSource.tryEmit(PressInteraction.Cancel(press))
                        finished = true
                    }
                }
            }
        }
    }
}

private suspend fun AwaitPointerEventScope.awaitMenuDown(): PointerInputChange {
    // Compose Desktop's awaitFirstDown only accepts the primary mouse button.
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Main)
        val down = event.changes.firstOrNull() ?: continue
        if (down.type == PointerType.Mouse && !event.buttons.isPrimaryPressed && !event.buttons.isSecondaryPressed) continue
        if (event.changes.all { it.changedToDownIgnoreConsumed() }) return down
    }
}
