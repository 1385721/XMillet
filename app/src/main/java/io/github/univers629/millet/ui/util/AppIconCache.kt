package io.github.univers629.millet.ui.util

import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.github.univers629.millet.ui.model.AppIconSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * 异步应用图标内存缓存池（采用 GPU Hardware Bitmap 管线）。
 *
 * 在 IO 线程解码阶段直接烘焙圆角并上传至 `Bitmap.Config.HARDWARE`，同时缓存 `ImageBitmap` 包装对象，
 * 消除快速滚动时的主线程/RenderThread 纹理上传尖峰与逐帧 Stencil 裁剪开销。
 */
object AppIconCache {

    private const val CORNER_RADIUS_RATIO = 0.25f

    private class CachedIcon(
        val bitmap: Bitmap,
        val imageBitmap: ImageBitmap,
    )

    private val maxMemoryKb = (Runtime.getRuntime().maxMemory() / 1024).toInt()
    private val cacheSizeKb = (maxMemoryKb / 8).coerceAtLeast(4096)
    private val loadSemaphore = Semaphore(4)

    private val lruCache = object : LruCache<String, CachedIcon>(cacheSizeKb) {
        override fun sizeOf(key: String, value: CachedIcon): Int {
            return (value.bitmap.allocationByteCount / 1024).coerceAtLeast(1)
        }
    }

    private fun buildKey(pkg: String, uid: Int, sourceDir: String?, sizePx: Int): String =
        "$pkg:$uid:${sourceDir.orEmpty()}:$sizePx"

    private fun getCachedEntry(key: String): CachedIcon? {
        val entry = lruCache.get(key) ?: return null
        if (!entry.bitmap.isRecycled) return entry
        lruCache.remove(key)
        return null
    }

    fun getCached(source: AppIconSource, sizePx: Int): Bitmap? {
        val key = buildKey(source.packageName, source.uid, source.sourceDir, sizePx)
        return getCachedEntry(key)?.bitmap
    }

    fun getCachedImage(source: AppIconSource, sizePx: Int): ImageBitmap? {
        val key = buildKey(source.packageName, source.uid, source.sourceDir, sizePx)
        return getCachedEntry(key)?.imageBitmap
    }

    suspend fun loadIcon(context: Context, source: AppIconSource, sizePx: Int): Bitmap? {
        val appInfo = source.applicationInfo ?: return null
        return loadIconEntry(context, appInfo, sizePx)?.bitmap
    }

    suspend fun loadIconImage(context: Context, source: AppIconSource, sizePx: Int): ImageBitmap? {
        val appInfo = source.applicationInfo ?: return null
        return loadIconEntry(context, appInfo, sizePx)?.imageBitmap
    }

    /**
     * 在后台 IO 线程预热首屏可见应用图标，消除进入应用列表时的占位图闪动与并发解码抖动。
     * 仅预热有界前 [maxCount] 项且跳过已命中缓存项，不引入轮询或无界内存占用。
     */
    suspend fun prewarmIcons(
        context: Context,
        sources: List<AppIconSource>,
        sizePx: Int,
        maxCount: Int = 14,
    ) {
        if (sources.isEmpty() || sizePx <= 0 || maxCount <= 0) return
        val limit = sources.size.coerceAtMost(maxCount)
        for (i in 0 until limit) {
            val source = sources[i]
            if (getCachedImage(source, sizePx) != null) continue
            loadIconImage(context, source, sizePx)
        }
    }

    fun getCached(appInfo: ApplicationInfo, sizePx: Int): Bitmap? {
        val key = buildKey(appInfo.packageName, appInfo.uid, appInfo.sourceDir, sizePx)
        return getCachedEntry(key)?.bitmap
    }

    suspend fun loadIcon(context: Context, appInfo: ApplicationInfo, sizePx: Int): Bitmap? =
        loadIconEntry(context, appInfo, sizePx)?.bitmap

    private suspend fun loadIconEntry(
        context: Context,
        appInfo: ApplicationInfo,
        sizePx: Int,
    ): CachedIcon? {
        val key = buildKey(appInfo.packageName, appInfo.uid, appInfo.sourceDir, sizePx)
        getCachedEntry(key)?.let { return it }

        return loadSemaphore.withPermit {
            getCachedEntry(key)?.let { return@withPermit it }
            withContext(Dispatchers.IO) {
                try {
                    val pm = context.packageManager
                    val drawable = appInfo.loadIcon(pm) ?: pm.defaultActivityIcon
                    val softwareBmp = drawableToRoundedBitmap(drawable, sizePx)
                    val finalBmp = try {
                        softwareBmp.copy(Bitmap.Config.HARDWARE, false)?.also {
                            softwareBmp.recycle()
                        } ?: softwareBmp.also { it.prepareToDraw() }
                    } catch (_: Throwable) {
                        softwareBmp.also { it.prepareToDraw() }
                    }
                    val entry = CachedIcon(
                        bitmap = finalBmp,
                        imageBitmap = finalBmp.asImageBitmap(),
                    )
                    lruCache.put(key, entry)
                    entry
                } catch (_: Throwable) {
                    null
                }
            }
        }
    }

    fun evictAll() {
        lruCache.evictAll()
    }

    private fun drawableToRoundedBitmap(drawable: Drawable, sizePx: Int): Bitmap {
        val targetSize = sizePx.coerceAtLeast(1)
        val raw = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.ARGB_8888)
        return try {
            val rawCanvas = Canvas(raw)
            drawable.setBounds(0, 0, targetSize, targetSize)
            drawable.draw(rawCanvas)

            val rounded = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.ARGB_8888)
            val outCanvas = Canvas(rounded)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = BitmapShader(raw, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            }
            val radius = targetSize * CORNER_RADIUS_RATIO
            outCanvas.drawRoundRect(RectF(0f, 0f, targetSize.toFloat(), targetSize.toFloat()), radius, radius, paint)
            rounded
        } finally {
            raw.recycle()
        }
    }
}
