package dev.probe.normsg

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.registerForActivityResult
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.view.WindowCompat
import com.qyin.liquidglass.GlassLens
import com.qyin.liquidglass.GlassStyle
import com.qyin.liquidglass.compose.GlassButton
import com.qyin.liquidglass.compose.GlassSlider
import com.qyin.liquidglass.compose.GlassSurface
import com.qyin.liquidglass.compose.GlassSwitch
import com.qyin.liquidglass.compose.GlassTabsWithIcons
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Info
import top.yukonga.miuix.kmp.icon.extended.Settings
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController
import java.io.File
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    private lateinit var background: BackgroundView
    private lateinit var controller: PanelController
    private var lastNightMode = -1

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
        super.onCreate(savedInstanceState)
        val themeMode = UiPrefs.theme(this)
        val theme = ThemeController(themeMode)

        // Three sibling layers so chrome (top bar blur + bottom glass bar) physically sits ABOVE the
        // scrolling cards and samples background + contentView with zero recursive draw or pre-draw spin.
        background = BackgroundView(this)
        val sharedState = SharedPanelState()
        val contentView = ComposeView(this)
        val chromeView = ComposeView(this)

        controller = PanelController(this, background, contentView, sharedState) {
            pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        controller.reloadBackground()

        contentView.setContent {
            CompositionLocalProvider(LocalPanelController provides controller) {
                MiuixTheme(controller = theme) {
                    GuardContent(sharedState)
                }
            }
        }
        chromeView.setContent {
            CompositionLocalProvider(LocalPanelController provides controller) {
                MiuixTheme(controller = theme) {
                    GuardChrome(sharedState)
                }
            }
        }

        val root = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            addView(this@MainActivity.background, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(contentView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(chromeView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        setContentView(root)
        applySystemBars(themeMode)
        lastNightMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
    }

    private fun applySystemBars(mode: ColorSchemeMode) {
        val dark = when (mode) {
            ColorSchemeMode.Light -> false
            ColorSchemeMode.Dark -> true
            else -> isSystemNight()
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }

    private fun isSystemNight() =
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
}

class SharedPanelState {
    val tab = mutableStateOf(0)
    val scrolls = List(4) { ScrollState(0) }
    val appBarState = TopAppBarState(-Float.MAX_VALUE, 0f, 0f)
    val topBarHeightPx = mutableIntStateOf(0)
    val scrollTick = mutableIntStateOf(0)
    val barVisible = mutableStateOf(true)
}

val LocalPanelController = staticCompositionLocalOf<PanelController> { error("PanelController not provided") }

class PanelController(
    private val activity: Activity,
    val background: BackgroundView,
    val contentView: View,
    val state: SharedPanelState,
    private val pickImage: () -> Unit
) {
    val revision = mutableStateOf(0)
    val hasBackgroundImage = mutableStateOf(false)

    fun theme(): ColorSchemeMode = UiPrefs.theme(activity)
    fun setTheme(mode: ColorSchemeMode) { UiPrefs.setTheme(activity, mode); activity.recreate() }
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
        state.scrollTick.intValue++
    }
    fun blur(): Float = UiPrefs.blur(activity)
    fun setBlur(value: Float) = change { UiPrefs.setBlur(activity, value) }
    fun liquidGlass(): Boolean = UiPrefs.liquidGlass(activity)
    fun setLiquidGlass(value: Boolean) = change { UiPrefs.setLiquidGlass(activity, value) }
    fun glassMaterial(): Float = UiPrefs.glassMaterial(activity)
    fun setGlassMaterial(value: Float) = change { UiPrefs.setGlassMaterial(activity, value) }
    fun collapseTitle(): Boolean = UiPrefs.collapseTitle(activity)
    fun setCollapseTitle(value: Boolean) = change { UiPrefs.setCollapseTitle(activity, value) }
    fun hideBar(): Boolean = UiPrefs.hideBar(activity)
    fun setHideBar(value: Boolean) = change { UiPrefs.setHideBar(activity, value) }
    private fun change(block: () -> Unit) { block(); revision.value++; state.scrollTick.intValue++ }
}

private val OhideHomeIcon: ImageVector by lazy {
    ImageVector.Builder("OhideHome", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = null, stroke = SolidColor(Color.Black), strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(3.5f, 10.5f); lineTo(12f, 3.8f); lineTo(20.5f, 10.5f)
            moveTo(5.8f, 9.2f); lineTo(5.8f, 19.5f); curveTo(5.8f, 20.1f, 6.2f, 20.5f, 6.8f, 20.5f)
            lineTo(17.2f, 20.5f); curveTo(17.8f, 20.5f, 18.2f, 20.1f, 18.2f, 19.5f); lineTo(18.2f, 9.2f)
            moveTo(9.8f, 20.5f); lineTo(9.8f, 14.5f); lineTo(14.2f, 14.5f); lineTo(14.2f, 20.5f)
        }
    }.build()
}

private val OhidePulseIcon: ImageVector by lazy {
    ImageVector.Builder("OhidePulse", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = null, stroke = SolidColor(Color.Black), strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(3f, 12.5f); lineTo(7.2f, 12.5f); lineTo(9.8f, 6.2f); lineTo(13.6f, 18.2f); lineTo(16.4f, 12.5f); lineTo(21f, 12.5f)
        }
    }.build()
}

private val TAB_ITEMS by lazy {
    listOf(OhideHomeIcon to "首页", OhidePulseIcon to "隐藏与状态", MiuixIcons.Settings to "设置", MiuixIcons.Info to "关于")
}
private val TAB_TITLES = listOf("Ohide", "隐藏与状态", "设置", "关于")
private val TAB_SUBS = listOf("手机管家 · 家庭守护", "6 个系统组件 · 风险与黑名单", "外观", "模块信息")

@Composable
private fun GuardContent(shared: SharedPanelState) {
    val ui = LocalPanelController.current
    val rev = ui.revision.value
    val hideBar = remember(rev) { ui.hideBar() }
    val tab = shared.tab.value
    val scroll = shared.scrolls[tab]

    val surface = MiuixTheme.colorScheme.surface
    SideEffect { ui.background.pageColor = surface.toArgb() }

    LaunchedEffect(scroll, hideBar) {
        var last = scroll.value
        snapshotFlow { scroll.value }.collect { value ->
            shared.scrollTick.intValue++
            if (!hideBar) shared.barVisible.value = true
            else if (value > last + 1) shared.barVisible.value = false
            else if (value < last - 1 || value <= 0) shared.barVisible.value = true
            last = value
        }
    }
    LaunchedEffect(tab) {
        shared.appBarState.heightOffset = 0f
        shared.barVisible.value = true
        shared.scrollTick.intValue++
    }

    val density = LocalDensity.current
    val fallbackTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 92.dp
    val topPad = if (shared.topBarHeightPx.intValue > 0) with(density) { shared.topBarHeightPx.intValue.toDp() } else fallbackTop

    val scrollBehavior = MiuixScrollBehavior(state = shared.appBarState)
    Box(Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection)) {
        when (tab) {
            0 -> HomeScreen(scroll, topPad)
            1 -> HideAndStatusScreen(scroll, topPad)
            2 -> SettingsScreen(scroll, topPad)
            else -> AboutScreen(scroll, topPad)
        }
    }
}

@Composable
private fun GuardChrome(shared: SharedPanelState) {
    val ui = LocalPanelController.current
    val rev = ui.revision.value
    val collapseTitle = remember(rev) { ui.collapseTitle() }
    val hideBar = remember(rev) { ui.hideBar() }
    val glass = remember(rev) { ui.liquidGlass() }
    val tab = shared.tab.value
    val scroll = shared.scrolls[tab]

    val scrollBehavior = MiuixScrollBehavior(state = shared.appBarState)
    Box(Modifier.fillMaxSize()) {
        TopBarWithLiveBlur(
            title = TAB_TITLES[tab],
            subtitle = TAB_SUBS[tab],
            scrollBehavior = if (collapseTitle) scrollBehavior else null,
            scrollValue = scroll.value,
            scrollTick = shared.scrollTick.intValue,
            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().onSizeChanged { shared.topBarHeightPx.intValue = it.height }
        )

        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            AnimatedVisibility(
                visible = !hideBar || shared.barVisible.value,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut()
            ) {
                if (glass) GlassBottomBar(tab, shared.scrollTick.intValue) { shared.tab.value = it }
                else MiuixBottomBar(tab) { shared.tab.value = it }
            }
        }
    }
}

@Composable
private fun TopBarWithLiveBlur(
    title: String,
    subtitle: String,
    scrollBehavior: ScrollBehavior?,
    scrollValue: Int,
    scrollTick: Int,
    modifier: Modifier = Modifier
) {
    val ui = LocalPanelController.current
    val rev = ui.revision.value
    val blurPref = remember(rev) { ui.blur() }
    val glass = remember(rev) { ui.liquidGlass() }
    val density = LocalDensity.current.density
    val surface = MiuixTheme.colorScheme.surface
    val blurNode = remember { RenderNode("ohide-topbar-blur") }
    val pos = remember { mutableStateOf(Offset.Zero) }

    val scrollFactor = (scrollValue / (48f * density)).coerceIn(0f, 1f)
    val blurRadiusPx = (blurPref * 28f * density).coerceAtLeast(1f)
    val veilAlpha = if (glass) 0.28f + 0.36f * scrollFactor else 0.72f + 0.24f * scrollFactor

    Box(
        modifier = modifier
            .onGloballyPositioned { pos.value = it.positionInRoot() }
            .drawBehind {
                if (scrollTick < 0) return@drawBehind
                val w = size.width.roundToInt()
                val h = size.height.roundToInt()
                if (w <= 0 || h <= 0) return@drawBehind
                val canvas = drawContext.canvas.nativeCanvas
                if (canvas.isHardwareAccelerated && blurPref > 0.01f && scrollValue > 0) {
                    val p = pos.value
                    blurNode.setPosition(0, 0, w, h)
                    blurNode.setRenderEffect(RenderEffect.createBlurEffect(blurRadiusPx, blurRadiusPx, Shader.TileMode.CLAMP))
                    val rec = blurNode.beginRecording(w, h)
                    try {
                        rec.translate(-p.x, -p.y)
                        ui.background.draw(rec)
                        ui.contentView.draw(rec)
                    } finally {
                        blurNode.endRecording()
                    }
                    canvas.drawRenderNode(blurNode)
                    drawRect(color = surface.copy(alpha = veilAlpha))
                } else if (scrollValue > 0) {
                    drawRect(color = surface.copy(alpha = veilAlpha))
                }
            }
    ) {
        TopAppBar(title = title, largeTitle = title, subtitle = subtitle, color = Color.Transparent, scrollBehavior = scrollBehavior)
    }
}

@Composable
private fun MiuixBottomBar(tab: Int, onSelect: (Int) -> Unit) {
    NavigationBar {
        TAB_ITEMS.forEachIndexed { index, item ->
            NavigationBarItem(selected = tab == index, onClick = { onSelect(index) }, icon = item.first, label = item.second)
        }
    }
}

@Composable
private fun GlassBottomBar(tab: Int, scrollTick: Int, onSelect: (Int) -> Unit) {
    val ui = LocalPanelController.current
    val rev = ui.revision.value
    val blurPref = remember(rev) { ui.blur() }
    val colors = MiuixTheme.colorScheme
    val isDark = colors.surface.red < 0.5f
    val density = LocalDensity.current.density
    val barNode = remember { RenderNode("ohide-bottombar-blur") }
    val pos = remember { mutableStateOf(Offset.Zero) }

    val blurRadiusPx = (blurPref.coerceAtLeast(0.45f) * 32f * density).coerceAtLeast(18f)
    // Soft high-opacity frosted veil so underlying card text melts into calm blur and the 4 icons pop.
    val veilColor = if (isDark) colors.surface.copy(alpha = 0.72f) else Color.White.copy(alpha = 0.76f)
    val style = remember(rev, colors.onSurface, colors.primary) {
        GlassStyle().apply {
            foreground = colors.onSurface.toArgb()
            accent = colors.primary.toArgb()
            material = 1f
            frost = (blurPref * 2f).coerceIn(1.1f, 2f)
        }
    }
    // Feed Qyin ONLY the pre-blurred backdrop (wallpaper + blurred contentView) so unblurred text never bleeds through.
    val backdrop = remember(ui.background, ui.contentView, scrollTick, blurRadiusPx, veilColor) {
        GlassLens.Backdrop { canvas ->
            val p = pos.value
            val w = canvas.width
            val h = canvas.height
            if (w > 0 && h > 0 && canvas.isHardwareAccelerated) {
                barNode.setPosition(0, 0, w, h)
                barNode.setRenderEffect(
                    RenderEffect.createBlurEffect(blurRadiusPx, blurRadiusPx, Shader.TileMode.CLAMP)
                )
                val rec = barNode.beginRecording(w, h)
                try {
                    rec.translate(-p.x, -p.y)
                    ui.background.draw(rec)
                    ui.contentView.draw(rec)
                } finally {
                    barNode.endRecording()
                }
                canvas.drawRenderNode(barNode)
                val paint = android.graphics.Paint().apply { color = veilColor.toArgb() }
                canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
            } else {
                val save = canvas.save()
                canvas.translate(-p.x, -p.y)
                ui.background.draw(canvas)
                canvas.restoreToCount(save)
                val paint = android.graphics.Paint().apply { color = veilColor.toArgb() }
                canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
            }
        }
    }

    Box(
        Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 28.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        GlassTabsWithIcons(
            count = TAB_ITEMS.size,
            selected = tab,
            onSelect = onSelect,
            modifier = Modifier
                .fillMaxWidth()
                .height(60.dp)
                .clip(RoundedCornerShape(percent = 50))
                .onGloballyPositioned { pos.value = it.positionInRoot() }
                .drawBehind {
                    if (scrollTick < 0) return@drawBehind
                    val w = size.width.roundToInt()
                    val h = size.height.roundToInt()
                    if (w <= 0 || h <= 0) return@drawBehind
                    val canvas = drawContext.canvas.nativeCanvas
                    if (canvas.isHardwareAccelerated) {
                        val p = pos.value
                        barNode.setPosition(0, 0, w, h)
                        barNode.setRenderEffect(
                            RenderEffect.createBlurEffect(blurRadiusPx, blurRadiusPx, Shader.TileMode.CLAMP)
                        )
                        val rec = barNode.beginRecording(w, h)
                        try {
                            rec.translate(-p.x, -p.y)
                            ui.background.draw(rec)
                            ui.contentView.draw(rec)
                        } finally {
                            barNode.endRecording()
                        }
                        canvas.drawRenderNode(barNode)
                    }
                    drawRect(color = veilColor)
                },
            style = style,
            backdrop = backdrop,
            caption = null
        ) { index ->
            Icon(
                imageVector = TAB_ITEMS[index].first,
                contentDescription = TAB_ITEMS[index].second,
                tint = if (tab == index) colors.primary else colors.onSurfaceVariantSummary,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

// ---------------------------------------------------------------- 页面

private fun Modifier.pageScroll(scroll: ScrollState): Modifier = verticalScroll(scroll)

@Composable
private fun HomeScreen(scroll: ScrollState, topPad: Dp) {
    val ctx = localContext()
    val prefs = remember { Settings.of(ctx) }

    var provider by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_PROVIDER, true)) }
    var afb by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_ANTI_FRAUD, true)) }
    var pmFull by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_PM_FULL_SCORE, true)) }
    var pmVirus by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_PM_VIRUS_SAFE, true)) }
    var pmInstall by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_PM_INSTALL_RISK, true)) }
    var pmFamily by remember { mutableStateOf(prefs.getBoolean(Settings.KEY_PM_FAMILY_GUARD, true)) }

    Column(
        Modifier.fillMaxSize().pageScroll(scroll).padding(horizontal = 16.dp).padding(top = topPad + 8.dp, bottom = 140.dp)
    ) {
        SectionTitle("状态")
        PanelSurface {
            InfoRow("模块状态", "已装载")
            RowDivider()
            InfoRow("作用范围", "6 个系统安全组件")
            RowDivider()
            InfoRow("版本", appVersion(ctx))
        }

        Spacer(Modifier.height(22.dp))
        SectionTitle("手机管家 · 增强项")
        PanelSurface {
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

        Spacer(Modifier.height(22.dp))
        SectionTitle("手机管家 · 接管项")
        PanelSurface {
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
private fun HideAndStatusScreen(scroll: ScrollState, topPad: Dp) {
    val ctx = localContext()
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

    fun refresh() {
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

    LaunchedEffect(Unit) { refresh() }

    Column(
        Modifier.fillMaxSize().pageScroll(scroll).padding(horizontal = 16.dp).padding(top = topPad + 8.dp, bottom = 140.dp)
    ) {
        SectionTitle("运行状态")
        PanelSurface {
            val s = status
            var first = true
            @Composable fun line() { if (!first) RowDivider(); first = false }
            when {
                s == null -> { line(); InfoRow("状态", if (loading) "读取中…" else "未读取") }
                s.error != null -> { line(); InfoRow("读取失败", s.error) }
                !s.rootOk -> { line(); InfoRow("root 权限", "未授权") }
                else -> {
                    line(); StatusRow("属性桥接模块", s.propsModuleVersion.isNotEmpty(), if (s.propsModuleVersion.isNotEmpty()) s.propsModuleVersion else "未安装")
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
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.Center) {
                PanelButton(text = if (loading) "读取中…" else "刷新状态", onClick = { refresh() })
            }
        }

        if (status?.rootOk == false && status?.error == null) {
            Spacer(Modifier.height(12.dp))
            PanelSurface(contentPadding = PaddingValues(16.dp)) {
                Text("需要 root 权限", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                Text(
                    "本面板通过 su 读取模块与属性状态。请打开 KernelSU → 超级用户 → Ohide → 允许，然后点「刷新状态」。",
                    fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                )
            }
        }

        Spacer(Modifier.height(22.dp))
        SectionTitle("应用隐藏 · 目标组件开关")
        PanelSurface {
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

        Spacer(Modifier.height(22.dp))
        SectionTitle("黑名单管理 (${blacklist.size})")
        PanelSurface {
            Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextField(
                    value = newPkg,
                    onValueChange = { newPkg = it },
                    label = "输入包名（如 com.example.app）",
                    useLabelAsPlaceholder = true,
                    singleLine = true,
                    modifier = Modifier.weight(1f).height(44.dp)
                )
                PanelButton(text = "添加", onClick = {
                    val trimmed = newPkg.trim()
                    when {
                        !CapturedRiskStore.isValidPackageName(trimmed) -> Toast.makeText(ctx, "包名格式不正确", Toast.LENGTH_SHORT).show()
                        CapturedRiskStore.isProtectedPackage(ctx, trimmed, null) -> Toast.makeText(ctx, "受保护包或系统包不可隐藏", Toast.LENGTH_SHORT).show()
                        CapturedRiskStore.addToBlacklist(ctx, trimmed) -> { newPkg = ""; reloadLists(); Toast.makeText(ctx, "已加入黑名单", Toast.LENGTH_SHORT).show() }
                        else -> Toast.makeText(ctx, "已在黑名单中", Toast.LENGTH_SHORT).show()
                    }
                })
            }
            if (blacklist.isEmpty()) {
                RowDivider()
                InfoRow("黑名单", "空")
            } else {
                blacklist.forEach { pkg ->
                    RowDivider()
                    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(pkg, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        PanelButton(text = "移除", onClick = { CapturedRiskStore.removeFromBlacklist(ctx, pkg); reloadLists() })
                    }
                }
            }
        }

        Spacer(Modifier.height(22.dp))
        SectionTitle("已捕获风险包 (${captured.size})")
        PanelSurface {
            Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PanelButton(text = "刷新", onClick = { reloadLists() })
                if (captured.isNotEmpty()) {
                    PanelButton(text = "清空记录", onClick = { CapturedRiskStore.clearCaptured(ctx); reloadLists() })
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
                    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(item.pkg, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text("${item.source} · ${if (item.ts > 0) fmt.format(java.util.Date(item.ts)) else "-"}", fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        }
                        Spacer(Modifier.width(8.dp))
                        if (inList) ScopeChip("已隐藏")
                        else PanelButton(text = "拉黑", onClick = {
                            if (CapturedRiskStore.addToBlacklist(ctx, item.pkg)) { reloadLists(); Toast.makeText(ctx, "已加入黑名单", Toast.LENGTH_SHORT).show() }
                            else Toast.makeText(ctx, "受保护包或系统包不可隐藏", Toast.LENGTH_SHORT).show()
                        })
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        HintText("属性桥接模块只同步 debug.normsg.* 开关，不含原生 Hook 或 WebUI，可与原版 wxhelper_zygisk_hide 长期并存。")
    }
}

@Composable
private fun SettingsScreen(scroll: ScrollState, topPad: Dp) {
    val ctx = localContext()
    val ui = LocalPanelController.current
    val rev = ui.revision.value
    val theme = remember(rev) { ui.theme() }
    val blur = remember(rev) { ui.blur() }
    val glass = remember(rev) { ui.liquidGlass() }
    val material = remember(rev) { ui.glassMaterial() }
    val collapse = remember(rev) { ui.collapseTitle() }
    val hideBar = remember(rev) { ui.hideBar() }
    val hasImage by ui.hasBackgroundImage
    var useImage by remember(rev) { mutableStateOf(UiPrefs.useBgImage(ctx)) }

    Column(
        Modifier.fillMaxSize().pageScroll(scroll).padding(horizontal = 16.dp).padding(top = topPad + 8.dp, bottom = 140.dp)
    ) {
        SectionTitle("外观")
        PanelSurface {
            RowLabel("主题")
            Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ChoiceChip("跟随系统", theme == ColorSchemeMode.System) { ui.setTheme(ColorSchemeMode.System) }
                ChoiceChip("浅色", theme == ColorSchemeMode.Light) { ui.setTheme(ColorSchemeMode.Light) }
                ChoiceChip("深色", theme == ColorSchemeMode.Dark) { ui.setTheme(ColorSchemeMode.Dark) }
            }
            RowDivider()
            SwitchRow(title = "液态玻璃材质", summary = "使用 Qyin Liquid Glass 折射材质与滑动透镜底栏。", checked = glass, onChange = { ui.setLiquidGlass(it) })
            if (glass) {
                RowDivider()
                Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("玻璃雾面程度", fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        Text("${(material * 100).roundToInt()}%", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    }
                    Spacer(Modifier.height(6.dp))
                    val (posMod, backdrop) = rememberGlassBackdrop()
                    val style = rememberGlassStyle(panel = false)
                    GlassSlider(value = material, onValueChange = { ui.setGlassMaterial(it) }, modifier = Modifier.fillMaxWidth().then(posMod), style = style, backdrop = backdrop)
                }
            }
            RowDivider()
            SwitchRow(
                title = "自定义背景图",
                summary = "把一张图片铺在面板最底层，玻璃会透过它折射。图片只保存在本机。",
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
            Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PanelButton(text = "选择图片", onClick = { ui.pickBackground() })
                if (hasImage) PanelButton(text = "移除图片", onClick = { useImage = false; ui.removeBackground() })
            }
            RowDivider()
            Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("玻璃模糊程度", fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    Text("${(blur * 100).roundToInt()}%", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                }
                Spacer(Modifier.height(6.dp))
                if (glass) {
                    val (posMod, backdrop) = rememberGlassBackdrop()
                    val style = rememberGlassStyle(panel = false)
                    GlassSlider(value = blur, onValueChange = { ui.setBlur(it) }, modifier = Modifier.fillMaxWidth().then(posMod), style = style, backdrop = backdrop)
                } else {
                    Slider(value = blur, onValueChange = { ui.setBlur(it) }, modifier = Modifier.fillMaxWidth(), valueRange = 0f..1f)
                }
            }
            RowDivider()
            SwitchRow(title = "下滑收起标题", summary = "页面向上滚动时，顶部的大标题收成一行小标题。", checked = collapse, onChange = { ui.setCollapseTitle(it) })
            RowDivider()
            SwitchRow(title = "上滑收起底栏", summary = "页面向上滚动时底栏跟着滑走，向下滚动或回到顶部再出现。", checked = hideBar, onChange = { ui.setHideBar(it) })
        }
    }
}

@Composable
private fun AboutScreen(scroll: ScrollState, topPad: Dp) {
    val ctx = localContext()
    Column(
        Modifier.fillMaxSize().pageScroll(scroll).padding(horizontal = 16.dp).padding(top = topPad + 8.dp, bottom = 170.dp)
    ) {
        SectionTitle("信息")
        PanelSurface {
            InfoRow("名称", "Ohide"); RowDivider()
            InfoRow("版本", appVersion(ctx)); RowDivider()
            InfoRow("框架", "LSPosed / Xposed"); RowDivider()
            InfoRow("作用范围", "6 个系统安全组件")
        }
        Spacer(Modifier.height(22.dp))
        SectionTitle("精简架构")
        PanelSurface {
            InfoRow("风险接口", "AppRiskProvider ret=-3"); RowDivider()
            InfoRow("手机管家增强", "满分 / 病毒安全 / 安装风险 / 反诈静默"); RowDivider()
            InfoRow("家庭守护", "拦截风险安装事件"); RowDivider()
            InfoRow("属性桥接", "normsg_guard_zygisk（纯脚本）")
        }
        Spacer(Modifier.height(22.dp))
        SectionTitle("界面")
        PanelSurface {
            InfoRow("液态玻璃", "Qyin Liquid Glass (MIT)"); RowDivider()
            InfoRow("界面框架", "Jetpack Compose · Miuix")
        }
    }
}

// ---------------------------------------------------------------- Qyin 玻璃组件

@Composable
private fun rememberGlassBackdrop(
    includeContent: Boolean = false,
    scrollTick: Int = 0
): Pair<Modifier, GlassLens.Backdrop> {
    val ui = LocalPanelController.current
    val pos = remember { mutableStateOf(Offset.Zero) }
    val backdrop = remember(ui.background, ui.contentView, includeContent, scrollTick) {
        GlassLens.Backdrop { canvas ->
            val p = pos.value
            val save = canvas.save()
            canvas.translate(-p.x, -p.y)
            ui.background.draw(canvas)
            if (includeContent) ui.contentView.draw(canvas)
            canvas.restoreToCount(save)
        }
    }
    val modifier = Modifier.onGloballyPositioned { pos.value = it.positionInRoot() }
    return modifier to backdrop
}

@Composable
private fun rememberGlassStyle(panel: Boolean): GlassStyle {
    val ui = LocalPanelController.current
    val rev = ui.revision.value
    val colors = MiuixTheme.colorScheme
    val blur = remember(rev) { ui.blur() }
    val materialValue = remember(rev) { ui.glassMaterial() }
    return remember(rev, panel, colors.onSurface, colors.primary) {
        GlassStyle().apply {
            foreground = colors.onSurface.toArgb()
            accent = colors.primary.toArgb()
            material = materialValue
            frost = (blur * 2f).coerceIn(0f, 2f)
            if (panel) radius(22f)
        }
    }
}

@Composable
private fun PanelSurface(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    // Exact 1.0 (1) default card: Miuix Card(cornerRadius = 22.dp) — clean, zero heavy dark bevel border.
    Card(modifier = modifier.fillMaxWidth(), cornerRadius = 22.dp) {
        Column(Modifier.fillMaxWidth().padding(contentPadding), content = content)
    }
}

@Composable
private fun PanelButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Button(onClick = onClick, modifier = modifier) {
        Text(text, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun PanelChip(
    text: String,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
    fontSize: androidx.compose.ui.unit.TextUnit = 13.sp
) {
    val colors = MiuixTheme.colorScheme
    val clickMod = if (onClick != null) Modifier.clickable { onClick() } else Modifier
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) colors.primary.copy(alpha = 0.16f) else colors.onSurface.copy(alpha = 0.08f))
            .then(clickMod)
            .padding(horizontal = 12.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            fontSize = fontSize,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) colors.primary else colors.onSurfaceVariantSummary,
            maxLines = 1
        )
    }
}

// ---------------------------------------------------------------- 基础行组件

private fun appVersion(ctx: Context): String = runCatching {
    val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
    "${info.versionName} (${PackageInfoCompat.getLongVersionCode(info)})"
}.getOrDefault("")

@Composable private fun localContext(): Context = androidx.compose.ui.platform.LocalContext.current

@Composable
private fun SectionTitle(text: String) {
    Text(text, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.padding(start = 6.dp, bottom = 8.dp))
}

@Composable
private fun HintText(text: String) {
    Text(text, fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.padding(horizontal = 6.dp))
}

@Composable
private fun RowDivider() {
    Box(Modifier.fillMaxWidth().height(0.75.dp).background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.08f)))
}

@Composable
private fun RowLabel(text: String) {
    Text(text, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 12.dp, bottom = 10.dp))
}

@Composable
private fun InfoRow(key: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(key, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Text(value, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun StatusRow(key: String, ok: Boolean, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (ok) "●" else "○", fontSize = 12.sp, color = if (ok) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary)
        Spacer(Modifier.width(10.dp))
        Text(key, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Text(value, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = if (ok) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary)
    }
}

@Composable private fun ScopeChip(text: String) = PanelChip(text = text, fontSize = 10.sp)

@Composable private fun ChoiceChip(text: String, isSelected: Boolean, onClick: () -> Unit) = PanelChip(text = text, selected = isSelected, onClick = onClick)

@Composable
private fun SwitchRow(title: String, summary: String, checked: Boolean, onChange: (Boolean) -> Unit, scope: String? = null) {
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                if (scope != null) { Spacer(Modifier.width(6.dp)); ScopeChip(scope) }
            }
            Spacer(Modifier.height(2.dp))
            Text(summary, fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
        Spacer(Modifier.width(12.dp))
        // Always use Miuix native Switch (solid blue track + crisp solid white thumb, matching 1.0 (1)).
        Switch(checked = checked, onCheckedChange = { onChange(it) })
    }
}
