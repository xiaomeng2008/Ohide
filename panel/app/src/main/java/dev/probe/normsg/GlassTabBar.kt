package dev.probe.normsg

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.doOnLayout
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import surf.comma.android.shell.TabBarLens
import surf.comma.android.ui.widget.BackdropBlurLayout
import surf.comma.android.ui.widget.GlassMark
import surf.comma.android.ui.widget.GlassShape
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Floating 4-tab bottom bar rendered with AFK-surf/Comma liquid glass (AGPL-3.0).
 *
 * The [host] BackdropBlurLayout wraps both BackgroundView and the scrolling ComposeView page,
 * so drawing [host.drawContent] + [host.drawFloating] here samples live scrolling content directly
 * without needing a separate offscreen copy and without self-sampling feedback.
 * No reflection is used anywhere.
 */
class GlassTabBar(
    context: Context,
    private val host: BackdropBlurLayout,
    controller: ThemeController,
    private val selectedIndex: State<Int>,
    private val items: List<Pair<ImageVector, String>>,
    private val filledItems: List<ImageVector> = items.map { it.first },
    private val onSelect: (Int) -> Unit
) : FrameLayout(context) {
    private val density get() = resources.displayMetrics.density
    private val barWidthPx: Int
        get() {
            val maxW = (resources.displayMetrics.widthPixels - 32f * density).roundToInt()
            val targetW = (348f * density).roundToInt()
            return min(maxW, targetW).coerceAtLeast((240f * density).roundToInt())
        }
    private val itemWidthPx: Float get() = barWidthPx.toFloat() / items.size.coerceAtLeast(1)
    private val barHeightPx: Float get() = 62f * density
    private val restW: Float get() = (itemWidthPx - 12f * density).coerceAtLeast(48f * density)
    private val restH: Float get() = 50f * density
    private val liftedW: Float get() = restW + 22f * density
    private val liftedH: Float get() = 74f * density

    private var hidden = false
    private var pressing = false
    private var lastSyncedSelection = -1
    private val markBox = RectF()
    private val markList = ArrayList<GlassMark>(1)
    private val capsulePath = Path()
    private val capsuleRect = RectF()
    private val hideInterpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
    private var currentDamping = 0.72f
    private var currentStiffness = 395f

    private val maxOverhangPx: Float get() = 8f * density
    private val barScaleXSpring = SpringAnimation(this, DynamicAnimation.SCALE_X, 1f).apply {
        spring = SpringForce(1f).setStiffness(420f).setDampingRatio(0.72f)
    }
    private val barScaleYSpring = SpringAnimation(this, DynamicAnimation.SCALE_Y, 1f).apply {
        spring = SpringForce(1f).setStiffness(420f).setDampingRatio(0.72f)
    }
    private val barShiftXSpring = SpringAnimation(this, DynamicAnimation.TRANSLATION_X, 0f).apply {
        spring = SpringForce(0f).setStiffness(380f).setDampingRatio(0.72f)
    }

    private val lens = TabBarLens(context) { canvas -> drawUnderLens(canvas) }.apply {
        visibility = GONE
        growth = BAR_PRESS_GROWTH
        setMaxOverhang(maxOverhangPx)
        setElasticity(UiPrefs.glassElasticity(context))
        onChanged = { followLens() }
    }

    /**
     * Updates spring elasticity (damping ratio / bounce) live while compensating stiffness
     * so base travel / settling speed stays uniform across 柔和 / 标准 / Q弹 (0..100%).
     */
    fun setElasticity(value: Float) {
        val e = value.coerceIn(0f, 1f)
        val (stiffness, damping) = UiPrefs.glassSpringParams(e)
        currentStiffness = stiffness
        currentDamping = damping
        barScaleXSpring.spring.stiffness = stiffness
        barScaleXSpring.spring.dampingRatio = damping
        barScaleYSpring.spring.stiffness = stiffness
        barScaleYSpring.spring.dampingRatio = damping
        barShiftXSpring.spring.stiffness = (stiffness * 0.92f).coerceAtLeast(260f)
        barShiftXSpring.spring.dampingRatio = damping
        lens.setElasticity(e)
    }

    private fun animateBarPress(active: Boolean, dragDeltaPx: Float = 0f) {
        val sx = if (active) 1f + BAR_PRESS_GROWTH else 1f
        val sy = if (active) 1f + BAR_PRESS_GROWTH * 0.78f else 1f
        val tx = if (active) (dragDeltaPx * 0.04f).coerceIn(-6f * density, 6f * density) else 0f
        barScaleXSpring.animateToFinalPosition(sx)
        barScaleYSpring.animateToFinalPosition(sy)
        barShiftXSpring.animateToFinalPosition(tx)
    }

    private var iconsView: ComposeView? = null

    init {
        clipChildren = false
        clipToPadding = false
        setWillNotDraw(false)
        val icons = ComposeView(context).apply {
            setContent {
                MiuixTheme(controller = controller) {
                    val cur = selectedIndex.value
                    if (cur != lastSyncedSelection && width > 0 && !lens.isUp) {
                        lastSyncedSelection = cur
                        updateMarks(show = true)
                    }
                    Row(
                        Modifier
                            .width(barWidthPx.toDp())
                            .height(barHeightPx.toDp()),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        items.forEachIndexed { index, (icon, label) ->
                            val activeIcon = filledItems.getOrElse(index) { icon }
                            TabItem(
                                icon = if (cur == index) activeIcon else icon,
                                label = label,
                                isSelected = cur == index,
                                widthDp = itemWidthPx.toDp(),
                                heightDp = barHeightPx.toDp(),
                                stiffness = currentStiffness,
                                damping = currentDamping,
                                onClick = { selectTab(index, animateHop = true) }
                            )
                        }
                    }
                }
            }
        }
        iconsView = icons
        // Icons go BELOW the lens so the lifted GlassLens AGSL shader renders over them
        // and optically refracts/disperses both the backdrop AND the crisp icons.
        addView(icons, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(lens, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        doOnLayout { frost() }
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> frost() }
    }

    private fun Int.toDp() = (this / density).dp
    private fun Float.toDp() = (this / density).dp

    private fun isNight() = UiPrefs.isDark(context)

    private fun itemCenter(index: Int) = itemWidthPx * index + itemWidthPx / 2f

    private fun selectTab(index: Int, animateHop: Boolean = false) {
        val clamped = index.coerceIn(0, items.lastIndex)
        val prev = selectedIndex.value
        if (clamped != prev) {
            onSelect(clamped)
            if (animateHop && !lens.isUp && width > 0) {
                lens.lift(itemCenter(prev))
                lens.drop(itemCenter(clamped))
            }
        }
        lastSyncedSelection = clamped
        updateMarks(show = !lens.isUp)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        capsuleRect.set(0f, 0f, w.toFloat(), h.toFloat())
        val r = minOf(w, h) / 2f
        capsulePath.reset()
        capsulePath.addRoundRect(capsuleRect, r, r, Path.Direction.CW)
    }

    private fun frost() {
        if (width == 0 || height == 0) return
        val dx = left + translationX - host.left
        val dy = top + translationY - host.top
        val capsule = Rect(dx.roundToInt(), dy.roundToInt(), (dx + width).roundToInt(), (dy + height).roundToInt())
        val radius = minOf(width, height) / 2f
        host.setFloatingGroup(KEY, listOf(GlassShape(capsule, radius)), 0f)
        host.setGroupPress(
            KEY,
            (3f * density).toInt(),
            (7f * density).toInt(),
            0f,
            if (isNight()) 0.125f else 0.78f
        )
        lens.bar.set(0f, 0f, width.toFloat(), height.toFloat())
        lens.setSizes(restW, restH, liftedW, liftedH)
        lens.setMaxOverhang(maxOverhangPx)
        lastSyncedSelection = selectedIndex.value
        updateMarks(show = !lens.isUp)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = barWidthPx
        val h = barHeightPx.roundToInt()
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
        )
    }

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
        if (!show || width == 0 || height == 0) {
            host.setFloatingMarks(KEY, emptyList())
            return
        }
        val dx = left + translationX - host.left
        val dy = top + translationY - host.top
        val cx = dx + itemCenter(selectedIndex.value.coerceIn(0, items.lastIndex))
        val cy = dy + height / 2f
        markBox.set(cx - restW / 2f, cy - restH / 2f, cx + restW / 2f, cy + restH / 2f)
        markList.clear()
        markList.add(GlassMark(RectF(markBox), restH / 2f, 1f))
        host.setFloatingMarks(KEY, markList.toList())
        invalidate()
    }

    private fun drawUnderLens(canvas: Canvas) {
        canvas.save()
        canvas.translate(host.left - (left + translationX), host.top - (top + translationY))
        host.drawContent(canvas)
        host.drawFloating(KEY, canvas)
        canvas.restore()
        iconsView?.let { v ->
            if (v.width > 0 && v.height > 0) {
                v.draw(canvas)
            }
        }
    }

    override fun draw(canvas: Canvas) {
        if (visibility != VISIBLE || alpha <= 0.01f) return
        if (width > 0 && height > 0) {
            if (capsulePath.isEmpty) {
                capsuleRect.set(0f, 0f, width.toFloat(), height.toFloat())
                val r = minOf(width, height) / 2f
                capsulePath.addRoundRect(capsuleRect, r, r, Path.Direction.CW)
            }
            // Strictly clip backdrop to the rounded capsule shape so zero rectangular ghost strip
            // appears around the corners when overlapping scrolled card text.
            canvas.save()
            canvas.clipPath(capsulePath)
            canvas.translate(host.left - (left + translationX), host.top - (top + translationY))
            host.drawContent(canvas)
            host.drawFloating(KEY, canvas)
            canvas.restore()
        }
        // Children (icons + lens) draw strictly in the same translated container coordinate space
        // so glass capsule, active mark, icons, and lens ALWAYS move together in lockstep.
        super.draw(canvas)
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean = true

    private fun clampToBar(x: Float): Float {
        val half = restW / 2f
        val minC = half - maxOverhangPx
        val maxC = width - half + maxOverhangPx
        return if (minC <= maxC) x.coerceIn(minC, maxC) else width / 2f
    }

    private fun nearestTab(x: Float) = (x / itemWidthPx).toInt().coerceIn(0, items.lastIndex)

    private var touchStartX = 0f

    override fun onTouchEvent(event: MotionEvent): Boolean {
        host.trackPress(KEY, event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                pressing = true
                touchStartX = event.x
                animateBarPress(active = true, dragDeltaPx = 0f)
                lens.lift(itemCenter(selectedIndex.value))
                lens.moveTo(clampToBar(event.x))
            }
            MotionEvent.ACTION_MOVE -> if (pressing) {
                animateBarPress(active = true, dragDeltaPx = event.x - touchStartX)
                lens.moveTo(clampToBar(event.x))
            }
            MotionEvent.ACTION_UP -> if (pressing) {
                pressing = false
                animateBarPress(active = false)
                val index = nearestTab(clampToBar(event.x))
                selectTab(index)
                lens.drop(itemCenter(index))
                performClick()
            }
            MotionEvent.ACTION_CANCEL -> if (pressing) {
                pressing = false
                animateBarPress(active = false)
                lens.drop(itemCenter(selectedIndex.value))
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    fun setHidden(value: Boolean) {
        if (hidden == value) return
        hidden = value
        val margin = (layoutParams as? MarginLayoutParams)?.bottomMargin ?: 0
        val targetY = if (value) (height + margin + (40f * density)) else 0f
        val targetAlpha = if (value) 0f else 1f
        animate().cancel()
        if (value) {
            pressing = false
            barScaleXSpring.cancel()
            barScaleYSpring.cancel()
            barShiftXSpring.cancel()
            scaleX = 1f
            scaleY = 1f
            translationX = 0f
            lens.dismiss()
        } else {
            if (visibility != VISIBLE) visibility = VISIBLE
            if (capsulePath.isEmpty || width == 0) {
                frost()
            } else {
                updateMarks(show = !lens.isUp)
            }
        }
        animate()
            .translationY(targetY)
            .alpha(targetAlpha)
            .setInterpolator(hideInterpolator)
            .setDuration(240L)
            .setUpdateListener {
                host.setFloatingAlpha(KEY, alpha)
                frost()
            }
            .withEndAction {
                host.setFloatingAlpha(KEY, alpha)
                if (hidden) {
                    visibility = INVISIBLE
                } else {
                    frost()
                }
            }
            .start()
    }

    override fun onDetachedFromWindow() {
        lens.dismiss()
        host.setFloatingGroup(KEY, emptyList(), 0f)
        host.setFloatingMarks(KEY, emptyList())
        super.onDetachedFromWindow()
    }

    @Composable
    private fun TabItem(
        icon: ImageVector,
        label: String,
        isSelected: Boolean,
        widthDp: Dp,
        heightDp: Dp,
        stiffness: Float,
        damping: Float,
        onClick: () -> Unit
    ) {
        val tint by animateColorAsState(
            if (isSelected) MiuixTheme.colorScheme.onSurface else MiuixTheme.colorScheme.onSurfaceVariantSummary,
            label = "tabTint"
        )
        val iconScale by animateFloatAsState(
            targetValue = if (isSelected) 1.12f else 1f,
            animationSpec = spring(dampingRatio = damping, stiffness = stiffness),
            label = "glassTabScale"
        )
        Column(
            Modifier
                .width(widthDp)
                .height(heightDp)
                .semantics {
                    role = Role.Tab
                    selected = isSelected
                    contentDescription = label
                }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClick
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                modifier = Modifier
                    .size(24.dp)
                    .graphicsLayer {
                        scaleX = iconScale
                        scaleY = iconScale
                    },
                tint = tint
            )
        }
    }

    private companion object {
        const val KEY = "tabs"
        /** Exact press growth from AFK-surf/Comma TabBarMetrics.PRESS_GROWTH (g = 1 + 0.0486 * L). */
        const val BAR_PRESS_GROWTH = 0.0486f
    }
}