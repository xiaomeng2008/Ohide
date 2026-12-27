package surf.comma.android.ui.widget

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderNode
import android.os.Build
import android.view.View
import kotlin.math.roundToInt

/**
 * Real AFK-surf/Comma liquid glass backdrop for cards (AGPL-3.0).
 *
 * Uses [GlassLayers] + [GlassSheet] (with shadow = false so cards never get double shadows
 * or dark bevels) to record [sourceView] (the live BackgroundView) in this card's exact
 * screen coordinates and run the real AGSL refraction + multi-pass frosted blur pipeline.
 *
 * Updates strictly on layout, scroll-offset change, theme/blur change, or explicit
 * [invalidateBackdrop] — zero idle GPU loop.
 */
class GlassCardView(context: Context) : View(context) {
    private val density get() = resources.displayMetrics.density
    private val layers = GlassLayers(density)
    private var sheet: GlassSheet? = null
    private val glassNode = RenderNode("ohide-glass-card")
    private val clipPath = Path()
    private val clipRect = RectF()
    private val shapeBounds = Rect()
    private val myLoc = IntArray(2)
    private val srcLoc = IntArray(2)

    private var sourceView: View? = null
    private var cornerRadiusPx: Float = 22f * density
    private var tintColor: Int = Color.TRANSPARENT
    private var lastScrollOffset: Int = Int.MIN_VALUE
    private var lastTint: Int = Color.TRANSPARENT
    private var lastNight: Boolean = isNight()
    private var dirty: Boolean = true

    init {
        setWillNotDraw(false)
    }

    private fun isNight(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    fun bind(
        source: View,
        cornerRadiusDp: Float,
        tint: Int,
        scrollOffset: Int
    ) {
        val rPx = cornerRadiusDp * density
        val night = isNight()
        val changed = sourceView !== source ||
            cornerRadiusPx != rPx ||
            lastTint != tint ||
            lastScrollOffset != scrollOffset ||
            lastNight != night
        sourceView = source
        cornerRadiusPx = rPx
        tintColor = tint
        lastTint = tint
        lastScrollOffset = scrollOffset
        if (lastNight != night) {
            lastNight = night
            sheet = null
        }
        if (changed) {
            dirty = true
            invalidate()
        }
    }

    fun invalidateBackdrop() {
        dirty = true
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        clipRect.set(0f, 0f, w.toFloat(), h.toFloat())
        clipPath.reset()
        clipPath.addRoundRect(clipRect, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW)
        dirty = true
    }

    private fun ensureSheet(w: Int, h: Int): GlassSheet? {
        if (Build.VERSION.SDK_INT < 33 || !LiquidGlass.enabled || w <= 0 || h <= 0) return null
        val s = sheet ?: GlassSheet(context, shadow = false).also { sheet = it }
        shapeBounds.set(0, 0, w, h)
        s.setShapes(GlassShape(shapeBounds, cornerRadiusPx), null, 0, 0, 0f)
        s.setTint(tintColor)
        return s
    }

    override fun draw(canvas: Canvas) {
        val w = width
        val h = height
        val src = sourceView
        val s = ensureSheet(w, h)
        if (w <= 0 || h <= 0 || src == null || s == null || !canvas.isHardwareAccelerated) {
            super.draw(canvas)
            return
        }

        if (dirty || !glassNode.hasDisplayList()) {
            getLocationOnScreen(myLoc)
            src.getLocationOnScreen(srcLoc)
            val dx = (srcLoc[0] - myLoc[0]).toFloat()
            val dy = (srcLoc[1] - myLoc[1]).toFloat()

            s.setLayers(w, h, layers)
            glassNode.setPosition(0, 0, layers.nodeWidth, layers.nodeHeight)
            val rec = glassNode.beginRecording()
            try {
                layers.record(rec, w, h, reRecordHalf = true) { target ->
                    target.save()
                    target.translate(dx, dy)
                    src.draw(target)
                    target.restore()
                }
            } finally {
                glassNode.endRecording()
            }
            glassNode.setRenderEffect(s.effect())
            dirty = false
        }

        canvas.save()
        canvas.clipPath(clipPath)
        canvas.drawRenderNode(glassNode)
        canvas.restore()
        super.draw(canvas)
    }

    override fun onDetachedFromWindow() {
        glassNode.discardDisplayList()
        sheet = null
        super.onDetachedFromWindow()
    }
}
