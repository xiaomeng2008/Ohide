package surf.comma.android.ui.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import android.view.View

/**
 * Pure top-strong -> bottom-fade progressive backdrop blur for the top app bar.
 *
 * Samples the underlying view hierarchy directly through a GPU Gaussian blur and applies a
 * vertical alpha mask (DST_IN, 1.0 -> 0.0) with ZERO tinted/colored overlay rectangle.
 * Re-entrancy guarded so sampling a parent/host container can never recurse.
 */
class TopBarBlurView(context: Context) : View(context) {
    private val density get() = resources.displayMetrics.density
    private val blurNode = RenderNode("ohide-topbar-blur")
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
    private val myLoc = IntArray(2)
    private val srcLoc = IntArray(2)

    private var sourceView: View? = null
    private var blurStrength: Float = 0.65f
    private var scrollAlpha: Float = 0f
    private var lastScrollOffset: Int = Int.MIN_VALUE
    private var lastBlur: Float = -1f
    private var lastW: Int = -1
    private var lastH: Int = -1
    private var dirty: Boolean = true

    init {
        setWillNotDraw(false)
    }

    fun bind(source: View?, blur: Float, alpha: Float, scrollOffset: Int) {
        val b = blur.coerceIn(0f, 1f)
        val a = alpha.coerceIn(0f, 1f)
        val changed = sourceView !== source ||
            lastBlur != b ||
            lastScrollOffset != scrollOffset ||
            scrollAlpha != a
        sourceView = source
        blurStrength = b
        scrollAlpha = a
        lastBlur = b
        lastScrollOffset = scrollOffset
        if (changed) {
            dirty = true
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0 && (w != lastW || h != lastH)) {
            lastW = w
            lastH = h
            maskPaint.shader = LinearGradient(
                0f, 0f, 0f, h.toFloat(),
                intArrayOf(
                    Color.argb(255, 0, 0, 0),
                    Color.argb(235, 0, 0, 0),
                    Color.argb(145, 0, 0, 0),
                    Color.argb(40, 0, 0, 0),
                    Color.argb(0, 0, 0, 0)
                ),
                floatArrayOf(0f, 0.36f, 0.64f, 0.86f, 1f),
                Shader.TileMode.CLAMP
            )
            dirty = true
        }
    }

    override fun draw(canvas: Canvas) {
        if (inSample) return
        val w = width
        val h = height
        val src = sourceView
        val effectiveAlpha = scrollAlpha
        val sigmaPx = (blurStrength * 24f * density * effectiveAlpha)
        if (src == null || w <= 0 || h <= 0 || effectiveAlpha <= 0.01f || sigmaPx < 0.75f ||
            !canvas.isHardwareAccelerated || Build.VERSION.SDK_INT < 31
        ) {
            return
        }
        // Never draw an ancestor into our own RenderNode (prevents nested beginRecording HWUI crash).
        var p = parent
        while (p != null) {
            if (p === src) return
            p = p.parent
        }

        if (dirty || !blurNode.hasDisplayList()) {
            inSample = true
            try {
                getLocationOnScreen(myLoc)
                src.getLocationOnScreen(srcLoc)
                val dx = (srcLoc[0] - myLoc[0]).toFloat()
                val dy = (srcLoc[1] - myLoc[1]).toFloat()
                blurNode.setPosition(0, 0, w, h)
                blurNode.setRenderEffect(
                    RenderEffect.createBlurEffect(sigmaPx, sigmaPx, Shader.TileMode.CLAMP)
                )
                val rec = blurNode.beginRecording(w, h)
                try {
                    rec.save()
                    rec.translate(dx, dy)
                    src.draw(rec)
                    rec.restore()
                } finally {
                    blurNode.endRecording()
                }
                dirty = false
            } finally {
                inSample = false
            }
        }

        val save = canvas.saveLayer(0f, 0f, w.toFloat(), h.toFloat(), null)
        blurNode.alpha = effectiveAlpha
        canvas.drawRenderNode(blurNode)
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), maskPaint)
        canvas.restoreToCount(save)
    }

    override fun onDetachedFromWindow() {
        blurNode.discardDisplayList()
        super.onDetachedFromWindow()
    }

    companion object {
        @Volatile
        private var inSample: Boolean = false
    }
}
