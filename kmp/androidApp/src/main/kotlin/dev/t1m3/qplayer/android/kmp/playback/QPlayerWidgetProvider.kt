package dev.t1m3.qplayer.android.kmp.playback

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.widget.RemoteViews
import dev.t1m3.qplayer.android.kmp.MainActivity
import dev.t1m3.qplayer.android.kmp.QPlayerKmpApplication
import dev.t1m3.qplayer.android.kmp.R
import dev.t1m3.qplayer.bridge.PlaybackSnapshot
import dev.t1m3.qplayer.util.Logger
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Home screen AppWidget showing the current track's cover, title, artist, and
 * previous / play-pause / next transport controls.
 *
 * All controller calls, bitmap scaling/rounding, and [AppWidgetManager] updates
 * run off the main thread on a single daemon worker.
 */
class QPlayerWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        if (appWidgetIds.isEmpty()) return
        val app = context.applicationContext
        val pending = goAsync()
        worker.execute {
            try {
                refreshFromLiveOrCache(app, appWidgetManager, appWidgetIds)
            } catch (t: Throwable) {
                Logger.warn("QPlayerWidgetProvider.onUpdate failed: {}", t.toString())
            } finally {
                pending.finish()
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val action = intent.action ?: return
        if (action != ACTION_PLAY_PAUSE && action != ACTION_PREV && action != ACTION_NEXT) return
        val app = context.applicationContext as? QPlayerKmpApplication ?: return
        val pending = goAsync()
        worker.execute {
            try {
                val controller = PlaybackService.getController() ?: app.bridge.controller
                if (!PlaybackService.isRunning()) {
                    app.attachPlaybackService(controller)
                }
                when (action) {
                    ACTION_PLAY_PAUSE -> controller.toggle()
                    ACTION_PREV -> controller.prev()
                    ACTION_NEXT -> controller.next()
                }
            } catch (t: Throwable) {
                Logger.warn("QPlayerWidgetProvider action {} failed: {}", action, t.toString())
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_PLAY_PAUSE = "dev.t1m3.qplayer.widget.ACTION_PLAY_PAUSE"
        const val ACTION_PREV = "dev.t1m3.qplayer.widget.ACTION_PREV"
        const val ACTION_NEXT = "dev.t1m3.qplayer.widget.ACTION_NEXT"

        private const val PREFS_NAME = "qplayer_widget_state"
        private const val KEY_TITLE = "title"
        private const val KEY_ARTIST = "artist"
        private const val COVER_DP = 56f
        private const val COVER_RADIUS_DP = 14f
        private const val MAX_COVER_PX = 192

        private val worker = Executors.newSingleThreadExecutor { task ->
            Thread(task, "qplayer-widget").apply { isDaemon = true }
        }

        // Owned exclusively by `worker`.
        private var cachedTrackId: String = ""
        private var cachedTitle: String = ""
        private var cachedArtist: String = ""
        private var cachedSourceArt: Bitmap? = null
        private var cachedRoundedArt: Bitmap? = null

        @JvmStatic
        fun updateAsync(
            context: Context,
            track: PlaybackSnapshot.TrackMetadata?,
            playing: Boolean,
            art: Bitmap?,
        ) {
            val app = context.applicationContext
            val canonicalId = track?.canonicalId().orEmpty()
            val title = track?.title().orEmpty()
            val artist = track?.artist().orEmpty()
            val hasArtwork = track?.artwork() != null
            worker.execute {
                try {
                    val manager = AppWidgetManager.getInstance(app) ?: return@execute
                    val ids = widgetIds(app, manager)
                    if (ids.isEmpty()) return@execute

                    if (canonicalId != cachedTrackId) {
                        cachedTrackId = canonicalId
                        cachedSourceArt = null
                        cachedRoundedArt = null
                    }
                    cachedTitle = title
                    cachedArtist = artist
                    saveCachedMeta(app, title, artist)

                    val coverBitmap = resolveCoverBitmap(app, hasArtwork, art)
                    pushRemoteViews(app, manager, ids, title, artist, playing, coverBitmap)
                } catch (t: Throwable) {
                    Logger.warn("QPlayerWidgetProvider.updateAsync failed: {}", t.toString())
                }
            }
        }

        @JvmStatic
        fun updateStoppedAsync(context: Context) {
            val app = context.applicationContext
            worker.execute {
                try {
                    val manager = AppWidgetManager.getInstance(app) ?: return@execute
                    val ids = widgetIds(app, manager)
                    if (ids.isEmpty()) return@execute

                    val (title, artist) = if (cachedTitle.isNotEmpty() || cachedArtist.isNotEmpty()) {
                        cachedTitle to cachedArtist
                    } else {
                        loadCachedMeta(app)
                    }
                    pushRemoteViews(app, manager, ids, title, artist, playing = false, cover = cachedRoundedArt)
                } catch (t: Throwable) {
                    Logger.warn("QPlayerWidgetProvider.updateStoppedAsync failed: {}", t.toString())
                }
            }
        }

        private fun refreshFromLiveOrCache(
            app: Context,
            manager: AppWidgetManager,
            ids: IntArray,
        ) {
            val controller = PlaybackService.getController()
            if (controller != null) {
                val snapshot = controller.playbackSnapshot()
                val track = snapshot.track()
                val playing = snapshot.playing()
                val title = track?.title().orEmpty()
                val artist = track?.artist().orEmpty()
                val canonicalId = track?.canonicalId().orEmpty()
                if (canonicalId != cachedTrackId) {
                    cachedTrackId = canonicalId
                    cachedSourceArt = null
                    cachedRoundedArt = null
                }
                cachedTitle = title
                cachedArtist = artist
                saveCachedMeta(app, title, artist)
                var cover = cachedRoundedArt
                val artwork = track?.artwork()
                if (cover == null && artwork != null) {
                    val sizePx = coverSizePx(app)
                    val decoded = decodeSampled(artwork, sizePx)
                    if (decoded != null) {
                        cover = roundBitmap(decoded, sizePx, coverRadiusPx(app))
                        cachedRoundedArt = cover
                        decoded.recycle()
                    }
                }
                pushRemoteViews(app, manager, ids, title, artist, playing, cover)
                return
            }
            val (title, artist) = loadCachedMeta(app)
            pushRemoteViews(app, manager, ids, title, artist, playing = false, cover = cachedRoundedArt)
        }

        private fun resolveCoverBitmap(app: Context, hasArtwork: Boolean, art: Bitmap?): Bitmap? {
            if (!hasArtwork) {
                cachedSourceArt = null
                cachedRoundedArt = null
                return null
            }
            if (art == null) {
                // Keep existing rounded cover for the same track while async decode runs.
                return cachedRoundedArt
            }
            if (art !== cachedSourceArt || cachedRoundedArt == null) {
                cachedSourceArt = art
                cachedRoundedArt = roundBitmap(art, coverSizePx(app), coverRadiusPx(app))
            }
            return cachedRoundedArt
        }

        private fun pushRemoteViews(
            app: Context,
            manager: AppWidgetManager,
            ids: IntArray,
            title: String,
            artist: String,
            playing: Boolean,
            cover: Bitmap?,
        ) {
            val views = RemoteViews(app.packageName, R.layout.widget_qplayer)
            val displayTitle = title.ifBlank { app.getString(R.string.widget_name) }
            val displayArtist = if (title.isBlank() && artist.isBlank()) {
                app.getString(R.string.widget_idle_subtitle)
            } else {
                artist
            }
            views.setTextViewText(R.id.widget_title, displayTitle)
            views.setTextViewText(R.id.widget_artist, displayArtist)
            if (cover != null) {
                views.setImageViewBitmap(R.id.widget_cover, cover)
            } else {
                views.setImageViewResource(R.id.widget_cover, R.drawable.widget_cover_placeholder)
            }
            views.setImageViewResource(
                R.id.widget_play_pause,
                if (playing) R.drawable.ic_overlay_pause else R.drawable.ic_overlay_play,
            )

            views.setOnClickPendingIntent(R.id.widget_root, openAppIntent(app))
            views.setOnClickPendingIntent(R.id.widget_prev, actionIntent(app, ACTION_PREV, 101))
            views.setOnClickPendingIntent(R.id.widget_play_pause, actionIntent(app, ACTION_PLAY_PAUSE, 102))
            views.setOnClickPendingIntent(R.id.widget_next, actionIntent(app, ACTION_NEXT, 103))

            manager.updateAppWidget(ids, views)
        }

        private fun widgetIds(app: Context, manager: AppWidgetManager): IntArray =
            manager.getAppWidgetIds(ComponentName(app, QPlayerWidgetProvider::class.java))

        private fun openAppIntent(app: Context): PendingIntent {
            val intent = Intent(app, MainActivity::class.java)
                .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            return PendingIntent.getActivity(
                app,
                100,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        private fun actionIntent(app: Context, action: String, requestCode: Int): PendingIntent {
            val intent = Intent(app, QPlayerWidgetProvider::class.java).setAction(action)
            return PendingIntent.getBroadcast(
                app,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        private fun coverSizePx(app: Context): Int =
            (COVER_DP * app.resources.displayMetrics.density).roundToInt().coerceIn(96, MAX_COVER_PX)

        private fun coverRadiusPx(app: Context): Float =
            COVER_RADIUS_DP * app.resources.displayMetrics.density

        private fun roundBitmap(source: Bitmap, sizePx: Int, radiusPx: Float): Bitmap {
            val out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            val matrix = Matrix()
            val scale = max(sizePx / source.width.toFloat(), sizePx / source.height.toFloat())
            val dx = (sizePx - source.width * scale) * 0.5f
            val dy = (sizePx - source.height * scale) * 0.5f
            matrix.setScale(scale, scale)
            matrix.postTranslate(dx, dy)
            shader.setLocalMatrix(matrix)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                this.shader = shader
            }
            val rect = RectF(0f, 0f, sizePx.toFloat(), sizePx.toFloat())
            canvas.drawRoundRect(rect, radiusPx, radiusPx, paint)
            return out
        }

        private fun decodeSampled(artwork: PlaybackSnapshot.Artwork, sizePx: Int): Bitmap? {
            return try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                artwork.openStream().use { BitmapFactory.decodeStream(it, null, bounds) }
                var sample = 1
                while (bounds.outWidth / sample > sizePx * 2 || bounds.outHeight / sample > sizePx * 2) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inJustDecodeBounds = false
                }
                artwork.openStream().use { BitmapFactory.decodeStream(it, null, opts) }
            } catch (_: RuntimeException) {
                null
            }
        }

        private fun saveCachedMeta(app: Context, title: String, artist: String) {
            app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_TITLE, title)
                .putString(KEY_ARTIST, artist)
                .apply()
        }

        private fun loadCachedMeta(app: Context): Pair<String, String> {
            val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return (prefs.getString(KEY_TITLE, "") ?: "") to (prefs.getString(KEY_ARTIST, "") ?: "")
        }
    }
}
