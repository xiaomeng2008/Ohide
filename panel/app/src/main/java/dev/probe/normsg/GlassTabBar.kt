package dev.probe.normsg

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.doOnLayout
import surf.comma.android.shell.TabBarLens
import surf.comma.android.ui.widget.BackdropBlurLayout
import surf.comma.android.ui.widget.GlassMark
import surf.comma.android.ui.widget.GlassShape
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController
import kotlin.math.roundToInt

/**
 * The bottom tab bar as Comma glass, laid out the way Comma's shell lays its own tab bar: the bar is a sibling
 * above the [host] that records the page. Its draw pushes the page (and the bar's glass) under itself, then the
 * icons. The glass therefore refracts whatever page content is scrolled beneath the bar, not just the wallpaper.
 *
 * A press lifts the selected tab's selection into Comma's clear lens ([TabBarLens] + [GlassLens]): a capsule
 * that rises over the bar and past its top and bottom edges, follows the finger along the bar, stretches as it
 * moves, and on release flies to the nearest tab and lands there, choosing it.
 */
class GlassTabBar(
    context: Context,
    private val host: BackdropBlurLayout,
    controller: ThemeController,
    private val selected: State<Int>,
    private val items: List<Pair<ImageVector, String>>,
    private val onSelect: (Int) -> Unit
) : FrameLayout(context) {
    private val itemWidth = 84f.px
    private val barHeight = 60f.px
    /** The selection pill resting in the bar at the chosen tab. */
    private val restW = 64f.px
    private val restH = 48f.px
    /** The lens, lifted: clearly taller than the bar, so it sticks out above and below it. */
    private val liftedW = 108f.px
    private val liftedH = 96f.px

    private var hidden = false
    private var pressing = false
    private val markBox = RectF()
    private val markList = ArrayList<GlassMark>(1)

    private val lens = TabBarLens(context) { canvas -> drawUnderLens(canvas) }.apply {
        visibility = GONE
        onChanged = { followLens() }
    }

    init {
        clipChildren = false
        clipToPadding = false
        setWillNotDraw(false)
        addView(lens, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(ComposeView(context).apply {
            setContent {
                MiuixTheme(controller = controller) {
                    Row(Modifier.width((itemWidth * items.size).toDp()).height(barHeight.toDp())) {
                        items.forEachIndexed { index, (icon, label) -> TabItem(icon, label, selected.value == index) }
                    }
                }
            }
        })
        doOnLayout { frost() }
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> frost() }
    }

    private val Float.px get() = this * resources.displayMetrics.density
    private fun Float.toDp() = (this / resources.displayMetrics.density).dp

    private fun isNight() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun itemCenter(index: Int) = itemWidth * index + itemWidth / 2f

    /** The bar's capsule in the host's coordinates; pressing it grows it a little and whitens its glass. */
    private fun frost() {
        if (width == 0 || height == 0) return
        if (hidden) {
            host.setFloatingGroup(KEY, emptyList(), 0f)
            host.setFloatingMarks(KEY, emptyList())
            return
        }
        val dx = (left - host.left).toFloat()
        val dy = (top - host.top).toFloat()
        val capsule = Rect(dx.roundToInt(), dy.roundToInt(), (dx + width).roundToInt(), (dy + height).roundToInt())
        val radius = minOf(width, height) / 2f
        host.setFloatingGroup(KEY, listOf(GlassShape(capsule, radius)), 0f)
        host.setGroupPress(KEY, 3f.px.toInt(), 8f.px.toInt(), 0f, if (isNight()) 0.07f else 0.75f)
        lens.bar.set(0f, 0f, width.toFloat(), height.toFloat())
        lens.setSizes(restW, restH, liftedW, liftedH)
        updateMarks(show = !lens.isUp)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = (itemWidth * items.size).roundToInt()
        val h = barHeight.roundToInt()
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
        )
    }

    /**
     * The selection pill that lies in the bar's glass at the chosen tab, and how it relates to the lens: while the
     * lens is lifted it is the selection, so the mark is taken out of the bar's glass and the lens carries it. Landed,
     * the lens is as flat as the selection and sits exactly where the mark goes, so the mark comes back and the lens
     * is taken away unseen.
     */
    private fun followLens() {
        if (width == 0 || hidden) return
        when {
            !lens.isUp -> updateMarks(show = true)
            lens.isLanded -> {
                updateMarks(show = true)
                lens.dismiss()
            }
            else -> updateMarks(show = false)
        }
    }

    private fun updateMarks(show: Boolean) {
        if (!show) {
            host.setFloatingMarks(KEY, emptyList())
            return
        }
        val dx = (left - host.left).toFloat()
        val dy = (top - host.top).toFloat()
        val cx = dx + itemCenter(selected.value)
        val cy = dy + height / 2f
        markBox.set(cx - restW / 2f, cy - restH / 2f, cx + restW / 2f, cy + restH / 2f)
        markList.clear()
        markList.add(GlassMark(markBox, restH / 2f, 1f))
        host.setFloatingMarks(KEY, markList.toList())
    }

    /** What lies under the lens, in this view's coordinates: the page, then the bar's own glass over it. */
    private fun drawUnderLens(canvas: Canvas) {
        canvas.save()
        canvas.translate((host.left - left).toFloat(), (host.top - top).toFloat())
        host.drawContent(canvas)
        host.drawFloating(KEY, canvas)
        canvas.restore()
    }

    /** The page through the bar (clipped to the bar's capsule), the bar's glass over it, then the lens and icons. */
    override fun draw(canvas: Canvas) {
        if (width > 0 && height > 0) {
            canvas.save()
            canvas.clipRect(0f, 0f, width.toFloat(), height.toFloat())
            canvas.translate((host.left - left).toFloat(), (host.top - top).toFloat())
            host.drawContent(canvas)
            host.drawFloating(KEY, canvas)
            canvas.restore()
        }
        super.draw(canvas)
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean = true

    private fun clampToBar(x: Float) = x.coerceIn(0f, width.toFloat())

    private fun nearestTab(x: Float) = (x / itemWidth).toInt().coerceIn(0, items.size - 1)

    override fun onTouchEvent(event: MotionEvent): Boolean {
        host.trackPress(KEY, event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                pressing = true
                // The lens lifts where the selection rests, then flies under the finger.
                lens.lift(itemCenter(selected.value))
                lens.moveTo(clampToBar(event.x))
            }
            MotionEvent.ACTION_MOVE -> if (pressing) {
                lens.moveTo(clampToBar(event.x))
            }
            MotionEvent.ACTION_UP -> if (pressing) {
                pressing = false
                val index = nearestTab(clampToBar(event.x))
                if (index != selected.value) onSelect(index)
                lens.drop(itemCenter(index))
            }
            MotionEvent.ACTION_CANCEL -> if (pressing) {
                pressing = false
                lens.drop(itemCenter(selected.value))
            }
        }
        return true
    }

    /** Scrolled away from: the bar drops out of sight and its glass goes with it; back, and it returns. */
    fun setHidden(value: Boolean) {
        if (hidden == value) return
        hidden = value
        val margin = (layoutParams as? MarginLayoutParams)?.bottomMargin ?: 0
        animate()
            .translationY(if (value) (height + margin).toFloat() else 0f)
            .setDuration(220L)
            .start()
        if (value) {
            pressing = false
            lens.dismiss()
        }
        frost()
    }

    override fun onDetachedFromWindow() {
        lens.dismiss()
        super.onDetachedFromWindow()
    }

    @Composable
    private fun TabItem(icon: ImageVector, label: String, isSelected: Boolean) {
        val tint by animateColorAsState(
            if (isSelected) MiuixTheme.colorScheme.onSurface else MiuixTheme.colorScheme.onSurfaceVariantSummary,
            label = "tabTint"
        )
        Column(
            Modifier.width(itemWidth.toDp()).height(barHeight.toDp()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(10.dp))
            Icon(imageVector = icon, contentDescription = label, modifier = Modifier.size(24.dp), tint = tint)
            Spacer(Modifier.height(6.dp))
            Text(label, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = tint)
        }
    }

    private companion object {
        const val KEY = "tabs"
    }
}