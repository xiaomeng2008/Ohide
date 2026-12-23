package dev.probe.normsg

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.view.View
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionExceptionervice
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicInteger

/**
 * What the glass samples: the page colour, or the user's picture centre-cropped to the page with a veil of the
 * page colour over it so the text stays readable and the glass keeps the theme's tone. The Comma layout records
 * this view; everything else is drawn above it.
 */
class BackgroundView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val scrim = Paint()
    private val matrix = Matrix()
    private var decodeExecutor: ExecutorService? = null

    @Synchronized
    private fun getOrCreateExecutor(): ExecutorService {
        val current = decodeExecutor
        if (current != null && !current.isShutdown) return current
        return Executors.newSingleThreadExecutor().also { decodeExecutor = it }
    }
    private val loadSeq = AtomicInteger(0)

    @Volatile var pageColor: Int = Color.BLACK
        set(value) {
            field = value
            scrim.color = value
            scrim.alpha = (SCRIM_ALPHA * 255).toInt()
            invalidate()
        }

    private var bitmap: Bitmap? = null

    fun loadImage(file: File?) {
        val seq = loadSeq.incrementAndGet()
        if (file == null || !file.isFile) {
            post {
                if (loadSeq.get() != seq) return@post
                setBitmapSafely(null)
            }
            return
        }
        try {
            getOrCreateExecutor().execute {
                if (loadSeq.get() != seq) return@execute
                val decoded = decode(file)
                if (loadSeq.get() != seq) {
                    if (decoded != null && !decoded.isRecycled) decoded.recycle()
                    return@execute
                }
                val posted = post {
                    if (loadSeq.get() != seq) {
                        if (decoded != null && !decoded.isRecycled) decoded.recycle()
                        return@post
                    }
                    setBitmapSafely(decoded)
                }
                if (!posted && decoded != null && !decoded.isRecycled) {
                    decoded.recycle()
                }
            }
        } catch (_: RejectedExecutionException) {
            // Detached while scheduling; ignore
        }
    }

    private fun setBitmapSafely(next: Bitmap?) {
        val prev = bitmap
        bitmap = next
        invalidate()
        if (prev != null && prev !== next && !prev.isRecycled) {
            prev.recycle()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        loadSeq.incrementAndGet()
        synchronized(this) {
            decodeExecutor?.shutdownNow()
            decodeExecutor = null
        }
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(pageColor)
        val bmp = bitmap ?: return
        if (bmp.isRecycled) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val scale = maxOf(w / bmp.width, h / bmp.height)
        matrix.reset()
        matrix.setScale(scale, scale)
        matrix.postTranslate((w - bmp.width * scale) / 2f, (h - bmp.height * scale) / 2f)
        canvas.drawBitmap(bmp, matrix, paint)
        canvas.drawRect(0f, 0f, w, h, scrim)
    }

    private fun decode(file: File?): Bitmap? {
        file ?: return null
        if (!file.isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val metrics = resources.displayMetrics
        var sample = 1
        while (bounds.outWidth / sample > metrics.widthPixels * 1.5f || bounds.outHeight / sample > metrics.heightPixels * 1.5f) sample *= 2
        return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private companion object {
        /** How much of the page colour lies over a picture: enough to read by, little enough to see it. */
        const val SCRIM_ALPHA = 0.55f
    }
}
