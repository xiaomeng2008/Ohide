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

/**
 * What the glass samples: the page colour, or the user's picture centre-cropped to the page with a veil of the
 * page colour over it so the text stays readable and the glass keeps the theme's tone. The Comma layout records
 * this view; everything else is drawn above it.
 */
class BackgroundView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val scrim = Paint()
    private val matrix = Matrix()

    @Volatile var pageColor: Int = Color.BLACK
        set(value) {
            if (field == value) return
            field = value
            val isDark = dev.probe.normsg.UiPrefs.isDark(context)
            // Keep wallpaper clearly visible in dark mode (0.36 charcoal veil instead of heavy 0.55 black veil).
            scrim.color = if (isDark) Color.rgb(16, 18, 22) else value
            scrim.alpha = ((if (isDark) DARK_SCRIM_ALPHA else LIGHT_SCRIM_ALPHA) * 255).toInt()
            snapshotVersion++
            cachedSnapshot = null
            invalidate()
        }

    private var bitmap: Bitmap? = null
    private var cachedSnapshot: Bitmap? = null
    private var cachedSnapW = 0
    private var cachedSnapH = 0
    private var cachedSnapVersion = -1
    private var snapshotVersion = 0
    private var bgScale: Float = 1f
    private var bgOffsetX: Float = 0f
    private var bgOffsetY: Float = 0f

    fun loadImage(file: File?) {
        bitmap = decode(file)
        snapshotVersion++
        cachedSnapshot = null
        invalidate()
    }

    fun setTransform(scale: Float, offsetX: Float, offsetY: Float) {
        val s = scale.coerceIn(1f, 3f)
        val ox = offsetX.coerceIn(-1f, 1f)
        val oy = offsetY.coerceIn(-1f, 1f)
        if (bgScale == s && bgOffsetX == ox && bgOffsetY == oy) return
        bgScale = s
        bgOffsetX = ox
        bgOffsetY = oy
        snapshotVersion++
        cachedSnapshot = null
        invalidate()
    }

    /**
     * Returns a cached screen-space bitmap of the cropped+scrimmed wallpaper so multiple
     * GlassCardViews can blit it in one GPU call during fast overscroll without re-running onDraw.
     */
    fun getSnapshot(): Bitmap? {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return null
        val cur = cachedSnapshot
        if (cur != null && !cur.isRecycled &&
            cachedSnapW == w && cachedSnapH == h && cachedSnapVersion == snapshotVersion
        ) {
            return cur
        }
        val sw = (w / 2).coerceAtLeast(1)
        val sh = (h / 2).coerceAtLeast(1)
        val snap = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
        val c = Canvas(snap)
        c.scale(sw.toFloat() / w, sh.toFloat() / h)
        drawBackground(c, w.toFloat(), h.toFloat())
        cachedSnapshot = snap
        cachedSnapW = w
        cachedSnapH = h
        cachedSnapVersion = snapshotVersion
        return snap
    }

    override fun onDraw(canvas: Canvas) {
        drawBackground(canvas, width.toFloat(), height.toFloat())
    }

    private fun drawBackground(canvas: Canvas, w: Float, h: Float) {
        canvas.drawColor(pageColor)
        val bmp = bitmap ?: return
        if (w <= 0f || h <= 0f) return
        val baseScale = maxOf(w / bmp.width, h / bmp.height)
        val scale = baseScale * bgScale
        val scaledW = bmp.width * scale
        val scaledH = bmp.height * scale
        val maxShiftX = ((scaledW - w) / 2f).coerceAtLeast(w * 0.25f)
        val maxShiftY = ((scaledH - h) / 2f).coerceAtLeast(h * 0.25f)
        val tx = (w - scaledW) / 2f + bgOffsetX * maxShiftX
        val ty = (h - scaledH) / 2f + bgOffsetY * maxShiftY
        matrix.reset()
        matrix.setScale(scale, scale)
        matrix.postTranslate(tx, ty)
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
        /** Light/dark veil alpha over custom wallpaper: enough contrast for text, rich visibility in dark mode. */
        const val LIGHT_SCRIM_ALPHA = 0.50f
        const val DARK_SCRIM_ALPHA = 0.34f
    }
}
