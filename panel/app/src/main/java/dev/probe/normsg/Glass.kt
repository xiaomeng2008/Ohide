package dev.probe.normsg

import android.graphics.Rect
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import surf.comma.android.ui.widget.BackdropBlurLayout
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/*
 * Comma liquid glass, bound to Compose. The material is the untouched Comma source under
 * app/src/main/java/surf/comma/android/ui (AGPL-3.0): LiquidGlass.kt, BackdropBlurLayout.kt,
 * GlassMenuMorph.kt and the two design files. Comma has no Compose widgets, so a piece of glass here is a
 * Compose box with a transparent anchor view inside; the anchor's place on screen is registered with the
 * Comma layout (see GlassPatches), which draws the glass itself under the page, sampling what lies beneath.
 */

/** Keeps every Compose-side piece of glass registered with the Comma layout that draws it. */
class GlassPatches(private val host: BackdropBlurLayout) {
    private class Anchor(
        val key: String,
        val radiusPx: Float,
        val onClick: (() -> Unit)?,
        var lastRect: Rect? = null,
        var lastRadius: Float = -1f
    )

    private val anchors = LinkedHashMap<View, Anchor>()
    private val origin = IntArray(2)
    private val at = IntArray(2)

    fun register(view: View, key: String, radiusPx: Float, onClick: (() -> Unit)?) {
        anchors[view] = Anchor(key, radiusPx, onClick)
        if (onClick != null) {
            // The glass swells and lights under the finger through Comma's own press tracking; the click is the view's.
            view.isClickable = true
            view.setOnTouchListener { v, event ->
                host.trackPress(key, event)
                v.onTouchEvent(event)
            }
            view.setOnClickListener { onClick() }
        }
    }

    fun unregister(view: View) {
        val anchor = anchors.remove(view) ?: return
        host.setFloatingPatch(anchor.key, null, 0f)
        host.invalidate()
    }

    /** Called before each frame: returns true only when a glass patch actually moved or resized. */
    fun sync(): Boolean {
        if (anchors.isEmpty()) return false
        var changed = false
        host.getLocationOnScreen(origin)
        for ((view, anchor) in anchors) {
            if (view.width == 0 || view.height == 0 || view.visibility != View.VISIBLE) {
                if (anchor.lastRect != null) {
                    anchor.lastRect = null
                    anchor.lastRadius = -1f
                    host.setFloatingPatch(anchor.key, null, 0f)
                    changed = true
                }
                continue
            }
            view.getLocationOnScreen(at)
            val left = at[0] - origin[0]
            val top = at[1] - origin[1]
            val rect = Rect(left, top, left + view.width, top + view.height)
            val radius = if (anchor.radiusPx < 0f) minOf(view.width, view.height) / 2f else anchor.radiusPx
            if (anchor.lastRect != rect || anchor.lastRadius != radius) {
                anchor.lastRect = rect
                anchor.lastRadius = radius
                host.setFloatingPatch(anchor.key, rect, radius)
                changed = true
            }
        }
        return changed
    }
}

val LocalGlassPatches = staticCompositionLocalOf<GlassPatches> { error("GlassPatches not provided") }

private var nextPatchId = 0

/**
 * A box of glass over whatever lies beneath it (the page colour or the user's picture), with [content] drawn on
 * top. A negative [radius] makes a capsule. With [onClick] the glass answers a press as Comma's glass does.
 */
@Composable
fun GlassPatch(
    modifier: Modifier = Modifier,
    radius: Dp = 22.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val patches = LocalGlassPatches.current
    val radiusPx = with(LocalDensity.current) { radius.toPx() }
    val key = remember { "patch-${nextPatchId++}" }
    Box(modifier) {
        AndroidView(
            factory = { ctx -> View(ctx).also { patches.register(it, key, radiusPx, onClick) } },
            onRelease = { patches.unregister(it) },
            modifier = Modifier.matchParentSize()
        )
        content()
    }
}

/**
 * A card of glass, its rows stacked like Miuix's Card. The glass fills the whole card, which takes its size from
 * [content] unless [modifier] fixes it.
 */
@Composable
fun GlassPanel(
    modifier: Modifier = Modifier,
    radius: Dp = 22.dp,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    GlassPatch(modifier, radius) {
        Column(Modifier.padding(contentPadding), content = content)
    }
}

/** A capsule of glass with a label. */
@Composable
fun GlassCapsuleButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 40.dp
) {
    GlassPatch(modifier.height(height), radius = (-1).dp, onClick = onClick) {
        Box(
            modifier = Modifier.height(height).padding(horizontal = 22.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1
            )
        }
    }
}

/** A small glass capsule that tags a row with the app it acts on. */
@Composable
fun GlassChip(text: String, modifier: Modifier = Modifier) {
    GlassPatch(modifier, radius = (-1).dp) {
        Box(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 1
            )
        }
    }
}

/** The hairline between rows of a glass card. */
@Composable
fun RowDivider(modifier: Modifier = Modifier) {
    androidx.compose.foundation.layout.Box(
        modifier
            .fillMaxWidth()
            .height(0.75.dp)
            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f))
    )
}
