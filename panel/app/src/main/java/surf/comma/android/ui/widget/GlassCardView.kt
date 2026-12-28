package surf.comma.android.ui.widget

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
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
 * Real-time AFK-surf/Comma liquid glass backdrop for cards (AGPL-3.0).
 *
 * Reuses the exact same [GlassLayers] + [GlassSheet] AGSL refraction, translucency,
 * dispersion, and light/dark tone curve pipeline that [GlassTabBar] uses through
 * [BackdropBlurLayout], while sampling ONLY [sourceView] (BackgroundView) so there
 * is zero recursion with card text/controls and zero muddy flat-grey wash.
 *
 * Updates dynamically on layout, scroll-offset change, background transform ([bgVersion]),
 * blur slider drag, or theme change — zero idle GPU loop.
 */
class GlassCardView(context: Context) : View(context) {
    private val density get() = resources.displayMetrics.density
    private val glassNode = RenderNode("ohide-glass-card-sheet")
    private val sharpNode = RenderNode("ohide-glass-card-sharp")
    private val blurNode = RenderNode("ohide-glass-card-blur")
    private val layers = GlassLayers(density)
    private var sheet: GlassSheet? = null
    private val outputClip = Rect()
    private val clipPath = Path()
    private val clipRect = RectF()
    private val shapeBounds = Rect()
    private val myLoc = IntArray(2)
    private val srcLoc = IntArray(2)

    private val veilPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.85f * density
    }

    private var sourceView: View? = null
    private var cornerRadiusPx: Float = 24f * density
    private var tintColor: Int = Color.TRANSPARENT
    private var blurStrength: Float = 0.5f
    private var lastScrollOffset: Int = Int.MIN_VALUE
    private var lastBgVersion: Int = -1
    private var lastTint: Int = Color.TRANSPARENT
    private var lastBlur: Float = -1f
    private var lastNight: Boolean = isNight()
    private var lastW: Int = -1
    private var lastH: Int = -1
    private var sheetReady: Boolean = false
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
        scrollOffset: Int,
        bgVersion: Int = 0
    ) {
        val rPx = cornerRadiusDp * density
        val night = isNight()
        val b = blur.coerceIn(0f, 1f)
        val changed = sourceView !== source ||
            cornerRadiusPx != rPx ||
            lastTint != tint ||
            lastBlur != b ||
            lastScrollOffset != scrollOffset ||
            lastBgVersion != bgVersion ||
            lastNight != night
        sourceView = source
        cornerRadiusPx = rPx
        tintColor = tint
        blurStrength = b
        lastTint = tint
        if (lastBlur != b) {
            sheetReady = false
        }
        lastBlur = b
        lastScrollOffset = scrollOffset
        lastBgVersion = bgVersion
        if (lastNight != night) {
            lastNight = night
            sheetReady = false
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
        sheetReady = false
        dirty = true
    }

    private fun configureSheet(w: Int, h: Int, night: Boolean): GlassSheet {
        val side = minOf(w, h) / density
        val panel = GlassOptics.panel(side)
        layers.layout(w, h, panel, side)
        shapeBounds.set(0, 0, w, h)
        val glass = sheet ?: GlassSheet(context).also { sheet = it }
        glass.setShapes(GlassShape(Rect(shapeBounds), cornerRadiusPx), null, 0, 0, 0f)
        glass.setLayers(w, h, layers)
        // Drive GlassSheet optical veil directly from the user's "玻璃模糊程度" slider (0 = clear, 1 = rich frost).
        val dynamicVeil = if (night) {
            (0.04f + blurStrength * 0.28f).coerceIn(0.02f, 0.36f)
        } else {
            (0.18f + blurStrength * 0.62f).coerceIn(0.12f, 0.84f)
        }
        glass.setPressVeil(dynamicVeil)
        glass.outputClip(outputClip)
        glassNode.setPosition(0, 0, layers.nodeWidth, layers.nodeHeight)
        glassNode.clipToOutline = false
        glassNode.setRenderEffect(glass.effect())
        sheetReady = true
        return glass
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
            sheetReady = false
        }

        val pageColor = if (night) Color.rgb(16, 18, 22) else Color.rgb(245, 246, 248)
        canvas.save()
        canvas.clipPath(clipPath)

        var drewGlassSheet = false
        if (src != null && Build.VERSION.SDK_INT >= 33) {
            drewGlassSheet = runCatching {
                if (!sheetReady || sheet == null) {
                    configureSheet(w, h, night)
                }
                if (dirty || !glassNode.hasDisplayList()) {
                    getLocationOnScreen(myLoc)
                    src.getLocationOnScreen(srcLoc)
                    val dx = (srcLoc[0] - myLoc[0]).toFloat()
                    val dy = (srcLoc[1] - myLoc[1]).toFloat()
                    glassNode.setPosition(0, 0, layers.nodeWidth, layers.nodeHeight)
                    val rec = glassNode.beginRecording()
                    try {
                        layers.record(rec, w, h) { c ->
                            c.drawColor(pageColor)
                            c.save()
                            c.translate(dx, dy)
                            src.draw(c)
                            c.restore()
                        }
                    } finally {
                        glassNode.endRecording()
                    }
                    dirty = false
                }
                canvas.save()
                if (!outputClip.isEmpty) canvas.clipRect(outputClip)
                canvas.drawRenderNode(glassNode)
                canvas.restore()
                true
            }.getOrDefault(false)
        }

        if (!drewGlassSheet) {
            val frostMix = 0.78f
            val veilAlpha = if (night) {
                (0.32f + blurStrength * 0.20f).coerceIn(0.24f, 0.56f)
            } else {
                (0.42f + blurStrength * 0.22f).coerceIn(0.32f, 0.68f)
            }
            veilPaint.color = if (night) {
                Color.argb((veilAlpha * 255f).toInt(), 26, 29, 36)
            } else {
                Color.argb((veilAlpha * 255f).toInt(), 250, 252, 245)
            }
            if (src != null && Build.VERSION.SDK_INT >= 31) {
                if (dirty || !blurNode.hasDisplayList()) {
                    getLocationOnScreen(myLoc)
                    src.getLocationOnScreen(srcLoc)
                    val dx = (srcLoc[0] - myLoc[0]).toFloat()
                    val dy = (srcLoc[1] - myLoc[1]).toFloat()
                    recordSource(sharpNode, w, h, src, dx, dy, zoom = 1.035f)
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
                sharpNode.alpha = 1f
                canvas.drawRenderNode(sharpNode)
                blurNode.alpha = if (blurStrength > 0.01f) frostMix else 0f
                canvas.drawRenderNode(blurNode)
            }
            canvas.drawRoundRect(clipRect, cornerRadiusPx, cornerRadiusPx, veilPaint)
        }

        // Subtle crisp rim sheen matching GlassTabBar
        canvas.drawRoundRect(clipRect, cornerRadiusPx, cornerRadiusPx, sheenPaint)
        val halfStroke = rimPaint.strokeWidth / 2f
        canvas.drawRoundRect(
            halfStroke, halfStroke, w - halfStroke, h - halfStroke,
            cornerRadiusPx, cornerRadiusPx, rimPaint
        )
        canvas.restore()
        super.draw(canvas)
    }

    override fun onDetachedFromWindow() {
        glassNode.discardDisplayList()
        sharpNode.discardDisplayList()
        blurNode.discardDisplayList()
        super.onDetachedFromWindow()
    }
}
