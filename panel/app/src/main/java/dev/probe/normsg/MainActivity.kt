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
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import surf.comma.android.ui.widget.BackdropBlurLayout
import surf.comma.android.ui.widget.LiquidGlass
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

        // Set Comma's global flag BEFORE creating any views (recreated on toggle).
        isGlassMode = UiPrefs.liquidGlass(this)
        LiquidGlass.enabled = isGlassMode

        val theme = ThemeController(themeMode)
        val tab = mutableStateOf(0)
        val barHiddenState = mutableStateOf(false)
        val topCollapsedState = mutableStateOf(false)

        background = BackgroundView(this)
        val commaHost = if (isGlassMode) {
            BackdropBlurLayout(this).apply {
                mode = BackdropBlurLayout.Mode.GLASS
                blurRadiusPx = UiPrefs.blurRadiusPx(this@MainActivity)
                setTopBand((116f * resources.displayMetrics.density).roundToInt())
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
            // Wrap BOTH BackgroundView and the scrolling Compose page inside BackdropBlurLayout
            // so the top blur band (setTopOverflow) and bottom GlassTabBar sample live scrolling
            // cards and text directly — never just the wallpaper.
            commaHost.addView(
                background,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
            commaHost.addView(
                page,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
            val topOverlay = ComposeView(this).apply {
                setContent {
                    CompositionLocalProvider(LocalPanelController provides controller) {
                        MiuixTheme(controller = theme) {
                            GlassTopBarOverlay(
                                tab = tab.value,
                                collapsed = topCollapsedState.value
                            )
                        }
                    }
                }
            }
            val bar = GlassTabBar(this, commaHost, theme, tab, TAB_ITEMS) { tab.value = it }
            glassBar = bar
            controller.attachBar(bar)

            root.addView(
                commaHost,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
            root.addView(
                topOverlay,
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
            val d = resources.displayMetrics.density
            commaHost?.setTopBand(
                heightPx = sysBars.top + (88f * d).roundToInt(),
                solidPx = sysBars.top + (20f * d).roundToInt()
            )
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
                    strokeLineWidth = 1.9f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round
                ) {
                    moveTo(3.5f, 10.8f)
                    lineTo(12f, 3.8f)
                    lineTo(20.5f, 10.8f)
                }
                path(
                    stroke = SolidColor(Color.Black),
                    strokeLineWidth = 1.9f,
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
                    strokeLineWidth = 1.9f,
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
                    strokeLineWidth = 1.9f,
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
    val hasBackgroundImage = mutableStateOf(false)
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
        host?.invalidate()
    }

    fun blur(): Float = UiPrefs.blur(activity)

    fun setBlur(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        UiPrefs.setBlur(activity, clamped)
        host?.blurRadiusPx = UiPrefs.blurToPx(clamped, activity.resources.displayMetrics.density)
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
private val TAB_SUBS = listOf("风险拦截 · 手机管家", "状态 · 隐藏 · 黑名单", "外观 · 交互", "模块与开源信息")

@Composable
private fun GlassTopBarOverlay(tab: Int, collapsed: Boolean) {
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = statusTop + 10.dp, bottom = 10.dp, start = 20.dp, end = 20.dp)
    ) {
        Text(
            text = TAB_TITLES[tab.coerceIn(0, TAB_TITLES.lastIndex)],
            fontSize = if (collapsed) 20.sp else 30.sp,
            fontWeight = FontWeight.Bold,
            color = MiuixTheme.colorScheme.onSurface,
            maxLines = 1
        )
        if (!collapsed) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = TAB_SUBS[tab.coerceIn(0, TAB_SUBS.lastIndex)],
                fontSize = 13.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 1
            )
        }
    }
}

@Composable
fun GuardApp(
    tab: Int,
    isGlassMode: Boolean,
    barHidden: Boolean,
    tabItems: List<Pair<ImageVector, String>>,
    onSelect: (Int) -> Unit
) {
    val ui = LocalPanelController.current
    val rev = ui.revision.value
    val collapseTitle = remember(rev) { ui.collapseTitle() }
    val hideBar = remember(rev) { ui.hideBar() }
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
            if (value > last + 6) ui.setBarHidden(true)
            else if (value < last - 6 || value <= 0) ui.setBarHidden(false)
            last = value
        }
    }
    LaunchedEffect(tab) {
        appBarState.heightOffset = 0f
        ui.setBarHidden(false)
    }

    val topBarScrolled by remember(scroll) { derivedStateOf { scroll.value > 4 } }
    LaunchedEffect(topBarScrolled, isGlassMode) {
        if (isGlassMode) {
            ui.setTopOverflow(topBarScrolled)
        }
    }

    val topBarBg = when {
        isGlassMode -> Color.Transparent
        topBarScrolled -> MiuixTheme.colorScheme.surface.copy(alpha = if (hasBgImage) 0.72f else 0.88f)
        else -> Color.Transparent
    }
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val listBottom = navBottom + 104.dp

    Box(Modifier.fillMaxSize()) {
        if (isGlassMode) {
            // Content extends full height behind the topOverlay blur band so scrolling cards & text
            // are physically sampled and blurred by BackdropBlurLayout.setTopBand().
            val glassTopPad = statusTop + 82.dp
            AnimatedContent(
                targetState = tab,
                transitionSpec = {
                    val dir = if (targetState > initialState) 1 else -1
                    (slideInHorizontally(spring(stiffness = Spring.StiffnessMediumLow)) { it * dir / 3 } +
                        fadeIn(spring(stiffness = Spring.StiffnessMediumLow))) togetherWith
                        (slideOutHorizontally(spring(stiffness = Spring.StiffnessMediumLow)) { -it * dir / 3 } +
                            fadeOut(spring(stiffness = Spring.StiffnessMediumLow)))
                },
                label = "glassTabTransition"
            ) { currentTab ->
                val pageScroll = scrolls[currentTab.coerceIn(0, 3)]
                when (currentTab) {
                    0 -> HomeScreen(pageScroll, glassTopPad, listBottom, hasBgImage, true)
                    1 -> DiagnosticsScreen(pageScroll, glassTopPad, listBottom, hasBgImage)
                    2 -> SettingsScreen(pageScroll, glassTopPad, listBottom, hasBgImage)
                    else -> AboutScreen(pageScroll, glassTopPad, listBottom, hasBgImage, true)
                }
            }
        } else {
            Scaffold(
                containerColor = Color.Transparent,
                topBar = {
                    Box(Modifier.background(topBarBg)) {
                        TopAppBar(
                            color = Color.Transparent,
                            title = TAB_TITLES[tab],
                            largeTitle = TAB_TITLES[tab],
                            subtitle = TAB_SUBS[tab],
                            scrollBehavior = if (collapseTitle) scrollBehavior else null
                        )
                    }
                }
            ) { padding ->
                Box(
                    Modifier
                        .fillMaxSize()
                        .nestedScroll(scrollBehavior.nestedScrollConnection)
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
                        label = "miuixTabTransition"
                    ) { currentTab ->
                        val pageScroll = scrolls[currentTab.coerceIn(0, 3)]
                        when (currentTab) {
                            0 -> HomeScreen(pageScroll, topPad, listBottom, hasBgImage, false)
                            1 -> DiagnosticsScreen(pageScroll, topPad, listBottom, hasBgImage)
                            2 -> SettingsScreen(pageScroll, topPad, listBottom, hasBgImage)
                            else -> AboutScreen(pageScroll, topPad, listBottom, hasBgImage, false)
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
                    selectedIndex = tab,
                    hasBgImage = hasBgImage,
                    onSelect = onSelect
                )
            }
        }
    }
}

@Composable
private fun MiuixBottomBar(
    items: List<Pair<ImageVector, String>>,
    selectedIndex: Int,
    hasBgImage: Boolean,
    onSelect: (Int) -> Unit
) {
    val ctx = LocalContext.current
    val screenW = ctx.resources.displayMetrics.widthPixels / ctx.resources.displayMetrics.density
    val barW = min(screenW - 32f, 348f).coerceAtLeast(240f).dp
    val barColor = MiuixTheme.colorScheme.surfaceContainer.copy(alpha = if (hasBgImage) 0.86f else 0.96f)
    val pillColor = MiuixTheme.colorScheme.primary.copy(alpha = 0.14f)

    Row(
        modifier = Modifier
            .width(barW)
            .height(62.dp)
            .shadow(elevation = 10.dp, shape = CircleShape, ambientColor = Color.Black.copy(alpha = 0.12f), spotColor = Color.Black.copy(alpha = 0.12f))
            .clip(CircleShape)
            .background(barColor)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        items.forEachIndexed { index, (icon, label) ->
            val isSelected = selectedIndex == index
            val tint by animateColorAsState(
                if (isSelected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                label = "miuixTabTint"
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(if (isSelected) pillColor else Color.Transparent)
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
                    imageVector = icon,
                    contentDescription = label,
                    modifier = Modifier.size(26.dp),
                    tint = tint
                )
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
            InfoRow("作用范围", "6 个系统安全组件")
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
                title = "反诈事件静默",
                summary = "拦截管家把可疑涉诈事件打包上报到云端。",
                scope = "管家",
                checked = afb,
                onChange = { afb = it; Settings.set(ctx, Settings.KEY_ANTI_FRAUD, it) }
            )
        }

        Spacer(Modifier.height(14.dp))
        HintText("开关改动后建议重启对应系统组件生效；微信隐藏请继续搭配原版 wxhelper_zygisk_hide。")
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
    val prefs = remember { Settings.of(ctx) }

    var hideEnabled by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_PKG_HIDE_ENABLED, true)) }
    var autoAdd by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_PKG_HIDE_AUTO_ADD, false)) }
    var tgtPm by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_TARGET_PM, true)) }
    var tgtFg by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_TARGET_FG, true)) }
    var tgtSg by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_TARGET_SG, true)) }
    var tgtInst by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_TARGET_INSTALLER, true)) }
    var tgtRg by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_TARGET_REMOTE_GUARD, true)) }
    var tgtPay by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_TARGET_SECURE_PAY, true)) }

    var blacklist by remember { mutableStateOf(CapturedRiskStore.getBlacklist(ctx)) }
    var captured by remember { mutableStateOf(CapturedRiskStore.getCaptured(ctx)) }
    var newPkg by remember { mutableStateOf("") }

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
            SwitchRow("手机管家", "com.coloros.phonemanager", tgtPm, { tgtPm = it; Settings.set(ctx, Settings.KEY_TARGET_PM, it) })
            RowDivider()
            SwitchRow("家庭守护", "com.coloros.familyguard", tgtFg, { tgtFg = it; Settings.set(ctx, Settings.KEY_TARGET_FG, it) })
            RowDivider()
            SwitchRow("安全守护", "com.coloros.securityguard", tgtSg, { tgtSg = it; Settings.set(ctx, Settings.KEY_TARGET_SG, it) })
            RowDivider()
            SwitchRow("系统安装器", "com.android.packageinstaller", tgtInst, { tgtInst = it; Settings.set(ctx, Settings.KEY_TARGET_INSTALLER, it) })
            RowDivider()
            SwitchRow("远程守护", "com.coloros.remoteguardservice", tgtRg, { tgtRg = it; Settings.set(ctx, Settings.KEY_TARGET_REMOTE_GUARD, it) })
            RowDivider()
            SwitchRow("支付保护", "com.coloros.securepay", tgtPay, { tgtPay = it; Settings.set(ctx, Settings.KEY_TARGET_SECURE_PAY, it) })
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
                                reloadLists()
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
                            reloadLists()
                        })
                    }
                }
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
    val theme = remember(rev) { ui.theme() }
    val blur = remember(rev) { ui.blur() }
    val elasticity = remember(rev) { ui.glassElasticity() }
    val glassCards = remember(rev) { ui.glassCards() }
    val buttonGlow = remember(rev) { ui.buttonGlow() }
    val collapse = remember(rev) { ui.collapseTitle() }
    val hideBar = remember(rev) { ui.hideBar() }
    val hasImage by ui.hasBackgroundImage
    var useImage by remember(rev) { mutableStateOf(UiPrefs.useBgImage(ctx)) }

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
                title = "按钮泛光效果",
                summary = "为操作胶囊按钮增加柔和主题色外泛光，不影响开关圆钮。",
                checked = buttonGlow,
                onChange = { ui.setButtonGlow(it) }
            )
            RowDivider()
            Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("玻璃模糊程度", fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    Text(
                        "${(blur * 100).roundToInt()}%",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                }
                Spacer(Modifier.height(6.dp))
                Slider(
                    value = blur,
                    onValueChange = { ui.setBlur(it) },
                    modifier = Modifier.fillMaxWidth(),
                    valueRange = 0f..1f
                )
            }
            RowDivider()
            Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("底栏透镜弹性", fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    Text(
                        "${(elasticity * 100).roundToInt()}%",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip("柔和", elasticity < 0.30f) { ui.setGlassElasticity(0.15f) }
                    ChoiceChip("标准", elasticity in 0.30f..0.70f) { ui.setGlassElasticity(0.50f) }
                    ChoiceChip("Q弹", elasticity > 0.70f) { ui.setGlassElasticity(0.90f) }
                }
                Spacer(Modifier.height(6.dp))
                Slider(
                    value = elasticity,
                    onValueChange = { ui.setGlassElasticity(it) },
                    modifier = Modifier.fillMaxWidth(),
                    valueRange = 0f..1f
                )
            }
            RowDivider()
            RowLabel("主题")
            Row(
                Modifier.fillMaxWidth().padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ChoiceChip("跟随系统", theme == ColorSchemeMode.System) { ui.setTheme(ColorSchemeMode.System) }
                ChoiceChip("浅色", theme == ColorSchemeMode.Light) { ui.setTheme(ColorSchemeMode.Light) }
                ChoiceChip("深色", theme == ColorSchemeMode.Dark) { ui.setTheme(ColorSchemeMode.Dark) }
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
        }

        Spacer(Modifier.height(20.dp))
        SectionTitle("交互")
        PanelCard(hasBgImage) {
            SwitchRow(
                title = "下滑收起标题",
                summary = "页面向上滚动时，顶部的大标题收成一行小标题。",
                checked = collapse,
                onChange = { ui.setCollapseTitle(it) }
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
            .padding(top = topPadding + 8.dp, bottom = bottomPadding)
    ) {
        SectionTitle("信息")
        PanelCard(hasBgImage) {
            InfoRow("名称", "Ohide")
            RowDivider()
            InfoRow("版本", appVersion(ctx))
            RowDivider()
            InfoRow("框架", "LSPosed / Xposed")
            RowDivider()
            InfoRow("作用范围", "6 个系统安全组件")
        }

        Spacer(Modifier.height(20.dp))
        SectionTitle("精简架构")
        PanelCard(hasBgImage) {
            InfoRow("风险接口", "AppRiskProvider ret=-3")
            RowDivider()
            InfoRow("手机管家增强", "满分 / 病毒安全 / 安装风险 / 反诈静默")
            RowDivider()
            InfoRow("家庭守护", "拦截风险安装事件")
            RowDivider()
            InfoRow("属性桥接", "normsg_guard_zygisk（纯脚本）")
            RowDivider()
            InfoRow("应急开关", "debug.normsg.pkghide=0")
        }

        Spacer(Modifier.height(20.dp))
        SectionTitle("界面与开源许可")
        PanelCard(hasBgImage) {
            InfoRow("界面框架", "Jetpack Compose · Miuix")
            RowDivider()
            InfoRow("当前材质", if (isGlassMode) "AFK-surf/Comma 液态玻璃" else "原生 Miuix")
            RowDivider()
            InfoRow("玻璃来源", "AFK-surf/Comma (AGPL-3.0)")
        }

        Spacer(Modifier.height(14.dp))
        HintText("液态玻璃渲染核心来自 AFK-surf/Comma（GNU AGPL-3.0），本应用保留其原始版权与许可声明。")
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
    val useGlassCard = remember(rev) { ui.glassCards() }
    val alpha = when {
        useGlassCard && hasBgImage -> 0.58f
        useGlassCard -> 0.72f
        hasBgImage -> 0.82f
        else -> 1f
    }
    val bg = MiuixTheme.colorScheme.surfaceContainer.copy(alpha = alpha)
    val mod = if (useGlassCard) {
        val rim = Color.White.copy(alpha = if (ui.theme() == ColorSchemeMode.Dark) 0.16f else 0.70f)
        Modifier
            .fillMaxWidth()
            .border(0.75.dp, rim, RoundedCornerShape(22.dp))
    } else {
        Modifier.fillMaxWidth()
    }
    Card(
        modifier = mod,
        cornerRadius = 22.dp,
        colors = CardDefaults.defaultColors(color = bg),
        insideMargin = contentPadding,
        content = content
    )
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
private fun InfoRow(key: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(key, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Text(value, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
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
        Text(key, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Text(
            value,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = if (ok) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary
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
    val bg = if (isSelected) {
        MiuixTheme.colorScheme.primary.copy(alpha = 0.14f)
    } else {
        MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f)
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

@Composable
private fun ActionButton(text: String, subtle: Boolean = false, onClick: () -> Unit) {
    val ui = LocalPanelController.current
    val rev = ui.revision.value
    val glow = remember(rev) { ui.buttonGlow() } && !subtle
    val bg = if (subtle) {
        MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    } else {
        MiuixTheme.colorScheme.primary
    }
    val fg = if (subtle) MiuixTheme.colorScheme.onSurface else MiuixTheme.colorScheme.onPrimary
    val mod = if (glow) {
        val glowColor = MiuixTheme.colorScheme.primary.copy(alpha = 0.45f)
        Modifier
            .height(36.dp)
            .shadow(elevation = 10.dp, shape = RoundedCornerShape(50), ambientColor = glowColor, spotColor = glowColor)
            .clip(RoundedCornerShape(50))
            .background(bg)
            .border(0.75.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp)
    } else {
        Modifier
            .height(36.dp)
            .clip(RoundedCornerShape(50))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp)
    }
    Box(
        modifier = mod,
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

@Composable
private fun SwitchRow(
    title: String,
    summary: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    scope: String? = null
) {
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
        Switch(checked = checked, onCheckedChange = { onChange(it) })
    }
}
