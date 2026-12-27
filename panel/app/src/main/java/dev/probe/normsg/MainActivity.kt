package dev.probe.normsg

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.registerForActivityResult
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.view.WindowCompat
import surf.comma.android.ui.widget.BackdropBlurLayout
import surf.comma.android.ui.widget.LiquidGlass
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
    private lateinit var host: BackdropBlurLayout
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
        // Comma's material is opt-in: every glass piece reads this before it is created.
        LiquidGlass.enabled = true
        val themeMode = UiPrefs.theme(this)
        val theme = ThemeController(themeMode)
        val tab = mutableStateOf(0)

        // Comma's page recorder holds only the background, so that is all the glass samples; the page is drawn
        // above it and registers its pieces of glass with the recorder (GlassPatches), which draws them itself.
        host = BackdropBlurLayout(this).apply {
            mode = BackdropBlurLayout.Mode.GLASS
            blurRadiusPx = UiPrefs.blur(this@MainActivity) * MAX_BLUR_DP * resources.displayMetrics.density
        }
        background = BackgroundView(this)
        host.addView(background, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val patches = GlassPatches(host)
        controller = PanelController(this, host, background, patches) { pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
        controller.reloadBackground()

        val page = ComposeView(this).apply {
            setContent {
                CompositionLocalProvider(
                    LocalGlassPatches provides patches,
                    LocalPanelController provides controller
                ) {
                    MiuixTheme(controller = theme) { GuardApp(tab.value) { tab.value = it } }
                }
            }
        }
        // The host's recorded content must include the page, so the bar's glass (and the page's own glass) refracts
        // what is scrolled beneath it, not just the wallpaper. The host has no page as a child (its patches are drawn
        // under the page, so text sits above the glass), so the page is recorded into a render node and handed to the
        // host as its overlay, which the host draws as part of what the glass samples.
        val pageCopy = android.graphics.RenderNode("page-copy")
        page.addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
            val w = r - l
            val h = b - t
            if (w > 0 && h > 0) {
                pageCopy.setPosition(0, 0, w, h)
                val rec = pageCopy.beginRecording(w, h)
                try {
                    page.draw(rec)
                } finally {
                    pageCopy.endRecording()
                }
                host.overlay = pageCopy
                host.invalidate()
            }
        }
        // Before each frame: only redraw the host when a glass patch actually moved or resized.
        page.viewTreeObserver.addOnPreDrawListener {
            if (patches.sync()) host.invalidate()
            true
        }
        val root = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            addView(host, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(page, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        setContentView(root)
        applySystemBars(themeMode)
        lastNightMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
    }

    /** Icon colours follow the theme in use, not the system's: Android 15+ only honours the insets controller. */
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

    private fun isSystemNight() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val night = newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (night != lastNightMode) {
            // The glass reads its colours once, when it is created: a new night mode needs a new glass.
            lastNightMode = night
            recreate()
        } else {
            applySystemBars(UiPrefs.theme(this))
        }
    }

    private companion object {
        // Pure-icon 4-tab bar items are defined in TAB_ITEMS below.
    }
}

val LocalPanelController = staticCompositionLocalOf<PanelController> { error("PanelController not provided") }

/** The blur slider's top end in dp; Comma's own default is 20dp, the middle of the range. */
private const val MAX_BLUR_DP = 40f

/** What the page may ask of the window: the theme, the background picture, the blur, and the bottom bar. */
class PanelController(
    private val activity: Activity,
    private val host: BackdropBlurLayout,
    val background: BackgroundView,
    val patches: GlassPatches,
    private val pickImage: () -> Unit
) {
    /** Bumped whenever a preference changes, so the page re-reads it. */
    val revision = mutableStateOf(0)
    val hasBackgroundImage = mutableStateOf(false)

    fun theme(): ColorSchemeMode = UiPrefs.theme(activity)

    fun setTheme(mode: ColorSchemeMode) {
        UiPrefs.setTheme(activity, mode)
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
    }

    fun blur(): Float = UiPrefs.blur(activity)

    fun setBlur(value: Float) {
        UiPrefs.setBlur(activity, value)
        host.blurRadiusPx = value * MAX_BLUR_DP * activity.resources.displayMetrics.density
    }

    fun collapseTitle(): Boolean = UiPrefs.collapseTitle(activity)
    fun setCollapseTitle(value: Boolean) = change { UiPrefs.setCollapseTitle(activity, value) }
    fun hideBar(): Boolean = UiPrefs.hideBar(activity)
    fun setHideBar(value: Boolean) = change { UiPrefs.setHideBar(activity, value) }

    private fun change(block: () -> Unit) {
        block()
        revision.value++
    }
}

private val OhideHomeIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "OhideHome",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.9f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(3.5f, 10.5f)
            lineTo(12f, 3.8f)
            lineTo(20.5f, 10.5f)
            moveTo(5.8f, 9.2f)
            lineTo(5.8f, 19.5f)
            curveTo(5.8f, 20.1f, 6.2f, 20.5f, 6.8f, 20.5f)
            lineTo(17.2f, 20.5f)
            curveTo(17.8f, 20.5f, 18.2f, 20.1f, 18.2f, 19.5f)
            lineTo(18.2f, 9.2f)
            moveTo(9.8f, 20.5f)
            lineTo(9.8f, 14.5f)
            lineTo(14.2f, 14.5f)
            lineTo(14.2f, 20.5f)
        }
    }.build()
}

private val OhidePulseIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "OhidePulse",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.9f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(3f, 12.5f)
            lineTo(7.2f, 12.5f)
            lineTo(9.8f, 6.2f)
            lineTo(13.6f, 18.2f)
            lineTo(16.4f, 12.5f)
            lineTo(21f, 12.5f)
        }
    }.build()
}

private val TAB_ITEMS by lazy {
    listOf(
        OhideHomeIcon to "首页",
        OhidePulseIcon to "隐藏与状态",
        MiuixIcons.Settings to "设置",
        MiuixIcons.Info to "关于"
    )
}
private val TAB_TITLES = listOf("Ohide", "隐藏与状态", "设置", "关于")
private val TAB_SUBS = listOf("手机管家 · 家庭守护", "6 个系统组件 · 风险与黑名单", "外观", "模块信息")

@Composable
fun GuardApp(tab: Int, onSelect: (Int) -> Unit) {
    val ui = LocalPanelController.current
    val rev = ui.revision.value
    val collapseTitle = remember(rev) { ui.collapseTitle() }
    val hideBar = remember(rev) { ui.hideBar() }

    val scrolls = remember { List(4) { ScrollState(0) } }
    val scroll = scrolls[tab]
    val appBarState = remember { TopAppBarState(-Float.MAX_VALUE, 0f, 0f) }
    val scrollBehavior = MiuixScrollBehavior(state = appBarState)

    // The page's colour is the background's colour; a picture gets a veil of it.
    val surface = MiuixTheme.colorScheme.surface
    SideEffect { ui.background.pageColor = surface.toArgb() }

    // Scrolling down sends the bar away; coming back up, or reaching the top, brings it back.
    var barVisible by remember { mutableStateOf(true) }
    LaunchedEffect(scroll, hideBar) {
        if (!hideBar) {
            barVisible = true
            return@LaunchedEffect
        }
        var last = scroll.value
        snapshotFlow { scroll.value }.collect { value ->
            if (value > last + 1) barVisible = false
            else if (value < last - 1 || value <= 0) barVisible = true
            last = value
        }
    }
    LaunchedEffect(tab) {
        appBarState.heightOffset = 0f
        barVisible = true
    }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = TAB_TITLES[tab],
                largeTitle = TAB_TITLES[tab],
                subtitle = TAB_SUBS[tab],
                scrollBehavior = if (collapseTitle) scrollBehavior else null
            )
        },
        bottomBar = {
            AnimatedVisibility(
                visible = !hideBar || barVisible,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut()
            ) {
                GlassBottomBar(tab = tab, onSelect = onSelect)
            }
        }
    ) { padding ->
        Box(Modifier.padding(top = padding.calculateTopPadding())) {
            Box(Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)) {
                when (tab) {
                    0 -> HomeScreen(scroll)
                    1 -> HideAndStatusScreen(scroll)
                    2 -> SettingsScreen(scroll)
                    else -> AboutScreen(scroll)
                }
            }
        }
    }
}

@Composable
private fun GlassBottomBar(tab: Int, onSelect: (Int) -> Unit) {
    val isDark = MiuixTheme.colorScheme.surface.red < 0.5f
    val pillColor = if (isDark) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.08f)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        GlassPatch(
            modifier = Modifier.fillMaxWidth().height(60.dp),
            radius = (-1).dp
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(60.dp)
                    .padding(horizontal = 6.dp, vertical = 5.dp)
            ) {
                val slotWidth = maxWidth / TAB_ITEMS.size
                val pillOffset by animateDpAsState(
                    targetValue = slotWidth * tab,
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.85f),
                    label = "tabPillOffset"
                )
                Box(
                    modifier = Modifier
                        .offset(x = pillOffset)
                        .width(slotWidth)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(percent = 50))
                        .background(pillColor)
                )
                Row(modifier = Modifier.fillMaxSize()) {
                    TAB_ITEMS.forEachIndexed { index, (icon, label) ->
                        val tint by animateColorAsState(
                            if (tab == index) MiuixTheme.colorScheme.onSurface
                            else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            label = "tabIconTint"
                        )
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) { onSelect(index) },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = label,
                                modifier = Modifier.size(23.dp),
                                tint = tint
                            )
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 屏幕

private fun Modifier.pageScroll(scroll: ScrollState): Modifier = verticalScroll(scroll)

@Composable
private fun HomeScreen(scroll: ScrollState) {
    val ctx = localContext()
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
            .pageScroll(scroll)
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 140.dp)
    ) {
        SectionTitle("状态")
        GlassPanel {
            InfoRow("模块状态", "已装载")
            RowDivider()
            InfoRow("作用范围", "6 个系统安全组件")
            RowDivider()
            InfoRow("版本", appVersion(ctx))
        }

        Spacer(Modifier.height(22.dp))
        SectionTitle("手机管家 · 增强项")
        GlassPanel {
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
        GlassPanel {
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
private fun HideAndStatusScreen(scroll: ScrollState) {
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
        Modifier
            .fillMaxSize()
            .pageScroll(scroll)
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 140.dp)
    ) {
        SectionTitle("运行状态")
        GlassPanel {
            val s = status
            var first = true
            @Composable fun line() {
                if (!first) RowDivider()
                first = false
            }
            when {
                s == null -> { line(); InfoRow("状态", if (loading) "读取中…" else "未读取") }
                s.error != null -> { line(); InfoRow("读取失败", s.error) }
                !s.rootOk -> {
                    line(); InfoRow("root 权限", "未授权")
                }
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
                GlassCapsuleButton(
                    text = if (loading) "读取中…" else "刷新状态",
                    onClick = { refresh() }
                )
            }
        }

        if (status?.rootOk == false && status?.error == null) {
            Spacer(Modifier.height(12.dp))
            GlassPanel(contentPadding = PaddingValues(16.dp)) {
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
        GlassPanel {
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
        GlassPanel {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TextField(
                    value = newPkg,
                    onValueChange = { newPkg = it },
                    label = "输入包名（如 com.example.app）",
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                GlassCapsuleButton(text = "添加", onClick = {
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
                        GlassCapsuleButton(text = "移除", onClick = {
                            CapturedRiskStore.removeFromBlacklist(ctx, pkg)
                            reloadLists()
                        })
                    }
                }
            }
        }

        Spacer(Modifier.height(22.dp))
        SectionTitle("已捕获风险包 (${captured.size})")
        GlassPanel {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                GlassCapsuleButton(text = "刷新", onClick = { reloadLists() })
                if (captured.isNotEmpty()) {
                    GlassCapsuleButton(text = "清空记录", onClick = {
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
                            GlassCapsuleButton(text = "拉黑", onClick = {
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
        HintText("属性桥接模块只同步 debug.normsg.* 开关，不含原生 Hook 或 WebUI，可与原版 wxhelper_zygisk_hide 长期并存。")
    }
}

@Composable
private fun SettingsScreen(scroll: ScrollState) {
    val ctx = localContext()
    val ui = LocalPanelController.current
    val rev = ui.revision.value
    val theme = remember(rev) { ui.theme() }
    val blur = remember(rev) { ui.blur() }
    val collapse = remember(rev) { ui.collapseTitle() }
    val hideBar = remember(rev) { ui.hideBar() }
    val hasImage by ui.hasBackgroundImage
    var useImage by remember(rev) { mutableStateOf(UiPrefs.useBgImage(ctx)) }

    Column(
        Modifier
            .fillMaxSize()
            .pageScroll(scroll)
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 140.dp)
    ) {
        SectionTitle("外观")
        GlassPanel {
            RowLabel("主题")
            Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ChoiceChip("跟随系统", theme == ColorSchemeMode.System) { ui.setTheme(ColorSchemeMode.System) }
                ChoiceChip("浅色", theme == ColorSchemeMode.Light) { ui.setTheme(ColorSchemeMode.Light) }
                ChoiceChip("深色", theme == ColorSchemeMode.Dark) { ui.setTheme(ColorSchemeMode.Dark) }
            }
            RowDivider()
            SwitchRow(
                title = "自定义背景图",
                summary = "把一张图片铺在面板最底层，玻璃会透过它折射。图片只保存在本机。",
                checked = useImage,
                onChange = { on ->
                    useImage = on
                    if (on) {
                        if (ui.hasBackgroundImage.value) {
                            UiPrefs.setUseBgImage(ctx, true)
                        } else {
                            UiPrefs.setUseBgImage(ctx, true)
                            ui.pickBackground()
                        }
                    } else {
                        UiPrefs.setUseBgImage(ctx, false)
                    }
                    ui.reloadBackground()
                }
            )
            Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassCapsuleButton(text = "选择图片", onClick = { ui.pickBackground() })
                if (hasImage) GlassCapsuleButton(text = "移除图片", onClick = {
                    useImage = false
                    ui.removeBackground()
                })
            }
            RowDivider()
            Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("玻璃模糊程度", fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    Text("${(blur * 100).roundToInt()}%", fontSize = 14.sp, fontWeight = FontWeight.Medium)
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
private fun AboutScreen(scroll: ScrollState) {
    val ctx = localContext()
    Column(
        Modifier
            .fillMaxSize()
            .pageScroll(scroll)
            .padding(horizontal = 16.dp)
            .padding(top = 8.dp, bottom = 170.dp)
    ) {
        SectionTitle("信息")
        GlassPanel {
            InfoRow("名称", "Ohide")
            RowDivider()
            InfoRow("版本", appVersion(ctx))
            RowDivider()
            InfoRow("框架", "LSPosed / Xposed")
            RowDivider()
            InfoRow("作用范围", "6 个系统安全组件")
        }

        Spacer(Modifier.height(22.dp))
        SectionTitle("精简架构")
        GlassPanel {
            InfoRow("风险接口", "AppRiskProvider ret=-3")
            RowDivider()
            InfoRow("手机管家增强", "满分 / 病毒安全 / 安装风险 / 反诈静默")
            RowDivider()
            InfoRow("家庭守护", "拦截风险安装事件")
            RowDivider()
            InfoRow("属性桥接", "normsg_guard_zygisk（纯脚本）")
        }

        Spacer(Modifier.height(22.dp))
        SectionTitle("界面")
        GlassPanel {
            InfoRow("玻璃材质", "Comma liquid glass")
            RowDivider()
            InfoRow("界面框架", "Jetpack Compose · Miuix")
        }
    }
}

// ---------------------------------------------------------------- 组件

/** "<versionName> (<versionCode>)" of this package, or empty if it cannot be read. */
private fun appVersion(ctx: Context): String = runCatching {
    val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
    "${info.versionName} (${PackageInfoCompat.getLongVersionCode(info)})"
}.getOrDefault("")

@Composable
private fun localContext(): Context = androidx.compose.ui.platform.LocalContext.current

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
        Text(value, fontSize = 14.sp, fontWeight = FontWeight.Medium)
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
    GlassChip(text)
}

/** One of a few choices, as a capsule of glass; the chosen one is in the theme's colour. */
@Composable
private fun ChoiceChip(text: String, isSelected: Boolean, onClick: () -> Unit) {
    GlassPatch(radius = (-1).dp, onClick = onClick) {
        Box(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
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

@Composable
private fun StaticRow(
    title: String,
    summary: String,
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
        Text(
            "常驻",
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary
        )
    }
}
