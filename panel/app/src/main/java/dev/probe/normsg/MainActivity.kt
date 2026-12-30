package dev.probe.normsg

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import surf.comma.android.ui.widget.BackdropBlurLayout
import surf.comma.android.ui.widget.GlassCardView
import surf.comma.android.ui.widget.LiquidGlass
import surf.comma.android.ui.widget.TopBarBlurView
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.GridView
import top.yukonga.miuix.kmp.icon.extended.Info
import top.yukonga.miuix.kmp.icon.extended.Settings
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController
import java.io.File
import kotlin.math.min
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    private var host: BackdropBlurLayout? = null
    private lateinit var background: BackgroundView
    private lateinit var controller: PanelController
    private var glassBar: GlassTabBar? = null
    private var lastNightMode = -1
    private var isGlassMode = false

    private val pickImage = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@registerForActivityResult
        val saved = runCatching {
            contentResolver.openInputStream(uri)!!.use { input ->
                File(filesDir, UiPrefs.BG_FILE).outputStream().use { input.copyTo(it) }
            }
            true
        }.getOrDefault(false)
        if (saved) {
            UiPrefs.setUseBgImage(this, true)
        } else {
            UiPrefs.setUseBgImage(this, false)
            Toast.makeText(this, "图片读取失败，换一张试试", Toast.LENGTH_SHORT).show()
        }
        controller.reloadBackground()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Settings.initRemoteService(this)
        val themeMode = UiPrefs.theme(this)
        val dark = isDarkTheme(themeMode)
        enableEdgeToEdge(
            statusBarStyle = if (dark) {
                SystemBarStyle.dark(AndroidColor.TRANSPARENT)
            } else {
                SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
            },
            navigationBarStyle = if (dark) {
                SystemBarStyle.dark(AndroidColor.TRANSPARENT)
            } else {
                SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
            }
        )
        super.onCreate(savedInstanceState)
        window.isNavigationBarContrastEnforced = false
        window.isStatusBarContrastEnforced = false

        // Set Comma's global flag and unified blurScale BEFORE creating any views (recreated on toggle).
        isGlassMode = UiPrefs.liquidGlass(this)
        LiquidGlass.enabled = isGlassMode
        surf.comma.android.ui.widget.GlassOptics.blurScale = UiPrefs.glassBlurScale(UiPrefs.blur(this))

        val theme = ThemeController(themeMode)
        val tab = mutableStateOf(0)
        val barHiddenState = mutableStateOf(false)
        val topCollapsedState = mutableStateOf(false)

        background = BackgroundView(this).apply {
            // Set theme-matched pageColor synchronously before first draw to eliminate recreate() flash.
            pageColor = if (dark) AndroidColor.rgb(16, 18, 22) else AndroidColor.rgb(247, 247, 247)
        }
        val commaHost = if (isGlassMode) {
            BackdropBlurLayout(this).apply {
                mode = BackdropBlurLayout.Mode.GLASS
                drawTopTint = false
                blurRadiusPx = UiPrefs.blurRadiusPx(this@MainActivity)
                topBlurRadiusPx = UiPrefs.blurToPx(UiPrefs.topBarBlur(this@MainActivity), resources.displayMetrics.density)
            }
        } else {
            null
        }
        host = commaHost

        controller = PanelController(
            activity = this,
            host = commaHost,
            background = background,
            barHiddenState = barHiddenState,
            topCollapsedState = topCollapsedState,
            liquidGlassEnabled = isGlassMode,
            pickImage = { pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
        )
        controller.reloadBackground()

        val page = ComposeView(this).apply {
            setContent {
                CompositionLocalProvider(LocalPanelController provides controller) {
                    MiuixTheme(controller = theme) {
                        GuardApp(
                            tab = tab.value,
                            isGlassMode = isGlassMode,
                            barHidden = barHiddenState.value,
                            tabItems = TAB_ITEMS,
                            tabFilledItems = TAB_FILLED_ITEMS,
                            onSelect = { tab.value = it }
                        )
                    }
                }
            }
        }

        val root = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
        }

        if (commaHost != null) {
            // Wrap BackgroundView and scrolling Compose page inside BackdropBlurLayout so
            // GlassTabBar samples live scrolling content directly without reflection.
            // Top bar uses a seamless top-strong -> bottom-fade gradient veil (not Comma's top band).
            commaHost.addView(
                background,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
            commaHost.addView(
                page,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
            val bar = GlassTabBar(this, commaHost, theme, tab, TAB_ITEMS, TAB_FILLED_ITEMS) { tab.value = it }
            glassBar = bar
            controller.attachBar(bar)

            root.addView(
                commaHost,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
            // Pure unblurred TopAppBar chrome sits above commaHost so commaHost's progressive top
            // blur (drawTopTint = false) blurs BOTH wallpaper and scrolling cards underneath with
            // zero nested RenderNode.beginRecording() and zero tinted dark/grey overlay!
            // Pass-through touch wrapper guarantees this overlay NEVER intercepts scroll gestures.
            val topBarOverlay = ComposeView(this).apply {
                isClickable = false
                isFocusable = false
                setContent {
                    CompositionLocalProvider(LocalPanelController provides controller) {
                        MiuixTheme(controller = theme) {
                            GlassTopBarOverlay(tab = tab.value)
                        }
                    }
                }
                addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
                    val h = bottom - top
                    // Lock to the max (fully expanded) height so Scaffold topPad never jumps
                    // or oscillates while returning from bottom to scroll.value == 0.
                    if (h > controller.topBarHeightPx.value) {
                        controller.topBarHeightPx.value = h
                    }
                }
            }
            val topBarTouchPassThrough = object : FrameLayout(this) {
                override fun dispatchTouchEvent(ev: android.view.MotionEvent?): Boolean = false
            }.apply {
                isClickable = false
                isFocusable = false
                addView(
                    topBarOverlay,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP
                    )
                )
            }
            root.addView(
                topBarTouchPassThrough,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP
                )
            )
            root.addView(
                bar,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                ).apply {
                    bottomMargin = barBottomMargin(0)
                }
            )
        } else {
            // Pure Miuix mode: zero BackdropBlurLayout, zero pre-draw overhead.
            root.addView(
                background,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
            root.addView(
                page,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
        }

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            glassBar?.let { bar ->
                (bar.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
                    it.bottomMargin = barBottomMargin(sysBars.bottom)
                    bar.layoutParams = it
                }
            }
            insets
        }

        setContentView(root)
        applySystemBars(themeMode)
        lastNightMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
    }

    private fun barBottomMargin(inset: Int): Int =
        ((12f * resources.displayMetrics.density) + inset).roundToInt()

    private fun isDarkTheme(mode: ColorSchemeMode): Boolean = when (mode) {
        ColorSchemeMode.Light -> false
        ColorSchemeMode.Dark -> true
        else -> isSystemNight()
    }

    private fun applySystemBars(mode: ColorSchemeMode) {
        val dark = isDarkTheme(mode)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }

    private fun isSystemNight(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val night = newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (night != lastNightMode) {
            lastNightMode = night
            recreate()
        } else {
            applySystemBars(UiPrefs.theme(this))
        }
    }

    companion object {
        private val HomeHouseIcon: ImageVector by lazy {
            ImageVector.Builder(
                name = "HomeHouse",
                defaultWidth = 24.dp,
                defaultHeight = 24.dp,
                viewportWidth = 24f,
                viewportHeight = 24f
            ).apply {
                path(
                    stroke = SolidColor(Color.Black),
                    strokeLineWidth = 2.0f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round
                ) {
                    moveTo(3.5f, 10.8f)
                    lineTo(12f, 3.8f)
                    lineTo(20.5f, 10.8f)
                }
                path(
                    stroke = SolidColor(Color.Black),
                    strokeLineWidth = 2.0f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round
                ) {
                    moveTo(5.8f, 9.6f)
                    lineTo(5.8f, 19.2f)
                    quadTo(5.8f, 20.4f, 7f, 20.4f)
                    lineTo(17f, 20.4f)
                    quadTo(18.2f, 20.4f, 18.2f, 19.2f)
                    lineTo(18.2f, 9.6f)
                }
                path(
                    stroke = SolidColor(Color.Black),
                    strokeLineWidth = 2.0f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round
                ) {
                    moveTo(9.8f, 20.4f)
                    lineTo(9.8f, 14.8f)
                    quadTo(9.8f, 14f, 10.6f, 14f)
                    lineTo(13.4f, 14f)
                    quadTo(14.2f, 14f, 14.2f, 14.8f)
                    lineTo(14.2f, 20.4f)
                }
            }.build()
        }

        private val DiagnosticsIcon: ImageVector by lazy {
            ImageVector.Builder(
                name = "DiagnosticsPulse",
                defaultWidth = 24.dp,
                defaultHeight = 24.dp,
                viewportWidth = 24f,
                viewportHeight = 24f
            ).apply {
                path(
                    stroke = SolidColor(Color.Black),
                    strokeLineWidth = 2.0f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round
                ) {
                    moveTo(3f, 12f)
                    lineTo(7f, 12f)
                    lineTo(9.8f, 5.5f)
                    lineTo(13.6f, 18.5f)
                    lineTo(16.6f, 10.5f)
                    lineTo(18.2f, 12f)
                    lineTo(21f, 12f)
                }
            }.build()
        }

        private val HomeHouseFilledIcon: ImageVector by lazy {
            ImageVector.Builder(
                name = "HomeHouseFilled",
                defaultWidth = 24.dp,
                defaultHeight = 24.dp,
                viewportWidth = 24f,
                viewportHeight = 24f
            ).apply {
                path(
                    fill = SolidColor(Color.Black),
                    stroke = SolidColor(Color.Black),
                    strokeLineWidth = 1.0f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round
                ) {
                    moveTo(3.5f, 10.6f)
                    lineTo(12f, 3.6f)
                    lineTo(20.5f, 10.6f)
                    lineTo(18.4f, 10.6f)
                    lineTo(18.4f, 19.2f)
                    quadTo(18.4f, 20.4f, 17.2f, 20.4f)
                    lineTo(14.0f, 20.4f)
                    lineTo(14.0f, 15.0f)
                    quadTo(14.0f, 14.2f, 13.2f, 14.2f)
                    lineTo(10.8f, 14.2f)
                    quadTo(10.0f, 14.2f, 10.0f, 15.0f)
                    lineTo(10.0f, 20.4f)
                    lineTo(6.8f, 20.4f)
                    quadTo(5.6f, 20.4f, 5.6f, 19.2f)
                    lineTo(5.6f, 10.6f)
                    close()
                }
            }.build()
        }

        private val DiagnosticsFilledIcon: ImageVector by lazy {
            ImageVector.Builder(
                name = "DiagnosticsPulseFilled",
                defaultWidth = 24.dp,
                defaultHeight = 24.dp,
                viewportWidth = 24f,
                viewportHeight = 24f
            ).apply {
                path(
                    stroke = SolidColor(Color.Black),
                    strokeLineWidth = 2.6f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round
                ) {
                    moveTo(3f, 12f)
                    lineTo(7f, 12f)
                    lineTo(9.8f, 5.5f)
                    lineTo(13.6f, 18.5f)
                    lineTo(16.6f, 10.5f)
                    lineTo(18.2f, 12f)
                    lineTo(21f, 12f)
                }
            }.build()
        }

        val TAB_ITEMS: List<Pair<ImageVector, String>> by lazy {
            listOf(
                HomeHouseIcon to "首页",
                DiagnosticsIcon to "诊断",
                MiuixIcons.Settings to "设置",
                MiuixIcons.Info to "关于"
            )
        }

        val TAB_FILLED_ITEMS: List<ImageVector> by lazy {
            listOf(
                HomeHouseFilledIcon,
                DiagnosticsFilledIcon,
                MiuixIcons.Settings,
                MiuixIcons.Info
            )
        }
    }
}

val LocalPanelController = staticCompositionLocalOf<PanelController> { error("PanelController not provided") }

/** What the Compose UI may ask of the window: theme, background, blur, liquid glass, and bottom bar. */
class PanelController(
    private val activity: Activity,
    private val host: BackdropBlurLayout?,
    val background: BackgroundView,
    val barHiddenState: MutableState<Boolean>,
    val topCollapsedState: MutableState<Boolean>,
    val liquidGlassEnabled: Boolean,
    private val pickImage: () -> Unit
) {
    val revision = mutableStateOf(0)
    val bgVersion = mutableStateOf(0)
    val topBarHeightPx = mutableStateOf(0)
    val topCollapseProgress = mutableStateOf(0f)
    val hasBackgroundImage = mutableStateOf(false)
    val commaHost: BackdropBlurLayout? get() = host
    private var glassBar: GlassTabBar? = null

    fun attachBar(bar: GlassTabBar) {
        this.glassBar = bar
        bar.setElasticity(UiPrefs.glassElasticity(activity))
    }

    fun setBarHidden(hidden: Boolean) {
        barHiddenState.value = hidden
        glassBar?.setHidden(hidden)
    }

    fun setTopOverflow(overflow: Boolean) {
        topCollapsedState.value = overflow && UiPrefs.collapseTitle(activity)
        host?.setTopOverflow(overflow)
        host?.invalidate()
    }

    fun updateTopBand(heightPx: Int, solidPx: Int) {
        host?.setTopBand(heightPx, solidPx)
        host?.invalidate()
    }

    fun theme(): ColorSchemeMode = UiPrefs.theme(activity)

    fun setTheme(mode: ColorSchemeMode) {
        UiPrefs.setTheme(activity, mode)
        activity.recreate()
    }

    fun setLiquidGlass(enabled: Boolean) {
        if (UiPrefs.liquidGlass(activity) == enabled) return
        UiPrefs.setLiquidGlass(activity, enabled)
        activity.recreate()
    }

    fun pickBackground() = pickImage()

    fun removeBackground() {
        File(activity.filesDir, UiPrefs.BG_FILE).delete()
        UiPrefs.setUseBgImage(activity, false)
        reloadBackground()
    }

    fun reloadBackground() {
        val file = File(activity.filesDir, UiPrefs.BG_FILE)
        hasBackgroundImage.value = UiPrefs.useBgImage(activity) && file.isFile
        background.loadImage(if (hasBackgroundImage.value) file else null)
        applyBackgroundTransform()
        host?.invalidate()
    }

    fun applyBackgroundTransform() {
        background.setTransform(
            scale = UiPrefs.bgScale(activity),
            offsetX = UiPrefs.bgOffsetX(activity),
            offsetY = UiPrefs.bgOffsetY(activity)
        )
        bgVersion.value++
        host?.invalidate()
    }

    fun bgScale(): Float = UiPrefs.bgScale(activity)
    fun setBgScale(value: Float) {
        UiPrefs.setBgScale(activity, value.coerceIn(1f, 3f))
        applyBackgroundTransform()
        revision.value++
    }

    fun bgOffsetX(): Float = UiPrefs.bgOffsetX(activity)
    fun setBgOffsetX(value: Float) {
        UiPrefs.setBgOffsetX(activity, value.coerceIn(-1f, 1f))
        applyBackgroundTransform()
        revision.value++
    }

    fun bgOffsetY(): Float = UiPrefs.bgOffsetY(activity)
    fun setBgOffsetY(value: Float) {
        UiPrefs.setBgOffsetY(activity, value.coerceIn(-1f, 1f))
        applyBackgroundTransform()
        revision.value++
    }

    fun resetBgTransform() {
        UiPrefs.setBgScale(activity, 1f)
        UiPrefs.setBgOffsetX(activity, 0f)
        UiPrefs.setBgOffsetY(activity, 0f)
        applyBackgroundTransform()
        revision.value++
    }

    fun blur(): Float = UiPrefs.blur(activity)

    fun setBlur(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        UiPrefs.setBlur(activity, clamped)
        surf.comma.android.ui.widget.GlassOptics.blurScale = UiPrefs.glassBlurScale(clamped)
        host?.blurRadiusPx = UiPrefs.blurToPx(clamped, activity.resources.displayMetrics.density)
        host?.invalidate()
        revision.value++
    }

    fun topBarBlur(): Float = UiPrefs.topBarBlur(activity)
    fun setTopBarBlur(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        UiPrefs.setTopBarBlur(activity, clamped)
        host?.topBlurRadiusPx = UiPrefs.blurToPx(clamped, activity.resources.displayMetrics.density)
        host?.invalidate()
        revision.value++
    }

    fun glassElasticity(): Float = UiPrefs.glassElasticity(activity)
    fun setGlassElasticity(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        UiPrefs.setGlassElasticity(activity, clamped)
        glassBar?.setElasticity(clamped)
        revision.value++
    }

    fun glassCards(): Boolean = UiPrefs.glassCards(activity)
    fun setGlassCards(value: Boolean) = change { UiPrefs.setGlassCards(activity, value) }

    fun buttonGlow(): Boolean = UiPrefs.buttonGlow(activity)
    fun setButtonGlow(value: Boolean) = change { UiPrefs.setButtonGlow(activity, value) }

    fun cardDrag(): Boolean = UiPrefs.cardDrag(activity)
    fun setCardDrag(value: Boolean) = change { UiPrefs.setCardDrag(activity, value) }

    fun collapseTitle(): Boolean = UiPrefs.collapseTitle(activity)
    fun setCollapseTitle(value: Boolean) = change { UiPrefs.setCollapseTitle(activity, value) }
    fun hideBar(): Boolean = UiPrefs.hideBar(activity)
    fun setHideBar(value: Boolean) = change { UiPrefs.setHideBar(activity, value) }

    private fun change(block: () -> Unit) {
        block()
        revision.value++
    }
}

private val TAB_TITLES = listOf("Ohide", "诊断", "设置", "关于")
private val TAB_SUBS = listOf("风险拦截 · 隐藏 · 黑名单", "运行状态 · 已捕获记录", "外观 · 交互", "模块与开源信息")

private val LocalScrollOffset = compositionLocalOf { 0 }

@Composable
fun GuardApp(
    tab: Int,
    isGlassMode: Boolean,
    barHidden: Boolean,
    tabItems: List<Pair<ImageVector, String>>,
    tabFilledItems: List<ImageVector>,
    onSelect: (Int) -> Unit
) {
    val ui = LocalPanelController.current
    val rev = ui.revision.value
    val collapseTitle = remember(rev) { ui.collapseTitle() }
    val hideBar = remember(rev) { ui.hideBar() }
    val topBarBlur = remember(rev) { ui.topBarBlur() }
    val elasticity = remember(rev) { ui.glassElasticity() }
    val hasBgImage by ui.hasBackgroundImage

    val scrolls = remember { List(4) { ScrollState(0) } }
    val scroll = scrolls[tab.coerceIn(0, 3)]
    val appBarState = remember { TopAppBarState(-Float.MAX_VALUE, 0f, 0f) }
    val scrollBehavior = MiuixScrollBehavior(state = appBarState)

    val surface = MiuixTheme.colorScheme.surface
    SideEffect { ui.background.pageColor = surface.toArgb() }

    LaunchedEffect(scroll, hideBar) {
        if (!hideBar) {
            ui.setBarHidden(false)
            return@LaunchedEffect
        }
        var last = scroll.value
        snapshotFlow { scroll.value }.collect { value ->
            if (value > last + 12) ui.setBarHidden(true)
            else if (value < last - 12 || value <= 0) ui.setBarHidden(false)
            last = value
        }
    }
    LaunchedEffect(tab) {
        appBarState.heightOffset = 0f
        ui.setBarHidden(false)
    }

    val scrollProgress by remember(scroll) {
        derivedStateOf { (scroll.value / 72f).coerceIn(0f, 1f) }
    }
    val veilAlpha by animateFloatAsState(
        targetValue = scrollProgress,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "topBarGradientAlpha"
    )
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val density = LocalContext.current.resources.displayMetrics.density
    val listBottom = navBottom + 104.dp

    if (isGlassMode) {
        val collapseRangePx = (72f * density).coerceAtLeast(1f)
        val collapseProgress = if (collapseTitle) (scroll.value / collapseRangePx).coerceIn(0f, 1f) else 0f
        SideEffect {
            ui.topCollapseProgress.value = collapseProgress
        }
        val solidPx = ((statusTop.value + 54f * collapseProgress) * density).roundToInt()
        val expandedTopDp = if (ui.topBarHeightPx.value > 0) ui.topBarHeightPx.value / density else (statusTop.value + 112f)
        val compactTopDp = statusTop.value + 84f
        val liveTopDp = expandedTopDp + (compactTopDp - expandedTopDp) * collapseProgress
        val bandPx = if (topBarBlur <= 0.01f) 0 else ((liveTopDp + 26f * topBarBlur) * density).roundToInt()
        LaunchedEffect(bandPx, solidPx) {
            ui.updateTopBand(bandPx, solidPx)
        }
        LaunchedEffect(scroll.value > 2, hasBgImage, topBarBlur > 0.01f, tab) {
            ui.setTopOverflow(scroll.value > 2 || (hasBgImage && topBarBlur > 0.01f))
        }
    }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                if (isGlassMode) {
                    // Match the EXACT measured height of the sibling GlassTopBarOverlay so zero
                    // text ever overlaps on any tab, density, or font scale.
                    val reservedDp = if (ui.topBarHeightPx.value > 0) {
                        (ui.topBarHeightPx.value / density).dp
                    } else {
                        statusTop + 112.dp
                    }
                    Spacer(Modifier.fillMaxWidth().height(reservedDp))
                } else {
                    val base = topBarBlur.coerceIn(0f, 1f)
                    val scrollOffset = scroll.value
                    val liveAlpha = if (hasBgImage && base > 0.01f) maxOf(veilAlpha, 0.85f) else veilAlpha
                    Box(Modifier.fillMaxWidth()) {
                        // In pure Miuix mode there is no BackdropBlurLayout ancestor; sample only BackgroundView.
                        AndroidView(
                            factory = { ctx -> TopBarBlurView(ctx) },
                            update = { view ->
                                view.bind(
                                    source = ui.background,
                                    blur = base,
                                    alpha = liveAlpha,
                                    scrollOffset = scrollOffset
                                )
                            },
                            modifier = Modifier.matchParentSize()
                        )
                        TopAppBar(
                            color = Color.Transparent,
                            title = TAB_TITLES[tab],
                            largeTitle = TAB_TITLES[tab],
                            subtitle = TAB_SUBS[tab],
                            scrollBehavior = if (collapseTitle) scrollBehavior else null
                        )
                    }
                }
            }
        ) { padding ->
            Box(
                Modifier
                    .fillMaxSize()
                    .then(
                        if (!isGlassMode && collapseTitle) Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)
                        else Modifier
                    )
            ) {
                val topPad = padding.calculateTopPadding()
                AnimatedContent(
                    targetState = tab,
                    transitionSpec = {
                        val dir = if (targetState > initialState) 1 else -1
                        (slideInHorizontally(spring(stiffness = Spring.StiffnessMediumLow)) { it * dir / 3 } +
                            fadeIn(spring(stiffness = Spring.StiffnessMediumLow))) togetherWith
                            (slideOutHorizontally(spring(stiffness = Spring.StiffnessMediumLow)) { -it * dir / 3 } +
                                fadeOut(spring(stiffness = Spring.StiffnessMediumLow)))
                    },
                    label = "tabTransition"
                ) { currentTab ->
                    val pageScroll = scrolls[currentTab.coerceIn(0, 3)]
                    CompositionLocalProvider(LocalScrollOffset provides pageScroll.value) {
                        when (currentTab) {
                            0 -> HomeScreen(pageScroll, topPad, listBottom, hasBgImage, isGlassMode)
                            1 -> DiagnosticsScreen(pageScroll, topPad, listBottom, hasBgImage)
                            2 -> SettingsScreen(pageScroll, topPad, listBottom, hasBgImage)
                            else -> AboutScreen(pageScroll, topPad, listBottom, hasBgImage, isGlassMode)
                        }
                    }
                }
            }
        }

        if (!isGlassMode) {
            AnimatedVisibility(
                visible = !barHidden,
                enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
                exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 12.dp)
            ) {
                MiuixBottomBar(
                    items = tabItems,
                    filledItems = tabFilledItems,
                    selectedIndex = tab,
                    hasBgImage = hasBgImage,
                    elasticity = elasticity,
                    onSelect = onSelect
                )
            }
        }
    }
}

@Composable
private fun GlassTopBarOverlay(tab: Int) {
    val ui = LocalPanelController.current
    val p by animateFloatAsState(
        targetValue = ui.topCollapseProgress.value.coerceIn(0f, 1f),
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "glassTopBarCollapse"
    )
    // Pure GPU transform (scale + translation + alpha) keeps measured height 100% constant,
    // eliminating text relayout and top-of-page twitch when returning to scroll.value == 0.
    val titleScale = 1f - 0.375f * p
    val subAlpha = (1f - p * 1.45f).coerceIn(0f, 1f)
    Column(
        Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(start = 24.dp, end = 24.dp, top = 14.dp, bottom = 12.dp)
    ) {
        Text(
            text = TAB_TITLES[tab],
            fontSize = 32.sp,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onSurface,
            maxLines = 1,
            modifier = Modifier.graphicsLayer {
                scaleX = titleScale
                scaleY = titleScale
                transformOrigin = TransformOrigin(0f, 0.5f)
            }
        )
        Text(
            text = TAB_SUBS[tab],
            fontSize = 13.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
            modifier = Modifier
                .padding(top = 2.dp)
                .graphicsLayer { alpha = subAlpha }
        )
    }
}

@Composable
private fun MiuixBottomBar(
    items: List<Pair<ImageVector, String>>,
    filledItems: List<ImageVector>,
    selectedIndex: Int,
    hasBgImage: Boolean,
    elasticity: Float,
    onSelect: (Int) -> Unit
) {
    val ctx = LocalContext.current
    val screenW = ctx.resources.displayMetrics.widthPixels / ctx.resources.displayMetrics.density
    val barW = min(screenW - 32f, 348f).coerceAtLeast(240f).dp
    val padH = 6.dp
    val innerW = barW - padH * 2
    val tabW = innerW / items.size.coerceAtLeast(1)
    val barColor = MiuixTheme.colorScheme.surfaceContainer.copy(alpha = if (hasBgImage) 0.86f else 0.96f)
    val pillColor = MiuixTheme.colorScheme.primary.copy(alpha = 0.14f)

    // Keep stiffness constant so elasticity purely tunes spring dampingRatio (bounce/overshoot).
    val damping = (0.96f - 0.52f * elasticity.coerceIn(0f, 1f)).coerceIn(0.42f, 0.96f)
    var barPressed by remember { mutableStateOf(false) }
    val barScale by animateFloatAsState(
        targetValue = if (barPressed) 1.0486f else 1f,
        animationSpec = spring(dampingRatio = damping, stiffness = 420f),
        label = "miuixBarScale"
    )

    val pillOffset by animateDpAsState(
        targetValue = tabW * selectedIndex.coerceIn(0, items.lastIndex),
        animationSpec = spring(dampingRatio = damping, stiffness = Spring.StiffnessMediumLow),
        label = "miuixPillSlide"
    )

    Box(
        modifier = Modifier
            .width(barW)
            .height(62.dp)
            .graphicsLayer {
                scaleX = barScale
                scaleY = barScale
            }
            .shadow(
                elevation = 10.dp,
                shape = CircleShape,
                ambientColor = Color.Black.copy(alpha = 0.12f),
                spotColor = Color.Black.copy(alpha = 0.12f)
            )
            .clip(CircleShape)
            .background(barColor)
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    barPressed = true
                    waitForUpOrCancellation()
                    barPressed = false
                }
            }
            .padding(horizontal = padH, vertical = 6.dp)
    ) {
        Box(
            modifier = Modifier
                .offset(x = pillOffset)
                .width(tabW)
                .fillMaxHeight()
                .clip(CircleShape)
                .background(pillColor)
        )
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            items.forEachIndexed { index, (icon, label) ->
                val isSelected = selectedIndex == index
                val tint by animateColorAsState(
                    if (isSelected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    label = "miuixTabTint"
                )
                val iconScale by animateFloatAsState(
                    targetValue = if (isSelected) 1.14f else 1f,
                    animationSpec = spring(dampingRatio = damping, stiffness = Spring.StiffnessMediumLow),
                    label = "miuixTabScale"
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .semantics {
                            role = Role.Tab
                            selected = isSelected
                            contentDescription = label
                        }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { onSelect(index) }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isSelected) filledItems.getOrElse(index) { icon } else icon,
                        contentDescription = label,
                        modifier = Modifier
                            .size(26.dp)
                            .graphicsLayer {
                                scaleX = iconScale
                                scaleY = iconScale
                            },
                        tint = tint
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 页面

@Composable
private fun HomeScreen(
    scroll: ScrollState,
    topPadding: androidx.compose.ui.unit.Dp,
    bottomPadding: androidx.compose.ui.unit.Dp,
    hasBgImage: Boolean,
    isGlassMode: Boolean
) {
    val ctx = LocalContext.current
    val prefs = remember { Settings.of(ctx) }

    var provider by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_PROVIDER, true)) }
    var afb by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_ANTI_FRAUD, true)) }
    var pmFull by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_PM_FULL_SCORE, true)) }
    var pmVirus by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_PM_VIRUS_SAFE, true)) }
    var pmInstall by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_PM_INSTALL_RISK, true)) }
    var pmFamily by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_PM_FAMILY_GUARD, true)) }
    var pmNoMemAlert by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_PM_NO_MEM_ALERT, false)) }

    var hideEnabled by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_PKG_HIDE_ENABLED, true)) }
    var autoAdd by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_PKG_HIDE_AUTO_ADD, false)) }
    var tgtPm by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_TARGET_PM, true)) }
    var tgtFg by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_TARGET_FG, true)) }
    var tgtSg by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_TARGET_SG, true)) }
    var tgtInst by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_TARGET_INSTALLER, true)) }
    var tgtRg by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_TARGET_REMOTE_GUARD, true)) }
    var tgtPay by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_TARGET_SECURE_PAY, true)) }
    var targetsExpanded by remember { mutableStateOf(false) }
    val enabledGroups = listOf(tgtPm, tgtFg, tgtSg, tgtInst, tgtRg, tgtPay).count { it }

    var blacklist by remember { mutableStateOf(CapturedRiskStore.getBlacklist(ctx)) }
    var newPkg by remember { mutableStateOf("") }

    fun reloadBlacklist() {
        blacklist = CapturedRiskStore.getBlacklist(ctx)
    }

    LaunchedEffect(Unit) { reloadBlacklist() }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp)
            .padding(top = topPadding + 8.dp, bottom = bottomPadding)
    ) {
        SectionTitle("状态")
        PanelCard(hasBgImage) {
            InfoRow("模块状态", "已装载")
            RowDivider()
            InfoRow("作用范围", "${PackageHideConfig.TARGETS.size} 个系统组件")
            RowDivider()
            InfoRow("版本", appVersion(ctx))
            RowDivider()
            InfoRow("界面材质", if (isGlassMode) "Comma 液态玻璃" else "原生 Miuix")
        }

        Spacer(Modifier.height(20.dp))
        SectionTitle("手机管家 · 增强项")
        PanelCard(hasBgImage) {
            SwitchRow(
                title = "强制满分",
                summary = "手机管家健康分始终显示 100；扫描模块的扣分不再影响总分。",
                scope = "管家",
                checked = pmFull,
                onChange = { pmFull = it; Settings.set(ctx, Settings.KEY_PM_FULL_SCORE, it) }
            )
            RowDivider()
            SwitchRow(
                title = "病毒风险强制安全",
                summary = "病毒查杀页面、病毒计数和病毒模块结果按无风险处理。",
                scope = "管家",
                checked = pmVirus,
                onChange = { pmVirus = it; Settings.set(ctx, Settings.KEY_PM_VIRUS_SAFE, it) }
            )
            RowDivider()
            SwitchRow(
                title = "安装风险拦截",
                summary = "系统安装应用查询风险结果时返回空风险；安装后的实时扫描也会跳过。",
                scope = "管家",
                checked = pmInstall,
                onChange = { pmInstall = it; Settings.set(ctx, Settings.KEY_PM_INSTALL_RISK, it) }
            )
            RowDivider()
            SwitchRow(
                title = "家庭守护事件拦截",
                summary = "拦截家庭守护在应用安装时写入的“安装风险应用”安全事件。",
                scope = "管家",
                checked = pmFamily,
                onChange = { pmFamily = it; Settings.set(ctx, Settings.KEY_PM_FAMILY_GUARD, it) }
            )
            RowDivider()
            SwitchRow(
                title = "禁止提醒手机内存告急通知/弹窗",
                summary = "屏蔽手机管家内的存储空间不足、运行内存占用过高与内存告急通知及弹窗（需重启手机管家生效）。",
                scope = "管家",
                checked = pmNoMemAlert,
                onChange = { pmNoMemAlert = it; Settings.set(ctx, Settings.KEY_PM_NO_MEM_ALERT, it) }
            )
        }

        Spacer(Modifier.height(20.dp))
        SectionTitle("手机管家 · 接管项")
        PanelCard(hasBgImage) {
            SwitchRow(
                title = "风险数据接口",
                summary = "管家向系统查询“这个应用有没有风险”时，我们让它拿到空数据。",
                scope = "管家",
                checked = provider,
                onChange = { provider = it; Settings.set(ctx, Settings.KEY_PROVIDER, it) }
            )
            RowDivider()
            SwitchRow(
                title = "反诈与遥测静默",
                summary = "统一拦截手机管家及已适配系统组件（安全中心、智慧服务、统计/日志、商店/游戏、DRS 等）的涉诈与追踪上报。",
                scope = "全局",
                checked = afb,
                onChange = { afb = it; Settings.set(ctx, Settings.KEY_ANTI_FRAUD, it) }
            )
        }

        Spacer(Modifier.height(20.dp))
        SectionTitle("应用隐藏 · 目标组件开关")
        PanelCard(hasBgImage) {
            SwitchRow(
                title = "启用包名过滤",
                summary = "总开关；对勾选的系统组件隐藏黑名单内的应用（系统包与自身始终受保护）。",
                checked = hideEnabled,
                onChange = { hideEnabled = it; Settings.set(ctx, Settings.KEY_PKG_HIDE_ENABLED, it) }
            )
            RowDivider()
            SwitchRow(
                title = "自动拉黑隐藏",
                summary = "默认关闭。开启后将新捕获的非系统风险包自动加入黑名单。",
                checked = autoAdd,
                onChange = { autoAdd = it; Settings.set(ctx, Settings.KEY_PKG_HIDE_AUTO_ADD, it) }
            )
            RowDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { targetsExpanded = !targetsExpanded }
                    .padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "目标组件分组开关",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onBackground
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "已开启 $enabledGroups / 6 组 · 覆盖 ${PackageHideConfig.TARGETS.size} 个系统包（点击${if (targetsExpanded) "收起" else "展开"}）",
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                }
                Text(
                    text = if (targetsExpanded) "收起 ▾" else "展开 ▸",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.primary
                )
            }
            AnimatedVisibility(visible = targetsExpanded) {
                Column(Modifier.fillMaxWidth()) {
                    RowDivider()
                    SwitchRow("手机管家与注册/电量", "phonemanager · regservice · battery", tgtPm, { tgtPm = it; Settings.set(ctx, Settings.KEY_TARGET_PM, it) })
                    RowDivider()
                    SwitchRow("家庭守护", "com.coloros.familyguard", tgtFg, { tgtFg = it; Settings.set(ctx, Settings.KEY_TARGET_FG, it) })
                    RowDivider()
                    SwitchRow("安全与遥测中枢", "securityguard · safecenter · drs · deepthinker · metis · dcs · olc · mcs · athena · cloud", tgtSg, { tgtSg = it; Settings.set(ctx, Settings.KEY_TARGET_SG, it) })
                    RowDivider()
                    SwitchRow("安装、商店与游戏", "packageinstaller · market · games · cosa · gamecenter", tgtInst, { tgtInst = it; Settings.set(ctx, Settings.KEY_TARGET_INSTALLER, it) })
                    RowDivider()
                    SwitchRow("远程守护", "com.coloros.remoteguardservice", tgtRg, { tgtRg = it; Settings.set(ctx, Settings.KEY_TARGET_REMOTE_GUARD, it) })
                    RowDivider()
                    SwitchRow("支付保护与 MSP", "securepay · heytap.htms", tgtPay, { tgtPay = it; Settings.set(ctx, Settings.KEY_TARGET_SECURE_PAY, it) })
                }
            }
        }

        Spacer(Modifier.height(20.dp))
        SectionTitle("黑名单管理 (${blacklist.size})")
        PanelCard(hasBgImage) {
            Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                TextField(
                    value = newPkg,
                    onValueChange = { newPkg = it },
                    label = "输入包名（如 com.example.app）",
                    useLabelAsPlaceholder = true,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    ActionButton(text = "添加", onClick = {
                        val trimmed = newPkg.trim()
                        when {
                            !CapturedRiskStore.isValidPackageName(trimmed) ->
                                Toast.makeText(ctx, "包名格式不正确", Toast.LENGTH_SHORT).show()
                            CapturedRiskStore.isProtectedPackage(ctx, trimmed, null) ->
                                Toast.makeText(ctx, "受保护包或系统包不可隐藏", Toast.LENGTH_SHORT).show()
                            CapturedRiskStore.addToBlacklist(ctx, trimmed) -> {
                                newPkg = ""
                                reloadBlacklist()
                                Toast.makeText(ctx, "已加入黑名单", Toast.LENGTH_SHORT).show()
                            }
                            else -> Toast.makeText(ctx, "已在黑名单中", Toast.LENGTH_SHORT).show()
                        }
                    })
                }
            }
            if (blacklist.isEmpty()) {
                RowDivider()
                InfoRow("黑名单", "空")
            } else {
                blacklist.forEach { pkg ->
                    RowDivider()
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(pkg, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(8.dp))
                        ActionButton(text = "移除", subtle = true, onClick = {
                            CapturedRiskStore.removeFromBlacklist(ctx, pkg)
                            reloadBlacklist()
                        })
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        HintText("开关改动后建议重启对应系统组件生效；如遇异常可临时执行 setprop debug.normsg.pkghide 0 关闭包名过滤。微信隐藏请继续搭配原版 wxhelper_zygisk_hide。")
    }
}

@Composable
private fun DiagnosticsScreen(
    scroll: ScrollState,
    topPadding: androidx.compose.ui.unit.Dp,
    bottomPadding: androidx.compose.ui.unit.Dp,
    hasBgImage: Boolean
) {
    val ctx = LocalContext.current

    var blacklist by remember { mutableStateOf(CapturedRiskStore.getBlacklist(ctx)) }
    var captured by remember { mutableStateOf(CapturedRiskStore.getCaptured(ctx)) }

    var status by remember { mutableStateOf<StatusProbe.Status?>(null) }
    var loading by remember { mutableStateOf(false) }

    fun reloadLists() {
        blacklist = CapturedRiskStore.getBlacklist(ctx)
        captured = CapturedRiskStore.getCaptured(ctx)
    }

    fun refreshStatus() {
        if (loading) return
        loading = true
        kotlin.concurrent.thread {
            val s = StatusProbe.fetch()
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                status = s
                loading = false
            }
        }
    }

    LaunchedEffect(Unit) { refreshStatus() }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp)
            .padding(top = topPadding + 8.dp, bottom = bottomPadding)
    ) {
        SectionTitle("运行状态")
        PanelCard(hasBgImage) {
            val s = status
            var first = true
            @Composable fun line() {
                if (!first) RowDivider()
                first = false
            }
            when {
                s == null -> { line(); InfoRow("状态", if (loading) "读取中…" else "未读取") }
                s.error != null -> { line(); InfoRow("读取失败", s.error ?: "") }
                !s.rootOk -> { line(); InfoRow("root 权限", "未授权") }
                else -> {
                    line(); StatusRow(
                        "属性桥接模块",
                        s.propsModuleVersion.isNotEmpty(),
                        if (s.propsModuleVersion.isNotEmpty()) s.propsModuleVersion else "未安装"
                    )
                    line(); StatusRow("手机管家进程", s.pmRunning, if (s.pmRunning) "运行中" else "未运行")
                    line(); StatusRow("家庭守护进程", s.familyGuardRunning, if (s.familyGuardRunning) "运行中" else "未运行")
                    line(); StatusRow("管家 Hook 日志", s.pmHookReady, if (s.pmHookReady) "已就绪" else "未捕获")
                    line(); StatusRow("家庭守护 Hook", s.fgHookReady, if (s.fgHookReady) "已就绪" else "未捕获")
                    line(); InfoRow("AppRiskProvider 拦截", "${s.providerBlockedCount} 次")
                    line(); InfoRow("pmfullscore / pmvirus", "${s.propFullScore.ifEmpty { "-" }} / ${s.propVirusSafe.ifEmpty { "-" }}")
                    line(); InfoRow("pminstallrisk / pmfamilyguard", "${s.propInstallRisk.ifEmpty { "-" }} / ${s.propFamilyGuard.ifEmpty { "-" }}")
                    line(); InfoRow("provider / antifraud", "${s.propProvider.ifEmpty { "-" }} / ${s.propAntiFraud.ifEmpty { "-" }}")
                    line(); InfoRow("pmnomemalert", s.propNoMemAlert.ifEmpty { "-" })
                    if (s.upstreamWxhVersion.isNotEmpty()) {
                        line(); StatusRow("原版 wxhelper_zygisk_hide", true, s.upstreamWxhVersion)
                    }
                }
            }
            RowDivider()
            Row(
                Modifier.fillMaxWidth().padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.Center
            ) {
                ActionButton(text = if (loading) "读取中…" else "刷新状态", onClick = { refreshStatus() })
            }
        }

        if (status?.rootOk == false && status?.error == null) {
            Spacer(Modifier.height(12.dp))
            PanelCard(hasBgImage, PaddingValues(16.dp)) {
                Text("需要 root 权限", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                Text(
                    "本面板通过 su 读取模块与属性状态。请打开 KernelSU → 超级用户 → Ohide → 允许，然后点「刷新状态」。",
                    fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
            }
        }

        Spacer(Modifier.height(20.dp))
        SectionTitle("已捕获风险包 (${captured.size})")
        PanelCard(hasBgImage) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ActionButton(text = "刷新", onClick = { reloadLists() })
                if (captured.isNotEmpty()) {
                    ActionButton(text = "清空记录", subtle = true, onClick = {
                        CapturedRiskStore.clearCaptured(ctx)
                        reloadLists()
                    })
                }
            }
            if (captured.isEmpty()) {
                RowDivider()
                InfoRow("记录", "暂无捕获")
            } else {
                val fmt = remember { java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault()) }
                captured.forEach { item ->
                    val inList = blacklist.contains(item.pkg)
                    RowDivider()
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(item.pkg, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text(
                                "${item.source} · ${if (item.ts > 0) fmt.format(java.util.Date(item.ts)) else "-"}",
                                fontSize = 11.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        if (inList) {
                            ScopeChip("已隐藏")
                        } else {
                            ActionButton(text = "拉黑", onClick = {
                                if (CapturedRiskStore.addToBlacklist(ctx, item.pkg)) {
                                    reloadLists()
                                    Toast.makeText(ctx, "已加入黑名单", Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(ctx, "受保护包或系统包不可隐藏", Toast.LENGTH_SHORT).show()
                                }
                            })
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        HintText("如遇异常可临时执行 setprop debug.normsg.pkghide 0 关闭包名过滤。属性桥接模块只同步 debug.normsg.* 开关，可与原版 wxhelper_zygisk_hide 长期并存。")
    }
}

@Composable
private fun SettingsScreen(
    scroll: ScrollState,
    topPadding: androidx.compose.ui.unit.Dp,
    bottomPadding: androidx.compose.ui.unit.Dp,
    hasBgImage: Boolean
) {
    val ctx = LocalContext.current
    val ui = LocalPanelController.current
    val rev = ui.revision.value
    val blur = remember(rev) { ui.blur() }
    val topBarBlur = remember(rev) { ui.topBarBlur() }
    val elasticity = remember(rev) { ui.glassElasticity() }
    val glassCards = remember(rev) { ui.glassCards() }
    val buttonGlow = remember(rev) { ui.buttonGlow() }
    val cardDrag = remember(rev) { ui.cardDrag() }
    val hideBar = remember(rev) { ui.hideBar() }
    val bgScale = remember(rev) { ui.bgScale() }
    val bgOffsetX = remember(rev) { ui.bgOffsetX() }
    val bgOffsetY = remember(rev) { ui.bgOffsetY() }
    val hasImage by ui.hasBackgroundImage
    var useImage by remember(rev) { mutableStateOf(UiPrefs.useBgImage(ctx)) }
    var editingPercent by remember { mutableStateOf<PercentEditTarget?>(null) }

    editingPercent?.let { target ->
        PercentInputDialog(
            title = target.title,
            currentPercent = target.currentPercent,
            minPercent = target.minPercent,
            maxPercent = target.maxPercent,
            onDismiss = { editingPercent = null },
            onConfirm = { pct ->
                target.onConfirm(pct.coerceIn(target.minPercent, target.maxPercent))
                editingPercent = null
            }
        )
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp)
            .padding(top = topPadding + 8.dp, bottom = bottomPadding)
    ) {
        SectionTitle("外观")
        PanelCard(hasBgImage) {
            SwitchRow(
                title = "液态玻璃 (Comma)",
                summary = "默认关闭（纯 Miuix 零额外开销）。开启后启用 AFK-surf/Comma 顶栏与底栏实时采样玻璃，切换将重建界面。",
                checked = ui.liquidGlassEnabled,
                onChange = { ui.setLiquidGlass(it) }
            )
            RowDivider()
            SwitchRow(
                title = "卡片液态玻璃材质",
                summary = "开启后卡片切换为通透玻璃质感（无黑框/无双阴影），关闭则使用纯色原生 Miuix 卡片。",
                checked = glassCards,
                onChange = { ui.setGlassCards(it) }
            )
            RowDivider()
            SwitchRow(
                title = "控件泛光效果",
                summary = "为开启状态的开关、操作按钮与滑块轨道增加柔和主题色外泛光。",
                checked = buttonGlow,
                onChange = { ui.setButtonGlow(it) }
            )
            RowDivider()
            Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("玻璃模糊程度", fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    PercentBadge(percent = (blur * 100).roundToInt()) {
                        editingPercent = PercentEditTarget("玻璃模糊程度", (blur * 100).roundToInt(), 0, 100) {
                            ui.setBlur(it / 100f)
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                GlowSlider(
                    value = blur,
                    onValueChange = { ui.setBlur(it) },
                    valueRange = 0f..1f,
                    glowEnabled = buttonGlow
                )
            }
            RowDivider()
            Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("顶栏模糊", fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    PercentBadge(percent = (topBarBlur * 100).roundToInt()) {
                        editingPercent = PercentEditTarget("顶栏模糊", (topBarBlur * 100).roundToInt(), 0, 100) {
                            ui.setTopBarBlur(it / 100f)
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                GlowSlider(
                    value = topBarBlur,
                    onValueChange = { ui.setTopBarBlur(it) },
                    valueRange = 0f..1f,
                    glowEnabled = buttonGlow
                )
            }
            RowDivider()
            Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("玻璃弹性", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "统一作用于底栏、玻璃卡片与透镜，仅调整回弹幅度并保持响应速度一致。",
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        )
                    }
                    PercentBadge(percent = (elasticity * 100).roundToInt()) {
                        editingPercent = PercentEditTarget("玻璃弹性", (elasticity * 100).roundToInt(), 0, 100) {
                            ui.setGlassElasticity(it / 100f)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip("柔和", elasticity < 0.30f) { ui.setGlassElasticity(0.15f) }
                    ChoiceChip("标准", elasticity in 0.30f..0.70f) { ui.setGlassElasticity(0.50f) }
                    ChoiceChip("Q弹", elasticity > 0.70f) { ui.setGlassElasticity(0.90f) }
                }
                Spacer(Modifier.height(6.dp))
                GlowSlider(
                    value = elasticity,
                    onValueChange = { ui.setGlassElasticity(it) },
                    valueRange = 0f..1f,
                    glowEnabled = buttonGlow
                )
            }
            RowDivider()
            SwitchRow(
                title = "自定义背景图",
                summary = "把一张图片铺在面板最底层，两种材质模式都支持。图片只保存在本机。",
                checked = useImage,
                onChange = { on ->
                    useImage = on
                    if (on) {
                        UiPrefs.setUseBgImage(ctx, true)
                        if (!ui.hasBackgroundImage.value) ui.pickBackground()
                    } else {
                        UiPrefs.setUseBgImage(ctx, false)
                    }
                    ui.reloadBackground()
                }
            )
            Row(
                Modifier.fillMaxWidth().padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ActionButton(text = "选择图片", onClick = { ui.pickBackground() })
                if (hasImage) {
                    ActionButton(text = "移除图片", subtle = true, onClick = {
                        useImage = false
                        ui.removeBackground()
                    })
                }
            }
            if (hasImage) {
                RowDivider()
                Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("调整图片大小位置", fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        ActionButton(text = "重置", subtle = true, onClick = { ui.resetBgTransform() })
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("缩放大小", fontSize = 13.sp, modifier = Modifier.weight(1f), color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        Text("${String.format(java.util.Locale.US, "%.2f", bgScale)}x", fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                    Spacer(Modifier.height(4.dp))
                    GlowSlider(
                        value = bgScale,
                        onValueChange = { ui.setBgScale(it) },
                        valueRange = 1f..3f,
                        glowEnabled = buttonGlow
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("左右位置", fontSize = 13.sp, modifier = Modifier.weight(1f), color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        PercentBadge(percent = (bgOffsetX * 100).roundToInt(), fontSizeSp = 13f) {
                            editingPercent = PercentEditTarget("左右位置", (bgOffsetX * 100).roundToInt(), -100, 100) {
                                ui.setBgOffsetX(it / 100f)
                            }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    GlowSlider(
                        value = bgOffsetX,
                        onValueChange = { ui.setBgOffsetX(it) },
                        valueRange = -1f..1f,
                        glowEnabled = buttonGlow
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("上下位置", fontSize = 13.sp, modifier = Modifier.weight(1f), color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        PercentBadge(percent = (bgOffsetY * 100).roundToInt(), fontSizeSp = 13f) {
                            editingPercent = PercentEditTarget("上下位置", (bgOffsetY * 100).roundToInt(), -100, 100) {
                                ui.setBgOffsetY(it / 100f)
                            }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    GlowSlider(
                        value = bgOffsetY,
                        onValueChange = { ui.setBgOffsetY(it) },
                        valueRange = -1f..1f,
                        glowEnabled = buttonGlow
                    )
                }
            }
        }

        Spacer(Modifier.height(20.dp))
        SectionTitle("交互")
        PanelCard(hasBgImage) {
            SwitchRow(
                title = "卡片跟手微动",
                summary = "按住玻璃卡片时支持 360° 柔和微位移，无突兀放大效果，松手按「玻璃弹性」柔和回弹。",
                checked = cardDrag,
                onChange = { ui.setCardDrag(it) }
            )
            RowDivider()
            SwitchRow(
                title = "上滑收起底栏",
                summary = "页面向上滚动时底栏跟着滑走，向下滚动或回到顶部再出现。",
                checked = hideBar,
                onChange = { ui.setHideBar(it) }
            )
        }
    }
}

@Composable
private fun AboutScreen(
    scroll: ScrollState,
    topPadding: androidx.compose.ui.unit.Dp,
    bottomPadding: androidx.compose.ui.unit.Dp,
    hasBgImage: Boolean,
    isGlassMode: Boolean
) {
    val ctx = LocalContext.current
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp)
            .padding(top = topPadding + 16.dp, bottom = bottomPadding),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "Ohide",
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            color = MiuixTheme.colorScheme.onSurface
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "v${appVersion(ctx)} · LSPosed · 6 个系统安全组件",
            fontSize = 13.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
        )
        Spacer(Modifier.height(20.dp))
        PanelCard(hasBgImage) {
            InfoRow("当前材质", if (isGlassMode) "AFK-surf/Comma 液态玻璃" else "原生 Miuix")
            RowDivider()
            InfoRow("应急开关", "debug.normsg.pkghide=0")
            RowDivider()
            InfoRow("开源许可", "AFK-surf/Comma · AGPL-3.0-only")
        }
        Spacer(Modifier.height(20.dp))
        Column(Modifier.fillMaxWidth()) {
            SectionTitle("功能概览")
            PanelCard(hasBgImage) {
                StackedInfoRow("系统安全组件", "手机管家 / 家庭守护 / 安全守护等 6 个目标")
                RowDivider()
                StackedInfoRow("包名隐藏与黑名单", "自定义列表、保护系统包与自身")
                RowDivider()
                StackedInfoRow("风险捕获与静默", "拦截 AppRiskProvider 与反诈上报")
                RowDivider()
                StackedInfoRow("属性桥接模块", "同步 debug.normsg.* 开关状态")
            }
        }
        Spacer(Modifier.height(14.dp))
        HintText("液态玻璃渲染与底栏透镜动效源自 AFK-surf/Comma (AGPL-3.0-only)。如需临时关闭包名过滤，可执行 setprop debug.normsg.pkghide 0。")
    }
}

// ---------------------------------------------------------------- 基础组件

private fun appVersion(ctx: Context): String = runCatching {
    val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
    "${info.versionName} (${PackageInfoCompat.getLongVersionCode(info)})"
}.getOrDefault("")

@Composable
private fun PanelCard(
    hasBgImage: Boolean,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    val ui = LocalPanelController.current
    val rev = ui.revision.value
    val bgVersion = ui.bgVersion.value
    val useGlassCard = remember(rev) { ui.glassCards() }
    val blurStrength = remember(rev) { ui.blur() }
    val scrollOffset = LocalScrollOffset.current
    val realCommaGlass = useGlassCard && ui.liquidGlassEnabled
    val cardShape = RoundedCornerShape(24.dp)

    if (realCommaGlass) {
        val density = LocalContext.current.resources.displayMetrics.density
        val cardDragEnabled = remember(rev) { ui.cardDrag() }
        val elasticity = remember(rev) { ui.glassElasticity() }
        val (cardStiffness, cardDamping) = remember(elasticity) { UiPrefs.glassSpringParams(elasticity) }
        var isDragging by remember { mutableStateOf(false) }
        var dragXTarget by remember { mutableFloatStateOf(0f) }
        var dragYTarget by remember { mutableFloatStateOf(0f) }
        val followStiffness = if (isDragging) cardStiffness * 0.45f else cardStiffness * 0.55f
        val followDamping = if (isDragging) 0.88f else (cardDamping + 0.10f).coerceIn(0.56f, 0.96f)
        val shiftX by animateFloatAsState(
            targetValue = if (cardDragEnabled) dragXTarget else 0f,
            animationSpec = spring(dampingRatio = followDamping, stiffness = followStiffness),
            label = "cardDragX"
        )
        val shiftY by animateFloatAsState(
            targetValue = if (cardDragEnabled) dragYTarget else 0f,
            animationSpec = spring(dampingRatio = followDamping, stiffness = followStiffness),
            label = "cardDragY"
        )
        val tintColor = MiuixTheme.colorScheme.surfaceContainer
            .copy(alpha = if (hasBgImage) 0.42f else 0.56f)
            .toArgb()
        var winX by remember { mutableFloatStateOf(Float.NaN) }
        var winY by remember { mutableFloatStateOf(Float.NaN) }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (cardDragEnabled) {
                        Modifier.pointerInput(density) {
                            // Non-consuming Initial-pass observer: smooth 360° radial tanh rubber-band
                            // micro-displacement (~4dp / ~12px max) with ZERO sudden scale jump.
                            val maxOffsetPx = 4f * density
                            val curveK = 120f * density
                            awaitEachGesture {
                                val down = awaitFirstDown(
                                    requireUnconsumed = false,
                                    pass = androidx.compose.ui.input.pointer.PointerEventPass.Initial
                                )
                                isDragging = true
                                val startPos = down.position
                                try {
                                    while (true) {
                                        val event = awaitPointerEvent(
                                            pass = androidx.compose.ui.input.pointer.PointerEventPass.Initial
                                        )
                                        val change = event.changes.firstOrNull { it.id == down.id }
                                        if (change == null || !change.pressed) break
                                        val dx = change.position.x - startPos.x
                                        val dy = change.position.y - startPos.y
                                        val r = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
                                        if (r > 0.5f) {
                                            val softR = maxOffsetPx * kotlin.math.tanh((r / curveK).toDouble()).toFloat()
                                            dragXTarget = (dx / r) * softR
                                            dragYTarget = (dy / r) * softR
                                        }
                                    }
                                } finally {
                                    isDragging = false
                                    dragXTarget = 0f
                                    dragYTarget = 0f
                                }
                            }
                        }
                    } else {
                        Modifier
                    }
                )
                .graphicsLayer {
                    translationX = shiftX
                    translationY = shiftY
                }
                .onGloballyPositioned { coords ->
                    val pos = coords.positionInWindow()
                    winX = pos.x
                    winY = pos.y
                }
                .shadow(
                    elevation = 4.dp,
                    shape = cardShape,
                    ambientColor = Color.Black.copy(alpha = 0.05f),
                    spotColor = Color.Black.copy(alpha = 0.065f)
                )
                .clip(cardShape)
        ) {
            AndroidView(
                factory = { ctx -> GlassCardView(ctx) },
                update = { view ->
                    view.bind(
                        source = ui.background,
                        cornerRadiusDp = 24f,
                        tint = tintColor,
                        blur = blurStrength,
                        scrollOffset = scrollOffset,
                        bgVersion = bgVersion,
                        winX = winX,
                        winY = winY
                    )
                },
                modifier = Modifier.matchParentSize()
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(contentPadding),
                content = content
            )
        }
    } else {
        val alpha = when {
            useGlassCard && hasBgImage -> 0.72f
            useGlassCard -> 0.86f
            hasBgImage -> 0.88f
            else -> 1f
        }
        val bg = MiuixTheme.colorScheme.surfaceContainer.copy(alpha = alpha)
        Card(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 24.dp,
            colors = CardDefaults.defaultColors(color = bg),
            insideMargin = contentPadding,
            content = content
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        modifier = Modifier.padding(start = 6.dp, bottom = 8.dp)
    )
}

@Composable
private fun HintText(text: String) {
    Text(
        text,
        fontSize = 12.sp,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        modifier = Modifier.padding(horizontal = 6.dp)
    )
}

@Composable
private fun RowLabel(text: String) {
    Text(
        text,
        fontSize = 15.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(top = 12.dp, bottom = 10.dp)
    )
}

@Composable
private fun StackedInfoRow(title: String, summary: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 11.dp)) {
        Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(2.dp))
        Text(
            summary,
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
        )
    }
}

@Composable
private fun InfoRow(key: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(key, fontSize = 15.sp, softWrap = false, maxLines = 1)
        Spacer(Modifier.width(12.dp))
        Text(
            value,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun StatusRow(key: String, ok: Boolean, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            if (ok) "●" else "○",
            fontSize = 12.sp,
            color = if (ok) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary
        )
        Spacer(Modifier.width(10.dp))
        Text(key, fontSize = 15.sp, softWrap = false, maxLines = 1)
        Spacer(Modifier.width(12.dp))
        Text(
            value,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = if (ok) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun ScopeChip(text: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f))
            .padding(horizontal = 8.dp, vertical = 3.dp),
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

@Composable
private fun ChoiceChip(text: String, isSelected: Boolean, onClick: () -> Unit) {
    val ui = LocalPanelController.current
    val rev = ui.revision.value
    val glow = remember(rev) { ui.buttonGlow() } && isSelected
    val glowTint = MiuixTheme.colorScheme.primary
    val bg = if (isSelected) {
        MiuixTheme.colorScheme.primary.copy(alpha = 0.14f)
    } else {
        MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f)
    }
    Box(contentAlignment = Alignment.Center) {
        if (glow) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .blur(14.dp, BlurredEdgeTreatment.Unbounded)
                    .background(glowTint.copy(alpha = 0.30f), RoundedCornerShape(50))
            )
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(bg)
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text,
                fontSize = 13.sp,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (isSelected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun GlowSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    glowEnabled: Boolean
) {
    val glowTint = MiuixTheme.colorScheme.primary
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.0001f)
    val frac = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.CenterStart
    ) {
        if (glowEnabled && frac > 0.01f) {
            // True unbounded Gaussian blur on the exact active capsule shape (ZERO hard-edged oval!)
            Box(
                modifier = Modifier
                    .fillMaxWidth(frac)
                    .height(18.dp)
                    .blur(14.dp, BlurredEdgeTreatment.Unbounded)
                    .background(glowTint.copy(alpha = 0.45f), RoundedCornerShape(50))
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth(),
            valueRange = valueRange
        )
    }
}

@Composable
private fun ActionButton(text: String, subtle: Boolean = false, onClick: () -> Unit) {
    val ui = LocalPanelController.current
    val rev = ui.revision.value
    val glow = remember(rev) { ui.buttonGlow() }
    val bg = if (subtle) {
        MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    } else {
        MiuixTheme.colorScheme.primary
    }
    val fg = if (subtle) MiuixTheme.colorScheme.onSurface else MiuixTheme.colorScheme.onPrimary
    val glowColor = if (subtle) {
        MiuixTheme.colorScheme.onSurface.copy(alpha = 0.16f)
    } else {
        MiuixTheme.colorScheme.primary.copy(alpha = 0.48f)
    }

    Box(contentAlignment = Alignment.Center) {
        if (glow) {
            // True unbounded Gaussian bloom matching the pill button silhouette (all buttons)
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .offset(y = 2.dp)
                    .blur(14.dp, BlurredEdgeTreatment.Unbounded)
                    .background(glowColor, RoundedCornerShape(50))
            )
        }
        Box(
            modifier = Modifier
                .height(36.dp)
                .clip(RoundedCornerShape(50))
                .background(bg)
                .clickable(onClick = onClick)
                .padding(horizontal = 18.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = fg,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    summary: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    scope: String? = null
) {
    val ui = LocalPanelController.current
    val rev = ui.revision.value
    val glow = remember(rev) { ui.buttonGlow() } && checked
    val glowTint = MiuixTheme.colorScheme.primary
    Row(
        Modifier.fillMaxWidth().padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                if (scope != null) {
                    Spacer(Modifier.width(6.dp))
                    ScopeChip(scope)
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                summary,
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
            )
        }
        Spacer(Modifier.width(12.dp))
        Box(contentAlignment = Alignment.Center) {
            if (glow) {
                // Soft unbounded Gaussian outer glow around every ON switch track (native white thumb untouched).
                Box(
                    modifier = Modifier
                        .width(50.dp)
                        .height(28.dp)
                        .blur(12.dp, BlurredEdgeTreatment.Unbounded)
                        .background(glowTint.copy(alpha = 0.45f), RoundedCornerShape(50))
                )
            }
            Switch(checked = checked, onCheckedChange = { onChange(it) })
        }
    }
}

private data class PercentEditTarget(
    val title: String,
    val currentPercent: Int,
    val minPercent: Int,
    val maxPercent: Int,
    val onConfirm: (Int) -> Unit
)

@Composable
private fun PercentBadge(
    percent: Int,
    fontSizeSp: Float = 14f,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            "$percent%",
            fontSize = fontSizeSp.sp,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.primary
        )
    }
}

@Composable
private fun PercentInputDialog(
    title: String,
    currentPercent: Int,
    minPercent: Int,
    maxPercent: Int,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit
) {
    var text by remember(title, currentPercent) { mutableStateOf(currentPercent.toString()) }
    val show = remember { mutableStateOf(true) }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Card(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            cornerRadius = 24.dp,
            colors = CardDefaults.defaultColors(color = MiuixTheme.colorScheme.surfaceContainer),
            insideMargin = PaddingValues(20.dp)
        ) {
            Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Text(
                "请输入 $minPercent ~ $maxPercent 之间的数值",
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary
            )
            Spacer(Modifier.height(14.dp))
            TextField(
                value = text,
                onValueChange = { raw ->
                    text = raw.filter { it.isDigit() || (minPercent < 0 && it == '-') }.take(4)
                },
                singleLine = true,
                label = "百分比 (%)",
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(16.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)
            ) {
                ActionButton(text = "取消", subtle = true, onClick = onDismiss)
                ActionButton(text = "确定", onClick = {
                    val parsed = text.toIntOrNull()
                    if (parsed != null) {
                        onConfirm(parsed.coerceIn(minPercent, maxPercent))
                    } else {
                        onDismiss()
                    }
                })
            }
        }
    }
}
