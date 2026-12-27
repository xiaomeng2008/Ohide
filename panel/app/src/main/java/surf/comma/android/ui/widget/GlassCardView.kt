package surf.comma.android.ui.widget

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import android.view.View

/**
 * Real AFK-surf/Comma liquid glass backdrop for cards (AGPL-3.0).
 *
 * Uses [GlassLayers] + [GlassSheet] (shadow = false) with the CORRECT ordering:
 *   1. Record [sourceView] into [layers] FIRST so [layers.nodeWidth]/[layers.nodeHeight]
 *      and every cell coordinate are populated (fixes v1.3.2's 0x0 transparent card bug).
 *   2. Pass the populated [layers] to [GlassSheet.setLayers] and apply [GlassSheet.effect].
 *   3. Layer a subtle translucent milky frosted veil + crisp specular rim whose opacity
 *      tracks [blurStrength] (0..1) so cards are unmistakably frosted liquid glass and
 *      respond visibly to the "玻璃模糊程度" slider.
 *
 * Updates strictly on layout, scroll-offset change, blur/theme change, or explicit
 * [invalidateBackdrop] — zero idle GPU loop.
 */
class GlassCardView(context: Context) : View(context) {
    private val density get() = resources.displayMetrics.density
    private val layers = GlassLayers(density)
    private var sheet: GlassSheet? = null
    private val glassNode = RenderNode("ohide-glass-card")
    private val backdropNode = RenderNode("ohide-glass-card-bg")
    private val clipPath = Path()
    private val clipRect = RectF()
    private val shapeBounds = Rect()
    private val myLoc = IntArray(2)
    private val srcLoc = IntArray(2)
    private val veilPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.85f * density
    }

    private var sourceView: View? = null
    private var cornerRadiusPx: Float = 22f * density
    private var tintColor: Int = Color.TRANSPARENT
    private var blurStrength: Float = 0.5f
    private var lastScrollOffset: Int = Int.MIN_VALUE
    private var lastTint: Int = Color.TRANSPARENT
    private var lastBlur: Float = -1f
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
        blur: Float,
        scrollOffset: Int
    ) {
        val rPx = cornerRadiusDp * density
        val night = isNight()
        val b = blur.coerceIn(0f, 1f)
        val changed = sourceView !== source ||
            cornerRadiusPx != rPx ||
            lastTint != tint ||
            lastBlur != b ||
            lastScrollOffset != scrollOffset ||
            lastNight != night
        sourceView = source
        cornerRadiusPx = rPx
        tintColor = tint
        blurStrength = b
        lastTint = tint
        lastBlur = b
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
        val night = isNight()
        if (w <= 0 || h <= 0 || !canvas.isHardwareAccelerated) {
            super.draw(canvas)
            return
        }

        // Always keep visible milky frosted material even before shader first pass
        val baseAlpha = (if (night) 0.46f else 0.58f) + blurStrength * 0.24f
        val baseColor = if (night) Color.rgb(34, 38, 46) else Color.rgb(252, 253, 255)
        veilPaint.color = Color.argb(
            (baseAlpha.coerceIn(0.32f, 0.88f) * 255f).toInt(),
            Color.red(baseColor),
            Color.green(baseColor),
            Color.blue(baseColor)
        )
        rimPaint.color = if (night) Color.argb(46, 255, 255, 255) else Color.argb(190, 255, 255, 255)

        val s = ensureSheet(w, h)
        if (src != null && s != null) {
            if (dirty || !glassNode.hasDisplayList()) {
                getLocationOnScreen(myLoc)
                src.getLocationOnScreen(srcLoc)
                val dx = (srcLoc[0] - myLoc[0]).toFloat()
                val dy = (srcLoc[1] - myLoc[1]).toFloat()

                // 1) Direct live-blurred backdrop driven by the user's "玻璃模糊程度" slider
                val sigmaPx = (blurStrength * 36f * density).coerceAtLeast(0.5f)
                backdropNode.setPosition(0, 0, w, h)
                val bgRec = backdropNode.beginRecording()
                try {
                    bgRec.save()
                    bgRec.translate(dx, dy)
                    src.draw(bgRec)
                    bgRec.restore()
                } finally {
                    backdropNode.endRecording()
                }
                backdropNode.setRenderEffect(
                    if (blurStrength > 0.01f) {
                        RenderEffect.createBlurEffect(sigmaPx, sigmaPx, Shader.TileMode.CLAMP)
                    } else {
                        null
                    }
                )

                // 2) Record into GlassLayers FIRST so nodeWidth/nodeHeight & cell rects are valid!
                val tempAtlas = RenderNode("ohide-glass-card-atlas")
                tempAtlas.setPosition(0, 0, w, h)
                val aRec = tempAtlas.beginRecording()
                try {
                    layers.record(aRec, w, h, reRecordHalf = true) { target ->
                        target.save()
                        target.translate(dx, dy)
                        src.draw(target)
                        target.restore()
                    }
                } finally {
                    tempAtlas.endRecording()
                }

                // 3) NOW populate GlassSheet with the measured layers & build glassNode effect
                s.setLayers(w, h, layers)
                val nw = layers.nodeWidth.coerceAtLeast(w)
                val nh = layers.nodeHeight.coerceAtLeast(h)
                glassNode.setPosition(0, 0, nw, nh)
                val rec = glassNode.beginRecording()
                try {
                    layers.record(rec, w, h, reRecordHalf = false) { target ->
                        target.save()
                        target.translate(dx, dy)
                        src.draw(target)
                        target.restore()
                    }
                } finally {
                    glassNode.endRecording()
                }
                glassNode.setRenderEffect(s.effect())
                tempAtlas.discardDisplayList()
                dirty = false
            }

            canvas.save()
            canvas.clipPath(clipPath)
            canvas.drawRenderNode(backdropNode)
            canvas.drawRoundRect(clipRect, cornerRadiusPx, cornerRadiusPx, veilPaint)
            canvas.drawRenderNode(glassNode)
            val halfStroke = rimPaint.strokeWidth / 2f
            canvas.drawRoundRect(
                halfStroke, halfStroke, w - halfStroke, h - halfStroke,
                cornerRadiusPx, cornerRadiusPx, rimPaint
            )
            canvas.restore()
        } else {
            canvas.save()
            canvas.clipPath(clipPath)
            canvas.drawRoundRect(clipRect, cornerRadiusPx, cornerRadiusPx, veilPaint)
            val halfStroke = rimPaint.strokeWidth / 2f
            canvas.drawRoundRect(
                halfStroke, halfStroke, w - halfStroke, h - halfStroke,
                cornerRadiusPx, cornerRadiusPx, rimPaint
            )
            canvas.restore()
        }
        super.draw(canvas)
    }

    override fun onDetachedFromWindow() {
        glassNode.discardDisplayList()
        backdropNode.discardDisplayList()
        sheet = null
        super.onDetachedFromWindow()
    }
}
