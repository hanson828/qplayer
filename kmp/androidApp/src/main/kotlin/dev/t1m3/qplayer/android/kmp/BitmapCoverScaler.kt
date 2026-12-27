package dev.t1m3.qplayer.android.kmp

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import dev.t1m3.qplayer.library.CoverScaler
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min

/**
 * [CoverScaler] on Android's bitmap stack. The decoder subsamples by powers of two
 * down to the largest requested size, then repeated halving keeps every bilinear
 * pass within 2x, which is what keeps the shrink from aliasing.
 */
object BitmapCoverScaler : CoverScaler {

    override fun downscale(encoded: ByteArray, vararg maxEdges: Int): Array<ByteArray?>? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(encoded, 0, encoded.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0) return null
        val longest = max(width, height)
        val targets = maxEdges.map { edge ->
            val factor = min(1f, edge.toFloat() / longest)
            max(1, Math.round(width * factor)) to max(1, Math.round(height * factor))
        }
        val largest = targets.maxOf { max(it.first, it.second) }
        var sample = 1
        while (longest / (sample * 2) >= largest) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(
            encoded, 0, encoded.size, BitmapFactory.Options().apply { inSampleSize = sample },
        ) ?: return null
        try {
            // Process targets from largest to smallest so smaller sizes cascade
            // from the already-downscaled bitmap instead of re-shrinking decoded.
            val order = targets.indices.sortedByDescending { max(targets[it].first, targets[it].second) }
            val out = arrayOfNulls<ByteArray>(targets.size)
            var current = decoded
            try {
                for (idx in order) {
                    val (targetWidth, targetHeight) = targets[idx]
                    val source = if (current.width >= targetWidth && current.height >= targetHeight) {
                        current
                    } else {
                        decoded
                    }
                    val scaled = shrink(source, targetWidth, targetHeight)
                    if (scaled !== current && current !== decoded) {
                        current.recycle()
                    }
                    current = scaled
                    out[idx] = ByteArrayOutputStream(32 * 1024).use { buf ->
                        if (!scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, buf)) null else buf.toByteArray()
                    }
                }
            } finally {
                if (current !== decoded) current.recycle()
            }
            return out
        } finally {
            decoded.recycle()
        }
    }

    private const val JPEG_QUALITY = 88

    private fun shrink(source: Bitmap, targetWidth: Int, targetHeight: Int): Bitmap {
        var current = source
        while (current.width / 2 >= targetWidth && current.height / 2 >= targetHeight) {
            val half = Bitmap.createScaledBitmap(current, current.width / 2, current.height / 2, true)
            if (current !== source) current.recycle()
            current = half
        }
        if (current.width == targetWidth && current.height == targetHeight) return current
        val result = Bitmap.createScaledBitmap(current, targetWidth, targetHeight, true)
        if (current !== source && current !== result) current.recycle()
        return result
    }
}
