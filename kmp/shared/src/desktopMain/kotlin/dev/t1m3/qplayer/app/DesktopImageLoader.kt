package dev.t1m3.qplayer.app

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import dev.t1m3.qplayer.store.AppDirs
import okio.Path.Companion.toOkioPath

/**
 * Bounds Coil 3's memory (<= 128 MB) and disk (64 MB under AppDirs cache) caches on Desktop
 * so decoded covers do not leak into java.io.tmpdir and can be trimmed when hidden to tray.
 */
fun configureDesktopCoilImageLoader() {
    val cacheDir = java.io.File(AppDirs.cacheBase(), "coil_cache")
    SingletonImageLoader.setSafe {
        ImageLoader.Builder(PlatformContext.INSTANCE)
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizeBytes(128L * 1024 * 1024)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.toOkioPath())
                    .maxSizeBytes(64L * 1024 * 1024)
                    .build()
            }
            .build()
    }
}

/** Releases decoded Coil bitmaps when the Desktop window hides to tray. */
fun trimDesktopCoilMemoryCache() {
    SingletonImageLoader.get(PlatformContext.INSTANCE).memoryCache?.clear()
}
