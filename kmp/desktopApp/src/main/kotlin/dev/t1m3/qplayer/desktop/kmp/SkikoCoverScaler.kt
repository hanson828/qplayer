package dev.t1m3.qplayer.desktop.kmp

import dev.t1m3.qplayer.library.CoverScaler
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import kotlin.math.max
import kotlin.math.min

/** [CoverScaler] on Compose's own Skia binding, so the desktop app ships one Skia. */
object SkikoCoverScaler : CoverScaler {

    override fun downscale(encoded: ByteArray, vararg maxEdges: Int): Array<ByteArray?>? =
        Image.makeFromEncoded(encoded).use { full ->
            val width = full.width
            val height = full.height
            if (width <= 0 || height <= 0) return null
            val longest = max(width, height)
            val order = maxEdges.indices.sortedByDescending { maxEdges[it] }
            val out = arrayOfNulls<ByteArray>(maxEdges.size)
            var source: Image = full
            try {
                for (idx in order) {
                    val factor = min(1f, maxEdges[idx].toFloat() / longest)
                    val targetWidth = max(1, Math.round(width * factor))
                    val targetHeight = max(1, Math.round(height * factor))
                    val scaled = scaleImage(source, targetWidth, targetHeight)
                    if (source !== full) source.close()
                    source = scaled
                    out[idx] = scaled.encodeToData(EncodedImageFormat.JPEG, JPEG_QUALITY)?.use { it.bytes }
                }
            } finally {
                if (source !== full) source.close()
            }
            out
        }

    private fun scaleImage(source: Image, targetWidth: Int, targetHeight: Int): Image =
        Surface.makeRasterN32Premul(targetWidth, targetHeight).use { surface ->
            // Trilinear: box-averaged mip levels antialias the one-time shrink where a
            // single bilinear pass would skip source pixels.
            surface.canvas.drawImageRect(
                source,
                Rect.makeXYWH(0f, 0f, source.width.toFloat(), source.height.toFloat()),
                Rect.makeXYWH(0f, 0f, targetWidth.toFloat(), targetHeight.toFloat()),
                FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR),
                null,
                true,
            )
            surface.makeImageSnapshot()
        }

    private const val JPEG_QUALITY = 88
}
