package dev.t1m3.qplayer.app.shell

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import dev.t1m3.qplayer.app.components.collectDerived
import dev.t1m3.qplayer.app.design.PlaybackPanelTheme
import dev.t1m3.qplayer.app.player.LyricQueuePanel
import top.yukonga.miuix.kmp.blur.Backdrop

/**
 * The play queue drawer/sheet (`QueueSheet.qml`), unified with the lyric overlay's queue and
 * comments panels: frosted glass right drawer in landscape and bottom sheet in portrait.
 */
@Suppress("UNUSED_PARAMETER")
@Composable
fun QueueSheet(
    host: PageHost,
    open: Boolean,
    contentLeft: Dp,
    topInset: Dp,
    rightInset: Dp,
    bottomInset: Dp,
    onDismissRequest: () -> Unit,
    backdrop: Backdrop? = null,
) {
    var mounted by remember { mutableStateOf(false) }
    var sheetOpen by remember { mutableStateOf(false) }
    LaunchedEffect(open) {
        if (open) {
            if (!mounted) {
                mounted = true
                // Yield one frame with open = false so PlaybackDockedSheet plays its enter spring.
                withFrameNanos { }
            }
            sheetOpen = true
        } else {
            sheetOpen = false
        }
    }
    if (!mounted) return

    val appearance by host.bridge.settings.state.collectDerived { it.appearance }
    PlaybackPanelTheme(appearance) {
        LyricQueuePanel(
            bridge = host.bridge,
            open = sheetOpen,
            topPad = topInset,
            bottomInset = bottomInset,
            onDismiss = onDismissRequest,
            modifier = Modifier.fillMaxSize(),
            backdrop = backdrop,
        )
    }
}
