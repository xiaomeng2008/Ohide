package surf.comma.android.ui.widget

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import android.view.View

/**
 * Luminous frosted liquid glass backdrop for cards aligned to AFK-surf/Comma GlassOptics (AGPL-3.0).
 *
 * Replaces v1.3.3's discarded tempAtlas / dark flat-grey tint bug with:
 *   - Direct dual-layer sampling of [sourceView]: sharp subtle zoom (1.035x) + wide Gaussian blur
 *     (baseline 16dp scaled by the user's "玻璃模糊程度" slider, frostMix = 0.78).
 *   - Light mode: lifts black floor toward 0.52 with a warm-white (#FAFCF0) luminous frosted veil
 *     (never muddy flat grey).
 *   - Dark mode: deepens floor toward 0.125 with a matte charcoal frosted veil.
 *   - Analytical top/bottom specular sheen + crisp hairline rim stroke.
 *
 * Updates strictly on layout, scroll-offset change, blur/theme change, or explicit
 * [invalidateBackdrop] — zero idle GPU loop.
 */
class GlassCardView(context: Context) : View(context) {
    private val density get() = resources.displayMetrics.density
    private val sharpNode = RenderNode("ohide-glass-card-sharp")
    private val blurNode = RenderNode("ohide-glass-card-blur")
    private val clipPath = Path()
    private val clipRect = RectF()
    private val myLoc = IntArray(2)
    private val srcLoc = IntArray(2)

    private val veilPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.9f * density
    }

    private var sourceView: View? = null
    private var cornerRadiusPx: Float = 24f * density
    private var tintColor: Int = Color.TRANSPARENT
    private var blurStrength: Float = 0.5f
    private var lastScrollOffset: Int = Int.MIN_VALUE
    private var lastTint: Int = Color.TRANSPARENT
    private var lastBlur: Float = -1f
    private var lastNight: Boolean = isNight()
    private var lastW: Int = -1
    private var lastH: Int = -1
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
            dirty = true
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
        updateGradients(w, h, isNight())
        dirty = true
    }

    private fun updateGradients(w: Int, h: Int, night: Boolean) {
        if (w <= 0 || h <= 0) return
        lastW = w
        lastH = h
        if (night) {
            sheenPaint.shader = LinearGradient(
                0f, 0f, 0f, h.toFloat(),
                intArrayOf(
                    Color.argb(38, 255, 255, 255),
                    Color.argb(10, 255, 255, 255),
                    Color.argb(0, 255, 255, 255),
                    Color.argb(16, 255, 255, 255)
                ),
                floatArrayOf(0f, 0.16f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            rimPaint.shader = LinearGradient(
                0f, 0f, 0f, h.toFloat(),
                intArrayOf(
                    Color.argb(72, 255, 255, 255),
                    Color.argb(26, 255, 255, 255),
                    Color.argb(46, 255, 255, 255)
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        } else {
            sheenPaint.shader = LinearGradient(
                0f, 0f, 0f, h.toFloat(),
                intArrayOf(
                    Color.argb(128, 255, 255, 255),
                    Color.argb(42, 255, 255, 255),
                    Color.argb(8, 255, 255, 255),
                    Color.argb(48, 250, 252, 240)
                ),
                floatArrayOf(0f, 0.18f, 0.58f, 1f),
                Shader.TileMode.CLAMP
            )
            rimPaint.shader = LinearGradient(
                0f, 0f, 0f, h.toFloat(),
                intArrayOf(
                    Color.argb(230, 255, 255, 255),
                    Color.argb(120, 255, 255, 255),
                    Color.argb(180, 255, 255, 255)
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        }
    }

    private fun recordSource(node: RenderNode, w: Int, h: Int, src: View, dx: Float, dy: Float, zoom: Float) {
        node.setPosition(0, 0, w, h)
        val rec = node.beginRecording()
        try {
            rec.save()
            // Subtle optical magnification (1.035x) centered on the card
            rec.scale(zoom, zoom, w * 0.5f, h * 0.5f)
            rec.translate(dx, dy)
            src.draw(rec)
            rec.restore()
        } finally {
            node.endRecording()
        }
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
        if (lastW != w || lastH != h || lastNight != night || sheenPaint.shader == null) {
            lastNight = night
            updateGradients(w, h, night)
        }

        // Luminous frosted veil tuned to Comma GlassOptics:
        //   Light mode: lifts black floor with warm-white #FAFCF0 veil (never muddy flat grey)
        //   Dark mode:  sleek matte charcoal frosted tint
        val frostMix = 0.78f
        val veilAlpha = if (night) {
            (0.46f + blurStrength * 0.22f).coerceIn(0.36f, 0.72f)
        } else {
            (0.52f + blurStrength * 0.24f).coerceIn(0.42f, 0.78f)
        }
        veilPaint.color = if (night) {
            Color.argb((veilAlpha * 255f).toInt(), 26, 29, 36)
        } else {
            // Warm-white #FAFCF0 luminous glass veil
            Color.argb((veilAlpha * 255f).toInt(), 250, 252, 245)
        }

        canvas.save()
        canvas.clipPath(clipPath)

        if (src != null && Build.VERSION.SDK_INT >= 31) {
            if (dirty || !blurNode.hasDisplayList()) {
                getLocationOnScreen(myLoc)
                src.getLocationOnScreen(srcLoc)
                val dx = (srcLoc[0] - myLoc[0]).toFloat()
                val dy = (srcLoc[1] - myLoc[1]).toFloat()

                // 1) Crisp subtle-zoomed underlayer
                recordSource(sharpNode, w, h, src, dx, dy, zoom = 1.035f)
                // 2) Wide blurred backdrop (16dp baseline scaled by user's blur slider, max 36dp)
                val sigmaPx = (blurStrength * 32f * density).coerceAtLeast(0.5f)
                recordSource(blurNode, w, h, src, dx, dy, zoom = 1.035f)
                blurNode.setRenderEffect(
                    if (blurStrength > 0.01f) {
                        RenderEffect.createBlurEffect(sigmaPx, sigmaPx, Shader.TileMode.CLAMP)
                    } else {
                        null
                    }
                )
                dirty = false
            }

            // Sharp base + frostMix blurred overlay
            sharpNode.alpha = 1f
            canvas.drawRenderNode(sharpNode)
            blurNode.alpha = if (blurStrength > 0.01f) frostMix else 0f
            canvas.drawRenderNode(blurNode)
        }

        // Luminous warm-white / charcoal frosted tone lift
        canvas.drawRoundRect(clipRect, cornerRadiusPx, cornerRadiusPx, veilPaint)
        // Analytical top/bottom specular highlight
        canvas.drawRoundRect(clipRect, cornerRadiusPx, cornerRadiusPx, sheenPaint)
        // Hairline specular rim
        val halfStroke = rimPaint.strokeWidth / 2f
        canvas.drawRoundRect(
            halfStroke, halfStroke, w - halfStroke, h - halfStroke,
            cornerRadiusPx, cornerRadiusPx, rimPaint
        )
        canvas.restore()
        super.draw(canvas)
    }

    override fun onDetachedFromWindow() {
        sharpNode.discardDisplayList()
        blurNode.discardDisplayList()
        super.onDetachedFromWindow()
    }
}
