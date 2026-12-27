package dev.t1m3.qplayer.app.shell

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import dev.t1m3.qplayer.app.design.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import dev.t1m3.qplayer.app.components.GlyphIconButton
import dev.t1m3.qplayer.app.design.Ui
import dev.t1m3.qplayer.app.design.uiText

/**
 * The header of every drill-in route (`RouteHeader.qml`), 64 dp: a Back button, a
 * title that can fade in once the page's hero has scrolled away, right-aligned actions.
 *
 * @param titleOpacity 0..1; detail pages bind it to their scroll position.
 * @param elevated draw the background and bottom hairline once content scrolls under.
 */
@Composable
fun RouteHeader(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    titleOpacity: Float = 1f,
    elevated: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
) = RouteHeader(
    title = title,
    onBack = onBack,
    modifier = modifier,
    titleOpacityProvider = { titleOpacity },
    elevatedProvider = { elevated },
    actions = actions,
)

/**
 * Deferred overload of [RouteHeader]: reads scroll-driven [titleOpacityProvider] and
 * [elevatedProvider] inside derivedStateOf / graphicsLayer so scrolling never recomposes
 * the caller's page scope at 120 Hz.
 */
@Composable
fun RouteHeader(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    titleOpacityProvider: () -> Float = { 1f },
    elevatedProvider: () -> Boolean = { false },
    actions: @Composable RowScope.() -> Unit = {},
) {
    val colors = Ui.colors
    val isElevated by remember(elevatedProvider) { derivedStateOf { elevatedProvider() } }
    val showTitle by remember(titleOpacityProvider) { derivedStateOf { titleOpacityProvider() > 0.01f } }
    val backgroundAlpha = animateFloatAsState(if (isElevated) 1f else 0f, tween(140, easing = Ui.easeEnter))
    BoxWithConstraints(modifier.fillMaxWidth().height(Ui.headerHeight)) {
        // The 22 dp glyph is inset 9 dp in the 40 dp button: align the glyph, not the
        // button box, with the page gutter used by the content below.
        val edge = max(4.dp, Ui.gutter(maxWidth) - 9.dp)
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = backgroundAlpha.value }.background(colors.background))
        if (isElevated) {
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(1.dp).background(colors.hairline))
        }
        Row(
            Modifier.fillMaxSize().padding(start = edge, end = edge),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlyphIconButton(icon = "arrow_back", onClick = onBack)
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f).padding(end = 12.dp)) {
                if (showTitle) {
                    BasicText(
                        text = title,
                        modifier = Modifier.graphicsLayer { alpha = titleOpacityProvider() },
                        style = uiText(Ui.textTitle2, bold = true, color = colors.textPrimary),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        softWrap = false,
                    )
                }
            }
            Row(
                Modifier.height(Ui.iconButton),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
                content = actions,
            )
        }
    }
}
